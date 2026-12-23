package com.dmamontov.tvoshome

import com.dmamontov.tvoshome.Suggestions.Item
import com.dmamontov.tvoshome.Suggestions.Provider
import org.json.JSONArray
import org.json.JSONObject
import java.util.ArrayList
import java.util.LinkedHashMap

/** One refresh of the recommendation carousel. Only the three shuffled
 * positions per source read by ShelfCache.pick need full Android objects. */
class FeedRows(private val seed: Long) {
    private val sizes: IntArray = IntArray(MAX_SOURCES)
    private val pools: MutableList<List<Item?>> = ArrayList<List<Item?>>(MAX_SOURCES)
    private var pending: MutableList<Item?>? = null
    private var genres: Genres? = null
    private var kind: String? = null
    private var source: Int = 0
    private var providerId: Int = 0

    class Genres {
        val ids: IntArray
        val names: Array<String?>

        // Constructed by FeedRows_genres0 after the entire reply is valid.
        private constructor(ids: IntArray, names: Array<String?>) {
            this.ids = ids
            this.names = names
        }

        constructor(map: Map<Int, String>) {
            ids = IntArray(map.size)
            names = arrayOfNulls<String>(ids.size)
            var n = 0
            for (entry in map.entries) {
                ids[n] = entry.key
                names[n++] = Suggestions.displayGenre(entry.value)
            }
        }

        constructor(codes: Array<String>) {
            ids = IntArray(codes.size)
            names = arrayOfNulls<String>(codes.size)
            for (i in codes.indices) {
                val code = codes[i]
                ids[i] = (code[0].toInt() shl 16) or (code[1].toInt() shl 8) or code[2].toInt()
                names[i] = Suggestions.jwGenre(code)
            }
        }

        fun find(id: Int): String? {
            for (i in ids.indices) if (ids[i] == id) return names[i]
            return null
        }

        companion object {
            val EMPTY: Genres = Genres(IntArray(0), arrayOfNulls<String>(0))
        }
    }

    private object JustWatch {
        val GENRES: Genres = Genres(arrayOf<String>("act", "ani", "cmy", "crm", "doc", "drm", "fml", "fnt", "hst", "hrr", "msc", "trl", "rma", "scf", "spt", "war", "wsn", "rly"))
    }

    private external fun read0(
        json: String,
        source: Int,
        tv: Boolean,
        service: String,
        genreIds: IntArray?,
        sizes: IntArray,
        count: Int,
        seed: Long
    ): Int

    @Throws(Exception::class)
    fun add(json: String, source: Int, provider: Provider, kind: String, table: Genres?): Boolean {
        val index = pools.size
        var n = -1
        var pool: List<Item?>?
        if (NativeCore.READY && index < sizes.size && Suggestions.POOL == 20 && Suggestions.PER_SOURCE == 3) {
            this.kind = kind
            this.source = source
            providerId = provider.id
            genres = if (source == JUSTWATCH) JustWatch.GENRES else table
            pending = ArrayList<Item?>(Suggestions.POOL)
            try {
                n = read0(
                    json,
                    source,
                    "tv" == kind,
                    provider.jwTech,
                    if (genres == null) null else genres!!.ids,
                    sizes,
                    index,
                    seed
                )
                pool = pending
            } finally
            {
                pending = null
                genres = null
            }
        } else
            pool = null
        if (n < 0) {
            if (source == JUSTWATCH)
                pool = Suggestions.justWatchFallback(json, provider, kind)
            else if (source == CINEMETA)
                pool = Suggestions.cinemetaFallback(json, kind)
            else
                pool = Suggestions.tmdbFallback(json, provider, kind, table!!)
        } else {
            // Keep the full logical size so later permutations consume the
            // exact same random draws even with mixed native and Kotlin pools.
            val sparse = checkNotNull(pool) as MutableList<Item?>
            while (sparse.size < n) sparse.add(null)
        }
        if (index < sizes.size) sizes[index] = pool.size
        pools.add(pool)
        return n >= 0
    }

    // Native callback. Only this class and ShelfCache.pick see the sparse
    // pools, and pick replays the same permutation with the very same seed.
    private fun append(
        index: Int,
        id: Int,
        rating: Double,
        first: Int,
        second: Int,
        title: String?,
        overview: String?,
        image: String,
        logo: String?,
        year: String?,
        link: String?,
        genre1: String?,
        genre2: String?
    ) {
        val item = Item()
        item.id = id
        item.type = kind!!
        item.providerId = providerId
        item.title = if (title == null) "" else title
        item.overview = if (overview == null) "" else overview
        item.backdrop = if (source == JUSTWATCH) Suggestions.justWatchImage(image) else image
        item.logo = if (source == TMDB) null else if (logo == null) "" else logo
        item.year = if (year == null) "" else year
        item.link = if (link == null) "" else link
        item.rating = rating
        if (source == CINEMETA) {
            item.genres = if (genre1 == null) "" else if (genre2 == null) genre1 else genre1 + ", " + genre2
        } else {
            item.genres = if (first < 0)
                ""
            else if (second < 0)
                genres!!.names[first]
            else
                genres!!.names[first] + " · " + genres!!.names[second]
        }
        while (pending!!.size <= index) pending!!.add(null)
        pending!!.set(index, item)
    }

    fun pick(): List<Item> {
        return ShelfCache.pick(pools, seed)
    }

    companion object {
        const val JUSTWATCH: Int = 0
        const val CINEMETA: Int = 1
        const val TMDB: Int = 2
        private const val MAX_SOURCES: Int = 12

        @JvmStatic external fun genres0(json: String): Genres?

        @Throws(Exception::class)
        fun genres(json: String?): Genres? {
            if (NativeCore.READY) {
                val result = genres0(json!!)
                if (result != null) return result
            }
            val rows = JSONObject(json).getJSONArray("genres")
            val names = LinkedHashMap<Int, String>()
            for (i in 0 until rows.length()) {
                val row = rows.getJSONObject(i)
                names.put(row.getInt("id"), row.getString("name"))
            }
            return Genres(names)
        }

        @JvmStatic private external fun logo0(json: String): String?

        @Throws(Exception::class)
        fun logo(json: String): String? {
            val path = if (NativeCore.READY) logo0(json) else null
            return if (path == null) Suggestions.logoFallback(json) else path
        }
    }
}
