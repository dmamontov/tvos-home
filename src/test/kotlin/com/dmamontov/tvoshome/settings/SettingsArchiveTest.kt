package com.dmamontov.tvoshome

import org.json.JSONArray
import org.json.JSONObject
import java.io.StringWriter
import java.util.Arrays
import java.util.Collections
import java.util.LinkedHashMap
import java.util.LinkedHashSet

/** Synthetic settings only. No access to SharedPreferences, files or the UI. */
object SettingsArchiveTest {
    private var checks: Int = 0
    private fun check(ok: Boolean) {
        if (!ok) throw AssertionError("archive " + checks)
        ++checks
    }

    @Throws(Exception::class)
    private fun encode(data: Map<String, Map<String, Any?>>): String {
        val out = StringWriter()
        SettingsArchive.write(out, 123456789L, data.keys, SettingsArchive.Source({ data.get(it) }))
        return out.toString()
    }

    @Throws(Exception::class)
    private fun roundTrip(data: Map<String, Map<String, Any?>>, canonical: Boolean) {
        val json = encode(data)
        val root = JSONObject(json)
        check(root.getString("format") == "tvos-home-backup")
        check(root.getInt("version") == 1 && root.getLong("timestamp") == 123456789L)
        val ref = LinkedHashMap<String, Map<String, Any?>>()
        val actual = LinkedHashMap<String, Map<String, Any?>>()
        check(SettingsArchive.restoreFallback(json, SettingsArchive.Target({ p, p1 -> ref.put(p, p1) })) == data.size)
        check(SettingsArchive.restore(json, SettingsArchive.Target({ p, p1 -> actual.put(p, p1) })) == data.size)
        check(actual == data && actual == ref)
        check(Arrays.equals(actual.keys.toTypedArray(), data.keys.toTypedArray()))
        if (canonical && NativeCore.READY) check(data == SettingsArchive.decode(json))
        if (System.getProperty("java.vm.name", "") == "Dalvik")
            check(root.toString(2) == json)
    }

    @Throws(Exception::class)
    @JvmStatic
    fun main(args: Array<String>) {
        check(NativeCore.READY == (args.size == 0 || "fallback" != args[0]))
        val oldAction = "launcher_voice_search"
        val old = encode(mapOf("button_mapper" to mapOf("key_219" to oldAction, "key_219_1" to oldAction),
            "home" to mapOf("name" to oldAction)))
        for (text in listOf(old, old.replace("tvos-home-backup", "legacy"))) {
            val restored = mutableMapOf<String, Map<String, Any>>()
            check(SettingsArchive.restore(text) { name, items -> restored[name] = items } == 2)
            check(restored["button_mapper"]!!.values.all { it == "home_voice_search" })
            check(restored["home"]!!["name"] == oldAction)
        }
        val data = LinkedHashMap<String, Map<String, Any?>>()
        roundTrip(data, true)
        val values = LinkedHashMap<String, Any?>()
        data.put("a\n\"/💡", values)
        values.put("b", true)
        values.put("off", false)
        values.put("max", java.lang.Long.MAX_VALUE)
        values.put("min", java.lang.Long.MIN_VALUE)
        values.put("i", Integer.MIN_VALUE)
        values.put("j", Integer.MAX_VALUE)
        values.put("fraction", .7f)
        values.put("tiny", java.lang.Float.MIN_VALUE)
        values.put("maxFloat", java.lang.Float.MAX_VALUE)
        values.put("", "/💡\n\t\r\"\\\u0000")
        values.put("empty", emptySet<Any>())
        values.put("s", LinkedHashSet<String>(Arrays.asList<String>("a", "b", "с", "💡", "a", "")))
        data.put("two", Collections.singletonMap<String, Any>("last", "tail"))
        roundTrip(data, true)
        val valid = encode(data)
        for (invalid in arrayOf<String>(valid + "bad", valid.substring(0, valid.length - 1), valid.replace("\"bool\"", "\"unknown\""), valid.replace("\"version\": 1", "\"version\": 2"), valid.replace("\"off\":", "\"b\":"), valid.replace("\"b\":", "\"b\": null, \"missing\":")))
            check(SettingsArchive.decode(invalid) == null)
        val writes = intArrayOf(0)
        try {
            SettingsArchive.restore(valid.substring(0, valid.length - 3), { k, v -> ++writes[0] })
            throw AssertionError("truncated archive accepted")
        } catch (expected: org.json.JSONException) {
            check(writes[0] == 0)
        }

        for (n in 0..95) values.put("k" + n, n * 100000000000L)
        for (n in intArrayOf(1, 95, 96, 128)) {
            val set = LinkedHashSet<String>()
            for (i in 0 until n) set.add("z" + i)
            values.put("list" + n, set)
            values.put("after" + n, -1)
        }
        roundTrip(data, true)
        values.put("large", String(CharArray(16384)).replace('\u0000', 'x'))
        roundTrip(data, true)
        values.put("escaped", String(CharArray(5000)).replace('\u0000', '\n'))
        roundTrip(data, false)
        values.put("ignore", Any())
        values.put("nil", null)
        values.put("list", LinkedHashSet<String>(Arrays.asList<String>("x", null, "y")))
        val obj = JSONObject(encode(data)).getJSONObject("prefs").getJSONObject("a\n\"/💡")
        val list = obj.getJSONObject("list").getJSONArray("v")
        check(!obj.has("ignore") && !obj.has("nil"))
        check(list.length() == 2 && "x" == list.get(0) && "y" == list.get(1))
        val legacy = LinkedHashMap<String, Map<String, Any?>>()
        check(
            (
                (
                    SettingsArchive.restore(
                        "{\"prefs\":{\"legacy\":{\"a\":{\"t\":\"int\",\"v\":\"12\"}}}}",
                        SettingsArchive.Target({ p, p1 -> legacy.put(p, p1) })
                    ) == 1
                    ) && legacy.get("legacy")!!.get("a") == 12
                )
        )
        check(SettingsArchive.restore("{}", SettingsArchive.Target({ p, p1 -> legacy.put(p, p1) })) == -1)
        if (NativeCore.READY) {
            check(SettingsArchive.write0(longArrayOf(3, java.lang.Long.MIN_VALUE), 1, arrayOf<String>("a"), 1)!!.contains("-9223372036854775808"))
            check(SettingsArchive.write0(longArrayOf(6, 1), 1, arrayOf<String>("only"), 1) == null)
            check(SettingsArchive.write0(longArrayOf(4, 0), 1, arrayOf<String>("key", "1,false"), 2) == null)
            check(SettingsArchive.write0(longArrayOf(2), 1, arrayOf<String>("key"), 1) == null)
            check(SettingsArchive.write0(longArrayOf(2, 1), 1, arrayOf<String?>(null), 1) == null)
            check(SettingsArchive.write0(longArrayOf(2, 1), 1, arrayOf<String>("key"), 2) == null)
        }
        println("Settings archive checks=" + checks + " native=" + NativeCore.READY)
    }
}
