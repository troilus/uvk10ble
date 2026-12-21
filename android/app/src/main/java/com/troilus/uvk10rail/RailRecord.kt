package com.troilus.uvk10rail

import java.nio.charset.Charset
import java.util.Locale

/**
 * A decoded railway page — port of the iOS app's RailRecord.swift and the
 * railtnc web page's lbj.js / tdcs.js parsers.  The radio hands over raw
 * pages only; all field parsing and short/detail merging happens here.
 */
/**
 * Valid halves of a merged LBJ card (card-model stats: one card counts once,
 * only a clean short half / a complete detail half are used).
 */
data class LbjShortHalf(
    val trainKey: String,
    val trainNumber: Int,
    val speed: String,
    val km: String,
    val direction: String,
    val address: Int,
    val rssi: Int,
    val timeMs: Long
)

data class LbjDetailHalf(
    val model: String,
    val registration: String,
    val routeName: String,
    val prefix: String,
    val latitude: Double,
    val longitude: Double,
    val address: Int,
    val rssi: Int,
    val timeMs: Long
)

data class LbjCardSnap(
    val id: String,
    val timeMs: Long,
    val short: LbjShortHalf?,
    val detail: LbjDetailHalf?,
    val hits: Int
) {
    val rssiMax: Int get() = maxOf(short?.rssi ?: -999, detail?.rssi ?: -999)
    val rssiMin: Int get() = minOf(short?.rssi ?: 999, detail?.rssi ?: 999)
}

data class RailRecord(
    val id: String,
    val kind: Kind,
    /** Card number shown in the list and quoted by the receive log.  Assigned
     *  once by RailRepository when the card is created; merging keeps it. */
    var seq: Int = 0,
    var timeMs: Long = System.currentTimeMillis(),
    var rssi: Int = 0,

    var trainNo: String = "--",
    var direction: String = "--",       // 上行 / 下行 / --
    var speed: String = "-",
    var km: String = "-",
    var routeName: String = "",
    var model: String = "--",

    // Merge keys and short/detail halves
    var trainKey: String = "",          // LBJ 6 digits, TDCS number as string
    var trainPrefix: String = "",       // LBJ decoded prefix, TDCS class letters
    var trainNumber: Int = 0,
    var hasShort: Boolean = false,
    var hasDetail: Boolean = false,
    var registration: String = "",      // 8-digit model + loco number
    var lastShortTime: Long? = null,
    var lastDetailTime: Long? = null,
    var rawPages: MutableList<String> = mutableListOf(),
    /** Receive time of each rawPages entry, same index.  Older files have no
     *  such list; normalizedRawTimes() then falls back to the card time. */
    var rawPageTimes: MutableList<Long> = mutableListOf(),
    /** Address / RSSI / function bits of each rawPages entry, same index.  Old
     *  saved cards have no such lists; lbjCard() then falls back to the merged
     *  fields instead of trusting page data it cannot attribute. */
    var rawPageAddrs: MutableList<Int> = mutableListOf(),
    var rawPageRssis: MutableList<Int> = mutableListOf(),
    var rawPageFuncs: MutableList<Int> = mutableListOf(),
    /** First time this card was heard (TDCS cards keep being overwritten by
     *  newer frames; the card-model time buckets use the first report). */
    var firstTimeMs: Long = 0L,
    var hits: Int = 1,
    /** 0 = report-grade, 1 = low quality, 2 = raw-only (app-side gate). */
    var quality: Int = 0,
    /** Pinned from the long-press menu; survives 清空全部记录. */
    var favorite: Boolean = false,

    /* Short half borrowed from the previous short page.  A detail block has no
     * train number, and the radio's own screen fills the three short rows from
     * the session it kept (lbj_dual.c format(): `sb = own_short ? b : g.sess`).
     * Display only: these must never become a merge key, or two trains heard
     * within the same session would be filed as one. */
    var sessTrainKey: String = "",
    var sessSpeed: String = "-",
    var sessKm: String = "-",

    // LBJ detail
    var address: UInt = 0u,
    var funcBits: Int = 0,
    var bcd: String = "",
    var latitude: Double? = null,
    var longitude: Double? = null,

    // TDCS (all 18 fields of the A-class frame)
    var trainClass: String = "",
    var locoType: String = "",
    var locoNo: Int = 0,
    var station: Int = 0,
    var stationExt: Int = 0,
    var section: Int = 0,
    var routeCode: Int = 0,
    var driverExt: Int = 0,
    var kmValid: Boolean = false,
    var kmNeg: Boolean = false,
    var kmInc: Boolean = false,
    var kmAbs: Int = 0,
    var rawFrame: ByteArray = ByteArray(0),
    var sig: String = "--",
    var sigType: String = "--",
    var crew: String = "--",
    var weight: Int = 0,
    var length10: Int = 0,
    var cars: Int = 0,
    var driver: String = "--",
    var kmPost: String = "----",
    var testFrame: Boolean = false
) {
    enum class Kind { LBJ, TDCS }

    // ---- Derived display values (mirrors RailRecord.swift) ----

    val trainType: String
        get() = when (kind) {
            Kind.LBJ -> RailTrainType.trainType(
                if (trainPrefix.isEmpty()) trainNo else trainPrefix, trainNumber)
            Kind.TDCS -> RailTrainType.trainType(
                if (trainClass.isEmpty()) trainNo else trainClass, trainNumber)
        }

    /** One raw page with the moment it was received. */
    data class RawEntry(val timeMs: Long, val text: String)

    /** Raw BCD blocks for the card footer, oldest first, each with its receive
     *  time.  A 65-char merged page is split into short (first 15) + detail
     *  (last 50); the two halves share the page's own timestamp. */
    val rawEntries: List<RawEntry>
        get() {
            if (rawPages.isEmpty()) return emptyList()
            val times = normalizedRawTimes()
            val out = ArrayList<RawEntry>(rawPages.size + 1)
            for (i in rawPages.indices) {
                val t = times[i]
                val s = rawPages[i]
                if (s.length >= 65) {
                    out.add(RawEntry(t, s.substring(0, 15)))
                    out.add(RawEntry(t, s.substring(s.length - 50)))
                } else {
                    out.add(RawEntry(t, s))
                }
            }
            // Oldest first; stable for pages heard in the same millisecond.
            return out.sortedBy { it.timeMs }
        }

    /** rawPageTimes padded/trimmed to rawPages.size (old JSON has none). */
    fun normalizedRawTimes(): List<Long> {
        if (rawPageTimes.size == rawPages.size) return rawPageTimes
        return rawPages.indices.map { rawPageTimes.getOrNull(it) ?: timeMs }
    }

    /** TNC-style 车次 field: 7-digit zero padding (0000846). */
    val paddedTrainNumber: String
        get() = String.format(Locale.US, "%07d", trainNumber)

    /** D + 0000846 -> D846 (leading zeroes dropped), per the TNC page header.
     *  A detail page with no short half of its own shows the session's train
     *  with a trailing '*' (the card is not that train's, it only borrowed the
     *  short rows for display - lbj_dual.c format(): `sb = own_short ? b : g.sess`). */
    val displayTrain: String
        get() = when (kind) {
            Kind.LBJ -> {
                if (trainKey.isNotEmpty()) {
                    RailTrainType.displayTrain(trainPrefix, trainKey)
                } else if (sessTrainKey.isNotEmpty()) {
                    RailTrainType.displayTrain(trainPrefix, sessTrainKey) + "*"
                } else {
                    trainNo
                }
            }
            Kind.TDCS -> RailTrainType.displayTrain(trainClass, trainNumber.toString())
        }

    /** Speed/km as shown on the card: own short half, else the borrowed one. */
    val shownSpeed: String get() = if (speed != "-") speed else sessSpeed
    val shownKm: String get() = if (km != "-") km else sessKm

    /** A page with no own train number cannot be identified, even when one
     *  half decoded; it is treated as raw-only and hidden by default.  The
     *  borrowed session number is display-only and must not count here. */
    val hasTrainInfo: Boolean get() = trainNumber > 0

    /** Raw-only for display/filtering: the parser gate or a missing number. */
    val isRawOnly: Boolean get() = quality == 2 || !hasTrainInfo

    /**
     * True only when the page decoded completely: no '?' cells, both halves of
     * an LBJ report present (number, loco, position), or a TDCS frame with a
     * real train number, valid kilometre post and known signal/crew codes.
     * Notifications are gated on this so a half-heard page never pops up.
     */
    val isFullyDecoded: Boolean
        get() = when (kind) {
            Kind.LBJ -> quality == 0 && hasShort && hasDetail &&
                bcd.isNotEmpty() && !bcd.contains('?') &&
                trainKey.isNotEmpty() && trainNumber > 0 &&
                registration.isNotEmpty() &&
                latitude != null && longitude != null &&
                shownSpeed != "-" && shownKm != "-"
            Kind.TDCS -> rawFrame.size >= 45 && trainNumber > 0 &&
                !testFrame && kmValid && station > 0 && locoNo > 0 && cars > 0 &&
                trainClass.isNotEmpty() &&
                sig != "--" && sig != "未知" &&
                sigType != "--" && sigType != "未知" &&
                crew != "--"
        }

    /** Stable key for upsert merging (K1 history_merge priority). */
    val mergeKey: String
        get() = when (kind) {
            Kind.LBJ -> when {
                registration.isNotEmpty() -> "lbj-reg-$registration"
                trainKey.isNotEmpty() -> "lbj-trn-$trainKey"
                else -> "lbj-tmp-$id"
            }
            Kind.TDCS -> "tdcs-$trainNumber"
        }

    private fun rebuildTrainNo() {
        trainNo = when (kind) {
            Kind.LBJ -> if (trainKey.isEmpty()) "--" else
                RailTrainType.displayTrain(trainPrefix, trainKey)
            Kind.TDCS -> RailTrainType.displayTrain(trainClass, trainNumber.toString())
        }
    }

    /** Fold a newer page into this record.  Short and detail own disjoint
     *  fields, so each side only writes what it actually carries. */
    fun merge(other: RailRecord) {
        if (other.kind != kind) return
        /* Only the newer page owns the receive time and the RSSI: the load-time
         * TDCS fold merges old duplicates into the newest card, and the older
         * ones must not overwrite the signal reading of the latest frame. */
        if (other.timeMs >= timeMs) {
            timeMs = other.timeMs
            rssi = other.rssi
        }
        val otherFirst = if (other.firstTimeMs > 0L) other.firstTimeMs else other.timeMs
        firstTimeMs = if (firstTimeMs > 0L && otherFirst > 0L) minOf(firstTimeMs, otherFirst)
        else if (firstTimeMs > 0L) firstTimeMs else otherFirst
        hits += other.hits
        quality = maxOf(quality, other.quality)
        if (rawPageTimes.size != rawPages.size) {
            rawPageTimes = normalizedRawTimes().toMutableList()
        }
        val metaOk = rawPageAddrs.size == rawPages.size &&
            rawPageRssis.size == rawPages.size && rawPageFuncs.size == rawPages.size
        val otherMetaOk = other.rawPageAddrs.size == other.rawPages.size &&
            other.rawPageRssis.size == other.rawPages.size &&
            other.rawPageFuncs.size == other.rawPages.size
        if (!metaOk || !otherMetaOk) {
            rawPageAddrs.clear(); rawPageRssis.clear(); rawPageFuncs.clear()
        }
        for ((i, page) in other.rawPages.withIndex()) {
            if (!rawPages.contains(page)) {
                rawPages.add(page)
                rawPageTimes.add(other.rawPageTimes.getOrElse(i) { other.timeMs })
                if (rawPageAddrs.isNotEmpty() || otherMetaOk) {
                    rawPageAddrs.add(other.rawPageAddrs.getOrElse(i) { other.address.toInt() })
                    rawPageRssis.add(other.rawPageRssis.getOrElse(i) { other.rssi })
                    rawPageFuncs.add(other.rawPageFuncs.getOrElse(i) { other.funcBits })
                }
            }
        }
        if (rawPages.size > 20) {
            val drop = rawPages.size - 20
            rawPages = rawPages.subList(drop, rawPages.size).toMutableList()
            rawPageTimes = rawPageTimes.subList(drop, rawPageTimes.size).toMutableList()
            if (rawPageAddrs.size == rawPages.size + drop) {
                rawPageAddrs = rawPageAddrs.subList(drop, rawPageAddrs.size).toMutableList()
            }
            if (rawPageRssis.size == rawPages.size + drop) {
                rawPageRssis = rawPageRssis.subList(drop, rawPageRssis.size).toMutableList()
            }
            if (rawPageFuncs.size == rawPages.size + drop) {
                rawPageFuncs = rawPageFuncs.subList(drop, rawPageFuncs.size).toMutableList()
            }
        }
        if (sessTrainKey.isEmpty() && other.sessTrainKey.isNotEmpty()) {
            sessTrainKey = other.sessTrainKey
            sessSpeed = other.sessSpeed
            sessKm = other.sessKm
        }

        when (kind) {
            Kind.LBJ -> {
                if (other.hasShort) {
                    hasShort = true
                    /* The short half owns the train number, speed and km post,
                     * and a fresh report replaces the ones the entry carried:
                     * the radio copies them unconditionally when it absorbs a
                     * short block (lbj_dual.c 1701-1731), otherwise the card
                     * keeps yesterday's train number forever. */
                    other.lastShortTime?.let {
                        lastShortTime = maxOf(lastShortTime ?: 0L, it)
                    }
                    if (other.trainKey.isNotEmpty()) {
                        trainKey = other.trainKey
                        trainNumber = other.trainNumber
                    }
                    if (other.direction != "--") direction = other.direction
                    if (other.speed != "-") speed = other.speed
                    if (other.km != "-") km = other.km
                    if (other.funcBits != 0) funcBits = other.funcBits
                    if (other.address != 0u) address = other.address
                }
                if (other.hasDetail) {
                    hasDetail = true
                    other.lastDetailTime?.let {
                        lastDetailTime = maxOf(lastDetailTime ?: 0L, it)
                    }
                    if (other.trainPrefix.isNotEmpty()) trainPrefix = other.trainPrefix
                    if (other.registration.isNotEmpty()) registration = other.registration
                    if (other.model != "--") model = other.model
                    if (other.routeName.isNotEmpty()) routeName = other.routeName
                    if (other.latitude != null) latitude = other.latitude
                    if (other.longitude != null) longitude = other.longitude
                    if (other.address != 0u) address = other.address
                }
                rebuildTrainNo()
            }

            Kind.TDCS -> {
                // Newest validated frame wins; all fields come together.
                if (other.timeMs >= timeMs) {
                    speed = other.speed
                    direction = other.direction
                    trainKey = other.trainKey
                    trainNumber = other.trainNumber
                    /* Same train number by definition here; do not let a
                     * frame whose class letters failed to decode blank out a
                     * good prefix (weak signal used to leave just "846"). */
                    if (other.trainClass.isNotEmpty()) trainClass = other.trainClass
                    locoType = other.locoType
                    locoNo = other.locoNo
                    station = other.station
                    stationExt = other.stationExt
                    section = other.section
                    routeCode = other.routeCode
                    driverExt = other.driverExt
                    kmValid = other.kmValid
                    kmNeg = other.kmNeg
                    kmInc = other.kmInc
                    kmAbs = other.kmAbs
                    rawFrame = other.rawFrame.copyOf()
                    sig = other.sig
                    sigType = other.sigType
                    crew = other.crew
                    weight = other.weight
                    length10 = other.length10
                    cars = other.cars
                    driver = other.driver
                    kmPost = other.kmPost
                    testFrame = other.testFrame
                    rebuildTrainNo()
                }
            }
        }
    }

    /**
     * Card-model snapshot: the latest valid short half and the latest valid
     * detail half of this merged LBJ card.  Re-delivered pages and dirty
     * filler pages never reach the stats; a page without per-page metadata
     * (old saved card) falls back to the merged fields.
     */
    fun lbjCard(): LbjCardSnap? {
        if (kind != Kind.LBJ) return null
        var sh: LbjShortHalf? = null
        var de: LbjDetailHalf? = null
        var first = 0L
        val metaOk = rawPages.isNotEmpty() &&
            rawPageAddrs.size == rawPages.size &&
            rawPageRssis.size == rawPages.size &&
            rawPageFuncs.size == rawPages.size
        if (metaOk) {
            val times = normalizedRawTimes()
            for (idx in rawPages.indices) {
                val b = rawPages[idx]
                val addr = rawPageAddrs[idx]
                val rs = rawPageRssis[idx]
                val fn = rawPageFuncs[idx]
                val t = times.getOrElse(idx) { timeMs }
                shortCellsOf(b, addr)?.let { cells ->
                    sh = parseShortHalf(cells, fn, addr, rs, t)
                    if (t > 0L && (first == 0L || t < first)) first = t
                }
                detailCellsOf(b, addr)?.let { cells ->
                    de = parseDetailHalf(cells, addr, rs, t)
                    if (t > 0L && (first == 0L || t < first)) first = t
                }
            }
        } else {
            val sp = speed.trim().toIntOrNull()
            val kv = km.trim().toDoubleOrNull()
            if (hasShort && trainKey.isNotEmpty() && sp != null && kv != null) {
                sh = LbjShortHalf(
                    trainKey, trainNumber, sp.toString(), km, direction,
                    address.toInt(), rssi, timeMs
                )
                first = timeMs
            }
            val lat = latitude
            val lon = longitude
            val regOk = registration.length == 8 && registration.all { it.isDigit() }
            if (hasDetail && regOk && model.isNotEmpty() && model != "--" &&
                routeName.isNotEmpty() && routeOk(routeName) && lat != null && lon != null) {
                de = LbjDetailHalf(
                    model, registration, routeName, trainPrefix, lat, lon,
                    address.toInt(), rssi, timeMs
                )
                if (first == 0L || timeMs < first) first = timeMs
            }
        }
        if (sh == null && de == null) return null
        return LbjCardSnap(id, if (first > 0L) first else timeMs, sh, de, hits)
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

        private val SIG_NAMES = listOf("始发车", "编组站", "出站", "进站", "通过", "预告", "容许")
        private val CREW_NAMES = listOf("本务 货", "本务 客", "补机 货", "补机 客")

        /** 车型全表（收集子进度的「未收集」列表）。 */
        fun modelNames(): List<String> = MODELS.values.distinct()
        fun sigNames(): List<String> = SIG_NAMES
        fun crewNames(): List<String> = CREW_NAMES

        private fun isLbj(a: UInt) = (a - 1233999u) <= 3u
        private fun direction(f: Int) = if (f == 3) "上行" else if (f == 1) "下行" else "--"

        /** Reject garbled / implausible route names ("成都孰]?"); a real name
         *  has at least one Chinese character and only CJK/letters/digits or
         *  common punctuation. */
        private fun routeOk(s: String): Boolean {
            val t = s.trim()
            if (t.isEmpty() || t.length > 12) return false
            var cjk = false
            for (c in t) {
                when {
                    c in '\u4e00'..'\u9fff' -> cjk = true
                    c in 'A'..'Z' || c in 'a'..'z' || c in '0'..'9' -> {}
                    c == '（' || c == '）' || c == '(' || c == ')' ||
                        c == '·' || c == '-' || c == '_' -> {}
                    else -> return false
                }
            }
            return cjk
        }

        private fun cellsDigitsOrSpace(s: CharSequence): Boolean {            var digits = 0
            for (c in s) {
                if (c in '0'..'9') digits++
                else if (c != ' ') return false
            }
            return digits > 0
        }

        /** Valid short half: report address 1233999/1234000 or a 65-char
         *  merged page, no '?', and train/speed/km cells are digits/spaces. */
        private fun shortCellsOf(b: String, addr: Int): List<Char>? {
            if (b.length < 15) return null
            if (!(addr == 1233999 || addr == 1234000 || b.length >= 65)) return null
            val sh = b.substring(0, 15)
            if (sh.contains('?')) return null
            if (!cellsDigitsOrSpace(sh.substring(0, 6)) ||
                !cellsDigitsOrSpace(sh.substring(6, 9)) ||
                !cellsDigitsOrSpace(sh.substring(10, 15))) return null
            return sh.toList()
        }

        /** Valid detail half: report address 1234001/1234002 or a 65-char
         *  merged page, no '?', 8-digit registration with a known model,
         *  a route name and valid lat/lon. */
        private fun detailCellsOf(b: String, addr: Int): List<Char>? {
            if (!(addr == 1234001 || addr == 1234002 || b.length >= 65)) return null
            val d = if (b.length >= 65) b.substring(b.length - DET_NIB) else b
            if (d.length < 47) return null
            if (d.contains('?')) return null
            val reg = d.substring(4, 12)
            if (!reg.all { it.isDigit() }) return null
            val mc = reg.substring(0, 3).toIntOrNull() ?: return null
            if (!MODELS.containsKey(mc)) return null
            val chars = d.toList()
            if (!routeOk(decodeRoute(chars))) return null
            if (dmsToDeg(chars.subList(30, 39), 3, 'E') == null) return null
            if (dmsToDeg(chars.subList(39, 47), 2, 'N') == null) return null
            return chars
        }

        private fun parseShortHalf(
            cells: List<Char>, func: Int, addr: Int, rssi: Int, timeMs: Long
        ): LbjShortHalf {
            val digits = cells.subList(0, 6).filter { it in '0'..'9' }.joinToString("")
            val speed = cells.subList(6, 9).filter { it in '0'..'9' }.joinToString("")
                .toIntOrNull() ?: 0
            val k = cells.subList(10, 15)
            val km = k.take(4).joinToString("") + "." + k[4]
            return LbjShortHalf(
                digits, digits.toIntOrNull() ?: 0, speed.toString(), km,
                direction(func), addr, rssi, timeMs
            )
        }

        private fun parseDetailHalf(
            cells: List<Char>, addr: Int, rssi: Int, timeMs: Long
        ): LbjDetailHalf {
            val reg = cells.subList(4, 12).joinToString("")
            val mc = reg.substring(0, 3).toIntOrNull() ?: 0
            return LbjDetailHalf(
                MODELS[mc] ?: "", reg, decodeRoute(cells), decodePref(cells),
                dmsToDeg(cells.subList(39, 47), 2, 'N') ?: 0.0,
                dmsToDeg(cells.subList(30, 39), 3, 'E') ?: 0.0,
                addr, rssi, timeMs
            )
        }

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

        internal fun decodePref(d: List<Char>): String {
            var p = ""
            for (i in 0..1) {
                val v = (nib(d[i * 2]) shl 4) or nib(d[i * 2 + 1])
                if (v > 0x20 && v < 0x7F) p += v.toChar()
            }
            return p
        }

        /** Route names are GB2312 double-byte cells, so decode as GB18030
         *  (superset of GB2312).  Kept from the Android port; the iOS app
         *  currently falls back to UTF-8 here. */
        private fun decodeRoute(d: List<Char>): String {
            val raw = mutableListOf<Byte>()
            for (m in 0..3) {
                val k = 14 + 4 * m
                if (k + 3 >= d.size) break
                val hi = ((nib(d[k]) shl 4) or nib(d[k + 1])).toByte()
                val lo = ((nib(d[k + 2]) shl 4) or nib(d[k + 3])).toByte()
                if (hi.toInt() == 0 || lo.toInt() == 0) break
                raw.add(hi); raw.add(lo)
            }
            val bytes = mutableListOf<Byte>()
            var i = 0
            while (i < raw.size) {
                val hi = raw[i].toInt() and 0xFF
                val lo = if (i + 1 < raw.size) raw[i + 1].toInt() and 0xFF else 0
                if (hi in 0xA1..0xF7 && lo in 0xA1..0xFE) {
                    i += 2
                    if (hi == 0xA1 && lo == 0xA1) continue
                    bytes.add(hi.toByte()); bytes.add(lo.toByte())
                } else if (hi in 0x20..0x7E) {
                    bytes.add(hi.toByte()); i += 1
                } else {
                    bytes.add(0x3F); i += 2
                }
            }
            return String(bytes.toByteArray(), Charset.forName("GB18030")).trim()
        }

        fun lbj(
            raw: BleProtocol.RailRawRecord,
            rssi: Int = 0,
            nowMs: Long = System.currentTimeMillis(),
            sess: String? = null
        ): RailRecord {
            val chars = raw.bcd.toList()
            val len = chars.size
            val addr = raw.addr
            /* Report classification only for the four report addresses, exactly
             * like the TNC page's isLbj(); the rest of the family (1233980..
             * 1234020) is still forwarded by the radio and kept as raw-only, so
             * it must not vanish silently.  1234008 is the time broadcast. */
            val report = isLbj(addr)
            val merged = report && len >= DET_MERGED
            val detailPage = report && addr >= 1234001u && len >= DET_MIN
            val shortPage = report && addr <= 1234000u && len >= DET_MIN
            val hasDetail = merged || detailPage
            val hasShort = merged || shortPage

            // 65-char merged report: first 15 = short half, last 50 = detail half.
            val shortCells: List<Char> = if (merged) chars.subList(0, 15) else if (hasShort) chars else emptyList()
            val detailCells: List<Char> = if (merged) chars.subList(len - DET_NIB, len) else if (hasDetail) chars else emptyList()
            val pref = if (hasDetail && detailCells.size >= 4) decodePref(detailCells) else ""

            val r = RailRecord(
                id = "lbj-$addr-${raw.functionBits}-${raw.bcd}-$nowMs",
                kind = Kind.LBJ, timeMs = nowMs, rssi = rssi,
                trainNo = "--", direction = direction(raw.functionBits),
                address = addr, funcBits = raw.functionBits, bcd = raw.bcd
            )
            r.hasShort = hasShort
            r.hasDetail = hasDetail
            r.lastShortTime = if (hasShort) nowMs else null
            r.lastDetailTime = if (hasDetail) nowMs else null
            r.rawPages.add(raw.bcd)
            r.rawPageTimes.add(nowMs)
            r.rawPageAddrs.add(addr.toInt())
            r.rawPageRssis.add(rssi)
            r.rawPageFuncs.add(raw.functionBits)
            r.firstTimeMs = nowMs

            // App-side mirror of the firmware report gate: low quality when
            // more than half the cells are '?', raw-only if neither half is
            // present.  A short block with number+speed intact stays grade 0.
            val lost = chars.count { it == '?' }
            val low = 2 * lost > chars.size && !(
                chars.size >= 15 && hasShort && chars.take(9).count { it == '?' } <= 2)
            r.quality = if (hasShort || hasDetail) (if (low) 1 else 0) else 2

            if (hasDetail) {
                val d = detailCells
                r.trainPrefix = pref
                if (d.size >= 30) r.routeName = decodeRoute(d)
                // Longitude is 3+2+1 = 6 digits and latitude 2+2+1 = 5 digits,
                // but dmsToDeg() counts field separators too; hand it the full
                // 9/8-char slices or both fixes silently fail to decode.
                if (d.size >= 47) {
                    r.longitude = dmsToDeg(d.subList(30, 39), 3, 'E')
                    r.latitude = dmsToDeg(d.subList(39, 47), 2, 'N')
                }
                if (d.size >= 12 && bcdpad(d.subList(4, 12), 8)) {
                    r.registration = d.subList(4, 12).joinToString("")
                    r.model = MODELS[digv(d.subList(4, 7), 3)] ?: "--"
                }
            }

            if (hasShort) {
                val sb = shortCells
                /* Only digits are a train number: a "-----" page must leave
                 * trainKey empty, otherwise it looks like a real 车次. */
                val digits = sb.take(6).filter { it in '0'..'9' }.joinToString("")
                if (digits.isNotEmpty()) {
                    r.trainKey = digits
                    r.trainNumber = digits.toIntOrNull() ?: 0
                }
                if (sb.size >= 9 && bcdpad(sb.subList(6, 9), 3)) {
                    r.speed = digv(sb.subList(6, 9), 3).toString()
                }
                if (sb.size >= 15 && bcdpad(sb.subList(10, 15), 5)) {
                    val k = sb.subList(10, 15)
                    r.km = k.take(4).joinToString("") + "." + k[4]
                }
            } else if (hasDetail && sess != null && sess.length >= 15) {
                /* The radio's live page shows the last short block it heard under
                 * a detail that arrived without one (g.sess).  Borrow the three
                 * short rows for display only - trainKey stays empty so this
                 * page can never claim that train for merging. */
                val sb = sess.toList()
                val digits = sb.take(6).filter { it in '0'..'9' }.joinToString("")
                if (digits.isNotEmpty()) r.sessTrainKey = digits
                if (sb.size >= 9 && bcdpad(sb.subList(6, 9), 3)) {
                    r.sessSpeed = digv(sb.subList(6, 9), 3).toString()
                }
                if (sb.size >= 15 && bcdpad(sb.subList(10, 15), 5)) {
                    val k = sb.subList(10, 15)
                    r.sessKm = k.take(4).joinToString("") + "." + k[4]
                }
            }
            r.rebuildTrainNo()
            return r
        }

        fun tdcs(
            raw: BleProtocol.RailRawRecord,
            rssi: Int = 0,
            nowMs: Long = System.currentTimeMillis()
        ): RailRecord? {
            val f = raw.frame
            if (f.size < 45 || (f[0].toInt() and 0xFF) != 0x0C ||
                (f[1].toInt() and 0xFF) != 43 || (f[10].toInt() and 0xFF) != 32) return null
            val p = 11
            val u = { i: Int -> f[i].toInt() and 0xFF }

            val cls = ((p + 3)..(p + 6)).joinToString("") { i ->
                val c = u(i)
                if (c in 0x20..0x7E) c.toChar().toString() else ""
            }.trim()
            val number = u(p + 7) or (u(p + 8) shl 8) or (u(p + 9) shl 16)
            val speed = (u(p + 17) or (u(p + 18) shl 8) or (u(p + 19) shl 16)) and 0x3FF
            val sigIdx = u(p) and 0x0F
            val sigTypeIdx = u(p + 1) and 0x07
            val crewIdx = u(p + 2) and 0x03

            val r = RailRecord(
                id = "tdcs-$number-$nowMs", kind = Kind.TDCS, timeMs = nowMs, rssi = rssi,
                direction = "--", speed = speed.toString(), km = "-"
            )
            r.trainClass = cls
            r.trainNumber = number
            r.trainKey = number.toString()
            val locoCode = u(p + 10)
            r.locoType = "${MODELS[locoCode] ?: String.format(Locale.US, "%02X", locoCode)} ($locoCode)"
            r.locoNo = u(p + 12) or (u(p + 13) shl 8)
            r.weight = u(p + 20) or (u(p + 21) shl 8)
            r.length10 = u(p + 22) or (u(p + 23) shl 8)
            r.cars = u(p + 24)
            r.sig = if (sigIdx < SIG_NAMES.size) SIG_NAMES[sigIdx] else "未知"
            r.sigType = if (sigTypeIdx >= 2 && sigTypeIdx < SIG_NAMES.size) SIG_NAMES[sigTypeIdx] else "未知"
            r.crew = if (crewIdx < CREW_NAMES.size) CREW_NAMES[crewIdx] else "--"
            r.station = u(p + 25)
            r.stationExt = u(p + 26)
            r.section = u(p + 27)
            r.routeCode = u(p + 28)
            r.driver = (u(p + 29) or (u(p + 30) shl 8)).toString()
            r.driverExt = u(p + 31)
            r.testFrame = u(7) == 0xFF && u(8) == 0xFF && u(9) == 0xFF

            // Same format as the TNC page's fmtKm(): -K123+045^ / K123+045v.
            r.kmValid = !(u(p + 14) == 0xFF && u(p + 15) == 0xFF && u(p + 16) == 0xFF)
            r.kmNeg = (u(p + 16) and 0x80) != 0
            r.kmInc = (u(p + 16) and 0x40) != 0
            r.kmAbs = u(p + 14) or (u(p + 15) shl 8) or ((u(p + 16) and 0x3F) shl 16)
            r.kmPost = if (r.kmValid) {
                val km = r.kmAbs / 1000
                val rem = r.kmAbs % 1000
                (if (r.kmNeg) "-" else "") + "K$km+" +
                    String.format(Locale.US, "%03d", rem) + (if (r.kmInc) "^" else "v")
            } else {
                "----"
            }
            r.rawFrame = raw.frame.copyOf()
            r.firstTimeMs = nowMs
            r.rebuildTrainNo()
            return r
        }
    }
}
