package com.dmamontov.tvoshome.present

import com.dmamontov.tvoshome.NativeCore
import java.util.ArrayList

/** Works on a private SQLite snapshot. No partial playlist escapes a failed read. */
class SlideCodec {
    private val items: MutableList<Model.Slide> = ArrayList<Model.Slide>()

    private external fun read0(json: String): Boolean

    private fun append(
        flags: Int,
        duration: Int,
        speed: Int,
        pause: Int,
        order: Int,
        id: String,
        media: String,
        url: String
    ) {
        val s = Model.Slide(id)
        s.type = if ((flags and VIDEO) != 0) Model.VIDEO else if ((flags and WEB) != 0) Model.WEBPAGE else Model.IMAGE
        s.fitMode = if ((flags and COVER) != 0) Model.COVER else if ((flags and FILL) != 0) Model.FILL else Model.CONTAIN
        s.muted = (flags and MUTED) != 0
        s.loop = (flags and LOOP) != 0
        s.webpageAutoScroll = (flags and SCROLL) != 0
        s.enabled = (flags and ENABLED) != 0
        s.durationSec = duration
        s.webpageScrollSpeedPxPerSec = speed
        s.webpageScrollPauseSec = pause
        s.order = order
        s.mediaId = media
        s.url = url
        items.add(s)
    }

    class Rows(n: Int) {
        val values: IntArray
        val fields: Array<String?>
        init {
            values = IntArray(n * 5)
            fields = arrayOfNulls<String>(n * 3)
        }
    }

    companion object {
        private const val MUTED: Int = 1
        private const val LOOP: Int = 2
        private const val SCROLL: Int = 4
        private const val ENABLED: Int = 8
        private const val VIDEO: Int = 16
        private const val WEB: Int = 32
        private const val COVER: Int = 64
        private const val FILL: Int = 128
        fun read(json: String): List<Model.Slide>? {
            if (!NativeCore.READY) return null
            val decoder = SlideCodec()
            return if (decoder.read0(json)) decoder.items else null
        }

        @JvmStatic private external fun write0(values: IntArray, fields: Array<String?>): String?

        @JvmStatic private external fun validate0(values: IntArray, fields: Array<String?>): Boolean

        fun issues(slides: List<Model.Slide>): IntArray? {
            if (!NativeCore.READY || slides.isEmpty() || slides.size > 64) return null
            val rows = pack(slides)
            return if (rows != null && validate0(rows.values, rows.fields)) rows.values else null
        }

        fun write(ordered: List<Model.Slide>): String? {
            // The native JSON writer has 8192 UTF-16 units, including all field names.
            if (!NativeCore.READY || ordered.size > 32) return null
            val rows = pack(ordered)
            return if (rows != null) write0(rows.values, rows.fields) else null
        }

        fun pack(ordered: List<Model.Slide>): Rows? {
            val rows = Rows(ordered.size)
            val values = rows.values
            val fields = rows.fields
            var v = 0
            var f = 0
            for (s in ordered) {
                var bits = (
                    (if (s.muted) MUTED else 0) or (if (s.loop) LOOP else 0)
                        or (if (s.webpageAutoScroll) SCROLL else 0) or (if (s.enabled) ENABLED else 0)
                    )
                if (Model.VIDEO == s.type)
                    bits = bits or VIDEO
                else if (Model.WEBPAGE == s.type)
                    bits = bits or WEB
                else if (Model.IMAGE != s.type) return null
                if (Model.COVER == s.fitMode)
                    bits = bits or COVER
                else if (Model.FILL == s.fitMode)
                    bits = bits or FILL
                else if (Model.CONTAIN != s.fitMode) return null
                values[v++] = bits
                values[v++] = s.durationSec
                values[v++] = s.webpageScrollSpeedPxPerSec
                values[v++] = s.webpageScrollPauseSec
                values[v++] = s.order
                fields[f++] = s.id
                fields[f++] = s.mediaId
                fields[f++] = s.url
            }
            return rows
        }
    }
}
