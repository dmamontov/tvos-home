package com.dmamontov.tvoshome

import java.text.SimpleDateFormat
import java.util.ArrayList
import java.util.Arrays
import java.util.Date
import java.util.HashSet
import java.util.Locale
import java.util.Random
import java.util.TimeZone

object ContentRulesTest {
    private var checks: Int = 0
    private fun check(ok: Boolean, what: String) {
        if (!ok) throw AssertionError(what + " at " + checks)
        ++checks
    }

    private fun order(length: Int, limit: Int, r: Random) {
        val latest = ContentRules.Newest(length, limit)
        val indexes = arrayOfNulls<Int>(length)
        val original = LongArray(length)
        for (i in 0 until length) {
            original[i] = if (i % 129 == 0) java.lang.Long.MIN_VALUE else if (i % 131 == 0) java.lang.Long.MAX_VALUE else r.nextInt(30) - 6L
            indexes[i] = i
            latest.add(i, original[i])
        }
        Arrays.sort<Int>(indexes, { a, b -> java.lang.Long.compare(original[b], original[a]) })
        val n = latest.select()
        check(n == Math.min(length, limit), "size")
        for (i in 0 until n)
            check(latest.row(i) == indexes[i] && latest.time(i) == original[indexes[i]!!], "stable order")
    }

    private fun legacyEpisode(id: String, video: String): Long {
        var season = -1
        var episode = -1
        if (video.startsWith(id + ":")) {
            val parts = video.substring(id.length + 1).split((":").toRegex()).dropLastWhile({ it.isEmpty() }).toTypedArray()
            try {
                if (parts.size == 2) {
                    season = Integer.parseInt(parts[0])
                    episode = Integer.parseInt(parts[1])
                } else if (parts.size == 1) episode = Integer.parseInt(parts[0])
            } catch (e: NumberFormatException) {
                episode = -1
                season = episode
            }
        }
        return (season.toLong() shl 32) or (episode.toLong() and 0xffffffffL.toLong())
    }

    private fun news() {
        val longCity = CharArray(513)
        Arrays.fill(longCity, 'a')
        for (city in arrayOf<String>("", " Mumbai  ", "New Delhi", "new  DELHI", "Bombay", "MySuRu", "Gurugram", "Gurgaon", "Bengaluru", "Bangalore", "İzmir", "名古屋", "a 🎥 b", " a-b 1 ", "\u0000Delhi\n", String(longCity), String(longCity, 0, 512))) {
            for (express in booleanArrayOf(true, false)) {
                val lower = city.lowercase(Locale.ROOT)
                val expected = News.slugFallback(lower, express)
                check(expected == News.slug(city, express), "city")
                if (NativeCore.READY && lower.length <= 512)
                    check(expected == News.slug0(lower, express), "native city")
            }
        }
        check("-2128839596" == News.toiCity("delhi"), "TOI delhi")
        check(News.toiCity("unknown") == null, "TOI absent")
        val lists = ArrayList<List<Suggestions.Item>>()
        val feed = News.Feed()
        for (n in 30 downTo 0) {
            val reference = ArrayList<Suggestions.Item>()
            for (i in 0 until n) {
                val item = Suggestions.Item()
                item.title = (if (i % 2 == 0) "КИНО " else "кино ") + ((i + n) % 23)
                item.published = ((i + n) % 7).toLong()
                reference.add(item)
                feed.add(item)
            }
            check(feed.full() == (n == 30), "feed cap")
            reference.sortWith({ a, b -> java.lang.Long.compare(b.published, a.published) })
            val selected = feed.finish()
            feed.clear()
            check(selected == reference.subList(0, Math.min(n, 8)), "stable feed selection")
            lists.add(selected)
        }
        for (max in intArrayOf(0, 1, 6, 18, 30, 200)) {
            val expected = ArrayList<Suggestions.Item>()
            val seen = HashSet<String>()
            for (i in 0..7)
                for (list in lists) {
                    if (i >= list.size || expected.size == max) continue
                    val item = list.get(i)
                    if (seen.add(item.title!!.lowercase(Locale.ROOT))) expected.add(item)
                }
            check(News.mix(lists, max) == expected, "news order")
        }
    }

    private fun captions() {
        val gap = "  \u00b7  "
        for (rating in doubleArrayOf(0.0, -1.0, .1, 6.25, 7.777, 9.95, 9.999, java.lang.Double.NaN, java.lang.Double.POSITIVE_INFINITY)) {
            for (year in arrayOf<String>("", "2026"))
                for (genres in arrayOf<String>("", "Кино 🎥")) {
                    for (imdb in booleanArrayOf(false, true)) {
                        val parts = ArrayList<String>()
                        if (!year.isEmpty()) parts.add(year)
                        parts.add("Сериал")
                        if (!genres.isEmpty()) parts.add(genres)
                        if (rating > 0) parts.add(String.format(Locale.US, if (imdb) "IMDb %.1f" else "★ %.1f", rating))
                        check(Captions.movie(year, "Сериал", genres, rating, imdb) == parts.joinToString(gap), "movie")
                    }
                }
        }
        check(Captions.remaining("A", 0) == "A", "no minutes")
        check(Captions.remaining("A", 60) == "A" + gap + "1 h 0 min left", "hour")
        check(Captions.remaining("", 59) == gap + "59 min left", "under hour")
        val now = 2000000000000L
        val minutes = intArrayOf(-1, 0, 1, 59, 60, 1439, 1440, 2879, 2880)
        val labels = arrayOf<String>("Just now", "Just now", "1 min ago", "59 min ago", "1 h ago", "23 h ago", "Yesterday", "Yesterday", "2 days ago")
        for (i in minutes.indices)
            check(Captions.news("A", now, now - 60000L * minutes[i]) == "A" + gap + labels[i], "age")
        if (NativeCore.READY) {
            check(Captions.movie0("", "X", "", 9.95, true) == null, "rounding fallback")
            check(Captions.movie0("", "X", "", 8.72, false)!!.endsWith("★ 8.7"), "native rating")
            check(Captions.remaining0(String(CharArray(1023)), 60) == null, "caption bound")
            val used = 1485328384L
            val total = 3072863232L
            val gb = 1073741824.0
            check(
                Captions.ram("ru", used, total) == String.format(
                    Locale.forLanguageTag("ru"),
                    "Память  %.1f из %.1f ГБ",
                    used / gb,
                    total / gb
                ),
                "ru memory"
            )
            check(
                Captions.ram("en", used, total) == String.format(
                    Locale.US,
                    "RAM %.1f GB used of %.1f GB",
                    used / gb,
                    total / gb
                ),
                "en memory"
            )
            check(
                Captions.ram("tr", used, total) == String.format(
                    Locale.US,
                    "RAM %.1f GB içinde %.1f GB kullanımda",
                    total / gb,
                    used / gb
                ),
                "tr memory"
            )
            check(
                Captions.ram("ru", 1L shl 28, total) == null && Captions.ram("fr", used, total) == null,
                "memory fallback"
            )
        }
    }

    @Throws(Exception::class)
    @JvmStatic
    fun main(args: Array<String>) {
        captions()
        val nativeMode = args.size == 0 || "fallback" != args[0]
        val quick = args.size > 0 && "short" == args[args.size - 1]
        check(NativeCore.READY == nativeMode, "mode")
        news()
        val r = Random(115)
        for (length in intArrayOf(0, 1, 2, 9, 60, 127, 128, 129, 195, 196, 197, 303, if (quick) 513 else 4201))
            for (limit in intArrayOf(0, 1, 5, 60, 128, 129)) order(length, limit, r)
        for (id in arrayOf<String>("", "tt0903747", "kitsu:123", "кино:🎬")) {
            for (e in arrayOf<String>("", ":1", ":2:003", ":12:", ":1:2:3", ":-3", ":+5:4", ":1::", ":0:1", "a:8", ":4:2147483647", ":2147483648:2", ":1:三", ":١:٣", ":1:x"))
                check(ContentRules.episode(id, id + e) == legacyEpisode(id, id + e), "episode " + e)
        }
        for (s in arrayOf<String>("", "pkg", "x_018.X-a", "123/тест:иконка", " 🎬 🇺🇸 😘", "\ud800!", "\n.x"))
            check(ContentRules.iconKey(s) == s.replace(("[^a-zA-Z0-9._-]").toRegex(), "_"), "icon " + s)
        for (url in arrayOf<String>("", "https://example.org/LANDSCAPE_84/file.png", "/LANDSCAPE_9/LANDSCAPE_17/", "toiimg.com/photo/msid-001002?q=123", "toiimg.com/photo/msid-/toiimg.com/photo/msid-7", "https://test.com/画/LANDSCAPE_34/", "/LANDSCAPE_0//LANDSCAPE_12/", "toiimg.com/photo/msid-"))
            check(News.bigger(url) == News.biggerFallback(url), "url " + url)
        val huge = StringBuilder()
        for (i in 0..219) {
            huge.append("/LANDSCAPE_0/")
            if (i == 149 || i == 219)
                check(News.bigger(huge.toString()) == News.biggerFallback(huge.toString()), "long URL")
        }
        for (s in arrayOf<String>("", "2020-02-29T23:59:59.8Z", "2100-03-01T00:00:00.03", "2050-12-29T12:15:17.876543Z", "2020-01-01T00:00:00+03:00", "1999-12-31T23:59:59", "1970-01-01T00:00:00Z", "2021-02-29T23:59:59Z", "2000-02-29T01:02:03.000Z", "bad input")) {
            val fast = ContentRules.time(s, ContentRules.LIBRARY)
            if (fast != java.lang.Long.MIN_VALUE) check(fast == StremioCloud.timeFallback(s), "library " + s)
        }
        for (s in arrayOf<String>("Thu, 22 Oct 2026 13:33:54 +0530", "Thu, 1 Jan 1970 00:00:00 +0000", "Thu, 01 Jan 1970 00:00:00 GMT", "2024-04-17T01:02:03.910-03:30", "2024-04-17T01:02:03Z", "2024-04-17T01:02:03.1Z", "2024-04-17", "fake date", "2024-04-17T01:02:03.123+03:00"))
            check(News.parseDate(s) == News.parseDateFallback(s), "rss " + s)
        val formats = arrayOf<String>("yyyy-MM-dd'T'HH:mm:ss'Z'", "EEE, d MMM yyyy HH:mm:ss Z", "EEE, dd MMM yyyy HH:mm:ss Z", "yyyy-MM-dd'T'HH:mm:ss.SSSXXX")
        for (k in formats.indices) {
            val fmt = SimpleDateFormat(formats[k], Locale.US)
            fmt.setTimeZone(TimeZone.getTimeZone(if (k == 0) "UTC" else if (k == 1) "GMT-03:30" else "GMT+05:45"))
            for (i in 0 until (if (quick) 4 else 600)) {
                var ms = (r.nextDouble() * 7900000000000L).toLong()
                if (k < 3) ms = ms / 1000 * 1000
                val value = fmt.format(Date(ms))
                if (nativeMode) {
                    check(ContentRules.time(value, if (k == 0) ContentRules.WEATHER else ContentRules.NEWS) == ms, value)
                    if (k == 0) check(ContentRules.time(value, ContentRules.LIBRARY) == ms, "library " + value)
                }
                if (k == 0)
                    check(StremioCloud.timeFallback(value) == ms, "legacy " + value)
                else
                    check(News.parseDate(value) == News.parseDateFallback(value), "parser " + value)
            }
        }
        for (s in arrayOf<String>("2021-02-29T01:02:03Z", "2020-10-11T01:02:03+0300", "2020-10-11T01:02:03", "2020-12-31T00:00:60Z", "2020-12-31T00:00:01.300Z", "2020-12-31T09:17:33Z!"))
            check(ContentRules.time(s, ContentRules.WEATHER) == java.lang.Long.MIN_VALUE, "strict " + s)
        println("Content passed checks=" + checks + " native=" + nativeMode)
    }
}
