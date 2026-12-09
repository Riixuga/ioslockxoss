package com.miko.ioslock

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.RadialGradient
import android.graphics.RectF
import android.graphics.Shader
import android.view.View
import kotlin.math.max
import kotlin.math.min

class AlbumWallpaperBgView(context: Context) : View(context) {

    private var bitmap: Bitmap? = null
    private var colors: List<Int> = emptyList()
    private var blurred: Bitmap? = null

    init {
        setLayerType(LAYER_TYPE_SOFTWARE, null)
    }

    fun setBitmap(bmp: Bitmap?) {
        bitmap = bmp
        rebuildBlur()
        invalidate()
    }

    fun setColors(cs: List<Int>) {
        colors = if (cs.isNotEmpty()) cs else emptyList()
        invalidate()
    }

    private fun rebuildBlur() {
        blurred?.recycle()
        blurred = null
        val bmp = bitmap ?: return
        if (bmp.isRecycled) return
        try {
            val targetW = max(bmp.width, 1080)
            val scale = targetW.toFloat() / bmp.width.coerceAtLeast(1).toFloat()
            val w = (bmp.width * scale).toInt().coerceAtLeast(1)
            val h = (bmp.height * scale).toInt().coerceAtLeast(1)
            val scaled = Bitmap.createScaledBitmap(bmp, w, h, true)
            val out = boxBlur(scaled, 240)
            blurred = out
            if (scaled !== bmp && scaled !== out) scaled.recycle()
        } catch (_: Throwable) {
            try {
                val targetW = max(bmp.width, 1080)
                val scale = targetW.toFloat() / bmp.width.coerceAtLeast(1).toFloat()
                blurred = Bitmap.createScaledBitmap(bmp, (bmp.width * scale).toInt().coerceAtLeast(1),
                    (bmp.height * scale).toInt().coerceAtLeast(1), true)
            } catch (_: Throwable) { }
        }
    }

    private fun boxBlur(src: Bitmap, radius: Int): Bitmap {
        val w = src.width
        val h = src.height
        if (w <= 0 || h <= 0) return src
        val r = radius.coerceIn(1, 254)
        val pixels = IntArray(w * h)
        src.getPixels(pixels, 0, w, 0, 0, w, h)
        val tmp = IntArray(w * h)
        // horizontal pass
        for (y in 0 until h) {
            var asum = 0; var rsum = 0; var gsum = 0; var bsum = 0
            for (i in -r..r) {
                val x = i.coerceIn(0, w - 1)
                val p = pixels[y * w + x]
                asum += (p ushr 24) and 0xff
                rsum += (p ushr 16) and 0xff
                gsum += (p ushr 8) and 0xff
                bsum += p and 0xff
            }
            val div = 2 * r + 1
            for (x in 0 until w) {
                tmp[y * w + x] = ((asum / div) shl 24) or ((rsum / div) shl 16) or ((gsum / div) shl 8) or (bsum / div)
                val leftX = (x - r).coerceIn(0, w - 1)
                val rightX = (x + r + 1).coerceIn(0, w - 1)
                val lp = pixels[y * w + leftX]
                val rp = pixels[y * w + rightX]
                asum += ((rp ushr 24) and 0xff) - ((lp ushr 24) and 0xff)
                rsum += ((rp ushr 16) and 0xff) - ((lp ushr 16) and 0xff)
                gsum += ((rp ushr 8) and 0xff) - ((lp ushr 8) and 0xff)
                bsum += (rp and 0xff) - (lp and 0xff)
            }
        }
        // vertical pass
        val out = IntArray(w * h)
        for (x in 0 until w) {
            var asum = 0; var rsum = 0; var gsum = 0; var bsum = 0
            for (i in -r..r) {
                val y = i.coerceIn(0, h - 1)
                val p = tmp[y * w + x]
                asum += (p ushr 24) and 0xff
                rsum += (p ushr 16) and 0xff
                gsum += (p ushr 8) and 0xff
                bsum += p and 0xff
            }
            val div = 2 * r + 1
            for (y in 0 until h) {
                out[y * w + x] = ((asum / div) shl 24) or ((rsum / div) shl 16) or ((gsum / div) shl 8) or (bsum / div)
                val topY = (y - r).coerceIn(0, h - 1)
                val botY = (y + r + 1).coerceIn(0, h - 1)
                val tp = tmp[topY * w + x]
                val bp = tmp[botY * w + x]
                asum += ((bp ushr 24) and 0xff) - ((tp ushr 24) and 0xff)
                rsum += ((bp ushr 16) and 0xff) - ((tp ushr 16) and 0xff)
                gsum += ((bp ushr 8) and 0xff) - ((tp ushr 8) and 0xff)
                bsum += (bp and 0xff) - (tp and 0xff)
            }
        }
        val result = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        result.setPixels(out, 0, w, 0, 0, w, h)
        return result
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 0f || h <= 0f) return
        val cs = if (colors.size >= 3) colors else listOf(Color.DKGRAY, Color.GRAY, Color.DKGRAY)
        // base color from dominant color
        canvas.drawColor(cs[0])
        // blurred copy of artwork
        val b = blurred
        if (b != null && !b.isRecycled) {
            val paint = Paint(Paint.FILTER_BITMAP_FLAG)
            paint.alpha = 180
            canvas.drawBitmap(b, null, RectF(0f, 0f, w, h), paint)
        }
        // two soft radial glows from other dominant colors
        val glow = Paint(Paint.ANTI_ALIAS_FLAG)
        val r1 = min(w, h) * 0.55f
        glow.shader = RadialGradient(w * 0.25f, h * 0.3f, r1,
            intArrayOf(cs.getOrElse(1) { cs[0] }, Color.TRANSPARENT), floatArrayOf(0f, 1f), Shader.TileMode.CLAMP)
        glow.alpha = 120
        canvas.drawCircle(w * 0.25f, h * 0.3f, r1, glow)
        val r2 = min(w, h) * 0.5f
        glow.shader = RadialGradient(w * 0.75f, h * 0.7f, r2,
            intArrayOf(cs.getOrElse(2) { cs[0] }, Color.TRANSPARENT), floatArrayOf(0f, 1f), Shader.TileMode.CLAMP)
        glow.alpha = 100
        canvas.drawCircle(w * 0.75f, h * 0.7f, r2, glow)
        // top scrim
        val topScrim = Paint()
        topScrim.shader = LinearGradient(0f, 0f, 0f, h * 0.3f,
            Color.argb(160, 0, 0, 0), Color.TRANSPARENT, Shader.TileMode.CLAMP)
        canvas.drawRect(0f, 0f, w, h * 0.3f, topScrim)
        // bottom scrim
        val botScrim = Paint()
        botScrim.shader = LinearGradient(0f, h * 0.7f, 0f, h,
            Color.TRANSPARENT, Color.argb(180, 0, 0, 0), Shader.TileMode.CLAMP)
        canvas.drawRect(0f, h * 0.7f, w, h, botScrim)
    }

    override fun onDetachedFromWindow() {
        super.onDetachedFromWindow()
        blurred?.recycle()
        blurred = null
    }
}