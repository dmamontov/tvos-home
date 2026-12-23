package com.dmamontov.tvoshome

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import java.io.IOException
import java.io.InputStream

/** Shared full-screen surface for AirPlay and local file reception. */
open class ReceiverLanding(context: Context, glyph: String, name: String) : FrameLayout(context) {
    val title: TextView
    val hint: TextView
    val action: TextView
    val controls: LinearLayout
    private val status: TextView
    private val landscape: ImageView
    private val unit: Float

    fun px(n: Float): Int {
        return Math.round(unit * n)
    }

    fun releaseLandscape() {
        landscape.setImageDrawable(null)
    }

    fun place(v: View, width: Int, height: Int, gravity: Int, x: Int, y: Int) {
        val lp = FrameLayout.LayoutParams(width, height, gravity)
        if ((gravity and Gravity.HORIZONTAL_GRAVITY_MASK) == Gravity.RIGHT)
            lp.rightMargin = px(x.toFloat())
        else
            lp.leftMargin = px(x.toFloat())
        if ((gravity and Gravity.VERTICAL_GRAVITY_MASK) == Gravity.BOTTOM)
            lp.bottomMargin = px(y.toFloat())
        else
            lp.topMargin = px(y.toFloat())
        addView(v, lp)
    }

    fun label(font: String, size: Float, color: Int): TextView {
        val t = TextView(getContext())
        Ui.type(t, font, size)
        t.setTextColor(color)
        t.setIncludeFontPadding(false)
        t.setGravity(Gravity.CENTER_VERTICAL or Gravity.LEFT)
        t.setShadowLayer(px(4f).toFloat(), 0f, px(1f).toFloat(), 0x48000000)
        return t
    }

    fun loadLandscape() {
        if (landscape.getDrawable() != null) return
        try {
            getContext().getAssets().open("backgrounds/scene-night.jpg").use({ input ->
                val options = BitmapFactory.Options()
                options.inSampleSize = 2
                val bitmap = BitmapFactory.decodeStream(input, null, options)
                landscape.setImageBitmap(bitmap)
            })
        } catch (ignored: IOException) {}
    }

    init {
        unit = Ui.unit(context)
        setBackgroundColor(-0xeadcc8)
        landscape = ImageView(context)
        landscape.setScaleType(ImageView.ScaleType.CENTER_CROP)
        addView(landscape, -1, -1)
        loadLandscape()
        val shade = View(context)
        shade.setBackground(
            GradientDrawable(
                GradientDrawable.Orientation.TOP_BOTTOM,
                intArrayOf(0x60061320, 0x09071423, 0x10091323, -0x5af8eedf, -0xff7f0e3)
            )
        )
        addView(shade, -1, -1)
        val mark = ImageView(context)
        mark.setImageBitmap(Glyphs.get(glyph, px(27f), Color.WHITE))
        place(mark, px(27f), px(27f), Gravity.LEFT or Gravity.TOP, 44, 34)
        val brand = label("semibold", 18f, Color.WHITE)
        brand.setText(name)
        place(brand, -2, px(27f), Gravity.LEFT or Gravity.TOP, 78, 34)
        status = label("medium", 12f, -0xa000001)
        status.setBackground(Ui.surface(px(16f).toFloat(), unit, 0x40FFFFFF, 0x20FFFFFF))
        status.setPadding(px(12f), 0, px(14f), 0)
        status.setCompoundDrawablePadding(px(7f))
        place(status, -2, px(31f), Gravity.RIGHT or Gravity.TOP, 45, 32)
        title = label("display", 50f, Color.WHITE)
        title.setLetterSpacing(-0.02f)
        title.setSingleLine()
        place(title, px(690f), px(67f), Gravity.LEFT or Gravity.BOTTOM, 44, 94)
        hint = label("regular", 16f, -0x1f000001)
        hint.setLineSpacing(px(3f).toFloat(), 1f)
        place(hint, px(600f), px(47f), Gravity.LEFT or Gravity.BOTTOM, 46, 44)
        action = label("semibold", 14f, Ui.INK)
        action.setGravity(Gravity.CENTER)
        action.setShadowLayer(0f, 0f, 0f, 0)
        action.setFocusable(true)
        action.setFocusableInTouchMode(true)
        action.setPadding(px(22f), 0, px(22f), 0)
        action.setBackground(Ui.surface(px(22f).toFloat(), unit, -0x1, -0x16120e))
        controls = LinearLayout(context)
        controls.setOrientation(LinearLayout.VERTICAL)
        controls.setGravity(Gravity.CENTER_HORIZONTAL)
        controls.addView(action, -2, px(42f))
        place(controls, -2, -2, Gravity.RIGHT or Gravity.BOTTOM, 45, 48)
    }

    fun badge(label: String?, color: Int) {
        val dot = GradientDrawable()
        dot.setShape(GradientDrawable.OVAL)
        dot.setColor(color)
        dot.setBounds(0, 0, px(7f), px(7f))
        status.setCompoundDrawables(dot, null, null, null)
        status.setText(label)
    }

    fun unavailable() {
        badge(
            if (I18n.LANG_RU == I18n.getLang(getContext()))
                "Недоступно"
            else
                I18n.s(getContext(), "Unavailable", "Kullanılamıyor"),
            ERROR
        )
    }

    companion object {
        val READY: Int = -0x920f64
        val STARTING: Int = -0x319a
        val BUSY: Int = -0x863901
        val ERROR: Int = -0x7784
        const val CODE_SPACING: Float = 0.13f
    }
}
