package com.dmamontov.tvoshome

import java.util.ArrayList
import java.util.Arrays
import java.util.LinkedHashMap

/** One scratch table per response, never shared across search workers. */
class OfferGroups {
    private var rows: CharArray? = null
    private var order: IntArray? = null

    // The caller owns the mutable list and may append a Stremio action.
    fun select(raw: MutableList<Search.Offer>): MutableList<Search.Offer> {
        val count = raw.size
        if (count < 2) return raw
        if (!NativeCore.READY || count > LIMIT) return selectFallback(raw)
        if (rows == null) rows = CharArray(256)
        var p = 0
        for (i in 0 until count) {
            val offer = raw.get(i)
            val key = key(offer)
            val n = key.length
            if (n > MAX_CHARS - p - 2) return selectFallback(raw)
            val end = p + 2 + n
            if (end > rows!!.size)
                rows = Arrays.copyOf(rows, Math.min(MAX_CHARS, Math.max(end, rows!!.size * 2)))
            rows!![p++] = n.toChar()
            rows!![p++] = (offer.rank() + (if (offer.installed()) 0 else 6)).toChar()
            key.toCharArray(rows!!, p, 0, n)
            p = end
        }
        if (order == null || order!!.size < count) order = IntArray(Math.max(16, count))
        val n = order0(rows, p, count, order)
        if (n < 0) return selectFallback(raw)
        if (n == count) {
            var i = 0
            while (i < n && order!![i] == i) ++i
            if (i == n) return raw
        }
        val out = ArrayList<Search.Offer>(n + 1)
        for (i in 0 until n) out.add(raw.get(order!![i]))
        return out
    }

    companion object {
        private const val LIMIT: Int = 128
        private const val MAX_CHARS: Int = 8192

        @JvmStatic external fun order0(data: CharArray?, length: Int, count: Int, order: IntArray?): Int

        private fun key(o: Search.Offer): String {
            return if (o.installed()) o.pkg!! else if (!o.getPkg.isEmpty()) o.getPkg else Search.norm(o.service)
        }

        fun selectFallback(raw: List<Search.Offer>): MutableList<Search.Offer> {
            val best = LinkedHashMap<String, Search.Offer>()
            for (o in raw) {
                val key = key(o)
                val cur = best.get(key)
                if (cur == null || o.rank() < cur.rank()) best.put(key, o)
            }
            val out = ArrayList<Search.Offer>(best.values)
            out.sortWith({ x, y ->
                if (x.installed() != y.installed())
                    (if (x.installed()) -1 else 1)
                else
                    Integer.compare(x.rank(), y.rank())
            })
            return out
        }
    }
}
