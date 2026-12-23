package com.dmamontov.tvoshome

/** Pure remote navigation shared by the scene and classic home screens. */
class HomeNavigation {
    // Reused on the UI thread. No View references escape a key event.
    private val output: IntArray = IntArray(3)

    fun index(): Int {
        return output[1]
    }
    fun column(): Int {
        return output[2]
    }

    fun next(
        zone: Int,
        key: Int,
        index: Int,
        count: Int,
        columns: Int,
        remembered: Int,
        shelf: Int,
        profile: Boolean,
        weather: Boolean
    ): Int {
        var columns = columns
        columns = Math.max(1, columns)
        if (NativeCore.READY) {
            navigate(output, zone, key, index, count, columns, remembered, shelf, profile, weather)
        } else {
            navigateFallback(output, zone, key, index, count, columns, remembered, shelf, profile, weather)
        }
        return output[0]
    }

    companion object {
        const val STAY: Int = 0
        const val PROFILE: Int = 1
        const val WEATHER: Int = 2
        const val CLOCK: Int = 3
        const val SHELF: Int = 4
        const val DOCK: Int = 5
        const val CLASSIC: Int = 6
        const val UP: Int = 19
        const val DOWN: Int = 20
        const val LEFT: Int = 21
        const val RIGHT: Int = 22
        val END_MOVE: Int = Integer.MAX_VALUE
        const val HOLD: Int = -1
        const val RESUME: Int = -2
        const val REMOVE: Int = -3

        @JvmStatic private external fun advanceDelay0(
            seconds: Int,
            count: Int,
            news: Boolean,
            shown: Boolean,
            resumed: Boolean,
            upNext: Boolean,
            focused: Boolean,
            idle: Boolean
        ): Long

        fun advanceDelay(
            seconds: Int,
            count: Int,
            news: Boolean,
            shown: Boolean,
            resumed: Boolean,
            upNext: Boolean,
            focused: Boolean,
            idle: Boolean
        ): Long {
            if (NativeCore.READY) return advanceDelay0(seconds, count, news, shown, resumed, upNext, focused, idle)
            if (seconds <= 0 || count < 2 || !shown || !resumed || upNext || (focused && !idle)) return 0
            return (if (news) Math.max(15, seconds) else seconds) * 1000L
        }

        @JvmStatic private external fun carousel0(
            index: Int,
            count: Int,
            direction: Int,
            user: Boolean,
            canRemove: Boolean,
            selected: Boolean
        ): Int

        fun carousel(index: Int, count: Int, direction: Int, user: Boolean, canRemove: Boolean, selected: Boolean): Int {
            if (NativeCore.READY) return carousel0(index, count, direction, user, canRemove, selected)
            if (index < 0 || index >= count || (direction != -1 && direction != 1)) return HOLD
            if (user && direction < 0 && selected) return RESUME
            if (user && direction > 0 && !selected && canRemove) return REMOVE
            return if (count < 2) HOLD else ((index.toLong() + direction.toLong() + count.toLong()) % count).toInt()
        }

        @JvmStatic external fun navigate(
            out: IntArray,
            zone: Int,
            key: Int,
            index: Int,
            count: Int,
            columns: Int,
            remembered: Int,
            shelf: Int,
            profile: Boolean,
            weather: Boolean
        )

        @JvmStatic private external fun delta(key: Int, columns: Int): Int
        val MOVE_SLOTS: Int = 1 + 3 * (TvGrid.MAX_DOCK_COLUMNS + 1)

        @JvmStatic private external fun replacements0(plan: IntArray?, from: Int, to: Int, count: Int, columns: Int): Int

        fun replacements(plan: IntArray?, from: Int, to: Int, count: Int, columns: Int): Int {
            if (NativeCore.READY) return replacements0(plan, from, to, count, columns)
            if ((
                plan == null || columns < 1 || columns > TvGrid.MAX_DOCK_COLUMNS ||
                    from < 0 || to < 0 || from >= count || to >= count || from == to
                )
            )
                return 0
            val first = Math.min(from, to)
            val n = Math.abs(from - to) + 1
            if (n > columns + 1 || plan.size < 1 + 3 * n) return 0
            plan[0] = first
            for (j in 0 until n) {
                val i = first + j
                plan[1 + 3 * j] = if (i == to) from else if (from < to) i + 1 else i - 1
                plan[2 + 3 * j] = i / columns
                plan[3 + 3 * j] = i % columns
            }
            return n
        }

        @JvmStatic private external fun neighbours0(out: IntArray, index: Int, count: Int, cols: Int, remembered: Int)

        // One call per focus change. Do not overwrite the result of next() while
        // the focus listener is running inside the same key event.
        fun neighbours(out: IntArray, index: Int, count: Int, cols: Int, remembered: Int) {
            if (NativeCore.READY) {
                neighbours0(out, index, count, cols, remembered)
                return
            }
            if (index < 0 || index >= count || cols < 1) {
                java.util.Arrays.fill(out, -1)
                return
            }
            val col = index % cols
            out[0] = if (col > 0) index - 1 else -1
            out[1] = if (col + 1 < cols && index + 1 < count) index + 1 else -1
            val up = if (index < cols) -1 else index - cols + (if (remembered < 0) 0 else remembered - col)
            out[2] = if (up >= 0 && up < count) up else -1
            out[3] = if (index / cols < (count - 1) / cols)
                (if (cols >= count - index) count - 1 else index + cols)
            else
                -1
        }

        fun move(key: Int, columns: Int): Int {
            val n = Math.max(1, columns)
            return if (NativeCore.READY) delta(key, n) else moveFallback(key, n)
        }

        fun moveFallback(key: Int, cols: Int): Int {
            when (key) {
                LEFT -> return -1
                RIGHT -> return 1
                UP -> return -cols
                DOWN -> return cols
                4, 23, 66, 111 -> return END_MOVE // Back, OK, Enter, Escape
                else -> return 0
            }
        }

        fun navigateFallback(
            out: IntArray,
            zone: Int,
            key: Int,
            i: Int,
            count: Int,
            cols: Int,
            remembered: Int,
            shelf: Int,
            profile: Boolean,
            weather: Boolean
        ) {
            out[0] = STAY
            out[1] = i
            out[2] = remembered
            if (zone == PROFILE || zone == WEATHER || zone == CLOCK) {
                if (key == RIGHT && zone != CLOCK) out[0] = if (zone == PROFILE && weather) WEATHER else CLOCK
                if (key == LEFT && zone != PROFILE) {
                    if (zone == CLOCK && weather)
                        out[0] = WEATHER
                    else if (profile) out[0] = PROFILE
                }
                if (key == DOWN) {
                    out[0] = if (shelf > 0) SHELF else DOCK
                    if (shelf > 0) out[1] = shelf - 1
                }
            } else if (zone == SHELF) {
                if (key == UP) out[0] = CLOCK
                if (key == DOWN) out[0] = DOCK // caller restores last dock focus
                if (key == LEFT && i > 0) {
                    out[0] = SHELF
                    out[1] = i - 1
                }
                if (key == RIGHT && i + 1 < shelf) {
                    out[0] = SHELF
                    out[1] = i + 1
                }
            } else if (zone == DOCK || zone == CLASSIC) {
                val classic = zone == CLASSIC
                if (key == LEFT || key == RIGHT) {
                    out[2] = -1
                    if (key == LEFT && i > 0 && (classic || i % cols != 0)) {
                        out[0] = DOCK
                        out[1] = i - 1
                    }
                    if (key == RIGHT && i + 1 < count && (classic || (i + 1) % cols != 0)) {
                        out[0] = DOCK
                        out[1] = i + 1
                    }
                } else if (key == UP) {
                    if (i < cols) {
                        out[0] = if (shelf > 0) SHELF else CLOCK
                        out[1] = 0
                    } else {
                        out[0] = DOCK
                        out[1] = if (!classic && remembered >= 0) (i / cols - 1) * cols + remembered else i - cols
                        out[2] = -1
                    }
                } else if (key == DOWN && i / cols < (count - 1) / cols) {
                    out[0] = DOCK
                    out[1] = Math.min(i + cols, count - 1)
                    out[2] = if (!classic && i + cols >= count) i % cols else -1
                }
            }
        }
    }
}
