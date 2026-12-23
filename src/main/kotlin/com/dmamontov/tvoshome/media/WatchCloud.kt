// Ported to Kotlin and modified by dmamontov for tvOS Home.
package com.dmamontov.tvoshome

import android.content.Context
import android.content.SharedPreferences
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URL
import java.util.ArrayList

/**
 * A streaming app's cloud account, as used by the dock's continue-watching popup (WatchPopup).
 * Subclasses: NuvioCloud, StremioCloud. Sign-in is always a QR / device-code flow, so no email
 * or password is ever stored. Every network method blocks: call them off the UI thread.
 */
abstract class WatchCloud(c: Context, prefsName: String) {

    val ctx: Context
    val prefs: SharedPreferences

    // ------------------------------------------------------------------ account

    abstract val isSignedIn: Boolean

    class NotSignedInException(app: String) : Exception("Not signed in to " + app)

    class QrExpiredException(status: String) : Exception("QR login " + status)

    class HttpException(val code: Int, body: String) : Exception("HTTP " + code + ": " + (if (body.length > 200) body.substring(0, 200) else body))

    /** One account profile. {@link #index} starts at 1. */
    class Profile {
        var index: Int = 0
        var name: String? = null
    }

    /** A pending QR login: encode {@link #qrUrl} in the QR; show {@link #userCode} as text. */
    class QrLogin {
        var deviceCode: String? = null
        var userCode: String? = null
        var verificationUrl: String? = null
        var qrUrl: String? = null
        var nonce: String? = null
        var expiresAt: Long = 0
        var intervalMs: Long = 0

        fun expired(): Boolean {
            return System.currentTimeMillis() >= expiresAt
        }
    }

    /** One continue-watching entry. Times are in milliseconds. */
    class Item {
        var contentId: String? = null
        var type: String? = null
        var videoId: String? = null
        var title: String? = null
        var poster: String? = null
        var season: Int = -1
        var episode: Int = -1
        var position: Long = 0
        var duration: Long = 0
        var lastWatched: Long = 0

        /** The previous episode was finished and this one hasn't been started. */
        var upNext: Boolean = false

        val isSeries: Boolean
            get() {
                return "series" == type
            }

        fun fraction(): Double {
            return if (duration > 0) position / duration.toDouble() else 0.0
        }

        /** Base id for lookups: "tt0903747" from "tt0903747:2:4". */
        fun baseId(): String? {
            val c = contentId!!.indexOf(':', if (contentId!!.startsWith("tmdb:")) 5 else 0)
            return if (c >= 0) contentId!!.substring(0, c) else contentId
        }
    }

    init {
        ctx = c.getApplicationContext()
        prefs = ctx.getSharedPreferences(prefsName, Context.MODE_PRIVATE)
    }

    // ------------------------------------------------------------------ the app

    /** Display name, e.g. "Nuvio". */
    abstract fun name(): String

    /** Whether a dock tile with this package gets this popup. */
    abstract fun ownsPackage(pkg: String?): Boolean

    /** Package to open titles in when the tile's own package isn't known. */
    abstract fun defaultPackage(): String

    /** URL that opens the title in the app. */
    abstract fun deepLink(it: Item): String

    /** Key in the app's "settings" prefs for the popup's on/off switch. */
    abstract fun popupPrefKey(): String

    /** Settings switch: off = no popup, no sign-in prompt, no network calls. On by default. */
    fun popupEnabled(): Boolean {
        return ctx.getSharedPreferences("settings", Context.MODE_PRIVATE).getBoolean(popupPrefKey(), true)
    }

    fun setPopupEnabled(on: Boolean) {
        ctx.getSharedPreferences("settings", Context.MODE_PRIVATE).edit().putBoolean(popupPrefKey(), on).apply()
    }

    abstract fun signOut()

    @Throws(Exception::class)
    abstract fun startQrLogin(deviceName: String): QrLogin

    /**
     * Checks a pending QR login once. Returns true when it was approved and the session is saved,
     * false while it is still waiting. Throws {@link QrExpiredException} when a new code is needed.
     */
    @Throws(Exception::class)
    abstract fun pollQrLogin(l: QrLogin): Boolean

    /** Profile whose progress is shown. Apps without profiles always use 1. */
    open fun profile(): Int {
        return 1
    }

    open fun setProfile(index: Int) {}

    /** The account's profiles, sorted by index. Empty for apps without profiles. */
    @Throws(Exception::class)
    open fun profiles(): List<Profile> {
        return ArrayList<Profile>()
    }

    /** Last fetched profiles, or an empty list. */
    open fun loadProfilesCache(): List<Profile> {
        return ArrayList<Profile>()
    }

    // ------------------------------------------------------------------ continue watching

    /** Up to {@code max} in-progress titles (one per movie/show) for one profile, newest first. */
    @Throws(Exception::class)
    abstract fun continueWatching(profile: Int, max: Int): List<Item>

    /** Drops every cached row (on sign-out). */
    fun clearCache(e: SharedPreferences.Editor) {
        e.remove(K_CW)
        for (p in 1..MAX_CACHED_PROFILES) e.remove(cwKey(p))
    }

    /** Last successful result, so the popup has something to show instantly after a restart. */
    fun loadCache(profile: Int): List<Item>? {
        val s = prefs.getString(cwKey(profile), "")
        if (s.isNullOrEmpty()) return null
        return CloudRows.cached(s)
    }

    fun saveCache(profile: Int, items: List<Item>?) {
        try {
            prefs.edit().putString(cwKey(profile), CardWriter.cloud(items!!)).apply()
        } catch (ignored: Exception) {}
    }

    companion object {

        private const val K_CW: String = "cw_cache"
        const val MAX_CACHED_PROFILES: Int = 6

        /** Continue-watching cache key; each profile keeps its own row. */
        private fun cwKey(profile: Int): String {
            return K_CW + "_" + profile
        }

        // ------------------------------------------------------------------ HTTP

        @Throws(Exception::class)
        fun get(url: String): String {
            val con = URL(url).openConnection() as HttpURLConnection
            try {
                con.setConnectTimeout(8000)
                con.setReadTimeout(10000)
                con.setRequestProperty("Accept", "application/json")
                val code = con.getResponseCode()
                if (code != 200) throw HttpException(code, "")
                return read(con.getInputStream())
            } finally
            {
                con.disconnect()
            }
        }

        @Throws(Exception::class)
        fun read(`in`: InputStream): String {
            return CacheFiles.readResponse(`in`)
        }
    }
}
