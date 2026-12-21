package com.troilus.uvk10rail

import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URL

/*
 * 线上资源：固件 / 字库 / 车型车次表，取自 lbj.xanyi.eu.org/archive（与网页版
 * 同一个目录）。
 *
 * 列表走 GitHub 的 contents 接口（匿名 60 次/小时，网页版也是这么做的），
 * 结果缓存 10 分钟；接口被限流或断网时退回旧缓存，没有缓存才报错——字库和
 * 车型车次表是固定文件名，不走列表接口，直接下载，所以限流也能用。
 */

/** One file in an archive directory. */
data class RemoteFile(val name: String, val size: Long)

/** One firmware image, name split into base / version / suffix. */
data class FirmwareEntry(
    val name: String,
    val label: String,
    val version: String,
    val suffix: String,
    val size: Long
) {
    fun versionKey(): List<Int> = version.split('.').mapNotNull { it.toIntOrNull() }
    fun display(): String = buildString {
        append(label)
        if (version.isNotEmpty()) append(' ').append(version)
        if (suffix.isNotEmpty()) append(" (").append(suffix.trimStart('.', '_', '-')).append(')')
    }
}

class RemoteRateLimitException(message: String) : Exception(message)

object RemoteAssets {

    private const val BRANCH = "main"
    private const val API = "https://api.github.com/repos/troilus/lbjradioweb/contents/"
    private const val BASE = "https://lbj.xanyi.eu.org/archive/"
    private const val RAW = "https://raw.githubusercontent.com/troilus/lbjradioweb/main/archive/"
    private const val CACHE_TTL_MS = 10 * 60 * 1000L

    val FONTS = listOf(
        "16×16 字库（261,696 B）" to "fonts/16x16.fon",
        "8×8 字库（65,424 B）" to "fonts/8x8.fon"
    )

    val TABLES = listOf(
        "车次类别表 LBJT" to "tables/train-types.bin",
        "车型对照表 LBJM" to "tables/loco-models.bin"
    )

    /* ------------------------------ listing ----------------------------- */

    private fun cacheFile(context: Context, path: String): File =
        File(context.filesDir, "remote-" + path.replace('/', '_') + ".json")

    private fun readCache(context: Context, path: String): Pair<Long, List<RemoteFile>>? {
        return try {
            val f = cacheFile(context, path)
            if (!f.exists()) return null
            val root = JSONObject(f.readText())
            val files = ArrayList<RemoteFile>()
            val arr = root.optJSONArray("files") ?: JSONArray()
            for (i in 0 until arr.length()) {
                val o = arr.optJSONObject(i) ?: continue
                files.add(RemoteFile(o.optString("name"), o.optLong("size")))
            }
            root.optLong("fetchedAt") to files
        } catch (_: Exception) {
            null
        }
    }

    private fun writeCache(context: Context, path: String, files: List<RemoteFile>) {
        try {
            val arr = JSONArray()
            for (f in files) {
                arr.put(JSONObject().put("name", f.name).put("size", f.size))
            }
            val root = JSONObject()
                .put("fetchedAt", System.currentTimeMillis())
                .put("files", arr)
            cacheFile(context, path).writeText(root.toString())
        } catch (_: Exception) { }
    }

    /**
     * Files of one archive directory.  Fresh cache is used without a request;
     * a failed request falls back to a stale cache, and only an empty cache
     * turns into an error.
     */
    suspend fun list(
        context: Context,
        path: String,
        force: Boolean = false
    ): List<RemoteFile> = withContext(Dispatchers.IO) {
        val cached = readCache(context, path)
        if (!force && cached != null &&
            System.currentTimeMillis() - cached.first < CACHE_TTL_MS
        ) {
            return@withContext cached.second
        }
        try {
            val files = fetchListing(path)
            writeCache(context, path, files)
            files
        } catch (e: RemoteRateLimitException) {
            if (cached != null) cached.second
            else throw RemoteRateLimitException(
                "GitHub 接口限流（60 次/小时），请稍后再试；字库和车型表不受影响，固件也可以选本地文件。"
            )
        } catch (e: Exception) {
            if (cached != null) cached.second
            else throw IllegalStateException("获取线上列表失败：${e.message ?: "网络错误"}")
        }
    }

    private fun fetchListing(path: String): List<RemoteFile> {
        val url = URL(API + path + "?ref=" + BRANCH)
        val conn = url.openConnection() as HttpURLConnection
        try {
            conn.connectTimeout = 12000
            conn.readTimeout = 20000
            conn.setRequestProperty("Accept", "application/vnd.github+json")
            conn.setRequestProperty("User-Agent", "LBJCompanion")
            val code = conn.responseCode
            if (code == 403 || code == 429) {
                val remaining = conn.getHeaderField("x-ratelimit-remaining")
                throw RemoteRateLimitException("rate limit $remaining")
            }
            if (code == 404) return emptyList()
            if (code !in 200..299) throw IllegalStateException("HTTP $code")
            val text = conn.inputStream.bufferedReader().use { it.readText() }
            val arr = JSONArray(text)
            val out = ArrayList<RemoteFile>(arr.length())
            for (i in 0 until arr.length()) {
                val o = arr.optJSONObject(i) ?: continue
                if (o.optString("type") != "file") continue
                val name = o.optString("name")
                if (name.isEmpty()) continue
                out.add(RemoteFile(name, o.optLong("size")))
            }
            return out
        } finally {
            conn.disconnect()
        }
    }

    /* ---------------------------- downloading --------------------------- */

    /** Downloads one archive file; a cached copy of the same size is reused. */
    suspend fun download(
        context: Context,
        path: String,
        expectedSize: Long = -1L,
        onProgress: (Float) -> Unit = {}
    ): ByteArray = withContext(Dispatchers.IO) {
        val cache = File(context.filesDir, "remote-" + path.replace('/', '_'))
        if (cache.exists() && (expectedSize <= 0 || cache.length() == expectedSize)) {
            return@withContext cache.readBytes()
        }
        var lastError: Exception? = null
        for (base in listOf(BASE, RAW)) {
            try {
                val bytes = fetchBytes(base + path, expectedSize, onProgress)
                try {
                    if (cache.exists()) cache.delete()
                    cache.writeBytes(bytes)
                } catch (_: Exception) { }
                return@withContext bytes
            } catch (e: Exception) {
                lastError = e
            }
        }
        throw IllegalStateException(
            "下载失败：${lastError?.message ?: "网络错误"}（已试站点与 GitHub 备用源）"
        )
    }

    private fun fetchBytes(
        url: String,
        expectedSize: Long,
        onProgress: (Float) -> Unit
    ): ByteArray {
        val conn = (URL(url).openConnection() as HttpURLConnection).apply {
            connectTimeout = 15000
            readTimeout = 60000
            instanceFollowRedirects = true
            setRequestProperty("User-Agent", "LBJCompanion")
        }
        try {
            val code = conn.responseCode
            if (code !in 200..299) throw IllegalStateException("下载失败：HTTP $code")
            val total = conn.contentLengthLong.takeIf { it > 0 } ?: expectedSize
            val out = java.io.ByteArrayOutputStream()
            conn.inputStream.use { input ->
                val buf = ByteArray(64 * 1024)
                var read = 0L
                while (true) {
                    val n = input.read(buf)
                    if (n <= 0) break
                    out.write(buf, 0, n)
                    read += n
                    if (total > 0) onProgress((read.toFloat() / total).coerceIn(0f, 1f))
                }
            }
            val bytes = out.toByteArray()
            if (expectedSize > 0 && bytes.size.toLong() != expectedSize) {
                throw IllegalStateException(
                    "文件大小不符（${bytes.size} ≠ $expectedSize 字节），列表可能过期，试一次刷新"
                )
            }
            return bytes
        } finally {
            conn.disconnect()
        }
    }

    /* -------------------------- classification -------------------------- */

    private val K5_TDCS = Regex("^k5tdcs[-_.]v?(\\d+(?:\\.\\d+)*)", RegexOption.IGNORE_CASE)
    private val K5_LBJ = Regex("^k5lbj[-_.]v?(\\d+(?:\\.\\d+)*)", RegexOption.IGNORE_CASE)
    private val VERSIONED = Regex("^(.*?)[._-]v(\\d+(?:\\.\\d+)*)([._-].*)?$", RegexOption.IGNORE_CASE)

    private fun humanize(base: String): String {
        val tokens = base.split('.', '_', '-').filter { it.isNotEmpty() }
        if (tokens.isEmpty()) return base
        return when (tokens[0].lowercase()) {
            "f4hwn" -> "F4HWN " + tokens.drop(1).joinToString(" ") { it.replaceFirstChar { c -> c.uppercase() } }
            "quansheng" -> "Quansheng " + tokens.drop(1).joinToString(" ") { it.replaceFirstChar { c -> c.uppercase() } }
            "k5tdcs" -> "K5 TDCS"
            "k5lbj" -> "K5 LBJ"
            else -> base
        }.trim()
    }

    /** Firmware list for the selected model, newest first. */
    fun firmware(files: List<RemoteFile>, model: String): List<FirmwareEntry> {
        val bins = files.filter { it.name.endsWith(".bin", ignoreCase = true) }
        val out = ArrayList<FirmwareEntry>()
        for (f in bins) {
            val v1 = K5_LBJ.containsMatchIn(f.name) || K5_TDCS.containsMatchIn(f.name)
            if ((model == "v1") != v1) continue
            if (v1) {
                val m = K5_LBJ.find(f.name) ?: K5_TDCS.find(f.name) ?: continue
                out.add(
                    FirmwareEntry(
                        name = f.name,
                        label = "K5/K6 V1 LBJ/TDCS",
                        version = m.groupValues[1],
                        suffix = "",
                        size = f.size
                    )
                )
                continue
            }
            val stem = f.name.removeSuffix(".bin").removeSuffix(".BIN")
            val m = VERSIONED.matchEntire(stem) ?: continue
            val base = m.groupValues[1]
            out.add(
                FirmwareEntry(
                    name = f.name,
                    label = humanize(base),
                    version = m.groupValues[2],
                    suffix = m.groupValues[3],
                    size = f.size
                )
            )
        }
        return out.sortedWith(
            compareByDescending<FirmwareEntry> { it.versionKey().joinToString(".") { n -> "%05d".format(n) } }
                .thenBy { it.name }
        )
    }
}
