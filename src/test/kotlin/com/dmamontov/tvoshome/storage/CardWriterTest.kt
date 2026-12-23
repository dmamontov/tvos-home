package com.dmamontov.tvoshome

import org.json.JSONArray
import org.json.JSONObject
import java.nio.charset.StandardCharsets
import java.util.ArrayList
import java.util.Arrays
import java.util.Objects
import java.util.Random

/** Synthetic refreshes only. No account, preferences, file or service required. */
object CardWriterTest {
    private var checks: Int = 0
    private var device: Boolean = false

    @Volatile private var sink: Any? = null

    private fun check(ok: Boolean, what: String) {
        if (!ok) throw AssertionError(what + " at " + checks)
        ++checks
    }

    fun shelf(count: Int): List<Suggestions.Item> {
        val items = ArrayList<Suggestions.Item>(count)
        for (i in 0 until count) {
            val card = Suggestions.Item()
            card.id = if (i % 2 == 0) Integer.MIN_VALUE + i else Integer.MAX_VALUE - i
            card.providerId = i + 5
            card.type = if (i % 3 == 0) "news" else "movie"
            card.title = "Серия " + i + " 📺 \t\n\\\"/"
            card.overview = "日本語 — новости \"2026\"\u0000 \u2028\r\nАБВ / A&B"
            card.backdrop = "https://example.invalid/img/" + i
            card.logo = if (i % 2 == 0) null else "/logo.png"
            card.genres = if (i % 3 == 1) "Action · Family" else ""
            card.year = if (i % 3 == 1) "2026" else null
            card.rating = if (i % 3 == 0) 0.0 else 7.0 + i / 100.0
            card.link = if (i % 2 == 0) "" else "app://привет/" + i
            card.published = 1700000000015L - i
            items.add(card)
        }
        return items
    }

    fun cloud(count: Int): List<WatchCloud.Item> {
        val rows = ArrayList<WatchCloud.Item>(count)
        for (i in 0 until count) {
            val it = WatchCloud.Item()
            it.contentId = "tt001234" + i
            it.type = if (i % 2 == 1) "movie" else "series"
            it.videoId = it.contentId + ":2:" + i
            it.title = if (i % 3 == 0) null else "Тест 🎞️ \r\n \u0000 / \"quoted\" \\"
            it.poster = "https://example.invalid/" + i + ".jpg"
            it.season = 2
            it.episode = i
            it.position = i * 97832L
            it.duration = 7200000
            it.lastWatched = 1700000000000L + i
            it.upNext = i % 3 == 0
            rows.add(it)
        }
        return rows
    }

    @Throws(Exception::class)
    private fun same(old: String, current: String) {
        // Desktop org.json uses a different field order and slash quoting.
        check(!device || old == current, "Android exact cache text")
        val a = JSONArray(old)
        val b = JSONArray(current)
        check(a.length() == b.length(), "length")
        for (i in 0 until a.length()) {
            val x = a.getJSONObject(i)
            val y = b.getJSONObject(i)
            check(x.length() == y.length(), "field count")
            val keys = x.keys()
            while (keys.hasNext()) {
                val k = keys.next() as String
                check(x.get(k) == y.get(k), "JSON " + k)
            }
        }
    }

    @Throws(Exception::class)
    private fun verifyShelf(rows: List<Suggestions.Item>) {
        val ref = String(CardWriter.shelfFallback(rows), StandardCharsets.UTF_8)
        val raw = String(CardWriter.shelf(rows)!!, StandardCharsets.UTF_8)
        same(ref, raw)
        val a = ShelfCache.parse(ref, true)
        val b = ShelfCache.parse(raw, true)
        if (rows.isEmpty()) {
            check(a == null && b == null, "empty")
            return
        }
        for (i in rows.indices) {
            val x = a!!.items.get(i)
            val y = b!!.items.get(i)
            check(
                (
                    x.title == y.title && x.overview == y.overview &&
                        x.backdrop == y.backdrop && x.logo == y.logo &&
                        x.type == y.type && x.link == y.link && x.year == y.year &&
                        x.genres == y.genres
                    ),
                "visible recommendation"
            )
            check(
                (
                    x.id == y.id && x.providerId == y.providerId && x.published == y.published &&
                        java.lang.Double.compare(x.rating, y.rating) == 0
                    ),
                "numbers"
            )
        }
    }

    @Throws(Exception::class)
    private fun verifyCloud(items: List<WatchCloud.Item>) {
        val original = CardWriter.cloudFallback(items)
        val text = CardWriter.cloud(items)
        same(original, text!!)
        val old = CloudRows.cached(original)
        val now = CloudRows.cached(text)
        check(old != null && now != null && old.size == now.size, "restore")
        for (i in old!!.indices) {
            val a = old.get(i)
            val b = now!!.get(i)
            check(
                (
                    a.contentId == b.contentId && a.title == b.title &&
                        a.type == b.type && a.videoId == b.videoId &&
                        a.poster == b.poster
                    ),
                "visible episode"
            )
            check(
                (
                    a.season == b.season && a.episode == b.episode && a.position == b.position &&
                        a.duration == b.duration && a.lastWatched == b.lastWatched && a.upNext == b.upNext
                    ),
                "progress"
            )
        }
    }

    @Throws(Exception::class)
    private fun limits() {
        val rows = shelf(3)
        val videos = cloud(3)
        val video = rows.get(1)
        video.genres = null
        video.link = video.genres
        video.backdrop = video.link
        video.type = video.backdrop
        video.year = video.type
        video.overview = video.year
        video.title = video.overview
        video.published = java.lang.Long.MIN_VALUE
        val resume = videos.get(1)
        resume.title = null
        resume.poster = resume.title
        resume.videoId = resume.poster
        resume.type = resume.videoId
        resume.position = java.lang.Long.MAX_VALUE
        resume.duration = java.lang.Long.MIN_VALUE
        resume.episode = Integer.MIN_VALUE
        verifyCloud(videos)
        for (d in doubleArrayOf(-0.0, 0.0, 1.0, 0.75, 1.0e-20, -2.5, java.lang.Double.MAX_VALUE, java.lang.Double.MIN_VALUE)) {
            video.rating = d
            verifyShelf(rows)
        }
        val longText = CharArray(9216)
        Arrays.fill(longText, 'ж')
        video.title = String(longText)
        resume.title = video.title
        verifyCloud(videos)
        verifyShelf(rows)
        video.rating = java.lang.Double.NaN
        try {
            CardWriter.shelf(rows)
            throw AssertionError("NaN")
        } catch (expected: org.json.JSONException) {
            ++checks
        }

        if (!NativeCore.READY) return
        check(CardWriter.shelf0(LongArray(3), arrayOfNulls<String>(8)) == null, "shelf fields")
        check(CardWriter.shelf0(LongArray(2), arrayOfNulls<String>(9)) == null, "shelf values")
        check(CardWriter.cloud0(null, null) == null, "cloud null")
        check(CardWriter.cloud0(LongArray(5), arrayOfNulls<String>(5)) == null, "cloud values")
        check(CardWriter.cloud0(LongArray(390), arrayOfNulls<String>(325)) == null, "row limit")
        val labels = arrayOfNulls<String>(9)
        for (bad in arrayOf<String?>(null, "", "nan", "012", ".1", "0.", "1e", "0,\"id\":7", "one", "3E+", "1 2")) {
            labels[7] = bad
            check(CardWriter.shelf0(LongArray(3), labels) == null, "rating validation")
        }
        labels[7] = "-2.0E-5"
        check(CardWriter.shelf0(LongArray(3), labels) != null, "valid rating")
        labels[1] = "\ud800"
        check(CardWriter.shelf0(LongArray(3), labels) == null, "broken surrogate")
        labels[1] = String(longText)
        check(CardWriter.shelf0(LongArray(3), labels) == null, "oversized card")
        check(CardWriter.cloud0(LongArray(6), arrayOf<String?>(labels[1]!!, null, null, null, null)) == null, "large profile")
        val large = arrayOfNulls<String>(64 * 9)
        val title = labels[1]!!.substring(0, 600)
        for (i in 0..63) {
            large[i * 9 + 1] = title
            large[i * 9 + 7] = "0"
        }
        check(CardWriter.shelf0(LongArray(64 * 3), large) == null, "entire shelf fallback")
    }

    @Throws(Exception::class)
    fun trial(shelf: List<Suggestions.Item>, cloud: List<WatchCloud.Item>, mode: Int) {
        if (mode == 0) sink = CardWriter.shelfFallback(shelf)
        if (mode == 1) sink = CardWriter.shelf(shelf)
        if (mode == 2) sink = CardWriter.cloudFallback(cloud)
        if (mode == 3) sink = CardWriter.cloud(cloud)
    }

    @Throws(Exception::class)
    private fun time() {
        val shelf = shelf(16)
        val cloud = cloud(5)
        val ns = Array<LongArray>(4, { LongArray(11) })
        for (r in -5..10) {
            for (k in 0..3) {
                val mode = (r + 5 + k) % 4
                val start = System.nanoTime()
                trial(shelf, cloud, mode)
                if (r >= 0) ns[mode][r] = System.nanoTime() - start
            }
        }
        for (a in ns) Arrays.sort(a)
        println("Shelf 16 before_ns=" + ns[0][5] + " after_ns=" + ns[1][5])
        println("Cloud 5 before_ns=" + ns[2][5] + " after_ns=" + ns[3][5])
    }

    @Throws(Exception::class)
    @JvmStatic
    fun main(args: Array<String>) {
        device = args.size > 1
        check(NativeCore.READY == (args.size == 0 || "fallback" != args[0]), "mode")
        for (i in intArrayOf(0, 1, 5, 10, 16, 64, 65)) {
            verifyShelf(shelf(i))
            verifyCloud(cloud(i))
        }
        val random = Random(8171)
        for (i in 0 until (if (device) 8 else 99)) {
            val sample = shelf(6)
            val text = StringBuilder()
            for (j in 0..89) {
                val c = random.nextInt(0x110000)
                text.appendCodePoint(if (c >= 0xd800 && c <= 0xdfff) 0xfffd else c)
            }
            sample.get(i % 6).title = text.toString()
            sample.get(i % 6).rating = random.nextDouble() * 10
            verifyShelf(sample)
        }
        limits()
        if (NativeCore.READY && device) time()
        println("Card write checks=" + checks + " native=" + NativeCore.READY)
    }
}
