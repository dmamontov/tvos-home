// Ported to Kotlin and modified by dmamontov for tvOS Home.
package com.dmamontov.tvoshome.present

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.CornerPathEffect
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RadialGradient
import android.graphics.RectF
import android.graphics.Shader

/**
 * The Presentation icon: a stack of slides with a play button on a violet-to-blue gradient.
 * Drawn on a 5:3 canvas like the other tvOS cards; the web app's logo.svg is the same drawing.
 */
object PresentIcon {
    val FROM: Int = -0x84a301
    val TO: Int = -0xf57b01

    fun banner(w: Int, h: Int): Bitmap {
        val b = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val c = Canvas(b)
        val p = Paint(Paint.ANTI_ALIAS_FLAG or Paint.DITHER_FLAG)

        // Background: diagonal gradient with a soft light from the top left.
        p.setShader(LinearGradient(0f, 0f, w.toFloat(), h.toFloat(), FROM, TO, Shader.TileMode.CLAMP))
        c.drawRect(0f, 0f, w.toFloat(), h.toFloat(), p)
        p.setShader(RadialGradient(w * 0.2f, 0f, w * 0.75f, 0x40FFFFFF, 0x00FFFFFF, Shader.TileMode.CLAMP))
        c.drawRect(0f, 0f, w.toFloat(), h.toFloat(), p)
        p.setShader(null)

        // Three slides fanned back to front.
        val sh = h * 0.5f
        val sw = sh * 16f / 9f
        val r = h * 0.05f
        val cx = w / 2f + h * 0.035f
        val cy = h / 2f + h * 0.04f
        val step = h * 0.06f
        val s = RectF()
        val alpha = intArrayOf(0x38, 0x6E)
        for (i in 0..1) {
            val d = step * (2 - i)
            s.set(cx - sw / 2 - d, cy - sh / 2 - d, cx + sw / 2 - d, cy + sh / 2 - d)
            p.setColor(Color.argb(alpha[i], 255, 255, 255))
            c.drawRoundRect(s, r, r, p)
        }
        s.set(cx - sw / 2, cy - sh / 2, cx + sw / 2, cy + sh / 2)
        p.setShadowLayer(h * 0.05f, 0f, h * 0.02f, 0x40000040)
        p.setShader(LinearGradient(0f, s.top, 0f, s.bottom, -0x1, -0x12100a, Shader.TileMode.CLAMP))
        c.drawRoundRect(s, r, r, p)
        p.clearShadowLayer()

        // Play button in the icon's gradient, with rounded corners.
        val t = sh * 0.36f
        val px = s.centerX() + t * 0.12f
        val py = s.centerY() - sh * 0.05f
        val tri = Path()
        tri.moveTo(px - t * 0.45f, py - t * 0.52f)
        tri.lineTo(px + t * 0.55f, py)
        tri.lineTo(px - t * 0.45f, py + t * 0.52f)
        tri.close()
        p.setShader(LinearGradient(s.left, s.top, s.right, s.bottom, FROM, TO, Shader.TileMode.CLAMP))
        p.setPathEffect(CornerPathEffect(t * 0.16f))
        c.drawPath(tri, p)
        p.setPathEffect(null)

        // Page dots: the first one is the current slide.
        val dy = s.bottom - sh * 0.14f
        val dr = sh * 0.032f
        val gap = dr * 3.4f
        for (i in 0..2) {
            val dx = s.centerX() + (i - 1) * gap
            if (i == 0) {
                p.setShader(LinearGradient(s.left, 0f, s.right, 0f, FROM, TO, Shader.TileMode.CLAMP))
            } else {
                p.setShader(null)
                p.setColor(0x33202040)
            }
            c.drawCircle(dx, dy, dr, p)
        }
        return b
    }
}
