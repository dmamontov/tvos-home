package com.dmamontov.tvoshome

import com.dmamontov.tvoshome.WatchCloud.Item
import org.json.JSONArray
import org.json.JSONObject
import java.util.Arrays
import java.util.Objects
import java.util.Random

/** Offline synthetic provider rows and private cache text. No account or network. */
object CloudRowsTest {
    var checks: Int = 0

    private fun check(ok: Boolean, label: String) {
        if (!ok) throw AssertionError(label + " at " + checks)
        ++checks
    }

    @Throws(Exception::class)
    fun row(id: String, i: Int, time: Long, pos: Long): JSONObject {
        return JSONObject().put("content_id", id).put("content_type", "series")
            .put("video_id", id + ":1:" + i).put("season", if (i % 3 == 0) JSONObject.NULL else 1)
            .put("episode", i).put("position", pos).put("duration", 1200000L)
            .put("last_watched", time).put("active", true).put("label", "Тест 🎬 \"\\\n")
    }

    @Throws(Exception::class)
    fun progress(length: Int, seed: Int): String {
        val r = Random(seed.toLong())
        val rows = JSONArray()
        for (i in 0 until length) {
            val id = (if (i % 7 == 1) "фильм/\"🎬" else "tmdb:") + r.nextInt(63)
            rows.put(row(id, i, 1700000000000L + r.nextInt(16), r.nextInt(1300000).toLong()))
        }
        return rows.toString()
    }

    @Throws(Exception::class)
    fun cache(count: Int): String {
        val rows = JSONArray()
        for (i in 0 until count) {
            rows.put(
                JSONObject().put("id", "tmdb:" + i).put("type", if (i % 2 == 0) "movie" else "series")
                    .put("video", "tmdb:" + i + ":3:7").put("title", "Ёж \\\"🎬\" #" + i)
                    .put("poster", "https://example.invalid/a/" + i).put("s", 3).put("e", 7)
                    .put("pos", 0).put("dur", 4610000L).put("at", 1700000000000L + i)
                    .put("next", i % 2 != 0)
            )
        }
        return rows.toString()
    }

    @Throws(Exception::class)
    fun library(count: Int): String {
        val a = JSONArray()
        for (i in 0 until count)
            a.put(
                JSONObject().put("content_id", "tt" + i).put("name", "Серия " + i + " 🎬")
                    .put("poster", if (i == 12) JSONObject.NULL else "https://example.invalid/img/" + i)
                    .put("updated_at", "2026-02-01T01:12:34Z")
            )
        return a.toString()
    }

    @Throws(Exception::class)
    fun metadata(count: Int): String {
        val `object` = JSONObject()
        for (i in 0 until count)
            `object`.put(
                "tt" + i,
                JSONObject().put("t", "Название #" + i)
                    .put("p", "https://example.invalid/img/" + i)
            )
        return `object`.toString()
    }

    private fun compare(reference: List<Item>?, actual: List<Item>?) {
        if (reference == null) {
            check(actual == null, "invalid row")
            return
        }
        check(actual != null && reference.size == actual.size, "count")
        for (i in actual!!.indices) {
            val a = reference.get(i)
            val b = actual.get(i)
            check(a.contentId == b.contentId && a.baseId() == b.baseId(), "id")
            check(a.type == b.type && a.videoId == b.videoId, "type")
            check(a.title == b.title && a.poster == b.poster, "art")
            check(a.season == b.season && a.episode == b.episode, "episode")
            check(
                (
                    a.position == b.position && a.duration == b.duration && a.lastWatched == b.lastWatched &&
                        a.upNext == b.upNext
                    ),
                "position"
            )
        }
    }

    fun direct(text: String?, limit: Int, cache: Boolean): Boolean {
        return CloudRows(cache).items0(text, if (cache) CloudRows.CACHE else CloudRows.PROGRESS, limit, 60000, .9)
    }

    @Throws(Exception::class)
    private fun ordering(device: Boolean) {
        val rows = JSONArray().put(row("a", 1, 2, 60000)).put(row("b", 2, 9, 100000))
            .put(row("a", 3, 9, 1079999)).put(row("a", 4, 9, 80000)).put(row("c", 5, 10, 59999))
            .put(row("d", 6, 12, 1080000)).put(row("", 7, 13, 100000))
            .put(row("e", 8, 1, 120000).put("duration", 0)).toString()
        val ordered = CloudRows.progress(rows, 5)
        check(ordered.size == 2 && ordered.get(0).episode == 3 && ordered.get(1).episode == 2, "ties")
        if (NativeCore.READY) check(direct(rows, 5, false), "direct progress")
        for (trial in 0 until (if (device) 6 else 65)) {
            val count = if (trial == 0) 200 else if (trial == 1) 0 else trial * 29 % 200
            val json = progress(count, trial).replace("tmdb:", "t\\u006ddb:")
            val limit = if (trial % 2 == 0) 5 else trial % 21
            if (NativeCore.READY) check(direct(json, limit, false), "selection")
            compare(CloudRows.progressFallback(json, limit), CloudRows.progress(json, limit))
        }
        for (text in arrayOf<String>(" [ { \"content_id\" : \"a\", \"position\":100001, \"duration\":400000 } ] ", "[{\"content_id\":\"b\",\"position\":60000,\"duration\":100000,\"last_watched\":null}]", rows.replace("60000", "\"60000\""), rows.replace("60000", "60000.0"), progress(201, 6), rows.replace("\"active\":true", "\"active\":{\"x\":4}")))
            compare(CloudRows.progressFallback(text, 5), CloudRows.progress(text, 5))
        if (NativeCore.READY) {
            check(!direct("[" + row("a", 1, 2, 70000) + ",{", 5, false), "bad tail")
            check(!direct("[{\"content_id\":\"a\",\"content_id\":\"b\"}]", 5, false), "duplicate")
            check(!direct("[{\"content_id\":\"\\q\"}]", 5, false), "escape")
            check(!direct(progress(201, 2), 5, false), "limit")
            check(!direct(rows, 21, false) && !direct(null, 5, false), "bounds")
        }
    }

    @Throws(Exception::class)
    private fun saved() {
        val text = cache(5)
        if (NativeCore.READY) check(direct(text, 0, true), "cache")
        for (raw in arrayOf<String>(text, "[]", "[{\"id\":\"\"}]", "[{\"id\":\"tt:1\",\"type\":\"\"}]", "[{\"id\":\"tmdb:3:2:4\",\"title\":\"\\u0410\\/\"}]", cache(21), text.substring(0, text.length - 1) + ",{\"id\":\"old\",\"future\":true}]", "[{\"id\":\"x\"},{\"other\":2}]", "[{\"id\":\"x\",\"next\":1}]", "[null]", "["))
            compare(CloudRows.cachedFallback(raw), CloudRows.cached(raw))
        val t = Item()
        for (id in arrayOf<String>("tmdb:", "tmdb:1:2:3", "tmdb::2", "a:b", "🎬", "", "tt4977", ":1")) {
            t.contentId = id
            val base = if (id.startsWith("tmdb:"))
                "tmdb:" + id.substring(5).split((":").toRegex()).toTypedArray()[0]
            else
                id.split((":").toRegex()).toTypedArray()[0]
            check(t.baseId() == base, "base id")
        }
    }

    @Throws(Exception::class)
    private fun titles() {
        val ids = arrayOf<String>("tt12", "missing", "tt73", "tt12", "tt499")
        val raw = library(500)
        val expected = arrayOf<String?>("Серия 12 🎬", "", null, null, "Серия 73 🎬", "https://example.invalid/img/73", "Серия 12 🎬", "", "Серия 499 🎬", "https://example.invalid/img/499")
        check(Arrays.equals(expected, CloudRows.library(raw, ids)), "library")
        if (NativeCore.READY) {
            val out = arrayOfNulls<String>(ids.size * 2)
            check(CloudRows.titles0(raw, ids, out, false) && Arrays.equals(out, expected), "direct library")
            check(!CloudRows.titles0(raw, ids, arrayOfNulls<String>(2), false), "bad output")
            check(!CloudRows.titles0(raw, arrayOf<String?>(null), arrayOfNulls<String>(2), false), "null id")
            check(!CloudRows.titles0(library(501), ids, out, false), "library bounds")
        }
        val newer = "[{\"content_id\":\"a\",\"name\":\"first\"},{\"name\":\"last\",\"content_id\":\"a\"}]"
        check("last" == CloudRows.library(newer, arrayOf<String>("a"))[0], "last library match")
        val partial = "[{\"content_id\":\"a\",\"name\":\"first\"},false,{\"name\":\"last\",\"content_id\":\"a\"}]"
        check("first" == CloudRows.library(partial, arrayOf<String>("a"))[0], "partial")
        val json = metadata(100)
        if (NativeCore.READY) check(CloudRows.titles0(json, ids, arrayOfNulls<String>(10), true), "metadata")
        val meta = CloudRows.Metadata(json, ids)
        val a = Item()
        check(meta.fill(0, a) && a.title == "Название #12", "cached title")
        check(!meta.fill(1, Item()) && meta.changes() == null, "unmodified")
        a.title = "Новая запись"
        a.poster = "p"
        meta.update(0, a)
        val duplicate = Item()
        check(meta.fill(3, duplicate) && duplicate.title == a.title, "immediate update")
        val retained = JSONObject(meta.changes())
        check(retained.length() == 100 && retained.getJSONObject("tt73").getString("t") == "Название #73", "retain")
        val legacy = CloudRows.Metadata("{\"tt12\":{\"t\":\"old\",\"additional\":1}}", ids)
        check(legacy.fill(0, a) && a.title == "old", "legacy")
        legacy.update(2, duplicate)
        check(JSONObject(legacy.changes()).getJSONObject("tt12").getInt("additional") == 1, "legacy untouched")
    }

    @Throws(Exception::class)
    private fun metadataWrites(device: Boolean) {
        val ids = arrayOf<String>("tt3", "b\"/🎬", "tt3", "tt1", "", "added")
        val large = metadata(200)
        for (raw in arrayOf<String>("{}", " \t{ }\n", "{\"tt\\u0033\":{},\"tt1\":{\"p\":\"\"}}", large)) {
            val meta = CloudRows.Metadata(raw, ids)
            val expected = JSONObject(raw)
            check(meta.changes() == null, "no change")
            for (slot in intArrayOf(1, 0, 4, 3, 2, 5, 3)) {
                val it = Item()
                it.title = if (slot == 5) null else "Ёж / ✅ \"📺\"\u0000\n" + slot
                it.poster = if (slot == 2) null else "poster\\" + slot
                expected.put(ids[slot], JSONObject().put("t", it.title).put("p", it.poster))
                meta.update(slot, it)
                val encoded = meta.changes()
                check(encoded == meta.changes(), "repeat write")
                if (device && (raw == large || raw == "{}"))
                    check(expected.toString() == encoded, "Android bytes")
                val got = JSONObject(encoded)
                check(got.length() == expected.length(), "preserve size")
                val keys = expected.keys()
                while (keys.hasNext()) {
                    val key = keys.next() as String
                    val a = expected.getJSONObject(key)
                    val b = got.getJSONObject(key)
                    check(
                        (
                            a.length() == b.length() && a.optString("t") == b.optString("t") &&
                                a.optString("p") == b.optString("p")
                            ),
                        "preserve metadata"
                    )
                }
                val read = Item()
                val other = if (slot == 2) 0 else if (slot == 0) 2 else slot
                check(meta.fill(other, read) == (it.title != null), "duplicate id")
                check(read.poster == (if (it.poster == null) "" else it.poster), "poster")
            }
        }
        val huge = CharArray(9000)
        Arrays.fill(huge, 'z')
        val it = Item()
        it.title = String(huge)
        val overflow = CloudRows.Metadata(large, ids)
        overflow.update(1, it)
        it.title = "another"
        overflow.update(3, it)
        val retained = JSONObject(overflow.changes())
        check(
            (
                retained.length() == 201 && retained.getJSONObject(ids[1]).getString("t").length == 9000 &&
                    "another" == retained.getJSONObject("tt1").getString("t")
                ),
            "fallback replays edits"
        )
        if (!NativeCore.READY) return
        val values = arrayOf<String?>("tt2", "Title", null, "tt3", "Film", "poster")
        val out = CloudRows.merge0(large, values, 2)
        check(out != null && JSONObject(out).length() == 200, "native large cache")
        check(CloudRows.merge0("{}", values, 3) == null, "short triples")
        check(CloudRows.merge0("{}", values, 0) == null, "zero changes")
        check(CloudRows.merge0("{}", values, 21) == null, "too many changes")
        check(CloudRows.merge0("{\"tt2\":{},\"tt2\":{}}", values, 1) == null, "duplicate key")
        check(CloudRows.merge0("{\"tt2\":{},\"a\":{\"new\":1}}", values, 1) == null, "unknown key")
        check(CloudRows.merge0("{\"tt2\":{}}bad", values, 1) == null, "invalid tail")
        check(CloudRows.merge0("{}", arrayOf<String?>(null, "t", "p"), 1) == null, "null key")
        values[3] = values[0]
        check(CloudRows.merge0("{}", values, 2) == null, "duplicate changes")
        values[2] = String(huge)
        check(CloudRows.merge0("{}", values, 1) == null, "large poster")
    }

    @Throws(Exception::class)
    fun stremio(meta: Boolean, count: Int, seed: Int): String {
        val result = JSONArray()
        val r = Random(seed.toLong())
        for (i in 0 until count) {
            val id = "tt" + i + (if (i % 17 == 1) "\\/🚀" else "")
            val stamp = if (i % 6 == 1) "2026-11-02T20:15:31.123Z" else java.lang.Long.valueOf(r.nextInt(40).toLong())
            if (meta) {
                result.put(JSONArray().put(id).put(stamp))
            } else {
                val state = JSONObject().put("video_id", id + ":2:" + i)
                    .put("timeOffset", if (i % 5 == 0) 0 else if (i % 4 == 1) 1000 else 1001)
                    .put("duration", i + 4000).put("lastWatched", if (i % 7 == 0) JSONObject.NULL else stamp)
                result.put(
                    JSONObject().put("_id", id).put("state", state).put("_mtime", stamp)
                        .put("name", "Серия 🎞️ #" + i).put("poster", if (i % 2 == 1) JSONObject.NULL else "https://example.invalid")
                        .put("type", if (i % 11 == 1) "tv" else if (i % 8 == 0) "other" else "series")
                        .put("removed", i % 3 == 1).put("temp", i % 6 == 1)
                        .put("behaviorHints", JSONObject().put("isLive", i % 10 == 1))
                        .put("posterShape", "poster")
                )
            }
        }
        return JSONObject().put("result", result).put("error", JSONObject.NULL).toString()
    }

    @Throws(Exception::class)
    private fun streamed(device: Boolean) {
        for (n in if (device) intArrayOf(0, 60, 137) else intArrayOf(0, 1, 5, 59, 60, 61, 127, 340, 1203)) {
            val meta = stremio(true, n, 5 + n)
            val lib = stremio(false, n, 5 + n)
            val fromMeta = JSONObject(meta).getJSONArray("result")
            val fromLib = JSONObject(lib).getJSONArray("result")
            var ids: JSONArray? = CloudRows.latest(meta, 60)
            check((ids != null) == NativeCore.READY, "meta path")
            if (ids == null) ids = StremioCloud.latestIds(fromMeta)
            check(ids.toString() == StremioCloud.latestIds(fromMeta).toString(), "sixty ids")
            for (limit in intArrayOf(0, 1, 5, 20)) {
                var selected: List<Item>? = CloudRows.stremio(lib, limit)
                check((selected != null) == NativeCore.READY, "program path")
                if (selected == null) selected = StremioCloud.selectItems(fromLib, limit)
                compare(StremioCloud.selectItems(fromLib, limit), selected)
            }
        }
        for (response in arrayOf<String?>("{\"result\":[],\"error\":{\"code\":7}}", "{\"error\":{},\"result\":[]}", "{\"result\":null}", "{\"result\":[],\"result\":[]}", "{\"result\":[]}junk", "{\"result\":[", "{}", "{\"result\":[null]}")) {
            check(CloudRows.latest(response, 60) == null, "invalid meta")
            check(CloudRows.stremio(response, 5) == null, "invalid result")
        }
        if (NativeCore.READY) {
            val selection = ("{\"result\":[{\"_id\":\"a\",\"state\":{\"timeOffset\":12}}," + "{\"_id\":\"b\",\"state\":{\"timeOffset\":3000,\"video_id\":null}}]}")
            compare(
                StremioCloud.selectItems(JSONObject(selection).getJSONArray("result"), 5),
                CloudRows.stremio(selection, 5)
            )
            check(CloudRows.stremio(selection.replace("12", "\"12\""), 5) == null, "legacy offsets")
            check(CloudRows.latest0("{\"result\":[]}", arrayOfNulls<String>(61)) < 0, "oversize ids")
            check(CloudRows.latest("{\"result\":[[\"e\",\"yesterday\"]]}", 60) == null, "legacy date")
            check(CloudRows.stremio("{\"result\":[{\"_id\":\"x\",\"extra\":[{}]}]}", 5) == null, "nested extra")
            check(CloudRows.stremio(selection.replace("]}", "],\"error\":{\"code\":7}}"), 5) == null, "late error")
        }
    }

    @Throws(Exception::class)
    private fun profiles() {
        val source = (
            "[{\"profile_index\":6,\"name\":\"  Гость 🧭 \\t\"}," +
                "{\"profile_index\":2,\"name\":null ,\"extra\":true}," +
                "{\"name\":\" A\\\"/B \",\"profile_index\":2},{\"profile_index\":0}," +
                "{\"profile_index\":7},{\"profile_index\":1,\"name\":\"\\u0414ом\"}]"
            )
        val profiles = CloudProfiles.response(source)
        check(profiles.rows.size == 4, "profile count")
        val expected = intArrayOf(1, 2, 2, 6)
        val names = arrayOf<String>("Дом", "", "A\"/B", "Гость 🧭")
        val reread = CloudProfiles.cached(profiles.encoded!!)
        val encoded = JSONArray(profiles.encoded)
        for (i in expected.indices) {
            val row = profiles.rows.get(i)
            check(row.index == expected[i] && names[i] == row.name, "profile tie and whitespace")
            check(reread.get(i).index == row.index && row.name == reread.get(i).name, "profile cache")
            check((encoded.getJSONObject(i).getInt("i") == row.index && encoded.getJSONObject(i).getString("n") == row.name), "cache schema")
        }
        val saved = "[{\"i\":5,\"n\":\"  x  \"},{\"i\":3}]"
        val ordered = CloudProfiles.cached(saved)
        check(ordered.get(0).name == "  x  " && ordered.get(1).index == 3, "saved order")
        check(CloudProfiles.cached("[{\"i\":1},{}]").size == 1, "legacy prefix")
        check(
            CloudProfiles.response("[{\"profile_index\":\"4\",\"name\":123}]").rows.get(0)
                .name == "123",
            "legacy coercion"
        )
        val seven = (
            "[{\"profile_index\":1}" + java.util.Collections.nCopies<String>(
                6,
                ",{\"profile_index\":1}"
            ).joinToString("") + "]"
            )
        check(CloudProfiles.response(seven).rows.size == 7, "preserve extra rows")
        if (NativeCore.READY) {
            var direct = CloudProfiles()
            check(direct.read0(source, false) != null && direct.rows.size == 4, "native profiles")
            direct = CloudProfiles()
            check(direct.read0(saved, true) === saved && direct.rows.size == 2, "native saved profiles")
            for (bad in arrayOf<String>(source + "!", source.substring(0, source.length - 1), seven, "[{\"profile_index\":1,\"profile_index\":2}]", "[{\"profile_index\":1,\"extra\":[]}]")) {
                direct = CloudProfiles()
                check(direct.read0(bad, false) == null && direct.rows.isEmpty(), "atomic fallback")
            }
        }
    }

    @Throws(Exception::class)
    @JvmStatic
    fun main(args: Array<String>) {
        check(NativeCore.READY == (args.size == 0 || "fallback" != args[0]), "mode")
        profiles()
        ordering(args.size > 1)
        saved()
        titles()
        metadataWrites(args.size > 1)
        streamed(args.size > 1)
        println("Cloud rows checks=" + checks + " native=" + NativeCore.READY)
    }
}
