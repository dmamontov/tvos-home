package com.dmamontov.tvoshome

/** State confined to one audio watcher. No activity or binder references. */
class VolumePoll {
    private val state: LongArray = LongArray(4)

    fun held(): Boolean {
        return state[HELD] != 0L
    }

    fun next(standard: Boolean, dir: Int, physical: Int, single: Boolean, now: Long, keysOnly: Boolean): Int {
        if (NativeCore.READY) {
            val result = update(state, standard, dir, physical, single, now, keysOnly)
            if (result >= 0) return result
        }
        return nextFallback(state, standard, dir, physical, single, now, keysOnly)
    }

    companion object {
        const val NONE: Int = 0
        const val PRESS: Int = 1
        const val RELEASE: Int = 2
        const val ACTIVE: Int = 3
        const val BOOST: Int = 4
        private const val HELD: Int = 0
        private const val ZEROS: Int = 1
        private const val FAST_DIR: Int = 2
        private const val FAST_TIME: Int = 3

        @JvmStatic external fun update(
            s: LongArray,
            standard: Boolean,
            dir: Int,
            physical: Int,
            single: Boolean,
            now: Long,
            keysOnly: Boolean
        ): Int

        fun nextFallback(
            s: LongArray,
            standard: Boolean,
            dir: Int,
            physical: Int,
            single: Boolean,
            now: Long,
            keysOnly: Boolean
        ): Int {
            if (keysOnly) {
                if (s[HELD] == 0L || physical < 0) return NONE
                if (physical == 1) {
                    s[ZEROS] = 0
                    return ACTIVE
                }
                if (!standard && ++s[ZEROS] < 2) return NONE
                s[ZEROS] = 0
                s[HELD] = s[ZEROS]
                return RELEASE
            }
            val event = VolumeReader.eventFallback(standard, s[HELD] != 0L, single, dir, physical)
            if (event == VolumeReader.DOWN || event == VolumeReader.HOLD) {
                s[HELD] = 1
                s[ZEROS] = 0
                return if (event == VolumeReader.DOWN) PRESS else ACTIVE
            }
            if (event == VolumeReader.UP) {
                s[ZEROS] = 0
                s[HELD] = s[ZEROS]
                return RELEASE
            }
            if (event == VolumeReader.IGNORE) return NONE
            val threshold = if (event == VolumeReader.PULSE_220) 220 else 250
            val fast = dir.toLong() == s[FAST_DIR] && now - s[FAST_TIME] < threshold
            s[FAST_DIR] = dir.toLong()
            s[FAST_TIME] = now
            return if (fast) BOOST else NONE
        }
    }
}
