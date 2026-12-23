package com.dmamontov.tvoshome

import org.json.JSONArray

/** Search history lives in the selected profile. No query is retained in process-wide state. */
object QueryHistory {
    @JvmStatic external fun lengths0(raw: String?): Long

    @JvmStatic external fun prepend0(raw: String?, query: String): String?

    @JvmStatic
    fun read(raw: String?): MutableList<String> {
        if (raw == null || raw == "[]") return ArrayList()
        var lengths = if (NativeCore.READY) lengths0(raw) else -1L
        if (lengths == -1L) return readFallback(raw)
        val rows = ArrayList<String>(Search.MAX_RECENT)
        // Each byte is the UTF-16 length plus one. Entries are separated by ",".
        var start = 2
        while (lengths != 0L) {
            val end = start + (lengths and 255).toInt() - 1
            rows.add(raw.substring(start, end))
            start = end + 3
            lengths = lengths ushr 8
        }
        return rows
    }

    @JvmStatic
    fun readFallback(raw: String?): MutableList<String> {
        val rows = ArrayList<String>()
        if (raw != null) {
            try {
                val source = JSONArray(raw)
                for (i in 0 until source.length()) rows.add(source.getString(i))
            } catch (_: Exception) {
                // Keep the readable prefix of a legacy list.
            }
        }
        return rows
    }

    @JvmStatic
    fun prepend(raw: String?, query: String): String {
        if (NativeCore.READY) prepend0(raw, query)?.let { return it }
        return prependFallback(raw, query)
    }

    @JvmStatic
    fun prependFallback(raw: String?, query: String): String {
        val rows = readFallback(raw)
        for (i in rows.indices.reversed()) {
            if (rows[i].equals(query, ignoreCase = true)) rows.removeAt(i)
        }
        rows.add(0, query)
        val result = JSONArray()
        for (i in 0 until minOf(Search.MAX_RECENT, rows.size)) result.put(rows[i])
        return result.toString()
    }
}
