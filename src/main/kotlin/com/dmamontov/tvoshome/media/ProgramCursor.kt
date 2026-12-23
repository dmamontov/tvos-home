package com.dmamontov.tvoshome

import android.database.Cursor
import com.dmamontov.tvoshome.MediaWatchService.Store.Channel
import com.dmamontov.tvoshome.MediaWatchService.Store.ProgramList
import com.dmamontov.tvoshome.MediaWatchService.Store.RawTvProgram

/** Reads one TV provider cursor. The caller owns iteration and close. */
class ProgramCursor(private val cursor: Cursor) {
    private val indices: IntArray = IntArray(COLUMNS.size)

    // Zero means unqueried, one means absent. A transient provider exception
    // leaves the lookup uncached, so subsequent rows can retry it.
    private fun column(key: Int): Int {
        if (indices[key] == 0) indices[key] = cursor.getColumnIndex(COLUMNS[key]) + 2
        return indices[key] - 2
    }

    private fun text(key: Int): String {
        try {
            val index = column(key)
            if (index >= 0 && !cursor.isNull(index)) {
                val value = cursor.getString(index)
                return if (value == null) "" else value.trim({ it <= ' ' })
            }
        } catch (ignored: RuntimeException) {}

        return ""
    }

    private fun number(key: Int, fallback: Long): Long {
        try {
            val index = column(key)
            if (index >= 0 && !cursor.isNull(index)) return cursor.getLong(index)
        } catch (ignored: RuntimeException) {}

        return fallback
    }

    private fun integer(key: Int, fallback: Int): Int {
        try {
            val index = column(key)
            if (index >= 0 && !cursor.isNull(index)) return cursor.getInt(index)
        } catch (ignored: RuntimeException) {}

        return fallback
    }

    fun visible(): Boolean {
        return integer(BROWSABLE, 1) != 0
    }
    fun packageName(): String {
        return text(PACKAGE)
    }
    fun channelId(): Long {
        return number(CHANNEL, -1L)
    }
    fun id(): Long {
        return number(ID, -1L)
    }
    fun channel(): Channel {
        return Channel(text(NAME), text(APP_LINK))
    }

    fun add(rows: ProgramList, pkg: String, channel: Channel?) {
        val pos = number(POSITION, -1L)
        val dur = number(DURATION, 0L)
        val id = number(ID, 0L)
        val source = if (channel == null) 0 else if (channel.priority) 2 else 3
        val metric = if (channel == null || pos > 0) number(ENGAGEMENT, 0L) else integer(WEIGHT, 0).toLong()
        val slot = rows.slot(source, pos, dur, metric, id)
        if (slot < 0) return

        var title = text(TITLE)
        var epTitle = text(EPISODE_TITLE)
        if (title.isEmpty()) {
            if (epTitle.isEmpty()) return
            title = epTitle
            epTitle = ""
        }
        val episode = text(EPISODE)
        val season = if (episode.isEmpty()) "" else text(SEASON)
        var detail = if (epTitle.equals(title, ignoreCase = true)) "" else epTitle
        if (episode.isEmpty() && detail.isEmpty()) {
            detail = text(DESCRIPTION)
            if (detail.isEmpty() || detail.equals(title, ignoreCase = true))
                detail = if (channel != null && !channel.name.equals(title, ignoreCase = true)) channel.name else ""
        }
        val sub = WatchRules.episodeLabel(season, episode, detail)
        var art = text(THUMBNAIL)
        if (art.isEmpty()) art = text(POSTER)
        if (art.isEmpty()) art = text(LOGO)
        var link = text(INTENT)
        if (link.isEmpty()) link = text(VIDEO)
        if (link.isEmpty() && channel != null) link = channel.link

        // Only validated, accepted rows may replace the last item. All fields
        // are overwritten, including both rank metrics on a bucket change.
        val r = rows.obtain()
        r.priorityBucket = slot and 3
        r.id = id
        r.engagementTs = if (r.priorityBucket <= 1) metric else 0
        r.weight = if (r.priorityBucket <= 1) 0 else metric.toInt()
        r.pkg = pkg
        r.title = title
        r.sub = sub
        r.art = art
        r.link = link
        r.pos = pos
        r.dur = dur
        rows.insert(slot.ushr(2), r)
    }

    companion object {
        private const val BROWSABLE: Int = 0
        private const val PACKAGE: Int = 1
        private const val CHANNEL: Int = 2
        private const val ID: Int = 3
        private const val NAME: Int = 4
        private const val APP_LINK: Int = 5
        private const val POSITION: Int = 6
        private const val DURATION: Int = 7
        private const val ENGAGEMENT: Int = 8
        private const val WEIGHT: Int = 9
        private const val TITLE: Int = 10
        private const val EPISODE_TITLE: Int = 11
        private const val EPISODE: Int = 12
        private const val SEASON: Int = 13
        private const val DESCRIPTION: Int = 14
        private const val THUMBNAIL: Int = 15
        private const val POSTER: Int = 16
        private const val LOGO: Int = 17
        private const val INTENT: Int = 18
        private const val VIDEO: Int = 19
        private val COLUMNS: Array<String> = arrayOf<String>("browsable", "package_name", "channel_id", "_id", "display_name", "app_link_intent_uri", "last_playback_position_millis", "duration_millis", "last_engagement_time_utc_millis", "weight", "title", "episode_title", "episode_display_number", "season_display_number", "short_description", "thumbnail_uri", "poster_art_uri", "logo_uri", "intent_uri", "preview_video_uri")
    }
}
