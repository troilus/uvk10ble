package com.troilus.uvk10rail

/**
 * UV-K1 / UV-K10 VCP (USB CDC) framing, ported from the RAIL TNC web page's
 * js/vcp.js and the K1 firmware's App/app/uart.c.
 *
 *   AB CD | size u16 LE | XOR(cmd u16 | bodyLen u16 | body | crc16) | DC BA
 *
 * `size` = 4 + body, padded to an even length.  The CRC is CRC-16/0x1021
 * (init 0) over the same block, and the whole block including the CRC is
 * XOR-obfuscated with a fixed 16-byte table.  Replies keep 0xFFFF in the CRC
 * slot, so the footer is what validates them.
 *
 * Commands used here:
 *   0x0514 (4-byte timestamp) -> 0x0515 (16-byte version string)
 *   0x0740 (poll)             -> 0x0741 ([Len][Drops][Mode][Rssi][records])
 */
object UvVcpProtocol {
    const val CMD_DEV_INFO = 0x0514
    const val REP_DEV_INFO = 0x0515
    const val CMD_MONITOR = 0x0740
    const val REP_MONITOR = 0x0741

    private val OBFUS = byteArrayOf(
        0x16, 0x6C, 0x14, 0xE6.toByte(), 0x2E, 0x91.toByte(), 0x0D, 0x40,
        0x21, 0x35, 0xD5.toByte(), 0x40, 0x13, 0x03, 0xE9.toByte(), 0x80.toByte()
    )

    /** CRC-16/0x1021, init 0 — the K1 firmware's CRC_Calculate(). */
    fun crc16(data: ByteArray, offset: Int = 0, size: Int = data.size - offset): Int {
        var crc = 0
        for (i in offset until offset + size) {
            crc = crc xor ((data[i].toInt() and 0xFF) shl 8)
            repeat(8) {
                crc = if ((crc and 0x8000) != 0) {
                    ((crc shl 1) xor 0x1021) and 0xFFFF
                } else {
                    (crc shl 1) and 0xFFFF
                }
            }
        }
        return crc
    }

    /** Build one request frame (XOR + CRC + padding). */
    fun pack(cmd: Int, body: ByteArray = ByteArray(0)): ByteArray {
        val payloadLen = 4 + body.size
        val msgLen = payloadLen + (payloadLen and 1)
        val out = ByteArray(8 + msgLen)
        out[0] = 0xAB.toByte()
        out[1] = 0xCD.toByte()
        putU16(out, 2, msgLen)
        putU16(out, 4, cmd)
        putU16(out, 6, body.size)
        body.copyInto(out, 8)
        putU16(out, 4 + msgLen, crc16(out, 4, msgLen))
        out[6 + msgLen] = 0xDC.toByte()
        out[7 + msgLen] = 0xBA.toByte()
        for (i in 0 until msgLen + 2) {
            out[4 + i] = ((out[4 + i].toInt() and 0xFF) xor
                    (OBFUS[i % 16].toInt() and 0xFF)).toByte()
        }
        return out
    }

    fun makeDevInfo(nowSec: Long = System.currentTimeMillis() / 1000L): ByteArray {
        val body = ByteArray(4)
        putU32(body, 0, nowSec)
        return pack(CMD_DEV_INFO, body)
    }

    fun makeMonitorPoll(): ByteArray = pack(CMD_MONITOR)

    /** First 16 bytes of a 0x0515 body, printable only. */
    fun versionOf(body: ByteArray): String {
        val sb = StringBuilder()
        for (i in 0 until minOf(16, body.size)) {
            val c = body[i].toInt() and 0xFF
            if (c == 0) break
            if (c in 0x20..0x7E) sb.append(c.toChar())
        }
        return sb.toString().trim()
    }

    data class Frame(val cmd: Int, val body: ByteArray)

    /** Streaming reply parser; handles split USB reads and odd body sizes. */
    class StreamParser {
        private val buffer = java.io.ByteArrayOutputStream()

        @Synchronized
        fun append(chunk: ByteArray): List<Frame> {
            if (chunk.isEmpty()) return emptyList()
            buffer.write(chunk)
            val bytes = buffer.toByteArray()
            buffer.reset()
            val frames = ArrayList<Frame>()
            var pos = 0
            while (pos + 4 <= bytes.size) {
                var start = -1
                for (i in pos until bytes.size - 1) {
                    if ((bytes[i].toInt() and 0xFF) == 0xAB &&
                        (bytes[i + 1].toInt() and 0xFF) == 0xCD
                    ) {
                        start = i
                        break
                    }
                }
                if (start < 0) {
                    pos = if ((bytes[bytes.size - 1].toInt() and 0xFF) == 0xAB) {
                        bytes.size - 1
                    } else {
                        bytes.size
                    }
                    break
                }
                pos = start
                if (pos + 4 > bytes.size) break
                val msgLen = readU16(bytes, pos + 2)
                if (msgLen < 4 || msgLen > 512) {
                    RailDebug.onBadFrame("长度字段 $msgLen @$pos")
                    pos += 2
                    continue
                }
                val total = 8 + msgLen
                if (pos + total > bytes.size) break
                if ((bytes[pos + total - 2].toInt() and 0xFF) != 0xDC ||
                    (bytes[pos + total - 1].toInt() and 0xFF) != 0xBA
                ) {
                    /* Byte loss on the wire (the K-head path busy-waits on TXE
                     * and skips a byte on timeout): the length is still the
                     * radio's, the footer has shifted.  Count it and skip the
                     * whole claimed frame instead of rescanning byte by byte,
                     * which would count the same damage dozens of times. */
                    RailDebug.onBadFrame("帧尾不符 @$pos ${hex(bytes, pos, 20)}")
                    pos += total
                    continue
                }
                val decoded = bytes.copyOfRange(pos + 4, pos + 4 + msgLen)
                for (i in decoded.indices) {
                    decoded[i] = ((decoded[i].toInt() and 0xFF) xor
                            (OBFUS[i % 16].toInt() and 0xFF)).toByte()
                }
                val cmd = readU16(decoded, 0)
                val bodyLen = readU16(decoded, 2)
                val available = (decoded.size - 4).coerceAtLeast(0)
                val body = decoded.copyOfRange(4, 4 + minOf(bodyLen, available))
                frames.add(Frame(cmd, body))
                pos += total
            }
            if (pos < bytes.size) buffer.write(bytes, pos, bytes.size - pos)
            return frames
        }

        /** Throw away a half frame: used when the link is re-handshaked. */
        @Synchronized
        fun reset() {
            buffer.reset()
        }

        private fun hex(b: ByteArray, from: Int, n: Int): String {
            val sb = StringBuilder()
            val to = minOf(b.size, from + n)
            for (i in from until to) {
                if (sb.isNotEmpty()) sb.append(' ')
                sb.append("%02X".format(b[i].toInt() and 0xFF))
            }
            return sb.toString()
        }
    }

    fun putU16(b: ByteArray, off: Int, v: Int) {
        b[off] = (v and 0xFF).toByte()
        b[off + 1] = ((v shr 8) and 0xFF).toByte()
    }

    fun putU32(b: ByteArray, off: Int, v: Long) {
        b[off] = (v and 0xFF).toByte()
        b[off + 1] = ((v shr 8) and 0xFF).toByte()
        b[off + 2] = ((v shr 16) and 0xFF).toByte()
        b[off + 3] = ((v shr 24) and 0xFF).toByte()
    }

    fun readU16(b: ByteArray, off: Int): Int =
        (b[off].toInt() and 0xFF) or ((b[off + 1].toInt() and 0xFF) shl 8)
}
