package com.dmamontov.tvoshome

import android.graphics.Bitmap
import android.graphics.BitmapShader
import android.graphics.Canvas
import android.graphics.LinearGradient
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Shader

/** Scratch drawing state for a single tile size. Does not retain artwork or a canvas. */
class DockFace(private val width: Int, private val height: Int) {
    private val outline: Path?
    private val edge: Path?
    private val base: Paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val sheen: Paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val rim: Paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val matrix: Matrix = Matrix()
    private val placement: FloatArray = FloatArray(3)
    private var sourceWidth: Int = 0
    private var sourceHeight: Int = 0

    init {
        val box = RectF(0f, 0f, width.toFloat(), height.toFloat())
        val radius = height * Ui.CARD_RADIUS
        outline = Ui.surfacePath(box, radius, 0f)
        edge = Ui.surfacePath(box, radius, .8f)
        base.setColor(Ui.INK)
        sheen.setShader(
            LinearGradient(
                0f,
                0f,
                0f,
                height.toFloat(),
                intArrayOf(0x13FFFFFF, 0x02FFFFFF, 0x00000000, 0x09000000),
                floatArrayOf(0f, .24f, .68f, 1f),
                Shader.TileMode.CLAMP
            )
        )
        rim.setStyle(Paint.Style.STROKE)
        rim.setStrokeWidth(1.5f)
        rim.setShader(LinearGradient(0f, 0f, width * .28f, height.toFloat(), 0x62FFFFFF, 0x12FFFFFF, Shader.TileMode.CLAMP))
    }

    fun fits(w: Int, h: Int): Boolean {
        return width == w && height == h
    }

    fun draw(source: Bitmap?): Bitmap {
        val iw = source!!.getWidth()
        val ih = source.getHeight()
        if (iw != sourceWidth || ih != sourceHeight) {
            DockGeometry.bannerTransform(placement, iw, ih, width, height)
            matrix.setScale(placement[0], placement[0])
            matrix.postTranslate(placement[1], placement[2])
            sourceWidth = iw
            sourceHeight = ih
        }
        val art = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        val c = Canvas(art)
        if (source.hasAlpha()) c.drawPath(outline!!, base)
        // Keep the source shader local. Packed plates may be recycled as soon as draw returns.
        val shader = BitmapShader(source, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP)
        shader.setLocalMatrix(matrix)
        val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
        paint.setShader(shader)
        c.drawPath(outline!!, paint)
        c.drawPath(outline, sheen)
        c.drawPath(edge!!, rim)
        return art
    }
}
