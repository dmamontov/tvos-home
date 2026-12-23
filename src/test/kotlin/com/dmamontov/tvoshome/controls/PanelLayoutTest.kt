package com.dmamontov.tvoshome

import java.util.Arrays
import java.util.Random

/** Compare with the pre-batch layout, including disabled controls and fractional TV scales. */
object PanelLayoutTest {
    private var checks: Int = 0
    private fun check(ok: Boolean) {
        if (!ok) throw AssertionError("layout check " + checks)
        ++checks
    }

    private fun panel(unit: Float, mask: Int, empty: Boolean) {
        var mask = mask
        val result = PanelLayout.controls(unit, mask, empty)
        val grid = TvGrid.controls(unit)
        val w = grid.width
        val cap = grid.tile
        val col = grid.start(1) + cap
        val top = Math.round(unit * 40)
        val power = (mask and 1) != 0
        val capsules = Integer.bitCount(mask and 6)
        val rows = if (power) 2 else if (capsules == 0) 0 else 1
        if (mask == 0 && empty) mask = 32
        val n = Integer.bitCount(mask.ushr(3))
        val expected = IntArray(30)
        expected[0] = w
        expected[1] = top + grid.start(if (n > 0) rows else rows - 1) + cap
        for (i in 0..6) expected[2 + 4 * i] = -1
        if (power) box(expected, 0, 0, top, col, col)
        var ci = 0
        var si = 0
        for (i in 1..2) {
            if ((mask and (1 shl i)) == 0) continue
            box(
                expected,
                i,
                if (power || ci == 1) w - col else 0,
                top + (if (power) grid.start(ci) else 0),
                if (!power && capsules == 1) w else col,
                cap
            )
            ++ci
        }
        for (i in 3..6) {
            if ((mask and (1 shl i)) == 0) continue
            val x = if (n > 1) Math.round(si * (w - cap) / (n - 1).toFloat()) else (w - cap) / 2
            box(expected, i, x, top + grid.start(rows), cap, cap)
            ++si
        }
        check(Arrays.equals(expected, Arrays.copyOf(result, expected.size)))
    }

    private fun box(out: IntArray, slot: Int, x: Int, y: Int, w: Int, h: Int) {
        val index = 2 + slot * 4
        out[index] = x
        out[index + 1] = y
        out[index + 2] = w
        out[index + 3] = h
    }

    private fun picker(unit: Float, screen: Int, count: Int, columns: Int) {
        val result = PanelLayout.picker(unit, screen, count, columns)
        val grid = TvGrid.controls(unit)
        val top = Math.round(40 * unit)
        val gap = grid.gapBefore(1)
        val rows = (count + columns - 1) / columns
        val h = Math.min(grid.tile, (screen - Math.round(unit * 82) - top + gap) / rows - gap)
        val tile = if (columns == 1) grid.width else grid.start(1) + grid.tile
        val bottom = top + (if (h == grid.tile) grid.start(rows - 1) else (rows - 1) * (h + gap)) + h
        check(result[0] == tile && result[1] == h && result[2] == bottom && result[3] == grid.width - tile)
        for (row in 0 until rows)
            check(result[4 + row] == top + (if (h == grid.tile) grid.start(row) else row * (h + gap)))
    }

    private fun deck(r: Random, unit: Float, screen: Int, close: Boolean) {
        val count = 1 + r.nextInt(13)
        val focus = if (close) count - 1 else r.nextInt(count)
        val button = if (r.nextBoolean()) 0 else 75 + r.nextInt(110)
        val left = r.nextInt(190)
        val width = 1 + r.nextInt(screen)
        val pitch = width + Math.round(width * -.06f)
        val viewport = if (r.nextBoolean()) screen else width + left * 2
        val out = FloatArray(count * 4)
        val scroll = TvGrid.deck(out, count, focus, screen, width, close, unit, button, viewport, left)
        var target = focus * pitch
        if (close) {
            val btn = if (button > 0) button else Math.round(84 * unit)
            target = Math.max(
                0,
                (
                    (
                        (
                            target + Math.round(width * .06f) + Math.round(40 * unit) +
                                btn / 2
                            ) - viewport / 2
                        ) + left
                    )
            )
        }
        check(scroll == target)
        for (i in 0 until count) {
            val rel = i - (if (close) Math.max(0, count - 2) else focus)
            val warm = if (!TvGrid.warmPreview(rel, screen, width))
                0
            else if (rel == -3 || (rel >= 2 && screen <= 2 * width)) 2 else 1
            check(
                (
                    out[i * 4] == TvGrid.previewOffset(Math.min(1, rel), width, pitch) &&
                        out[i * 4 + 1] == TvGrid.previewScale(rel) &&
                        out[i * 4 + 2] == (if (rel >= 0) 1f else if (rel == -1) .77f else if (rel == -2) .48f else 0f) &&
                        out[i * 4 + 3] == warm.toFloat()
                    )
            )
        }
    }

    private fun menus() {
        for (flags in 0..255) {
            val plan = MenuPlan.apps(flags)
            check(Arrays.equals(plan, MenuPlan.appsFallback(flags)))
            if (NativeCore.READY) check(Arrays.equals(plan, NativeCore.appMenu(flags)))
            val more = plan!![0] + 1 < plan.size
            check(if (more) plan[2] == MenuPlan.MORE && plan[0] <= 3 else plan[0] <= 5)
            for (i in 1 until plan.size) {
                check(MenuPlan.glyph(plan[i]) != null)
                if (MenuPlan.destructive(plan[i])) check(!more || i == plan[0])
                for (j in 1 until i) check(plan[i] != plan[j])
            }
        }
        check(
            Arrays.equals(
                MenuPlan.apps(MenuPlan.DOCK or MenuPlan.MOVABLE or MenuPlan.PACKAGE),
                intArrayOf(3, MenuPlan.MOVE, MenuPlan.MORE, MenuPlan.UNINSTALL, MenuPlan.OPEN, MenuPlan.RENAME, MenuPlan.ICON, MenuPlan.OTHER, MenuPlan.HIDE, MenuPlan.INFO, MenuPlan.RESET)
            )
        )
        check(
            Arrays.equals(
                MenuPlan.apps(MenuPlan.IN_OTHER or MenuPlan.SETTINGS),
                intArrayOf(4, MenuPlan.OPEN, MenuPlan.RENAME, MenuPlan.ICON, MenuPlan.SHOW)
            )
        )
        val random = Random(147)
        for (i in 0..511) {
            val sw = 640 + random.nextInt(5120)
            val sh = sw * 9 / 16
            val left = random.nextInt(sw + 180) - 90
            val top = random.nextInt(sh + 120) - 60
            val aw = sw.toFloat() * random.nextFloat() * .3f
            val ah = aw * .6f
            val compact = (i and 1) == 1
            val w = Math.round(sw * (if (compact) 202f else 216f) / 960)
            val gap = sw / 60
            val edge = sw / 24
            val measured = random.nextInt(sh * 2)
            val position = intArrayOf(left, top, 0, 0, 0)
            MenuPlan.place(position, aw, ah, w, measured, gap, edge, sw, sh, compact)
            var x = Math.round(left + aw) + gap
            if (x + w > sw - edge) x = left - w - gap
            x = Math.max(x, edge)
            val h = Math.min(measured, sh - 2 * edge)
            var y = if (compact) top else (top + ah / 2 - h / 2f).toInt()
            y = Math.max(edge, Math.min(y, sh - h - edge))
            val pivot = Math.max(0f, Math.min(h.toFloat(), top + ah / 2f - y))
            check(Arrays.equals(position, intArrayOf(x, y, h, if (x > left) 0 else w, java.lang.Float.floatToRawIntBits(pivot))))
        }
    }

    private fun dockPositions() {
        val data = IntArray(4)
        val r = Random(147)
        for (i in 0..511) {
            val grid = (i and 1) != 0
            val unit = .625f + 4 * r.nextFloat()
            val view = r.nextInt(1500)
            val tray = 1 + r.nextInt(550)
            val top = r.nextInt(1800) - 100
            val bottom = r.nextInt(4200)
            val row = r.nextInt(480)
            val scroll = r.nextInt(3600)
            val label = r.nextInt(99)
            val padding = r.nextInt(72)
            val ms = if (i % 3 == 0) 0 else if (i % 3 == 1) 132 else 360
            val current = 1400 * r.nextFloat() - 700
            DockGeometry.position(
                data, grid, unit, view, tray, top, bottom, row, scroll,
                label, padding, current, ms
            )
            val home = Math.max(0, view - tray)
            val library = Math.round(30 * unit) - top
            val target = if (grid) library else home
            val center = if (grid) TvGrid.captionCenter(row, unit) - Math.round(2 * unit).toFloat() - label / 2f else padding.toFloat()
            val ratio = Math.min(1f, Math.abs(target - current) / Math.max(1, Math.abs(home - library)))
            check(java.lang.Float.intBitsToFloat(data[0]) == center - (view - bottom + scroll))
            check(data[1] == top + home && data[2] == target && data[3] == Math.round(ms * Math.sqrt(ratio.toDouble()).toFloat()))
        }
    }

    @JvmStatic fun main(args: Array<String>) {
        val nativeMode = args.size == 0 || args[0] != "fallback"
        val shortRun = args.size > 0 && args[args.size - 1] == "short"
        check(NativeCore.READY == nativeMode)
        menus()
        dockPositions()
        for (unit in floatArrayOf(.625f, 1f, 4f / 3, 1.4229f, 2f, 2.3125f, 4f, 8f)) {
            for (mask in 0..127) panel(unit, mask, true)
            panel(unit, 0, false)
            for (count in intArrayOf(1, 2, 3, 6, 8, 11, 17, 30, 129)) {
                if (shortRun && count > 17) continue
                for (c in 1..2) picker(unit, Math.round(540 * unit), count, c)
            }
        }
        val r = Random(114)
        val out = FloatArray(6)
        for (i in 0 until (if (shortRun) 64 else 3600)) {
            val iw = if (i == 0) Integer.MAX_VALUE else 1 + r.nextInt(8192)
            val ih = if (i == 0) 1 else 1 + r.nextInt(8192)
            val w = 1 + r.nextInt(4096)
            val h = 1 + r.nextInt(4096)
            val crop = (i and 1) == 0
            val transform = DisplayRules.videoFit(w, h, iw, ih, crop)
            val sx = w / iw.toFloat()
            val sy = h / ih.toFloat()
            val factor = if (crop) Math.max(sx, sy) else Math.min(sx, sy)
            check(java.lang.Float.intBitsToFloat((transform.ushr(32)).toInt()) == iw * factor / w)
            check(java.lang.Float.intBitsToFloat(transform.toInt()) == ih * factor / h)
            val size = TvGrid.bannerSize(iw, ih, w, h)
            val ratio = Math.max(w / iw.toFloat(), h / ih.toFloat())
            check((size.ushr(32)) == Math.round(iw * ratio).toLong() && size.toInt() == Math.round(ih * ratio))
            val mirror = TvGrid.scaledSize(iw, ih, w, h, false)
            val fit = Math.min(sx, sy)
            check((mirror.ushr(32)) == Math.round(iw * fit).toLong() && mirror.toInt() == Math.round(ih * fit))
            DockGeometry.bannerTransform(out, iw, ih, w, h)
            val aspect = iw / ih.toFloat()
            val banner = if (aspect > 1.69f && aspect < 2.05f) w / iw.toFloat() * .81f else ratio
            check(
                (
                    out[0] == banner && out[1] == w * .5f - iw * banner / 2 &&
                        out[2] == h * .5f - ih * banner / 2
                    )
            )
            val dx = r.nextInt(7) - 3
            val dy = r.nextInt(5) - 2
            val scale = .96f + r.nextFloat() * .4f
            val rx = r.nextFloat() * 12f - 6f
            val ry = r.nextFloat() * 14f - 7f
            TvGrid.lean(out, dx, dy, scale, rx, ry)
            val remaining = 1f - TvGrid.liftFraction(scale)
            check(
                (
                    out[0] == rx + ((if (dy == 0) 0f else Math.signum(dy.toFloat()) * 6f) - rx) * remaining &&
                        out[1] == ry + ((if (dy == 0) -Math.signum(dx.toFloat()) * 7f else 0f) - ry) * remaining &&
                        out[2] == (if (dy == 0) Math.signum(dx.toFloat()) else 0f) && out[3] == Math.signum(dy.toFloat())
                    )
            )
            deck(r, .5f + 4 * r.nextFloat(), 640 + r.nextInt(4160), (i and 1) == 0)
        }
        if (nativeMode) {
            check(!NativeCore.bannerTransform(FloatArray(2), 100, 100, 230, 138))
            check(!NativeCore.bannerTransform(out, 0, 100, 230, 138))
            check(!NativeCore.panel(IntArray(29), 2f, 127, true))
            check(!NativeCore.panel(IntArray(30), 2f, 128, true))
            check(!NativeCore.picker(IntArray(5), 2f, 1080, 2, 1))
            check(!NativeCore.picker(IntArray(5), java.lang.Float.NaN, 1080, 1, 1))
            check(!NativeCore.lean(FloatArray(3), 1, 0, 1f, 0f, 0f))
            check(NativeCore.deck(out, 2, 0, 1080, 320, false, 2f, 0, 0, 0) == -1)
        }
        println("Panel layout passed checks=" + checks + " native=" + NativeCore.READY)
    }
}
