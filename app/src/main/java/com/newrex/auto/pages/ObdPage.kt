// NewREX Android Auto — Copyright (C) 2026 NewREX — GPL-3.0-or-later (bkz. NOTICE.md)
package com.newrex.auto.pages

import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import com.newrex.auto.R
import com.newrex.auto.data.Obd
import com.newrex.auto.t
import com.newrex.auto.ui.CarUi
import com.newrex.auto.ui.MATCH
import com.newrex.auto.ui.ObdBar
import com.newrex.auto.ui.ObdGauge
import com.newrex.auto.ui.Page
import com.newrex.auto.ui.Palette
import com.newrex.auto.ui.WRAP
import com.newrex.auto.ui.dp
import com.newrex.auto.ui.dpf
import com.newrex.auto.ui.flp
import com.newrex.auto.ui.label
import com.newrex.auto.ui.lp
import com.newrex.auto.ui.margins
import com.newrex.auto.ui.neonText
import com.newrex.auto.ui.panel
import com.newrex.auto.ui.pill
import com.newrex.auto.ui.rounded
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch
import java.util.Locale

/**
 * Motor paneli (OBD-II): canlı neon göstergeler, arabanın verdiği bütün veriler, arıza kodları ve araç bilgisi.
 * Sadece okunur; arabada hiçbir şey değiştirilmez. Araba vermeyen veriler gösterilmez.
 */
class ObdPage(ui: CarUi) : Page(ui) {
    override val title = t("Motor")

    private enum class Tab { LIVE, ALL, CODES, INFO }
    private var tab = Tab.LIVE
    private lateinit var body: FrameLayout
    private lateinit var tabs: LinearLayout
    private lateinit var status: TextView

    // Canlı
    private var gRpm: ObdGauge? = null
    private var gSpeed: ObdGauge? = null
    private var gCool: ObdGauge? = null
    private val stat = HashMap<String, TextView>()
    private val bars = HashMap<String, Pair<ObdBar, TextView>>()
    // Tüm veriler
    private val allViews = HashMap<String, Triple<TextView, ObdBar, Obd.Def>>()
    private var shownPids: Set<String> = emptySet()
    // Arıza / bilgi
    private var codes: Triple<List<String>?, List<String>?, List<String>?>? = null
    private var freeze: Pair<String?, Map<String, Float>>? = null
    private var vin: String? = null
    private var reading = false

    override fun build(): View = with(ctx) {
        status = label("", 14f, Palette.TEXT_DIM)
        tabs = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        body = FrameLayout(this)
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(8), dp(20), dp(8))
            addView(LinearLayout(this@with).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                addView(tabs, lp(0, WRAP, 1f))
                addView(status, lp(WRAP, WRAP).margins(l = dp(12)))
                addView(pill(t("Yenile"), R.drawable.ic_refresh, heightDp = 40) { refreshData() }, lp(WRAP, dp(40)).margins(l = dp(12)))
            }, lp(MATCH, dp(48)))
            addView(body, lp(MATCH, 0, 1f).margins(t = dp(8)))
        }
        refreshTabs()
        show()
        scope.launch {
            combine(Obd.state, Obd.values, Obd.mil) { s, v, m -> Triple(s, v, m) }.collect { (s, v, m) ->
                status.text = statusText(s, m)
                status.setTextColor(if (m?.first == true) Palette.ORANGE else Palette.TEXT_DIM)
                update(v)
            }
        }
        scope.launch { Obd.supportedPids.collect { if (tab == Tab.ALL && it != shownPids) show() } }
        root
    }

    /** Bağlantıyı baştan kurar: desteklenen veriler, km ve değerler yeniden sorulur. */
    private fun refreshData() {
        codes = null; freeze = null; vin = null
        Obd.stop()
        Obd.start(ctx)
        show()
    }

    private fun statusText(s: Obd.State, m: Pair<Boolean, Int>?): String = when (s) {
        Obd.State.CONNECTED -> if (m?.first == true) t("Arıza lambası yanıyor · {0} kod", m.second) else t("Bağlı · canlı")
        Obd.State.CONNECTING -> t("Bağlanıyor…")
        Obd.State.NO_ECU -> t("Araç cevap vermiyor (kontak açık mı?)")
        Obd.State.ERROR -> t("Adaptöre bağlanılamadı")
        Obd.State.OFF -> if (Obd.configured) t("Bağlı değil") else t("Adaptör seçilmedi")
    }

    private fun refreshTabs(): Unit = with(ctx) {
        tabs.removeAllViews()
        listOf(Tab.LIVE to t("Canlı"), Tab.ALL to t("Tüm veriler"), Tab.CODES to t("Arızalar"), Tab.INFO to t("Araç bilgisi"))
            .forEachIndexed { i, (k, name) ->
                tabs.addView(pill(name, selected = k == tab, heightDp = 40) {
                    if (tab != k) { tab = k; refreshTabs(); show() }
                }, lp(WRAP, dp(40)).margins(l = if (i > 0) dp(8) else 0))
            }
    }

    private fun show() {
        body.removeAllViews()
        gRpm = null; gSpeed = null; gCool = null
        stat.clear(); bars.clear(); allViews.clear()
        body.addView(when (tab) {
            Tab.LIVE -> live()
            Tab.ALL -> all()
            Tab.CODES -> codesView()
            Tab.INFO -> info()
        }, flp(MATCH, MATCH))
        update(Obd.values.value)
        if (tab == Tab.CODES && codes == null) readCodes()
        if (tab == Tab.INFO && vin == null) readInfo()
    }

    private fun def(p: String) = Obd.DEFS.first { it.pid == p }
    private fun fmt(v: Float, d: Int) = if (d == 0) Math.round(v).toString() else "%.${d}f".format(Locale.US, v)

    // ---- Canlı ----

    private fun live(): View = with(ctx) {
        LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            gRpm = ObdGauge(this@with, t("Devir"), "rpm", 0f, 7000f, warn = 5500f, div = 1000f, majors = 7)
            gSpeed = ObdGauge(this@with, t("Hız"), "km/s", 0f, 200f, majors = 10)
            gCool = ObdGauge(this@with, t("Motor"), "°C", 40f, 130f, warn = 110f, majors = 6)
            for (g in listOf(gRpm!!, gSpeed!!, gCool!!)) addView(g, lp(0, MATCH, 1f))
            // Sağda özet sütunu
            addView(LinearLayout(this@with).apply {
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.CENTER_VERTICAL
                fun statRow(key: String, name: String) = panel(orientationVertical = false).apply {
                    gravity = Gravity.CENTER_VERTICAL
                    setPadding(dp(14), dp(8), dp(14), dp(8))
                    addView(label(name, 13f, Palette.TEXT_DIM), lp(0, WRAP, 1f))
                    val v = label("—", 20f, bold = true).apply { gravity = Gravity.END }
                    stat[key] = v
                    addView(v, lp(WRAP, WRAP))
                }
                addView(statRow("eco", t("Tüketim")), lp(MATCH, WRAP))
                addView(statRow("RV", t("Akü")), lp(MATCH, WRAP).margins(t = dp(6)))
                addView(statRow("5B", t("Hibrit akü")), lp(MATCH, WRAP).margins(t = dp(6)))
                addView(statRow("0F", t("Emme havası")), lp(MATCH, WRAP).margins(t = dp(6)))
                fun barRow(key: String, name: String) = LinearLayout(this@with).apply {
                    orientation = LinearLayout.VERTICAL
                    addView(LinearLayout(this@with).apply {
                        orientation = LinearLayout.HORIZONTAL
                        addView(label(name, 12f, Palette.TEXT_DIM), lp(0, WRAP, 1f))
                        val v = label("—", 12f, bold = true)
                        addView(v)
                        val b = ObdBar(this@with)
                        bars[key] = b to v
                    }, lp(MATCH, WRAP))
                    addView(bars.getValue(key).first, lp(MATCH, dp(7)).margins(t = dp(4)))
                }
                addView(barRow("49", t("Gaz pedalı")), lp(MATCH, WRAP).margins(t = dp(10)))
                addView(barRow("04", t("Motor yükü")), lp(MATCH, WRAP).margins(t = dp(8)))
            }, lp(dp(250), MATCH).margins(l = dp(12)))
        }
    }

    /** Anlık tüketim: araba veriyorsa yakıt debisi, vermiyorsa hava akışından (benzin) hesaplanır. */
    private fun consumption(v: Map<String, Float>): String? {
        val lh = Obd.fuelLh(v) ?: return null
        val kmh = v["0D"] ?: 0f
        if ((v["0C"] ?: 1f) < 1f) return t("Motor kapalı · EV")
        return if (kmh > 5) "${fmt(lh * 100f / kmh, 1)} L/100" else "${fmt(lh, 1)} L/sa"
    }

    private fun update(v: Map<String, Float>) {
        gRpm?.set(v["0C"]); gSpeed?.set(v["0D"]); gCool?.set(v["05"])
        stat["eco"]?.text = consumption(v) ?: "—"
        stat["RV"]?.text = (v["RV"] ?: v["42"])?.let { "${fmt(it, 1)} V" } ?: "—"
        stat["5B"]?.text = v["5B"]?.let { "%${fmt(it, 0)}" } ?: "—"
        stat["0F"]?.text = v["0F"]?.let { "${fmt(it, 0)}°C" } ?: "—"
        for ((k, pair) in bars) {
            val x = if (k == "49") v["PED"] ?: v["49"] ?: v["11"] else v[k]
            pair.first.set(x?.div(100f)); pair.second.text = x?.let { "%${fmt(it, 0)}" } ?: "—"
        }
        for ((p, tr) in allViews) {
            val (txt, bar, d) = tr
            val x = v[p]
            txt.text = x?.let { fmt(it, d.decimals) + if (d.unit.isNotEmpty()) " ${d.unit}" else "" } ?: "—"
            txt.setTextColor(if (x != null && d.warn != null && x >= d.warn) Palette.RED else Palette.TEXT)
            bar.set(x?.let { (it - d.min) / (d.max - d.min) })
        }
    }

    // ---- Tüm veriler ----

    private var cat = "Motor"
    private var catPage = 0
    private val PER_PAGE = 6

    /** Tüm veriler: solda kategoriler, sağda kaydırmasız büyük kartlar (en fazla 6; fazlası sayfa düğmeleriyle). */
    private fun all(): View = with(ctx) {
        val sup = Obd.supportedPids.value
        shownPids = sup
        val defs = Obd.DEFS.filter { sup.isEmpty() || it.pid in sup }
        val groups = linkedMapOf("Motor" to t("Motor"), "Sıcaklık" to t("Sıcaklıklar"), "Yakıt" to t("Yakıt ve hava"),
            "Pedal" to t("Pedal"), "Elektrik" to t("Elektrik"), "Kayıt" to t("Sayaçlar"))
            .filter { (g, _) -> defs.any { it.group == g } }
        if (groups.isEmpty()) return@with label(t("Araç bağlanınca, arabanın verdiği bütün veriler burada görünür."), 16f, Palette.TEXT_DIM, lines = 3)
        if (cat !in groups) { cat = groups.keys.first(); catPage = 0 }
        val list = defs.filter { it.group == cat }
        val pages = (list.size + PER_PAGE - 1) / PER_PAGE
        catPage = catPage.coerceIn(0, pages - 1)
        LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            // Sol: kategori listesi
            addView(LinearLayout(this@with).apply {
                orientation = LinearLayout.VERTICAL
                for ((g, name) in groups) {
                    val n = defs.count { it.group == g }
                    addView(pill("$name  $n", selected = g == cat, heightDp = 46) {
                        if (cat != g) { cat = g; catPage = 0; show() }
                    }, lp(MATCH, dp(46)).margins(b = dp(8)))
                }
            }, lp(dp(190), MATCH))
            // Sağ: 3 x 2 kart
            addView(LinearLayout(this@with).apply {
                orientation = LinearLayout.VERTICAL
                val shown = list.drop(catPage * PER_PAGE).take(PER_PAGE)
                for (r in 0 until 2) {
                    addView(LinearLayout(this@with).apply {
                        orientation = LinearLayout.HORIZONTAL
                        for (cI in 0 until 3) {
                            val d = shown.getOrNull(r * 3 + cI)
                            val m = lp(0, MATCH, 1f).margins(l = if (cI > 0) dp(10) else 0)
                            if (d == null) { addView(View(this@with), m); continue }
                            addView(panel().apply {
                                gravity = Gravity.CENTER_VERTICAL
                                setPadding(dp(18), dp(12), dp(18), dp(12))
                                addView(label(t(d.name), 15f, Palette.TEXT_DIM, lines = 1))
                                val v = label("—", 34f, bold = true, lines = 1)
                                addView(v, lp(MATCH, WRAP).margins(t = dp(6)))
                                val b = ObdBar(this@with)
                                addView(b, lp(MATCH, dp(6)).margins(t = dp(10)))
                                allViews[d.pid] = Triple(v, b, d)
                            }, m)
                        }
                    }, lp(MATCH, 0, 1f).margins(b = if (r == 0) dp(10) else 0))
                }
                if (pages > 1) addView(LinearLayout(this@with).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER
                    addView(pill("‹", selected = false, heightDp = 40) { if (catPage > 0) { catPage--; show() } }, lp(dp(70), dp(40)))
                    addView(label("${catPage + 1} / $pages", 16f, Palette.TEXT_DIM).apply { gravity = Gravity.CENTER }, lp(dp(90), WRAP))
                    addView(pill("›", selected = false, heightDp = 40) { if (catPage < pages - 1) { catPage++; show() } }, lp(dp(70), dp(40)))
                }, lp(MATCH, dp(48)).margins(t = dp(8)))
            }, lp(0, MATCH, 1f).margins(l = dp(16)))
        }
    }

    private fun scroll(v: View): View = ScrollView(ctx).apply {
        isVerticalScrollBarEnabled = false
        overScrollMode = View.OVER_SCROLL_NEVER
        addView(v, FrameLayout.LayoutParams(MATCH, WRAP))
    }

    // ---- Arızalar ----

    private fun readCodes() {
        if (reading || Obd.state.value != Obd.State.CONNECTED) return
        reading = true
        scope.launch {
            val a = Obd.readCodes("03"); val b = Obd.readCodes("07"); val c = Obd.readCodes("0A")
            codes = Triple(a, b, c)
            freeze = Obd.readFreeze()
            reading = false
            if (tab == Tab.CODES) show()
        }
    }

    private fun codesView(): View = with(ctx) {
        val col = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        val m = Obd.mil.value
        col.addView(panel(orientationVertical = false).apply {
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(18), dp(14), dp(18), dp(14))
            val on = m?.first == true
            addView(View(this@with).apply { background = rounded(if (on) Palette.ORANGE else Palette.GREEN, dpf(8)) }, lp(dp(16), dp(16)))
            addView(label(when {
                m == null -> t("Arıza lambası durumu okunuyor…")
                on -> t("Motor arıza lambası yanıyor")
                else -> t("Motor arıza lambası sönük")
            }, 17f, bold = true), lp(0, WRAP, 1f).margins(l = dp(14)))
            addView(pill(t("Yeniden oku"), heightDp = 38) { codes = null; freeze = null; readCodes(); show() }, lp(WRAP, dp(38)))
        }, lp(MATCH, WRAP))
        if (Obd.state.value != Obd.State.CONNECTED) {
            col.addView(label(t("Arıza kodlarını okumak için adaptör bağlı olmalı."), 15f, Palette.TEXT_DIM), lp(MATCH, WRAP).margins(t = dp(14)))
            return@with scroll(col)
        }
        val c = codes
        if (c == null) {
            col.addView(label(t("Arıza kodları okunuyor…"), 15f, Palette.TEXT_DIM), lp(MATCH, WRAP).margins(t = dp(14)))
            return@with scroll(col)
        }
        col.addView(LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            listOf(t("Kayıtlı") to c.first, t("Bekleyen") to c.second, t("Kalıcı") to c.third).forEachIndexed { i, (name, list) ->
                addView(panel().apply {
                    setPadding(dp(16), dp(12), dp(16), dp(12))
                    addView(label(name, 14f, Palette.TEXT_DIM))
                    when {
                        list == null -> addView(label(t("Okunamadı"), 16f, Palette.TEXT_FAINT), lp(MATCH, WRAP).margins(t = dp(6)))
                        list.isEmpty() -> addView(label(t("Kod yok"), 18f, Palette.GREEN, bold = true), lp(MATCH, WRAP).margins(t = dp(6)))
                        else -> list.forEach { code ->
                            addView(label(code, 22f, Palette.ORANGE, bold = true), lp(MATCH, WRAP).margins(t = dp(6)))
                            com.newrex.auto.data.DtcNames.describe(code)?.let {
                                addView(label(it, 12f, Palette.TEXT_DIM, lines = 2), lp(MATCH, WRAP))
                            }
                        }
                    }
                }, lp(0, WRAP, 1f).margins(l = if (i > 0) dp(10) else 0))
            }
        }, lp(MATCH, WRAP).margins(t = dp(10)))
        freeze?.first?.let { code ->
            col.addView(panel().apply {
                setPadding(dp(16), dp(12), dp(16), dp(12))
                addView(label(t("Arıza anının kaydı · {0}", code), 15f, bold = true))
                addView(label(freeze!!.second.entries.joinToString("   ") { (p, v) ->
                    val d = def(p); "${t(d.name)}: ${fmt(v, d.decimals)} ${d.unit}"
                }, 13f, Palette.TEXT_DIM, lines = 4), lp(MATCH, WRAP).margins(t = dp(6)))
            }, lp(MATCH, WRAP).margins(t = dp(10)))
        }
        col.addView(label(t("Sadece okunur. NewREX arıza kodlarını silmez, arabada hiçbir şeyi değiştirmez."), 12f, Palette.TEXT_FAINT, lines = 2),
            lp(MATCH, WRAP).margins(t = dp(12)))
        scroll(col)
    }

    // ---- Araç bilgisi ----

    private fun readInfo() {
        if (Obd.state.value != Obd.State.CONNECTED) return
        scope.launch {
            vin = Obd.readVin() ?: ""
            if (tab == Tab.INFO) show()
        }
    }

    private fun info(): View = with(ctx) {
        val v = Obd.values.value
        val col = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        fun row(name: String, value: String?) {
            col.addView(panel(orientationVertical = false).apply {
                gravity = Gravity.CENTER_VERTICAL
                setPadding(dp(18), dp(12), dp(18), dp(12))
                addView(label(name, 15f, Palette.TEXT_DIM), lp(0, WRAP, 1f))
                addView(label(value ?: "—", 17f, bold = true))
            }, lp(MATCH, WRAP).margins(b = dp(8)))
        }
        row(t("Şasi numarası (VIN)"), when (vin) { null -> t("Okunuyor…"); "" -> t("Araba vermiyor"); else -> vin })
        row(t("Kilometre"), v["A6"]?.let { "${fmt(it, 0)} km" } ?: t("Araba vermiyor"))
        row(t("Bu kontakta motor çalışma süresi"), v["1F"]?.let { val s = it.toInt(); "%d:%02d".format(s / 60, s % 60) })
        row(t("Arıza kodları silindikten beri"), listOfNotNull(v["31"]?.let { "${fmt(it, 0)} km" }, v["4E"]?.let { "${fmt(it, 0)} dk" }, v["30"]?.let { t("{0} ısınma", fmt(it, 0)) }).joinToString(" · ").ifBlank { null })
        row(t("Arıza lambasıyla"), listOfNotNull(v["21"]?.let { "${fmt(it, 0)} km" }, v["4D"]?.let { "${fmt(it, 0)} dk" }).joinToString(" · ").ifBlank { null })
        row(t("Hava basıncı"), v["33"]?.let { "${fmt(it, 0)} kPa" })
        row(t("Arabanın verdiği veri sayısı"), Obd.supportedPids.value.size.takeIf { it > 0 }?.toString())
        scroll(col)
    }
}
