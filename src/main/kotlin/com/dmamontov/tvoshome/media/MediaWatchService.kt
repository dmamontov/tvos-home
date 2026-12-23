// Ported to Kotlin and modified by dmamontov for tvOS Home.
package com.dmamontov.tvoshome

import android.content.ComponentName
import android.content.Context
import android.graphics.Bitmap
import android.media.MediaMetadata
import android.media.session.MediaController
import android.media.session.MediaSession
import android.media.session.MediaSessionManager
import android.media.session.PlaybackState
import android.os.SystemClock
import android.service.notification.NotificationListenerService
import android.util.ArrayMap
import java.io.File
import java.io.FileOutputStream
import java.io.OutputStream
import java.util.ArrayList
import java.util.HashMap

/**
 * Builds the Continue Watching list. Android's own Watch Next list is reserved for system
 * home apps, so instead this listens to the media sessions apps publish while they play (title,
 * artwork, position) and remembers the latest per title. Requires notification-listener access:
 *   adb shell cmd notification allow_listener com.dmamontov.tvoshome/com.dmamontov.tvoshome.MediaWatchService
 */
class MediaWatchService : NotificationListenerService() {

    private class ListenerId(c: Context) {
        val component: ComponentName
        val full: String
        val shortName: String

        init {
            component = ComponentName(c, MediaWatchService::class.java)
            full = component.flattenToString()
            shortName = component.flattenToShortString()
        }
    }

    private class SessionObserver(val controller: MediaController) : MediaController.Callback() {
        private var playback = PlaybackState.STATE_NONE
        var indicator = HomePlan.RESIDENT
            private set

        // Position-only updates must not refresh all the tiles. Reuse playback
        // snapshots already obtained for Continue Watching, never query on draw.
        fun updateIndicator(state: PlaybackState?): Boolean {
            val value = state?.state ?: PlaybackState.STATE_NONE
            if (playback == value) return false
            playback = value
            val next = HomePlan.indicator(0, value)
            if (next == indicator) return false
            indicator = next
            return true
        }

        public override fun onMetadataChanged(m: MediaMetadata?) {
            if (tracked.get(controller.getSessionToken()) != this) return
            Store.record(
                trackedAppCtx,
                controller.getPackageName(),
                m,
                controller.getPlaybackState(),
                controller.getQueueTitle()
            )
        }

        public override fun onPlaybackStateChanged(state: PlaybackState?) {
            if (tracked.get(controller.getSessionToken()) != this) return
            if (updateIndicator(state)) onIndicatorsChanged(indicator == HomePlan.RESIDENT)
            Store.record(
                trackedAppCtx,
                controller.getPackageName(),
                controller.getMetadata(),
                state,
                controller.getQueueTitle()
            )
        }

        public override fun onSessionDestroyed() {
            if (tracked.remove(controller.getSessionToken(), this)) {
                detach()
                onIndicatorsChanged(true)
            }
        }

        fun detach() {
            try {
                controller.unregisterCallback(this)
            } catch (ignored: RuntimeException) {}
        }
    }

    public override fun onListenerConnected() {
        instance = this
        trackedAppCtx = getApplicationContext()
        try {
            observeSessions(trackedAppCtx)
        } catch (e: RuntimeException) {
            android.util.Log.w("tvOSHome", "media sessions: " + e)
        }
    }

    public override fun onListenerDisconnected() {
        disconnect()
    }

    public override fun onDestroy() {
        disconnect()
        super.onDestroy()
    }

    private fun disconnect() {
        if (instance !== this) return
        instance = null
        stopObserving()
        // A low-RAM TV can unbind the service while the app still has
        // session access. Resume via the same application-owned fallback.
        if (granted(trackedAppCtx)) ensureSessionTracking(trackedAppCtx)
    }

    public override fun onNotificationPosted(sbn: android.service.notification.StatusBarNotification?) {
        if (sbn != null) {
            pollActiveSessionsAsync(this)
        }
    }

    /** The Continue Watching list on disk (files/continue.json + artwork in files/cw/). */
    object Store {
        val MAX: Int = WatchRules.MAX

        // Accessed only in the synchronized record method.
        private val playback: LongArray = LongArray(2)
        private val artwork: PlaybackArt = PlaybackArt()

        private val TITLE_KEYS: Array<String> = arrayOf<String>(MediaMetadata.METADATA_KEY_DISPLAY_TITLE, MediaMetadata.METADATA_KEY_TITLE, MediaMetadata.METADATA_KEY_ALBUM, MediaMetadata.METADATA_KEY_DISPLAY_SUBTITLE, MediaMetadata.METADATA_KEY_ARTIST, MediaMetadata.METADATA_KEY_WRITER)
        private val SUB_KEYS: Array<String> = arrayOf<String>(MediaMetadata.METADATA_KEY_DISPLAY_SUBTITLE, MediaMetadata.METADATA_KEY_ARTIST, MediaMetadata.METADATA_KEY_ALBUM, MediaMetadata.METADATA_KEY_DISPLAY_DESCRIPTION)
        private val ART_KEYS: Array<String> = arrayOf<String>(MediaMetadata.METADATA_KEY_ART_URI, MediaMetadata.METADATA_KEY_ALBUM_ART_URI, MediaMetadata.METADATA_KEY_DISPLAY_ICON_URI)

        // Playback callbacks may repeat while a search is pending. Keep each search
        // bound to its original profile even if the viewer switches in the meantime.
        private val resolving: MutableSet<String> = java.util.HashSet<String>()

        fun file(c: Context?): File {
            return File(c!!.getFilesDir(), Profiles.selection(c).history)
        }

        private fun text(m: MediaMetadata?, key: String): String {
            val s = m!!.getText(key)
            return if (s == null) "" else s.toString()
        }

        private fun text(m: MediaMetadata?, keys: Array<String>): String {
            for (k in keys) {
                val s = m!!.getText(k)
                if (s != null && s.length > 0) return s.toString()
            }
            return ""
        }

        @Synchronized fun record(c: Context, pkg: String, m: MediaMetadata, s: PlaybackState) {
            record(c, pkg, m, s, null)
        }

        @Synchronized fun record(c: Context?, pkg: String?, m: MediaMetadata?, s: PlaybackState?, queueTitle: CharSequence?) {
            if (pkg == null || pkg == c!!.getPackageName()) return
            var title = ""
            var sub = ""
            var dur = 0L
            if (m != null) {
                title = text(m, TITLE_KEYS)
                sub = text(m, SUB_KEYS)
                if (sub == title) sub = ""
                dur = m.getLong(MediaMetadata.METADATA_KEY_DURATION)
            }
            if (title.isEmpty() && queueTitle != null && queueTitle.length > 0) {
                title = queueTitle.toString().trim({ it <= ' ' })
            }
            if (title.isEmpty()) return
            var pos: Long = -1
            var elapsed: Long = 0
            var speed = 0f
            var state = PlaybackState.STATE_NONE
            if (s != null) {
                state = s.getState()
                pos = s.getPosition()
                if (state == PlaybackState.STATE_PLAYING && s.getLastPositionUpdateTime() > 0) {
                    elapsed = SystemClock.elapsedRealtime() - s.getLastPositionUpdateTime()
                    speed = s.getPlaybackSpeed()
                }
            }
            val key = pkg + "|" + title
            val profile = Profiles.selection(c)
            val history = File(c.getFilesDir(), profile.history)
            unmarkDismissed(c, profile.dismissed, key)
            val old = WatchHistory.read(history, key, null, 0)
            val prev = old.previous()
            val prevPos = if (prev == null) -1L else prev.pos
            val prevDur = if (prev == null) 0L else prev.dur
            if (WatchRules.session(playback, prevPos, prevDur, pos, dur, state, elapsed, speed)) {
                // Finished sessions can report the same position for several
                // polls. Once removed, leave the other history entries alone.
                if (prev != null) old.replace(null)
                return
            }
            pos = playback[0]
            dur = playback[1]
            if (prev != null && sub.isEmpty()) sub = prev.sub!!
            try {
                var art = if (prev != null) prev.art else ""
                val youtube = isYouTubePkg(pkg)
                var artUri = ""
                var bmp: Bitmap? = if (m != null) m.getBitmap(MediaMetadata.METADATA_KEY_ART) else null
                if (bmp == null && m != null) bmp = m.getBitmap(MediaMetadata.METADATA_KEY_ALBUM_ART)
                if (bmp == null && m != null) bmp = m.getBitmap(MediaMetadata.METADATA_KEY_DISPLAY_ICON)
                if (bmp != null && bmp.getWidth() >= 64) {
                    val dir = File(c.getFilesDir(), "cw")
                    dir.mkdirs()
                    val f = File(dir, Integer.toHexString(key.hashCode()) + ".jpg")
                    artwork.save(bmp, f)
                    art = f.getAbsolutePath()
                }
                if (m != null && (youtube || art!!.isEmpty())) {
                    artUri = text(m, ART_KEYS)
                    if ((
                        art!!.isEmpty() && (
                            (
                                artUri.startsWith("http") || artUri.startsWith("content://") ||
                                    artUri.startsWith("android.resource://")
                                )
                            )
                        )
                    )
                        art = artUri
                }
                var link = if (prev != null) prev.link else ""
                val metaUri = if (m != null) text(m, MediaMetadata.METADATA_KEY_MEDIA_URI) else ""
                if (metaUri.startsWith("http") || metaUri.startsWith("vnd.youtube") || metaUri.contains("://")) {
                    link = metaUri
                }
                if (youtube) {
                    var ytId = extractYouTubeVideoId(metaUri)
                    if (ytId.isEmpty()) ytId = extractYouTubeVideoId(artUri)
                    if (ytId.isEmpty() && m != null) ytId = extractYouTubeVideoId(text(m, MediaMetadata.METADATA_KEY_MEDIA_ID))
                    if (!ytId.isEmpty()) {
                        link = "https://www.youtube.com/watch?v=" + ytId
                    }
                }
                old.record(key, pkg, title, sub, art, pos, dur, System.currentTimeMillis(), link)

                if (youtube && link!!.isEmpty()) resolveLink(history, key, title, sub)
            } catch (ignored: Exception) {}
        }

        private fun resolveLink(history: File, key: String, title: String, sub: String) {
            val request = history.getName() + "|" + key + "|" + sub
            if (!resolving.add(request)) return // record() holds the Store lock
            Thread({
                try {
                    val id = searchYouTubeVideoId(title, sub)
                    if (!id.isEmpty()) updateLinkForKey(history, key, "https://www.youtube.com/watch?v=" + id)
                } finally
                {
                    synchronized(Store) {
                        resolving.remove(request)
                    }
                }
            }, "yt-cw-resolve").start()
        }

        @Synchronized private fun updateLinkForKey(history: File, key: String?, link: String?) {
            if (key == null || link == null || link.isEmpty()) return
            WatchHistory.read(history, key, null, 0).updateLink(link)
        }

        @Synchronized private fun current(
            c: Context?,
            profile: Profiles.Selection?,
            pkg: String?,
            batch: WatchHistory.Batch?
        ): WatchHistory {
            val history = File(c!!.getFilesDir(), profile!!.history)
            val cutoff = System.currentTimeMillis() - WatchRules.EXPIRE_MS
            val rows = if (batch == null)
                WatchHistory.read(history, null, pkg, cutoff)
            else
                batch.read(history, pkg, cutoff)
            rows.prune()
            return rows
        }

        @Synchronized fun remove(c: Context, key: String) {
            markDismissed(c, key)
            val history = file(c)
            WatchHistory.read(history, key, null, 0).replace(null)
        }

        private fun getDismissedKeys(c: Context?, profile: Profiles.Selection?): Set<String> {
            if (c == null) return emptySet<String>()
            try {
                // Callers only use contains(). Writers copy the previous set before editing.
                return c.getSharedPreferences("cw_dismissed", Context.MODE_PRIVATE)
                    .getStringSet(profile!!.dismissed, emptySet<String>())!!
            } catch (t: Throwable) {
                return emptySet<String>()
            }
        }

        private fun markDismissed(c: Context?, key: String?) {
            if (c == null || key == null || key.isEmpty()) return
            try {
                val dismissed = Profiles.selection(c).dismissed
                val sp = c.getSharedPreferences("cw_dismissed", Context.MODE_PRIVATE)
                val orig = sp.getStringSet(dismissed, emptySet<String>())
                if (!orig!!.contains(key)) {
                    val cur = java.util.HashSet<String>(orig)
                    cur.add(key)
                    sp.edit().putStringSet(dismissed, cur).apply()
                }
            } catch (ignored: Throwable) {}
        }

        private fun unmarkDismissed(c: Context?, dismissed: String, key: String?) {
            if (c == null || key == null || key.isEmpty()) return
            try {
                val sp = c.getSharedPreferences("cw_dismissed", Context.MODE_PRIVATE)
                val orig = sp.getStringSet(dismissed, null)
                if (orig != null && orig.contains(key)) {
                    val cur = java.util.HashSet<String>(orig)
                    cur.remove(key)
                    sp.edit().putStringSet(dismissed, cur).apply()
                }
            } catch (ignored: Throwable) {}
        }

        @Synchronized fun clear(c: Context) {
            WatchHistory.changed()
            try {
                FileOutputStream(file(c)).use({ os -> os.write(byteArrayOf('['.toByte(), ']'.toByte())) })
            } catch (ignored: Exception) {}
        }

        @JvmOverloads fun list(c: Context, limit: Int = MAX): List<Suggestions.Item> {
            var limit = limit
            limit = Math.max(0, Math.min(MAX, limit))
            val profile = Profiles.selection(c)
            val a = current(c, profile, null, null)
            val dismissed = getDismissedKeys(c, profile)
            val out = ArrayList<Suggestions.Item>(limit)
            var i = 0
            while (i < a.size && out.size < limit) {
                val row = a.visible(i)
                if (row == null || !Suggestions.installed(c, row.pkg)) {
                    i++
                    continue
                }
                if (dismissed.contains(row.key) || WatchShelf.hasKey(out, row.key)) {
                    i++
                    continue
                }
                out.add(row.item())
                i++
            }
            if (out.size >= limit) return out
            // Merge system Android TV Watch Next programs across installed apps
            appendPrograms(out, queryAllTvProviderWatchNext(c, 12), limit, dismissed, null)
            return out
        }

        /**
         * Returns Continue Watching / Watch Next / Preview Channel items specifically for {@code pkg}
         * (combining MediaSession history + Android TV Watch Next + Android TV App Preview rows).
         */
        fun listForPackage(
            c: Context?,
            profile: Profiles.Selection?,
            pkg: String?,
            batch: WatchHistory.Batch?,
            active: java.util.function.BooleanSupplier
        ): List<Suggestions.Item> {
            if (c == null || pkg == null || pkg.isEmpty()) return emptyList<Suggestions.Item>()
            val max = WatchShelf.LIMIT
            val a = current(c, profile, pkg, batch)
            val dismissed = getDismissedKeys(c, profile)
            val seenTitles = arrayOfNulls<String>(max)
            val out = ArrayList<Suggestions.Item>(max)

            // 1. Active/recent MediaSession items recorded for this package
            var i = 0
            while (i < a.size && out.size < max) {
                val row = a.visible(i)
                if (row == null) {
                    i++
                    continue
                }
                if (dismissed.contains(row.key) || !WatchShelf.addTitle(seenTitles, out.size, row.title)) {
                    i++
                    continue
                }
                val it = row.item()
                it.pkg = pkg
                out.add(it)
                i++
            }

            // 2. Android TV TvProvider (watch_next_programs + preview_programs for this package)
            if (out.size < max && active.getAsBoolean()) {
                val rows = queryTvProviderForPackage(c, pkg, max * 2, active)
                if (active.getAsBoolean()) appendPrograms(out, rows, max, dismissed, seenTitles)
            }
            return out
        }

        private fun setProgress(it: Suggestions.Item, pos: Long, duration: Long, includeZero: Boolean) {
            val packed = WatchRules.progress(pos, duration, includeZero)
            it.progress = java.lang.Float.intBitsToFloat(packed.toInt())
            it.remainingMin = (packed shr 32).toInt()
        }

        private fun packageCandidates(pkg: String?): List<String> {
            val alias = WatchRules.alternate(pkg)
            return if (alias == null) listOf<String>(pkg!!) else java.util.Arrays.asList<String>(pkg, alias)
        }

        class Channel(val name: String, val link: String) {
            val priority: Boolean

            init {
                priority = WatchRules.priority(name)
            }

            companion object {
                val UNKNOWN: Channel = Channel("", "")
            }
        }

        // Only the bounded numeric sort keys are shared with C++. A rejected
        // or incomplete row never changes the order or evicts a visible title.
        class ProgramList(private val limit: Int) : Iterable<RawTvProgram> {
            val rows: MutableList<RawTvProgram> = ArrayList<RawTvProgram>()
            private var keys: LongArray? = null

            private var probe: RawTvProgram? = null

            public override fun iterator(): Iterator<RawTvProgram> {
                return rows.iterator()
            }

            fun wantsPreviews(): Boolean {
                // Watch Next precedes every preview, even a preview with progress.
                return limit > 0 && (rows.size < limit || rows.get(limit - 1).priorityBucket != 0)
            }

            fun slot(source: Int, pos: Long, duration: Long, metric: Long, id: Long): Int {
                if (keys == null && NativeCore.READY && limit > 0 && limit <= 256) keys = LongArray(limit * 3)
                if (keys != null) return NativeCore.programSlot(keys!!, rows.size, source, pos, duration, metric, id)
                if (duration > 0 && pos > duration * 0.97) return -1
                if (probe == null) probe = RawTvProgram()
                probe!!.priorityBucket = if (source == 0) 0 else if (pos > 0) 1 else source
                probe!!.engagementTs = metric
                probe!!.weight = metric.toInt()
                probe!!.id = id
                val at = probe!!.insertionIndex(rows, limit)
                return if (at < 0) -1 else (at shl 2) or probe!!.priorityBucket
            }

            fun obtain(): RawTvProgram {
                return if (rows.size == limit) rows.get(limit - 1) else RawTvProgram()
            }

            fun insert(at: Int, row: RawTvProgram) {
                if (rows.size == limit) rows.removeAt(limit - 1)
                if (keys != null) {
                    val start = at * 3
                    System.arraycopy(keys, start, keys, start + 3, (rows.size - at) * 3)
                    keys!![start] = row.priorityBucket.toLong()
                    keys!![start + 1] = row.metric()
                    keys!![start + 2] = row.id
                }
                rows.add(at, row)
            }
        }

        class RawTvProgram {

            var id: Long = 0
            var pkg: String? = null
            var title: String? = null
            var sub: String? = null
            var art: String? = null
            var link: String? = null
            var pos: Long = 0
            var dur: Long = 0
            var engagementTs: Long = 0
            var weight: Int = 0
            var priorityBucket: Int = 0 // 0 = watch_next, 1 = preview with progress, 2 = continue/recent channel, 3 = general preview
            fun metric(): Long {
                return if (priorityBucket <= 1) engagementTs else weight.toLong()
            }

            private fun compareRank(other: RawTvProgram): Int {
                var cmp = Integer.compare(priorityBucket, other.priorityBucket)
                if (cmp != 0) return cmp
                if (priorityBucket <= 1) {
                    cmp = java.lang.Long.compare(other.engagementTs, engagementTs)
                    return if (cmp != 0) cmp else java.lang.Long.compare(other.id, id)
                }
                cmp = Integer.compare(other.weight, weight)
                return if (cmp != 0) cmp else java.lang.Long.compare(id, other.id)
            }

            // The visible list is short. Insert after equal ranks, preserving cursor
            // order, and never keep all the channel rows for a full sort.
            fun insertionIndex(rows: List<RawTvProgram>, limit: Int): Int {
                var i = rows.size
                while (i > 0 && compareRank(rows.get(i - 1)) < 0) i--
                return if (i < limit) i else -1
            }
        }

        private fun queryAllTvProviderWatchNext(c: Context?, max: Int): List<RawTvProgram> {
            if (c == null || max <= 0) return emptyList<RawTvProgram>()
            val rows = ProgramList(max)
            val available = HashMap<String, Boolean>()
            var cur: android.database.Cursor? = null
            try {
                val uri = android.net.Uri.parse("content://android.media.tv/watch_next_program")
                cur = c.getContentResolver().query(uri, null, null, null, null)
                if (cur != null) {
                    val fields = ProgramCursor(cur)
                    while (cur.moveToNext()) {
                        if (!fields.visible()) continue
                        val p = fields.packageName()
                        if (p.isEmpty()) continue
                        var installed: Boolean? = available.get(p)
                        if (installed == null) {
                            installed = Suggestions.installed(c, p)
                            available.put(p, installed)
                        }
                        if (installed) fields.add(rows, p, null)
                    }
                }
            } catch (ignored: Throwable) {} finally
            {
                if (cur != null) {
                    try {
                        cur.close()
                    } catch (ignored: Throwable) {}
                }
            }
            return rows.rows
        }

        private fun queryTvProviderForPackage(
            c: Context?,
            pkg: String?,
            max: Int,
            active: java.util.function.BooleanSupplier
        ): List<RawTvProgram> {
            if (c == null || pkg == null || pkg.isEmpty() || max <= 0) return emptyList<RawTvProgram>()
            val rows = ProgramList(max)

            for (queryPkg in packageCandidates(pkg)) {
                if (!active.getAsBoolean()) break
                // 1. Query watch_next_program?package=<queryPkg>
                var wnCur: android.database.Cursor? = null
                try {
                    val wnUri = android.net.Uri.parse("content://android.media.tv/watch_next_program")
                        .buildUpon().appendQueryParameter("package", queryPkg).build()
                    wnCur = c.getContentResolver().query(wnUri, null, null, null, null)
                    if (wnCur != null) {
                        val fields = ProgramCursor(wnCur)
                        while (active.getAsBoolean() && wnCur.moveToNext()) {
                            if (!fields.visible()) continue
                            fields.add(rows, pkg, null)
                        }
                    }
                } catch (ignored: Throwable) {} finally
                {
                    if (wnCur != null) {
                        try {
                            wnCur.close()
                        } catch (ignored: Throwable) {}
                    }
                }

                // 2. Query channel?package=<queryPkg> to map channel_id -> display_name & app_link_intent_uri
                if (!active.getAsBoolean()) break
                // The next package alias can still contribute Watch Next entries.
                if (!rows.wantsPreviews()) continue
                var channels: android.util.LongSparseArray<Channel>? = null
                var chCur: android.database.Cursor? = null
                try {
                    val chUri = android.net.Uri.parse("content://android.media.tv/channel")
                        .buildUpon().appendQueryParameter("package", queryPkg).build()
                    chCur = c.getContentResolver().query(chUri, null, null, null, null)
                    if (chCur != null) {
                        val fields = ProgramCursor(chCur)
                        while (active.getAsBoolean() && chCur.moveToNext()) {
                            val cid = fields.id()
                            if (cid < 0) continue
                            if (channels == null) channels = android.util.LongSparseArray<Channel>()
                            channels.put(cid, fields.channel())
                        }
                    }
                } catch (ignored: Throwable) {} finally
                {
                    if (chCur != null) {
                        try {
                            chCur.close()
                        } catch (ignored: Throwable) {}
                    }
                }

                // 3. Query preview_program?package=<queryPkg>
                if (!active.getAsBoolean()) break
                var ppCur: android.database.Cursor? = null
                try {
                    val ppUri = android.net.Uri.parse("content://android.media.tv/preview_program")
                        .buildUpon().appendQueryParameter("package", queryPkg).build()
                    ppCur = c.getContentResolver().query(ppUri, null, null, null, null)
                    if (ppCur != null) {
                        val fields = ProgramCursor(ppCur)
                        while (active.getAsBoolean() && ppCur.moveToNext()) {
                            if (!fields.visible()) continue
                            fields.add(
                                rows,
                                pkg,
                                if (channels == null)
                                    Channel.UNKNOWN
                                else
                                    channels.get(fields.channelId(), Channel.UNKNOWN)
                            )
                        }
                    }
                } catch (ignored: Throwable) {} finally
                {
                    if (ppCur != null) {
                        try {
                            ppCur.close()
                        } catch (ignored: Throwable) {}
                    }
                }
            }

            return rows.rows
        }

        // Keep the provider's ranked candidate window intact. Materialize
        // launch data only after dismissal, duplicate and visible-count checks.
        fun appendPrograms(
            out: MutableList<Suggestions.Item>,
            rows: List<RawTvProgram>,
            limit: Int,
            dismissed: Set<String>,
            seenTitles: Array<String?>?
        ) {
            var i = 0
            while (i < rows.size && out.size < limit) {
                val row = rows.get(i)
                val key = row.pkg + "|" + row.title
                if (dismissed.contains(key)) {
                    ++i
                    continue
                }
                if (if (seenTitles == null)
                        WatchShelf.hasKey(out, key)
                    else
                        !WatchShelf.addTitle(seenTitles, out.size, row.title)
                ) {
                    ++i
                    continue
                }
                out.add(toSuggestionItem(row, key))
                ++i
            }
        }

        private fun toSuggestionItem(r: RawTvProgram, key: String): Suggestions.Item {
            val it = Suggestions.Item()
            it.key = key
            it.id = it.key.hashCode()
            it.type = "continue"
            it.pkg = r.pkg
            it.title = r.title
            it.overview = if (r.sub != null) r.sub!! else ""
            it.backdrop = if (r.art != null) r.art!! else ""
            it.link = if (r.link != null) r.link else ""
            it.year = ""
            it.genres = ""
            it.published = r.pos
            setProgress(it, r.pos, r.dur, false)
            return it
        }

        fun isYouTubePkg(pkg: String?): Boolean {
            if (pkg == null) return false
            val p = pkg.lowercase(java.util.Locale.ROOT)
            return p.contains("youtube") || p.contains("smarttube") || p.contains("teamsmart.videomanager")
        }

        fun extractYouTubeVideoId(raw: String): String {
            return VideoIds.extract(raw)
        }

        fun searchYouTubeVideoId(title: String?, sub: String?): String {
            if (title == null || title.trim({ it <= ' ' }).isEmpty()) return ""
            var conn: java.net.HttpURLConnection? = null
            try {
                val q = title.trim({ it <= ' ' }) + (if (sub != null && !sub.trim({ it <= ' ' }).isEmpty()) " " + sub.trim({ it <= ' ' }) else "")
                val urlStr = (
                    "https://www.youtube.com/results?search_query=" +
                        java.net.URLEncoder.encode(q, "UTF-8") + "&hl=en"
                    )
                conn = java.net.URL(urlStr).openConnection() as java.net.HttpURLConnection
                conn.setConnectTimeout(3500)
                conn.setReadTimeout(3500)
                conn.setRequestProperty(
                    "User-Agent",
                    "Mozilla/5.0 (X11; Linux x86_64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/122.0.0.0 Safari/537.36"
                )
                conn.getInputStream().use({ `in` -> return VideoIds.firstResult(`in`) })
            } catch (ignored: Exception) {} finally
            {
                if (conn != null) conn.disconnect()
            }
            return ""
        }

        fun openContinueItem(host: MainActivity?, it: Suggestions.Item?, fallbackAppLaunch: Runnable?) {
            if (host == null || it == null) return
            val pkg = if (it.pkg != null) it.pkg else ""
            val existingLink = if (it.link != null) it.link!!.trim({ it <= ' ' }) else ""
            val posMs = it.published

            // 1. Handle Android TV TvContract intent_uri ("intent://...#Intent;...;end" or "#Intent;...")
            if (existingLink.startsWith("intent:") || existingLink.contains("#Intent;")) {
                try {
                    val parsed = android.content.Intent.parseUri(
                        existingLink,
                        android.content.Intent.URI_INTENT_SCHEME
                    )
                    if (parsed != null) {
                        if (parsed.getPackage() == null && parsed.getComponent() == null && !pkg!!.isEmpty()) {
                            parsed.setPackage(pkg)
                        }
                        host.prepareForAppLaunch()
                        if (Suggestions.start(host, parsed)) {
                            host.overridePendingTransition(R.anim.app_open_enter, R.anim.app_open_exit)
                            host.io.execute({ host.noteLaunched(pkg) })
                            return
                        }
                        if (parsed.getPackage() != null) {
                            parsed.setPackage(null)
                            if (Suggestions.start(host, parsed)) {
                                host.overridePendingTransition(R.anim.app_open_enter, R.anim.app_open_exit)
                                host.io.execute({ host.noteLaunched(pkg) })
                                return
                            }
                        }
                    }
                } catch (ignored: Throwable) {}
            }

            if (isYouTubePkg(pkg)) {
                var ytId = extractYouTubeVideoId(existingLink)
                if (ytId.isEmpty()) ytId = extractYouTubeVideoId(it.backdrop!!)
                if (!ytId.isEmpty()) {
                    if (launchYouTubeVideo(host, pkg!!, ytId, posMs)) return
                }
                if (!existingLink.isEmpty() && !existingLink.startsWith("intent:")) {
                    val viewIntent = android.content.Intent(
                        android.content.Intent.ACTION_VIEW,
                        android.net.Uri.parse(existingLink)
                    )
                        .setPackage(pkg)
                    host.prepareForAppLaunch()
                    if (Suggestions.start(host, viewIntent)) {
                        host.overridePendingTransition(R.anim.app_open_enter, R.anim.app_open_exit)
                        host.io.execute({ host.noteLaunched(pkg) })
                        return
                    }
                }
                // Resolve videoId asynchronously from title + channel name if not cached yet
                val history = file(host)
                host.io.execute({
                    val resolvedId = searchYouTubeVideoId(it.title, it.overview)
                    if (!resolvedId.isEmpty()) {
                        updateLinkForKey(
                            history,
                            it.key,
                            "https://www.youtube.com/watch?v=" + resolvedId
                        )
                        it.link = "https://www.youtube.com/watch?v=" + resolvedId
                        host.handler.post({
                            if (!launchYouTubeVideo(host, pkg!!, resolvedId, posMs) && fallbackAppLaunch != null) {
                                fallbackAppLaunch.run()
                            }
                        })
                    } else {
                        host.handler.post({
                            val searchIntent = android.content.Intent(android.content.Intent.ACTION_SEARCH)
                                .setPackage(pkg)
                                .putExtra(android.app.SearchManager.QUERY, it.title)
                            host.prepareForAppLaunch()
                            if (Suggestions.start(host, searchIntent)) {
                                host.overridePendingTransition(R.anim.app_open_enter, R.anim.app_open_exit)
                                host.io.execute({ host.noteLaunched(pkg) })
                            } else if (fallbackAppLaunch != null) {
                                fallbackAppLaunch.run()
                            }
                        })
                    }
                })
                return
            }

            if (!existingLink.isEmpty()) {
                try {
                    val viewIntent = android.content.Intent(
                        android.content.Intent.ACTION_VIEW,
                        android.net.Uri.parse(existingLink)
                    )
                    if (!pkg!!.isEmpty()) viewIntent.setPackage(pkg)
                    host.prepareForAppLaunch()
                    if (Suggestions.start(host, viewIntent)) {
                        host.overridePendingTransition(R.anim.app_open_enter, R.anim.app_open_exit)
                        host.io.execute({ host.noteLaunched(pkg) })
                        return
                    }
                    if (!pkg.isEmpty()) {
                        viewIntent.setPackage(null)
                        if (Suggestions.start(host, viewIntent)) {
                            host.overridePendingTransition(R.anim.app_open_enter, R.anim.app_open_exit)
                            host.io.execute({ host.noteLaunched(pkg) })
                            return
                        }
                    }
                } catch (ignored: Throwable) {}
            }
            if (fallbackAppLaunch != null) {
                fallbackAppLaunch.run()
            }
        }

        private fun launchYouTubeVideo(host: MainActivity?, pkg: String, videoId: String, posMs: Long): Boolean {
            val resumeSec = if (posMs > 5000L) (posMs / 1000L) else 0L
            val watchUrl = (
                "https://www.youtube.com/watch?v=" + videoId +
                    (if (resumeSec > 0) "&t=" + resumeSec + "s" else "")
                )
            val vndUrl = (
                "vnd.youtube://" + videoId +
                    (if (resumeSec > 0) "?t=" + resumeSec else "")
                )
            val urls = arrayOf<String>(watchUrl, vndUrl)
            for (u in urls) {
                val vi = android.content.Intent(
                    android.content.Intent.ACTION_VIEW,
                    android.net.Uri.parse(u)
                )
                    .setPackage(pkg)
                vi.putExtra("force_fullscreen", true)
                host!!.prepareForAppLaunch()
                if (Suggestions.start(host, vi)) {
                    host.overridePendingTransition(R.anim.app_open_enter, R.anim.app_open_exit)
                    host.io.execute({ host.noteLaunched(pkg) })
                    return true
                }
            }
            return false
        }
    }

    companion object {

        @Volatile private var instance: MediaWatchService? = null
        private val MAIN_HANDLER: android.os.Handler = android.os.Handler(android.os.Looper.getMainLooper())
        private var periodicPollScheduled: Boolean = false
        private var lastPollMs: Long = 0

        @Volatile private var trackedAppCtx: Context? = null

        @Volatile private var listenerId: ListenerId? = null

        private fun identity(c: Context?): ListenerId? {
            var id = listenerId
            if (id == null || id.component.getPackageName() != c!!.getPackageName()) {
                id = ListenerId(c!!)
                listenerId = id
            }
            return id
        }

        fun listenerComponent(c: Context): ComponentName {
            return identity(c)!!.component
        }

        // Both the notification listener and low-RAM fallback observe the same
        // sessions. Own just one subscription per token, on the main looper.
        private var activeManager: MediaSessionManager? = null
        private val tracked: ArrayMap<MediaSession.Token, SessionObserver> = ArrayMap<MediaSession.Token, SessionObserver>()
        internal fun sessionIndicator(pkg: String): Int {
            var result = HomePlan.OFF
            for (i in 0 until tracked.size) {
                val observer = tracked.valueAt(i)
                if (observer.controller.packageName != pkg) continue
                result = maxOf(result, observer.indicator)
                if (result == HomePlan.PLAYING) break
            }
            return result
        }

        private fun onIndicatorsChanged(recheckProcesses: Boolean) {
            val signals = MainActivity.activeInstance?.appSignals ?: return
            if (!signals.appsEnabled) return
            signals.refreshDots()
            if (recheckProcesses) signals.schedule()
        }
        private val sessions: MediaSessionManager.OnActiveSessionsChangedListener = MediaSessionManager.OnActiveSessionsChangedListener { list -> if (activeManager != null) syncControllers(list) }

        private val PERIODIC_POLL_TICK: Runnable = object : Runnable {
            public override fun run() {
                MAIN_HANDLER.removeCallbacks(this)
                if (trackedAppCtx == null) {
                    periodicPollScheduled = false
                    return
                }
                try {
                    val pm = trackedAppCtx!!.getSystemService<android.os.PowerManager>(android.os.PowerManager::class.java)
                    if (pm == null || pm.isInteractive()) {
                        pollActiveSessionsImmediate(trackedAppCtx)
                    }
                } catch (ignored: Throwable) {}

                MAIN_HANDLER.postDelayed(this, 4000L)
            }
        }

        private fun stopObserving() {
            val manager = activeManager
            activeManager = null
            if (manager != null) {
                try {
                    manager.removeOnActiveSessionsChangedListener(sessions)
                } catch (ignored: RuntimeException) {}
            }
            while (!tracked.isEmpty()) tracked.removeAt(tracked.size - 1).detach()
            MainActivity.activeInstance?.appSignals?.refreshDots()
        }

        private fun observeSessions(app: Context?) {
            val manager = app!!.getSystemService<MediaSessionManager>(MediaSessionManager::class.java)
            if (manager == null) return
            val me = identity(app)!!.component
            if (activeManager != manager) {
                if (activeManager != null) stopObserving()
                try {
                    manager.addOnActiveSessionsChangedListener(sessions, me, MAIN_HANDLER)
                    activeManager = manager
                } catch (ignored: RuntimeException) {
                    // Polling can still work on TVs that reject listener registration.
                }
            }
            syncControllers(manager.getActiveSessions(me))
        }

        // Both session sources run on the main looper. Reuse the token table but
        // release every token when the snapshot ends, including failed registrations.
        private val snapshot: android.util.ArraySet<MediaSession.Token> = android.util.ArraySet<MediaSession.Token>()

        private fun syncControllers(list: List<MediaController>?) {
            if (list == null || (list.isEmpty() && tracked.isEmpty())) return
            val live = if (snapshot.isEmpty())
                snapshot
            else
                android.util.ArraySet<MediaSession.Token>()
            try {
                if (updateControllers(list, live)) onIndicatorsChanged(true)
            } finally
            {
                live.clear()
            }
        }

        private fun updateControllers(list: List<MediaController>, live: android.util.ArraySet<MediaSession.Token>): Boolean {
            var changed = false
            for (controller in list) {
                if (controller == null) continue
                val token = controller.getSessionToken()
                if (token == null || !live.add(token)) continue
                if (!tracked.containsKey(token)) {
                    val observer = SessionObserver(controller)
                    try {
                        controller.registerCallback(observer, MAIN_HANDLER)
                        tracked.put(token, observer)
                        changed = true
                    } catch (ignored: RuntimeException) {}
                }
                try {
                    val state = controller.playbackState
                    if (tracked[token]?.updateIndicator(state) == true) changed = true
                    Store.record(
                        trackedAppCtx,
                        controller.getPackageName(),
                        controller.getMetadata(),
                        state,
                        controller.getQueueTitle()
                    )
                } catch (gone: RuntimeException) {
                    // One player can disappear during the snapshot. Still detach stale sessions below.
                }
            }
            // Inactive players need not send onSessionDestroyed. Android can
            // later reactivate the same token, at which point we subscribe again.
            for (i in tracked.size - 1 downTo 0) {
                if (live.contains(tracked.keyAt(i))) continue
                tracked.removeAt(i).detach()
                changed = true
            }
            return changed
        }

        /**
         * Ensures active MediaSession tracking is running even on low-RAM Android TVs (where
         * NotificationManagerService refuses to bind NotificationListenerService in the background,
         * yet MediaSessionManager.getActiveSessions() works as long as enabled_notification_listeners is set).
         */
        fun ensureSessionTracking(c: Context?) {
            if (c == null) return
            trackedAppCtx = c.getApplicationContext()
            MAIN_HANDLER.post(REFRESH)
        }

        private val REFRESH: Runnable = Runnable {
            val appCtx = trackedAppCtx
            if (appCtx == null) return@Runnable
            try {
                var access = granted(appCtx)
                if (!access && !LocalAdb.isIntentionalRevokeActive(appCtx) && LocalAdb.hasWriteSecureSettings(appCtx)) {
                    LocalAdb.repairPermissionsViaSecureSettings(appCtx)
                    access = granted(appCtx)
                }
                if (!access) {
                    stopObserving()
                    return@Runnable
                }

                if (instance == null && android.os.Build.VERSION.SDK_INT >= 24) {
                    try {
                        NotificationListenerService.requestRebind(identity(appCtx)!!.component)
                    } catch (ignored: Throwable) {}
                }

                if (!periodicPollScheduled) {
                    periodicPollScheduled = true
                    MAIN_HANDLER.postDelayed(PERIODIC_POLL_TICK, 4000L)
                }
                observeSessions(appCtx)
            } catch (ignored: Throwable) {}
        }

        fun pollActiveSessionsAsync(c: Context?) {
            if (c == null) return
            val now = SystemClock.uptimeMillis()
            if (now - lastPollMs < 1500L) return
            lastPollMs = now
            ensureSessionTracking(c)
        }

        fun pollActiveSessionsImmediate(c: Context?) {
            if (c == null) return
            val now = SystemClock.uptimeMillis()
            if (now - lastPollMs < 250L) return
            lastPollMs = now
            ensureSessionTracking(c)
        }

        fun granted(c: Context?): Boolean {
            if (instance != null) return true
            if (c == null) return false
            // A secure-settings entry alone can be stale. On API 27+ use the
            // notification manager's actual authorization before trusting that entry.
            if (android.os.Build.VERSION.SDK_INT >= 27) {
                try {
                    val nm = c.getSystemService<android.app.NotificationManager>(android.app.NotificationManager::class.java)
                    return nm != null && nm.isNotificationListenerAccessGranted(identity(c)!!.component)
                } catch (ignored: Throwable) {}
            }
            try {
                val flat = android.provider.Settings.Secure.getString(
                    c.getContentResolver(),
                    "enabled_notification_listeners"
                )
                if (flat != null && !flat.isEmpty()) {
                    val id = identity(c)
                    if (flat.contains(id!!.full) || flat.contains(id.shortName)) {
                        return true
                    }
                }
            } catch (ignored: Throwable) {}

            return false
        }
    }
}
