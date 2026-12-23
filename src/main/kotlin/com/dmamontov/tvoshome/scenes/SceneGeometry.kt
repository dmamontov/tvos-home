package com.dmamontov.tvoshome

/** Frame calculations use the font metrics and wallpaper sizes provided by Android. */
object SceneGeometry {

    const val PHOTO_COUNT: Int = 10
    const val GRID_COUNT: Int = 8
    val REDRAW: Int = 1 shl 24
    val VISIBLE: Int = 1 shl 25
    val COVERED: Int = 1 shl 26
    val PHOTO: Int = 1 shl 27
    const val CENTER: Int = 0
    const val LEFT: Int = 1
    const val RIGHT: Int = 2
    const val PRESET: Int = 3
    const val TALL: Int = 0
    const val DUO: Int = 1
    const val ROUNDED: Int = 2
    const val ADVANCE: Int = 10
    const val MINUTES_X: Int = 11
    const val COLON_X: Int = 12
    const val DOT_RADIUS: Int = 13
    const val DOT_TOP: Int = 14
    const val DOT_BOTTOM: Int = 15
    const val CLOCK_FIELDS: Int = 16
    val FADE_DONE: Int = (8 shl 8) or 255

    @JvmStatic private external fun fade0(progress: Float, before: Int, covered: Boolean): Int

    fun fade(progress: Float, before: Int, covered: Boolean): Int {
        if (NativeCore.READY) return fade0(progress, before, covered)
        val state = if (!(progress > 0))
            0
        else if (progress >= 1)
            FADE_DONE
        else
            ((progress * 8).toInt() shl 8) or Math.round(255 * progress)
        return if (!covered && state != before) state or REDRAW else state
    }

    fun slide(
        start: Float,
        end: Float,
        fraction: Float,
        previous: Float,
        single: Boolean,
        art: Boolean,
        ambient: Boolean
    ): Long {
        if (NativeCore.READY) {
            val packed = slide0(start, end, fraction, previous, single, art, ambient, PHOTO_COUNT, GRID_COUNT)
            if (packed != -1L) return packed
        }
        val mix = start + fraction * (end - start)
        return ((java.lang.Float.floatToRawIntBits(mix).toLong() shl 32) or ((transitionFallback(mix, previous, single, art, ambient).toLong() and 0xffffffffL)))
    }

    fun transitionFallback(mix: Float, previous: Float, single: Boolean, art: Boolean, ambient: Boolean): Int {
        var result = Math.round(228 * mix)
        if (mix > 0) result = result or VISIBLE
        if (art && !ambient && (mix == 1f || (single && mix > 0f))) result = result or COVERED
        if (!single) return result
        if (mix < TvGrid.GRID_SWAP) {
            result = result or (PHOTO or REDRAW or (TvGrid.gridTint(mix) shl 8) or (TvGrid.fadeIndex(mix, PHOTO_COUNT) shl 16))
        } else {
            val grid = TvGrid.fadeIndex(mix, GRID_COUNT)
            result = result or (grid shl 20)
            if (previous < TvGrid.GRID_SWAP || grid != TvGrid.fadeIndex(previous, GRID_COUNT)) result = result or REDRAW
        }
        return result
    }

    @JvmStatic external fun fadePlan0(plan: IntArray, photos: Int, grids: Int): Boolean

    fun fadePlan(): IntArray {
        val plan = IntArray(3 * PHOTO_COUNT + GRID_COUNT)
        if (NativeCore.READY && fadePlan0(plan, PHOTO_COUNT, GRID_COUNT)) return plan
        for (i in 1 until PHOTO_COUNT) {
            val w = 64 * (PHOTO_COUNT + 1 - i)
            val dim = Math.round(255f * i / (PHOTO_COUNT - 1))
            plan[3 * i] = if (dim == 255) 1 else w
            plan[3 * i + 1] = if (dim == 255) 1 else w * 9 / 16
            plan[3 * i + 2] = dim
        }
        for (i in 1 until GRID_COUNT)
            plan[3 * PHOTO_COUNT + i] = Math.round(255f * i / (GRID_COUNT - 1))
        return plan
    }

    @JvmStatic external fun wallpaper0(out: FloatArray, sw: Int, sh: Int, w: Int, h: Int, cover: Boolean): Boolean

    fun wallpaper(out: FloatArray, sw: Int, sh: Int, w: Int, h: Int, cover: Boolean) {
        if (NativeCore.READY && wallpaper0(out, sw, sh, w, h, cover)) return
        val sx = w / sw.toFloat()
        val sy = h / sh.toFloat()
        val scale = if (cover) Math.max(sx, sy) else Math.min(1f, Math.min(sx, sy))
        val dw = sw * scale
        val dh = sh * scale
        out[0] = if (cover) (w - dw) * .5f else 0f
        out[1] = if (cover) (h - dh) * .5f else 0f
        out[2] = out[0] + dw
        out[3] = out[1] + dh
    }

    fun crop(bw: Int, bh: Int, w: Int, h: Int): Long {
        if (NativeCore.READY) return crop0(bw, bh, w, h)
        val scale = Math.max(w.toFloat() / bw, h.toFloat() / bh)
        val sw = w / scale
        val sh = h / scale
        val x = Math.max(0, Math.round((bw - sw) * 0.5f))
        val y = Math.max(0, Math.round((bh - sh) * 0.5f))
        return (
            (x.toLong() shl 48) or (y.toLong() shl 32) or (Math.min(bw, Math.round(x + sw)).toLong() shl 16)
                or Math.min(bh, Math.round(y + sh)).toLong()
            )
    }

    fun time(hour: Int, minute: Int, full: Boolean): String {
        var hour = hour
        if (NativeCore.READY) return time0(hour, minute, full)
        if (!full) hour = (hour + 11) % 12 + 1
        return (if (full && hour < 10) "0" else "") + hour + (if (minute < 10) ":0" else ":") + minute
    }

    fun clock(
        out: FloatArray,
        width: Int,
        u: Float,
        mode: Int,
        customRight: Boolean,
        dateTop: Float,
        clockTop: Float,
        dateLeft: Float,
        clockLeft: Float,
        pixels: Float,
        digitTop: Int,
        advance: Float,
        digits: Int,
        style: Int,
        greeting: Float,
        date: Float
    ) {
        if (NativeCore.READY) {
            clock0(
                out, width, u, mode, customRight, dateTop, clockTop, dateLeft, clockLeft, pixels,
                digitTop, advance, digits, style, greeting, date
            )
        } else {
            clockFallback(
                out, width, u, mode, customRight, dateTop, clockTop, dateLeft, clockLeft, pixels,
                digitTop, advance, digits, style, greeting, date
            )
        }
    }

    private fun align(mode: Int, width: Int, measured: Float, margin: Float, preset: Float, u: Float): Float {
        if (mode == LEFT) return margin * u
        if (mode == RIGHT) return width.toFloat() - measured - margin * u
        if (mode == PRESET) return preset * u
        return (width - measured) * 0.5f
    }

    fun clockFallback(
        out: FloatArray,
        width: Int,
        u: Float,
        mode: Int,
        customRight: Boolean,
        dateTop: Float,
        clockTop: Float,
        dateLeft: Float,
        clockLeft: Float,
        pixels: Float,
        digitTop: Int,
        advance: Float,
        digits: Int,
        style: Int,
        greeting: Float,
        date: Float
    ) {
        val duo = style == DUO
        val top = if (customRight) 62f else 19f
        val dateY = Math.max((46f + top) * u, (dateTop + top) * u)
        val cap = Math.max(pixels * 0.68f, (-digitTop).toFloat())
        val y = Math.max((clockTop + top) * u, dateY + 14f * u)
        val text = if (style == TALL)
            advance * digits
        else
            (advance * (digits - 1) + (if (duo) 20f else 24f) * u) * (if (duo) 0.86f else 1f)
        out[0] = dateY
        out[1] = dateY - 20f * u
        out[2] = cap
        out[3] = y
        out[4] = y + cap * (if (style == TALL) 1f else 1.24f)
        out[5] = text
        out[6] = align(mode, width, text, 48f, clockLeft, u)
        out[7] = align(mode, width, greeting, 52f, dateLeft, u)
        out[8] = align(mode, width, date, 52f, dateLeft, u)
        out[9] = Math.max(1.4f, (if (duo) 1.8f else 1f) * u)
        if (out.size < CLOCK_FIELDS) return
        out[ADVANCE] = advance
        if (style == TALL) {
            java.util.Arrays.fill(out, MINUTES_X, CLOCK_FIELDS, 0f)
            return
        }
        val hrs = advance * (digits - 3)
        val gap = (if (duo) 20f else 24f) * u
        val dotHeight = if (duo) cap * 1.24f else cap
        out[MINUTES_X] = if (duo) hrs + gap else out[6] + hrs + gap
        out[COLON_X] = if (duo) out[6] + .86f * (hrs + gap * .5f) else out[6] + hrs + gap * .5f
        out[DOT_RADIUS] = (if (duo) dotHeight else pixels) * .048f
        out[DOT_TOP] = out[4] - dotHeight * (if (duo) .65f else .68f)
        out[DOT_BOTTOM] = out[4] - dotHeight * (if (duo) .36f else .42f)
    }

    @JvmStatic private external fun slide0(
        start: Float,
        end: Float,
        fraction: Float,
        previous: Float,
        single: Boolean,
        art: Boolean,
        ambient: Boolean,
        photos: Int,
        grids: Int
    ): Long

    @JvmStatic private external fun crop0(bw: Int, bh: Int, w: Int, h: Int): Long

    @JvmStatic private external fun time0(hour: Int, minute: Int, full: Boolean): String

    @JvmStatic private external fun clock0(
        out: FloatArray,
        width: Int,
        u: Float,
        mode: Int,
        right: Boolean,
        dateTop: Float,
        clockTop: Float,
        dateLeft: Float,
        clockLeft: Float,
        pixels: Float,
        digitTop: Int,
        advance: Float,
        digits: Int,
        style: Int,
        greeting: Float,
        date: Float
    )
}
