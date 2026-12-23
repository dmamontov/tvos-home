package com.dmamontov.tvoshome

import android.database.Cursor
import android.database.MatrixCursor
import com.dmamontov.tvoshome.MediaWatchService.Store.Channel
import com.dmamontov.tvoshome.MediaWatchService.Store.ProgramList
import com.dmamontov.tvoshome.MediaWatchService.Store.RawTvProgram
import java.lang.reflect.Proxy
import java.util.Arrays

/** No provider, user history or media access. On Android also exercise MatrixCursor. */
object ProgramCursorTest {
    private var checks: Int = 0

    private val NAMES: Array<String> = arrayOf<String>("_id", "last_playback_position_millis", "duration_millis", "weight", "last_engagement_time_utc_millis", "title", "episode_title", "episode_display_number", "season_display_number", "short_description", "logo_uri", "preview_video_uri", "browsable", "channel_id", "display_name", "app_link_intent_uri", "package_name")

    private fun check(ok: Boolean, name: String) {
        if (!ok) throw AssertionError(name + " at " + checks)
        ++checks
    }

    private fun values(id: Long): Array<Any?> {
        return arrayOf<Any?>(id, 0L, 100L, 0, 0L, " Фильм ", "Серия 🧭", "2", "1", "short", "img", null, 1, 7L, "Continue watching", "channel", " pkg ")
    }

    private class Source {
        var row: Array<Any?> = values(1)
        var lookups: Int = 0
        var titleReads: Int = 0
        var transientFailure: Boolean = false
        val cursor: Cursor = Proxy.newProxyInstance(
            Cursor::class.java.getClassLoader(),
            arrayOf<Class<*>>(Cursor::class.java),
            { proxy, method, args ->
                val key = method.getName()
                if (key == "getColumnIndex") {
                    ++lookups
                    if (args[0] == "title" && transientFailure) {
                        transientFailure = false
                        throw IllegalStateException("temporary")
                    }
                    return@newProxyInstance Arrays.asList<String>(*NAMES).indexOf(args[0])
                }
                val index = args[0] as Int
                if (key == "isNull") return@newProxyInstance row[index] == null
                if (key == "getLong") return@newProxyInstance (row[index] as Number).toLong()
                if (key == "getInt") return@newProxyInstance (row[index] as Number).toInt()
                if (key == "getString") {
                    if (index == 5) ++titleReads
                    return@newProxyInstance row[index].toString()
                }
                throw AssertionError(key)
            }
        ) as Cursor
    }

    private fun fields() {
        val s = Source()
        var cursor = ProgramCursor(s.cursor)
        val list = ProgramList(1)
        check(list.wantsPreviews(), "empty provider")
        val channel = cursor.channel()
        check(
            (
                cursor.visible() && cursor.packageName() == "pkg" && cursor.channelId() == 7L &&
                    cursor.id() == 1L && channel.priority
                ),
            "fields"
        )
        s.row[1] = 98L
        cursor.add(list, "pkg", channel)
        check(list.rows.isEmpty() && s.titleReads == 0, "completed")
        s.row[1] = 97L
        cursor.add(list, "pkg", channel)
        val row = list.rows.get(0)
        check(
            (
                row.id == 1L && row.title == "Фильм" && row.sub == "S1 · E2 · Серия 🧭" &&
                    row.art == "img" && row.link == "channel" && row.priorityBucket == 1
                ),
            "episode"
        )
        check(list.wantsPreviews(), "preview may still displace another preview")
        val lookups = s.lookups
        for (i in 0..29) cursor.add(list, "pkg", channel)
        check(s.lookups == lookups && s.titleReads == 1, "skip tied rows")
        s.row = values(2)
        s.row[6] = null
        s.row[5] = s.row[6]
        cursor.add(list, "pkg", null)
        check(row.id == 1L && list.rows.get(0) == row, "no eviction")
        s.row[6] = "episode only"
        s.row[8] = null
        s.row[11] = "preview"
        cursor.add(list, "pkg", null)
        check(
            (
                list.rows.get(0) == row && row.id == 2L && row.title == "episode only" &&
                    row.sub == "E2" && row.link == "preview" && row.priorityBucket == 0
                ),
            "reuse"
        )
        check(!list.wantsPreviews(), "full watch next window")
        check(list.slot(0, 0, 0, java.lang.Long.MAX_VALUE, 99) == 0, "alias watch next can still win")
        s.row = values(3)
        s.row[6] = "фильм"
        s.row[7] = null
        s.row[9] = "ФИЛЬМ"
        s.row[10] = null
        s.row[12] = 0
        check(!cursor.visible(), "not browsable")
        var plain = ProgramList(1)
        cursor.add(plain, "a", channel)
        check(plain.rows.get(0).sub == channel.name && plain.rows.get(0).art!!.isEmpty(), "channel")
        s.row[9] = " Description "
        s.row[3] = 42
        cursor.add(plain, "b", channel)
        check(
            (
                plain.rows.get(0).sub == "Description" && plain.rows.get(0).pkg == "b" &&
                    plain.rows.get(0).weight == 42 && plain.rows.get(0).priorityBucket == 2
                ),
            "weight"
        )
        s.transientFailure = true
        cursor = ProgramCursor(s.cursor)
        s.row[6] = null
        plain = ProgramList(3)
        cursor.add(plain, "p", null)
        cursor.add(plain, "p", null)
        check(plain.rows.size == 1 && plain.rows.get(0).title == "Фильм", "lookup retry")
    }

    private fun merge() {
        val programs = java.util.ArrayList<RawTvProgram>()
        for (title in arrayOf<String>("Dismissed", "One", "One", "ONE", "Two", "Three")) {
            val row = RawTvProgram()
            row.title = title
            row.pkg = "app"
            row.link = "play/" + programs.size
            row.pos = programs.size * 1000L
            row.dur = 80000
            programs.add(row)
        }
        val items = java.util.ArrayList<Suggestions.Item>()
        val dismissed = setOf<String>("app|Dismissed")
        MediaWatchService.Store.appendPrograms(items, programs, 2, dismissed, null)
        check(
            items.size == 2 && items.get(0).title == "One" && items.get(1).title == "ONE",
            "global key comparison"
        )
        check(items.get(0).link == "play/1" && items.get(0).published == 1000L, "first launch data")
        items.clear()
        MediaWatchService.Store.appendPrograms(items, programs, 2, dismissed, arrayOfNulls<String>(2))
        check(
            items.size == 2 && items.get(1).title == "Two" && items.get(1).published == 4000L,
            "per-package title comparison"
        )
    }

    private fun matrix() {
        MatrixCursor(NAMES).use({ c ->
            for (i in 0..39) {
                val row = values(i.toLong())
                row[1] = i
                c.addRow(row)
            }
            val cursor = ProgramCursor(c)
            val list = ProgramList(4)
            while (c.moveToNext()) cursor.add(list, "a", null)
            check(list.rows.size == 4, "android shortlist")
            for (i in 0..3) {
                val row = list.rows.get(i)
                check(row.id == (39 - i).toLong() && row.pos == row.id && row.sub == "S1 · E2 · Серия 🧭", "android row")
            }
        })
    }

    @JvmStatic fun main(args: Array<String>) {
        check(NativeCore.READY == (args.size == 0 || args[0] == "native"), "mode")
        fields()
        merge()
        if ("Dalvik" == System.getProperty("java.vm.name")) matrix()
        val parts = Arrays.asList<String>(
            "",
            "2",
            "中文",
            "Трейлер 🎥",
            String(CharArray(256)),
            String(CharArray(257)),
            String(CharArray(1024)),
            String(CharArray(1025))
        )
        for (season in parts)
            for (ep in parts)
                for (title in parts) {
                    val ref = if (ep.isEmpty())
                        title
                    else
                        (
                        (if (season.isEmpty()) "" else "S" + season + " · ") + "E" + ep +
                            (if (title.isEmpty()) "" else " · " + title)
                        )
                    check(WatchRules.episodeLabel(season, ep, title) == ref, "label length")
                }
        for (limit in intArrayOf(1, 8, 256, 257)) {
            val rows = ProgramList(limit)
            for (source in intArrayOf(0, 2, 3)) {
                for (dur in longArrayOf(0, -1, 100, 1000, java.lang.Long.MAX_VALUE)) {
                    for (pos in longArrayOf(-1, 0, 1, 97, 98, 970, 971, java.lang.Long.MAX_VALUE)) {
                        val bucket = if (source == 0) 0 else if (pos > 0) 1 else source
                        check(
                            rows.slot(source, pos, dur, 0L, 0L) == (if (dur > 0 && pos > dur * .97) -1 else bucket),
                            "eligibility"
                        )
                    }
                }
            }
        }
        println("ProgramCursor passed " + checks + " native=" + NativeCore.READY)
    }
}
