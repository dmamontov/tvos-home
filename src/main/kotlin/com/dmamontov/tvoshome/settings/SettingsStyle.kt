package com.dmamontov.tvoshome

import android.app.Activity
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Shader
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.GradientDrawable
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView

/** Common TV page layout, typography and focus motion for Settings and Files. */
class SettingsStyle(owner: Activity, private val unit: Float) {
    val root: FrameLayout
    val pages: FrameLayout
    val artwork: ImageView
    val labelSpace: Int

    private fun u(size: Float): Int {
        return Math.round(unit * size)
    }

    init {
        owner.getWindow().setBackgroundDrawable(null)
        root = FrameLayout(owner)
        root.setBackground(BitmapDrawable(owner.getResources(), Ui.systemField()))

        // Keep both levels on the same visual axis.
        val columns = LinearLayout(owner)
        columns.setOrientation(LinearLayout.HORIZONTAL)
        columns.setClipChildren(false)
        columns.setClipToPadding(false)
        columns.setPadding(u(128f), 0, u(24f), u(33f))
        root.addView(
            columns,
            FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
        )

        artwork = ImageView(owner)
        artwork.setScaleType(ImageView.ScaleType.CENTER)
        artwork.setBackground(ArtworkSurface())
        val art = LinearLayout.LayoutParams(u(ART_SIZE.toFloat()), u(ART_SIZE.toFloat()))
        art.gravity = Gravity.CENTER_VERTICAL
        art.leftMargin = 0
        art.rightMargin = u(116f)
        columns.addView(artwork, art)
        labelSpace = (
            Ui.screen(owner).x - columns.getPaddingLeft() - columns.getPaddingRight() -
                art.width - art.rightMargin - 2 * (u(LIST_INSET.toFloat()) + u(ROW_INSET.toFloat()))
            )

        pages = FrameLayout(owner)
        pages.setClipChildren(false)
        columns.addView(pages, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f))
    }

    fun heading(detail: Boolean): TextView {
        val label = TextView(root.getContext())
        styleHeading(label)
        label.setTextColor(if (detail) 0x72FFFFFF else 0x4BFFFFFF)
        if (detail) label.setMaxWidth(u(840f))
        val lp = FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT,
            ViewGroup.LayoutParams.WRAP_CONTENT,
            Gravity.TOP or Gravity.CENTER_HORIZONTAL
        )
        lp.topMargin = u(29f)
        root.addView(label, lp)
        return label
    }

    /** Match the continuous corners of the large illustration to the app grid. */
    private class ArtworkSurface : android.graphics.drawable.Drawable() {
        private val paint: Paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.DITHER_FLAG)
        private var shape: android.graphics.Path? = null
        override fun getOpacity(): Int {
            return android.graphics.PixelFormat.TRANSLUCENT
        }

        protected override fun onBoundsChange(bounds: android.graphics.Rect) {
            if (bounds.isEmpty()) return
            shape = Ui.surfacePath(android.graphics.RectF(bounds), bounds.height() * 0.212f, 0f)
            paint.setShader(
                LinearGradient(
                    0f,
                    0f,
                    0f,
                    bounds.height().toFloat(),
                    0x55C5CFD3,
                    0x54A4A8AD,
                    Shader.TileMode.CLAMP
                )
            )
        }
        public override fun draw(c: Canvas) {
            if (shape != null) c.drawPath(shape!!, paint)
        }
        public override fun setAlpha(alpha: Int) {
            paint.setAlpha(alpha)
            invalidateSelf()
        }
        public override fun setColorFilter(f: android.graphics.ColorFilter?) {
            paint.setColorFilter(f)
            invalidateSelf()
        }
    }

    companion object {
        const val LIST_INSET: Int = 16
        const val ROW_INSET: Int = 15
        const val LIST_TOP: Int = 94
        const val ROW_HEIGHT: Int = 34
        const val ROW_RADIUS: Int = 18
        const val ROW_GAP: Int = 6
        const val ART_SIZE: Int = 270
        fun styleArtwork(art: ImageView?, glyph: String, unit: Float) {
            art!!.setImageBitmap(Glyphs.get(glyph, Math.round(117 * unit), -0xe6e6e4))
        }

        fun enterLevel(unit: Float, forward: Boolean, vararg views: View) {
            for (v in views) {
                v.animate().cancel()
                v.setTranslationX(Math.round(unit * (if (forward) 38 else -38)).toFloat())
                v.setAlpha(0.3f)
                v.animate().alpha(1f).translationX(0f).setInterpolator(MainActivity.EASE).setDuration(240).start()
            }
        }

        fun styleRow(row: View, background: GradientDrawable?, label: TextView, arrow: ImageView, focused: Boolean) {
            background!!.setColor(if (focused) Ui.FOCUS else 0x19FFFFFF)
            arrow.setColorFilter(if (focused) Ui.INK else Color.WHITE)
            styleTitle(label, focused)
            label.setTextColor(if (focused) Ui.INK else -0xa000001)
            focusRow(row, focused)
        }

        fun styleHeading(label: TextView) {
            Ui.type(label, "semibold", 28f)
            label.setLetterSpacing(0.014f)
            label.setTextScaleX(1.02f)
            label.setIncludeFontPadding(false)
            label.setSingleLine(true)
            label.setEllipsize(TextUtils.TruncateAt.END)
        }

        fun styleTitle(label: TextView, focused: Boolean) {
            // Use the same advances when deciding whether a value fits inline
            // and when the row gains focus, including long localized titles.
            Ui.type(label, "medium", 18.5f)
            label.setLetterSpacing(0.025f)
            label.setTextScaleX(1f)
            if (!focused) return
            val text = label.getText().toString()
            val width = label.getPaint().measureText(text)
            label.setTypeface(Ui.font(label.getContext(), "semibold"))
            val bold = label.getPaint().measureText(text)
            if (bold > width && width > 0) label.setTextScaleX(Math.max(0.96f, width / bold))
        }

        fun focusRow(row: View, focused: Boolean) {
            val sx = if (focused) 1.012f else 1f
            val sy = if (focused) 1.085f else 1f
            val ms = if (focused) 150 else 185
            row.animate().scaleX(sx).scaleY(sy).setDuration(ms.toLong()).setInterpolator(MainActivity.FOCUS_CURVE).start()
            // Expand the capsule vertically without stretching the letters or arrow.
            if (row is ViewGroup) {
                val group = row as ViewGroup
                for (i in 0 until group.getChildCount()) {
                    val child = group.getChildAt(i)
                    if (child is TextView || child is ImageView || child is LinearLayout)
                        child.animate().scaleY(sx / sy).setDuration(ms.toLong()).setInterpolator(MainActivity.FOCUS_CURVE).start()
                }
            }
        }
    }
}
