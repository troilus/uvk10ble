package com.troilus.uvk10rail

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import android.util.JsonReader
import android.util.JsonToken
import android.util.LruCache
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedReader
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.InputStreamReader
import java.io.Reader
import java.net.HttpURLConnection
import java.net.URL
import java.util.Locale
import java.util.concurrent.atomic.AtomicBoolean
import java.util.zip.GZIPInputStream

/** One stop of a train's route/timetable.  Times are minutes from 00:00 of
 *  the origin day (null = the train does not call / no timetable entry). */
data class TrainStop(
    val index: Int,
    val name: String,
    val line: String,
    val km: Int,
    val arr: Int?,
    val dep: Int?
)

/** Number-change pair from routes.js `pairs`: the train's codes and the
 *  stations where the displayed code changes / reverses direction. */
data class TrainPair(
    val label: String,
    val codes: List<String>,
    val start: Int,
    val chg: List<Pair<Int, Int>>,
    val rev: Set<Int>
)

/** Canonical train key and display label, used to merge aliases and
 *  number-change codes (V996/V997) into one map track. */
data class TrainIdentity(
    val key: String,
    val label: String
)

data class TrainInfo(
    val no: String,
    val from: String,
    val to: String,
    val totalKm: Int,
    val variants: Int,
    val model: String,
    val desc: String,
    val bureau: String,
    val eat: String,
    val stops: List<TrainStop>,
    /** Per-stop code switching / reversal data for multi-number trains. */
    val pair: TrainPair? = null,
    /** Non-empty when this number is an alias of a number-change pair. */
    val aliasOf: String = ""
)

data class TrainDataStatus(
    val version: String = "",
    val built: String = "",
    val updatedAt: Long = 0L,
    val trainCount: Int = 0,
    val updating: Boolean = false,
    val progress: String = "",
    val error: String? = null
)

/**
 * Train timetable/route data from the lltskb frontend (cr.xanyi.eu.org).
 *
 * The site publishes two gzip scripts:
 *   routes.js.gz  window.ROUTE_DATA = {ver, stations, lines, trains, times}
 *   meta.js.gz    window.ROUTE_META = {ver, trains: [model, desc, turn, bureau], eat}
 *
 * Downloading/parsing is done manually from Settings.  The parsed rows live in
 * a small SQLite database (trains.db), so the app never keeps the ~10 MB JSON
 * in memory; a card lookup is one indexed query and an LruCache hit.
 */
class TrainRepository(context: Context) {

    private val appContext = context.applicationContext
    private val db = TrainDb(appContext)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val updating = AtomicBoolean(false)
    private val cache = LruCache<String, TrainInfo>(64)

    @Volatile private var stations: List<String>? = null
    @Volatile private var lines: List<String>? = null
    /** code -> canonical train key + display label (V997 -> V996 / V996/V997). */
    @Volatile private var identities: Map<String, TrainIdentity>? = null

    private val _status = MutableStateFlow(TrainDataStatus())
    val status: StateFlow<TrainDataStatus> = _status.asStateFlow()
    /** Bumped whenever the in-memory identity map is (re)loaded. */
    private val _identityRev = MutableStateFlow(0L)
    val identityRev: StateFlow<Long> = _identityRev.asStateFlow()

    init {
        scope.launch {
            loadStatusFromDb()
            loadIdentities()
        }
    }

    fun close() {
        scope.cancel()
        db.close()
    }

    /* ----------------------------- lookup ------------------------------- */

    /** Returns the timetable/route for a card, or null when the train is not
     *  in the downloaded data (the card then shows no expand row). */
    fun lookup(rec: RailRecord): TrainInfo? {
        val keys = candidates(rec)
        if (keys.isEmpty()) return null
        for (k in keys) cache.get(k)?.let { return it }
        ensureStations()
        val st = stations ?: return null
        if (st.isEmpty()) return null
        val ln = lines ?: emptyList()
        val readable = db.readableDatabase
        for (k in keys) {
            val info = queryTrain(readable, k, st, ln, k, "") ?: continue
            cache.put(k, info)
            cache.put(info.no, info)
            return info
        }
        /* Number-change codes only have one side in routes; routes.js carries
         * pairs (codes -> base) and the legacy alias map from t.i. */
        for (k in keys) {
            val pairBase = queryPairBase(readable, k)
            val base = pairBase ?: queryAlias(readable, k) ?: continue
            val alias = if (pairBase == null) base else ""
            val info = queryTrain(readable, base, st, ln, k, alias) ?: continue
            cache.put(k, info)
            return info
        }
        return null
    }

    private fun queryAlias(db: SQLiteDatabase, alias: String): String? {
        db.rawQuery(
            "SELECT base FROM aliases WHERE alias = ?", arrayOf(alias)
        ).use { c ->
            return if (c.moveToFirst()) c.getString(0) else null
        }
    }

    private fun queryPairBase(db: SQLiteDatabase, code: String): String? {
        db.rawQuery(
            "SELECT base FROM pair_codes WHERE code = ?", arrayOf(code)
        ).use { c ->
            return if (c.moveToFirst()) c.getString(0) else null
        }
    }

    private fun candidates(rec: RailRecord): List<String> {
        val prefix: String
        val digits: String
        when (rec.kind) {
            RailRecord.Kind.LBJ -> {
                prefix = rec.trainPrefix.filter { it.isLetter() }
                    .uppercase(Locale.US)
                digits = rec.trainKey.filter { it.isDigit() }.ifEmpty {
                    if (rec.trainNumber > 0) rec.trainNumber.toString() else ""
                }
            }
            RailRecord.Kind.TDCS -> {
                prefix = rec.trainClass.filter { it.isLetter() }
                    .uppercase(Locale.US)
                digits = if (rec.trainNumber > 0) rec.trainNumber.toString() else ""
            }
        }
        if (digits.isEmpty()) return emptyList()
        val out = ArrayList<String>(2)
        out.add(prefix + digits)
        val trimmed = digits.trimStart('0')
        if (trimmed.isNotEmpty() && trimmed != digits) out.add(prefix + trimmed)
        return out
    }

    private fun queryTrain(
        db: SQLiteDatabase,
        key: String,
        st: List<String>,
        ln: List<String>,
        displayNo: String = key,
        aliasOf: String = ""
    ): TrainInfo? {
        var routesJson: String? = null
        var timesJson: String? = null
        var model = ""
        var desc = ""
        var bureau = ""
        var eat = ""
        db.rawQuery(
            "SELECT r.data, t.data, m.model, m.desc, m.bureau, m.eat " +
                "FROM routes r LEFT JOIN times t ON t.no = r.no " +
                "LEFT JOIN train_meta m ON m.no = r.no WHERE r.no = ?",
            arrayOf(key)
        ).use { c ->
            if (!c.moveToFirst()) return null
            routesJson = c.getString(0)
            timesJson = if (c.isNull(1)) null else c.getString(1)
            model = c.getString(2) ?: ""
            desc = c.getString(3) ?: ""
            bureau = c.getString(4) ?: ""
            eat = c.getString(5) ?: ""
        }
        val routesText = routesJson ?: return null
        return try {
            val routeVariants = JSONArray(routesText)
            if (routeVariants.length() == 0) return null
            val route = routeVariants.getJSONArray(0)
            val timeByIndex = HashMap<Int, Pair<Int?, Int?>>()
            if (!timesJson.isNullOrEmpty()) {
                val timeVariants = JSONArray(timesJson)
                if (timeVariants.length() > 0) {
                    val times = timeVariants.getJSONArray(0)
                    for (i in 0 until times.length()) {
                        val e = times.optJSONArray(i) ?: continue
                        val idx = e.optInt(0, -1)
                        if (idx < 0) continue
                        val arr = if (e.isNull(1)) null else e.optInt(1)
                        val dep = if (e.isNull(2)) null else e.optInt(2)
                        timeByIndex[idx] = arr to dep
                    }
                }
            }
            val stops = ArrayList<TrainStop>(route.length())
            for (i in 0 until route.length()) {
                val e = route.optJSONArray(i) ?: continue
                val sIdx = e.optInt(0, -1)
                val lIdx = e.optInt(1, -1)
                val km = e.optInt(2, 0)
                val name = st.getOrNull(sIdx) ?: "?"
                val line = ln.getOrNull(lIdx) ?: ""
                val t = timeByIndex[i]
                stops.add(TrainStop(i, name, line, km, t?.first, t?.second))
            }
            if (stops.isEmpty()) return null
            TrainInfo(
                no = displayNo,
                from = stops.first().name,
                to = stops.last().name,
                totalKm = stops.last().km,
                variants = routeVariants.length(),
                model = model,
                desc = desc,
                bureau = bureau,
                eat = eat,
                stops = stops,
                pair = queryPair(db, key),
                aliasOf = aliasOf
            )
        } catch (_: Exception) {
            null
        }
    }

    private fun queryPair(db: SQLiteDatabase, key: String): TrainPair? {
        db.rawQuery(
            "SELECT data FROM pairs WHERE no = ?", arrayOf(key)
        ).use { c ->
            if (!c.moveToFirst()) return null
            return parsePair(c.getString(0))
        }
    }

    private fun parsePair(json: String): TrainPair? {
        return try {
            val root = JSONObject(json)
            val label = root.optString("label", "")
            val vars = root.optJSONArray("vars") ?: return null
            if (vars.length() == 0) return null
            val v = vars.optJSONObject(0) ?: return null
            val codesArr = v.optJSONArray("codes") ?: return null
            val codes = ArrayList<String>(codesArr.length())
            for (i in 0 until codesArr.length()) {
                val c = codesArr.optString(i, "")
                if (c.isNotEmpty()) codes.add(c)
            }
            if (codes.isEmpty()) return null
            val start = v.optInt("start", 0)
            val chg = ArrayList<Pair<Int, Int>>()
            val chgArr = v.optJSONArray("chg")
            if (chgArr != null) {
                for (i in 0 until chgArr.length()) {
                    val p = chgArr.optJSONArray(i) ?: continue
                    if (p.length() >= 2) chg.add(p.optInt(0) to p.optInt(1))
                }
            }
            val rev = HashSet<Int>()
            val revArr = v.optJSONArray("rev")
            if (revArr != null) {
                for (i in 0 until revArr.length()) rev.add(revArr.optInt(i))
            }
            TrainPair(
                label = label.ifEmpty { codes.joinToString("/") },
                codes = codes,
                start = start,
                chg = chg,
                rev = rev
            )
        } catch (_: Exception) {
            null
        }
    }

    @Synchronized
    private fun ensureStations() {
        if (stations != null && lines != null) return
        val map = HashMap<String, String>()
        try {
            db.readableDatabase.rawQuery(
                "SELECT key, value FROM meta WHERE key IN ('stations','lines')",
                null
            ).use { c ->
                while (c.moveToNext()) map[c.getString(0)] = c.getString(1)
            }
        } catch (_: Exception) { }
        stations = parseStringList(map["stations"])
        lines = parseStringList(map["lines"])
    }

    private fun parseStringList(json: String?): List<String> {
        if (json.isNullOrEmpty()) return emptyList()
        return try {
            val a = JSONArray(json)
            List(a.length()) { a.optString(it, "") }
        } catch (_: Exception) {
            emptyList()
        }
    }

    /** Resolve a received train number to its canonical key and display label.
     *  Pure in-memory lookup so the map can call it from the UI thread. */
    fun identity(no: String): TrainIdentity {
        val map = identities ?: return TrainIdentity(no, no)
        return map[no] ?: TrainIdentity(no, no)
    }

    private fun loadIdentities() {
        try {
            val rdb = db.readableDatabase
            val real = HashSet<String>()
            rdb.rawQuery("SELECT no FROM routes", null).use { c ->
                while (c.moveToNext()) real.add(c.getString(0))
            }
            val labels = HashMap<String, String>()
            rdb.rawQuery("SELECT no, data FROM pairs", null).use { c ->
                while (c.moveToNext()) {
                    val no = c.getString(0)
                    if (no !in real) continue
                    parsePair(c.getString(1))?.let { labels[no] = it.label }
                }
            }
            val keyOf = HashMap<String, String>(real.size * 2)
            for (k in real) keyOf[k] = k
            /* Aliases beat pair codes for non-real numbers (web CODE2KEY). */
            rdb.rawQuery("SELECT alias, base FROM aliases", null).use { c ->
                while (c.moveToNext()) {
                    val a = c.getString(0)
                    val b = c.getString(1)
                    if (a.isEmpty() || keyOf[a] != null) continue
                    if (keyOf[b] != null) keyOf[a] = b
                }
            }
            rdb.rawQuery("SELECT code, base FROM pair_codes", null).use { c ->
                while (c.moveToNext()) {
                    val code = c.getString(0)
                    val base = c.getString(1)
                    if (code.isEmpty() || keyOf[code] != null) continue
                    if (keyOf[base] != null) keyOf[code] = base
                }
            }
            val out = HashMap<String, TrainIdentity>(keyOf.size)
            for ((code, key) in keyOf) {
                out[code] = TrainIdentity(key, labels[key] ?: key)
            }
            identities = out
            _identityRev.value = _identityRev.value + 1
        } catch (_: Exception) {
            identities = emptyMap()
            _identityRev.value = _identityRev.value + 1
        }
    }

    private fun loadStatusFromDb() {
        try {
            val map = HashMap<String, String>()
            db.readableDatabase.rawQuery(
                "SELECT key, value FROM meta", null
            ).use { c ->
                while (c.moveToNext()) map[c.getString(0)] = c.getString(1)
            }
            val ver = map["ver"] ?: return
            if (_status.value.version.isNotEmpty()) return
            _status.value = TrainDataStatus(
                version = ver,
                built = map["built"] ?: "",
                updatedAt = map["updated_at"]?.toLongOrNull() ?: 0L,
                trainCount = map["count"]?.toIntOrNull() ?: 0
            )
        } catch (_: Exception) { }
    }

    /* ----------------------------- update ------------------------------- */

    suspend fun update() {
        if (!updating.compareAndSet(false, true)) return
        _status.value = _status.value.copy(
            updating = true, progress = "准备更新…", error = null
        )
        try {
            withContext(Dispatchers.IO) { doUpdate() }
        } catch (e: Exception) {
            _status.value = _status.value.copy(
                updating = false,
                progress = "",
                error = "更新失败：${e.message ?: "网络或数据错误"}"
            )
        } finally {
            updating.set(false)
        }
    }

    private fun setProgress(text: String) {
        _status.value = _status.value.copy(progress = text)
    }

    private fun doUpdate() {
        val routesFile = File(appContext.cacheDir, "routes.js")
        val metaFile = File(appContext.cacheDir, "meta.js")
        try {
            setProgress("下载车次时刻表…")
            downloadGz(ROUTES_URL, routesFile)
            setProgress("下载车型/担当数据…")
            downloadGz(META_URL, metaFile)
            setProgress("解析数据…")
            val metaInfo = parseMeta(metaFile)
            setProgress("写入车次数据…")
            val now = System.currentTimeMillis()
            val dbw = db.writableDatabase
            var routesInfo: RoutesParsed? = null
            dbw.beginTransaction()
            try {
                dbw.delete("routes", null, null)
                dbw.delete("times", null, null)
                dbw.delete("train_meta", null, null)
                dbw.delete("aliases", null, null)
                dbw.delete("pairs", null, null)
                dbw.delete("pair_codes", null, null)
                dbw.delete("meta", null, null)
                val ri = parseRoutes(routesFile, dbw)
                if (ri.count <= 0 || ri.stationsJson == "[]") {
                    throw IllegalStateException("车次数据为空")
                }
                routesInfo = ri
                val stmtMeta = dbw.compileStatement(
                    "INSERT OR REPLACE INTO train_meta(no, model, desc, bureau, eat) " +
                        "VALUES(?,?,?,?,?)"
                )
                for ((no, m) in metaInfo.trains) {
                    stmtMeta.clearBindings()
                    stmtMeta.bindString(1, no)
                    stmtMeta.bindString(2, m.getOrElse(0) { "" })
                    stmtMeta.bindString(3, m.getOrElse(1) { "" })
                    stmtMeta.bindString(4, m.getOrElse(3) { "" })
                    stmtMeta.bindString(5, metaInfo.eat[no] ?: "")
                    stmtMeta.executeInsert()
                }
                val version = ri.ver.ifEmpty { metaInfo.ver }
                putMeta(dbw, "ver", version)
                putMeta(dbw, "built", ri.built)
                putMeta(dbw, "updated_at", now.toString())
                putMeta(dbw, "count", ri.count.toString())
                putMeta(dbw, "stations", ri.stationsJson)
                putMeta(dbw, "lines", ri.linesJson)
                dbw.setTransactionSuccessful()
            } finally {
                dbw.endTransaction()
            }
            val ri = routesInfo ?: throw IllegalStateException("车次数据为空")
            cache.evictAll()
            stations = null
            lines = null
            loadIdentities()
            _status.value = TrainDataStatus(
                version = ri.ver.ifEmpty { metaInfo.ver },
                built = ri.built,
                updatedAt = now,
                trainCount = ri.count,
                updating = false,
                progress = "",
                error = null
            )
        } finally {
            routesFile.delete()
            metaFile.delete()
        }
    }

    private fun putMeta(db: SQLiteDatabase, key: String, value: String) {
        val cv = ContentValues().apply {
            put("key", key)
            put("value", value)
        }
        db.insertWithOnConflict("meta", null, cv, SQLiteDatabase.CONFLICT_REPLACE)
    }

    private fun downloadGz(url: String, dest: File) {
        var conn: HttpURLConnection? = null
        try {
            conn = (URL(url).openConnection() as HttpURLConnection).apply {
                connectTimeout = 20_000
                readTimeout = 60_000
                instanceFollowRedirects = true
                setRequestProperty("User-Agent", "LBJCompanion")
            }
            val code = conn.responseCode
            if (code !in 200..299) throw IllegalStateException("HTTP $code")
            GZIPInputStream(conn.inputStream).use { input ->
                FileOutputStream(dest).use { out ->
                    val buf = ByteArray(64 * 1024)
                    while (true) {
                        val n = input.read(buf)
                        if (n <= 0) break
                        out.write(buf, 0, n)
                    }
                }
            }
        } finally {
            conn?.disconnect()
        }
    }

    private data class MetaParsed(
        val ver: String,
        val trains: Map<String, List<String>>,
        val eat: Map<String, String>
    )

    private data class RoutesParsed(
        val ver: String,
        val built: String,
        val stationsJson: String,
        val linesJson: String,
        val count: Int
    )

    private fun parseMeta(file: File): MetaParsed {
        val text = file.readText(Charsets.UTF_8)
        val start = text.indexOf('{')
        val end = text.lastIndexOf('}')
        if (start < 0 || end <= start) throw IllegalStateException("meta.js 格式错误")
        val root = JSONObject(text.substring(start, end + 1))
        val ver = root.optString("ver", "")
        val trainsObj = root.optJSONObject("trains") ?: JSONObject()
        val trains = HashMap<String, List<String>>()
        val keys = trainsObj.keys()
        while (keys.hasNext()) {
            val no = keys.next()
            val a = trainsObj.optJSONArray(no) ?: continue
            trains[no] = listOf(
                a.optString(0, ""),
                a.optString(1, ""),
                a.optString(2, ""),
                a.optString(3, "")
            )
        }
        val eat = HashMap<String, String>()
        when (val e = root.opt("eat")) {
            is JSONArray -> {
                for (i in 0 until e.length()) {
                    val pair = e.optJSONArray(i) ?: continue
                    val no = pair.optString(0, "")
                    if (no.isNotEmpty()) eat[no] = pair.optString(1, "")
                }
            }
            is JSONObject -> {
                val ks = e.keys()
                while (ks.hasNext()) {
                    val no = ks.next()
                    eat[no] = e.optString(no, "")
                }
            }
        }
        return MetaParsed(ver, trains, eat)
    }

    private fun parseRoutes(file: File, db: SQLiteDatabase): RoutesParsed {
        var ver = ""
        var built = ""
        var stationsJson = "[]"
        var linesJson = "[]"
        var count = 0

        val insertRoute = db.compileStatement(
            "INSERT OR REPLACE INTO routes(no, data) VALUES(?,?)"
        )
        val insertAlias = db.compileStatement(
            "INSERT OR REPLACE INTO aliases(alias, base) VALUES(?,?)"
        )
        val insertPair = db.compileStatement(
            "INSERT OR REPLACE INTO pairs(no, data) VALUES(?,?)"
        )
        val insertPairCode = db.compileStatement(
            "INSERT OR IGNORE INTO pair_codes(code, base) VALUES(?,?)"
        )
        val r1 = jsonReader(file)
        r1.use { r ->
            r.beginObject()
            while (r.hasNext()) {
                when (r.nextName()) {
                    "ver" -> ver = r.nextString()
                    "built" -> built = r.nextString()
                    "stations" -> stationsJson = readStringArray(r).toString()
                    "lines" -> linesJson = readStringArray(r).toString()
                    "aliases" -> {
                        r.beginObject()
                        while (r.hasNext()) {
                            val alias = r.nextName()
                            val base = r.nextString()
                            insertAlias.clearBindings()
                            insertAlias.bindString(1, alias)
                            insertAlias.bindString(2, base)
                            insertAlias.executeInsert()
                        }
                        r.endObject()
                    }
                    "pairs" -> {
                        r.beginObject()
                        while (r.hasNext()) {
                            val no = r.nextName()
                            val pair = readPair(r)
                            insertPair.clearBindings()
                            insertPair.bindString(1, no)
                            insertPair.bindString(2, pair.toString())
                            insertPair.executeInsert()
                            val vars = pair.optJSONArray("vars")
                            if (vars != null) {
                                for (vi in 0 until vars.length()) {
                                    val v = vars.optJSONObject(vi) ?: continue
                                    val codes = v.optJSONArray("codes") ?: continue
                                    for (ci in 0 until codes.length()) {
                                        val code = codes.optString(ci, "")
                                        if (code.isEmpty()) continue
                                        insertPairCode.clearBindings()
                                        insertPairCode.bindString(1, code)
                                        insertPairCode.bindString(2, no)
                                        insertPairCode.executeInsert()
                                    }
                                }
                            }
                        }
                        r.endObject()
                    }
                    "trains" -> {
                        r.beginObject()
                        while (r.hasNext()) {
                            val no = r.nextName()
                            val data = readRoutesArray(r)
                            insertRoute.clearBindings()
                            insertRoute.bindString(1, no)
                            insertRoute.bindString(2, data)
                            insertRoute.executeInsert()
                            count++
                        }
                        r.endObject()
                    }
                    else -> r.skipValue()
                }
            }
            r.endObject()
        }

        val insertTime = db.compileStatement(
            "INSERT OR REPLACE INTO times(no, data) VALUES(?,?)"
        )
        val r2 = jsonReader(file)
        r2.use { r ->
            r.beginObject()
            while (r.hasNext()) {
                val name = r.nextName()
                if (name == "times") {
                    r.beginObject()
                    while (r.hasNext()) {
                        val no = r.nextName()
                        val data = readTimesArray(r)
                        insertTime.clearBindings()
                        insertTime.bindString(1, no)
                        insertTime.bindString(2, data)
                        insertTime.executeInsert()
                    }
                    r.endObject()
                } else {
                    r.skipValue()
                }
            }
            r.endObject()
        }
        return RoutesParsed(ver, built, stationsJson, linesJson, count)
    }

    private fun readStringArray(r: JsonReader): JSONArray {
        val out = JSONArray()
        r.beginArray()
        while (r.hasNext()) out.put(r.nextString())
        r.endArray()
        return out
    }

    private fun readIntArray(r: JsonReader): JSONArray {
        val out = JSONArray()
        r.beginArray()
        while (r.hasNext()) out.put(r.nextInt())
        r.endArray()
        return out
    }

    private fun readIntPairArray(r: JsonReader): JSONArray {
        val out = JSONArray()
        r.beginArray()
        while (r.hasNext()) {
            val pair = JSONArray()
            r.beginArray()
            while (r.hasNext()) pair.put(r.nextInt())
            r.endArray()
            out.put(pair)
        }
        r.endArray()
        return out
    }

    /** pairs[no] = {label, vars: [{codes, start, chg: [[station, code]], rev}]}. */
    private fun readPair(r: JsonReader): JSONObject {
        val out = JSONObject()
        r.beginObject()
        while (r.hasNext()) {
            when (r.nextName()) {
                "label" -> out.put("label", r.nextString())
                "vars" -> {
                    val vars = JSONArray()
                    r.beginArray()
                    while (r.hasNext()) {
                        val v = JSONObject()
                        r.beginObject()
                        while (r.hasNext()) {
                            when (r.nextName()) {
                                "codes" -> v.put("codes", readStringArray(r))
                                "start" -> v.put("start", r.nextInt())
                                "chg" -> v.put("chg", readIntPairArray(r))
                                "rev" -> v.put("rev", readIntArray(r))
                                else -> r.skipValue()
                            }
                        }
                        r.endObject()
                        vars.put(v)
                    }
                    r.endArray()
                    out.put("vars", vars)
                }
                else -> r.skipValue()
            }
        }
        r.endObject()
        return out
    }

    /** routes[no] = [[ [stationIdx, lineIdx, km], ... ], ...] */
    private fun readRoutesArray(r: JsonReader): String {
        val variants = JSONArray()
        r.beginArray()
        while (r.hasNext()) {
            val stops = JSONArray()
            r.beginArray()
            while (r.hasNext()) {
                val stop = JSONArray()
                r.beginArray()
                while (r.hasNext()) stop.put(r.nextInt())
                r.endArray()
                stops.put(stop)
            }
            r.endArray()
            variants.put(stops)
        }
        r.endArray()
        return variants.toString()
    }

    /** times[no] = [[ [stationIdx, arrMin|null, depMin|null], ... ], ...] */
    private fun readTimesArray(r: JsonReader): String {
        val variants = JSONArray()
        r.beginArray()
        while (r.hasNext()) {
            val stops = JSONArray()
            r.beginArray()
            while (r.hasNext()) {
                val stop = JSONArray()
                r.beginArray()
                while (r.hasNext()) {
                    if (r.peek() == JsonToken.NULL) {
                        r.nextNull()
                        stop.put(JSONObject.NULL)
                    } else {
                        stop.put(r.nextInt())
                    }
                }
                r.endArray()
                stops.put(stop)
            }
            r.endArray()
            variants.put(stops)
        }
        r.endArray()
        return variants.toString()
    }

    /** JsonReader over the object after the `window.ROUTE_DATA = ` prefix. */
    private fun jsonReader(file: File): JsonReader {
        val br = BufferedReader(
            InputStreamReader(FileInputStream(file), Charsets.UTF_8)
        )
        while (true) {
            val c = br.read()
            if (c == -1) break
            if (c == '{'.code) break
        }
        val reader = object : Reader() {
            private var first = true
            override fun read(cbuf: CharArray, off: Int, len: Int): Int {
                if (len <= 0) return 0
                if (first) {
                    cbuf[off] = '{'
                    first = false
                    return 1
                }
                return br.read(cbuf, off, len)
            }
            override fun close() {
                br.close()
            }
        }
        return JsonReader(reader)
    }

    private class TrainDb(context: Context) :
        SQLiteOpenHelper(context, "trains.db", null, 3) {
        override fun onCreate(db: SQLiteDatabase) {
            db.execSQL("CREATE TABLE routes(no TEXT PRIMARY KEY, data TEXT NOT NULL)")
            db.execSQL("CREATE TABLE times(no TEXT PRIMARY KEY, data TEXT NOT NULL)")
            db.execSQL(
                "CREATE TABLE train_meta(no TEXT PRIMARY KEY, model TEXT, " +
                    "desc TEXT, bureau TEXT, eat TEXT)"
            )
            db.execSQL(
                "CREATE TABLE aliases(alias TEXT PRIMARY KEY, base TEXT NOT NULL)"
            )
            db.execSQL(
                "CREATE TABLE pairs(no TEXT PRIMARY KEY, data TEXT NOT NULL)"
            )
            db.execSQL(
                "CREATE TABLE pair_codes(code TEXT PRIMARY KEY, base TEXT NOT NULL)"
            )
            db.execSQL("CREATE TABLE meta(key TEXT PRIMARY KEY, value TEXT)")
        }

        override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
            if (oldVersion < 2) {
                db.execSQL(
                    "CREATE TABLE IF NOT EXISTS aliases(alias TEXT PRIMARY KEY, base TEXT NOT NULL)"
                )
            }
            if (oldVersion < 3) {
                db.execSQL(
                    "CREATE TABLE IF NOT EXISTS pairs(no TEXT PRIMARY KEY, data TEXT NOT NULL)"
                )
                db.execSQL(
                    "CREATE TABLE IF NOT EXISTS pair_codes(code TEXT PRIMARY KEY, base TEXT NOT NULL)"
                )
            }
        }
    }

    private companion object {
        const val ROUTES_URL = "https://cr.xanyi.eu.org/routes.js.gz"
        const val META_URL = "https://cr.xanyi.eu.org/meta.js.gz"
    }
}
