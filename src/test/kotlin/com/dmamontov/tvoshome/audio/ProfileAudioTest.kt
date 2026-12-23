package com.dmamontov.tvoshome

import java.util.Arrays
import java.util.Random

/** Exercise the original slider and Bluetooth layout equations with synthetic data only. */
object ProfileAudioTest {
    private var checks: Int = 0

    private fun check(ok: Boolean, item: String) {
        if (!ok) throw AssertionError(item + " at " + checks)
        checks++
    }

    private fun ease(x: Float): Float {
        val i = 1f - x
        return 1f - i * i * i
    }

    private fun profiles(random: Random, n: Int, moves: Int) {
        val m = ProfileMotion(n)
        var left = -1f
        var top = 0f
        var right = 0f
        var bottom = 0f
        var white = 0f
        val edges = IntArray(n * 2)
        for (i in 0 until n) {
            edges[2 * i] = i * 144
            edges[2 * i + 1] = i * 144 + (if (i % 7 == 6) 0 else 20 + random.nextInt(124))
        }
        val progress = floatArrayOf(0f, .01f, .2f, .25f, .478f, .74f, .75f, .99f, 1f)
        for (turn in 0 until moves) {
            val index = (if (turn % 2 == 0) 0 else n) * 144 + turn
            val l = index.toFloat()
            val t = (turn % 5).toFloat()
            val r = l + 30f + random.nextInt(120).toFloat()
            val b = t + 35
            val w = (if (turn % 3 == 2) 0 else 1).toFloat()
            check(m.target(l, t, r, b, w), "target")
            val l0 = left
            val t0 = top
            val r0 = right
            val b0 = bottom
            val w0 = white
            val snap = turn % 9 == 0
            val frames = if (snap) 1 else if (turn % 3 == 1) 5 else progress.size
            for (k in 0 until frames) {
                val p = if (snap) -1f else progress[k]
                for (i in 0 until n) m.edges(i, edges[2 * i], edges[2 * i + 1])
                m.frame(p)
                val lead = ease(Math.min(1f, p / .75f))
                val trail = ease(Math.max(0f, (p - .2f) / .8f))
                left = if (snap) l else l0 + (l - l0) * (if (l > l0) trail else lead)
                top = if (snap) t else t0 + (t - t0) * p
                right = if (snap) r else r0 + (r - r0) * (if (l > l0) lead else trail)
                bottom = if (snap) b else b0 + (b - b0) * p
                white = if (snap) w else w0 + (w - w0) * ease(p)
                check(
                    (
                        m.data[10] == left && m.data[11] == top && m.data[12] == right &&
                            m.data[13] == bottom && m.data[14] == white
                        ),
                    "pill"
                )
                check(!m.target(l, t, r, b, w), "duplicate move")
                for (i in 0 until n) {
                    val x = edges[2 * i]
                    val y = edges[2 * i + 1]
                    val overlap = Math.max(0f, Math.min(right, y.toFloat()) - Math.max(left, x.toFloat()))
                    val cover = if (y > x) Math.min(1f, overlap / (y - x)) else 0f
                    check(m.data[15 + i] == cover * white, "tint")
                }
            }
        }
    }

    private fun rows(n: Int, flags: Int, section: Int, step: Int) {
        val pos = IntArray(n + 5)
        val expected = IntArray(n + 5)
        var mine = -1
        var other = -1
        var y = 0
        for (i in 0 until n) {
            val saved = (flags and (1 shl i)) != 0
            pos[4 + i] = if (saved) 1 else 0
            if (saved && mine < 0) {
                mine = y
                y += section
            } else if (!saved && other < 0) {
                other = y
                y += section
            }
            expected[4 + i] = y
            y += step
        }
        if (other < 0) {
            other = y
            y += section
        }
        expected[0] = mine
        expected[1] = other
        expected[2] = y
        expected[3] = y + step
        pos[n + 4] = -7
        expected[n + 4] = pos[n + 4]
        AudioDevices.positions(pos, n, section, step)
        check(Arrays.equals(expected, pos), "rows")
    }

    private fun label(name: String) {
        for (mode in 0..2) {
            var old = name.replace('\n', ' ')
            if (mode != 1) old = old.replace('\r', ' ')
            old = old.trim({ it <= ' ' })
            if (mode == 2 && old.startsWith("Яндекс Станция "))
                old = old.substring("Яндекс ".length).replaceFirst((" [0-9a-fA-F]{4}$").toRegex(), "")
            val result = if (mode == 2) AudioDevices.shortName(name) else DisplayRules.singleLine(name, mode)
            check(old == result, "label " + mode)
        }
    }

    @JvmStatic fun main(args: Array<String>) {
        val brief = args.size > 1
        check(NativeCore.READY == (args.size == 0 || "native" == args[0]), "mode")
        val random = Random(117)
        for (n in intArrayOf(0, 1, 2, 5, 8, 128, 129)) profiles(random, n, if (brief) 4 else 42)
        for (n in 0..(if (brief) 6 else 11))
            for (mask in 0 until (1 shl n)) rows(n, mask, 24, 56)
        rows(128, 0x55, 48, 146)
        rows(129, 0xaa, 24, 97)
        for (i in 1 until (if (brief) 24 else 400)) {
            val grid = TvGrid.controls(i / 16f)
            for (j in 1..13)
                for (dx in -1..1) {
                    val room = grid.start(j) + grid.tile + dx
                    var count = 1
                    while (grid.start(count + 1) + grid.tile <= room) count++
                    check(AudioDevices.capacity(grid, room) == count, "capacity")
                }
        }
        for (s in arrayOf<String>("", " \r\n\t", "\u0000TV\u0000", "🙂", "a\rb\nc", "Яндекс Станция", "Яндекс Станция 123F", "Яндекс Станция Мини 5a66 ", "Яндекс\nСтанция Макс 11Z9", "Яндекс Станция 1aBb\u2028", "Яндекс Станция 1234\u0085", "Яндекс Станция \ud800d\udfff"))
            label(s)
        for (length in intArrayOf(511, 512, 513, 3000)) {
            val line = CharArray(length)
            Arrays.fill(line, 'у')
            line[5] = '\n'
            label(String(line))
        }
        if (NativeCore.READY) {
            check(!NativeCore.profileFrame(FloatArray(16), 1, .5f), "short profile buffer")
            check(!NativeCore.profileFrame(FloatArray(16), 0, java.lang.Float.NaN), "bad progress")
            check(!AudioDevices.positions0(IntArray(5), 2, 1, 2), "short rows")
            check(AudioDevices.capacity0(0, 0, 0, 1) == 1, "empty grid")
            val original = "Bluetooth 🎧"
            check(DisplayRules.line0(original, 2) === original, "unchanged string")
            check("Станция Макс" == DisplayRules.line0("Яндекс Станция Макс 12aF", 2), "station")
        }
        if ("Dalvik" == System.getProperty("java.vm.name")) {
            val e = android.animation.ArgbEvaluator()
            for (from in intArrayOf(Ui.SECONDARY, Ui.FOCUS, 0x40FFFFFF)) {
                val to = if (from == 0x40FFFFFF) -0xd000001 else Ui.INK
                check(e.evaluate(0f, from, to) as Int == from && e.evaluate(1f, from, to) as Int == to, "ARGB")
            }
        }
        println("ProfileAudio passed " + checks + " native=" + NativeCore.READY)
    }
}
