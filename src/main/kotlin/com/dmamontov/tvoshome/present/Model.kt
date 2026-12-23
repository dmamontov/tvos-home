// Ported to Kotlin and modified by dmamontov for tvOS Home.
package com.dmamontov.tvoshome.present

import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import java.util.ArrayList
import java.util.Collections
import java.util.HashSet
import java.util.Locale
import java.util.UUID

/**
 * Presentation data model, ported from pb-marketer-tv (Models.kt, JsonCodecs.kt, PlaylistRules.kt).
 * Wire format and validation are unchanged so existing behaviour is preserved.
 */
object Model {

    const val DEFAULT_IMAGE_DURATION_SEC: Int = 10
    const val DEFAULT_WEBPAGE_DURATION_SEC: Int = 20
    const val DEFAULT_VIDEO_DURATION_SEC: Int = 0
    const val DEFAULT_WEBPAGE_SCROLL_PAUSE_SEC: Int = 5
    const val DEFAULT_WEBPAGE_SCROLL_SPEED_PX_PER_SEC: Int = 40
    const val IMAGE: String = "image"
    const val VIDEO: String = "video"
    const val WEBPAGE: String = "webpage"
    const val CONTAIN: String = "contain"
    const val COVER: String = "cover"
    const val FILL: String = "fill"
    class Slide(var id: String) {

        var type: String? = null
        var durationSec: Int = 0
        var mediaId: String? = null
        var url: String? = null
        var fitMode: String = CONTAIN
        var muted: Boolean = true
        var loop: Boolean = false
        var webpageAutoScroll: Boolean = true
        var webpageScrollSpeedPxPerSec: Int = DEFAULT_WEBPAGE_SCROLL_SPEED_PX_PER_SEC
        var webpageScrollPauseSec: Int = DEFAULT_WEBPAGE_SCROLL_PAUSE_SEC
        var enabled: Boolean = true
        var order: Int = 0

        constructor() : this(UUID.randomUUID().toString()) {}

        @Throws(JSONException::class)
        fun toJson(): JSONObject {
            return JSONObject()
                .put("id", id)
                .put("type", type)
                .put("durationSec", durationSec)
                .put("mediaId", if (mediaId == null) JSONObject.NULL else mediaId)
                .put("url", if (url == null) JSONObject.NULL else url)
                .put("fitMode", fitMode)
                .put("muted", muted)
                .put("loop", loop)
                .put("webpageAutoScroll", webpageAutoScroll)
                .put("webpageScrollSpeedPxPerSec", webpageScrollSpeedPxPerSec)
                .put("webpageScrollPauseSec", webpageScrollPauseSec)
                .put("enabled", enabled)
                .put("order", order)
        }

        companion object {

            fun fromJson(json: JSONObject?, fallbackOrder: Int): Slide {
                val type = typeFromWire(json!!.optString("type"))
                if (type == null) throw IllegalArgumentException("Slide type is required")
                val defaultDuration = if (IMAGE == type)
                    DEFAULT_IMAGE_DURATION_SEC
                else if (VIDEO == type) DEFAULT_VIDEO_DURATION_SEC else DEFAULT_WEBPAGE_DURATION_SEC
                val id = json.optString("id")
                val s = if (id.trim({ it <= ' ' }).isEmpty()) Slide() else Slide(id)
                s.type = type
                s.durationSec = json.optInt("durationSec", defaultDuration)
                s.mediaId = optNullableString(json, "mediaId")
                s.url = optNullableString(json, "url")
                s.fitMode = fitFromWire(json.optString("fitMode"))
                s.muted = json.optBoolean("muted", true)
                s.loop = json.optBoolean("loop", false)
                s.webpageAutoScroll = json.optBoolean("webpageAutoScroll", true)
                s.webpageScrollSpeedPxPerSec = json.optInt("webpageScrollSpeedPxPerSec", DEFAULT_WEBPAGE_SCROLL_SPEED_PX_PER_SEC)
                s.webpageScrollPauseSec = json.optInt("webpageScrollPauseSec", DEFAULT_WEBPAGE_SCROLL_PAUSE_SEC)
                s.enabled = json.optBoolean("enabled", true)
                s.order = json.optInt("order", fallbackOrder)
                return s
            }
        }
    }

    class Media {
        var id: String? = null
        var fileName: String? = null
        var displayName: String? = null
        var mimeType: String? = null
        var sizeBytes: Long = 0
        var createdAt: Long = 0

        @Throws(JSONException::class)
        fun toJson(): JSONObject {
            return JSONObject()
                .put("id", id)
                .put("fileName", fileName)
                .put("displayName", displayName)
                .put("mimeType", mimeType)
                .put("sizeBytes", sizeBytes)
                .put("createdAt", createdAt)
        }

        /** "image", "video" or "" from MIME type, falling back to the extension. */
        fun kind(): String {
            if (mimeType != null && mimeType!!.startsWith("image/")) return IMAGE
            if (mimeType != null && mimeType!!.startsWith("video/")) return VIDEO
            val ext = extension(if (displayName != null) displayName else fileName)
            when (ext) {
                "jpg", "jpeg", "png", "gif", "webp" -> return IMAGE
                "mp4", "m4v", "webm", "mkv", "mov", "3gp", "3gpp", "avi" -> return VIDEO
                else -> return ""
            }
        }
    }

    class Playlist {
        var id: String? = null
        var name: String? = null
        var slides: List<Slide> = ArrayList<Slide>()
        var createdAt: Long = 0
        var updatedAt: Long = 0
        var active: Boolean = false

        @Throws(JSONException::class)
        fun toJson(): JSONObject {
            val a = JSONArray()
            for (s in orderedView(slides)) a.put(s.toJson())
            return JSONObject()
                .put("id", id)
                .put("name", name)
                .put("slides", a)
                .put("createdAt", createdAt)
                .put("updatedAt", updatedAt)
                .put("active", active)
        }
    }

    /** What the TV player is doing, for the browser's Now Playing bar. */
    class Status {
        var available: Boolean = true
        var state: String? = "idle"
        var playlistId: String? = null
        var playlistName: String? = null
        var slideId: String? = null
        var slideType: String? = null
        var mediaName: String? = null
        var url: String? = null
        var error: String? = null
        var slideIndex: Int = -1
        var slideCount: Int = 0

        fun copy(): Status {
            val s = Status()
            s.available = available
            s.state = state
            s.playlistId = playlistId
            s.playlistName = playlistName
            s.slideId = slideId
            s.slideType = slideType
            s.mediaName = mediaName
            s.url = url
            s.error = error
            s.slideIndex = slideIndex
            s.slideCount = slideCount
            return s
        }

        @Throws(JSONException::class)
        fun toJson(): JSONObject {
            return JSONObject()
                .put("available", available)
                .put("state", state)
                .put("playlistId", nul(playlistId))
                .put("playlistName", nul(playlistName))
                .put("slideId", nul(slideId))
                .put("slideIndex", slideIndex)
                .put("slideCount", slideCount)
                .put("slideType", nul(slideType))
                .put("mediaName", nul(mediaName))
                .put("url", nul(url))
                .put("error", nul(error))
        }
    }

    // ------------------------------------------------------------------ codecs

    fun slidesToJson(slides: List<Slide>): String? {
        if (slides.isEmpty()) return "[]"
        val ordered = orderedView(slides)
        val result = SlideCodec.write(ordered)
        return if (result != null) result else slidesFallback(ordered)
    }

    fun slidesFallback(ordered: List<Slide>): String {
        val a = JSONArray()
        try {
            for (s in ordered) a.put(s.toJson())
        } catch (e: JSONException) {
            throw IllegalStateException(e)
        }

        return a.toString()
    }

    fun slidesFromJson(value: String?): List<Slide>? {
        if (value == null || value.trim({ it <= ' ' }).isEmpty() || "[]" == value) return ArrayList<Slide>()
        var out: List<Slide>? = SlideCodec.read(value)
        if (out == null) out = readFallback(value)
        if (!ordered(out)) Collections.sort<Slide>(out, { a, b -> Integer.compare(a.order, b.order) })
        return out
    }

    fun readFallback(value: String?): List<Slide> {
        try {
            val a = JSONArray(value)
            val out = ArrayList<Slide>(a.length())
            for (i in 0 until a.length()) out.add(Slide.fromJson(a.getJSONObject(i), i))
            return out
        } catch (e: JSONException) {
            throw IllegalArgumentException(e)
        }
    }

    /** Body of PUT /api/playlist: {name, slides[]} with order re-indexed by position. */
    fun slidesFromRequest(json: JSONObject): List<Slide> {
        val a = json.optJSONArray("slides")
        if (a == null) return ArrayList<Slide>()
        val out = ArrayList<Slide>(a.length())
        for (i in 0 until a.length()) {
            val row = a.optJSONObject(i)
            val s = Slide.fromJson(if (row == null) JSONObject() else row, i)
            s.order = i
            out.add(s)
        }
        return out
    }

    // ------------------------------------------------------------------ rules

    // A request is local to a single HTTP worker. slidesFromRequest has already
    // assigned consecutive order values, so the validated list is ready to save.
    class PlaylistEdit(body: JSONObject) {
        val slides: List<Slide>
        val errors: List<String>

        init {
            slides = slidesFromRequest(body)
            errors = validate(Repo.PLAYLIST_NAME, slides)
        }
    }

    @JvmOverloads fun validate(name: String?, slides: List<Slide>, masks: IntArray? = SlideCodec.issues(slides)): List<String> {
        val errors = ArrayList<String>()
        val trimmed = if (name == null) "" else name.trim({ it <= ' ' })
        if (trimmed.isEmpty()) errors.add("Playlist name is required")
        if (trimmed.length > 80) errors.add("Playlist name must be 80 characters or less")
        val ids = if (masks == null && !slides.isEmpty()) HashSet<String>() else null
        for (i in slides.indices) {
            val issues = if (masks != null) masks[i] else issuesFallback(slides.get(i), ids)
            if (issues == 0) continue
            val label = "Slide " + (i + 1)
            if ((issues and 1) != 0) errors.add(label + " has a duplicate id")
            if ((issues and 2) != 0) errors.add(label + " duration must be between 1 second and 24 hours")
            if ((issues and 4) != 0) errors.add(label + " order must not be negative")
            if ((issues and 8) != 0) errors.add(label + " requires a media item")
            if ((issues and 16) != 0) errors.add(label + " webpage URL must start with http:// or https://")
            if ((issues and 32) != 0) errors.add(label + " webpage scroll speed must be between 5 and 1000 pixels per second")
            if ((issues and 64) != 0) errors.add(label + " webpage wait time must be between 0 and 300 seconds")
        }
        return errors
    }

    private fun issuesFallback(s: Slide, ids: MutableSet<String>?): Int {
        var mask = if (ids!!.add(s.id)) 0 else 1
        if (VIDEO != s.type && (s.durationSec < 1 || s.durationSec > 86400)) mask = mask or 2
        if (s.order < 0) mask = mask or 4
        if (IMAGE == s.type || VIDEO == s.type) {
            if (s.mediaId == null || s.mediaId!!.trim({ it <= ' ' }).isEmpty()) mask = mask or 8
        } else {
            val url = if (s.url == null) "" else s.url
            if (!url!!.startsWith("http://") && !url.startsWith("https://")) mask = mask or 16
            if (s.webpageScrollSpeedPxPerSec < 5 || s.webpageScrollSpeedPxPerSec > 1000) mask = mask or 32
            if (s.webpageScrollPauseSec < 0 || s.webpageScrollPauseSec > 300) mask = mask or 64
        }
        return mask
    }

    fun normalized(slides: List<Slide>): List<Slide> {
        val out = sortedByOrder(slides)
        for (i in out.indices) out.get(i).order = i
        return out
    }

    // ------------------------------------------------------------------ helpers

    private fun ordered(slides: List<Slide>?): Boolean {
        var last = Integer.MIN_VALUE
        for (slide in slides!!) {
            if (slide.order < last) return false
            last = slide.order
        }
        return true
    }

    /** Read-only iteration. The normal database order needs no second array. */
    fun orderedView(slides: List<Slide>): List<Slide> {
        return if (ordered(slides)) slides else sortedByOrder(slides)
    }

    // The player only retains enabled items. Reuse the private read snapshot
    // when every slide is enabled, which is the normal case.
    fun playable(slides: List<Slide>): List<Slide> {
        val ordered = orderedView(slides)
        var count = 0
        for (i in ordered.indices) if (ordered.get(i).enabled) ++count
        if (count == ordered.size) return ordered
        if (count == 0) return emptyList<Slide>()
        val enabled = ArrayList<Slide>(count)
        for (slide in ordered) if (slide.enabled) enabled.add(slide)
        return enabled
    }

    fun sortedByOrder(slides: List<Slide>): List<Slide> {
        val out = ArrayList<Slide>(slides)
        Collections.sort<Slide>(out, { a, b -> Integer.compare(a.order, b.order) })
        return out
    }

    fun typeFromWire(v: String?): String? {
        if (v == null) return null
        val t = v.trim({ it <= ' ' }).lowercase(Locale.US)
        return if (IMAGE == t || VIDEO == t || WEBPAGE == t) t else null
    }

    fun fitFromWire(v: String?): String {
        val t = if (v == null) "" else v.trim({ it <= ' ' }).lowercase(Locale.US)
        return if (COVER == t || FILL == t) t else CONTAIN
    }

    fun optNullableString(json: JSONObject?, name: String): String? {
        if (!json!!.has(name) || json.isNull(name)) return null
        val s = json.optString(name)
        return if (s.trim({ it <= ' ' }).isEmpty()) null else s
    }

    fun extension(name: String?): String {
        if (name == null) return ""
        val dot = name.lastIndexOf('.')
        return if (dot < 0) "" else name.substring(dot + 1).lowercase(Locale.US)
    }

    fun nul(o: Any?): Any? {
        return if (o == null) JSONObject.NULL else o
    }
}
