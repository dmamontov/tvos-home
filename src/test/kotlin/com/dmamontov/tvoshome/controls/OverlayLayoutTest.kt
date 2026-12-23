package com.dmamontov.tvoshome

import java.util.Arrays
import java.util.Random

/** Differential checks for overlays that share the same TV-scale rounding. */
object OverlayLayoutTest {
    private var checks: Int = 0
    private fun check(value: Boolean, what: String) {
        if (!value) throw AssertionError(what + " at " + checks)
        ++checks
    }

    private fun dockRow(grid: TvGrid, unit: Float, old: IntArray?): IntArray {
        val row = DockGeometry.row(old, grid, unit)
        val h = Math.round(grid.tile * .60f)
        if (old != null && old.size >= DockGeometry.GAPS + grid.columns) check(old == row, "row reuse")
        check(row!![DockGeometry.HEIGHT] == h && row[DockGeometry.TRAY] == h + 2 * grid.padY, "tray")
        check(row[DockGeometry.EXTENSION] == TvGrid.dockExtension(grid.tile, h, grid.padX, grid.padY), "extension")
        check(row[DockGeometry.PEEK] == TvGrid.peekOffset(grid.padY, unit), "second row")
        check(row[DockGeometry.ROW_GAP] == Math.round(TvGrid.ROW_GAP * unit), "row gap")
        for (c in 0 until grid.columns)
            check(row[DockGeometry.GAPS + c] == grid.gapBefore(c), "column gap")
        if (NativeCore.READY)
            check(
                NativeCore.dockRow(
                    row,
                    grid.columns,
                    grid.width,
                    grid.tile,
                    grid.padX,
                    grid.padY,
                    unit
                ),
                "native row"
            )
        return row
    }

    private fun dock(w: Int, h: Int, sw: Int, sh: Int, mw: Int, mh: Int) {
        val l = mw / 7
        val t = mh / 11
        val r = mw - 1
        val b = mh - 1
        val out = FloatArray(DockGeometry.SIZE)
        DockGeometry.layout(out, w, h, sw, sh, mw, mh, l, t, r, b)
        val pad = w / 100f
        val scale = w / sw.toFloat()
        val left = -Math.round(sw * 0.22f) * scale
        val top = -Math.round(sw * 0.18f) * h / sh.toFloat()
        val height = sh + Math.round(sw * 0.18f) + Math.round(sw * 0.28f)
        val sx = w / mw.toFloat()
        val sy = h / mh.toFloat()
        val expected = floatArrayOf(-22 * pad, -18 * pad, w + 22 * pad, h + 28 * pad, left, top, w - left, top + height * (h / sh.toFloat()), l * sx, t * sy, r * sx, b * sy)
        check(Arrays.equals(out, expected), "dock")
        if (NativeCore.READY) check(NativeCore.dock(out, w, h, sw, sh, mw, mh, l, t, r, b), "dock JNI")
    }

    private fun tabs(u: Float, n: Int, flags: Int) {
        val out = PanelLayout.tabs(u, (flags and 1) != 0, (flags and 2) != 0, n, flags and 4 != 0)
        val d = Math.round(26 * u)
        val x = Math.round((TvGrid.PANEL_WIDTH + 26 / 2 - 6) * u) - d
        val span = Math.round((2 + Integer.bitCount(flags)).toFloat() * 30f * u)
        val w = Math.round(TvGrid.PANEL_WIDTH * u)
        val col = Math.round(102 * u)
        val top = Math.round(46 * u)
        val memoryLeft = x - Math.round((2 + Integer.bitCount(flags and 3)) * 30f * u)
        val expected = intArrayOf(d, x - span - Math.round(5 * u), memoryLeft, x - Math.round(u * 90), x, x - Math.round(u * 60), x - Math.round(u * 30), w, col, top + Math.round(((n + 1) / 2).toFloat() * 114f * u), x - span)
        check(Arrays.equals(expected, Arrays.copyOf(out, 11)), "tabs")
        for (i in 0 until n) {
            check((out[11 + i * 2] == w - (2 - i % 2) * col && out[12 + i * 2] == top + Math.round((i / 2).toFloat() * 114f * u)), "portrait")
        }
    }

    private fun panel(u: Float, mask: Int) {
        val out = PanelLayout.controls(u, mask, true)
        val clear = out[PanelLayout.SEPARATED] != 0
        if (NativeCore.READY && u == 2f && mask == 127) check(clear, "main panel fast path")
        if (!clear) return
        var a = 2
        while (a < 30) {
            if (out[a] < 0) {
                a += 4
                continue
            }
            val lift = if (a == 2) TvGrid.powerLift(out[a + 2], u) else TvGrid.controlLift(out[a + 2], u)
            var b = a + 4
            while (b < 30) {
                if (out[b] < 0) {
                    b += 4
                    continue
                }
                val other = TvGrid.controlLift(out[b + 2], u)
                var apart = false
                for (i in 0..1) {
                    val centerA = out[a + i] + out[a + i + 2] / 2f
                    val centerB = out[b + i] + out[b + i + 2] / 2f
                    val reach = out[a + i + 2] * lift / 2f + out[b + i + 2] * other / 2f
                    apart = apart or (Math.abs(centerA - centerB) >= reach + 1.99f)
                }
                check(apart, "overlap at " + mask + " scale " + u)
                b += 4
            }
            a += 4
        }
    }

    private fun deck(sw: Int, sh: Int, u: Float) {
        val w = Math.min(Math.round(sw * .75f), Math.round(sh * 4f / 3))
        val h = Math.round(w * 9f / 16f)
        val side = (sw - w) / 2
        val bias = Math.min(side, Math.round(45 * u))
        val top = (sh - h) / 2
        val bw = Math.round(u * 48)
        val bh = Math.round(u * 29)
        val gap = Math.round(u * 8)
        val title = Math.max(Math.round(80 * u), w - Math.round(u * 64) - bw - Math.round(u * 10))
        var last = 2
        while (TvGrid.warmPreview(last + 1, sw, w)) last++
        val expected = intArrayOf(w, h, side + bias, side - bias, Math.max(0, top - bh - gap), top, bw, bh, gap, Math.round(6 * u), title, Math.round(11.5f * u), Math.round(w * -.06f), Math.round(w * .06f) + Math.round(40 * u), Math.round(84 * u), Math.round(32 * u), Math.round(12 * u), Math.round(38 * u), last)
        check(Arrays.equals(expected, SwitcherLayout.dimensions(sw, sh, u)), "deck")
    }

    private fun bounds(w: Int, h: Int, iw: Int, ih: Int, vector: Boolean) {
        if (!NativeCore.READY) return
        val cx = w * .5f
        val cy = h * .5f
        val edges = NativeCore.markBounds(w, h, iw, ih, vector)
        val scale = Math.min(1f, Math.min(.24f * w / iw, .148f * h / ih))
        val dy = if (vector) h * .05f else ih * scale / 2
        val dx = if (vector) dy * (iw / ih.toFloat()) else iw * scale / 2
        if (vector && (dx > cx || cx + dx > 32767))
            check(edges == -1L, "out of range")
        else if (!vector && (iw * scale < w * .065f || ih * scale < h * .04f))
            check(edges == 0L, "live type")
        else {
            check(
                (
                    (edges.ushr(48)) == Math.round(cx - dx).toLong() && (edges.ushr(32) and 65535) == Math.round(cy - dy).toLong() &&
                        (edges.ushr(16) and 65535) == Math.round(cx + dx).toLong() && (edges and 65535) == Math.round(cy + dy).toLong()
                    ),
                "logo"
            )
        }
    }

    private fun position(pos: Long, duration: Long, delta: Long, speed: Float, w: Int) {
        var pos = pos
        val result = SwitcherLayout.progress(pos, duration, delta, speed, w)
        if (speed != 0f) pos += (delta * speed).toLong()
        val end = w * .055f + w.toFloat() * .745f * Math.max(0f, Math.min(1f, pos / duration.toFloat()))
        check((((result and SwitcherLayout.TICK) != 0L) == (speed != 0f && pos < duration) && java.lang.Float.floatToRawIntBits(end) == result.toInt()), "playhead")
    }

    @JvmStatic fun main(args: Array<String>) {
        val mode = args.size == 0 || "fallback" != args[0]
        val quick = args.size > 0 && "short" == args[args.size - 1]
        check(mode == NativeCore.READY, "mode")
        for (unit in floatArrayOf(.3f, .5f, 1f, 4f / 3, 1.777f, 2f, 2.412f, 4f)) {
            for (flags in 0..7) {
                for (n in intArrayOf(0, 1, 2, 5, 8, 13, 128, 129))
                    if (!quick || n < 30) tabs(unit, n, flags)
            }
            for (mask in 0..127) panel(unit, mask)
        }
        for (rate in floatArrayOf(0f, 1f, 1.25f, -1f, 8f, java.lang.Float.NaN, java.lang.Float.POSITIVE_INFINITY, -java.lang.Float.MAX_VALUE)) {
            position(0, 1, -5, rate, 1440)
            position(java.lang.Long.MAX_VALUE - 20, java.lang.Long.MAX_VALUE, 500, rate, 640)
            position(5000, 6000, 1000, rate, 960)
            position(10, 15, java.lang.Long.MAX_VALUE, rate, 1440)
        }
        var row: IntArray? = null
        for (screen in intArrayOf(960, 1024, 1280, 1366, 1920, 2560, 3840, 4096)) {
            val unit = Math.min(screen / 960f, 4f)
            for (count in 4..12)
                row = dockRow(TvGrid.forColumns(screen, unit, count)!!, unit, row)
            for (scale in 50..150)
                row = dockRow(TvGrid.apps(screen, unit, scale / 100f)!!, unit, row)
        }
        val r = Random(116)
        for (i in 0 until (if (quick) 120 else 12000)) {
            val w = 1 + r.nextInt(7500)
            val h = 1 + r.nextInt(4000)
            dock(w, h, 1 + i % 480, 1 + i % 288, 1 + i % 360, 1 + i % 216)
            deck(w, h, .3f + r.nextFloat() * 8)
            bounds(w, h, 1 + r.nextInt(1024), 1 + r.nextInt(1024), (i and 1) != 0)
            position(
                r.nextInt(100000).toLong(),
                (1 + r.nextInt(120000)).toLong(),
                (r.nextInt(12000) - 1000).toLong(),
                (r.nextFloat() - .4f) * 10,
                w
            )
        }
        if (mode) {
            check(!NativeCore.dock(FloatArray(11), 200, 120, 230, 138, 1, 1, 0, 0, 0, 0), "short dock")
            check(!NativeCore.dockRow(IntArray(12), 8, 1750, 188, 30, 30, 2f), "short row buffer")
            check(!NativeCore.dockRow(IntArray(72), 65, 1750, 188, 30, 30, 2f), "too many columns")
            check(!NativeCore.dock(FloatArray(12), 200, 120, 0, 138, 1, 1, 0, 0, 0, 0), "bad source")
            check(!NativeCore.dock(FloatArray(12), 200, 120, 230, 138, 1, 1, 0, 0, 2, 0), "bad crop")
            check(!NativeCore.switcher(IntArray(18), 1920, 1080, 2f), "short deck")
            check(!NativeCore.tabs(IntArray(12), 2f, true, true, 1, true), "short tabs")
            check(NativeCore.markBounds(0, 1, 1, 1, false) == -1L, "bad logo")
            check(NativeCore.playhead(0, 0, 1, 1f, 1) == -1L, "no duration")
        }
        println("Overlay passed checks=" + checks + " native=" + mode)
    }
}
