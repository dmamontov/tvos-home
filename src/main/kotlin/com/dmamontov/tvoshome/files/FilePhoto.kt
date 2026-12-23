package com.dmamontov.tvoshome

import android.content.res.Resources
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.ColorFilter
import android.graphics.Matrix
import android.graphics.Rect
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.Drawable
import android.media.ExifInterface

/** Apply EXIF at draw time. ImageView still owns FIT_CENTER, and its drawable
 * reports the same density-adjusted dimensions as a pre-rotated bitmap. */
class FilePhoto private constructor(private val source: BitmapDrawable, private val tag: Int) : Drawable() {
    private val orientation: Matrix = Matrix()
    private val swap: Boolean

    override fun getIntrinsicWidth(): Int {
        return if (swap) source.getIntrinsicHeight() else source.getIntrinsicWidth()
    }

    override fun getIntrinsicHeight(): Int {
        return if (swap) source.getIntrinsicWidth() else source.getIntrinsicHeight()
    }

    override fun getOpacity(): Int {
        return source.getOpacity()
    }

    init {
        swap = tag >= ExifInterface.ORIENTATION_TRANSPOSE
    }

    protected override fun onBoundsChange(bounds: Rect) {
        source.setBounds(0, 0, if (swap) bounds.height() else bounds.width(), if (swap) bounds.width() else bounds.height())
        orientation.setValues(DisplayRules.photo(tag, bounds.left, bounds.top, bounds.right, bounds.bottom))
    }

    public override fun draw(canvas: Canvas) {
        val save = canvas.save()
        canvas.concat(orientation)
        source.draw(canvas)
        canvas.restoreToCount(save)
    }

    public override fun setAlpha(alpha: Int) {
        source.setAlpha(alpha)
        invalidateSelf()
    }

    public override fun setColorFilter(filter: ColorFilter?) {
        source.setColorFilter(filter)
        invalidateSelf()
    }

    companion object {

        fun wrap(resources: Resources, bitmap: Bitmap, tag: Int): Drawable {
            val raw = BitmapDrawable(resources, bitmap)
            if (tag < ExifInterface.ORIENTATION_FLIP_HORIZONTAL || tag > ExifInterface.ORIENTATION_ROTATE_270)
                return raw
            return FilePhoto(raw, tag)
        }
    }
}
