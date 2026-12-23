package com.dmamontov.tvoshome

import java.util.Arrays

/** [primary count, primary actions..., secondary actions...]. Text never
 * determines the command or whether an item is destructive. */
object MenuPlan {
    const val OPEN: Int = 1
    const val MOVE: Int = 2
    const val RENAME: Int = 3
    const val ICON: Int = 4
    const val SHOW: Int = 5
    const val OTHER: Int = 6
    const val HIDE: Int = 7
    const val INFO: Int = 8
    const val UNINSTALL: Int = 9
    const val RESET: Int = 10
    const val MORE: Int = 11
    const val RESUME: Int = 12
    const val REMOVE: Int = 13
    const val EMOJI: Int = 14
    const val COLOUR: Int = 15
    const val DELETE: Int = 16
    const val CLASSIC_RESUME: Int = 17
    const val CLASSIC_REMOVE: Int = 18
    const val GROUP = 19
    const val EXTRACT = 20
    const val DISSOLVE = 21
    const val ADD = 22
    const val DOCK: Int = 1
    const val FOLDER: Int = 2
    const val SETTINGS: Int = 4
    const val IN_OTHER: Int = 8
    const val MOVABLE: Int = 16
    const val PACKAGE: Int = 32
    const val SYSTEM: Int = 64
    const val DEMO: Int = 128
    fun interface Action {
        fun run(command: Int)
    }

    fun apps(app: MainActivity.AppEntry, dock: Boolean, settings: Boolean, other: Boolean, movable: Boolean): IntArray? {
        if (app.members != null) return intArrayOf(5, OPEN, MOVE, ADD, RENAME, DISSOLVE)
        // The receiver is built in. Its only setting is visibility, and the
        // user can still position its shortcut just like any other tile.
        if (app.key == InputTile.AIRPLAY_KEY)
            return if (movable) intArrayOf(2, OPEN, MOVE) else intArrayOf(1, OPEN)
        val flags = (
            (if (dock) DOCK else 0) or (if (MainActivity.FOLDER_KEY == app.key) FOLDER else 0)
                or (if (settings) SETTINGS else 0) or (if (other) IN_OTHER else 0) or (if (movable) MOVABLE else 0)
                or (if (app.pkg != null && MainActivity.INPUTS_KEY != app.key) PACKAGE else 0)
                or (if (app.system) SYSTEM else 0) or (if (app.key != null && app.key!!.startsWith("demo_app:")) DEMO else 0)
            )
        val base = apps(flags) ?: return null
        if (!movable || other || settings || !HomeFolders.eligible(app)) return base
        val at = if (base[1] == MOVE) 2 else 1
        val plan = IntArray(base.size + 1)
        base.copyInto(plan, 0, 0, at)
        plan[0]++
        plan[at] = GROUP
        base.copyInto(plan, at + 1, at)
        return plan
    }

    fun apps(flags: Int): IntArray? {
        if (NativeCore.READY) {
            val plan = NativeCore.appMenu(flags)
            if (plan != null) return plan
        }
        return appsFallback(flags)
    }

    fun appsFallback(flags: Int): IntArray {
        val dock = (flags and DOCK) != 0
        val other = (flags and IN_OTHER) != 0
        val settings = (flags and SETTINGS) != 0
        val rows = IntArray(12)
        var n = 1
        rows[n++] = OPEN
        if (dock && (flags and MOVABLE) != 0) rows[n++] = MOVE
        if (dock || (flags and FOLDER) == 0) {
            rows[n++] = RENAME
            rows[n++] = ICON
        }
        if (!dock && !other) rows[n++] = MOVE
        if (other && (!dock || !settings)) rows[n++] = SHOW
        if (!settings) {
            if (!other) rows[n++] = OTHER
            rows[n++] = HIDE
        }
        if ((flags and PACKAGE) != 0 && (if (dock) (flags and DEMO) == 0 else !settings)) {
            rows[n++] = INFO
            if ((flags and SYSTEM) == 0) rows[n++] = UNINSTALL
        }
        if (dock || !other) rows[n++] = RESET
        if (n <= 6) {
            rows[0] = n - 1
            return Arrays.copyOf(rows, n)
        }
        var primary = OPEN
        var size = 2
        for (i in 1 until n) {
            if (rows[i] == MOVE) primary = MOVE
            if (rows[i] == UNINSTALL) ++size
        }
        val result = IntArray(n + 1)
        result[0] = size
        result[1] = primary
        result[2] = MORE
        if (size == 3) result[3] = UNINSTALL
        for (i in 1 until n)
            if (rows[i] != primary && rows[i] != UNINSTALL) result[++size] = rows[i]
        return result
    }

    fun destructive(command: Int): Boolean {
        return command == UNINSTALL || command == DELETE || command == REMOVE || command == CLASSIC_REMOVE
    }

    fun glyph(command: Int): String? {
        if (destructive(command)) return "trash"
        when (command) {
            MORE -> return "chevron"
            MOVE -> return "move"
            GROUP -> return "folder"
            ADD -> return "plus"
            DISSOLVE, EXTRACT -> return "apps"
            OPEN -> return "open"
            RENAME -> return "pencil"
            HIDE -> return "hide"
            RESET -> return "restart"
            OTHER -> return "folder"
            SHOW, ICON -> return "apps"
            INFO -> return "info"
            else -> return null
        }
    }

    // Android fills the first two coordinates with getLocationInWindow.
    // Return x, y, height, pivot X and the unrounded float bits of pivot Y.
    fun place(
        pos: IntArray,
        aw: Float,
        ah: Float,
        w: Int,
        measured: Int,
        gap: Int,
        edge: Int,
        screenW: Int,
        screenH: Int,
        compact: Boolean
    ) {
        if ((
            NativeCore.READY && NativeCore.menuBounds(
                pos, aw, ah, w, measured, gap, edge,
                screenW, screenH, compact
            )
            )
        )
            return
        var x = Math.round(pos[0] + aw) + gap
        if (x + w > screenW - edge) x = pos[0] - w - gap
        x = Math.max(edge, x)
        val h = Math.min(measured, screenH - 2 * edge)
        var y = if (compact) pos[1] else (pos[1] + ah / 2 - h / 2f).toInt()
        y = Math.max(edge, Math.min(y, screenH - h - edge))
        pos[3] = if (x > pos[0]) 0 else w
        pos[4] = java.lang.Float.floatToRawIntBits(Math.max(0f, Math.min(h.toFloat(), pos[1] + ah / 2f - y)))
        pos[0] = x
        pos[1] = y
        pos[2] = h
    }
}
