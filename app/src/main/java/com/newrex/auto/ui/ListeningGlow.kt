// NewREX Android Auto — Copyright (C) 2026 NewREX — GPL-3.0-or-later (bkz. NOTICE.md)
package com.newrex.auto.ui

import android.content.Context
import android.graphics.Canvas
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.SweepGradient
import android.view.View

/**
 * Mikrofon dinlerken ekran kenarı: tema renginde nefes alan yumuşak bir parıltı ve üstünde kenar boyunca dolaşan
 * parlak bir "kuyruklu yıldız" (tema rengi → eşlik rengi → beyaz uç). Tema rengi değişince o da değişir.
 * Sadece dinlerken çizilir; dokunuşları engellemez, bulanıklaştırma kullanmaz (telefonu yormaz).
 */
class ListeningGlow(context: Context) : View(context) {
    private val d = context.resources.displayMetrics.density
    private val base = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private val comet = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeCap = Paint.Cap.ROUND }
    private val rect = RectF()
    private val rot = Matrix()
    private var cometShader: SweepGradient? = null
    private var shaderAccent = 0
    private var start = 0L

    var active = false
        set(v) {
            if (field == v) return
            field = v
            visibility = if (v) VISIBLE else GONE
            if (v) { start = System.nanoTime(); postInvalidateOnAnimation() }
        }

    init {
        visibility = GONE
        isClickable = false
        isFocusable = false
    }

    private fun shader(accent: Int): SweepGradient {
        cometShader?.takeIf { shaderAccent == accent }?.let { return it }
        val a2 = Palette.companion(accent)
        // Çoğu şeffaf; bir bölümde tema rengi → eşlik rengi → beyaz uç (kuyruklu yıldız)
        val s = SweepGradient(width / 2f, height / 2f,
            intArrayOf(0, 0, Palette.withAlpha(accent, 0x55), Palette.withAlpha(a2, 0xCC), 0xFFFFFFFF.toInt(), 0, 0),
            floatArrayOf(0f, 0.62f, 0.78f, 0.9f, 0.965f, 0.975f, 1f))
        cometShader = s; shaderAccent = accent
        return s
    }

    override fun onSizeChanged(w: Int, h: Int, ow: Int, oh: Int) { cometShader = null }

    override fun onDraw(c: Canvas) {
        if (!active || width == 0) return
        val accent = Palette.accent
        val t = (System.nanoTime() - start) / 1e9f
        val r = 20 * d

        // 1) Tema renginde, içe doğru sönen ve yavaşça nefes alan kenar parıltısı
        val breath = 0.6f + 0.4f * ((kotlin.math.sin(t * 2.6f) + 1f) / 2f)
        base.color = accent
        for (i in 0 until 5) {
            val w = (2.5f + i * 3.5f) * d
            base.strokeWidth = w
            base.alpha = ((150 - i * 28) * breath).toInt().coerceIn(0, 255)
            val inset = w / 2f
            rect.set(inset, inset, width - inset, height - inset)
            c.drawRoundRect(rect, r, r, base)
        }

        // 2) Kenar boyunca dolaşan parlak kuyruklu yıldız (bir tur ~2,4 sn)
        val s = shader(accent)
        rot.setRotate((t * 150f) % 360f, width / 2f, height / 2f)
        s.setLocalMatrix(rot)
        comet.shader = s
        for ((w, a) in listOf(9f to 90, 4.5f to 200, 2f to 255)) {
            comet.strokeWidth = w * d
            comet.alpha = a
            val inset = comet.strokeWidth / 2f
            rect.set(inset, inset, width - inset, height - inset)
            c.drawRoundRect(rect, r, r, comet)
        }
        postInvalidateOnAnimation()
    }
}
