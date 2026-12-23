package com.dmamontov.tvoshome

/** Pixel positions relative to a row's leading edge. Round each position once
 * so the last tile ends at the trailing edge even on fractional TV scales. */
class TvGrid private constructor(val columns: Int, val width: Int, val tile: Int, val padX: Int, val padY: Int) {

    fun start(i: Int): Int {
        return if (columns == 1) 0 else Math.round(i * (width - tile) / (columns - 1).toFloat())
    }

    fun gapBefore(i: Int): Int {
        return if (i == 0) 0 else start(i) - start(i - 1) - tile
    }

    companion object {
        const val HOME_COLUMNS: Int = 6
        const val MIN_DOCK_COLUMNS: Int = 4
        const val MAX_DOCK_COLUMNS: Int = 12
        const val HOME_INSET: Int = 45
        const val ROW_GAP: Int = 55
        const val DOCK_PAD: Int = 20
        const val HOME_GAP: Int = 16
        const val CAPTION_CENTER: Int = 16
        const val APP_LABEL: Float = 15.5f
        const val PANEL_WIDTH: Int = 216
        const val PANEL_TOP: Int = 28
        const val PANEL_END: Int = 37
        const val PANEL_HEADER: Int = 40
        const val CONTROL_SIZE: Int = 48

        // Switcher geometry in fractions of a 720-unit preview. The front
        // preview overlaps the active one by 18 units even at the first index.
        const val SWITCHER_BIAS: Int = 45
        const val MAX_PREVIEW_WIDTH: Int = 1440
        fun previewWidth(screenW: Int, screenH: Int): Int {
            if (NativeCore.READY && screenW > 0 && screenH > 0 && screenW <= 65536 && screenH <= 65536)
                return DisplayRules.preview0(screenW, screenH, false)
            return Math.min(Math.round(screenW * 0.75f), Math.round(screenH * 4f / 3f))
        }

        // The two receding cards and the leading edge on the right are visible.
        // Prepare one more keypress both ways, including on extra-wide displays.
        fun warmPreview(relative: Int, screenW: Int, cardW: Int): Boolean {
            val pitch = cardW + Math.round(cardW * -0.06f)
            return relative >= -3 && (relative <= 2 || (relative - 1L) * pitch < (screenW + cardW) / 2)
        }

        // Match the focused card on a 1080p TV, not the full display. Keep exact
        // 16:9 dimensions and a predictable allocation even on a 4K display.
        fun captureWidth(screenW: Int, screenH: Int): Int {
            if (NativeCore.READY && screenW > 0 && screenH > 0 && screenW <= 65536 && screenH <= 65536)
                return DisplayRules.preview0(screenW, screenH, true)
            val card = previewWidth(screenW, screenH)
            return Math.max(16, Math.min(MAX_PREVIEW_WIDTH, (card + 15) / 16 * 16))
        }

        // Compare against the full source as an upper bound. Only Android knows
        // the final sampled size, so close calls are decided after decoding.
        fun coverSample(w: Int, h: Int, embedded: Int): Int {
            if (w < 64 || h < 48 || w > 16384 || h > 16384) return 0
            return if (DisplayRules.coverWidth(w, h) <= embedded) 0 else coverSample(w, h)
        }

        // Keep native 720p and 810p artwork intact. Limit each local cover to
        // one capture's worth of pixels, also for square or panoramic artwork.
        fun coverSample(w: Int, h: Int): Int {
            if (NativeCore.READY && w > 0 && h > 0) return NativeCore.sample(w, h, true)
            var sample = 1
            while ((((w + sample - 1) / sample).toLong() * ((h + sample - 1) / sample) > MAX_PREVIEW_WIDTH * 810 || (Math.max(w, h) + sample - 1) / sample > MAX_PREVIEW_WIDTH))
                sample *= 2
            return sample
        }

        // A short On/Off status fits beside a two-line title. A long value may
        // take the full second line to keep the title readable in translation.
        fun stackSetting(space: Int, label: Float, value: Float, gap: Int, compact: Int, maxValue: Int): Boolean {
            if (NativeCore.READY) return DisplayRules.stack0(space, label, value, gap, compact, maxValue)
            if (value <= 0f) return false
            val available = space.toFloat() - value - gap.toFloat()
            return value > maxValue || label > 1.8f * available || (value > compact && label > available)
        }

        fun deck(
            out: FloatArray,
            count: Int,
            focus: Int,
            screen: Int,
            width: Int,
            close: Boolean,
            unit: Float,
            button: Int,
            viewport: Int,
            left: Int
        ): Int {
            if (NativeCore.READY) {
                val target = NativeCore.deck(out, count, focus, screen, width, close, unit, button, viewport, left)
                if (target >= 0) return target
            }
            val anchor = if (close) Math.max(0, count - 2) else focus
            val step = width + Math.round(width * -.06f)
            for (i in 0 until count) {
                val rel = i - anchor
                val base = i * 4
                out[base] = previewOffset(Math.min(1, rel), width, step)
                out[base + 1] = previewScale(rel)
                out[base + 2] = if (rel >= 0) 1f else if (rel == -1) .77f else if (rel == -2) .48f else 0f
                val ahead = rel == -3 || (rel >= 2 && screen <= 2 * width)
                out[base + 3] = (if (warmPreview(rel, screen, width)) (if (ahead) 2 else 1) else 0).toFloat()
            }
            if (!close) return Math.max(0, focus * step)
            val x = focus * step + Math.round(width * .06f) + Math.round(40 * unit)
            val btnW = if (button > 0) button else Math.round(84 * unit)
            return Math.max(0, x + btnW / 2 - viewport / 2 + left)
        }

        fun previewScale(relative: Int): Float {
            if (relative > 0) return 1.025f
            if (relative == 0) return 1f
            return if (relative == -1) 0.974f else 0.933f
        }

        fun previewOffset(relative: Int, width: Int, step: Int): Float {
            if (relative == 0) return 0f
            val visible = (if (relative > 0) 702 else if (relative == -1) -95 else -133).toFloat()
            val edge = width * visible / 720f
            return edge - relative * step + (previewScale(relative) - 1f) * width.toFloat() * 0.5f
        }

        // 204 vs 166–167 source pixels in the 720p Home capture.
        const val APP_FOCUS: Float = 1.224f

        // The select-down frame is still visibly larger than a resting neighbour.
        const val APP_PRESSED: Float = 1.13f

        // Eight refresh intervals on 60 Hz TVs. Keep the peak at 108.5 ms,
        // and spend the remaining time on the sub-pixel settling motion.
        const val SHORT_LIFT_MS: Int = 132
        fun shortFocusProgress(time: Float): Float {
            if (NativeCore.READY) return NativeCore.focus(time, true)
            val peak = 108.5f / SHORT_LIFT_MS
            val t = if (time <= peak)
                time * (0.7f / peak)
            else
                0.7f + (time - peak) * (0.3f / (1f - peak))
            return focusProgress(t)
        }

        // A short lift with a stationary peak, then a smooth return. At 1080p
        // the extra travel is 0.65 px per edge on a standard 250 px card.
        fun focusProgress(time: Float): Float {
            if (NativeCore.READY) return NativeCore.focus(time, false)
            if (time >= 1f) return 1f
            if (time < 0.7f) {
                val u = time / 0.7f
                val tail = 1f - u
                return 1.024f * (1f - tail * tail * (1f - 0.24f * u))
            }
            val u = (time - 0.7f) / 0.3f
            return 1f + 0.024f * (1f - u) * (1f - u) * (1f + 2f * u)
        }

        // A reversal should not replay the entire slide for a few pixels.
        fun slideDuration(fullMs: Int, remaining: Float, travel: Int): Int {
            if (NativeCore.READY) return NativeCore.slide(fullMs, remaining, travel)
            val fraction = Math.min(1f, Math.abs(remaining) / Math.max(1, travel))
            return Math.round(fullMs * Math.sqrt(fraction.toDouble()).toFloat())
        }

        const val GRID_SWAP: Float = 0.76f
        val GRID_SHADE: Int = 0x101213

        fun fadeIndex(mix: Float, count: Int): Int {
            if (NativeCore.READY) return NativeCore.tint(mix, count)
            return Math.round(gridTint(mix) * (count - 1) / 255f)
        }

        fun gridTint(mix: Float): Int {
            if (NativeCore.READY) return NativeCore.tint(mix, 256)
            val amount = if (mix < GRID_SWAP) mix / GRID_SWAP else (1 - mix) / (1 - GRID_SWAP)
            return Math.round(255 * Math.max(0f, Math.min(1f, amount)))
        }

        fun controlLift(width: Int, unit: Float): Float {
            return 1f + Math.min(0.16f, 5f * unit / width)
        }

        fun powerLift(width: Int, unit: Float): Float {
            // The 208 px square gains seven pixels on each side in focus.
            return 1f + 7f * unit / width
        }

        fun focusExtra(length: Int): Float {
            return length.toFloat() * (APP_FOCUS - 1f) * 0.5f
        }

        fun liftFraction(scale: Float): Float {
            return Math.max(0f, Math.min(1f, (scale - 1f) / (APP_FOCUS - 1f)))
        }

        fun lean(out: FloatArray, dx: Int, dy: Int, scale: Float, x: Float, y: Float) {
            if (NativeCore.READY && NativeCore.lean(out, dx, dy, scale, x, y)) return
            val remaining = 1f - liftFraction(scale)
            val rx = if (dy == 0) 0f else Math.signum(dy.toFloat()) * 6f
            val ry = if (dy == 0) -Math.signum(dx.toFloat()) * 7f else 0f
            out[0] = x + (rx - x) * remaining
            out[1] = y + (ry - y) * remaining
            out[2] = if (dy == 0) Math.signum(dx.toFloat()) else 0f
            out[3] = Math.signum(dy.toFloat())
        }

        // Preserve the two original intrinsic-size fallback policies at the callers.
        fun bannerSize(iw: Int, ih: Int, w: Int, h: Int): Long {
            return scaledSize(iw, ih, w, h, true)
        }

        fun scaledSize(iw: Int, ih: Int, w: Int, h: Int, cover: Boolean): Long {
            if (NativeCore.READY) {
                val size = NativeCore.scaledSize(iw, ih, w, h, cover)
                if (size != 0L) return size
            }
            val sx = w / iw.toFloat()
            val sy = h / ih.toFloat()
            val scale = if (cover) Math.max(sx, sy) else Math.min(sx, sy)
            return (Math.round(iw * scale).toLong() shl 32) or ((Math.round(ih * scale).toLong() and 0xffffffffL))
        }

        fun captionCenter(height: Int, unit: Float): Float {
            return focusExtra(height) + Math.round(CAPTION_CENTER * unit)
        }

        fun trayRadius(height: Int): Float {
            return height * 0.278f
        }

        fun peekOffset(verticalPadding: Int, unit: Float): Int {
            return verticalPadding + Math.round(HOME_GAP * unit) - Math.round(ROW_GAP * unit)
        }

        // A 5:3 card grows further sideways than vertically. Extend only the
        // exposed edge of the glass to match the remaining top and bottom inset.
        fun dockExtension(width: Int, height: Int, padX: Int, padY: Int): Int {
            return Math.max(0, Math.round(focusExtra(width) - focusExtra(height)) + padY - padX)
        }

        @JvmStatic private external fun layout(screen: Int, unit: Float, scale: Float, count: Int): TvGrid?

        private fun baseTile(available: Int, unit: Float): Float {
            return (available - (HOME_COLUMNS - 1).toFloat() * 24f * unit) / HOME_COLUMNS
        }

        // Fit an exact number of cards into the original glass, scaling the
        // padding with the cards. Never round to a percent and re-infer the count.
        fun forColumns(screenWidth: Int, unit: Float, columns: Int): TvGrid? {
            var columns = columns
            columns = Math.max(MIN_DOCK_COLUMNS, Math.min(MAX_DOCK_COLUMNS, columns))
            if (NativeCore.READY) {
                val nativeRow = layout(screenWidth, unit, 1f, columns)
                if (nativeRow != null) return nativeRow
            }
            if (columns == HOME_COLUMNS) return apps(screenWidth, unit, 1f)
            val tray = screenWidth - 2 * Math.round((HOME_INSET - DOCK_PAD) * unit)
            val base = baseTile(screenWidth - 2 * Math.round(HOME_INSET * unit), unit)
            val scale = tray / (columns * base + (columns - 1).toFloat() * 24f * unit + 2f * DOCK_PAD.toFloat() * unit)
            val pad = Math.round(DOCK_PAD.toFloat() * unit * scale)
            return TvGrid(columns, tray - 2 * pad, Math.round(base * scale), pad, pad)
        }

        fun apps(screenWidth: Int, unit: Float, scale: Float): TvGrid? {
            if (NativeCore.READY) {
                val nativeRow = layout(screenWidth, unit, scale, 0)
                if (nativeRow != null) return nativeRow
            }
            val side = Math.round(HOME_INSET * unit)
            val available = screenWidth - 2 * side
            val gap = 24 * unit
            val base = baseTile(available, unit)
            val tile = Math.round(base * scale)
            val inset = side - Math.round((HOME_INSET - DOCK_PAD) * unit)
            val padX = Math.max(inset, Math.ceil(focusExtra(tile).toDouble()).toInt())
            val padY = Math.round(DOCK_PAD * unit)
            if (scale == 1f) return TvGrid(HOME_COLUMNS, available, tile, padX, padY)
            // A custom dock size keeps the requested tile and gap scale. Center that row.
            val columns = Math.max(1, ((available + gap * scale) / ((base + gap) * scale)).toInt())
            val width = Math.min(available, columns * tile + Math.round((columns - 1).toFloat() * gap * scale))
            return TvGrid(columns, width, tile, padX, padY)
        }

        // Android D-pad key codes 19–22 are up, down, left and right respectively.
        fun moveFallback(data: IntArray, count: Int, current: Int, key: Int, min: Int): Int {
            val from = current * 4
            var best = -1
            var bestScore = java.lang.Float.MAX_VALUE
            val vertical = key == 19 || key == 20
            for (i in 0 until count) {
                val to = i * 4
                val dx = (data[to] - data[from]).toFloat()
                val dy = (data[to + 1] - data[from + 1]).toFloat()
                val main = if (key == 21)
                    -dx
                else if (key == 22)
                    dx
                else if (key == 19) -dy else dy
                if (main <= min || i == current) continue
                val cross = if (vertical) dx else dy
                var score = main + Math.abs(cross) * 2.2f
                if (data[from + 3] != 0 || data[to + 3] != 0) {
                    val h = data[from + 2]
                    val other = data[to + 2]
                    if (vertical && main < (h + other) * .45f) continue
                    if (!vertical && Math.abs(cross) < Math.max(h, other) / 2f) score = main + cross * .1f
                }
                if (score < bestScore) {
                    bestScore = score
                    best = i
                }
            }
            return best
        }

        fun controls(unit: Float): TvGrid {
            return TvGrid(4, Math.round(PANEL_WIDTH * unit), Math.round(CONTROL_SIZE * unit), 0, 0)
        }
    }
}
