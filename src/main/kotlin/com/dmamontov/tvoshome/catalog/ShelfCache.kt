package com.dmamontov.tvoshome

import org.json.JSONArray
import java.io.File
import java.util.ArrayList
import java.util.Arrays
import java.util.Collections
import java.util.Objects
import java.util.Random

/** One snapshot for both immediate presentation and the refresh decision.
 * No process-wide references to titles, covers or a profile. */
class ShelfCache(val stale: Boolean) {
    val items: MutableList<Suggestions.Item> = ArrayList<Suggestions.Item>(16)

    external fun read0(text: String?): Boolean

    // Called once per row by src/main/cpp/jni/logic_jni.cpp. Match Item.fromJson defaults.
    private fun append(
        id: Int,
        provider: Int,
        published: Long,
        rating: Double,
        type: String?,
        title: String?,
        overview: String?,
        backdrop: String?,
        logo: String,
        year: String?,
        genres: String?,
        link: String?
    ) {
        val item = Suggestions.Item()
        item.id = id
        item.providerId = provider
        item.published = published
        item.rating = rating
        item.type = if (type == null) "" else type
        item.title = if (title == null) "" else title
        item.overview = if (overview == null) "" else overview
        item.backdrop = if (backdrop == null) "" else backdrop
        item.logo = logo
        item.year = if (year == null) "" else year
        item.genres = if (genres == null) "" else genres
        item.link = if (link == null) "" else link
        items.add(item)
    }

    companion object {
        const val RESUME_LIMIT: Int = 6
        fun read(file: File, maxAge: Long, now: Long): ShelfCache? {
            val modified = file.lastModified()
            if (modified == 0L && !file.exists()) return null
            try {
                return parse(CacheFiles.readPrivate(file), now - modified > maxAge)
            } catch (invalid: Exception) {
                return null
            }
        }

        @Throws(Exception::class)
        fun parse(text: String?, stale: Boolean): ShelfCache? {
            val result = ShelfCache(stale)
            if (!NativeCore.READY || !result.read0(text!!)) {
                // Reject the whole native result, including any valid prefix.
                result.items.clear()
                val rows = JSONArray(text)
                for (i in 0 until rows.length()) {
                    result.items.add(Suggestions.Item.fromJson(rows.getJSONObject(i)))
                }
            }
            return if (result.items.isEmpty()) null else result
        }

        @JvmStatic external fun trends0(text: String?): Array<String>?
        private val EMPTY = emptyArray<String>()

        fun readTrends(file: File): Array<String> {
            if (!file.isFile()) return EMPTY
            try {
                val json = CacheFiles.readPrivate(file)
                if (NativeCore.READY) {
                    val result = trends0(json)
                    if (result != null) return result
                }
                val cache = parse(json, false)
                return if (cache == null) EMPTY else trends(cache.items)
            } catch (invalid: Exception) {
                return EMPTY
            }
        }

        // A resume title suppresses a later recommendation of the same name.
        // News is skipped before deduplication. Use the original String instances
        // for the chips, without retaining the full items or their launch data.
        fun trends(rows: List<Suggestions.Item>?): Array<String> {
            val size = rows!!.size
            if (size == 0) return EMPTY
            if (size > 64) {
                // A nonstandard disk cache can be much larger than the shelf.
                val seen = java.util.HashSet<String>()
                val selected = ArrayList<String>(10)
                for (row in rows) {
                    if ((
                        "news" == row.type || row.title.isNullOrEmpty() ||
                            !seen.add(row.title!!) || !row.pkg!!.isEmpty()
                        )
                    )
                        continue
                    selected.add(row.title!!)
                    if (selected.size == 10) break
                }
                return selected.toArray<String>(EMPTY)
            }
            val names = arrayOfNulls<String>(size)
            for (i in 0 until size) {
                val row = rows.get(i)
                if ("news" != row.type && row.title != null && !row.title!!.isEmpty()) names[i] = row.title
            }
            val unique = CatalogOrder.extras(names, 0)
            var n = 0
            var i = 0
            while (i < size && n < 10) {
                if (unique!![i] && names[i] != null && rows.get(i).pkg!!.isEmpty()) names[n++] = names[i]
                ++i
            }
            return if (n == 0) EMPTY else (if (n == size) names else names.copyOf(n)).requireNoNulls()
        }

        @JvmStatic external fun candidates0(plan: IntArray?, count: Int, rounds: Int, seed: Long): Int

        /** The input lists are temporary pools owned by the current fetch. */
        fun pick(pools: List<List<Suggestions.Item?>>, seed: Long): List<Suggestions.Item> {
            val sources = pools.size
            val rounds = Suggestions.PER_SOURCE
            val out = ArrayList<Suggestions.Item>(Suggestions.MAX_ITEMS)
            if (sources == 0) return out
            val seen = arrayOfNulls<String>(Suggestions.MAX_ITEMS)
            if (NativeCore.READY && sources <= 12) {
                val plan = IntArray(sources * rounds)
                for (i in 0 until sources) plan[i] = pools.get(i).size
                val count = candidates0(plan, sources, rounds, seed)
                if (count >= 0) {
                    var i = 0
                    while (i < count && out.size < seen.size) {
                        val slot = plan[i]
                        addUnique(out, seen, pools.get(slot.ushr(16)).get(slot and 0xffff)!!)
                        ++i
                    }
                    return out
                }
            }
            val random = Random(seed)
            for (pool in pools) Collections.shuffle(pool, random)
            Collections.shuffle(pools, random)
            for (round in 0 until rounds) {
                for (pool in pools) {
                    if (out.size == seen.size) return out
                    if (round < pool.size) addUnique(out, seen, pool.get(round)!!)
                }
            }
            return out
        }

        private fun addUnique(out: MutableList<Suggestions.Item>, seen: Array<String?>, item: Suggestions.Item) {
            val key = item.title!!.lowercase()
            for (i in out.indices) if (key == seen[i]) return
            seen[out.size] = key
            out.add(item)
        }

        @JvmStatic external fun mix0(first: Int, second: Int, alternate: Boolean): Long

        fun position(rows: List<Suggestions.Item>?, title: String?): Int {
            // The existing carousel keeps the last matching title.
            if (title != null)
                for (i in rows!!.indices.reversed())
                    if (title == rows.get(i).title) return i
            return 0
        }

        fun sameArt(a: Suggestions.Item?, b: Suggestions.Item): Boolean {
            return (
                a != null && a.id == b.id && a.providerId == b.providerId &&
                    a.type == b.type && a.pkg == b.pkg &&
                    a.key == b.key && a.title == b.title &&
                    a.backdrop == b.backdrop && a.logo == b.logo
                )
        }

        // Only compare published rows, with no second collection of signatures.
        // Even identical progress can hide a fresh deep link or exact position.
        fun sameRows(previous: List<Suggestions.Item>?, next: List<Suggestions.Item>?): Boolean {
            if (previous!!.size != next!!.size) return false
            for (i in next.indices) {
                val a = previous.get(i)
                val b = next.get(i)
                if ((
                    !sameArt(a, b) || a.published != b.published || a.remainingMin != b.remainingMin ||
                        java.lang.Float.compare(a.progress, b.progress) != 0 || java.lang.Double.compare(a.rating, b.rating) != 0 ||
                        a.link != b.link || a.overview != b.overview ||
                        a.year != b.year || a.genres != b.genres
                    )
                )
                    return false
            }
            return true
        }

        /** The first 24 entries go to the home carousel and its search suggestions. */
        fun mix(base: List<Suggestions.Item>?, resume: List<Suggestions.Item>): List<Suggestions.Item>? {
            return combine(resume, if (base == null) emptyList<Suggestions.Item>() else base, false)
        }

        // Caller-owned snapshots. A single complete source needs no second list.
        fun combine(a: List<Suggestions.Item>, b: List<Suggestions.Item>?, alternate: Boolean): List<Suggestions.Item>? {
            var first = a.size
            var second = b!!.size
            if (second == 0 && (alternate || first <= RESUME_LIMIT)) return a
            if (first == 0 && (alternate || second <= 24)) return b
            if (NativeCore.READY) {
                val plan = mix0(first, second, alternate)
                if (plan >= 0) {
                    val n = (plan.ushr(32)).toInt()
                    val items = ArrayList<Suggestions.Item>(n)
                    var i = 0
                    var x = 0
                    var y = 0
                    while (i < n) {
                        items.add(if (((plan.ushr(i)) and 1) != 0L) a.get(x++) else b.get(y++))
                        ++i
                    }
                    return items
                }
            }
            if (!alternate) {
                first = Math.min(RESUME_LIMIT, first)
                second = Math.min(24 - first, second)
            }
            val items = ArrayList<Suggestions.Item>(first + second)
            var x = 0
            var y = 0
            while (x < first || y < second) {
                if (x < first) items.add(a.get(x++))
                if (y < second && (alternate || x == first)) items.add(b.get(y++))
            }
            return items
        }
    }
}
