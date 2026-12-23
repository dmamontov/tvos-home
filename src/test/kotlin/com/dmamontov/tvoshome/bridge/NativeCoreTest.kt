package com.dmamontov.tvoshome

import com.dmamontov.tvoshome.MediaWatchService.Store.ProgramList
import com.dmamontov.tvoshome.MediaWatchService.Store.RawTvProgram
import java.util.Locale
import java.util.Random

/** Same inputs in a JVM or app_process, with and without the packaged JNI library. */
object NativeCoreTest {
    private val rng: Random = Random(107)
    private var signature: Long = 1
    private var checks: Int = 0

    private fun check(ok: Boolean, label: String) {
        if (!ok) throw AssertionError(label)
        checks++
    }

    private fun record(v: Int) {
        signature = signature * 31 + v
    }

    private fun grid(row: TvGrid) {
        record(row.width)
        record(row.tile)
        record(row.padX)
        record(row.padY)
        record(row.columns)
        for (i in 0 until row.columns) record(row.start(i))
    }

    private fun geometry() {
        for (w in intArrayOf(854, 960, 1280, 1366, 1920, 2048, 2560, 3440, 3840, 7680)) {
            val unit = w / 960f
            for (c in 1..15) grid(TvGrid.forColumns(w, unit, c)!!)
            for (i in 40..160) grid(TvGrid.apps(w, unit, i / 100f)!!)
        }
        for (i in 0..4096) {
            val t = i / 4096f
            record(java.lang.Float.floatToIntBits(TvGrid.focusProgress(t)))
            record(java.lang.Float.floatToIntBits(TvGrid.shortFocusProgress(t)))
            record(TvGrid.slideDuration(285, (i - 2048).toFloat(), 1920))
            record(TvGrid.gridTint(t))
            record(TvGrid.fadeIndex(t, 9))
            record(FileTree.sample(i * 7 + 1, i * 3 + 1))
            record(TvGrid.coverSample(i * 13 + 1, i + 1))
        }
        val cells = IntArray(4 * 64)
        for (turn in 0..499) {
            val n = 1 + rng.nextInt(64)
            val current = rng.nextInt(n)
            for (i in 0 until n) {
                cells[i * 4] = rng.nextInt(12) * 96
                cells[i * 4 + 1] = rng.nextInt(9) * 96
                cells[i * 4 + 2] = 40 + rng.nextInt(170)
                cells[i * 4 + 3] = if (i == n / 2) 1 else 0
            }
            for (key in 19..22) {
                val index = TvGrid.moveFallback(cells, n, current, key, 8)
                if (NativeCore.READY) check(index == NativeCore.move(cells, n, current, key, 8), "panel")
                record(index)
            }
        }
        val out = FloatArray(13 * 4)
        for (screen in intArrayOf(1280, 1920, 3840, 5120)) {
            val width = TvGrid.previewWidth(screen, 1080)
            val step = width + Math.round(width * -.06f)
            for (anchor in 0..12) {
                if (NativeCore.READY)
                    check(
                        (
                            NativeCore.deck(
                                out, 13, anchor, screen, width,
                                false, 2f, 0, screen, 0
                            ) == anchor * step
                            ),
                        "deck"
                    )
                for (i in 0..12) {
                    val rel = i - anchor
                    val offset = TvGrid.previewOffset(Math.min(1, rel), width, step)
                    val scale = TvGrid.previewScale(rel)
                    val opacity = if (rel >= 0) 1f else if (rel == -1) .77f else if (rel == -2) .48f else 0f
                    val ahead = rel == -3 || (rel >= 2 && screen <= 2 * width)
                    val warm = if (TvGrid.warmPreview(rel, screen, width)) (if (ahead) 2 else 1) else 0
                    if (NativeCore.READY)
                        check(
                            (
                                out[i * 4] == offset && out[i * 4 + 1] == scale &&
                                    out[i * 4 + 2] == opacity && out[i * 4 + 3] == warm.toFloat()
                                ),
                            "card"
                        )
                }
            }
        }
    }

    private fun text() {
        val values = arrayOf<String>("a", "p", "YouTube TV", "IVI Онлайн", "Кино Поиск", "ёЖ", "TV HD 2024", "про-смотр", "к.", "файл.txt", "a1/b", "фото-1.JPG", "HDMI 2", "🚀", "müzik", "Привет, мир", "도", "Σίγμα", "გამარჯობა", "ニュース", "яблоко", "ВК Видео", "⚽ футбол", "a..b", "a😀b", ".", " .", "x x", "🇷🇺", "A\tb", "\uFFFD", "\u0000", "file\u200b.txt", "a•b")
        for (name in values) {
            check(FileTree.validName(name) == FileTree.validNameFallback(name), "name " + name)
            for (query in values) {
                val keywords = "source hdmi пульт ввод приложения input giri\u015f"
                val q = query.lowercase(Locale.ROOT).trim({ it <= ' ' })
                val previous = if (q.isEmpty()) -1 else Search.scoreFallback(name.lowercase(Locale.ROOT), keywords, q)
                check(Search.score(name, keywords, query) == previous, name + "/" + query)
            }
        }
        var saved = ""
        for (i in 0..1499) {
            if (i % 33 == 0) saved += ",,"
            val pkg = "tv.x." + rng.nextInt(18)
            val add = rng.nextBoolean()
            val expect = RecentOrder.updateFallback(saved, pkg, add)
            val got = RecentOrder.update(saved, pkg, add)
            check(expect == got && (expect !== saved || got === saved), "recent")
            saved = got!!
        }
        for (prefix in arrayOf<String>("v=", "/embed/", "/shorts/", "youtu.be/", "/vi/", "/vi_webp/", "/missing/"))
            for (id in arrayOf<String>("x", "abcdefghij_", "abcdefghij:", "12345678901!", "a\u0000b12345678", "ab-CD_12345")) {
                val url = "http://test/" + prefix + id
                check(VideoIds.extract(url) == VideoIds.extractFallback(url), url)
            }
        for (code in arrayOf<String>("allow", "ignore", "ignore; age", "ignore;", "allowx", "allow\nother", ""))
            for (prefix in arrayOf<String>("", "RUN_ANY_IN_BACKGROUND: ", "RUN_ANY_IN_BACKGROUND:\t")) {
                val s = "  " + prefix + code + "\r\n"
                check(AppStartup.parse(s) == AppStartup.parseFallback(s), "policy")
            }
    }

    private fun media() {
        for (max in intArrayOf(1, 2, 8, 24, 50, 257)) {
            val list = ProgramList(max)
            for (i in 0..999) {
                val r = RawTvProgram()
                r.priorityBucket = rng.nextInt(4)
                r.engagementTs = if (i % 3 == 0) rng.nextLong() else rng.nextInt(12).toLong()
                r.weight = rng.nextInt(11) - 5
                r.id = rng.nextInt(10).toLong()
                val source = if (r.priorityBucket == 1) 3 else r.priorityBucket
                val pos = if (r.priorityBucket == 1) 1L else 0L
                val slot = list.slot(source, pos, 0, r.metric(), r.id)
                val at = if (slot < 0) -1 else slot.ushr(2)
                check(slot < 0 || (slot and 3) == r.priorityBucket, "bucket")
                check(at == r.insertionIndex(list.rows, max), "order")
                if (at >= 0 && i % 7 != 0) list.insert(at, r)
            }
        }
        for (bits in 0..7) {
            val a = (bits and 1) != 0
            val b = (bits and 2) != 0
            val c = (bits and 4) != 0
            for (id in -1..0x2000)
                check(AudioDevices.kind(id, a, b, c) == AudioDevices.kindFallback(id, a, b, c), "audio class")
            val actions = AudioDevices.Action.values()
            for (state in -1..4)
                for (i in -1 until actions.size) {
                    val sent = if (i < 0) null else actions[i]
                    check(AudioDevices.next(a, b, c, state, sent) == AudioDevices.nextFallback(a, b, c, state, sent), "audio state")
                }
        }
        val frames = AirPlayFrames()
        var now = 4_000_000_000L
        var pts: Long = 0
        for (i in 0..3999) {
            pts += (rng.nextInt(150000) - 20000).toLong()
            now += rng.nextInt(45000000).toLong()
            record((frames.presentationNs(pts, now) - now).toInt())
        }
    }

    private fun weather() {
        for (i in -100..500) {
            check(Weather.wwoCode(i) == Weather.wwoCodeFallback(i), "WWO")
            for (f in booleanArrayOf(true, false))
                check(ForecastLayout.color(i, f) == ForecastLayout.colorFallback(i, f), "temperature")
            val t = i / 5.0
            val rh = 55.0
            val wind = 4.0
            val e = rh / 100 * 6.105 * Math.exp(17.27 * t / (237.7 + t))
            check(Math.abs(Weather.apparent(t, rh, wind) - (t + .33 * e - .70 * wind - 4.0)) < 1e-9, "apparent")
        }
        for (a in arrayOf<String>("", "heavy", "light", "中"))
            for (b in arrayOf<String>("fog", "rain", "sleet", "snow", "rainshowers", "snowandthunder", "clearsky", "fair", "partlycloudy"))
                for (c in arrayOf<String>("", "_day", "_polartwilight", "_night")) {
                    val symbol = a + b + c
                    check(Weather.metCode(symbol) == Weather.metCodeFallback(symbol), symbol)
                }
    }

    @JvmStatic fun main(args: Array<String>) {
        val nativeMode = args.size == 0
        check(NativeCore.READY == nativeMode, "unexpected library availability")
        geometry()
        text()
        media()
        weather()
        println("Core passed=" + checks + " native=" + nativeMode + " layoutAndTiming=" + signature)
    }
}
