package com.dmamontov.tvoshome

/** Compute row metrics on layout and destination rectangles on tile size changes. */
object DockGeometry {

    const val HEIGHT: Int = 0
    const val TRAY: Int = 1
    const val EXTENSION: Int = 2
    const val PEEK: Int = 3
    const val ROW_GAP: Int = 4
    const val GAPS: Int = 5
    const val SIZE: Int = 12
    fun row(reuse: IntArray?, grid: TvGrid, unit: Float): IntArray? {
        val size = GAPS + grid.columns
        val a = if (reuse != null && reuse.size >= size) reuse else IntArray(size)
        if ((
            NativeCore.READY && NativeCore.dockRow(
                a,
                grid.columns,
                grid.width,
                grid.tile,
                grid.padX,
                grid.padY,
                unit
            )
            )
        )
            return a
        a[HEIGHT] = Math.round(grid.tile * .60f)
        a[TRAY] = a[HEIGHT] + 2 * grid.padY
        a[EXTENSION] = TvGrid.dockExtension(grid.tile, a[HEIGHT], grid.padX, grid.padY)
        a[PEEK] = TvGrid.peekOffset(grid.padY, unit)
        a[ROW_GAP] = Math.round(TvGrid.ROW_GAP * unit)
        for (i in 0 until grid.columns) a[GAPS + i] = grid.gapBefore(i)
        return a
    }

    fun position(
        out: IntArray,
        expanded: Boolean,
        unit: Float,
        viewport: Int,
        tray: Int,
        top: Int,
        bottom: Int,
        height: Int,
        scroll: Int,
        label: Int,
        padding: Int,
        translation: Float,
        duration: Int
    ) {
        if ((
            NativeCore.READY && NativeCore.dockPosition(
                out, expanded, unit, viewport, tray, top,
                bottom, height, scroll, label, padding, translation, duration
            )
            )
        )
            return
        val below = viewport - bottom + scroll
        val center = if (expanded) TvGrid.captionCenter(height, unit) - Math.round(2 * unit).toFloat() - label / 2f else padding.toFloat()
        val home = Math.max(0, viewport - tray)
        val library = Math.round(30 * unit) - top
        out[0] = java.lang.Float.floatToRawIntBits(center - below)
        out[1] = top + home
        out[2] = if (expanded) library else home
        out[3] = if (duration > 0) TvGrid.slideDuration(duration, out[2] - translation, Math.abs(home - library)) else 0
    }

    fun bannerTransform(out: FloatArray, iw: Int, ih: Int, w: Int, h: Int) {
        if (NativeCore.READY && NativeCore.bannerTransform(out, iw, ih, w, h)) return
        val sx = w / iw.toFloat()
        val sy = h / ih.toFloat()
        val aspect = iw / ih.toFloat()
        val scale = if (aspect > 1.69f && aspect < 2.05f) sx * .81f else Math.max(sx, sy)
        out[0] = scale
        out[1] = w * .5f - iw.toFloat() * scale * .5f
        out[2] = h * .5f - ih.toFloat() * scale * .5f
    }

    fun layout(
        a: FloatArray,
        w: Int,
        h: Int,
        sw: Int,
        sh: Int,
        mw: Int,
        mh: Int,
        l: Int,
        t: Int,
        r: Int,
        b: Int
    ) {
        if (NativeCore.READY && NativeCore.dock(a, w, h, sw, sh, mw, mh, l, t, r, b)) return
        val pad = w / 100f
        a[0] = -22 * pad
        a[1] = -18 * pad
        a[2] = w + 22 * pad
        a[3] = h + 28 * pad
        val top = Math.round(sw * .18f)
        a[4] = -Math.round(sw * .22f) * (w / sw.toFloat())
        a[5] = -top * h / sh.toFloat()
        a[6] = w - a[4]
        a[7] = a[5] + (sh + top + Math.round(sw * .28f)) * (h / sh.toFloat())
        val sx = w / mw.toFloat()
        val sy = h / mh.toFloat()
        a[8] = l * sx
        a[9] = t * sy
        a[10] = r * sx
        a[11] = b * sy
    }
}
