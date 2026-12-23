package com.dmamontov.tvoshome

import com.dmamontov.tvoshome.NuvioCloud.Companion.MIN_POSITION_MS
import com.dmamontov.tvoshome.NuvioCloud.Companion.WATCHED_FRACTION
import com.dmamontov.tvoshome.WatchCloud.Item
import org.json.JSONArray
import org.json.JSONObject
import java.util.ArrayList
import java.util.LinkedHashMap
/** Narrow cloud responses to the dock row without retaining a full library. */
class CloudRows(private val cache: Boolean) {
    private val items: MutableList<Item> = ArrayList<Item>(5)

    external fun items0(text: String?, source: Int, limit: Int, minimum: Long, completed: Double): Boolean

    private fun append(
        id: String,
        type: String?,
        video: String?,
        title: String?,
        poster: String?,
        season: Int,
        episode: Int,
        pos: Long,
        dur: Long,
        at: Long,
        next: Boolean
    ) {
        val it = Item()
        it.contentId = id
        it.type = if (type == null) "movie" else type
        it.videoId = if (video == null) id else video
        it.title = if (cache && title == null) "" else title
        it.poster = if (cache && poster == null) "" else poster
        it.season = season
        it.episode = episode
        it.position = pos
        it.duration = dur
        it.lastWatched = at
        it.upNext = next
        items.add(it)
    }

    /** On a hit, materialize only the requested names and posters. Keep a small
     * list of changed ids so later episodes see the latest edit immediately. */
    class Metadata(private val raw: String, private val ids: Array<out String?>) {
        private val pairs: Array<String?>
        private var all: JSONObject? = null
        private var edits: Array<String?>? = null
        private var editCount: Int = 0
        private var changed: Boolean = false

        init {
            pairs = arrayOfNulls<String>(ids.size * 2)
            if (!NativeCore.READY || !titles0(raw, ids, pairs, true)) open()
        }

        private fun open() {
            try {
                all = JSONObject(raw)
            } catch (invalid: Exception) {
                all = JSONObject()
            }
        }

        fun fill(index: Int, it: Item): Boolean {
            if (all == null) {
                if (pairs[2 * index] == null) return false
                it.title = pairs[2 * index]
                it.poster = pairs[2 * index + 1]
            } else {
                val m = all!!.optJSONObject(ids[index])
                if (m == null) return false
                it.title = m.optString("t", "")
                it.poster = m.optString("p", "")
            }
            return !it.title!!.isEmpty()
        }

        fun update(index: Int, it: Item) {
            val id = ids[index]
            if (all != null) {
                put(id!!, it.title, it.poster)
                return
            }
            // The native reader accepted at most 20 non-null requested ids.
            if (edits == null) edits = arrayOfNulls<String>(ids.size * 3)
            var slot = 0
            while (slot < editCount && id != edits!![3 * slot]) ++slot
            if (slot == editCount) ++editCount
            edits!![3 * slot] = id
            edits!![3 * slot + 1] = it.title
            edits!![3 * slot + 2] = it.poster
            for (i in ids.indices) {
                if (id != ids[i]) continue
                pairs[2 * i] = if (it.title == null) "" else it.title
                pairs[2 * i + 1] = if (it.poster == null) "" else it.poster
            }
        }

        private fun put(id: String, title: String?, poster: String?) {
            try {
                all!!.put(id, JSONObject().put("t", title).put("p", poster))
                changed = true
            } catch (ignored: Exception) {}
        }

        fun changes(): String? {
            if (edits != null) {
                val result = merge0(raw, edits, editCount)
                if (result != null) return result
                open()
                var i = 0
                while (i < editCount * 3) {
                    put(edits!![i]!!, edits!![i + 1], edits!![i + 2])
                    i += 3
                }
                edits = null
            }
            return if (changed) all!!.toString() else null
        }
    }

    companion object {
        const val PROGRESS: Int = 0
        const val CACHE: Int = 1
        const val STREMIO: Int = 2

        @JvmStatic external fun titles0(text: String, ids: Array<out String?>, pairs: Array<String?>, metadata: Boolean): Boolean

        @JvmStatic external fun merge0(text: String, edits: Array<out String?>?, count: Int): String?

        @JvmStatic external fun latest0(text: String, ids: Array<String?>): Int

        @Throws(Exception::class)
        fun progress(text: String, max: Int): List<Item> {
            if (NativeCore.READY) {
                val rows = CloudRows(false)
                if (rows.items0(text, PROGRESS, max, MIN_POSITION_MS, WATCHED_FRACTION)) return rows.items
            }
            return progressFallback(text, max)
        }

        @Throws(Exception::class)
        fun progressFallback(text: String, max: Int): List<Item> {
            val rows = JSONArray(text)
            // Rows arrive newest first; keep the newest episode per show.
            val latest = LinkedHashMap<String, Item>()
            for (i in 0 until rows.length()) {
                val o = rows.getJSONObject(i)
                val it = Item()
                it.contentId = o.optString("content_id", "")
                it.type = o.optString("content_type", "movie")
                it.videoId = o.optString("video_id", it.contentId)
                it.season = if (o.isNull("season")) -1 else o.optInt("season", -1)
                it.episode = if (o.isNull("episode")) -1 else o.optInt("episode", -1)
                it.position = o.optLong("position")
                it.duration = o.optLong("duration")
                it.lastWatched = o.optLong("last_watched")
                if ((
                    it.contentId!!.isEmpty() || it.duration <= 0 || it.position < MIN_POSITION_MS ||
                        it.fraction() >= WATCHED_FRACTION
                    )
                )
                    continue
                val prev = latest.get(it.contentId)
                if (prev == null || it.lastWatched > prev.lastWatched) latest.put(it.contentId!!, it)
            }
            var out: MutableList<Item> = ArrayList<Item>(latest.values)
            out.sortWith({ a, b -> java.lang.Long.compare(b.lastWatched, a.lastWatched) })
            if (out.size > max) out = ArrayList<Item>(out.subList(0, max))
            return out
        }

        fun cached(s: String?): List<Item>? {
            if (NativeCore.READY) {
                val rows = CloudRows(true)
                if (rows.items0(s!!, CACHE, 0, 0, 0.0)) return rows.items
            }
            return cachedFallback(s!!)
        }

        // Null routes the complete response, including session errors, to StremioCloud.
        fun stremio(text: String?, max: Int): List<Item>? {
            if (text == null || !NativeCore.READY) return null
            val rows = CloudRows(true)
            return if (rows.items0(text, STREMIO, max, 0, 0.0)) rows.items else null
        }

        fun latest(text: String?, limit: Int): JSONArray? {
            if (text == null || !NativeCore.READY || limit < 0 || limit > 60) return null
            val ids = arrayOfNulls<String>(limit)
            val count = latest0(text, ids)
            if (count < 0) return null
            val result = JSONArray()
            for (i in 0 until count) result.put(ids[i])
            return result
        }

        fun cachedFallback(s: String): List<Item>? {
            try {
                val a = JSONArray(s)
                val out = ArrayList<Item>(a.length())
                for (i in 0 until a.length()) {
                    val o = a.getJSONObject(i)
                    val it = Item()
                    it.contentId = o.getString("id")
                    it.type = o.optString("type", "movie")
                    it.videoId = o.optString("video", it.contentId)
                    it.title = o.optString("title", "")
                    it.poster = o.optString("poster", "")
                    it.season = o.optInt("s", -1)
                    it.episode = o.optInt("e", -1)
                    it.position = o.optLong("pos")
                    it.duration = o.optLong("dur")
                    it.lastWatched = o.optLong("at")
                    it.upNext = o.optBoolean("next", false)
                    out.add(it)
                }
                return out
            } catch (e: Exception) {
                return null
            }
        }

        // One (title, poster) pair per requested id. A null title means no match.
        fun library(text: String, ids: Array<out String?>): Array<String?> {
            val pairs = arrayOfNulls<String>(ids.size * 2)
            if (NativeCore.READY && titles0(text, ids, pairs, false)) return pairs
            try {
                val rows = JSONArray(text)
                for (i in 0 until rows.length()) {
                    val row = rows.getJSONObject(i)
                    val id = row.optString("content_id")
                    for (j in ids.indices) {
                        if (id != ids[j]) continue
                        pairs[j * 2] = row.optString("name", "")
                        pairs[j * 2 + 1] = if (row.isNull("poster")) "" else row.optString("poster", "")
                    }
                }
            } catch (ignored: Exception) {
                // Preserve the successfully read prefix of a partial library.
            }

            return pairs
        }
    }
}
