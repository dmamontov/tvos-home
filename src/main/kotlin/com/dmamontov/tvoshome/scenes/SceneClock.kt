package com.dmamontov.tvoshome

import android.content.Context
import java.util.Date
import java.util.TimeZone

/** Immutable inputs for both the cache check and the asynchronous renderer.
 * Only the SceneView retains the most recent clock, never its Context. */
class SceneClock {

    private val stamp: Long
    private val full: Boolean
    private val language: String
    private val profile: String?
    private val temp: String?
    private val description: String?
    private val date: String
    private val code: Int
    val lock: Boolean
    val style: String
    val position: String
    val time: String
    val greeting: String
    val header: String

    private constructor() {
        stamp = 0
        lock = false
        full = lock
        code = -1
        header = ""
        greeting = header
        time = greeting
        position = time
        style = position
        date = style
        description = date
        temp = description
        profile = temp
        language = ""
    }

    fun matches(
        stamp: Long,
        full: Boolean,
        lock: Boolean,
        style: String,
        position: String,
        language: String?,
        profile: String?,
        temp: String?,
        description: String?,
        code: Int
    ): Boolean {
        return (
            this.stamp == stamp && this.full == full && this.lock == lock && this.code == code &&
                this.style == style && this.position == position &&
                this.language == language && this.profile == profile &&
                this.temp == temp && this.description == description
            )
    }

    private constructor(
        c: Context,
        now: Long,
        stamp: Long,
        full: Boolean,
        lock: Boolean,
        style: String,
        position: String,
        language: String,
        profile: String?,
        temp: String?,
        description: String?,
        code: Int,
        last: SceneClock?
    ) {
        this.stamp = stamp
        this.full = full
        this.lock = lock
        this.style = style
        this.position = position
        this.language = language
        this.profile = profile
        this.temp = temp
        this.description = description
        this.code = code
        // Reuse individual strings, never the previous snapshot or its context.
        // The native stamp already includes the offset at this instant.
        val minute = stamp.toInt() and 2047
        val period = (stamp.ushr(11)).toInt() and 3
        val sameLanguage = last != null && language == last.language
        val sameDay = sameLanguage && (stamp shr 13) == (last!!.stamp shr 13)
        time = if (last != null && last.full == full && (last.stamp and 2047) == minute.toLong())
            last.time
        else
            SceneGeometry.time(minute / 60, minute % 60, full)
        greeting = if (sameLanguage && ((last!!.stamp.ushr(11)) and 3) == period.toLong() && last.profile == profile)
            last.greeting
        else
            greeting(c, period, profile)
        date = if (sameDay) last!!.date else I18n.formatSceneDate(c, Date(now))
        if (temp == null || temp.isEmpty())
            header = date
        else if (sameDay && temp == last!!.temp && description == last.description)
            header = last.header
        else
            header = (
                date + "      " + temp +
                    (if (description == null || description.isEmpty()) "" else " " + I18n.t(c, description))
                )
    }

    companion object {
        val WALLPAPER: SceneClock = SceneClock()

        @JvmStatic private external fun key0(now: Long, offset: Int): Long

        fun key(now: Long, offset: Int): Long {
            if (NativeCore.READY) return key0(now, offset)
            var day = Math.floorDiv(now, 86400000L)
            val ms = Math.floorMod(now, 86400000L) + offset
            day += Math.floorDiv(ms, 86400000L)
            val minute = (Math.floorMod(ms, 86400000L) / 60000).toInt()
            val hour = minute / 60
            val greeting = if (hour < 5 || hour >= 22) 0 else if (hour < 12) 1 else if (hour < 18) 2 else 3
            return (day shl 13) or (greeting shl 11).toLong() or minute.toLong()
        }

        @JvmOverloads fun read(
            c: Context,
            last: SceneClock?,
            lock: Boolean,
            temp: String?,
            description: String?,
            code: Int,
            now: Long = System.currentTimeMillis()
        ): SceneClock? {
            val stamp = key(now, TimeZone.getDefault().getOffset(now))
            val language = I18n.getLang(c)
            var name: String? = null
            try {
                name = Profiles.selection(c).name
            } catch (ignored: Exception) {}

            val full = Scenes.isClock24h(c)
            val style = Scenes.getClockStyle(c)
            val position = if (lock) Scenes.getLockClockPos(c) else Scenes.getCustomClockPos(c)
            if ((
                last != null && last != WALLPAPER && last.matches(
                    stamp, full, lock, style, position,
                    language, name, temp, description, code
                )
                )
            )
                return last
            return SceneClock(
                c, now, stamp, full, lock, style, position, language, name, temp, description, code,
                if (last == WALLPAPER) null else last
            )
        }

        private fun greeting(c: Context, period: Int, profile: String?): String {
            val label: String
            when (period) {
                1 -> label = I18n.s(c, "Good morning", "Günaydın")
                2 -> label = I18n.s(c, "Good afternoon", "İyi günler")
                3 -> label = I18n.s(c, "Good evening", "İyi akşamlar")
                else -> label = I18n.s(c, "Good night", "İyi geceler")
            }
            val name = I18n.profileName(c, profile).orEmpty().trim { it <= ' ' }
            return if (name.isEmpty()) label else label + ", " + name
        }
    }
}
