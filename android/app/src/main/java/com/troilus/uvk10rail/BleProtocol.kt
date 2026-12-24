package com.troilus.uvk10rail

/**
 * UV-K10 Pro BLE protocol — ported from the iOS app's K10Protocol.swift.
 *
 * Service 0xFF12: write characteristic 0xFFF2, notify 0xFFF3 (the PhyPlus OTA
 * service 5833FF01-... is never touched).
 *
 * Frame on air / over GATT notifications:
 *   AB CD | len(u16 LE) | cmd(u16) | bodylen(u16) | body[len-4] | crc(u16) | DC BA
 * where len = 4 + body.size (padded even by the firmware), crc = CRC-16/0x8408
 * over the [cmd|bodylen|body] block. This app sends plain frames (no XOR),
 * matching the stock/plain BLE dialect.
 */
object BleProtocol {
    const val SERVICE_UUID = "0000ff12-0000-1000-8000-00805f9b34fb"
    const val WRITE_UUID = "0000fff2-0000-1000-8000-00805f9b34fb"
    const val NOTIFY_UUID = "0000fff3-0000-1000-8000-00805f9b34fb"

    const val CMD_HANDSHAKE: Int = 0x02BC      // -> 0x02BD
    const val REP_HANDSHAKE: Int = 0x02BD
    const val CMD_RAIL_POLL: Int = 0x0740      // -> 0x0741
    const val REP_RAIL_POLL: Int = 0x0741
    const val IND_RAIL_PUSH: Int = 0x0744      // unsolicited one record

    val DEFAULT_SESSION_ID: UInt = 0x4B313050u // "K10P"

    /** CRC-16/0x8408: reflected, init 0xFFFF, final inverted. */
    fun crc168408(data: ByteArray, offset: Int = 0, size: Int = data.size - offset): UShort {
        var c = 0xFFFFu
        for (i in offset until offset + size) {
            c = c xor (data[i].toUInt() and 0xFFu)
            repeat(8) {
                c = if ((c and 1u) != 0u) (c shr 1) xor 0x8408u else (c shr 1)
            }
        }
        return (c.inv() and 0xFFFFu).toUShort()
    }

    /** Build a plain request frame. */
    fun packFrame(cmd: Int, body: ByteArray = ByteArray(0)): ByteArray {
        val payload = ByteArray(4 + body.size)
        putU16(payload, 0, cmd.toUShort())
        putU16(payload, 2, body.size.toUShort())
        body.copyInto(payload, 4)
        val crc = crc168408(payload)
        val out = ByteArray(8 + payload.size)
        out[0] = 0xAB.toByte(); out[1] = 0xCD.toByte()
        putU16(out, 2, payload.size.toUShort())
        payload.copyInto(out, 4)
        putU16(out, 4 + payload.size, crc)
        out[6 + payload.size] = 0xDC.toByte()
        out[7 + payload.size] = 0xBA.toByte()
        return out
    }

    /** Handshake with phone position (ddmm.mmmm x 10000 + altitude, optional). */
    fun makeHandshake(
        session: UInt = DEFAULT_SESSION_ID,
        utc: UInt = (System.currentTimeMillis() / 1000L).toUInt(),
        latDeg: Double? = null,
        lonDeg: Double? = null,
        altitudeMeters: Double? = null
    ): ByteArray {
        val body = ByteArray(20)
        putU32(body, 0, session)
        putU32(body, 4, utc)
        if (latDeg != null && lonDeg != null) {
            body[8] = 1
            body[9] = if (latDeg >= 0) 'N'.code.toByte() else 'S'.code.toByte()
            body[10] = if (lonDeg >= 0) 'E'.code.toByte() else 'W'.code.toByte()
            body[11] = 0
            putU32(body, 12, toStockDDMM(kotlin.math.abs(latDeg)))
            putU32(body, 16, toStockDDMM(kotlin.math.abs(lonDeg)))
        }
        return packFrame(CMD_HANDSHAKE, body)
    }

    fun makeRailPoll(): ByteArray = packFrame(CMD_RAIL_POLL)

    private fun toStockDDMM(absDeg: Double): UInt {
        val d = kotlin.math.floor(absDeg)
        val m = (absDeg - d) * 60.0
        return ((d * 1_000_000.0 + m * 10_000.0).toLong()).toUInt()
    }

    // ---- one raw record from a 0x0741/0x0744 body ----
    data class RailRawRecord(
        val type: Int,          // 1 = LBJ, 2 = TDCS
        val addr: UInt,         // LBJ address (0 for TDCS)
        val functionBits: Int,  // LBJ function bits
        val bcd: String,        // LBJ raw BCD characters
        val frame: ByteArray    // TDCS raw 45-byte frame
    )

    data class RailBody(
        val len: Int, val drops: Int, val mode: Int, val rssi: Int,
        val records: List<RailRawRecord>
    )

    /**
     * Parse a 0x0741/0x0744 body: [Len][Drops][Mode][Rssi][records...].
     * Each record: [type][payload len][payload]. All indices relative to body[0]
     * (payload from the stream parser is a fresh byte array, index 0 = start).
     */
    fun parseRailBody(body: ByteArray): RailBody {
        if (body.size < 4) return RailBody(0, 0, 2, 0, emptyList())
        val len = body[0].toInt() and 0xFF
        val drops = body[1].toInt() and 0xFF
        val mode = body[2].toInt() and 0xFF
        val rssi = body[3].toInt() and 0xFF
        val signedRssi = if (rssi >= 128) rssi - 256 else rssi
        val records = mutableListOf<RailRawRecord>()
        var i = 4
        val end = kotlin.math.min(body.size, 4 + len)
        while (i + 2 <= end) {
            val type = body[i].toInt() and 0xFF
            val plen = body[i + 1].toInt() and 0xFF
            if (i + 2 + plen > end) break
            val payload = body.copyOfRange(i + 2, i + 2 + plen)
            if (type == 1 && plen >= 5) {
                val addr = readU32(payload, 0)
                val funBits = payload[4].toInt() and 0xFF
                val bcd = if (payload.size > 5)
                    String(payload.copyOfRange(5, payload.size), Charsets.ISO_8859_1)
                else ""
                records.add(RailRawRecord(1, addr, funBits, bcd, ByteArray(0)))
            } else if (type == 2 && plen >= 45) {
                records.add(RailRawRecord(2, 0u, 0, "", payload.copyOfRange(0, 45)))
            }
            i += 2 + plen
        }
        return RailBody(len, drops, mode, signedRssi, records)
    }

    /** Streaming frame parser with reassembly across GATT notifications. */
    class StreamParser {
        private val buffer = java.io.ByteArrayOutputStream()

        /** Drop a half frame: a new connection must not inherit stale bytes. */
        fun reset() {
            buffer.reset()
        }

        fun append(chunk: ByteArray): List<DecodedFrame> {
            buffer.write(chunk)
            val bytes = buffer.toByteArray()
            buffer.reset()
            val frames = mutableListOf<DecodedFrame>()
            var pos = 0
            while (pos + 1 < bytes.size) {
                if ((bytes[pos].toInt() and 0xFF) != 0xAB || (bytes[pos + 1].toInt() and 0xFF) != 0xCD) {
                    pos++
                    continue
                }
                if (pos + 4 > bytes.size) break
                val payloadLen = readU16(bytes, pos + 2).toInt()
                if (payloadLen < 4 || payloadLen > 512) { pos += 2; continue }
                val total = 8 + payloadLen
                if (pos + total > bytes.size) break // wait for more notifications
                val tail = (pos + total - 2)
                if ((bytes[tail].toInt() and 0xFF) != 0xDC ||
                    (bytes[tail + 1].toInt() and 0xFF) != 0xBA) { pos += 2; continue }
                val payload = bytes.copyOfRange(pos + 4, pos + 4 + payloadLen)
                val cmd = readU16(payload, 0).toInt()
                val bodyLen = readU16(payload, 2).toInt()
                val bodyEnd = kotlin.math.min(payload.size, 4 + bodyLen)
                val body = if (payload.size > 4 && bodyEnd >= 4)
                    payload.copyOfRange(4, bodyEnd) else ByteArray(0)
                frames.add(DecodedFrame(cmd, body, payload))
                pos += total
            }
            // keep trailing bytes that may be a partial header/frame
            if (pos < bytes.size) buffer.write(bytes, pos, bytes.size - pos)
            return frames
        }
    }

    data class DecodedFrame(val cmd: Int, val body: ByteArray, val payload: ByteArray)

    /** 0x02BD body: first 16 bytes are the NUL-terminated firmware version. */
    fun versionOfBody(body: ByteArray): String {
        var end = 0
        while (end < body.size && end < 16 && body[end].toInt() != 0) end++
        return String(body, 0, end, Charsets.US_ASCII).trim()
    }

    // ---- little-endian helpers ----
    fun putU16(b: ByteArray, off: Int, v: UShort) {
        b[off] = (v.toInt() and 0xFF).toByte()
        b[off + 1] = ((v.toInt() shr 8) and 0xFF).toByte()
    }
    fun putU32(b: ByteArray, off: Int, v: UInt) {
        b[off] = (v.toInt() and 0xFF).toByte()
        b[off + 1] = ((v shr 8) and 0xFFu).toInt().toByte()
        b[off + 2] = ((v shr 16) and 0xFFu).toInt().toByte()
        b[off + 3] = ((v shr 24) and 0xFFu).toInt().toByte()
    }
    fun readU16(b: ByteArray, off: Int): UShort =
        (((b[off].toInt() and 0xFF)) or ((b[off + 1].toInt() and 0xFF) shl 8)).toUShort()
    fun readU32(b: ByteArray, off: Int): UInt =
        ((b[off].toLong() and 0xFF) or
         ((b[off + 1].toLong() and 0xFF) shl 8) or
         ((b[off + 2].toLong() and 0xFF) shl 16) or
         ((b[off + 3].toLong() and 0xFF) shl 24)).toUInt()
}
