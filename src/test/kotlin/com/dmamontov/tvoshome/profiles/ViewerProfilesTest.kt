package com.dmamontov.tvoshome

import android.content.SharedPreferences
import org.json.JSONArray
import org.json.JSONObject
import java.lang.reflect.Proxy
import java.util.Arrays
import java.util.Locale
import java.util.Random

/** Standalone, synthetic profiles only. The preferences and all repairs stay in memory. */
class ViewerProfilesTest {

    private val before: Store = Store()
    private val now: Store = Store()
    private val info: IntArray = IntArray(Profiles.MAX + 2)

    class Store {
        lateinit var data: String
        var current: String = "p1"
        var writes: Int = 0
        val prefs: SharedPreferences
        init {
            val loader = ViewerProfilesTest::class.java.getClassLoader()
            val editor = Proxy.newProxyInstance(
                loader,
                arrayOf<Class<*>>(SharedPreferences.Editor::class.java),
                { proxy, method, args ->
                    if ("putString" == method.getName()) {
                        data = args[1] as String
                        ++writes
                        return@newProxyInstance proxy
                    }
                    if ("apply" == method.getName()) return@newProxyInstance null
                    throw AssertionError(method)
                }
            )
            prefs = Proxy.newProxyInstance(
                loader,
                arrayOf<Class<*>>(SharedPreferences::class.java),
                { proxy, method, args ->
                    if ("getString" == method.getName())
                        return@newProxyInstance if ("list" == args[0]) data else current
                    if ("edit" == method.getName()) return@newProxyInstance editor
                    throw AssertionError(method)
                }
            ) as SharedPreferences
        }
    }

    private fun compare(json: String, requested: String, supported: Boolean) {
        before.data = json
        now.data = before.data
        before.writes = 0
        now.writes = before.writes
        now.current = requested
        if (NativeCore.READY) check((Profiles.read(json, requested, info) != null) == supported, "schema")
        val expected = Profiles.listFallback(before.prefs, json)
        val result = Profiles.list(now.prefs, json, requested, info)
        check(expected.size == result.size, "count")
        check(before.writes == now.writes && before.data == now.data, "repair")
        var selected = -1
        for (i in result.indices) {
            val a = expected.get(i)
            val b = result.get(i)
            check(a.id == b.id && a.name == b.name && a.color == b.color && a.emoji == b.emoji, "row")
            if (selected == -1 && a.id == requested) selected = i
        }
        selected = Math.max(0, selected)
        check(info[0] == selected, "selected")
        val e = expected.get(selected)
        val s = Profiles.selection(now.prefs)
        check(
            (
                s.count == result.size && s.id == e.id && e.name == s.name &&
                    s.color == e.color && s.emoji == e.emoji
                ),
            "selection"
        )
        result.get(selected).name = "modified"
        check(Profiles.selection(now.prefs) == s && s.copy().name == e.name, "cache")
    }

    @Throws(Exception::class)
    private fun cases(n: Int) {
        compare(("[{\"id\":\"p1\",\"name\":\"A\"},{\"id\":\"p2\",\"name\":\"B\",\"emoji\":\"😀\"}," + "{\"id\":\"p3\",\"name\":\"C\",\"emoji\":\"😀\"}]"), "p3", true)
        compare((" [ { \"name\": \"\\u0416\\n\\t\\\"\", \"id\":\"\", \"color\":-2147483648, " + "\"emoji\":\"\\ud83d\\ude00\" } ] "), "", true)
        compare("[{\"id\":\"p1\",\"name\":\"A\",\"color\":2147483647}]", "missing", true)
        for (bad in arrayOf<String>("[]", "", "broken", example(4), "[{\"id\":\"p1\",\"name\":5}]", "[{\"id\":\"p1\",\"name\":\"Q\",\"color\":\"3\"}]", "[{\"id\":\"p1\",\"name\":\"Q\",\"future\":{}}]", "[{\"id\":\"x\"}]", "[{\"id\":\"p2\",\"name\":\"T\",\"color\":2147483648}]", "[{\"id\":\"x\",\"name\":\"" + repeat("a", 8200) + "\"}]", "[{\"id\":\"x\",\"name\":\"" + repeat("\\n", 513) + "\"}]"))
            compare(bad, "missing", false)
        val names = arrayOf<String>("", " \t\n ", "А я", "  i  ışık", "a\u0000b\tc", "ß  œ", "\u001fabc\r\ndef", "🐼 三", "a 🎨 C", "𐍈", "a\u00a0b c", "\ud800 x", "p \udc00", "a\u000b\u000c b", repeat("ab", 4100))
        val old = Locale.getDefault()
        try {
            for (l in arrayOf<Locale>(Locale.US, Locale("tr"), Locale("ru"))) {
                Locale.setDefault(l)
                for (name in names) check(Profiles.initials(name) == Profiles.initialsFallback(name), "initials")
                for (ch in charArrayOf(0x85.toChar(), 0xa0.toChar(), 0x1680.toChar(), 0x2000.toChar(), 0x2001.toChar(), 0x2003.toChar(), 0x200a.toChar(), 0x2028.toChar(), 0x2029.toChar(), 0x202f.toChar(), 0x205f.toChar(), 0x3000.toChar())) {
                    val name = "a" + ch + "b c"
                    check(Profiles.initials(name) == Profiles.initialsFallback(name), "separator " + ch.toInt())
                }
            }
        } finally
        {
            Locale.setDefault(old)
        }
        val r = Random(142)
        val symbols = arrayOf<String>("", "😀", "😎", "🤠", "🌥️", "x", "\t", "\\", "😎")
        for (i in 0 until n) {
            val array = JSONArray()
            val count = 1 + r.nextInt(3)
            for (j in 0 until count) {
                val o = JSONObject().put("name", "Иван 🧑‍💻 / \"\n\\" + r.nextInt(71))
                    .put("id", "p" + r.nextInt(3))
                if (r.nextBoolean()) o.put("color", r.nextInt())
                if (r.nextInt(4) != 0) o.put("emoji", symbols[r.nextInt(symbols.size)])
                array.put(o)
            }
            compare(array.toString(), "p" + r.nextInt(4), true)
        }
        if (NativeCore.READY) {
            check(Profiles.read("[]", "p1", null) == null, "no output")
            check(Profiles.read(example(1), "p1", IntArray(4)) == null, "short output")
            check(Profiles.read(null, "p1", info) == null, "null input")
        }
    }

    companion object {
        private var checks: Int = 0

        @Volatile private var sink: Int = 0
        private fun check(ok: Boolean, what: String) {
            if (!ok) throw AssertionError(what + " at " + checks)
            ++checks
        }

        @Throws(Exception::class)
        fun example(count: Int): String {
            val a = JSONArray()
            for (i in 0 until count)
                a.put(
                    JSONObject().put("name", "Тест " + i).put("id", "p" + (i + 1))
                        .put("color", i).put("emoji", Profiles.EMOJIS[i])
                )
            return a.toString()
        }

        fun repeat(unit: String, n: Int): String {
            val b = StringBuilder()
            for (i in 0 until n) b.append(unit)
            return b.toString()
        }

        fun run(json: String, n: Int, java: Boolean) {
            var sum = 0
            for (i in 0 until n) {
                val p = if (java) Profiles.listFallback(null, json) else Profiles.list(null, json, "", null)
                sum += p.size + p.get(0).name!!.length
            }
            sink = sum
        }

        @Throws(Exception::class)
        @JvmStatic
        fun main(args: Array<String>) {
            val brief = args.size > 1
            check(NativeCore.READY == (args.size == 0 || "fallback" != args[0]), "mode")
            ViewerProfilesTest().cases(if (brief) 70 else 1800)
            println("Viewer profile checks=" + checks + " native=" + NativeCore.READY)
            if (!brief || !NativeCore.READY) return
            for (count in intArrayOf(1, 3)) {
                val json = example(count)
                for (java in booleanArrayOf(true, false)) {
                    run(json, 150, java)
                    val elapsed = LongArray(5)
                    for (t in elapsed.indices) {
                        val start = System.nanoTime()
                        run(json, 120, java)
                        elapsed[t] = (System.nanoTime() - start) / 120
                    }
                    Arrays.sort(elapsed)
                    println("viewers=" + count + " java=" + java + " medianNs=" + elapsed[2])
                }
            }
        }
    }
}
