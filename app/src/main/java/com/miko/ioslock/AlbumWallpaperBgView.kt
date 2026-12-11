package com.miko.ioslock

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Shader
import android.os.SystemClock
import android.view.View
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin

/**
 * Latar layar kunci dari cover album.
 * Cover diperkecil sampai 24 px lalu direntangkan ke layar, jadi hasilnya mulus tanpa blur per piksel.
 * Latar bergerak pelan dan diberi gelap di atas dan bawah.
 */
class AlbumWallpaperBgView(context: Context) : View(context) {

    private var cover: Bitmap? = null
    private var coverSource: Bitmap? = null
    private var base = Color.DKGRAY
    private var dimAmount = 0f

    // objek gambar dipakai ulang supaya tidak membuat sampah tiap frame
    private val bmpPaint = Paint(Paint.FILTER_BITMAP_FLAG)
    private val scrimPaint = Paint()
    private val dimPaint = Paint()
    private val dst = RectF()
    private var scrimHeight = -1

    init {
        isClickable = false
        isFocusable = false
    }

    fun setBitmap(bmp: Bitmap?) {
        val src = if (bmp != null && !bmp.isRecycled) bmp else null
        if (src === coverSource) return
        coverSource = src
        cover?.recycle()
        cover = null
        if (src != null) cover = thumbOf(src)
        invalidate()
    }

    fun setBaseColor(color: Int) {
        if (color == base) return
        base = color
        invalidate()
    }

    // gelap tambahan saat scroll notifikasi, digambar di atas latar album
    fun setDim(v: Float) {
        val nv = v.coerceIn(0f, 1f)
        if (nv == dimAmount) return
        dimAmount = nv
        invalidate()
    }

    // perkecil sampai sisi pendek 24 px: hasilnya gradasi mulus dan murah
    private fun thumbOf(src: Bitmap): Bitmap? = try {
        val soft = if (src.config == Bitmap.Config.HARDWARE) src.copy(Bitmap.Config.ARGB_8888, false) else src
        val w = soft.width
        val h = soft.height
        val scale = 24f / max(1, min(w, h))
        val tw = (w * scale).toInt().coerceIn(8, 64)
        val th = (h * scale).toInt().coerceIn(8, 64)
        Bitmap.createScaledBitmap(soft, tw, th, true).also { if (soft !== src) soft.recycle() }
    } catch (_: Throwable) {
        null
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        try {
            val w = width.toFloat()
            val h = height.toFloat()
            if (w <= 0f || h <= 0f) return
            canvas.drawColor(base)
            val b = cover
            if (b != null && !b.isRecycled) {
                val t = SystemClock.uptimeMillis() / 1000f
                // gambar sedikit lebih besar dari layar lalu bergeser pelan
                val bw = w * 1.18f
                val bh = h * 1.18f
                val cx = w * 0.5f + sin(t * 0.07f) * w * 0.08f
                val cy = h * 0.5f + sin(t * 0.05f + 1.1f) * h * 0.06f
                dst.set(cx - bw / 2f, cy - bh / 2f, cx + bw / 2f, cy + bh / 2f)
                bmpPaint.alpha = 235
                canvas.drawBitmap(b, null, dst, bmpPaint)
            }
            // satu gradasi gelap yang mulus, dibuat ulang hanya kalau tinggi berubah
            if (scrimHeight != height) {
                scrimHeight = height
                scrimPaint.shader = LinearGradient(
                    0f, 0f, 0f, h,
                    intArrayOf(Color.argb(140, 0, 0, 0), Color.TRANSPARENT, Color.argb(170, 0, 0, 0)),
                    floatArrayOf(0f, 0.45f, 1f), Shader.TileMode.CLAMP
                )
            }
            canvas.drawRect(0f, 0f, w, h, scrimPaint)
            // dim tambahan (scroll notifikasi)
            if (dimAmount > 0.001f) {
                dimPaint.color = Color.BLACK
                dimPaint.alpha = (dimAmount * 255f).toInt().coerceIn(0, 255)
                canvas.drawRect(0f, 0f, w, h, dimPaint)
            }
        } catch (_: Throwable) {
            // satu frame gagal tidak boleh membuat SystemUI berhenti
        }
        // gambar ulang pelan (~16 frame/detik), hanya kalau benar-benar terlihat
        if (isShown && windowVisibility == VISIBLE) postInvalidateDelayed(62L)
    }

    override fun onDetachedFromWindow() {
        super.onDetachedFromWindow()
        try { cover?.recycle() } catch (_: Throwable) { }
        cover = null
        coverSource = null
    }
}
