package com.dmamontov.tvoshome

import android.graphics.Bitmap
import android.graphics.BitmapShader
import android.graphics.Matrix
import android.graphics.Rect
import android.graphics.Shader
import java.lang.ref.WeakReference

/** One filtered, local texture per visible pane. Geometry and backdrop changes
 * rebuild it, focus tint and rim strength changes reuse it. UI thread only. */
internal class GlassLens {
    private var texture: Bitmap? = null

    fun shader(bitmap: Bitmap, screenW: Int, screenH: Int, x: Int, y: Int, bounds: Rect,
               radius: Float, lens: Float, unit: Float, matrix: Matrix): BitmapShader? {
        val w = bounds.width()
        val h = bounds.height()
        if (!NativeCore.READY || w <= 0 || h <= 0 || lens <= 0 || radius <= 0 ||
            bitmap.width.toLong() * bitmap.height > 65536 || !NativePixels.srgb(bitmap)) return null
        // The source is usually 192 x 108. Oversample only the local glass to
        // keep the curved edges smooth, including on UHD and low-density TVs.
        val step = maxOf(2f, unit * 1.65f, kotlin.math.sqrt(w.toFloat() * h / 40000f))
        val tw = (w / step).toInt().coerceAtLeast(1)
        val th = (h / step).toInt().coerceAtLeast(1)
        val offset = bitmap.width * bitmap.height
        if (tw * th > 40960) return null
        return try {
            val pixels = buffer(offset + tw * th)
            if (source?.get() !== bitmap || generation != bitmap.generationId) {
                bitmap.getPixels(pixels, 0, bitmap.width, 0, 0, bitmap.width, bitmap.height)
                source = WeakReference(bitmap)
                generation = bitmap.generationId
            }
            if (!render0(pixels, bitmap.width, bitmap.height, tw, th, screenW, screenH,
                    x, y, w, h, radius, lens)) return null
            var out = texture
            if (out == null || out.width != tw || out.height != th) {
                out = Bitmap.createBitmap(tw, th, Bitmap.Config.ARGB_8888)
                texture = out
            }
            out.setPixels(pixels, offset, tw, 0, 0, tw, th)
            val shader = BitmapShader(out, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP)
            matrix.setScale(w.toFloat() / tw, h.toFloat() / th)
            matrix.postTranslate(bounds.left.toFloat(), bounds.top.toFloat())
            shader.setLocalMatrix(matrix)
            shader
        } catch (_: OutOfMemoryError) {
            texture = null
            trim()
            null
        }
    }

    companion object {
        private var source: WeakReference<Bitmap>? = null
        private var generation = 0
        private var scratch: IntArray? = null
        private fun buffer(size: Int): IntArray {
            val current = scratch
            if (current != null && current.size >= size) return current
            source = null
            return IntArray(size).also { scratch = it }
        }

        fun trim() {
            scratch = null
            source = null
        }

        @JvmStatic external fun render0(pixels: IntArray, sw: Int, sh: Int, tw: Int, th: Int,
            screenW: Int, screenH: Int, x: Int, y: Int, w: Int, h: Int, radius: Float, lens: Float): Boolean
    }
}
