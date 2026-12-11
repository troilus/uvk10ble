package com.troilus.uvk10rail

import android.content.Context
import android.hardware.usb.UsbConstants
import android.hardware.usb.UsbDevice
import android.hardware.usb.UsbDeviceConnection
import android.hardware.usb.UsbEndpoint
import android.hardware.usb.UsbInterface
import android.hardware.usb.UsbManager
import android.util.Log
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import java.util.Locale

/**
 * USB Type-C transport for the K1 / K5 V3 and the K10 Pro.
 *
 * The radio enumerates as a CDC-ACM (virtual COM) device, VID 0x36B7 /
 * PID 0xFFFF.  Android has no serial API, so the bulk endpoints are driven
 * directly: set the line coding, assert DTR/RTS, then exchange UvVcpProtocol
 * frames.  The resident firmware answers 0x0514 with its version and 0x0740
 * with the same raw LBJ/TDCS record block the BLE path uses, so the decoded
 * bodies go straight into RailRepository via BleProtocol.parseRailBody().
 *
 * The K10 Pro accepts the same K5/XOR dialect on its VCP port; the stock K10
 * plain dialect is not used by this app.
 */
class UsbRailLink(private val context: Context) {

    private val tag = "UsbRailLink"
    private val manager =
        context.getSystemService(Context.USB_SERVICE) as UsbManager
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private var job: Job? = null
    private var connection: UsbDeviceConnection? = null
    private var epIn: UsbEndpoint? = null
    private var epOut: UsbEndpoint? = null
    private var commIface: UsbInterface? = null
    private var dataIface: UsbInterface? = null

    private val parser = UvVcpProtocol.StreamParser()
    private val writeLock = Any()

    @Volatile private var deviceLabel = "USB"
    @Volatile private var firmwareVersion = ""

    private val _state = MutableStateFlow<UsbState>(UsbState.Disconnected)
    val state: StateFlow<UsbState> = _state

    private val _bodies = MutableSharedFlow<BleProtocol.RailBody>(
        extraBufferCapacity = 32,
        onBufferOverflow = BufferOverflow.DROP_OLDEST
    )
    val bodies: SharedFlow<BleProtocol.RailBody> = _bodies

    sealed class UsbState {
        object Disconnected : UsbState()
        object Connecting : UsbState()
        data class Connected(val deviceName: String, val version: String) : UsbState()
        data class Error(val message: String) : UsbState()
    }

    /* ----------------------------- devices ------------------------------ */

    /** Attached CDC-ACM devices, the radio's VID first. */
    fun devices(): List<UsbDevice> {
        val list = manager.deviceList.values.toMutableList()
        list.sortByDescending { rank(it) }
        return list
    }

    fun looksLikeSerial(device: UsbDevice): Boolean = rank(device) > 0

    fun name(device: UsbDevice): String = deviceName(device)

    private fun rank(device: UsbDevice): Int {
        if (device.vendorId == 0x36B7) return 3
        for (i in 0 until device.interfaceCount) {
            when (device.getInterface(i).interfaceClass) {
                UsbConstants.USB_CLASS_CDC_DATA -> return 2
                UsbConstants.USB_CLASS_COMM -> return 1
            }
        }
        return 0
    }

    private fun deviceName(device: UsbDevice): String = try {
        device.productName?.takeIf { it.isNotBlank() }
            ?: String.format(
                Locale.US, "USB %04X:%04X",
                device.vendorId, device.productId
            )
    } catch (_: Exception) {
        String.format(Locale.US, "USB %04X:%04X", device.vendorId, device.productId)
    }

    /* ---------------------------- session ------------------------------- */

    fun connect(device: UsbDevice) {
        disconnect()
        if (!manager.hasPermission(device)) {
            _state.value = UsbState.Error("没有 USB 权限")
            return
        }
        deviceLabel = deviceName(device)
        firmwareVersion = ""
        _state.value = UsbState.Connecting
        job = scope.launch {
            try {
                runSession(device)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w(tag, "session: ${e.message}")
                _state.value = UsbState.Error(e.message ?: "USB 连接失败")
            } finally {
                closeConnection()
                if (_state.value !is UsbState.Error) {
                    _state.value = UsbState.Disconnected
                }
            }
        }
    }

    fun disconnect() {
        job?.cancel()
        job = null
        closeConnection()
        _state.value = UsbState.Disconnected
    }

    fun close() {
        disconnect()
        scope.cancel()
    }

    private suspend fun runSession(device: UsbDevice) {
        coroutineScope {
            val ends = findEndpoints(device)
                ?: throw IllegalStateException("未找到 CDC 端点")
            val conn = manager.openDevice(device)
                ?: throw IllegalStateException("打开 USB 设备失败")
            var claimed = true
            if (ends.comm != null) {
                claimed = conn.claimInterface(ends.comm, true) && claimed
            }
            if (ends.data != null) {
                claimed = conn.claimInterface(ends.data, true) && claimed
            }
            if (!claimed) {
                try { conn.close() } catch (_: Exception) { }
                throw IllegalStateException("占用 USB 接口失败")
            }
            connection = conn
            epIn = ends.inEp
            epOut = ends.outEp
            commIface = ends.comm
            dataIface = ends.data
            setLineCoding(conn, ends.comm?.id ?: 0, 115200)

            val connected = CompletableDeferred<Unit>()
            val reader = launch { readLoop(conn, ends.inEp, connected) }
            val poller = launch {
                write(UvVcpProtocol.makeDevInfo())
                while (isActive) {
                    write(UvVcpProtocol.makeMonitorPoll())
                    delay(200)
                }
            }
            val handshake = withTimeoutOrNull(4000) { connected.await() }
            if (handshake == null) {
                _state.value =
                    UsbState.Error("未收到电台回复（请确认固件支持 0x0740）")
                poller.cancel()
                reader.cancel()
                return@coroutineScope
            }
            reader.join()
            poller.cancel()
        }
    }

    private data class Endpoints(
        val data: UsbInterface?,
        val comm: UsbInterface?,
        val inEp: UsbEndpoint,
        val outEp: UsbEndpoint
    )

    private fun findEndpoints(device: UsbDevice): Endpoints? {
        var data: UsbInterface? = null
        var comm: UsbInterface? = null
        var inEp: UsbEndpoint? = null
        var outEp: UsbEndpoint? = null
        for (i in 0 until device.interfaceCount) {
            val iface = device.getInterface(i)
            when (iface.interfaceClass) {
                UsbConstants.USB_CLASS_CDC_DATA -> data = iface
                UsbConstants.USB_CLASS_COMM -> comm = iface
            }
            for (j in 0 until iface.endpointCount) {
                val ep = iface.getEndpoint(j)
                if (ep.type != UsbConstants.USB_ENDPOINT_XFER_BULK) continue
                if (ep.direction == UsbConstants.USB_DIR_IN) inEp = ep else outEp = ep
            }
        }
        if (inEp == null || outEp == null) return null
        return Endpoints(data, comm, inEp, outEp)
    }

    /** baud is cosmetic for the CDC firmware, but the host still has to ask. */
    private fun setLineCoding(conn: UsbDeviceConnection, index: Int, baud: Int) {
        val coding = byteArrayOf(
            (baud and 0xFF).toByte(), ((baud shr 8) and 0xFF).toByte(),
            ((baud shr 16) and 0xFF).toByte(), ((baud shr 24) and 0xFF).toByte(),
            0, 0, 8
        )
        try {
            conn.controlTransfer(0x21, 0x20, 0, index, coding, coding.size, 500)
            conn.controlTransfer(0x21, 0x22, 0x0003, index, null, 0, 500)
        } catch (e: Exception) {
            Log.w(tag, "setLineCoding: ${e.message}")
        }
    }

    private suspend fun readLoop(
        conn: UsbDeviceConnection,
        ep: UsbEndpoint,
        connected: CompletableDeferred<Unit>
    ) {
        val buffer = ByteArray(8192)
        while (currentCoroutineContext().isActive) {
            val n = try {
                conn.bulkTransfer(ep, buffer, buffer.size, 200)
            } catch (e: Exception) {
                if (!currentCoroutineContext().isActive) break
                Log.w(tag, "bulk read: ${e.message}")
                -1
            }
            if (n > 0) {
                for (frame in parser.append(buffer.copyOf(n))) {
                    handle(frame, connected)
                }
            }
        }
    }

    private fun handle(frame: UvVcpProtocol.Frame, connected: CompletableDeferred<Unit>) {
        when (frame.cmd) {
            UvVcpProtocol.REP_DEV_INFO -> {
                firmwareVersion = UvVcpProtocol.versionOf(frame.body)
                if (_state.value is UsbState.Connected) {
                    _state.value = UsbState.Connected(deviceLabel, firmwareVersion)
                }
                markConnected(connected)
            }
            UvVcpProtocol.REP_MONITOR -> {
                markConnected(connected)
                _bodies.tryEmit(BleProtocol.parseRailBody(frame.body))
            }
        }
    }

    private fun markConnected(connected: CompletableDeferred<Unit>) {
        if (!connected.isCompleted) {
            connected.complete(Unit)
            _state.value = UsbState.Connected(deviceLabel, firmwareVersion)
        }
    }

    private fun write(bytes: ByteArray) {
        val conn = connection ?: throw IllegalStateException("USB 未连接")
        val ep = epOut ?: throw IllegalStateException("USB 未连接")
        synchronized(writeLock) {
            var offset = 0
            while (offset < bytes.size) {
                val n = conn.bulkTransfer(
                    ep, bytes, offset, bytes.size - offset, 2000
                )
                if (n <= 0) throw IllegalStateException("USB 写入失败")
                offset += n
            }
            val packet = ep.maxPacketSize
            if (packet > 0 && bytes.isNotEmpty() && bytes.size % packet == 0) {
                try { conn.bulkTransfer(ep, ByteArray(0), 0, 0, 100) } catch (_: Exception) { }
            }
        }
    }

    private fun closeConnection() {
        val conn = connection ?: return
        connection = null
        epIn = null
        epOut = null
        try { commIface?.let { conn.releaseInterface(it) } } catch (_: Exception) { }
        try { dataIface?.let { conn.releaseInterface(it) } } catch (_: Exception) { }
        try { conn.close() } catch (_: Exception) { }
        commIface = null
        dataIface = null
    }
}
