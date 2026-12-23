package com.dmamontov.tvoshome

/** Keep provider order for ties. Prefer an exact title and artwork to a bare suggestion. */
internal object CatalogRank {
    fun caption(title: String, year: String): String {
        if (year.isEmpty() || title.endsWith(year)) return title
        return title.removeSuffix(" ($year)") + " · " + year
    }

    fun select(found: List<AppCatalogs.Hit>, query: String): List<AppCatalogs.Hit> {
        if (found.size < 2) return found
        val count = found.size
        val q = Search.norm(query)
        val names = arrayOfNulls<String>(count)
        val rows = IntArray(count * 2)
        for (i in found.indices) {
            val item = found[i]
            val name = Search.norm(item.title).ifEmpty { item.title }
            names[i] = name
            var group = i
            for (j in 0 until i) {
                if (names[j] == name && found[j].year == item.year) {
                    group = j
                    break
                }
            }
            val match = when {
                name == q -> 0
                name.startsWith(q) -> 1
                else -> 2
            }
            rows[i] = (group shl 4) or (match * 2 + if (item.poster.isEmpty()) 1 else 0)
        }
        val size = if (NativeCore.READY) order0(rows, count, AppCatalogs.LIMIT) else -1
        val kept = if (size >= 0) size else fallback(rows, count, AppCatalogs.LIMIT)
        return List(kept) { found[rows[count + it]] }
    }

    @JvmStatic private external fun order0(rows: IntArray, count: Int, limit: Int): Int

    private fun fallback(rows: IntArray, count: Int, limit: Int): Int {
        var size = 0
        for (rank in 0..5) for (i in 0 until count) {
            if (rows[i] and 15 != rank) continue
            var seen = false
            for (j in 0 until size) if (rows[rows[count+j]] shr 4 == rows[i] shr 4) seen = true
            if (!seen) rows[count + size++] = i
            if (size == limit) return size
        }
        return size
    }
}
