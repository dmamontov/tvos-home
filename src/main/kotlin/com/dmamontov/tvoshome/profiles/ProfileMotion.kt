package com.dmamontov.tvoshome

/** Reuse one buffer for the profile highlight and all name tints, including mid-slide reversals. */
class ProfileMotion(private val count: Int) {
    val data: FloatArray

    init {
        data = FloatArray(NAMES + 2 * count)
        data[LEFT] = -1f
    }

    fun target(l: Float, t: Float, r: Float, b: Float, w: Float): Boolean {
        if (data[LEFT] >= 0 && data[5] == l && data[6] == t && data[7] == r && data[8] == b && data[9] == w)
            return false
        System.arraycopy(data, LEFT, data, 0, 5)
        data[5] = l
        data[6] = t
        data[7] = r
        data[8] = b
        data[9] = w
        return true
    }

    fun edges(i: Int, left: Int, right: Int) {
        data[NAMES + i * 2] = left.toFloat()
        data[NAMES + i * 2 + 1] = right.toFloat()
    }

    // Supply fresh edges before each frame. A negative progress snaps on initial layout.
    fun frame(p: Float) {
        if (NativeCore.READY && NativeCore.profileFrame(data, count, p)) return
        if (p < 0) {
            System.arraycopy(data, 5, data, LEFT, 5)
        } else {
            val forward = data[5] > data[0]
            val lead = ease(Math.min(1f, p / .75f))
            val trail = ease(Math.max(0f, (p - .2f) / .8f))
            data[LEFT] = data[0] + (data[5] - data[0]) * (if (forward) trail else lead)
            data[TOP] = data[1] + (data[6] - data[1]) * p
            data[RIGHT] = data[2] + (data[7] - data[2]) * (if (forward) lead else trail)
            data[BOTTOM] = data[3] + (data[8] - data[3]) * p
            data[WHITE] = data[4] + (data[9] - data[4]) * ease(p)
        }
        for (i in 0 until count) {
            val l = data[NAMES + 2 * i]
            val r = data[NAMES + 2 * i + 1]
            val overlap = Math.max(0f, Math.min(data[RIGHT], r) - Math.max(data[LEFT], l))
            data[NAMES + i] = (if (r > l) Math.min(1f, overlap / (r - l)) else 0f) * data[WHITE]
        }
    }

    companion object {
        // Start, target and current bounds each have four edges and a whiteness value.
        const val LEFT: Int = 10
        const val TOP: Int = 11
        const val RIGHT: Int = 12
        const val BOTTOM: Int = 13
        const val WHITE: Int = 14
        const val NAMES: Int = 15
        private fun ease(p: Float): Float {
            val i = 1f - p
            return 1f - i * i * i
        }
    }
}
