package com.dmamontov.tvoshome

import org.json.JSONArray
import org.json.JSONObject
import java.util.Arrays
import java.util.Random

/** Synthetic preferences only. Android also checks byte-for-byte compatibility
 * with its JSONStringer. Desktop org.json has different key order and escaping. */
object CacheWriteTest {
    private var checks: Int = 0

    @Volatile private var sink: Any? = null
    private var device: Boolean = false

    private fun check(ok: Boolean, tag: String) {
        if (!ok) throw AssertionError(tag + " at " + checks)
        ++checks
    }

    @Throws(Exception::class)
    fun sample(hours: Int, days: Int): Weather.Data {
        return Weather.Data.fromJson(
            JSONObject(
                ForecastCacheTest.sample(ForecastCacheTest.NOW, hours, days)
            )
        )
    }

    @Throws(Exception::class)
    private fun verify(d: Weather.Data, supported: Boolean) {
        val expected = d.toJson().toString()
        val encoded = ForecastCache.encode(d)
        check((ForecastCache.nativeText(d) != null) == (NativeCore.READY && supported), "writer route")
        check(!device || expected == encoded, "Android weather bytes")
        val decoded = Weather.Data.fromJson(JSONObject(encoded))
        ForecastCacheTest.compare(d, decoded)
        check(expected == decoded.toJson().toString(), "weather round trip")
        for (h in intArrayOf(0, 7, 23, 48)) {
            val now = ForecastCacheTest.NOW + h * 3600000L
            ForecastCacheTest.compare(
                ForecastCache.decode(expected, now, "2024-11-03"),
                ForecastCache.decode(encoded, now, "2024-11-03")
            )
            ++checks
        }
    }

    @Throws(Exception::class)
    private fun forecasts() {
        for (h in intArrayOf(0, 1, 24, 48, 49)) {
            for (d in intArrayOf(0, 6, 32, 33)) verify(sample(h, d), h <= 48 && d <= 32)
        }
        val extremes = sample(3, 2)
        extremes.temp = Integer.MIN_VALUE
        extremes.wind = Integer.MAX_VALUE
        extremes.fetchedAt = java.lang.Long.MIN_VALUE
        extremes.hours.get(1).time = java.lang.Long.MAX_VALUE
        extremes.source = "wttr"
        extremes.windUnit = "mph"
        extremes.place = "\u0000\u0013\b\u000C\n\r\t/\u2028\u2029\\\"😀"
        verify(extremes, true)
        extremes.place = String(CharArray(1025)).replace('\u0000', 'T')
        verify(extremes, false)
        val large = sample(48, 32)
        large.place = String(CharArray(1024))
        verify(large, false)
        for (i in 0..2) {
            val provider = WeatherFeed.read(WeatherFeedTest.sample(i), i, i == 1, WeatherFeedTest.MARCH)
            provider!!.source = Weather.SOURCES[i]
            provider.fetchedAt = WeatherFeedTest.MARCH
            verify(provider, true)
        }
        if (NativeCore.READY) {
            check(ForecastCache.encode0(LongArray(10), arrayOfNulls<String>(3)) == null, "truncated")
            val bad = LongArray(11)
            bad[10] = java.lang.Long.MAX_VALUE
            check(ForecastCache.encode0(bad, arrayOfNulls<String>(3)) == null, "huge day count")
            bad[10] = 0
            check(ForecastCache.encode0(bad, arrayOfNulls<String>(3)) == null, "missing place")
        }
    }

    fun history(): String {
        return "[\"Test\",\"Кино\",\"Fox\",\"сериал\",\"Море\",\"Дождь\",\"Sun\",\"a/b\"]"
    }

    private fun query(raw: String, q: String) {
        val before = QueryHistory.readFallback(raw)
        check(before == QueryHistory.read(raw), "history read")
        val expected = QueryHistory.prependFallback(raw, q)
        val result = QueryHistory.prepend(raw, q)
        check(!device || result == expected, "Android history bytes")
        val after = QueryHistory.readFallback(result)
        check(after == QueryHistory.readFallback(expected), "history update")
        check(after.size <= 8 && after.get(0) == q, "order/limit")
    }

    private fun queries() {
        for (raw in arrayOf<String>(history(), "[]", "{}", "[1,2]", "[null]", "[\"Film\",", "[\"кино\",\"КИНО\",\"фильм\",\"КиНо\"]", "[\"Été\",\"test\",\"Ёж\",\"42\"]", "[\"a\",\"b\",\"c\",\"d\",\"e\",\"f\",\"g\",\"h\",\"i\"]", " [ \"\\u041aино\", \"a\\/b\", \"👀\" ] ")) {
            for (q in arrayOf<String>("кино", "ёз", "ёж", "test", "été", "\\/\"", "\u0000\u001f\r\n", "a/b", "👀")) {
                query(raw, q)
            }
        }
        if (NativeCore.READY) {
            check(QueryHistory.prepend0(history(), "КИНО") != null, "Russian match")
            check(QueryHistory.prepend0("[\"été\"]", "Été") == null, "platform case pair")
            check(QueryHistory.prepend0("[]", String(CharArray(2000))) == null, "overflow")
            check(QueryHistory.lengths0("[\"x\"][]") == -1L, "trailing")
            check(QueryHistory.lengths0(history()) != -1L, "packed")
            check(QueryHistory.lengths0("[\"a\\/b\"]") == -1L, "escape")
            val edge = String(CharArray(253)).replace('\u0000', 'Ж')
            val last = "[\"\",\"a\",\"b\",\"c\",\"d\",\"e\",\"f\",\"" + edge + "\"]"
            check(QueryHistory.lengths0(last).ushr(56) == 254L && QueryHistory.read(last).get(7) == edge, "high byte")
            check(QueryHistory.lengths0(last.replace(edge, edge + "x")) == -1L, "oversize")
        }
        val r = Random(128)
        val terms = arrayOf<String>("FOX", "Fox", "Fоx", "Еж", "ЁЖ", "ёж", "👀", "история", "film", "FILM", "iİ", "İi", "А/Б", "A\tB")
        for (n in 0 until (if (device) 30 else 600)) {
            val a = JSONArray()
            val count = r.nextInt(11)
            for (i in 0 until count) a.put(terms[r.nextInt(terms.size)])
            query(a.toString(), terms[r.nextInt(terms.size)])
        }
    }

    @Throws(Exception::class)
    fun run(d: Weather.Data, raw: String, mode: Int, java: Boolean, n: Int) {
        for (i in 0 until n) {
            if (mode == 0)
                sink = if (java) d.toJson().toString() else ForecastCache.encode(d)
            else if (mode == 1)
                sink = if (java) QueryHistory.readFallback(raw) else QueryHistory.read(raw)
            else
                sink = if (java) QueryHistory.prependFallback(raw, "КИНО") else QueryHistory.prepend(raw, "КИНО")
        }
    }

    @Throws(Exception::class)
    @JvmStatic
    fun main(args: Array<String>) {
        device = args.size > 1
        check(NativeCore.READY == (args.size == 0 || args[0] != "fallback"), "library")
        forecasts()
        queries()
        println("Cache write checks=" + checks + " native=" + NativeCore.READY)
        if (!device || !NativeCore.READY) return
        val d = sample(24, 6)
        val raw = history()
        for (mode in 0..2) {
            val ns = Array<LongArray>(2, { LongArray(7) })
            val n = if (mode == 0) 3 else 20
            for (pass in -3..6) {
                for (turn in 0..1) {
                    val path = (pass + turn + 4) % 2
                    val start = System.nanoTime()
                    run(d, raw, mode, path == 0, n)
                    if (pass >= 0) ns[path][pass] = (System.nanoTime() - start) / n
                }
            }
            for (series in ns) Arrays.sort(series)
            println("cache=" + mode + " original_ns=" + ns[0][3] + " native_ns=" + ns[1][3])
        }
    }
}
