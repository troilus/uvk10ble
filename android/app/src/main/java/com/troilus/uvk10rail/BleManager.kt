package com.troilus.uvk10rail

import android.Manifest
import android.annotation.SuppressLint
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothGatt
import android.bluetooth.BluetoothGattCallback
import android.bluetooth.BluetoothGattCharacteristic
import android.bluetooth.BluetoothGattDescriptor
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothProfile
import android.bluetooth.le.ScanCallback
import android.bluetooth.le.ScanResult
import android.bluetooth.le.ScanSettings
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.util.Log
import androidx.core.content.ContextCompat
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeout
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import java.util.Locale

/**
 * BLE transport for UV-K10 Pro railway pages. Service 0xFF12, write 0xFFF2,
 * notify 0xFFF3. The 0x0744 unsolicited push arrives via notifications; the
 * 0x0740 poll is used as a catch-up fallback.
 */
@SuppressLint("MissingPermission")
class BleManager(private val appContext: Context) {

    private val tag = "BleManager"
    private val bluetoothManager = appContext.getSystemService(Context.BLUETOOTH_SERVICE) as BluetoothManager
    private val adapter: BluetoothAdapter? = bluetoothManager.adapter
    private val scanner = adapter?.bluetoothLeScanner

    private var gatt: BluetoothGatt? = null
    private var writeChar: BluetoothGattCharacteristic? = null
    private var notifyChar: BluetoothGattCharacteristic? = null
    private val parser = BleProtocol.StreamParser()

    private val _state = MutableStateFlow<BleState>(BleState.Disconnected)
    val state: StateFlow<BleState> = _state

    /** All decoded frames from GATT notifications (push 0x0744 and replies). */
    private val _frames = MutableSharedFlow<BleProtocol.DecodedFrame>(
        extraBufferCapacity = 64, onBufferOverflow = BufferOverflow.DROP_OLDEST
    )
    val frames: SharedFlow<BleProtocol.DecodedFrame> = _frames

    private var connectDeferred: CompletableDeferred<Boolean>? = null
    private var writeAck: CompletableDeferred<Boolean>? = null
    private var mtu = 23
    private var scanCallback: ScanCallback? = null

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
                    notifyChar = null; writeChar = null
                }
            }
        }

        override fun onServicesDiscovered(g: BluetoothGatt, status: Int) {
            if (status != BluetoothGatt.GATT_SUCCESS) {
                _state.value = BleState.Error("服务发现失败")
                connectDeferred?.complete(false)
                return
            }
            val service = g.getService(java.util.UUID.fromString(BleProtocol.SERVICE_UUID))
            if (service == null) {
                _state.value = BleState.Error("未找到 FF12 服务")
                connectDeferred?.complete(false)
                return
            }
            writeChar = service.getCharacteristic(java.util.UUID.fromString(BleProtocol.WRITE_UUID))
            notifyChar = service.getCharacteristic(java.util.UUID.fromString(BleProtocol.NOTIFY_UUID))
            if (writeChar == null || notifyChar == null) {
                _state.value = BleState.Error("未找到 FFF2/FFF3 特征")
                connectDeferred?.complete(false)
                return
            }
            @Suppress("DEPRECATION")
            g.setCharacteristicNotification(notifyChar, true)
            val cccd = notifyChar!!.getDescriptor(
                java.util.UUID.fromString("00002902-0000-1000-8000-00805f9b34fb"))
            cccd?.let {
                @Suppress("DEPRECATION")
                it.value = BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE
                @Suppress("DEPRECATION")
                g.writeDescriptor(it)
            }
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
            writeAck?.complete(status == BluetoothGatt.GATT_SUCCESS)
        }

        override fun onMtuChanged(g: BluetoothGatt, mtu: Int, status: Int) {
            if (status == BluetoothGatt.GATT_SUCCESS) this@BleManager.mtu = mtu
        }
    }

    private fun handleNotify(bytes: ByteArray) {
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

    private suspend fun writeRaw(bytes: ByteArray) {
        val ch = writeChar ?: throw IllegalStateException("未连接")
        val g = gatt ?: throw IllegalStateException("未连接")
        val chunkSize = (mtu - 3).coerceAtLeast(20)
        var offset = 0
        while (offset < bytes.size) {
            val chunk = bytes.copyOfRange(offset, kotlin.math.min(offset + chunkSize, bytes.size))
            writeAck = CompletableDeferred()
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                g.writeCharacteristic(ch, chunk, BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT)
            } else {
                @Suppress("DEPRECATION")
                ch.value = chunk
                @Suppress("DEPRECATION")
                g.writeCharacteristic(ch)
            }
            if (writeAck?.await() != true) throw IllegalStateException("写入失败")
            offset += chunkSize
        }
    }

    /** Send a command and await the first frame with the expected reply cmd. */
    suspend fun sendCommand(cmd: Int, expectReply: Int, timeoutMs: Long = 3500L): BleProtocol.DecodedFrame {
        // Subscribe BEFORE writing so a fast reply isn't missed.
        val deferred = CompletableDeferred<BleProtocol.DecodedFrame>()
        val scope = MainScope()
        val collector = scope.launch {
            frames.first { it.cmd == expectReply }.let { deferred.complete(it) }
        }
        return try {
            writeRaw(BleProtocol.packFrame(cmd))
            withTimeout(timeoutMs) { deferred.await() }
        } finally {
            collector.cancel()
        }
    }

    suspend fun handshake(latDeg: Double? = null, lonDeg: Double? = null) {
        writeRaw(BleProtocol.makeHandshake(latDeg = latDeg, lonDeg = lonDeg))
    }

    suspend fun pollRail(): BleProtocol.DecodedFrame = sendCommand(
        BleProtocol.CMD_RAIL_POLL, BleProtocol.REP_RAIL_POLL
    )

    fun disconnect() {
        stopScan()
        gatt?.disconnect()
        gatt?.close()
        gatt = null
        _state.value = BleState.Disconnected
    }
}
