package com.dmamontov.tvoshome

import com.dmamontov.tvoshome.CatalogOrder.APPS
import com.dmamontov.tvoshome.CatalogOrder.DISABLE
import com.dmamontov.tvoshome.CatalogOrder.ENABLE
import com.dmamontov.tvoshome.CatalogOrder.MOVE
import com.dmamontov.tvoshome.CatalogOrder.SAVE
import com.dmamontov.tvoshome.CatalogOrder.TOGGLE
import com.dmamontov.tvoshome.CatalogOrder.appOrder
import com.dmamontov.tvoshome.CatalogOrder.edit
import com.dmamontov.tvoshome.CatalogOrder.moveScene
import com.dmamontov.tvoshome.CatalogOrder.moved
import com.dmamontov.tvoshome.CatalogOrder.order
import com.dmamontov.tvoshome.CatalogOrder.orderFallback
import com.dmamontov.tvoshome.CatalogOrder.pack
import com.dmamontov.tvoshome.CatalogOrder.save
import com.dmamontov.tvoshome.CatalogOrder.scenes
import com.dmamontov.tvoshome.CatalogOrder.snapshot
import org.json.JSONArray
import org.json.JSONObject
import java.util.*

/** Synthetic inputs only. No Settings, app launches or file writes. */
object PreferenceWritesTest {
    private var checks: Int = 0
    private fun check(ok: Boolean, label: String) {
        if (!ok) throw AssertionError(label + " #" + checks)
        ++checks
    }

    private fun reference(keys: Array<out String?>, action: Int, target: String?, delta: Int): String? {
        val list = ArrayList<String>(Arrays.asList<String>(*keys))
        if (action == MOVE) {
            list.removeAll(setOf<String>("custom"))
            val i = list.indexOf(target)
            val to = i + delta
            if (i < 0 || to < 0 || to >= list.size) return null
            val moving = list.removeAt(i)
            list.add(to, moving)
            list.add("custom")
        } else if (action == ENABLE) {
            if (!list.contains(target)) list.add(target!!)
        } else if (action == DISABLE || action == TOGGLE) {
            if (list.contains(target)) {
                if (list.size == 1) return null
                list.remove(target)
            } else if (action == TOGGLE) list.add(target!!)
        }
        val text = StringBuilder()
        for (i in list.indices) {
            if (if (action == APPS) text.length > 0 else i > 0) text.append(',')
            text.append(list.get(i))
        }
        return text.toString()
    }

    private fun order(keys: Array<out String?>, action: Int, target: String?, delta: Int, direct: Boolean) {
        val expected = reference(keys, action, target, delta)
        val before = keys.clone()
        val result = edit(Arrays.asList<String>(*keys), action, target, "custom", delta)
        check(result == expected, "edit " + action + " " + delta)
        if (NativeCore.READY && direct)
            check(CatalogOrder.write0(keys, action, target, "custom", delta) == expected, "direct " + action + " " + delta)
        check(Arrays.equals(before, keys), "no mutations")
        if (action == APPS) {
            val apps = ArrayList<MainActivity.AppEntry>()
            for (name in keys) {
                val e = MainActivity.AppEntry()
                e.key = name
                apps.add(e)
            }
            check(expected == appOrder(apps), "apps")
        }
    }

    private fun scenes(brief: Boolean) {
        val names = arrayOf<String>("night", "golden", "custom", "custom_2", "other", "", "a,b", "вода 🐟", "a", "a", " # ")
        val r = Random(510)
        for (i in 0 until (if (brief) 90 else 2500)) {
            val keys = arrayOfNulls<String>(r.nextInt(31))
            for (j in keys.indices) keys[j] = names[r.nextInt(names.size)]
            val target = names[r.nextInt(names.size)]
            for (mode in SAVE..MOVE)
                order(keys, mode, target, r.nextInt(23) - 11, true)
        }
        for (step in intArrayOf(Integer.MIN_VALUE, -3, -2, -1, 0, 1, 2, 3, Integer.MAX_VALUE))
            for (target in arrayOf<String>("custom", "night", "fog", "dawn", "absent"))
                order(arrayOf<String>("night", "custom", "fog", "dawn"), MOVE, target, step, true)
        for (mode in SAVE..MOVE) {
            order(arrayOf<String>("night"), mode, "night", 0, true)
            order(arrayOf<String?>("night", null, ""), mode, "night", 1, false)
            order(arrayOf<String>(PackageChecklistTest.repeat("x", 513)), mode, "abc", 0, false)
            order(arrayOf<String>(PackageChecklistTest.repeat("x", 512)), mode, "abc", 0, true)
        }
        for (n in intArrayOf(511, 512, 513)) {
            val keys = arrayOfNulls<String>(n)
            for (i in 0 until n) keys[i] = "a." + i
            order(keys, APPS, null, 0, n <= 512)
            order(keys, MOVE, keys[0], n - 1, n <= 512)
        }
        val large = arrayOfNulls<String>(16)
        Arrays.fill(large, PackageChecklistTest.repeat("z", 511))
        large[15] += "x"
        order(large, SAVE, null, 0, true)
        large[0] += "y"
        order(large, SAVE, null, 0, false)
        if (NativeCore.READY) {
            check(CatalogOrder.write0(large, SAVE, null, null, 0) == null, "full")
            check(CatalogOrder.write0(null, SAVE, null, null, 0) == null, "no keys")
            check(CatalogOrder.write0(names, MOVE, null, null, 0) == null, "no target")
            check(CatalogOrder.write0(names, 8, "a", "b", 0) == null, "mode")
        }
    }

    fun moves(brief: Boolean) {
        val r = Random(340)
        val apps = ArrayList<MainActivity.AppEntry>()
        val labels = ArrayList<String>()
        for (n in 0..31) {
            val app = MainActivity.AppEntry()
            app.key = "org.demo" + n + "/.Экран📺"
            apps.add(app)
            labels.add(app.key!!)
        }
        var saved = labels.joinToString(",")
        check(snapshot("obsolete," + saved, apps) == null && snapshot(saved + ",", apps) == null, "stale order")
        check(snapshot(saved, apps) === (if (NativeCore.READY) saved else null), "same reference")
        for (i in 0 until (if (brief) 100 else 1900)) {
            val from = r.nextInt(apps.size)
            val to = r.nextInt(apps.size)
            labels.add(to, labels.removeAt(from))
            apps.add(to, apps.removeAt(from))
            val next = labels.joinToString(",")
            check(next == moved(saved, apps, from, to), "app move")
            if (NativeCore.READY) check(next == CatalogOrder.relocate0(saved, apps.size, from, to), "direct move")
            saved = next
        }
        check(saved == moved(null, apps, 0, 1), "first save")
        apps.get(0).key = "bad,key"
        check(snapshot(appOrder(apps), apps) == null, "ambiguous key")
        if (NativeCore.READY) {
            check(CatalogOrder.relocate0("a,b,", 2, 0, 1) == null && CatalogOrder.relocate0("a,,b", 3, 0, 1) == null, "empty entry")
            check(CatalogOrder.relocate0("a,b", 2, -1, 1) == null && CatalogOrder.relocate0("a,b", 2, 0, 2) == null, "bad move")
            check(CatalogOrder.relocate0("a,b", 3, 1, 0) == null && CatalogOrder.relocate0("a,b", 1, 0, 0) == null, "wrong count")
            check("a" == CatalogOrder.relocate0("a", 1, 0, 0), "single")
            val wide = PackageChecklistTest.repeat("a", 512)
            val atLimit = arrayOfNulls<String>(16)
            Arrays.fill(atLimit, wide.substring(1))
            atLimit[0] = wide
            val raw = atLimit.joinToString(",")
            val end = CatalogOrder.relocate0(raw, 16, 0, 15)
            check(raw.length == 8192 && end!!.endsWith("," + wide), "last entry at capacity")
            check(raw == CatalogOrder.relocate0(end, 16, 15, 0), "first entry at capacity")
            check(CatalogOrder.relocate0(raw + "x", 16, 15, 0) == null, "too long")
            check(CatalogOrder.relocate0(wide + "x,b", 2, 0, 1) == null, "long key")
        }
        val keys = arrayOf<String>("night", "water", "custom", "photo:📺", "forest", "Aa", "BB")
        val packed = pack(keys)
        for (raw in arrayOf<String>("", "water,custom,night", " old , BB,Aa,BB,custom", "photo:📺,night,water")) {
            val ids = orderFallback(keys, raw, 4, null, 0)
            val source = arrayOfNulls<String>(ids!!.size)
            for (i in ids.indices) source[i] = keys[ids[i]]
            check(Arrays.equals(ids, CatalogOrder.scenes(keys, packed, raw, null, 4)), "scene order")
            for (id in keys)
                for (delta in intArrayOf(-2, -1, 0, 1, 2)) {
                    val expected = reference(source, MOVE, id, delta)
                    check(expected == moveScene(keys, packed, raw, 4, id, "custom", delta), "ordered move")
                    if (NativeCore.READY)
                        check(expected == CatalogOrder.moveScene0(packed, raw, 4, id, "custom", delta), "direct ordered move")
                }
        }
        check(CatalogOrder.scenes(keys, packed, "old,night", null, -1) == null, "external lock id")
        if (NativeCore.READY) {
            check(pack(arrayOf<String>("a\u0000b")) == null, "embedded separator")
            check(CatalogOrder.sceneOrder("bad", "night", null, 0) == null, "unterminated key")
            check(CatalogOrder.sceneOrder(packed, "night", null, 12) == null, "too many defaults")
        }
    }

    fun people(count: Int): List<Profiles.Profile> {
        val list = ArrayList<Profiles.Profile>()
        for (i in 0 until count) {
            val p = Profiles.Profile()
            p.id = "p" + (i + 1)
            p.name = "Тест / 画 📺 \n \"\\ \u0000 " + i
            p.color = if (i == 0) Integer.MIN_VALUE else if (i == 1) Integer.MAX_VALUE else -1
            p.emoji = Profiles.EMOJIS[i]
            list.add(p)
        }
        return list
    }

    @Throws(Exception::class)
    private fun profile(input: List<Profiles.Profile>, device: Boolean) {
        val expected = Profiles.encodeFallback(input)
        val output = Profiles.encode(input)
        if (device) check(expected == output, "exact profile JSON")
        val old = JSONArray(expected)
        val now = JSONArray(output)
        check(old.length() == now.length(), "profile count")
        for (i in 0 until old.length()) {
            val a = old.getJSONObject(i)
            val b = now.getJSONObject(i)
            check(a.length() == b.length(), "profile fields")
            for (k in arrayOf<String>("id", "name", "color", "emoji"))
                check(a.opt(k) == b.opt(k), "profile " + k)
        }
    }

    @Throws(Exception::class)
    private fun writes(device: Boolean) {
        for (count in 0..4) profile(people(count), device)
        val list = people(3)
        val read = Profiles.list(null, Profiles.encode(list), "p2", IntArray(5))
        check(
            (
                read.get(0).emoji == list.get(0).emoji && read.get(1).name == list.get(1).name &&
                    read.get(2).color == list.get(2).color
                ),
            "profile round trip"
        )
        list.get(0).id = null
        list.get(1).name = null
        list.get(2).emoji = null
        profile(list, device)
        list.get(0).name = PackageChecklistTest.repeat("ab", 4100)
        profile(list, device)
        if (NativeCore.READY) {
            check(Profiles.write0(arrayOf<String>("id", "x", "p"), intArrayOf(1)) != null, "direct profile")
            check(Profiles.write0(arrayOfNulls<String>(12), IntArray(4)) == null, "oversize profile")
            check(Profiles.write0(arrayOfNulls<String>(3), IntArray(2)) == null, "missing profile")
            check(Profiles.write0(arrayOfNulls<String>(3), null) == null, "missing colors")
            check(RemoteKeys.write0(IntArray(513)) == null, "keys limit")
            check(RemoteKeys.write0(null) == null, "missing codes")
        }
        for (size in intArrayOf(0, 1, 2, 16, 511, 512, 513)) {
            val codes = ArrayList<Int>()
            val text = StringBuilder()
            for (i in 0 until size) {
                val value = if (i == 0) Integer.MIN_VALUE else if (i == 1) Integer.MAX_VALUE else i - 200
                codes.add(value)
                if (i != 0) text.append(',')
                text.append(value)
            }
            check(text.toString() == RemoteKeys.encode(codes), "remote codes")
        }
    }

    @Throws(Exception::class)
    @JvmStatic
    fun main(args: Array<String>) {
        val device = Arrays.asList<String>(*args).contains("device")
        check(NativeCore.READY != Arrays.asList<String>(*args).contains("fallback"), "mode")
        scenes(device)
        moves(device)
        writes(device)
        println("Preference writes=" + checks + " native=" + NativeCore.READY)
    }
}
