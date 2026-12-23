package com.dmamontov.tvoshome

/** Main-looper cache. The timeline contains only integers, never native object handles. */
class RecentFrames<T> // Runs on the owner thread immediately before the reference is removed.
// The callback can cancel work for the value, but must not reenter the cache.
@JvmOverloads constructor(private val onDrop: java.util.function.Consumer<T>? = null) {
    private val timeline: LongArray = LongArray(FIRST + LIMIT)
    private val keys: Array<String?> = arrayOfNulls<String>(LIMIT)
    private val values: Array<Any?> = arrayOfNulls<Any>(LIMIT)
    private var awaiting: String? = null

    val size: Int get() {
        return timeline[COUNT].toInt()
    }

    private fun value(i: Int): T {
        return values[i] as T
    }

    private fun find(pkg: String): Int {
        for (i in size - 1 downTo 0) if (keys[i] == pkg) return i
        return -1
    }

    fun forEachHot(visit: java.util.function.BiConsumer<String, T>) {
        val n = size
        for (i in Math.max(0, n - HOT) until n) visit.accept(keys[i]!!, value(i))
    }

    fun anyHot(match: java.util.function.Predicate<T>): Boolean {
        val n = size
        for (i in Math.max(0, n - HOT) until n) if (match.test(value(i))) return true
        return false
    }

    fun forEachCold(visit: java.util.function.BiConsumer<String, T>) {
        var i = 0
        val end = size - HOT
        while (i < end) {
            visit.accept(keys[i]!!, value(i))
            i++
        }
    }

    fun awaiting(request: Long): Boolean {
        return awaiting != null && timeline[PENDING] != 0L && timeline[GENERATION] == request
    }

    private fun update(op: Int, index: Int, request: Long, now: Long): Int {
        val n = size
        val drop = if (NativeCore.READY)
            change(timeline, op, index, request, now, LIFETIME)
        else
            changeFallback(timeline, op, index, request, now, LIFETIME)
        if (drop > 0) {
            val first = if (op == BEGIN || op == REMOVE) index else 0
            val kept = n - first - drop
            if (onDrop != null)
                for (i in first until first + drop) onDrop.accept(value(i))
            System.arraycopy(keys, first + drop, keys, first, kept)
            System.arraycopy(values, first + drop, values, first, kept)
            java.util.Arrays.fill(keys, n - drop, n, null)
            java.util.Arrays.fill(values, n - drop, n, null)
        }
        return drop
    }

    fun begin(pkg: String): Long {
        update(BEGIN, find(pkg), 0, 0)
        awaiting = pkg
        return timeline[GENERATION]
    }

    fun publish(request: Long, value: T?, now: Long): Boolean {
        if (value == null || awaiting == null || update(PUBLISH, -1, request, now) < 0) return false
        val last = size - 1
        keys[last] = awaiting!!
        values[last] = value
        awaiting = null
        return true
    }

    fun get(pkg: String, now: Long): T? {
        val index = find(pkg)
        return if (index >= 0 && timeline[FIRST + index] > now) value(index) else null
    }

    fun remove(pkg: String) {
        update(REMOVE, find(pkg), (if (pkg == awaiting) 1 else 0).toLong(), 0)
        if (timeline[PENDING] == 0L) awaiting = null
    }

    fun clear() {
        update(CLEAR, -1, 0, 0)
        awaiting = null
    }

    fun expire(now: Long): Long {
        update(EXPIRE, -1, 0, now)
        return if (size == 0) 0 else timeline[FIRST] - now
    }

    companion object {
        const val LIMIT: Int = 12
        const val HOT: Int = 2
        val LIFETIME: Long = 10 * 60_000L
        private const val COUNT: Int = 0
        private const val GENERATION: Int = 1
        private const val PENDING: Int = 2
        private const val FIRST: Int = 3
        private const val BEGIN: Int = 1
        private const val PUBLISH: Int = 2
        private const val REMOVE: Int = 3
        private const val EXPIRE: Int = 4
        private const val CLEAR: Int = 5

        // The policy returns the number of references to drop, or -1 for a late frame.
        @JvmStatic private external fun change(state: LongArray, operation: Int, index: Int, request: Long, now: Long, ttl: Long): Int

        fun changeFallback(state: LongArray, op: Int, index: Int, request: Long, now: Long, ttl: Long): Int {
            var n = state[COUNT].toInt()
            var first = 0
            var drop = 0
            if (op == BEGIN || op == REMOVE) {
                if (op == BEGIN) {
                    state[GENERATION]++
                    state[PENDING] = 1
                } else if (request != 0L) state[PENDING] = 0
                if (index >= 0) {
                    first = index
                    drop = 1
                }
            } else if (op == CLEAR) {
                state[PENDING] = 0
                drop = n
            } else {
                if (op == PUBLISH && (state[PENDING] == 0L || state[GENERATION] != request)) return -1
                while (drop < n && state[FIRST + drop] <= now) drop++
                if (op == PUBLISH && n - drop == LIMIT) drop++
            }
            if (drop > 0) {
                System.arraycopy(state, FIRST + first + drop, state, FIRST + first, n - first - drop)
                java.util.Arrays.fill(state, FIRST + n - drop, FIRST + n, 0)
                n -= drop
            }
            if (op == PUBLISH) {
                state[FIRST + n++] = now + ttl
                state[PENDING] = 0
            }
            state[COUNT] = n.toLong()
            return drop
        }
    }
}
