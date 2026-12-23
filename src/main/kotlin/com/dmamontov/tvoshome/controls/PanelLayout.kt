package com.dmamontov.tvoshome

/** One flat result per panel. Positions use the focus order in ControlPanelOverlay. */
object PanelLayout {
    const val POWER: Int = 0
    const val NETWORK: Int = 1
    const val AUDIO: Int = 2
    const val INPUTS: Int = 3
    const val FILES: Int = 4
    const val SETTINGS: Int = 5
    const val MOTION: Int = 6
    const val SLOTS: Int = 7
    val SEPARATED: Int = 2 + 4 * SLOTS

    const val DIAMETER: Int = 0
    const val CLOCK: Int = 1
    const val MEMORY: Int = 2
    const val BLUETOOTH: Int = 3
    const val ACCOUNT: Int = 4
    const val SEARCH: Int = 5
    const val CONTROLS: Int = 6
    const val WIDTH: Int = 7
    const val PORTRAIT: Int = 8
    const val HEIGHT: Int = 9
    const val MONITOR: Int = 10
    const val PROFILES: Int = 11

    // Total width and height, then x, y, width, height per control. A negative x hides the slot.
    fun controls(unit: Float, mask: Int, empty: Boolean): IntArray {
        var mask = mask
        // Keep group compositing unless native geometry proves the layers disjoint.
        val out = IntArray(SEPARATED + 1)
        if (NativeCore.READY && NativeCore.panel(out, unit, mask, empty)) return out
        val grid = TvGrid.controls(unit)
        val header = Math.round(TvGrid.PANEL_HEADER * unit)
        val col = grid.start(1) + grid.tile
        if (empty && mask == 0) mask = 1 shl SETTINGS
        val power = (mask and (1 shl POWER)) != 0
        val capsules = Integer.bitCount(mask and ((1 shl NETWORK) or (1 shl AUDIO)))
        val rows = if (power) 2 else if (capsules == 0) 0 else 1
        val shortcuts = Integer.bitCount(mask.ushr(INPUTS))
        out[0] = grid.width
        out[1] = header + grid.start(if (shortcuts > 0) rows else rows - 1) + grid.tile
        var capsule = 0
        var shortcut = 0
        for (i in 0 until SLOTS) {
            val offset = 2 + i * 4
            if ((mask and (1 shl i)) == 0) {
                out[offset] = -1
                continue
            }
            var x = 0
            var y = header
            var width = col
            var height = grid.tile
            if (i == POWER)
                height = col
            else if (i < INPUTS) {
                if (power || capsule == 1) x = grid.width - col
                if (power)
                    y += grid.start(capsule)
                else if (capsules == 1) width = grid.width
                ++capsule
            } else {
                x = if (shortcuts > 1)
                    Math.round(shortcut * (grid.width - grid.tile) / (shortcuts - 1).toFloat())
                else
                    (grid.width - grid.tile) / 2
                y += grid.start(rows)
                width = grid.tile
                ++shortcut
            }
            out[offset] = x
            out[offset + 1] = y
            out[offset + 2] = width
            out[offset + 3] = height
        }
        return out
    }

    fun tabs(unit: Float, memory: Boolean, bluetooth: Boolean, profiles: Int, monitor: Boolean): IntArray {
        val result = IntArray(PROFILES + profiles * 2)
        if (NativeCore.READY && NativeCore.tabs(result, unit, memory, bluetooth, profiles, monitor)) return result
        val steps = 2 + (if (memory) 1 else 0) + (if (bluetooth) 1 else 0)
        val diameter = Math.round(unit * 26)
        val right = Math.round(unit * (TvGrid.PANEL_WIDTH + 13 - 6)) - diameter
        result[DIAMETER] = diameter
        result[MONITOR] = right - Math.round(unit * ((steps + (if (monitor) 1 else 0)) * 30))
        result[CLOCK] = result[MONITOR] - Math.round(5 * unit)
        result[MEMORY] = right - Math.round(unit * (steps * 30))
        result[BLUETOOTH] = right - Math.round(unit * 90)
        result[ACCOUNT] = right
        result[SEARCH] = right - Math.round(unit * 60)
        result[CONTROLS] = right - Math.round(unit * 30)
        val top = Math.round(46 * unit)
        result[WIDTH] = Math.round(unit * TvGrid.PANEL_WIDTH)
        result[PORTRAIT] = Math.round(102 * unit)
        result[HEIGHT] = top + Math.round(unit * (((profiles + 1) / 2) * 114))
        for (i in 0 until profiles) {
            result[PROFILES + 2 * i] = result[WIDTH] - (2 - i % 2) * result[PORTRAIT]
            result[PROFILES + 2 * i + 1] = top + Math.round(unit * ((i / 2) * 114))
        }
        return result
    }

    // Width, height, bottom edge, second column x, then one y for each row.
    fun picker(unit: Float, screenH: Int, count: Int, columns: Int): IntArray {
        val rows = (count + columns - 1) / columns
        val out = IntArray(4 + rows)
        if (NativeCore.READY && NativeCore.picker(out, unit, screenH, rows, columns)) return out
        val grid = TvGrid.controls(unit)
        val top = Math.round(TvGrid.PANEL_HEADER * unit)
        val gap = grid.gapBefore(1)
        val h = Math.min(grid.tile, (screenH - Math.round(82 * unit) - top + gap) / rows - gap)
        out[0] = if (columns == 1) grid.width else grid.start(1) + grid.tile
        out[1] = h
        out[3] = grid.width - out[0]
        for (i in 0 until rows)
            out[4 + i] = top + (if (h == grid.tile) grid.start(i) else i * (h + gap))
        out[2] = out[3 + rows] + h
        return out
    }
}
