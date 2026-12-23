// Ported to Kotlin and modified by dmamontov for tvOS Home.
package com.dmamontov.tvoshome

import android.app.Activity
import android.content.Context
import android.graphics.Point
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.util.TypedValue
import android.view.Display
import android.view.WindowManager
import android.widget.TextView

/**
 * Resolution-independent sizing. tvOS Home is designed on a 960x540 grid (tvOS points / 2);
 * every size scales with the connected display's actual resolution, not its declared density,
 * so 720p, 1080p and 4K outputs (and any density setting) get the same proportions.
 */
object Ui {

    val INK: Int = -0xebeae6
    val FOCUS: Int = -0x70604
    val ROW: Int = 0x1AFFFFFF
    val SECONDARY: Int = -0x43000001

    // On a 131px-high app icon the corner crosses the diagonal about
    // 7.5px in. surfacePath's diagonal is at 0.18 * 1.48 * radius.
    const val CARD_RADIUS: Float = 0.215f

    // Shared soft backdrop for system pages and recent-app placeholders.
    // One small texture avoids a full-screen capture/blur on every open.
    private var systemField: android.graphics.Bitmap? = null

    private val SIZING: ThreadLocal<Sizing> = object : ThreadLocal<Sizing>() {
        protected override fun initialValue(): Sizing {
            return Sizing()
        }
    }

    private val FONTS: MutableMap<String, android.graphics.Typeface> = java.util.HashMap<String, android.graphics.Typeface>()
    fun systemField(): android.graphics.Bitmap? {
        if (systemField != null) return systemField
        val b = android.graphics.Bitmap.createBitmap(
            256,
            144,
            android.graphics.Bitmap.Config.ARGB_8888
        )
        val canvas = android.graphics.Canvas(b)
        val paint = android.graphics.Paint(android.graphics.Paint.DITHER_FLAG)
        val edge = android.graphics.Shader.TileMode.CLAMP
        paint.setShader(android.graphics.LinearGradient(0f, 0f, 0f, 144f, -0xebdcd0, -0xe9e4e3, edge))
        canvas.drawPaint(paint)
        paint.setShader(
            android.graphics.RadialGradient(
                129f,
                -9f,
                145f,
                intArrayOf(-0x5edbbcbc, 0x5B194048, 0x001C3943),
                null,
                edge
            )
        )
        canvas.drawPaint(paint)
        systemField = b
        return b
    }

    /**
     * The tangent stays flat at each edge before the curvature builds up.
     * Use two mirrored cubic segments per corner. True circles and capsules
     * keep circular ends. This path is built only when bounds change.
     */
    fun surfacePath(bounds: android.graphics.RectF, radius: Float, inset: Float): android.graphics.Path? {
        val l = bounds.left + inset
        val t = bounds.top + inset
        val r = bounds.right - inset
        val b = bounds.bottom - inset
        val half = Math.min(r - l, b - t) / 2f
        if (radius <= inset || radius - inset >= half - 0.5f) return null
        val reach = Math.min(half, (radius - inset) * 1.48f)
        val a = reach * 0.53f
        val c = reach * 0.355f
        val d = reach * 0.18f
        val p = android.graphics.Path()
        p.moveTo(l + reach, t)
        p.lineTo(r - reach, t)
        p.cubicTo(r - a, t, r - c, t, r - d, t + d)
        p.cubicTo(r, t + c, r, t + a, r, t + reach)
        p.lineTo(r, b - reach)
        p.cubicTo(r, b - a, r, b - c, r - d, b - d)
        p.cubicTo(r - c, b, r - a, b, r - reach, b)
        p.lineTo(l + reach, b)
        p.cubicTo(l + a, b, l + c, b, l + d, b - d)
        p.cubicTo(l, b - c, l, b - a, l, b - reach)
        p.lineTo(l, t + reach)
        p.cubicTo(l, t + a, l, t + c, l + d, t + d)
        p.cubicTo(l + c, t, l + a, t, l + reach, t)
        p.close()
        return p
    }

    /** Specular highlight over the artwork, clipped by the card outline. */
    fun cardSheen(radius: Float, unit: Float): GradientDrawable {
        val sheen = GradientDrawable(
            GradientDrawable.Orientation.TL_BR,
            intArrayOf(0x54FFFFFF, 0x09FFFFFF, 0x00FFFFFF)
        )
        sheen.setCornerRadius(radius)
        sheen.setStroke(Math.max(1, Math.round(unit)), -0x66000001)
        return sheen
    }

    fun surface(radius: Float, unit: Float, top: Int, bottom: Int): GradientDrawable {
        val bg = GradientDrawable(
            GradientDrawable.Orientation.TOP_BOTTOM,
            intArrayOf(top, bottom)
        )
        bg.setCornerRadius(radius)
        bg.setStroke(Math.max(1, Math.round(unit * 0.65f)), 0x32FFFFFF)
        return bg
    }

    /** Display size in pixels for the window this context is shown on. */
    fun screen(c: Context): Point {
        return screen(c, Point())
    }

    private fun screen(c: Context, p: Point): Point {
        val wm = c.getSystemService(Context.WINDOW_SERVICE) as WindowManager?
        var d: Display? = if (Build.VERSION.SDK_INT >= 30 && c is Activity) (c as Activity).getDisplay() else wm?.defaultDisplay
        if (d == null) d = wm?.defaultDisplay
        d!!.getRealSize(p)
        if (p.x < p.y) p.set(p.y, p.x) // TVs are landscape; guard against a transient portrait report
        return p
    }

    // The scratch point never escapes. Read the current display on every
    // call, including after an HDMI mode change, without retaining a window.
    private class Sizing {
        val pixels: Point = Point()
        private var previousSize: Float = 0.toFloat()
        private var previousVariant: Int = 0
        private var pair: Long = 0

        fun typography(size: Float, variant: Int): Long {
            if (size != previousSize || variant != previousVariant) {
                pair = DisplayRules.typography(size, variant)
                previousSize = size
                previousVariant = variant
            }
            return pair
        }
    }

    /** Pixels per design unit (1 unit = 1/960 of the screen width, capped by height for odd aspect ratios). */
    fun unit(c: Context): Float {
        val p = screen(c, SIZING.get().pixels)
        return Math.min(p.x / 960f, p.y / 540f)
    }

    fun px(c: Context, units: Float): Int {
        return Math.round(units * unit(c))
    }

    /**
     * Inter (OFL, bundled): the closest open font to Apple's SF. "display" is Inter Display Bold for
     * large titles; "regular", "medium", "semibold" for UI and body text.
     */
    @Synchronized fun font(c: Context, weight: String): android.graphics.Typeface {
        var t: android.graphics.Typeface? = FONTS.get(weight)
        if (t == null) {
            val file = if (weight == "clock")
                "Antonio-Light"
            else if (weight == "clock_duo")
                "Inter-Medium"
            else if (weight == "clock_rounded")
                "VarelaRound-Regular"
            else if (weight == "display")
                "InterDisplay-Bold"
            else if (weight == "medium")
                "Inter-Medium"
            else if (weight == "semibold") "Inter-SemiBold" else "Inter-Regular"
            try {
                t = android.graphics.Typeface.createFromAsset(c.getAssets(), "fonts/" + file + ".ttf")
            } catch (e: RuntimeException) {
                try {
                    t = android.graphics.Typeface.createFromAsset(c.getAssets(), "fonts\\" + file + ".ttf")
                } catch (e2: RuntimeException) {
                    t = android.graphics.Typeface.DEFAULT
                }
            }

            FONTS.put(weight, t!!)
        }
        return t
    }

    /**
     * Small, heavily blurred copy of an image (box blur, several passes). Used as the backdrop
     * that Liquid Glass surfaces sample; at this size it costs a few milliseconds.
     */
    fun blur(src: android.graphics.Bitmap?, w: Int, h: Int, radius: Int, passes: Int): android.graphics.Bitmap? {
        if (src == null || src.isRecycled()) return null
        val b = android.graphics.Bitmap.createBitmap(w, h, android.graphics.Bitmap.Config.ARGB_8888)
        val c = android.graphics.Canvas(b)
        c.drawBitmap(
            src,
            null,
            android.graphics.Rect(0, 0, w, h),
            android.graphics.Paint(android.graphics.Paint.FILTER_BITMAP_FLAG)
        )
        blurInPlace(b, w, h, radius, passes)
        return b
    }

    /** Liquid Glass backdrop: blurred image with boosted saturation and a slight lift, baked in a single bitmap. */
    fun glassBackdrop(src: android.graphics.Bitmap?, w: Int, h: Int): android.graphics.Bitmap? {
        if (src == null || src.isRecycled()) return null
        val out = android.graphics.Bitmap.createBitmap(w, h, android.graphics.Bitmap.Config.ARGB_8888)
        val cm = android.graphics.ColorMatrix()
        cm.setSaturation(1.6f)
        cm.postConcat(android.graphics.ColorMatrix(floatArrayOf(1.05f, 0f, 0f, 0f, 14f, 0f, 1.05f, 0f, 0f, 14f, 0f, 0f, 1.05f, 0f, 14f, 0f, 0f, 0f, 1f, 0f)))
        val p = android.graphics.Paint(android.graphics.Paint.FILTER_BITMAP_FLAG)
        p.setColorFilter(android.graphics.ColorMatrixColorFilter(cm))
        android.graphics.Canvas(out).drawBitmap(src, null, android.graphics.Rect(0, 0, w, h), p)
        blurInPlace(out, w, h, 3, 3)
        return out
    }

    private fun blurInPlace(b: android.graphics.Bitmap, w: Int, h: Int, radius: Int, passes: Int) {
        if (NativePixels.blur(b, radius, passes)) return
        val px = IntArray(w * h)
        b.getPixels(px, 0, w, 0, 0, w, h)
        PixelBlur.apply(px, w, h, radius, passes)
        b.setPixels(px, 0, w, 0, 0, w, h)
    }

    /** Keep an app name at the same optical size in the dock, grid and search. */
    fun tileCaption(c: Context, app: Boolean): TextView {
        val label = TextView(c)
        type(label, if (app) "regular" else "medium", if (app) TvGrid.APP_LABEL else 13f)
        label.setTextColor(-0x50504)
        label.setGravity(android.view.Gravity.CENTER)
        label.setIncludeFontPadding(false)
        label.setSingleLine(true)
        label.setEllipsize(android.text.TextUtils.TruncateAt.END)
        return label
    }

    // The design sizes describe SF's optical sizes at 1920x1080. Match cap
    // height and x-height first, then the advances of Russian UI strings.
    // Inter Display has a much smaller x-height than the Inter text cuts.
    fun type(t: TextView?, weight: String, units: Float) {
        t!!.setTypeface(font(t.getContext(), weight))
        // A focused row can change weight in place. Recompute its tracking
        // from the type style instead of retaining the previous weight.
        t.setLetterSpacing(0f)
        textSize(t, units)
    }

    /** Text sized in design units so type scales with the display like everything else. */
    fun textSize(t: TextView?, units: Float) {
        var units = units
        t!!.getPaint().setSubpixelText(true)
        if (!(t is android.widget.EditText) && units >= 9) {
            val face = t.getTypeface()
            val regular: Boolean
            val display: Boolean
            val semibold: Boolean
            synchronized(Ui) {
                regular = face != null && face === FONTS.get("regular")
                display = face != null && face === FONTS.get("display")
                semibold = face != null && face === FONTS.get("semibold")
            }
            var variant = if (display)
                DisplayRules.DISPLAY
            else if (regular)
                DisplayRules.REGULAR
            else if (semibold) DisplayRules.SEMIBOLD else 0
            if (t is android.widget.TextClock || t is WeatherButton) {
                // Use the same proportional digits and spacing in both status pills.
                t.setFontFeatureSettings("pnum")
                variant = variant or DisplayRules.STATUS
            }
            val pair = SIZING.get().typography(units, variant)
            if (t.getLetterSpacing() == 0f) t.setLetterSpacing(java.lang.Float.intBitsToFloat(pair.toInt()))
            units = java.lang.Float.intBitsToFloat((pair.ushr(32)).toInt())
        }
        t.setTextSize(TypedValue.COMPLEX_UNIT_PX, units * unit(t.getContext()))
    }

    /**
     * Configures a dialog EditText for Android TV:
     * 1. Prevents the background window or dialog from shifting/panning when the keyboard opens.
     * 2. Closes the on-screen keyboard when the user clicks Done / OK / Enter on the keyboard,
     *    moving focus to the dialog's positive action button instead of requiring Back.
     */
    fun setupDialogEditText(`in`: android.widget.EditText?, dlg: android.app.AlertDialog?) {
        if (`in` == null) return
        val ctx = `in`.getContext()
        if (ctx is Activity) {
            val aw = (ctx as Activity).getWindow()
            if (aw != null) {
                aw.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_NOTHING)
            }
        }
        if (dlg != null && dlg.getWindow() != null) {
            dlg.getWindow()!!.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_NOTHING)
        }
        val u = unit(ctx)
        type(`in`, "regular", 15.5f)
        `in`.setIncludeFontPadding(false)
        `in`.setTextColor(FOCUS)
        `in`.setHintTextColor(SECONDARY)
        val field = android.graphics.drawable.StateListDrawable()
        val active = surface(19 * u, u, 0x39FFFFFF, 0x25FFFFFF)
        active.setStroke(Math.max(1, Math.round(u)), -0x4b000001)
        field.addState(intArrayOf(android.R.attr.state_focused), active)
        field.addState(intArrayOf(), surface(19 * u, u, 0x25FFFFFF, ROW))
        `in`.setBackground(field)
        `in`.setPadding(Math.round(14 * u), Math.round(10 * u), Math.round(14 * u), Math.round(10 * u))
        if (`in`.getLayoutParams() is android.view.ViewGroup.MarginLayoutParams) {
            val lp = `in`.getLayoutParams() as android.view.ViewGroup.MarginLayoutParams
            lp.bottomMargin = Math.round(10 * u)
            `in`.setLayoutParams(lp)
        }
        `in`.setSingleLine(true)
        `in`.setImeOptions((android.view.inputmethod.EditorInfo.IME_ACTION_DONE or android.view.inputmethod.EditorInfo.IME_FLAG_NO_EXTRACT_UI))

        val closeImeAndFocusButton = Runnable {
            try {
                val imm = `in`.getContext().getSystemService(Context.INPUT_METHOD_SERVICE) as android.view.inputmethod.InputMethodManager?
                if (imm != null) {
                    imm.hideSoftInputFromWindow(`in`.getWindowToken(), 0)
                    if (`in`.getApplicationWindowToken() != null) {
                        imm.hideSoftInputFromWindow(`in`.getApplicationWindowToken(), 0)
                    }
                }
            } catch (ignored: Throwable) {}

            if (dlg != null) {
                val pos = dlg.getButton(android.content.DialogInterface.BUTTON_POSITIVE)
                if (pos != null && pos.getVisibility() == android.view.View.VISIBLE) {
                    pos.setFocusable(true)
                    pos.setFocusableInTouchMode(true)
                    pos.requestFocus()
                }
            }
        }

        `in`.setOnEditorActionListener({ v, actionId, event ->
            if ((
                actionId == android.view.inputmethod.EditorInfo.IME_ACTION_DONE ||
                    actionId == android.view.inputmethod.EditorInfo.IME_ACTION_GO ||
                    actionId == android.view.inputmethod.EditorInfo.IME_ACTION_SEARCH ||
                    actionId == android.view.inputmethod.EditorInfo.IME_ACTION_SEND ||
                    actionId == android.view.inputmethod.EditorInfo.IME_ACTION_NEXT ||
                    actionId == android.view.inputmethod.EditorInfo.IME_NULL ||
                    ((event != null && ((event.getKeyCode() == android.view.KeyEvent.KEYCODE_ENTER || event.getKeyCode() == android.view.KeyEvent.KEYCODE_NUMPAD_ENTER))))
                )
            ) {
                closeImeAndFocusButton.run()
                return@setOnEditorActionListener true
            }
            false
        })

        `in`.setOnKeyListener({ v, keyCode, event ->
            if ((keyCode == android.view.KeyEvent.KEYCODE_ENTER || keyCode == android.view.KeyEvent.KEYCODE_NUMPAD_ENTER)) {
                if (event.getAction() == android.view.KeyEvent.ACTION_UP) {
                    closeImeAndFocusButton.run()
                }
                return@setOnKeyListener true
            }
            false
        })
    }
}
