package com.dmamontov.tvoshome

import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.LinkedHashMap
import java.util.Locale
import java.util.TimeZone

/** One MET Norway response. Android supplies the applicable zone offset at
 * each instant, including transitions within a day. Native grouping leaves
 * the date strings to Android, once per selected day. */
class ForecastDays private constructor(private val rows: LongArray?, private val zone: TimeZone) {
    private val date: SimpleDateFormat = SimpleDateFormat("yyyy-MM-dd", Locale.US)
    private val stamp: Date = Date(0)
    private var count: Int = 0
    private var calendar: Calendar? = null
    private var days: LinkedHashMap<String, Weather.Day>? = null
    private var gaps: LinkedHashMap<String, Int>? = null

    constructor(size: Int, zone: TimeZone) : this(if (NativeCore.READY && size > 0 && size <= LIMIT) LongArray(3 * size) else null, zone) {}

    init {
        date.setTimeZone(zone)
    }

    fun add(time: Long, temp: Int, symbol: Int) {
        if (rows == null) {
            addFallback(time, temp, symbol)
            return
        }
        val p = count++ * 3
        rows[p] = time
        rows[p + 1] = zone.getOffset(time).toLong()
        rows[p + 2] = (temp.toLong() shl 32) or ((symbol.toLong() and 0xffffffffL))
    }

    fun finish(dest: MutableList<Weather.Day>) {
        if (rows != null) {
            val result = IntArray(4 * Math.min(32, count))
            val groups = group0(rows, count, result)
            if (groups >= 0) {
                var p = 0
                while (p < groups * 4) {
                    val day = Weather.Day()
                    stamp.setTime(rows[result[p] * 3])
                    day.date = date.format(stamp)
                    day.min = result[p + 1]
                    day.max = result[p + 2]
                    day.code = result[p + 3]
                    dest.add(day)
                    p += 4
                }
                return
            }
            var i = 0
            while (i < count * 3) {
                addFallback(rows[i], (rows[i + 2] shr 32).toInt(), rows[i + 2].toInt())
                i += 3
            }
        }
        if (days != null) dest.addAll(days!!.values)
    }

    private fun addFallback(time: Long, temp: Int, symbol: Int) {
        if (days == null) {
            days = LinkedHashMap<String, Weather.Day>()
            gaps = LinkedHashMap<String, Int>()
            calendar = Calendar.getInstance(zone)
        }
        stamp.setTime(time)
        val key = date.format(stamp)
        var day: Weather.Day? = days!!.get(key)
        if (day == null) {
            day = Weather.Day()
            day.date = key
            day.max = temp
            day.min = day.max
            day.code = 3
            days!!.put(key, day)
        }
        day.max = Math.max(day.max, temp)
        day.min = Math.min(day.min, temp)
        if (symbol < 0) return
        calendar!!.setTimeInMillis(time)
        val gap = Math.abs(calendar!!.get(Calendar.HOUR_OF_DAY) - 12)
        val best = gaps!!.get(key)
        if (best == null || gap < best) {
            gaps!!.put(key, gap)
            day.code = symbol
        }
    }

    companion object {
        private const val LIMIT: Int = 256
        fun fromSamples(buffer: LongArray, count: Int, zone: TimeZone, dest: MutableList<Weather.Day>) {
            var i = 0
            while (i < count * 3) {
                buffer[i + 1] = zone.getOffset(buffer[i]).toLong()
                i += 3
            }
            val days = ForecastDays(buffer, zone)
            days.count = count
            days.finish(dest)
        }

        @JvmStatic external fun group0(rows: LongArray?, count: Int, result: IntArray): Int
    }
}
