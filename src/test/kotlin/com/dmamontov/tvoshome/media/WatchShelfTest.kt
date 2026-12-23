package com.dmamontov.tvoshome

import java.util.ArrayList
import java.util.Collections

object WatchShelfTest {
    private var checks: Int = 0

    private fun check(ok: Boolean) {
        if (!ok) throw AssertionError("WatchShelf " + checks)
        ++checks
    }

    private fun repeat(value: String, count: Int): String {
        val b = StringBuilder()
        for (i in 0 until count) b.append(value)
        return b.toString()
    }

    fun rows(count: Int): List<Suggestions.Item> {
        val data = ArrayList<Suggestions.Item>()
        for (i in 0 until count) {
            val it = Suggestions.Item()
            it.pkg = "example.alias"
            it.key = "example.alias|Тест 🧩 " + i
            it.title = "Тест " + i
            it.overview = "Часть " + i
            it.backdrop = "cover" + i
            it.progress = i / 20f
            it.remainingMin = 16 - i
            it.link = "sample:" + i
            data.add(it)
        }
        return data
    }

    fun localReference(it: Suggestions.Item): String {
        if (it.remainingMin > 0 && it.overview != null && !it.overview!!.isEmpty() && it.overview != it.title)
            return it.overview + " · " + it.remainingMin + " мин"
        if (it.remainingMin > 0) return it.remainingMin.toString() + " мин"
        return if (it.overview == null || it.overview!!.isEmpty()) "Продолжить" else it.overview!!
    }

    fun cloudReference(it: WatchCloud.Item): String {
        val s = StringBuilder()
        if (it.season >= 0 && it.episode >= 0)
            s.append('S').append(it.season).append(" · E").append(it.episode)
        else if (it.episode >= 0) s.append('E').append(it.episode)
        val min = Math.max(0L, it.duration - it.position) / 60_000L
        if (it.upNext || min > 0) {
            if (s.length != 0) s.append(" · ")
            if (it.upNext)
                s.append("Далее")
            else
                s.append(min).append(" мин")
        }
        return if (s.length == 0) "Продолжить" else s.toString()
    }

    fun shelf(values: List<Suggestions.Item>): WatchShelf {
        return WatchShelf("example", "Кино", values, " мин", "Продолжить")
    }

    private fun labels() {
        val full = repeat("🎥", 512)
        val tail = repeat("я", 128)
        if (NativeCore.READY) {
            check(WatchRules.caption0(full, -1, -1, 123, tail) == full + " · 123" + tail)
            check(WatchRules.caption0(full + "A", -1, -1, 1, tail) == null)
            check(WatchRules.caption0(null, 1, 2, 3, tail + "!") == null)
        }
        check(WatchRules.caption(null, 2, 0, 99, tail + "!") == "S2 · E0 · 99" + tail + "!")
        for (info in arrayOf<String?>(null, "", "Тест 0", " \u0000 ", full, full + "🚀", "字幕", "صوت")) {
            for (minutes in intArrayOf(-1, 0, 1, 120, Integer.MAX_VALUE)) {
                val values = rows(1)
                val it = values.get(0)
                it.overview = info
                it.remainingMin = minutes
                check(localReference(it) == shelf(values).subtitle(0))
            }
        }
        val cloud = WatchCloud.Item()
        val ids = intArrayOf(-1, 0, 1, 10, Integer.MAX_VALUE)
        val times = longArrayOf(java.lang.Long.MIN_VALUE, -1, 0, 1, 59999, 60000, 61000, 250000, java.lang.Long.MAX_VALUE)
        for (s in ids)
            for (e in ids)
                for (d in times)
                    for (p in times) {
                        cloud.season = s
                        cloud.episode = e
                        cloud.duration = d
                        cloud.position = p
                        for (next in 0..1) {
                            cloud.upNext = next != 0
                            check(cloudReference(cloud) == WatchShelf.cloudSubtitle(cloud, " мин", "Далее", "Продолжить"))
                        }
                    }
    }

    private fun bindings() {
        check(WatchShelf.EMPTY.isEmpty)
        val initial = shelf(rows(5))
        check(initial.samePresentation(shelf(rows(7))))
        check(!initial.samePresentation(shelf(rows(4))))
        check(!initial.samePresentation(WatchShelf("other", "Кино", rows(5), " мин", "Продолжить")))
        check(!initial.samePresentation(WatchShelf("example", "Видео", rows(5), " мин", "Продолжить")))
        var fresh: List<Suggestions.Item> = rows(5)
        fresh.get(3).link = "other:episode"
        fresh.get(3).published = 300
        val next = shelf(fresh)
        check(initial.samePresentation(next))
        check(next.item(3) == fresh.get(3) && "example.alias" == next.item(3).pkg)
        check(initial.progress(0) == .08f && initial.progress(3) == .15f)
        for (i in 0..5) {
            fresh = rows(5)
            val row = fresh.get(4)
            when (i) {
                0 -> row.key = null
                1 -> row.title = "other"
                2 -> row.backdrop = ""
                3 -> row.remainingMin--
                4 -> row.overview = null
                else -> row.progress = 1f
            }
            check(!initial.samePresentation(shelf(fresh)))
        }
        val seen = arrayOfNulls<String>(5)
        check(!WatchShelf.addTitle(seen, 0, " \t "))
        check(!WatchShelf.addTitle(seen, 0, null))
        check(WatchShelf.addTitle(seen, 0, " ФИЛЬМ \n"))
        check(!WatchShelf.addTitle(seen, 1, "фильм"))
        check(WatchShelf.addTitle(seen, 1, "İ"))
        check(!WatchShelf.addTitle(seen, 2, "i\u0307"))
        var data: List<Suggestions.Item> = rows(20)
        check(WatchShelf.hasKey(data, data.get(19).key) && !WatchShelf.hasKey(data, null))
        var previous: List<Suggestions.Item> = rows(20)
        check(ShelfCache.sameRows(previous, data))
        data.get(19).progress = -0f
        check(!ShelfCache.sameRows(previous, data))
        data = rows(20)
        Collections.swap(data, 2, 8)
        check(!ShelfCache.sameRows(previous, data))
        check(!ShelfCache.sameRows(previous, emptyList<Suggestions.Item>()))
        previous = rows(1)
        previous.get(0).key = "Aa"
        data = rows(1)
        data.get(0).key = "BB"
        check(!ShelfCache.sameRows(previous, data))
        data.get(0).key = "Aa"
        data.get(0).progress = -0f
        check(!ShelfCache.sameRows(previous, data))
        previous = rows(5)
        for (i in 0..11) {
            data = rows(5)
            val row = data.get(4)
            when (i) {
                0 -> row.link = "other"
                1 -> row.published = 123456789
                2 -> row.remainingMin++
                3 -> row.overview = "new"
                4 -> row.year = "2027"
                5 -> row.rating = 5.3
                6 -> row.genres = "Cinema"
                7 -> row.providerId = -2
                8 -> row.type = "tv"
                9 -> row.logo = "new"
                10 -> row.backdrop = "other"
                else -> row.id = -1
            }
            check(!ShelfCache.sameRows(previous, data))
            check(ShelfCache.sameArt(previous.get(4), row) == (i < 7))
        }
        data.get(4).title = data.get(1).title
        check(ShelfCache.position(data, data.get(1).title) == 4)
        check(ShelfCache.position(data, "missing") == 0)
    }

    @JvmStatic fun main(args: Array<String>) {
        check(NativeCore.READY == (args.size == 0 || args[0] == "native"))
        labels()
        bindings()
        println("WatchShelf checks=" + checks + " native=" + NativeCore.READY)
    }
}
