// Ported to Kotlin and modified by dmamontov for tvOS Home.
package com.dmamontov.tvoshome

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Shader
import android.util.LruCache

/**
 * Multicolour weather icons drawn in code, in the spirit of Apple's weather symbols: a yellow
 * sun, a pale moon, white clouds, blue rain, a yellow bolt. Cache by appearance and size.
 */
object WeatherIcons {
    private val CACHE: LruCache<String, Bitmap> = object : LruCache<String, Bitmap>(2 * 1024 * 1024) {
        protected override fun sizeOf(key: String, b: Bitmap): Int {
            return b.getAllocationByteCount()
        }
    }
    private val SUN_A: Int = -0x1ea6
    private val SUN_B: Int = -0x4d00
    private val RAIN: Int = -0xb54b01
    private val BOLT: Int = -0x29f6

    private val SHAPES: Array<String> = arrayOf<String>("cloudy", "clear", "partly", "fog", "drizzle", "rain", "snow", "thunder")

    fun trimCache() {
        CACHE.evictAll()
    }

    fun get(code: Int, day: Boolean, size: Int): Bitmap? {
        val shape = kind(code)
        val sun = day && ("clear" == shape || "partly" == shape)
        val key = shape + (if (sun) "d" else "n") + size
        var b: Bitmap? = CACHE.get(key)
        if (b != null) return b
        b = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
        draw(Canvas(b), shape, sun, size.toFloat())
        CACHE.put(key, b)
        return b
    }

    private fun draw(c: Canvas, shape: String, day: Boolean, s: Float) {
        val p = Paint(Paint.ANTI_ALIAS_FLAG)
        when (shape) {
            "clear" -> if (day)
                sun(c, p, s * 0.5f, s * 0.5f, s * 0.22f, true)
            else
                moon(c, p, s * 0.5f, s * 0.5f, s * 0.3f)
            "partly" -> {
                if (day)
                    sun(c, p, s * 0.64f, s * 0.36f, s * 0.16f, true)
                else
                    moon(c, p, s * 0.64f, s * 0.36f, s * 0.2f)
                cloud(c, p, s * 0.06f, s * 0.4f, s * 0.7f, false)
            }
            "cloudy" -> {
                cloud(c, p, s * 0.3f, s * 0.2f, s * 0.62f, true)
                cloud(c, p, s * 0.06f, s * 0.36f, s * 0.74f, false)
            }
            "fog" -> {
                cloud(c, p, s * 0.14f, s * 0.14f, s * 0.72f, false)
                p.setShader(null)
                p.setColor(-0x331a1a16)
                p.setStyle(Paint.Style.STROKE)
                p.setStrokeCap(Paint.Cap.ROUND)
                p.setStrokeWidth(s * 0.06f)
                c.drawLine(s * 0.16f, s * 0.7f, s * 0.84f, s * 0.7f, p)
                c.drawLine(s * 0.26f, s * 0.84f, s * 0.74f, s * 0.84f, p)
            }
            "drizzle" -> {
                cloud(c, p, s * 0.12f, s * 0.12f, s * 0.76f, false)
                drops(c, p, s, 3, 0.1f)
            }
            "rain" -> {
                cloud(c, p, s * 0.12f, s * 0.12f, s * 0.76f, false)
                drops(c, p, s, 3, 0.17f)
            }
            "snow" -> {
                cloud(c, p, s * 0.12f, s * 0.12f, s * 0.76f, false)
                p.setShader(null)
                p.setStyle(Paint.Style.FILL)
                p.setColor(-0x1)
                val f = arrayOf<FloatArray>(floatArrayOf(0.32f, 0.74f), floatArrayOf(0.52f, 0.82f), floatArrayOf(0.72f, 0.74f), floatArrayOf(0.42f, 0.92f), floatArrayOf(0.62f, 0.94f))
                for (d in f) c.drawCircle(s * d[0], s * d[1], s * 0.045f, p)
            }
            "thunder" -> {
                cloud(c, p, s * 0.12f, s * 0.1f, s * 0.76f, false)
                p.setShader(null)
                p.setStyle(Paint.Style.FILL)
                p.setColor(BOLT)
                val bolt = Path()
                bolt.moveTo(s * 0.54f, s * 0.56f)
                bolt.lineTo(s * 0.38f, s * 0.78f)
                bolt.lineTo(s * 0.5f, s * 0.78f)
                bolt.lineTo(s * 0.43f, s * 0.97f)
                bolt.lineTo(s * 0.64f, s * 0.7f)
                bolt.lineTo(s * 0.52f, s * 0.7f)
                bolt.lineTo(s * 0.6f, s * 0.56f)
                bolt.close()
                c.drawPath(bolt, p)
            }
            else -> cloud(c, p, s * 0.12f, s * 0.24f, s * 0.76f, false)
        }
    }

    fun kind(code: Int): String {
        if (NativeCore.READY) return SHAPES[DisplayRules.shape0(code)]
        if (code == 0) return "clear"
        if (code == 1 || code == 2) return "partly"
        if (code == 3) return "cloudy"
        if (code == 45 || code == 48) return "fog"
        if (code >= 51 && code <= 57) return "drizzle"
        if ((code >= 61 && code <= 67) || (code >= 80 && code <= 82)) return "rain"
        if ((code >= 71 && code <= 77) || code == 85 || code == 86) return "snow"
        if (code >= 95) return "thunder"
        return "cloudy"
    }

    private fun sun(c: Canvas, p: Paint, cx: Float, cy: Float, r: Float, rays: Boolean) {
        p.setStyle(Paint.Style.FILL)
        p.setShader(LinearGradient(cx, cy - r, cx, cy + r, SUN_A, SUN_B, Shader.TileMode.CLAMP))
        c.drawCircle(cx, cy, r, p)
        if (!rays) return
        p.setStyle(Paint.Style.STROKE)
        p.setStrokeCap(Paint.Cap.ROUND)
        p.setStrokeWidth(r * 0.28f)
        p.setShader(null)
        p.setColor(SUN_B)
        for (i in 0..7) {
            val a = Math.PI / 4 * i
            val x0 = Math.cos(a).toFloat()
            val y0 = Math.sin(a).toFloat()
            c.drawLine(cx + x0 * r * 1.45f, cy + y0 * r * 1.45f, cx + x0 * r * 1.85f, cy + y0 * r * 1.85f, p)
        }
        p.setStyle(Paint.Style.FILL)
    }

    private fun moon(c: Canvas, p: Paint, cx: Float, cy: Float, r: Float) {
        val full = Path()
        val bite = Path()
        full.addCircle(cx, cy, r, Path.Direction.CW)
        bite.addCircle(cx + r * 0.55f, cy - r * 0.4f, r * 0.82f, Path.Direction.CW)
        full.op(bite, Path.Op.DIFFERENCE)
        p.setStyle(Paint.Style.FILL)
        p.setShader(LinearGradient(cx, cy - r, cx, cy + r, -0x1, -0x262318, Shader.TileMode.CLAMP))
        c.drawPath(full, p)
        p.setShader(null)
    }

    /** A cloud w wide (0.6 w tall) with its top-left at (l, t). */
    private fun cloud(c: Canvas, p: Paint, l: Float, t: Float, w: Float, back: Boolean) {
        val h = w * 0.6f
        val path = Path()
        val part = Path()
        path.addCircle(l + w * 0.56f, t + h * 0.44f, w * 0.27f, Path.Direction.CW)
        part.addCircle(l + w * 0.3f, t + h * 0.62f, w * 0.19f, Path.Direction.CW)
        path.op(part, Path.Op.UNION)
        part.reset()
        part.addCircle(l + w * 0.8f, t + h * 0.68f, w * 0.16f, Path.Direction.CW)
        path.op(part, Path.Op.UNION)
        part.reset()
        part.addRoundRect(RectF(l + w * 0.12f, t + h * 0.55f, l + w * 0.96f, t + h * 0.95f), h * 0.2f, h * 0.2f, Path.Direction.CW)
        path.op(part, Path.Op.UNION)
        p.setStyle(Paint.Style.FILL)
        p.setShader(
            if (back)
                LinearGradient(0f, t, 0f, t + h, -0x474135, -0x716a5d, Shader.TileMode.CLAMP)
            else
                LinearGradient(0f, t, 0f, t + h, -0x1, -0x221e16, Shader.TileMode.CLAMP)
        )
        c.drawPath(path, p)
        p.setShader(null)
    }

    private fun drops(c: Canvas, p: Paint, s: Float, n: Int, len: Float) {
        p.setShader(null)
        p.setStyle(Paint.Style.STROKE)
        p.setStrokeCap(Paint.Cap.ROUND)
        p.setStrokeWidth(s * 0.065f)
        p.setColor(RAIN)
        for (i in 0 until n) {
            val x = s * (0.34f + i * 0.17f)
            val y = s * 0.68f
            c.drawLine(x, y, x - s * len * 0.4f, y + s * len, p)
        }
        p.setStyle(Paint.Style.FILL)
    }
}
