package com.dmamontov.tvoshome

import java.util.Locale

/** Short display strings for the classic shelf, search and task switcher. */
object Captions {
    private const val GAP: String = "  \u00b7  "

    @JvmStatic external fun movie0(year: String, type: String, genres: String, rating: Double, imdb: Boolean): String?

    @JvmStatic external fun remaining0(app: String, minutes: Int): String?

    @JvmStatic external fun news0(source: String, now: Long, published: Long): String?

    @JvmStatic external fun ram0(language: Int, used: Long, total: Long): String?

    fun movie(year: String, type: String, genres: String?, rating: Double, imdb: Boolean): String? {
        if (year.isEmpty() && genres!!.isEmpty() && !(rating > 0)) return type
        if (NativeCore.READY) {
            val text = movie0(year, type, genres!!, rating, imdb)
            if (text != null) return text
        }
        val text = StringBuilder()
        if (!year.isEmpty()) text.append(year).append(GAP)
        text.append(type)
        if (!genres!!.isEmpty()) text.append(GAP).append(genres)
        if (rating > 0) text.append(GAP).append(String.format(Locale.US, if (imdb) "IMDb %.1f" else "\u2605 %.1f", rating))
        return text.toString()
    }

    fun remaining(app: String?, minutes: Int): String? {
        if (minutes <= 0) return app
        if (NativeCore.READY) {
            val text = remaining0(app!!, minutes)
            if (text != null) return text
        }
        return (
            app + GAP + (
                if (minutes >= 60)
                    (minutes / 60).toString() + " h " + (minutes % 60) + " min left"
                else
                    minutes.toString() + " min left"
                )
            )
    }

    fun news(source: String?, now: Long, published: Long): String? {
        if (published <= 0) return source
        if (NativeCore.READY) {
            val text = news0(source!!, now, published)
            if (text != null) return text
        }
        val min = if (now > published) (now - published) / 60000 else 0
        val age = if (min < 1)
            "Just now"
        else if (min < 60)
            min.toString() + " min ago"
        else if (min < 1440)
            (min / 60).toString() + " h ago"
        else if (min < 2880) "Yesterday" else (min / 1440).toString() + " days ago"
        return source + GAP + age
    }

    fun ram(language: String?, used: Long, total: Long): String? {
        if (!NativeCore.READY) return null
        val mode = if (I18n.LANG_RU == language)
            1
        else if (I18n.LANG_EN == language)
            0
        else if (I18n.LANG_TR == language) 2 else -1
        return if (mode < 0) null else ram0(mode, used, total)
    }
}
