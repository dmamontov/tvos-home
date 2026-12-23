package com.dmamontov.tvoshome

/** Geometry and tint computations without Android object ownership. */
object DisplayRules {

    const val TEXT: Int = 0
    const val APP_NAME: Int = 1
    const val AUDIO_NAME: Int = 2
    val THUMBNAIL: Long = 1L shl 48
    const val REGULAR: Int = 1
    const val SEMIBOLD: Int = 2
    const val DISPLAY: Int = 3
    const val STATUS: Int = 4

    @JvmStatic external fun line0(label: String, mode: Int): String?

    fun singleLine(label: String, mode: Int): String? {
        var label = label
        if (NativeCore.READY) {
            val result = line0(label, mode)
            if (result != null) return result
        }
        label = label.replace('\n', ' ')
        if (mode != APP_NAME) label = label.replace('\r', ' ')
        label = label.trim({ it <= ' ' })
        if (mode == AUDIO_NAME && label.startsWith("Яндекс Станция "))
            label = label.substring("Яндекс ".length).replaceFirst((" [0-9a-fA-F]{4}$").toRegex(), "")
        return label
    }

    @JvmStatic private external fun sample0(width: Int, height: Int, targetW: Int, targetH: Int): Int

    @JvmStatic private external fun photo0(matrix: FloatArray, tag: Int, left: Int, top: Int, right: Int, bottom: Int)

    @JvmStatic private external fun videoFit0(w: Int, h: Int, fw: Int, fh: Int, cover: Boolean): Long

    @JvmStatic private external fun coverChoice0(art: Long, album: Long, icon: Long): Long

    @JvmStatic private external fun typography0(units: Float, variant: Int): Long

    @JvmStatic external fun preview0(width: Int, height: Int, capture: Boolean): Int

    @JvmStatic external fun stack0(space: Int, label: Float, value: Float, gap: Int, compact: Int, maximum: Int): Boolean

    @JvmStatic private external fun player0(w: Int, h: Int, bw: Int, bh: Int): Long

    @JvmStatic private external fun glass0(samples: IntArray, panel: Boolean, menu: Boolean, minBlack: Int): Long

    @JvmStatic private external fun glint0(result: FloatArray, w: Int, h: Int, rx: Float, ry: Float, fromX: Float, fromY: Float): Int

    @JvmStatic external fun shape0(code: Int): Int

    fun photo(tag: Int, left: Int, top: Int, right: Int, bottom: Int): FloatArray {
        if (NativeCore.READY) {
            val matrix = FloatArray(9)
            photo0(matrix, tag, left, top, right, bottom)
            return matrix
        }
        when (tag) {
            2 -> return floatArrayOf(-1f, 0f, right.toFloat(), 0f, 1f, top.toFloat(), 0f, 0f, 1f)
            3 -> return floatArrayOf(-1f, 0f, right.toFloat(), 0f, -1f, bottom.toFloat(), 0f, 0f, 1f)
            4 -> return floatArrayOf(1f, 0f, left.toFloat(), 0f, -1f, bottom.toFloat(), 0f, 0f, 1f)
            5 -> return floatArrayOf(0f, 1f, left.toFloat(), 1f, 0f, top.toFloat(), 0f, 0f, 1f)
            6 -> return floatArrayOf(0f, -1f, right.toFloat(), 1f, 0f, top.toFloat(), 0f, 0f, 1f)
            7 -> return floatArrayOf(0f, -1f, right.toFloat(), -1f, 0f, bottom.toFloat(), 0f, 0f, 1f)
            8 -> return floatArrayOf(0f, 1f, left.toFloat(), -1f, 0f, bottom.toFloat(), 0f, 0f, 1f)
            else -> return floatArrayOf(1f, 0f, left.toFloat(), 0f, 1f, top.toFloat(), 0f, 0f, 1f)
        }
    }

    fun glint(result: FloatArray, w: Int, h: Int, rx: Float, ry: Float, fromX: Float, fromY: Float): Int {
        if (NativeCore.READY) {
            val alpha = glint0(result, w, h, rx, ry, fromX, fromY)
            if (alpha >= -1) return alpha
        }
        return glintFallback(result, w, h, rx, ry, fromX, fromY)
    }

    fun glintFallback(result: FloatArray, w: Int, h: Int, rx: Float, ry: Float, fromX: Float, fromY: Float): Int {
        val dx = ry / 7f
        val dy = -rx / 6f
        result[0] = dx * w.toFloat() * .032f
        result[1] = dy * h.toFloat() * .040f
        if (dx * fromX + dy * fromY >= 0f) return -1
        val fade = Math.sqrt(Math.max(Math.abs(dy), Math.abs(dx)).toDouble()).toFloat()
        val sweep = 2f * fade - 1f
        val x = fromX * w.toFloat() * .16f * sweep
        val y = fromY * h.toFloat() * .17f * sweep
        result[2] = w * .17f + x
        result[3] = h * .18f + y
        result[4] = w * .83f + x
        result[5] = h * .72f + y
        return Math.round(255 * fade)
    }

    // Target height zero is the width-only image loader.
    fun sample(width: Int, height: Int, targetW: Int, targetH: Int): Int {
        if (NativeCore.READY) return sample0(width, height, targetW, targetH)
        var target = width / Math.max(1, targetW)
        if (targetH > 0) target = Math.min(target, height / targetH)
        return Integer.highestOneBit(Math.max(1, target))
    }

    // Both values fit in one return value. Preserve the sign of a zero
    // spacing at the bottom of the compact-caption range.
    fun typography(units: Float, variant: Int): Long {
        if (NativeCore.READY) return typography0(units, variant)
        val face = variant and 3
        val small = Math.max(0f, Math.min(1f, (14.5f - units) / 3.5f))
        val large = Math.max(0f, Math.min(1f, (units - 15.5f) / 13f))
        var tracking = (
            (if (face == REGULAR) -.011f else if (face == SEMIBOLD) -.003f else -.006f) -
                small * .004f - large * .008f
            )
        if (face == DISPLAY) tracking = .014f - large * .014f
        if ((variant and STATUS) != 0) tracking = -.004f
        val strength = Math.min(1f, (units - 9f) / 2f)
        val scale = if (face == DISPLAY)
            .992f
        else
            (if (face == REGULAR) .949f else if (face == SEMIBOLD) .958f else .955f) + small * .007f
        val adjusted = units * (1f + strength * (scale - 1f))
        return ((java.lang.Float.floatToRawIntBits(adjusted).toLong() shl 32) or ((java.lang.Float.floatToRawIntBits(tracking * strength).toLong() and 0xffffffffL)))
    }

    fun coverWidth(w: Int, h: Int): Int {
        return if (w < 64 || h < 48) 0 else Math.min(w.toLong(), h * 16L / 9).toInt()
    }

    // Each argument holds width in the high word and height in the low word.
    fun coverChoice(art: Long, album: Long, icon: Long): Long {
        if ((art or album or icon) == 0L) return 0
        if (NativeCore.READY) return coverChoice0(art, album, icon)
        val a = coverWidth((art.ushr(32)).toInt(), art.toInt())
        val b = coverWidth((album.ushr(32)).toInt(), album.toInt())
        val c = coverWidth((icon.ushr(32)).toInt(), icon.toInt())
        if (a == 0 && b == 0 && c == 0) return 0
        if (a >= b && a >= c) return (1L shl 32) or a.toLong()
        return if (b >= c) (2L shl 32) or b.toLong() else (3L shl 32) or c.toLong()
    }

    fun videoFit(w: Int, h: Int, fw: Int, fh: Int, cover: Boolean): Long {
        if (NativeCore.READY) return videoFit0(w, h, fw, fh, cover)
        if (w <= 0 || h <= 0 || fw <= 0 || fh <= 0) return 0
        val sx = w / fw.toFloat()
        val sy = h / fh.toFloat()
        val scale = if (cover) Math.max(sx, sy) else Math.min(sx, sy)
        return ((java.lang.Float.floatToRawIntBits(fw * scale / w).toLong() shl 32) or ((java.lang.Float.floatToRawIntBits(fh * scale / h).toLong() and 0xffffffffL)))
    }
    fun player(w: Int, h: Int, bw: Int, bh: Int): Long {
        if (NativeCore.READY) {
            val rect = player0(w, h, bw, bh)
            if (rect >= 0) return rect
        }
        return playerFallback(w, h, bw, bh)
    }

    fun playerFallback(w: Int, h: Int, bw: Int, bh: Int): Long {
        val quality = Math.min(bw, bh * 16 / 9)
        if (bw * 3 < bh * 4 || quality < Math.min(w, TvGrid.MAX_PREVIEW_WIDTH) / 2) {
            val scale = Math.min(1.25f, Math.min(h * .54f / bh, w * .74f / bw))
            val height = Math.round(bh * scale)
            val top = Math.round(h * .35f - height * .5f)
            val half = Math.round(bw.toFloat() * scale * .5f)
            return THUMBNAIL or (height.toLong() shl 32) or ((top.toLong() and 65535L) shl 16) or half.toLong()
        }
        val scale = Math.max(w / bw.toFloat(), h / bh.toFloat())
        val dx = Math.round((bw - w / scale) / 2)
        val dy = Math.round((bh - h / scale) / 2)
        return ((dy.toLong() and 65535L) shl 16) or (dx.toLong() and 65535L)
    }

    fun glass(samples: IntArray, panel: Boolean, menu: Boolean, minBlack: Int): Long {
        if (NativeCore.READY) return glass0(samples, panel, menu, minBlack)
        return glassFallback(samples, panel, menu, minBlack)
    }

    // Upper 24 bits contain the reflected colour. The low 32 hold the ARGB overlay.
    fun glassFallback(samples: IntArray, panel: Boolean, menu: Boolean, minBlack: Int): Long {
        var sum = 0f
        var peak = 0f
        var red = 0
        var green = 0
        var blue = 0
        for (i in 0..15) {
            val px = samples[i]
            val r = (px shr 16) and 255
            val g = (px shr 8) and 255
            val b = px and 255
            red += r
            green += g
            blue += b
            val l = (.2126f * r + .7152f * g + .0722f * b) / 255f
            sum += l
            peak = Math.max(peak, l)
        }
        var rim = 0
        val lum = if (panel) (sum / 16f + peak) * .5f else sum / 16f
        if (panel) {
            val high = Math.max(red, Math.max(green, blue))
            rim = (
                (Math.max(96, 255 - (high - red) / 11) shl 16)
                    or (Math.max(96, 255 - (high - green) / 11) shl 8) or Math.max(96, 255 - (high - blue) / 11)
                )
        }
        return (rim.toLong() shl 32) or ((tint(lum, panel, menu, minBlack).toLong() and 0xffffffffL))
    }

    fun offscreen(panel: Boolean, menu: Boolean, minBlack: Int): Int {
        return tint(.3f, panel, menu, minBlack)
    }

    private fun tint(lum: Float, panel: Boolean, menu: Boolean, minBlack: Int): Int {
        val tint: Int
        if (panel) {
            val floor = if (menu) .48f else .12f
            val limit = if (menu) .29f else .35f
            val shade = Math.max(floor, (lum - limit) / Math.max(.01f, lum - .07f))
            val lift = Math.max(0f, 1f - lum / .16f)
            val alpha = Math.round(255 * shade)
            tint = (
                ((alpha + (31 - alpha) * lift).toInt() shl 24) or ((17 + 168 * lift).toInt() shl 16)
                    or ((18 + 179 * lift).toInt() shl 8) or (21 + 186 * lift).toInt()
                )
        } else if (lum >= .45f) {
            val a = Math.round(31 + (Math.min(lum, .85f) - .45f) / .4f * 61)
            tint = Math.max(a, minBlack) shl 24
        } else if (minBlack > 0) {
            tint = minBlack shl 24
        } else {
            tint = (Math.round((.45f - Math.max(lum, .05f)) / .4f * 36) shl 24) or 0xffffff
        }
        return tint
    }
}
