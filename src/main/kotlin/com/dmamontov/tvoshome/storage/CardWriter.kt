package com.dmamontov.tvoshome

import org.json.JSONArray
import org.json.JSONObject
import java.nio.charset.StandardCharsets

/** Encode a whole refresh before opening the file or changing preferences. */
object CardWriter {

    @JvmStatic external fun shelf0(values: LongArray, fields: Array<String?>): ByteArray?

    @JvmStatic external fun cloud0(values: LongArray?, fields: Array<String?>?): String?

    @Throws(Exception::class)
    fun shelf(items: List<Suggestions.Item>?): ByteArray? {
        if (NativeCore.READY && items!!.size <= 64) {
            val values = LongArray(items.size * 3)
            val fields = arrayOfNulls<String>(items.size * 9)
            var p = 0
            var f = 0
            for (it in items) {
                values[p++] = it.id.toLong()
                values[p++] = it.providerId.toLong()
                values[p++] = it.published
                fields[f++] = it.type
                fields[f++] = it.title
                fields[f++] = it.overview
                fields[f++] = it.backdrop
                fields[f++] = it.logo
                fields[f++] = it.year
                fields[f++] = it.genres
                // Keep the platform's rounding and negative zero conventions.
                fields[f++] = if (java.lang.Double.doubleToRawLongBits(it.rating) == 0L) "0" else JSONObject.numberToString(it.rating)
                fields[f++] = it.link
            }
            val result = shelf0(values, fields)
            if (result != null) return result
        }
        return shelfFallback(items!!)
    }

    @Throws(Exception::class)
    fun shelfFallback(items: List<Suggestions.Item>): ByteArray {
        val rows = JSONArray()
        for (it in items) rows.put(it.toJson())
        return rows.toString().toByteArray(StandardCharsets.UTF_8)
    }

    @Throws(Exception::class)
    fun cloud(items: List<WatchCloud.Item>): String? {
        if (NativeCore.READY && items.size <= 64) {
            val values = LongArray(items.size * 6)
            val fields = arrayOfNulls<String>(items.size * 5)
            var p = 0
            var f = 0
            for (it in items) {
                values[p++] = it.season.toLong()
                values[p++] = it.episode.toLong()
                values[p++] = it.position
                values[p++] = it.duration
                values[p++] = it.lastWatched
                values[p++] = (if (it.upNext) 1 else 0).toLong()
                fields[f++] = it.contentId
                fields[f++] = it.type
                fields[f++] = it.videoId
                fields[f++] = it.title
                fields[f++] = it.poster
            }
            val result = cloud0(values, fields)
            if (result != null) return result
        }
        return cloudFallback(items)
    }

    @Throws(Exception::class)
    fun cloudFallback(items: List<WatchCloud.Item>): String {
        val rows = JSONArray()
        for (it in items) {
            rows.put(
                JSONObject().put("id", it.contentId).put("type", it.type).put("video", it.videoId)
                    .put("title", it.title).put("poster", it.poster).put("s", it.season).put("e", it.episode)
                    .put("pos", it.position).put("dur", it.duration).put("at", it.lastWatched)
                    .put("next", it.upNext)
            )
        }
        return rows.toString()
    }
}
