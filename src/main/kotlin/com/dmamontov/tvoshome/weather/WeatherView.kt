// Ported to Kotlin and modified by dmamontov for tvOS Home.
package com.dmamontov.tvoshome

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.view.View
import android.widget.FrameLayout

/** The Classic Home pill and the focusable forecast share the same data and retry action. */
class WeatherView(c: MainActivity, full: Boolean, val u: Float) : FrameLayout(c) {

    private val forecast: ForecastPanel?
    private val artwork: View?

    @JvmField var data: Weather.Data? = null
    private val p: Paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.SUBPIXEL_TEXT_FLAG)
    private val regular: android.graphics.Typeface
    private val medium: android.graphics.Typeface
    private val semibold: android.graphics.Typeface

    init {
        forecast = if (full) ForecastPanel(c, u) else null
        // Focus and pressed state belong to the button. Losing focus on Back
        // must not redraw the glass, glyphs and graphs in the cached layer.
        artwork = if (forecast == null) {
            setWillNotDraw(false)
            null
        } else {
            object : View(c) {
                override fun onDraw(canvas: Canvas) {
                    forecast.draw(canvas, this@WeatherView.left, this@WeatherView.top)
                }
            }.also {
                it.importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
                addView(it, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
            }
        }
        regular = Ui.font(c, "regular")
        medium = Ui.font(c, "medium")
        semibold = Ui.font(c, "semibold")
    }

    fun setData(d: Weather.Data?) {
        // A null result can switch between loading, unavailable and retry.
        if (d != null && data == d) return
        data = d
        if (forecast != null) {
            forecast.setData(d)
            setContentDescription(forecast.description())
        }
        invalidateArtwork()
    }

    fun invalidateArtwork() {
        (artwork ?: this).invalidate()
    }

    fun cacheArtwork(enabled: Boolean) {
        val content = artwork ?: return
        // Only the single, already composited child participates in the fade.
        forceHasOverlappingRendering(!enabled)
        content.setLayerType(if (enabled) LAYER_TYPE_HARDWARE else LAYER_TYPE_NONE, null)
    }

    protected override fun onDraw(c: Canvas) {
        if (forecast != null) return
        val ctx = getContext()
        if (data == null) {
            val cx = getWidth() / 2f
            val cy = getHeight() / 2f
            if (Weather.refreshing()) {
                text(
                    c,
                    I18n.s(ctx, "Getting the weather…", "Hava durumu alınıyor…"),
                    cx,
                    cy + 5 * u,
                    15f,
                    medium,
                    .9f,
                    Paint.Align.CENTER
                )
            } else {
                text(
                    c,
                    I18n.s(ctx, "Weather unavailable", "Hava durumu alınamadı"),
                    cx,
                    cy - 3 * u,
                    17f,
                    semibold,
                    1f,
                    Paint.Align.CENTER
                )
                text(
                    c,
                    I18n.s(ctx, "Press OK to retry", "Tekrar denemek için OK tuşuna basın"),
                    cx,
                    cy + 19 * u,
                    13f,
                    medium,
                    .75f,
                    Paint.Align.CENTER
                )
            }
            return
        }
        drawCompact(c)
    }

    /** A small glass pill: icon, temperature, then condition over place and high/low. */
    private fun drawCompact(c: Canvas) {
        val ctx = getContext()
        val d = data
        val h = getHeight().toFloat()
        val pad = 12 * u
        val `is` = 30 * u
        icon(c, d!!.code, d.day, pad, (h - `is`) / 2f, `is`)
        val tx = pad + `is` + 6 * u
        val tw = text(c, Weather.degrees(d.temp), tx, h / 2f + 8 * u, 22f, regular, 1f, Paint.Align.LEFT)
        val cx = tx + tw + 9 * u
        val room = getWidth().toFloat() - cx - pad
        val range = "↑ " + Weather.degrees(d.max) + "   ↓ " + Weather.degrees(d.min)
        var line = if (d.place!!.isEmpty()) range else d.place + "    " + range
        p.setTypeface(medium)
        p.setTextSize(11.5f * u)
        if (p.measureText(line) > room) line = range
        text(c, line, cx, h / 2f + 12 * u, 11.5f, medium, 0.88f, Paint.Align.LEFT)
        val summary = Weather.describe(ctx, d.code, d.day)
        p.setTypeface(semibold)
        val size = Math.min(12f, 11.5f * room / Math.max(1f, p.measureText(summary)))
        text(c, summary, cx, h / 2f - 2 * u, size, semibold, 1f, Paint.Align.LEFT)
    }

    private fun icon(c: Canvas, code: Int, day: Boolean, x: Float, y: Float, size: Float) {
        val b = WeatherIcons.get(code, day, Math.round(size))
        c.drawBitmap(b!!, x, y, null)
    }

    private fun text(c: Canvas, s: String, x: Float, y: Float, size: Float, tf: android.graphics.Typeface, alpha: Float, al: Paint.Align): Float {
        p.setTypeface(tf)
        p.setTextSize(size * u)
        p.setTextAlign(al)
        p.setColor(-0x1)
        p.setAlpha(Math.round(255 * alpha))
        c.drawText(s, x, y, p)
        return p.measureText(s)
    }

    companion object {
        const val COMPACT_W: Float = 262f
        const val COMPACT_H: Float = 52f
    }
}
