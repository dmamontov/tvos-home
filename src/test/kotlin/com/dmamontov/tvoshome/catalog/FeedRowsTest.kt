package com.dmamontov.tvoshome

import com.dmamontov.tvoshome.Suggestions.Item
import com.dmamontov.tvoshome.Suggestions.Provider
import org.json.JSONArray
import org.json.JSONObject
import java.util.ArrayList
import java.util.Arrays
import java.util.LinkedHashMap
import java.util.Objects
import java.util.Random

/** Offline catalog responses. No service credentials, network or files. */
object FeedRowsTest {
    private var checks: Int = 0

    @Volatile private var sink: Any? = null
    private fun check(ok: Boolean, tag: String) {
        if (!ok) throw AssertionError(tag + " at " + checks)
        ++checks
    }

    class Input(val source: Int, val json: String, val kind: String, val supported: Boolean) {
        val p: Provider
        val table: FeedRows.Genres?

        init {
            p = if (source == FeedRows.CINEMETA) Suggestions.STREMIO else Suggestions.PROVIDERS.get(0)
            val names = LinkedHashMap<Int, String>()
            names.put(3, "Action & Adventure")
            names.put(7, "Sci-Fi & Fantasy")
            names.put(1295, "Reality")
            table = if (source == FeedRows.TMDB) FeedRows.Genres(names) else null
        }

        @Throws(Exception::class)
        fun original(): List<Item> {
            if (source == FeedRows.JUSTWATCH) return Suggestions.justWatchFallback(json, p, kind)
            if (source == FeedRows.CINEMETA) return Suggestions.cinemetaFallback(json, kind)
            return Suggestions.tmdbFallback(json, p, kind, table!!)
        }

        @Throws(Exception::class)
        fun add(batch: FeedRows): Boolean {
            return batch.add(json, source, p, kind, table)
        }
    }

    @Throws(Exception::class)
    fun sample(source: Int, count: Int, kind: String, id: Int): Input {
        val array = JSONArray()
        for (n in 0 until count) {
            val key = "tt" + id + "-" + n
            val title = (if (n % 5 == 0) "DUP" else if (n % 7 == 0) "dup" else "Ж 🐱 " + key)
            val overview = "Мир \" / \\ \n\u0000 東京 🐈🎥\t " + n
            val row = JSONObject()
            if (source == FeedRows.JUSTWATCH) {
                val content = JSONObject().put("title", title).put("shortDescription", overview)
                    .put("originalReleaseYear", if (n % 3 == 0) -1 else 2000 + n)
                    .put("scoring", JSONObject().put("imdbScore", if (n % 3 == 0) JSONObject.NULL else 7.123))
                    .put("genres", JSONArray(("[{\"shortName\":\"bad\"},{\"shortName\":\"act\"}," + "{\"shortName\":\"scf\"},{\"shortName\":\"drm\"}]")))
                    .put(
                        "backdrops",
                        if (n % 8 == 7)
                            JSONArray()
                        else
                            JSONArray().put(
                                JSONObject()
                                    .put("backdropUrl", "/path/{profile}/" + n + ".{format}")
                            ).put(JSONObject())
                    )
                val offers = JSONArray()
                for (provider in arrayOf<String>("wrong", "netflix", "netflix")) {
                    offers.put(
                        JSONObject().put("standardWebURL", "https://example.test/" + offers.length())
                            .put("package", JSONObject().put("technicalName", provider))
                    )
                }
                row.put(
                    "node",
                    JSONObject().put("offers", offers).put("id", if (n == 1) "polygenelubricants" else key)
                        .put("content", content)
                )
            } else if (source == FeedRows.CINEMETA) {
                row.put("id", if (n % 10 == 8) "skip" else key).put("name", title).put("description", overview)
                    .put("background", if (n % 9 == 6) "" else "/img/" + n).put("logo", "/logo/" + n)
                    .put("year", 2001).put("imdbRating", if (n % 3 == 0) "8.13" else "9.2")
                    .put("genres", if (n % 3 == 0) JSONArray("[\"\",\"Ж\",null]") else JSONArray().put("Action"))
                if (n % 2 == 0) row.put("releaseInfo", if (n % 4 == 0) "123" else "2020–2021")
            } else {
                row.put("id", if (n == 0) Integer.MIN_VALUE else n).put("name", title).put("title", "Film " + title)
                    .put("overview", overview).put("vote_average", if (n % 4 == 0) 0 else 8.174)
                    .put("first_air_date", "2011-03-26").put("release_date", "1999-11-03")
                    .put("backdrop_path", if (n % 8 == 6) JSONObject.NULL else "/abc/" + n)
                    .put("genre_ids", JSONArray(if (n % 2 == 0) "[1,7,3,4]" else "[1295,1295]"))
            }
            array.put(row.put("unused", JSONArray("[null,true,false,{\"sample\":\"\\/\",\"x\":-1.95e-6}]")))
        }
        val json = if (source == 0)
            "{\"data\":{\"popularTitles\":{\"edges\":" + array + "}}}"
        else if (source == 1) "{\"metas\":" + array + "}" else "{\"results\":" + array + "}"
        return Input(source, json, kind, true)
    }

    @Throws(Exception::class)
    fun compare(seed: Long, vararg sources: Input) {
        val expected = ArrayList<List<Item>>()
        val batch = FeedRows(seed)
        var n = 0
        for (src in sources) {
            expected.add(src.original())
            check(
                src.add(batch) == (NativeCore.READY && n < 12 && src.supported),
                "parse " + src.source + " pool " + n + " size " + src.json.length
            )
            ++n
        }
        // Independent Java shuffle, title de-duplication and round-robin.
        val rng = Random(seed)
        for (pool in expected) java.util.Collections.shuffle(pool, rng)
        java.util.Collections.shuffle(expected, rng)
        val out = ArrayList<Item>()
        val seen = java.util.HashSet<String>()
        for (i in 0..2)
            for (pool in expected) {
                if (i < pool.size && out.size < 10 && seen.add(pool.get(i).title!!.lowercase()))
                    out.add(pool.get(i))
            }
        val actual = batch.pick()
        check(out.size == actual.size, "count")
        for (i in out.indices) {
            val a = out.get(i)
            val b = actual.get(i)
            check(a.id == b.id && a.providerId == b.providerId && a.type == b.type, "selection")
            check(a.title == b.title && a.overview == b.overview, "text")
            check(java.lang.Double.doubleToLongBits(a.rating) == java.lang.Double.doubleToLongBits(b.rating), "rating")
            check(a.year == b.year && a.genres == b.genres, "details")
            check(a.link == b.link && a.logo == b.logo && a.backdrop == b.backdrop, "art")
            check(
                a.published == b.published && a.progress == b.progress && a.remainingMin == b.remainingMin,
                "defaults"
            )
        }
    }

    @Throws(Exception::class)
    private fun test(device: Boolean) {
        val all = arrayOfNulls<Input>(15)
        val counts = intArrayOf(0, 1, 2, 3, 4, 6, 7, 9, 12, 15, 18, 20, 22, 28, 31)
        for (i in all.indices) {
            all[i] = sample(i % 3, counts[i], if (i % 2 == 0) "tv" else "movie", i)
            compare(i.toLong(), all[i]!!)
        }
        val odd = Input(2, ("{\"results\":[{\"id\":1,\"backdrop_path\":\"q\"}," + "{\"id\":\"2\",\"backdrop_path\":\"t\",\"name\":\"second\"}]}"), "tv", false)
        compare(8, all[9]!!, odd, all[10]!!, all[14]!!)
        compare(3, Input(2, ("{\"results\":[{\"id\":3,\"title\":\"A\"," + "\"backdrop_path\":\"q\",\"vote_average\":1.2e-5}]}"), "movie", false))
        compare(-1, Input(1, (" { \"m\\u0065tas\" : [ { \"id\":\"ttA\",\"background\":\"/а\"," + " \"description\":\"\\ud83d\\ude00\",\"releaseInfo\":2024 } ] } "), "tv", true))
        compare(5, Input(1, "{\"metas\":[{\"id\":\"ttA\",\"background\":\"x\",\"logo\":null}]}", "tv", false))
        compare(75, Input(1, "{\"metas\":[{\"id\":\"ttA\",\"background\":\"x\",\"imdbRating\":\"N/A\"}]}", "tv", false))
        compare(3, Input(0, "{\"data\":{\"popularTitles\":{\"edges\":[{\"node\":{\"content\":{}}}]}}}", "movie", true))
        compare(4, Input(2, "{\"results\":[]}", "tv", true))
        compare(13, Input(2, "{}", "tv", false))
        val nested = StringBuilder("0")
        for (i in 0..17) nested.insert(0, '[').append(']')
        compare(7, Input(1, "{\"unused\":" + nested + ",\"metas\":[]}", "movie", false))
        compare(
            9,
            Input(
                2,
                (
                    "{\"results\":[{\"id\":1,\"backdrop_path\":\"x\",\"title\":\"" +
                        String(CharArray(8192)).replace('\u0000', 'a') + "\\t\"}]}"
                    ),
                "movie",
                false
            )
        )
        compare(
            5,
            Input(
                0,
                (
                    "{\"data\":{\"popularTitles\":{\"edges\":[{\"node\":{\"id\":\"q\"," +
                        "\"content\":{\"backdrops\":[{\"backdropUrl\":\"x\"}]}," +
                        "\"offers\":[{\"package\":{\"technicalName\":\"netflix\"}}," +
                        "{\"package\":{\"technicalName\":\"netflix\"},\"standardWebURL\":\"unused\"}]}}]}}}"
                    ),
                "tv",
                true
            )
        )
        compare(java.lang.Long.MIN_VALUE, *all.requireNoNulls())
        compare(java.lang.Long.MAX_VALUE, *Arrays.copyOfRange<Input>(all, 3, 15))
        val r = Random(517)
        for (run in 0 until (if (device) 8 else 140)) {
            val pool = arrayOfNulls<Input>(r.nextInt(13))
            for (j in pool.indices) pool[j] = if (r.nextInt(7) == 0) odd else all[r.nextInt(all.size)]
            compare(r.nextLong(), *pool.requireNoNulls())
        }
        for (logos in arrayOf<String?>("[]", "[{\"file_path\":\"one\"}]", "[{\"file_path\":\"\\/initial\"},{\"file_path\":\"\\/next\"},{\"file_path\":\"\\u0410\\/logo\",\"iso_639_1\":\"en\"}]", "[{\"file_path\":\"one\",\"iso_639_1\":null},{\"file_path\":\"en/\\u00fe\",\"iso_639_1\":\"en\"}]", "[{\"file_path\":\"x\"},{\"file_path\":\"y\"}]", "[{}, {\"iso_639_1\":\"en\"},null]", "[{\"file_path\":null}]", "[{\"file_path\":\"x\",\"skip\":[1.0e3,[],{}]}]")) {
            val json = "{\"logos\":" + logos + "}"
            check(Suggestions.logoFallback(json) == FeedRows.logo(json), "logo")
        }
        for (bad in arrayOf<String>("", "{\"metas\":[{\"id\":\"tt\",\"background\":\"q\"},", "{\"metas\":[]} !! invalid", "{\"metas\":[null]}")) {
            val broken = Input(1, bad, "tv", false)
            var rejected = false
            try {
                broken.original()
            } catch (e: Exception) {
                rejected = true
            }

            var actual = false
            try {
                broken.add(FeedRows(0))
            } catch (e: Exception) {
                actual = true
            }

            check(actual == rejected, "invalid input")
        }
    }

    @Throws(Exception::class)
    fun run(src: Input, count: Int, java: Boolean) {
        for (i in 0 until count) {
            if (java) {
                val pools = ArrayList<List<Item>>()
                pools.add(src.original())
                sink = ShelfCache.pick(pools, i.toLong())
            } else {
                val batch = FeedRows(i.toLong())
                if (!src.add(batch)) throw AssertionError("JNI required")
                sink = batch.pick()
            }
        }
    }

    @Throws(Exception::class)
    private fun dictionaries() {
        for (n in intArrayOf(0, 1, 12, 128, 129)) {
            val entries = JSONArray()
            val expected = LinkedHashMap<Int, String>()
            for (i in 0 until n) {
                val id = 101 - i % 110
                val name = if (i % 3 == 0)
                    "Action & Adventure " + i + " / Sci-Fi & Fantasy"
                else if (i % 3 == 1) "Драма " + i + " 🍿" else "\"Sci-Fi & Fantasy\" Action & Adventure"
                entries.put(JSONObject().put("name", name).put("id", id).put("ignored", JSONArray()))
                expected.put(id, Suggestions.displayGenre(name))
            }
            val json = JSONObject().put("genres", entries).toString()
            if (NativeCore.READY) check((FeedRows.genres0(json) != null) == (n <= 128), "bounded genre parser")
            val found = FeedRows.genres(json)
            check(found!!.names.size == expected.size && found.ids.size == expected.size, "genre count")
            var i = 0
            for (pair in expected.entries) {
                check(found.ids[i] == pair.key && found.names[i] == pair.value, "genre order")
                ++i
            }
        }
        val escaped = ("{\"genres\":[{\"id\":1,\"name\":\"\\u0041ction & Adventure\"}," + "{\"name\":\"\\u041c\\u0438\\u0440\",\"id\":2}]}")
        val named = FeedRows.genres(escaped)
        check("Action" == named!!.find(1) && "Мир" == named.find(2) && named.find(0) == null, "escapes")
        if (NativeCore.READY) {
            check(FeedRows.genres0(escaped + "x") == null, "invalid trailing token")
            check(FeedRows.genres0("{\"genres\":[{\"id\":1}]}") == null, "absent name")
            check(FeedRows.genres0("{\"genres\":[{\"id\":\"1\",\"name\":\"A\"}]}") == null, "string id")
        }
        val fallback = FeedRows.genres("{\"genres\":[{\"id\":\"1\",\"name\":\"A\"}]}")
        check("A" == fallback!!.find(1), "coercion")
    }

    private fun paths() {
        val row = Item()
        row.type = "tv"
        row.providerId = 8
        val path = "/abc_01-p.jpg"
        for (size in arrayOf<String>("w1280", "w500", "w300")) {
            check(ShelfArt.path(path, size, true, row) == "https://image.tmdb.org/t/p/" + size + path, "TMDB")
        }
        for (other in arrayOf<String?>(null, "", "/", "/.nomedia", "/data/user/0/test", "//media", "/a?b", "/../a.jpg", "file:///path.png", "content://photos", "https://example.test/test")) {
            check(ShelfArt.path(other, "w1280", true, row) === other, "keep path")
        }
        check(ShelfArt.path(path, "w1280", false, row) === path, "other provider")
        row.pkg = "example.player"
        check(ShelfArt.path(path, "w1280", true, row) === path, "resume file")
        row.pkg = ""
        row.type = "news"
        check(ShelfArt.path(path, "w1280", true, row) === path, "news file")
    }

    @Throws(Exception::class)
    @JvmStatic
    fun main(args: Array<String>) {
        val device = args.size > 1
        check(NativeCore.READY == (args.size == 0 || args[0] != "fallback"), "mode")
        paths()
        dictionaries()
        test(device)
        println("Feed checks=" + checks + " native=" + NativeCore.READY)
        if (!device || !NativeCore.READY) return
        for (source in 0..2) {
            val data = sample(source, if (source == 1) 100 else 20, "tv", 3)
            for (java in booleanArrayOf(true, false)) {
                run(data, 3, java)
                val samples = LongArray(7)
                for (t in samples.indices) {
                    val start = System.nanoTime()
                    run(data, 3, java)
                    samples[t] = (System.nanoTime() - start) / 3
                }
                Arrays.sort(samples)
                println("feed=" + source + " java=" + java + " medianNs=" + samples[3])
            }
        }
    }
}
