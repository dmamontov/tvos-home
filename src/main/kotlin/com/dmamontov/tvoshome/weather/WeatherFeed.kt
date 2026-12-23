package com.dmamontov.tvoshome

import java.util.ArrayList
import java.util.Calendar
import java.util.Locale
import java.util.TimeZone

/** A single provider response. The compact array never outlives this decode. */
object WeatherFeed {
    const val OPEN: Int = 0
    const val MET: Int = 1
    const val WTTR: Int = 2
    private const val TRAILER: Int = 9
    private const val LABELS: Int = 11

    @JvmStatic private external fun read0(json: String, source: Int, f: Boolean, now: Long, labels: Array<String?>): LongArray?

    @JvmStatic external fun places0(json: String?, labels: Array<String?>, coordinates: DoubleArray): Int

    @Throws(Exception::class)
    fun places(json: String): List<Weather.Place> {
        if (!NativeCore.READY) return Weather.placesFallback(json)
        val labels = arrayOfNulls<String>(16)
        val coordinates = DoubleArray(16)
        val count = places0(json, labels, coordinates)
        if (count < 0) return Weather.placesFallback(json)
        val results = ArrayList<Weather.Place>(count)
        var i = 0
        while (i < 2 * count) {
            val place = Weather.Place()
            place.name = if (labels[i] == null) "" else labels[i]
            place.detail = if (labels[i + 1] == null) "" else labels[i + 1]
            place.lat = coordinates[i]
            place.lon = coordinates[i + 1]
            results.add(place)
            i += 2
        }
        return results
    }

    @Throws(Exception::class)
    fun read(json: String, source: Int, f: Boolean, now: Long): Weather.Data? {
        val data = nativeData(json, source, f, now)
        return if (data != null) data else original(json, source, f, now)
    }

    @Throws(Exception::class)
    fun original(json: String, source: Int, f: Boolean, now: Long): Weather.Data {
        if (source == MET) return Weather.metFallback(json, f, now)
        if (source == WTTR) return Weather.wttrFallback(json, f, now)
        return Weather.openFallback(json, f)
    }

    fun nativeData(json: String, source: Int, f: Boolean, now: Long): Weather.Data? {
        if (!NativeCore.READY) return null
        val labels = arrayOfNulls<String>(LABELS)
        val values = read0(json, source, f, now, labels)
        if (values == null) return null
        val tail = values.size - TRAILER
        val hours = values[tail + 6].toInt()
        val days = values[tail + 7].toInt()
        val samples = values[tail + 8].toInt()
        val data = Weather.Data(hours, if (source == MET) 12 else days)
        data.windUnit = if (f) "mph" else "km/h"
        data.temp = values[tail].toInt()
        data.feels = values[tail + 1].toInt()
        data.code = values[tail + 2].toInt()
        data.day = values[tail + 3] == 1L
        data.humidity = values[tail + 4].toInt()
        data.wind = values[tail + 5].toInt()
        val zone = if (source == OPEN)
            TimeZone.getTimeZone(if (labels[0] == null) "UTC" else labels[0])
        else
            TimeZone.getDefault()
        val local = if (source == MET) null else Calendar.getInstance(zone, Locale.US)
        var currentHour: Long = 0
        if (source == WTTR) {
            if (labels[0] != null) data.place = labels[0]
            local!!.setTimeInMillis(now)
            val hour = local.get(Calendar.HOUR_OF_DAY)
            data.day = hour >= 6 && hour < 18
            currentHour = Weather.localHourStart(local)
        }
        var p = 3 * samples
        run({
            var i = 0
            while (i < hours) {
                var t = if (source == MET) values[p] else wallTime(local, values[p])
                if (source == WTTR) {
                    if (t + 10800000L <= now) {
                        ++i
                        p += 4
                        continue
                    }
                    if (data.hours.isEmpty()) t = Math.max(t, currentHour)
                }
                val x = Weather.Hour()
                x.time = t
                x.temp = values[p + 1].toInt()
                x.code = values[p + 2].toInt()
                x.day = values[p + 3] == 1L
                data.hours.add(x)
                ++i
                p += 4
            }
        })
        var i = 0
        while (i < days) {
            val x = Weather.Day()
            x.date = labels[i + 1]
            x.code = values[p].toInt()
            x.max = values[p + 1].toInt()
            x.min = values[p + 2].toInt()
            x.rain = values[p + 3].toInt()
            data.days.add(x)
            ++i
            p += 4
        }
        if (samples > 0) ForecastDays.fromSamples(values, samples, zone, data.days)
        return data
    }

    // Let Android handle ambiguous and skipped local hours in the same
    // calendar used by SimpleDateFormat. No per-hour text, Date or formatter.
    private fun wallTime(calendar: Calendar?, stamp: Long): Long {
        val date = (stamp / 10000).toInt()
        val hhmm = (stamp % 10000).toInt()
        calendar!!.clear()
        calendar.set(date / 10000, date / 100 % 100 - 1, date % 100, hhmm / 100, hhmm % 100)
        return calendar.getTimeInMillis()
    }
}
