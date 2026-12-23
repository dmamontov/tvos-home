package com.dmamontov.tvoshome

import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.ColorMatrixColorFilter
import android.graphics.drawable.BitmapDrawable
import android.view.Gravity
import android.widget.TextView

/** The clock stays anchored at the trailing edge while the weather pill fits its reading. */
class WeatherButton(host: MainActivity, private val height: Int, textSize: Float, onStatusFocus: Runnable?) : TextView(host) {
    private var symbol: BitmapDrawable? = null
    private var code: Int = 0
    private var day: Boolean = false

    override fun getAccessibilityClassName(): CharSequence {
        return android.widget.Button::class.java.getName()
    }

    init {
        setGravity(Gravity.CENTER)
        setSingleLine(true)
        setIncludeFontPadding(false)
        setTextDirection(android.view.View.TEXT_DIRECTION_LTR)
        Ui.type(this, "medium", textSize)
        setTextColor(Color.WHITE)
        // Weather artwork has its own transparent rim, whereas digits sit
        // close to the text bounds. Use the visible edges for the insets.
        setPadding(host.dp(7f), 0, host.dp(11f), 0)
        setCompoundDrawablePadding(host.dp(3f))
        val glass = host.statusGlass(height)
        setBackground(glass)
        setFocusable(true)
        setOnClickListener({ v -> host.showWeather() })
        setOnLongClickListener({ v ->
            host.showWeather()
            true
        })
        setOnFocusChangeListener({ v, focused ->
            glass.setLit(focused)
            glass.setRimStrength(if (focused) 1.5f else 0.48f)
            setTextColor(if (focused) Ui.INK else Color.WHITE)
            if (symbol != null) symbol!!.setColorFilter(if (focused) INK else null)
            if (onStatusFocus != null) onStatusFocus.run()
            val scale = if (focused) 1.08f else 1f
            animate().scaleX(scale).scaleY(scale).setDuration(180).setInterpolator(MainActivity.LIFT).start()
            invalidate()
        })
    }

    fun setWeather(data: Weather.Data?) {
        val reading = if (data == null) "—" else Weather.degrees(data.temp)
        if (reading.contentEquals(getText()) && (data == null || (code == data.code && day == data.day))) return

        val title = I18n.s(getContext(), "Weather Forecast", "Hava Tahmini")
        val image: Bitmap?
        if (data == null) {
            image = Glyphs.get("cloud", Math.round(height * .67f), Color.WHITE)
            setContentDescription(title)
        } else {
            code = data.code
            day = data.day
            setContentDescription(title + ", " + reading + ", " + Weather.describe(getContext(), code, day))
            // The crescent fills less of its canvas than the sun or rain.
            val scale = if (code == 0 && !day) .76f else if (code == 3) .70f else .64f
            image = WeatherIcons.get(code, day, Math.round(height * scale))
        }
        symbol = BitmapDrawable(getResources(), image)
        symbol!!.setBounds(0, 0, image!!.getWidth(), image.getHeight())
        symbol!!.setColorFilter(if (isFocused()) INK else null)
        setCompoundDrawables(symbol, null, null, null)
        setText(reading)
    }

    companion object {

        // Keep the layers of the weather symbol distinct on the white focus surface.
        private val INK: ColorMatrixColorFilter = ColorMatrixColorFilter(floatArrayOf(.26f, 0f, 0f, 0f, 0f, 0f, .31f, 0f, 0f, 0f, 0f, 0f, .40f, 0f, 0f, 0f, 0f, 0f, 1f, 0f))
    }
}
