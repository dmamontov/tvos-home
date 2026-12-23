package com.dmamontov.tvoshome

import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.nio.charset.StandardCharsets
import java.util.Arrays
import java.util.Random

/** Synthetic snapshots in a temporary directory. No media sessions or real profiles. */
object WatchWriteTest {
    const val KEY: String = "app|🎞 / Сезон"
    const val TITLE: String = "🎞 / Сезон"
    const val ART: String = "https://example.invalid/a"
    const val LINK: String = "vnd.youtube://тест?x=\"&b=\\"
    const val SUB: String = "日本語\t\u0000\n\"э"
    const val NOW: Long = 1760000000123L
    private var checks: Int = 0
    private var device: Boolean = false

    fun check(ok: Boolean, name: String) {
        if (!ok) throw AssertionError(name + " at " + checks)
        ++checks
    }

    @Throws(Exception::class)
    fun head(text: String, pos: Long, dur: Long): JSONObject {
        return JSONObject().put("key", KEY).put("pkg", "app").put("title", TITLE).put("sub", text)
            .put("art", ART).put("pos", pos).put("dur", dur).put("ts", NOW).put("link", LINK)
    }

    @Throws(Exception::class)
    fun source(n: Int, duplicate: Boolean): String {
        val data = JSONArray()
        for (i in 0 until n) {
            val row = WatchItemsTest.entry(i, "app." + i)
            if (duplicate && (i == 2 || i == 13)) row.put("key", KEY)
            data.put(row)
        }
        return data.toString()
    }

    @Throws(Exception::class)
    fun update(h: WatchHistory, old: Boolean) {
        if (old)
            h.replace(head(SUB, 5321, 98000))
        else
            h.record(KEY, "app", TITLE, SUB, ART, 5321, 98000, NOW, LINK)
    }

    @Throws(Exception::class)
    private fun compare(file: File, src: String, sub: String, pos: Long, dur: Long) {
        val added = head(sub, pos, dur)
        val input = JSONArray(src)
        val expected = JSONArray().put(added)
        run({
            var i = 0
            while (i < input.length() && expected.length() < 20) {
                val row = input.getJSONObject(i)
                if (KEY != row.optString("key")) expected.put(row)
                i++
            }
        })
        WatchItemsTest.write(file, src)
        WatchHistory.read(file, KEY, null, 0).record(KEY, "app", TITLE, sub, ART, pos, dur, NOW, LINK)
        val actual = CacheFiles.readText(file)
        check(!device || actual == expected.toString(), "Android exact file")
        val parsed = JSONArray(actual)
        check(parsed.length() == expected.length(), "count")
        for (i in 0 until parsed.length()) {
            val a = parsed.getJSONObject(i)
            val b = expected.getJSONObject(i)
            check(a.length() == b.length(), "field count")
            val keys = b.keys()
            while (keys.hasNext()) {
                val k = keys.next() as String
                check(b.get(k).toString() == a.get(k).toString(), k)
            }
        }
        val saved = WatchHistory.read(file, KEY, null, 0).previous()
        check(
            (
                saved != null && saved.pos == pos && saved.dur == dur && sub == saved.sub &&
                    LINK == saved.link && ART == saved.art
                ),
            "resume"
        )
    }

    private fun encode(raw: String?, rows: IntArray?, text: String?): ByteArray? {
        return WatchHistory.encode0(raw, rows, WatchRules.MATCH, KEY, "app", TITLE, text, ART, 5321, 98000, NOW, LINK)
    }

    @Throws(Exception::class)
    private fun bounds(raw: String) {
        val rows = WatchRules.index(raw, KEY, null, 0)
        check(encode(raw, rows, SUB) != null, "compact path")
        check(encode(null, rows, SUB) == null && encode(raw, null, SUB) == null, "null")
        check(encode(raw, IntArray(61), SUB) == null && encode(raw, IntArray(63), SUB) == null, "invalid length")
        check(
            (
                encode(raw, rows, null) == null && encode(raw, rows, "\udc00") == null &&
                    encode(raw, rows, "\ud800") == null && encode(raw, rows, "\ud800x") == null
                ),
            "surrogate"
        )
        check(encode("[]", IntArray(0), SUB) != null && encode(raw, IntArray(0), SUB) == null, "empty")
        for (i in rows!!.indices) {
            if (i % 3 == 2) continue
            val old = rows[i]
            for (bad in intArrayOf(Integer.MIN_VALUE, -1, 0, old - 1, old + 1, Integer.MAX_VALUE)) {
                rows[i] = bad
                check(encode(raw, rows, SUB) == null, "span")
            }
            rows[i] = old
        }
        val large = CharArray(8192 - encode("[]", IntArray(0), "")!!.size)
        Arrays.fill(large, 'a')
        check(encode("[]", IntArray(0), String(large))!!.size == 8192, "limit")
        check(encode("[]", IntArray(0), String(large) + "a") == null, "over")
        Arrays.fill(large, 'б')
        check(encode("[]", IntArray(0), String(large)) == null, "UTF-8 expansion")
        Arrays.fill(large, '\n')
        check(encode("[]", IntArray(0), String(large)) == null, "escapes")
        val r = Random(93045)
        for (i in 0 until (if (device) 40 else 512)) {
            val text = StringBuilder()
            for (j in 0..39) {
                val c = if (j < 32) j else r.nextInt(0x110000)
                text.appendCodePoint(if (c >= 0xd800 && c <= 0xdfff) 0xfffd else c)
            }
            val s = text.toString()
            val result = String(encode("[]", IntArray(0), s)!!, StandardCharsets.UTF_8)
            check(!device || result == "[" + head(s, 5321, 98000) + "]", "Android JSON")
            check(JSONArray(result).getJSONObject(0).getString("sub") == s, "Unicode")
        }
    }

    @Throws(Exception::class)
    private fun edits(f: File, raw: String) {
        WatchItemsTest.write(f, raw)
        WatchHistory.read(f, KEY, null, 0).updateLink(LINK)
        val changed = JSONArray(CacheFiles.readText(f))
        val original = JSONArray(raw)
        check(changed.length() == 20, "link count")
        for (i in 0..19) {
            val link = if (i == 2 || i == 13) LINK else original.getJSONObject(i).getString("link")
            check(changed.getJSONObject(i).getString("link") == link, "link")
        }
        WatchHistory.read(f, KEY, null, 0).replace(null)
        check(WatchHistory.read(f, null, null, 0).size == 18, "remove")
        WatchHistory.read(f, null, null, 1700000000018L).prune()
        check(WatchHistory.read(f, null, null, 0).size == 2, "expiry")
        WatchHistory.read(f, null, null, java.lang.Long.MAX_VALUE).prune()
        check("[]" == CacheFiles.readText(f), "remove all")
        WatchItemsTest.write(f, "[{")
        update(WatchHistory.read(f, KEY, null, 0), false)
        check(CacheFiles.readText(f) == "[{", "damaged")
    }

    @Throws(Exception::class)
    private fun time(f: File, raw: String) {
        WatchItemsTest.write(f, raw)
        val h = WatchHistory.read(f, KEY, null, 0)
        val ns = Array<LongArray>(2, { LongArray(9) })
        var expected: String? = null
        for (run in -4..8) {
            for (j in 0..1) {
                val mode = (j + run + 4) % 2
                val begin = System.nanoTime()
                update(h, mode == 0)
                val elapsed = System.nanoTime() - begin
                if (run >= 0) ns[mode][run] = elapsed
                val out = CacheFiles.readText(f)
                if (expected == null) expected = out
                check(out == expected, "timed bytes")
            }
        }
        Arrays.sort(ns[0])
        Arrays.sort(ns[1])
        println("History write rows=20 before_ns=" + ns[0][4] + " after_ns=" + ns[1][4])
    }

    @Throws(Exception::class)
    @JvmStatic
    fun main(args: Array<String>) {
        device = args.size > 1
        check(NativeCore.READY == (args.size == 0 || "fallback" != args[0]), "library")
        val f = File.createTempFile("watch-check-", ".json", if (device) File(args[1]) else null)
        try {
            val raw = source(20, true)
            if (NativeCore.READY) bounds(raw)
            compare(f, "[]", SUB, -1, 0)
            compare(f, raw, SUB, 5321, 98000)
            compare(f, source(20, false), SUB, java.lang.Long.MAX_VALUE, java.lang.Long.MAX_VALUE)
            compare(f, "[{\"extension\":true,\"key\":\"other\"}]", "", 0, 1)
            compare(f, source(21, false), SUB, 0, 1)
            val big = CharArray(12000)
            Arrays.fill(big, 'я')
            compare(f, raw, String(big), 10, 90)
            edits(f, raw)
            if (NativeCore.READY && device) time(f, raw)
        } finally
        {
            check(f.delete(), "cleanup")
        }
        println("History write checks=" + checks + " native=" + NativeCore.READY)
    }
}
