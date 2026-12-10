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
import android.os.SystemClock
import android.view.View
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin

class AlbumWallpaperBgView(context: Context) : View(context) {

    private var bitmap: Bitmap? = null
    private var colors: List<Int> = emptyList()
    private var accents: List<Int> = emptyList()
    private var blurred: Bitmap? = null

    fun setBitmap(bmp: Bitmap?) {
        bitmap = bmp
        rebuildBlur()
        invalidate()
    }

    // colors = warna dominan, accents = warna highlight yang menonjol
    fun setColors(cs: List<Int>, hl: List<Int> = emptyList()) {
        colors = if (cs.isNotEmpty()) cs else emptyList()
        accents = if (hl.isNotEmpty()) hl else emptyList()
        invalidate()
    }

    private fun rebuildBlur() {
        blurred?.recycle()
        blurred = null
        val bmp = bitmap ?: return
        if (bmp.isRecycled) return
        try {
            // kecilkan dulu supaya blur murah dan hemat memori
            val targetW = min(bmp.width, 540).coerceAtLeast(1)
            val scale = targetW.toFloat() / bmp.width.coerceAtLeast(1).toFloat()
            val w = (bmp.width * scale).toInt().coerceAtLeast(1)
            val h = (bmp.height * scale).toInt().coerceAtLeast(1)
            val scaled = Bitmap.createScaledBitmap(bmp, w, h, true)
            val out = boxBlur(scaled, 96)
            blurred = out
            if (scaled !== out && scaled !== bmp) scaled.recycle()
        } catch (_: Throwable) {
            blurred = null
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
        try {
            drawScene(canvas)
        } catch (_: Throwable) { }
        // latar bergerak pelan: gambar ulang beberapa kali per detik
        if (isAttachedToWindow) postInvalidateDelayed(40L)
    }

    private fun drawScene(canvas: Canvas) {
        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 0f || h <= 0f) return
        val t = SystemClock.uptimeMillis() / 1000f
        val base = colors.firstOrNull() ?: Color.DKGRAY
        // base color from dominant color
        canvas.drawColor(base)
        // blurred copy of artwork, bergerak pelan (pan + napas)
        val b = blurred
        if (b != null && !b.isRecycled) {
            val scale = 1.24f + 0.06f * sin(t * 0.10f)
            val bw = w * scale
            val bh = h * scale
            val cx = w * 0.5f + sin(t * 0.06f) * w * 0.09f
            val cy = h * 0.5f + sin(t * 0.045f + 1.1f) * h * 0.07f
            val paint = Paint(Paint.FILTER_BITMAP_FLAG)
            paint.alpha = 168
            canvas.drawBitmap(b, null, RectF(cx - bw / 2f, cy - bh / 2f, cx + bw / 2f, cy + bh / 2f), paint)
        }
        // highlight dulu supaya warna yang menonjol terlihat
        val glow = Paint(Paint.ANTI_ALIAS_FLAG)
        for ((i, c) in accents.take(2).withIndex()) {
            val r = min(w, h) * (0.62f - 0.08f * i)
            val gx = w * (0.22f + 0.56f * i) + sin(t * 0.05f + i) * w * 0.06f
            val gy = h * (0.30f + 0.40f * i) + sin(t * 0.04f + 2f * i) * h * 0.05f
            glow.shader = RadialGradient(gx, gy, r,
                intArrayOf(c, Color.TRANSPARENT), floatArrayOf(0f, 1f), Shader.TileMode.CLAMP)
            glow.alpha = 170
            canvas.drawCircle(gx, gy, r, glow)
        }
        // glow dari warna dominan lain
        val doms = colors.drop(1).take(3)
        for ((i, c) in doms.withIndex()) {
            val r = min(w, h) * 0.55f
            val gx = w * (0.75f - 0.28f * i) + sin(t * 0.04f + i * 1.7f) * w * 0.05f
            val gy = h * (0.70f - 0.25f * i) + sin(t * 0.05f + i) * h * 0.04f
            glow.shader = RadialGradient(gx, gy, r,
                intArrayOf(c, Color.TRANSPARENT), floatArrayOf(0f, 1f), Shader.TileMode.CLAMP)
            glow.alpha = 130
            canvas.drawCircle(gx, gy, r, glow)
        }
        // top scrim
        val topScrim = Paint()
        topScrim.shader = LinearGradient(0f, 0f, 0f, h * 0.3f,
            Color.argb(150, 0, 0, 0), Color.TRANSPARENT, Shader.TileMode.CLAMP)
        canvas.drawRect(0f, 0f, w, h * 0.3f, topScrim)
        // bottom scrim
        val botScrim = Paint()
        botScrim.shader = LinearGradient(0f, h * 0.7f, 0f, h,
            Color.TRANSPARENT, Color.argb(175, 0, 0, 0), Shader.TileMode.CLAMP)
        canvas.drawRect(0f, h * 0.7f, w, h, botScrim)
    }

    override fun onDetachedFromWindow() {
        super.onDetachedFromWindow()
        blurred?.recycle()
        blurred = null
    }
}
