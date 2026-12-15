// NewREX Android Auto — Copyright (C) 2026 NewREX — GPL-3.0-or-later (bkz. NOTICE.md)
package com.newrex.auto.ui

import android.content.Context
import android.graphics.BlurMaskFilter
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import android.view.View
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.roundToInt
import kotlin.math.sin

/** Göstergenin vurgu rengi: uygulamanın tema rengi (gri temada biraz açılır ki parlasın). */
fun gaugeAccent(): Int {
    val hsv = FloatArray(3); Color.colorToHSV(Palette.accent, hsv)
    if (hsv[1] < 0.2f) hsv[2] = maxOf(hsv[2], 0.85f)
    return Color.HSVToColor(hsv)
}

/**
 * Dijital gösterge paneli (premium otomobil göstergelerindeki gibi): solda köşeli çerçeveli hız kadranı, sağda
 * P/D ve canlı sürüş puanı kadranı, altta ince bilgi şeridi (menzil, saat, konum, dış sıcaklık). Ortası boştur;
 * oraya araç ya da harita konur ([centerRect]). Dokunmaları almaz, sadece çizer.
 */
class ClusterView(context: Context) : View(context) {
    var speed: Float? = null
        set(v) { field = v; target = (v ?: 0f).coerceIn(0f, MAX); lastNs = 0L; postInvalidateOnAnimation() }
    var score = 100
        set(v) { if (v != field) { field = v; invalidate() } }
    var driving = false
        set(v) { if (v != field) { field = v; invalidate() } }
    var speedCaption = "km/s"
        set(v) { if (v != field) { field = v; invalidate() } }
    /** Gösterge görünümü: 0 Klasik (tema renginde), 1 Sport (kırmızı parlayan kadranlar, hız ve devir). */
    var style = 0
        set(v) { if (v != field) { field = v; staticBmp?.recycle(); staticBmp = null; invalidate(); applyBackdrop(); (parent as? View)?.requestLayout() } }

    /**
     * Sport görünümde göstergenin (ortadaki araç/harita dahil) arkası siyah olur; kenarlara doğru sayfanın rengine
     * yumuşakça karışır. Ortadaki görünümü örtmesin diye bu zemin üst görünüme (göstergenin kabına) konur.
     */
    private fun applyBackdrop() {
        val p = parent as? View ?: return
        p.background = if (style == 1 && width > 0 && sportFits(width, height)) android.graphics.drawable.GradientDrawable().apply {
            gradientType = android.graphics.drawable.GradientDrawable.RADIAL_GRADIENT
            colors = intArrayOf(0xFF050507.toInt(), 0xF0050507.toInt(), 0x00050507)
            gradientRadius = width * 0.62f
            setGradientCenter(0.5f, 0.5f)
        } else null
    }

    override fun onAttachedToWindow() { super.onAttachedToWindow(); applyBackdrop() }
    override fun onSizeChanged(w: Int, h: Int, ow: Int, oh: Int) { super.onSizeChanged(w, h, ow, oh); applyBackdrop() }
    /** Motor devri (OBD bağlıysa); Sport görünümde sağ kadranda. */
    var rpm: Int? = null
        set(v) { if (v != field) { field = v; rpmTarget = ((v ?: 0) / 1000f).coerceIn(0f, 8f); lastNs = 0L; postInvalidateOnAnimation() } }
    private var rpmTarget = 0f
    private var rpmShown = 0f
    /** OBD bağlıyken kadran altı bilgiler: (hız altı: sıcaklık · tüketim, devir altı: hibrit akü / EV). */
    var obdHot = false
    var obdLine = arrayOf("", "")
        set(v) { if (!v.contentEquals(field)) { field = v; invalidate() } }
    /** Alt şerit: (sol, saat, orta, sağ). */
    var strip = arrayOf("", "", "", "")
        set(v) { if (!v.contentEquals(field)) { field = v; invalidate() } }

    private var staticBmp: android.graphics.Bitmap? = null
    private var staticKey = 0
    private val arcRect = RectF()

    override fun onDetachedFromWindow() {
        super.onDetachedFromWindow()
        staticBmp?.recycle(); staticBmp = null
    }

    private var target = 0f
    private var shown = 0f
    private var lastNs = 0L
    private val d = context.resources.displayMetrics.density

    private val line = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeCap = Paint.Cap.ROUND; strokeJoin = Paint.Join.ROUND }
    private val glow = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeCap = Paint.Cap.ROUND; strokeJoin = Paint.Join.ROUND }
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val txt = Paint(Paint.ANTI_ALIAS_FLAG)
    private val path = Path()
    private val light = Typeface.create("sans-serif-light", Typeface.NORMAL)
    private val regular = Typeface.create("sans-serif", Typeface.NORMAL)
    private val medium = Typeface.create("sans-serif-medium", Typeface.NORMAL)

    private companion object {
        const val MAX = 260f
        const val TEXT = 0xFFF2F2F5.toInt()
        const val DIM = 0x99FFFFFF.toInt()
        const val RED = 0xFFE11D48.toInt()
    }

    /** Sport her ekran boyutunda kalır (yanda kart açılınca da); dar alanda [sportK] oranı koruyarak küçültür. */
    private fun sportFits(w: Int, h: Int) = w > 0 && h > 0

    /**
     * Tasarım düzleminden ekrana ölçek: yatayda ekranı doldurur; dikeyde en fazla 1,35 kat esner (8 inç gibi daha
     * kare ekranlarda şekil bozulmasın), kalan boşlukta dikey ortalanır. (kx, ky, üst boşluk)
     */
    private fun sportK(w: Float, h: Float): FloatArray {
        val kx = w / 1400f
        val ky = minOf(h / 500f, kx * 1.35f)
        return floatArrayOf(kx, ky, (h - 500f * ky) / 2f)
    }

    /** Ortadaki boş alan (araç/harita için), görünümün kendi koordinatlarında. */
    fun centerRect(w: Int, h: Int): RectF =
        if (style == 1 && sportFits(w, h)) sportK(w.toFloat(), h.toFloat()).let { k -> RectF(w * 0.29f, k[2] + 60f * k[1], w * 0.71f, k[2] + 415f * k[1]) } else RectF(w * 0.27f, 0f, w * 0.73f, h * 0.9f)

    override fun onDraw(c: Canvas) {
        val t = System.nanoTime()
        val dt = if (lastNs == 0L) 0.016f else ((t - lastNs) / 1e9f).coerceIn(0f, 0.1f)
        lastNs = t
        shown += (target - shown) * (1 - exp(-dt * 12f))
        rpmShown += (rpmTarget - rpmShown) * (1 - exp(-dt * 8f))
        if (abs(target - shown) > 0.05f || abs(rpmTarget - rpmShown) > 0.005f) postInvalidateOnAnimation()
        else { shown = target; rpmShown = rpmTarget; lastNs = 0L }
        if (style == 1 && sportFits(width, height)) { drawSport(c); return }

        val w = width.toFloat(); val h = height.toFloat()
        val accent = gaugeAccent()
        val stripY = h * 0.92f
        // Dar (8 inç gibi) ekranlarda kadran yanlardan taşmasın
        val r = minOf(h * 0.44f, w * 0.205f)
        val cy = h * 0.47f
        // Çerçeve, parıltı ve degrade gibi değişmeyen kısımlar bir kez çizilip saklanır; her karede sadece ibre ve yazılar
        val key = (width * 31 + height) * 31 + accent
        if (staticBmp == null || staticKey != key) {
            staticBmp?.recycle()
            staticBmp = android.graphics.Bitmap.createBitmap(width.coerceAtLeast(1), height.coerceAtLeast(1), android.graphics.Bitmap.Config.ARGB_8888).also { b ->
                val sc = Canvas(b)
                frame(sc, w * 0.235f, cy, r, 110f, 140f, w * 0.27f, accent, left = true)
                frame(sc, w * 0.765f, cy, r, 70f, -140f, w * 0.73f, accent, left = false)
                line.strokeWidth = 1f * d
                line.shader = LinearGradient(w * 0.08f, 0f, w * 0.92f, 0f, intArrayOf(0, Palette.withAlpha(accent, 0x70), Palette.withAlpha(accent, 0x70), 0), floatArrayOf(0f, 0.2f, 0.8f, 1f), Shader.TileMode.CLAMP)
                sc.drawLine(w * 0.08f, stripY - 16 * d, w * 0.92f, stripY - 16 * d, line)
                line.shader = null
            }
            staticKey = key
        }
        c.drawBitmap(staticBmp!!, 0f, 0f, null)
        leftGauge(c, w, h, r, cy, accent)
        rightGauge(c, w, h, r, cy, accent)
        bottomStrip(c, w, stripY, accent)
    }

    /** Sol: sol kenara yaslı yarım çember kadran (0 altta, 260 üstte), üst ve alt uçlardan ortaya uzanan çizgiler. */
    private fun leftGauge(c: Canvas, w: Float, h: Float, r: Float, cy: Float, accent: Int) {
        val cx = w * 0.235f
        val start = 110f; val sweep = 140f   // 110° (sol alt) → 250° (sol üst), saat yönünde sola doğru
        // Çentikler ve rakamlar (iç kenarda)
        txt.typeface = regular; txt.textAlign = Paint.Align.CENTER
        txt.textSize = r * 0.085f
        var v = 0
        while (v <= MAX) {
            val a = Math.toRadians((start + sweep * v / MAX).toDouble())
            val major = v % 20 == 0
            val r1 = r * 0.96f
            val r2 = r1 - if (major) r * 0.07f else r * 0.035f
            line.strokeWidth = if (major) 2f * d else 1.2f * d
            line.color = if (v <= shown && shown > 0.5f) accent else 0x66FFFFFF
            c.drawLine(cx + r1 * cos(a).toFloat(), cy + r1 * sin(a).toFloat(), cx + r2 * cos(a).toFloat(), cy + r2 * sin(a).toFloat(), line)
            if (v % 40 == 0) {
                val rt = r2 - r * 0.1f
                txt.color = if (v <= shown && v > 0) accent else TEXT
                c.drawText("$v", cx + rt * cos(a).toFloat(), cy + rt * sin(a).toFloat() + txt.textSize * 0.35f, txt)
            }
            v += 10
        }
        // İbre: kadranın kenarından içe doğru parlayan ince çizgi
        val a = Math.toRadians((start + sweep * (shown / MAX).coerceIn(0f, 1f)).toDouble())
        val o = r * 1.0f; val i = r * 0.55f
        // Parıltı: bulanıklık filtresi yerine iki yarı saydam kalın çizgi (her karede bulanıklık hesaplamak pahalı)
        glow.maskFilter = null; glow.shader = null
        glow.color = Palette.withAlpha(accent, 0x2A); glow.strokeWidth = 11 * d
        c.drawLine(cx + o * cos(a).toFloat(), cy + o * sin(a).toFloat(), cx + i * cos(a).toFloat(), cy + i * sin(a).toFloat(), glow)
        glow.color = Palette.withAlpha(accent, 0x60); glow.strokeWidth = 6 * d
        c.drawLine(cx + o * cos(a).toFloat(), cy + o * sin(a).toFloat(), cx + i * cos(a).toFloat(), cy + i * sin(a).toFloat(), glow)
        line.color = Color.WHITE; line.strokeWidth = 2.6f * d
        c.drawLine(cx + o * cos(a).toFloat(), cy + o * sin(a).toFloat(), cx + i * cos(a).toFloat(), cy + i * sin(a).toFloat(), line)
        // Dijital hız
        txt.textAlign = Paint.Align.LEFT
        txt.typeface = light; txt.textSize = r * 0.42f; txt.color = TEXT
        val sx = cx - r * 0.38f
        c.drawText(shown.roundToInt().toString(), sx, cy + txt.textSize * 0.32f, txt)
        val numW = txt.measureText(shown.roundToInt().toString())
        txt.typeface = regular; txt.textSize = r * 0.08f; txt.color = DIM
        c.drawText(speedCaption, sx + numW + 6 * d, cy + txt.textSize * 0.4f, txt)
        line.color = Palette.withAlpha(accent, 0x80); line.strokeWidth = 1.2f * d
        c.drawLine(sx, cy + r * 0.26f, sx + r * 0.62f, cy + r * 0.26f, line)
    }

    /** Sağ: aynalı kadran; ortada P/D, yayda canlı sürüş puanı (0–100). */
    private fun rightGauge(c: Canvas, w: Float, h: Float, r: Float, cy: Float, accent: Int) {
        val cx = w * 0.765f
        val start = 70f; val sweep = -140f   // 70° (sağ alt) → -70° (sağ üst)
        txt.typeface = regular; txt.textAlign = Paint.Align.CENTER; txt.textSize = r * 0.085f
        val frac = (score / 100f).coerceIn(0f, 1f)
        for (i in 0..10) {
            val a = Math.toRadians((start + sweep * i / 10f).toDouble())
            val r1 = r * 0.96f; val r2 = r1 - if (i % 2 == 0) r * 0.07f else r * 0.035f
            line.strokeWidth = if (i % 2 == 0) 2f * d else 1.2f * d
            line.color = if (i / 10f <= frac) scoreColor(i * 10) else 0x66FFFFFF
            c.drawLine(cx + r1 * cos(a).toFloat(), cy + r1 * sin(a).toFloat(), cx + r2 * cos(a).toFloat(), cy + r2 * sin(a).toFloat(), line)
            if (i % 2 == 0) {
                val rt = r2 - r * 0.1f
                txt.color = TEXT
                c.drawText("${i * 10}", cx + rt * cos(a).toFloat(), cy + rt * sin(a).toFloat() + txt.textSize * 0.35f, txt)
            }
        }
        // Puan yayı (iç tarafta ince bant)
        val ra = r * 1.0f
        arcRect.set(cx - ra, cy - ra, cx + ra, cy + ra)
        glow.maskFilter = null; glow.strokeWidth = 4 * d; glow.color = Palette.withAlpha(scoreColor(score), 0xCC)
        c.drawArc(arcRect, start, sweep * frac, false, glow)
        // Büyük P / D ve alt yazılar
        txt.textAlign = Paint.Align.RIGHT
        txt.typeface = light; txt.textSize = r * 0.42f; txt.color = TEXT
        val ex = cx + r * 0.38f
        c.drawText(if (driving) "D" else "P", ex, cy + txt.textSize * 0.32f, txt)
        txt.typeface = medium; txt.textSize = r * 0.075f; txt.color = accent; txt.letterSpacing = 0.15f
        c.drawText(if (driving) com.newrex.auto.t("SÜRÜŞ") else "PARK", ex, cy - r * 0.32f, txt)
        txt.letterSpacing = 0f
        txt.typeface = regular; txt.textSize = r * 0.08f; txt.color = DIM
        c.drawText(if (rpm != null && obdLine[1].isNotBlank()) obdLine[1] else com.newrex.auto.t("Puan {0}", score), ex, cy + r * 0.38f, txt)
        if (rpm != null && obdLine[0].isNotBlank()) {
            txt.color = if (obdHot) RED else DIM
            c.drawText(obdLine[0], ex, cy + r * 0.52f, txt)
        }
        line.color = Palette.withAlpha(accent, 0x80); line.strokeWidth = 1.2f * d
        c.drawLine(ex - r * 0.62f, cy + r * 0.26f, ex, cy + r * 0.26f, line)
    }

    private fun scoreColor(v: Int) = when { v >= 85 -> 0xFF22C55E.toInt(); v >= 60 -> 0xFFF59E0B.toInt(); else -> RED }

    /**
     * Kadran çerçevesi: yay + iki uçtan ortaya doğru uzanan, sona doğru solan yatay çizgiler (köşeli görünüm).
     * [innerX]: çizgilerin bittiği x.
     */
    private fun frame(c: Canvas, cx: Float, cy: Float, r: Float, start: Float, sweep: Float, innerX: Float, accent: Int, left: Boolean) {
        val rect = RectF(cx - r, cy - r, cx + r, cy + r)
        val a0 = Math.toRadians(start.toDouble()); val a1 = Math.toRadians((start + sweep).toDouble())
        val p0x = cx + r * cos(a0).toFloat(); val p0y = cy + r * sin(a0).toFloat()
        val p1x = cx + r * cos(a1).toFloat(); val p1y = cy + r * sin(a1).toFloat()
        path.rewind()
        path.moveTo(innerX, p0y); path.lineTo(p0x, p0y)
        path.arcTo(rect, start, sweep)
        path.lineTo(innerX, p1y)
        // Zemin: çok hafif koyu dolgu
        fill.shader = LinearGradient(if (left) cx - r else cx + r, 0f, innerX, 0f, 0x660B0D14, 0x220B0D14, Shader.TileMode.CLAMP)
        val area = Path(path); area.close()
        c.drawPath(area, fill)
        fill.shader = null
        glow.maskFilter = BlurMaskFilter(6 * d, BlurMaskFilter.Blur.NORMAL)
        glow.strokeWidth = 6 * d
        glow.shader = LinearGradient(if (left) cx - r else cx + r, 0f, innerX, 0f, Palette.withAlpha(accent, 0x80), 0, Shader.TileMode.CLAMP)
        c.drawPath(path, glow)
        glow.shader = null; glow.maskFilter = null
        line.strokeWidth = 2f * d
        line.shader = LinearGradient(if (left) cx - r else cx + r, 0f, innerX, 0f, accent, Palette.withAlpha(accent, 0x10), Shader.TileMode.CLAMP)
        c.drawPath(path, line)
        line.shader = null
        // Uç noktalarda küçük parlak noktalar
        fill.color = accent
        c.drawCircle(p0x, p0y, 2.5f * d, fill); c.drawCircle(p1x, p1y, 2.5f * d, fill)
    }

    // ---- Sport görünüm: iki kadranı üstte ve altta ortadan birleştiren tek parça neon çerçeve ----
    // Ölçüler kullanıcının verdiği tasarımdan (1536x1024) alındı; X/Y ile ekrana ölçeklenir.

    /** Kadranın rengi. */
    private var SPORT = 0
    /** Sağdaki bilgi satırları ve sol alttaki menzil: (kilometre, yolculuk, menzil). */
    var info = arrayOf("", "", "")
        set(v) { if (!v.contentEquals(field)) { field = v; invalidate() } }

    private class Gauge {
        val outline = Path()
        val m = android.graphics.PathMeasure(); var len = 0f
        var vals = FloatArray(0); var dists = FloatArray(0)
        var cx = 0f; var cy = 0f
        fun dist(v: Float): Float {
            if (v <= vals[0]) return dists[0]
            for (i in 1 until vals.size) if (v <= vals[i]) {
                val f = (v - vals[i - 1]) / (vals[i] - vals[i - 1]); return dists[i - 1] + (dists[i] - dists[i - 1]) * f
            }
            return dists.last()
        }
    }
    private val gL = Gauge(); private val gR = Gauge()
    private val frame = Path()
    private var kx = 1f; private var ky = 1f; private var oy = 0f; private var sS = 1f
    private val pos = FloatArray(2); private val tan = FloatArray(2); private val nrm = FloatArray(2)

    /** Çerçevenin sağ yarısı: üst ortadan başlayıp saat yönünde alt ortaya (tasarım düzleminde). Sol yarı aynası. */
    private val RIGHT_HALF = floatArrayOf(
        770f, 309f, 910f, 309f, 920f, 304f, 930f, 293f, 940f, 281f, 950f, 268f, 960f, 261f, 1000f, 262f, 1050f, 265f,
        1100f, 270f, 1150f, 275f, 1190f, 282f, 1220f, 291f, 1250f, 304f, 1274f, 316f, 1302f, 332f, 1325f, 348f,
        1346f, 364f, 1364f, 380f, 1381f, 396f, 1395f, 412f, 1408f, 428f, 1418f, 444f, 1427f, 460f, 1432f, 476f,
        1435f, 492f, 1436f, 508f, 1435f, 524f, 1433f, 540f, 1429f, 556f, 1424f, 572f, 1417f, 588f, 1409f, 604f,
        1401f, 620f, 1391f, 636f, 1380f, 652f, 1369f, 668f, 1354f, 684f, 1340f, 697f, 1320f, 707f, 1300f, 708f,
        1160f, 708f, 990f, 708f, 980f, 707f, 970f, 702f, 950f, 686f, 930f, 671f, 920f, 667f, 910f, 666f, 770f, 666f)
    /** Kadranın çizgisi (çerçevenin parçası): alttan, 0'ın biraz ilerisinden başlayıp üst uca. Index aralığı. */
    private val SCALE_FROM = 41   // (1160,708)
    private val SCALE_TO = 6      // (960,261)
    private val MIRROR = 1540f
    /** Hız rakamlarının tasarımdaki yerleri ve değerleri. */
    private val SPEED_V = floatArrayOf(0f, 30f, 60f, 90f, 120f, 150f, 180f, 220f, 260f, 300f)
    private val SPEED_AT = floatArrayOf(258f, 665f, 207f, 612f, 172f, 551f, 166f, 483f, 214f, 420f, 268f, 365f,
        343f, 325f, 428f, 311f, 500f, 300f, 575f, 292f)

    private fun X(x: Float) = (x - 70f) * kx
    private fun Y(y: Float) = oy + (y - 250f) * ky

    /** Noktalardan yumuşak eğri: her noktadan bir sonrakinin ortasına ikinci derece eğri. */
    private fun smooth(xs: FloatArray, ys: FloatArray, out: Path, close: Boolean) {
        out.rewind()
        val n = xs.size
        out.moveTo(xs[0], ys[0])
        for (i in 1 until n - 1) out.quadTo(xs[i], ys[i], (xs[i] + xs[i + 1]) / 2f, (ys[i] + ys[i + 1]) / 2f)
        out.lineTo(xs[n - 1], ys[n - 1])
        if (close) out.close()
    }

    private fun buildSport() {
        val n = RIGHT_HALF.size / 2
        // Bütün çerçeve: sağ yarı, sonra sol yarı (ayna, ters sırada)
        val fx = ArrayList<Float>(); val fy = ArrayList<Float>()
        for (i in 0 until n) { fx += X(RIGHT_HALF[i * 2]); fy += Y(RIGHT_HALF[i * 2 + 1]) }
        for (i in n - 2 downTo 1) { fx += X(MIRROR - RIGHT_HALF[i * 2]); fy += Y(RIGHT_HALF[i * 2 + 1]) }
        smooth(fx.toFloatArray(), fy.toFloatArray(), frame, true)
        // Kadran çizgileri
        for (right in listOf(false, true)) {
            val g = if (right) gR else gL
            val xs = FloatArray(SCALE_FROM - SCALE_TO + 1); val ys = FloatArray(xs.size)
            for ((k, i) in (SCALE_FROM downTo SCALE_TO).withIndex()) {
                xs[k] = X(if (right) RIGHT_HALF[i * 2] else MIRROR - RIGHT_HALF[i * 2]); ys[k] = Y(RIGHT_HALF[i * 2 + 1])
            }
            smooth(xs, ys, g.outline, false)
            g.m.setPath(g.outline, false); g.len = g.m.length
            g.cx = X(if (right) 1250f else MIRROR - 1250f); g.cy = Y(500f)
            val ds = FloatArray(SPEED_V.size)
            for (i in SPEED_V.indices) {
                val ax = X(if (right) MIRROR - SPEED_AT[i * 2] else SPEED_AT[i * 2]); val ay = Y(SPEED_AT[i * 2 + 1])
                var best = Float.MAX_VALUE; var bd = 0f; var t = 0f
                while (t <= g.len) {
                    g.m.getPosTan(t, pos, null)
                    val dd = (pos[0] - ax) * (pos[0] - ax) + (pos[1] - ay) * (pos[1] - ay)
                    if (dd < best) { best = dd; bd = t }
                    t += 1.5f
                }
                ds[i] = bd
            }
            if (!right) { g.vals = SPEED_V; g.dists = ds }
            else { g.vals = floatArrayOf(0f, 8f); g.dists = floatArrayOf(ds[0], ds.last()) }
        }
    }

    private fun inward(g: Gauge) {
        var nx = -tan[1]; var ny = tan[0]
        if (nx * (g.cx - pos[0]) + ny * (g.cy - pos[1]) < 0) { nx = -nx; ny = -ny }
        nrm[0] = nx; nrm[1] = ny
    }

    /** Kadran çizgisinin içe doğru [off] kaydırılmış yumuşak kopyası. */
    private fun offsetPath(g: Gauge, off: Float, out: Path) {
        out.rewind()
        var t = 0f; var first = true
        while (true) {
            g.m.getPosTan(t.coerceAtMost(g.len), pos, tan); inward(g)
            val x = pos[0] + nrm[0] * off; val y = pos[1] + nrm[1] * off
            if (first) { out.moveTo(x, y); first = false } else out.lineTo(x, y)
            if (t >= g.len) break
            t += 3f
        }
    }

    private fun blend(a: Int, b: Int, f: Float) = Color.rgb(
        (Color.red(a) + (Color.red(b) - Color.red(a)) * f).toInt(),
        (Color.green(a) + (Color.green(b) - Color.green(a)) * f).toInt(),
        (Color.blue(a) + (Color.blue(b) - Color.blue(a)) * f).toInt())

    private fun drawSport(c: Canvas) {
        val w = width.toFloat(); val h = height.toFloat()
        SPORT = gaugeAccent()
        // Sağ kadran: OBD adaptörü bağlıysa motor devri (0-8), değilse sürüş puanı (0-100)
        val obd = rpm != null
        val key = (((width * 31 + height) * 31 + 7) * 31 + SPORT) * 2 + (if (obd) 1 else 0)
        if (staticBmp == null || staticKey != key) {
            staticBmp?.recycle()
            sportK(w, h).let { k -> kx = k[0]; ky = k[1]; oy = k[2] }; sS = (kx + ky) / 2f
            buildSport()
            gR.vals = floatArrayOf(0f, if (obd) 8f else 100f)
            staticBmp = android.graphics.Bitmap.createBitmap(width.coerceAtLeast(1), height.coerceAtLeast(1), android.graphics.Bitmap.Config.ARGB_8888).also { b ->
                val sc = Canvas(b)
                // Ortadaki harita kadranların içine uzanır; kenarları zemine yumuşakça kaybolur (yazılar okunur kalsın)
                val cr = centerRect(width, height)
                val fw = w * 0.08f
                fill.shader = LinearGradient(cr.left, 0f, cr.left + fw, 0f, 0xFF050507.toInt(), 0x00050507, Shader.TileMode.CLAMP)
                sc.drawRect(cr.left, cr.top, cr.left + fw, cr.bottom, fill)
                // Sağda haritanın düğmeleri durduğu için kenar çok az soldurulur (düğmeler kararmasın)
                val fr = w * 0.012f
                fill.shader = LinearGradient(cr.right, 0f, cr.right - fr, 0f, 0xFF050507.toInt(), 0x00050507, Shader.TileMode.CLAMP)
                sc.drawRect(cr.right - fr, cr.top, cr.right, cr.bottom, fill)
                fill.shader = null
                sportGlow(sc, gL); sportGlow(sc, gR)
                // Beyaz çerçeve: hafif ışıklı
                glow.maskFilter = BlurMaskFilter(4f * sS, BlurMaskFilter.Blur.NORMAL); glow.shader = null
                glow.strokeCap = Paint.Cap.ROUND; glow.strokeJoin = Paint.Join.ROUND
                glow.strokeWidth = 6f * sS; glow.color = 0x45FFFFFF
                sc.drawPath(frame, glow)
                glow.maskFilter = null
                line.strokeJoin = Paint.Join.ROUND
                line.strokeWidth = 2.2f * sS; line.color = 0xF2FFFFFF.toInt()
                sc.drawPath(frame, line)
                sportScale(sc, gL, false); sportScale(sc, gR, true)
                // Rakamların altındaki ince çizgiler
                line.strokeWidth = 2f * sS; line.color = 0xE6FFFFFF.toInt()
                sc.drawLine(X(232f), Y(520f), X(560f), Y(520f), line)
                sc.drawLine(X(980f), Y(520f), X(1308f), Y(520f), line)
            }
            staticKey = key
        }
        c.drawBitmap(staticBmp!!, 0f, 0f, null)
        needle(c, gL, gL.dist(shown.coerceIn(0f, 300f)))
        // Sağ ibre sadece devirde (OBD); puan modunda ibre yok, yoksa 100 puan "devir en sonda" gibi görünüyordu
        if (obd) needle(c, gR, gR.dist(rpmShown))

        // Yazılar iki eşit sütunda: sol blok 232-560, sağ blok 980-1308 (alttaki çizgilerin uçlarına hizalı)
        val L0 = X(232f); val L1 = X(560f); val R0 = X(980f); val R1 = X(1308f)
        val bigY = Y(500f); val unit = 20f * sS; val rowS = 22f * sS
        // Sol: hız, blokta ortalı; GPS durumu küçük olarak çizginin altında ortalı
        val lc = (L0 + L1) / 2f; val rc = (R0 + R1) / 2f
        txt.textAlign = Paint.Align.CENTER; txt.typeface = light; txt.textSize = 84f * sS; txt.color = TEXT
        c.drawText(shown.roundToInt().toString(), lc, bigY, txt)
        if (speedCaption != "km/s") {
            txt.typeface = regular; txt.textSize = rowS; txt.color = DIM
            c.drawText(speedCaption, lc, Y(556f), txt)
        }
        // Birim: örnekteki gibi sol altta, 0'ın yanında
        txt.textAlign = Paint.Align.LEFT; txt.typeface = regular; txt.textSize = unit; txt.color = DIM
        c.drawText("km/s", X(300f), Y(690f), txt)
        // Sağ: devir (OBD) ya da sürüş puanı, blokta ortalı; ne olduğu çizginin altında
        txt.textAlign = Paint.Align.CENTER; txt.typeface = light; txt.textSize = 84f * sS; txt.color = TEXT
        c.drawText(if (obd) String.format(java.util.Locale.US, "%.1f", rpmShown) else "$score", rc, bigY, txt)
        txt.typeface = regular; txt.textSize = rowS; txt.color = DIM
        c.drawText(if (obd) "x1000 " + com.newrex.auto.t("dev/dk") else com.newrex.auto.t("Sürüş puanı"), rc, Y(556f), txt)
        // OBD: kadranların altında motor bilgileri (sıcaklık rengi 110 °C üstünde kırmızı)
        if (obd) {
            txt.typeface = medium; txt.textSize = rowS; txt.textAlign = Paint.Align.CENTER
            txt.color = if (obdHot) RED else TEXT
            if (obdLine[0].isNotBlank()) c.drawText(obdLine[0], lc, Y(612f), txt)
            txt.color = SPORT
            if (obdLine[1].isNotBlank()) c.drawText(obdLine[1], rc, Y(612f), txt)
        }
        // Orta: üstte konum, altta dış sıcaklık
        txt.textAlign = Paint.Align.CENTER; txt.typeface = regular; txt.textSize = rowS; txt.color = DIM
        if (strip[2].isNotBlank()) c.drawText(strip[2], X(770f), Y(340f), txt)
        txt.typeface = medium; txt.color = TEXT
        if (strip[3].isNotBlank()) c.drawText(strip[3], X(770f), Y(702f), txt)
        // Alt sıra (aynı hizada): solda menzil ve saat, sağda vites
        val by = Y(748f)
        txt.textAlign = Paint.Align.LEFT; txt.typeface = medium; txt.textSize = 24f * sS; txt.color = TEXT
        c.drawText(info[2].ifBlank { "— km" }, L0, by, txt)
        txt.textAlign = Paint.Align.RIGHT
        c.drawText(strip[1], L1, by, txt)
        txt.textAlign = Paint.Align.LEFT; txt.typeface = regular; txt.color = DIM
        c.drawText(com.newrex.auto.t("Vites"), R0, by, txt)
        txt.textAlign = Paint.Align.RIGHT; txt.typeface = medium; txt.textSize = 30f * sS; txt.color = TEXT
        c.drawText(if (driving) "D" else "P", X(1130f), by, txt)   // sağ alttaki düğmelerle çakışmasın
    }

    /** Kadran çizgisinin içinde, içe doğru sönen kırmızı neon şerit (bir kez çizilir). */
    private fun sportGlow(c: Canvas, g: Gauge) {
        glow.strokeCap = Paint.Cap.ROUND; glow.strokeJoin = Paint.Join.ROUND; glow.shader = null
        val band = Path()
        offsetPath(g, 34f * sS, band)
        glow.maskFilter = BlurMaskFilter(28f * sS, BlurMaskFilter.Blur.NORMAL)
        glow.strokeWidth = 34f * sS; glow.color = Palette.withAlpha(SPORT, 0x26)
        c.drawPath(band, glow)
        offsetPath(g, 17f * sS, band)
        glow.maskFilter = BlurMaskFilter(10f * sS, BlurMaskFilter.Blur.NORMAL)
        glow.strokeWidth = 14f * sS; glow.color = Palette.withAlpha(SPORT, 0x80)
        c.drawPath(band, glow)
        offsetPath(g, 15f * sS, band)
        glow.maskFilter = BlurMaskFilter(1.5f * sS, BlurMaskFilter.Blur.NORMAL)
        glow.strokeWidth = 9f * sS; glow.color = Palette.withAlpha(SPORT, 0xF5)
        c.drawPath(band, glow)
        glow.maskFilter = null; glow.strokeWidth = 1.6f * sS
        glow.color = Palette.withAlpha(blend(SPORT, Color.WHITE, 0.5f), 0xC0)
        c.drawPath(band, glow)
    }

    /** Çentikler ve rakamlar (bir kez çizilir). */
    private fun sportScale(c: Canvas, g: Gauge, right: Boolean) {
        txt.typeface = regular; txt.textAlign = Paint.Align.CENTER; txt.textSize = 25f * sS; txt.color = TEXT
        if (!right) {
            var v = 0f
            while (v <= 300f) { tick(c, g, g.dist(v), SPEED_V.any { it == v }); v += 10f }
            for (i in SPEED_V.indices) c.drawText(SPEED_V[i].roundToInt().toString(), X(SPEED_AT[i * 2]), Y(SPEED_AT[i * 2 + 1]) + txt.textSize * 0.35f, txt)
        } else {
            val rpmMode = g.vals.last() == 8f
            val tr = 44f * sS
            if (rpmMode) {
                for (i in 0..16) tick(c, g, g.dist(i * 0.5f), i % 2 == 0)
                for (i in 0..8) {
                    g.m.getPosTan(g.dist(i.toFloat()), pos, tan); inward(g)
                    txt.color = if (i >= 7) 0xFFFF4D4D.toInt() else TEXT   // 7-8 bin: kırmızı bölge
                    c.drawText("$i", pos[0] + nrm[0] * tr, pos[1] + nrm[1] * tr + txt.textSize * 0.35f, txt)
                }
            } else {
                for (i in 0..20) tick(c, g, g.dist(i * 5f), i % 4 == 0)
                for (i in 0..5) {
                    g.m.getPosTan(g.dist(i * 20f), pos, tan); inward(g)
                    c.drawText("${i * 20}", pos[0] + nrm[0] * tr, pos[1] + nrm[1] * tr + txt.textSize * 0.35f, txt)
                }
            }
            txt.color = TEXT
        }
    }

    private fun tick(c: Canvas, g: Gauge, dist: Float, major: Boolean) {
        g.m.getPosTan(dist.coerceIn(0f, g.len), pos, tan); inward(g)
        val l = if (major) 13f * sS else 7f * sS
        line.strokeWidth = if (major) 2.2f * sS else 1.2f * sS
        line.color = if (major) 0xEEFFFFFF.toInt() else 0x90FFFFFF.toInt()
        c.drawLine(pos[0], pos[1], pos[0] + nrm[0] * l, pos[1] + nrm[1] * l, line)
    }

    /** İbre: çizgiden içe uzanan beyaz çizgi, ucunda kırmızı nokta, çevresinde içe yayılan ışık (her karede, ucuz). */
    private fun needle(c: Canvas, g: Gauge, dist: Float) {
        g.m.getPosTan(dist.coerceIn(0f, g.len), pos, tan); inward(g)
        val gx = pos[0] + nrm[0] * 45f * sS; val gy = pos[1] + nrm[1] * 45f * sS
        val gr = 90f * sS
        fill.shader = android.graphics.RadialGradient(gx, gy, gr,
            intArrayOf(Palette.withAlpha(SPORT, 0xA0), Palette.withAlpha(SPORT, 0x38), 0), floatArrayOf(0f, 0.55f, 1f), Shader.TileMode.CLAMP)
        c.drawCircle(gx, gy, gr, fill)
        fill.shader = null
        val a = 6f * sS; val l = 95f * sS
        glow.maskFilter = null; glow.shader = null; glow.strokeCap = Paint.Cap.ROUND
        glow.color = 0x55FFFFFF; glow.strokeWidth = 8f * sS
        c.drawLine(pos[0] + nrm[0] * a, pos[1] + nrm[1] * a, pos[0] + nrm[0] * l, pos[1] + nrm[1] * l, glow)
        line.color = Color.WHITE; line.strokeWidth = 3.4f * sS
        c.drawLine(pos[0] + nrm[0] * a, pos[1] + nrm[1] * a, pos[0] + nrm[0] * l, pos[1] + nrm[1] * l, line)
        fill.color = SPORT
        c.drawCircle(pos[0] + nrm[0] * 30f * sS, pos[1] + nrm[1] * 30f * sS, 4f * sS, fill)
    }

    /** Alt şerit: ince ayırıcı çizgi, üstünde dört bilgi. */
    private fun bottomStrip(c: Canvas, w: Float, y: Float, accent: Int) {
        txt.typeface = medium; txt.textSize = 15 * d; txt.color = TEXT; txt.letterSpacing = 0.02f
        txt.textAlign = Paint.Align.LEFT; c.drawText(strip[0], w * 0.1f, y, txt)
        txt.textAlign = Paint.Align.CENTER; c.drawText(strip[1], w * 0.3f, y, txt)
        txt.typeface = regular; c.drawText(strip[2], w * 0.5f, y, txt)
        txt.typeface = medium; txt.textAlign = Paint.Align.RIGHT; c.drawText(strip[3], w * 0.9f, y, txt)
        txt.letterSpacing = 0f
    }
}
