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
import kotlin.math.log2

/**
 * Tile cache for the self-drawn slippy map.
 *
 * Two layers share the disk cache but not the workers or the bitmap cache:
 *
 *  - BASE: Amap street tiles (256 px), 3 workers, bitmap LRU = 1/8 heap;
 *  - OVERLAY: OpenRailwayMap tiles (512 px, ~1 MB decoded), 2 workers, its own
 *    smaller LRU.
 *
 * They used to share one 3-thread pool, so a slow rail tile queued ahead of a
 * street tile and the whole map felt slow.  A failed request is also silent
 * now: the old code called back with null during its retry backoff, and the
 * overlay's unconditional invalidate turned that into a redraw loop.
 */
object TileStore {

    enum class Lane { BASE, OVERLAY }

    private const val DISK_CAP = 512L * 1024 * 1024
    private const val DISK_TARGET = 450L * 1024 * 1024
    private const val RETRY_MS = 5000L
    private const val TRIM_EVERY = 40

    private val baseMem: LruCache<String, Bitmap> by lazy {
        val kb = (Runtime.getRuntime().maxMemory() / 1024 / 8).toInt()
        object : LruCache<String, Bitmap>(kb.coerceIn(8 * 1024, 96 * 1024)) {
            override fun sizeOf(key: String, value: Bitmap) = value.byteCount / 1024
        }
    }

    private val overlayMem: LruCache<String, Bitmap> by lazy {
        val kb = (Runtime.getRuntime().maxMemory() / 1024 / 8).toInt()
        object : LruCache<String, Bitmap>(kb.coerceIn(8 * 1024, 96 * 1024)) {
            override fun sizeOf(key: String, value: Bitmap) = value.byteCount / 1024
        }
    }

    private val baseIo = Executors.newFixedThreadPool(3)
    private val overlayIo = Executors.newFixedThreadPool(2)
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
            baseIo.execute { trimDisk() }
        }
    }

    /**
     * Decoded tile already in memory (drawn without a round trip).  The overlay
     * lane keeps its own LRU so big ORM tiles cannot evict street tiles.
     */
    fun get(key: String, lane: Lane = Lane.BASE): Bitmap? =
        if (lane == Lane.OVERLAY) overlayMem.get(key) else baseMem.get(key)

    /**
     * Load from disk or network; [onDone] runs on a worker thread and is only
     * called when a bitmap was actually decoded.  A tile that is backing off
     * after a failure is skipped silently (no callback), which is what stops
     * the map from invalidating itself in a loop.
     */
    fun request(
        key: String,
        url: String,
        lane: Lane = Lane.BASE,
        onDone: (Bitmap?) -> Unit = {}
    ) {
        if (get(key, lane) != null) return
        if (!inflight.add(key)) return
        val io = if (lane == Lane.OVERLAY) overlayIo else baseIo
        io.execute {
            var bmp: Bitmap? = null
            try {
                val last = failedAt[key]
                if (last != null && SystemClock.elapsedRealtime() - last < RETRY_MS) {
                    return@execute
                }
                /* Rail tiles arrive at 512 px but are drawn at 256 px, so decode
                 * them at half size: 1 MB -> 256 KB, which is what stopped the
                 * overlay LRU from evicting tiles faster than they load. */
                val opts = BitmapFactory.Options().apply {
                    inSampleSize = if (lane == Lane.OVERLAY) 2 else 1
                }
                val file = dir?.let { File(it, key) }
                if (file != null && file.isFile) {
                    bmp = try {
                        BitmapFactory.decodeFile(file.path, opts)
                    } catch (_: Exception) {
                        null
                    }
                    if (bmp != null) file.setLastModified(System.currentTimeMillis())
                }
                if (bmp == null) {
                    val bytes = fetch(url, if (lane == Lane.OVERLAY) 4000 else 5000)
                    if (bytes == null) {
                        failedAt[key] = SystemClock.elapsedRealtime()
                    } else {
                        failedAt.remove(key)
                        bmp = try {
                            BitmapFactory.decodeByteArray(bytes, 0, bytes.size, opts)
                        } catch (_: Exception) {
                            null
                        }
                        if (bmp != null && file != null) save(file, bytes)
                    }
                }
                if (bmp != null) {
                    val mem = if (lane == Lane.OVERLAY) overlayMem else baseMem
                    mem.put(key, bmp)
                    onDone(bmp)
                }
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

    /** Drop both memory layers and the disk cache (Settings). */
    fun clear() {
        baseMem.evictAll()
        overlayMem.evictAll()
        overlayIo.execute {
            val d = dir ?: return@execute
            try {
                d.walkBottomUp().forEach { if (it.isFile) it.delete() }
            } catch (_: Exception) {
            }
        }
    }

    private fun fetch(url: String, timeoutMs: Int): ByteArray? = try {
        val conn = URL(url).openConnection() as HttpURLConnection
        conn.connectTimeout = timeoutMs
        conn.readTimeout = timeoutMs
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
                baseIo.execute { trimDisk() }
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
    private const val PREFS = "lbj_companion"
    private const val K_LAT = "map_lat"
    private const val K_LON = "map_lon"
    private const val K_ZOOM = "map_zoom"
    private const val K_HAS_CENTER = "map_has_center"
    private const val K_USER_MOVED = "map_user_moved"
    private const val K_CENTERED = "map_centered_on_user"
    private const val K_DENSITY_MIGRATED = "map_density_v2"
    private const val K_BASE_SCALE = "map_base_scale"

    var lat = 35.0
    var lon = 105.0
    var zoom = 6f
    /** Base-map text multiplier the saved zoom belongs to. */
    var baseScale = 1f
    var hasCenter = false
    var userMoved = false
    var centeredOnUser = false
    var selectedTrain: String? = null
    /** seq of the card-jump request already applied.  Memory only: the view is
     *  re-created on every tab switch and must not replay the old jump. */
    var appliedCenterSeq = 0

    /** Restore the last view; no-op on a fresh install. */
    fun load(context: Context) {
        val p = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        if (!p.getBoolean(K_HAS_CENTER, false)) return
        lat = Double.fromBits(p.getLong(K_LAT, lat.toRawBits()))
        lon = Double.fromBits(p.getLong(K_LON, lon.toRawBits()))
        zoom = p.getFloat(K_ZOOM, zoom)
        baseScale = p.getFloat(K_BASE_SCALE, baseScale)
        hasCenter = true
        userMoved = p.getBoolean(K_USER_MOVED, false)
        /* A restored camera is a deliberate view: do not let the first GPS fix
         * or a new train yank it away again.  The locate button still works. */
        centeredOnUser = true
    }

    /**
     * One-off migration for the density-aware tiles: a zoom number now means
     * 256 dp tiles instead of 256 px, so an old value would show a view about
     * `density` times closer.  Subtract log2(density) once to keep the area
     * the operator left behind; a fresh install is only marked as done.
     */
    fun migrateForDensity(context: Context, density: Float) {
        val p = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        if (p.getBoolean(K_DENSITY_MIGRATED, false)) return
        val hasCenter = p.getBoolean(K_HAS_CENTER, false)
        if (hasCenter && density > 1f) {
            val z = (p.getFloat(K_ZOOM, zoom) - log2(density))
                .coerceIn(3f, RailMapView.MAX_ZOOM)
            zoom = z
            p.edit().putFloat(K_ZOOM, z).apply()
        }
        p.edit().putBoolean(K_DENSITY_MIGRATED, true).apply()
    }

    /** Persist after a drag, pinch, zoom button or programmatic center. */
    fun save(context: Context) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putLong(K_LAT, lat.toRawBits())
            .putLong(K_LON, lon.toRawBits())
            .putFloat(K_ZOOM, zoom)
            .putFloat(K_BASE_SCALE, baseScale)
            .putBoolean(K_HAS_CENTER, hasCenter)
            .putBoolean(K_USER_MOVED, userMoved)
            .putBoolean(K_CENTERED, centeredOnUser)
            .apply()
    }
}
