package com.troilus.uvk10rail

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.drawable.BitmapDrawable
import android.os.AsyncTask
import android.util.AttributeSet
import android.view.GestureDetector
import android.view.MotionEvent
import android.view.ScaleGestureDetector
import android.view.View
import kotlin.math.*

/**
 * Self-drawn slippy map using keyless Amap (Gaode) raster tiles — the same
 * source as the railtnc web page (js/map.js). WGS-84 train fixes are converted
 * to GCJ-02 before drawing (Amap tiles are GCJ-02). Each train's fixes are
 * joined by a thin line in time order, newest gets a label. After 3 tile
 * failures the same points are drawn on a plain projected background.
 */
class RailMapView @JvmOverloads constructor(
    context: Context, attrs: AttributeSet? = null
) : View(context, attrs) {

    private val tile = 256
    private var zoom = 6
    private var centerLat = 35.0
    private var centerLon = 105.0
    private var trains: List<TrainTrack> = emptyList()
    private val tileCache = HashMap<String, Bitmap?>()
    private var tileFails = 0
    private val fallback get() = tileFails >= 3

    /** Set from Compose when a located LBJ row is tapped. */
    var onTrainSelected: ((String) -> Unit)? = null
    /** Guards against re-centering on every recomposition. */
    var appliedCenterSeq: Int = 0
    private var selectedTrain: String? = null
    private data class Hit(val x: Float, val y: Float, val trainNo: String)
    private var hitTargets: List<Hit> = emptyList()

    private val linePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.argb(180, 30, 100, 220); strokeWidth = 5f; style = Paint.Style.STROKE
    }
    private val dotPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.rgb(220, 40, 40) }
    private val newestPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.rgb(255, 120, 0) }
    private val labelPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.rgb(20, 20, 20); textSize = 28f
    }
    private val labelBg = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.argb(190, 255, 255, 255)
    }
    private val badgeFill = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE; style = Paint.Style.FILL
    }
    private val badgeStroke = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.rgb(190, 190, 190); style = Paint.Style.STROKE; strokeWidth = 2f
    }
    private val badgeSelectedStroke = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.rgb(46, 125, 50); style = Paint.Style.STROKE; strokeWidth = 3f
    }

    data class Fix(val lat: Double, val lon: Double, val timeMs: Long)
    data class TrainTrack(val no: String, val fixes: List<Fix>)

    fun setTracks(tracks: List<TrainTrack>) {
        val firstData = trains.isEmpty() && tracks.isNotEmpty()
        trains = tracks
        // Only auto-center on first data.  Recompositions must not fight the
        // user's pan/zoom or a recenter request from the list.
        if (firstData) {
            val newest = tracks.flatMap { it.fixes }.maxByOrNull { it.timeMs }
            if (newest != null) { centerLat = newest.lat; centerLon = newest.lon }
        }
        invalidate()
    }

    // ---- WGS-84 -> GCJ-02 (mirrors js/map.js) ----
    private fun outOfChina(lon: Double, lat: Double) =
        !(lon > 73.66 && lon < 135.05 && lat > 3.86 && lat < 53.55)

    private fun tLat(x: Double, y: Double): Double {
        var r = -100 + 2 * x + 3 * y + 0.2 * y * y + 0.1 * x * y + 0.2 * sqrt(abs(x))
        r += (20 * sin(6 * x * PI) + 20 * sin(2 * x * PI)) * 2 / 3
        r += (20 * sin(y * PI) + 40 * sin(y / 3 * PI)) * 2 / 3
        r += (160 * sin(y / 12 * PI) + 320 * sin(y * PI / 30)) * 2 / 3
        return r
    }
    private fun tLon(x: Double, y: Double): Double {
        var r = 300 + x + 2 * y + 0.1 * x * x + 0.1 * x * y + 0.1 * sqrt(abs(x))
        r += (20 * sin(6 * x * PI) + 20 * sin(2 * x * PI)) * 2 / 3
        r += (20 * sin(x * PI) + 40 * sin(x / 3 * PI)) * 2 / 3
        r += (150 * sin(x / 12 * PI) + 300 * sin(x / 30 * PI)) * 2 / 3
        return r
    }
    private fun wgs2gcj(lat: Double, lon: Double): Pair<Double, Double> {
        if (outOfChina(lon, lat)) return lat to lon
        var dLat = tLat(lon - 105, lat - 35)
        var dLon = tLon(lon - 105, lat - 35)
        val radLat = lat / 180 * PI
        var magic = sin(radLat); magic = 1 - EE * magic * magic
        val sq = sqrt(magic)
        dLat = (dLat * 180) / ((A * (1 - EE)) / (magic * sq) * PI)
        dLon = (dLon * 180) / (A / sq * cos(radLat) * PI)
        return (lat + dLat) to (lon + dLon)
    }

    private fun tileXY(lat: Double, lon: Double, z: Int): Pair<Double, Double> {
        val n = 2.0.pow(z.toDouble())
        val c = lat.coerceIn(-85.0, 85.0)
        val s = sin(c * PI / 180)
        return ((lon + 180) / 360 * n) to ((0.5 - ln((1 + s) / (1 - s)) / (4 * PI)) * n)
    }
    private fun tileUrl(x: Int, y: Int, z: Int): String {
        val n = 2.0.pow(z.toDouble()).toInt()
        val tx = ((x % n) + n) % n
        val ty = y.coerceIn(0, n - 1)
        val host = 1 + (((tx + ty) % 4) + 4) % 4
        return "https://webrd0$host.is.autonavi.com/appmaptile" +
               "?lang=zh_cn&size=1&scale=1&style=7&x=$tx&y=$ty&z=$z"
    }

    private val scrollGesture = GestureDetector(context,
        object : GestureDetector.SimpleOnGestureListener() {
            override fun onScroll(e1: MotionEvent?, e2: MotionEvent, dx: Float, dy: Float): Boolean {
                val c = tileXY(centerLat, centerLon, zoom)
                val ncx = c.first - dx / tile
                val ncy = c.second - dy / tile
                val n = 2.0.pow(zoom.toDouble())
                val lon = ncx / n * 360 - 180
                val lat = atan(sinh(PI * (1 - 2 * ncy / n))) * 180 / PI
                centerLon = lon; centerLat = lat
                invalidate(); return true
            }
        })
    private val scaleGesture = ScaleGestureDetector(context,
        object : ScaleGestureDetector.SimpleOnScaleGestureListener() {
            override fun onScale(d: ScaleGestureDetector): Boolean {
                zoom = (zoom + log2(d.scaleFactor)).roundToInt().coerceIn(3, 17)
                invalidate(); return true
            }
        })

    private val tapGesture = GestureDetector(context,
        object : GestureDetector.SimpleOnGestureListener() {
            override fun onSingleTapUp(e: MotionEvent): Boolean {
                val hit = hitTargets.minByOrNull {
                    (it.x - e.x) * (it.x - e.x) + (it.y - e.y) * (it.y - e.y)
                } ?: return false
                if ((hit.x - e.x) * (hit.x - e.x) + (hit.y - e.y) * (hit.y - e.y) > 40f * 40f) {
                    return false
                }
                selectedTrain = hit.trainNo
                onTrainSelected?.invoke(hit.trainNo)
                invalidate()
                return true
            }
        })

    /** Recenter to a ~0.4 degree span, matching the iOS RAIL map. */
    fun setCenter(lat: Double, lon: Double) {
        if (width > 0) {
            zoom = (log2(360.0 / 0.4 * width / tile.toDouble())).roundToInt().coerceIn(3, 17)
        }
        centerLat = lat
        centerLon = lon
        invalidate()
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(e: MotionEvent): Boolean {
        scaleGesture.onTouchEvent(e)
        scrollGesture.onTouchEvent(e)
        tapGesture.onTouchEvent(e)
        return true
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        canvas.drawColor(Color.rgb(240, 238, 233))
        if (fallback) drawFallback(canvas) else drawTiles(canvas)
        drawTracks(canvas)
    }

    private fun drawTiles(canvas: Canvas) {
        val c = tileXY(centerLat, centerLon, zoom)
        val w = width; val h = height
        val x0 = floor(c.first - w / 2.0 / tile).toInt()
        val x1 = floor(c.first + w / 2.0 / tile).toInt()
        val y0 = floor(c.second - h / 2.0 / tile).toInt()
        val y1 = floor(c.second + h / 2.0 / tile).toInt()
        for (ty in y0..y1) for (tx in x0..x1) {
            val key = "$zoom/$tx/$ty"
            var bmp = tileCache[key]
            if (bmp == null && !tileCache.containsKey(key)) {
                tileCache[key] = null // mark pending
                FetchTile(key, tileUrl(tx, ty, zoom), this).execute()
            }
            val left = ((tx - c.first) * tile + w / 2).toFloat()
            val top = ((ty - c.second) * tile + h / 2).toFloat()
            if (bmp != null) canvas.drawBitmap(bmp, left, top, null)
            else {
                canvas.drawRect(left, top, left + tile, top + tile, labelBg)
            }
        }
    }

    private fun drawFallback(canvas: Canvas) {
        // Plain projected dots/lines only — no tiles. Tracks drawn by drawTracks.
    }

    private fun project(lat: Double, lon: Double): Pair<Float, Float> {
        val c = tileXY(lat, lon, zoom)
        val cc = tileXY(centerLat, centerLon, zoom)
        return (((c.first - cc.first) * tile + width / 2).toFloat() to
                ((c.second - cc.second) * tile + height / 2).toFloat())
    }

    private fun drawTracks(canvas: Canvas) {
        val hits = mutableListOf<Hit>()
        for (track in trains) {
            if (track.fixes.isEmpty()) continue
            val pts = track.fixes.map { fix ->
                val (la, lo) = wgs2gcj(fix.lat, fix.lon)
                project(la, lo)
            }
            if (pts.size >= 2) {
                val path = Path()
                path.moveTo(pts[0].first, pts[0].second)
                for (i in 1 until pts.size) path.lineTo(pts[i].first, pts[i].second)
                canvas.drawPath(path, linePaint)
            }
            val newestIdx = track.fixes.indices.maxByOrNull { track.fixes[it].timeMs } ?: 0
            for (i in pts.indices) {
                canvas.drawCircle(pts[i].first, pts[i].second,
                    if (i == newestIdx) 10f else 6f,
                    if (i == newestIdx) newestPaint else dotPaint)
            }

            // White rounded badge with the train number, like the iOS map.
            val p = pts[newestIdx]
            val text = track.no
            val tw = labelPaint.measureText(text)
            val left = p.first - tw / 2 - 14f
            val right = p.first + tw / 2 + 14f
            val top = p.second - 34f
            val bottom = p.second - 6f
            val rect = RectF(left, top, right, bottom)
            canvas.drawRoundRect(rect, 10f, 10f, badgeFill)
            canvas.drawRoundRect(rect, 10f, 10f,
                if (selectedTrain == track.no) badgeSelectedStroke else badgeStroke)
            canvas.drawText(text,
                p.first - tw / 2,
                (top + bottom) / 2 - (labelPaint.descent() + labelPaint.ascent()) / 2,
                labelPaint)
            hits.add(Hit(p.first, (top + bottom) / 2, track.no))
        }
        hitTargets = hits
    }

    fun tileLoaded(key: String, bmp: Bitmap?) {
        tileCache[key] = bmp
        if (bmp == null) tileFails++
        invalidate()
    }

    private class FetchTile(
        val key: String, val url: String, val view: RailMapView
    ) : AsyncTask<Void, Void, Bitmap?>() {
        override fun doInBackground(vararg p: Void): Bitmap? = try {
            val conn = java.net.URL(url).openConnection()
            conn.connectTimeout = 5000; conn.readTimeout = 5000
            val stream = conn.getInputStream()
            BitmapFactoryCompat.decode(stream).also { stream.close() }
        } catch (e: Exception) { null }

        override fun onPostExecute(result: Bitmap?) = view.tileLoaded(key, result)
    }

    private object BitmapFactoryCompat {
        fun decode(stream: java.io.InputStream): Bitmap? =
            android.graphics.BitmapFactory.decodeStream(stream)
    }

    companion object {
        const val A = 6378245.0
        const val EE = 0.00669342162296594323
    }
}
