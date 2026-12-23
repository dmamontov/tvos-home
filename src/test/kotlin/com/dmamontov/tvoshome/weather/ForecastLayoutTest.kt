package com.dmamontov.tvoshome

import com.dmamontov.tvoshome.ForecastLayout.Companion.CURRENT
import com.dmamontov.tvoshome.ForecastLayout.Companion.DAYS
import com.dmamontov.tvoshome.ForecastLayout.Companion.FOOTER
import com.dmamontov.tvoshome.ForecastLayout.Companion.GAP
import com.dmamontov.tvoshome.ForecastLayout.Companion.HEADING
import com.dmamontov.tvoshome.ForecastLayout.Companion.HEIGHT
import com.dmamontov.tvoshome.ForecastLayout.Companion.HOURLY
import com.dmamontov.tvoshome.ForecastLayout.Companion.HOURS
import com.dmamontov.tvoshome.ForecastLayout.Companion.PAD
import com.dmamontov.tvoshome.ForecastLayout.Companion.ROW
import com.dmamontov.tvoshome.ForecastLayout.Companion.SCALE
import com.dmamontov.tvoshome.ForecastLayout.Companion.THICKNESS
import com.dmamontov.tvoshome.ForecastLayout.Companion.TRACK_LEFT
import com.dmamontov.tvoshome.ForecastLayout.Companion.TRACK_RIGHT
import com.dmamontov.tvoshome.ForecastLayout.Companion.WIDTH
import com.dmamontov.tvoshome.ForecastLayout.Companion.color

/** Run against the compiled app classes. No Android context or network is needed. */
object ForecastLayoutTest {
    private fun check(valid: Boolean, message: String) {
        if (!valid) throw AssertionError(message)
    }

    private fun day(lo: Int, hi: Int): Weather.Day {
        val d = Weather.Day()
        d.min = lo
        d.max = hi
        return d
    }

    @JvmStatic fun main(args: Array<String>) {
        for (h in 0..HOURS + 1) {
            for (d in 0..DAYS + 1) {
                val data = Weather.Data()
                for (i in 0 until h) data.hours.add(Weather.Hour())
                for (i in 0 until d) data.days.add(day(-15 + i, -10 + i))
                val f = ForecastLayout(data)
                check(f.hours == Math.min(h, HOURS) && f.days == Math.min(d, DAYS), "visible count")
                val height = f.upperHeight + (if (d == 0) 0 else GAP + f.lowerHeight)
                check(height <= HEIGHT && (d > 0) == (f.lowerHeight > 0), "partial forecast")
                check(
                    (
                        height == (
                            CURRENT + (if (h == 0) 0 else HOURLY) + FOOTER +
                                (if (d == 0) 0 else GAP + HEADING + f.days * ROW)
                            )
                        ),
                    "footer"
                )
                for (i in 0 until f.hours) {
                    val x = f.hourCenter(i)
                    check(x > PAD && x < WIDTH - PAD, "hour outside glass")
                    check(Math.abs(x + f.hourCenter(f.hours - 1 - i) - WIDTH) < .001f, "hour centering")
                }
            }
        }
        for (temp in -40..110) {
            val data = Weather.Data()
            data.temp = temp
            data.days.add(day(temp, temp))
            val flat = ForecastLayout(data)
            check(flat.position(temp) == (TRACK_RIGHT + TRACK_LEFT) / 2f, "constant temperature")
            data.days.add(day(-15, 25))
            val f = ForecastLayout(data)
            var previous = TRACK_LEFT
            for (i in f.min..f.max) {
                val x = f.position(i)
                check(
                    (
                        x >= previous && x - THICKNESS / 2 >= TRACK_LEFT &&
                            x + THICKNESS / 2 <= TRACK_RIGHT
                        ),
                    "track cap or ordering"
                )
                previous = x
            }
            if (temp % 5 == 0)
                check(color(temp, false) == color(32 + temp * 9 / 5, true), "units")
        }
        check(color(-12, false) != color(-6, false), "winter gradients")
        check(HOURS == 6 && DAYS == 5, "full forecast retained")
        for (screen in intArrayOf(1280, 1920, 3840)) {
            val unit = screen / 960f
            val w = Math.round(WIDTH.toFloat() * unit * SCALE)
            val h = Math.round(HEIGHT.toFloat() * unit * SCALE)
            if (screen == 1920) check(w == 656 && h == 764, "Mi TV forecast size")
            val dock = TvGrid.forColumns(screen, unit, 8)
            val dockTop = (
                screen * 9 / 16 - Math.round(dock!!.tile * .6f) - 2 * dock.padY -
                    Math.round(8 * unit) - Math.round(23 * unit) - Math.round(2 * unit)
                )
            val bottom = Math.round(TvGrid.PANEL_TOP * unit) + h
            check(dockTop - bottom >= Math.round(GAP * unit), "clearance above eight-app dock")
        }
        println("Forecast OK: partial hours/days, temperature ranges, units, winter colours, Mi TV size")
    }
}
