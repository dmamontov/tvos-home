package com.dmamontov.tvoshome

import org.json.JSONArray
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Arrays
import java.util.Date
import java.util.Locale
import java.util.TimeZone

/** Compare the complete cached response, including future hours, with the provider adapters. */
object WeatherFeedTest {
    private var checks: Int = 0

    @Volatile private var sink: Weather.Data? = null
    private const val HOUR: Long = 3600000L
    const val MARCH: Long = 1710028800000L
    const val NOVEMBER: Long = 1730592000000L
    private fun check(valid: Boolean, detail: String) {
        ++checks
        if (!valid) throw AssertionError(detail)
    }

    private fun utc(pattern: String): SimpleDateFormat {
        val fmt = SimpleDateFormat(pattern, Locale.US)
        fmt.setTimeZone(TimeZone.getTimeZone("UTC"))
        return fmt
    }

    @Throws(Exception::class)
    private fun open(date: Long, zone: String?, n: Int, days: Int, rain: Boolean): String {
        val cur = JSONObject().put("apparent_temperature", -5.51).put("temperature_2m", -2.5)
            .put("weather_code", 63).put("is_day", 0).put("relative_humidity_2m", 90).put("wind_speed_10m", 7.5)
        var t = JSONArray()
        val temp = JSONArray()
        var code = JSONArray()
        val day = JSONArray()
        var iso = utc("yyyy-MM-dd'T'HH:mm")
        for (i in 0 until n) {
            t.put(iso.format(Date(date + i * HOUR)))
            temp.put(if (i % 2 == 0) i - 11.5 else i - 14.5009765625)
            code.put(i % 99)
            day.put(if (i % 24 < 6 || i % 24 >= 18) 0 else 1)
        }
        val h = JSONObject().put("is_day", day).put("temperature_2m", temp).put("weather_code", code).put("time", t)
        t = JSONArray()
        val hi = JSONArray()
        val lo = JSONArray()
        val wet = JSONArray()
        code = JSONArray()
        iso = utc("yyyy-MM-dd")
        for (i in 0 until days) {
            t.put(iso.format(Date(date + i.toLong() * 24 * HOUR)))
            hi.put(4.5 + i)
            lo.put(-6.50 + i)
            code.put(i + 11)
            wet.put(if (i % 2 == 0) JSONObject.NULL else i * 10)
        }
        val d = JSONObject().put("temperature_2m_min", lo).put("weather_code", code)
            .put("time", t).put("temperature_2m_max", hi)
        if (rain) d.put("precipitation_probability_max", wet)
        return JSONObject().put("timezone", zone).put("daily", d).put("current", cur).put("hourly", h)
            .put("unused", JSONArray("[true, null, {\"extra\":-1.2e4}]")).toString()
    }

    @Throws(Exception::class)
    private fun period(label: String): JSONObject {
        return JSONObject().put("summary", JSONObject().put("symbol_code", label))
    }

    @Throws(Exception::class)
    private fun met(date: Long, count: Int): String {
        val series = JSONArray()
        val fmt = utc("yyyy-MM-dd'T'HH:mm:ss'Z'")
        for (i in 0 until count) {
            val t = date + HOUR * (if (i < 32) i else 32 + (i - 32) * 6)
            val details = JSONObject().put("air_temperature", (i % 36) - 14.5)
                .put("cloud_area_fraction", 65.7)
            if (i % 5 != 2) details.put("wind_speed", 1.25).put("relative_humidity", 89.5)
            val entry = JSONObject().put("instant", JSONObject().put("details", details))
            if (i < 32 && i % 11 != 8)
                entry.put(
                    "next_1_hours",
                    if (i % 9 == 1)
                        JSONObject()
                    else
                        period(if (i % 2 == 0) "heavysnow_night" else "rainshowers_day")
                )
            if (i % 7 != 3) entry.put("next_6_hours", period(if (i % 2 == 0) "fair_polartwilight" else "fog"))
            series.put(JSONObject().put("data", entry).put("time", fmt.format(Date(t))))
        }
        return JSONObject().put("properties", JSONObject().put("timeseries", series)).toString()
    }

    @Throws(Exception::class)
    private fun wttr(date: Long, days: Int, extra: Boolean): String {
        val current = JSONObject().put("temp_C", "-4").put("temp_F", "25")
        if (extra)
            current.put("FeelsLikeC", "-6").put("FeelsLikeF", "21").put("windspeedMiles", "13")
                .put("windspeedKmph", "21").put("weatherCode", "176").put("humidity", "84")
        val list = JSONArray()
        val fmt = utc("yyyy-MM-dd")
        for (i in 0 until days) {
            val hours = JSONArray()
            for (k in 0..7) {
                val row = JSONObject().put("tempC", "" + (k - 4)).put("tempF", "" + (25 + 2 * k))
                    .put("time", "" + (k * 300))
                if (k % 3 != 0) row.put("weatherCode", if (k == 4) "392" else "248").put("chanceofrain", "" + (100 - k))
                hours.put(row)
            }
            list.put(
                JSONObject().put("hourly", hours).put("maxtempC", "3").put("maxtempF", "37")
                    .put("mintempC", "-4").put("mintempF", "25").put("date", fmt.format(Date(date + 24 * i.toLong() * HOUR)))
            )
        }
        val result = JSONObject().put("weather", list).put("current_condition", JSONArray().put(current))
        if (extra) result.put("nearest_area", JSONArray("[{\"areaName\":[{\"value\":\"Тест \\\"а\\\" / Дождь\"}]}]"))
        return result.toString()
    }

    @Throws(Exception::class)
    fun sample(source: Int): String {
        if (source == WeatherFeed.OPEN) return open(MARCH, "America/New_York", 24, 6, true)
        return if (source == WeatherFeed.MET) met(MARCH, 90) else wttr(MARCH, 3, true)
    }

    @Throws(Exception::class)
    private fun compare(raw: String, source: Int, f: Boolean, now: Long, supported: Boolean) {
        val context = source.toString() + "/" + TimeZone.getDefault().getID() + "/" + now + "/" + f + " len=" + raw.length
        val expected = WeatherFeed.original(raw, source, f, now)
        val probe = WeatherFeed.nativeData(raw, source, f, now)
        check((probe != null) == (NativeCore.READY && supported), "route " + context)
        val actual = WeatherFeed.read(raw, source, f, now)
        check(
            (
                actual!!.temp == expected.temp && actual.feels == expected.feels && actual.wind == expected.wind &&
                    actual.windUnit == expected.windUnit && actual.humidity == expected.humidity &&
                    actual.day == expected.day && actual.place == expected.place && actual.code == expected.code
                ),
            "current " + context
        )
        check(actual.hours.size == expected.hours.size && actual.days.size == expected.days.size, "length " + context)
        for (i in actual.hours.indices) {
            val a = actual.hours.get(i)
            val b = expected.hours.get(i)
            check(a.time == b.time && a.temp == b.temp && a.code == b.code && a.day == b.day, "hour " + i + " " + context)
        }
        for (i in actual.days.indices) {
            val a = actual.days.get(i)
            val b = expected.days.get(i)
            check(
                a.date == b.date && a.min == b.min && a.max == b.max && a.rain == b.rain && a.code == b.code,
                "day " + i + " " + context
            )
        }
        check(actual.toJson().toString() == expected.toJson().toString(), "cache " + context)
    }

    @Throws(Exception::class)
    fun run(raw: String, source: Int, n: Int, original: Boolean) {
        for (i in 0 until n)
            sink = if (original)
                WeatherFeed.original(raw, source, false, MARCH)
            else
                WeatherFeed.read(raw, source, false, MARCH)
    }

    @Throws(Exception::class)
    private fun bench(source: Int, raw: String) {
        val elapsed = Array<LongArray>(2, { LongArray(7) })
        for (pass in -3..6) {
            for (turn in 0..1) {
                val mode = (pass + turn + 4) % 2
                val start = System.nanoTime()
                run(raw, source, 1, mode == 0)
                if (pass >= 0) elapsed[mode][pass] = System.nanoTime() - start
            }
        }
        for (times in elapsed) Arrays.sort(times)
        println("weather=" + source + " chars=" + raw.length + " original_ns=" + elapsed[0][3] + " read_ns=" + elapsed[1][3])
    }

    @Throws(Exception::class)
    private fun places() {
        val place = ("{\"name\":\"Город 🌎\",\"latitude\":-33.87652,\"longitude\":151.03," + "\"country\":\"А\\u0431\",\"admin1\":\"Край\",\"ignored\":[false,{},null]}")
        val second = "{\"latitude\":0,\"longitude\":\"-1.234\",\"country\":\"JP\"}"
        for (count in 0..9) {
            val raw = StringBuilder("{\"results\":[")
            for (i in 0 until count) {
                if (i > 0) raw.append(',')
                raw.append(if (i % 2 == 0) place else second)
            }
            val json = raw.append("],\"generationtime_ms\":1e-3}").toString()
            if (NativeCore.READY)
                check(
                    WeatherFeed.places0(json, arrayOfNulls<String>(16), DoubleArray(16)) == (if (count <= 8) count else -1),
                    "place limit"
                )
            val expected = Weather.placesFallback(json)
            val actual = WeatherFeed.places(json)
            check(actual.size == expected.size, "place count")
            for (i in 0 until count) {
                val a = actual.get(i)
                val b = expected.get(i)
                check(
                    (
                        a.name == b.name && a.detail == b.detail &&
                            java.lang.Double.compare(a.lat, b.lat) == 0 && java.lang.Double.compare(a.lon, b.lon) == 0
                        ),
                    "place"
                )
            }
        }
        check(WeatherFeed.places("{}").isEmpty(), "places absent")
        if (NativeCore.READY) {
            for (broken in arrayOf<String?>("{}", "{\"results\":null}", "{\"results\":[" + place + ",{}]}", "{\"results\":[" + place + "]}x", "{\"results\":[" + second + "],\"results\":[]}")) {
                val names = arrayOfNulls<String>(16)
                check(
                    WeatherFeed.places0(broken, names, DoubleArray(16)) < 0 && names[0] == null,
                    "no partial results"
                )
            }
        }
    }

    @Throws(Exception::class)
    @JvmStatic
    fun main(args: Array<String>) {
        places()
        val brief = args.size > 1
        check(NativeCore.READY == (args.size == 0 || "fallback" != args[0]), "library")
        val old = TimeZone.getDefault()
        try {
            val zones = arrayOf<String>("America/New_York", "Asia/Kathmandu", "UTC", "Australia/Lord_Howe", "Europe/Moscow")
            for (z in 0 until (if (brief) 2 else zones.size)) {
                TimeZone.setDefault(TimeZone.getTimeZone(zones[z]))
                for (date in longArrayOf(MARCH, NOVEMBER)) {
                    val inputs = arrayOf<String>(open(date, zones[z], 24, 6, true), met(date, 90), wttr(date, 3, true))
                    for (s in 0..2) {
                        for (f in booleanArrayOf(false, true)) {
                            compare(inputs[s], s, f, date + (if (f) 6 * HOUR + 12345 else 0), true)
                            if (!brief)
                                for (offset in intArrayOf(-1, 1, 12, 23, 48, 72)) {
                                    compare(inputs[s], s, f, date + offset * HOUR, true)
                                }
                        }
                        check(WeatherFeed.nativeData(inputs[s].substring(0, inputs[s].length - 1), s, false, date) == null, "truncated")
                        check(WeatherFeed.nativeData(inputs[s] + "{}", s, true, date) == null, "trailing")
                    }
                }
            }
            TimeZone.setDefault(TimeZone.getTimeZone("UTC"))
            compare(open(MARCH, "UTC", 48, 10, false), 0, true, MARCH, true)
            compare(open(MARCH, "UTC", 49, 6, true), 0, false, MARCH, false)
            compare(open(MARCH, "UTC", 0, 11, true), 0, false, MARCH, false)
            val minimal = JSONObject(open(MARCH, null, 1, 1, false))
            val current = minimal.getJSONObject("current")
            current.remove("wind_speed_10m")
            current.remove("is_day")
            current.remove("relative_humidity_2m")
            compare(minimal.toString(), 0, false, MARCH, true)
            compare(minimal.toString().replace("-2.5", "-3.5000099999999996"), 0, true, MARCH, false)
            current.put("temperature_2m", "-3.5")
            compare(minimal.toString(), 0, false, MARCH, false)
            compare(wttr(MARCH, 1, false), 2, false, MARCH, true)
            compare(wttr(MARCH, 7, true), 2, true, MARCH, false)
            compare(met(MARCH, 1), 1, true, MARCH, true)
            if (!brief) {
                compare(met(MARCH, 256), 1, true, MARCH, true)
                compare(met(MARCH, 257), 1, false, MARCH, false)
                compare(met(MARCH, 4).replace("heavysnow_night", "снег"), 1, true, MARCH, false)
                compare(open(MARCH, "Asia/Kathmandu", 24, 6, true), 0, false, MARCH, true)
                compare(wttr(MARCH, 1, true).replace("Тест", "\\u0422ест"), 2, false, MARCH, true)
            }
            println("Weather checks=" + checks + " native=" + NativeCore.READY)
            if (brief && NativeCore.READY) for (i in 0..2) bench(i, sample(i))
        } finally
        {
            TimeZone.setDefault(old)
        }
    }
}
