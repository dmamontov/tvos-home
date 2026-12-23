package com.dmamontov.tvoshome

import com.dmamontov.tvoshome.ForecastLayout.Companion.DAYS
import com.dmamontov.tvoshome.ForecastLayout.Companion.HOURS
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale
import java.util.TimeZone
/** UI-thread snapshot owned by a single Home screen. A published forecast
 * is read-only. An update builds a separate object for views still drawing. */
class ForecastCache {
    private var raw: String? = null
    private var key: String? = null
    private var nowLabel: String? = null
    private var todayLabel: String? = null
    private var clock24: Boolean = false
    private var localHour: Long = 0
    private var offset: Int = 0
    private var zone: TimeZone? = null
    private var locale: Locale? = null
    private var visible: Weather.Data? = null

    fun clear() {
        todayLabel = null
        nowLabel = todayLabel
        key = nowLabel
        raw = key
        visible = null
        zone = null
        locale = null
    }

    fun read(
        json: String?,
        settings: String,
        now: Long,
        tz: TimeZone,
        language: Locale,
        full: Boolean,
        nowText: String,
        todayText: String
    ): Weather.Data? {
        if (json == null) {
            clear()
            return null
        }
        val shift = tz.getOffset(now)
        val hour = Math.floorDiv(now + shift, 3600000L)
        if ((
            visible != null && hour == localHour && shift == offset && clock24 == full &&
                json == raw && settings == key && language == locale &&
                nowText == nowLabel && todayText == todayLabel && tz == zone
            )
        ) {
            return visible
        }
        try {
            // Preserve Android's interpretation of repeated/skipped hours at DST
            // transitions, and its locale-specific digits, casing and weekday forms.
            val cal = Calendar.getInstance(tz)
            cal.setTimeInMillis(now)
            cal.set(Calendar.MINUTE, 0)
            cal.set(Calendar.SECOND, 0)
            cal.set(Calendar.MILLISECOND, 0)
            val ymd = SimpleDateFormat("yyyy-MM-dd", Locale.US)
            ymd.setTimeZone(tz)
            val stamp = Date(now)
            val next = decode(json, cal.getTimeInMillis(), ymd.format(stamp))
            if (!next.hours.isEmpty()) next.hours.get(0).label = nowText
            if (next.hours.size > 1) {
                val format = SimpleDateFormat(if (full) "HH" else "h a", language)
                format.setTimeZone(tz)
                for (i in 1 until next.hours.size) {
                    val h = next.hours.get(i)
                    stamp.setTime(h.time)
                    h.label = format.format(stamp).replace(" ", "").uppercase(language)
                }
            }
            if (!next.days.isEmpty()) next.days.get(0).label = todayText
            if (next.days.size > 1) {
                val format = SimpleDateFormat("EEE", language)
                format.setTimeZone(tz)
                for (i in 1 until next.days.size) {
                    val day = next.days.get(i)
                    day.label = format.format(ymd.parse(day.date))
                }
            }
            raw = json
            key = settings
            localHour = hour
            offset = shift
            zone = tz.clone() as TimeZone
            locale = language
            nowLabel = nowText
            todayLabel = todayText
            clock24 = full
            visible = next
            return next
        } catch (invalid: Exception) {
            clear()
            return null
        }
    }

    companion object {

        // Header, then four values for each hour and each day. The C++ reader
        // requires exact array dimensions and validates the entire file first.
        const val HEADER: Int = 11

        @JvmStatic external fun decode0(json: String?, since: Long, today: String, values: LongArray, labels: Array<String?>): Boolean

        @JvmStatic external fun encode0(values: LongArray, labels: Array<String?>): String?

        @Throws(Exception::class)
        fun encode(d: Weather.Data): String? {
            val text = nativeText(d)
            return if (text != null) text else d.toJson().toString()
        }

        // Same header as decode0. Keep every row, including hours outside the
        // current display window. Android owns the final SharedPreferences write.
        fun nativeText(d: Weather.Data): String? {
            val hours = d.hours.size
            val days = d.days.size
            if (!NativeCore.READY || hours > 48 || days > 32) return null
            val labels = arrayOfNulls<String>(3 + days)
            labels[0] = d.place
            labels[1] = d.source
            labels[2] = d.windUnit
            val v = LongArray(HEADER + 4 * (hours + days))
            v[0] = d.fetchedAt
            v[1] = d.temp.toLong()
            v[2] = d.feels.toLong()
            v[3] = d.code.toLong()
            v[4] = d.humidity.toLong()
            v[5] = d.wind.toLong()
            v[6] = (if (d.day) 1 else 0).toLong()
            v[9] = hours.toLong()
            v[10] = days.toLong()
            var p = HEADER
            for (i in 0 until hours) {
                val h = d.hours.get(i)
                v[p++] = h.time
                v[p++] = h.temp.toLong()
                v[p++] = h.code.toLong()
                v[p++] = (if (h.day) 1 else 0).toLong()
            }
            for (i in 0 until days) {
                val day = d.days.get(i)
                labels[3 + i] = day.date
                v[p++] = day.code.toLong()
                v[p++] = day.max.toLong()
                v[p++] = day.min.toLong()
                v[p++] = day.rain.toLong()
            }
            return encode0(v, labels)
        }

        @Throws(Exception::class)
        fun decode(json: String?, since: Long, today: String): Weather.Data {
            if (NativeCore.READY) {
                val values = LongArray(HEADER + 4 * (HOURS + DAYS))
                val labels = arrayOfNulls<String>(3 + DAYS)
                if (decode0(json, since, today, values, labels)) return unpack(values, labels)
            }
            return select(Weather.Data.fromJson(JSONObject(json)), since, today)
        }

        private fun unpack(v: LongArray, labels: Array<String?>): Weather.Data {
            val d = Weather.Data(HOURS, DAYS)
            d.place = labels[0]
            d.source = labels[1]!!
            d.windUnit = labels[2]!!
            d.fetchedAt = v[0]
            d.temp = v[1].toInt()
            d.feels = v[2].toInt()
            d.code = v[3].toInt()
            d.humidity = v[4].toInt()
            d.wind = v[5].toInt()
            d.day = v[6] != 0L
            d.max = v[7].toInt()
            d.min = v[8].toInt()
            for (i in 0 until v[9].toInt()) {
                val p = HEADER + i * 4
                val h = Weather.Hour()
                h.time = v[p]
                h.temp = v[p + 1].toInt()
                h.code = v[p + 2].toInt()
                h.day = v[p + 3] != 0L
                d.hours.add(h)
            }
            for (i in 0 until v[10].toInt()) {
                val p = HEADER + (HOURS + i) * 4
                val day = Weather.Day()
                day.date = labels[3 + i]
                day.code = v[p].toInt()
                day.max = v[p + 1].toInt()
                day.min = v[p + 2].toInt()
                day.rain = v[p + 3].toInt()
                d.days.add(day)
            }
            return d
        }

        fun select(d: Weather.Data, since: Long, today: String): Weather.Data {
            var kept = 0
            run({
                var i = 0
                while (i < d.hours.size && kept < HOURS) {
                    val h = d.hours.get(i)
                    if (h.time < since) {
                        ++i
                        continue
                    }
                    if (kept == 0) {
                        h.temp = d.temp
                        h.code = d.code
                        h.day = d.day
                    }
                    d.hours.set(kept++, h)
                    ++i
                }
            })
            while (d.hours.size > kept) d.hours.removeAt(d.hours.size - 1)
            kept = 0
            var i = 0
            while (i < d.days.size && kept < DAYS) {
                val x = d.days.get(i)
                if (x.date!!.compareTo(today) >= 0) d.days.set(kept++, x)
                ++i
            }
            while (d.days.size > kept) d.days.removeAt(d.days.size - 1)
            d.max = if (d.days.isEmpty()) d.temp else Math.max(d.days.get(0).max, d.temp)
            d.min = if (d.days.isEmpty()) d.temp else Math.min(d.days.get(0).min, d.temp)
            return d
        }
    }
}
