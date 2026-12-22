package com.troilus.uvk10rail

import android.content.Context
import android.util.Base64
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
import java.net.HttpURLConnection
import java.net.URL
import java.time.LocalDate
import java.util.Calendar
import java.util.Locale
import java.util.UUID
import kotlin.math.abs
import kotlin.math.floor

/** One card that contributed to an achievement (shown in its detail view). */
data class Witness(val at: Long, val text: String)

/** Profile shown in Settings and on share cards. */
data class AchievementProfile(val owner: String = "", val name: String = "")

/** One collected item of a collection achievement (sub-progress view). */
data class CollectionItem(val name: String, val count: Int, val firstAt: Long)

/** Sub-progress of a collection achievement: collected + missing + percent. */
data class CollectionInfo(
    val percent: Double,
    val collected: List<CollectionItem>,
    val missing: List<String>
)

/** Immutable snapshot of the persisted achievement progress, for the UI. */
data class AchievementState(
    val owner: String = "",
    val name: String = "",
    val updatedAt: Long = 0L,
    val backfilled: Boolean = false,
    val counters: Map<String, Double> = emptyMap(),
    val sets: Map<String, Set<String>> = emptyMap(),
    val hours: Int = 0,
    val days: Map<String, Int> = emptyMap(),
    val unlocks: Map<String, Long> = emptyMap(),
    /** Per-item hit counts for the collection detail (models / routes). */
    val tallies: Map<String, Map<String, Int>> = emptyMap(),
    /** First time each collected item was heard (same keys as tallies). */
    val tallyFirst: Map<String, Map<String, Long>> = emptyMap(),
    /** How many times each repeatable achievement has been achieved. */
    val hits: Map<String, Int> = emptyMap(),
    /** Cards that triggered each achievement (newest last, capped). */
    val witnesses: Map<String, List<Witness>> = emptyMap()
)

/**
 * Counts everything the radio hears into a small structured stats document
 * (counters + distinct sets + time buckets), evaluates the JSON achievement
 * rules against it and persists unlocks locally.
 *
 * The stats are raw and additive on purpose: a newly added achievement (from
 * a refreshed online list) can unlock immediately from what was already
 * heard, without replaying the record list.  Records are never required to
 * keep the progress - deleting cards or clearing records does not lose it.
 */
class AchievementEngine(
    private val context: Context,
    private val trainRepo: TrainRepository? = null
) {

    private val _state = MutableStateFlow(AchievementState())
    val state: StateFlow<AchievementState> = _state

    /** Owner UUID + user name; only changes on rename / new ID, so the whole
     *  screen does not recompose on every received page. */
    private val _profile = MutableStateFlow(AchievementProfile())
    val profile: StateFlow<AchievementProfile> = _profile

    private val _catalog = MutableStateFlow(AchievementCatalog.EMPTY)
    val catalog: StateFlow<AchievementCatalog> = _catalog

    /** 内置 / 缓存 / 网络 */
    private val _catalogSource = MutableStateFlow("内置")
    val catalogSource: StateFlow<String> = _catalogSource

    /** Fired when an achievement unlocks live (not during backfill/import). */
    private val _unlockEvents = MutableSharedFlow<AchievementDef>(extraBufferCapacity = 16)
    val unlockEvents: SharedFlow<AchievementDef> = _unlockEvents.asSharedFlow()

    private val counters = HashMap<String, Double>()
    private val sets = HashMap<String, MutableSet<String>>()
    private var hours = 0
    private val days = HashMap<String, Int>()
    private val unlocks = LinkedHashMap<String, Long>()
    /** kind -> (item -> times heard); used by the 图鉴明细 sheet. */
    private val tallies = HashMap<String, HashMap<String, Int>>()
    /** kind -> (item -> first time heard). */
    private val tallyFirst = HashMap<String, HashMap<String, Long>>()
    /** achievement id -> 达成次数 (only repeatable achievements get > 1). */
    private val hits = HashMap<String, Int>()
    /** achievement id -> cards that triggered it (oldest first, capped). */
    private val witnesses = HashMap<String, ArrayList<Witness>>()
    private var owner = ""
    private var userName = ""
    private var backfilled = false
    private var updatedAt = 0L
    private var namedDirty = true
    private var routeSanitizePending = false
    /** Timetable data version whose bureau/duration stats were backfilled. */
    private var timetableVersion = ""
    private var timetableBackfilling = false
    /** Card ids already resolved against the timetable (one lookup per card). */
    private val trainResolved = HashSet<String>()
    /** Per merged card: which stats/tallies/hits it already contributed. */
    private val cardStates = HashMap<String, CardState>()
    /** Event time for tally first-seen stamps. */
    private var currentAt = 0L

    private val mainScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val saveScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var saveJob: Job? = null
    private val railCatalog = RailLineCatalog.load(context)

    private val stateFile get() = File(context.filesDir, STATE_FILE)
    private val tmpFile get() = File(context.filesDir, STATE_FILE + ".tmp")
    private val defCacheFile get() = File(context.filesDir, DEF_CACHE_FILE)
    private val prefs get() = context.getSharedPreferences("lbj_companion", Context.MODE_PRIVATE)

    init {
        loadState()
        loadCatalog()
        if (routeSanitizePending) {
            routeSanitizePending = false
            sanitizeRoutes()
            evaluate(notify = false)
        }
        publish()
    }

    /* ----------------------------- definitions ----------------------------- */

    private fun loadCatalog() {
        val bundled = try {
            context.assets.open(ASSET_DEFS).bufferedReader().use {
                AchievementCatalog.parse(it.readText())
            }
        } catch (_: Exception) {
            null
        }
        val cached = try {
            if (defCacheFile.exists()) AchievementCatalog.parse(defCacheFile.readText()) else null
        } catch (_: Exception) {
            null
        }
        val useCached = cached != null && (
            bundled == null || cached.revision > bundled.revision ||
                (cached.revision == bundled.revision &&
                    cached.achievements.size > bundled.achievements.size)
            )
        when {
            useCached -> {
                _catalog.value = cached!!
                _catalogSource.value = "缓存"
            }
            bundled != null -> {
                _catalog.value = bundled
                _catalogSource.value = "内置"
            }
            cached != null -> {
                _catalog.value = cached
                _catalogSource.value = "缓存"
            }
            else -> {
                _catalog.value = fallbackCatalog()
                _catalogSource.value = "内置"
            }
        }
        namedDirty = true
    }

    /**
     * Fetches the online achievement list.  [force] = false skips the request
     * when the last successful check is recent (called when the page opens).
     * Returns a short message for the UI; "" means "nothing to say".
     */
    suspend fun refreshCatalog(force: Boolean = false): String {
        val now = System.currentTimeMillis()
        if (!force) {
            val last = prefs.getLong(KEY_DEF_FETCH_AT, 0L)
            if (last > 0 && now - last < DEF_REFRESH_MS) return ""
        }
        val result: String = withContext(Dispatchers.IO) {
            var conn: HttpURLConnection? = null
            try {
                conn = (URL(DEF_URL + "?t=" + now).openConnection() as HttpURLConnection).apply {
                    connectTimeout = 8000
                    readTimeout = 15000
                    setRequestProperty("User-Agent", "LBJCompanion")
                }
                val code = conn.responseCode
                if (code !in 200..299) "ERR:HTTP $code"
                else conn.inputStream.bufferedReader().use { it.readText() }
            } catch (e: Exception) {
                "ERR:" + (e.message ?: "网络错误")
            } finally {
                conn?.disconnect()
            }
        }
        if (result.startsWith("ERR:")) {
            return "成就列表获取失败：${result.removePrefix("ERR:")}（继续使用当前列表）"
        }
        val parsed = AchievementCatalog.parse(result)
            ?: return "成就列表格式无效（继续使用当前列表）"
        prefs.edit().putLong(KEY_DEF_FETCH_AT, now).apply()
        val cur = _catalog.value
        val same = parsed.revision == cur.revision &&
            parsed.achievements.map { it.id } == cur.achievements.map { it.id } &&
            parsed.namedLocos == cur.namedLocos
        if (same) {
            _catalogSource.value = "网络"
            return "成就列表已是最新（r${cur.revision}，${cur.achievements.size} 项）"
        }
        try {
            defCacheFile.writeText(result)
        } catch (_: Exception) { }
        _catalog.value = parsed
        _catalogSource.value = "网络"
        namedDirty = true
        val newly = evaluate(notify = false)
        publish()
        return "成就列表已更新到 r${parsed.revision}（${parsed.achievements.size} 项）" +
            (if (newly > 0) "，新解锁 $newly 项" else "")
    }

    private fun fallbackCatalog(): AchievementCatalog = AchievementCatalog(
        schema = 1,
        revision = 0,
        updated = "",
        categories = listOf(
            AchievementCategory("lbj", "时刻经由", 1),
            AchievementCategory("tdcs", "车次校核", 2),
            AchievementCategory("special", "特殊时刻", 3)
        ),
        achievements = listOf(
            AchievementDef(
                "lbj_first", "lbj", "初闻汽笛", "收到第一条列车接近预警信息", "🚂",
                "common", false, 10, 1, AchievementRule("count.lbj", ">=", 1.0)
            ),
            AchievementDef(
                "tdcs_first", "tdcs", "首次校核", "收到第一条车次号校核信息", "✅",
                "common", false, 10, 2, AchievementRule("count.tdcs", ">=", 1.0)
            ),
            AchievementDef(
                "special_first", "special", "第一次记录", "收到第一条记录", "🌱",
                "common", false, 5, 3, AchievementRule("count.all", ">=", 1.0)
            )
        )
    )

    /* ------------------------------- events -------------------------------- */

    /** Feed one freshly ingested page (new card or merge into an existing one). */
    fun onEvent(ev: RailEvent) {
        val rec = ev.record
        val snap = if (rec.kind == RailRecord.Kind.LBJ) rec.lbjCard() else null
        if (rec.kind == RailRecord.Kind.LBJ && snap == null) return
        val summary = summaryOf(rec)
        /* The merged card is the unit: re-delivered pages and extra frames can
         * never count twice, because applyCardSnapshot only adds what the card
         * has not contributed yet. */
        applyCardSnapshot(rec, snap, dry = false, summary = summary)
        updatedAt = System.currentTimeMillis()
        evaluate(notify = true, at = if (snap != null) snap.timeMs else rec.timeMs, summary = summary)
        publish()
        scheduleSave()
        resolveTrainInfo(rec)
    }

    /** Feed merged cards that were just imported from another device. */
    fun ingestImportedCards(records: List<RailRecord>) {
        if (records.isEmpty()) return
        for (r in records) {
            val snap = if (r.kind == RailRecord.Kind.LBJ) r.lbjCard() else null
            if (r.kind == RailRecord.Kind.LBJ && snap == null) continue
            val summary = summaryOf(r)
            applyCardSnapshot(r, snap, dry = false, summary = summary)
            evaluate(notify = false, at = snap?.timeMs ?: r.timeMs, summary = summary)
        }
        updatedAt = System.currentTimeMillis()
        publish()
        scheduleSave()
    }

    /** First run after upgrading: fold the records already on disk into stats. */
    fun ensureBackfilled(records: List<RailRecord>) {
        val items = ArrayList<Triple<RailRecord, LbjCardSnap?, Long>>(records.size)
        for (r in records) {
            if (r.kind == RailRecord.Kind.LBJ) {
                val s = r.lbjCard() ?: continue
                items.add(Triple<RailRecord, LbjCardSnap?, Long>(r, s, s.timeMs))
            } else {
                items.add(Triple<RailRecord, LbjCardSnap?, Long>(
                    r, null, if (r.firstTimeMs > 0L) r.firstTimeMs else r.timeMs
                ))
            }
        }
        items.sortBy { it.third }
        if (backfilled) {
            /* Restored cards: mark what the saved stats already contain without
             * changing them, so a later page merging into them only adds deltas. */
            for ((r, s, _) in items) {
                val key = if (r.kind == RailRecord.Kind.LBJ) "lbj:${s!!.id}" else "tdcs:${r.id}"
                if (!cardStates.containsKey(key)) {
                    applyCardSnapshot(r, s, dry = true, summary = summaryOf(r))
                }
                if (timetableVersion.isNotEmpty() && r.trainNumber > 0) trainResolved.add(r.id)
            }
            return
        }
        for ((r, s, _) in items) {
            val summary = summaryOf(r)
            applyCardSnapshot(r, s, dry = false, summary = summary)
            evaluate(notify = false, at = if (s != null) s.timeMs else r.timeMs, summary = summary)
        }
        backfilled = true
        updatedAt = System.currentTimeMillis()
        publish()
        scheduleSave()
        ensureTimetableBackfill(records)
    }

    /* ------------------------- timetable enrichment ------------------------ */

    /** Resolves 局段 / 运行时长 / 全程里程 for one card in the background. */
    private fun resolveTrainInfo(rec: RailRecord) {
        val repo = trainRepo ?: return
        if (rec.trainNumber <= 0) return
        if (repo.status.value.trainCount <= 0) return
        if (!trainResolved.add(rec.id)) return
        val snapshot = rec.copy(
            rawPages = rec.rawPages.toMutableList(),
            rawPageTimes = rec.rawPageTimes.toMutableList()
        )
        mainScope.launch {
            val info = withContext(Dispatchers.IO) {
                try {
                    repo.lookup(snapshot)
                } catch (_: Exception) {
                    null
                }
            }
            if (info != null) {
                applyTrainInfo(snapshot, info)
                evaluate(notify = true, at = snapshot.timeMs, summary = summaryOf(snapshot))
                publish()
                scheduleSave()
            }
        }
    }

    /**
     * Folds the timetable data (bureau, running time, total km, stops) into
     * the stats for existing cards once per timetable data version.  Runs on
     * IO; results are applied on the main thread.
     */
    fun ensureTimetableBackfill(records: List<RailRecord>) {
        val repo = trainRepo ?: return
        val st = repo.status.value
        if (st.trainCount <= 0 || st.version.isEmpty() || st.updating) return
        if (timetableVersion == st.version || timetableBackfilling) return
        val pending = records.filter { it.trainNumber > 0 && !trainResolved.contains(it.id) }
        if (pending.isEmpty()) {
            timetableVersion = st.version
            scheduleSave()
            return
        }
        timetableBackfilling = true
        mainScope.launch {
            val results = withContext(Dispatchers.IO) {
                val out = ArrayList<Pair<RailRecord, TrainInfo>>()
                for (r in pending) {
                    val info = try {
                        repo.lookup(r)
                    } catch (_: Exception) {
                        null
                    }
                    if (info != null) out.add(r to info)
                }
                out
            }
            for (r in pending) trainResolved.add(r.id)
            for ((r, info) in results) applyTrainInfo(r, info)
            timetableVersion = st.version
            timetableBackfilling = false
            evaluate(notify = false)
            publish()
            scheduleSave()
        }
    }

    private fun applyTrainInfo(rec: RailRecord, info: TrainInfo) {
        val at = rec.timeMs
        val bureau = info.bureau.trim()
        if (bureau.isNotEmpty()) {
            setsAdd("bureaus", bureau)
            tally("bureaus", bureau, at)
            val group = bureauGroup(bureau)
            if (group.isNotEmpty()) {
                setsAdd("bureauGroups", group)
                tally("bureauGroups", group, at)
            }
        }
        val run = runningMinutes(info)
        if (run != null && run > 0) {
            maxCounter("time.runMax", run.toDouble())
            minCounter("time.runMin", run.toDouble())
        }
        if (info.totalKm > 0) maxCounter("time.totalKmMax", info.totalKm.toDouble())
        if (info.stops.isNotEmpty()) maxCounter("time.stopsMax", info.stops.size.toDouble())
        val tm = info.model.trim()
        if (tm.isNotEmpty()) {
            setsAdd("trainModels", tm)
            tally("trainModels", tm, at)
        }
        /* 时刻表车站：TDCS 帧里的车站只是数字代码（没有站名），所以车站收集
         * 走时刻表 + 当前公里标：按线路/公里标定位列车前后各 1 个车站。
         * 时刻表区间线路仍按整条交路收集。 */
        val curKm = currentKmOf(rec)
        if (curKm != null && info.stops.isNotEmpty()) {
            for (name in adjacentStations(info, rec, curKm)) {
                setsAdd("stations", name)
                tally("stations", name, at)
            }
        }
        /* 时刻表线路只进 ttLines，不进用户看到的「线路」收集，也不匹配
         * 线路图鉴；否则没收到过的线路（如广珠城际线）也会出现并重复累计。 */
        val timetableLines = LinkedHashSet<String>()
        for (s in info.stops) {
            val line = s.line.trim()
            if (line.isEmpty()) continue
            for (part in line.split('/')) {
                val nm = part.trim()
                if (nm.isNotEmpty()) timetableLines.add(nm)
            }
        }
        for (nm in timetableLines) {
            setsAdd("ttLines", nm)
            tally("ttLines", nm, at)
        }
    }

    /** 卡片当前的公里标读数（km）：LBJ 公里标 / TDCS 公里标（米转千米）。 */
    private fun currentKmOf(rec: RailRecord): Double? {
        return when (rec.kind) {
            RailRecord.Kind.LBJ -> rec.shownKm.trim().toDoubleOrNull()
            RailRecord.Kind.TDCS -> if (rec.kmValid) rec.kmAbs / 1000.0 else null
        }
    }

    /** 按线路 + 公里标找列车前后各 1 站：同线路区间优先，不够 2 站时退回全线。 */
    private fun adjacentStations(info: TrainInfo, rec: RailRecord, km: Double): List<String> {
        val all = info.stops
        if (all.isEmpty()) return emptyList()
        var stops = all
        val route = if (rec.kind == RailRecord.Kind.LBJ) rec.routeName else ""
        if (route.isNotEmpty()) {
            val r = normLine(route)
            val onLine = all.filter { s ->
                s.line.split('/').any { part ->
                    val pl = normLine(part)
                    pl.isNotEmpty() && (pl == r || pl.startsWith(r) || r.startsWith(pl))
                }
            }
            if (onLine.size >= 2) stops = onLine
        }
        var prev: TrainStop? = null
        var next: TrainStop? = null
        for (s in stops) {
            if (s.km <= km) prev = s
            else {
                next = s
                break
            }
        }
        val out = ArrayList<String>(2)
        val pn = prev?.name?.trim().orEmpty()
        if (pn.isNotEmpty() && pn != "?") out.add(pn)
        val nn = next?.name?.trim().orEmpty()
        if (nn.isNotEmpty() && nn != "?" && nn != pn) out.add(nn)
        return out
    }

    private fun normLine(s: String): String {
        var t = s.trim().replace(" ", "").replace("　", "")
        while (t.endsWith("线")) t = t.dropLast(1)
        t = t.replace("高铁", "高速")
        return t
    }

    /** 局段 → 铁路局集团，如 京局丰段 → 京局、广铁广段 → 广铁、青藏宁段 → 青藏。 */
    private fun bureauGroup(bureau: String): String {
        if (bureau.startsWith("广铁")) return "广铁"
        if (bureau.startsWith("青藏")) return "青藏"
        val i = bureau.indexOf('局')
        if (i in 0..3) return bureau.substring(0, i + 1)
        return if (bureau.length >= 2) bureau.substring(0, 2) else bureau
    }

    /** 全程运行时长（分钟）：始发站发车 → 终到站到达，跨日已含在分钟数里。 */
    private fun runningMinutes(info: TrainInfo): Int? {
        val stops = info.stops
        if (stops.size < 2) return null
        val first = stops.first()
        val last = stops.last()
        val dep = first.dep ?: first.arr ?: return null
        val arr = last.arr ?: last.dep ?: return null
        val mins = arr - dep
        return if (mins > 0) mins else null
    }

    /* ------------------------------ witnesses ------------------------------ */

    /** Short card description stored with each achievement witness. */
    private fun summaryOf(rec: RailRecord): String {
        val sb = StringBuilder(if (rec.kind == RailRecord.Kind.LBJ) "LBJ · " else "TDCS · ")
        val train = rec.displayTrain
        if (train.isNotEmpty() && train != "--") sb.append(train)
        val tt = rec.trainType
        if (tt.isNotEmpty()) {
            if (sb.isNotEmpty()) sb.append(' ')
            sb.append(tt)
        }
        if (rec.kind == RailRecord.Kind.LBJ) {
            val model = if (rec.model.isNotEmpty() && rec.model != "--") rec.model else ""
            val loco = regLocoNo(rec)
            val mv = (model + " " + (if (loco > 0) loco.toString() else "")).trim()
            if (mv.isNotEmpty()) {
                if (sb.isNotEmpty()) sb.append(" · ")
                sb.append(mv)
            }
            if (rec.routeName.isNotEmpty()) sb.append(" · ").append(rec.routeName)
            val sp = rec.shownSpeed
            if (sp.isNotEmpty() && sp != "-") sb.append(" · ").append(sp).append("km/h")
            val km = rec.shownKm
            if (km.isNotEmpty() && km != "-") sb.append(" · K").append(km)
        } else {
            val base = if (rec.locoType.isNotEmpty() && rec.locoType != "--") {
                rec.locoType.substringBefore(" (").trim()
            } else ""
            val mv = (base + " " + (if (rec.locoNo > 0) rec.locoNo.toString() else "")).trim()
            if (mv.isNotEmpty()) {
                if (sb.isNotEmpty()) sb.append(" · ")
                sb.append(mv)
            }
            if (rec.kmValid) sb.append(" · ").append(rec.kmPost)
            if (rec.weight > 0) sb.append(" · ").append(rec.weight).append("t")
            if (rec.cars > 0) sb.append(" · ").append(rec.cars).append("辆")
            if (rec.sig != "--" && rec.sig != "未知") sb.append(" · ").append(rec.sig)
        }
        if (sb.isEmpty()) sb.append(if (rec.kind == RailRecord.Kind.LBJ) "接近预警" else "车次校核")
        return if (sb.length > 84) sb.substring(0, 84) else sb.toString()
    }

    private fun addWitness(id: String, at: Long, text: String) {
        if (text.isEmpty()) return
        val list = witnesses.getOrPut(id) { ArrayList() }
        list.add(Witness(at, text))
        while (list.size > MAX_WITNESSES) list.removeAt(0)
    }

    /** Cards that triggered an achievement (oldest first, at most 12). */
    fun witnessesOf(id: String): List<Witness> = witnesses[id]?.toList() ?: emptyList()

    /* ----------------------------- user profile ---------------------------- */

    fun setUserName(raw: String) {
        val name = raw.replace('\n', ' ').replace('\r', ' ').trim().take(20)
        if (name == userName) return
        userName = name
        updatedAt = System.currentTimeMillis()
        publish()
        scheduleSave()
    }

    /** Issues a fresh owner UUID; local progress is kept. */
    fun regenerateOwner(): String {
        owner = UUID.randomUUID().toString()
        updatedAt = System.currentTimeMillis()
        publish()
        scheduleSave()
        return owner
    }

    /* --------------------------- collection view --------------------------- */

    private fun collectionFull(key: String): List<String>? = when (key) {
        "models" -> RailRecord.modelNames()
        "trainTypes" -> RailTrainType.ALL_TYPES
        "tdcsSigs", "tdcsSigTypes" -> RailRecord.sigNames()
        "tdcsCrews" -> RailRecord.crewNames()
        "lbjAddrs" -> listOf("1233999", "1234000", "1234001", "1234002")
        "namedLocos" -> _catalog.value.namedLocos.map { it.key }
        "railGroups" -> railCatalog.groupIds()
        "railTrunk" -> railCatalog.trunkNos()
        else -> null
    }

    private fun displayItem(key: String, item: String): String {
        if (key == "namedLocos") {
            val nl = _catalog.value.namedLocos.firstOrNull { it.key == item }
            if (nl != null) return "${nl.name} ${nl.key}"
        }
        if (key == "railLines" || key == "railTrunk" || key == "railHsr" || key == "railLocal") {
            return railCatalog.display(item)
        }
        if (key == "railGroups") return railCatalog.groupLabel(item)
        return item
    }

    /** Percentage 0..100 for collection achievements, null for the others. */
    fun collectionPercent(def: AchievementDef): Int? {
        val r = def.rule
        if (r.metric.startsWith("distinct.")) {
            if (r.target <= 0) return null
            return (metric(r.metric) / r.target).coerceIn(0.0, 1.0).times(100).toInt()
        }
        val c = r.conds.firstOrNull { it.set.isNotEmpty() && it.all.isNotEmpty() } ?: return null
        val s = sets[c.set] ?: emptySet()
        return s.count { c.all.contains(it) } * 100 / c.all.size
    }

    /**
     * Sub-progress of a collection achievement: collected items (with hit
     * counts and first-seen times) plus the still-missing items of known full
     * lists (models / train types / named locos / signals / crews / addrs).
     */
    fun collectionInfo(def: AchievementDef): CollectionInfo? {
        val r = def.rule
        val key: String
        var full: List<String>? = null
        if (r.metric.startsWith("distinct.")) {
            key = r.metric.removePrefix("distinct.")
            full = collectionFull(key)
        } else {
            val c = r.conds.firstOrNull { it.set.isNotEmpty() && it.all.isNotEmpty() } ?: return null
            key = c.set
            full = c.all
        }
        val collected = ArrayList<CollectionItem>()
        val seen = HashSet<String>()
        val counts = tallies[key]
        val firsts = tallyFirst[key]
        if (counts != null) {
            for ((item, n) in counts) {
                if (!seen.add(item)) continue
                collected.add(CollectionItem(displayItem(key, item), n, firsts?.get(item) ?: 0L))
            }
        }
        val set = sets[key]
        if (set != null) {
            for (item in set) {
                if (!seen.add(item)) continue
                collected.add(CollectionItem(displayItem(key, item), 1, firsts?.get(item) ?: 0L))
            }
        }
        collected.sortWith(compareByDescending<CollectionItem> { it.count }.thenBy { it.name })
        val missing = ArrayList<String>()
        if (full != null) {
            for (item in full) {
                if (!seen.contains(item)) missing.add(displayItem(key, item))
            }
        }
        val percent: Double = when {
            full != null && full.isNotEmpty() ->
                seen.count { full.contains(it) }.toDouble() / full.size
            r.metric.isNotEmpty() && r.target > 0 -> metric(r.metric) / r.target
            else -> 0.0
        }
        return CollectionInfo(percent.coerceIn(0.0, 1.0), collected, missing)
    }

    /* ---------------------------- card facts ------------------------------- */

    /** Facts of one merged card, used by repeatable achievements. */
    private class CardFacts {
        val nums = HashMap<String, Double>()
        val sets = HashMap<String, Set<String>>()
        var rssiMin: Double? = null
        var rssiMax: Double? = null
    }

    /** What one merged card has already contributed (so a newer page that
     *  merges into it never counts the card again). */
    private class CardState {
        var counted = false
        var short = false
        var detail = false
        var full = false
        var up = false
        var down = false
        var zeroSpeed = false
        var weak = false
        var kmNeg = false
        var kmUp = false
        var kmDown = false
        var test = false
        var timeDone = false
        val tallies = HashMap<String, MutableSet<String>>()
        val hits = HashMap<String, Int>()
    }

    private fun addTimeFacts(nums: HashMap<String, Double>, ms: Long) {
        val cal = Calendar.getInstance().apply { timeInMillis = ms }
        val hour = cal.get(Calendar.HOUR_OF_DAY)
        if (hour in 0..4) nums["page.night"] = 1.0
        if (hour in 5..6) nums["page.dawn"] = 1.0
        if (hour in 18..19) nums["page.dusk"] = 1.0
        val dow = cal.get(Calendar.DAY_OF_WEEK)
        if (dow == Calendar.SATURDAY || dow == Calendar.SUNDAY) nums["page.weekend"] = 1.0
    }

    private fun addNumFacts(
        nums: HashMap<String, Double>,
        trainNo: Int,
        locoNo: Int,
        kmDigits: String?,
        kmValue: Double?
    ) {
        if (trainNo > 0) {
            val s = trainNo.toString()
            if (isRepdigit(s)) nums["page.trainRepdigit"] = 1.0
            if (isSequential(s)) nums["page.trainSeq"] = 1.0
            if (isPalindrome(s)) nums["page.trainPalindrome"] = 1.0
            if (s.length >= 3 && trainNo % 100 == 0) nums["page.trainRound"] = 1.0
            if (s.length >= 4 && trainNo % 1000 == 0) nums["page.trainRound1000"] = 1.0
        }
        if (locoNo > 0) {
            val s = locoNo.toString()
            if (isRepdigit(s)) nums["page.locoRepdigit"] = 1.0
            if (isSequential(s)) nums["page.locoSeq"] = 1.0
            if (isPalindrome(s)) nums["page.locoPalindrome"] = 1.0
            if (isAbab(s)) nums["page.locoAbab"] = 1.0
            if (isAabb(s)) nums["page.locoAabb"] = 1.0
            if (s.length >= 3 && locoNo % 100 == 0) nums["page.locoRound"] = 1.0
            if (s.length >= 4 && locoNo % 1000 == 0) nums["page.locoRound1000"] = 1.0
        }
        val d = kmDigits
        val v = kmValue
        if (d != null && v != null) {
            if (isRepdigit(d)) nums["page.kmRepdigit"] = 1.0
            if (isSequential(d)) nums["page.kmSeq"] = 1.0
            if (isPalindrome(d)) nums["page.kmPalindrome"] = 1.0
            if (abs(v - Math.rint(v)) < 1e-6) {
                val k = Math.rint(v).toLong()
                nums["page.kmWhole"] = 1.0
                if (k >= 100 && k % 100 == 0L) nums["page.kmRound100"] = 1.0
                if (k >= 1000 && k % 1000 == 0L) nums["page.kmRound1000"] = 1.0
            }
        }
    }

    private fun buildLbjCardFacts(snap: LbjCardSnap): CardFacts {
        val p = CardFacts()
        val nums = p.nums
        val s = snap.short
        val d = snap.detail
        nums["page.lbj"] = 1.0
        p.rssiMin = snap.rssiMin.toDouble()
        p.rssiMax = snap.rssiMax.toDouble()
        if (s != null) {
            nums["page.lbj.short"] = 1.0
            s.speed.toIntOrNull()?.let {
                nums["page.lbj.speed"] = it.toDouble()
                if (it == 0) nums["page.lbj.zeroSpeed"] = 1.0
            }
            s.km.toDoubleOrNull()?.let { nums["page.lbj.km"] = it }
            when (s.direction) {
                "上行" -> nums["page.lbj.up"] = 1.0
                "下行" -> nums["page.lbj.down"] = 1.0
            }
        }
        if (d != null) nums["page.lbj.detail"] = 1.0
        var locoNo = 0
        if (d != null && d.registration.length == 8 && d.registration.all { it.isDigit() }) {
            locoNo = d.registration.substring(3).toIntOrNull() ?: 0
            if (locoNo > 0) {
                val matched = _catalog.value.namedLocos
                    .filter { it.matches(d.model, locoNo) }
                    .map { it.key }
                if (matched.isNotEmpty()) p.sets["pageNamed"] = matched.toSet()
            }
        }
        var kmDigits: String? = null
        var kmValue: Double? = null
        if (s != null) {
            val raw = s.km.trim()
            val v = raw.toDoubleOrNull()
            val digits = raw.filter { it.isDigit() }
            if (v != null && digits.length >= 3) {
                kmDigits = digits
                kmValue = v
            }
        }
        addNumFacts(nums, s?.trainNumber ?: 0, locoNo, kmDigits, kmValue)
        addTimeFacts(nums, snap.timeMs)
        return p
    }

    private fun buildTdcsCardFacts(rec: RailRecord): CardFacts {
        val p = CardFacts()
        val nums = p.nums
        nums["page.tdcs"] = 1.0
        nums["page.tdcs.rssi"] = rec.rssi.toDouble()
        if (rec.testFrame) {
            nums["page.tdcs.test"] = 1.0
        } else {
            if (tdcsCardFull(rec)) nums["page.tdcs.full"] = 1.0
            rec.speed.trim().toIntOrNull()?.let {
                nums["page.tdcs.speed"] = it.toDouble()
                if (it == 0) nums["page.tdcs.zeroSpeed"] = 1.0
            }
            nums["page.tdcs.weight"] = rec.weight.toDouble()
            nums["page.tdcs.cars"] = rec.cars.toDouble()
            nums["page.tdcs.length"] = rec.length10 / 10.0
            if (rec.kmValid) {
                if (rec.kmNeg) nums["page.tdcs.kmNeg"] = 1.0
                if (rec.kmInc) nums["page.tdcs.kmUp"] = 1.0
                else nums["page.tdcs.kmDown"] = 1.0
                if (!rec.kmNeg) nums["page.tdcs.km"] = rec.kmAbs / 1000.0
            }
            var kmDigits: String? = null
            var kmValue: Double? = null
            if (rec.kmValid && !rec.kmNeg) {
                kmDigits = (rec.kmAbs / 1000).toString() +
                    String.format(Locale.US, "%03d", rec.kmAbs % 1000)
                kmValue = rec.kmAbs / 1000.0
            }
            addNumFacts(nums, rec.trainNumber, rec.locoNo, kmDigits, kmValue)
            val model = rec.locoType.substringBefore(" (").trim()
            if (model.isNotEmpty() && rec.locoNo > 0 && !HEX_FALLBACK.matches(model)) {
                val matched = _catalog.value.namedLocos
                    .filter { it.matches(model, rec.locoNo) }
                    .map { it.key }
                if (matched.isNotEmpty()) p.sets["pageNamed"] = matched.toSet()
            }
        }
        addTimeFacts(nums, if (rec.firstTimeMs > 0L) rec.firstTimeMs else rec.timeMs)
        return p
    }

    private fun tdcsCardFull(rec: RailRecord): Boolean =
        !rec.testFrame && rec.trainClass.isNotEmpty() &&
            rec.sig != "--" && rec.sig != "未知" &&
            rec.sigType != "--" && rec.sigType != "未知" &&
            rec.kmValid && rec.cars > 0 && rec.locoNo > 0 && rec.station > 0

    private fun repeatSatisfied(c: AchievementCond, p: CardFacts): Boolean {
        if (c.set.isNotEmpty()) {
            val s = p.sets[c.set] ?: emptySet()
            if (c.any.isNotEmpty() && c.any.none { s.contains(it) }) return false
            if (c.all.isNotEmpty() && !s.containsAll(c.all)) return false
            return true
        }
        if (c.metric.isEmpty()) return true
        /* LBJ cards carry both valid halves: a weak-signal threshold looks at
         * the weakest half, a strong-signal threshold at the strongest. */
        if (c.metric == "page.lbj.rssi") {
            val v = if (c.op == "<=" || c.op == "<") p.rssiMin else p.rssiMax
            if (v == null) return false
            return compare(v, c.op, c.target)
        }
        /* A fact this kind of card does not carry must not match (0 would
         * wrongly satisfy negative targets like RSSI >= -50). */
        val cur = p.nums[c.metric] ?: return false
        return compare(cur, c.op, c.target)
    }

    /** How many times a repeatable achievement has been achieved so far. */
    fun hitCount(id: String): Int = hits[id] ?: 0

    private fun dayKeyOf(ms: Long): String {
        val cal = Calendar.getInstance().apply { timeInMillis = ms }
        return String.format(
            Locale.US, "%04d-%02d-%02d",
            cal.get(Calendar.YEAR), cal.get(Calendar.MONTH) + 1, cal.get(Calendar.DAY_OF_MONTH)
        )
    }

    private fun stampCardTime(cs: CardState, at: Long, daySet: String, dry: Boolean) {
        if (cs.timeDone) return
        cs.timeDone = true
        if (dry) return
        val cal = Calendar.getInstance().apply { timeInMillis = at }
        val hour = cal.get(Calendar.HOUR_OF_DAY)
        val dow = cal.get(Calendar.DAY_OF_WEEK)
        val day = dayKeyOf(at)
        days[day] = (days[day] ?: 0) + 1
        hours = hours or (1 shl hour)
        if (hour in 0..4) add("time.night", 1.0)
        if (hour in 5..6) add("time.dawn", 1.0)
        if (hour in 18..19) add("time.dusk", 1.0)
        if (dow == Calendar.SATURDAY || dow == Calendar.SUNDAY) add("time.weekend", 1.0)
        if ((counters["time.firstAt"] ?: 0.0) <= 0.0) counters["time.firstAt"] = at.toDouble()
        setsAdd(daySet, day)
    }

    private fun cardTally(cs: CardState, kind: String, item: String, at: Long, dry: Boolean) {
        if (item.isEmpty()) return
        val s = cs.tallies.getOrPut(kind) { HashSet() }
        if (s.add(item) && !dry) tally(kind, item, at)
    }

    private fun applyTrainTypeCard(tt: String, cs: CardState, at: Long, dry: Boolean) {
        if (tt.isEmpty()) return
        if (!dry) setsAdd("trainTypes", tt)
        cardTally(cs, "trainTypes", tt, at, dry)
        when {
            tt.contains("班列") -> {
                if (!dry) {
                    setsAdd("trainTypesB", tt)
                    setsAdd("trainTypesFreight", tt)
                }
                cardTally(cs, "trainTypesB", tt, at, dry)
                cardTally(cs, "trainTypesFreight", tt, at, dry)
            }
            tt.contains("货物") || tt.contains("重载") || tt.contains("煤炭") ||
                tt.contains("石油") || tt.contains("冷藏") || tt.contains("超限") ||
                tt.contains("直达") || tt.contains("自备车") || tt.contains("抢险") ||
                tt.contains("回送") -> {
                if (!dry) setsAdd("trainTypesFreight", tt)
                cardTally(cs, "trainTypesFreight", tt, at, dry)
            }
            tt.contains("旅客") || tt.contains("普快") || tt.contains("普客") ||
                tt.contains("普慢") || tt.contains("通勤") || tt.contains("旅游") ||
                tt.contains("市郊") -> {
                if (!dry) setsAdd("trainTypesPassenger", tt)
                cardTally(cs, "trainTypesPassenger", tt, at, dry)
            }
            tt.contains("检测") || tt.contains("确认") || tt.contains("试运转") ||
                tt.contains("快运") -> {
                if (!dry) setsAdd("trainTypesSpecial", tt)
                cardTally(cs, "trainTypesSpecial", tt, at, dry)
            }
        }
    }

    private fun applyCardHits(
        cs: CardState, facts: CardFacts, at: Long, summary: String, dry: Boolean
    ) {
        for (def in _catalog.value.achievements) {
            val rep = def.rule.repeat ?: continue
            if (cs.hits.containsKey(def.id)) continue
            if (repeatSatisfied(rep, facts)) {
                cs.hits[def.id] = 1
                if (!dry) {
                    hits[def.id] = (hits[def.id] ?: 0) + 1
                    addWitness(def.id, at, summary)
                }
            }
        }
    }

    /** One merged LBJ card: latest valid short half + latest valid detail half. */
    private fun applyLbjCard(snap: LbjCardSnap, dry: Boolean, summary: String) {
        val key = "lbj:${snap.id}"
        val cs = cardStates.getOrPut(key) { CardState() }
        val at = snap.timeMs
        currentAt = at
        val day = dayKeyOf(at)
        val s = snap.short
        val d = snap.detail
        if (!cs.counted) {
            cs.counted = true
            if (!dry) {
                add("count.all", 1.0)
                add("count.lbj", 1.0)
            }
        }
        stampCardTime(cs, at, "lbjDays", dry)
        if (s != null) {
            if (!cs.short) {
                cs.short = true
                if (!dry) add("lbj.short", 1.0)
            }
            when (s.direction) {
                "上行" -> if (!cs.up) {
                    cs.up = true
                    if (!dry) {
                        add("lbj.up", 1.0)
                        setsAdd("lbjDirDays", "$day|up")
                    }
                }
                "下行" -> if (!cs.down) {
                    cs.down = true
                    if (!dry) {
                        add("lbj.down", 1.0)
                        setsAdd("lbjDirDays", "$day|down")
                    }
                }
            }
            val sp = s.speed.toIntOrNull()
            if (sp != null && sp == 0 && !cs.zeroSpeed) {
                cs.zeroSpeed = true
                if (!dry) add("lbj.zeroSpeed", 1.0)
            }
            if (!dry) {
                sp?.let { maxCounter("lbj.maxSpeed", it.toDouble()) }
                s.km.toDoubleOrNull()?.let { maxCounter("lbj.maxKm", it) }
                if (s.trainKey.isNotEmpty()) setsAdd("lbjTrains", s.trainKey)
                if (s.trainNumber > 0) {
                    setsAdd("lbjTrainNums", s.trainNumber.toString())
                    setsAdd("allTrains", RailTrainType.displayTrain(d?.prefix ?: "", s.trainKey))
                }
                if (s.address != 0) setsAdd("lbjAddrs", s.address.toString())
            }
            cardTally(cs, "lbjTrains", s.trainKey, at, dry)
            if (s.address != 0) cardTally(cs, "lbjAddrs", s.address.toString(), at, dry)
        }
        if (d != null) {
            val routeLines = if (d.routeName.isNotEmpty()) railCatalog.resolve(d.routeName) else emptyList()
            val canonicalRoute = routeLines.firstOrNull()?.name ?: ""
            if (!cs.detail) {
                cs.detail = true
                if (!dry) add("lbj.detail", 1.0)
            }
            if (!dry) {
                setsAdd("lbjModels", d.model)
                setsAdd("models", d.model)
                val m = d.model.uppercase(Locale.ROOT)
                when {
                    m.startsWith("SS") -> setsAdd("lbjSeriesSS", d.model)
                    m.startsWith("DF") -> setsAdd("lbjSeriesDF", d.model)
                    m.startsWith("HX") -> setsAdd("lbjSeriesHX", d.model)
                    m.startsWith("FX") || m.startsWith("CR") || m.startsWith("CJ") ->
                        setsAdd("lbjSeriesFX", d.model)
                }
                if (d.prefix.isNotEmpty()) setsAdd("lbjPrefixes", d.prefix)
                if (d.registration.isNotEmpty()) setsAdd("lbjRegs", d.registration)
                if (d.routeName.isNotEmpty()) {
                    if (canonicalRoute.isNotEmpty()) {
                        setsAdd("lbjRoutes", canonicalRoute)
                        setsAdd("routes", canonicalRoute)
                    } else {
                        setsAdd("unmatchedRoutes", d.routeName)
                    }
                }
                maxCounter("geo.latMax", d.latitude)
                minCounter("geo.latMin", d.latitude)
                maxCounter("geo.lonMax", d.longitude)
                minCounter("geo.lonMin", d.longitude)
                if (d.registration.length == 8 && d.registration.all { it.isDigit() }) {
                    val locoNo = d.registration.substring(3).toIntOrNull() ?: 0
                    if (locoNo > 0) {
                        setsAdd("lbjLocoNos", locoNo.toString())
                        if (setsAdd("locoKeys", d.model.uppercase(Locale.ROOT) + "-" + locoNo)) {
                            namedDirty = true
                            val hit = _catalog.value.namedLocos
                                .firstOrNull { it.matches(d.model, locoNo) }
                            if (hit != null) tally("namedLocos", hit.key)
                        }
                    }
                }
                if (d.address != 0) setsAdd("lbjAddrs", d.address.toString())
            }
            val cell = "${floor(d.latitude).toInt()}_${floor(d.longitude).toInt()}"
            if (!dry) setsAdd("lbjCells", cell)
            cardTally(cs, "lbjCells", cell, at, dry)
            if (!dry) {
                routeLines.forEach { line ->
                    setsAdd("railLines", line.no)
                    setsAdd("railGroups", line.group)
                    when (line.group) {
                        "trunk" -> setsAdd("railTrunk", line.no)
                        "hsr" -> setsAdd("railHsr", line.no)
                        else -> setsAdd("railLocal", line.no)
                    }
                }
            }
            cardTally(cs, "models", d.model, at, dry)
            cardTally(cs, "lbjPrefixes", d.prefix, at, dry)
            cardTally(cs, "lbjRegs", d.registration, at, dry)
            if (canonicalRoute.isNotEmpty()) {
                cardTally(cs, "routes", canonicalRoute, at, dry)
            } else if (d.routeName.isNotEmpty()) {
                cardTally(cs, "unmatchedRoutes", d.routeName, at, dry)
            }
            if (d.address != 0) cardTally(cs, "lbjAddrs", d.address.toString(), at, dry)
            routeLines.forEach { line ->
                cardTally(cs, "railLines", line.no, at, dry)
                when (line.group) {
                    "trunk" -> cardTally(cs, "railTrunk", line.no, at, dry)
                    "hsr" -> cardTally(cs, "railHsr", line.no, at, dry)
                    else -> cardTally(cs, "railLocal", line.no, at, dry)
                }
            }
        }
        if (s != null && d != null && !cs.full) {
            cs.full = true
            if (!dry) add("lbj.full", 1.0)
        }
        if (snap.rssiMin <= -120 && !cs.weak) {
            cs.weak = true
            if (!dry) add("lbj.weakSignal", 1.0)
        }
        if (!dry) {
            maxCounter("lbj.maxRssi", snap.rssiMax.toDouble())
            minCounter("lbj.minRssi", snap.rssiMin.toDouble())
            maxCounter("lbj.maxHits", snap.hits.toDouble())
            val locoNo = if (d != null && d.registration.length == 8 &&
                d.registration.all { it.isDigit() }
            ) d.registration.substring(3).toIntOrNull() ?: 0 else 0
            var kmDigits: String? = null
            var kmValue: Double? = null
            if (s != null) {
                val raw = s.km.trim()
                val v = raw.toDoubleOrNull()
                val digits = raw.filter { it.isDigit() }
                if (v != null && digits.length >= 3) {
                    kmDigits = digits
                    kmValue = v
                }
            }
            checkSpecialValues(s?.trainNumber ?: 0, locoNo, kmDigits, kmValue)
        }
        val tt = if (d != null && d.prefix.isNotEmpty() && (s?.trainNumber ?: 0) > 0)
            RailTrainType.trainType(d.prefix, s!!.trainNumber) else ""
        applyTrainTypeCard(tt, cs, at, dry)
        applyCardHits(cs, buildLbjCardFacts(snap), at, summary, dry)
    }

    /** One merged TDCS card: every CRC-good frame counts once per train. */
    private fun applyTdcsCard(rec: RailRecord, dry: Boolean, summary: String) {
        val key = "tdcs:${rec.id}"
        val cs = cardStates.getOrPut(key) { CardState() }
        val at = if (rec.firstTimeMs > 0L) rec.firstTimeMs else rec.timeMs
        currentAt = at
        if (rec.testFrame) {
            if (!cs.test) {
                cs.test = true
                if (!dry) add("tdcs.test", 1.0)
            }
            applyCardHits(cs, buildTdcsCardFacts(rec), at, summary, dry)
            return
        }
        if (!cs.counted) {
            cs.counted = true
            if (!dry) {
                add("count.all", 1.0)
                add("count.tdcs", 1.0)
            }
        }
        stampCardTime(cs, at, "tdcsDays", dry)
        if (tdcsCardFull(rec) && !cs.full) {
            cs.full = true
            if (!dry) add("tdcs.full", 1.0)
        }
        if (!dry) {
            rec.speed.trim().toIntOrNull()?.let { maxCounter("tdcs.maxSpeed", it.toDouble()) }
            maxCounter("tdcs.maxWeight", rec.weight.toDouble())
            maxCounter("tdcs.maxCars", rec.cars.toDouble())
            maxCounter("tdcs.maxLength", rec.length10 / 10.0)
            maxCounter("tdcs.maxRssi", rec.rssi.toDouble())
            minCounter("tdcs.minRssi", rec.rssi.toDouble())
            maxCounter("tdcs.maxHits", rec.hits.toDouble())
        }
        if (rec.kmValid) {
            if (rec.kmNeg && !cs.kmNeg) {
                cs.kmNeg = true
                if (!dry) add("tdcs.kmNeg", 1.0)
            }
            if (rec.kmInc) {
                if (!cs.kmUp) {
                    cs.kmUp = true
                    if (!dry) add("tdcs.kmUp", 1.0)
                }
            } else if (!cs.kmDown) {
                cs.kmDown = true
                if (!dry) add("tdcs.kmDown", 1.0)
            }
            if (!rec.kmNeg && !dry) maxCounter("tdcs.maxKm", rec.kmAbs / 1000.0)
        }
        if (rec.trainClass.isNotEmpty()) {
            if (!dry) setsAdd("tdcsClasses", rec.trainClass)
            cardTally(cs, "tdcsClasses", rec.trainClass, at, dry)
        }
        val model = rec.locoType.substringBefore(" (").trim()
        val known = model.isNotEmpty() && !HEX_FALLBACK.matches(model)
        if (known) {
            if (!dry) {
                setsAdd("tdcsLocoTypes", rec.locoType)
                setsAdd("models", model)
            }
            cardTally(cs, "tdcsLocoTypes", rec.locoType, at, dry)
            cardTally(cs, "models", model, at, dry)
            if (rec.locoNo > 0 && !dry &&
                setsAdd("locoKeys", model.uppercase(Locale.ROOT) + "-" + rec.locoNo)
            ) {
                namedDirty = true
                val hit = _catalog.value.namedLocos.firstOrNull { it.matches(model, rec.locoNo) }
                if (hit != null) tally("namedLocos", hit.key)
            }
        }
        if (rec.locoNo > 0) {
            if (!dry) setsAdd("tdcsLocoNos", rec.locoNo.toString())
            cardTally(cs, "tdcsLocoNos", rec.locoNo.toString(), at, dry)
        }
        if (rec.station > 0) {
            val stKey = "${rec.station}/${rec.stationExt}"
            if (!dry) setsAdd("tdcsStations", stKey)
            cardTally(cs, "tdcsStations", stKey, at, dry)
        }
        if (rec.section > 0) {
            if (!dry) setsAdd("tdcsSections", rec.section.toString())
            cardTally(cs, "tdcsSections", rec.section.toString(), at, dry)
        }
        if (rec.routeCode > 0) {
            if (!dry) setsAdd("tdcsRoutes", rec.routeCode.toString())
            cardTally(cs, "tdcsRoutes", rec.routeCode.toString(), at, dry)
        }
        if (rec.driver.isNotEmpty() && rec.driver != "0" && rec.driver != "--") {
            val dr = "${rec.driver}/${rec.driverExt}"
            if (!dry) setsAdd("tdcsDrivers", dr)
            cardTally(cs, "tdcsDrivers", dr, at, dry)
        }
        if (rec.sig != "--" && rec.sig != "未知") {
            if (!dry) setsAdd("tdcsSigs", rec.sig)
            cardTally(cs, "tdcsSigs", rec.sig, at, dry)
        }
        if (rec.sigType != "--" && rec.sigType != "未知") {
            if (!dry) setsAdd("tdcsSigTypes", rec.sigType)
            cardTally(cs, "tdcsSigTypes", rec.sigType, at, dry)
        }
        if (rec.crew != "--") {
            if (!dry) setsAdd("tdcsCrews", rec.crew)
            cardTally(cs, "tdcsCrews", rec.crew, at, dry)
        }
        if (rec.trainNumber > 0) {
            if (!dry) {
                setsAdd("tdcsTrainNums", rec.trainNumber.toString())
                setsAdd("allTrains", rec.displayTrain)
            }
            cardTally(cs, "tdcsTrainNums", rec.trainNumber.toString(), at, dry)
        }
        if (!dry) {
            var kmDigits: String? = null
            var kmValue: Double? = null
            if (rec.kmValid && !rec.kmNeg) {
                kmDigits = (rec.kmAbs / 1000).toString() +
                    String.format(Locale.US, "%03d", rec.kmAbs % 1000)
                kmValue = rec.kmAbs / 1000.0
            }
            checkSpecialValues(rec.trainNumber, rec.locoNo, kmDigits, kmValue)
        }
        applyTrainTypeCard(rec.trainType, cs, at, dry)
        applyCardHits(cs, buildTdcsCardFacts(rec), at, summary, dry)
    }

    private fun applyCardSnapshot(
        rec: RailRecord,
        lbjSnap: LbjCardSnap?,
        dry: Boolean,
        summary: String
    ) {
        when (rec.kind) {
            RailRecord.Kind.LBJ -> if (lbjSnap != null) applyLbjCard(lbjSnap, dry, summary)
            RailRecord.Kind.TDCS -> applyTdcsCard(rec, dry, summary)
        }
    }

    /**
     * 特殊数字：车次号、车号、公里标里的豹子 / 顺子 / 回文 / ABAB / AABB / 整百 / 整千。
     * Matched values go into per-pattern sets (e.g. trainRepdigit, locoSeq,
     * kmPalindrome) and into the combined specialNums set.
     */
    private fun checkSpecialNumbers(rec: RailRecord) {
        val locoNo = when (rec.kind) {
            RailRecord.Kind.LBJ -> regLocoNo(rec)
            RailRecord.Kind.TDCS -> rec.locoNo
        }
        var kmDigits: String? = null
        var kmValue: Double? = null
        if (rec.kind == RailRecord.Kind.LBJ) {
            val raw = rec.km.trim()
            val v = raw.toDoubleOrNull()
            val d = raw.filter { it.isDigit() }
            if (v != null && d.length >= 3) {
                kmDigits = d
                kmValue = v
            }
        } else if (rec.kmValid && !rec.kmNeg) {
            kmDigits = (rec.kmAbs / 1000).toString() +
                String.format(Locale.US, "%03d", rec.kmAbs % 1000)
            kmValue = rec.kmAbs / 1000.0
        }
        checkSpecialValues(rec.trainNumber, locoNo, kmDigits, kmValue)
    }

    /** 特殊数字：车次号、车号、公里标里的豹子 / 顺子 / 回文 / ABAB / AABB / 整百 / 整千。 */
    private fun checkSpecialValues(
        trainNo: Int,
        locoNo: Int,
        kmDigits0: String?,
        kmValue0: Double?
    ) {
        /* 车次号：LBJ 6 位车次数字 / TDCS 车次号，去掉前导零后判断。 */
        if (trainNo > 0) {
            val s = trainNo.toString()
            val key = "train:$s"
            if (isRepdigit(s)) addSpecial("trainRepdigit", key, s)
            if (isSequential(s)) addSpecial("trainSeq", key, s)
            if (isPalindrome(s)) addSpecial("trainPalindrome", key, s)
            if (s.length >= 3 && trainNo % 100 == 0) addSpecial("trainRound", key, s)
            if (s.length >= 4 && trainNo % 1000 == 0) addSpecial("trainRound1000", key, s)
        }
        /* 车号：LBJ 8 位车号后 5 位 / TDCS 机车号。 */
        if (locoNo > 0) {
            val s = locoNo.toString()
            val key = "loco:$s"
            if (isRepdigit(s)) addSpecial("locoRepdigit", key, s)
            if (isSequential(s)) addSpecial("locoSeq", key, s)
            if (isPalindrome(s)) addSpecial("locoPalindrome", key, s)
            if (isAbab(s)) addSpecial("locoAbab", key, s)
            if (isAabb(s)) addSpecial("locoAabb", key, s)
            if (s.length >= 3 && locoNo % 100 == 0) addSpecial("locoRound", key, s)
            if (s.length >= 4 && locoNo % 1000 == 0) addSpecial("locoRound1000", key, s)
        }
        /* 公里标：LBJ "1234.5" 取数字 "12345"；TDCS K123+045 取 "123045"（负公里标不算）。 */
        val d = kmDigits0
        val v = kmValue0
        if (d != null && v != null) {
            val key = "km:$d"
            if (isRepdigit(d)) addSpecial("kmRepdigit", key, d)
            if (isSequential(d)) addSpecial("kmSeq", key, d)
            if (isPalindrome(d)) addSpecial("kmPalindrome", key, d)
            if (abs(v - Math.rint(v)) < 1e-6) {
                val k = Math.rint(v).toLong()
                addSpecial("kmWhole", key, d)
                if (k >= 100 && k % 100 == 0L) addSpecial("kmRound100", key, d)
                if (k >= 1000 && k % 1000 == 0L) addSpecial("kmRound1000", key, d)
            }
        }
    }

    private fun addSpecial(setName: String, key: String, value: String) {
        setsAdd(setName, value)
        setsAdd("specialNums", key)
    }

    private fun isRepdigit(s: String): Boolean =
        s.length >= 3 && s.all { it == s[0] }

    /** 1234 / 2345 / 4567 / 7654 / 54321 ... (strict ±1 steps, 4+ digits). */
    private fun isSequential(s: String): Boolean {
        if (s.length < 4) return false
        var up = true
        var down = true
        for (i in 1 until s.length) {
            val step = s[i] - s[i - 1]
            if (step != 1) up = false
            if (step != -1) down = false
        }
        return up || down
    }

    /** 回文（4 位以上，排除豹子号，避免一个号同时算两类）。 */
    private fun isPalindrome(s: String): Boolean {
        if (s.length < 4) return false
        if (s.all { it == s[0] }) return false
        return s == s.reversed()
    }

    private fun isAbab(s: String): Boolean =
        s.length == 4 && s[0] == s[2] && s[1] == s[3] && s[0] != s[1]

    private fun isAabb(s: String): Boolean =
        s.length == 4 && s[0] == s[1] && s[2] == s[3] && s[0] != s[2]

    private fun add(name: String, delta: Double) {
        counters[name] = (counters[name] ?: 0.0) + delta
    }

    private fun maxCounter(name: String, value: Double) {
        val cur = counters[name]
        if (cur == null || value > cur) counters[name] = value
    }

    private fun minCounter(name: String, value: Double) {
        val cur = counters[name]
        if (cur == null || value < cur) counters[name] = value
    }

    /** Adds to a distinct set; returns true when the value was new. */
    private fun setsAdd(name: String, value: String): Boolean {
        if (value.isEmpty()) return false
        return sets.getOrPut(name) { HashSet() }.add(value)
    }

    /** Unified 车型 collection: LBJ model and TDCS locoType base name. */
    private fun addModel(model: String) {
        val m = model.trim()
        if (m.isEmpty() || m == "--") return
        setsAdd("models", m)
        tally("models", m)
    }

    private fun tally(kind: String, item: String, at: Long = currentAt) {
        val map = tallies.getOrPut(kind) { HashMap() }
        map[item] = (map[item] ?: 0) + 1
        val first = tallyFirst.getOrPut(kind) { HashMap() }
        if (!first.containsKey(item)) {
            first[item] = if (at > 0) at else System.currentTimeMillis()
        }
    }

    /** LBJ 8 位车号的后 5 位机车号（registration = 3 位车型码 + 5 位车号）。 */
    private fun regLocoNo(rec: RailRecord): Int {
        val reg = rec.registration
        if (reg.length != 8 || !reg.all { it.isDigit() }) return 0
        return reg.substring(3).toIntOrNull() ?: 0
    }

    /** Sorted collection detail: most heard first, then name. */
    fun tallyList(kind: String): List<Pair<String, Int>> {
        val map = tallies[kind] ?: return emptyList()
        return map.entries
            .sortedWith(compareByDescending<Map.Entry<String, Int>> { it.value }.thenBy { it.key })
            .map { it.key to it.value }
    }

    /** Rebuilds the named-loco set from every (model, number) pair heard so far. */
    private fun refreshNamedLocos() {
        namedDirty = false
        val keys = sets["locoKeys"]
        val named = _catalog.value.namedLocos
        if (keys == null || named.isEmpty()) {
            sets.remove("namedLocos")
            return
        }
        val out = HashSet<String>()
        for (k in keys) {
            val i = k.lastIndexOf('-')
            if (i <= 0) continue
            val model = k.substring(0, i)
            val num = k.substring(i + 1).toIntOrNull() ?: continue
            for (nl in named) if (nl.matches(model, num)) out.add(nl.key)
        }
        if (out.isEmpty()) sets.remove("namedLocos") else sets["namedLocos"] = out
    }

    /** Rebuilds route sets after a fuzzy match change or an old import. */
    private fun sanitizeRoutes() {
        val names = LinkedHashSet<String>()
        sets["routes"]?.let { names.addAll(it) }
        sets["lbjRoutes"]?.let { names.addAll(it) }
        sets["unmatchedRoutes"]?.let { names.addAll(it) }
        val oldTally = tallies["routes"] ?: emptyMap()
        val oldLbjTally = tallies["lbjRoutes"] ?: emptyMap()
        val oldFirst = tallyFirst["routes"] ?: emptyMap()
        val canonical = LinkedHashMap<String, Int>()
        val canonicalFirst = HashMap<String, Long>()
        val canonicalLines = HashMap<String, List<RailLine>>()
        val unmatched = LinkedHashMap<String, Int>()
        for (name in names) {
            val count = maxOf(oldTally[name] ?: 0, oldLbjTally[name] ?: 0, 1)
            val first = oldFirst[name] ?: 0L
            val lines = railCatalog.resolve(name)
            if (lines.isNotEmpty()) {
                val key = lines.first().name
                canonical[key] = maxOf(canonical[key] ?: 0, count)
                val oldFirstAt = canonicalFirst[key] ?: 0L
                if (first > 0L && (oldFirstAt <= 0L || first < oldFirstAt)) {
                    canonicalFirst[key] = first
                }
                canonicalLines[key] = lines
            } else if (plausibleRoute(name)) {
                unmatched[name] = maxOf(unmatched[name] ?: 0, count)
            }
        }
        for (k in listOf(
            "routes", "lbjRoutes", "unmatchedRoutes", "railLines", "railGroups",
            "railTrunk", "railHsr", "railLocal"
        )) {
            sets.remove(k)
            tallies.remove(k)
            tallyFirst.remove(k)
        }
        for ((name, count) in canonical) {
            sets.getOrPut("routes") { HashSet() }.add(name)
            sets.getOrPut("lbjRoutes") { HashSet() }.add(name)
            tallies.getOrPut("routes") { HashMap() }[name] = count
            canonicalFirst[name]?.takeIf { it > 0L }?.let {
                tallyFirst.getOrPut("routes") { HashMap() }[name] = it
            }
            for (line in canonicalLines[name] ?: emptyList()) {
                sets.getOrPut("railLines") { HashSet() }.add(line.no)
                tallies.getOrPut("railLines") { HashMap() }[line.no] =
                    (tallies["railLines"]?.get(line.no) ?: 0) + 1
                sets.getOrPut("railGroups") { HashSet() }.add(line.group)
                val bucket = when (line.group) {
                    "trunk" -> "railTrunk"
                    "hsr" -> "railHsr"
                    else -> "railLocal"
                }
                sets.getOrPut(bucket) { HashSet() }.add(line.no)
                tallies.getOrPut(bucket) { HashMap() }[line.no] =
                    (tallies[bucket]?.get(line.no) ?: 0) + 1
            }
        }
        for ((name, count) in unmatched) {
            sets.getOrPut("unmatchedRoutes") { HashSet() }.add(name)
            tallies.getOrPut("unmatchedRoutes") { HashMap() }[name] = count
        }
        val lineIds = unlocks.keys.filter {
            it.startsWith("line_") || it.startsWith("collect_routes_")
        }
        lineIds.forEach { unlocks.remove(it) }
        hits.keys.filter {
            it.startsWith("line_") || it.startsWith("collect_routes_")
        }.forEach { hits.remove(it) }
    }

    private fun plausibleRoute(s: String): Boolean {
        if (s.isBlank()) return false
        if (s.any { it == '?' || it == '[' || it == ']' || it == '\uFFFD' }) return false
        return s.any { it in '\u4e00'..'\u9fff' }
    }

    /* ------------------------------ metrics -------------------------------- */

    fun metric(name: String): Double {
        if (name.startsWith("distinct.")) {
            return (sets[name.removePrefix("distinct.")]?.size ?: 0).toDouble()
        }
        return when (name) {
            "time.days" -> days.size.toDouble()
            "time.streak" -> longestStreak().toDouble()
            "time.hoursCovered" -> Integer.bitCount(hours).toDouble()
            "time.maxPerDay" -> (days.values.maxOrNull() ?: 0).toDouble()
            "time.bothKindsDays" -> intersectCount(sets["lbjDays"], sets["tdcsDays"])
            "time.lbjBothDirDays" -> bothDirDays(sets["lbjDirDays"])
            "time.tdcsBothDirDays" -> bothDirDays(sets["tdcsDirDays"])
            "time.crossTrains" -> intersectCount(sets["lbjTrainNums"], sets["tdcsTrainNums"])
            "time.crossLocos" -> intersectCount(sets["lbjLocoNos"], sets["tdcsLocoNos"])
            "geo.latMax" -> counters["geo.latMax"] ?: -90.0
            "geo.latMin" -> counters["geo.latMin"] ?: 90.0
            "geo.lonMax" -> counters["geo.lonMax"] ?: -180.0
            "geo.lonMin" -> counters["geo.lonMin"] ?: 180.0
            "geo.latSpan" -> {
                val mx = counters["geo.latMax"]
                val mn = counters["geo.latMin"]
                if (mx != null && mn != null) mx - mn else 0.0
            }
            "lbj.maxRssi" -> counters["lbj.maxRssi"] ?: -200.0
            "tdcs.maxRssi" -> counters["tdcs.maxRssi"] ?: -200.0
            "lbj.minRssi" -> counters["lbj.minRssi"] ?: 0.0
            "tdcs.minRssi" -> counters["tdcs.minRssi"] ?: 0.0
            /* No timetable duration seen yet: a huge value so <= targets fail. */
            "time.runMin" -> counters["time.runMin"] ?: 1e9
            else -> counters[name] ?: 0.0
        }
    }

    private fun intersectCount(a: Set<String>?, b: Set<String>?): Double {
        if (a == null || b == null) return 0.0
        val small = if (a.size <= b.size) a else b
        val big = if (a.size <= b.size) b else a
        return small.count { big.contains(it) }.toDouble()
    }

    private fun bothDirDays(set: Set<String>?): Double {
        if (set == null) return 0.0
        val both = HashSet<String>()
        for (e in set) {
            val i = e.lastIndexOf('|')
            if (i <= 0) continue
            val d = e.substring(0, i)
            val dir = e.substring(i + 1)
            if (dir == "up" && set.contains("$d|down")) both.add(d)
            if (dir == "down" && set.contains("$d|up")) both.add(d)
        }
        return both.size.toDouble()
    }

    private fun longestStreak(): Int {
        if (days.isEmpty()) return 0
        val dates = ArrayList<LocalDate>(days.size)
        for (k in days.keys) {
            try {
                dates.add(LocalDate.parse(k))
            } catch (_: Exception) { }
        }
        if (dates.isEmpty()) return 0
        dates.sort()
        var best = 1
        var cur = 1
        for (i in 1 until dates.size) {
            val gap = dates[i].toEpochDay() - dates[i - 1].toEpochDay()
            if (gap == 1L) {
                cur++
                if (cur > best) best = cur
            } else if (gap > 1L) {
                cur = 1
            }
        }
        return best
    }

    private fun compare(cur: Double, op: String, target: Double): Boolean = when (op) {
        ">=" -> cur >= target
        ">" -> cur > target
        "<=" -> cur <= target
        "<" -> cur < target
        "==" -> abs(cur - target) < 1e-6
        "!=" -> abs(cur - target) >= 1e-6
        else -> false
    }

    fun isSatisfied(rule: AchievementRule): Boolean {
        if (rule.metric.isNotEmpty() && !compare(metric(rule.metric), rule.op, rule.target)) {
            return false
        }
        return rule.conds.all { condSatisfied(it) }
    }

    private fun condSatisfied(c: AchievementCond): Boolean {
        if (c.set.isNotEmpty()) {
            val s = sets[c.set] ?: emptySet()
            if (c.any.isNotEmpty() && c.any.none { s.contains(it) }) return false
            if (c.all.isNotEmpty() && !s.containsAll(c.all)) return false
            return true
        }
        if (c.metric.isEmpty()) return true
        return compare(metric(c.metric), c.op, c.target)
    }

    /** 0..1 progress of the main metric (conds unsatisfied cap it below 1). */
    fun progress(def: AchievementDef): Double {
        val r = def.rule
        val condOk = r.conds.all { condSatisfied(it) }
        if (r.metric.isEmpty()) return if (condOk) 1.0 else 0.0
        val cur = metric(r.metric)
        val satisfied = compare(cur, r.op, r.target)
        var p = when (r.op) {
            ">=", ">" -> when {
                satisfied -> 1.0
                r.target > 0 -> (cur / r.target).coerceIn(0.0, 1.0)
                r.target < 0 -> (1.0 - (r.target - cur) / abs(r.target)).coerceIn(0.0, 1.0)
                else -> 0.0
            }
            else -> if (satisfied) 1.0 else 0.0
        }
        if (!condOk) p = minOf(p, 0.99)
        return p
    }

    fun progressText(def: AchievementDef): String {
        val r = def.rule
        if (r.metric.isEmpty()) return ""
        val cur = metric(r.metric)
        if (r.op == ">=" || r.op == ">") return "${fmt(cur)} / ${fmt(r.target)}"
        return if (compare(cur, r.op, r.target)) "已达成" else "未达成"
    }

    /** Evaluates every rule; returns how many achievements unlocked just now.
     *  [at]/[summary] describe the card being processed so the unlock can be
     *  stored as a witness (which card unlocked it). */
    fun evaluate(notify: Boolean = true, at: Long = 0L, summary: String = ""): Int {
        if (namedDirty) refreshNamedLocos()
        val cat = _catalog.value
        if (cat.achievements.isEmpty()) return 0
        val now = System.currentTimeMillis()
        var count = 0
        for (def in cat.achievements) {
            if (unlocks.containsKey(def.id)) continue
            if (isSatisfied(def.rule)) {
                unlocks[def.id] = now
                count++
                if (def.rule.repeat == null && summary.isNotEmpty()) {
                    addWitness(def.id, if (at > 0) at else now, summary)
                }
                if (notify) _unlockEvents.tryEmit(def)
            }
        }
        if (count > 0) updatedAt = now
        return count
    }

    /* ----------------------------- persistence ----------------------------- */

    private fun publish() {
        _state.value = AchievementState(
            owner = owner,
            name = userName,
            updatedAt = updatedAt,
            backfilled = backfilled,
            counters = HashMap(counters),
            sets = sets.mapValues { it.value.toSet() },
            hours = hours,
            days = HashMap(days),
            unlocks = LinkedHashMap(unlocks),
            tallies = tallies.mapValues { HashMap(it.value) },
            tallyFirst = tallyFirst.mapValues { HashMap(it.value) },
            hits = HashMap(hits),
            witnesses = witnesses.mapValues { it.value.toList() }
        )
        _profile.value = AchievementProfile(owner, userName)
    }

    private fun buildJson(indent: Int = 0): String {
        val root = JSONObject()
        root.put("kind", "lbj-achievements")
        root.put("schema", 1)
        root.put("model", 5)
        root.put("owner", owner)
        root.put("name", userName)
        root.put("updatedAt", updatedAt)
        root.put("backfilled", backfilled)
        root.put("timetableVersion", timetableVersion)
        val c = JSONObject()
        for ((k, v) in counters) c.put(k, v)
        root.put("counters", c)
        val s = JSONObject()
        for ((k, v) in sets) {
            val arr = JSONArray()
            for (e in v) arr.put(e)
            s.put(k, arr)
        }
        root.put("sets", s)
        root.put("hours", hours)
        val d = JSONObject()
        for ((k, v) in days) d.put(k, v)
        root.put("days", d)
        val u = JSONObject()
        for ((k, v) in unlocks) u.put(k, v)
        root.put("unlocks", u)
        val h = JSONObject()
        for ((k, v) in hits) h.put(k, v)
        root.put("hits", h)
        val tl = JSONObject()
        for ((kind, map) in tallies) {
            val m = JSONObject()
            for ((k, v) in map) m.put(k, v)
            tl.put(kind, m)
        }
        root.put("tallies", tl)
        val tf = JSONObject()
        for ((kind, map) in tallyFirst) {
            val m = JSONObject()
            for ((k, v) in map) m.put(k, v)
            tf.put(kind, m)
        }
        root.put("tallyFirst", tf)
        val wt = JSONObject()
        for ((id, list) in witnesses) {
            val arr = JSONArray()
            for (w in list) {
                arr.put(JSONObject().put("t", w.at).put("s", w.text))
            }
            wt.put(id, arr)
        }
        root.put("witnesses", wt)
        return if (indent > 0) root.toString(indent) else root.toString()
    }

    private fun writeText(text: String) {
        try {
            tmpFile.writeText(text)
            if (!tmpFile.renameTo(stateFile)) {
                stateFile.writeText(text)
                tmpFile.delete()
            }
        } catch (_: Exception) { }
    }

    private fun scheduleSave() {
        saveJob?.cancel()
        val text = buildJson()
        saveJob = saveScope.launch {
            delay(600)
            writeText(text)
        }
    }

    private fun writeNow() {
        saveJob?.cancel()
        writeText(buildJson())
    }

    private fun loadState() {
        if (!stateFile.exists()) {
            owner = UUID.randomUUID().toString()
            return
        }
        try {
            val o = JSONObject(stateFile.readText())
            owner = o.optString("owner", "").ifEmpty { UUID.randomUUID().toString() }
            userName = o.optString("name", "")
            /* Older per-page stats must be rebuilt from cards; model 4 only
             * needs the polluted route/line sets cleaned. */
            val storedModel = o.optInt("model", 0)
            if (storedModel < 4) {
                backfilled = false
                return
            }
            routeSanitizePending = storedModel != 5
            backfilled = o.optBoolean("backfilled", false)
            updatedAt = o.optLong("updatedAt", 0L)
            timetableVersion = o.optString("timetableVersion", "")
            o.optJSONObject("counters")?.let { c ->
                for (k in c.keys()) counters[k] = c.optDouble(k, 0.0)
            }
            o.optJSONObject("sets")?.let { s ->
                for (k in s.keys()) {
                    val arr = s.optJSONArray(k) ?: continue
                    val set = HashSet<String>(arr.length())
                    for (i in 0 until arr.length()) set.add(arr.optString(i))
                    sets[k] = set
                }
            }
            hours = o.optInt("hours", 0)
            o.optJSONObject("days")?.let { d ->
                for (k in d.keys()) days[k] = d.optInt(k, 0)
            }
            o.optJSONObject("unlocks")?.let { u ->
                for (k in u.keys()) unlocks[k] = u.optLong(k, 0L)
            }
            o.optJSONObject("hits")?.let { h ->
                for (k in h.keys()) hits[k] = h.optInt(k, 0)
            }
            o.optJSONObject("tallies")?.let { t ->
                for (kind in t.keys()) {
                    val m = t.optJSONObject(kind) ?: continue
                    val map = HashMap<String, Int>()
                    for (k in m.keys()) map[k] = m.optInt(k, 0)
                    tallies[kind] = map
                }
            }
            o.optJSONObject("tallyFirst")?.let { t ->
                for (kind in t.keys()) {
                    val m = t.optJSONObject(kind) ?: continue
                    val map = HashMap<String, Long>()
                    for (k in m.keys()) map[k] = m.optLong(k, 0L)
                    tallyFirst[kind] = map
                }
            }
            o.optJSONObject("witnesses")?.let { w ->
                for (id in w.keys()) {
                    val arr = w.optJSONArray(id) ?: continue
                    val list = ArrayList<Witness>()
                    for (i in 0 until arr.length()) {
                        val e = arr.optJSONObject(i) ?: continue
                        val s = e.optString("s", "")
                        if (s.isNotEmpty()) list.add(Witness(e.optLong("t", 0L), s))
                    }
                    if (list.isNotEmpty()) witnesses[id] = list
                }
            }
            namedDirty = true
        } catch (_: Exception) {
            owner = UUID.randomUUID().toString()
        }
    }

    /* -------------------------- export / import ---------------------------- */

    /** Pretty JSON of the whole local state (stats + unlocks), for backup. */
    fun exportJson(): String = buildJson(2)

    /** Compact share code, prefixed so other software can recognise it. */
    fun shareCode(): String =
        SHARE_PREFIX + Base64.encodeToString(
            buildJson().toByteArray(Charsets.UTF_8), Base64.NO_WRAP
        )

    /**
     * Imports a backup file, a share code (LBJK-AC-1:...) or a bare Base64 /
     * JSON payload produced by another app.  [merge] keeps the local progress
     * (unlocks union, counters max, sets union, days max, hours OR); replace
     * wipes the local state first.  Returns a short message for the UI.
     */
    fun importState(raw: String, merge: Boolean): String {
        val text = decodeImport(raw) ?: return "导入内容不是有效的成就数据"
        val o = try {
            JSONObject(text)
        } catch (_: Exception) {
            return "导入内容不是有效的成就数据"
        }
        if (!o.has("unlocks") && !o.has("counters") && !o.has("sets")) {
            return "导入内容不是有效的成就数据"
        }
        val impOwner = o.optString("owner", "")
        val impUnlocks = LinkedHashMap<String, Long>()
        o.optJSONObject("unlocks")?.let { u ->
            for (k in u.keys()) impUnlocks[k] = u.optLong(k, 0L)
        }
        o.optJSONArray("unlocks")?.let { arr ->
            for (i in 0 until arr.length()) {
                val e = arr.opt(i)
                if (e is String) {
                    if (e.isNotEmpty()) impUnlocks[e] = 0L
                } else if (e is JSONObject) {
                    val id = e.optString("id", "")
                    if (id.isNotEmpty()) impUnlocks[id] = e.optLong("at", 0L)
                }
            }
        }
        if (!merge) {
            counters.clear()
            sets.clear()
            days.clear()
            unlocks.clear()
            hits.clear()
            tallies.clear()
            tallyFirst.clear()
            witnesses.clear()
            hours = 0
        }
        val impName = o.optString("name", "").trim()
        if (impOwner.isNotEmpty() && (owner.isEmpty() || !merge)) owner = impOwner
        if (impName.isNotEmpty() && (userName.isEmpty() || !merge)) userName = impName.take(20)
        o.optJSONObject("counters")?.let { c ->
            for (k in c.keys()) {
                val v = c.optDouble(k, 0.0)
                val cur = counters[k]
                counters[k] = when {
                    cur == null -> v
                    k in MIN_COUNTERS -> minOf(cur, v)
                    else -> maxOf(cur, v)
                }
            }
        }
        o.optJSONObject("sets")?.let { s ->
            for (k in s.keys()) {
                val arr = s.optJSONArray(k) ?: continue
                val target = sets.getOrPut(k) { HashSet() }
                for (i in 0 until arr.length()) target.add(arr.optString(i))
            }
        }
        hours = hours or o.optInt("hours", 0)
        o.optJSONObject("days")?.let { d ->
            for (k in d.keys()) {
                val v = d.optInt(k, 0)
                val cur = days[k]
                days[k] = if (cur == null) v else maxOf(cur, v)
            }
        }
        for ((k, v) in impUnlocks) {
            val cur = unlocks[k]
            unlocks[k] = if (cur == null) v else minOf(cur, v)
        }
        o.optJSONObject("hits")?.let { h ->
            for (k in h.keys()) {
                val v = h.optInt(k, 0)
                hits[k] = maxOf(hits[k] ?: 0, v)
            }
        }
        o.optJSONObject("tallies")?.let { t ->
            for (kind in t.keys()) {
                val m = t.optJSONObject(kind) ?: continue
                val target = tallies.getOrPut(kind) { HashMap() }
                for (k in m.keys()) {
                    val v = m.optInt(k, 0)
                    target[k] = maxOf(target[k] ?: 0, v)
                }
            }
        }
        o.optJSONObject("tallyFirst")?.let { t ->
            for (kind in t.keys()) {
                val m = t.optJSONObject(kind) ?: continue
                val target = tallyFirst.getOrPut(kind) { HashMap() }
                for (k in m.keys()) {
                    val v = m.optLong(k, 0L)
                    if (v <= 0L) continue
                    val cur = target[k]
                    target[k] = if (cur == null || cur <= 0L) v else minOf(cur, v)
                }
            }
        }
        o.optJSONObject("witnesses")?.let { w ->
            for (id in w.keys()) {
                val arr = w.optJSONArray(id) ?: continue
                val list = witnesses.getOrPut(id) { ArrayList() }
                val known = list.map { it.at to it.text }.toHashSet()
                for (i in 0 until arr.length()) {
                    val e = arr.optJSONObject(i) ?: continue
                    val s = e.optString("s", "")
                    val at = e.optLong("t", 0L)
                    if (s.isNotEmpty() && known.add(at to s)) list.add(Witness(at, s))
                }
                list.sortBy { it.at }
                while (list.size > MAX_WITNESSES) list.removeAt(0)
            }
        }
        backfilled = true
        updatedAt = System.currentTimeMillis()
        namedDirty = true
        sanitizeRoutes()
        val newly = evaluate(notify = false)
        publish()
        writeNow()
        return "导入成功：本机已解锁 ${unlocks.size} 项" +
            (if (newly > 0) "（新增 $newly 项）" else "")
    }

    private fun decodeImport(raw: String): String? {
        val t = raw.trim()
        if (t.isEmpty()) return null
        if (t.startsWith(SHARE_PREFIX)) {
            return try {
                String(
                    Base64.decode(t.removePrefix(SHARE_PREFIX).trim(), Base64.DEFAULT),
                    Charsets.UTF_8
                )
            } catch (_: Exception) {
                null
            }
        }
        if (t.startsWith("{")) return t
        return try {
            val decoded = String(Base64.decode(t, Base64.DEFAULT), Charsets.UTF_8)
            if (decoded.trimStart().startsWith("{")) decoded else null
        } catch (_: Exception) {
            null
        }
    }

    /** Number formatting for progress text: 120 not 120.0, 12.5 stays 12.5. */
    fun fmt(v: Double): String =
        if (abs(v - Math.rint(v)) < 1e-9) v.toLong().toString()
        else String.format(Locale.US, "%.1f", v)

    companion object {
        private const val STATE_FILE = "achievements_state.json"
        private const val DEF_CACHE_FILE = "achievements_def.json"
        private const val ASSET_DEFS = "achievements.json"
        private const val DEF_URL = "https://lbj.xanyi.eu.org/archive/achievements.json"
        private const val KEY_DEF_FETCH_AT = "achv_def_fetch_at"
        private const val DEF_REFRESH_MS = 6 * 60 * 60 * 1000L
        const val SHARE_PREFIX = "LBJK-AC-1:"
        private const val MAX_WITNESSES = 12
        private val MIN_COUNTERS = setOf("geo.latMin", "geo.lonMin", "lbj.minRssi", "tdcs.minRssi")
        /** Unknown TDCS model codes fall back to two hex digits, e.g. "8A (138)". */
        private val HEX_FALLBACK = Regex("^[0-9A-F]{2}$")
    }
}
