package com.troilus.uvk10rail

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.os.SystemClock
import android.util.Log
import android.util.LruCache
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger

/**
 * Tile cache for the self-drawn slippy map.
 *
 * The map used to fetch every visible tile again each time the tab was opened:
 * the decoded bitmaps lived in the view, and the view is destroyed when the
 * record/map/settings branch leaves the composition.  This keeps two layers
 * outside the view:
 *
 *  - a bitmap LRU (1/8 of the heap), so a revisited area paints instantly;
 *  - the raw tile bytes on disk under app storage, capped at 512 MB by
 *    last-modified (no area-download UI, the cache just fills as you pan).
 *
 * Downloads run on three threads, one attempt per tile, and a failed tile is
 * retried only after a short backoff instead of on every frame.
 */
object TileStore {

    private const val DISK_CAP = 512L * 1024 * 1024
    private const val DISK_TARGET = 450L * 1024 * 1024
    private const val RETRY_MS = 5000L
    private const val TRIM_EVERY = 40

    private val mem: LruCache<String, Bitmap> by lazy {
        val kb = (Runtime.getRuntime().maxMemory() / 1024 / 8).toInt()
        object : LruCache<String, Bitmap>(kb.coerceIn(8 * 1024, 96 * 1024)) {
            override fun sizeOf(key: String, value: Bitmap) = value.byteCount / 1024
        }
    }

    private val io = Executors.newFixedThreadPool(3)
    private val inflight = ConcurrentHashMap.newKeySet<String>()
    private val failedAt = ConcurrentHashMap<String, Long>()
    private val writes = AtomicInteger(0)

    @Volatile private var dir: File? = null
    @Volatile private var started = false

    fun init(context: Context) {
        if (started) return
        synchronized(this) {
            if (started) return
            started = true
            val base = context.getExternalFilesDir(null) ?: context.filesDir
            dir = File(base, "tiles")
            io.execute { trimDisk() }
        }
    }

    /** Decoded tile already in memory (drawn without a round trip). */
    fun get(key: String): Bitmap? = mem.get(key)

    /** Load from disk or network; [onDone] runs on a worker thread. */
    fun request(key: String, url: String, onDone: (String, Bitmap?) -> Unit) {
        if (mem.get(key) != null) return
        if (!inflight.add(key)) return
        io.execute {
            var bmp: Bitmap? = null
            try {
                val file = dir?.let { File(it, key) }
                if (file != null && file.isFile) {
                    bmp = try {
                        BitmapFactory.decodeFile(file.path)
                    } catch (_: Exception) {
                        null
                    }
                    if (bmp != null) file.setLastModified(System.currentTimeMillis())
                }
                if (bmp == null) {
                    val last = failedAt[key]
                    if (last != null &&
                        SystemClock.elapsedRealtime() - last < RETRY_MS
                    ) {
                        onDone(key, null)
                        return@execute
                    }
                    val bytes = fetch(url)
                    if (bytes == null) {
                        failedAt[key] = SystemClock.elapsedRealtime()
                    } else {
                        failedAt.remove(key)
                        bmp = try {
                            BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
                        } catch (_: Exception) {
                            null
                        }
                        if (bmp != null && file != null) save(file, bytes)
                    }
                }
                if (bmp != null) mem.put(key, bmp)
                onDone(key, bmp)
            } catch (e: Exception) {
                Log.w("TileStore", "$key: ${e.message}")
            } finally {
                inflight.remove(key)
            }
        }
    }

    /** Total bytes on disk; call from a worker thread. */
    fun diskSizeBytes(): Long {
        val d = dir ?: return 0
        var total = 0L
        try {
            d.walkTopDown().forEach { if (it.isFile) total += it.length() }
        } catch (_: Exception) {
        }
        return total
    }

    /** Drop both layers (Settings). */
    fun clear() {
        mem.evictAll()
        io.execute {
            val d = dir ?: return@execute
            try {
                d.walkBottomUp().forEach { if (it.isFile) it.delete() }
            } catch (_: Exception) {
            }
        }
    }

    private fun fetch(url: String): ByteArray? = try {
        val conn = URL(url).openConnection() as HttpURLConnection
        conn.connectTimeout = 5000
        conn.readTimeout = 5000
        conn.setRequestProperty("User-Agent", "Mozilla/5.0 (Linux; Android)")
        conn.inputStream.use { it.readBytes() }.also { conn.disconnect() }
    } catch (e: Exception) {
        null
    }

    /** Keep the downloaded bytes: re-encoding a JPEG to PNG would only grow
     *  the cache and cost CPU on every tile. */
    private fun save(file: File, bytes: ByteArray) {
        try {
            file.parentFile?.mkdirs()
            val tmp = File(file.parentFile, file.name + ".tmp")
            tmp.writeBytes(bytes)
            if (!tmp.renameTo(file)) {
                file.writeBytes(bytes)
                tmp.delete()
            }
            if (writes.incrementAndGet() % TRIM_EVERY == 0) {
                io.execute { trimDisk() }
            }
        } catch (_: Exception) {
        }
    }

    private fun trimDisk() {
        val d = dir ?: return
        try {
            val files = d.walkTopDown().filter { it.isFile }.toList()
            var total = files.sumOf { it.length() }
            if (total <= DISK_CAP) return
            for (f in files.sortedBy { it.lastModified() }) {
                if (total <= DISK_TARGET) break
                val len = f.length()
                if (f.delete()) total -= len
            }
        } catch (_: Exception) {
        }
    }
}

/**
 * Map camera and selection kept outside the composable.
 *
 * RailMapSub lives in a `when (tab)` branch, so it is disposed whenever the
 * operator switches to the record list; a fresh RailMapView would then start
 * at zoom 6 over the whole country and yank itself back to the phone fix.  The
 * camera is restored from here instead, and `hasCenter` stops the auto-center
 * from firing a second time.
 */
object MapCameraState {
    var lat = 35.0
    var lon = 105.0
    var zoom = 6f
    var hasCenter = false
    var userMoved = false
    var centeredOnUser = false
    var selectedTrain: String? = null
}
