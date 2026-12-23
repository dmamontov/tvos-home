package com.dmamontov.tvoshome.present

import com.dmamontov.tvoshome.NativeCore
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import java.io.IOException
import java.io.OutputStream
import java.nio.charset.StandardCharsets
import java.util.ArrayList
import java.util.Arrays

/** Response bodies for the existing presentation web client. No socket or
 * database calls on the native side. The wire format also works without JNI. */
object PresentationWire {

    @JvmStatic external fun fields0(headers: String): Long

    @JvmStatic external fun name0(id: String?, raw: String?, mime: String?): Array<String>?

    fun field(headers: String, span: Int): String? {
        if (span == 0) return null
        val start = (span.ushr(16)) - 1
        return headers.substring(start, start + (span and 65535))
    }

    fun name(media: Model.Media, original: String?, type: String?) {
        val mime = if (type == null || type.trim({ it <= ' ' }).isEmpty()) null else type
        val names = if (NativeCore.READY) name0(media.id, original, mime) else null
        if (names != null) {
            media.displayName = names[0]
            media.fileName = names[1]
            media.mimeType = names[2]
        } else {
            media.displayName = Repo.sanitizeDisplayName(original)
            media.fileName = Repo.storedFileName(media.id, media.displayName!!)
            media.mimeType = if (mime == null) Repo.guessMime(media.displayName!!) else mime
        }
    }

    @JvmStatic external fun playback0(available: Boolean, index: Int, total: Int, fields: Array<String?>): ByteArray?

    @JvmStatic external fun media0(numbers: LongArray?, labels: Array<out String?>?, size: Int, comma: Boolean): ByteArray?

    @JvmStatic external fun playlist0(
        values: IntArray,
        fields: Array<String?>,
        id: String?,
        name: String?,
        created: Long,
        updated: Long,
        active: Boolean,
        plural: Boolean
    ): ByteArray?

    @Throws(JSONException::class)
    fun playback(status: Model.Status): ByteArray? {
        if (NativeCore.READY) {
            val data = playback0(
                status.available,
                status.slideIndex,
                status.slideCount,
                arrayOf<String?>(status.state, status.playlistId, status.playlistName, status.slideId, status.slideType, status.mediaName, status.url, status.error)
            )
            if (data != null) return data
        }
        return JSONObject().put("playback", status.toJson()).toString().toByteArray(StandardCharsets.UTF_8)
    }

    @Throws(JSONException::class)
    fun playlist(playlist: Model.Playlist?, plural: Boolean): ByteArray? {
        if (NativeCore.READY && playlist!!.slides.size <= 32) {
            val rows = SlideCodec.pack(Model.orderedView(playlist.slides))
            if (rows != null) {
                val data = playlist0(
                    rows.values,
                    rows.fields,
                    playlist.id,
                    playlist.name,
                    playlist.createdAt,
                    playlist.updatedAt,
                    playlist.active,
                    plural
                )
                if (data != null) return data
            }
        }
        val out = JSONObject()
        if (plural)
            out.put("playlists", JSONArray().put(playlist!!.toJson()))
        else
            out.put("playlist", playlist!!.toJson())
        return out.toString().toByteArray(StandardCharsets.UTF_8)
    }

    // The SQLite cursor is closed before the first socket write. Hold only
    // encoded blocks after the final batch, with no second copy for Content-Length.
    class MediaList {
        private val chunks: MutableList<ByteArray> = ArrayList<ByteArray>()
        private var fields: Array<String?>? = null
        private var numbers: LongArray? = null
        private var count: Int = 0
        private var length: Long = (START.size + END.size).toLong()

        @Throws(JSONException::class)
        fun add(id: String, file: String, display: String, mime: String?, size: Long, created: Long) {
            if (fields == null) {
                fields = arrayOfNulls<String>(4 * BATCH)
                numbers = LongArray(2 * BATCH)
            }
            val f = 4 * count
            fields!![f] = id
            fields!![f + 1] = file
            fields!![f + 2] = display
            fields!![f + 3] = mime
            numbers!![2 * count] = size
            numbers!![2 * count + 1] = created
            if (++count == BATCH) flush()
        }

        @Throws(JSONException::class)
        private fun flush() {
            if (count == 0) return
            val comma = !chunks.isEmpty()
            var data: ByteArray? = if (NativeCore.READY) media0(numbers, fields, count, comma) else null
            if (data == null) {
                val text = StringBuilder()
                val m = Model.Media()
                for (i in 0 until count) {
                    if (comma || i > 0) text.append(',')
                    m.id = fields!![i * 4]
                    m.fileName = fields!![i * 4 + 1]
                    m.displayName = fields!![i * 4 + 2]
                    m.mimeType = fields!![i * 4 + 3]
                    m.sizeBytes = numbers!![i * 2]
                    m.createdAt = numbers!![i * 2 + 1]
                    text.append(m.toJson())
                }
                data = text.toString().toByteArray(StandardCharsets.UTF_8)
            }
            chunks.add(data)
            length += data.size.toLong()
            Arrays.fill(fields, 0, count * 4, null)
            count = 0
        }

        @Throws(JSONException::class)
        fun finish(): Long {
            flush()
            fields = null
            numbers = null
            return length
        }

        @Throws(IOException::class)
        fun writeTo(out: OutputStream) {
            out.write(START)
            for (i in chunks.indices) out.write(chunks.get(i))
            out.write(END)
        }

        companion object {
            private const val BATCH: Int = 32
            private val START: ByteArray = "{\"media\":[".toByteArray(StandardCharsets.UTF_8)
            private val END: ByteArray = "]}".toByteArray(StandardCharsets.UTF_8)
        }
    }
}
