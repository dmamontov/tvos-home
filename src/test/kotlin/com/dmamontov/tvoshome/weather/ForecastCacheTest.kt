package com.dmamontov.tvoshome

import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.ArrayList
import java.util.Calendar
import java.util.Date
import java.util.LinkedHashMap
import java.util.Locale
import java.util.Objects
import java.util.Random
import java.util.TimeZone

/** Synthetic forecasts. No provider, stored weather, network or real location is used. */
object ForecastCacheTest {
    const val HOUR: Long = 3600000L
    val NOW: Long = 1730611800000L // New York's repeated hour, 2024-11-03
    val RU: Locale = Locale.forLanguageTag("ru-RU")
    private var checks: Int = 0

    fun check(ok: Boolean, name: String) {
        if (!ok) throw AssertionError(name + " #" + checks)
        checks++
    }

    @Throws(Exception::class)
    fun sample(instant: Long, hours: Int, days: Int): String {
        val data = Weather.Data()
        data.place = "Тест \ud83c\udf0d /\t\"ночь\"\n\\"
        data.fetchedAt = instant
        data.temp = -37
        data.feels = -45
        data.wind = 21
        data.humidity = 74
        data.code = 73
        data.day = false
        for (i in 0 until hours) {
            val h = Weather.Hour()
            h.time = instant + (i - 5) * HOUR
            h.temp = i - 20
            h.day = i % 3 == 1
            h.code = i % 5
            data.hours.add(h)
        }
        val date = SimpleDateFormat("yyyy-MM-dd", Locale.US)
        date.setTimeZone(TimeZone.getTimeZone("UTC"))
        for (i in 0 until days) {
            val d = Weather.Day()
            d.date = date.format(Date(instant + (i - 2).toLong() * 24 * HOUR))
            d.code = 60 + i
            d.min = i - 16
            d.max = i + 19
            d.rain = if (i == 2) -1 else i * 5
            data.days.add(d)
        }
        return data.toJson().toString()
    }

    // Independently reproduce the original presentation, including its Calendar
    // and locale operations, without calling the optimized selection code.
    @Throws(Exception::class)
    fun original(text: String, now: Long, zone: TimeZone, locale: Locale, full: Boolean): Weather.Data {
        val d = Weather.Data.fromJson(JSONObject(text))
        val cal = Calendar.getInstance(zone)
        cal.setTimeInMillis(now)
        cal.set(Calendar.MINUTE, 0)
        cal.set(Calendar.SECOND, 0)
        cal.set(Calendar.MILLISECOND, 0)
        val start = cal.getTimeInMillis()
        val fmt = SimpleDateFormat(if (full) "HH" else "h a", locale)
        fmt.setTimeZone(zone)
        var kept = 0
        run({
            var i = 0
            while (i < d.hours.size && kept < 6) {
                val h = d.hours.get(i)
                if (h.time < start) {
                    ++i
                    continue
                }
                if (kept == 0) {
                    h.label = "Now"
                    h.temp = d.temp
                    h.code = d.code
                    h.day = d.day
                } else {
                    h.label = fmt.format(Date(h.time)).replace(" ", "").uppercase(locale)
                }
                d.hours.set(kept++, h)
                ++i
            }
        })
        while (d.hours.size > kept) d.hours.removeAt(d.hours.size - 1)
        val ymd = SimpleDateFormat("yyyy-MM-dd", Locale.US)
        ymd.setTimeZone(zone)
        val weekday = SimpleDateFormat("EEE", locale)
        weekday.setTimeZone(zone)
        val today = ymd.format(Date(now))
        kept = 0
        var i = 0
        while (i < d.days.size && kept < 5) {
            val day = d.days.get(i)
            if (day.date!!.compareTo(today) < 0) {
                ++i
                continue
            }
            day.label = if (kept == 0) "Today" else weekday.format(ymd.parse(day.date))
            d.days.set(kept++, day)
            ++i
        }
        while (d.days.size > kept) d.days.removeAt(d.days.size - 1)
        d.max = if (d.days.isEmpty()) d.temp else Math.max(d.temp, d.days.get(0).max)
        d.min = if (d.days.isEmpty()) d.temp else Math.min(d.temp, d.days.get(0).min)
        return d
    }

    fun day(a: Weather.Day, b: Weather.Day) {
        check(a.date == b.date && a.label == b.label, "day text")
        check(a.code == b.code && a.min == b.min && a.max == b.max && a.rain == b.rain, "daily reading")
    }

    fun compare(a: Weather.Data, b: Weather.Data?) {
        check(
            (
                b != null && a.place == b.place && a.source == b.source &&
                    a.windUnit == b.windUnit && a.fetchedAt == b.fetchedAt
                ),
            "header"
        )
        check(a.temp == b!!.temp && a.feels == b.feels && a.day == b.day && a.code == b.code, "current")
        check(a.humidity == b.humidity && a.wind == b.wind && a.max == b.max && a.min == b.min, "min/max")
        check(a.hours.size == b.hours.size && a.days.size == b.days.size, "counts")
        for (i in a.hours.indices) {
            val h = a.hours.get(i)
            val other = b.hours.get(i)
            check(h.time == other.time && h.label == other.label, "hour text")
            check(h.code == other.code && h.temp == other.temp && h.day == other.day, "hour data")
        }
        for (i in a.days.indices) day(a.days.get(i), b.days.get(i))
    }

    fun read(cache: ForecastCache, json: String?, now: Long, z: TimeZone, lang: Locale, full: Boolean): Weather.Data? {
        return cache.read(json, "c|met|auto", now, z, lang, full, "Now", "Today")
    }

    @Throws(Exception::class)
    fun changes(text: String) {
        val cache = ForecastCache()
        val z = TimeZone.getTimeZone("Asia/Kathmandu")
        val a = read(cache, text, NOW, z, RU, true)
        check(a != null && a == read(cache, String(text.toCharArray()), NOW + 60000, z.clone() as TimeZone, RU, true), "hit")
        var next = read(cache, text, NOW + HOUR, z, RU, true)
        check(next != a, "hour invalidation")
        compare(original(text, NOW, z, RU, true), a)
        compare(original(text, NOW + HOUR, z, RU, true), next)
        var prev = next
        next = read(cache, text, NOW + HOUR, z, Locale.US, true)
        check(prev != next, "locale")
        prev = next
        next = read(cache, text, NOW + HOUR, z, Locale.US, false)
        check(prev != next, "clock")
        prev = next
        next = cache.read(text, "c|other|auto", NOW + HOUR, z, Locale.US, false, "Now", "Today")
        check(prev != next, "settings")
        prev = next
        next = cache.read(text, "c|other|auto", NOW + HOUR, z, Locale.US, false, "Сейчас", "Сегодня")
        check(next != prev && next!!.hours.get(0).label == "Сейчас" && next.days.get(0).label == "Сегодня", "labels")
        val changed = JSONObject(text).put("temp", 99).toString()
        read(cache, text, NOW, z, RU, true)
        check(read(cache, changed, NOW, z, RU, true)!!.max == 99, "updated")
        check(read(cache, "{", NOW, z, RU, true) == null, "invalid cache")
        check(read(cache, null, NOW, z, RU, true) == null, "removed")
        prev = read(cache, text, NOW, z, RU, true)
        check(prev != a, "reset")
        check(read(cache, text, NOW, TimeZone.getTimeZone("UTC"), RU, true) != prev, "new timezone")
        val repeated = TimeZone.getTimeZone("America/New_York")
        prev = read(cache, text, NOW, repeated, RU, true)
        next = read(cache, text, NOW + HOUR, repeated, RU, true)
        check(prev != next, "second occurrence of 01:30")
        compare(original(text, NOW + HOUR, repeated, RU, true), next)
    }

    fun direct(json: String): Boolean {
        return ForecastCache.decode0(json, NOW, "2024-11-03", LongArray(55), arrayOfNulls<String>(8))
    }

    @Throws(Exception::class)
    fun modes(text: String) {
        val old = JSONObject(text)
        old.remove("feels")
        old.remove("source")
        old.remove("windUnit")
        old.getJSONArray("hours").getJSONObject(22).remove("day")
        old.getJSONArray("days").getJSONObject(7).remove("rain")
        val extra = JSONObject(text)
        extra.getJSONArray("hours").getJSONObject(23).put("extra", "unrecognized")
        for (raw in arrayOf<String>(old.toString(), extra.toString(), " " + text)) {
            val z = TimeZone.getTimeZone("UTC")
            compare(original(raw, NOW, z, RU, true), read(ForecastCache(), raw, NOW, z, RU, true))
            if (NativeCore.READY) check(!direct(raw), "legacy")
        }
        if (!NativeCore.READY) return
        check(direct(text) && direct(sample(NOW, 0, 0)), "native")
        check(!direct(text + "x") && !direct(String(CharArray(65537))), "bound")
        check(!ForecastCache.decode0(text, NOW, "2024-11-03", LongArray(54), arrayOfNulls<String>(8)), "buffer")
        check(!ForecastCache.decode0(text, NOW, "2024-11-03", LongArray(55), arrayOfNulls<String>(7)), "labels")
        check(ForecastDays.group0(LongArray(2), 1, IntArray(4)) < 0, "rows")
        var i = 0
        while (i < text.length) {
            check(!direct(text.substring(0, i)), "truncated")
            i += 13
        }
        for (bad in arrayOf<String?>("9223372036854775808", "-2147483649", "1.5", "01", "null", "true"))
            check(!direct(text.replace("\"temp\":-37", "\"temp\":" + bad)), "integer " + bad)
    }

    fun aggregate(tz: TimeZone, now: Long, n: Int, step: Int) {
        val days = ForecastDays(n, tz)
        val fmt = SimpleDateFormat("yyyy-MM-dd", Locale.US)
        fmt.setTimeZone(tz)
        val calendar = Calendar.getInstance(tz)
        val groups = LinkedHashMap<String, Weather.Day>()
        val gaps = LinkedHashMap<String, Int>()
        val random = Random(n.toLong())
        for (i in 0 until n) {
            val time = now + (if (i % 2 == 0) i else -i).toLong() * HOUR * step.toLong()
            val temp = random.nextInt()
            val code = if (i % 4 == 0) -1 else random.nextInt(100)
            days.add(time, temp, code)
            val key = fmt.format(Date(time))
            var d: Weather.Day? = groups.get(key)
            if (d == null) {
                d = Weather.Day()
                d.date = key
                d.code = 3
                d.min = temp
                d.max = d.min
                groups.put(key, d)
            }
            d.min = Math.min(d.min, temp)
            d.max = Math.max(d.max, temp)
            calendar.setTimeInMillis(time)
            val gap = Math.abs(calendar.get(Calendar.HOUR_OF_DAY) - 12)
            if (code != -1 && (!gaps.containsKey(key) || gap < gaps.get(key)!!)) {
                gaps.put(key, gap)
                d.code = code
            }
        }
        val actual = ArrayList<Weather.Day>()
        days.finish(actual)
        check(groups.size == actual.size, "MET day count")
        var i = 0
        for (d in groups.values) day(d, actual.get(i++))
    }

    @Throws(Exception::class)
    @JvmStatic
    fun main(args: Array<String>) {
        val device = args.size > 1
        check(NativeCore.READY == (args.size == 0 || args[0] != "fallback"), "mode")
        val text = sample(NOW, 26, 9)
        changes(text)
        modes(text)
        val utc = TimeZone.getTimeZone("UTC")
        val tie = ForecastDays(3, utc)
        val noon = NOW / (24 * HOUR) * 24 * HOUR + 12 * HOUR
        tie.add(noon - HOUR, 5, 71)
        tie.add(noon, 9, -1)
        tie.add(noon + HOUR, -2, 95)
        val result = ArrayList<Weather.Day>()
        tie.finish(result)
        check(
            (
                result.size == 1 && result.get(0).code == 71 && result.get(0).min == -2 &&
                    result.get(0).max == 9
                ),
            "equal noon distance"
        )
        for (name in arrayOf<String>("UTC", "Europe/Moscow", "America/New_York", "Asia/Kathmandu", "Asia/Kolkata", "Australia/Lord_Howe", "Pacific/Auckland")) {
            val z = TimeZone.getTimeZone(name)
            val cache = ForecastCache()
            aggregate(z, NOW, if (device) 19 else 200, 1)
            for (l in arrayOf<Locale>(RU, Locale.US, Locale.forLanguageTag("ar-SA"))) {
                for (full in booleanArrayOf(false, true)) {
                    for (k in -1 until (if (device) 1 else 12)) {
                        val time = NOW + k * (HOUR + 60000)
                        compare(original(text, time, z, l, full), read(cache, text, time, z, l, full))
                    }
                }
            }
        }
        aggregate(utc, NOW, 36, 24)
        aggregate(utc, NOW, 257, 1)
        aggregate(utc, 0, 3, 1)
        compare(
            original(sample(NOW, 0, 0), NOW, utc, RU, true),
            read(ForecastCache(), sample(NOW, 0, 0), NOW, utc, RU, true)
        )
        println("Forecast cache checks=" + checks + " native=" + NativeCore.READY)
    }
}
