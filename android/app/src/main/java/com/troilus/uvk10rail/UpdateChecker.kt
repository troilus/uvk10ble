package com.troilus.uvk10rail

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL

/** One published release from the companion update manifest. */
data class AppUpdate(
    val version: String,
    val versionCode: Int,
    val notes: List<String>,
    val url: String
)

/**
 * Reads the small JSON manifest next to the APKs on lbjradioweb:
 *
 *   https://lbj.xanyi.eu.org/archive/LBJCompanion-latest.json
 *
 * Kept separate from the download page so the app never has to parse HTML.
 * Any failure (offline, 404 before the first publish, malformed JSON) returns
 * null and the caller stays silent unless the operator asked manually.
 */
object UpdateChecker {

    private const val MANIFEST =
        "https://lbj.xanyi.eu.org/archive/LBJCompanion-latest.json"
    private const val TIMEOUT_MS = 8000

    suspend fun fetch(): AppUpdate? = withContext(Dispatchers.IO) {
        var conn: HttpURLConnection? = null
        try {
            /* Cache-buster: GitHub Pages keeps the JSON for a few minutes. */
            val url = URL("$MANIFEST?t=${System.currentTimeMillis()}")
            conn = (url.openConnection() as HttpURLConnection).apply {
                connectTimeout = TIMEOUT_MS
                readTimeout = TIMEOUT_MS
                requestMethod = "GET"
                setRequestProperty("User-Agent", "LBJCompanion")
            }
            if (conn.responseCode != 200) return@withContext null
            val text = conn.inputStream.bufferedReader().use { it.readText() }
            val o = JSONObject(text)
            val version = o.optString("version", "").trim()
            val code = o.optInt("versionCode", 0)
            val apk = o.optString("url", "").trim()
            if (version.isEmpty() || code <= 0 || !apk.startsWith("https://")) {
                return@withContext null
            }
            val notes = mutableListOf<String>()
            o.optJSONArray("notes")?.let { arr ->
                for (i in 0 until arr.length()) {
                    val line = arr.optString(i, "").trim()
                    if (line.isNotEmpty()) notes.add(line)
                }
            }
            AppUpdate(version, code, notes, apk)
        } catch (_: Exception) {
            null
        } finally {
            conn?.disconnect()
        }
    }
}
