package com.troilus.uvk10rail

import android.content.Context
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import kotlin.math.abs

/**
 * Holds the merged per-train page list and persists it to a small JSON file
 * in app storage.  Merge/filter rules mirror the iOS app's RadioStore.swift
 * and the K1 lbj_dual.c history merge.
 */
class RailRepository(private val context: Context) {

    private val _records = MutableStateFlow<MutableList<RailRecord>>(mutableListOf())
    val records: StateFlow<List<RailRecord>> = _records

    private val _version = MutableStateFlow(0)
    val version: StateFlow<Int> = _version

    private val file get() = File(context.filesDir, "rail_records.json")
    private val tmpFile get() = File(context.filesDir, "rail_records.json.tmp")

    /** Last short page heard, for the display-only borrow of a detail page. */
    private var sessShort: String? = null
    private var sessAt = 0L

    private val saveScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var saveJob: Job? = null

    init {
        load()
        RailDebug.note("载入 ${_records.value.size} 条历史记录")
    }

    /** Military train-number blocks are dropped before a record is built —
     *  the firmware pushes raw pages before its own optional HIDE9 gate. */
    private fun isBlockedTrainNumber(n: Int): Boolean =
        n in 90_001..91_998 || n in 93_001..94_998

    private fun isBlockedRaw(raw: BleProtocol.RailRawRecord): Boolean {
        if (raw.type == 1) {
            val digits = raw.bcd.take(6).filter { it in '0'..'9' }
            val n = digits.toIntOrNull() ?: return false
            return isBlockedTrainNumber(n)
        }
        if (raw.type == 2 && raw.frame.size >= 21) {
            val f = raw.frame
            val n = (f[18].toInt() and 0xFF) or
                    ((f[19].toInt() and 0xFF) shl 8) or
                    ((f[20].toInt() and 0xFF) shl 16)
            return isBlockedTrainNumber(n)
        }
        return false
    }

    fun ingest(
        body: BleProtocol.RailBody,
        transport: String = "",
        cmd: Int = 0x0741,
        push: Boolean = false
    ) {
        RailDebug.onBody(transport, cmd, body, push)
        var changed = false
        for (raw in body.records) {
            if (raw.type == 1 && raw.addr == 1234008u) {
                RailDebug.onRecord("t1 a=1234008 授时页，跳过")
                continue
            }
            if (isBlockedRaw(raw)) {
                RailDebug.onRecord("t${raw.type} 军列号过滤")
                continue
            }
            val rec = when (raw.type) {
                1 -> RailRecord.lbj(raw, rssi = body.rssi, sess = sessShort)
                2 -> RailRecord.tdcs(raw, rssi = body.rssi)
                else -> null
            } ?: continue

            if (rec.kind == RailRecord.Kind.LBJ && rec.hasShort &&
                rec.trainKey.isNotEmpty() && rec.bcd.length >= 15) {
                sessShort = rec.bcd.substring(0, 15)
                sessAt = rec.timeMs
            }

            val half = when {
                rec.hasShort && rec.hasDetail -> "短+详"
                rec.hasShort -> "短"
                rec.hasDetail -> "详"
                else -> "raw"
            }
            val verdict = upsert(rec)
            val desc = if (raw.type == 2) {
                "t2 车次 ${rec.displayTrain} n=${raw.frame.size}"
            } else {
                "t1 a=${rec.address} n=${rec.bcd.length} $half ${rec.displayTrain}"
            }
            RailDebug.onRecord("$desc -> $verdict")
            if (verdict.isNotEmpty()) changed = true
        }
        if (changed) {
            if (_records.value.size > 300) {
                _records.value = _records.value.take(300).toMutableList()
            }
            _version.value = _version.value + 1
            scheduleSave()
        }
    }

    /** True when two pages are close enough to be the two halves of one report. */
    private fun inWindow(a: Long, b: Long): Boolean = abs(a - b) <= 2000L

    /** Priority: the short page that just arrived (the pair is sent back to
     *  back), then the 8-digit registration, then the 6-digit train number.
     *  The registration card can be from an older report, and matching it
     *  first used to file today's detail there while the fresh short page
     *  stayed half-empty - the radio's own screen shows the pair. */
    private fun entryIndex(rec: RailRecord): Int? {
        val list = _records.value
        if (rec.kind == RailRecord.Kind.LBJ) {
            if (rec.hasDetail && !rec.hasShort) {
                val i = list.indexOfFirst { item ->
                    item.kind == RailRecord.Kind.LBJ &&
                    item.hasShort && !item.hasDetail &&
                    inWindow(item.lastShortTime ?: item.timeMs, rec.timeMs)
                }
                if (i >= 0) return i
                /* The short half was already folded into an entry that carries
                 * a detail from an older report (train-number match).  Follow
                 * the short block that just arrived unless the registrations
                 * contradict each other. */
                val recent = list.indexOfFirst { item ->
                    item.kind == RailRecord.Kind.LBJ && item.hasShort &&
                    inWindow(item.lastShortTime ?: item.timeMs, rec.timeMs) &&
                    (item.registration.isEmpty() || rec.registration.isEmpty() ||
                        item.registration == rec.registration)
                }
                if (recent >= 0) return recent
            }
            if (rec.registration.isNotEmpty()) {
                val i = list.indexOfFirst {
                    it.kind == RailRecord.Kind.LBJ && it.registration == rec.registration
                }
                if (i >= 0) return i
            }
            if (rec.trainKey.isNotEmpty()) {
                val i = list.indexOfFirst {
                    it.kind == RailRecord.Kind.LBJ &&
                    it.trainKey.isNotEmpty() && it.trainKey == rec.trainKey
                }
                if (i >= 0) return i
            }
            if (rec.hasShort && !rec.hasDetail) {
                val i = list.indexOfFirst { item ->
                    item.kind == RailRecord.Kind.LBJ &&
                    item.hasDetail && !item.hasShort &&
                    inWindow(rec.timeMs, item.lastDetailTime ?: item.timeMs)
                }
                if (i >= 0) return i
            }
            return null
        }
        val i = list.indexOfFirst { item ->
            item.kind == RailRecord.Kind.TDCS &&
            item.trainClass == rec.trainClass &&
            item.trainNumber == rec.trainNumber &&
            kotlin.math.abs(item.timeMs - rec.timeMs) <= 30_000L
        }
        return if (i >= 0) i else null
    }

    /** Insert or update one train entry.  Returns a short verdict for the log,
     *  or "" when nothing changed. */
    private fun upsert(rec: RailRecord): String {
        val list = _records.value.toMutableList()
        val idx = entryIndex(rec)
        if (idx == null) {
            list.add(0, rec)
            _records.value = list
            return "新卡 ${rec.displayTrain}" + if (rec.quality == 2) "（仅原始码）" else ""
        }

        list[idx].merge(rec)
        val merged = list.removeAt(idx)
        list.add(0, merged)

        /* The registration card was born from a detail page alone (its short
         * half never arrived) and the fresh short page is still unpaired: the
         * radio copies that short block into the same entry and drops the
         * duplicate (lbj_dual.c 1701-1731). */
        if (rec.kind == RailRecord.Kind.LBJ && rec.registration.isNotEmpty() &&
            !merged.hasShort) {
            val sh = list.indexOfFirst { item ->
                item.kind == RailRecord.Kind.LBJ &&
                item !== merged && item.hasShort && !item.hasDetail &&
                inWindow(item.lastShortTime ?: item.timeMs, rec.timeMs)
            }
            if (sh > 0) {
                val shortOnly = list.removeAt(sh)
                merged.merge(shortOnly)
            }
        }
        _records.value = list
        return "并入 ${list[0].displayTrain}"
    }

    fun clear() {
        _records.value = mutableListOf()
        _version.value = _version.value + 1
        sessShort = null
        sessAt = 0L
        scheduleSave()
    }

    /** Remove one card (long-press delete). */
    fun delete(id: String) {
        val list = _records.value.toMutableList()
        if (list.removeAll { it.id == id }) {
            _records.value = list
            _version.value = _version.value + 1
            scheduleSave()
        }
    }

    /** Coalesce bursts: the UI thread no longer writes the whole JSON file on
     *  every page, which used to stall the 5 Hz collect and drop bodies. */
    private fun scheduleSave() {
        val snapshot = _records.value.toList()
        saveJob?.cancel()
        saveJob = saveScope.launch {
            delay(400)
            writeJson(snapshot)
        }
    }

    private fun writeJson(list: List<RailRecord>) {
        try {
            val arr = JSONArray()
            for (r in list) {
                val o = JSONObject()
                o.put("id", r.id); o.put("kind", r.kind.name)
                o.put("timeMs", r.timeMs); o.put("rssi", r.rssi)
                o.put("trainNo", r.trainNo); o.put("direction", r.direction)
                o.put("speed", r.speed); o.put("km", r.km)
                o.put("routeName", r.routeName); o.put("model", r.model)
                o.put("trainKey", r.trainKey); o.put("trainPrefix", r.trainPrefix)
                o.put("trainNumber", r.trainNumber)
                o.put("sessTrainKey", r.sessTrainKey)
                o.put("sessSpeed", r.sessSpeed); o.put("sessKm", r.sessKm)
                o.put("hasShort", r.hasShort); o.put("hasDetail", r.hasDetail)
                o.put("registration", r.registration)
                r.lastShortTime?.let { o.put("lastShortTime", it) }
                r.lastDetailTime?.let { o.put("lastDetailTime", it) }
                val pages = JSONArray()
                for (page in r.rawPages) pages.put(page)
                o.put("rawPages", pages)
                o.put("hits", r.hits)
                o.put("quality", r.quality)
                o.put("address", r.address.toLong()); o.put("funcBits", r.funcBits)
                o.put("bcd", r.bcd)
                r.latitude?.let { o.put("latitude", it) }
                r.longitude?.let { o.put("longitude", it) }
                o.put("trainClass", r.trainClass); o.put("locoType", r.locoType)
                o.put("locoNo", r.locoNo)
                o.put("station", r.station); o.put("stationExt", r.stationExt)
                o.put("section", r.section); o.put("routeCode", r.routeCode)
                o.put("driverExt", r.driverExt)
                o.put("kmValid", r.kmValid); o.put("kmNeg", r.kmNeg); o.put("kmInc", r.kmInc)
                o.put("kmAbs", r.kmAbs)
                o.put("sig", r.sig); o.put("sigType", r.sigType); o.put("crew", r.crew)
                o.put("weight", r.weight); o.put("length10", r.length10); o.put("cars", r.cars)
                o.put("driver", r.driver); o.put("kmPost", r.kmPost); o.put("testFrame", r.testFrame)
                if (r.kind == RailRecord.Kind.TDCS) {
                    val sb = StringBuilder()
                    for (b in r.rawFrame) sb.append("%02X".format(b))
                    o.put("rawFrame", sb.toString())
                }
                arr.put(o)
            }
            tmpFile.writeText(arr.toString())
            if (!tmpFile.renameTo(file)) {
                file.writeText(arr.toString())
                tmpFile.delete()
            }
        } catch (e: Exception) {
            RailDebug.log("DB", "写文件失败：${e.message}")
        }
    }

    private fun load() {
        if (!file.exists()) return
        try {
            val arr = JSONArray(file.readText())
            val list = mutableListOf<RailRecord>()
            for (i in 0 until arr.length()) {
                val o = arr.getJSONObject(i)
                val kind = RailRecord.Kind.valueOf(o.optString("kind", "LBJ"))
                val frameHex = o.optString("rawFrame", "")
                val frame = ByteArray(frameHex.length / 2) { k ->
                    frameHex.substring(k * 2, k * 2 + 2).toInt(16).toByte()
                }
                val pages = mutableListOf<String>()
                o.optJSONArray("rawPages")?.let { ja ->
                    for (k in 0 until ja.length()) pages.add(ja.optString(k))
                }
                val r = RailRecord(
                    id = o.optString("id"), kind = kind,
                    timeMs = o.optLong("timeMs"), rssi = o.optInt("rssi"),
                    trainNo = o.optString("trainNo", "--"),
                    direction = o.optString("direction", "--"),
                    speed = o.optString("speed", "-"), km = o.optString("km", "-"),
                    routeName = o.optString("routeName", ""), model = o.optString("model", "--"),
                    trainKey = o.optString("trainKey", ""),
                    trainPrefix = o.optString("trainPrefix", ""),
                    trainNumber = o.optInt("trainNumber"),
                    sessTrainKey = o.optString("sessTrainKey", ""),
                    sessSpeed = o.optString("sessSpeed", "-"),
                    sessKm = o.optString("sessKm", "-"),
                    hasShort = o.optBoolean("hasShort"),
                    hasDetail = o.optBoolean("hasDetail"),
                    registration = o.optString("registration", ""),
                    lastShortTime = if (o.has("lastShortTime")) o.getLong("lastShortTime") else null,
                    lastDetailTime = if (o.has("lastDetailTime")) o.getLong("lastDetailTime") else null,
                    rawPages = pages,
                    hits = o.optInt("hits", 1),
                    quality = o.optInt("quality", 0),
                    address = o.optLong("address", 0).toUInt(),
                    funcBits = o.optInt("funcBits"), bcd = o.optString("bcd", ""),
                    latitude = if (o.has("latitude")) o.getDouble("latitude") else null,
                    longitude = if (o.has("longitude")) o.getDouble("longitude") else null,
                    trainClass = o.optString("trainClass", ""),
                    locoType = o.optString("locoType", ""), locoNo = o.optInt("locoNo"),
                    station = o.optInt("station"), stationExt = o.optInt("stationExt"),
                    section = o.optInt("section"), routeCode = o.optInt("routeCode"),
                    driverExt = o.optInt("driverExt"),
                    kmValid = o.optBoolean("kmValid"), kmNeg = o.optBoolean("kmNeg"),
                    kmInc = o.optBoolean("kmInc"), kmAbs = o.optInt("kmAbs"),
                    sig = o.optString("sig", "--"), sigType = o.optString("sigType", "--"),
                    crew = o.optString("crew", "--"), weight = o.optInt("weight"),
                    length10 = o.optInt("length10"), cars = o.optInt("cars"),
                    driver = o.optString("driver", "--"), kmPost = o.optString("kmPost", "----"),
                    testFrame = o.optBoolean("testFrame"),
                    rawFrame = frame
                )
                list.add(r)
            }
            _records.value = list.take(300).toMutableList()
        } catch (e: Exception) { /* incompatible cache: start fresh */ }
    }
}
