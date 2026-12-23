package com.dmamontov.tvoshome

/** One layout per switcher opening. Dimensions are shared by every card. */
object SwitcherLayout {

    const val WIDTH: Int = 0
    const val HEIGHT: Int = 1
    const val LEFT: Int = 2
    const val RIGHT: Int = 3
    const val TOP: Int = 4
    const val BOTTOM: Int = 5
    const val BADGE_W: Int = 6
    const val BADGE_H: Int = 7
    const val GAP: Int = 8
    const val RADIUS: Int = 9
    const val TITLE_W: Int = 10
    const val INSET: Int = 11
    const val MARGIN: Int = 12
    const val CLOSE_MARGIN: Int = 13
    const val CIRCLE: Int = 14
    const val TRASH: Int = 15
    const val LABEL_TOP: Int = 16
    const val CLOSE_TOP: Int = 17
    const val LAST_WARM: Int = 18
    const val COUNT: Int = 19
    val TICK: Long = 1L shl 32

    fun dimensions(screenW: Int, screenH: Int, unit: Float): IntArray {
        val out = IntArray(COUNT)
        if (NativeCore.READY && NativeCore.switcher(out, screenW, screenH, unit)) return out
        val w = TvGrid.previewWidth(screenW, screenH)
        val h = Math.round(w * 9f / 16f)
        val side = (screenW - w) / 2
        val vertical = (screenH - h) / 2
        val bias = Math.min(side, Math.round(unit * TvGrid.SWITCHER_BIAS))
        out[WIDTH] = w
        out[HEIGHT] = h
        out[LEFT] = side + bias
        out[RIGHT] = side - bias
        out[BADGE_W] = Math.round(unit * 48)
        out[BADGE_H] = Math.round(unit * 29)
        out[GAP] = Math.round(unit * 8)
        out[TOP] = Math.max(0, vertical - out[BADGE_H] - out[GAP])
        out[BOTTOM] = vertical
        out[RADIUS] = Math.round(unit * 6)
        out[TITLE_W] = Math.max(
            Math.round(unit * 80),
            w - Math.round(unit * 64) - out[BADGE_W] - Math.round(unit * 10)
        )
        out[INSET] = Math.round(unit * 11.5f)
        out[MARGIN] = Math.round(w * -.06f)
        out[CLOSE_MARGIN] = Math.round(w * .06f) + Math.round(unit * 40)
        out[CIRCLE] = Math.round(unit * 84)
        out[TRASH] = Math.round(unit * 32)
        out[LABEL_TOP] = Math.round(unit * 12)
        out[CLOSE_TOP] = Math.round(unit * 38)
        val pitch = w + out[MARGIN]
        out[LAST_WARM] = if (pitch <= 0) 2 else Math.max(2, 1 + ((screenW + w) / 2 - 1) / pitch)
        return out
    }
    fun progress(pos: Long, duration: Long, delta: Long, speed: Float, w: Int): Long {
        var pos = pos
        if (NativeCore.READY) {
            val value = NativeCore.playhead(pos, duration, delta, speed, w)
            if (value >= 0) return value
        }
        if (speed != 0f) pos += (delta * speed).toLong()
        val end = w * .055f + w.toFloat() * .745f * Math.max(0f, Math.min(1f, pos / duration.toFloat()))
        return (if (speed != 0f && pos < duration) TICK else 0) or ((java.lang.Float.floatToRawIntBits(end).toLong() and 0xffffffffL))
    }
}
