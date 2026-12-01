// NewREX Android Auto — Copyright (C) 2026 NewREX — GPL-3.0-or-later (bkz. NOTICE.md)
package com.newrex.auto.ui

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.SweepGradient
import android.graphics.Typeface
import android.view.View
import kotlin.math.cos
import kotlin.math.sin

/**
 * Neon yay gösterge (devir, hız, sıcaklık). Değer yumuşak geçişle ilerler; sadece değer değişince çizilir.
 * Parlama bulanık gölge yerine kalın yarı saydam yayla yapılır (araç ekranında ucuz).
 */
class ObdGauge(context: Context, private val title: String, private val unit: String,
               private val min: Float, private val max: Float, private val warn: Float? = null,
               private val decimals: Int = 0,
               /** Ölçek rakamları ve ortadaki değer bu sayıya bölünür (devir: 1000 → "3.2"). */
               private val div: Float = 1f,
               /** Kaç ana çentik (rakamlı). */
               private val majors: Int = 7) : View(context) {
    private var target = Float.NaN
    private var shown = Float.NaN
    private val sweep = 250f
    private val start = 145f
    private val box = RectF()
    private val track = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeCap = Paint.Cap.ROUND; color = 0x1FFFFFFF }
    private val arc = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeCap = Paint.Cap.ROUND }
    private val glow = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeCap = Paint.Cap.ROUND }
    private val tick = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0x40FFFFFF; strokeCap = Paint.Cap.ROUND }
    // İnce, eşit genişlikli rakamlar (değer değişince yazı zıplamaz)
    private val big = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE; textAlign = Paint.Align.CENTER; typeface = Typeface.create("sans-serif-thin", Typeface.NORMAL)
        fontFeatureSettings = "tnum"; letterSpacing = -0.02f
    }
    private val scaleTxt = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textAlign = Paint.Align.CENTER; typeface = Typeface.create("sans-serif-condensed", Typeface.NORMAL); fontFeatureSettings = "tnum"
    }
    private val unitP = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textAlign = Paint.Align.CENTER; typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL); letterSpacing = 0.18f
    }
    private val ring = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; color = 0x14FFFFFF }
    private val small = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Palette.TEXT_DIM; textAlign = Paint.Align.CENTER }
    private var shaderKey = 0

    fun set(v: Float?) {
        val n = v ?: Float.NaN
        if (n == target || (n.isNaN() && target.isNaN())) return
        target = n
        if (shown.isNaN()) shown = n
        postInvalidateOnAnimation()
    }

    override fun onMeasure(w: Int, h: Int) {
        val ws = MeasureSpec.getSize(w); val hs = MeasureSpec.getSize(h)
        val s = minOf(ws, if (hs == 0) ws else hs)
        setMeasuredDimension(s, s)
    }

    private fun color(): Int = if (warn != null && !target.isNaN() && target >= warn) Palette.RED else Palette.accent

    override fun onDraw(c: Canvas) {
        val s = width.toFloat()
        val stroke = s * 0.075f
        val pad = stroke * 1.6f
        box.set(pad, pad, s - pad, s - pad)
        track.strokeWidth = stroke
        arc.strokeWidth = stroke
        glow.strokeWidth = stroke * 2.4f
        val a = color()
        val key = width * 31 + a
        if (shaderKey != key) {
            val g = SweepGradient(s / 2, s / 2, intArrayOf(Palette.withAlpha(a, 0x66), a, Color.WHITE), floatArrayOf(0f, 0.55f, 0.7f))
            val m = android.graphics.Matrix(); m.setRotate(start - 5, s / 2, s / 2); g.setLocalMatrix(m)
            arc.shader = g
            glow.color = Palette.withAlpha(a, 0x2A)
            shaderKey = key
        }
        c.drawArc(box, start, sweep, false, track)
        // Çentikler: rakamlı ana çentikler ve aralarında küçükler; geçilen kısım renkli
        val r1 = s / 2 - pad - stroke * 1.2f
        val cur = if (shown.isNaN()) -1f else (shown - min) / (max - min)
        val n = majors * 2
        for (k in 0..n) {
            val f = k.toFloat() / n
            val major = k % 2 == 0
            val ang = Math.toRadians((start + sweep * f).toDouble())
            val r2 = r1 - stroke * (if (major) 0.7f else 0.35f)
            tick.strokeWidth = s * (if (major) 0.011f else 0.006f)
            tick.color = if (f <= cur) Palette.withAlpha(a, 0xE0) else if (major) 0x66FFFFFF else 0x33FFFFFF
            val cs = cos(ang).toFloat(); val sn = sin(ang).toFloat()
            c.drawLine(s / 2 + r1 * cs, s / 2 + r1 * sn, s / 2 + r2 * cs, s / 2 + r2 * sn, tick)
            if (major) {
                val v = (min + (max - min) * f) / div
                scaleTxt.textSize = s * 0.062f
                scaleTxt.color = if (f <= cur) Color.WHITE else 0x80FFFFFF.toInt()
                val rt = r2 - s * 0.06f
                c.drawText(Math.round(v).toString(), s / 2 + rt * cs, s / 2 + rt * sn + scaleTxt.textSize * 0.36f, scaleTxt)
            }
        }
        // İç ince halka
        ring.strokeWidth = s * 0.004f
        c.drawCircle(s / 2, s / 2, s * 0.25f, ring)
        warn?.let { w ->
            val f = ((w - min) / (max - min)).coerceIn(0f, 1f)
            track.color = Palette.withAlpha(Palette.RED, 0x55)
            c.drawArc(box, start + sweep * f, sweep * (1 - f), false, track)
            track.color = 0x1FFFFFFF
        }
        if (!shown.isNaN()) {
            // Yumuşak ilerleme
            shown += (target - shown) * 0.25f
            if (kotlin.math.abs(target - shown) > (max - min) / 500f) postInvalidateOnAnimation() else shown = target
            val f = ((shown - min) / (max - min)).coerceIn(0f, 1f)
            if (f > 0.002f) {
                c.drawArc(box, start, sweep * f, false, glow)
                c.drawArc(box, start, sweep * f, false, arc)
            }
        }
        // Ortada büyük ince rakam, altında renkli birim, en altta başlık
        big.textSize = s * 0.22f
        val vv = if (target.isNaN()) Float.NaN else target / div
        val dec = if (div > 1f) 1 else decimals
        val txt = if (vv.isNaN()) "—" else if (dec == 0) Math.round(vv).toString() else "%.${dec}f".format(java.util.Locale.US, vv)
        val cy = s / 2 + big.textSize * 0.30f
        c.drawText(txt, s / 2, cy, big)
        unitP.textSize = s * 0.05f; unitP.color = a
        c.drawText((if (div > 1f) "×${Math.round(div)} " else "") + unit.uppercase(), s / 2, cy + unitP.textSize * 2.0f, unitP)
        unitP.textSize = s * 0.055f; unitP.color = Palette.TEXT_DIM
        c.drawText(title.uppercase(), s / 2, s - pad * 0.7f, unitP)
    }
}

/** İnce yatay çubuk (pedal, gaz kelebeği, yük): değer ve doluluk. */
class ObdBar(context: Context) : View(context) {
    private var f = 0f
    private var on = false
    private val bg = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0x1AFFFFFF }
    private val fg = Paint(Paint.ANTI_ALIAS_FLAG)
    private val r = RectF()
    fun set(frac: Float?) {
        val n = frac?.coerceIn(0f, 1f)
        if ((n == null && !on) || (n != null && on && kotlin.math.abs(n - f) < 0.005f)) return
        on = n != null; f = n ?: 0f
        invalidate()
    }
    override fun onDraw(c: Canvas) {
        val h = height.toFloat()
        r.set(0f, 0f, width.toFloat(), h)
        c.drawRoundRect(r, h / 2, h / 2, bg)
        if (!on) return
        fg.color = Palette.accent
        r.set(0f, 0f, maxOf(h, width * f), h)
        c.drawRoundRect(r, h / 2, h / 2, fg)
    }
}
