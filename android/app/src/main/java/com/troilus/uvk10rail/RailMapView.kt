package com.troilus.uvk10rail

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.util.AttributeSet
import android.view.GestureDetector
import android.view.MotionEvent
import android.view.ScaleGestureDetector
import android.view.View
import kotlin.math.*

/**
 * Self-drawn slippy map using keyless Amap (Gaode) raster tiles — the same
 * source as the railtnc web page (js/map.js).
 *
 * Coordinates: the tile/projection space is GCJ-02 (what Amap serves), so the
 * map center is stored in GCJ-02 too.  Train fixes and the phone fix arrive in
 * WGS-84 and are converted at the call site / at draw time.  Keeping the center
 * in GCJ matters at the 5 km zoom: the WGS/GCJ offset is ~500 m there.
 *
 * Zoom is fractional: tiles come from `floor(zoom)` and are scaled by
 * 2^(zoom-floor) so pinch feels continuous.  Drag moves the content with the
 * finger (GestureDetector's distance is previous-current, hence the plus).
 */
class RailMapView @JvmOverloads constructor(
    context: Context, attrs: AttributeSet? = null
) : View(context, attrs) {

    private val tile = 256
    /** Amap tiles carry their labels at 256 px; draw them at 256 dp so a
     *  street name is the same size as in Amap's own app instead of a third
     *  of it on a 3x phone. */
    private val density = context.resources.displayMetrics.density
    private var labelSizeSp = 13f
    /** Extra multiplier on the base tiles (Settings 底图字号). */
    private var baseScale = MapCameraState.baseScale
    private var zoom = MapCameraState.zoom
    private var centerLat = MapCameraState.lat   // GCJ-02
    private var centerLon = MapCameraState.lon   // GCJ-02
    private var trains: List<TrainTrack> = emptyList()

    private var userLat: Double? = null   // WGS-84
    private var userLon: Double? = null   // WGS-84
    private var userAccuracy = 0f
    private var userMoved = MapCameraState.userMoved
    private var centeredOnUser = MapCameraState.centeredOnUser
    private var pendingUserCenter = false
    /** OpenRailwayMap overlay (Settings); translucent rail lines over Amap. */
    private var railOverlay = true
    /** Any visible Amap tile still missing; overlay downloads wait for it. */
    private var basePending = true

    /** Guards against re-centering on every recomposition.  Restored from the
     *  state object: the view is re-created on every tab switch and an old
     *  card-jump request must not fire again. */
    var appliedCenterSeq: Int = MapCameraState.appliedCenterSeq
    /** Highlighted train (set when a record card is tapped, never on the map). */
    private var selectedTrain: String? = MapCameraState.selectedTrain

    init {
        TileStore.init(context.applicationContext)
    }

    /** History positions older than this are not drawn any more. */
    private val historyMs = 2 * 60 * 60 * 1000L

    private val dotPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.rgb(160, 168, 178) }
    private val newestPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.rgb(255, 120, 0) }
    private val labelPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.rgb(20, 20, 20); textSize = labelSizeSp * density
    }
    private val labelBg = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.argb(190, 255, 255, 255)
    }
    private val badgeFill = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE; style = Paint.Style.FILL
    }
    private val badgeStroke = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.rgb(190, 190, 190); style = Paint.Style.STROKE
        strokeWidth = 1.2f * density
    }
    private val badgeSelectedStroke = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.rgb(46, 125, 50); style = Paint.Style.STROKE
        strokeWidth = 1.8f * density
    }
    private val tilePaint = Paint(Paint.FILTER_BITMAP_FLAG)
    private val userPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.rgb(21, 101, 192)
    }
    private val userHalo = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE
    }
    private val accuracyPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.argb(40, 21, 101, 192); style = Paint.Style.FILL
    }
    private val ormPaint = Paint(Paint.FILTER_BITMAP_FLAG)
    private val attributionPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.rgb(55, 71, 79); textSize = 10f * density
    }
    private val attributionBg = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.argb(175, 255, 255, 255)
    }

    /** Turn the rail overlay on/off without re-creating the view. */
    fun setRailOverlay(on: Boolean) {
        if (railOverlay == on) return
        railOverlay = on
        invalidate()
    }

    /** Train-number badge size in sp; the bubble scales with the text. */
    fun setLabelSize(sp: Float) {
        val v = sp.coerceIn(8f, 20f)
        if (v == labelSizeSp) return
        labelSizeSp = v
        labelPaint.textSize = v * density
        invalidate()
    }

    /**
     * Base-map text multiplier (Settings 底图字号).  Bigger tiles mean a
     * smaller area at the same zoom, so the zoom is compensated by the ratio:
     * the operator keeps the same place and range, only the street names grow.
     */
    fun setBaseScale(scale: Float) {
        val v = scale.coerceIn(0.5f, 1.5f)
        if (v == baseScale) return
        zoom = (zoom - log2(v / baseScale)).coerceIn(3f, MAX_ZOOM)
        baseScale = v
        persistCamera()
        invalidate()
    }

    data class Fix(val lat: Double, val lon: Double, val timeMs: Long)
    data class TrainTrack(val no: String, val fixes: List<Fix>)

    fun setTracks(tracks: List<TrainTrack>) {
        /* Two-hour window: older fixes are history the operator cannot use and
         * they pile up across days.  No connecting line: the radio reports a
         * position, not a track, and a polyline between two reports reads as
         * "the train went this way", which is a guess. */
        val now = System.currentTimeMillis()
        trains = tracks
            .map { t -> t.copy(fixes = t.fixes.filter { now - it.timeMs <= historyMs }) }
            .filter { it.fixes.isNotEmpty() }
        // Only auto-center on first data, and only while the user has not
        // moved the map and no phone fix has arrived yet.
        if (!MapCameraState.hasCenter && userLat == null && !userMoved && !centeredOnUser) {
            val newest = trains.flatMap { it.fixes }.maxByOrNull { it.timeMs }
            if (newest != null) {
                val (la, lo) = wgs2gcj(newest.lat, newest.lon)
                centerLat = la
                centerLon = lo
                zoom = (zoomForMeters(5000.0, la, height.coerceAtLeast(600)) + ZOOM_BOOST)
                    .coerceAtMost(MAX_ZOOM)
                MapCameraState.hasCenter = true
                persistCamera()
            }
        }
        invalidate()
    }

    private fun persistCamera() {
        MapCameraState.lat = centerLat
        MapCameraState.lon = centerLon
        MapCameraState.zoom = zoom
        MapCameraState.baseScale = baseScale
        MapCameraState.userMoved = userMoved
        MapCameraState.centeredOnUser = centeredOnUser
        MapCameraState.selectedTrain = selectedTrain
        MapCameraState.save(context)
    }

    /** Phone fix (WGS-84): draw the dot; center once on the first fix. */
    fun setUserLocation(lat: Double, lon: Double, accuracy: Float) {
        userLat = lat
        userLon = lon
        userAccuracy = accuracy
        if (!userMoved && !centeredOnUser) {
            if (height == 0) pendingUserCenter = true else {
                centerOnUser()
                persistCamera()
            }
        }
        invalidate()
    }

    /** Recenter on the phone fix; returns false when there is no fix yet. */
    fun recenterOnUser(): Boolean {
        if (userLat == null || userLon == null) return false
        userMoved = false
        centerOnUser()
        persistCamera()
        invalidate()
        return true
    }

    fun zoomIn() {
        userMoved = true
        zoom = (zoom + 1f).coerceAtMost(MAX_ZOOM)
        persistCamera()
        invalidate()
    }

    fun zoomOut() {
        userMoved = true
        zoom = (zoom - 1f).coerceAtLeast(3f)
        persistCamera()
        invalidate()
    }

    /** Recenter to a 5 km diameter around a train fix (WGS-84). */
    fun setCenter(lat: Double, lon: Double) {
        userMoved = true
        centeredOnUser = true
        MapCameraState.hasCenter = true
        val (la, lo) = wgs2gcj(lat, lon)
        centerLat = la
        centerLon = lo
        zoom = (zoomForMeters(5000.0, la, height.coerceAtLeast(600)) + ZOOM_BOOST)
            .coerceAtMost(MAX_ZOOM)
        persistCamera()
        invalidate()
    }

    private fun centerOnUser() {
        val lat = userLat ?: return
        val lon = userLon ?: return
        val (la, lo) = wgs2gcj(lat, lon)
        centerLat = la
        centerLon = lo
        zoom = (zoomForMeters(5000.0, la, height.coerceAtLeast(600)) + ZOOM_BOOST)
            .coerceAtMost(MAX_ZOOM)
        centeredOnUser = true
        MapCameraState.hasCenter = true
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

    /** Inverse of wgs2gcj by fixed-point iteration (2-3 passes converge to
     *  well under a metre, which is all the overlay needs). */
    private fun gcj2wgs(lat: Double, lon: Double): Pair<Double, Double> {
        if (outOfChina(lon, lat)) return lat to lon
        var wLat = lat
        var wLon = lon
        repeat(3) {
            val (gLat, gLon) = wgs2gcj(wLat, wLon)
            wLat += lat - gLat
            wLon += lon - gLon
        }
        return wLat to wLon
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
        return "https://wprd0$host.is.autonavi.com/appmaptile" +
               "?lang=zh_cn&size=1&scale=1&style=7&x=$tx&y=$ty&z=$z"
    }

    /** Highest tile level the server actually serves; deeper zooms scale the
     *  last real level instead of asking for tiles that do not exist. */
    private fun tileZoom(): Int = floor(zoom).toInt().coerceIn(3, MAX_TILE_Z)
    private fun tileScale(): Float =
        2.0.pow((zoom - tileZoom().toFloat()).toDouble()).toFloat()

    /** Screen zoom that shows `meters` across the view height.  Tiles are
     *  drawn at 256 dp, so the resolution per tile pixel is density times the
     *  metres per screen pixel. */
    private fun zoomForMeters(meters: Double, lat: Double, viewHeightPx: Int): Float {
        val mpp = meters * density * baseScale /
            viewHeightPx.coerceAtLeast(1).toDouble()
        val z = log2(156543.03392 * cos(lat * PI / 180.0) / mpp)
        return z.toFloat().coerceIn(3f, MAX_ZOOM)
    }

    private val scrollGesture = GestureDetector(context,
        object : GestureDetector.SimpleOnGestureListener() {
            override fun onScroll(
                e1: MotionEvent?, e2: MotionEvent, distanceX: Float, distanceY: Float
            ): Boolean {
                userMoved = true
                val z = tileZoom()
                val scale = tileScale()
                val tilePx = (tile * density * baseScale * scale).toDouble()
                val c = tileXY(centerLat, centerLon, z)
                // distance is previous-current: moving the finger right (negative
                // distanceX) must move the content right, i.e. decrease the
                // center tile coordinate.  Hence the plus.
                val ncx = c.first + distanceX.toDouble() / tilePx
                val ncy = c.second + distanceY.toDouble() / tilePx
                val n = 2.0.pow(z.toDouble())
                centerLon = ncx / n * 360 - 180
                centerLat = atan(sinh(PI * (1 - 2 * ncy / n))) * 180 / PI
                invalidate()
                return true
            }
        })
    private val scaleGesture = ScaleGestureDetector(context,
        object : ScaleGestureDetector.SimpleOnScaleGestureListener() {
            override fun onScale(d: ScaleGestureDetector): Boolean {
                userMoved = true
                zoom = (zoom + log2(d.scaleFactor)).coerceIn(3f, MAX_ZOOM)
                invalidate()
                return true
            }
        })

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(e: MotionEvent): Boolean {
        scaleGesture.onTouchEvent(e)
        if (e.pointerCount == 1 && !scaleGesture.isInProgress) {
            scrollGesture.onTouchEvent(e)
        }
        /* Remember where the operator left the map: the tab branch recreates
         * this view, and losing the camera made it jump back on every switch. */
        if (e.actionMasked == MotionEvent.ACTION_UP ||
            e.actionMasked == MotionEvent.ACTION_CANCEL
        ) {
            persistCamera()
        }
        return true
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        if (pendingUserCenter && userLat != null) {
            pendingUserCenter = false
            centerOnUser()
        }
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        canvas.drawColor(Color.rgb(234, 242, 251))
        drawTiles(canvas)
        drawRailOverlay(canvas)
        drawUser(canvas)
        drawTracks(canvas)
    }

    /** Tiles come from TileStore, which survives this view: switching tabs
     *  re-creates RailMapView but not the bitmap/disk cache, so a revisited
     *  area paints from memory instead of hitting the network again. */
    private fun drawTiles(canvas: Canvas) {
        val z = tileZoom()
        val scale = tileScale()
        val tilePx = (tile * density * baseScale * scale).toDouble()
        val c = tileXY(centerLat, centerLon, z)
        val w = width
        val h = height
        val x0 = floor(c.first - w / 2.0 / tilePx).toInt()
        val x1 = floor(c.first + w / 2.0 / tilePx).toInt()
        val y0 = floor(c.second - h / 2.0 / tilePx).toInt()
        val y1 = floor(c.second + h / 2.0 / tilePx).toInt()
        var missing = false
        for (ty in y0..y1) for (tx in x0..x1) {
            val key = "$z/$tx/$ty"
            val bmp = TileStore.get(key)
            if (bmp == null) {
                missing = true
                TileStore.request(key, tileUrl(tx, ty, z)) { b -> tileLoaded(b) }
            }
            val left = ((tx - c.first) * tilePx + w / 2).toFloat()
            val top = ((ty - c.second) * tilePx + h / 2).toFloat()
            val right = (left + tilePx).toFloat()
            val bottom = (top + tilePx).toFloat()
            if (bmp != null) {
                canvas.drawBitmap(bmp, null, RectF(left, top, right, bottom), tilePaint)
            } else {
                canvas.drawRect(left, top, right, bottom, labelBg)
            }
        }
        /* "Street first, rail after": the overlay only starts downloading once
         * every visible Amap tile is in memory.  Already-cached rail tiles are
         * still drawn while the base is missing. */
        basePending = missing
    }

    /**
     * OpenRailwayMap overlay: transparent 512 px tiles with rail lines/signals.
     *
     * OSM data is WGS-84 while the Amap base map is GCJ-02, so the tile grid
     * does not line up: in China the same x/y is shifted by roughly 500 m.  Each
     * tile is therefore placed by its own centre converted to GCJ, which keeps
     * the lines on the tracks at every zoom (the offset changes by only a few
     * metres across one tile).
     */
    private fun drawRailOverlay(canvas: Canvas) {
        if (!railOverlay || width <= 0 || height <= 0) return
        /* Below z10 the lines are a pixel wide and unreadable; skipping also
         * avoids requesting dozens of tiles for one screen. */
        if (zoom < ORM_MIN_ZOOM) return
        val z = floor(zoom).toInt().coerceIn(ORM_MIN_ZOOM.toInt(), ORM_MAX_Z)
        val scale = 2.0.pow((zoom - z).toDouble()).toFloat()
        val tilePx = tile * density * baseScale * scale
        val half = (tilePx / 2).toFloat()
        val n = 1 shl z
        val nd = n.toDouble()
        val c = tileXY(centerLat, centerLon, z)
        val halfW = width / 2.0 / tilePx
        val halfH = height / 2.0 / tilePx

        fun toWgs(tx: Double, ty: Double): Pair<Double, Double> {
            val lon = tx / nd * 360 - 180
            val lat = atan(sinh(PI * (1 - 2 * ty / nd))) * 180 / PI
            return gcj2wgs(lat, lon)
        }

        val nw = toWgs(c.first - halfW, c.second - halfH)
        val se = toWgs(c.first + halfW, c.second + halfH)
        val latMax = maxOf(nw.first, se.first)
        val latMin = minOf(nw.first, se.first)
        val lonMin = minOf(nw.second, se.second)
        val lonMax = maxOf(nw.second, se.second)
        val x0 = floor((lonMin + 180) / 360 * nd).toInt() - 1
        val x1 = floor((lonMax + 180) / 360 * nd).toInt() + 1
        val y0 = floor(tileY(latMax, nd)).toInt() - 1
        val y1 = floor(tileY(latMin, nd)).toInt() + 1

        var issued = 0
        var missing = 0
        for (ty in maxOf(0, y0)..minOf(n - 1, y1)) {
            for (tx in x0..x1) {
                val wx = ((tx % n) + n) % n
                val key = "orm/$z/$wx/$ty"
                val bmp = TileStore.get(key, TileStore.Lane.OVERLAY)
                if (bmp == null) {
                    missing++
                    /* Wait for the street map, then start at most a dozen rail
                     * tiles per frame so the queue stays short.  Never call
                     * back with null: that used to invalidate in a loop. */
                    if (!basePending && issued < ORM_PER_FRAME) {
                        issued++
                        TileStore.request(
                            key, ormUrl(wx, ty, z), TileStore.Lane.OVERLAY
                        ) { b -> if (b != null) postInvalidateOnAnimation() }
                    }
                    continue
                }
                val cx = (wx + 0.5) / nd * 360 - 180
                val cy = atan(sinh(PI * (1 - 2 * (ty + 0.5) / nd))) * 180 / PI
                val (ga, go) = wgs2gcj(cy, cx)
                val pc = tileXY(ga, go, z)
                val sx = ((pc.first - c.first) * tilePx + width / 2.0).toFloat()
                val sy = ((pc.second - c.second) * tilePx + height / 2.0).toFloat()
                canvas.drawBitmap(
                    bmp, null,
                    RectF(sx - half, sy - half, sx + half, sy + half),
                    ormPaint
                )
            }
        }
        /* This level is complete: quietly fetch the next one so pinching in
         * does not show a fresh round of empty space.  Six tiles per frame. */
        if (missing == 0 && !basePending && z < ORM_MAX_Z) {
            val z2 = z + 1
            val n2 = 1 shl z2
            val nd2 = n2.toDouble()
            val px0 = floor((lonMin + 180) / 360 * nd2).toInt() - 1
            val px1 = floor((lonMax + 180) / 360 * nd2).toInt() + 1
            val py0 = floor(tileY(latMax, nd2)).toInt() - 1
            val py1 = floor(tileY(latMin, nd2)).toInt() + 1
            var queued = 0
            outer@ for (ty in maxOf(0, py0)..minOf(n2 - 1, py1)) {
                for (tx in px0..px1) {
                    if (queued >= ORM_PREFETCH) break@outer
                    val wx = ((tx % n2) + n2) % n2
                    val key = "orm/$z2/$wx/$ty"
                    if (TileStore.get(key, TileStore.Lane.OVERLAY) != null) continue
                    TileStore.request(key, ormUrl(wx, ty, z2), TileStore.Lane.OVERLAY)
                    queued++
                }
            }
        }
        drawAttribution(canvas)
    }

    private fun tileY(lat: Double, nd: Double): Double {
        val c = lat.coerceIn(-85.0, 85.0)
        val s = sin(c * PI / 180)
        return (0.5 - ln((1 + s) / (1 - s)) / (4 * PI)) * nd
    }

    private fun ormUrl(x: Int, y: Int, z: Int): String =
        "https://tiles.openrailwaymap.org/standard/$z/$x/$y.png"

    /** ODbL / CC-BY-SA attribution for the overlay; required while it is on. */
    private fun drawAttribution(canvas: Canvas) {
        val text = "© OpenRailwayMap · © OpenStreetMap"
        val tw = attributionPaint.measureText(text)
        val fm = attributionPaint.fontMetrics
        val left = 8f * density
        val baseline = height - 8f * density
        canvas.drawRoundRect(
            RectF(
                left - 4f * density,
                baseline + fm.ascent - 2f * density,
                left + tw + 4f * density,
                baseline + fm.descent + 2f * density
            ),
            4f * density, 4f * density, attributionBg
        )
        canvas.drawText(text, left, baseline, attributionPaint)
    }

    private fun drawUser(canvas: Canvas) {
        val lat = userLat ?: return
        val lon = userLon ?: return
        val (la, lo) = wgs2gcj(lat, lon)
        val (x, y) = project(la, lo)
        if (userAccuracy > 0f) {
            val z = tileZoom()
            val scale = tileScale()
            val mpp = 156543.03392 * cos(la * PI / 180.0) /
                    (2.0.pow(z.toDouble()) * scale.toDouble() * density * baseScale)
            val r = (userAccuracy.toDouble() / mpp).toFloat()
                .coerceIn(6f * density, 3000f)
            canvas.drawCircle(x, y, r, accuracyPaint)
        }
        canvas.drawCircle(x, y, 4.5f * density, userHalo)
        canvas.drawCircle(x, y, 3f * density, userPaint)
    }

    /** Projection takes GCJ-02 coordinates (the tile space). */
    private fun project(lat: Double, lon: Double): Pair<Float, Float> {
        val z = tileZoom()
        val scale = tileScale()
        val tilePx = (tile * density * baseScale * scale).toDouble()
        val c = tileXY(lat, lon, z)
        val cc = tileXY(centerLat, centerLon, z)
        return (((c.first - cc.first) * tilePx + width / 2).toFloat() to
                ((c.second - cc.second) * tilePx + height / 2).toFloat())
    }

    private fun drawTracks(canvas: Canvas) {
        val ts = labelPaint.textSize
        val dotR = 3f * density
        val newestR = 5f * density
        val padX = ts * 0.5f
        val badgeH = ts * 1.5f
        val gap = ts * 0.4f
        val corner = badgeH * 0.3f
        for (track in trains) {
            if (track.fixes.isEmpty()) continue
            val pts = track.fixes.map { fix ->
                val (la, lo) = wgs2gcj(fix.lat, fix.lon)
                project(la, lo)
            }
            val newestIdx = track.fixes.indices.maxByOrNull { track.fixes[it].timeMs } ?: 0
            for (i in pts.indices) {
                canvas.drawCircle(pts[i].first, pts[i].second,
                    if (i == newestIdx) newestR else dotR,
                    if (i == newestIdx) newestPaint else dotPaint)
            }

            // White rounded badge with the train number, like the iOS map.
            val p = pts[newestIdx]
            val text = track.no
            val tw = labelPaint.measureText(text)
            val left = p.first - tw / 2 - padX
            val right = p.first + tw / 2 + padX
            val bottom = p.second - newestR - gap
            val top = bottom - badgeH
            val rect = RectF(left, top, right, bottom)
            canvas.drawRoundRect(rect, corner, corner, badgeFill)
            canvas.drawRoundRect(rect, corner, corner,
                if (selectedTrain == track.no) badgeSelectedStroke else badgeStroke)
            canvas.drawText(text,
                p.first - tw / 2,
                (top + bottom) / 2 - (labelPaint.descent() + labelPaint.ascent()) / 2,
                labelPaint)
        }
    }

    /** Called from a TileStore worker thread: repaint on the UI thread. */
    private fun tileLoaded(bmp: Bitmap?) {
        if (bmp != null) postInvalidateOnAnimation()
    }

    companion object {
        const val A = 6378245.0
        const val EE = 0.00669342162296594323
        /** Deepest tile level wprd actually serves (z=18 = ~0.6 m/px). */
        const val MAX_TILE_Z = 18
        /** OpenRailwayMap still serves z=19, one level past the base map. */
        const val ORM_MAX_Z = 19
        /** Below this zoom the rail lines are unreadable; skip the layer. */
        const val ORM_MIN_ZOOM = 11f
        /** Rail tiles started per frame, so the queue never floods. */
        const val ORM_PER_FRAME = 12
        /** Next-level tiles fetched in the background once this one is done. */
        const val ORM_PREFETCH = 6
        /** Display zoom may go past the tile level; the last real level is
         *  scaled up (overzoom) so pinch keeps working at street level. */
        const val MAX_ZOOM = 19f
        /** Default centering is this many levels closer than the old 5 km
         *  frame, per the operator's field request. */
        const val ZOOM_BOOST = 2f
    }
}
