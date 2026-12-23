// Ported to Kotlin and modified by dmamontov for tvOS Home.
package com.dmamontov.tvoshome

import android.content.Context
import android.content.SharedPreferences
import android.os.Handler
import android.os.Looper
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.text.SimpleDateFormat
import java.util.ArrayList
import java.util.Calendar
import java.util.Locale
import java.util.TimeZone

/**
 * Current weather and a 5-day forecast from free services that need no key: Open-Meteo,
 * MET Norway (Yr) and wttr.in. The chosen source is tried first and the others are fallbacks.
 * The location comes from the internet address (ipapi.co, ipwho.is, geojs.io) unless a city is
 * chosen in Settings. Every source is stored in one format, cached, and refreshed on a schedule
 * (every 15 minutes by default).
 */
object Weather {
    const val PREFS: String = "weather"
    const val K_ENABLED: String = "enabled"
    const val K_UNITS: String = "units"
    const val K_PLACE: String = "place"
    const val K_LAT: String = "lat"
    const val K_LON: String = "lon"
    const val K_MANUAL: String = "manual"
    const val K_SOURCE: String = "source"
    const val K_REFRESH: String = "refresh_min"
    const val K_CACHE: String = "cache2"
    const val K_CACHE_AT: String = "cache_at"
    const val K_CACHE_KEY: String = "cache_key"
    const val SRC_OPEN_METEO: String = "openmeteo"
    const val SRC_MET: String = "met"
    const val SRC_WTTR: String = "wttr"
    val SOURCES: Array<String> = arrayOf<String>(SRC_OPEN_METEO, SRC_MET, SRC_WTTR)
    val REFRESH_CHOICES: IntArray = intArrayOf(10, 15, 30, 60)
    const val UA: String = "tvOSHome/1.0.0 (Android TV)"

    // Home and the forecast may request the same refresh while opening.
    // Join the in-flight request and notify both on the main thread.
    private var pending: MutableMap<Context, Runnable>? = null
    private val CONDITIONS: Array<String> = arrayOf<String>("", "Sunny", "Clear", "Mostly Sunny", "Mostly Clear", "Partly Cloudy", "Cloudy", "Foggy", "Drizzle", "Rain", "Heavy Rain", "Sleet", "Snow", "Thunderstorms")
    private val CONDITIONS_TR: Array<String> = arrayOf<String>("", "Güneşli", "Açık", "Çoğunlukla Güneşli", "Çoğunlukla Açık", "Parçalı Bulutlu", "Bulutlu", "Sisli", "Çiseleme", "Yağmurlu", "Şiddetli Yağmur", "Karla Karışık Yağmur", "Karlı", "Fırtına")

    fun prefs(c: Context): SharedPreferences {
        return c.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
    }

    fun enabled(c: Context): Boolean {
        return prefs(c).getBoolean(K_ENABLED, true)
    }

    /** "c" or "f"; automatic picks Fahrenheit for the US, Liberia and Myanmar. */
    fun units(c: Context): String {
        return units(prefs(c))!!
    }

    private fun units(p: SharedPreferences): String? {
        val u = p.getString(K_UNITS, "auto")
        if (u != "auto") return u
        val cc = Locale.getDefault().getCountry()
        return if (cc == "US" || cc == "LR" || cc == "MM") "f" else "c"
    }

    fun manual(c: Context): Boolean {
        return prefs(c).getBoolean(K_MANUAL, false)
    }

    fun place(c: Context): String {
        return prefs(c).getString(K_PLACE, "") ?: ""
    }

    fun source(c: Context): String {
        return prefs(c).getString(K_SOURCE, SRC_OPEN_METEO) ?: SRC_OPEN_METEO
    }

    fun sourceName(s: String): String {
        return if (s == SRC_MET) "MET Norway" else if (s == SRC_WTTR) "wttr.in" else "Open-Meteo"
    }

    /** Minutes between updates (15 by default). */
    fun refreshMinutes(c: Context): Int {
        return prefs(c).getInt(K_REFRESH, 15)
    }

    /** Settings changed: the next refresh fetches again. */
    fun changed(c: Context) {
        prefs(c).edit().remove(K_CACHE_AT).apply()
    }

    // ---------------------------------------------------------------- data

    class Hour {
        var time: Long = 0
        var temp: Int = 0
        var code: Int = 0
        var day: Boolean = false
        var label: String? = null
    }

    class Day {
        var date: String? = null
        var label: String? = null
        var code: Int = 0
        var max: Int = 0
        var min: Int = 0
        var rain: Int = -1
    }

    class Data @JvmOverloads constructor(hourCount: Int = 0, dayCount: Int = 0) {
        var place: String? = ""
        var source: String = SRC_OPEN_METEO
        var windUnit: String = "km/h"
        var fetchedAt: Long = 0
        var temp: Int = 0
        var feels: Int = 0
        var code: Int = 0
        var humidity: Int = 0
        var wind: Int = 0
        var max: Int = 0
        var min: Int = 0
        var day: Boolean = true
        val hours: MutableList<Hour>
        val days: MutableList<Day>

        init {
            hours = ArrayList<Hour>(hourCount)
            days = ArrayList<Day>(dayCount)
        }

        @Throws(Exception::class)
        fun toJson(): JSONObject {
            val j = JSONObject()
            j.put("place", place).put("source", source).put("windUnit", windUnit).put("fetchedAt", fetchedAt)
                .put("temp", temp).put("feels", feels).put("code", code).put("humidity", humidity)
                .put("wind", wind).put("day", day)
            val h = JSONArray()
            for (x in hours) {
                h.put(JSONObject().put("t", x.time).put("temp", x.temp).put("code", x.code).put("day", x.day))
            }
            val d = JSONArray()
            for (x in days) {
                d.put(
                    JSONObject().put("date", x.date).put("code", x.code).put("max", x.max).put("min", x.min)
                        .put("rain", x.rain)
                )
            }
            return j.put("hours", h).put("days", d)
        }

        companion object {

            @Throws(Exception::class)
            fun fromJson(j: JSONObject): Data {
                val h = j.getJSONArray("hours")
                val a = j.getJSONArray("days")
                val d = Data(h.length(), a.length())
                d.place = j.optString("place")
                d.source = j.optString("source", SRC_OPEN_METEO)
                d.windUnit = j.optString("windUnit", "km/h")
                d.fetchedAt = j.optLong("fetchedAt")
                d.temp = j.getInt("temp")
                d.feels = j.optInt("feels", d.temp)
                d.code = j.getInt("code")
                d.humidity = j.optInt("humidity")
                d.wind = j.optInt("wind")
                d.day = j.optBoolean("day", true)
                for (i in 0 until h.length()) {
                    val o = h.getJSONObject(i)
                    val x = Hour()
                    x.time = o.getLong("t")
                    x.temp = o.getInt("temp")
                    x.code = o.getInt("code")
                    x.day = o.optBoolean("day", true)
                    d.hours.add(x)
                }
                for (i in 0 until a.length()) {
                    val o = a.getJSONObject(i)
                    val x = Day()
                    x.date = o.getString("date")
                    x.code = o.getInt("code")
                    x.max = o.getInt("max")
                    x.min = o.getInt("min")
                    x.rain = o.optInt("rain", -1)
                    d.days.add(x)
                }
                return d
            }
        }
    }

    /**
     * The cached forecast ready to show: hours from the current hour ("Now" first), days from
     * today ("Today" first), and today's high/low. Null when nothing has loaded yet.
     */
    fun cached(c: Context, cache: ForecastCache): Data? {
        val p = prefs(c)
        val settings = p.getString(K_CACHE_KEY, "")
        if (!p.getBoolean(K_ENABLED, true) || key(p) != settings) {
            cache.clear()
            return null
        }
        return cache.read(
            p.getString(K_CACHE, null),
            settings,
            System.currentTimeMillis(),
            TimeZone.getDefault(),
            I18n.locale(c),
            Scenes.isClock24h(c),
            I18n.s(c, "Now", "Şimdi"),
            I18n.s(c, "Today", "Bugün")
        )
    }

    fun stale(c: Context): Boolean {
        val p = prefs(c)
        return (System.currentTimeMillis() - p.getLong(K_CACHE_AT, 0) > p.getInt(K_REFRESH, 15) * 60000L || key(p) != p.getString(K_CACHE_KEY, ""))
    }

    private fun key(p: SharedPreferences): String {
        return (
            units(p) + "|" + p.getString(K_SOURCE, SRC_OPEN_METEO) +
                (
                    if (p.getBoolean(K_MANUAL, false))
                        "|" + p.getFloat(K_LAT, 0f) + "," + p.getFloat(K_LON, 0f)
                    else
                        "|auto"
                    )
            )
    }

    fun degrees(temp: Int): String {
        return Integer.toString(temp).replace('-', '−') + "°"
    }

    fun current(c: Context): Boolean {
        val p = prefs(c)
        val at = p.getLong(K_CACHE_AT, 0)
        val age = System.currentTimeMillis() - at
        return (
            p.getBoolean(K_ENABLED, true) && at > 0 && age >= 0 && age <= 3 * 60 * 60_000L &&
                key(p) == p.getString(K_CACHE_KEY, "")
            )
    }

    fun detach(owner: Context) {
        if (pending != null) pending!!.remove(owner)
    }

    fun refreshing(): Boolean {
        return pending != null
    }

    /** Fetches in the background when the cache is due; {@code done} runs on the main thread. */
    fun refresh(ctx: Context, force: Boolean, done: Runnable?) {
        val c = ctx.getApplicationContext()
        if (!enabled(c)) return
        if (pending != null) {
            if (done != null) pending!!.put(ctx, done)
            return
        }
        if (!force && !stale(c)) return
        pending = java.util.LinkedHashMap<Context, Runnable>()
        if (done != null) pending!!.put(ctx, done)
        val main = Handler(Looper.getMainLooper())
        Thread({
            try {
                val p = prefs(c)
                val requestKey = key(p)
                val lat: Double
                val lon: Double
                val place: String
                if (manual(c)) {
                    lat = p.getFloat(K_LAT, 0f).toDouble()
                    lon = p.getFloat(K_LON, 0f).toDouble()
                    place = p.getString(K_PLACE, "") ?: ""
                } else {
                    val ll = DoubleArray(2)
                    place = locate(ll)
                    lat = ll[0]
                    lon = ll[1]
                }
                val f = units(c) == "f"
                // The chosen source first, then the others.
                val order = ArrayList<String>()
                order.add(source(c))
                for (s in SOURCES) if (!order.contains(s)) order.add(s)
                var d: Data? = null
                for (s in order) {
                    try {
                        d = if (s == SRC_MET)
                            fetchMet(lat, lon, f)
                        else if (s == SRC_WTTR)
                            fetchWttr(lat, lon, f)
                        else
                            fetchOpenMeteo(lat, lon, f)
                        d!!.source = s
                        break
                    } catch (ignored: Exception) {
                        // try the next source
                    }
                }
                if (d != null && requestKey == key(p) && enabled(c)) {
                    if (!place.isEmpty() || d.place!!.isEmpty()) d.place = place
                    d.fetchedAt = System.currentTimeMillis()
                    p.edit().putString(K_CACHE, ForecastCache.encode(d)).putString(K_PLACE, d.place)
                        .putLong(K_CACHE_AT, d.fetchedAt).putString(K_CACHE_KEY, requestKey).apply()
                }
            } catch (ignored: Exception) {
                // Keep showing the last forecast.
            }

            main.post({
                val callbacks = pending!!.values
                pending = null
                for (callback in callbacks) callback.run()
            })
        }).start()
    }

    // ---------------------------------------------------------------- sources

    /** Open-Meteo: hourly and daily forecast in the place's own time zone. */
    @Throws(Exception::class)
    private fun fetchOpenMeteo(lat: Double, lon: Double, f: Boolean): Data? {
        val json = get(
            (
                "https://api.open-meteo.com/v1/forecast?latitude=" + lat + "&longitude=" + lon +
                    "&current=temperature_2m,apparent_temperature,weather_code,is_day,relative_humidity_2m,wind_speed_10m" +
                    "&hourly=temperature_2m,weather_code,is_day" +
                    "&daily=weather_code,temperature_2m_max,temperature_2m_min,precipitation_probability_max" +
                    "&timezone=auto&forecast_days=6&forecast_hours=24" +
                    (if (f) "&temperature_unit=fahrenheit&wind_speed_unit=mph" else "")
                )
        )
        return WeatherFeed.read(json, WeatherFeed.OPEN, f, System.currentTimeMillis())
    }

    @Throws(Exception::class)
    fun openFallback(json: String, f: Boolean): Data {
        val j = JSONObject(json)
        val d = Data(24, 6)
        d.windUnit = if (f) "mph" else "km/h"
        val cur = j.getJSONObject("current")
        d.temp = round(cur.getDouble("temperature_2m"))
        d.feels = round(cur.getDouble("apparent_temperature"))
        d.code = cur.getInt("weather_code")
        d.day = cur.optInt("is_day", 1) == 1
        d.humidity = cur.optInt("relative_humidity_2m")
        d.wind = round(cur.optDouble("wind_speed_10m", 0.0))
        val iso = SimpleDateFormat("yyyy-MM-dd'T'HH:mm", Locale.US)
        iso.setTimeZone(TimeZone.getTimeZone(j.optString("timezone", "UTC")))
        val h = j.getJSONObject("hourly")
        val ht = h.getJSONArray("time")
        for (i in 0 until ht.length()) {
            val x = Hour()
            x.time = iso.parse(ht.getString(i)).getTime()
            x.temp = round(h.getJSONArray("temperature_2m").getDouble(i))
            x.code = h.getJSONArray("weather_code").getInt(i)
            x.day = h.getJSONArray("is_day").getInt(i) == 1
            d.hours.add(x)
        }
        val dl = j.getJSONObject("daily")
        val dt = dl.getJSONArray("time")
        val rain = dl.optJSONArray("precipitation_probability_max")
        for (i in 0 until dt.length()) {
            val x = Day()
            x.date = dt.getString(i)
            x.code = dl.getJSONArray("weather_code").getInt(i)
            x.max = round(dl.getJSONArray("temperature_2m_max").getDouble(i))
            x.min = round(dl.getJSONArray("temperature_2m_min").getDouble(i))
            x.rain = if (rain == null || rain.isNull(i)) -1 else rain.getInt(i)
            d.days.add(x)
        }
        return d
    }

    /** MET Norway (Yr) Locationforecast: UTC time series in \u00b0C and m/s; days grouped locally. */
    @Throws(Exception::class)
    private fun fetchMet(lat: Double, lon: Double, f: Boolean): Data? {
        val json = get(
            String.format(
                Locale.US,
                "https://api.met.no/weatherapi/locationforecast/2.0/compact?lat=%.4f&lon=%.4f",
                lat,
                lon
            )
        )
        return WeatherFeed.read(json, WeatherFeed.MET, f, System.currentTimeMillis())
    }

    @Throws(Exception::class)
    fun metFallback(json: String, f: Boolean, now: Long): Data {
        val j = JSONObject(json)
        val ts = j.getJSONObject("properties").getJSONArray("timeseries")
        var iso: SimpleDateFormat? = null
        val days = ForecastDays(ts.length(), TimeZone.getDefault())
        val d = Data(26, 12)
        d.windUnit = if (f) "mph" else "km/h"
        var first = true
        for (i in 0 until ts.length()) {
            val e = ts.getJSONObject(i)
            val instant = e.getString("time")
            var t = ContentRules.time(instant, ContentRules.WEATHER)
            if (t == java.lang.Long.MIN_VALUE) {
                if (iso == null) {
                    iso = SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss'Z'", Locale.US)
                    iso.setTimeZone(TimeZone.getTimeZone("UTC"))
                }
                t = iso.parse(instant).getTime()
            }
            val data = e.getJSONObject("data")
            val inst = data.getJSONObject("instant").getJSONObject("details")
            val c = inst.getDouble("air_temperature")
            val reading = temp(c, f)
            var sym = symbol(data, "next_1_hours")
            val daySym = symbol(data, "next_6_hours")
            if (sym == null) sym = daySym
            val code = metCode(sym)
            val daytime = sym == null || !sym.contains("night")
            if (first && t <= now + 3600000L) {
                val ws = inst.optDouble("wind_speed", 0.0)
                val rh = inst.optDouble("relative_humidity", 50.0)
                d.temp = reading
                d.feels = temp(apparent(c, rh, ws), f)
                d.humidity = Math.round(rh).toInt()
                d.wind = Math.round(if (f) ws * 2.237 else ws * 3.6).toInt()
                d.code = code
                d.day = daytime
                first = false
            }
            if (t >= now - 3600000L && t <= now + 24 * 3600000L && data.has("next_1_hours")) {
                val x = Hour()
                x.time = t
                x.temp = reading
                x.code = code
                x.day = daytime
                d.hours.add(x)
            }
            var dayCode = if (sym == null) -1 else code
            if (daySym != null && daySym != sym) dayCode = metCode(daySym)
            days.add(t, reading, dayCode)
        }
        if (first) throw Exception("No current data")
        days.finish(d.days)
        return d
    }

    /** wttr.in JSON: current conditions and 3 days in 3-hour steps, local time. */
    @Throws(Exception::class)
    private fun fetchWttr(lat: Double, lon: Double, f: Boolean): Data? {
        val json = get(String.format(Locale.US, "https://wttr.in/%.4f,%.4f?format=j1", lat, lon))
        return WeatherFeed.read(json, WeatherFeed.WTTR, f, System.currentTimeMillis())
    }

    @Throws(Exception::class)
    fun wttrFallback(json: String, f: Boolean, now: Long): Data {
        val j = JSONObject(json)
        val cur = j.getJSONArray("current_condition").getJSONObject(0)
        val d = Data(24, 3)
        d.windUnit = if (f) "mph" else "km/h"
        d.temp = cur.getInt(if (f) "temp_F" else "temp_C")
        d.feels = cur.optInt(if (f) "FeelsLikeF" else "FeelsLikeC", d.temp)
        d.humidity = cur.optInt("humidity")
        d.wind = cur.optInt(if (f) "windspeedMiles" else "windspeedKmph")
        d.code = wwoCode(cur.optInt("weatherCode", 116))
        val clock = Calendar.getInstance()
        clock.setTimeInMillis(now)
        val hourNow = clock.get(Calendar.HOUR_OF_DAY)
        d.day = hourNow >= 6 && hourNow < 18
        try {
            d.place = j.getJSONArray("nearest_area").getJSONObject(0).getJSONArray("areaName").getJSONObject(0).getString("value")
        } catch (ignored: Exception) {
            // no area name
        }

        val local = SimpleDateFormat("yyyy-MM-dd HHmm", Locale.US)
        val w = j.getJSONArray("weather")
        for (i in 0 until w.length()) {
            val o = w.getJSONObject(i)
            val x = Day()
            x.date = o.getString("date")
            x.max = o.getInt(if (f) "maxtempF" else "maxtempC")
            x.min = o.getInt(if (f) "mintempF" else "mintempC")
            val hr = o.getJSONArray("hourly")
            x.code = 3
            x.rain = 0
            for (k in 0 until hr.length()) {
                val h = hr.getJSONObject(k)
                val hhmm = h.getInt("time")
                val code = wwoCode(h.optInt("weatherCode", 116))
                if (hhmm == 1200) x.code = code
                x.rain = Math.max(x.rain, h.optInt("chanceofrain", 0))
                val hour = Hour()
                hour.time = local.parse(x.date + " " + String.format(Locale.US, "%04d", hhmm)).getTime()
                hour.temp = h.getInt(if (f) "tempF" else "tempC")
                hour.code = code
                hour.day = hhmm >= 600 && hhmm < 1800
                d.hours.add(hour)
            }
            d.days.add(x)
        }
        // 3-hour steps: keep the step containing now as the first hour.
        var kept = 0
        for (i in d.hours.indices) {
            val h = d.hours.get(i)
            if (h.time + 3 * 3600000L > now) d.hours.set(kept++, h)
        }
        while (d.hours.size > kept) d.hours.removeAt(d.hours.size - 1)
        if (kept > 0) d.hours.get(0).time = Math.max(d.hours.get(0).time, localHourStart(clock))
        return d
    }

    private fun symbol(data: JSONObject, period: String): String? {
        val p = data.optJSONObject(period)
        val summary = if (p == null) null else p.optJSONObject("summary")
        return if (summary == null) null else summary.optString("symbol_code", null)
    }

    /** MET Norway symbol \u2192 WMO weather code. */
    fun metCode(sym: String?): Int {
        if (sym == null) return 3
        if (NativeCore.READY) {
            val code = NativeCore.weatherSymbol(sym)
            if (code >= 0) return code
        }
        return metCodeFallback(sym)
    }

    fun metCodeFallback(sym: String?): Int {
        val s = sym!!.replace("_day", "").replace("_night", "").replace("_polartwilight", "")
        if (s.contains("thunder")) return 95
        if (s.contains("snow")) return if (s.startsWith("heavy")) 75 else if (s.startsWith("light")) 71 else 73
        if (s.contains("sleet")) return 66
        if (s.contains("rain")) {
            if (s.contains("showers")) return if (s.startsWith("heavy")) 82 else 80
            return if (s.startsWith("heavy")) 65 else if (s.startsWith("light")) 61 else 63
        }
        when (s) {
            "clearsky" -> return 0
            "fair" -> return 1
            "partlycloudy" -> return 2
            "fog" -> return 45
            else -> return 3
        }
    }

    /** World Weather Online code (used by wttr.in) \u2192 WMO weather code. */
    fun wwoCode(c: Int): Int {
        return if (NativeCore.READY) NativeCore.weatherCode(c) else wwoCodeFallback(c)
    }

    fun wwoCodeFallback(c: Int): Int {
        when (c) {
            113 -> return 0
            116 -> return 2
            143, 248, 260 -> return 45
            176, 263, 266, 293, 296, 353 -> return 61
            299, 302, 356 -> return 63
            305, 308, 359 -> return 65
            179, 227, 323, 326, 368 -> return 71
            329, 332, 335, 371 -> return 73
            230, 338, 392, 395 -> return 75
            182, 185, 281, 284, 311, 314, 317, 320, 350, 362, 365, 374, 377 -> return 66
            200, 386, 389 -> return 95
            else -> return 3
        }
    }

    /** Apparent temperature (Australian BoM formula), \u00b0C from \u00b0C, % humidity and m/s wind. */
    fun apparent(t: Double, rh: Double, ws: Double): Double {
        if (NativeCore.READY) return NativeCore.apparent(t, rh, ws)
        val e = rh / 100 * 6.105 * Math.exp(17.27 * t / (237.7 + t))
        return t + 0.33 * e - 0.70 * ws - 4.00
    }

    /** Start of the current hour in local time (half-hour time zones such as India included). */
    fun localHourStart(cal: Calendar): Long {
        cal.set(Calendar.MINUTE, 0)
        cal.set(Calendar.SECOND, 0)
        cal.set(Calendar.MILLISECOND, 0)
        return cal.getTimeInMillis()
    }

    private fun temp(celsius: Double, f: Boolean): Int {
        return round(if (f) celsius * 9 / 5 + 32 else celsius)
    }

    private fun round(v: Double): Int {
        return Math.round(v).toInt()
    }

    // ---------------------------------------------------------------- location

    /** Approximate location from the internet address; returns the city name. */
    @Throws(Exception::class)
    private fun locate(out: DoubleArray): String {
        val services = arrayOf<String>("https://ipapi.co/json/", "https://ipwho.is/", "https://get.geojs.io/v1/ip/geo.json")
        var last: Exception? = null
        for (url in services) {
            try {
                val j = JSONObject(get(url))
                if (!j.has("latitude") || j.optBoolean("error") || !j.optBoolean("success", true)) continue
                out[0] = java.lang.Double.parseDouble(j.getString("latitude"))
                out[1] = java.lang.Double.parseDouble(j.getString("longitude"))
                return j.optString("city", "")
            } catch (e: Exception) {
                last = e
            }
        }
        throw if (last != null) last else Exception("No location")
    }

    class Place {
        var name: String? = null
        var detail: String? = null
        var lat: Double = 0.toDouble()
        var lon: Double = 0.toDouble()
    }

    /** City search for Settings (Open-Meteo geocoding). Call off the main thread. */
    @Throws(Exception::class)
    fun search(q: String): List<Place> {
        return WeatherFeed.places(get(("https://geocoding-api.open-meteo.com/v1/search?count=8&language=en&name=" + URLEncoder.encode(q.trim({ it <= ' ' }), "UTF-8"))))
    }

    @Throws(Exception::class)
    fun placesFallback(json: String): List<Place> {
        val j = JSONObject(json)
        val a = j.optJSONArray("results")
        if (a == null) return ArrayList<Place>()
        val out = ArrayList<Place>(a.length())
        for (i in 0 until a.length()) {
            val r = a.getJSONObject(i)
            val pl = Place()
            pl.name = r.optString("name")
            val region = r.optString("admin1", "")
            val country = r.optString("country", "")
            pl.detail = if (region.isEmpty()) country else if (country.isEmpty()) region else region + ", " + country
            pl.lat = r.getDouble("latitude")
            pl.lon = r.getDouble("longitude")
            out.add(pl)
        }
        return out
    }

    fun setPlace(c: Context, pl: Place?) {
        val e = prefs(c).edit()
        if (pl == null)
            e.putBoolean(K_MANUAL, false)
        else
            e.putBoolean(K_MANUAL, true).putString(K_PLACE, pl.name)
                .putFloat(K_LAT, pl.lat.toFloat()).putFloat(K_LON, pl.lon.toFloat())
        e.remove(K_CACHE_AT).apply()
    }

    @JvmStatic private external fun condition0(code: Int, day: Boolean): Int

    fun condition(code: Int, day: Boolean): Int {
        return if (NativeCore.READY) condition0(code, day) else conditionFallback(code, day)
    }

    fun conditionFallback(code: Int, day: Boolean): Int {
        when (code) {
            0 -> return if (day) 1 else 2
            1 -> return if (day) 3 else 4
            2 -> return 5
            3 -> return 6
            45, 48 -> return 7
            51, 53, 55, 56, 57 -> return 8
            61, 63, 80, 81 -> return 9
            65, 82 -> return 10
            66, 67 -> return 11
            71, 73, 75, 77, 85, 86 -> return 12
            95, 96, 99 -> return 13
            else -> return 0
        }
    }

    fun describe(code: Int, day: Boolean): String {
        return CONDITIONS[condition(code, day)]
    }

    fun describe(c: Context, code: Int, day: Boolean): String {
        val index = condition(code, day)
        return if (I18n.isTr(c)) CONDITIONS_TR[index] else I18n.t(c, CONDITIONS[index])
    }

    @Throws(Exception::class)
    private fun get(url: String): String {
        val con = URL(url).openConnection() as HttpURLConnection
        con.setConnectTimeout(8000)
        con.setReadTimeout(10000)
        con.setRequestProperty("User-Agent", UA)
        try {
            return CacheFiles.readResponse(con.getInputStream())
        } finally
        {
            con.disconnect()
        }
    }
}
