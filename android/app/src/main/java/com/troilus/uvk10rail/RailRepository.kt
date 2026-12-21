package com.troilus.uvk10rail

import android.content.Context
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import kotlin.math.abs

/** Cap for ordinary cards; favorites are exempt. */
private const val MAX_PLAIN_RECORDS = 9999

/**
 * One parsed page that changed a card, for the achievements engine.  [record]
 * is the merged card after the upsert, [incoming] is the page that just
 * arrived (its own fields are partial: LBJ short pages carry no model, detail
 * pages carry no speed).  [pageAdded] is false when the exact same raw page
 * was already on the card (a re-delivered poll reply), so repeatable
 * achievements are not counted twice for one page.
 */
data class RailEvent(
    val record: RailRecord,
    val incoming: RailRecord,
    val isNewCard: Boolean,
    val becameComplete: Boolean,
    val pageAdded: Boolean
)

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

    /** Card numbers are assigned once and never reused; the receive log quotes
     *  them ("并入 #12 46105"), so a gap after a delete is expected. */
    private var nextSeq = 1
    private val _lastAdded = MutableStateFlow(0)
    /** seq of the card the list should scroll to and flash (0 = none yet). */
    val lastAdded: StateFlow<Int> = _lastAdded

    /** Cards that just became fully decoded; the notifier decides whether the
     *  operator wants a system notification for them. */
    private val _completeEvents = MutableSharedFlow<RailRecord>(extraBufferCapacity = 16)
    val completeEvents: SharedFlow<RailRecord> = _completeEvents.asSharedFlow()

    /** Every page that changed a card, for the achievements engine. */
    private val _railEvents = MutableSharedFlow<RailEvent>(extraBufferCapacity = 64)
    val railEvents: SharedFlow<RailEvent> = _railEvents.asSharedFlow()

    /** Window in which a detail page may borrow a train number for merging. */
    private val MERGE_TRAIN_MS = 10 * 60 * 1000L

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

            val up = upsert(rec)
            val verdict = up.verdict
            /* What the page itself carried, not the card it was folded into:
             * a detail page has no train number of its own, and printing the
             * borrowed one here is what made two cards look identical. */
            val own = when {
                raw.type == 2 -> "t2 ${rec.displayTrain} ${raw.frame.size}c"
                rec.hasShort && rec.hasDetail -> "短+详 ${rec.trainKey} ${rec.trainPrefix.trim()}"
                rec.hasDetail -> "详 " + rec.trainPrefix.trim().ifEmpty { "无前缀" } +
                    (if (rec.registration.isNotEmpty()) " 车号${rec.registration}" else "")
                rec.hasShort -> "短 ${rec.trainKey} ${rec.speed}km/h ${rec.km}"
                else -> "raw ${rec.bcd.length}c"
            }
            RailDebug.onRecord("$own -> $verdict")
            if (verdict.isNotEmpty()) {
                changed = true
                if (up.record.isFullyDecoded) _completeEvents.tryEmit(up.record)
                _railEvents.tryEmit(
                    RailEvent(
                        record = up.record,
                        incoming = rec,
                        isNewCard = up.isNew,
                        becameComplete = up.record.isFullyDecoded && !up.wasComplete,
                        pageAdded = up.pageAdded
                    )
                )
            }
        }
        if (changed) {
            if (_records.value.size > MAX_PLAIN_RECORDS) {
                /* Keep every favorite and the newest ordinary cards; a
                 * pinned card must not be pushed out by new traffic. */
                var plain = 0
                _records.value = _records.value.filter { r ->
                    r.favorite || plain++ < MAX_PLAIN_RECORDS
                }.toMutableList()
            }
            _version.value = _version.value + 1
            scheduleSave()
        }
    }

    /** True when two pages are close enough to be the two halves of one report. */
    private fun inWindow(a: Long, b: Long, window: Long = 2000L): Boolean =
        abs(a - b) <= window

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
            /* A detail block carries no train number; the radio's live page
             * prints the session's short block under it.  Its history only
             * trusts that borrow for LBJ_MERGE_SECS (2 s), so a detail whose
             * short half was lost used to start a second card with the same
             * number as the one it belonged to.  Let the borrow merge too,
             * but never across disagreeing registrations: if the detail names
             * a different locomotive it is a different train with the same
             * number and must stay separate. */
            if (rec.hasDetail && !rec.hasShort && rec.sessTrainKey.isNotEmpty()) {
                val i = list.indexOfFirst { item ->
                    item.kind == RailRecord.Kind.LBJ &&
                    item.trainKey.isNotEmpty() && item.trainKey == rec.sessTrainKey &&
                    inWindow(item.timeMs, rec.timeMs, MERGE_TRAIN_MS) &&
                    (item.registration.isEmpty() || rec.registration.isEmpty() ||
                        item.registration == rec.registration)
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
        /* TDCS: one card per train number, forever.  The radio sends the same
         * frame every time the train reports, and the old 30-second window
         * plus an exact class match made each report start a new card as soon
         * as the gap grew or one frame's class letters decoded badly.  The
         * card keeps the newest frame (merge() copies the whole record), and
         * a number that failed to decode (0) still starts its own card. */
        if (rec.trainNumber > 0) {
            val i = list.indexOfFirst { item ->
                item.kind == RailRecord.Kind.TDCS &&
                item.trainNumber == rec.trainNumber
            }
            if (i >= 0) return i
        }
        return null
    }

    /** Insert or update one train entry.  The verdict is a short note for the
     *  log ("" when nothing changed); the record is the card that was touched,
     *  so the caller can check whether it is now fully decoded. */
    private data class Upsert(
        val verdict: String,
        val record: RailRecord,
        val isNew: Boolean,
        val wasComplete: Boolean,
        val pageAdded: Boolean
    )

    private fun upsert(rec: RailRecord): Upsert {
        val list = _records.value.toMutableList()
        val idx = entryIndex(rec)
        if (idx == null) {
            rec.seq = nextSeq++
            list.add(0, rec)
            _records.value = list
            _lastAdded.value = rec.seq
            return Upsert(
                "新卡 #${rec.seq} ${rec.displayTrain}" +
                    (if (rec.isRawOnly) "（仅原始码）" else ""),
                rec, true, false, true
            )
        }

        /* Merge into a copy, never in place.  A RailRecord is a mutable data
         * class: mutating the instance already in the published list and then
         * publishing a new ArrayList with that same instance compares equal
         * (ArrayList.equals walks the elements), so MutableStateFlow keeps the
         * old value and Compose never sees the detail half arrive.  A copy is
         * a different instance, and strong skipping cannot skip the card. */
        val old = list[idx]
        val wasComplete = old.isFullyDecoded
        /* A re-delivered raw page (same page already on the card) must not be
         * counted again by the achievements engine.  TDCS pages are not kept
         * in rawPages, so every TDCS frame counts as a fresh page. */
        val pageAdded = rec.kind == RailRecord.Kind.TDCS ||
            rec.rawPages.any { p -> old.rawPages.none { it == p } }
        val updated = old.copy(
            rawPages = old.rawPages.toMutableList(),
            rawPageTimes = old.rawPageTimes.toMutableList(),
            rawPageAddrs = old.rawPageAddrs.toMutableList(),
            rawPageRssis = old.rawPageRssis.toMutableList(),
            rawPageFuncs = old.rawPageFuncs.toMutableList()
        )
        list[idx] = updated
        updated.merge(rec)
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
        return Upsert("并入 #${merged.seq} ${merged.displayTrain}", merged, false, wasComplete, pageAdded)
    }

    /** Older builds filed the same train twice: a detail page whose short half
     *  was lost borrowed the session's train number and started a card of its
     *  own.  Fold those together when the app starts, but only within the same
     *  ten minutes and never across disagreeing registrations. */
    private fun coalesceLoaded(list: MutableList<RailRecord>) {
        var i = 0
        while (i < list.size) {
            val keep = list[i]
            if (keep.kind != RailRecord.Kind.LBJ) { i++; continue }
            val keptTrain = if (keep.trainKey.isNotEmpty()) keep.trainKey else keep.sessTrainKey
            if (keptTrain.isEmpty()) { i++; continue }
            var j = i + 1
            while (j < list.size) {
                val other = list[j]
                val otherTrain = if (other.trainKey.isNotEmpty()) other.trainKey
                    else other.sessTrainKey
                val dup = other.kind == RailRecord.Kind.LBJ &&
                    otherTrain.isNotEmpty() && otherTrain == keptTrain &&
                    inWindow(keep.timeMs, other.timeMs, MERGE_TRAIN_MS) &&
                    (keep.registration.isEmpty() || other.registration.isEmpty() ||
                        keep.registration == other.registration)
                if (dup) {
                    list.removeAt(j)
                    keep.merge(other)
                } else {
                    j++
                }
            }
            i++
        }
        /* Same cleanup for TDCS: older builds started a new card whenever the
         * 30 s window expired, so one train can sit in the list ten times.
         * Keep the newest card of each number and fold the rest into it. */
        val groups = list
            .filter { it.kind == RailRecord.Kind.TDCS && it.trainNumber > 0 }
            .groupBy { it.trainNumber }
        for (group in groups.values) {
            if (group.size < 2) continue
            val keep = group.maxByOrNull { it.timeMs } ?: continue
            for (other in group) {
                if (other === keep) continue
                list.remove(other)
                keep.merge(other)
            }
        }
    }

    fun clear() {
        /* 清空全部记录 keeps pinned cards: they were kept on purpose. */
        _records.value = _records.value.filter { it.favorite }.toMutableList()
        _version.value = _version.value + 1
        sessShort = null
        sessAt = 0L
        scheduleSave()
    }

    /** Long-press menu: pin/unpin a card; favorites survive clear(). */
    fun toggleFavorite(id: String) {
        val list = _records.value.toMutableList()
        val i = list.indexOfFirst { it.id == id }
        if (i < 0) return
        list[i] = list[i].copy(favorite = !list[i].favorite)
        _records.value = list
        _version.value = _version.value + 1
        scheduleSave()
    }

    /** Remove one card from the long-press action menu (after confirmation). */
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
                o.put("seq", r.seq)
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
                val pageTimes = JSONArray()
                for (t in r.normalizedRawTimes()) pageTimes.put(t)
                o.put("rawPageTimes", pageTimes)
                val pageAddrs = JSONArray()
                for (a in r.rawPageAddrs) pageAddrs.put(a)
                o.put("rawPageAddrs", pageAddrs)
                val pageRssis = JSONArray()
                for (v in r.rawPageRssis) pageRssis.put(v)
                o.put("rawPageRssis", pageRssis)
                val pageFuncs = JSONArray()
                for (v in r.rawPageFuncs) pageFuncs.put(v)
                o.put("rawPageFuncs", pageFuncs)
                o.put("firstTimeMs", r.firstTimeMs)
                o.put("hits", r.hits)
                o.put("quality", r.quality)
                o.put("favorite", r.favorite)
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

    /* ------------------------- card records export/import ------------------ */

    data class CardImportResult(
        val lbj: Int,
        val tdcs: Int,
        val records: List<RailRecord>
    )

    fun exportCardsJson(): String {
        val lbj = JSONArray()
        val tdcs = JSONArray()
        for (r in _records.value) {
            if (r.kind == RailRecord.Kind.LBJ) {
                val pages = JSONArray()
                val times = r.normalizedRawTimes()
                for (i in r.rawPages.indices) {
                    val page = JSONObject()
                        .put("bcd", r.rawPages[i])
                        .put("addr", r.rawPageAddrs.getOrNull(i) ?: r.address.toLong())
                        .put("func", r.rawPageFuncs.getOrNull(i) ?: r.funcBits)
                        .put("rssi", r.rawPageRssis.getOrNull(i) ?: r.rssi)
                        .put("time", times.getOrNull(i) ?: r.timeMs)
                    pages.put(page)
                }
                if (pages.length() == 0 && r.bcd.isNotEmpty()) {
                    pages.put(
                        JSONObject().put("bcd", r.bcd)
                            .put("addr", r.address.toLong())
                            .put("func", r.funcBits)
                            .put("rssi", r.rssi)
                            .put("time", r.timeMs)
                    )
                }
                lbj.put(JSONObject().put("hits", r.hits).put("raw", pages))
            } else {
                if (r.rawFrame.size < 45) continue
                val frame = JSONArray()
                for (b in r.rawFrame) frame.put(b.toInt() and 0xFF)
                tdcs.put(
                    JSONObject().put("hits", r.hits)
                        .put("time", r.timeMs)
                        .put("rssi", r.rssi)
                        .put("raw", frame)
                )
            }
        }
        return JSONObject()
            .put("kind", "lbj-cards")
            .put("schema", 1)
            .put("exportedAt", System.currentTimeMillis())
            .put("lbj", lbj)
            .put("tdcs", tdcs)
            .toString(2)
    }

    suspend fun importCardsJson(raw: String): CardImportResult = withContext(Dispatchers.IO) {
        val root = JSONObject(raw)
        if (root.optString("kind") != "lbj-cards") {
            throw IllegalArgumentException("不是卡片数据（需要 lbj-cards JSON）")
        }
        val touched = LinkedHashMap<String, RailRecord>()
        var lbjCount = 0
        var tdcsCount = 0
        val lbjArr = root.optJSONArray("lbj") ?: JSONArray()
        for (i in 0 until lbjArr.length()) {
            val card = lbjArr.optJSONObject(i) ?: continue
            val pages = card.optJSONArray("raw") ?: continue
            val sorted = (0 until pages.length()).mapNotNull { pages.optJSONObject(it) }
                .sortedBy { it.optLong("time", 0L) }
            var touchedOne: RailRecord? = null
            for (p in sorted) {
                val bcd = p.optString("bcd", "")
                if (bcd.isEmpty()) continue
                val ble = BleProtocol.RailRawRecord(
                    type = 1,
                    addr = p.optLong("addr", 0L).toUInt(),
                    functionBits = p.optInt("func", 0),
                    bcd = bcd,
                    frame = ByteArray(0)
                )
                val rec = RailRecord.lbj(
                    ble,
                    rssi = p.optInt("rssi", card.optInt("rssi", 0)),
                    nowMs = p.optLong("time", card.optLong("time", System.currentTimeMillis())),
                    sess = null
                )
                val up = upsert(rec)
                touchedOne = up.record
                touched[up.record.id] = up.record
            }
            touchedOne?.let {
                it.hits = maxOf(it.hits, card.optInt("hits", 1))
            }
            if (touchedOne != null) lbjCount++
        }
        val tdcsArr = root.optJSONArray("tdcs") ?: JSONArray()
        for (i in 0 until tdcsArr.length()) {
            val card = tdcsArr.optJSONObject(i) ?: continue
            val rawFrame = card.optJSONArray("raw") ?: continue
            if (rawFrame.length() < 45) continue
            val frame = ByteArray(rawFrame.length()) { k ->
                (rawFrame.optInt(k, 0) and 0xFF).toByte()
            }
            val ble = BleProtocol.RailRawRecord(
                type = 2, addr = 0u, functionBits = 0, bcd = "", frame = frame
            )
            val rec = RailRecord.tdcs(
                ble,
                rssi = card.optInt("rssi", 0),
                nowMs = card.optLong("time", System.currentTimeMillis())
            ) ?: continue
            val up = upsert(rec)
            up.record.hits = maxOf(up.record.hits, card.optInt("hits", 1))
            touched[up.record.id] = up.record
            tdcsCount++
        }
        CardImportResult(lbjCount, tdcsCount, touched.values.toList())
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
                val pageTimes = mutableListOf<Long>()
                o.optJSONArray("rawPageTimes")?.let { ja ->
                    for (k in 0 until ja.length()) pageTimes.add(ja.optLong(k))
                }
                val pageAddrs = mutableListOf<Int>()
                o.optJSONArray("rawPageAddrs")?.let { ja ->
                    for (k in 0 until ja.length()) pageAddrs.add(ja.optInt(k))
                }
                val pageRssis = mutableListOf<Int>()
                o.optJSONArray("rawPageRssis")?.let { ja ->
                    for (k in 0 until ja.length()) pageRssis.add(ja.optInt(k))
                }
                val pageFuncs = mutableListOf<Int>()
                o.optJSONArray("rawPageFuncs")?.let { ja ->
                    for (k in 0 until ja.length()) pageFuncs.add(ja.optInt(k))
                }
                val r = RailRecord(
                    id = o.optString("id"), kind = kind,
                    seq = o.optInt("seq", 0),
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
                    rawPageTimes = pageTimes,
                    rawPageAddrs = pageAddrs,
                    rawPageRssis = pageRssis,
                    rawPageFuncs = pageFuncs,
                    firstTimeMs = o.optLong("firstTimeMs", 0L),
                    hits = o.optInt("hits", 1),
                    quality = o.optInt("quality", 0),
                    favorite = o.optBoolean("favorite", false),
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
                /* Old builds could store a "-----" page as trainKey.  Keep
                 * only digits so such cards become raw-only instead of
                 * pretending to be a train. */
                if (r.kind == RailRecord.Kind.LBJ) {
                    val own = r.trainKey.filter { it in '0'..'9' }
                    if (own != r.trainKey) {
                        r.trainKey = own
                        r.trainNumber = own.toIntOrNull() ?: 0
                    } else if (r.trainNumber <= 0 && own.isNotEmpty()) {
                        r.trainNumber = own.toIntOrNull() ?: 0
                    }
                    val borrowed = r.sessTrainKey.filter { it in '0'..'9' }
                    if (borrowed != r.sessTrainKey) r.sessTrainKey = borrowed
                }
                list.add(r)
            }
            /* Repair what the old merge rules filed twice, then number the
             * cards that predate the counter (oldest gets the smallest). */
            coalesceLoaded(list)
            var next = (list.maxOfOrNull { it.seq } ?: 0) + 1
            for (i in list.indices.reversed()) {
                if (list[i].seq <= 0) list[i].seq = next++
            }
            nextSeq = next
            var plain = 0
            _records.value = list.filter { r ->
                r.favorite || plain++ < MAX_PLAIN_RECORDS
            }.toMutableList()
        } catch (e: Exception) { /* incompatible cache: start fresh */ }
    }
}
