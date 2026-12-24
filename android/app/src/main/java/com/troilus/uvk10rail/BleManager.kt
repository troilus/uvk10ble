package com.troilus.uvk10rail

import android.Manifest
import android.annotation.SuppressLint
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothGatt
import android.bluetooth.BluetoothGattCallback
import android.bluetooth.BluetoothGattCharacteristic
import android.bluetooth.BluetoothGattDescriptor
import android.bluetooth.BluetoothGattService
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothProfile
import android.bluetooth.le.ScanCallback
import android.bluetooth.le.ScanResult
import android.bluetooth.le.ScanSettings
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.util.Log
import androidx.core.content.ContextCompat
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.delay
import kotlinx.coroutines.yield
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import java.util.Locale

/**
 * BLE transport for the railway pages.
 *
 * Two dialects share this class and are detected from the GATT table:
 *
 *  - **K10 Pro** — service 0xFF12, write 0xFFF2, notify 0xFFF3, plain frames
 *    (CRC-16/0x8408).  The 0x0744 unsolicited push arrives via notifications;
 *    the 0x0740 poll is the catch-up fallback.
 *  - **K-head BLE bridge** (BF_Writer etc.) — service 0xFF00, write 0xFF02
 *    (write-without-response), indicate 0xFF01.  It is a transparent UART
 *    bridge to the radio's K-head port, so it speaks the K1 VCP dialect
 *    ([UvVcpProtocol]) at 200 ms.  The K-head UART never pushes: every 0x0741
 *    is the reply to a poll.
 */
@SuppressLint("MissingPermission")
class BleManager(private val appContext: Context) {

    /** Which dialect this link speaks.  Detected from the GATT table. */
    enum class Dialect { UNKNOWN, K10_PRO, K1_ADAPTER }

    @Volatile
    var dialect: Dialect = Dialect.UNKNOWN
        private set

    /** Last frame of any kind; the K1 session re-handshakes when this goes quiet. */
    @Volatile
    var lastFrameMs: Long = 0L
        private set

    private val uartWriteUuid =
        java.util.UUID.fromString("0000ff02-0000-1000-8000-00805f9b34fb")
    private val uartNotifyUuid =
        java.util.UUID.fromString("0000ff01-0000-1000-8000-00805f9b34fb")
    /** BF_Writer's module UART baud register (u32 LE Hz).  Not a data path. */
    private val uartConfigUuid =
        java.util.UUID.fromString("0000ae10-0000-1000-8000-00805f9b34fb")

    private val tag = "BleManager"
    private val bluetoothManager = appContext.getSystemService(Context.BLUETOOTH_SERVICE) as BluetoothManager
    private val adapter: BluetoothAdapter? = bluetoothManager.adapter
    private val scanner = adapter?.bluetoothLeScanner

    private var gatt: BluetoothGatt? = null
    private var writeChar: BluetoothGattCharacteristic? = null
    private var notifyChar: BluetoothGattCharacteristic? = null
    private var configChar: BluetoothGattCharacteristic? = null
    private val cccdUuid =
        java.util.UUID.fromString("00002902-0000-1000-8000-00805f9b34fb")
    private val parser = BleProtocol.StreamParser()
    private val k1Parser = UvVcpProtocol.StreamParser()

    private val _state = MutableStateFlow<BleState>(BleState.Disconnected)
    val state: StateFlow<BleState> = _state

    /** All decoded frames from GATT notifications (push 0x0744 and replies). */
    private val _frames = MutableSharedFlow<BleProtocol.DecodedFrame>(
        extraBufferCapacity = 64, onBufferOverflow = BufferOverflow.DROP_OLDEST
    )
    val frames: SharedFlow<BleProtocol.DecodedFrame> = _frames

    private var connectDeferred: CompletableDeferred<Boolean>? = null
    private var writeAck: CompletableDeferred<Boolean>? = null
    private var descriptorAck: CompletableDeferred<Boolean>? = null
    private var mtuAck: CompletableDeferred<Int>? = null
    private var readAck: CompletableDeferred<ByteArray?>? = null
    private var mtu = 23
    private var scanCallback: ScanCallback? = null
    /** Serialises writes: a 2 s poll must never interleave with a handshake. */
    private val writeLock = Mutex()
    /** Last logged write description, so the 2 s poll does not flood the log. */
    private var lastWriteDesc = ""

    sealed class BleState {
        object Disconnected : BleState()
        data class Scanning(val found: Int = 0) : BleState()
        object Connecting : BleState()
        object Connected : BleState()
        data class Error(val message: String) : BleState()
    }

    fun hasPermissions(): Boolean {
        val perms = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            listOf(Manifest.permission.BLUETOOTH_SCAN, Manifest.permission.BLUETOOTH_CONNECT)
        } else {
            listOf(Manifest.permission.BLUETOOTH, Manifest.permission.BLUETOOTH_ADMIN,
                   Manifest.permission.ACCESS_FINE_LOCATION)
        }
        return perms.all {
            ContextCompat.checkSelfPermission(appContext, it) == PackageManager.PERMISSION_GRANTED
        }
    }

    fun requiredPermissions(): Array<String> =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            arrayOf(Manifest.permission.BLUETOOTH_SCAN, Manifest.permission.BLUETOOTH_CONNECT)
        } else {
            arrayOf(Manifest.permission.BLUETOOTH, Manifest.permission.BLUETOOTH_ADMIN,
                    Manifest.permission.ACCESS_FINE_LOCATION)
        }

    fun startScan(onResult: (BluetoothDevice) -> Unit) {
        if (!hasPermissions()) { _state.value = BleState.Error("权限不足"); return }
        if (adapter?.isEnabled != true) { _state.value = BleState.Error("蓝牙未开启"); return }
        stopScan()
        _state.value = BleState.Scanning()
        val cb = object : ScanCallback() {
            override fun onScanResult(callbackType: Int, result: ScanResult?) {
                result?.device?.let { onResult(it) }
            }
            override fun onScanFailed(errorCode: Int) {
                _state.value = BleState.Error("扫描失败 ($errorCode)")
            }
        }
        scanCallback = cb
        val settings = ScanSettings.Builder()
            .setScanMode(ScanSettings.SCAN_MODE_LOW_LATENCY).build()
        scanner?.startScan(null, settings, cb)
    }

    fun stopScan() {
        val cb = scanCallback ?: return
        scanCallback = null
        try { scanner?.stopScan(cb) } catch (_: Exception) { }
    }

    fun connect(device: BluetoothDevice): Boolean {
        if (!hasPermissions()) return false
        dialect = Dialect.UNKNOWN
        lastFrameMs = 0L
        mtu = 23
        lastWriteDesc = ""
        writeChar = null
        notifyChar = null
        configChar = null
        writeAck?.complete(false)
        writeAck = null
        descriptorAck?.complete(false)
        descriptorAck = null
        mtuAck?.complete(23)
        mtuAck = null
        readAck?.complete(null)
        readAck = null
        parser.reset()
        k1Parser.reset()
        _state.value = BleState.Connecting
        connectDeferred = CompletableDeferred()
        gatt = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            device.connectGatt(appContext, false, gattCallback, BluetoothDevice.TRANSPORT_LE)
        } else {
            device.connectGatt(appContext, false, gattCallback)
        }
        return true
    }

    private val gattCallback = object : BluetoothGattCallback() {
        override fun onConnectionStateChange(g: BluetoothGatt, status: Int, newState: Int) {
            if (status != BluetoothGatt.GATT_SUCCESS) {
                _state.value = BleState.Error("连接失败 (status=$status)")
                connectDeferred?.complete(false)
                return
            }
            when (newState) {
                BluetoothProfile.STATE_CONNECTED -> {
                    _state.value = BleState.Connecting
                    g.discoverServices()
                }
                BluetoothProfile.STATE_DISCONNECTED -> {
                    _state.value = BleState.Disconnected
                    connectDeferred?.complete(false)
                    writeAck?.complete(false)
                    writeAck = null
                    descriptorAck?.complete(false)
                    descriptorAck = null
                    mtuAck?.complete(23)
                    mtuAck = null
                    readAck?.complete(null)
                    readAck = null
                    notifyChar = null; writeChar = null
                    configChar = null
                    dialect = Dialect.UNKNOWN
                    lastFrameMs = 0L
                    mtu = 23
                    parser.reset()
                    k1Parser.reset()
                }
            }
        }

        override fun onServicesDiscovered(g: BluetoothGatt, status: Int) {
            if (status != BluetoothGatt.GATT_SUCCESS) {
                _state.value = BleState.Error("服务发现失败")
                connectDeferred?.complete(false)
                return
            }
            val k10 = g.getService(java.util.UUID.fromString(BleProtocol.SERVICE_UUID))
            if (k10 != null) {
                dialect = Dialect.K10_PRO
                writeChar = k10.getCharacteristic(
                    java.util.UUID.fromString(BleProtocol.WRITE_UUID))
                notifyChar = k10.getCharacteristic(
                    java.util.UUID.fromString(BleProtocol.NOTIFY_UUID))
            } else {
                /* BF_Writer / generic K-head bridge: FF02 (write NR) and FF01
                 * (indicate) may live in FF00 or another service, so look for
                 * the pair inside one service first, then anywhere. */
                dialect = Dialect.K1_ADAPTER
                var k1Service: BluetoothGattService? = null
                for (s in g.services) {
                    val w = s.getCharacteristic(uartWriteUuid)
                    val n = s.getCharacteristic(uartNotifyUuid)
                    if (w != null && n != null) {
                        writeChar = w
                        notifyChar = n
                        k1Service = s
                        break
                    }
                }
                if (writeChar == null || notifyChar == null) {
                    for (s in g.services) for (c in s.characteristics) {
                        when (c.uuid) {
                            uartWriteUuid -> writeChar = c
                            uartNotifyUuid -> notifyChar = c
                        }
                    }
                }
                /* AE10 is the module's UART baud register, not a data path. */
                configChar = k1Service?.getCharacteristic(uartConfigUuid)
                if (configChar == null) {
                    for (s in g.services) {
                        val c = s.getCharacteristic(uartConfigUuid)
                        if (c != null) { configChar = c; break }
                    }
                }
            }
            val w = writeChar
            val n = notifyChar
            if (w == null || n == null) {
                _state.value = BleState.Error(
                    "未找到 FF12（K10 Pro）或 FF02/FF01（K 头 BLE 适配器）")
                connectDeferred?.complete(false)
                return
            }
            @Suppress("DEPRECATION")
            g.setCharacteristicNotification(n, true)
            val cccd = n.getDescriptor(cccdUuid)
            if (cccd == null) {
                _state.value = BleState.Error("通知特征缺少 CCCD")
                connectDeferred?.complete(false)
                return
            }
            @Suppress("DEPRECATION")
            cccd.value = if ((n.properties and
                    BluetoothGattCharacteristic.PROPERTY_INDICATE) != 0)
                BluetoothGattDescriptor.ENABLE_INDICATION_VALUE
            else
                BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE
            descriptorAck = CompletableDeferred()
            @Suppress("DEPRECATION")
            if (!g.writeDescriptor(cccd)) {
                descriptorAck = null
                _state.value = BleState.Error("开启通知失败（GATT 忙）")
                connectDeferred?.complete(false)
                return
            }
            /* Connected is set in onDescriptorWrite: the MTU/CCCD operations
             * must finish before the K1 session writes AE10, otherwise
             * writeCharacteristic returns ERROR_GATT_WRITE_REQUEST_BUSY. */
        }

        override fun onDescriptorWrite(
            g: BluetoothGatt, descriptor: BluetoothGattDescriptor, status: Int
        ) {
            if (descriptor.uuid != cccdUuid) return
            val ok = status == BluetoothGatt.GATT_SUCCESS
            descriptorAck?.complete(ok)
            descriptorAck = null
            if (!ok) {
                _state.value = BleState.Error("开启通知失败 (status=$status)")
                connectDeferred?.complete(false)
                return
            }
            /* Ask for a bigger MTU only after the CCCD write completed;
             * requestMtu also blocks the GATT queue.  Both dialects want it:
             * a K10 0x0741/0x0744 reply is up to 80 B (4-5 notifications at
             * MTU 23), and one write per frame keeps the module happy. */
            mtuAck = CompletableDeferred()
            if (!g.requestMtu(185)) {
                mtuAck = null
                finishConnected()
            } else {
                /* A stack that never answers must not hold the link up. */
                Handler(Looper.getMainLooper()).postDelayed({
                    if (mtuAck != null) {
                        mtuAck = null
                        RailDebug.log("BLE", "requestMtu 无应答，按 MTU 23 继续")
                        finishConnected()
                    }
                }, 1500)
            }
        }

        fun finishConnected() {
            RailDebug.note(
                if (dialect == Dialect.K10_PRO) "BLE 方言：K10 Pro FF12"
                else "BLE 方言：K 头适配器 FF02/FF01")
            _state.value = BleState.Connected
            connectDeferred?.complete(true)
        }

        override fun onCharacteristicChanged(
            g: BluetoothGatt, characteristic: BluetoothGattCharacteristic, value: ByteArray
        ) = handleNotify(value)

        @Deprecated("Deprecated on older Android")
        override fun onCharacteristicChanged(g: BluetoothGatt, characteristic: BluetoothGattCharacteristic) {
            @Suppress("DEPRECATION")
            handleNotify(characteristic.value ?: ByteArray(0))
        }

        override fun onCharacteristicWrite(
            g: BluetoothGatt, characteristic: BluetoothGattCharacteristic, status: Int
        ) {
            if (characteristic.uuid == uartConfigUuid) {
                RailDebug.log("BLE", "AE10 写入 status=$status")
            }
            writeAck?.complete(status == BluetoothGatt.GATT_SUCCESS)
        }

        override fun onCharacteristicRead(
            g: BluetoothGatt, characteristic: BluetoothGattCharacteristic,
            value: ByteArray, status: Int
        ) {
            readAck?.complete(
                if (status == BluetoothGatt.GATT_SUCCESS) value else null)
            readAck = null
        }

        @Deprecated("Deprecated on older Android")
        override fun onCharacteristicRead(
            g: BluetoothGatt, characteristic: BluetoothGattCharacteristic, status: Int
        ) {
            @Suppress("DEPRECATION")
            readAck?.complete(
                if (status == BluetoothGatt.GATT_SUCCESS) characteristic.value else null)
            readAck = null
        }

        override fun onMtuChanged(g: BluetoothGatt, mtu: Int, status: Int) {
            if (status == BluetoothGatt.GATT_SUCCESS) {
                this@BleManager.mtu = mtu
                RailDebug.log("BLE", "MTU $mtu")
            }
            val ack = mtuAck
            mtuAck = null
            if (ack != null) {
                ack.complete(mtu)
                finishConnected()
            }
        }
    }

    private fun handleNotify(bytes: ByteArray) {
        lastFrameMs = System.currentTimeMillis()
        if (dialect == Dialect.K1_ADAPTER) {
            /* 0x0741 arrives at 5 Hz and most bodies are empty; logging every
             * frame would flush the 400-line debug ring in 80 s.  Let
             * RailDebug.onBody log only bodies that carry a record. */
            for (f in k1Parser.append(bytes)) {
                if (!_frames.tryEmit(
                        BleProtocol.DecodedFrame(f.cmd, f.body, f.body))) {
                    RailDebug.log(
                        "BLE", "帧缓冲已满，丢弃 0x%04X".format(Locale.US, f.cmd))
                }
            }
            return
        }
        for (f in parser.append(bytes)) {
            RailDebug.log(
                "BLE",
                "← 0x%04X %d B".format(Locale.US, f.cmd, f.body.size)
            )
            if (!_frames.tryEmit(f)) {
                RailDebug.log("BLE", "帧缓冲已满，丢弃 0x%04X".format(Locale.US, f.cmd))
            }
        }
    }

    /**
     * Send one frame, chunked to MTU-3.
     *
     * Write type: a Bluetooth write *without* response (Write Command) is
     * tried first on every dialect.  The K10 module's FFF2 forwards only
     * Write Commands - an acked Write Request succeeds at the GATT layer but
     * the module passes nothing to the radio (measured with Web Bluetooth on
     * the real radio on 2026-12-24: 0x02BC/0x0740 got no notification as
     * Write Requests and answered 0x02BD/0x0741 at once as Write Commands).
     * The acked path stays as a fallback for a module that rejects it, and
     * its wait is bounded so a silent module cannot hang the session.
     */
    internal suspend fun writeRaw(bytes: ByteArray) = writeLock.withLock {
        val ch = writeChar ?: throw IllegalStateException("未连接")
        val g = gatt ?: throw IllegalStateException("未连接")
        val chunkSize = (mtu - 3).coerceAtLeast(20)
        val canWrite =
            (ch.properties and BluetoothGattCharacteristic.PROPERTY_WRITE) != 0
        val canNr = (ch.properties and
            BluetoothGattCharacteristic.PROPERTY_WRITE_NO_RESPONSE) != 0
        if (!canWrite && !canNr) throw IllegalStateException("写特征不可写")
        var useNr = canNr
        val chunks = (bytes.size + chunkSize - 1) / chunkSize
        val desc = "${if (useNr) "无应答" else "带应答"}写 · props=0x%02X · MTU=$mtu"
            .format(Locale.US, ch.properties)
        if (desc != lastWriteDesc) {
            lastWriteDesc = desc
            RailDebug.log("BLE", "TX $desc")
        }
        if (chunks > 1) {
            RailDebug.log("BLE", "TX ${bytes.size} B 分 $chunks 包")
        }
        var offset = 0
        while (offset < bytes.size) {
            val chunk = bytes.copyOfRange(offset, kotlin.math.min(offset + chunkSize, bytes.size))
            var sent = false
            if (useNr) {
                sent = try {
                    writeChunk(g, ch, chunk, BluetoothGattCharacteristic.WRITE_TYPE_NO_RESPONSE)
                } catch (e: Exception) {
                    if (!canWrite) throw e
                    RailDebug.log("BLE", "无应答写被拒绝（${e.message}），改用带应答")
                    false
                }
                if (!sent && canWrite) {
                    useNr = false
                }
                if (!sent && !canWrite) throw IllegalStateException("写入失败")
            }
            if (!useNr) {
                writeAck = CompletableDeferred()
                val started = writeChunk(
                    g, ch, chunk, BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT
                )
                val ack = if (started) {
                    withTimeoutOrNull(2500) { writeAck?.await() }
                } else {
                    null
                }
                writeAck = null
                if (ack != true) throw IllegalStateException("写入失败")
            }
            offset += chunkSize
            /* The module needs a gap between the packets of one frame: it
             * drops a write that lands while it is still forwarding the
             * previous one (the web page waits CHUNK_GAP_MS = 5 ms). */
            if (offset < bytes.size) delay(5)
        }
    }

    private fun writeChunk(
        g: BluetoothGatt,
        ch: BluetoothGattCharacteristic,
        chunk: ByteArray,
        type: Int
    ): Boolean = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
        g.writeCharacteristic(ch, chunk, type) ==
            android.bluetooth.BluetoothStatusCodes.SUCCESS
    } else {
        @Suppress("DEPRECATION")
        ch.writeType = type
        @Suppress("DEPRECATION")
        ch.value = chunk
        @Suppress("DEPRECATION")
        g.writeCharacteristic(ch)
    }

    /** Send a command and await the first frame with the expected reply cmd. */
    suspend fun sendCommand(cmd: Int, expectReply: Int, timeoutMs: Long = 3500L): BleProtocol.DecodedFrame =
        sendFrame(BleProtocol.packFrame(cmd), expectReply, timeoutMs)

    /** Send one already-built frame and await the first matching reply. */
    suspend fun sendFrame(
        frame: ByteArray,
        expectReply: Int,
        timeoutMs: Long = 3500L
    ): BleProtocol.DecodedFrame {
        // Subscribe BEFORE writing so a fast reply isn't missed.
        val deferred = CompletableDeferred<BleProtocol.DecodedFrame>()
        val scope = MainScope()
        val collector = scope.launch {
            frames.first { it.cmd == expectReply }.let { deferred.complete(it) }
        }
        return try {
            // Let the collector subscribe before the first byte goes out.
            yield()
            writeRaw(frame)
            withTimeout(timeoutMs) { deferred.await() }
        } finally {
            collector.cancel()
            scope.cancel()
        }
    }

    /**
     * BF_Writer-style K-head bridges ship with their UART baud register
     * (0xAE10, u32 LE Hz) at 0; until it is written the bridge forwards
     * nothing.  The register survives power-off, so read it first and skip
     * the write when it is already 38400.  Returns false only when a write was
     * needed and every attempt failed; the caller still tries the handshake
     * because a previous connection may have left the bridge at 38400.
     */
    suspend fun prepareK1Link(): Boolean {
        if (dialect != Dialect.K1_ADAPTER) return true
        val ch = configChar ?: return true
        if (is38400(readConfigChar(ch))) {
            RailDebug.log("BLE", "AE10 已是 38400，跳过写入")
            return true
        }
        val ok = writeConfigChar(ch)
        if (ok) {
            RailDebug.log("BLE", "AE10 = 38400（K 头模块串口）")
            /* Give the bridge a moment to apply the new UART rate. */
            delay(150)
        } else {
            RailDebug.log("BLE", "AE10 写入失败，继续尝试握手")
        }
        return ok
    }

    private fun is38400(value: ByteArray?): Boolean =
        value != null && value.size >= 4 &&
            value[0] == 0x00.toByte() && value[1] == 0x96.toByte() &&
            value[2] == 0x00.toByte() && value[3] == 0x00.toByte()

    private suspend fun readConfigChar(ch: BluetoothGattCharacteristic): ByteArray? {
        val g = gatt ?: return null
        readAck = CompletableDeferred()
        /* readCharacteristic returns Boolean on every API level; only the
         * writeCharacteristic(char, byte[], type) overload returns int. */
        if (!g.readCharacteristic(ch)) {
            readAck = null
            return null
        }
        val value = withTimeoutOrNull(1500) { readAck?.await() }
        readAck = null
        return value
    }

    private suspend fun writeConfigChar(ch: BluetoothGattCharacteristic): Boolean {
        val g = gatt ?: return false
        val canWrite =
            (ch.properties and BluetoothGattCharacteristic.PROPERTY_WRITE) != 0
        val canWriteNr = (ch.properties and
                BluetoothGattCharacteristic.PROPERTY_WRITE_NO_RESPONSE) != 0
        if (!canWrite && !canWriteNr) {
            RailDebug.log("BLE", "AE10 不可写，跳过模块波特率")
            return false
        }
        val value = byteArrayOf(0x00, 0x96.toByte(), 0x00, 0x00) // 38400 u32 LE
        for (attempt in 0 until 3) {
            /* Prefer write-with-response; retry with NR if the bridge rejects
             * it or only advertises NR. */
            val useResponse = canWrite && (attempt == 0 || !canWriteNr)
            writeAck = if (useResponse) CompletableDeferred() else null
            val started = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                g.writeCharacteristic(
                    ch, value,
                    if (useResponse) BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT
                    else BluetoothGattCharacteristic.WRITE_TYPE_NO_RESPONSE
                ) == android.bluetooth.BluetoothStatusCodes.SUCCESS
            } else {
                @Suppress("DEPRECATION")
                ch.writeType = if (useResponse)
                    BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT
                else
                    BluetoothGattCharacteristic.WRITE_TYPE_NO_RESPONSE
                @Suppress("DEPRECATION")
                ch.value = value
                @Suppress("DEPRECATION")
                g.writeCharacteristic(ch)
            }
            if (!started) {
                writeAck = null
                delay(200)
                continue
            }
            if (!useResponse) return true
            val ack = withTimeoutOrNull(2500) { writeAck?.await() }
            writeAck = null
            if (ack == true) return true
            if (ack == null) return true /* accepted, no callback */
            /* ack == false: try the other write type on the next attempt. */
            delay(200)
        }
        return false
    }

    /** K10 Pro: 0x02BC -> 0x02BD, whose body starts with the firmware
     *  version string.  Carries the phone clock to the radio; the firmware
     *  ignores a phone-position block in this command, so none is sent. */
    suspend fun k10Handshake(): String {
        val rep = sendFrame(
            BleProtocol.makeHandshake(),
            BleProtocol.REP_HANDSHAKE,
            3500L
        )
        return BleProtocol.versionOfBody(rep.body)
    }

    suspend fun handshake() {
        if (dialect == Dialect.K1_ADAPTER) {
            /* 0x0514 -> 0x0515 (16-byte version).  K1 CMD_0514 also turns the
             * backlight off and holds the serial/TX lease for 6 s; that is the
             * firmware's normal behaviour, same as the USB K-head path. */
            k1Parser.reset()
            writeRaw(UvVcpProtocol.makeDevInfo())
            return
        }
        k10Handshake()
    }

    suspend fun pollRail(): BleProtocol.DecodedFrame = sendCommand(
        BleProtocol.CMD_RAIL_POLL, BleProtocol.REP_RAIL_POLL
    )

    /** K1 bridge: send a poll and let the frames flow consume the reply. */
    suspend fun pollRailQuiet() {
        if (dialect != Dialect.K1_ADAPTER) return
        RailDebug.onPollSent()
        writeRaw(UvVcpProtocol.makeMonitorPoll())
    }

    fun disconnect() {
        stopScan()
        gatt?.disconnect()
        gatt?.close()
        gatt = null
        writeAck?.complete(false)
        writeAck = null
        descriptorAck?.complete(false)
        descriptorAck = null
        mtuAck?.complete(23)
        mtuAck = null
        readAck?.complete(null)
        readAck = null
        writeChar = null
        notifyChar = null
        configChar = null
        dialect = Dialect.UNKNOWN
        lastFrameMs = 0L
        mtu = 23
        lastWriteDesc = ""
        parser.reset()
        k1Parser.reset()
        _state.value = BleState.Disconnected
    }
}
