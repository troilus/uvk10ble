package com.troilus.uvk10rail

import java.nio.charset.Charset

/*
 * Channel records of the offline RAIL TNC page
 * (_offline/railtnc/js/channel-format.js), ported to Kotlin.
 *
 *   K1 / K5 V3   1024 channels, record 0x000000, name 0x004000 (10 B, GBK),
 *                attribute 0x008000 (2 B per channel)
 *   K5/K6 V1      200 channels, record 0x000000, name 0x0F50 (10 B, ASCII),
 *                attribute 0x0D60 (1 B per channel)
 *
 * Only channels whose attribute band is 0..6 are treated as programmed; an
 * erased MR slot is 0xFF everywhere.
 */

data class RadioChannel(
    val num: Int,
    var rxFreq: Int,
    var txOffset: Int,
    var rxCode: Int,
    var txCode: Int,
    var rxCodeType: Int,
    var txCodeType: Int,
    var modulation: Int,
    var direction: Int,
    var freqReverse: Boolean,
    var bandwidth: Int,
    var outputPower: Int,
    var bcl: Boolean,
    var txLock: Boolean,
    var dtmfDecode: Boolean,
    var pttIdMode: Int,
    var stepSetting: Int,
    var scrambling: Int,
    var name: String,
    var band: Int,
    var compander: Int,
    var attrWord: Int,
    var deleted: Boolean = false,
    var modified: Boolean = false
) {
    fun effectiveRx(): Int = rxFreq
    fun effectiveTx(): Int =
        if (direction == 1) rxFreq + txOffset
        else if (direction == 2) rxFreq - txOffset
        else rxFreq
}

class ChannelModel(val v1: Boolean) {

    val count: Int = if (v1) 200 else 1024
    val recordBase: Int = 0x000000
    val nameBase: Int = if (v1) 0x0F50 else 0x004000
    val attrBase: Int = if (v1) 0x0D60 else 0x008000
    val attrSize: Int = if (v1) 1 else 2
    val recordSize: Int = 16
    val nameBlock: Int = 16
    val nameSize: Int = 10

    val modulations: List<Pair<Int, String>> = if (v1) {
        listOf(0 to "FM", 1 to "AM", 2 to "USB", 3 to "TDC", 4 to "LBJ")
    } else {
        listOf(0 to "FM", 1 to "AM", 2 to "USB", 3 to "BYP", 4 to "RAW", 5 to "LBJ", 6 to "TDC", 7 to "KLW")
    }

    val directions = listOf("OFF", "+", "-")
    val toneTypes = listOf("OFF", "CTCSS", "DCS", "DCS-R")
    val powerNames = listOf("USER", "LOW 1", "LOW 2", "LOW 3", "LOW 4", "LOW 5", "MID", "HIGH")
    val stepNames = listOf(
        "2.5k", "5k", "6.25k", "10k", "12.5k", "25k", "8.33k", "0.01k",
        "0.05k", "0.1k", "0.25k", "0.5k", "1k", "1.25k", "9k", "15k",
        "20k", "30k", "50k", "100k", "125k", "200k", "250k", "500k"
    )

    fun isValid(ch: RadioChannel): Boolean =
        ch.rxFreq != 0 && ch.rxFreq != -1 && ch.band in 0..6

    fun parse(
        num: Int,
        rec: ByteArray,
        name: ByteArray,
        attr: ByteArray
    ): RadioChannel {
        val flags = rec[12].toInt() and 0xFF
        val tone = rec[13].toInt() and 0xFF
        val erased = flags == 0xFF
        val erasedTone = tone == 0xFF
        var mod = (rec[11].toInt() and 0xFF) shr 4
        if (mod >= modulations.size) mod = 0
        var dir = rec[11].toInt() and 0x0F
        if (dir > 2) dir = 0
        var step = rec[14].toInt() and 0xFF
        if (step >= stepNames.size) step = 4
        val band: Int
        val compander: Int
        val attrWord: Int
        if (v1) {
            val a = attr[0].toInt() and 0xFF
            band = a and 7
            compander = (a shr 3) and 3
            attrWord = a
        } else {
            val w = (attr[0].toInt() and 0xFF) or ((attr[1].toInt() and 0xFF) shl 8)
            band = w and 7
            compander = (w shr 3) and 3
            attrWord = w
        }
        return RadioChannel(
            num = num,
            rxFreq = le32(rec, 0),
            txOffset = le32(rec, 4),
            rxCode = rec[8].toInt() and 0xFF,
            txCode = rec[9].toInt() and 0xFF,
            rxCodeType = rec[10].toInt() and 0x0F,
            txCodeType = (rec[10].toInt() and 0xFF) shr 4,
            modulation = mod,
            direction = dir,
            freqReverse = !erased && (flags and 1) != 0,
            bandwidth = if (erased) 0 else (flags shr 1) and 1,
            outputPower = if (erased) 1 else (flags shr 2) and 7,
            bcl = !erased && (flags and 0x20) != 0,
            txLock = if (erased) true else (flags and 0x40) != 0,
            dtmfDecode = !erasedTone && (tone and 1) != 0,
            pttIdMode = if (erasedTone) 0 else (tone shr 1) and 7,
            stepSetting = step,
            scrambling = rec[15].toInt() and 0xFF,
            name = if (v1) decodeAscii(name) else decodeGbk(name),
            band = band,
            compander = compander,
            attrWord = attrWord
        )
    }

    fun buildRecord(ch: RadioChannel): ByteArray {
        val b = ByteArray(recordSize)
        putLe32(b, 0, ch.rxFreq)
        putLe32(b, 4, ch.txOffset)
        b[8] = ch.rxCode.toByte()
        b[9] = ch.txCode.toByte()
        b[10] = (((ch.txCodeType and 0x0F) shl 4) or (ch.rxCodeType and 0x0F)).toByte()
        b[11] = (((ch.modulation and 0x0F) shl 4) or (ch.direction and 0x0F)).toByte()
        b[12] = (
            (if (ch.txLock) 0x40 else 0) or
                (if (ch.bcl) 0x20 else 0) or
                ((ch.outputPower and 7) shl 2) or
                ((ch.bandwidth and 1) shl 1) or
                (if (ch.freqReverse) 1 else 0)
            ).toByte()
        b[13] = (((ch.pttIdMode and 7) shl 1) or (if (ch.dtmfDecode) 1 else 0)).toByte()
        b[14] = (ch.stepSetting and 0xFF).toByte()
        b[15] = (ch.scrambling and 0xFF).toByte()
        return b
    }

    /** Attribute word for this channel, keeping the bits the UI does not own. */
    fun buildAttr(ch: RadioChannel, existing: Int): Int {
        val band = bandFromFrequency(ch.rxFreq)
        return if (v1) {
            val compander = (existing shr 3) and 3
            (band and 7) or
                ((compander and 3) shl 3) or
                (((existing shr 5) and 7) shl 5)
        } else {
            val compander = (existing shr 3) and 3
            val exclude = (existing shr 7) and 1
            val scanlist = (existing shr 8) and 0xFF
            (band and 7) or
                ((compander and 3) shl 3) or
                ((exclude and 1) shl 7) or
                ((scanlist and 0xFF) shl 8)
        }
    }

    fun encodeName(text: String): ByteArray {
        val out = ByteArray(nameBlock)
        var bytes: ByteArray = if (v1) {
            val sb = StringBuilder()
            for (c in text) {
                if (c.code in 0x20..0x7E) sb.append(c)
            }
            sb.toString().toByteArray(Charsets.US_ASCII)
        } else {
            text.toByteArray(Charset.forName("GBK"))
        }
        if (bytes.size > nameSize) bytes = bytes.copyOfRange(0, nameSize)
        bytes.copyInto(out)
        return out
    }

    fun toneLabel(type: Int, code: Int): String {
        if (type == 0 || code >= 0xFF) return "-"
        if (type == 1 && code < CTCSS.size) {
            return "%.1fHz".format(CTCSS[code] / 10.0)
        }
        if (type >= 2 && code < DCS.size) {
            return "D" + Integer.toOctalString(DCS[code]).padStart(3, '0')
        }
        return "?"
    }

    private fun decodeAscii(bytes: ByteArray): String {
        val sb = StringBuilder()
        for (i in 0 until nameSize) {
            val c = bytes[i].toInt() and 0xFF
            if (c == 0) break
            if (c < 0x20 || c > 0x7E) break
            sb.append(c.toChar())
        }
        return sb.toString().trimEnd()
    }

    private fun decodeGbk(bytes: ByteArray): String {
        var end = nameSize
        for (i in 0 until nameSize) {
            if (bytes[i].toInt() == 0) {
                end = i
                break
            }
        }
        return try {
            String(bytes, 0, end, Charset.forName("GBK")).trimEnd()
        } catch (_: Exception) {
            ""
        }
    }

    companion object {
        val CTCSS = intArrayOf(
            670, 693, 719, 744, 770, 797, 825, 854, 885, 915, 948, 974, 1000, 1035,
            1072, 1109, 1148, 1188, 1230, 1273, 1318, 1365, 1413, 1462, 1514, 1567,
            1598, 1622, 1655, 1679, 1713, 1738, 1773, 1799, 1835, 1862, 1899, 1928,
            1966, 1995, 2035, 2065, 2107, 2181, 2257, 2291, 2336, 2418, 2503, 2541
        )
        val DCS = intArrayOf(
            0x0013, 0x0015, 0x0016, 0x0019, 0x001a, 0x001e, 0x0023, 0x0027, 0x0029,
            0x002b, 0x002c, 0x0035, 0x0039, 0x003a, 0x003b, 0x003c, 0x004c, 0x004d,
            0x004e, 0x0052, 0x0055, 0x0059, 0x005a, 0x005c, 0x0063, 0x0065, 0x006a,
            0x006d, 0x006e, 0x0072, 0x0075, 0x007a, 0x007c, 0x0085, 0x008a, 0x0093,
            0x0095, 0x0096, 0x00a3, 0x00a4, 0x00a5, 0x00a6, 0x00a9, 0x00aa, 0x00ad,
            0x00b1, 0x00b3, 0x00b5, 0x00b6, 0x00b9, 0x00bc, 0x00c6, 0x00c9, 0x00cd,
            0x00d5, 0x00d9, 0x00da, 0x00e3, 0x00e6, 0x00e9, 0x00ee, 0x00f4, 0x00f5,
            0x00f9, 0x0109, 0x010a, 0x010b, 0x0113, 0x0119, 0x011a, 0x0125, 0x0126,
            0x012a, 0x012c, 0x012d, 0x0132, 0x0134, 0x0135, 0x0136, 0x0143, 0x0146,
            0x014e, 0x0153, 0x0156, 0x015a, 0x0166, 0x0175, 0x0186, 0x018a, 0x0194,
            0x0197, 0x0199, 0x019a, 0x01ac, 0x01b2, 0x01b4, 0x01c3, 0x01ca, 0x01d3,
            0x01d9, 0x01da, 0x01dc, 0x01e3, 0x01ec
        )

        fun bandFromFrequency(freq: Int): Int = when {
            freq >= 47000000 -> 6
            freq >= 40000000 -> 5
            freq >= 35000000 -> 4
            freq >= 17400000 -> 3
            freq >= 13700000 -> 2
            freq >= 10800000 -> 1
            else -> 0
        }

        fun formatFrequency(freq: Int): String =
            if (freq == 0 || freq == -1) "-" else "%.5f".format(freq / 100000.0)

        fun parseFrequency(text: String): Int? {
            val v = text.replace(',', '.').trim().toDoubleOrNull() ?: return null
            val hz = Math.round(v * 100000).toInt()
            if (hz < 1800000 || hz > 130000000) return null
            return hz
        }

        fun le32(b: ByteArray, off: Int): Int =
            (b[off].toInt() and 0xFF) or
                ((b[off + 1].toInt() and 0xFF) shl 8) or
                ((b[off + 2].toInt() and 0xFF) shl 16) or
                ((b[off + 3].toInt() and 0xFF) shl 24)

        fun putLe32(b: ByteArray, off: Int, v: Int) {
            b[off] = (v and 0xFF).toByte()
            b[off + 1] = ((v shr 8) and 0xFF).toByte()
            b[off + 2] = ((v shr 16) and 0xFF).toByte()
            b[off + 3] = ((v shr 24) and 0xFF).toByte()
        }
    }
}
