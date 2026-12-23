package com.dmamontov.tvoshome

import com.dmamontov.tvoshome.WatchRules.EXPIRED
import com.dmamontov.tvoshome.WatchRules.MATCH
import com.dmamontov.tvoshome.WatchRules.MAX
import com.dmamontov.tvoshome.WatchRules.OTHER_PACKAGE
import com.dmamontov.tvoshome.WatchRules.alternate
import com.dmamontov.tvoshome.WatchRules.progress
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.io.OutputStreamWriter
import java.nio.charset.StandardCharsets

/** An immutable view of one read. All history writers hold the Store lock. */
class WatchHistory private constructor(private val file: File, json: String?, key: String?, pkg: String?, cutoff: Long, directory: IntArray?) {
    private val raw: String?
    private val index: IntArray?

    // -1 for ordinary triples. For a dock batch each view owns only its
    // flags, and index points to the immutable six-word directory.
    private val selection: Long
    private val legacy: JSONArray?
    private val writable: Boolean

    /** Owned by a single dock preload. No application-wide reference to the file contents. */
    class Batch {
        private var file: File? = null
        private var source: String? = null
        private var modified: Long = 0
        private var length: Long = 0
        private var version: Long = 0
        private var directory: IntArray? = null

        fun read(next: File, pkg: String?, cutoff: Long): WatchHistory {
            val stamp = next.lastModified()
            val bytes = next.length()
            if ((
                source == null || version != revision || next != file ||
                    modified != stamp || length != bytes
                )
            ) {
                file = next
                modified = stamp
                length = bytes
                version = revision
                source = load(next)
                // Earlier views may still refer to the old file and directory.
                directory = null
            }
            if (source != null && source!!.length > 2 && directory == null && NativeCore.READY) {
                directory = IntArray(1 + 6 * MAX)
                directory!![0] = -1
            }
            val view = WatchHistory(next, source, null, pkg, cutoff, directory)
            if (source != null && (source!!.length > 65536 || !view.writable)) source = null
            return view
        }
    }

    init {
        selection = if (directory == null)
            -1
        else
            WatchRules.selection0(json, pkg, alternate(pkg), cutoff, directory)
        if (selection >= 0) {
            raw = json
            index = directory
            legacy = null
            writable = true
        } else {
            val rows = if ("[]" == json)
                EMPTY
            else if (json == null) null else WatchRules.index(json, key, pkg, cutoff)
            if (rows != null) {
                raw = json
                index = rows
                legacy = null
                writable = true
            } else {
                raw = null
                var objects: JSONArray
                var valid: Boolean
                try {
                    objects = JSONArray(json)
                    valid = true
                } catch (e: Exception) {
                    objects = JSONArray()
                    valid = json != null && json.trim({ it <= ' ' }).isEmpty()
                }

                writable = valid
                legacy = objects
                index = IntArray(legacy.length() * 3)
                val alias = alternate(pkg)
                for (i in 0 until legacy.length()) {
                    val o = legacy.optJSONObject(i)
                    if (o == null) continue
                    var flags = 0
                    if (key != null && key == o.optString("key")) flags = flags or MATCH
                    if (cutoff > 0 && o.optLong("ts", cutoff) < cutoff) flags = flags or EXPIRED
                    if (pkg != null) {
                        val candidate = o.optString("pkg")
                        if (pkg != candidate && candidate != alias) flags = flags or OTHER_PACKAGE
                    }
                    index[i * 3 + 2] = flags
                }
            }
        }
    }
    val size: Int get() {
        return if (selection < 0) index!!.size / 3 else index!![0]
    }

    private fun offset(i: Int): Int {
        return if (selection < 0) i * 3 else 1 + i * 6
    }

    private fun flags(i: Int): Int {
        return if (selection < 0) index!![i * 3 + 2] else (selection.ushr((i * 3))).toInt() and 7
    }

    private fun has(i: Int, mask: Int): Boolean {
        return (flags(i) and mask) != 0
    }

    // Only an actual write (e.g. expired programmes) needs flat triples.
    private fun editIndex(): IntArray? {
        if (selection < 0) return index
        val rows = IntArray(size * 3)
        for (i in 0 until size) {
            val at = offset(i)
            rows[i * 3] = index!![at]
            rows[i * 3 + 1] = index[at + 1]
            rows[i * 3 + 2] = flags(i)
        }
        return rows
    }

    private fun `object`(i: Int): JSONObject? {
        if (legacy != null) return legacy.optJSONObject(i)
        try {
            val at = offset(i)
            return JSONObject(raw!!.substring(index!![at], index[at + 1]))
        } catch (e: Exception) {
            throw IllegalStateException("Invalid history row", e)
        }
    }

    class Row {
        var key: String? = null
        var pkg: String? = null
        var title: String? = null
        var sub: String? = null
        var art: String? = null
        var link: String? = null
        var pos: Long = 0
        var dur: Long = 0
        var progress: Long = 0

        fun item(): Suggestions.Item {
            val it = Suggestions.Item()
            it.id = key!!.hashCode()
            it.type = "continue"
            it.pkg = pkg
            it.key = key!!
            it.title = title
            it.overview = sub!!
            it.backdrop = art
            it.link = link
            it.year = ""
            it.genres = ""
            it.published = pos
            it.progress = java.lang.Float.intBitsToFloat(progress.toInt())
            it.remainingMin = (progress shr 32).toInt()
            return it
        }
    }

    private fun row(i: Int, resume: Boolean): Row? {
        if (raw != null) {
            val at = offset(i)
            val result = row0(raw, index!![at], index[at + 1], resume)
            if (result != null) return result
        }
        val o = `object`(i)
        if (o == null) return null
        val pos = o.optLong("pos", -1)
        val dur = o.optLong("dur", 0)
        return makeRow(
            if (resume) null else o.optString("key"), if (resume) null else o.optString("pkg"),
            if (resume) null else o.optString("title"), o.optString("sub", ""), o.optString("art"),
            o.optString("link", ""), pos, dur, if (resume) 0 else WatchRules.progress(pos, dur, true)
        )
    }

    fun visible(i: Int): Row? {
        return if (has(i, EXPIRED or OTHER_PACKAGE)) null else row(i, false)
    }

    fun previous(): Row? {
        for (i in size - 1 downTo 0) if (has(i, MATCH)) return row(i, true)
        return null
    }

    @Throws(org.json.JSONException::class)
    fun record(
        key: String?,
        pkg: String,
        title: String,
        sub: String,
        art: String?,
        pos: Long,
        dur: Long,
        ts: Long,
        link: String?
    ) {
        if (!writable) return
        if (NativeCore.READY && raw != null && key != null) {
            val bytes = encode0(raw, editIndex(), MATCH, key, pkg, title, sub, art, pos, dur, ts, link)
            if (bytes != null) {
                publish(bytes, null, MATCH, null)
                return
            }
        }
        replace(
            JSONObject().put("key", key).put("pkg", pkg).put("title", title).put("sub", sub)
                .put("art", art).put("pos", pos).put("dur", dur).put("ts", ts).put("link", link)
        )
    }

    fun replace(head: JSONObject?) {
        save(head, MATCH, null)
    }

    fun updateLink(link: String) {
        for (i in 0 until size) {
            if (has(i, MATCH)) {
                save(null, 0, link)
                return
            }
        }
    }

    fun prune() {
        var i = 0
        while (i < size) {
            if (!has(i, EXPIRED)) {
                ++i
                continue
            }
            if (!save(null, EXPIRED, null)) return
            while (i < size) {
                if (!has(i, EXPIRED)) {
                    ++i
                    continue
                }
                val art = row(i, true)!!.art
                if (art!!.startsWith("/")) File(art).delete()
                ++i
            }
            return
        }
    }

    // Write unmodified rows directly. Do not truncate the last good history if
    // the device runs out of space, parsing fails or the write is interrupted.
    private fun save(head: JSONObject?, exclude: Int, link: String?): Boolean {
        if (!writable) return false
        val bytes = if (head == null && NativeCore.READY && raw != null)
            encode0(raw, editIndex(), exclude, null, null, null, null, null, 0, 0, 0, link)
        else
            null
        return publish(bytes, head, exclude, link)
    }

    private fun publish(bytes: ByteArray?, head: JSONObject?, exclude: Int, link: String?): Boolean {
        var part: File? = null
        try {
            part = File.createTempFile("watch-", ".part", file.getParentFile())
            if (bytes != null) {
                FileOutputStream(part).use({ out -> out.write(bytes) })
            } else
                OutputStreamWriter(FileOutputStream(part), StandardCharsets.UTF_8).use({ out ->
                    out.write('['.code)
                    var count = 0
                    if (head != null) {
                        out.write(head.toString())
                        count++
                    }
                    var i = 0
                    while (i < size && (head == null || count < MAX)) {
                        if (has(i, exclude)) {
                            ++i
                            continue
                        }
                        if (legacy != null && legacy.optJSONObject(i) == null && link == null) {
                            ++i
                            continue
                        }
                        if (count++ != 0) out.write(','.code)
                        if (link != null && has(i, MATCH)) {
                            out.write(`object`(i)!!.put("link", link).toString())
                        } else if (legacy != null) {
                            val row = legacy.optJSONObject(i)
                            if (row != null)
                                out.write(row.toString())
                            else {
                                val single = JSONArray().put(legacy.opt(i)).toString()
                                out.write(single, 1, single.length - 2)
                            }
                        } else {
                            val at = offset(i)
                            val start = index!![at]
                            out.write(raw, start, index[at + 1] - start)
                        }
                        ++i
                    }
                    out.write(']'.code)
                })
            if (!part!!.renameTo(file)) return false
            changed()
            return true
        } catch (e: Exception) {
            return false
        } finally
        {
            if (part != null) part.delete()
        }
    }

    companion object {

        // The file system may report the same time and size for two successive edits.
        private var revision: Long = 0
        fun changed() {
            ++revision
        }

        private fun load(file: File): String? {
            try {
                return if (file.exists()) CacheFiles.readPrivate(file) else "[]"
            } catch (e: Exception) {
                return null
            }
        }

        fun read(file: File, key: String?, pkg: String?, cutoff: Long): WatchHistory {
            return WatchHistory(file, load(file), key, pkg, cutoff, null)
        }

        private val EMPTY: IntArray = IntArray(0)

        @JvmStatic private fun makeRow(
            key: String?,
            pkg: String?,
            title: String?,
            sub: String?,
            art: String?,
            link: String?,
            pos: Long,
            dur: Long,
            progress: Long
        ): Row {
            val r = Row()
            r.key = if (key == null) "" else key
            r.pkg = if (pkg == null) "" else pkg
            r.title = if (title == null) "" else title
            r.sub = if (sub == null) "" else sub
            r.art = if (art == null) "" else art
            r.link = if (link == null) "" else link
            r.pos = pos
            r.dur = dur
            r.progress = progress
            return r
        }

        @JvmStatic external fun row0(raw: String?, start: Int, end: Int, resume: Boolean): Row?

        // A null key denotes an edit without a new row. In that case link is
        // either an update to matching rows or null to remove the excluded rows.
        @JvmStatic external fun encode0(
            raw: String?,
            index: IntArray?,
            exclude: Int,
            key: String?,
            pkg: String?,
            title: String?,
            sub: String?,
            art: String?,
            pos: Long,
            dur: Long,
            ts: Long,
            link: String?
        ): ByteArray?
    }
}
