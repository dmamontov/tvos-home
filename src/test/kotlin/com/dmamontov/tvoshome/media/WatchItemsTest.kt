package com.dmamontov.tvoshome

import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.nio.charset.StandardCharsets
import java.util.Arrays

/** Only touches temporary synthetic files. Run with and without the JNI library. */
object WatchItemsTest {
    private var checks: Int = 0
    private fun check(ok: Boolean) {
        if (!ok) throw AssertionError("history check " + checks)
        checks++
    }

    @Throws(Exception::class)
    fun write(f: File, data: String) {
        FileOutputStream(f).use({ out -> out.write(data.toByteArray(StandardCharsets.UTF_8)) })
    }

    @Throws(Exception::class)
    fun entry(i: Int, pkg: String): JSONObject {
        return JSONObject().put("pkg", pkg).put("key", "key/" + i)
            .put("title", "日本 — Серия " + i + " 🎞️").put("link", "app://привет/" + i)
            .put("art", "https://example.invalid/image?i=" + i).put("sub", "\\\"а\n},]\t")
            .put("dur", 7200000L).put("pos", i * 511001L).put("ts", 1700000000000L + i)
    }

    private fun compare(o: JSONObject, row: WatchHistory.Row?) {
        check(row != null)
        val it = row!!.item()
        check(it.type == "continue" && it.pkg == o.optString("pkg"))
        check(it.key == o.optString("key") && it.id == it.key.hashCode())
        check(it.title == o.optString("title") && it.overview == o.optString("sub"))
        check(it.backdrop == o.optString("art") && it.link == o.optString("link", ""))
        check(it.year == "" && it.genres == "")
        val pos = o.optLong("pos", -1)
        val dur = o.optLong("dur", 0)
        check(it.published == pos && row.dur == dur)
        val known = pos >= 0 && dur > 0
        val ratio = if (known) Math.min(1f, pos / dur.toFloat()) else -1f
        val remaining = if (known) Math.max(1L, (dur - pos) / 60000L).toInt() else -1
        check(java.lang.Float.floatToIntBits(it.progress) == java.lang.Float.floatToIntBits(ratio) && it.remainingMin == remaining)
    }

    @Throws(Exception::class)
    private fun direct(raw: String) {
        val table = IntArray(1 + WatchRules.MAX * 6)
        table[0] = -1
        val full = WatchRules.index(raw, null, null, 0, table)
        check(full != null && full.size == 60 && table[0] == 20)
        for (pkg in arrayOf<String?>(null, "com.wbd.stream", "com.hbo.hbonow", "app4", "app0", "")) {
            for (cutoff in longArrayOf(0, 1700000000000L, 1700000000001L, 1700000000019L, java.lang.Long.MAX_VALUE)) {
                val expected = WatchRules.index(raw, null, pkg, cutoff)
                check(Arrays.equals(expected, WatchRules.index(raw, null, pkg, cutoff, table)))
                val mask = WatchRules.selection0(raw, pkg, WatchRules.alternate(pkg), cutoff, table)
                check(mask >= 0)
                var i = 0
                while (i < expected!!.size) {
                    check(((mask.ushr(i)) and 7) == expected[i + 2].toLong())
                    i += 3
                }
            }
        }
        var i = 0
        while (i < full!!.size) {
            val start = full[i]
            val end = full[i + 1]
            val o = JSONObject(raw.substring(start, end))
            compare(o, WatchHistory.row0(raw, start, end, false))
            val resume = WatchHistory.row0(raw, start, end, true)
            check(resume!!.sub == o.optString("sub") && resume.link == o.optString("link"))
            check(resume.art == o.optString("art") && resume.pos == o.optLong("pos"))
            check(resume.dur == o.optLong("dur") && resume.title!!.isEmpty())
            check(WatchHistory.row0(raw, start, end - 1, false) == null)
            i += 3
        }
        check(WatchHistory.row0(null, 0, 1, true) == null)
        check(WatchHistory.row0(raw, -1, full[1], true) == null)
        check(WatchHistory.row0(raw, Integer.MIN_VALUE, Integer.MAX_VALUE, true) == null)
        check(WatchHistory.row0(raw, 0, raw.length + 1, true) == null)
        check(WatchHistory.row0(raw, full[0], full[1] + 1, true) == null)
        check(WatchRules.index(raw, null, null, 0, IntArray(1)) == null)
        check(WatchRules.selection0(raw, null, null, 0, null) < 0)
        check(WatchRules.selection0(raw, null, null, 0, IntArray(1)) < 0)
        check(WatchRules.selection0(raw.substring(0, raw.length / 2), "app0", null, 0, table) < 0)
        table[0] = 21
        check(WatchRules.index(raw, null, null, 0, table) == null)
        check(WatchRules.selection0(raw, null, null, 0, table) < 0)
    }

    @Throws(Exception::class)
    private fun batch(first: File, second: File, raw: String) {
        write(first, raw)
        write(second, "[" + entry(4, "second") + "]")
        val b = WatchHistory.Batch()
        val src = JSONArray(raw)
        for (pkg in arrayOf<String?>(null, "com.wbd.stream", "com.hbo.hbonow", "app4", "app0", "absent")) {
            for (n in intArrayOf(0, 1, 8, 19, 20)) {
                val h = b.read(first, pkg, 1700000000000L + n)
                check(h.size == 20)
                for (i in 0 until h.size) {
                    val json = src.getJSONObject(i)
                    val name = json.getString("pkg")
                    if (i < n || (pkg != null && name != pkg && name != WatchRules.alternate(pkg))) {
                        check(h.visible(i) == null)
                    } else
                        compare(json, h.visible(i))
                }
            }
        }
        val old = b.read(first, "app3", 0)
        val alias = b.read(first, "com.wbd.stream", 0)
        check(b.read(second, null, 0).visible(0)!!.pkg == "second")
        check(old.size == 20 && old.visible(3)!!.pkg == "app3" && old.visible(1) == null)
        check(alias.visible(1)!!.pkg == "com.hbo.hbonow" && alias.visible(3) == null)
        check(b.read(first, null, 0).size == 20)
        val h = b.read(first, null, 1700000000008L)
        h.prune()
        check(h.size == 20 && h.visible(7) == null)
        check(b.read(first, null, 0).size == 12)
        check(h.size == 20 && h.visible(8)!!.key == "key/8" && old.visible(3) != null)
        val key = entry(8, "app0").getString("key")
        WatchHistory.read(first, key, null, 0).updateLink("old")
        check(b.read(first, null, 0).visible(0)!!.link == "old")
        val length = first.length()
        val last = first.lastModified()
        WatchHistory.read(first, key, null, 0).updateLink("new")
        check(first.length() == length)
        check(first.setLastModified(last))
        check(b.read(first, null, 0).visible(0)!!.link == "new")
        WatchHistory.read(first, key, null, 0).replace(null)
        check(b.read(first, null, 0).size == 11)
        WatchHistory.changed()
        write(first, "[]")
        check(b.read(first, null, 0).size == 0)
        check(first.delete())
        check(b.read(first, null, 0).size == 0)
        write(first, raw)
        check(b.read(first, null, 0).size == 20)
    }

    @Throws(Exception::class)
    @JvmStatic
    fun main(args: Array<String>) {
        check(NativeCore.READY == (args.size == 0 || "fallback" != args[0]))
        val dir = if (args.size > 1) File(args[1]) else null
        val f = File.createTempFile("watch-a-", ".json", dir)
        val g = File.createTempFile("watch-b-", ".json", dir)
        try {
            val array = JSONArray()
            for (i in 0..19) {
                val item = entry(i, if (i == 1) "com.hbo.hbonow" else "app" + i % 8)
                if (i == 2) item.put("pos", -1).put("dur", 0)
                if (i == 3) item.put("pos", java.lang.Long.MAX_VALUE).put("dur", 1)
                if (i == 4) item.put("pos", 0).put("dur", java.lang.Long.MAX_VALUE)
                if (i == 5) item.put("link", "").put("sub", "").put("art", "")
                array.put(item)
            }
            val raw = array.toString().replace("app4", "app\\u0034").replace("Серия", "\\u0421ерия")
            if (NativeCore.READY) direct(raw)
            batch(f, g, raw)
            val chars = CharArray(5000)
            Arrays.fill(chars, 'я')
            val large = entry(0, "p").put("title", String(chars)).toString()
            if (NativeCore.READY) check(WatchHistory.row0(large, 0, large.length, false) == null)
            for (s in arrayOf<String>(large, entry(1, "").put("extra", true).toString(), "{\"title\":\"old\",\"pos\":\"123\"}", "{\"key\":\"a\",\"extra\":{\"pos\":1}}")) {
                write(f, "[" + s + "]")
                compare(JSONObject(s), WatchHistory.Batch().read(f, null, 0).visible(0))
            }
            write(f, "[{")
            WatchHistory.read(f, "key", null, 0).replace(entry(0, "p"))
            check(CacheFiles.readText(f) == "[{")
        } finally
        {
            check(f.delete())
            check(g.delete())
        }
        println("Watch items checks=" + checks + " native=" + NativeCore.READY)
    }
}
