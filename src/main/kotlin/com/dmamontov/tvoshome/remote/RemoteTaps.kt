package com.dmamontov.tvoshome

internal object RemoteTaps {
    fun mappingKey(key: Int, ownMapping: Boolean): Int {
        if (NativeCore.READY) return mappingKey0(key, ownMapping)
        return if (key == 231 && !ownMapping) 219 else key
    }
    @JvmStatic private external fun mappingKey0(key: Int, ownMapping: Boolean): Int

    fun assistantTap(source: Int, previous: Int, elapsed: Long): Boolean {
        if (NativeCore.READY) return assistantTap0(source, previous, elapsed)
        return source in 1..3 && (previous == 0 || elapsed < 0 || elapsed >= if (source == previous) 45L else 300L)
    }
    @JvmStatic private external fun assistantTap0(source: Int, previous: Int, elapsed: Long): Boolean

    const val ASSIST_WAIT = 0
    const val ASSIST_DISMISS = 1
    const val ASSIST_READY = 2
    fun assistStep(focus: Int, elapsed: Long, attempts: Int, returned: Boolean, quiet: Long, recording: Boolean): Int {
        if (NativeCore.READY) return assistStep0(focus, elapsed, attempts, returned, quiet, recording)
        if (elapsed !in 0L..3199L || attempts !in 0..2 || quiet !in 0L..elapsed || focus !in 0..2) return -1
        if (focus == 2 && (attempts == 0 || (attempts == 1 && returned)))
            return if (recording || elapsed >= 240) ASSIST_DISMISS else ASSIST_WAIT
        return if (attempts > 0 && focus == 1 && quiet >= 500 && !recording) ASSIST_READY else ASSIST_WAIT
    }
    @JvmStatic private external fun assistStep0(focus: Int, elapsed: Long, attempts: Int, returned: Boolean,
                                               quiet: Long, recording: Boolean): Int

    /** Positive selects a target, zero does nothing, negative waits for another tap. */
    @JvmStatic fun tap(mask: Int, count: Int, timeout: Boolean): Int {
        if (NativeCore.READY) return tap0(mask, count, timeout)
        if (mask !in 0..7 || count !in 1..3) return 0
        val maximum = Int.SIZE_BITS - mask.countLeadingZeroBits()
        return when {
            !timeout && count < maximum -> -count
            count == 3 && mask and 4 != 0 -> 3
            count >= 2 && mask and 2 != 0 -> 2
            else -> mask and 1
        }
    }

    const val NORMAL_BACK = 4
    const val HELD_BACK = 5

    fun back(mask: Int, count: Int, timeout: Boolean, held: Boolean): Int {
        if (NativeCore.READY) return back0(mask, count, timeout, held)
        if (mask !in 1..7 || count !in 1..3) return 0
        if (held) return HELD_BACK
        val result = tap(mask, count, timeout)
        return if (result == 0) NORMAL_BACK else result
    }

    @JvmStatic private external fun back0(mask: Int, count: Int, timeout: Boolean, held: Boolean): Int
    @JvmStatic private external fun tap0(mask: Int, count: Int, timeout: Boolean): Int
}
