package com.dmamontov.tvoshome

import com.dmamontov.tvoshome.AppAction.Companion.menu
import com.dmamontov.tvoshome.AppAction.Companion.primary
import java.util.Arrays
import java.util.Collections

object AppFolderTest {
    private fun check(ok: Boolean, message: String) {
        if (!ok) throw AssertionError(message)
    }

    @JvmStatic fun main(args: Array<String>) {
        if (args.size > 0) check(NativeCore.READY != ("fallback" == args[0]), "expected mode")
        for (flags in 0..31) {
            val item = (flags and 1) != 0
            val folder = (flags and 2) != 0
            val protectedPath = (flags and 4) != 0
            val picked = (flags and 8) != 0
            val moving = (flags and 16) != 0
            val mask = FileMenu.files(item, folder, protectedPath, picked, moving)
            val expected = java.util.ArrayList<Int>()
            if (picked) {
                expected.add(if (moving) FileMenu.MOVE_HERE else FileMenu.PASTE)
                expected.add(FileMenu.CANCEL)
            } else if (item) {
                if (!folder) {
                    expected.add(FileMenu.COPY)
                    expected.add(FileMenu.MOVE)
                }
                if (!protectedPath) {
                    expected.add(FileMenu.RENAME)
                    expected.add(FileMenu.DELETE)
                }
            }
            expected.add(FileMenu.CREATE)
            check(Integer.bitCount(mask) == expected.size, "file action count")
            for (i in expected.indices)
                check(FileMenu.at(mask, i) == expected.get(i), "file action order")
            val pkg = if (picked) "com.google.android.youtube.tv" else "tv.example"
            val shown = menu(item, folder, protectedPath, pkg)
            var pos = 0
            for (action in AppAction.values())
                if (action.available(item, folder, protectedPath, pkg))
                    check(shown.get(pos++) == action, "current package action")
            check(shown.size == pos, "no extra package actions")
        }
        check(primary(false, true, true) == AppAction.OPEN, "short OK launches an app")
        check(
            (
                primary(true, true, true) == AppAction.INFO && primary(false, false, true) == AppAction.INFO &&
                    primary(false, true, false) == AppAction.INFO
                ),
            "no self launch or unavailable intent"
        )
        check(
            menu(false, false, true, "tv.example") == Arrays.asList<AppAction>(AppAction.CACHE, AppAction.STOP, AppAction.STARTUP, AppAction.INFO, AppAction.UNINSTALL),
            "held OK actions"
        )
        check(menu(true, false, true, "tv.home") == Arrays.asList<AppAction>(AppAction.CACHE, AppAction.INFO), "home protected")
        check(menu(false, true, true, "android") == Arrays.asList<AppAction>(AppAction.CACHE, AppAction.INFO), "system app")
        check(
            menu(false, true, true, "com.google.android.youtube.tv") == Arrays.asList<AppAction>(AppAction.CACHE, AppAction.STARTUP, AppAction.INFO),
            "preinstalled YouTube"
        )
        check(menu(false, false, false, "tv.example") == Arrays.asList<AppAction>(AppAction.CACHE, AppAction.INFO, AppAction.UNINSTALL), "disabled")
        check(
            AppAction.CACHE.matches("Очистить кеш") && AppAction.CACHE.matches("ОЧИСТИТЬ КЭШ") && AppAction.CACHE.matches("Clear cache"),
            "localized cache row"
        )
        for (value in Arrays.asList<String>(
            "Стереть данные",
            "Очистить данные",
            "Clear storage",
            "Clear data",
            "Clear cache and data",
            "OK",
            "Удалить",
            null
        ))
            check(!AppAction.CACHE.matches(value) && !AppAction.STOP.matches(value), "unrelated row")
        check(AppAction.STOP.matches("Остановить") && !AppAction.STOP.matches("Очистить кеш"), "stop row")

        val history = FolderHistory<FolderHistory.Row>()
        val items = Arrays.asList<FolderHistory.Row>(FolderHistory.Row { "A" }, FolderHistory.Row { "B" }, FolderHistory.Row { "C" })
        val cursor = FolderHistory.Cursor("B", 1, 134)
        for (i in 0..11) history.remember("dir" + i, items, cursor)
        for (i in 11 downTo 0) {
            val page = history.take("dir" + i)
            check(
                page!!.rows === items && page!!.cursor.top == 134 && page.cursor.resolve(page.rows) == 1,
                "restore focus and offset without another list copy"
            )
        }
        check(cursor.resolve(Arrays.asList<FolderHistory.Row>(FolderHistory.Row { "extra" }, FolderHistory.Row { "A" }, FolderHistory.Row { "B" })) == 2, "keep selected when sorted")
        check(cursor.resolve(Arrays.asList<FolderHistory.Row>(FolderHistory.Row { "A" }, FolderHistory.Row { "C" })) == 1, "removed app, use neighbour")
        check(cursor.resolve(emptyList<FolderHistory.Row>()) == -1, "empty folder")
        history.remember("parent", items, cursor)
        history.remember("large", Collections.nCopies<FolderHistory.Row>(3200, FolderHistory.Row { "item" }), cursor)
        check(history.take("parent") == null && history.take("large") != null, "bounded memory")
        history.remember("usb", items, cursor)
        history.clear()
        check(history.take("usb") == null, "forget detached volume")
        val random = java.util.Random(147)
        val expected = java.util.LinkedHashMap<String, List<FolderHistory.Row>>()
        for (i in 0..1999) {
            val key = "folder" + random.nextInt(32)
            if (i % 4 == 0) {
                val previous = history.take(key)
                check((if (previous == null) null else previous.rows) === expected.remove(key), "pop folder")
            } else {
                val count = if (i < 500) i % 5 else if (i % 89 == 0) 3100 else random.nextInt(900)
                val rows = Collections.nCopies<FolderHistory.Row>(count, FolderHistory.Row { "/sample" })
                expected.remove(key)
                var used = count.toLong()
                for (current in expected.values) used += current.size.toLong()
                while (!expected.isEmpty() && (expected.size >= 16 || used > 3000))
                    used -= expected.remove(expected.keys.iterator().next())!!.size.toLong()
                expected.put(key, rows)
                history.remember(key, rows, cursor)
            }
        }
        for (i in 0..31) {
            val key = "folder" + i
            val previous = history.take(key)
            check((if (previous == null) null else previous.rows) === expected.remove(key), "retained folder")
        }
        val moved = FolderHistory.Cursor("/sample", 1, 15)
        check(moved.resolve(Arrays.asList<FolderHistory.Row>(FolderHistory.Row { "/a" }, FolderHistory.Row { "/sample" })) == 1, "same path")
        check(moved.resolve(Arrays.asList<FolderHistory.Row>(FolderHistory.Row { "/sample" }, FolderHistory.Row { "/b" })) == 0, "shifted path")
        println("App actions, cache-only focus, back navigation, selection, scroll position and eviction OK")
    }
}
