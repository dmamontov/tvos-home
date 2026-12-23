package com.dmamontov.tvoshome

import java.util.Collections
import java.util.Objects

/** One immutable binding per package. Items are private results of listForPackage.
 * Keep the original launch data, including provider aliases and exact positions. */
class WatchShelf(val pkg: String?, val appName: String?, private val items: List<Suggestions.Item>, minutesLeft: String?, resume: String?) {
    private val captions: Array<String?>
    val isEmpty: Boolean
        get() {
            return items.isEmpty()
        }

    init {
        captions = arrayOfNulls<String>(size)
        for (i in 0 until size) {
            val row = item(i)
            val info = row.overview
            val hasInfo = info != null && !info.isEmpty()
            if (row.remainingMin > 0) {
                val prefix = if (hasInfo && info != row.title) info else null
                captions[i] = WatchRules.caption(prefix, -1, -1, row.remainingMin.toLong(), minutesLeft)
            } else {
                captions[i] = if (hasInfo) info else resume
            }
        }
    }

    val size: Int get() {
        return Math.min(LIMIT, items.size)
    }
    fun item(i: Int): Suggestions.Item {
        return items.get(i)
    }
    fun subtitle(i: Int): String {
        return captions[i]!!
    }

    fun progress(i: Int): Float {
        val value = item(i).progress
        return if (value > 0) value else .08f
    }

    fun samePresentation(other: WatchShelf?): Boolean {
        if (other == this) return true
        if ((
            other == null || size != other.size || pkg != other.pkg ||
                appName != other.appName
            )
        )
            return false
        for (i in 0 until size) {
            val a = item(i)
            val b = other.item(i)
            if ((
                a.key != b.key || a.title != b.title ||
                    a.backdrop != b.backdrop ||
                    subtitle(i) != other.subtitle(i) ||
                    java.lang.Float.compare(progress(i), other.progress(i)) != 0
                )
            )
                return false
        }
        return true
    }

    companion object {
        const val LIMIT: Int = 5
        val EMPTY: WatchShelf = WatchShelf(null, null, emptyList<Suggestions.Item>(), null, null)

        // Package rows contain at most five names. Android supplies locale-neutral
        // case folding (including multi-character substitutions).
        fun addTitle(seen: Array<String?>, count: Int, title: String?): Boolean {
            if (title == null) return false
            val key = title.trim({ it <= ' ' }).lowercase(java.util.Locale.ROOT)
            if (key.isEmpty()) return false
            for (i in 0 until count) if (key == seen[i]) return false
            seen[count] = key
            return true
        }

        fun hasKey(rows: List<Suggestions.Item>, key: String?): Boolean {
            for (i in rows.indices) if (rows.get(i).key == key) return true
            return false
        }

        fun cloudSubtitle(item: WatchCloud.Item, minutesLeft: String?, upNext: String?, resume: String?): String? {
            val minutes = if (item.upNext) 0 else Math.max(0L, item.duration - item.position) / 60_000L
            val suffix = if (item.upNext) upNext else if (minutes > 0) minutesLeft else null
            if (item.episode < 0 && minutes == 0L) return if (suffix == null || suffix.isEmpty()) resume else suffix
            return WatchRules.caption(null, item.season, item.episode, minutes, suffix)
        }
    }
}
