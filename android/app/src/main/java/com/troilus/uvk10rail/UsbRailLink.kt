package com.troilus.uvk10rail

import android.content.Context
import android.hardware.usb.UsbConstants
import android.hardware.usb.UsbDevice
import android.hardware.usb.UsbDeviceConnection
import android.hardware.usb.UsbEndpoint
import android.hardware.usb.UsbInterface
import android.hardware.usb.UsbManager
import android.util.Log
import com.hoho.android.usbserial.driver.UsbSerialPort
import com.hoho.android.usbserial.driver.UsbSerialProber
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
 * USB transport for the K1 / K5 V3 and the K10 Pro.
 *
 * Two physical links are supported, both carrying the same UV-K1 VCP dialect:
 *
 *  - **Type-C direct** — the radio enumerates as CDC-ACM, VID 0x36B7 /
 *    PID 0xFFFF.  Android has no serial API, so the bulk endpoints are driven
 *    directly: claim COMM+CDC_DATA, SET_LINE_CODING, DTR/RTS.  115200 8N1.
 *  - **K-head programming cable** — a CH340 / CP210x / FTDI / PL2303 USB-UART
 *    (optionally behind an OTG adapter).  The radio's K-head port runs
 *    38400 8N1.  These chips are opened through usb-serial-for-android.
 *
 * Both links share the same session: 0x0514 handshake, 200 ms 0x0740 poll, and
 * the UvVcpProtocol stream parser.  Replies contain the same raw LBJ/TDCS
 * record block the BLE path uses, so the bodies go straight into
 * RailRepository via BleProtocol.parseRailBody().
 *
 * The session timestamp in the firmware is stored per UART port, so every
 * connection starts a fresh 0x0514 — never reuse a handshake across ports.
 */
class UsbRailLink(private val context: Context) {

    /** How a device is driven; also used to pick the baud rate. */
    enum class Kind { CDC, SERIAL }

    private val tag = "UsbRailLink"
    private val manager =
        context.getSystemService(Context.USB_SERVICE) as UsbManager
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val prober = UsbSerialProber.getDefaultProber()

    private var job: Job? = null
    private var pipe: Pipe? = null

    private val parser = UvVcpProtocol.StreamParser()
    private val writeLock = Any()

    @Volatile private var deviceLabel = "USB"
    @Volatile private var firmwareVersion = ""
    /** Last frame of any kind (0x0515 / 0x0741 poll reply or push). */
    @Volatile private var lastFrameMs = 0L
    /** One poll is in flight; the next 0x0741 answers it, later ones are pushes. */
    @Volatile private var awaitingPoll = false

    private val _state = MutableStateFlow<UsbState>(UsbState.Disconnected)
    val state: StateFlow<UsbState> = _state

    /** One 0x0741 body plus whether it arrived unsolicited (v5.6.19 push). */
    data class UsbBody(val body: BleProtocol.RailBody, val push: Boolean)

    private val _bodies = MutableSharedFlow<UsbBody>(
        extraBufferCapacity = 32,
        onBufferOverflow = BufferOverflow.DROP_OLDEST
    )
    val bodies: SharedFlow<UsbBody> = _bodies

    sealed class UsbState {
        object Disconnected : UsbState()
        object Connecting : UsbState()
        data class Connected(val deviceName: String, val version: String) : UsbState()
        data class Error(val message: String) : UsbState()
    }

    /* ----------------------------- devices ------------------------------ */

    /** Attached CDC and USB-serial devices, the radio's VID first. */
    fun devices(): List<UsbDevice> {
        val list = manager.deviceList.values.toMutableList()
        list.sortByDescending { rank(it) }
        return list
    }

    fun looksLikeSerial(device: UsbDevice): Boolean = kind(device) != null

    fun name(device: UsbDevice): String = deviceName(device)

    /** Short "port · baud" hint shown next to the device name. */
    fun tag(device: UsbDevice): String = when (kind(device)) {
        Kind.SERIAL -> "K 头写频线 · 38400"
        Kind.CDC -> if (device.vendorId == RADIO_VID) {
            "USB-C 直连 · 115200"
        } else {
            "USB-C 串口 · 38400"
        }
        null -> "未知设备"
    }

    fun kind(device: UsbDevice): Kind? {
        if (device.vendorId == RADIO_VID) return Kind.CDC
        if (hasCdcDataInterface(device)) return Kind.CDC
        return if (probe(device) != null) Kind.SERIAL else null
    }

    private fun rank(device: UsbDevice): Int = when (kind(device)) {
        Kind.CDC -> if (device.vendorId == RADIO_VID) 3 else 2
        Kind.SERIAL -> 2
        null -> 0
    }

    private fun hasCdcDataInterface(device: UsbDevice): Boolean {
        for (i in 0 until device.interfaceCount) {
            when (device.getInterface(i).interfaceClass) {
                UsbConstants.USB_CLASS_CDC_DATA,
                UsbConstants.USB_CLASS_COMM -> return true
            }
        }
        return false
    }

    private fun probe(device: UsbDevice) = try {
        prober.probeDevice(device)
    } catch (e: Exception) {
        Log.w(tag, "probe: ${e.message}")
        null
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
                closePipe()
                if (_state.value !is UsbState.Error) {
                    _state.value = UsbState.Disconnected
                }
            }
        }
    }

    fun disconnect() {
        job?.cancel()
        job = null
        closePipe()
        _state.value = UsbState.Disconnected
    }

    fun close() {
        disconnect()
        scope.cancel()
    }

    private suspend fun runSession(device: UsbDevice) {
        coroutineScope {
            RailDebug.note("USB 打开 ${deviceName(device)} · ${tag(device)}")
            val sessionPipe = openPipe(device)
            pipe = sessionPipe
            lastFrameMs = System.currentTimeMillis()
            awaitingPoll = false
            RailDebug.note("USB 串口已打开，开始握手")

            val connected = CompletableDeferred<Unit>()
            val reader = launch { readLoop(sessionPipe, connected) }
            val poller = launch {
                var lastHandshake = System.currentTimeMillis()
                write(sessionPipe, UvVcpProtocol.makeDevInfo())
                while (isActive) {
                    val now = System.currentTimeMillis()
                    /* The web TNC re-handshakes instead of trusting a link that
                     * went quiet: the radio's command reader drops the session
                     * after a while and then never answers another poll.  Any
                     * frame counts - a push cannot outlive the poll lease by
                     * more than 2 s, so it is proof of life too. */
                    if (now - lastFrameMs > 2000 && now - lastHandshake > 3000) {
                        parser.reset()
                        write(sessionPipe, UvVcpProtocol.makeDevInfo())
                        lastHandshake = now
                        RailDebug.log("USB", "→ 0x0514 重新握手（2 s 无回包）")
                    }
                    val before = lastFrameMs
                    val cycleStart = System.currentTimeMillis()
                    /* Arm the frame tag before writing: a push that lands first
                     * then looks like a poll reply once, which only mislabels
                     * one log line and never loses data. */
                    awaitingPoll = true
                    RailDebug.onPollSent()
                    write(sessionPipe, UvVcpProtocol.makeMonitorPoll())
                    /* One outstanding poll at a time: the reply path drops a
                     * frame when the IN endpoint is still busy, and a blind
                     * 200 ms stream loses whole pages on this radio. */
                    val deadline = cycleStart + 150
                    while (isActive && System.currentTimeMillis() < deadline &&
                        lastFrameMs == before) {
                        delay(10)
                    }
                    /* No reply inside the window: whatever 0x0741 arrives now
                     * came from the radio's own tick, so it must not be tagged
                     * as the answer to a poll that timed out. */
                    awaitingPoll = false
                    /* Same 5 Hz cadence as the web TNC; the reply arrives in a
                     * few ms, the rest of the period is idle. */
                    val spent = System.currentTimeMillis() - cycleStart
                    if (spent < 200) delay(200 - spent)
                }
            }
            val handshake = withTimeoutOrNull(4000) { connected.await() }
            if (handshake == null) {
                _state.value =
                    UsbState.Error("未收到电台回复（请确认固件支持 0x0740，且波特率匹配）")
                RailDebug.note("USB 握手超时：4 s 内没有任何 0x0741/0x0515 回复")
                poller.cancel()
                reader.cancel()
                return@coroutineScope
            }
            reader.join()
            poller.cancel()
        }
    }

    /* --------------------------- USB pipes ------------------------------ */

    /** A byte pipe over a USB device: CDC bulk endpoints or a serial chip. */
    private interface Pipe {
        fun read(buffer: ByteArray): Int
        fun write(bytes: ByteArray)
        fun close()
    }

    private data class Endpoints(
        val data: UsbInterface?,
        val comm: UsbInterface?,
        val inEp: UsbEndpoint,
        val outEp: UsbEndpoint
    )

    private fun openPipe(device: UsbDevice): Pipe =
        if (kind(device) == Kind.SERIAL) openSerialPipe(device) else openCdcPipe(device)

    private fun openCdcPipe(device: UsbDevice): Pipe {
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
        // The radio's own CDC port is 115200; any other CDC cable is a K-head
        // link and must be 38400.
        val baud = if (device.vendorId == RADIO_VID) 115200 else 38400
        setLineCoding(conn, ends.comm?.id ?: 0, baud)
        return CdcPipe(conn, ends)
    }

    private fun openSerialPipe(device: UsbDevice): Pipe {
        val driver = probe(device)
            ?: throw IllegalStateException("未识别的 USB 串口芯片")
        val conn = manager.openDevice(device)
            ?: throw IllegalStateException("打开 USB 设备失败")
        val port = driver.ports.firstOrNull()
        if (port == null) {
            try { conn.close() } catch (_: Exception) { }
            throw IllegalStateException("串口设备没有可用端口")
        }
        try {
            port.open(conn)
            port.setParameters(
                38400,
                UsbSerialPort.DATABITS_8,
                UsbSerialPort.STOPBITS_1,
                UsbSerialPort.PARITY_NONE
            )
            try { port.setDTR(true) } catch (_: Exception) { }
            try { port.setRTS(true) } catch (_: Exception) { }
        } catch (e: Exception) {
            try { if (port.isOpen) port.close() } catch (_: Exception) { }
            try { conn.close() } catch (_: Exception) { }
            throw IllegalStateException(
                "打开串口失败：${e.message ?: "被其他 App 占用"}"
            )
        }
        return SerialPipe(conn, port).also {
            RailDebug.log("USB", "K 头串口已打开 38400 8N1（无 DTR 租约，仅轮询）")
        }
    }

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

    /* ---------------------------- I/O loop ------------------------------ */

    private suspend fun readLoop(
        sessionPipe: Pipe,
        connected: CompletableDeferred<Unit>
    ) {
        val buffer = ByteArray(8192)
        var fails = 0
        while (currentCoroutineContext().isActive) {
            val n = try {
                sessionPipe.read(buffer)
            } catch (e: Exception) {
                if (!currentCoroutineContext().isActive) break
                fails++
                RailDebug.log("USB", "读失败 #$fails：${e.message}")
                if (fails >= 20) {
                    _state.value = UsbState.Error("USB 读取中断，请重新连接")
                    break
                }
                delay(100)
                continue
            }
            if (n > 0) {
                fails = 0
                for (frame in parser.append(buffer.copyOf(n))) {
                    handle(frame, connected)
                }
            }
        }
    }

    private fun handle(frame: UvVcpProtocol.Frame, connected: CompletableDeferred<Unit>) {
        lastFrameMs = System.currentTimeMillis()
        when (frame.cmd) {
            UvVcpProtocol.REP_DEV_INFO -> {
                firmwareVersion = UvVcpProtocol.versionOf(frame.body)
                RailDebug.log("USB", "← 0x0515 ${frame.body.size}B “$firmwareVersion”")
                if (_state.value is UsbState.Connected) {
                    _state.value = UsbState.Connected(deviceLabel, firmwareVersion)
                }
                markConnected(connected)
            }
            UvVcpProtocol.REP_MONITOR -> {
                /* v5.6.19: the radio also pushes one record as an unsolicited
                 * 0x0741 from its 10 ms tick, as long as our poll keeps the 2 s
                 * lease alive.  The body format is identical, so only the tag
                 * differs: a frame that answers an outstanding poll is a poll
                 * reply, everything else is a push. */
                val push = !awaitingPoll
                if (!push) {
                    awaitingPoll = false
                }
                markConnected(connected)
                _bodies.tryEmit(
                    UsbBody(BleProtocol.parseRailBody(frame.body), push)
                )
            }
            else -> RailDebug.log("USB", "← 未处理命令 0x%04X ${frame.body.size}B".format(frame.cmd))
        }
    }

    private fun markConnected(connected: CompletableDeferred<Unit>) {
        if (!connected.isCompleted) {
            connected.complete(Unit)
            _state.value = UsbState.Connected(deviceLabel, firmwareVersion)
        }
    }

    private fun write(sessionPipe: Pipe, bytes: ByteArray) {
        try {
            synchronized(writeLock) { sessionPipe.write(bytes) }
        } catch (e: Exception) {
            RailDebug.log("USB", "写失败：${e.message}")
        }
    }

    private fun closePipe() {
        val p = pipe ?: return
        pipe = null
        try { p.close() } catch (_: Exception) { }
    }

    private class CdcPipe(
        private val conn: UsbDeviceConnection,
        private val ends: Endpoints
    ) : Pipe {
        override fun read(buffer: ByteArray): Int =
            conn.bulkTransfer(ends.inEp, buffer, buffer.size, 200)

        override fun write(bytes: ByteArray) {
            var offset = 0
            while (offset < bytes.size) {
                val n = conn.bulkTransfer(
                    ends.outEp, bytes, offset, bytes.size - offset, 2000
                )
                if (n <= 0) throw IllegalStateException("USB 写入失败")
                offset += n
            }
            // A zero-length packet terminates transfers that are an exact
            // multiple of the endpoint size.
            val packet = ends.outEp.maxPacketSize
            if (packet > 0 && bytes.isNotEmpty() && bytes.size % packet == 0) {
                try {
                    conn.bulkTransfer(ends.outEp, ByteArray(0), 0, 0, 100)
                } catch (_: Exception) { }
            }
        }

        override fun close() {
            try { ends.comm?.let { conn.releaseInterface(it) } } catch (_: Exception) { }
            try { ends.data?.let { conn.releaseInterface(it) } } catch (_: Exception) { }
            try { conn.close() } catch (_: Exception) { }
        }
    }

    private class SerialPipe(
        private val conn: UsbDeviceConnection,
        private val port: UsbSerialPort
    ) : Pipe {
        override fun read(buffer: ByteArray): Int = try {
            port.read(buffer, 200)
        } catch (e: Exception) {
            /* usb-serial-for-android reports "nothing arrived in 200 ms" as a
             * *TimeoutException (IOException in 3.7).  That is a normal idle
             * gap, not a broken link; counting it as a failure killed the
             * link after 20 quiet polls. */
            if (e.javaClass.simpleName.contains("Timeout")) 0 else throw e
        }

        override fun write(bytes: ByteArray) {
            port.write(bytes, 2000)
        }

        override fun close() {
            try { if (port.isOpen) port.close() } catch (_: Exception) { }
            try { conn.close() } catch (_: Exception) { }
        }
    }

    private companion object {
        const val RADIO_VID = 0x36B7
    }
}
