package com.dmamontov.tvoshome

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.RectF
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.Arrays

/** A baked scene retains the occlusion spans and the premultiplied fringe
 * that still has to be painted above the clock. All bitmaps here are private. */
class SceneCutout private constructor(private val records: IntArray) {

    fun bytes(): Int {
        return records.size * 4
    }
    fun fits(w: Int, h: Int): Boolean {
        return w == records[0] && h == records[1]
    }

    fun mask(canvas: Canvas, erase: Paint) {
        val r = canvas.getClipBounds()
        if (!r.intersect(0, 0, records[0], records[1])) return
        val mask = materialize(r, true)
        canvas.drawBitmap(mask, null, r, erase)
        if (!canvas.isHardwareAccelerated()) mask.recycle()
    }

    fun fringe(canvas: Canvas, filter: Paint) {
        if (records[3] == 0) return
        val band = Rect(0, records[2], records[0], records[3])
        val fringe = materialize(band, false)
        canvas.drawBitmap(fringe, null, RectF(band), filter)
        if (!canvas.isHardwareAccelerated()) fringe.recycle()
    }

    private fun materialize(r: Rect, mask: Boolean): Bitmap {
        val dst = Bitmap.createBitmap(
            r.width(),
            r.height(),
            if (mask) Bitmap.Config.ALPHA_8 else Bitmap.Config.ARGB_8888
        )
        if (!render0(records, dst, r.left, r.top)) renderFallback(dst, r, mask)
        return dst
    }

    // A driver that refuses a bitmap lock must not lose an already baked edge.
    fun renderFallback(dst: Bitmap, r: Rect, mask: Boolean) {
        val bytes = ByteBuffer.allocate(dst.getByteCount()).order(ByteOrder.LITTLE_ENDIAN)
        var i = 4
        while (i < records.size) {
            val x = records[i] % records[0]
            val y = records[i] / records[0]
            val value = records[i + 1]
            if (y < r.top || y >= r.bottom || (value > 0) != mask) {
                i += 2
                continue
            }
            val row = (y - r.top) * dst.getRowBytes()
            if (mask) {
                val start = Math.max(x, r.left)
                val end = Math.min(x + value, r.right)
                if (end > start) Arrays.fill(bytes.array(), row + start - r.left, row + end - r.left, 255.toByte())
            } else if (x >= r.left && x < r.right) {
                bytes.putInt(row + 4 * (x - r.left), value and 0x7fffffff)
            }
            i += 2
        }
        dst.copyPixelsFromBuffer(bytes)
    }

    companion object {

        @JvmStatic private external fun split0(foreground: Bitmap?): IntArray?

        @JvmStatic private external fun render0(records: IntArray, target: Bitmap, left: Int, top: Int): Boolean

        // The caller has sampled the original photo for glass and holds both
        // images exclusively. On success the caller may reuse the foreground
        // allocation. On failure its original pixels are still intact.
        fun bake(bg: Bitmap?, fg: Bitmap?, w: Int, h: Int, shade: Paint, filter: Paint): SceneCutout? {
            if ((
                !NativeCore.READY || bg == null || fg == null || bg == fg ||
                    !bg.isMutable() || bg.hasAlpha() || !fg.isMutable() || !fg.hasAlpha() ||
                    !fg.isPremultiplied() || !NativePixels.srgb(bg) || !NativePixels.srgb(fg) ||
                    bg.getWidth() != w || bg.getHeight() != h || fg.getWidth() != w || fg.getHeight() != h
                )
            )
                return null
            val records = split0(fg)
            if (records == null) return null
            val canvas = Canvas(bg)
            canvas.drawRect(0f, 0f, w.toFloat(), h.toFloat(), shade)
            canvas.drawBitmap(fg, null, RectF(0f, 0f, w.toFloat(), h.toFloat()), filter)
            canvas.setBitmap(null)
            return SceneCutout(records)
        }
    }
}
