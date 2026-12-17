// NewREX Android Auto — Copyright (C) 2026 NewREX — GPL-3.0-or-later (bkz. NOTICE.md)
package com.newrex.auto

import android.app.Presentation
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.graphics.Rect
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import android.view.InputDevice
import android.view.MotionEvent
import androidx.car.app.AppManager
import androidx.car.app.CarAppService
import androidx.car.app.CarContext
import androidx.car.app.Screen
import androidx.car.app.Session
import androidx.car.app.SurfaceCallback
import androidx.car.app.SurfaceContainer
import androidx.car.app.model.Action
import androidx.car.app.model.ActionStrip
import androidx.car.app.model.CarIcon
import androidx.car.app.model.Template
import androidx.car.app.navigation.model.NavigationTemplate
import androidx.car.app.validation.HostValidator
import androidx.core.content.ContextCompat
import androidx.core.graphics.drawable.IconCompat
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.LifecycleOwner
import com.newrex.auto.data.Prefs
import com.newrex.auto.ui.CarUi
import com.newrex.auto.ui.circleButton
import kotlinx.coroutines.launch

class NewRexCarAppService : CarAppService() {
    // Araç tarafını sadece Google'ın imzaladığı gerçek Android Auto açabilsin; başka bir uygulama
    // kendini Android Auto gibi gösteremesin. Test sürümünde simülatörler için serbest.
    override fun createHostValidator(): HostValidator =
        if (BuildConfig.DEBUG) HostValidator.ALLOW_ALL_HOSTS_VALIDATOR
        else HostValidator.Builder(applicationContext)
            .addAllowedHosts(androidx.car.app.R.array.hosts_allowlist_sample)
            .build()

    // Sorun giderme: Android Auto bu servise hiç bağlanmaya çalıştı mı?
    override fun onCreate() {
        super.onCreate()
        Prefs.init(this)
        Prefs.lastCarBind = System.currentTimeMillis()
    }

    override fun onCreateSession(): Session = NewRexSession()
}

class NewRexSession : Session() {
    private var debugReceiver: BroadcastReceiver? = null

    override fun onCreateScreen(intent: Intent): Screen {
        Prefs.init(carContext)
        com.newrex.auto.data.CarLog.init(carContext)
        Prefs.lastCarSession = System.currentTimeMillis()
        PlayerHub.init(carContext.applicationContext)
        DriveState.start(carContext)
        VehicleData.start(carContext)
        com.newrex.auto.ui.SessionAlerts.reset()
        if (BuildConfig.DEBUG) registerDebugReceiver()

        // Sesli karşılama: "Günaydın X, NewREX'e hoş geldin!"
        Greeting.speak(carContext)

        lifecycle.addObserver(object : DefaultLifecycleObserver {
            override fun onDestroy(owner: LifecycleOwner) {
                // Araç kapandı: yolculuğu ve son konumu park yeri olarak kaydet, yansıtmayı bitir
                TripSaver.save()
                ParkSaver.save(carContext)
                Mirror.stop(carContext)
                VoiceCommand.stop()
                VehicleData.stop()
                DriveState.stop()
                PlayerHub.release()
                Greeting.release()
                debugReceiver?.let { carContext.unregisterReceiver(it) }
            }
        })
        return SurfaceScreen(carContext)
    }

    /** Test için: adb shell am broadcast -a com.newrex.auto.DEBUG_DRIVE --ez driving true */
    private fun registerDebugReceiver() {
        val r = object : BroadcastReceiver() {
            override fun onReceive(context: Context, intent: Intent) {
                DriveState.forced = if (intent.hasExtra("driving")) intent.getBooleanExtra("driving", false) else null
            }
        }
        ContextCompat.registerReceiver(carContext, r, IntentFilter("com.newrex.auto.DEBUG_DRIVE"),
            ContextCompat.RECEIVER_EXPORTED)
        debugReceiver = r
    }
}

/**
 * Android Auto bize çizim yapabileceğimiz bir yüzey (surface) verir. Bu yüzeyin üzerinde sanal bir ekran
 * açıp normal Android arayüzümüzü (kartlar, video, web) orada gösteriyoruz. Araç ekranındaki dokunmalar
 * da bu sanal ekrana dokunma olarak aktarılır.
 */
class SurfaceScreen(carContext: CarContext) : Screen(carContext), SurfaceCallback {
    private val handler = Handler(Looper.getMainLooper())
    private var virtualDisplay: VirtualDisplay? = null
    private var presentation: android.app.Dialog? = null
    private var ui: CarUi? = null
    private var width = 0
    private var height = 0
    private var dpi = 0
    private var visibleArea: Rect? = null

    // Kaydırma hareketini sahte bir parmak sürüklemesine çeviriyoruz
    private var dragStart = 0L
    private var dragX = 0f
    private var dragY = 0f
    private val endDrag = Runnable { finishDrag() }

    // Araç ekranında telefon uygulaması açıkken dokunmalar ona gider (NewREX'in küçük düğmeleri hariç)
    private val scope = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.SupervisorJob() + kotlinx.coroutines.Dispatchers.Main)
    private var gestureToApp = false
    private var gestureToBar = false

    /**
     * Uygulama açıkken sol altta NewREX'in geri/ev düğmeleri: ayrı, küçük bir pencere. Sadece kendi alanını
     * kapladığı için uygulamaya giden dokunuşları engellemez.
     */
    private var appBar: android.app.Dialog? = null

    /**
     * Araç ekranına çizilen pencere. Android 16+ araç ekranında başka bir uygulama açılınca "sunum" pencerelerini
     * kendisi siliyor ve yenisine izin vermiyor (uygulamadan çıkınca ekran siyah kalıyordu). Ekranı yardımcı
     * kurduysa "üstte göster" türünde pencere kullanılır: sistem ona dokunmaz. İzin yoksa eski yönteme dönülür.
     */
    private fun carWindow(display: android.view.Display): android.app.Dialog {
        if (android.os.Build.VERSION.SDK_INT >= 36 && DirectApps.shellDisplay && !noOverlay && DirectApps.overlayAllowed(carContext)) runCatching {
            val type = android.view.WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
            val wc = carContext.createDisplayContext(display).createWindowContext(type, null)
            return android.app.Dialog(wc, R.style.Theme_NewREX_Car).apply {
                setCanceledOnTouchOutside(false)
                setCancelable(false)
                window?.apply {
                    setType(type)
                    clearFlags(android.view.WindowManager.LayoutParams.FLAG_DIM_BEHIND)
                    setLayout(android.view.ViewGroup.LayoutParams.MATCH_PARENT, android.view.ViewGroup.LayoutParams.MATCH_PARENT)
                    setGravity(android.view.Gravity.FILL)
                }
                overlayWindows = true
            }
        }.onFailure { Log.w(TAG, "Üstte pencere olmadı, sunum penceresi kullanılıyor", it) }
        overlayWindows = false
        return Presentation(carContext, display, R.style.Theme_NewREX_Car)
    }
    private var overlayWindows = false
    private var noOverlay = false

    private fun showAppBar(on: Boolean) {
        appBar?.let { runCatching { it.dismiss() } }
        appBar = null
        if (!on) return
        val display = carDisplay ?: return
        val p = carWindow(display)
        val c = p.context
        val d = c.resources.displayMetrics.density
        fun px(v: Int) = (v * d).toInt()
        // Telefon uygulamasının (Maps vb.) düğmelerini kapatmasın: normalde solda ince bir tutamak,
        // dokununca düğmeler açılır ve 6 sn sonra yine kapanır
        val buttons = ArrayList<android.view.View>()
        lateinit var handle: android.view.View
        val h = android.os.Handler(android.os.Looper.getMainLooper())
        fun expand(on: Boolean) {
            buttons.forEach { it.visibility = if (on) android.view.View.VISIBLE else android.view.View.GONE }
            handle.visibility = if (on) android.view.View.GONE else android.view.View.VISIBLE
            h.removeCallbacksAndMessages(null)
            if (on) h.postDelayed({ expand(false) }, 6_000)
        }
        val bar = android.widget.LinearLayout(c).apply {
            orientation = android.widget.LinearLayout.VERTICAL
            setPadding(px(4), px(4), px(4), px(4))
            background = com.newrex.auto.ui.rounded(0xB3101218.toInt(), px(24).toFloat(), 1, 0x33FFFFFF)
            handle = c.circleBtn(R.drawable.ic_expand_more) { expand(true) }.also { it.rotation = -90f; it.alpha = 0.8f }
            addView(handle, android.widget.LinearLayout.LayoutParams(px(36), px(36)))
            addView(c.circleBtn(R.drawable.ic_back) { DirectApps.back() }.also { buttons += it },
                android.widget.LinearLayout.LayoutParams(px(48), px(48)))
            addView(c.circleBtn(R.drawable.ic_home, accent = true) { ui?.home() }.also { buttons += it },
                android.widget.LinearLayout.LayoutParams(px(48), px(48)).apply { topMargin = px(10) })
            // Ana menüdeki mikrofonla aynı: dinlerken tema renginde parlar ve atar
            addView((ui?.let { com.newrex.auto.ui.micButton(it, 48) } ?: c.circleBtn(R.drawable.ic_mic) { ui?.let { com.newrex.auto.pages.startVoice(it) } }).also { buttons += it },
                android.widget.LinearLayout.LayoutParams(px(48), px(48)).apply { topMargin = px(10) })
        }
        expand(false)
        p.setContentView(bar)
        p.window?.apply {
            setFormat(android.graphics.PixelFormat.TRANSLUCENT)
            setBackgroundDrawable(android.graphics.drawable.ColorDrawable(0))
            setLayout(android.view.ViewGroup.LayoutParams.WRAP_CONTENT, android.view.ViewGroup.LayoutParams.WRAP_CONTENT)
            setGravity(android.view.Gravity.CENTER_VERTICAL or android.view.Gravity.START)
            attributes = attributes.apply { x = px(4); y = 0 }
            addFlags(android.view.WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL)
            // Klavye odağını almasın: yoksa araç ekranındaki uygulamanın yazı kutusuna dokununca klavye açılmıyordu
            addFlags(android.view.WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE)
        }
        runCatching { p.show() }
        appBar = p
    }

    private fun Context.circleBtn(res: Int, accent: Boolean = false, onClick: () -> Unit) =
        circleButton(res, 48, bg = if (accent) com.newrex.auto.ui.Palette.accent else com.newrex.auto.ui.Palette.SURFACE_STRONG, onClick = onClick)

    /** Dokunulan nokta (araç ekranı koordinatı) küçük düğme penceresinin içinde mi? */
    private fun hitsAppBar(x: Float, y: Float): Boolean {
        val v = appBar?.window?.decorView ?: return false
        val loc = IntArray(2)
        v.getLocationOnScreen(loc)
        return x >= loc[0] && x < loc[0] + v.width && y >= loc[1] && y < loc[1] + v.height
    }

    /**
     * Telefon ekranı kapanınca Android, araç ekranındaki telefon uygulamasını da duraklatıyor ve ekran siyah
     * kalıyordu. O an uygulama telefona bırakılır, araç ekranına NewREX geri gelir.
     */
    private val screenOff = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            // Sanal cihaz ekranı telefon uyuyunca uyumaz: uygulama araçta kalır
            if (DirectApps.active.value != null && !DirectApps.displayAwake) {
                scope.launch {
                    DirectApps.close()
                    ui?.toast(t("Telefon ekranı kapanınca uygulamalar araç ekranında duraklıyor; NewREX'e dönüldü."), long = true)
                }
            }
        }
    }

    init {
        ContextCompat.registerReceiver(carContext, screenOff, IntentFilter(Intent.ACTION_SCREEN_OFF), ContextCompat.RECEIVER_NOT_EXPORTED)
        carContext.getCarService(AppManager::class.java).setSurfaceCallback(this)
        // Park halindeyken yazı girişi Android Auto'nun kendi (hızlı) klavyesiyle
        NativeKeyboard.launcher = { r -> handler.post { screenManager.push(NativeInputScreen(carContext, r)) } }
        lifecycle.addObserver(object : DefaultLifecycleObserver {
            override fun onDestroy(owner: LifecycleOwner) {
                NativeKeyboard.launcher = null
                runCatching { carContext.unregisterReceiver(screenOff) }
                teardown()
            }
        })
    }

    override fun onGetTemplate(): Template {
        val home = Action.Builder()
            .setIcon(CarIcon.Builder(IconCompat.createWithResource(carContext, R.drawable.ic_home)).build())
            .setOnClickListener { ui?.home() }
            .build()
        val strip = ActionStrip.Builder()
        if (DirectApps.active.value != null) {
            strip.addAction(Action.Builder()
                .setIcon(CarIcon.Builder(IconCompat.createWithResource(carContext, R.drawable.ic_back)).build())
                .setOnClickListener { DirectApps.back() }
                .build())
        }
        strip.addAction(home)
        return NavigationTemplate.Builder()
            .setActionStrip(strip.build())
            .build()
    }

    /** NewREX'in araç ekranı: Shizuku açıksa kilitliyken de açık kalan shell ekranı, değilse kendi sanal ekranımız. */
    private var carDisplay: android.view.Display? = null
    private var setupJob: kotlinx.coroutines.Job? = null

    /** Android Auto'nun verdiği son yüzey; kapanıp kapanmadığı [surfaceWatch] ile kontrol edilir. */
    private var lastSurface: android.view.Surface? = null
    private val watchToken = Any()

    /**
     * Android Auto bazen (yan panel değişince, yeniden bağlanınca) yüzeyi kapatıp yenisini haber vermiyor; NewREX
     * kapanmış yüzeye çizmeye devam ediyor ve ekran siyah kalıyordu. 2 sn'de bir bakılır: yüzey geçersizse yüzey
     * dinleyicisi yeniden kaydedilir, Android Auto da geçerli yüzeyi yeniden verir. (Çok hafif: tek bir kontrol.)
     */
    private val surfaceWatch: Runnable = object : Runnable {
        override fun run() {
            val s = lastSurface
            if (s != null && !s.isValid) {
                Log.w(TAG, "Yüzey kapanmış, yenisi isteniyor")
                lastSurface = null
                runCatching {
                    val am = carContext.getCarService(AppManager::class.java)
                    am.setSurfaceCallback(null)
                    am.setSurfaceCallback(this@SurfaceScreen)
                }
            }
            handler.postAtTime(this, watchToken, SystemClock.uptimeMillis() + 2000)
        }
    }

    private fun startSurfaceWatch() {
        handler.removeCallbacksAndMessages(watchToken)
        handler.postAtTime(surfaceWatch, watchToken, SystemClock.uptimeMillis() + 2000)
    }

    override fun onSurfaceAvailable(container: SurfaceContainer) {
        val surface = container.surface ?: return
        lastSurface = surface
        if (carDisplay != null && presentation != null) {
            // Geri görüş kamerası, telefon görüşmesi ya da başka bir uygulamadan dönüldü: arayüz silinmedi,
            // yeni yüzeye bağlayıp kalınan yerden (açık video, sayfa) devam ediyoruz
            val resized = container.width != width || container.height != height || container.dpi != dpi
            // Yardımcının ekranı: yardımcı süreç bu arada kapanmışsa (telefonun belleği dolunca Android kapatabiliyor)
            // yüzey ona verilemez ve ekran siyah kalırdı; o zaman ekran baştan kurulur
            val helperOk = !DirectApps.shellDisplay || DirectApps.setDisplaySurface(surface)
            if (helperOk) {
            width = container.width
            height = container.height
            dpi = container.dpi
            if (DirectApps.shellDisplay) {
                if (resized) DirectApps.resizeDisplay(width, height, dpi)
            } else virtualDisplay?.let { vd ->
                if (resized) vd.resize(width, height, dpi)
                vd.surface = surface
            }
            ui?.setSurfaceVisible(true)
            applyInsets()
            redrawSoon()
            Log.i(TAG, "Yüzey geri geldi ${width}x$height")
            startSurfaceWatch()
            return
            }
            Log.w(TAG, "Yardımcı ekranı kayıp, araç ekranı yeniden kuruluyor")
        }
        teardown()
        dpi = container.dpi
        width = container.width
        height = container.height
        setupJob = scope.launch {
            // Telefon kilitliyken de telefon uygulamaları araç ekranında görünsün diye ekran Shizuku ile kurulur
            var display: android.view.Display? = null
            val id = kotlinx.coroutines.withTimeoutOrNull(4000) { DirectApps.createDisplay(carContext, "NewREX", width, height, dpi, surface) }
            Log.i(TAG, "Yardımcı ekranı: $id (kendi yardımcı: ${DirectApps.ownRunning()})")
            if (id != null) {
                val dm = carContext.getSystemService(DisplayManager::class.java)
                for (i in 0 until 20) {
                    display = dm.getDisplay(id)
                    if (display != null) break
                    kotlinx.coroutines.delay(50)
                }
                if (display == null) DirectApps.releaseDisplay()
            }
            if (display == null) {
                val vd = carContext.getSystemService(DisplayManager::class.java).createVirtualDisplay(
                    "NewREX", width, height, dpi, surface, DisplayManager.VIRTUAL_DISPLAY_FLAG_OWN_CONTENT_ONLY)
                virtualDisplay = vd
                display = vd.display
            }
            Log.i(TAG, "Araç ekranı ${display.displayId} (Shizuku: ${DirectApps.shellDisplay})")
            showOn(display)
        }
    }

    private fun showOn(display: android.view.Display) {
        carDisplay = display
        startSurfaceWatch()
        DirectApps.displayId = display.displayId
        val p = carWindow(display)
        // Saydam olabilsin: telefon uygulaması açıkken NewREX'in arkasındaki uygulama görünür
        p.window?.setFormat(android.graphics.PixelFormat.TRANSLUCENT)
        presentation = p
        scope.launch {
            DirectApps.active.collect { app ->
                // Android, başka uygulamanın penceresinin üstünden geçen dokunuşu engelliyor: uygulama açıkken
                // NewREX penceresi gizlenir; geri ve ev düğmeleri sol alttaki küçük pencerede durur
                val pr = presentation ?: return@collect
                runCatching {
                    // Uygulama açıkken NewREX penceresi odak almasın (klavye uygulamaya açılsın)
                    val nf = android.view.WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
                    if (app != null) { pr.window?.addFlags(nf); pr.hide() } else { pr.window?.clearFlags(nf); pr.show() }
                }
                showAppBar(app != null)
                invalidate()
            }
        }
        buildUi()
        try {
            p.show()
        } catch (e: Exception) {
            Log.e(TAG, "Araç ekranı açılamadı", e)
            if (overlayWindows && !noOverlay) {
                // "Üstte göster" izni işlememiş: eski pencere türüyle baştan kur
                noOverlay = true
                ui?.destroy(); ui = null
                presentation = null
                scope.coroutineContext[kotlinx.coroutines.Job]?.children?.forEach { it.cancel() }
                showOn(display)
                return
            }
        }
        Log.i(TAG, "Yüzey ${width}x$height dpi=$dpi")
    }

    private fun buildUi(startOnApps: Boolean = false) {
        val p = presentation ?: return
        ui?.destroy()
        val newUi = CarUi(p.context, startOnApps) { openSettings ->
            handler.post {
                buildUi(openSettings || ui?.onApps == true)
                if (openSettings) ui?.push(com.newrex.auto.pages.SettingsPage(ui!!))
            }
        }
        ui = newUi
        p.setContentView(newUi.root)
        applyInsets()
    }

    private var areaAt = 0L

    /**
     * Android Auto yan paneli açıp kapatırken önce doğru alanı, birkaç milisaniye sonra da yan panele ait eski alanı
     * gönderebiliyor; NewREX kendini yanlış yere çizip asıl alan siyah kalıyordu. Çok kısa arayla (80 ms) gelen
     * iki farklı alandan büyük olanı NewREX'in asıl yeridir; küçük olan yok sayılır.
     */
    override fun onVisibleAreaChanged(visibleArea: Rect) {
        val now = SystemClock.uptimeMillis()
        val prev = this.visibleArea
        if (prev != null && prev != visibleArea && now - areaAt < 80 &&
            visibleArea.width().toLong() * visibleArea.height() < prev.width().toLong() * prev.height()) {
            Log.i(TAG, "Görünür alan yok sayıldı (eski bilgi): $visibleArea")
            return
        }
        areaAt = now
        this.visibleArea = visibleArea
        applyInsets()
        redrawSoon()
    }

    override fun onStableAreaChanged(stableArea: Rect) { Log.i(TAG, "Sabit alan $stableArea") }

    private val redrawToken = Any()

    /**
     * Yan panel (Spotify/Haritalar) açılıp kapanınca bazı araçlarda yeni boyut çizilmeden eski kare ekranda kalıyor
     * (sağ taraf siyah ya da donmuş). Tüm görünümleri yeniden ölçüp çizdiriyoruz; araç yüzeyi geç hazır olursa diye
     * kısa aralıklarla iki kez daha. Sadece bu olaylarda çalışır, sürekli yük yok.
     */
    private fun redrawSoon() {
        handler.removeCallbacksAndMessages(redrawToken)
        val run = Runnable {
            applyInsets()
            val r = ui?.root ?: return@Runnable
            fun walk(v: android.view.View) {
                v.forceLayout(); v.invalidate()
                if (v is android.view.ViewGroup) for (i in 0 until v.childCount) walk(v.getChildAt(i))
            }
            walk(r)
            r.requestLayout()
        }
        for (d in longArrayOf(0L, 350L, 1200L)) handler.postAtTime(run, redrawToken, android.os.SystemClock.uptimeMillis() + d)
    }

    /** Yüzey geçici olarak gitti (kamera, başka uygulama): arayüzü silme, sadece çizimi durdur. */
    override fun onSurfaceDestroyed(container: SurfaceContainer) {
        lastSurface = null
        Log.i(TAG, "Yüzey gitti")
        finishDrag()
        if (DirectApps.shellDisplay) DirectApps.setDisplaySurface(null) else virtualDisplay?.surface = null
        ui?.setSurfaceVisible(false)
    }

    private fun applyInsets() {
        val a = visibleArea ?: return
        if (width == 0) return
        // Üstteki şerit sadece Android Auto'nun sağ üst köşedeki butonu için ayrılıyor; tüm şeridi boş
        // bırakmak yerine üst barda sağda o kadar yer açıyoruz.
        ui?.setInsets(a.left, 0, (width - a.right).coerceAtLeast(0), (height - a.bottom).coerceAtLeast(0),
            topRightReserve = a.top)
        Log.i(TAG, "Görünür alan $a")
    }

    private fun teardown() {
        handler.removeCallbacksAndMessages(null)
        showAppBar(false)
        // Araç bağlantısı bitti: araç ekranındaki telefon uygulaması telefona geri dönsün
        if (DirectApps.active.value != null) kotlinx.coroutines.runBlocking { kotlinx.coroutines.withTimeoutOrNull(1500) { DirectApps.close() } }
        DirectApps.displayId = -1
        scope.coroutineContext[kotlinx.coroutines.Job]?.children?.forEach { it.cancel() }
        ui?.destroy()
        ui = null
        presentation?.dismiss()
        presentation = null
        virtualDisplay?.release()
        virtualDisplay = null
        DirectApps.releaseDisplay()
        carDisplay = null
    }

    // ---- Dokunma aktarımı ----

    /**
     * Android Auto harita yüzeyinde hızlı iki dokunmayı "yakınlaştır" (çift dokunma) sayıp tıklama yerine
     * ölçek olayı gönderir. Klavyede hızlı yazarken harfler kaybolmasın diye bunu dokunmaya çeviriyoruz.
     */
    override fun onScale(focusX: Float, focusY: Float, scaleFactor: Float) {
        if (scaleFactor != DOUBLE_TAP_ZOOM) {
            // İki parmakla büyütme/küçültme: haritadaysak haritaya
            com.newrex.auto.ui.MapGestures.onScale?.invoke(focusX, focusY, scaleFactor)
            return
        }
        // Android Auto sadece ilk dokunmanın yerini bildiriyor; ikinci dokunmanın nereye yapıldığını bilemeyiz.
        // Yanlış harf yazmaktansa sadece ilk dokunmayı uyguluyoruz.
        tap(focusX, focusY)
    }

    override fun onClick(x: Float, y: Float) = tap(x, y)

    private var pendingUp: Runnable? = null

    /**
     * Android Auto kaydırmanın nerede yapıldığını söylemiyor. Kaydırılabilen bir listeye dokunulduysa, birkaç saniye
     * içindeki kaydırma o listeden başlar (ör. soldaki listeye dokunup kaydırınca liste kayar). Tuşa dokunmak ya da
     * birkaç saniye beklemek bunu bitirir; kaydırma yine ekranın ortasından başlar.
     */
    private var anchorUntil = 0L
    private var anchorX = -1f
    private var anchorY = -1f
    private var anchorScreen: Any? = null
    private var dragFromX = 0f
    private var dragFromY = 0f

    private fun tap(x: Float, y: Float) {
        // Son dokunulan listeye kaydırma kapalı: ortadan kaydırma hep ortadaki içeriğe gitsin (yan listelerde tuş var)
        if (ANCHOR_ENABLED && DirectApps.active.value == null && scrollableAt(x, y)) {
            anchorX = x; anchorY = y; anchorScreen = ui?.screenKey
            anchorUntil = SystemClock.uptimeMillis() + ANCHOR_MS
        } else anchorX = -1f
        // Android Auto'nun ev tuşuna basılınca aynı dokunuş yüzeye de geliyor; bu dokunuş başlayan sayfa geçişini
        // yarıda kesip geri döndürüyordu. Ev tuşundan hemen sonraki dokunuş yok sayılır.
        if (SystemClock.uptimeMillis() - (ui?.lastHomeAt ?: 0L) < 600) return
        if (dragStart != 0L) finishDrag()
        // Önceki dokunmanın bırakılması beklerken yenisi gelirse önce onu bitir; yoksa hızlı yazarken harf kaybolur
        pendingUp?.let { handler.removeCallbacks(it); it.run() }
        val t = SystemClock.uptimeMillis()
        inject(MotionEvent.ACTION_DOWN, x, y, t, t)
        // Web sayfaları (YouTube) aynı anda gelen bas-bırak'ı dokunma saymayabiliyor; gerçek parmak gibi kısa bekle
        val up = object : Runnable {
            override fun run() {
                if (pendingUp === this) pendingUp = null
                inject(MotionEvent.ACTION_UP, x, y, t, SystemClock.uptimeMillis())
            }
        }
        pendingUp = up
        handler.postDelayed(up, 70)
    }

    override fun onScroll(distanceX: Float, distanceY: Float) {
        // Haritada çevirme modu açıksa kaydırma haritayı döndürür (Android Auto çevirme hareketini iletmiyor)
        if (com.newrex.auto.ui.MapGestures.onScroll?.invoke(distanceX, distanceY) == true) return
        val now = SystemClock.uptimeMillis()
        if (dragStart == 0L) {
            dragStart = now
            val anchored = anchorX >= 0 && now < anchorUntil && anchorScreen != null && anchorScreen == ui?.screenKey
            // Aynı listeyi kaydırmaya devam ederken süre uzar
            if (anchored) anchorUntil = now + ANCHOR_MS
            dragX = if (anchored) anchorX else width / 2f
            dragY = if (anchored) anchorY else height / 2f
            dragFromX = dragX; dragFromY = dragY
            inject(MotionEvent.ACTION_DOWN, dragX, dragY, dragStart, now)
        }
        dragX -= distanceX
        dragY -= distanceY
        inject(MotionEvent.ACTION_MOVE, dragX, dragY, dragStart, now)
        handler.removeCallbacks(endDrag)
        handler.postDelayed(endDrag, 120)
    }

    override fun onFling(velocityX: Float, velocityY: Float) {
        if (dragStart != 0L) finishDrag()
    }

    private fun finishDrag() {
        handler.removeCallbacks(endDrag)
        if (dragStart == 0L) return
        // Titrek bir dokunma da kaydırma olarak gelebiliyor; çok az hareket ettiyse ekranın ortasındaki
        // öğeye yanlışlıkla basılmasın diye dokunmayı iptal et
        val moved = kotlin.math.hypot(dragX - dragFromX, dragY - dragFromY)
        val action = if (moved < carContext.resources.displayMetrics.density * 12) MotionEvent.ACTION_CANCEL else MotionEvent.ACTION_UP
        inject(action, dragX, dragY, dragStart, SystemClock.uptimeMillis())
        dragStart = 0L
    }

    /** Dokunulan nokta kaydırılabilen bir listenin (kanal listesi, ayarlar vb.) içinde mi? */
    private fun scrollableAt(x: Float, y: Float): Boolean {
        val root = presentation?.window?.decorView ?: return false
        val loc = IntArray(2)
        fun find(v: android.view.View): Boolean {
            if (v.visibility != android.view.View.VISIBLE) return false
            v.getLocationOnScreen(loc)
            if (x < loc[0] || y < loc[1] || x >= loc[0] + v.width || y >= loc[1] + v.height) return false
            val scrolls = (v is androidx.recyclerview.widget.RecyclerView || v is android.widget.ScrollView ||
                v is android.widget.AbsListView) && (v.canScrollVertically(1) || v.canScrollVertically(-1))
            if (scrolls) return true
            if (v is android.view.ViewGroup) for (i in v.childCount - 1 downTo 0) if (find(v.getChildAt(i))) return true
            return false
        }
        return runCatching { find(root) }.getOrDefault(false)
    }

    private fun inject(action: Int, x: Float, y: Float, downTime: Long, eventTime: Long) {
        if (action == MotionEvent.ACTION_DOWN) {
            gestureToBar = DirectApps.active.value != null && hitsAppBar(x, y)
            gestureToApp = DirectApps.active.value != null && !gestureToBar
        }
        if (gestureToApp) { DirectApps.touch(action, x, y, downTime, eventTime); return }
        if (gestureToBar) {
            val v = appBar?.window?.decorView ?: return
            val loc = IntArray(2)
            v.getLocationOnScreen(loc)
            val ev = MotionEvent.obtain(downTime, eventTime, action, x - loc[0], y - loc[1], 0).apply { source = InputDevice.SOURCE_TOUCHSCREEN }
            v.dispatchTouchEvent(ev)
            ev.recycle()
            return
        }
        val root = presentation?.window?.decorView ?: return
        val ev = MotionEvent.obtain(downTime, eventTime, action, x, y, 0).apply {
            source = InputDevice.SOURCE_TOUCHSCREEN
        }
        root.dispatchTouchEvent(ev)
        ev.recycle()
    }

    private companion object {
        const val TAG = "NewREX"
        /** Android Auto çift dokunmada bu ölçek değerini gönderir. */
        const val DOUBLE_TAP_ZOOM = 2f
        /** Listeye dokunduktan sonra kaydırmanın o listeye gittiği süre. */
        const val ANCHOR_MS = 4_000L
        const val ANCHOR_ENABLED = false
    }
}
