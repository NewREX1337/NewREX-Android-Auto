// NewREX Android Auto — Copyright (C) 2026 NewREX — GPL-3.0-or-later (bkz. NOTICE.md)
// Araç Göstergesi uygulamasındaki (aynı geliştirici) haritadan sadeleştirilerek uyarlandı.
package com.newrex.auto.ui

import android.content.Context
import android.graphics.Canvas
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RadialGradient
import android.graphics.Shader
import android.location.Location
import android.os.Handler
import android.os.Looper
import android.view.View
import android.widget.FrameLayout
import com.newrex.auto.DriveState
import org.maplibre.android.MapLibre
import org.maplibre.android.camera.CameraPosition
import org.maplibre.android.camera.CameraUpdateFactory
import org.maplibre.android.geometry.LatLng
import org.maplibre.android.maps.MapLibreMap
import org.maplibre.android.maps.MapLibreMapOptions
import org.maplibre.android.maps.MapView
import org.maplibre.android.maps.Style
import org.maplibre.android.style.sources.GeoJsonSource
import org.maplibre.geojson.Feature
import org.maplibre.geojson.LineString
import org.maplibre.geojson.Point
import java.util.Locale

/**
 * Göstergenin ortasındaki harita: OpenFreeMap'in ücretsiz vektör haritası, yazısız gece stili. Konum işareti alt
 * ortada sabit durur, harita gidiş yönüne döner ve konumlar arası yumuşakça kayar. Harita bilgisi internetten gelir; konum hiçbir yere gönderilmez (sadece harita parçaları
 * indirilir).
 */
class DashMap(context: Context) : FrameLayout(context) {
    private val mapView: MapView
    private var map: MapLibreMap? = null
    private var style: Style? = null
    private var lastFix: Location? = null
    private var lastDest: Triple<Double, Double, String>? = null
    private var bearing = 0.0
    private var destroyed = false
    private val handler = Handler(Looper.getMainLooper())
    private val overlay = Marker(context)

    /** Kullanıcı haritayı elle kaydırınca bu ana kadar takip durur ("konumuma dön" ya da 30 sn sonra döner). */
    private var freeUntil = 0L
    /** Kullanıcının seçtiği yakınlık; null ise hıza göre otomatik. */
    private var userZoom: Double? = null
    private val dd = context.resources.displayMetrics.density
    private val recenterBtn = context.circleButton(com.newrex.auto.R.drawable.ic_place, 50, bg = 0xE6101218.toInt(), tint = gaugeAccent()) { recenter() }
        .apply { visibility = View.INVISIBLE }
    private val rotateModeBtn = android.widget.FrameLayout(context).apply {
        addView(context.circleButton(com.newrex.auto.R.drawable.ic_explore, 50, bg = 0xF02A3042.toInt()) { setRotateMode(!rotateMode) },
            LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
    }
    /** Çevirme modu açık mı. */
    private var rotateMode = false
    private val rotateOff = Runnable { setRotateMode(false) }

    /**
     * Çevirme modu: Android Auto iki parmakla çevirmeyi uygulamalara iletmiyor; bu modda tek parmakla sağa-sola (ya da
     * yukarı-aşağı) kaydırmak haritayı döndürür. 4 sn dokunulmazsa ya da düğmeye yeniden basılınca kapanır.
     */
    private fun setRotateMode(on: Boolean) {
        rotateMode = on
        handler.removeCallbacks(rotateOff)
        rotateModeBtn.background = if (on) rounded(0, 25 * dd, (3 * dd).toInt(), gaugeAccent()) else null
        if (on) {
            handler.postDelayed(rotateOff, 4000)
            MapGestures.onScroll = rotateScroll
            setFree(true)
        } else if (MapGestures.onScroll === rotateScroll) MapGestures.onScroll = null
        invalidate()
    }

    private val rotateScroll: (Float, Float) -> Boolean = { dx, dy ->
        val m = map
        if (!rotateMode || m == null) false
        else {
            // Kaydırma miktarı derece olarak (yatay ve dikey birlikte; ekranın genişliği kadar kaydırma ≈ 180°)
            val deg = (dx - dy) * 180.0 / width.coerceAtLeast(1)
            m.moveCamera(CameraUpdateFactory.bearingTo((m.cameraPosition.bearing + deg + 360.0) % 360.0))
            setFree(true)
            handler.removeCallbacks(rotateOff)
            handler.postDelayed(rotateOff, 4000)
            true
        }
    }

    /** Çevirme düğmeleri (sola/sağa 30°): harita çok darsa (yanda kart açıkken) gizlenir, yazıların üstüne binmesin. */
    private val rotateRow = android.widget.LinearLayout(context)
    /**
     * Haritanın en sağında, dikeyde ortalı: en sağda büyüt / küçült / konumuma dön, hemen solunda sola / sağa çevir.
     * Araçta parmakla rahat basılsın diye büyük (50 dp).
     */
    private val controls = android.widget.LinearLayout(context).apply {
        orientation = android.widget.LinearLayout.HORIZONTAL
        gravity = android.view.Gravity.CENTER_VERTICAL
        val s = (50 * dd).toInt(); val g = (10 * dd).toInt()
        val bg = 0xF02A3042.toInt()   // koyu haritada belli olsun
        addView(rotateRow.apply {
            orientation = android.widget.LinearLayout.VERTICAL
            // Çevirme modu: açıkken haritayı tek parmakla sağa/sola kaydırmak onu döndürür
            addView(rotateModeBtn, lp(s, s).margins(b = g))
            addView(context.circleButton(com.newrex.auto.R.drawable.ic_rotate_left, 50, bg = bg) { rotateBy(-30.0) }, lp(s, s))
            addView(context.circleButton(com.newrex.auto.R.drawable.ic_rotate_right, 50, bg = bg) { rotateBy(30.0) }, lp(s, s).margins(t = g))
        }, lp(WRAP, WRAP).margins(r = g))
        addView(android.widget.LinearLayout(context).apply {
            orientation = android.widget.LinearLayout.VERTICAL
            addView(context.circleButton(com.newrex.auto.R.drawable.ic_add, 50, bg = bg) { zoomBy(1.0) }, lp(s, s))
            addView(context.circleButton(com.newrex.auto.R.drawable.ic_remove, 50, bg = bg) { zoomBy(-1.0) }, lp(s, s).margins(t = g))
            addView(recenterBtn, lp(s, s).margins(t = g))
        }, lp(WRAP, WRAP))
    }
    private val freeEnd = Runnable { recenter() }

    private fun following() = android.os.SystemClock.uptimeMillis() >= freeUntil

    private fun setFree(free: Boolean) {
        handler.removeCallbacks(freeEnd)
        if (free) {
            freeUntil = android.os.SystemClock.uptimeMillis() + 30_000
            handler.postDelayed(freeEnd, 30_000)
        } else freeUntil = 0L
        recenterBtn.visibility = if (free) View.VISIBLE else View.INVISIBLE
        // Konum noktası sadece elle gezinirken: takipte ok işareti konumu gösterir; ikisi birden olunca kamera kayarken
        // nokta okun önünde "rastgele işaret" gibi görünüyordu
        style?.getLayer("me")?.setProperties(org.maplibre.android.style.layers.PropertyFactory.visibility(if (free) "visible" else "none"))
        if (overlay.free != free) { overlay.free = free; overlay.invalidate() }
        invalidate()
    }

    private fun recenter() {
        setFree(false)
        lastFix = null
        follow()
    }

    /** + / − tuşları ve araç ekranında iki parmakla büyütme. */
    /** Düğmeler görünsün mü (Sport göstergedeki küçük haritada yazıların üstüne binmesin diye kapatılır). */
    var showControls = true
        set(v) { field = v; controls.visibility = if (v) View.VISIBLE else View.GONE }

    /** Sağ kenardan bu oranda içeride durur (gösterge kenarı haritayı soldurduğunda +/- görünür kalsın). */
    var controlsInsetFrac = 0f
        set(v) { field = v; placeControls() }

    private fun placeControls() {
        val lp = controls.layoutParams as? LayoutParams ?: return
        lp.rightMargin = (10 * resources.displayMetrics.density).toInt() + (width * controlsInsetFrac).toInt()
        controls.layoutParams = lp
        rotateRow.visibility = if (width in 1 until (300 * dd).toInt()) View.GONE else View.VISIBLE
    }

    fun zoomBy(dz: Double) {
        val m = map ?: return
        val z = (m.cameraPosition.zoom + dz).coerceIn(4.0, 19.0)
        if (following()) userZoom = z
        m.easeCamera(CameraUpdateFactory.zoomTo(z), 300)
    }

    // Harita üstündeki kaydırma haritanındır: sayfa (yolculuk geçmişine geçiş) burada başlamasın
    override fun canScrollVertically(direction: Int) = map != null
    override fun canScrollHorizontally(direction: Int) = map != null

    override fun dispatchTouchEvent(e: android.view.MotionEvent): Boolean {
        if (e.actionMasked == android.view.MotionEvent.ACTION_DOWN) parent?.requestDisallowInterceptTouchEvent(true)
        val handled = super.dispatchTouchEvent(e)
        // Haritanın kendisi kaydırıldıysa (tuşlar değil) takip bir süre durur
        if (e.actionMasked == android.view.MotionEvent.ACTION_MOVE && map != null) {
            val onControls = e.x >= controls.left && e.x <= controls.right && e.y >= controls.top && e.y <= controls.bottom
            if (!onControls) setFree(true)
        }
        return handled
    }

    // Telefondan paylaşılan hedef: üstte ad ve kalan mesafe, çarpıyla silinir
    private val destText = context.label("", 16f, bold = true)
    private val destLabel = android.widget.LinearLayout(context).apply {
        orientation = android.widget.LinearLayout.HORIZONTAL
        gravity = android.view.Gravity.CENTER_VERTICAL
        val dd = context.resources.displayMetrics.density
        setPadding((14 * dd).toInt(), (4 * dd).toInt(), (4 * dd).toInt(), (4 * dd).toInt())
        background = rounded(0xCC101218.toInt(), 18 * dd, (1 * dd).toInt(), Palette.withAlpha(gaugeAccent(), 0x88))
        addView(context.icon(com.newrex.auto.R.drawable.ic_place, 16, gaugeAccent()), lp((16 * dd).toInt(), (16 * dd).toInt()).margins(r = (8 * dd).toInt()))
        addView(destText)
        addView(context.circleButton(com.newrex.auto.R.drawable.ic_close, 28, bg = 0x26FFFFFF) { com.newrex.auto.data.Prefs.clearDestination() },
            lp((28 * dd).toInt(), (28 * dd).toInt()).margins(l = (10 * dd).toInt()))
        visibility = View.GONE
    }
    private val tick = object : Runnable {
        override fun run() { follow(); handler.postDelayed(this, 1000) }
    }

    init {
        MapLibre.getInstance(context.applicationContext)
        val opts = MapLibreMapOptions.createFromAttributes(context)
            .textureMode(true).translucentTextureSurface(true).attributionEnabled(false).logoEnabled(false).compassEnabled(false)
        mapView = MapView(context, opts)
        addView(mapView, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
        addView(overlay, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
        addView(controls, LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT,
            android.view.Gravity.END or android.view.Gravity.CENTER_VERTICAL).apply { rightMargin = (10 * context.resources.displayMetrics.density).toInt() })
        addOnLayoutChangeListener { _, l, _, r, _, ol, _, or_, _ -> if (r - l != or_ - ol) placeControls() }
        addView(destLabel, LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT,
            android.view.Gravity.TOP or android.view.Gravity.CENTER_HORIZONTAL).apply { topMargin = (44 * resources.displayMetrics.density).toInt() })
        mapView.onCreate(null)
        // Araç ekranında 30 kare/sn yeterli; telefonun işlemcisi ve pili korunur
        runCatching { mapView.setMaximumFps(30) }
        mapView.getMapAsync { m ->
            if (destroyed) return@getMapAsync
            map = m
            m.uiSettings.setAllGesturesEnabled(false)
            m.uiSettings.isScrollGesturesEnabled = true
            m.uiSettings.isZoomGesturesEnabled = true
            m.uiSettings.isDoubleTapGesturesEnabled = true
            m.uiSettings.isAttributionEnabled = false
            m.uiSettings.isLogoEnabled = false
            loadStyle()
        }
    }

    // Kenarlar arka plana yumuşakça karışsın (kutu gibi durmasın): harita bir katmanda çizilip kenarları saydamlaşır
    private val maskPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { xfermode = android.graphics.PorterDuffXfermode(android.graphics.PorterDuff.Mode.DST_IN) }

    init { setLayerType(View.LAYER_TYPE_HARDWARE, null) }

    private var maskX: Shader? = null
    private var maskY: Shader? = null

    override fun onSizeChanged(w: Int, h: Int, ow: Int, oh: Int) {
        super.onSizeChanged(w, h, ow, oh)
        maskX = LinearGradient(0f, 0f, w.toFloat(), 0f, intArrayOf(0, 0xFF000000.toInt(), 0xFF000000.toInt(), 0),
            floatArrayOf(0f, 0.22f, 0.78f, 1f), Shader.TileMode.CLAMP)
        maskY = LinearGradient(0f, 0f, 0f, h.toFloat(), intArrayOf(0, 0xFF000000.toInt(), 0xFF000000.toInt(), 0),
            floatArrayOf(0f, 0.3f, 0.8f, 1f), Shader.TileMode.CLAMP)
    }

    override fun dispatchDraw(canvas: Canvas) {
        super.dispatchDraw(canvas)
        val w = width.toFloat(); val h = height.toFloat()
        if (w <= 0 || h <= 0) return
        maskPaint.shader = maskX
        canvas.drawRect(0f, 0f, w, h, maskPaint)
        maskPaint.shader = maskY
        canvas.drawRect(0f, 0f, w, h, maskPaint)
        // Hedef etiketi soluklaşmasın: maskeden sonra yeniden çizilir
        if (destLabel.visibility == View.VISIBLE) drawChild(canvas, destLabel, drawingTime)
        if (controls.visibility == View.VISIBLE) drawChild(canvas, controls, drawingTime)
    }

    /** Yüklü stilin anahtarı (harita rengi, tema rengi, trafik var mı); değişince stil yeniden yüklenir. */
    private var styleKey = ""
    private fun currentStyleKey() = "${com.newrex.auto.data.Prefs.mapStyle}|${gaugeAccent()}|${com.newrex.auto.data.TomTom.has}"

    /** Stili (yeniden) yükler; rota ve hedef yeni stile yeniden çizilir. */
    fun loadStyle() {
        val m = map ?: return
        styleKey = currentStyleKey()
        style = null
        destKey = null
        m.setStyle(Style.Builder().fromJson(styleJson())) { st ->
            style = st
            lastFix = null
            follow(force = true)
            if (!following()) st.getLayer("me")?.setProperties(org.maplibre.android.style.layers.PropertyFactory.visibility("visible"))
        }
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        if (destroyed) return
        // Bu arada harita rengi / tema / TomTom anahtarı değiştiyse yeni haliyle açılsın
        if (map != null && styleKey != currentStyleKey()) loadStyle()
        mapView.onStart(); mapView.onResume(); running = true
        handler.post(tick)
        pinch = { fx, fy, f -> pinchZoom(fx, fy, f) }
        MapGestures.onScale = pinch
    }

    /**
     * Sayfa gizlenip yeniden gösterildiğinde (ör. tam ekran haritadan dönünce) pencereden ayrılmadığı için
     * onAttachedToWindow gelmiyor; görünür olunca harita rengi değiştiyse stil burada yenilenir.
     */
    override fun onVisibilityAggregated(isVisible: Boolean) {
        super.onVisibilityAggregated(isVisible)
        if (isVisible && !destroyed && map != null && styleKey != currentStyleKey()) loadStyle()
    }

    private var pinch: ((Float, Float, Float) -> Unit)? = null

    /** Parmak hareketi sürerken varılacak yakınlık (adımlar birbirine eklenir, harita oraya yumuşakça kayar). */
    private var pinchTarget: Double? = null
    private val pinchEnd = Runnable { pinchTarget = null }

    /**
     * İki parmakla büyütme. Android Auto hareketi seyrek adımlarla (saniyede birkaç kez) gönderiyor; her adımı anında
     * uygulamak "kademeli" sıçrama gibi görünüyordu. Adımlar bir hedefte toplanır ve harita her adımda o hedefe kısa
     * bir animasyonla kayar; böylece yakınlaşma akıcı olur.
     */
    private fun pinchZoom(fx: Float, fy: Float, f: Float) {
        val m = map ?: return
        if (f <= 0f) return
        val dz = kotlin.math.ln(f.toDouble()) / kotlin.math.ln(2.0)
        val base = pinchTarget ?: m.cameraPosition.zoom
        val z = (base + dz).coerceIn(4.0, 19.0)
        if (z == base) return
        pinchTarget = z
        handler.removeCallbacks(pinchEnd)
        handler.postDelayed(pinchEnd, 450)
        if (following()) userZoom = z else setFree(true)
        m.easeCamera(CameraUpdateFactory.zoomTo(z), 180, false)
    }

    /** Haritayı çevir (Android Auto iki parmakla çevirmeyi uygulamalara iletmiyor; bu yüzden düğmeyle). */
    fun rotateBy(deg: Double) {
        val m = map ?: return
        setFree(true)
        m.easeCamera(CameraUpdateFactory.bearingTo((m.cameraPosition.bearing + deg + 360.0) % 360.0), 250)
    }

    override fun onDetachedFromWindow() {
        if (MapGestures.onScale === pinch) MapGestures.onScale = null
        if (rotateMode) setRotateMode(false)
        handler.removeCallbacks(freeEnd)
        handler.removeCallbacks(tick)
        if (!destroyed && running) { mapView.onPause(); mapView.onStop(); running = false }
        super.onDetachedFromWindow()
    }

    /** Harita çiziliyor mu (onResume ile onPause arası). */
    private var running = false

    /**
     * Haritayı kapatır. Ekrandayken çağrılırsa önce çizim durdurulur (onPause/onStop); yoksa arka plandaki çizim
     * iş parçacığı kapanmış haritaya dokunup uygulamayı çökertiyordu (tam ekrandan geri çıkarken).
     */
    fun destroy() {
        if (destroyed) return
        handler.removeCallbacks(tick)
        if (running) { runCatching { mapView.onPause() }; runCatching { mapView.onStop() }; running = false }
        destroyed = true
        map = null; style = null
        runCatching { mapView.onDestroy() }
    }

    private fun follow(force: Boolean = false) {
        val m = map ?: return
        if (height == 0) return
        val fix = DriveState.lastLocation ?: DriveState.bestLocation(context)
        val dest = com.newrex.auto.data.Prefs.destination()
        if (!force && fix === lastFix && dest == lastDest) return
        lastDest = dest
        if (overlay.hasFix != (fix != null)) { overlay.hasFix = fix != null; overlay.invalidate() }
        DriveState.bearing.value?.let { bearing = it.toDouble() }
        showDestination(fix)
        if (!force && fix === lastFix) return
        lastFix = fix
        if (fix != null) style?.getSourceAs<GeoJsonSource>("me")?.setGeoJson(Feature.fromGeometry(Point.fromLngLat(fix.longitude, fix.latitude)))
        val speed = DriveState.speedKmh.value ?: 0f
        if (!force && !following()) return
        val zoom = if (fix == null) 5.0 else userZoom ?: when { speed < 35 -> 15.6; speed < 80 -> 15.0; else -> 14.4 }
        val cam = CameraPosition.Builder()
            .target(if (fix != null) LatLng(fix.latitude, fix.longitude) else LatLng(39.0, 35.2))
            .zoom(zoom)
            .bearing(if (fix != null) bearing else 0.0)
            .tilt(if (fix != null) 45.0 else 0.0)
            .padding(0.0, height * 0.36, 0.0, 0.0)
            .build()
        if (!force) m.easeCamera(CameraUpdateFactory.newCameraPosition(cam), 1000, false)
        else m.moveCamera(CameraUpdateFactory.newCameraPosition(cam))
    }

    private var destKey: Triple<Double, Double, String>? = null

    // ---- Yol üzerinden rota (OSRM, ücretsiz açık kaynak rota servisi; sadece başlangıç ve hedef gönderilir) ----

    private class Route(val points: List<Point>, val meters: Double, val seconds: Double, val dest: Triple<Double, Double, String>,
        val delay: Double = 0.0, val traffic: Boolean = false, val jams: List<IntArray> = emptyList()) {
        /** Aracın rotada geldiği yer (nokta sırası); sadece ileri gider, rota kendine yaklaşsa da geri/ileri sıçramaz. */
        var progress = 0
    }
    /** Şu an hesaplanan rotanın hedefi (başka hedef seçilirse eski hesap beklenmez). */
    @Volatile private var routingFor: Triple<Double, Double, String>? = null
    @Volatile private var route: Route? = null
    @Volatile private var routing = false
    private var routeAt = 0L
    private val routeHttp by lazy {
        okhttp3.OkHttpClient.Builder().connectTimeout(8, java.util.concurrent.TimeUnit.SECONDS).readTimeout(10, java.util.concurrent.TimeUnit.SECONDS).build()
    }

    private var offCount = 0
    /** Bu hedef için rota alınamadı (o zaman düz çizgi gösterilir). */
    private var routeFailedFor: Triple<Double, Double, String>? = null

    /**
     * Rota yoksa, hedef değiştiyse ya da araç rotadan saptıysa yeniden hesaplar. Sapma: art arda iki konumda rotaya
     * 40 m'den (GPS kötüyse biraz daha) uzak olmak; o zaman 6 sn içinde yeni rota. Yeni rota aracın gittiği yönü
     * bilir, böylece "geri dön" yerine ileriden yol bulur.
     */
    private fun ensureRoute(fix: Location, dest: Triple<Double, Double, String>) {
        val r = route
        val now = android.os.SystemClock.uptimeMillis()
        val limit = maxOf(40f, if (fix.hasAccuracy()) fix.accuracy * 1.5f else 40f).coerceAtMost(90f)
        val farNow = r != null && r.dest == dest && offRoute(fix, r.points) > limit
        offCount = if (farNow) offCount + 1 else 0
        val off = offCount >= 2
        // Trafikli rotada varış süresi 5 dakikada bir tazelenir (trafik değişir)
        val stale = r != null && r.traffic && now - routeAt > 300_000
        val minGap = if (off) 6_000 else 20_000
        if ((routing && routingFor == dest) || (r != null && r.dest == dest && !off && !stale) || now - routeAt < minGap && r?.dest == dest) return
        routing = true
        routingFor = dest
        routeAt = now
        offCount = 0
        // Yön: araç hareket ediyorsa GPS'in verdiği gidiş yönü
        val heading = if (fix.hasBearing() && fix.hasSpeed() && fix.speed > 2f) fix.bearing.toInt().mod(360) else null
        val gotTraffic = java.util.concurrent.atomic.AtomicBoolean(false)
        val pending = java.util.concurrent.atomic.AtomicInteger(if (com.newrex.auto.data.TomTom.has) 2 else 1)
        fun deliver(result: Route?, fromTomTom: Boolean) = handler.post {
            val last = pending.decrementAndGet() == 0
            if (last) { routing = false; if (routingFor == dest) routingFor = null }
            if (com.newrex.auto.data.Prefs.destination() != dest) return@post
            when {
                result != null && fromTomTom -> { gotTraffic.set(true); route = result; routeFailedFor = null }
                // Ücretsiz rota sadece TomTom'unki henüz gelmediyse kullanılır
                result != null && !gotTraffic.get() -> { route = result; routeFailedFor = null }
                result == null && last && route?.dest != dest -> routeFailedFor = dest
            }
            showDestination(lastFix)
        }
        if (com.newrex.auto.data.TomTom.has) Thread {
            val tt = com.newrex.auto.data.TomTom.route(fix.latitude, fix.longitude, dest.first, dest.second, heading)?.let { t ->
                Route(t.points.map { Point.fromLngLat(it[0], it[1]) }, t.meters, t.seconds, dest, t.delaySeconds, traffic = true, jams = t.jams)
            }
            deliver(tt, true)
        }.start()
        Thread {
            val url = String.format(Locale.US, "https://router.project-osrm.org/route/v1/driving/%.6f,%.6f;%.6f,%.6f?overview=full&geometries=geojson",
                fix.longitude, fix.latitude, dest.second, dest.first) + (heading?.let { "&bearings=$it,60;" } ?: "")
            val free = runCatching {
                routeHttp.newCall(okhttp3.Request.Builder().url(url).header("User-Agent", "NewREX-Android-Auto").build()).execute().use { resp ->
                    val o = org.json.JSONObject(resp.body!!.string()).getJSONArray("routes").getJSONObject(0)
                    val coords = o.getJSONObject("geometry").getJSONArray("coordinates")
                    val pts = (0 until coords.length()).map { val c = coords.getJSONArray(it); Point.fromLngLat(c.getDouble(0), c.getDouble(1)) }
                    Route(pts, o.getDouble("distance"), o.getDouble("duration"), dest)
                }
            }.getOrNull()
            deliver(free, false)
        }.start()
    }

    /**
     * Araçla rota çizgisi arasındaki en kısa uzaklık (metre). Noktalara değil, iki nokta arasındaki parçalara bakılır:
     * uzun düz yollarda noktalar yüzlerce metre aralıklı olduğundan, rotanın üstündeyken "saptın" sanılıyordu.
     */
    private fun offRoute(fix: Location, pts: List<Point>): Float {
        var best = Float.MAX_VALUE
        for (i in 0 until pts.size - 1) {
            val d = segDist(fix.latitude, fix.longitude, pts[i], pts[i + 1])
            if (d < best) best = d
        }
        if (pts.size == 1) best = fastDist(fix.latitude, fix.longitude, pts[0].latitude(), pts[0].longitude())
        return best
    }

    /** Noktanın a-b parçasına uzaklığı (metre, kısa mesafeler için düzlem yaklaşımı). */
    private fun segDist(lat: Double, lng: Double, a: Point, b: Point): Float {
        val k = kotlin.math.cos(Math.toRadians(lat))
        val ax = (a.longitude() - lng) * k; val ay = a.latitude() - lat
        val bx = (b.longitude() - lng) * k; val by = b.latitude() - lat
        val dx = bx - ax; val dy = by - ay
        val len2 = dx * dx + dy * dy
        val t = if (len2 == 0.0) 0.0 else (-(ax * dx + ay * dy) / len2).coerceIn(0.0, 1.0)
        val px = ax + t * dx; val py = ay + t * dy
        return (Math.toRadians(kotlin.math.sqrt(px * px + py * py)) * 6_371_000.0).toFloat()
    }

    /** Hedef işareti, hedefe kesikli çizgi ve üstteki etiket. */
    private fun showDestination(fix: Location?) {
        val st = style ?: return
        val dest = com.newrex.auto.data.Prefs.destination()
        val pointSrc = st.getSourceAs<GeoJsonSource>("dest") ?: return
        val lineSrc = st.getSourceAs<GeoJsonSource>("destline") ?: return
        if (dest == null) {
            if (destKey != null) {
                pointSrc.setGeoJson(org.maplibre.geojson.FeatureCollection.fromFeatures(emptyList()))
                lineSrc.setGeoJson(org.maplibre.geojson.FeatureCollection.fromFeatures(emptyList()))
                st.getSourceAs<GeoJsonSource>("route")?.setGeoJson(org.maplibre.geojson.FeatureCollection.fromFeatures(emptyList()))
                st.getSourceAs<GeoJsonSource>("routejam")?.setGeoJson(org.maplibre.geojson.FeatureCollection.fromFeatures(emptyList()))
                route = null
                destKey = null
            }
            destLabel.visibility = View.GONE
            return
        }
        val (lat, lng, name) = dest
        if (dest != destKey) {
            pointSrc.setGeoJson(Feature.fromGeometry(Point.fromLngLat(lng, lat)))
            destKey = dest
        }
        val title = name.ifBlank { com.newrex.auto.t("Hedef") }
        if (fix != null) {
            ensureRoute(fix, dest)
            val rt = route?.takeIf { it.dest == dest }
            val routeSrc = st.getSourceAs<GeoJsonSource>("route")
            // Hedefe varıldı: rota ve etiket kapanır
            val toDest = FloatArray(1)
            Location.distanceBetween(fix.latitude, fix.longitude, lat, lng, toDest)
            if (toDest[0] < 35f) {
                com.newrex.auto.data.Prefs.clearDestination()
                destLabel.visibility = View.GONE
                return
            }
            if (rt != null) {
                // Yol üzerinden rota: sadece aracın önünde kalan kısmı çizilir. En yakın nokta, son bilinen yerden
                // ileriye doğru aranır (rota kendine yaklaşınca yanlışlıkla ileriye atlayıp rotayı kısaltmasın).
                var nearest = rt.progress; var bestD = Float.MAX_VALUE
                val from = (rt.progress - 3).coerceAtLeast(0)
                val to = (rt.progress + 300).coerceAtMost(rt.points.size)
                for (i in from until to) {
                    val p = rt.points[i]
                    val dd = fastDist(fix.latitude, fix.longitude, p.latitude(), p.longitude())
                    if (dd < bestD) { bestD = dd; nearest = i }
                }
                rt.progress = nearest
                val ahead = listOf(Point.fromLngLat(fix.longitude, fix.latitude)) + rt.points.drop(nearest)
                routeSrc?.setGeoJson(Feature.fromGeometry(LineString.fromLngLats(ahead)))
                // Rotanın önümüzdeki trafikli kısımları: turuncu (hafif/orta), kırmızı (ağır), koyu kırmızı (duruyor)
                val jamFeatures = rt.jams.mapNotNull { j ->
                    val a = maxOf(j[0], nearest); val b = minOf(j[1], rt.points.size - 1)
                    if (b - a < 1) null
                    else Feature.fromGeometry(LineString.fromLngLats(rt.points.subList(a, b + 1))).apply { addNumberProperty("lvl", j[2]) }
                }
                st.getSourceAs<GeoJsonSource>("routejam")?.setGeoJson(org.maplibre.geojson.FeatureCollection.fromFeatures(jamFeatures))
                lineSrc.setGeoJson(org.maplibre.geojson.FeatureCollection.fromFeatures(emptyList()))
                // Kalan yol, toplamın oranıyla
                var left = 0.0
                for (i in 0 until ahead.size - 1) {
                    left += fastDist(ahead[i].latitude(), ahead[i].longitude(), ahead[i + 1].latitude(), ahead[i + 1].longitude())
                }
                val mins = (rt.seconds * (left / rt.meters.coerceAtLeast(1.0)) / 60).toInt().coerceAtLeast(1)
                val late = (rt.delay * (left / rt.meters.coerceAtLeast(1.0)) / 60).toInt()
                destText.text = "$title  ·  ${fmtDist(left.toFloat())}  ·  ${com.newrex.auto.t("{0} dk", mins)}" +
                    if (late >= 1) "  ·  " + com.newrex.auto.t("trafik +{0} dk", late) else ""
            } else {
                routeSrc?.setGeoJson(org.maplibre.geojson.FeatureCollection.fromFeatures(emptyList()))
                st.getSourceAs<GeoJsonSource>("routejam")?.setGeoJson(org.maplibre.geojson.FeatureCollection.fromFeatures(emptyList()))
                val r = FloatArray(1)
                Location.distanceBetween(fix.latitude, fix.longitude, lat, lng, r)
                if (routeFailedFor == dest) {
                    // Rota bulunamadı (internet yok vb.): yön fikri versin diye hedefe düz kesikli çizgi
                    lineSrc.setGeoJson(Feature.fromGeometry(LineString.fromLngLats(listOf(Point.fromLngLat(fix.longitude, fix.latitude), Point.fromLngLat(lng, lat)))))
                    destText.text = "$title  ·  ${fmtDist(r[0])}"
                } else {
                    // Rota hesaplanırken düz çizgi çizme (yanlış yol gibi görünüyordu); sadece bekleme yazısı
                    lineSrc.setGeoJson(org.maplibre.geojson.FeatureCollection.fromFeatures(emptyList()))
                    destText.text = "$title  ·  ${com.newrex.auto.t("Rota hesaplanıyor…")}"
                }
            }
        } else destText.text = title
        destLabel.visibility = View.VISIBLE
    }

    /** Kısa mesafeler için hızlı yaklaşık uzaklık (metre); rota döngülerinde her noktada ağır hesap yapılmasın. */
    private fun fastDist(lat1: Double, lng1: Double, lat2: Double, lng2: Double): Float {
        val x = Math.toRadians(lng2 - lng1) * kotlin.math.cos(Math.toRadians((lat1 + lat2) / 2))
        val y = Math.toRadians(lat2 - lat1)
        return (kotlin.math.sqrt(x * x + y * y) * 6_371_000.0).toFloat()
    }

    private fun fmtDist(m: Float) = if (m < 1000f) "${(m / 10).toInt() * 10} m" else String.format(com.newrex.auto.I18n.locale(), "%.1f km", m / 1000f)

    private fun distance(a: DoubleArray, b: Location): Float {
        val r = FloatArray(1)
        Location.distanceBetween(a[1], a[0], b.latitude, b.longitude, r)
        return r[0]
    }

    private fun hex(c: Int) = String.format(Locale.US, "#%06X", c and 0xFFFFFF)

    private fun styleJson(): String {
        val acc = hex(gaugeAccent())
        // Renkler: koyu (gece) ya da açık (gündüz) harita
        val light = com.newrex.auto.data.Prefs.mapStyle == 1
        val cBg = if (light) "#E8ECF1" else "#0C0E16"; val aBg = if (light) 0.92 else 0.55
        val cPark = if (light) "#CFE6C8" else "#111A17"
        val cWater = if (light) "#A9CFE6" else "#0A0D18"
        val cBuild = if (light) "#D9DDE4" else "#141726"
        val cCase = if (light) "#B9C0CC" else "#1E2235"
        val cRoad = if (light) "#FFFFFF" else "#3A3F58"
        val cDash = if (light) "#30343C" else "#FFFFFF"
        val tt = com.newrex.auto.data.TomTom
        val trafficSrc = if (tt.has) """,
           "traffic":{"type":"vector","tiles":["${tt.trafficTiles()}"],"minzoom":8,"maxzoom":22}""" else ""
        // Google Maps'teki gibi: genel trafik sadece ana yollarda (ara sokaklarda TomTom az araçla tahmin yürütüyor, yanlış
        // turuncu çıkıyordu). Hız serbest akışın yarısının altındaysa turuncu, dörtte birinin altındaysa kırmızı. Kapalı ana
        // yollar gri kesikli. Rotanın kendi trafiği (ara sokak dahil) rota çizgisinin üstünde ayrıca boyanır.
        // Yanlış "trafik var" azalsın diye: ışıklarda/kavşaklarda kısa yavaşlamalar (bağlantı yolları, hız serbest akışın
        // üçte birinden fazla) gösterilmez; turuncu < %35, kırmızı < %20.
        val trafficLayer = if (tt.has) """{"id":"traffic","type":"line","source":"traffic","source-layer":"Traffic flow",
            "filter":["all",["<",["get","traffic_level"],0.35],["!=",["get","road_closure"],true],
              ["!",["in",["get","road_type"],["literal",["Local road","Minor local road","Connecting road","Non public road","Parking road"]]]]],
            "layout":{"line-cap":"round","line-join":"round"},
            "paint":{"line-color":["case",["<",["get","traffic_level"],0.2],"#E5232E","#FF8A1F"],"line-width":["interpolate",["linear"],["zoom"],10,2,14,4,18,10],"line-opacity":0.9}},
           {"id":"closure","type":"line","source":"traffic","source-layer":"Traffic flow",
            "filter":["all",["==",["get","road_closure"],true],
              ["!",["in",["get","road_type"],["literal",["Local road","Minor local road","Non public road","Parking road"]]]]],
            "paint":{"line-color":"#9AA0AE","line-width":["interpolate",["linear"],["zoom"],10,1.5,14,3,18,6],"line-dasharray":[1.2,1.2],"line-opacity":0.85}},
           """ else ""
        val roads = """["match",["get","class"],["motorway","trunk","primary","secondary","tertiary","minor","service"],true,false]"""
        fun width(extra: Double) = """["interpolate",["exponential",1.6],["zoom"],
            12,["match",["get","class"],["motorway","trunk"],${3.0 + extra},"primary",${2.4 + extra},["secondary","tertiary"],${1.8 + extra},${0.9 + extra}],
            18,["match",["get","class"],["motorway","trunk"],${34 + extra * 3},"primary",${30 + extra * 3},["secondary","tertiary"],${26 + extra * 3},${18 + extra * 3}]]"""
        return """
        {"version":8,
         "sources":{
           "omt":{"type":"vector","url":"https://tiles.openfreemap.org/planet"},
           "dest":{"type":"geojson","data":{"type":"FeatureCollection","features":[]}},
           "destline":{"type":"geojson","data":{"type":"FeatureCollection","features":[]}},
           "route":{"type":"geojson","data":{"type":"FeatureCollection","features":[]}},
           "routejam":{"type":"geojson","data":{"type":"FeatureCollection","features":[]}},
           "me":{"type":"geojson","data":{"type":"FeatureCollection","features":[]}}$trafficSrc
         },
         "layers":[
           {"id":"bg","type":"background","paint":{"background-color":"$cBg","background-opacity":$aBg}},
           {"id":"park","type":"fill","source":"omt","source-layer":"park","paint":{"fill-color":"$cPark"}},
           {"id":"water","type":"fill","source":"omt","source-layer":"water","paint":{"fill-color":"$cWater"}},
           {"id":"building","type":"fill","source":"omt","source-layer":"building","minzoom":14,"paint":{"fill-color":"$cBuild"}},
           {"id":"road-case","type":"line","source":"omt","source-layer":"transportation","filter":$roads,
            "layout":{"line-cap":"round","line-join":"round"},"paint":{"line-color":"$cCase","line-width":${width(2.0)}}},
           {"id":"road","type":"line","source":"omt","source-layer":"transportation","filter":$roads,
            "layout":{"line-cap":"round","line-join":"round"},"paint":{"line-color":"$cRoad","line-width":${width(0.0)}}},
           $trafficLayer{"id":"route-glow","type":"line","source":"route","layout":{"line-cap":"round","line-join":"round"},
            "paint":{"line-color":"$acc","line-width":18,"line-opacity":0.25,"line-blur":5}},
           {"id":"route","type":"line","source":"route","layout":{"line-cap":"round","line-join":"round"},
            "paint":{"line-color":"$acc","line-width":7}},
           {"id":"routejam","type":"line","source":"routejam","layout":{"line-cap":"round","line-join":"round"},
            "paint":{"line-color":["match",["get","lvl"],1,"#FFA41C",2,"#FF7A1A",3,"#E5232E","#9B111E"],"line-width":7}},
           {"id":"destline","type":"line","source":"destline","layout":{"line-cap":"round"},
            "paint":{"line-color":"$cDash","line-width":3,"line-opacity":0.75,"line-dasharray":[1.5,2]}},
           {"id":"me","type":"circle","source":"me","layout":{"visibility":"none"},"paint":{"circle-radius":7,"circle-color":"$acc","circle-stroke-width":3,"circle-stroke-color":"#FFFFFF"}},
           {"id":"dest-glow","type":"circle","source":"dest","paint":{"circle-radius":22,"circle-color":"$acc","circle-opacity":0.25,"circle-blur":0.6}},
           {"id":"dest","type":"circle","source":"dest","paint":{"circle-radius":9,"circle-color":"$acc","circle-stroke-width":3,"circle-stroke-color":"#FFFFFF"}}
         ]}
        """.trimIndent()
    }

    /** Konum işareti ve kenarların göstergenin zeminine yumuşakça karışması. */
    private class Marker(context: Context) : View(context) {
        var hasFix = false
        var free = false
        private val p = Paint(Paint.ANTI_ALIAS_FLAG)
        private val d = context.resources.displayMetrics.density
        private val path = Path()

        override fun onDraw(c: Canvas) {
            val w = width.toFloat(); val h = height.toFloat()
            // Harita verisinin kaynağı (lisans gereği)
            p.textSize = 8 * d; p.color = 0x66FFFFFF; p.textAlign = Paint.Align.RIGHT
            c.drawText("© OpenStreetMap · OpenFreeMap", w - 6 * d, h - 6 * d, p)
            p.textAlign = Paint.Align.LEFT
            if (!hasFix) {
                p.textSize = 13 * d; p.color = 0x99FFFFFF.toInt(); p.textAlign = Paint.Align.CENTER
                c.drawText(com.newrex.auto.t("Konum bekleniyor…"), w / 2, h * 0.55f, p)
                p.textAlign = Paint.Align.LEFT
                return
            }
            if (free) return
            val accent = gaugeAccent()
            val px = w / 2; val py = h * 0.68f
            p.shader = RadialGradient(px, py, 40 * d, Palette.withAlpha(accent, 110), 0, Shader.TileMode.CLAMP)
            c.drawCircle(px, py, 40 * d, p)
            p.shader = null
            val s = 16 * d
            path.rewind()
            path.moveTo(px, py - s); path.lineTo(px + s * 0.75f, py + s * 0.8f); path.lineTo(px, py + s * 0.4f); path.lineTo(px - s * 0.75f, py + s * 0.8f); path.close()
            p.color = accent
            c.drawPath(path, p)
            p.style = Paint.Style.STROKE; p.strokeWidth = 2 * d; p.color = 0xFFFFFFFF.toInt()
            c.drawPath(path, p)
            p.style = Paint.Style.FILL
        }
    }
}

/** Android Auto'dan gelen iki parmakla büyütme, açık olan haritaya iletilir. */
object MapGestures {
    /** Çevirme modu açıkken kaydırma (dx, dy) buraya gelir; true dönerse sayfaya iletilmez. */
    @Volatile var onScroll: ((Float, Float) -> Boolean)? = null
    /** (odak x, odak y, ölçek) — odak araç ekranının koordinatlarında. */
    @Volatile var onScale: ((Float, Float, Float) -> Unit)? = null
}
