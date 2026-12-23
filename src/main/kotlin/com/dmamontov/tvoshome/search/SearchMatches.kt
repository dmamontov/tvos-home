package com.dmamontov.tvoshome

import java.util.Arrays

/** Per-panel workspaces. Android owns Unicode case mapping and package resolution. */
class SearchMatches {
    private var ids: CharArray? = null
    private val positions: IntArray = IntArray(Search.MAX_TITLES)

    // Cinemeta supplies at most ten movies and ten shows. Preserve their order,
    // even when two entries in that same catalogue have the same identifier.
    fun compare(primary: List<Search.Title>?, extra: List<Search.Title>?): IntArray {
        val n = if (primary == null) 0 else primary.size
        val m = extra!!.size
        val out = if (m <= positions.size) positions else IntArray(m)
        if (n == 0) {
            Arrays.fill(out, 0, m, -1)
            return out
        }
        if (NativeCore.READY && n <= Search.MAX_TITLES && m <= Search.MAX_TITLES) {
            var length = pack(primary, 0)
            if (length >= 0) length = pack(extra, length)
            if (length >= 0 && NativeCore.titleMatches(ids!!, length, n, m, out)) return out
        }
        for (i in 0 until m) out[i] = index(primary, extra.get(i).imdb)
        return out
    }

    private fun pack(rows: List<Search.Title>?, at: Int): Int {
        var at = at
        if (ids == null) ids = CharArray(ID_UNITS)
        for (i in rows!!.indices) {
            val id = rows.get(i).imdb
            val size = id!!.length
            if (size >= ids!!.size - at) return -1
            ids!![at++] = size.toChar()
            id.toCharArray(ids!!, at, 0, size)
            at += size
        }
        return at
    }

    // Snapshot only strings on the main thread. Do not retain AppEntry or its
    // artwork. Normalise on the first unresolved offer, never on panel open.
    class Services(capacity: Int) {
        private val packages: Array<String?>
        private var names: Array<String?>? = null
        private var labels: String? = null
        private var count: Int = 0

        init {
            packages = arrayOfNulls<String>(capacity)
            names = arrayOfNulls<String>(capacity)
        }

        fun add(name: String?, pkg: String) {
            names!![count] = name
            packages[count++] = pkg
        }

        @Synchronized private fun labels(): String? {
            if (labels == null) {
                val b = StringBuilder()
                for (i in 0 until count) b.append(Search.norm(names!![i]!!)).append('\u0000')
                labels = b.toString()
                names = null
            }
            return labels
        }

        fun find(service: String): String {
            val key = Search.norm(service)
            if (key.length < 3 || count == 0) return ""
            val all = labels()
            var index = if (NativeCore.READY) NativeCore.serviceIndex(all, count, key) else -2
            if (index == -2) index = findFallback(all, key)
            return if (index < 0) "" else packages[index]!!
        }

        private fun findFallback(all: String?, key: String): Int {
            var exact = -1
            var first = -1
            var hit = -1
            var length = 0
            var i = 0
            var at = 0
            while (at < all!!.length) {
                val end = all.indexOf('\u0000', at)
                val n = end - at
                if (n >= 3 && key.regionMatches(0, all, at, Math.min(key.length, n))) {
                    if (n == key.length) exact = i
                    if (first < 0) {
                        first = at
                        length = n
                    }
                    if (n == length && all.regionMatches(first, all, at, n)) hit = i
                }
                at = end + 1
                ++i
            }
            return if (exact < 0) hit else exact
        }
    }

    companion object {
        private const val ID_UNITS: Int = 1024
        fun index(primary: List<Search.Title>?, id: String?): Int {
            if (primary != null && !id!!.isEmpty()) {
                for (i in primary.indices) if (id == primary.get(i).imdb) return i
            }
            return -1
        }
    }
}
