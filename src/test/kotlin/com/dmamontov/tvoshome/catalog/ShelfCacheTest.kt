package com.dmamontov.tvoshome

import com.dmamontov.tvoshome.Suggestions.Item
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.nio.charset.StandardCharsets
import java.util.ArrayList
import java.util.Arrays
import java.util.Collections
import java.util.HashMap
import java.util.HashSet
import java.util.Objects
import java.util.Random

/** Synthetic titles only. Never touches an account or a device profile. */
object ShelfCacheTest {
    var checks: Int = 0
    fun check(ok: Boolean, label: String) {
        if (!ok) throw AssertionError(label)
        ++checks
    }

    @Throws(Exception::class)
    fun sample(count: Int): String {
        val rows = JSONArray()
        for (i in 0 until count) {
            val it = Item()
            it.id = if ((i and 1) == 0) Integer.MIN_VALUE + i else Integer.MAX_VALUE - i
            it.providerId = i - 2
            it.title = "Мир 🌏 " + i + " — \"Test\"\\\t\n\u000C\r\b"
            it.type = if (i % 3 == 0) "news" else "movie"
            it.overview = "第一行\nالأخبار " + i + " / Café / \u2028"
            it.year = if (i % 3 == 0) null else "2026"
            it.genres = "Sci-Fi · Action"
            it.backdrop = "https://example.test/img/" + i + ".jpg"
            it.logo = if (i % 4 == 0) "logo" else null
            it.rating = i * 3077 % 10000 / 1000.0
            it.published = 1800000000000L - i
            it.link = if (i % 2 == 0) "" else "https://example.test/?k=1&a=2"
            rows.put(it.toJson())
        }
        return rows.toString()
    }

    @Throws(Exception::class)
    private fun compare(text: String, fast: Boolean) {
        val expected = JSONArray(text)
        val result = ShelfCache.parse(text, true)
        if (NativeCore.READY) {
            check(ShelfCache(false).read0(text) == fast, "decoder choice " + text.length)
        }
        if (expected.length() == 0) {
            check(result == null, "empty")
            return
        }
        check(result!!.stale && result.items.size == expected.length(), "fallback or duplicate prefix")
        for (i in 0 until expected.length()) {
            val a = Item.fromJson(expected.getJSONObject(i))
            val b = result.items.get(i)
            check(a.id == b.id && a.providerId == b.providerId && a.published == b.published, "integer")
            check(java.lang.Double.doubleToLongBits(a.rating) == java.lang.Double.doubleToLongBits(b.rating), "rating")
            check(a.type == b.type && a.title == b.title && a.overview == b.overview, "text")
            check(a.backdrop == b.backdrop && a.logo == b.logo, "images")
            check(a.year == b.year && a.genres == b.genres && a.link == b.link, "metadata")
            check(b.progress == -1f && b.remainingMin == -1 && b.pkg!!.isEmpty() && b.key!!.isEmpty(), "defaults")
        }
    }

    @Throws(Exception::class)
    private fun limits() {
        compare("[]", true)
        compare("[{\"title\":\"\\u0000\\\\\\u00aF\\uD83D\\uDCFA\\/\",\"logo\":\"\",\"rating\":0.12345678901234}]", true)
        compare("[{\"id\":12},{\"id\":23,\"other\":1}]", false)
        compare("[{\"pub\":9223372036854775807,\"id\":123}]", false)
        compare("[{\"title\":\"ok\"}, {\"title\":\"ok2\"}]", false)
        compare("[{\"rating\":1.5E-4}]", false)
        compare("[{\"rating\":-0.25}]", false)
        compare("[{\"id\":\"73\",\"providerId\":null}]", false)
        compare(sample(64), true)
        compare(sample(65), false)
        val large = String(CharArray(4096)).replace('\u0000', 'a')
        compare("[{\"title\":\"" + large + "\\n\"}]", false)
        compare("[{\"title\":\"" + large.substring(1) + "\\n\"}]", true)
        if (!NativeCore.READY) return
        val row = "[{\"title\":\"a\\u0000b\",\"id\":1,\"rating\":5.245,\"pub\":-33}]"
        for (i in 0 until row.length) {
            check(!ShelfCache(false).read0(row.substring(0, i)), "truncated " + i)
        }
        for (bad in arrayOf<String?>("[{\"id\":1,\"id\":2}]", "[{\"title\":\"\\u123Z\"}]", "[{\"id\":02}]", "[{\"rating\":1.}]", "[{\"title\":\"\\x\"}]", "[]tail", "[{\"providerId\":2147483648}]", "[{\"id\":-2147483649}]", "[{\"title\":[]}]", "[{\"pub\":88888888888888888888}]", "[{\"type\":\"bad\n\"}]", "[{},{}]", "[null]")) {
            check(!ShelfCache(false).read0(bad), "decline " + bad)
        }
        check(!ShelfCache(false).read0(String(CharArray(262145))), "length cap")
        check(ShelfCache.candidates0(null, 0, 0, 1) < 0, "null plan")
        check(ShelfCache.candidates0(IntArray(2), 1, 3, 0) < 0, "short plan")
        check(ShelfCache.candidates0(intArrayOf(21, 0, 0), 1, 3, 0) < 0, "pool limit")
        check(ShelfCache.candidates0(intArrayOf(-1, 0, 0), 1, 3, 0) < 0, "pool size")
    }

    @Throws(Exception::class)
    private fun file(dir: File?) {
        val file = File.createTempFile("test-shelf-", ".json", dir)
        try {
            FileOutputStream(file).use({ output -> output.write(sample(16).toByteArray(StandardCharsets.UTF_8)) })
            val stamp = file.lastModified()
            check(!ShelfCache.read(file, 60, stamp + 60)!!.stale, "age boundary")
            check(ShelfCache.read(file, 60, stamp + 61)!!.stale, "stale snapshot")
            check(!ShelfCache.read(file, 60, stamp - 1)!!.stale, "clock skew")
            val titles = ShelfCache.trends(ShelfCache.parse(sample(16), false)!!.items)
            check(titles.size == 10 && Arrays.equals(titles, ShelfCache.readTrends(file)), "file titles")
            FileOutputStream(file).use({ output -> output.write("[{\"title\":\"OK\"},".toByteArray(StandardCharsets.UTF_8)) })
            check(ShelfCache.read(file, 60, stamp) == null, "corrupt cache")
            check(ShelfCache.readTrends(file).size == 0, "corrupt trends")
        } finally
        {
            check(file.delete(), "cleanup")
        }
        check(ShelfCache.read(file, 60, 0) == null, "missing")
    }

    @Throws(Exception::class)
    private fun search() {
        val json = (
            "[{\"type\":\"news\",\"title\":\"Later\"},{\"title\":\"Aa\"}," +
                "{\"title\":\"BB\"},{\"title\":\"Aa\"},{\"title\":\"\"},{\"title\":\"Later\"}," +
                "{\"title\":\"\\u0422\\u0412\"},{\"title\":\"ТВ\"},{\"title\":\"\\\"X\\\"\"}]"
            )
        val items = ShelfCache.parse(json, false)!!.items
        var expected = arrayOf<String>("Aa", "BB", "Later", "ТВ", "\"X\"")
        check(Arrays.equals(expected, ShelfCache.trends(items)), "exact title comparison")
        if (NativeCore.READY) {
            check(Arrays.equals(expected, ShelfCache.trends0(json)), "escaped cached names")
            check((ShelfCache.trends0("[{\"title\":\"" + String(CharArray(2049)).replace('\u0000', 'x') + "\"}]") == null), "oversize title")
            val many = sample(32)
            check(
                Arrays.equals(ShelfCache.trends0(many), ShelfCache.trends(ShelfCache.parse(many, false)!!.items)),
                "first ten"
            )
            check(ShelfCache.trends0(many + "bad") == null, "validate tail after tenth title")
            check(ShelfCache.trends0("[]")!!.size == 0, "empty")
        }
        items.get(1).pkg = "example.player"
        expected = arrayOf<String>("BB", "Later", "ТВ", "\"X\"")
        check(Arrays.equals(expected, ShelfCache.trends(items)), "resume hides later duplicate")
        while (items.size < 65) items.add(items.get(1))
        check(Arrays.equals(expected, ShelfCache.trends(items)), "large legacy cache")
    }

    private fun order(rounds: Int) {
        val random = Random(121)
        for (run in 0 until rounds) {
            val pools = ArrayList<List<Item>>()
            val original = ArrayList<List<Item>>()
            val count = run % 14
            for (i in 0 until count) {
                val size = random.nextInt(if (run % 8 == 0) 24 else 21)
                val pool = ArrayList<Item>()
                for (j in 0 until size) {
                    val it = Item()
                    it.title = (if (random.nextBoolean()) "IМЯ" else "iмя") + random.nextInt(12)
                    pool.add(it)
                }
                pools.add(pool)
                original.add(ArrayList<Item>(pool))
            }
            val seed = random.nextLong()
            val actual = ShelfCache.pick(pools, seed)
            val rng = Random(seed)
            for (pool in original) Collections.shuffle(pool, rng)
            Collections.shuffle(original, rng)
            val seen = HashSet<String>()
            val expected = ArrayList<Item>()
            for (row in 0..2) {
                for (pool in original) {
                    if (expected.size < 10 && row < pool.size) {
                        val it = pool.get(row)
                        if (seen.add(it.title!!.lowercase())) expected.add(it)
                    }
                }
            }
            check(actual == expected, "ordering " + run)
        }
        for (cw in 0..9) {
            for (n in 0..33) {
                val resume = ArrayList<Item>()
                val base = ArrayList<Item>()
                for (i in 0 until cw) resume.add(Item())
                for (i in 0 until n) base.add(Item())
                val expected = ArrayList<Item>(resume.subList(0, Math.min(6, cw)))
                expected.addAll(base)
                check(ShelfCache.mix(if (n == 0) null else base, resume) == expected.subList(0, Math.min(24, expected.size)), "resume " + cw)
                expected.clear()
                for (i in 0 until Math.max(cw, n)) {
                    if (i < cw) expected.add(resume.get(i))
                    if (i < n) expected.add(base.get(i))
                }
                check(ShelfCache.combine(resume, base, true) == expected, "alternate " + cw)
            }
        }
    }

    @Throws(Exception::class)
    private fun genres() {
        val g = JSONArray()
        for (code in arrayOf<String>("other", "act", "zzz", "scf", "rly"))
            g.put(JSONObject().put("shortName", code))
        check("Action · Sci-Fi" == Suggestions.jwGenres(g), "JustWatch")
        check("" == Suggestions.jwGenres(null), "no genres")
        val names = HashMap<Int, String>()
        names.put(1, "Action & Adventure")
        names.put(2, "Sci-Fi & Fantasy")
        check(
            "Sci-Fi · Action" == Suggestions.genreNames(
                JSONArray("[0,2,4,1,2]"),
                FeedRows.Genres(names)
            ),
            "TMDB"
        )
    }

    @Throws(Exception::class)
    @JvmStatic
    fun main(args: Array<String>) {
        val device = args.size > 1
        check(NativeCore.READY == (args.size == 0 || args[0] != "fallback"), "mode")
        compare(sample(16), true)
        limits()
        file(if (device) File(args[1]) else null)
        search()
        order(if (device) 48 else 3500)
        genres()
        println("Shelf cache checks=" + checks + " native=" + NativeCore.READY)
    }
}
