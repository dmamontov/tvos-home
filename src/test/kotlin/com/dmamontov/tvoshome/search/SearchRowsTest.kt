package com.dmamontov.tvoshome

import com.dmamontov.tvoshome.Search.Offer
import com.dmamontov.tvoshome.Search.Title
import org.json.JSONArray
import org.json.JSONObject
import java.io.InterruptedIOException
import java.util.Arrays

/** Offline JustWatch and Cinemeta title search. Does not resolve or open links. */
object SearchRowsTest {
    private var checks: Int = 0

    @Volatile private var sink: Any? = null

    private fun check(ok: Boolean, reason: String) {
        if (!ok) throw AssertionError(reason + " at " + checks)
        ++checks
    }

    private fun justWatch(items: String): String {
        return "{\"data\":{\"popularTitles\":{\"edges\":[" + items + "]}}}"
    }

    @Throws(Exception::class)
    private fun offer(i: Int): JSONObject {
        val names = arrayOf<String>(" Дождь \"A\" Free with Ads\t", "  A Amazon Channel with Ads", " Free with Ads", "😀 with Ads Free with Ads / Новое", "B Amazon Channel", "A")
        val pkg = JSONObject().put("technicalName", "channel-" + i % 3)
            .put("clearName", names[i % names.size]).put("icon", if (i % 3 == 0) JSONObject.NULL else "/icon/" + i)
        return JSONObject().put("package", pkg)
            .put("standardWebURL", if (i == 1) JSONObject.NULL else "https://example.test/?id=" + i)
            .put("monetizationType", if (i % 2 == 0) "FREE" else "BUY")
            .put("deeplinkURL", if (i == 2) "null" else "app://t/эпизод/" + i)
    }

    @Throws(Exception::class)
    fun sample(catalog: Boolean, count: Int, services: Int): String {
        val rows = JSONArray()
        val extras = JSONArray("[{\"unknown\":true,\"key\":[null,-1.23e-4]}]")
        for (i in 0 until count) {
            val id = "tt" + i
            val name = "Название \" / \n 🎞 " + i
            val desc = "Пример \\ тест \u0000 東京 " + i
            val row = JSONObject()
            if (catalog) {
                row.put("id", if (i % 7 == 4) "skip" else id).put("name", name).put("poster", "/poster/" + i)
                    .put("description", desc).put("year", 1999 + i).put("imdbRating", if (i % 2 == 0) "8.26" else 5.1)
                    .put("genres", JSONArray().put("Drama").put("Комедия").put("ignored"))
                if (i % 2 == 0) row.put("releaseInfo", if (i % 4 == 0) "2024–2026" else "0")
                if (i % 3 == 1) row.put("background", "/img" + i)
            } else {
                val content = JSONObject().put("title", name).put("shortDescription", if (i == 1) JSONObject.NULL else desc)
                    .put("posterUrl", if (i % 4 == 1) "null" else "/title/" + i).put("originalReleaseYear", if (i == 3) -2 else 2000 + i)
                    .put("scoring", JSONObject().put("imdbScore", if (i % 2 == 0) JSONObject.NULL else "7.2"))
                    .put("externalIds", JSONObject().put("imdbId", if (i % 5 == 3) JSONObject.NULL else id))
                    .put("genres", JSONArray("[{\"translation\":\"Драма\"},{\"translation\":\"Crime\"},{}]"))
                if (i % 3 != 0) content.put("backdrops", JSONArray().put(JSONObject().put("backdropUrl", "/pic" + i)))
                val offers = JSONArray()
                for (k in 0 until services) offers.put(offer(k))
                row.put(
                    "node",
                    JSONObject().put("offers", offers).put("content", content)
                        .put("objectType", if (i % 2 == 0) "SHOW" else "MOVIE")
                )
            }
            rows.put(row.put("extra", extras))
        }
        return if (catalog) "{\"metas\":" + rows + "}" else "{\"data\":{\"popularTitles\":{\"edges\":" + rows + "}}}"
    }

    @Throws(Exception::class)
    private fun original(raw: String, catalog: Boolean, series: Boolean, request: Search.Request): List<Title> {
        return if (catalog) Search.stremioFallback(raw, series, request) else Search.titlesFallback(raw, request)
    }

    @Throws(Exception::class)
    private fun compare(raw: String, catalog: Boolean, series: Boolean, supported: Boolean) {
        val request = Search.Request()
        val expected = original(raw, catalog, series, request)
        val nativeRows = SearchRows.nativeRows(raw, catalog, series, request)
        check((nativeRows != null) == (NativeCore.READY && supported), "route " + raw.length)
        val actual = SearchRows.read(raw, catalog, series, request)
        check(actual!!.size == expected.size, "row count")
        for (i in actual.indices) {
            val a = expected.get(i)
            val b = actual.get(i)
            check(a.title == b.title && a.year == b.year && a.type == b.type, "title")
            check(a.overview == b.overview && a.genres == b.genres, "summary")
            check(a.imdb == b.imdb && java.lang.Double.compare(a.rating, b.rating) == 0, "IMDb")
            check(a.poster == b.poster && a.backdrop == b.backdrop, "art")
            check(a.offers.size == b.offers.size, "offer count")
            for (k in a.offers.indices) {
                val x = a.offers.get(k)
                val y = b.offers.get(k)
                check(x.service == y.service && x.tech == y.tech, "name " + x.service + " vs " + y.service)
                check(x.monetization == y.monetization && x.rank() == y.rank(), "type")
                check(x.icon == y.icon && x.web == y.web && x.deeplink == y.deeplink, "links")
            }
        }
    }

    @Throws(Exception::class)
    private fun test(brief: Boolean) {
        val counts = if (brief) intArrayOf(0, 1, 10, 20, 21) else intArrayOf(0, 1, 2, 3, 5, 9, 10, 11, 16, 19, 20, 21, 32)
        for (n in counts) {
            val catalog = sample(true, n, 0)
            compare(catalog, true, false, true)
            compare(catalog, true, true, true)
            compare(sample(false, n, 3), false, false, n <= 20)
            if (!brief) compare(sample(false, n, 6), false, false, n <= 20)
        }
        compare(sample(false, 1, 128), false, false, true)
        compare(sample(false, 1, 129), false, false, false)
        // The regional fallback deliberately requests no service offers.
        val regional = justWatch("""{"node":{"objectType":"MOVIE","content":{"title":"Матрица","originalReleaseYear":1999,"posterUrl":"/art.jpg"}}}""")
        compare(regional, false, false, true)
        val poster = SearchRows.read(regional, false, false, Search.Request())!!.single()
        check(poster.title == "Матрица" && poster.year == "1999" && poster.offers.isEmpty() &&
            poster.poster == Search.JW_IMG + "/art.jpg", "regional poster without offers")
        compare(justWatch("{\"node\":{\"content\":null}}, {\"node\":{}}"), false, false, true)
        compare(justWatch(("{\"node\":{\"offers\":[{}, {\"package\":null}, {\"package\":{}}]," + "\"content\":{\"backdrops\":[{}],\"genres\":[{},{}]}}}")), false, false, true)
        compare(justWatch(("{\"node\":{\"offers\":null,\"objectType\":null,\"content\":{\"genres\":null," + "\"scoring\":null,\"externalIds\":null,\"originalReleaseYear\":null,\"posterUrl\":null}}}")), false, false, true)
        compare(justWatch("{\"node\":{\"content\":{\"originalReleaseYear\":\"2022\"}}}"), false, false, false)
        compare(("{\"metas\":[{\"id\":\"tt1\",\"year\":\"1999\",\"poster\":\"p\"}," + "{\"id\":\"tt2\",\"imdbRating\":\"N/A\"}]}"), true, true, false)
        compare(
            "{\"metas\":[{\"id\":\"tt3\",\"name\":\"\\u0436\\uD83C\\uDFAC\",\"genres\":[\"\",\"B\"]}]}",
            true,
            true,
            true
        )
        compare("{\"metas\":null}", true, true, false)
        val many = sample(true, 20, 0)
        if (!brief) {
            compare(many.replace("Drama", "\\u0044rama"), true, false, true)
            val large = String(CharArray(9000)).replace('\u0000', 'a')
            compare(many.replace("Название", large + "\\\""), true, false, false)
            compare(sample(false, 2, 1).replace("Дождь", large), false, false, false)
        }
        for (catalog in booleanArrayOf(false, true)) {
            val raw = if (catalog) many else sample(false, 4, 5)
            val request = Search.Request()
            for (bad in arrayOf<String>(raw + "[]", raw.substring(0, raw.length - 1), raw.substring(0, raw.length / 2))) {
                check(SearchRows.nativeRows(bad, catalog, false, request) == null, "partial response")
            }
            request.cancel()
            try {
                SearchRows.read(raw, catalog, true, request)
                throw AssertionError("cancel ignored")
            } catch (ok: InterruptedIOException) {
                ++checks
            }

            if (NativeCore.READY) {
                try {
                    SearchRows.nativeRows(raw, catalog, false, request)
                    throw AssertionError("JNI cancellation")
                } catch (ok: InterruptedIOException) {
                    ++checks
                }
            }
        }
    }

    @Throws(Exception::class)
    fun run(raw: String, catalog: Boolean, n: Int, java: Boolean) {
        val request = Search.Request()
        for (i in 0 until n)
            sink = if (java)
                original(raw, catalog, false, request)
            else
                SearchRows.read(raw, catalog, false, request)
    }

    @Throws(Exception::class)
    @JvmStatic
    fun main(args: Array<String>) {
        val brief = args.size > 1
        check(NativeCore.READY == (args.size == 0 || args[0] != "fallback"), "library")
        test(brief)
        println("Title checks=" + checks + " native=" + NativeCore.READY)
        if (!brief || !NativeCore.READY) return
        for (catalog in booleanArrayOf(false, true)) {
            val raw = sample(catalog, if (catalog) 100 else 20, 4)
            val ns = Array<LongArray>(2, { LongArray(7) })
            for (pass in -3..6) {
                for (turn in 0..1) {
                    val mode = (pass + turn + 4) % 2
                    val start = System.nanoTime()
                    run(raw, catalog, 1, mode == 0)
                    if (pass >= 0) ns[mode][pass] = System.nanoTime() - start
                }
            }
            for (series in ns) Arrays.sort(series)
            println("catalog=" + catalog + " chars=" + raw.length + " original_ns=" + ns[0][3] + " read_ns=" + ns[1][3])
        }
    }
}
