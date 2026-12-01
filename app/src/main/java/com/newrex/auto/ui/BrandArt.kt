// NewREX Android Auto — Copyright (C) 2026 NewREX — GPL-3.0-or-later (bkz. NOTICE.md)
package com.newrex.auto.ui

import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ColorFilter
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import android.graphics.drawable.Drawable

/**
 * TV seçim ekranındaki kısayolların kare logoları. Hepsi aynı boyutta, ortalı ve yuvarlak köşeli çizilir
 * (sitelerden gelen resimler farklı oranlarda olduğu için kutucukta kırpılıyordu). [parts] yazının parçaları
 * ve renkleri, ör. "tv" beyaz + "+" sarı.
 */
class BrandArt(
    private val top: Int,
    private val bottom: Int,
    private val parts: List<Pair<String, Int>>,
    private val density: Float,
    private val typeface: Typeface = Typeface.create("sans-serif-black", Typeface.NORMAL),
    private val textScale: Float = 0.5f,
    /** Yazı yerine çizilen simge (karenin içi; kare [RectF] olarak verilir). */
    private val icon: ((Canvas, RectF, Float) -> Unit)? = null,
    /** İndirilen gerçek logo varsa onu çizer ([BrandLogos] anahtarı). */
    private val logo: String? = null,
) : Drawable() {
    private val bmpPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    private val clip = android.graphics.Path()
    private var scaled: android.graphics.Bitmap? = null
    private var scaledKey = ""

    /** Logoyu kartın boyutuna yarıya yarıya küçültür: tek seferde büyük küçültme kenarları kare kare yapıyordu. */
    private fun fit(src: android.graphics.Bitmap, w: Int, h: Int): android.graphics.Bitmap {
        val key = "${System.identityHashCode(src)}:$w:$h"
        scaled?.takeIf { scaledKey == key }?.let { return it }
        var b = src
        while (b.width / 2 >= w * 2 && b.height / 2 >= h * 2) b = android.graphics.Bitmap.createScaledBitmap(b, b.width / 2, b.height / 2, true)
        val out = android.graphics.Bitmap.createScaledBitmap(b, w.coerceAtLeast(1), h.coerceAtLeast(1), true)
        scaled = out; scaledKey = key
        return out
    }
    private val bg = Paint(Paint.ANTI_ALIAS_FLAG)
    private val text = Paint(Paint.ANTI_ALIAS_FLAG).apply { this.typeface = this@BrandArt.typeface }
    private val rect = RectF()

    override fun draw(canvas: Canvas) {
        val b = bounds
        val side = minOf(b.width(), b.height()).toFloat()
        rect.set(b.exactCenterX() - side / 2, b.exactCenterY() - side / 2, b.exactCenterX() + side / 2, b.exactCenterY() + side / 2)
        bg.shader = LinearGradient(rect.left, rect.top, rect.right, rect.bottom, top, bottom, Shader.TileMode.CLAMP)
        canvas.drawRoundRect(rect, 12 * density, 12 * density, bg)

        logo?.let { BrandLogos.get(it) }?.let { bmp ->
            val r = 12 * density
            canvas.save()
            clip.reset(); clip.addRoundRect(rect, r, r, android.graphics.Path.Direction.CW)
            canvas.clipPath(clip)
            if (BrandLogos.transparent(logo)) {
                // Şeffaf simge (Netflix N): siyah zemin, ortada
                bg.shader = null; bg.color = 0xFF000000.toInt(); canvas.drawRect(rect, bg)
                val inset = side * 0.16f
                val dst = RectF(rect.left + inset, rect.top + inset, rect.right - inset, rect.bottom - inset)
                canvas.drawBitmap(fit(bmp, dst.width().toInt(), dst.height().toInt()), null, dst, bmpPaint)
            } else canvas.drawBitmap(fit(bmp, rect.width().toInt(), rect.height().toInt()), null, rect, bmpPaint)
            canvas.restore()
            return
        }
        icon?.let { it(canvas, rect, density); return }
        // Yazı karenin içine sığacak boyutta, tam ortada
        text.textSize = side * textScale
        var width = parts.sumOf { text.measureText(it.first).toDouble() }.toFloat()
        val max = side * 0.82f
        if (width > max) { text.textSize *= max / width; width = max }
        var x = rect.centerX() - width / 2
        val y = rect.centerY() - (text.descent() + text.ascent()) / 2
        for ((s, c) in parts) {
            text.color = c
            canvas.drawText(s, x, y, text)
            x += text.measureText(s)
        }
    }

    override fun setAlpha(alpha: Int) { bg.alpha = alpha; text.alpha = alpha }
    override fun setColorFilter(colorFilter: ColorFilter?) { bg.colorFilter = colorFilter }
    @Deprecated("Deprecated in Java")
    override fun getOpacity() = PixelFormat.TRANSLUCENT

    companion object {
        private val condensed = Typeface.create("sans-serif-condensed", Typeface.BOLD)

        private val stroke = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE; strokeCap = Paint.Cap.ROUND; strokeJoin = Paint.Join.ROUND
        }
        private val fill = Paint(Paint.ANTI_ALIAS_FLAG)

        /** Antenli televizyon: ekran, iki anten ve ayak. */
        private fun drawTv(c: Canvas, r: RectF, s: Float, color: Int, screenTop: Float = 0.36f, screenBottom: Float = 0.74f) {
            stroke.color = color; stroke.strokeWidth = s * 0.055f
            val l = r.left + s * 0.20f; val rr = r.right - s * 0.20f
            val t = r.top + s * screenTop; val b = r.top + s * screenBottom
            c.drawRoundRect(l, t, rr, b, s * 0.07f, s * 0.07f, stroke)
            val cx = r.centerX()
            c.drawLine(cx, t - s * 0.02f, cx - s * 0.12f, t - s * 0.16f, stroke)
            c.drawLine(cx, t - s * 0.02f, cx + s * 0.12f, t - s * 0.16f, stroke)
            c.drawLine(cx - s * 0.12f, b + s * 0.07f, cx + s * 0.12f, b + s * 0.07f, stroke)
        }

        fun tvChannels(d: Float) = BrandArt(0xFF0891B2.toInt(), 0xFF0E4F63.toInt(), emptyList(), d, icon = { c, r, _ ->
            val s = r.width()
            drawTv(c, r, s, Color.WHITE, 0.32f, 0.72f)
            // Ekranda oynat işareti
            fill.color = Color.WHITE
            val cx = r.centerX(); val cy = r.top + s * 0.52f; val k = s * 0.09f
            c.drawPath(android.graphics.Path().apply { moveTo(cx - k * 0.7f, cy - k); lineTo(cx + k, cy); lineTo(cx - k * 0.7f, cy + k); close() }, fill)
        })

        fun iptv(d: Float) = BrandArt(0xFF7C5CFF.toInt(), 0xFF3B2A86.toInt(), emptyList(), d, icon = { c, r, _ ->
            val s = r.width()
            drawTv(c, r, s, Color.WHITE, 0.24f, 0.58f)
            // Ekranda yayın dalgaları
            val cx = r.centerX(); val cy = r.top + s * 0.47f
            fill.color = Color.WHITE
            c.drawCircle(cx, cy, s * 0.03f, fill)
            stroke.strokeWidth = s * 0.035f
            for (k in 1..2) {
                val rad = s * 0.07f * k
                c.drawArc(cx - rad, cy - rad, cx + rad, cy + rad, 215f, 110f, false, stroke)
            }
            // Altında "IPTV"
            val tp = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                typeface = Typeface.create("sans-serif-black", Typeface.NORMAL); color = Color.WHITE
                textSize = s * 0.19f; textAlign = Paint.Align.CENTER; letterSpacing = 0.06f
            }
            c.drawText("IPTV", cx, r.top + s * 0.86f, tp)
        })
        fun tvPlus(d: Float) = BrandArt(0xFF1A1A1A.toInt(), 0xFF000000.toInt(),
            listOf("tv" to Color.WHITE, "+" to 0xFFFFD60A.toInt()), d, logo = "tvplus")
        fun netflix(d: Float) = BrandArt(0xFF1A1A1A.toInt(), 0xFF000000.toInt(),
            listOf("N" to 0xFFE50914.toInt()), d, typeface = condensed, textScale = 0.72f, logo = "netflix")
        fun disney(d: Float) = BrandArt(0xFF0C1A5E.toInt(), 0xFF030B2E.toInt(), emptyList(), d, logo = "disney", icon = { c, r, _ ->
            val s = r.width(); val cx = r.centerX()
            // Üstte ince yay (gökkuşağı ışığı)
            stroke.shader = LinearGradient(r.left, 0f, r.right, 0f, 0x001CA0D6, 0xFFB8E6FF.toInt(), Shader.TileMode.CLAMP)
            stroke.strokeWidth = s * 0.025f
            c.drawArc(r.left + s * 0.12f, r.top + s * 0.20f, r.right - s * 0.12f, r.top + s * 0.86f, 200f, 150f, false, stroke)
            stroke.shader = null
            // El yazısı "Disney" ve "+"
            val tp = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                typeface = Typeface.create("cursive", Typeface.BOLD); color = Color.WHITE
                textSize = s * 0.27f; textAlign = Paint.Align.CENTER
            }
            val w = tp.measureText("Disney")
            if (w > s * 0.62f) tp.textSize *= s * 0.62f / w
            c.drawText("Disney", cx - s * 0.08f, r.top + s * 0.60f, tp)
            val plus = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                typeface = Typeface.create("sans-serif-light", Typeface.NORMAL); color = 0xFF1CA0D6.toInt()
                textSize = s * 0.30f; textAlign = Paint.Align.CENTER
            }
            c.drawText("+", cx + s * 0.34f, r.top + s * 0.55f, plus)
        })

        fun prime(d: Float) = BrandArt(0xFF1A242F.toInt(), 0xFF0D1317.toInt(), emptyList(), d, logo = "prime", icon = { c, r, _ ->
            val s = r.width(); val cx = r.centerX()
            val tp = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                typeface = Typeface.create("sans-serif-medium", Typeface.BOLD); color = Color.WHITE
                textSize = s * 0.24f; textAlign = Paint.Align.CENTER
            }
            c.drawText("prime", cx, r.top + s * 0.50f, tp)
            // Altında gülümseyen ok
            val blue = 0xFF00A8E1.toInt()
            stroke.color = blue; stroke.strokeWidth = s * 0.04f
            val l = cx - s * 0.24f; val rr = cx + s * 0.20f; val y = r.top + s * 0.58f
            c.drawArc(l, y - s * 0.14f, rr, y + s * 0.10f, 25f, 130f, false, stroke)
            fill.color = blue
            val ax = rr - s * 0.015f; val ay = y + s * 0.03f
            c.drawPath(android.graphics.Path().apply {
                moveTo(ax + s * 0.06f, ay - s * 0.05f); lineTo(ax - s * 0.045f, ay - s * 0.01f); lineTo(ax + s * 0.035f, ay + s * 0.05f); close()
            }, fill)
            val vp = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                typeface = Typeface.create("sans-serif", Typeface.NORMAL); color = 0xFFB0BEC5.toInt()
                textSize = s * 0.11f; textAlign = Paint.Align.CENTER; letterSpacing = 0.15f
            }
            c.drawText("video", cx, r.top + s * 0.82f, vp)
        })
    }
}
