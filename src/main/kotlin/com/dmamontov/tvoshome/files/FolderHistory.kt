package com.dmamontov.tvoshome

import java.util.Arrays

/** Recently visited lists and their remote focus. Rows never contain Views or bitmaps. */
class FolderHistory<T : FolderHistory.Row> {
    private val saved: Array<Snapshot<*>?> = arrayOfNulls<Snapshot<*>>(LIMIT)
    private val sizes: IntArray = IntArray(LIMIT)
    private var count: Int = 0
    fun interface Row {
        fun key(): String
    }

    class Cursor(val key: String?, val position: Int, val top: Int) {
        fun resolve(rows: List<out Row>): Int {
            // Absolute paths are unique within a listing. A return to an
            // unchanged directory usually lands at the recorded index.
            if ((
                key != null && key.startsWith("/") && position >= 0 && position < rows.size &&
                    key == rows.get(position).key()
                )
            )
                return position
            if (key != null)
                for (i in rows.indices)
                    if (key == rows.get(i).key()) return i
            return Math.min(Math.max(0, position), rows.size - 1)
        }
    }

    class Snapshot<T>(val page: String, val rows: List<T>, val cursor: Cursor)

    private fun evict(incoming: Int): Int {
        if (count == 0) return 0
        if (NativeCore.READY) {
            val drop = evict0(sizes, count, incoming)
            if (drop >= 0) return drop
        }
        var total = incoming.toLong()
        for (i in 0 until count) total += sizes[i].toLong()
        var drop = 0
        while (drop < count && (count - drop >= LIMIT || total > 3000)) total -= sizes[drop++].toLong()
        return drop
    }

    private fun remove(first: Int, n: Int) {
        val tail = count - first - n
        if (tail > 0) {
            System.arraycopy(saved, first + n, saved, first, tail)
            System.arraycopy(sizes, first + n, sizes, first, tail)
        }
        Arrays.fill(saved, count - n, count, null)
        count -= n
    }

    fun remember(page: String, rows: List<T>, cursor: Cursor) {
        take(page)
        val drop = evict(rows.size)
        if (drop > 0) remove(0, drop)
        saved[count] = Snapshot<T>(page, rows, cursor)
        sizes[count++] = rows.size
    }

    fun take(page: String): Snapshot<T>? {
        for (i in count - 1 downTo 0) {
            val snapshot = saved[i] as Snapshot<T>
            if (page != snapshot.page) continue
            remove(i, 1)
            return snapshot
        }
        return null
    }

    fun clear() {
        Arrays.fill(saved, 0, count, null)
        count = 0
    }

    companion object {

        private const val LIMIT: Int = 16

        @JvmStatic private external fun evict0(sizes: IntArray, count: Int, incoming: Int): Int
    }
}
