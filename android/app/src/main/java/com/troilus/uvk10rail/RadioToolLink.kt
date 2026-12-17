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
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit

/**
 * Exclusive programming link for the K1 / K5 V3 / K5 V1 tool pages.
 *
 * Two transports feed the same frame queue and speak the same VCP dialect
 * (AB CD | len | XOR + CRC16-0x1021 | DC BA) with the 0x0514 timestamp used
 * as the write authorisation token:
 *
 *  - USB: the receive path ([UsbRailLink]) keeps a 5 Hz 0x0740 poll running,
 *    so the writing tools take the USB device on their own.  The caller
 *    disconnects [UsbRailLink] first, this class opens its own pipe, does the
 *    0x0514 handshake once, and from then on only answers request/reply pairs.
 *  - K-head BLE bridge: the caller pauses the receive session's poll but keeps
 *    the GATT connection; this class writes through [BleManager.writeRaw] and
 *    collects its decoded frames.  [close] leaves the GATT open so the
 *    receive session can resume.
 */
class RadioToolLink(private val context: Context) {

    private val tag = "RadioToolLink"
    private val manager =
        context.getSystemService(Context.USB_SERVICE) as UsbManager

    private var conn: UsbDeviceConnection? = null
    private var serialPort: UsbSerialPort? = null
    private var endpoints: Endpoints? = null
    private var reader: Thread? = null

    /* BLE transport (non-null while this link owns the bridge). */
    private var ble: BleManager? = null
    private var bleJob: Job? = null
    private val bleScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    @Volatile private var running = false
    private val frames = LinkedBlockingQueue<UvVcpProtocol.Frame>()
    private val parser = UvVcpProtocol.StreamParser()

    /** 0x0514 timestamp; every write command is rejected unless it matches. */
    @Volatile var timestamp: Long = 0L
        private set
    @Volatile var version: String = ""
        private set
    /** "k1" (K1 / K5 V3 fused), "k5" (K5/K6 V1 LBJ) or "k10" / "unknown". */
    @Volatile var firmwareFamily: String = "unknown"
        private set

    val isOpen: Boolean get() = conn != null || ble != null
    val isBle: Boolean get() = ble != null
    val transportLabel: String get() = if (ble != null) "K 头蓝牙 · 38400" else "USB"

    /** BLE round trips are slower than USB; flash commands are much slower. */
    private val cmdTimeout: Int get() = if (ble != null) 6000 else 3000
    private val flashTimeout: Int get() = if (ble != null) 15000 else 5000

    /* ------------------------------ open -------------------------------- */

    private fun startBleCollector(manager: BleManager) {
        bleJob = bleScope.launch {
            manager.frames.collect { f ->
                frames.offer(UvVcpProtocol.Frame(f.cmd, f.body))
            }
        }
    }

    /**
     * K-head BLE bridge: 0x0514 / 0x0515 handshake on the UART port.  The
     * bridge's AE10 baud register was already set by the receive session; the
     * radio latches this timestamp per port, so writes use it from here on.
     */
    suspend fun connectBle(manager: BleManager): String = withContext(Dispatchers.IO) {
        close()
        ble = manager
        frames.clear()
        startBleCollector(manager)

        val ts = System.currentTimeMillis() / 1000L
        timestamp = ts
        val deadline = System.currentTimeMillis() + 8000
        while (System.currentTimeMillis() < deadline) {
            frames.clear()
            write(UvVcpProtocol.makeDevInfo(ts))
            val waitUntil = System.currentTimeMillis() + 1200
            while (System.currentTimeMillis() < waitUntil) {
                val f = frames.poll(50, TimeUnit.MILLISECONDS) ?: continue
                if (f.cmd == UvVcpProtocol.REP_DEV_INFO) {
                    version = UvVcpProtocol.versionOf(f.body)
                    firmwareFamily = detectFamily(version)
                    return@withContext version
                }
            }
        }
        close()
        throw IllegalStateException("电台没有回复 0x0515，请确认蓝牙适配器已连到电台 K 头且电台已开机")
    }

    /** BLE bootloader: the bridge stays up across the radio's reboot; the
     *  bootloader spams 0x0518 and needs no handshake. */
    suspend fun openRawBle(manager: BleManager) = withContext(Dispatchers.IO) {
        close()
        ble = manager
        frames.clear()
        startBleCollector(manager)
        timestamp = System.currentTimeMillis() / 1000L
    }

    /** Opens the pipe without the 0x0514 handshake: the bootloader does not
     *  answer it, it only spams 0x0518 until it gets a 0x0530. */
    suspend fun openRaw(device: UsbDevice) = withContext(Dispatchers.IO) {
        close()
        openPipe(device)
        running = true
        val thread = Thread({ readLoop() }, "RadioToolLink-read")
        thread.isDaemon = true
        reader = thread
        thread.start()
        timestamp = System.currentTimeMillis() / 1000L
    }

    suspend fun connect(device: UsbDevice): String = withContext(Dispatchers.IO) {
        close()
        openPipe(device)
        running = true
        val thread = Thread({ readLoop() }, "RadioToolLink-read")
        thread.isDaemon = true
        reader = thread
        thread.start()

        val ts = System.currentTimeMillis() / 1000L
        timestamp = ts
        frames.clear()
        parser.reset()
        val deadline = System.currentTimeMillis() + 4000
        while (System.currentTimeMillis() < deadline) {
            write(UvVcpProtocol.makeDevInfo(ts))
            val waitUntil = System.currentTimeMillis() + 600
            while (System.currentTimeMillis() < waitUntil) {
                val f = frames.poll(50, TimeUnit.MILLISECONDS) ?: continue
                if (f.cmd == UvVcpProtocol.REP_DEV_INFO) {
                    version = UvVcpProtocol.versionOf(f.body)
                    firmwareFamily = detectFamily(version)
                    return@withContext version
                }
            }
        }
        close()
        throw IllegalStateException("电台没有回复 0x0515，请确认已连接并开机")
    }

    /** Closes the USB pipe or detaches from the BLE bridge (GATT stays up). */
    fun close() {
        bleJob?.cancel()
        bleJob = null
        ble = null
        running = false
        reader?.let {
            try { it.join(300) } catch (_: Exception) { }
        }
        reader = null
        try { serialPort?.takeIf { p -> p.isOpen }?.close() } catch (_: Exception) { }
        serialPort = null
        try { conn?.close() } catch (_: Exception) { }
        conn = null
        endpoints = null
        frames.clear()
    }

    /* ---------------------------- commands ------------------------------ */

    /**
     * One request/reply pair.  Replies that do not match [expect] are dropped
     * (the radio may still push a 0x0741 left over from the receive session).
     */
    private fun request(
        cmd: Int,
        body: ByteArray,
        expect: Int,
        timeoutMs: Int = cmdTimeout
    ): ByteArray? {
        frames.clear()
        write(UvVcpProtocol.pack(cmd, body))
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline) {
            val f = frames.poll(50, TimeUnit.MILLISECONDS) ?: continue
            if (f.cmd == expect) return f.body
        }
        return null
    }

    /** 0x051B/0x051C: [offset u16][len u16][timestamp u32]. */
    fun readEeprom(addr: Int, length: Int): ByteArray {
        val out = ByteArray(length)
        var pos = 0
        while (pos < length) {
            val n = minOf(EEPROM_READ_CHUNK, length - pos)
            val body = ByteArray(8)
            UvVcpProtocol.putU16(body, 0, addr + pos)
            UvVcpProtocol.putU16(body, 2, n)
            UvVcpProtocol.putU32(body, 4, timestamp)
            val reply = request(0x051B, body, 0x051C)
                ?: throw IllegalStateException(
                    "读 EEPROM 0x%04X 超时".format(addr + pos)
                )
            if (reply.size < 4 + n) throw IllegalStateException(
                "读 EEPROM 0x%04X 回包过短".format(addr + pos)
            )
            if (UvVcpProtocol.readU16(reply, 0) != addr + pos) throw IllegalStateException(
                "读 EEPROM 0x%04X 回包地址不符".format(addr + pos)
            )
            reply.copyInto(out, pos, 4, 4 + n)
            pos += n
        }
        return out
    }

    /** 0x051D/0x051E: [offset u16][len u16][commit=1][timestamp u32][data]. */
    fun writeEeprom(addr: Int, data: ByteArray) {
        var pos = 0
        while (pos < data.size) {
            val n = minOf(EEPROM_WRITE_CHUNK, data.size - pos)
            val body = ByteArray(8 + n)
            UvVcpProtocol.putU16(body, 0, addr + pos)
            UvVcpProtocol.putU16(body, 2, n)
            body[3] = 1
            UvVcpProtocol.putU32(body, 4, timestamp)
            data.copyInto(body, 8, pos, pos + n)
            val reply = request(0x051D, body, 0x051E)
                ?: throw IllegalStateException(
                    "写 EEPROM 0x%04X 超时".format(addr + pos)
                )
            if (reply.size < 2 || UvVcpProtocol.readU16(reply, 0) != addr + pos) {
                throw IllegalStateException("写 EEPROM 0x%04X 失败".format(addr + pos))
            }
            pos += n
        }
    }

    /** 0x0738/0x0739: [addr u32][len u16][timestamp u32], 128 B per reply. */
    fun readFlash(addr: Int, length: Int): ByteArray {
        val out = ByteArray(length)
        var pos = 0
        while (pos < length) {
            val n = minOf(FLASH_RAW_CHUNK, length - pos)
            val body = ByteArray(10)
            UvVcpProtocol.putU32(body, 0, (addr + pos).toLong())
            UvVcpProtocol.putU16(body, 4, n)
            UvVcpProtocol.putU32(body, 6, timestamp)
            val reply = request(0x0738, body, 0x0739, flashTimeout)
                ?: throw IllegalStateException("读外置 Flash 0x%06X 超时".format(addr + pos))
            if (reply.size < 7) throw IllegalStateException("读外置 Flash 回包过短")
            val status = reply[6].toInt() and 0xFF
            if (status != 0) throw IllegalStateException(
                "读外置 Flash 0x%06X 被拒绝 (status $status)".format(addr + pos)
            )
            reply.copyInto(out, pos, 7, 7 + n)
            pos += n
        }
        return out
    }

    /** 0x073A/0x073B: erase one 4 KiB sector. */
    fun eraseFlashSector(addr: Int) {
        val body = ByteArray(8)
        UvVcpProtocol.putU32(body, 0, addr.toLong())
        UvVcpProtocol.putU32(body, 4, timestamp)
        val reply = request(0x073A, body, 0x073B, flashTimeout)
            ?: throw IllegalStateException("擦除 0x%06X 超时".format(addr))
        if (reply.size < 5 || (reply[4].toInt() and 0xFF) != 0) {
            throw IllegalStateException("擦除 0x%06X 被拒绝".format(addr))
        }
    }

    /** 0x073C/0x073D: program up to 128 B into an already erased sector. */
    fun writeFlash(addr: Int, data: ByteArray) {
        var pos = 0
        while (pos < data.size) {
            val n = minOf(FLASH_RAW_CHUNK, data.size - pos)
            val body = ByteArray(10 + n)
            UvVcpProtocol.putU32(body, 0, (addr + pos).toLong())
            UvVcpProtocol.putU16(body, 4, n)
            UvVcpProtocol.putU32(body, 6, timestamp)
            data.copyInto(body, 10, pos, pos + n)
            val reply = request(0x073C, body, 0x073D, flashTimeout)
                ?: throw IllegalStateException("写外置 Flash 0x%06X 超时".format(addr + pos))
            if (reply.size < 7 || (reply[6].toInt() and 0xFF) != 0) {
                throw IllegalStateException("写外置 Flash 0x%06X 失败".format(addr + pos))
            }
            pos += n
        }
    }

    /** 0x073E/0x073F: CRC-32 (zlib) of one sector. */
    fun flashCrc32(addr: Int, length: Int): Long {
        val body = ByteArray(12)
        UvVcpProtocol.putU32(body, 0, addr.toLong())
        UvVcpProtocol.putU32(body, 4, length.toLong())
        UvVcpProtocol.putU32(body, 8, timestamp)
        val reply = request(0x073E, body, 0x073F, flashTimeout)
            ?: throw IllegalStateException("CRC 0x%06X 超时".format(addr))
        if (reply.size < 13 || (reply[12].toInt() and 0xFF) != 0) {
            throw IllegalStateException("CRC 0x%06X 失败".format(addr))
        }
        return (reply[8].toLong() and 0xFF) or
            ((reply[9].toLong() and 0xFF) shl 8) or
            ((reply[10].toLong() and 0xFF) shl 16) or
            ((reply[11].toLong() and 0xFF) shl 24)
    }

    /** A bootloader frame: 0x0518 is the announcement, 0x0530 the echo. */
    fun sendRaw(cmd: Int, body: ByteArray) {
        write(UvVcpProtocol.pack(cmd, body))
    }

    /** Waits for one frame type; used while the radio is in its bootloader. */
    fun await(cmd: Int, timeoutMs: Int): UvVcpProtocol.Frame? {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline) {
            val f = frames.poll(50, TimeUnit.MILLISECONDS) ?: continue
            if (f.cmd == cmd) return f
        }
        return null
    }

    fun drainFrames() {
        frames.clear()
    }

    /* ------------------------------ pipe -------------------------------- */

    private fun detectFamily(ver: String): String {
        val v = ver.uppercase()
        return when {
            v.contains("K5LBJ") -> "k5"
            v.startsWith("LBJRADIO") || v.contains("BD8CKF") || v.contains("FUSION") -> "k1"
            v.startsWith("F4HWN") -> "k10"
            else -> "unknown"
        }
    }

    private fun readLoop() {
        val buffer = ByteArray(8192)
        while (running) {
            val n = try {
                val p = serialPort
                if (p != null) {
                    try {
                        p.read(buffer, 200)
                    } catch (e: Exception) {
                        if (e.javaClass.simpleName.contains("Timeout")) 0 else -1
                    }
                } else {
                    val c = conn ?: break
                    val ep = endpoints?.inEp ?: break
                    c.bulkTransfer(ep, buffer, buffer.size, 200)
                }
            } catch (e: Exception) {
                if (!running) break
                Log.w(tag, "read: ${e.message}")
                -1
            }
            if (n > 0) {
                for (f in parser.append(buffer.copyOf(n))) frames.offer(f)
            } else if (n < 0) {
                try { Thread.sleep(30) } catch (_: InterruptedException) { break }
            }
        }
    }

    private fun write(bytes: ByteArray) {
        val bridge = ble
        if (bridge != null) {
            try {
                runBlocking { bridge.writeRaw(bytes) }
            } catch (e: Exception) {
                throw IllegalStateException("蓝牙写入失败：${e.message ?: "适配器已断开"}")
            }
            return
        }
        val p = serialPort
        if (p != null) {
            p.write(bytes, 2000)
            return
        }
        val c = conn ?: throw IllegalStateException("串口未打开")
        val ep = endpoints?.outEp ?: throw IllegalStateException("串口未打开")
        var offset = 0
        while (offset < bytes.size) {
            val n = c.bulkTransfer(ep, bytes, offset, bytes.size - offset, 2000)
            if (n <= 0) throw IllegalStateException("USB 写入失败")
            offset += n
        }
        val packet = ep.maxPacketSize
        if (packet > 0 && bytes.isNotEmpty() && bytes.size % packet == 0) {
            try { c.bulkTransfer(ep, ByteArray(0), 0, 0, 100) } catch (_: Exception) { }
        }
    }

    private fun openPipe(device: UsbDevice) {
        val prober = UsbSerialProber.getDefaultProber()
        val driver = prober.probeDevice(device)
        if (driver != null) {
            val connection = manager.openDevice(device)
                ?: throw IllegalStateException("打开 USB 设备失败")
            val port = driver.ports.firstOrNull()
                ?: throw IllegalStateException("串口设备没有可用端口")
            try {
                port.open(connection)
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
                try { connection.close() } catch (_: Exception) { }
                throw IllegalStateException("打开串口失败：${e.message ?: "被其他 App 占用"}")
            }
            conn = connection
            serialPort = port
            return
        }
        val ends = findEndpoints(device)
            ?: throw IllegalStateException("未找到 CDC 端点")
        val connection = manager.openDevice(device)
            ?: throw IllegalStateException("打开 USB 设备失败")
        var claimed = true
        if (ends.comm != null) claimed = connection.claimInterface(ends.comm, true) && claimed
        if (ends.data != null) claimed = connection.claimInterface(ends.data, true) && claimed
        if (!claimed) {
            try { connection.close() } catch (_: Exception) { }
            throw IllegalStateException("占用 USB 接口失败")
        }
        val baud = if (device.vendorId == RADIO_VID) 115200 else 38400
        setLineCoding(connection, ends.comm?.id ?: 0, baud)
        conn = connection
        endpoints = ends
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

    private companion object {
        const val RADIO_VID = 0x36B7
        const val EEPROM_READ_CHUNK = 64
        const val EEPROM_WRITE_CHUNK = 16
        const val FLASH_RAW_CHUNK = 128
    }
}
