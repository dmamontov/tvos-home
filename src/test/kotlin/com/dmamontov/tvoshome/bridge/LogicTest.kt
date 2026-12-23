package com.dmamontov.tvoshome

import java.util.Arrays
import java.util.Random

/** Native equations are checked against independent Java and framework results. */
object LogicTest {
    private var checks: Int = 0
    private val random: Random = Random(110)

    private fun check(ok: Boolean, label: String) {
        if (!ok) throw AssertionError(label + " #" + checks)
        ++checks
    }

    private fun imageAndText(value: String) {
        check(News.clean(value) == News.cleanFallback(value), "RSS " + value)
        check(News.imageSource(value) == News.imageFallback(value), "image " + value)
    }

    private fun feeds() {
        for (s in arrayOf<String>("", "   \n  hi", "Тест &amp;lt; &amp;nbsp; &amp;amp;lt; 😃", "<p>foo</p><img src=\"foo&amp;bar\" alt=\"ok\" src=\"last\">", "<img src=\"\"><img src=\"other\">", "a\u00a0b", "x\u2028y", "unterminated < ", "<img src=\"a>b\">", "<img src=\"a\" bad src=\"", " <img><imgsrc=\"x\"> "))
            imageAndText(s)
        val parts = arrayOf<String>("<tag>", "<img ", " src=\"", "x", "\"", "\" >", "<", ">", "&amp;", "&gt;", "&nbsp;", "&quot;", "&#39;", "&", "amp;", "lt;", "quot;", "#39;", "\t", "\n", "\u0000", "Привет", "🎬")
        for (i in 0..239) {
            val s = StringBuilder()
            for (k in random.nextInt(160) downTo 1) s.append(parts[random.nextInt(parts.size)])
            imageAndText(s.toString())
        }
        for (n in intArrayOf(256, 257, 258, 259, 260, 261, 500)) {
            val s = String(CharArray(n)).replace('\u0000', 'p')
            imageAndText(" " + s + "    <b>  ")
            imageAndText(s + " &amp;lt;  🏝")
        }
    }

    private fun ports() {
        for (id in arrayOf<String>("tuner", "HdMi", "DVB", "tv/HW2", "АНТЕННА", "电视"))
            for (label in arrayOf<String>("HDMI 1", "AV1", "SCART", "Cable", "USB · Stick", "PC", "Mi TV", "Медиа", "ЭФИР", "Кабель", "Спутник", "PS", "VGA", "ДТВ", "Ypbpr", "Aerial", "Media", "SCART USB", "Çatal", "TV вход", "S-Video", "いろ")) {
                for (type in intArrayOf(0, 1000, 1001, 1002, 1003, 1004, 1005, 1006, 1007, 1008, 1024)) {
                    val `in` = Inputs.Input()
                    `in`.id = id
                    `in`.label = label
                    `in`.type = type
                    `in`.usb = random.nextInt(8) == 0
                    val rank = Inputs.rank(`in`)
                    val tuner = Inputs.tuner(`in`)
                    val glyph = Inputs.glyph(`in`)
                    `in`.classifyPort()
                    check(Inputs.rank(`in`) == rank && tuner == Inputs.tuner(`in`) && glyph == Inputs.glyph(`in`), "input")
                }
            }
    }

    private fun recents() {
        val data = arrayOf<String>("", "a", ",", "a,b,b,c,,", "own,a,own,b", "x.y,тест", "Aa,BB,Aa", "c,d,b", "😀,b,")
        for (a in data)
            for (b in data)
                check(Arrays.equals(RecentOrder.candidates(a, b, "own"), RecentOrder.candidatesFallback(a, b, "own")), "order")
        val large = StringBuilder()
        for (i in 0..74) large.append("pkg").append(i).append(',')
        check(RecentOrder.candidates(large.toString(), "pkg1,other", "own").size == 77, "large catalog")
        for (n in intArrayOf(0, 1, 2, 3, 15, 16, 21, 171, 1024, 1025)) {
            val times = LongArray(n)
            for (i in 0 until n) times[i] = (random.nextInt(13) - 3).toLong()
            val sorted = RecentOrder.byUsage(times)
            var pos = 0
            for (t in 9 downTo 1)
                for (i in 0 until n)
                    if (times[i] == t.toLong()) check(sorted[pos++] == i, "stable sort")
            check(pos == sorted.size, "usage count")
        }
        val previous = arrayOf<String?>("shown", "failed", null, "later")
        val names = arrayOf<String?>("shown", "failed", "later", "Aa", "BB", null, "Aa", "new", "new", "later")
        val used = longArrayOf(55, 27, 6, 4, 9, 11, 9, 0, 5, 6)
        check(
            Arrays.equals(
                RecentOrder.byUsage(used, names, previous, 2),
                intArrayOf(4, 6, 2, 8)
            ),
            "prefix, stable ties, collisions and newest usage"
        )
        for (n in intArrayOf(0, 12, 256, 512, 513, 1024, 1025)) {
            val apps = arrayOfNulls<String>(n)
            val last = LongArray(n)
            for (i in 0 until n) {
                apps[i] = if (i % 3 == 0) names[i % names.size] else "app" + i
                last[i] = 1 + (i * 17L % 23)
            }
            if (n == 12) apps[3] = String(CharArray(513))
            val seen = java.util.HashSet<String>()
            seen.add("shown")
            seen.add("failed")
            val actual = RecentOrder.byUsage(last, apps, previous, 2)
            var next = 0
            for (t in 23 downTo 1)
                for (i in 0 until n)
                    if (last[i] == t.toLong() && apps[i] != null && seen.add(apps[i]!!))
                        check(actual[next++] == i, "first usage per app")
            check(next == actual.size, "distinct usage count")
        }
        val special = arrayOf<String>("com.teamsmart.videomanager.tv", "com.netflix.mediaclient", "com.apple.atve.sony.appletv", "tv.twitch.android.viewer")
        val standard = arrayOf<String>("com.google.android.youtube.tv", "com.netflix.ninja", "com.apple.atve.androidtv.appletv", "tv.twitch.android.app")
        for (i in special.indices) {
            val expected = "app-logos/" + standard[i] + ".png"
            check(
                (
                    AppLogos.path(special[i], false) == null && expected == AppLogos.path(special[i], true) &&
                        expected == AppLogos.path(standard[i], false)
                    ),
                "recent alias"
            )
        }
        check(
            (
                AppLogos.ink(AppLogos.path("com.netflix.mediaclient", true)) == 0xE50914 &&
                    AppLogos.ink(AppLogos.path("com.spotify.music", false)) == 0x1ED760 &&
                    AppLogos.ink(AppLogos.path("com.hbo.hbonow", true)) == 0xFFFFFF
                ),
            "logo ink"
        )
    }

    private fun size(w: Int, h: Int): Long {
        return (w.toLong() shl 32) or h.toLong()
    }

    private fun covers() {
        val cases = longArrayOf(0, size(63, 2000), size(4096, 47), size(64, 48), size(4096, 48), size(85, 100), size(512, 512), size(512, 288), size(1440, 810), size(1920, 1080), size(8000, 576), size(800, 1200))
        for (art in cases)
            for (album in cases)
                for (icon in cases) {
                    var best = 0
                    var index = 0
                    var slot = 0
                    for (item in longArrayOf(art, album, icon)) {
                        ++slot
                        val w = (item.ushr(32)).toInt()
                        val h = item.toInt()
                        val score = if (w < 64 || h < 48) 0 else Math.min(w, h * 16 / 9)
                        check(DisplayRules.coverWidth(w, h) == score, "provider crop")
                        if (score > best) {
                            best = score
                            index = slot
                        }
                    }
                    check(DisplayRules.coverChoice(art, album, icon) == size(index, best), "embedded cover priority")
                }
    }

    private fun typography() {
        for (variant in 0..7) {
            val regular = (variant and 3) == 1
            val semibold = (variant and 3) == 2
            val display = (variant and 3) == 3
            for (i in 0..480) {
                val units = 9f + i / 10f
                val small = Math.max(0f, Math.min(1f, (14.5f - units) / 3.5f))
                val large = Math.max(0f, Math.min(1f, (units - 15.5f) / 13f))
                var tracking = (if (regular) -.011f else if (semibold) -.003f else -.006f) - small * .004f - large * .008f
                if (display) tracking = .014f - large * .014f
                if ((variant and 4) != 0) tracking = -.004f
                val strength = Math.min(1f, (units - 9f) / 2f)
                val scale = if (display) .992f else (if (regular) .949f else if (semibold) .958f else .955f) + small * .007f
                val pair = DisplayRules.typography(units, variant)
                check(pair.toInt() == java.lang.Float.floatToRawIntBits(tracking * strength), "letter spacing")
                check(
                    (pair.ushr(32)).toInt() == java.lang.Float.floatToRawIntBits(units * (1f + strength * (scale - 1f))),
                    "optical text size"
                )
            }
        }
    }

    private fun display() {
        covers()
        typography()
        // Source corners in clockwise order starting at the top left.
        val corners = arrayOf<String>("0123", "0123", "1032", "2301", "3210", "0321", "1230", "2103", "3012", "0123")
        for (tag in corners.indices) {
            val matrix = DisplayRules.photo(tag, -7, 11, 54, 48)
            val swap = tag >= 5 && tag <= 8
            for (i in 0..3) {
                val x = if (i == 1 || i == 2) (if (swap) 37 else 61) else 0
                val y = if (i >= 2) (if (swap) 61 else 37) else 0
                val at = corners[tag][i] - '0'
                check(
                    (
                        matrix[0] * x + matrix[1] * y + matrix[2] == (if (at == 1 || at == 2) 54 else -7).toFloat() &&
                            matrix[3] * x + matrix[4] * y + matrix[5] == (if (at >= 2) 48 else 11).toFloat() &&
                            matrix[6] == 0f && matrix[7] == 0f && matrix[8] == 1f
                        ),
                    "EXIF corners"
                )
            }
        }
        val samples = IntArray(16)
        val effect = FloatArray(6)
        val previous = FloatArray(6)
        for (i in 0..4999) {
            if (i < 256)
                Arrays.fill(samples, -0x1000000 or i * 0x010101)
            else
                for (j in 0..15) samples[j] = random.nextInt()
            for (flags in 0..3) {
                val panel = (flags and 1) != 0
                val menu = (flags and 2) != 0
                val min = if (random.nextBoolean()) 0 else random.nextInt(256)
                check(DisplayRules.glass(samples, panel, menu, min) == DisplayRules.glassFallback(samples, panel, menu, min), "glass")
            }
            val w = 1 + random.nextInt(4096)
            val h = 1 + random.nextInt(2160)
            val bw = 64 + random.nextInt(16320)
            val bh = 48 + random.nextInt(16336)
            val rx = (i % 123 - 61) / 10f
            val ry = (i % 143 - 71) / 10f
            val fx = if (i % 2 == 0) 1 else 0
            val fy = fx - 1
            val alpha = DisplayRules.glint(effect, w, h, rx, ry, fx.toFloat(), fy.toFloat())
            check((alpha == DisplayRules.glintFallback(previous, w, h, rx, ry, fx.toFloat(), fy.toFloat()) && Arrays.equals(effect, previous)), "moving highlight")
            check(DisplayRules.player(w, h, bw, bh) == DisplayRules.playerFallback(w, h, bw, bh), "player")
            var limit = 1
            while (bw / (2 * limit) >= w && bh / (2 * limit) >= h) limit *= 2
            check(DisplayRules.sample(bw, bh, w, h) == limit, "sample")
            val preview = Math.min(Math.round(w * .75f), Math.round(h * 4f / 3f))
            check(TvGrid.previewWidth(w, h) == preview, "preview")
            check(TvGrid.captureWidth(w, h) == Math.max(16, Math.min(1440, (preview + 15) / 16 * 16)), "capture")
            val label = random.nextFloat() * 1600
            val value = random.nextFloat() * 600
            val available = w.toFloat() - value - 12f
            check((TvGrid.stackSetting(w, label, value, 12, 64, 250) == ((value > 0 && (value > 250 || label > 1.8f * available || (value > 64 && label > available))))), "label wrap")
        }
    }

    private fun weather() {
        if (NativeCore.READY)
            for (c in -1..120) {
                val expected = if (c == 0)
                    1
                else if (c == 1 || c == 2)
                    2
                else if (c == 45 || c == 48)
                    3
                else if (c >= 51 && c <= 57)
                    4
                else if (c >= 61 && c <= 67 || c >= 80 && c <= 82)
                    5
                else if (c >= 71 && c <= 77 || c == 85 || c == 86) 6 else if (c >= 95) 7 else 0
                check(DisplayRules.shape0(c) == expected, "weather icon")
            }
        for (code in -1..110)
            for (day in booleanArrayOf(false, true))
                check(Weather.condition(code, day) == Weather.conditionFallback(code, day), "condition")
        for (i in 0..299) {
            val data = Weather.Data()
            val f = random.nextBoolean()
            if (f) data.windUnit = "mph"
            data.temp = random.nextInt(120) - 40
            for (k in i % 8 downTo 1) data.hours.add(Weather.Hour())
            for (k in i % 7 downTo 1) {
                val d = Weather.Day()
                d.min = random.nextInt(120) - 40
                d.max = d.min + random.nextInt(20)
                data.days.add(d)
            }
            if (!data.days.isEmpty()) {
                data.min = Math.min(data.temp, data.days.get(0).min)
                data.max = Math.max(data.temp, data.days.get(0).max)
            }
            val layout = ForecastLayout(data)
            var min = data.temp
            var max = data.temp
            for (k in 0 until layout.days) {
                min = Math.min(min, data.days.get(k).min)
                max = Math.max(max, data.days.get(k).max)
            }
            check(layout.min == min && layout.max == max && layout.current() == layout.position(data.temp), "extrema")
            for (k in 0 until layout.days) {
                val a = if (k == 0) data.min else data.days.get(k).min
                val b = if (k == 0) data.max else data.days.get(k).max
                check(layout.left(k) == layout.position(a) && layout.right(k) == layout.position(b), "range")
                check((layout.lowColor(k) == ForecastLayout.colorFallback(a, f) && layout.highColor(k) == ForecastLayout.colorFallback(b, f)), "range colors")
            }
            for (k in 0 until layout.hours)
                check(layout.hourCenter(k) == 20 + 360f * (k + .5f) / layout.hours, "hours")
        }
    }

    @JvmStatic fun main(args: Array<String>) {
        check(NativeCore.READY == (args.size == 0), "mode")
        feeds()
        ports()
        recents()
        display()
        weather()
        println("Logic checks=" + checks + " native=" + NativeCore.READY)
    }
}
