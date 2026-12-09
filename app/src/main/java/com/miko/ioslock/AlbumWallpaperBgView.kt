package com.miko.ioslock

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.BlurMaskFilter
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RadialGradient
import android.graphics.Shader
import android.view.View
import kotlin.math.abs
import kotlin.math.min

class AlbumWallpaperBgView(context: Context) : View(context) {

    private data class Blob(
        var x: Float,
        var y: Float,
        var vx: Float,
        var vy: Float,
        val r: Float,
        val color: Int
    )

    private val blobs = mutableListOf<Blob>()
    private var colors: List<Int> = emptyList()
    private var animator: ValueAnimator? = null

    init {
        // BlurMaskFilter needs software layer
        setLayerType(LAYER_TYPE_SOFTWARE, null)
    }

    fun setColors(cs: List<Int>) {
        colors = if (cs.isNotEmpty()) cs else listOf(Color.DKGRAY)
        if (width > 0 && height > 0) createBlobs()
    }

    private fun createBlobs() {
        blobs.clear()
        val w = width.toFloat().coerceAtLeast(1f)
        val h = height.toFloat().coerceAtLeast(1f)
        val base = min(w, h)
        val count = (colors.size * 2).coerceIn(5, 9)
        for (i in 0 until count) {
            val c = colors[i % colors.size]
            blobs.add(
                Blob(
                    x = (Math.random() * w).toFloat(),
                    y = (Math.random() * h).toFloat(),
                    vx = ((Math.random() - 0.5) * 0.2).toFloat(),
                    vy = ((Math.random() - 0.5) * 0.2).toFloat(),
                    r = base * (0.30f + (Math.random().toFloat() * 0.25f)),
                    color = c
                )
            )
        }
        startAnim()
        invalidate()
    }

    private fun startAnim() {
        animator?.cancel()
        animator = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = 1000L
            repeatCount = ValueAnimator.INFINITE
            addUpdateListener {
                val w = width.toFloat().coerceAtLeast(1f)
                val h = height.toFloat().coerceAtLeast(1f)
                for (b in blobs) {
                    b.x += b.vx
                    b.y += b.vy
                    b.vx += ((Math.random() - 0.5) * 0.005).toFloat()
                    b.vy += ((Math.random() - 0.5) * 0.005).toFloat()
                    b.vx = b.vx.coerceIn(-0.4f, 0.4f)
                    b.vy = b.vy.coerceIn(-0.4f, 0.4f)
                    if (b.x < -b.r) { b.x = -b.r; b.vx = abs(b.vx) }
                    if (b.x > w + b.r) { b.x = w + b.r; b.vx = -abs(b.vx) }
                    if (b.y < -b.r) { b.y = -b.r; b.vy = abs(b.vy) }
                    if (b.y > h + b.r) { b.y = h + b.r; b.vy = -abs(b.vy) }
                }
                invalidate()
            }
            start()
        }
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        if (colors.isNotEmpty()) createBlobs()
    }

    override fun onDetachedFromWindow() {
        super.onDetachedFromWindow()
        animator?.cancel()
        animator = null
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        canvas.drawColor(Color.BLACK)
        val paint = Paint(Paint.ANTI_ALIAS_FLAG)
        for (b in blobs) {
            paint.shader = RadialGradient(
                b.x, b.y, b.r,
                intArrayOf(b.color, Color.TRANSPARENT),
                floatArrayOf(0f, 1f),
                Shader.TileMode.CLAMP
            )
            paint.alpha = 200
            paint.maskFilter = BlurMaskFilter(b.r * 0.45f, BlurMaskFilter.Blur.NORMAL)
            canvas.drawCircle(b.x, b.y, b.r, paint)
        }
    }
}