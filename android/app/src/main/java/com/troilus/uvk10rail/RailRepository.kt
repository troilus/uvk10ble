package com.troilus.uvk10rail

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/** Holds the deduped page list, persists to a small JSON file in app storage. */
class RailRepository(private val context: Context) {

    private val _records = MutableStateFlow<List<RailRecord>>(emptyList())
    val records: StateFlow<List<RailRecord>> = _records

    private val _version = MutableStateFlow(0)
    val version: StateFlow<Int> = _version

    private val seen = HashSet<String>()
    private val file get() = File(context.filesDir, "rail_records.json")

    init { load() }

    fun ingest(body: BleProtocol.RailBody) {
        var added = false
        val list = _records.value.toMutableList()
        for (raw in body.records) {
            val rec = when (raw.type) {
                1 -> RailRecord.lbj(raw, rssi = body.rssi)
                2 -> RailRecord.tdcs(raw, rssi = body.rssi)
                else -> null
            } ?: continue
            if (!seen.add(rec.dedupKey)) continue
            list.add(0, rec)
            added = true
        }
        if (added) {
            val capped = if (list.size > 300) list.take(300) else list
            _records.value = capped
            _version.value = _version.value + 1
            save(capped)
        }
    }

    fun clear() {
        _records.value = emptyList()
        seen.clear()
        _version.value = _version.value + 1
        save(emptyList())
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
                o.put("address", r.address.toLong()); o.put("functionBits", r.functionBits)
                o.put("bcd", r.bcd); o.put("hasDetail", r.hasDetail)
                o.put("registration", r.registration)
                r.latitude?.let { o.put("latitude", it) }
                r.longitude?.let { o.put("longitude", it) }
                o.put("trainClass", r.trainClass); o.put("locoType", r.locoType)
                o.put("locoNo", r.locoNo); o.put("station", r.station); o.put("section", r.section)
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
                val r = RailRecord(
                    id = o.optString("id"), kind = kind,
                    timeMs = o.optLong("timeMs"), rssi = o.optInt("rssi"),
                    trainNo = o.optString("trainNo", "--"),
                    direction = o.optString("direction", "--"),
                    speed = o.optString("speed", "-"), km = o.optString("km", "-"),
                    routeName = o.optString("routeName", ""), model = o.optString("model", "--"),
                    address = o.optLong("address", 0).toUInt(),
                    functionBits = o.optInt("functionBits"), bcd = o.optString("bcd", ""),
                    hasDetail = o.optBoolean("hasDetail"),
                    registration = o.optString("registration", ""),
                    latitude = if (o.has("latitude")) o.getDouble("latitude") else null,
                    longitude = if (o.has("longitude")) o.getDouble("longitude") else null,
                    trainClass = o.optString("trainClass", ""),
                    locoType = o.optString("locoType", ""), locoNo = o.optInt("locoNo"),
                    station = o.optString("station", ""), section = o.optString("section", ""),
                    rawFrame = frame
                )
                if (seen.add(r.dedupKey)) list.add(r)
            }
            _records.value = list.take(300)
        } catch (e: Exception) { /* best effort */ }
    }
}
