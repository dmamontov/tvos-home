package com.dmamontov.tvoshome

object WatchRules {

    const val MAX: Int = 20
    const val MATCH: Int = 1
    const val EXPIRED: Int = 2
    const val OTHER_PACKAGE: Int = 4
    val EXPIRE_MS: Long = 7L * 24 * 60 * 60 * 1000

    fun episodeLabel(season: String, episode: String, detail: String): String? {
        if (episode.isEmpty()) return detail
        if (NativeCore.READY) {
            val label = NativeCore.episodeLabel(season, episode, detail)
            if (label != null) return label
        }
        return (
            (if (season.isEmpty()) "" else "S" + season + " · ") + "E" + episode +
                (if (detail.isEmpty()) "" else " · " + detail)
            )
    }

    // A missing detail differs from an empty translation of "Up next".
    fun caption(prefix: String?, season: Int, episode: Int, minutes: Long, suffix: String?): String? {
        if (NativeCore.READY) {
            val label = caption0(prefix, season, episode, minutes, suffix)
            if (label != null) return label
        }
        val sb = StringBuilder()
        if (prefix != null) sb.append(prefix)
        if (episode >= 0) {
            if (season >= 0) sb.append('S').append(season).append(" · ")
            sb.append('E').append(episode)
        }
        if (sb.length > 0 && (minutes > 0 || suffix != null)) sb.append(" · ")
        if (minutes > 0) sb.append(minutes)
        if (suffix != null) sb.append(suffix)
        return sb.toString()
    }

    fun alternate(pkg: String?): String? {
        if ("com.amazon.amazonvideo.livingroom" == pkg) return "com.amazon.avod.thirdpartyclient"
        if ("com.amazon.avod.thirdpartyclient" == pkg) return "com.amazon.amazonvideo.livingroom"
        if ("com.wbd.stream" == pkg) return "com.hbo.hbonow"
        if ("com.hbo.hbonow" == pkg) return "com.wbd.stream"
        return null
    }

    @JvmOverloads fun index(raw: String, key: String?, pkg: String?, cutoff: Long, directory: IntArray? = null): IntArray? {
        return if (NativeCore.READY) index0(raw, key, pkg, alternate(pkg), cutoff, directory) else null
    }

    // Resolve a player snapshot before replacing the history row. Some players
    // reset the playhead immediately before they destroy their session.
    fun session(
        out: LongArray,
        previous: Long,
        oldDuration: Long,
        reported: Long,
        duration: Long,
        state: Int,
        elapsed: Long,
        speed: Float
    ): Boolean {
        var reported = reported
        var duration = duration
        if (NativeCore.READY) {
            val result = session0(out, previous, oldDuration, reported, duration, state, elapsed, speed)
            if (result >= 0) return result != 0
        }
        if (state == 3) reported += (elapsed * speed).toLong()
        if (duration <= 0 && oldDuration > 0) duration = oldDuration
        out[0] = if (previous > 5000 && (reported <= 1000 || state == 0 || state == 1 || state == 7))
            previous
        else
            reported
        out[1] = duration
        return duration > 0 && out[0] > duration * .97
    }

    // One return value for both UI properties. Provider items hide zero progress.
    fun progress(pos: Long, duration: Long, includeZero: Boolean): Long {
        if (NativeCore.READY) return progress0(pos, duration, includeZero)
        val valid = duration > 0 && pos >= (if (includeZero) 0 else 1)
        val ratio = if (valid) Math.min(1f, pos / duration.toFloat()) else -1f
        val minutes = if (valid) Math.max(1L, (duration - pos) / 60000L) else -1
        return (minutes shl 32) or ((java.lang.Float.floatToIntBits(ratio).toLong() and 0xffffffffL))
    }

    fun priority(name: String): Boolean {
        val low = name.lowercase(java.util.Locale.ROOT)
        val result = if (NativeCore.READY) priority0(low) else -1
        if (result >= 0) return result == 1
        return (
            low.contains("continue") || low.contains("watch next") ||
                low.contains("resume") || low.contains("recent") ||
                low.contains("history") || low.contains("up next") ||
                low.contains("devam") || low.contains("son ") ||
                low.contains("favori") || low.contains("시청")
            )
    }

    @JvmStatic private external fun index0(
        raw: String,
        key: String?,
        pkg: String?,
        alias: String?,
        cutoff: Long,
        directory: IntArray?
    ): IntArray?

    @JvmStatic external fun selection0(raw: String?, pkg: String?, alias: String?, cutoff: Long, directory: IntArray?): Long

    @JvmStatic external fun session0(
        out: LongArray,
        previous: Long,
        oldDuration: Long,
        reported: Long,
        duration: Long,
        state: Int,
        elapsed: Long,
        speed: Float
    ): Int

    @JvmStatic private external fun progress0(pos: Long, duration: Long, includeZero: Boolean): Long

    @JvmStatic private external fun priority0(lower: String): Int

    @JvmStatic external fun caption0(prefix: String?, season: Int, episode: Int, minutes: Long, suffix: String?): String?
}
