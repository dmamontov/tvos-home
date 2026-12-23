// Ported to Kotlin and modified by dmamontov for tvOS Home.
package com.dmamontov.tvoshome

import android.content.Context
import android.content.SharedPreferences
import android.net.Uri
import android.util.Base64
import org.json.JSONArray
import org.json.JSONObject
import java.io.InputStream
import java.io.OutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.nio.charset.StandardCharsets
import java.security.SecureRandom
import java.util.ArrayList

/**
 * Nuvio Cloud account access for the dock's "continue watching" popup.
 * Sign-in is the same QR / device flow the Nuvio TV app uses, so no email or password is ever
 * stored here — only the session tokens. Every method blocks: call them off the UI thread.
 *
 * Endpoints: https://nuvio.tv/docs (public API). The three QR-login calls are not in the public
 * docs (same ones the Nuvio TV app and the Home Assistant integration use) and could change.
 */
class NuvioCloud(c: Context) : WatchCloud(c, PREFS) {

    override val isSignedIn: Boolean
        get() {
            return !prefs.getString(K_REFRESH, "").isNullOrEmpty()
        }

    public override fun name(): String {
        return "Nuvio"
    }

    public override fun ownsPackage(pkg: String?): Boolean {
        return pkg != null && pkg.startsWith("com.nuvio.")
    }

    public override fun defaultPackage(): String {
        return "com.nuvio.tv"
    }

    /** Same deep link the app's Suggestions already use for Nuvio. */
    public override fun deepLink(it: WatchCloud.Item): String {
        return "nuvio://detail/" + (if (it.isSeries) "series" else "movie") + "/" + Uri.encode(it.contentId, ":")
    }

    public override fun popupPrefKey(): String {
        return "nuvio_popup"
    }

    /** Nuvio profile 1..6 whose progress is shown. Profile 1 is the main profile. */
    public override fun profile(): Int {
        return prefs.getInt(K_PROFILE, 1)
    }

    public override fun setProfile(index: Int) {
        prefs.edit().putInt(K_PROFILE, Math.max(1, Math.min(MAX_PROFILES, index))).apply()
    }

    /** The account's profiles, sorted by index. Also cached for instant display next time. */
    @Throws(Exception::class)
    public override fun profiles(): List<WatchCloud.Profile> {
        val profiles = CloudProfiles.response(rpc("sync_pull_profiles", JSONObject()))
        prefs.edit().putString(K_PROFILES, profiles.encoded).apply()
        return profiles.rows
    }

    public override fun loadProfilesCache(): List<WatchCloud.Profile> {
        try {
            return CloudProfiles.cached(prefs.getString(K_PROFILES, "[]") ?: "[]")
        } catch (unavailable: Exception) {
            return ArrayList<WatchCloud.Profile>()
        }
    }

    @Synchronized public override fun signOut() {
        val access = prefs.getString(K_ACCESS, "")
        if (!access!!.isEmpty()) {
            try {
                // scope=local ends only tvOS Home's session. The default ("global") would
                // also sign the Nuvio apps out on every device.
                post("/auth/v1/logout?scope=local", null, access)
            } catch (ignored: Exception) {
                // Signing out locally is what matters.
            }
        }
        val e = prefs.edit()
            .remove(K_ACCESS).remove(K_REFRESH).remove(K_EXPIRES).remove(K_PROFILES)
        clearCache(e)
        e.apply()
    }

    // ------------------------------------------------------------------ QR login

    @Throws(Exception::class)
    public override fun startQrLogin(deviceName: String): WatchCloud.QrLogin {
        val raw = ByteArray(24)
        SecureRandom().nextBytes(raw)
        val nonce = Base64.encodeToString(raw, Base64.URL_SAFE or Base64.NO_WRAP or Base64.NO_PADDING)

        val body = JSONObject()
            .put("p_device_nonce", nonce)
            .put("p_redirect_base_url", "https://nuvio.tv/link")
            .put("p_device_type", "tv")
            .put("p_device_name", deviceName)
        val o = JSONArray(post("/rest/v1/rpc/start_device_login_session", body, null)).optJSONObject(0)
        if (o == null) throw IllegalStateException("Nuvio returned no login session")

        val l = WatchCloud.QrLogin()
        l.nonce = nonce
        l.deviceCode = o.getString("device_code")
        l.userCode = o.getString("user_code")
        l.verificationUrl = o.optString("verification_uri", "https://nuvio.tv/link")
        val complete = o.optString("verification_uri_complete", "")
        l.qrUrl = if (complete.isEmpty()) l.verificationUrl + "?code=" + l.userCode else complete
        l.intervalMs = Math.max(2, o.optLong("poll_interval_seconds", 3)) * 1000L
        // The server's codes last 5 minutes; it also reports "expired" itself when polled.
        l.expiresAt = System.currentTimeMillis() + 5 * 60_000L - 5_000L
        return l
    }

    @Synchronized
    @Throws(Exception::class)
    public override fun pollQrLogin(l: WatchCloud.QrLogin): Boolean {
        if (l.expired()) throw WatchCloud.QrExpiredException("expired")
        val body = JSONObject().put("p_code", l.deviceCode).put("p_device_nonce", l.nonce)
        val s = JSONArray(post("/rest/v1/rpc/poll_tv_login_session", body, null)).optJSONObject(0)
        if (s == null) return false
        val next = s.optLong("poll_interval_seconds", 0)
        if (next > 0) l.intervalMs = Math.max(2, next) * 1000L

        val status = s.optString("status", "").lowercase()
        if ("approved" == status) {
            val ex = JSONObject().put("code", l.deviceCode).put("device_nonce", l.nonce)
            saveSession(JSONObject(post("/functions/v1/tv-logins-exchange", ex, null)))
            return true
        }
        if ("expired" == status || "used" == status || "cancelled" == status) {
            throw WatchCloud.QrExpiredException(status)
        }
        return false // "pending"
    }

    // ------------------------------------------------------------------ continue watching

    /** Newest in-progress titles, with title + poster filled in (see {@link #enrich}). */
    @Throws(Exception::class)
    public override fun continueWatching(profile: Int, max: Int): List<WatchCloud.Item> {
        val body = JSONObject().put("p_profile_id", profile).put("p_limit", 200)
        val out = CloudRows.progress(rpc("sync_pull_watch_progress", body), max)
        enrich(profile, out)
        saveCache(profile, out)
        return out
    }

    /**
     * Progress rows carry no title or artwork. Fill them from (1) a small on-device cache,
     * (2) the profile's Nuvio library, (3) Cinemeta for IMDb ids, (4) TMDB for tmdb: ids when a
     * TMDB token is set in the app's Suggestions settings.
     */
    private fun enrich(profile: Int, items: List<WatchCloud.Item>) {
        if (items.isEmpty()) return
        val ids = arrayOfNulls<String>(items.size)
        for (i in ids.indices) ids[i] = items.get(i).baseId()
        val meta = CloudRows.Metadata(prefs.getString(K_META, "{}") ?: "{}", ids)
        var library: Array<String?>? = null
        for (i in items.indices) {
            val it = items.get(i)
            val id = ids[i]
            if (meta.fill(i, it)) continue
            if (library == null) library = libraryTitles(profile, ids)
            var title: String? = library[2 * i]
            var poster = library[2 * i + 1]
            if (title == null || poster.isNullOrEmpty()) {
                try {
                    val alt = if (id!!.startsWith("tt"))
                        cinemeta(it.isSeries, id)
                    else if (id.startsWith("tmdb:")) tmdb(it.isSeries, id.substring(5)) else null
                    if (alt != null) {
                        title = alt[0]
                        poster = alt[1]
                    }
                } catch (ignored: Exception) {
                    // Title stays empty; the card falls back to the content type.
                }
            }
            if (title != null) {
                it.title = title
                it.poster = poster
                meta.update(i, it)
            }
        }
        val updated = meta.changes()
        if (updated != null) prefs.edit().putString(K_META, updated).apply()
    }

    private fun libraryTitles(profile: Int, ids: Array<String?>): Array<String?> {
        try {
            val body = JSONObject().put("p_profile_id", profile).put("p_limit", 500).put("p_offset", 0)
            return CloudRows.library(rpc("sync_pull_library", body), ids)
        } catch (ignored: Exception) {
            return arrayOfNulls<String>(ids.size * 2)
        }
    }

    @Throws(Exception::class)
    private fun tmdb(series: Boolean, tmdbId: String): Array<String>? {
        if (!Suggestions.hasToken(ctx)) return null
        val o = Suggestions.get(ctx, (if (series) "/tv/" else "/movie/") + tmdbId)
        val title = o.optString(if (series) "name" else "title", "")
        val path = if (o.isNull("poster_path")) "" else o.optString("poster_path", "")
        return arrayOf<String>(title, if (path.isEmpty()) "" else "https://image.tmdb.org/t/p/w342" + path)
    }

    // ------------------------------------------------------------------ session + HTTP

    /** Authenticated RPC; refreshes the session once if the access token was rejected. */
    @Throws(Exception::class)
    private fun rpc(name: String, body: JSONObject): String {
        val token = accessToken()
        try {
            return post("/rest/v1/rpc/" + name, body, token)
        } catch (e: WatchCloud.HttpException) {
            if (e.code != 401) throw e
            return post("/rest/v1/rpc/" + name, body, refresh())
        }
    }

    @Synchronized
    @Throws(Exception::class)
    private fun accessToken(): String? {
        if (!isSignedIn) throw WatchCloud.NotSignedInException("Nuvio")
        val access = prefs.getString(K_ACCESS, "")
        if (access!!.isEmpty() || System.currentTimeMillis() > prefs.getLong(K_EXPIRES, 0) - 60_000L) {
            return refresh()
        }
        return access
    }

    @Synchronized
    @Throws(Exception::class)
    private fun refresh(): String {
        val rt = prefs.getString(K_REFRESH, "")
        if (rt!!.isEmpty()) throw WatchCloud.NotSignedInException("Nuvio")
        try {
            val j = JSONObject(
                post(
                    "/auth/v1/token?grant_type=refresh_token",
                    JSONObject().put("refresh_token", rt),
                    null
                )
            )
            saveSession(j)
            return j.getString("access_token")
        } catch (e: WatchCloud.HttpException) {
            // 400/401: the refresh token is dead -> back to signed out (the popup shows the QR again).
            // Anything else (5xx, 429, offline): keep the session and try again later.
            if (e.code == 400 || e.code == 401) {
                prefs.edit().remove(K_ACCESS).remove(K_REFRESH).remove(K_EXPIRES).apply()
                throw WatchCloud.NotSignedInException("Nuvio")
            }
            throw e
        }
    }

    @Throws(Exception::class)
    private fun saveSession(j: JSONObject) {
        val access = j.getString("access_token")
        var refresh = j.optString("refresh_token", "")
        if (refresh.isEmpty()) refresh = prefs.getString(K_REFRESH, "")
        if (refresh.isEmpty()) throw IllegalStateException("Nuvio returned no refresh token")
        val expiresIn = j.optLong("expires_in", 3600)
        prefs.edit()
            .putString(K_ACCESS, access)
            .putString(K_REFRESH, refresh)
            .putLong(K_EXPIRES, System.currentTimeMillis() + expiresIn * 1000L)
            .apply()
    }

    companion object {

        const val BASE: String = "https://api.nuvio.tv"

        /** Nuvio's public client key (published in its API docs; ships inside every Nuvio app). */
        const val KEY: String = "sb_publishable_1Clq8rlTVACkdcZuqr6_AD__xUUC_EN"
        const val PREFS: String = "nuvio_cloud"
        private const val K_ACCESS: String = "access"
        private const val K_REFRESH: String = "refresh"
        private const val K_EXPIRES: String = "expires_at"
        private const val K_PROFILE: String = "profile"
        private const val K_META: String = "meta_cache"
        private const val K_PROFILES: String = "profiles_cache"
        val MAX_PROFILES: Int = WatchCloud.MAX_CACHED_PROFILES

        /** Ignore titles opened for less than a minute; Nuvio itself marks >= 90% as watched. */
        val MIN_POSITION_MS: Long = 60_000L
        const val WATCHED_FRACTION: Double = 0.90

        @Throws(Exception::class)
        private fun cinemeta(series: Boolean, imdbId: String?): Array<String>? {
            val url = "https://v3-cinemeta.strem.io/meta/" + (if (series) "series" else "movie") + "/" + imdbId + ".json"
            val meta = JSONObject(WatchCloud.get(url)).optJSONObject("meta")
            if (meta == null) return null
            return arrayOf<String>(meta.optString("name", ""), meta.optString("poster", ""))
        }

        /** POST to Nuvio. Unauthenticated calls send the public key as the bearer, like Nuvio's own apps. */
        @Throws(Exception::class)
        private fun post(path: String, body: JSONObject?, bearer: String?): String {
            val con = URL(BASE + path).openConnection() as HttpURLConnection
            try {
                con.setRequestMethod("POST")
                con.setConnectTimeout(10000)
                con.setReadTimeout(15000)
                con.setDoOutput(true)
                con.setRequestProperty("apikey", KEY)
                con.setRequestProperty("Authorization", "Bearer " + (if (bearer != null) bearer else KEY))
                con.setRequestProperty("Content-Type", "application/json")
                con.setRequestProperty("Accept", "application/json")
                con.getOutputStream().use({ os -> os.write((if (body != null) body else JSONObject()).toString().toByteArray(StandardCharsets.UTF_8)) })
                val code = con.getResponseCode()
                val `in` = if (code < 400) con.getInputStream() else con.getErrorStream()
                val text = if (`in` == null) "" else WatchCloud.read(`in`)
                if (code < 200 || code >= 300) throw WatchCloud.HttpException(code, text)
                return if (text.isEmpty()) "null" else text
            } finally
            {
                con.disconnect()
            }
        }
    }
}
