package com.dmamontov.tvoshome

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import android.text.TextPaint
import android.text.TextUtils
import com.dmamontov.tvoshome.ForecastLayout.Companion.CURRENT
import com.dmamontov.tvoshome.ForecastLayout.Companion.DAYS
import com.dmamontov.tvoshome.ForecastLayout.Companion.FOOTER
import com.dmamontov.tvoshome.ForecastLayout.Companion.GAP
import com.dmamontov.tvoshome.ForecastLayout.Companion.HEADING
import com.dmamontov.tvoshome.ForecastLayout.Companion.HOURLY
import com.dmamontov.tvoshome.ForecastLayout.Companion.HOURS
import com.dmamontov.tvoshome.ForecastLayout.Companion.PAD
import com.dmamontov.tvoshome.ForecastLayout.Companion.ROW
import com.dmamontov.tvoshome.ForecastLayout.Companion.THICKNESS
import com.dmamontov.tvoshome.ForecastLayout.Companion.TRACK_LEFT
import com.dmamontov.tvoshome.ForecastLayout.Companion.TRACK_RIGHT
import com.dmamontov.tvoshome.ForecastLayout.Companion.WIDTH
import com.dmamontov.tvoshome.ForecastLayout.Companion.color
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** Two glass panes drawn into the same small hardware layer during the reveal. */
class ForecastPanel(private val host: MainActivity, private val unit: Float) {
    private val current: MainActivity.LiquidGlass
    private val daily: MainActivity.LiquidGlass
    private val medium: Typeface
    private val semibold: Typeface
    private val light: Typeface = Typeface.create("sans-serif-light", Typeface.NORMAL)
    private val label: TextPaint = TextPaint(Paint.ANTI_ALIAS_FLAG or Paint.SUBPIXEL_TEXT_FLAG)
    private val ink: Paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    private val symbol: Paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val rect: RectF = RectF()
    private val path: Path = Path()

    private var data: Weather.Data? = null
    private lateinit var layout: ForecastLayout
    private var place: String? = null
    private var temperature: String? = null
    private var condition: String? = null
    private var humidity: String? = null
    private var wind: String? = null
    private var high: String? = null
    private var low: String? = null
    private var heading: String? = null
    private var footer: String? = null
    private var automatic: Boolean = false
    private val hours: Array<String?> = arrayOfNulls<String>(HOURS)
    private val hourTemps: Array<String?> = arrayOfNulls<String>(HOURS)
    private val days: Array<String?> = arrayOfNulls<String>(DAYS)
    private val minimum: Array<String?> = arrayOfNulls<String>(DAYS)
    private val maximum: Array<String?> = arrayOfNulls<String>(DAYS)
    private val chance: Array<String?> = arrayOfNulls<String>(DAYS)
    private val colors: Array<LinearGradient?> = arrayOfNulls<LinearGradient>(DAYS)

    init {
        medium = Ui.font(host, "medium")
        semibold = Ui.font(host, "semibold")
        current = glass()
        daily = glass()
        symbol.setStrokeCap(Paint.Cap.ROUND)
        symbol.setStrokeJoin(Paint.Join.ROUND)
        symbol.setStyle(Paint.Style.STROKE)
        label.setFontFeatureSettings("tnum")
    }

    private fun glass(): MainActivity.LiquidGlass {
        val g = MainActivity.LiquidGlass(
            25 * unit,
            -0x5de2e1df,
            host.glassSource,
            host.screenW,
            host.screenH,
            unit
        ).menuMaterial()
        g.lens = 4 * unit
        g.rimStrength = .58f
        return g
    }

    fun setData(d: Weather.Data?) {
        data = d
        val w = Math.round(WIDTH * unit)
        if (d == null) {
            current.setBounds(0, 0, w, Math.round(EMPTY_HEIGHT * unit))
            return
        }
        layout = ForecastLayout(d)
        current.setBounds(0, 0, w, Math.round(layout.upperHeight * unit))
        val lower = layout.upperHeight + GAP
        daily.setBounds(0, 0, w, Math.round((lower + layout.lowerHeight) * unit) - Math.round(lower * unit))
        // A little sky colour in the upper reflection. The wallpaper still provides the glass.
        current.glow.setShader(
            LinearGradient(
                w.toFloat(),
                0f,
                w * .78f,
                current.getBounds().height().toFloat(),
                intArrayOf(if (d.day) 0x633C96E5 else 0x57415F9D, if (d.day) 0x3024609A else 0x36173360, 0x190E1D32, 0x0CFFFFFF),
                floatArrayOf(0f, .43f, .82f, 1f),
                Shader.TileMode.CLAMP
            )
        )
        val locale = I18n.locale(host)
        automatic = !Weather.manual(host)
        place = if (d.place!!.isEmpty()) I18n.s(host, "My Location", "Konumum") else d.place
        temperature = Weather.degrees(d.temp)
        condition = Weather.describe(host, d.code, d.day)
        humidity = if (I18n.isTr(host)) "%" + d.humidity else d.humidity.toString() + "%"
        val speed = if (I18n.LANG_RU == I18n.getLang(host) && "km/h" == d.windUnit)
            "км/ч"
        else
            d.windUnit
        wind = d.wind.toString() + " " + speed
        high = Weather.degrees(d.max)
        low = Weather.degrees(d.min)
        heading = I18n.s(host, "5-DAY FORECAST", "5 GÜNLÜK TAHMİN")
        val `when` = SimpleDateFormat(if (Scenes.isClock24h(host)) "HH:mm" else "h:mm a", locale)
            .format(Date(d.fetchedAt))
        footer = Weather.sourceName(d.source) + "  ·  " + I18n.s(host, "Updated ", "Güncellendi ") + `when`
        for (i in 0 until layout.hours) {
            val h = d.hours.get(i)
            hours[i] = h.label
            hourTemps[i] = Weather.degrees(h.temp)
        }
        for (i in 0 until layout.days) {
            val day = d.days.get(i)
            val name = day.label
            days[i] = if (i > 0 && !name!!.isEmpty())
                name.substring(0, 1).uppercase(locale) + name.substring(1)
            else
                name
            val lo = if (i == 0) d.min else day.min
            val hi = if (i == 0) d.max else day.max
            minimum[i] = Weather.degrees(lo)
            maximum[i] = Weather.degrees(hi)
            chance[i] = if (day.rain >= 20) day.rain.toString() + "%" else null
            val a = layout.left(i)
            val b = layout.right(i)
            colors[i] = LinearGradient(
                a,
                0f,
                Math.max(a + 1, b),
                0f,
                layout.lowColor(i),
                layout.highColor(i),
                Shader.TileMode.CLAMP
            )
        }
    }

    fun description(): String {
        if (data == null)
            return if (Weather.refreshing())
                I18n.s(host, "Getting the weather…", "Hava durumu alınıyor…")
            else
                (
                I18n.s(host, "Weather unavailable", "Hava durumu alınamadı") + ". " +
                    I18n.s(host, "Press OK to retry", "Tekrar denemek için OK tuşuna basın")
                )
        val text = StringBuilder(place.orEmpty()).append(", ").append(temperature)
            .append(", ").append(condition).append(". ")
            .append(I18n.s(host, "Humidity ", "Nem ")).append(humidity).append(", ")
            .append(I18n.s(host, "Wind ", "Rüzgar ")).append(wind)
        if (layout.hours > 0) text.append(". ").append(I18n.s(host, "HOURLY FORECAST", "SAATLİK TAHMİN"))
        for (i in 0 until layout.hours) {
            val hour = data!!.hours.get(i)
            text.append(". ").append(hours[i]).append(", ").append(hourTemps[i])
                .append(", ").append(Weather.describe(host, hour.code, hour.day))
        }
        if (layout.days > 0) text.append(". ").append(heading)
        for (i in 0 until layout.days) {
            text.append(". ").append(days[i]).append(", ").append(Weather.describe(host, data!!.days.get(i).code, true))
                .append(", ").append(minimum[i]).append(", ").append(maximum[i])
            if (chance[i] != null) text.append(", ").append(chance[i])
        }
        return text.append(". ").append(footer).toString()
    }

    fun draw(c: Canvas, left: Int, top: Int) {
        current.drawAt(c, left, top)
        val lower = if (data == null) 0 else layout.upperHeight + GAP
        if (data != null && layout.days > 0) {
            val offset = Math.round(lower * unit)
            c.save()
            c.translate(0f, offset.toFloat())
            daily.drawAt(c, left, top + offset)
            c.restore()
        }
        c.save()
        c.scale(unit, unit)
        if (data == null) {
            empty(c)
        } else {
            conditions(c)
            if (layout.hours > 0) hourly(c)
            var bottom = layout.upperHeight
            if (layout.days > 0) {
                c.translate(0f, lower.toFloat())
                week(c)
                bottom = layout.lowerHeight
            }
            line(c, (bottom - FOOTER).toFloat())
            text(c, footer, WIDTH / 2f, bottom - 11.5f, 13f, medium, SECONDARY, Paint.Align.CENTER, (WIDTH - 2 * PAD).toFloat())
        }
        c.restore()
    }

    private fun conditions(c: Canvas) {
        val city = text(c, place, PAD.toFloat(), 35f, 21f, semibold, WHITE, Paint.Align.LEFT, (WIDTH - 118).toFloat())
        if (automatic) location(c, PAD.toFloat() + city + 6f, 22f)
        // The minus sign has much wider side bearings than the digits.
        text(c, temperature, (PAD - (if (data!!.temp < 0) 5 else 2)).toFloat(), 89f, 61f, light, WHITE, Paint.Align.LEFT, 179f)
        icon(c, data!!.code, data!!.day, END - 21, 34f, 49f)
        text(c, condition, END, 81f, 17.5f, medium, WHITE, Paint.Align.RIGHT, 176f)

        droplet(c, (PAD + 6).toFloat(), 106f)
        val width = text(c, humidity, (PAD + 18).toFloat(), 111f, 14f, medium, SECONDARY, Paint.Align.LEFT, 48f)
        val x = PAD.toFloat() + 18f + width + 17f
        breeze(c, x, 106f)
        text(c, wind, x + 23, 111f, 14f, medium, SECONDARY, Paint.Align.LEFT, 92f)
        val lowWidth = text(c, low, END, 111f, 14.5f, medium, SECONDARY, Paint.Align.RIGHT, 59f)
        val down = END - lowWidth - 10f
        arrow(c, down, 106f, 1)
        val highWidth = text(c, high, down - 19, 111f, 14.5f, medium, WHITE, Paint.Align.RIGHT, 59f)
        arrow(c, down - 29f - highWidth, 106f, -1)
    }

    private fun hourly(c: Canvas) {
        line(c, CURRENT.toFloat())
        val space = (WIDTH - 2f * PAD) / layout.hours - 4
        for (i in 0 until layout.hours) {
            val h = data!!.hours.get(i)
            val x = layout.hourCenter(i)
            text(
                c, hours[i], x, (CURRENT + 18).toFloat(), 13.5f, if (i == 0) semibold else medium,
                if (i == 0) WHITE else SECONDARY, Paint.Align.CENTER, space
            )
            icon(c, h.code, h.day, x, (CURRENT + 36).toFloat(), 25f)
            text(c, hourTemps[i], x, (CURRENT + 61).toFloat(), 15.5f, medium, WHITE, Paint.Align.CENTER, space)
        }
    }

    private fun week(c: Canvas) {
        calendar(c, PAD.toFloat(), 12f)
        text(c, heading, (PAD + 21).toFloat(), 24f, 13f, semibold, SECONDARY, Paint.Align.LEFT, (WIDTH - 2 * PAD - 21).toFloat())
        for (i in 0 until layout.days) {
            val day = data!!.days.get(i)
            val top = (HEADING + ROW * i).toFloat()
            val cy = top + ROW * .5f
            line(c, top)
            text(
                c, days[i], PAD.toFloat(), cy + 5.5f, 16f, if (i == 0) semibold else medium,
                WHITE, Paint.Align.LEFT, 80f
            )
            if (chance[i] == null) {
                icon(c, day.code, true, 119f, cy, 25f)
            } else {
                icon(c, day.code, true, 119f, cy - 6.5f, 20f)
                text(c, chance[i], 119f, cy + 15, 12f, semibold, -0x8d2a01, Paint.Align.CENTER, 38f)
            }
            text(c, minimum[i], TRACK_LEFT - 10, cy + 5.5f, 16f, medium, MUTED, Paint.Align.RIGHT, 46f)
            text(c, maximum[i], END, cy + 5.5f, 16f, medium, WHITE, Paint.Align.RIGHT, 43f)
            range(c, cy, i)
        }
    }

    private fun range(c: Canvas, y: Float, i: Int) {
        val radius = THICKNESS * .5f
        ink.setColor(0x29FFFFFF)
        c.drawRoundRect(TRACK_LEFT, y - radius, TRACK_RIGHT, y + radius, radius, radius, ink)
        ink.setColor(WHITE)
        ink.setShader(colors[i])
        c.drawRoundRect(
            layout.left(i) - radius,
            y - radius,
            layout.right(i) + radius,
            y + radius,
            radius,
            radius,
            ink
        )
        ink.setShader(null)
        if (i == 0) {
            val x = layout.current()
            ink.setColor(-0xe1dbd0)
            c.drawCircle(x, y, 4.5f, ink)
            ink.setColor(WHITE)
            c.drawCircle(x, y, 2.8f, ink)
        }
    }

    private fun empty(c: Canvas) {
        val loading = Weather.refreshing()
        icon(c, 3, true, WIDTH / 2f, (if (loading) 51 else 41).toFloat(), 46f)
        val message = if (loading)
            I18n.s(host, "Getting the weather…", "Hava durumu alınıyor…")
        else
            I18n.s(host, "Weather unavailable", "Hava durumu alınamadı")
        text(c, message, WIDTH / 2f, (if (loading) 96 else 84).toFloat(), 18f, semibold, WHITE, Paint.Align.CENTER, (WIDTH - 40).toFloat())
        if (!loading)
            text(
                c, I18n.s(host, "Press OK to retry", "Tekrar denemek için OK tuşuna basın"),
                WIDTH / 2f, 109f, 14f, medium, SECONDARY, Paint.Align.CENTER, (WIDTH - 40).toFloat()
            )
    }

    private fun text(
        c: Canvas,
        value: String?,
        x: Float,
        y: Float,
        size: Float,
        face: Typeface,
        color: Int,
        align: Paint.Align,
        available: Float
    ): Float {
        var value = value
        label.setTypeface(face)
        label.setTextSize(size)
        label.setTextAlign(align)
        label.setColor(color)
        label.setLetterSpacing(if (size > 40) -.055f else if (size >= 16) -.022f else 0f)
        var width = label.measureText(value)
        if (width > available) {
            label.setTextSize(size * Math.max(.80f, available / width))
            value = TextUtils.ellipsize(value, label, available, TextUtils.TruncateAt.END).toString()
            width = label.measureText(value)
        }
        c.drawText(value!!, x, y, label)
        return width
    }

    private fun icon(c: Canvas, code: Int, day: Boolean, x: Float, y: Float, size: Float) {
        val b = WeatherIcons.get(code, day, Math.max(1, Math.round(size * unit)))
        val r = size * .5f
        rect.set(x - r, y - r, x + r, y + r)
        ink.setColor(WHITE)
        c.drawBitmap(b!!, null, rect, ink)
    }

    private fun line(c: Canvas, y: Float) {
        ink.setColor(0x35FFFFFF)
        ink.setStrokeWidth(Math.max(1f / unit, .55f))
        val pixel = (Math.round(y * unit) + .5f) / unit
        c.drawLine(PAD.toFloat(), pixel, END, pixel, ink)
    }

    private fun location(c: Canvas, x: Float, y: Float) {
        path.rewind()
        path.moveTo(x, y + 6)
        path.lineTo(x + 13, y)
        path.lineTo(x + 7, y + 13)
        path.lineTo(x + 6, y + 7)
        path.close()
        ink.setColor(SECONDARY)
        c.drawPath(path, ink)
    }

    private fun calendar(c: Canvas, x: Float, y: Float) {
        symbol.setColor(MUTED)
        symbol.setStrokeWidth(1.3f)
        c.drawRoundRect(x, y, x + 14, y + 13, 2.7f, 2.7f, symbol)
        c.drawLine(x, y + 4, x + 14, y + 4, symbol)
        c.drawLine(x + 4, y - 1, x + 4, y + 1, symbol)
        c.drawLine(x + 10, y - 1, x + 10, y + 1, symbol)
        ink.setColor(MUTED)
        for (i in 0..5)
            c.drawCircle(x + 3.5f + 3.5f * (i % 3), y + 7f + (3 * (i / 3)).toFloat(), .8f, ink)
    }

    private fun droplet(c: Canvas, x: Float, y: Float) {
        path.rewind()
        path.moveTo(x, y - 7)
        path.cubicTo(x - 1, y - 5, x - 5, y - 2, x - 5, y + 1.5f)
        path.cubicTo(x - 5, y + 8.5f, x + 5, y + 8.5f, x + 5, y + 1.5f)
        path.cubicTo(x + 5, y - 2, x + 1, y - 5, x, y - 7)
        path.close()
        ink.setColor(SECONDARY)
        c.drawPath(path, ink)
    }

    private fun breeze(c: Canvas, x: Float, y: Float) {
        symbol.setStrokeWidth(1.55f)
        symbol.setColor(SECONDARY)
        path.rewind()
        path.moveTo(x + 1, y - 3)
        path.lineTo(x + 7, y - 3)
        path.cubicTo(x + 11, y - 3, x + 10, y - 9, x + 6, y - 6)
        path.moveTo(x, y + .5f)
        path.lineTo(x + 14, y + .5f)
        path.cubicTo(x + 19, y + .5f, x + 17, y - 7, x + 13, y - 4)
        path.moveTo(x + 3, y + 4)
        path.lineTo(x + 10, y + 4)
        path.cubicTo(x + 14, y + 4, x + 12.5f, y + 10, x + 9, y + 7)
        c.drawPath(path, symbol)
    }

    private fun arrow(c: Canvas, x: Float, y: Float, dir: Int) {
        symbol.setColor(if (dir > 0) SECONDARY else WHITE)
        symbol.setStrokeWidth(1.65f)
        c.drawLine(x, y - 5.5f * dir, x, y + 5.5f * dir, symbol)
        path.rewind()
        path.moveTo(x - 4, y + 1.5f * dir)
        path.lineTo(x, y + 5.5f * dir)
        path.lineTo(x + 4, y + 1.5f * dir)
        c.drawPath(path, symbol)
    }

    companion object {
        private val END: Float = (WIDTH - PAD).toFloat()
        private val WHITE: Int = -0x1
        private val SECONDARY: Int = -0x29000001
        private val MUTED: Int = -0x44000001
        private const val EMPTY_HEIGHT: Int = 138
    }
}
