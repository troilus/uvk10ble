package com.troilus.uvk10rail

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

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

    init { load() }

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

    fun ingest(body: BleProtocol.RailBody) {
        var changed = false
        for (raw in body.records) {
            if (isBlockedRaw(raw)) continue
            val rec = when (raw.type) {
                1 -> RailRecord.lbj(raw, rssi = body.rssi)
                2 -> RailRecord.tdcs(raw, rssi = body.rssi)
                else -> null
            } ?: continue
            if (upsert(rec)) changed = true
        }
        if (changed) {
            if (_records.value.size > 300) {
                _records.value = _records.value.take(300).toMutableList()
            }
            _version.value = _version.value + 1
            save(_records.value)
        }
    }

    /** Priority follows the firmware: 8-digit registration, then 6-digit
     *  train number, then a 2 s window while the other half is still
     *  waiting (TDCS uses the same class+number inside 30 s). */
    private fun entryIndex(rec: RailRecord): Int? {
        val list = _records.value
        if (rec.kind == RailRecord.Kind.LBJ) {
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
            return list.indexOfFirst { item ->
                if (item.kind != RailRecord.Kind.LBJ) return@indexOfFirst false
                if (kotlin.math.abs(item.timeMs - rec.timeMs) > 2000L) return@indexOfFirst false
                if (rec.hasShort && !rec.hasDetail) return@indexOfFirst item.hasDetail && !item.hasShort
                if (rec.hasDetail && !rec.hasShort) return@indexOfFirst item.hasShort && !item.hasDetail
                false
            }.let { if (it >= 0) it else null }
        }
        val i = list.indexOfFirst { item ->
            item.kind == RailRecord.Kind.TDCS &&
            item.trainClass == rec.trainClass &&
            item.trainNumber == rec.trainNumber &&
            kotlin.math.abs(item.timeMs - rec.timeMs) <= 30_000L
        }
        return if (i >= 0) i else null
    }

    /** Insert or update one train entry.  A detail page that learned the
     *  registration also absorbs a short-only entry for the same train. */
    private fun upsert(rec: RailRecord): Boolean {
        // Always publish a new list instance: mutating the old one in place
        // would not emit a StateFlow update to the Compose list.
        val list = _records.value.toMutableList()
        val idx = entryIndex(rec)
        if (idx != null) {
            list[idx].merge(rec)
            val merged = list.removeAt(idx)
            list.add(0, merged)

            if (rec.kind == RailRecord.Kind.LBJ && rec.registration.isNotEmpty()) {
                val absorbed = list[0]
                val rest = mutableListOf<RailRecord>()
                val key = absorbed.trainKey
                for (item in list.drop(1)) {
                    if (item.kind == RailRecord.Kind.LBJ && !item.hasDetail &&
                        item.trainKey.isNotEmpty() && item.trainKey == key
                    ) {
                        absorbed.merge(item)
                    } else {
                        rest.add(item)
                    }
                }
                _records.value = (listOf(absorbed) + rest).toMutableList()
            } else {
                _records.value = list
            }
        } else {
            list.add(0, rec)
            _records.value = list
        }
        return true
    }

    fun clear() {
        _records.value = mutableListOf()
        _version.value = _version.value + 1
        save(emptyList())
    }

    /** Remove one card (long-press delete). */
    fun delete(id: String) {
        val list = _records.value.toMutableList()
        if (list.removeAll { it.id == id }) {
            _records.value = list
            _version.value = _version.value + 1
            save(list)
        }
    }

    private fun save(list: List<RailRecord>) {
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
            file.writeText(arr.toString())
        } catch (e: Exception) { /* best effort */ }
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
