// NewREX Android Auto — Copyright (C) 2026 NewREX — GPL-3.0-or-later (bkz. NOTICE.md)
package com.newrex.auto.pages

import android.content.Context
import android.content.Intent
import android.graphics.drawable.Drawable
import android.view.Gravity
import android.view.View
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import com.newrex.auto.R
import com.newrex.auto.data.Prefs
import com.newrex.auto.t
import com.newrex.auto.ui.CarUi
import com.newrex.auto.ui.CardArt
import com.newrex.auto.ui.MATCH
import com.newrex.auto.ui.Page
import com.newrex.auto.ui.Palette
import com.newrex.auto.ui.WRAP
import com.newrex.auto.ui.WrapLayout
import com.newrex.auto.ui.dp
import com.newrex.auto.ui.dpf
import com.newrex.auto.ui.icon
import com.newrex.auto.ui.label
import com.newrex.auto.ui.lp
import com.newrex.auto.ui.margins
import com.newrex.auto.ui.onTap
import com.newrex.auto.ui.pill
import com.newrex.auto.ui.rounded
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Ana sayfadaki kutular: 4 büyük kart ve alttaki 3 kısa yol. Her kutuya NewREX'in bir bölümü ya da telefondaki bir
 * uygulama (Spotify, WhatsApp…) konabilir. Kayıt biçimi: "" varsayılan, "sec:<bölüm>", "app:<paket>".
 */
object HomeSlots {
    /** En fazla kutu: 4 büyük + 6 alt. Kaç alt kutu görüneceği [Prefs.homeSmallCount]. */
    const val COUNT = 10
    const val BIG = 4

    /** Şu an görünen kutu sayısı (büyükler + seçilen alt kutu sayısı). */
    fun active() = BIG + Prefs.homeSmallCount

    class Entry(
        val key: String,
        val title: String,
        val subtitle: String,
        val icon: Int,
        val color: Int,
        /** Büyük kartın arka plan çizimi (yoksa düz). */
        val art: CardArt.Kind?,
        /** Telefon uygulamasının kendi simgesi. */
        val appIcon: Drawable? = null,
        val open: (CarUi) -> Unit,
    )

    fun sections(): List<Entry> = listOf(
        Entry("sec:tv", "TV", t("Kanallar, IPTV, TV+"), R.drawable.ic_live_tv, 0xFF0EA5E9.toInt(), CardArt.Kind.TV) { it.push(TvHubPage(it)) },
        Entry("sec:youtube", "YouTube", t("Video izle"), R.drawable.ic_smart_display, 0xFFE11D2E.toInt(), CardArt.Kind.YOUTUBE) { it.push(WebPage(it, WebPage.Mode.YOUTUBE)) },
        Entry("sec:radio", t("Radyo"), t("Türk radyoları"), R.drawable.ic_radio, 0xFF8B3CF6.toInt(), CardArt.Kind.RADIO) { it.push(RadioPage(it)) },
        Entry("sec:web", "Web", t("İnternet tarayıcı"), R.drawable.ic_language, 0xFF2563EB.toInt(), CardArt.Kind.WEB) { it.push(WebPage(it, WebPage.Mode.WEB)) },
        Entry("sec:favorites", t("Favoriler"), t("Kanal ve radyoların"), R.drawable.ic_star, 0xFFB45309.toInt(), null) { it.push(FavoritesPage(it)) },
        Entry("sec:settings", t("Ayarlar"), t("Tema, ses, sürüş"), R.drawable.ic_settings, 0xFF475569.toInt(), null) { it.push(SettingsPage(it)) },
        Entry("sec:media", t("Medya"), t("Telefondaki video ve müzik"), R.drawable.ic_photo, 0xFF059669.toInt(), null) { it.push(LocalMediaPage(it)) },
        Entry("sec:vehicle", t("Araç"), t("Hız, yolculuk, bakım"), R.drawable.ic_car, 0xFFC42A35.toInt(), null) { it.push(VehiclePage(it)) },
        Entry("sec:weather", t("Hava durumu"), t("Saatlik ve günlük"), R.drawable.ic_cloud, 0xFF64748B.toInt(), CardArt.Kind.WEATHER) { it.push(WeatherPage(it)) },
        Entry("sec:fm", t("FM radyo"), t("Frekansla ara"), R.drawable.ic_radio, 0xFFFF7A1A.toInt(), null) { it.push(FmTunerPage(it)) },
        Entry("sec:podcast", "Podcast", t("Kaldığın yerden dinle"), R.drawable.ic_podcast, 0xFF6D28D9.toInt(), null) { it.push(PodcastPage(it)) },
        Entry("sec:mirror", t("Yansıt"), t("Telefon ekranını göster"), R.drawable.ic_cast, 0xFF15803D.toInt(), null) { it.push(MirrorPage(it)) },
        Entry("sec:phoneapps", t("Telefon uygulamaları"), t("Telefondaki tüm uygulamalar"), R.drawable.ic_apps, 0xFF0D9488.toInt(), null) { it.push(PhoneAppsPage(it)) },
        Entry("sec:equalizer", t("Ekolayzır"), t("Sesi ayarla"), R.drawable.ic_tune, 0xFF7C3AED.toInt(), null) { it.push(EqualizerPage(it)) },
        Entry("sec:voice", t("Sesli komut"), t("Ne istediğini söyle"), R.drawable.ic_mic, 0xFF0891B2.toInt(), null) { startVoice(it) },
        Entry("sec:apps", t("Tümü"), t("Tüm uygulamalar"), R.drawable.ic_apps, 0xFF334155.toInt(), null) { it.push(AppsPage(it)) },
    )

    /** Kutunun varsayılanı: büyükler eski kart sırasına göre, küçükler Favoriler / Ayarlar / Medya. */
    fun defaultKey(i: Int): String {
        if (i < BIG) {
            val ids = listOf("tv", "youtube", "radio", "web")
            val order = Prefs.cardOrder.let { if (it.size == 4 && it.toSet() == ids.toSet()) it else ids }
            return "sec:" + order[i]
        }
        return listOf("sec:favorites", "sec:settings", "sec:media", "sec:weather", "sec:podcast", "sec:fm")[i - BIG]
    }

    /** "Tümü" alt sırada sabit durduğu için bir kutuya kaydedilmişse (eski sürümden) yok sayılır; çift Tümü olmaz. */
    fun keyAt(i: Int): String = Prefs.homeSlots.getOrNull(i)?.takeIf { it.isNotBlank() && it != "sec:apps" } ?: defaultKey(i)

    fun set(i: Int, key: String) {
        val list = MutableList(COUNT) { Prefs.homeSlots.getOrNull(it) ?: "" }
        list[i] = key
        Prefs.homeSlots = list
    }

    fun entry(ctx: Context, key: String): Entry? {
        if (key.startsWith("sec:")) return sections().firstOrNull { it.key == key }
        if (!key.startsWith("app:")) return null
        val pkg = key.removePrefix("app:")
        val pm = ctx.packageManager
        val info = runCatching { pm.getApplicationInfo(pkg, 0) }.getOrNull() ?: return null
        val name = info.loadLabel(pm).toString()
        val icon = runCatching { pm.getApplicationIcon(pkg) }.getOrNull()
        return Entry(key, name, t("Telefon uygulaması"), R.drawable.ic_apps, brandColor(pkg, icon), null,
            appIcon = icon) { openAppAnywhere(it, name, pkg) }
    }

    private val brandCache = HashMap<String, Int>()

    /**
     * Uygulamanın marka rengi (Spotify yeşili, WhatsApp yeşili…): simgesi küçük çizilip en baskın canlı renk seçilir.
     * Uygulama başına bir kez hesaplanır, sonra bellekten gelir.
     */
    fun brandColor(pkg: String, icon: Drawable?): Int = brandCache.getOrPut(pkg) {
        val d = icon?.constantState?.newDrawable()?.mutate() ?: return@getOrPut Palette.accent
        runCatching {
            val n = 40
            val bmp = android.graphics.Bitmap.createBitmap(n, n, android.graphics.Bitmap.Config.ARGB_8888)
            d.setBounds(0, 0, n, n); d.draw(android.graphics.Canvas(bmp))
            val px = IntArray(n * n).also { bmp.getPixels(it, 0, n, 0, 0, n, n) }
            bmp.recycle()
            // Renk tonuna göre 18 kutu; canlı (doygun ve parlak) pikseller sayılır
            val w = FloatArray(18); val r = FloatArray(18); val g = FloatArray(18); val b = FloatArray(18)
            val hsv = FloatArray(3)
            for (c in px) {
                if ((c ushr 24) < 160) continue
                android.graphics.Color.colorToHSV(c, hsv)
                if (hsv[1] < 0.35f || hsv[2] < 0.35f) continue
                val k = (hsv[0] / 20f).toInt().coerceIn(0, 17)
                val wt = hsv[1] * hsv[2]
                w[k] += wt; r[k] += android.graphics.Color.red(c) * wt; g[k] += android.graphics.Color.green(c) * wt; b[k] += android.graphics.Color.blue(c) * wt
            }
            val best = w.indices.maxByOrNull { w[it] } ?: return@runCatching null
            if (w[best] < 8f) return@runCatching null
            android.graphics.Color.rgb((r[best] / w[best]).toInt(), (g[best] / w[best]).toInt(), (b[best] / w[best]).toInt())
        }.getOrNull() ?: Palette.accent
    }

    /** Kartın arka planındaki büyük, soluk logo için simgenin kopyası (uyarlanabilir simgede sadece logonun kendisi). */
    fun logoArt(icon: Drawable): Drawable? {
        val d = icon.constantState?.newDrawable()?.mutate() ?: return null
        return if (android.os.Build.VERSION.SDK_INT >= 26 && d is android.graphics.drawable.AdaptiveIconDrawable) d.foreground ?: d else d
    }

    /** Kutudaki içerik (uygulama silindiyse varsayılan). */
    fun entryAt(ctx: Context, i: Int): Entry = entry(ctx, keyAt(i)) ?: entry(ctx, defaultKey(i))!!

    fun signature() = (0 until active()).joinToString(",") { keyAt(it) } + "|all" + Prefs.allAppsPos + "|n" + Prefs.homeSmallCount

    /** "Tümü" düğmesini alt sıradaki seçilen yere koyar; her zaman listede kalır. */
    fun <T> withAll(slots: List<T>, all: T): List<T> =
        slots.toMutableList().apply { add(Prefs.allAppsPos.coerceIn(0, size), all) }
}

/**
 * Telefon uygulamasını araç ekranında açar. NewREX'in yardımcısı (ya da Shizuku) hazırsa doğrudan; değilse
 * uygulama telefonda açılır ve ekran yansıtmaya geçilir.
 */
fun openAppAnywhere(ui: CarUi, name: String, pkg: String) {
    val ctx = ui.ctx
    val direct = com.newrex.auto.DirectApps
    if (direct.ownRunning() || direct.granted() || com.newrex.auto.SelfAdb.expected(ctx)) {
        openPhoneApp(ui, name, pkg); return
    }
    runCatching {
        ctx.packageManager.getLaunchIntentForPackage(pkg)?.let { ctx.startActivity(it.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
    }
    ui.toast(t("{0} telefonda açıldı; araç ekranında görmek için yansıtmayı başlat.", name), long = true)
    ui.push(MirrorPage(ui))
}

/** "Bu kutuya ne koyalım?": NewREX bölümleri ve telefondaki uygulamalar. */
class HomeSlotPickerPage(ui: CarUi, private val slot: Int) : Page(ui) {
    override val title = t("Bu kutuya ne koyalım?")

    override fun build(): View = with(ctx) {
        val col = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(16), dp(8), dp(16), dp(16)) }
        val current = HomeSlots.keyAt(slot)

        fun tile(title: String, iconView: View, selected: Boolean, onPick: () -> Unit) = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(12), dp(8), dp(14), dp(8))
            background = rounded(0xCC14161C.toInt(), dpf(16), dp(if (selected) 2 else 1), if (selected) Palette.accent else 0x1FFFFFFF)
            addView(iconView, lp(dp(36), dp(36)).margins(r = dp(10)))
            addView(label(title, 15f, bold = selected, lines = 2), lp(dp(130), WRAP))
            onTap(onPick)
        }
        fun pick(key: String) {
            HomeSlots.set(slot, key)
            ui.toast(t("Ana sayfa güncellendi"))
            ui.back()
        }

        col.addView(pill(t("Varsayılana dön"), R.drawable.ic_refresh, heightDp = 40) { pick("") }, lp(WRAP, dp(40)).margins(b = dp(6)))
        col.addView(label("NewREX", 17f, Palette.TEXT_DIM, bold = true), lp(MATCH, WRAP).margins(t = dp(10), b = dp(8)))
        val secs = WrapLayout(this, dp(10), dp(10))
        HomeSlots.sections().filter { it.key != "sec:apps" }.forEach { e ->
            val ic = android.widget.FrameLayout(this).apply {
                background = rounded(e.color, dpf(10))
                addView(icon(e.icon, 20), android.widget.FrameLayout.LayoutParams(dp(20), dp(20), Gravity.CENTER))
            }
            secs.addView(tile(e.title, ic, e.key == current) { pick(e.key) }, android.view.ViewGroup.LayoutParams(WRAP, dp(56)))
        }
        col.addView(secs, lp(MATCH, WRAP))

        col.addView(label(t("Telefon uygulamaları"), 17f, Palette.TEXT_DIM, bold = true), lp(MATCH, WRAP).margins(t = dp(18), b = dp(8)))
        val apps = WrapLayout(this, dp(10), dp(10))
        col.addView(apps, lp(MATCH, WRAP))
        val loading = label(t("Uygulamalar yükleniyor…"), 14f, Palette.TEXT_DIM)
        col.addView(loading)
        scope.launch {
            val list = withContext(Dispatchers.IO) {
                phoneApps(ctx).sortedBy { it.first.lowercase() }.map { (name, pkg) ->
                    Triple(name, pkg, runCatching { ctx.packageManager.getApplicationIcon(pkg) }.getOrNull())
                }
            }
            loading.visibility = View.GONE
            list.forEach { (name, pkg, d) ->
                val iv = ImageView(ctx).apply { setImageDrawable(d); scaleType = ImageView.ScaleType.FIT_CENTER }
                apps.addView(tile(name, iv, "app:$pkg" == current) { pick("app:$pkg") }, android.view.ViewGroup.LayoutParams(WRAP, dp(56)))
            }
        }
        ScrollView(this).apply { isVerticalScrollBarEnabled = false; addView(col) }
    }
}

/** Ana sayfadaki 7 kutunun listesi: birine basınca içine ne konacağı seçilir. */
class HomeSlotsEditPage(ui: CarUi) : Page(ui) {
    override val title = t("Ana sayfayı düzenle")
    private lateinit var col: LinearLayout

    override fun build(): View = with(ctx) {
        col = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(16), dp(8), dp(16), dp(16)) }
        fill()
        ScrollView(this).apply {
            isVerticalScrollBarEnabled = false; addView(col)
            // Hep en üstten açılsın (kutu sayısı seçeneği en üstte); dokunulan düğme sayfayı aşağı kaydırmasın
            descendantFocusability = android.view.ViewGroup.FOCUS_BLOCK_DESCENDANTS
            post { scrollTo(0, 0) }
        }
    }

    override fun onShow() { if (::col.isInitialized) fill() }

    private fun fill(): Unit = with(ctx) {
        col.removeAllViews()
        // Alt sıradaki kutu sayısı
        col.addView(label(t("Alt sıradaki kutu sayısı"), 16f, bold = true), lp(MATCH, WRAP).margins(b = dp(4)))
        col.addView(label(t("Daha çok uygulama koymak için artır; kutular sığacak şekilde küçülür."), 14f, Palette.TEXT_DIM, lines = 2),
            lp(MATCH, WRAP).margins(b = dp(8)))
        col.addView(WrapLayout(this, dp(10), dp(10)).apply {
            val n = Prefs.homeSmallCount
            for (c in 3..6) addView(pill("$c", R.drawable.ic_apps, selected = n == c, heightDp = 44) { Prefs.homeSmallCount = c; fill() },
                android.view.ViewGroup.LayoutParams(WRAP, dp(44)))
        }, lp(MATCH, WRAP).margins(b = dp(18)))
        // Araç kartındaki fotoğraf
        col.addView(label(t("Araç kartındaki fotoğraf"), 16f, bold = true), lp(MATCH, WRAP).margins(b = dp(8)))
        col.addView(WrapLayout(this, dp(10), dp(10)).apply {
            val mode = Prefs.homeCarMode
            addView(pill(t("Aracım'daki araç"), R.drawable.ic_car, selected = mode == 0, heightDp = 44) { Prefs.homeCarMode = 0; fill() },
                android.view.ViewGroup.LayoutParams(WRAP, dp(44)))
            addView(pill(t("Hazır C-HR fotoğrafı"), R.drawable.ic_photo, selected = mode == 1, heightDp = 44) { Prefs.homeCarMode = 1; fill() },
                android.view.ViewGroup.LayoutParams(WRAP, dp(44)))
            addView(pill(t("Telefondan seç"), R.drawable.ic_photo, selected = mode == 2, heightDp = 44) {
                com.newrex.auto.CarImageActivity.startHome(applicationContext)
                ui.toast(t("Telefonunda görsel seçme ekranı açıldı. Arka planı silip önizleyebilirsin."), long = true)
            }, android.view.ViewGroup.LayoutParams(WRAP, dp(44)))
        }, lp(MATCH, WRAP).margins(b = dp(18)))
        // "Tümü" düğmesinin yeri: kaldırılamaz, sadece alt sırada yeri seçilir
        col.addView(label(t("Tümü düğmesinin yeri"), 16f, bold = true), lp(MATCH, WRAP).margins(b = dp(4)))
        col.addView(label(t("Tümü düğmesi alt sırada her zaman durur; sadece yerini değiştirebilirsin."), 14f, Palette.TEXT_DIM, lines = 2),
            lp(MATCH, WRAP).margins(b = dp(8)))
        col.addView(WrapLayout(this, dp(10), dp(10)).apply {
            val pos = Prefs.allAppsPos
            for (p in 0..Prefs.homeSmallCount) addView(pill(t("{0}. sıra", p + 1), R.drawable.ic_apps, selected = pos == p, heightDp = 44) { Prefs.allAppsPos = p; fill() },
                android.view.ViewGroup.LayoutParams(WRAP, dp(44)))
        }, lp(MATCH, WRAP).margins(b = dp(18)))
        col.addView(label(t("Değiştirmek istediğin kutuya bas. NewREX'in bir bölümünü ya da telefondaki bir uygulamayı (Spotify, WhatsApp…) koyabilirsin."),
            14f, Palette.TEXT_DIM, lines = 3), lp(MATCH, WRAP).margins(b = dp(10)))
        for (i in 0 until HomeSlots.active()) {
            val e = HomeSlots.entryAt(this, i)
            val name = if (i < HomeSlots.BIG) t("Büyük kutu {0}", i + 1) else t("Alt kutu {0}", i - HomeSlots.BIG + 1)
            col.addView(LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(dp(14), dp(10), dp(14), dp(10))
                background = rounded(0xCC14161C.toInt(), dpf(16), dp(1), 0x1FFFFFFF)
                val ic: View = e.appIcon?.let { d -> ImageView(this@with).apply { setImageDrawable(d) } }
                    ?: android.widget.FrameLayout(this@with).apply {
                        background = rounded(e.color, dpf(10))
                        addView(icon(e.icon, 20), android.widget.FrameLayout.LayoutParams(dp(20), dp(20), Gravity.CENTER))
                    }
                addView(ic, lp(dp(38), dp(38)).margins(r = dp(12)))
                addView(LinearLayout(this@with).apply {
                    orientation = LinearLayout.VERTICAL
                    addView(label(name, 13f, Palette.TEXT_DIM))
                    addView(label(e.title, 17f, bold = true))
                }, lp(0, WRAP, 1f))
                addView(pill(t("Değiştir"), heightDp = 40) { ui.push(HomeSlotPickerPage(ui, i)) }, lp(WRAP, dp(40)))
                onTap { ui.push(HomeSlotPickerPage(ui, i)) }
            }, lp(MATCH, WRAP).margins(b = dp(8)))
        }
    }
}
