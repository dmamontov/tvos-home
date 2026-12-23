package com.dmamontov.tvoshome

/** Data-only feed operations. Local times and unusual wire formats keep the platform parser. */
object ContentRules {
    const val LIBRARY: Int = 0
    const val WEATHER: Int = 1
    const val NEWS: Int = 2

    @JvmStatic private external fun time0(value: String, source: Int): Long

    @JvmStatic private external fun episode0(id: String, video: String): Long

    @JvmStatic private external fun key0(raw: String): String?

    @JvmStatic private external fun picture0(url: String?): String?

    @JvmStatic private external fun newest0(times: LongArray, rows: IntArray, count: Int, limit: Int): Boolean

    fun time(value: String, source: Int): Long {
        return if (NativeCore.READY) time0(value, source) else java.lang.Long.MIN_VALUE
    }

    fun episode(id: String, video: String?): Long {
        if (NativeCore.READY) {
            val result = episode0(id, video!!)
            if (result != java.lang.Long.MIN_VALUE) return result
        }
        if (video!!.isEmpty() || !video.startsWith(id + ":")) return -1
        val parts = video.substring(id.length + 1).split((":").toRegex()).dropLastWhile({ it.isEmpty() }).toTypedArray()
        if (parts.size < 1 || parts.size > 2) return -1
        try {
            val season = if (parts.size == 2) Integer.parseInt(parts[0]) else -1
            val episode = Integer.parseInt(parts[parts.size - 1])
            return (season.toLong() shl 32) or ((episode.toLong() and 0xffffffffL))
        } catch (invalid: NumberFormatException) {
            return -1
        }
    }

    fun iconKey(raw: String): String? {
        val key = if (NativeCore.READY) key0(raw) else null
        return if (key != null) key else raw.replace(("[^a-zA-Z0-9._-]").toRegex(), "_")
    }

    fun picture(url: String?): String? {
        return if (NativeCore.READY) picture0(url) else null
    }

    /** Stable descending selection, bounded even when the entire library is returned. */
    class Newest(length: Int, max: Int) {
        private val limit: Int
        private val rows: IntArray
        private val times: LongArray
        private var size: Int = 0
        init {
            limit = Math.max(0, Math.min(length, max))
            val capacity = Math.min(length, Math.max(128, limit + 1))
            rows = IntArray(capacity)
            times = LongArray(capacity)
        }

        fun add(row: Int, time: Long) {
            if (limit == 0) return
            if (size == rows.size) select()
            rows[size] = row
            times[size++] = time
        }

        fun select(): Int {
            val keep = Math.min(size, limit)
            if (size > 1 && !(NativeCore.READY && newest0(times, rows, size, keep))) {
                for (i in 1 until size) {
                    val row = rows[i]
                    val t = times[i]
                    var pos = i
                    while (pos > 0 && times[pos - 1] < t) --pos
                    if (pos == i) continue
                    System.arraycopy(times, pos, times, pos + 1, i - pos)
                    System.arraycopy(rows, pos, rows, pos + 1, i - pos)
                    times[pos] = t
                    rows[pos] = row
                }
            }
            size = keep
            return keep
        }

        fun row(i: Int): Int {
            return rows[i]
        }
        fun time(i: Int): Long {
            return times[i]
        }
        fun clear() {
            size = 0
        }
    }
}
