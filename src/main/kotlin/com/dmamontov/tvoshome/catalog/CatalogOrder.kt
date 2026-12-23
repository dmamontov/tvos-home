package com.dmamontov.tvoshome

import java.util.ArrayList
import java.util.Arrays
import java.util.HashSet

/** Indices into a caller-owned, ordered catalog. Platform collation stays in Kotlin. */
object CatalogOrder {
    const val INPUTS: Int = 1
    const val INPUT_TILE: Int = 2
    const val SKIP_SLOT: Int = 4
    // Bits 3..6 are the default app group. New sources start below the favourites.
    const val GRID_TILE: Int = 1 shl 7

    // The Apps variant only emits a separator after a nonempty prefix.
    const val SAVE: Int = 0
    const val APPS: Int = 1
    const val ENABLE: Int = 2
    const val DISABLE: Int = 3
    const val TOGGLE: Int = 4
    const val MOVE: Int = 5

    // Read each package once, independently of how many comparisons its label needs.
    fun group(entry: MainActivity.AppEntry): Int {
        if (MainActivity.INPUTS_KEY == entry.key) return 0
        if ((
            MainActivity.SETTINGS_KEY == entry.key || MainActivity.PRESENT_KEY == entry.key ||
                MainActivity.TV_SETTINGS == entry.pkg
            )
        )
            return 12
        if (entry.pkg == null) return 11
        when (entry.pkg) {
            "com.netflix.ninja" -> return 1
            "com.amazon.amazonvideo.livingroom" -> return 2
            "org.smarttube.stable" -> return 3
            "in.startv.hotstar" -> return 4
            "com.apple.atve.androidtv.appletv" -> return 5
            "com.spotify.tv.android" -> return 6
            "com.mitv.tvhome.mitvplus" -> return 7
            "com.google.android.youtube.tv" -> return 8
            "org.videolan.vlc" -> return 9
            AirPlayGuard.PKG -> return 10
            else -> return 11
        }
    }

    @JvmStatic external fun write0(names: Array<out String?>?, action: Int, target: String?, fixed: String?, delta: Int): String?

    @JvmStatic external fun relocate0(saved: String?, count: Int, from: Int, to: Int): String?

    // Called once after reloading the catalog. An outdated preference can
    // contain removed apps or omit a newly added shortcut.
    fun snapshot(saved: String?, apps: List<MainActivity.AppEntry>): String? {
        if ((
            !NativeCore.READY || saved == null || saved.isEmpty() || saved.length > 8192 ||
                apps.size > 512
            )
        )
            return null
        var p = 0
        for (i in apps.indices) {
            val key = apps.get(i).key
            if (key == null || key.isEmpty() || key.indexOf(',') >= 0 || !saved.startsWith(key, p)) return null
            p += key.length
            if (i + 1 < apps.size && (p >= saved.length || saved[p++] != ',')) return null
        }
        return if (p == saved.length) saved else null
    }

    fun moved(previous: String?, apps: List<MainActivity.AppEntry>, from: Int, to: Int): String? {
        if (NativeCore.READY && previous != null) {
            val value = relocate0(previous, apps.size, from, to)
            if (value != null) return value
        }
        return appOrder(apps)
    }

    fun appOrder(apps: List<MainActivity.AppEntry>): String? {
        if (NativeCore.READY && apps.size <= 512) {
            val keys = arrayOfNulls<String>(apps.size)
            for (i in keys.indices) keys[i] = apps.get(i).key
            val text = write0(keys, APPS, null, null, 0)
            if (text != null) return text
        }
        val out = StringBuilder()
        for (app in apps) {
            if (out.length > 0) out.append(',')
            out.append(app.key)
        }
        return out.toString()
    }

    fun save(names: Collection<String>): String? {
        return edit(names, SAVE, null, null, 0)
    }

    fun edit(names: Collection<String>, action: Int, target: String?, fixed: String?, delta: Int): String? {
        if (NativeCore.READY && names.size <= 512) {
            val text = write0(names.toTypedArray<String>(), action, target, fixed, delta)
            if (text != null) return text
        }
        return editFallback(names, action, target, fixed, delta)
    }

    // The caller still owns the selection. An invalid move or removing the
    // last enabled wallpaper returns null and does not write preferences.
    fun editFallback(names: Collection<String>, action: Int, target: String?, fixed: String?, delta: Int): String? {
        var names = names
        if (action == MOVE) {
            val order = ArrayList<String>()
            for (name in names) if (fixed != name) order.add(name)
            val index = order.indexOf(target)
            val to = index + delta
            if (index < 0 || to < 0 || to >= order.size) return null
            order.add(to, order.removeAt(index))
            order.add(fixed!!)
            names = order
        } else if (action == TOGGLE || action == ENABLE || action == DISABLE) {
            val active = ArrayList<String>(names)
            if (active.contains(target)) {
                if (action != ENABLE) {
                    if (active.size <= 1) return null
                    active.remove(target)
                }
            } else if (action != DISABLE) active.add(target!!)
            names = active
        }
        val out = StringBuilder()
        var first = true
        for (name in names) {
            if (if (action == APPS) out.length > 0 else !first) out.append(',')
            out.append(name)
            first = false
        }
        return out.toString()
    }

    @JvmStatic external fun extraPackages(packages: Array<out String?>, home: Int): BooleanArray?

    // Keep boundaries even for an empty key or a legacy photo id with a comma.
    fun pack(keys: Array<String>): String? {
        if (!NativeCore.READY || keys.size > 64) return null
        val text = StringBuilder()
        for (id in keys) {
            if (id == null || id.indexOf('\u0000') >= 0 || text.length + id.length >= 8192) return null
            text.append(id).append('\u0000')
        }
        return text.toString()
    }

    @JvmStatic external fun sceneOrder(keys: String?, order: String, enabled: String?, defaults: Int): IntArray?

    @JvmStatic external fun moveScene0(keys: String?, order: String, defaults: Int, target: String, fixed: String, delta: Int): String?

    fun scenes(keys: Array<String>, packed: String?, order: String, enabled: String?, defaults: Int): IntArray? {
        if (NativeCore.READY && packed != null) {
            val result = sceneOrder(packed, order, enabled, defaults)
            if (result != null) return result
        }
        if (enabled == null) return order(keys, order, defaults, null, 0)
        val sorted = orderFallback(keys, order, defaults, null, 0)
        val show = BooleanArray(keys.size)
        for (i in orderFallback(keys, enabled, 0, null, 0)!!) show[i] = true
        var size = 0
        for (i in sorted!!) if (show[i]) sorted[size++] = i
        return if (size == sorted.size) sorted else Arrays.copyOf(sorted, size)
    }

    fun moveScene(
        keys: Array<String>,
        packed: String?,
        order: String,
        defaults: Int,
        target: String,
        fixed: String,
        delta: Int
    ): String? {
        if (NativeCore.READY && packed != null) {
            val result = moveScene0(packed, order, defaults, target, fixed, delta)
            if (result != null) return result
        }
        val sorted = order(keys, order, defaults, null, 0)
        val selected = ArrayList<String>(sorted!!.size)
        for (index in sorted) selected.add(keys[index])
        return editFallback(selected, MOVE, target, fixed, delta)
    }

    fun extras(packages: Array<out String?>, home: Int): BooleanArray {
        if (NativeCore.READY) {
            val result = extraPackages(packages, home)
            if (result != null) return result
        }
        val seen = HashSet<String>()
        val show = BooleanArray(packages.size - home)
        for (i in packages.indices) {
            val fresh = packages[i] == null || seen.add(packages[i]!!)
            if (i >= home) show[i - home] = fresh
        }
        return show
    }

    fun inDock(app: MainActivity.AppEntry): Boolean {
        return (
            MainActivity.SETTINGS_KEY != app.key && MainActivity.INPUTS_KEY != app.key &&
                MainActivity.TV_SETTINGS != app.pkg
            )
    }

    // Reloading the catalog can change membership. Moving an app only
    // changes its index, so its inclusion follows the entry through moves.
    fun prepareExtras(apps: List<MainActivity.AppEntry>, other: List<MainActivity.AppEntry>) {
        if (other.isEmpty()) return
        val count = apps.size
        val names = arrayOfNulls<String>(count + other.size)
        for (i in 0 until count) {
            val e = apps.get(i)
            if (e.inDock) names[i] = e.pkg
        }
        for (i in other.indices) {
            val e = other.get(i)
            e.inDock = inDock(e)
            if (e.inDock) names[count + i] = e.pkg
        }
        val show = extras(names, count)
        for (i in show!!.indices) other.get(i).inDock = other.get(i).inDock and show[i]
    }

    // With no flags, resolve scene IDs and append any missing required defaults.
    // Lock screen preferences may also contain external IDs. Preserve those on Kotlin.
    @JvmStatic private external fun resolve(keys: Array<out String?>, saved: String, defaults: Int, flags: IntArray?, slots: Int): IntArray?

    fun order(keys: Array<out String?>, saved: String?, defaults: Int, flags: IntArray?, slots: Int): IntArray? {
        if (NativeCore.READY) {
            val result = resolve(keys, saved!!, defaults, flags, slots)
            if (result != null) return result
        }
        return orderFallback(keys, saved, defaults, flags, slots)
    }

    fun orderFallback(keys: Array<out String?>, saved: String?, defaults: Int, flags: IntArray?, slots: Int): IntArray? {
        val seen = BooleanArray(keys.size)
        val order = IntArray(keys.size)
        var size = 0
        for (token in saved!!.split((",").toRegex()).dropLastWhile({ it.isEmpty() }).toTypedArray()) {
            val key = if (flags == null) token.trim({ it <= ' ' }) else token
            if (key.isEmpty()) continue
            var i = 0
            while (i < keys.size && key != keys[i]) i++
            if (i == keys.size) {
                if (defaults < 0) return null
            } else if (!seen[i]) {
                order[size++] = i
                seen[i] = true
            }
        }
        var shortcuts = 0
        var gridTiles = 0
        var inputs = -1
        val firstNew = size
        for (i in 0 until defaults) {
            if (seen[i]) continue
            if (flags != null && (flags[i] and GRID_TILE) != 0)
                gridTiles++
            else if (flags != null && (flags[i] and INPUT_TILE) != 0)
                shortcuts++
            else {
                if (flags != null && (flags[i] and INPUTS) != 0) inputs = i
                var at = size++
                if (flags != null) {
                    val rank = (flags[i].ushr(3)) and 15
                    while (at > firstNew && ((flags[order[at - 1]].ushr(3)) and 15) > rank) {
                        order[at] = order[at - 1]
                        --at
                    }
                }
                order[at] = i
            }
        }
        if (shortcuts > 0) {
            // Reserve the end of the first visible row without pushing a
            // manually placed console to the second row. See src/main/cpp/catalog/catalog.h.
            val before = maxOf(0, slots - shortcuts)
            var i = size
            var visible = 0
            for (j in 0 until size) {
                if (visible >= slots) break
                val kind = flags!![order[j]]
                if ((kind and SKIP_SLOT) != 0) continue
                if (visible == before) i = j
                if (visible >= before && (kind and INPUT_TILE) != 0) i = j + 1
                visible++
            }
            System.arraycopy(order, i, order, i + shortcuts, size - i)
            for (k in 0 until defaults) {
                if (!seen[k] && (flags!![k] and (GRID_TILE or INPUT_TILE)) == INPUT_TILE) order[i++] = k
            }
            size += shortcuts
        }
        if (gridTiles > 0) {
            var at = 0
            var visible = 0
            while (at < size) {
                val kind = flags!![order[at]]
                if ((kind and SKIP_SLOT) == 0) {
                    if (visible >= slots && (kind and (GRID_TILE or INPUT_TILE)) == 0) break
                    visible++
                }
                at++
            }
            System.arraycopy(order, at, order, at + gridTiles, size - at)
            for (k in 0 until defaults) {
                if (!seen[k] && (flags!![k] and GRID_TILE) != 0) order[at++] = k
            }
            size += gridTiles
        }
        if (inputs >= 0)
            for (i in 0 until size)
                if (order[i] == inputs) {
                    System.arraycopy(order, 0, order, 1, i)
                    order[0] = inputs
                    break
                }
        return if (size == order.size) order else Arrays.copyOf(order, size)
    }
}
