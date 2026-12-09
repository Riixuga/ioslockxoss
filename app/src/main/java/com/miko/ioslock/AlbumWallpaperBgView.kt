package com.miko.ioslock

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.RadialGradient
import android.graphics.RectF
import android.graphics.RenderScript
import android.graphics.Shader
import android.graphics.ScriptIntrinsicBlur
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
            // heavy blur via downsample + RenderScript
            val ds = 8
            val dw = (w / ds).coerceAtLeast(1)
            val dh = (h / ds).coerceAtLeast(1)
            val small = Bitmap.createScaledBitmap(scaled, dw, dh, true)
            val rs = RenderScript.create(context)
            val input = android.renderscript.Allocation.createFromBitmap(rs, small)
            val output = android.renderscript.Allocation.createTyped(rs, input.type)
            val blur = ScriptIntrinsicBlur.create(rs, android.renderscript.Element.U8_4(rs))
            blur.setRadius(25f)
            blur.setInput(input)
            blur.forEach(output)
            val out = Bitmap.createBitmap(dw, dh, Bitmap.Config.ARGB_8888)
            output.copyTo(out)
            blur.destroy()
            input.destroy()
            output.destroy()
            rs.destroy()
            blurred = out
            if (scaled !== bmp) scaled.recycle()
            if (small !== scaled) small.recycle()
        } catch (_: Throwable) {
            try {
                val targetW = max(bmp.width, 1080)
                val scale = targetW.toFloat() / bmp.width.coerceAtLeast(1).toFloat()
                blurred = Bitmap.createScaledBitmap(bmp, (bmp.width * scale).toInt().coerceAtLeast(1),
                    (bmp.height * scale).toInt().coerceAtLeast(1), true)
            } catch (_: Throwable) { }
        }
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