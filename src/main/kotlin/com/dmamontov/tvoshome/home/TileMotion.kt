package com.dmamontov.tvoshome

import java.util.Arrays
import java.util.Objects

/** A single pending classic-grid move. A second move can arrive before pre-draw,
 * so a guessed source position is always checked against the full key. */
class TileMotion(size: Int, private val from: Int, private val to: Int) {
    private val keys: Array<String?>
    private var data: IntArray
    private var count: Int = 0
    val point: IntArray = IntArray(2)

    init {
        keys = arrayOfNulls<String>(size)
        data = IntArray(size * 5)
    }

    fun remember(i: Int, key: String?) {
        keys[i] = key
        data[2 * i] = point[0]
        data[2 * i + 1] = point[1]
    }

    fun begin(size: Int) {
        count = size
        val length = 2 * keys.size + 3 * size
        if (length > data!!.size) data = Arrays.copyOf(data, length)
    }

    private fun slot(i: Int): Int {
        return 2 * keys.size + 3 * i
    }

    private fun source(i: Int, key: String): Int {
        var old = i
        if (i == to)
            old = from
        else if (from <= i && i < to)
            ++old
        else if (to < i && i <= from) --old
        if (old >= 0 && old < keys.size && keys[old] == key) return old
        // A reload, folder change, or another pending move replaced the expected row.
        for (j in keys.indices.reversed()) if (keys[j] == key) return j
        return -1
    }

    fun place(i: Int, key: String?) {
        val p = slot(i)
        data[p] = source(i, key!!)
        data[p + 1] = point[0]
        data[p + 2] = point[1]
    }

    fun finish(width: Int, height: Int) {
        if (!NativeCore.READY || !resolve0(data, keys.size, count, width, height))
            resolveFallback(data, keys.size, count, width, height)
    }

    fun mode(i: Int): Int {
        return data!![slot(i)]
    }
    fun dx(i: Int): Float {
        return data!![slot(i) + 1].toFloat()
    }
    fun dy(i: Int): Float {
        return data!![slot(i) + 2].toFloat()
    }

    companion object {
        const val STILL: Int = 0
        const val SLIDE: Int = 1
        const val SETTLE: Int = 2

        @JvmStatic external fun resolve0(data: IntArray?, previous: Int, count: Int, width: Int, height: Int): Boolean

        fun resolveFallback(data: IntArray?, previous: Int, count: Int, width: Int, height: Int) {
            var i = 0
            var p = previous * 2
            while (i < count) {
                val j = data!![p]
                val known = j >= 0 && j < previous
                val x = if (known) data[2 * j] - data[p + 1] else 0
                val y = if (known) data[2 * j + 1] - data[p + 2] else 0
                data[p] = if (x == 0 && y == 0)
                    STILL
                else if (Math.abs(y.toFloat()) > height / 2f && Math.abs(x.toFloat()) > width * 1.5f) SETTLE else SLIDE
                data[p + 1] = x
                data[p + 2] = y
                ++i
                p += 3
            }
        }
    }
}
