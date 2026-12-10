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
import kotlin.math.min
import kotlin.math.sin

class AlbumWallpaperBgView(context: Context) : View(context) {

    private var bitmap: Bitmap? = null
    private var blurSource: Bitmap? = null
    private var colors: List<Int> = emptyList()
    private var accents: List<Int> = emptyList()
    private var blurred: Bitmap? = null

    // objek gambar dipakai ulang, supaya tidak membuat sampah tiap frame
    private val bmpPaint = Paint(Paint.FILTER_BITMAP_FLAG)
    private val glowPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val scrimPaint = Paint()
    private val dst = RectF()
    private var scrimHeight = -1
    private var lastDrawAt = 0L

    init {
        isClickable = false
        isFocusable = false
    }

    fun setBitmap(bmp: Bitmap?) {
        val src = if (bmp != null && !bmp.isRecycled) bmp else null
        if (src === blurSource) {
            bitmap = src
            return
        }
        bitmap = src
        blurSource = src
        rebuildBlur()
        invalidate()
    }

    // colors = warna dominan, accents = warna highlight yang menonjol
    fun setColors(cs: List<Int>, hl: List<Int> = emptyList()) {
        colors = cs
        accents = hl
        invalidate()
    }

    private fun rebuildBlur() {
        blurred?.recycle()
        blurred = null
        val bmp = bitmap ?: return
        if (bmp.isRecycled) return
        try {
            // kecilkan dulu supaya blur murah dan hemat memori
            val targetW = min(bmp.width, 480).coerceAtLeast(1)
            val scale = targetW.toFloat() / bmp.width.coerceAtLeast(1).toFloat()
            val w = (bmp.width * scale).toInt().coerceAtLeast(1)
            val h = (bmp.height * scale).toInt().coerceAtLeast(1)
            val scaled = Bitmap.createScaledBitmap(bmp, w, h, true)
            val out = boxBlur(scaled, 64)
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
        } catch (_: Throwable) {
            // satu frame gagal tidak boleh membuat SystemUI berhenti
        }
        // gambar ulang pelan (~16 frame/detik), dan hanya kalau benar-benar terlihat
        val visible = isShown && windowVisibility == VISIBLE && alpha > 0.01f
        if (visible) {
            val now = SystemClock.uptimeMillis()
            if (now - lastDrawAt > 5000L) lastDrawAt = now
            postInvalidateDelayed(62L)
        }
    }

    private fun drawScene(canvas: Canvas) {
        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 0f || h <= 0f) return
        lastDrawAt = SystemClock.uptimeMillis()
        val t = lastDrawAt / 1000f
        val base = colors.firstOrNull() ?: Color.DKGRAY
        canvas.drawColor(base)

        // salinan blur dari cover, bergerak pelan (geser + napas)
        val b = blurred
        if (b != null && !b.isRecycled) {
            val scale = 1.24f + 0.06f * sin(t * 0.10f)
            val bw = w * scale
            val bh = h * scale
            val cx = w * 0.5f + sin(t * 0.06f) * w * 0.09f
            val cy = h * 0.5f + sin(t * 0.045f + 1.1f) * h * 0.07f
            bmpPaint.alpha = 168
            dst.set(cx - bw / 2f, cy - bh / 2f, cx + bw / 2f, cy + bh / 2f)
            canvas.drawBitmap(b, null, dst, bmpPaint)
        }

        // warna highlight (mis. 20% ungu) tetap muncul sebagai cahaya
        for ((i, c) in accents.take(2).withIndex()) {
            val r = min(w, h) * (0.62f - 0.08f * i)
            val gx = w * (0.22f + 0.56f * i) + sin(t * 0.05f + i) * w * 0.06f
            val gy = h * (0.30f + 0.40f * i) + sin(t * 0.04f + 2f * i) * h * 0.05f
            glowPaint.shader = RadialGradient(gx, gy, r,
                intArrayOf(c, Color.TRANSPARENT), floatArrayOf(0f, 1f), Shader.TileMode.CLAMP)
            glowPaint.alpha = 170
            canvas.drawCircle(gx, gy, r, glowPaint)
        }
        // satu cahaya dari warna dominan lain supaya latar tidak rata
        colors.drop(1).firstOrNull()?.let { c ->
            val r = min(w, h) * 0.55f
            val gx = w * 0.75f + sin(t * 0.04f) * w * 0.05f
            val gy = h * 0.70f + sin(t * 0.05f) * h * 0.04f
            glowPaint.shader = RadialGradient(gx, gy, r,
                intArrayOf(c, Color.TRANSPARENT), floatArrayOf(0f, 1f), Shader.TileMode.CLAMP)
            glowPaint.alpha = 130
            canvas.drawCircle(gx, gy, r, glowPaint)
        }

        // scrim atas dan bawah, shader dibuat ulang hanya kalau tinggi berubah
        if (scrimHeight != height) {
            scrimHeight = height
            scrimPaint.shader = null
        }
        scrimPaint.shader = LinearGradient(0f, 0f, 0f, h * 0.3f,
            Color.argb(150, 0, 0, 0), Color.TRANSPARENT, Shader.TileMode.CLAMP)
        canvas.drawRect(0f, 0f, w, h * 0.3f, scrimPaint)
        scrimPaint.shader = LinearGradient(0f, h * 0.7f, 0f, h,
            Color.TRANSPARENT, Color.argb(175, 0, 0, 0), Shader.TileMode.CLAMP)
        canvas.drawRect(0f, h * 0.7f, w, h, scrimPaint)
    }

    override fun onDetachedFromWindow() {
        super.onDetachedFromWindow()
        try {
            blurred?.recycle()
        } catch (_: Throwable) { }
        blurred = null
        blurSource = null
        bitmap = null
    }
}
