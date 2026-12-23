package com.dmamontov.tvoshome

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.PaintFlagsDrawFilter

/** One image for the weather and Control Center background. */
object PanelFilter {

    private object Calibration {
        val EXACT: Boolean = matchesPlatform()
    }

    fun apply(image: Bitmap, canvas: Canvas) {
        if (!Calibration.EXACT || !NativePixels.panel(image)) platform(image, canvas)
    }

    // Different Skia releases round intermediate alpha blends differently.
    // Check this device once, including the outermost rows and odd widths.
    fun matchesPlatform(): Boolean {
        val w = 67
        val h = 29
        val colors = IntArray(w * h)
        var seed = 17
        for (i in colors.indices) {
            seed = seed * 1664525 + 1013904223
            colors[i] = seed or -0x1000000
        }
        val test = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        test.setPixels(colors, 0, w, 0, 0, w, h)
        val ref = test.copy(Bitmap.Config.ARGB_8888, true)
        try {
            if (!NativePixels.panel(test)) return false
            platform(ref, Canvas(ref))
            return test.sameAs(ref)
        } finally
        {
            test.recycle()
            ref.recycle()
        }
    }

    // The temporary surface belongs only to this software pass. It need
    // not stay alive for the duration of the panel or its animations.
    fun platform(image: Bitmap, output: Canvas) {
        val sample = image.copy(Bitmap.Config.ARGB_8888, true)
        try {
            val tap = Paint()
            image.eraseColor(Color.BLACK)
            soften(output, sample, 1, 0, tap)
            val vertical = Canvas(sample)
            vertical.setDrawFilter(PaintFlagsDrawFilter(0, Paint.FILTER_BITMAP_FLAG))
            soften(vertical, image, 0, 1, tap)
            output.drawBitmap(sample, 0f, 0f, null)
        } finally
        {
            sample.recycle()
        }
    }

    private fun soften(dst: Canvas, src: Bitmap, dx: Int, dy: Int, tap: Paint) {
        dst.drawBitmap(src, 0f, 0f, null)
        tap.setAlpha(102)
        dst.drawBitmap(src, dx.toFloat(), dy.toFloat(), tap)
        tap.setAlpha(73)
        dst.drawBitmap(src, (-dx).toFloat(), (-dy).toFloat(), tap)
        tap.setAlpha(17)
        dst.drawBitmap(src, (2 * dx).toFloat(), (2 * dy).toFloat(), tap)
        tap.setAlpha(16)
        dst.drawBitmap(src, (-2 * dx).toFloat(), (-2 * dy).toFloat(), tap)
    }
}
