package com.dmamontov.tvoshome

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Rect
import java.util.function.BooleanSupplier

/** Shared geometry, private drawing state. No bitmap survives in a static field. */
object SceneFades {
    private val PLAN: IntArray = SceneGeometry.fadePlan()

    fun thumbnail(frame: Bitmap): Bitmap {
        val w = PLAN[3]
        val h = PLAN[4]
        val small = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        Canvas(small).drawBitmap(frame, null, Rect(0, 0, w, h), Paint(Paint.FILTER_BITMAP_FLAG))
        return small
    }

    // Takes ownership of small. An opaque thumbnail becomes the first tinted
    // level after every lower resolution draw has finished reading it.
    fun photos(small: Bitmap, opaque: Boolean, current: BooleanSupplier): Array<Bitmap?>? {
        val levels = arrayOfNulls<Bitmap>(SceneGeometry.PHOTO_COUNT)
        val paint = Paint(Paint.FILTER_BITMAP_FLAG)
        val canvas = Canvas()
        val bounds = Rect()
        for (i in levels.size - 1 downTo 1) {
            if (!current.getAsBoolean()) {
                canvas.setBitmap(null)
                small.recycle()
                discard(levels)
                return null
            }
            val w = PLAN[3 * i]
            val h = PLAN[3 * i + 1]
            val dim = PLAN[3 * i + 2]
            val b: Bitmap
            if (i == 1 && opaque) {
                b = small
                canvas.setBitmap(b)
                canvas.drawColor((dim shl 24) or TvGrid.GRID_SHADE)
            } else {
                b = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
                canvas.setBitmap(b)
                canvas.drawColor(-0x1000000 or TvGrid.GRID_SHADE)
                if (dim != 255) {
                    paint.setAlpha(255 - dim)
                    bounds.set(0, 0, w, h)
                    canvas.drawBitmap(small, null, bounds, paint)
                }
            }
            b.setHasAlpha(false)
            b.prepareToDraw()
            levels[i] = b
        }
        canvas.setBitmap(null)
        if (levels[1] != small) small.recycle()
        return levels
    }

    // Only for private frames rejected before their first draw.
    fun discard(levels: Array<Bitmap?>) {
        for (level in levels) if (level != null) level.recycle()
    }

    /** UI-thread only. A trimmed grid can still display its untinted art.
     * Never recycle published frames that RenderThread may still be drawing. */
    class Grid {
        private var levels: Array<Bitmap?>? = null

        fun trim() {
            levels = null
        }

        fun prepare(art: Bitmap?) {
            if (art == null || (levels != null && levels!![0] == art)) return
            levels = arrayOfNulls<Bitmap>(SceneGeometry.GRID_COUNT)
            levels!![0] = art
            val canvas = Canvas()
            for (i in 1 until levels!!.size) {
                val dim = PLAN[3 * SceneGeometry.PHOTO_COUNT + i]
                val b = if (dim == 255)
                    Bitmap.createBitmap(1, 1, Bitmap.Config.ARGB_8888)
                else
                    art.copy(Bitmap.Config.ARGB_8888, true)
                canvas.setBitmap(b)
                canvas.drawColor((dim shl 24) or TvGrid.GRID_SHADE)
                b.setHasAlpha(false)
                levels!![i] = b
            }
            canvas.setBitmap(null)
            for (b in levels!!) b!!.prepareToDraw()
        }

        fun at(art: Bitmap, index: Int): Bitmap {
            if (index == 0) return art
            prepare(art)
            return levels!![index]!!
        }
    }
}
