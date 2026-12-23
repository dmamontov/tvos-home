package com.dmamontov.tvoshome

/** Artwork rules for the classic carousel. */
object ShelfArt {

    const val FIELDS: Int = 10
    const val WIDTH: Int = 0
    const val HEIGHT: Int = 1
    const val BLUR_HEIGHT: Int = 2
    const val LEFT: Int = 3
    const val SRC_LEFT: Int = 4
    const val SRC_TOP: Int = 5
    const val SRC_RIGHT: Int = 6
    const val SRC_BOTTOM: Int = 7
    const val FADE_END: Int = 8
    const val PANEL_END: Int = 9

    @JvmStatic external fun story0(out: FloatArray, screenW: Int, screenH: Int, width: Int, height: Int): Boolean

    fun story(out: FloatArray, screenW: Int, screenH: Int, width: Int, height: Int) {
        if (NativeCore.READY && story0(out, screenW, screenH, width, height)) return
        val w = Math.min(1280, screenW)
        val h = Math.max(1, (w.toLong() * screenH / screenW).toInt())
        val left = w * .4f
        val box = w - left
        val scale = Math.max(box / width, h.toFloat() / height)
        val sw = box / scale
        val sh = h / scale
        out[WIDTH] = w.toFloat()
        out[HEIGHT] = h.toFloat()
        out[BLUR_HEIGHT] = Math.max(1, 32 * height / width).toFloat()
        out[LEFT] = left
        out[SRC_LEFT] = ((width - sw) / 2).toInt().toFloat()
        out[SRC_TOP] = ((height - sh) / 2).toInt().toFloat()
        out[SRC_RIGHT] = ((width + sw) / 2).toInt().toFloat()
        out[SRC_BOTTOM] = ((height + sh) / 2).toInt().toFloat()
        out[FADE_END] = left + box * .35f
        out[PANEL_END] = w * .62f
    }

    // TMDB returns a slash followed by a file name. Never turn an app's
    // local watch history, a provider URI or a path with directories into a URL.
    fun path(path: String?, size: String, tmdb: Boolean, item: Suggestions.Item): String? {
        if ((
            !tmdb || !item.pkg!!.isEmpty() || item.providerId <= 0 ||
                !("movie" == item.type || "tv" == item.type) ||
                path == null || path.length < 2 || path[0] != '/'
            )
        )
            return path
        for (i in 1 until path.length) {
            val c = path[i]
            if (!(
                    (
                        c >= 'a' && c <= 'z' || c >= 'A' && c <= 'Z' || c >= '0' && c <= '9' ||
                            c == '-' || c == '_' || c == '.'
                        )
                    )
            )
                return path
        }
        if (path[1] == '.') return path
        return "https://image.tmdb.org/t/p/" + size + path
    }
}
