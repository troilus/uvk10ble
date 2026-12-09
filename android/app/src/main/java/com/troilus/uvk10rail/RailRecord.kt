package com.troilus.uvk10rail

import java.nio.charset.Charset

/**
 * A decoded railway page — port of the iOS app's RailRecord.swift and the
 * railtnc web page's lbj.js / tdcs.js parsers. The radio hands over the raw
 * page only; all field parsing happens here.
 */
data class RailRecord(
    val id: String,
    val kind: Kind,
    val timeMs: Long,
    val rssi: Int,
    var trainNo: String = "--",
    var direction: String = "--",       // 上行 / 下行 / --
    var speed: String = "-",
    var km: String = "-",
    var routeName: String = "",
    var model: String = "--",
    var address: UInt = 0u,
    var functionBits: Int = 0,
    var bcd: String = "",
    var hasDetail: Boolean = false,
    var registration: String = "",
    var latitude: Double? = null,
    var longitude: Double? = null,
    // TDCS
    var trainClass: String = "",
    var locoType: String = "",
    var locoNo: Int = 0,
    var station: String = "",
    var section: String = "",
    var rawFrame: ByteArray = ByteArray(0)
) {
    enum class Kind { LBJ, TDCS }

    val dedupKey: String
        get() = when (kind) {
            Kind.LBJ -> "lbj-$address-$functionBits-$bcd"
            Kind.TDCS -> "tdcs-" + rawFrame.joinToString("") { "%02X".format(it) }
        }

    companion object {
        private const val DET_NIB = 50
        private const val DET_MERGED = 65
        private const val DET_MIN = 15

        private val NIB = mapOf(
            '0' to 0, '1' to 1, '2' to 2, '3' to 3, '4' to 4, '5' to 5, '6' to 6, '7' to 7,
            '8' to 8, '9' to 9, '*' to 10, 'U' to 11, ' ' to 12, '-' to 13, ')' to 14, '(' to 15
        )
        private fun nib(c: Char) = NIB[c] ?: 0

        private val MODELS = mapOf(
            1 to "JF", 3 to "QJ", 5 to "JS", 6 to "KD7", 55 to "LJK", 81 to "DF21",
            101 to "DF", 102 to "DF2", 103 to "DF3", 104 to "DF4", 105 to "DF4K", 106 to "DF4C",
            107 to "DF5", 108 to "DF5W", 109 to "DF6", 110 to "DF7", 111 to "DF8", 112 to "DF9",
            113 to "DF10", 114 to "DFH1", 115 to "DFH2", 116 to "DFH3", 117 to "DFH5", 118 to "BJ",
            119 to "BJW", 120 to "ND2", 121 to "ND3", 122 to "ND4", 123 to "ND5", 124 to "NY5",
            125 to "NY6", 126 to "NY7", 127 to "QY", 128 to "DFH21", 129 to "DF7B", 130 to "DF5S",
            131 to "DF7C", 132 to "DF7S", 133 to "GK1", 134 to "GK1F", 135 to "DF4E", 136 to "DF7D",
            137 to "GK1A", 138 to "DF11", 139 to "TA", 140 to "DF10F", 141 to "DF4D", 142 to "DF8B",
            143 to "DF12", 144 to "DF7E", 145 to "NYJ1", 146 to "NZJ1", 147 to "NZJ2", 148 to "DF4DJ",
            149 to "XSG", 150 to "SZ", 151 to "NJ2", 152 to "DF7G", 153 to "NDJ3", 156 to "DF11Z",
            157 to "FXN3D", 158 to "DF11G", 160 to "HXN3", 161 to "HXN5", 162 to "HXN3B", 163 to "HXN5B",
            167 to "FXN3B", 169 to "FXN3C", 170 to "FXN5C", 171 to "FXN3-J", 201 to "8G", 202 to "8K",
            203 to "6G", 204 to "6K", 205 to "SS1", 206 to "SS3", 207 to "SS4", 208 to "SS5",
            209 to "SS6", 210 to "SS3B", 211 to "SS7", 212 to "SS8", 213 to "SS7B", 214 to "SS7C",
            215 to "SS6B", 216 to "SS9", 217 to "SS7D", 218 to "DJXM", 219 to "DJ1", 220 to "DJ2",
            221 to "DJF", 222 to "LJD", 223 to "XFH", 224 to "SS7E", 225 to "SS4G", 226 to "SS3C",
            228 to "TS", 229 to "DJ4HX", 230 to "KTT", 231 to "HXD1", 232 to "HXD2", 233 to "HXD3",
            234 to "HXD1B", 235 to "HXD2B", 236 to "HXD3B", 237 to "HXD1C", 238 to "HXD2C", 239 to "HXD3C",
            240 to "HXD1D", 241 to "HXD2D", 242 to "HXD3D", 243 to "FXD1B", 244 to "FXD2B", 245 to "FXD1",
            246 to "FXD3", 247 to "FXD1-J", 248 to "FXD3-J", 249 to "KZ25TA", 251 to "KZ25TB",
            252 to "HXD1D-J", 254 to "FXD1H", 300 to "XYSZ", 301 to "CRH1", 302 to "CRH2", 303 to "CRH3",
            305 to "CRH5", 306 to "CRH380A", 307 to "CRH380B", 308 to "CRH380C", 309 to "CRH380D",
            310 to "CRH6A", 311 to "CR400AF", 312 to "CR400BF", 313 to "CR300AF", 314 to "CR300BF",
            315 to "CRH2E", 316 to "CRH6F", 330 to "CJ1", 331 to "CJ2", 332 to "CJ3", 333 to "CJ4",
            334 to "CJ5", 335 to "CJ6", 400 to "GCD-1000J", 403 to "GX-160"
        )

        private fun isLbj(a: UInt) = ((a - 1233999u) <= 3u)
        private fun hasDetail(a: UInt, len: Int): Boolean {
            if (!isLbj(a)) return false
            return if (a >= 1234001u) len >= DET_MIN else len >= DET_MERGED
        }
        private fun direction(f: Int) = if (f == 3) "上行" else if (f == 1) "下行" else "--"

        private fun digv(s: List<Char>, n: Int): Int {
            var v = 0
            for (i in 0 until kotlin.math.min(n, s.size)) {
                val c = s[i]
                if (c in '0'..'9') v = v * 10 + (c - '0')
            }
            return v
        }
        private fun bcdpad(s: List<Char>, n: Int): Boolean {
            var any = false
            for (i in 0 until kotlin.math.min(n, s.size)) {
                val c = s[i]
                if (c == ' ') continue
                if (c !in '0'..'9') return false
                any = true
            }
            return any
        }
        private fun dmsToDeg(s: List<Char>, dg: Int, hemi: Char): Double? {
            if (s.size < dg + 6) return null
            for (i in 0 until dg + 6) if (s[i] !in '0'..'9') return null
            if (s[dg] > '5') return null
            if (dg == 3 && s[0] > '1') return null
            val deg = digv(s.subList(0, dg), dg)
            val min = digv(s.subList(dg, dg + 2), 2) + digv(listOf(s[dg + 2]), 1) / 10.0
            var v = deg + min / 60.0
            if (hemi == 'W' || hemi == 'S') v = -v
            return v
        }
        private fun decodePref(d: List<Char>): String {
            var p = ""
            for (i in 0..1) {
                val v = (nib(d[i * 2]) shl 4) or nib(d[i * 2 + 1])
                if (v > 0x20 && v < 0x7F) p += v.toChar()
            }
            return p
        }
        private fun decodeRoute(d: List<Char>): String {
            val raw = mutableListOf<Int>()
            for (m in 0..3) {
                val k = 14 + 4 * m
                if (k + 3 >= d.size) break
                val hi = (nib(d[k]) shl 4) or nib(d[k + 1])
                val lo = (nib(d[k + 2]) shl 4) or nib(d[k + 3])
                if (hi == 0 || lo == 0) break
                raw.add(hi); raw.add(lo)
            }
            val bytes = mutableListOf<Byte>()
            var i = 0
            while (i < raw.size) {
                val hi = raw[i]
                val lo = if (i + 1 < raw.size) raw[i + 1] else 0
                if (hi in 0xA1..0xF7 && lo in 0xA1..0xFE) {
                    i += 2
                    if (hi == 0xA1 && lo == 0xA1) continue
                    bytes.add(hi.toByte()); bytes.add(lo.toByte())
                } else if (hi in 0x20..0x7E) {
                    bytes.add(hi.toByte()); i++
                } else {
                    bytes.add(0x3F); i += 2
                }
            }
            return try {
                String(bytes.toByteArray(), Charset.forName("GB18030")).trim()
            } catch (e: Exception) {
                String(bytes.toByteArray(), Charsets.ISO_8859_1).trim()
            }
        }

        fun lbj(raw: BleProtocol.RailRawRecord, rssi: Int = 0, nowMs: Long = System.currentTimeMillis()): RailRecord {
            val chars = raw.bcd.toList()
            val det = hasDetail(raw.addr, chars.size)
            val merged = det && chars.size >= DET_MERGED
            val start = if (merged) chars.size - DET_NIB else 0
            val d = chars.subList(start, chars.size)
            val pref = if (det && d.size >= 4) decodePref(d) else ""

            val r = RailRecord(
                id = "lbj-${raw.addr}-${raw.functionBits}-${raw.bcd}-$nowMs",
                kind = Kind.LBJ, timeMs = nowMs, rssi = rssi,
                trainNo = "--", direction = direction(raw.functionBits),
                address = raw.addr, functionBits = raw.functionBits,
                bcd = raw.bcd, hasDetail = det
            )
            if (chars.size < 15) return r

            if (det) {
                r.routeName = if (d.size >= 30) decodeRoute(d) else ""
                if (d.size >= 47) {
                    r.longitude = dmsToDeg(d.subList(30, 36), 3, 'E')
                    r.latitude = dmsToDeg(d.subList(39, 45), 2, 'N')
                }
                if (d.size >= 12 && bcdpad(d.subList(4, 12), 8)) {
                    r.registration = d.subList(4, 12).joinToString("")
                    val code = digv(d.subList(4, 7), 3)
                    r.model = MODELS[code] ?: "--"
                }
            }
            val digits = chars.take(6).filter { it != ' ' }.joinToString("")
            if (digits.isNotEmpty()) r.trainNo = pref + digits
            if (chars.size >= 9 && bcdpad(chars.subList(6, 9), 3)) {
                r.speed = digv(chars.subList(6, 9), 3).toString()
            }
            if (chars.size >= 15 && bcdpad(chars.subList(10, 15), 5)) {
                val k = chars.subList(10, 15)
                r.km = k.take(4).joinToString("") + "." + k[4]
            }
            return r
        }

        fun tdcs(raw: BleProtocol.RailRawRecord, rssi: Int = 0, nowMs: Long = System.currentTimeMillis()): RailRecord? {
            val f = raw.frame
            if (f.size < 45 || (f[0].toInt() and 0xFF) != 0x0C ||
                (f[1].toInt() and 0xFF) != 43 || (f[10].toInt() and 0xFF) != 32) return null
            val p = 11
            val cls = (p + 3..p + 6).joinToString("") { i ->
                val c = f[i].toInt() and 0xFF
                if (c in 0x20..0x7E) c.toChar().toString() else ""
            }
            val trainNo = (f[p + 7].toInt() and 0xFF) or
                          ((f[p + 8].toInt() and 0xFF) shl 8) or
                          ((f[p + 9].toInt() and 0xFF) shl 16)
            val locoType = "%02X".format(f[p + 10])
            val locoNo = (f[p + 12].toInt() and 0xFF) or ((f[p + 13].toInt() and 0xFF) shl 8)
            val speed = ((f[p + 17].toInt() and 0xFF) or
                         ((f[p + 18].toInt() and 0xFF) shl 8) or
                         ((f[p + 19].toInt() and 0xFF) shl 16)) and 0x3FF
            val st = f[p + 25].toInt() and 0xFF
            val sec = f[p + 27].toInt() and 0xFF
            return RailRecord(
                id = "tdcs-$trainNo-$nowMs", kind = Kind.TDCS, timeMs = nowMs,
                rssi = rssi,
                trainNo = if (cls.isEmpty()) trainNo.toString() else cls + trainNo,
                trainClass = cls, locoType = locoType, locoNo = locoNo,
                speed = speed.toString(),
                station = if (st in 0x20..0x7E) st.toChar().toString() else "",
                section = if (sec in 0x20..0x7E) sec.toChar().toString() else "",
                rawFrame = raw.frame.copyOf()
            )
        }

    }
}
