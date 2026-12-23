package com.dmamontov.tvoshome

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ColorFilter
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.Drawable

/** One 5:3 composition for the Settings preview and the two layers of a focused Home tile. */
class InputArtwork private constructor(
    private val mark: Drawable, light: Int, middle: Int, dark: Int
) : Drawable() {
    constructor(context: Context, preset: InputPreset) : this(
        requireNotNull(context.getDrawable(preset.mark)).mutate().apply {
            if (preset == InputPreset.PLAYSTATION) setBounds(90, 28, 270, 188)
            else setBounds(90, 36, 270, 180)
        }, preset.light, preset.middle, preset.dark
    )

    private val plate = Paint(Paint.DITHER_FLAG).apply {
        shader = LinearGradient(0f, 0f, 144f, 216f,
            intArrayOf(light or Color.BLACK, middle or Color.BLACK, dark or Color.BLACK),
            floatArrayOf(0f, .5f, 1f), Shader.TileMode.CLAMP)
    }

    fun banner(home: MainActivity.AppEntry): Bitmap {
        val card = Bitmap.createBitmap(360, 216, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(card)
        canvas.drawPaint(plate)
        home.plate = DockLayer(card.copy(Bitmap.Config.ARGB_8888, false))
        mark.draw(home.newSymbol(360, 216, RectF(mark.bounds)))
        mark.draw(canvas)
        return card
    }

    override fun getIntrinsicWidth() = 360
    override fun getIntrinsicHeight() = 216
    override fun getOpacity() = PixelFormat.TRANSLUCENT
    override fun setAlpha(alpha: Int) {
        plate.alpha = alpha
        mark.alpha = alpha
        invalidateSelf()
    }

    override fun setColorFilter(filter: ColorFilter?) {
        plate.colorFilter = filter
        mark.colorFilter = filter
        invalidateSelf()
    }

    override fun draw(canvas: Canvas) {
        val save = canvas.save()
        canvas.translate(bounds.left.toFloat(), bounds.top.toFloat())
        canvas.scale(bounds.width() / 360f, bounds.height() / 216f)
        canvas.drawRect(0f, 0f, 360f, 216f, plate)
        mark.draw(canvas)
        canvas.restoreToCount(save)
    }

    companion object {
        const val AIRPLAY_COLOR = 0x1274EF

        fun airPlay(c: Context): InputArtwork {
            val mark = BitmapDrawable(c.resources, Glyphs.get("airplay", 168, Color.WHITE))
            mark.setBounds(96, 24, 264, 192)
            return InputArtwork(mark, 0x40C8FF, AIRPLAY_COLOR, 0x3034B6)
        }

        fun preview(c: Context, tile: InputTile, icons: CustomMedia.Icons): Drawable {
            val image = icons.find(tile.editKey, null)?.banner(tile.preset.middle or Color.BLACK)
            return if (image == null) InputArtwork(c, tile.preset) else BitmapDrawable(c.resources, image)
        }
    }
}
