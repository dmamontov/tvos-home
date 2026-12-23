package com.dmamontov.tvoshome

import com.dmamontov.tvoshome.HomeNavigation.Companion.CLASSIC
import com.dmamontov.tvoshome.HomeNavigation.Companion.DOCK
import com.dmamontov.tvoshome.HomeNavigation.Companion.DOWN
import com.dmamontov.tvoshome.HomeNavigation.Companion.HOLD
import com.dmamontov.tvoshome.HomeNavigation.Companion.LEFT
import com.dmamontov.tvoshome.HomeNavigation.Companion.MOVE_SLOTS
import com.dmamontov.tvoshome.HomeNavigation.Companion.PROFILE
import com.dmamontov.tvoshome.HomeNavigation.Companion.REMOVE
import com.dmamontov.tvoshome.HomeNavigation.Companion.RESUME
import com.dmamontov.tvoshome.HomeNavigation.Companion.RIGHT
import com.dmamontov.tvoshome.HomeNavigation.Companion.SHELF
import com.dmamontov.tvoshome.HomeNavigation.Companion.STAY
import com.dmamontov.tvoshome.HomeNavigation.Companion.UP
import com.dmamontov.tvoshome.HomeNavigation.Companion.advanceDelay
import com.dmamontov.tvoshome.HomeNavigation.Companion.carousel
import com.dmamontov.tvoshome.HomeNavigation.Companion.move
import com.dmamontov.tvoshome.HomeNavigation.Companion.moveFallback
import com.dmamontov.tvoshome.HomeNavigation.Companion.navigateFallback
import com.dmamontov.tvoshome.HomeNavigation.Companion.neighbours
import com.dmamontov.tvoshome.HomeNavigation.Companion.replacements
import java.util.Arrays
import java.util.Random

/** Runs on the JVM and with app_process on the TV. No Android UI or preferences. */
object RuntimeRulesTest {
    private var checks: Int = 0
    private fun check(ok: Boolean, label: String) {
        if (!ok) throw AssertionError(label + " #" + checks)
        ++checks
    }

    private fun home() {
        val nav = HomeNavigation()
        val out = IntArray(3)
        val nearby = IntArray(4)
        val keys = intArrayOf(LEFT, RIGHT, UP, DOWN)
        for (count in 1..24) {
            for (i in 0 until count) {
                for (dir in intArrayOf(-1, 1)) {
                    for (flags in 0..7) {
                        val user = (flags and 1) != 0
                        val eligible = (flags and 2) != 0
                        val remove = (flags and 4) != 0
                        var next = if (count == 1) HOLD else (i + dir + count) % count
                        if (user && dir == -1 && remove) next = RESUME
                        if (user && dir == 1 && eligible && !remove) next = REMOVE
                        check(carousel(i, count, dir, user, eligible, remove) == next, "carousel")
                    }
                }
            }
        }
        check(carousel(0, 0, 1, true, true, false) == HOLD, "empty carousel")
        check(carousel(2, 2, -1, false, false, false) == HOLD, "invalid selection")
        for (flags in 0..63) {
            val news = (flags and 1) != 0
            val shown = (flags and 2) != 0
            val resumed = (flags and 4) != 0
            val upNext = (flags and 8) != 0
            val focused = (flags and 16) != 0
            val idle = (flags and 32) != 0
            for (seconds in intArrayOf(-1, 0, 8, 15, 30, Integer.MAX_VALUE)) {
                for (count in 0..3) {
                    val automatic = shown && resumed && !upNext && (idle || !focused) && count > 1
                    val delay = if (automatic && seconds > 0) Math.max(if (news) 15 else 0, seconds) * 1000L else 0
                    check(
                        advanceDelay(seconds, count, news, shown, resumed, upNext, focused, idle) == delay,
                        "carousel timer"
                    )
                }
            }
        }
        var plans = 0
        for (cols in 4..12) {
            for (key in intArrayOf(4, 19, 20, 21, 22, 23, 66, 111, 71))
                check(move(key, cols) == moveFallback(key, cols), "reorder")
            for (count in 1..32) {
                for (index in 0 until count) {
                    for (previous in -1 until cols) {
                        neighbours(nearby, index, count, cols, previous)
                        ++plans
                        for (slot in 0..3) {
                            navigateFallback(out, DOCK, keys[slot], index, count, cols, previous, 0, false, false)
                            check(nearby[slot] == (if (out[0] == DOCK) out[1] else -1), "warm neighbours")
                        }
                    }
                }
                for (zone in PROFILE..CLASSIC) {
                    val end = if (zone >= DOCK) count else if (zone == SHELF) 5 else 1
                    for (i in 0 until end)
                        for (key in UP..RIGHT) {
                            for (flags in 0..3) {
                                val previous = if ((flags and 1) == 0) -1 else cols - 1
                                val shelf = if (zone == SHELF || (flags and 2) == 0) 5 else 0
                                val profile = (flags and 1) != 0
                                val weather = (flags and 2) != 0
                                navigateFallback(out, zone, key, i, count, cols, previous, shelf, profile, weather)
                                val target = nav.next(zone, key, i, count, cols, previous, shelf, profile, weather)
                                check(target == out[0] && nav.index() == out[1] && nav.column() == out[2], "arrow")
                            }
                        }
                }
            }
        }
        check(
            (
                nav.next(DOCK, DOWN, 7, 10, 8, -1, 0, true, true) == DOCK &&
                    nav.index() == 9 && nav.column() == 7
                ),
            "short row"
        )
        check(
            (
                nav.next(DOCK, UP, 9, 10, 8, 7, 0, true, true) == DOCK &&
                    nav.index() == 7 && nav.column() == -1
                ),
            "restore eighth"
        )
        check(nav.next(DOCK, RIGHT, 7, 10, 8, -1, 0, false, false) == STAY, "dock edge")
        check((nav.next(CLASSIC, RIGHT, 7, 10, 8, -1, 0, false, false) == DOCK && nav.index() == 8), "classic wrap")
        neighbours(nearby, 0, 0, 8, -1)
        check(Arrays.equals(nearby, intArrayOf(-1, -1, -1, -1)), "no dock")
        println("Dock plans=" + plans + " native=" + NativeCore.READY)
    }

    private fun order() {
        val keys = arrayOf<String>("input", "settings", "a", "b", "Aa", "BB", "ps", "Море 🏝", "a")
        val flags = intArrayOf(5, 4, 0, 0, 0, 0, 2, 0, 0)
        check(
            Arrays.equals(
                CatalogOrder.order(keys, "b,a", keys.size, flags, 3),
                intArrayOf(0, 3, 2, 1, 6, 4, 5, 7, 8)
            ),
            "PS first assignment"
        )
        check(
            Arrays.equals(
                CatalogOrder.order(keys, " BB , Aa, Море 🏝 ,BB,", 0, null, 0),
                intArrayOf(5, 4, 7)
            ),
            "collisions and spaces"
        )
        check(CatalogOrder.order(keys, "external", -1, null, 0) == null, "preserve external ID")
        val random = Random(108)
        for (i in 0..599) {
            val text = StringBuilder()
            for (j in random.nextInt(24) downTo 1) {
                if (random.nextBoolean()) text.append(' ')
                if (random.nextInt(4) == 0)
                    text.append("missing")
                else
                    text.append(keys[random.nextInt(keys.size)])
                text.append(',')
            }
            val saved = text.toString()
            for (mode in intArrayOf(-1, 0, 5, keys.size)) {
                val type = if (mode == keys.size) flags else null
                val cols = 1 + random.nextInt(12)
                check(
                    Arrays.equals(
                        CatalogOrder.order(keys, saved, mode, type, cols),
                        CatalogOrder.orderFallback(keys, saved, mode, type, cols)
                    ),
                    "catalog"
                )
            }
        }
        for (n in intArrayOf(512, 513)) {
            val names = arrayOfNulls<String>(n)
            for (i in 0 until n) names[i] = "name" + (n - i)
            val saved = names.joinToString(",")
            check(
                Arrays.equals(
                    CatalogOrder.order(names, saved, n, null, 0),
                    CatalogOrder.orderFallback(names, saved, n, null, 0)
                ),
                "catalog limit"
            )
        }
    }

    private fun app(key: String, pkg: String?): MainActivity.AppEntry {
        val a = MainActivity.AppEntry()
        a.key = key
        a.pkg = pkg
        a.inDock = CatalogOrder.inDock(a)
        return a
    }

    private fun catalog() {
        val tv = arrayOf<String>("self", "self", "app", "app", "Aa", "BB")
        val phone = arrayOf<String>("self", "self", "app", "app", "Aa", "BB", "app", "phone", "phone", "self", "App")
        check(
            Arrays.equals(CatalogOrder.extras(tv, 1), booleanArrayOf(false, true, false, true, true)),
            "home excluded and first TV activity retained"
        )
        check(
            Arrays.equals(CatalogOrder.extras(phone, tv.size), booleanArrayOf(false, true, false, false, true)),
            "TV takes priority before phone activities"
        )
        val home = Arrays.asList<MainActivity.AppEntry>(
            app("a", "Aa"),
            app("b", "Aa"),
            app("c", null),
            app("special:inputs", "port"),
            app("s", "com.android.tv.settings")
        )
        val other = Arrays.asList<MainActivity.AppEntry>(
            app("d", "Aa"),
            app("e", "BB"),
            app("f", "BB"),
            app("g", null),
            app("h", null),
            app("special:settings", "port"),
            app("i", "port")
        )
        CatalogOrder.prepareExtras(home, other)
        check(
            (
                home.get(0).inDock && home.get(1).inDock && home.get(2).inDock &&
                    !home.get(3).inDock && !home.get(4).inDock
                ),
            "home preserves multiple launch targets"
        )
        val expected = booleanArrayOf(false, true, false, true, true, false, true)
        for (i in other.indices) check(other.get(i).inDock == expected[i], "other membership")
        java.util.Collections.reverse(home)
        CatalogOrder.prepareExtras(home, other)
        for (i in other.indices) check(other.get(i).inDock == expected[i], "after reorder")
        CatalogOrder.prepareExtras(emptyList<MainActivity.AppEntry>(), other)
        check(other.get(0).inDock, "removed from home")
        val ids = arrayOf<String>("night", "Aa", "BB", "custom", "photo:1", "кино", "壁紙", "a,b", "")
        val random = Random(122)
        val packed = CatalogOrder.pack(ids)
        for (run in 0..239) {
            val n = if (run < 4) intArrayOf(0, 1, 512, 513)[run] else random.nextInt(70)
            val split = random.nextInt(n + 1)
            val names = arrayOfNulls<String>(n)
            val extra = BooleanArray(n - split)
            val seen = java.util.HashSet<String>()
            val one = StringBuilder()
            val two = StringBuilder()
            for (i in 0 until n) {
                val v = if (i % 5 == 0) null else ids[random.nextInt(ids.size)]
                names[i] = v
                val fresh = v == null || seen.add(v)
                if (i >= split) extra[i - split] = fresh
                (if (i < split) one else two).append("  ").append(v).append(" ,")
            }
            check(Arrays.equals(extra, CatalogOrder.extras(names, split)), "packages")
            val order = one.toString()
            val active = two.toString()
            val chosen = CatalogOrder.orderFallback(ids, active, 0, null, 0)
            val sorted = CatalogOrder.orderFallback(ids, order, 4, null, 0)
            var pos = 0
            for (index in sorted!!) for (enabled in chosen!!) if (index == enabled) sorted!![pos++] = index
            val wanted = Arrays.copyOf(sorted, pos)
            check(Arrays.equals(wanted, CatalogOrder.scenes(ids, packed, order, active, 4)), "ordered scenes")
            if (NativeCore.READY && n <= 512) {
                check(Arrays.equals(wanted, CatalogOrder.sceneOrder(packed, order, active, 4)), "native scenes")
                check(Arrays.equals(extra, CatalogOrder.extraPackages(names, split)), "native extras")
            }
        }
        val large = arrayOfNulls<String>(512)
        for (i in large.indices) large[i] = "org.example.tv.home.test.package." + i
        large[511] = large[0]
        check(!CatalogOrder.extras(large, 511)[0], "large pool fallback")
        if (NativeCore.READY) {
            check(CatalogOrder.extraPackages(large, 1) == null, "pool size limit")
            check(CatalogOrder.extraPackages(large, 513) == null, "bad split")
            check(CatalogOrder.sceneOrder(packed, "", "", 50) == null, "bad required count")
        }
    }

    private fun priority() {
        // Check stored IDs independently of the current activity constants.
        check(CatalogOrder.group(app("special:present", null)) == 12, "presentation tile")
        check(CatalogOrder.group(app("a", "com.android.tv.settings")) == 12, "TV settings")
        check(CatalogOrder.group(app("b", "com.netflix.ninja")) == 1, "Netflix priority")
        check(CatalogOrder.group(app("c", null)) == 11, "unknown package")
        val r = Random(147)
        for (run in 0..159) {
            val size = 4 + r.nextInt(64)
            val cols = 4 + r.nextInt(9)
            val keys = arrayOfNulls<String>(size)
            val sorted = arrayOfNulls<String>(size)
            val order = arrayOfNulls<Int>(size)
            val flags = IntArray(size)
            val previous = IntArray(size)
            for (i in 0 until size) {
                keys[i] = "app" + i
                order[i] = i
                flags[i] = if (i == 0)
                    5
                else if (i == 1)
                    (11 shl 3) or 2
                else if (i == 2) (12 shl 3) or 4 else (1 + r.nextInt(12)) shl 3
            }
            // The old sort used priority first and then label. Keys start in label order.
            Arrays.sort<Int>(order, { a, b -> Integer.compare(flags[a] shr 3, flags[b] shr 3) })
            for (i in 0 until size) {
                sorted[i] = keys[order[i]!!]
                previous[i] = flags[order[i]!!] and 7
            }
            val saved = StringBuilder("gone,")
            for (k in r.nextInt(size) downTo 1) saved.append(keys[r.nextInt(size)]).append(',')
            val ref = CatalogOrder.orderFallback(sorted, saved.toString(), size, previous, cols)
            for (i in ref!!.indices) ref[i] = order[ref[i]]!!
            check(Arrays.equals(ref, CatalogOrder.order(keys, saved.toString(), size, flags, cols)), "stable groups")
            check(Arrays.equals(ref, CatalogOrder.orderFallback(keys, saved.toString(), size, flags, cols)), "Java groups")
        }
    }

    private fun reflow() {
        val plan = IntArray(MOVE_SLOTS)
        for (columns in 4..12) {
            val count = 3 * columns - 1
            for (from in 0 until count) {
                for (delta in intArrayOf(-columns, -1, 1, columns)) {
                    val to = from + delta
                    val n = replacements(plan, from, to, count, columns)
                    if (to < 0 || to >= count) {
                        check(n == 0, "dock boundary")
                        continue
                    }
                    val ids = java.util.ArrayList<Int>()
                    for (i in 0 until count) ids.add(i)
                    ids.add(to, ids.removeAt(from))
                    check(n == Math.abs(delta) + 1 && plan[0] == Math.min(from, to), "changed range")
                    for (j in 0 until n) {
                        val slot = plan[0] + j
                        check(
                            (
                                plan[1 + 3 * j] == ids.get(slot) && plan[2 + 3 * j] == slot / columns &&
                                    plan[3 + 3 * j] == slot % columns
                                ),
                            "changed cell"
                        )
                    }
                }
            }
        }
        check(replacements(IntArray(6), 0, 1, 2, 4) == 0, "short move buffer")
        check(replacements(plan, 0, 7, 8, 6) == 0, "full rebuild")
        for (n in intArrayOf(1, 19, 512, 513)) {
            for (from in intArrayOf(0, n - 1)) {
                val to = n - 1 - from
                val m = TileMotion(n, from, to)
                val next = java.util.ArrayList<String>()
                for (j in 0 until n) {
                    next.add("k" + j)
                    m.point[0] = j % 6 * 100 - 21
                    m.point[1] = j / 6 * 60 - 50
                    m.remember(j, next.get(j))
                }
                next.add(to, next.removeAt(from))
                if (from > 0) java.util.Collections.swap(next, 2, 5)
                next.add("new")
                m.begin(next.size)
                for (i in next.indices) {
                    m.point[0] = i % 6 * 100 - 21
                    m.point[1] = i / 6 * 60 - 50
                    m.place(i, String(next.get(i).toCharArray()))
                }
                m.finish(100, 60)
                for (i in 0 until n) {
                    val old = Integer.parseInt(next.get(i).substring(1))
                    val x = (old % 6 - i % 6) * 100
                    val y = (old / 6 - i / 6) * 60
                    val mode = if (old == i) 0 else if (y != 0 && Math.abs(x) > 150) 2 else 1
                    check(m.dx(i) == x.toFloat() && m.dy(i) == y.toFloat() && m.mode(i) == mode, "pre-draw reorder")
                }
                check(m.mode(n) == TileMotion.STILL && m.dx(n) == 0f && m.dy(n) == 0f, "added tile")
            }
        }
        if (!NativeCore.READY) return
        val data = intArrayOf(0, 0, 0, 150, 31, 0, 151, 30, 0, -151, 31, 1, 200, 31, 0, Integer.MIN_VALUE, 50)
        val ref = data.clone()
        TileMotion.resolveFallback(ref, 1, 5, 100, 60)
        check(TileMotion.resolve0(data, 1, 5, 100, 60) && Arrays.equals(data, ref), "wrap thresholds")
        check(!TileMotion.resolve0(data, 1, 6, 100, 60) && Arrays.equals(data, ref), "short buffer")
    }

    @Throws(Exception::class)
    private fun lengths() {
        for (name in arrayOf<String>("", "a", ".jpeg", "X.jpg", "A.JpEG", "1.WeBp", "x.heif", "Кино🎬.AVIF", "file.apk", ".apk", ".apk.apk", "x.jpg.zip", "app.apK", "x.gif", "тест.png", "x.bmp", "x.heic", "a.bjpg", "file.", "x.jpg\u0000", "y.jpg "))
            check(FileTree.kind(name) == FileTree.kindFallback(name), "file kind")
        for (chunk in booleanArrayOf(false, true)) {
            for (s in arrayOf<String>("", "0", "17", "0001", "-1", "00aF", "0x2", " 9", "1 ", "42;foo=1", "abc;lots-of-extension-data", "FFFFFFFFFFFFFFF", "FFFFFFFFFFFFFFFF", "999999999999999999", "9999999999999999999", "1g", "１２", ";0", "1\n")) {
                val value = if (chunk) s.split((";").toRegex(), 2).toTypedArray()[0] else s
                val valid = value.matches((if (chunk) "[a-fA-F0-9]{1,15}" else "[0-9]{1,18}").toRegex())
                try {
                    val size = ReceiveServer.parseNumber(s, chunk)
                    check(valid && size == java.lang.Long.parseLong(value, if (chunk) 16 else 10), "length")
                } catch (e: FileInbox.Failure) {
                    check(!valid && e.status == 400, "invalid length")
                }
            }
        }
    }

    @Throws(Exception::class)
    @JvmStatic
    fun main(args: Array<String>) {
        check(NativeCore.READY == (args.size == 0), "library selection")
        home()
        order()
        catalog()
        priority()
        reflow()
        lengths()
        RecentFramesTest.main(args)
        println("Runtime passed=" + checks + " native=" + NativeCore.READY)
    }
}
