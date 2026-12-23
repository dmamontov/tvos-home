package com.dmamontov.tvoshome

/** History is shared with the input watcher, audio operations run on the main handler. */
class VolumeSequence {
    private val history: LongArray = longArrayOf(0, 0, 0, 0, 0, 999, 0)

    @Synchronized fun cancel() {
        history[DIR] = 0
    }

    @Synchronized fun active(now: Long) {
        history[ACTIVE] = now
    }

    @Synchronized fun stepped(now: Long) {
        history[LAST_STEP] = now
    }

    @Synchronized fun direction(): Int {
        return history[DIR].toInt()
    }

    @Synchronized fun change(source: Int, dir: Int, down: Boolean, repeat: Boolean, now: Long): Int {
        if (NativeCore.READY) {
            val result = transition(history, source, dir, down, repeat, now)
            if (result >= 0) return result
        }
        return changeFallback(history, source, dir, down, repeat, now)
    }

    companion object {
        const val STANDARD: Int = 1
        const val PROJECTOR: Int = 2
        const val LONG_PRESS: Int = 3
        const val TIMER: Int = 4
        const val DELAY: Int = 511
        const val CANCEL: Int = 512
        const val STEP: Int = 1024
        private const val DIR: Int = 0
        private const val PRESSED: Int = 1
        private const val ACTIVE: Int = 2
        private const val LAST_DIR: Int = 3
        private const val LAST_DOWN: Int = 4
        private const val PULSE: Int = 5
        private const val LAST_STEP: Int = 6

        @JvmStatic external fun transition(state: LongArray, source: Int, dir: Int, down: Boolean, repeat: Boolean, now: Long): Int

        fun changeFallback(s: LongArray, source: Int, dir: Int, down: Boolean, repeat: Boolean, now: Long): Int {
            if (source == TIMER) {
                if (now - Math.max(s[PRESSED], s[ACTIVE]) > 4500) s[DIR] = 0
                return if (s[DIR] == 0L) 0 else STEP or 85
            }
            if (source == LONG_PRESS) {
                if (dir == 0) return 0
                if (!down) {
                    s[DIR] = 0
                    return CANCEL
                }
                s[PRESSED] = now
                if (s[DIR] == dir.toLong()) return 0
                s[DIR] = dir.toLong()
                return CANCEL or STEP or 85
            }
            if (source == STANDARD) {
                if (repeat) return 0
                if (!down) {
                    if (dir == 0 || s[DIR] == dir.toLong()) s[DIR] = 0
                    return CANCEL
                }
                if (s[DIR] == dir.toLong()) return 0
                s[DIR] = dir.toLong()
                s[ACTIVE] = now
                s[PRESSED] = s[ACTIVE]
                return CANCEL or 320
            }
            if (!down) {
                if (s[PRESSED] > 0) s[PULSE] = Math.max(0L, now - s[PRESSED])
                if (dir != 0 && s[DIR] != dir.toLong()) return 0
                s[DIR] = 0
                return CANCEL
            }
            s[ACTIVE] = now
            if (s[DIR] != dir.toLong()) s[PRESSED] = now
            // Some projectors emit short down/up pulses during a single hold.
            if (repeat || (s[LAST_DIR] == dir.toLong() && s[PULSE] < 110 && now - s[LAST_DOWN] < 240)) {
                if (!repeat) s[LAST_DOWN] = now
                s[DIR] = dir.toLong()
                return CANCEL or 85 or (if (now - s[LAST_STEP] >= 70) STEP else 0)
            }
            s[LAST_DIR] = dir.toLong()
            s[LAST_DOWN] = now
            if (s[DIR] == dir.toLong()) return 0
            s[DIR] = dir.toLong()
            return CANCEL or 280
        }
    }
}
