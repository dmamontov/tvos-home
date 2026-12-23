package com.dmamontov.tvoshome

/** Plain JVM regression checks. Compile with TvGrid.java and NativeCore.java. */
object TvGridTest {
    private fun check(ok: Boolean, label: String) {
        if (!ok) throw AssertionError(label)
    }

    private fun checkRow(grid: TvGrid, available: Int) {
        check(grid.width <= available, "overflow")
        check(grid.start(0) == 0 && grid.start(grid.columns - 1) + grid.tile == grid.width, "edges")
        var smallest = Integer.MAX_VALUE
        var largest = 0
        for (col in 1 until grid.columns) {
            val space = grid.gapBefore(col)
            smallest = Math.min(smallest, space)
            largest = Math.max(largest, space)
        }
        check(smallest > 0 && largest - smallest <= 1, "gap rounding")
    }

    private fun checkFocus(grid: TvGrid, unit: Float, screenWidth: Int) {
        val height = Math.round(grid.tile * 0.6f)
        val extraX = TvGrid.focusExtra(grid.tile)
        val extraY = TvGrid.focusExtra(height)
        val pad = grid.padX
        val vertical = grid.padY
        val extension = TvGrid.dockExtension(grid.tile, height, pad, vertical)
        val side = pad + extension - extraX
        val top = vertical - extraY
        val caption = TvGrid.captionCenter(height, unit)
        check(caption + 10 * unit < Math.round(TvGrid.ROW_GAP * unit) - extraY, "caption clear of next row")
        val tray = height + 2 * vertical
        check(TvGrid.trayRadius(tray) * 1.48f < tray / 2f, "tray corner")
        val peek = (
            Math.round(33 * unit) + vertical - Math.round(TvGrid.ROW_GAP * unit) -
                TvGrid.peekOffset(vertical, unit)
            )
        check(Math.abs(peek - 17 * unit) <= 1, "row peek")
        check(top > 0 && side > 0 && Math.abs(side - top) <= 0.51f, "focus padding")
        val overshoot = TvGrid.focusProgress(0.7f) - 1f
        check(side > extraX * overshoot && top > extraY * overshoot, "focus peak outside glass")
        check(grid.width + 2 * pad + 2 * extension <= screenWidth, "outer glass clipped")
        for (i in 1 until grid.columns) {
            val gap = grid.gapBefore(i) - extraX * (1f + overshoot)
            check(gap > 0, "overlapping focus")
        }
        if (screenWidth == 1920 && grid.tile == 250 && grid.columns == 6) {
            check(extension == 11 && Math.round(side) == 23 && Math.round(top) == 23, "1080p edge inset")
            check(
                Math.round(grid.tile + 2 * extraX) == 306 && Math.round(height + 2 * extraY) == 184,
                "1080p focus bounds"
            )
            check(peek == 34 && Math.round(TvGrid.trayRadius(tray)) == 64, "1080p tray")
        }
    }

    @JvmStatic fun main(args: Array<String>) {
        for (selected in 0..11) {
            var count = 0
            for (i in 0..11) {
                val warm = TvGrid.warmPreview(i - selected, 1920, 1440)
                if (warm) count++
                for (next in selected - 1..selected + 1)
                    if (i >= next - 2 && i <= next + 1) check(warm, "missing preview on arrow")
            }
            check(count <= 6 && (selected != 0 || count == 3), "poster window")
        }
        check(TvGrid.warmPreview(3, 5120, 1440), "wide preview")
        check(TvGrid.liftFraction(1f) == 0f && TvGrid.liftFraction(1.3f) == 1f, "reversal limits")
        check(Math.abs(TvGrid.liftFraction(1.112f) - 0.5f) < 0.001f, "interrupted lift")
        check(TvGrid.coverSample(960, 540) == 1, "native local artwork")
        check(TvGrid.coverSample(1280, 720) == 1, "HD artwork stays HD")
        check(TvGrid.coverSample(1440, 810) == 1, "native focused artwork")
        check(TvGrid.coverSample(1440, 810, 1440) == 0, "no duplicate full-size cover")
        check(TvGrid.coverSample(1440, 810, 1439) == 1, "one pixel improvement")
        check(TvGrid.coverSample(4096, 48, 85) == 0, "panorama cannot improve the crop")
        check(TvGrid.coverSample(4096, 48, 0) == TvGrid.coverSample(4096, 48), "provider reopened")
        check(TvGrid.coverSample(1920, 1080, 960) == 2, "defer actual sampled quality to decoder")
        check(TvGrid.coverSample(64, 47, 0) == 0 && TvGrid.coverSample(16385, 720, 0) == 0, "invalid cover")
        check(TvGrid.captureWidth(1280, 720) == 960, "720p card")
        check(TvGrid.captureWidth(1920, 1080) == 1440, "native Mi TV card")
        check(TvGrid.captureWidth(3840, 2160) == 1440, "bounded 4K capture")
        for (w in intArrayOf(854, 960, 1280, 1366, 1600, 1920)) {
            val h = Math.round(w * 9f / 16f)
            val width = TvGrid.captureWidth(w, h)
            check(width >= TvGrid.previewWidth(w, h) && width % 16 == 0, "no upscaling or letterbox")
            check(width * (width * 9 / 16) * 4 <= 4665600, "frame allocation")
        }
        check(TvGrid.coverSample(1920, 1080) == 2, "full HD artwork")
        for (size in arrayOf<IntArray>(intArrayOf(3840, 2160), intArrayOf(16384, 100), intArrayOf(4096, 4096), intArrayOf(1100, 1300))) {
            val sample = TvGrid.coverSample(size[0], size[1])
            check(Integer.bitCount(sample) == 1, "decoder sample is a power of two")
            check((size[0] / sample) * (size[1] / sample) <= 1440 * 810, "bounded preview size")
            check(Math.max(size[0], size[1]) / sample <= 1440, "bounded preview edge")
        }
        check(!TvGrid.stackSetting(358, 377f, 44f, 10, 70, 185), "short status alongside a long title")
        check(TvGrid.stackSetting(358, 318f, 155f, 10, 70, 185), "long localized value on its own line")
        check(!TvGrid.stackSetting(358, 86f, 155f, 10, 70, 185), "compact settings row")
        check(!TvGrid.stackSetting(358, 700f, 0f, 10, 70, 185), "empty settings value")
        check(TvGrid.slideDuration(182, -480f, 480) == 182, "short grid transition")
        check(TvGrid.focusProgress(0f) == 0f && TvGrid.focusProgress(1f) == 1f, "lift endpoints")
        check(TvGrid.shortFocusProgress(0f) == 0f && TvGrid.shortFocusProgress(1f) == 1f, "short lift endpoints")
        check(TvGrid.SHORT_LIFT_MS * 60 <= 8000, "short lift fits eight refresh intervals")
        for (i in 0..217) {
            val ms = i / 2f
            check((Math.abs((TvGrid.focusProgress(ms / 155f) - TvGrid.shortFocusProgress(ms / TvGrid.SHORT_LIFT_MS))) < 0.00001f), "same lift through peak")
        }
        var previous = TvGrid.shortFocusProgress(108.5f / TvGrid.SHORT_LIFT_MS)
        for (i in 218..2 * TvGrid.SHORT_LIFT_MS) {
            val now = TvGrid.shortFocusProgress(i * 0.5f / TvGrid.SHORT_LIFT_MS)
            check(now <= previous && now >= 1f, "short lift settles without a second bounce")
            previous = now
        }
        for (i in 1..1000) {
            val now = TvGrid.focusProgress(i / 1000f)
            val last = TvGrid.focusProgress((i - 1) / 1000f)
            check(now <= 1.02401f && (if (i <= 700) now >= last else now <= last), "single focus peak")
            check(i <= 700 || now >= 1, "settle undershoot")
        }
        check(TvGrid.slideDuration(215, 0f, 0) == 0, "stationary grid")
        check(TvGrid.slideDuration(215, 520f, 520) == 215, "full slide")
        check(TvGrid.slideDuration(215, -130f, 520) == 108, "reverse before settling")
        check(TvGrid.gridTint(0f) == 0 && TvGrid.gridTint(1f) == 0, "untinted endpoints")
        check(TvGrid.gridTint(TvGrid.GRID_SWAP) == 255, "seamless texture change")
        for (count in intArrayOf(8, 10)) {
            check(TvGrid.fadeIndex(0f, count) == 0 && TvGrid.fadeIndex(1f, count) == 0, "untinted images")
            check(TvGrid.fadeIndex(TvGrid.GRID_SWAP, count) == count - 1, "same shade at swap")
            for (i in 0..1000) {
                val index = TvGrid.fadeIndex(i / 1000f, count)
                check(index >= 0 && index < count, "fade index")
            }
        }
        for (i in 1..100) {
            val diff = TvGrid.gridTint(i / 100f) - TvGrid.gridTint((i - 1) / 100f)
            check(if (i <= TvGrid.GRID_SWAP * 100) diff >= 0 else diff <= 0, "grid fade slope")
        }
        val screens = arrayOf<IntArray>(intArrayOf(960, 540), intArrayOf(1024, 576), intArrayOf(1280, 720), intArrayOf(1366, 768), intArrayOf(1920, 1080), intArrayOf(2560, 1440), intArrayOf(3840, 2160), intArrayOf(4096, 2160))
        for (screen in screens) {
            val w = screen[0]
            val h = screen[1]
            val unit = Math.min(w / 960f, h / 540f)
            val usable = w - 2 * Math.round(45 * unit)
            val outer = w - 2 * Math.round(25 * unit)
            var previousTile = Integer.MAX_VALUE
            for (count in TvGrid.MIN_DOCK_COLUMNS..TvGrid.MAX_DOCK_COLUMNS) {
                val grid = TvGrid.forColumns(w, unit, count)
                check(grid!!.columns == count && grid.width + 2 * grid.padX == outer, "exact dock count and width")
                check(grid.tile < previousTile, "more columns shrink the cards")
                previousTile = grid.tile
                checkRow(grid, outer)
                checkFocus(grid, unit, w)
                for (col in 1 until count) {
                    check(grid.gapBefore(col) > 1.5f * TvGrid.focusExtra(grid.tile), "dock focus handoff")
                }
                if (w == 1920 && count == 8) {
                    check(grid.tile == 188 && grid.padX == 30 && grid.padY == 30, "1080p eight icons")
                    check(grid.start(7) == 1572, "eighth column")
                }
            }
            for (pct in 50..150) {
                val grid = TvGrid.apps(w, unit, pct / 100f)
                checkRow(grid!!, usable)
                checkFocus(grid, unit, w)
                if (pct == 100) {
                    check(grid.columns == 6 && grid.width == usable, "default dock")
                    if (w == 1920) check(grid.tile == 250 && grid.gapBefore(1) == 48, "1080p dock")
                }
            }
            val panel = TvGrid.controls(unit)
            val preview = Math.min(Math.round(w * 0.75f), Math.round(h * 4f / 3f))
            val step = preview + Math.round(preview * -0.06f)
            val base = (w - preview) / 2 + Math.round(unit * TvGrid.SWITCHER_BIAS)
            var last = -1f
            for (rel in -2..1) {
                val scale = TvGrid.previewScale(rel)
                val left = (
                    base.toFloat() + (rel * step).toFloat() + TvGrid.previewOffset(rel, preview, step) +
                        (1f - scale) * preview / 2f
                    )
                check(left > last && left >= 0 && left < w, "switcher preview order")
                if (w == 1920) {
                    val edges = intArrayOf(64, 140, 330, 1734)
                    check(Math.abs(left - edges[rel + 2]) < 0.1f, "switcher preview overlap")
                }
                if (rel != 0) check(scale > TvGrid.previewScale(rel - 1) || rel == -2, "switcher depth")
                last = left
            }
            checkRow(panel, Math.round(216 * unit))
            val square = panel.start(1) + panel.tile
            val powerExtra = square * (TvGrid.powerLift(square, unit) - 1f) / 2
            val left = w - Math.round(TvGrid.PANEL_END * unit) - panel.width
            val top = Math.round(TvGrid.PANEL_TOP * unit) + Math.round(TvGrid.PANEL_HEADER * unit)
            check(powerExtra < panel.gapBefore(2) && left > powerExtra && top > powerExtra, "power tile clearance")
            val shortcuts = top + panel.start(2)
            check(shortcuts - (top + square) == panel.gapBefore(2), "shortcut gap below audio and power")
            check(shortcuts + panel.tile < h, "bottom row visible")
            if (w == 1920) {
                check(left == 1414 && top == 136, "1080p panel anchor")
                check(shortcuts == 360 && shortcuts + panel.tile == 456, "compact 1080p panel")
                check(Math.round(square + 2 * powerExtra) == 222, "power tile in focus")
                check(Math.round(left - powerExtra) == 1407 && Math.round(top - powerExtra) == 129, "power focus origin")
            }
            check(TvGrid.APP_PRESSED > 1f && TvGrid.APP_PRESSED < TvGrid.APP_FOCUS, "select feedback")
            for (width in intArrayOf(panel.tile, square, panel.width)) {
                val growth = (TvGrid.controlLift(width, unit) - 1) * width
                check(Math.abs(growth - 5 * unit) < 0.01f, "uniform button lift")
                check(panel.gapBefore(1) - growth / 2 > 0, "focused control spacing")
            }
            // Check that even the largest app's motion cannot cross its
            // neighbour when the old card is still 50% of the way down.
            val home = TvGrid.apps(w, unit, 1f)
            check(home!!.gapBefore(1) > 1.5f * TvGrid.focusExtra(home.tile), "focus handoff")
            check(panel.width - square == panel.start(2), "panel columns")
            check(panel.width - 2 * square == panel.gapBefore(2), "middle gap")
            if (w == 1920) check(panel.width == 432 && square == 208 && panel.tile == 96, "1080p panel")
        }
        println(screens.size.toString() + " displays, 4–12 icons and 101 dock scales per display, focused cards and control panel OK")
    }
}
