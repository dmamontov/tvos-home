package com.dmamontov.tvoshome

import java.util.Arrays
import java.util.Random

object SceneGeometryTest {
    private var count: Int = 0
    private fun check(ok: Boolean) {
        if (!ok) throw AssertionError("scene check " + count)
        count++
    }

    private fun tint(mix: Float, levels: Int): Int {
        val f = if (mix < .76f) mix / .76f else (1 - mix) / (1 - .76f)
        return Math.round(Math.round(255 * Math.max(0f, Math.min(1f, f))) * (levels - 1) / 255f)
    }

    private fun iconEditor() {
        val random = Random(2806)
        for (dim in arrayOf<IntArray>(intArrayOf(1, 1), intArrayOf(511, 193), intArrayOf(173, 4096), intArrayOf(512, 512))) {
            for (rounded in booleanArrayOf(false, true)) {
                val sw = dim[0]
                val sh = dim[1]
                var color = 0
                val edit = IconEdit(sw, sh, rounded, 14)
                var z = 1f
                var x = 0f
                var y = 0f
                val nativeFrame = edit.frame.clone()
                for (i in 0..1599) {
                    // Long presses first, including zooming back from the 25% limit.
                    val action = if (i == 0) IconEdit.DRAW else if (i < 451) 1 + (i - 1) / 50 else random.nextInt(10)
                    val w = if (action == IconEdit.DRAW) (if (i % 2 == 0) 512 else 360) else 256
                    val h = if (w == 360) 216 else w
                    val ox = x
                    val oy = y
                    val oz = z
                    val oc = color
                    when (action) {
                        IconEdit.PREVIOUS -> color = (color + 13) % 14
                        IconEdit.NEXT -> color = (color + 1) % 14
                        IconEdit.ZOOM_OUT -> z = Math.max(.25f, Math.round((z - .08f) * 100f) / 100f)
                        IconEdit.ZOOM_IN -> z = Math.min(3f, Math.round((z + .08f) * 100f) / 100f)
                        IconEdit.RESET -> {
                            z = 1f
                            y = 0f
                            x = y
                            color = 0
                        }
                        IconEdit.LEFT -> x = Math.max(-.80f, Math.round((x - .04f) * 100f) / 100f)
                        IconEdit.RIGHT -> x = Math.min(.80f, Math.round((x + .04f) * 100f) / 100f)
                        IconEdit.UP -> y = Math.max(-.80f, Math.round((y - .04f) * 100f) / 100f)
                        IconEdit.DOWN -> y = Math.min(.80f, Math.round((y + .04f) * 100f) / 100f)
                    }
                    val changed = action == IconEdit.DRAW || x != ox || y != oy || z != oz || color != oc
                    check(edit.move(action, w, h) == changed)
                    if (NativeCore.READY) {
                        check(IconEdit.move0(nativeFrame, action, 14, rounded, sw, sh, w, h) == (if (changed) 1 else 0))
                        check(Arrays.equals(nativeFrame, edit.frame))
                    }
                    check(
                        (
                            edit.color() == color && edit.zoom() == Math.round(z * 100f) &&
                                edit.x() == Math.round(x * 100f) && edit.y() == Math.round(y * 100f)
                            )
                    )
                    if (!changed) continue
                    val scale = Math.max(w / sw.toFloat(), h / sh.toFloat()) * (if (rounded) 1.06f else 1f) * z
                    val dw = sw * scale
                    val dh = sh * scale
                    val dx = (w - dw) * .5f + x * w
                    val dy = (h - dh) * .5f + y * h
                    check(Arrays.equals(edit.frame, floatArrayOf(edit.zoom().toFloat(), edit.x().toFloat(), edit.y().toFloat(), color.toFloat(), dx, dy, dx + dw, dy + dh)))
                }
                edit.move(IconEdit.RESET, 256, 256)
                check(edit.status() == "100%  ·  X:+0  Y:+0")
                edit.move(IconEdit.LEFT, 256, 256)
                edit.move(IconEdit.DOWN, 256, 256)
                check(edit.status() == "100%  ·  X:-4  Y:+4")
            }
        }
        if (NativeCore.READY) {
            val frame = floatArrayOf(100f, 0f, 0f, 0f, 1f, 2f, 3f, 4f)
            check(IconEdit.move0(FloatArray(7), 0, 1, false, 1, 1, 1, 1) < 0)
            check(IconEdit.move0(frame, 10, 1, false, 1, 1, 1, 1) < 0)
            check(IconEdit.move0(frame, 0, 0, false, 1, 1, 1, 1) < 0)
            check(IconEdit.move0(frame, 0, 1, false, 0, 1, 1, 1) < 0)
            check(IconEdit.move0(frame, IconEdit.PREVIOUS, 1, false, 1, 1, 1, 1) == 0)
            check(Arrays.equals(frame, floatArrayOf(100f, 0f, 0f, 0f, 1f, 2f, 3f, 4f)))
        }
    }

    private fun story() {
        val result = FloatArray(ShelfArt.FIELDS)
        if (NativeCore.READY) {
            check(!ShelfArt.story0(FloatArray(result.size - 1), 1920, 1080, 320, 180))
            check(!ShelfArt.story0(result, 1920, 1080, 0, 1080))
        }
        for (screen in arrayOf<IntArray>(intArrayOf(3840, 2160), intArrayOf(1920, 1080), intArrayOf(1193, 693), intArrayOf(853, 480), intArrayOf(1024, 768))) {
            val w = Math.min(1280, screen[0])
            val h = w * screen[1] / screen[0]
            for (src in arrayOf<IntArray>(intArrayOf(641, 359), intArrayOf(1920, 1080), intArrayOf(137, 751), intArrayOf(1923, 89), intArrayOf(1, 1), intArrayOf(513, 512))) {
                val a = src[0]
                val b = src[1]
                val l = w * .4f
                val width = w - l
                val scale = Math.max(width / a, h.toFloat() / b)
                val sw = width / scale
                val sh = h / scale
                val expected = floatArrayOf(w.toFloat(), h.toFloat(), Math.max(1, 32 * b / a).toFloat(), l, ((a - sw) / 2).toInt().toFloat(), ((b - sh) / 2).toInt().toFloat(), ((a + sw) / 2).toInt().toFloat(), ((b + sh) / 2).toInt().toFloat(), l + width * .35f, w * .62f)
                if (NativeCore.READY) check(ShelfArt.story0(result, screen[0], screen[1], a, b))
                ShelfArt.story(result, screen[0], screen[1], a, b)
                check(Arrays.equals(expected, result))
            }
        }
    }

    @JvmStatic fun main(args: Array<String>) {
        check(NativeCore.READY == (args.size == 0))
        iconEditor()
        story()
        check(SceneGeometry.fade(java.lang.Float.NaN, 0, true) == 0 && SceneGeometry.fade(-.25f, 0, false) == 0)
        check(SceneGeometry.fade(1.1f, 0, true) == SceneGeometry.FADE_DONE)
        for (i in 0..8192) {
            val p = i / 8192f
            val state = SceneGeometry.fade(p, 0, true)
            check(SceneGeometry.fade(p, state, false) == state)
            check(SceneGeometry.fade(p, state xor 1, false) == (state or SceneGeometry.REDRAW))
            check(SceneGeometry.fade(p, state xor 1, true) == state)
            check((state and 255) == Math.round(p * 255))
            check((state.ushr(8)) == (p * 8).toInt())
            check(((state.ushr(8)) < 4) == (p < .5f))
            check((state == SceneGeometry.FADE_DONE) == (p >= 1f))
        }
        val plan = SceneGeometry.fadePlan()
        for (i in 1..9) {
            check(plan[3 * i] == (if (i == 9) 1 else 64 * (11 - i)))
            check(plan[3 * i + 1] == (if (i == 9) 1 else 36 * (11 - i)))
            check(plan[3 * i + 2] == Math.round(255f * i / 9))
        }
        for (i in 0..7) check(plan[30 + i] == Math.round(255f * i / 7))
        if (NativeCore.READY) {
            val all = IntArray(64)
            check(!SceneGeometry.fadePlan0(all, -1, 8))
            check(!SceneGeometry.fadePlan0(all, 16, Integer.MAX_VALUE))
            check(!SceneGeometry.fadePlan0(IntArray(37), 10, 8))
            for (n in 3..16) {
                check(SceneGeometry.fadePlan0(all, n, n))
                for (i in 1 until n) {
                    check(all[3 * i + 2] == Math.round(255f * i / (n - 1)))
                    check(all[3 * n + i] == all[3 * i + 2])
                }
            }
        }
        for (i in 0..1439) {
            val hour = i / 60
            val minute = i % 60
            val greeting = if (hour < 5 || hour >= 22) 0 else if (hour < 12) 1 else if (hour < 18) 2 else 3
            val stamp = SceneClock.key(i * 60000L, 0)
            check((stamp and 2047) == i.toLong() && stamp shr 11 == greeting.toLong())
            check(SceneClock.key(i * 60000L + 59999L, 0) == stamp)
            check(SceneClock.key(i * 60000L - 86400000L, 0) == stamp - 8192)
            check(SceneClock.key(i * 60000L + 86400000L, 0) == stamp + 8192)
            val suffix = (if (minute < 10) ":0" else ":") + minute
            check(SceneGeometry.time(hour, minute, true) == (if (hour < 10) "0" else "") + hour + suffix)
            check(SceneGeometry.time(hour, minute, false) == (if (hour % 12 == 0) 12 else hour % 12).toString() + suffix)
        }
        val nativeOut = FloatArray(SceneGeometry.CLOCK_FIELDS)
        val reference = FloatArray(nativeOut.size)
        val dest = FloatArray(4)
        if (NativeCore.READY) {
            check(!SceneGeometry.wallpaper0(FloatArray(3), 1920, 1080, 184, 104, true))
            check(!SceneGeometry.wallpaper0(dest, 0, 1080, 184, 104, false))
        }
        val r = Random(211)
        for (id in arrayOf<String>("UTC", "Europe/Moscow", "America/New_York", "Asia/Kathmandu", "Australia/Lord_Howe", "Pacific/Apia", "Pacific/Marquesas")) {
            val zone = java.util.TimeZone.getTimeZone(id)
            val cal = java.util.Calendar.getInstance(zone, java.util.Locale.US)
            for (j in 0..219) {
                val instant = 1600000000000L + r.nextInt(3000) * 86400000L + r.nextInt(86400000).toLong()
                val offset = zone.getOffset(instant)
                val stamp = SceneClock.key(instant, offset)
                cal.setTimeInMillis(instant)
                val hour = cal.get(java.util.Calendar.HOUR_OF_DAY)
                check((stamp and 2047) == (hour * 60 + cal.get(java.util.Calendar.MINUTE)).toLong())
                check((stamp shr 13) == (instant + offset) / 86400000L)
            }
        }
        for (i in 0..5999) {
            val w = 1 + r.nextInt(8192)
            val h = 1 + r.nextInt(8192)
            val bw = 1 + r.nextInt(65535)
            val bh = 1 + r.nextInt(65535)
            val s = Math.max(w.toFloat() / bw, h.toFloat() / bh)
            val dw = bw * s
            val dh = bh * s
            val dx = (w - dw) * .5f
            val dy = (h - dh) * .5f
            SceneGeometry.wallpaper(dest, bw, bh, w, h, true)
            check(Arrays.equals(dest, floatArrayOf(dx, dy, dx + dw, dy + dh)))
            val fit = Math.min(1f, Math.min(w / bw.toFloat(), h / bh.toFloat()))
            SceneGeometry.wallpaper(dest, bw, bh, w, h, false)
            check(Arrays.equals(dest, floatArrayOf(0f, 0f, bw * fit, bh * fit)))
            val sw = w / s
            val sh = h / s
            val x = Math.max(0, Math.round((bw - sw) * .5f))
            val y = Math.max(0, Math.round((bh - sh) * .5f))
            val crop = SceneGeometry.crop(bw, bh, w, h)
            check(x.toLong() == (crop.ushr(48)) && y.toLong() == ((crop.ushr(32)) and 65535))
            check(Math.min(bw, Math.round(x + sw)).toLong() == ((crop.ushr(16)) and 65535))
            check(Math.min(bh, Math.round(y + sh)).toLong() == (crop and 65535))
            val mix = (i % 1001) / 1000f
            val previous = r.nextFloat()
            val single = (i and 1) != 0
            val art = (i and 2) != 0
            val ambient = (i and 4) != 0
            val f = SceneGeometry.slide(0f, 1f, mix, previous, single, art, ambient).toInt()
            val target = if (single) 1f else 0f
            val moved = SceneGeometry.slide(previous, target, mix, previous, single, art, ambient)
            val expected = previous + mix * (target - previous)
            check((moved.ushr(32)).toInt() == java.lang.Float.floatToRawIntBits(expected))
            check(moved.toInt() == SceneGeometry.transitionFallback(expected, previous, single, art, ambient))
            check((f and 255) == Math.round(228 * mix))
            check(((f and SceneGeometry.VISIBLE) != 0) == (mix > 0))
            check(((f and SceneGeometry.COVERED) != 0) == (art && !ambient && (mix == 1f || (single && mix > 0))))
            if (single) {
                check(((f and SceneGeometry.PHOTO) != 0) == (mix < .76f))
                check(
                    (
                        ((f and SceneGeometry.REDRAW) != 0) == (
                            (
                                mix < .76f || previous < .76f ||
                                    tint(mix, 8) != tint(previous, 8)
                                )
                            )
                        )
                )
                if (mix < .76f) {
                    check(((f.ushr(8)) and 255) == tint(mix, 256))
                    check(((f.ushr(16)) and 15) == tint(mix, 10))
                } else
                    check(((f.ushr(20)) and 15) == tint(mix, 8))
            }
            val u = Math.min(w / 960f, h / 540f)
            val digits = 145.25f * u
            val advance = r.nextFloat() * digits
            SceneGeometry.clock(
                nativeOut, w, u, i % 4, ambient, (i % 130).toFloat(), (i % 224).toFloat(), 50f, 61f,
                digits, -(digits * .8f).toInt(), advance, if (art) 5 else 4, i % 3, 181.25f, 87.4f
            )
            SceneGeometry.clockFallback(
                reference, w, u, i % 4, ambient, (i % 130).toFloat(), (i % 224).toFloat(), 50f, 61f,
                digits, -(digits * .8f).toInt(), advance, if (art) 5 else 4, i % 3, 181.25f, 87.4f
            )
            check(Arrays.equals(nativeOut, reference))
            check(nativeOut[10] == advance)
            if (i % 3 == SceneGeometry.TALL) {
                for (k in 11 until nativeOut.size) check(nativeOut[k] == 0f)
            } else {
                val start = nativeOut[6]
                val baseline = nativeOut[4]
                val cap = nativeOut[2]
                val hours = advance * (if (art) 2 else 1)
                if (i % 3 == SceneGeometry.DUO) {
                    val gap = 20f * u
                    val visual = cap * 1.24f
                    check(nativeOut[11] == hours + gap && nativeOut[12] == start + .86f * (hours + gap * .5f))
                    check(
                        (
                            nativeOut[13] == visual * .048f && nativeOut[14] == baseline - visual * .65f &&
                                nativeOut[15] == baseline - visual * .36f
                            )
                    )
                } else {
                    val gap = 24f * u
                    check(nativeOut[11] == start + hours + gap && nativeOut[12] == start + hours + gap * .5f)
                    check(
                        (
                            nativeOut[13] == digits * .048f && nativeOut[14] == baseline - cap * .68f &&
                                nativeOut[15] == baseline - cap * .42f
                            )
                    )
                }
            }
        }
        println("Scene checks=" + count + " native=" + NativeCore.READY)
    }
}
