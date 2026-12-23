// Ported to Kotlin and modified by dmamontov for tvOS Home.
package com.dmamontov.tvoshome

import android.content.Context
import android.content.SharedPreferences
import android.net.Uri
import org.json.JSONArray
import org.json.JSONObject
import java.io.InputStream
import java.io.OutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.nio.charset.StandardCharsets
import java.text.SimpleDateFormat
import java.util.ArrayList
import java.util.Locale
import java.util.TimeZone

/**
 * Stremio account access for the dock's "continue watching" popup.
 *
 * Sign-in uses link.stremio.com, the same "link a device" flow Stremio's own TV app uses: the TV
 * shows a code, the phone opens the link and signs in, and the TV receives the session key. Only
 * that key is stored. Continue watching is read from the account's library (the same data the
 * Stremio app syncs), using Stremio's own rule for what counts as "continue watching".
 *
 * Endpoints are the ones stremio-core (Stremio's open-source app core) calls. They aren't a
 * documented public API and could change.
 */
class StremioCloud(c: Context) : WatchCloud(c, PREFS) {

    override val isSignedIn: Boolean
        get() {
            return !prefs.getString(K_AUTH, "").isNullOrEmpty()
        }

    public override fun name(): String {
        return "Stremio"
    }

    public override fun ownsPackage(pkg: String?): Boolean {
        return pkg != null && pkg.startsWith("com.stremio.")
    }

    public override fun defaultPackage(): String {
        return Suggestions.STREMIO.pkg
    }

    /**
     * stremio:///detail/{type}/{id}/{videoId}: for a show this opens the episode that was being
     * watched (its stream list), for a movie the movie's streams.
     */
    public override fun deepLink(it: WatchCloud.Item): String {
        val video = if (it.videoId == null || it.videoId!!.isEmpty()) it.contentId else it.videoId
        return (
            "stremio:///detail/" + Uri.encode(it.type) + "/" + Uri.encode(it.contentId, ":") +
                "/" + Uri.encode(video, ":")
            )
    }

    public override fun popupPrefKey(): String {
        return "stremio_popup"
    }

    @Synchronized public override fun signOut() {
        val auth = prefs.getString(K_AUTH, "")
        if (!auth!!.isEmpty()) {
            try {
                post(API + "logout", JSONObject().put("authKey", auth))
            } catch (ignored: Exception) {
                // Signing out locally is what matters.
            }
        }
        val e = prefs.edit().remove(K_AUTH)
        clearCache(e)
        e.apply()
    }

    // ------------------------------------------------------------------ QR login

    @Throws(Exception::class)
    public override fun startQrLogin(deviceName: String): WatchCloud.QrLogin {
        val r = JSONObject(WatchCloud.get(LINK + "create?type=Create")).optJSONObject("result")
        if (r == null || r.optString("code", "").isNullOrEmpty()) {
            throw IllegalStateException("Stremio returned no link code")
        }
        val l = WatchCloud.QrLogin()
        l.userCode = r.getString("code")
        l.deviceCode = l.userCode
        l.verificationUrl = "https://link.stremio.com"
        l.qrUrl = r.optString("link", l.verificationUrl + "/" + l.userCode)
        l.intervalMs = 3_000L
        // The server doesn't say how long a code lives and answers "pending" and "unknown code"
        // the same way, so ask for a fresh code every few minutes.
        l.expiresAt = System.currentTimeMillis() + 5 * 60_000L
        return l
    }

    @Synchronized
    @Throws(Exception::class)
    public override fun pollQrLogin(l: WatchCloud.QrLogin): Boolean {
        if (l.expired()) throw WatchCloud.QrExpiredException("expired")
        val o = JSONObject(WatchCloud.get(LINK + "read?type=Read&code=" + Uri.encode(l.deviceCode)))
        val r = o.optJSONObject("result")
        val auth = if (r != null) r.optString("authKey", "") else ""
        if (!auth.isEmpty()) {
            prefs.edit().putString(K_AUTH, auth).apply()
            return true
        }
        val err = o.optJSONObject("error")
        if (err != null && err.optInt("code") != LINK_PENDING) {
            throw IllegalStateException("Stremio link: " + err.optString("message"))
        }
        return false // still waiting
    }

    // ------------------------------------------------------------------ continue watching

    @Throws(Exception::class)
    public override fun continueWatching(profile: Int, max: Int): List<WatchCloud.Item> {
        val out = recentLibrary(max)
        saveCache(profile, out)
        return out
    }

    /**
     * The most recently changed library items. datastoreMeta lists every item's id and change
     * time (small); then only the newest ones are fetched in full, instead of the whole library.
     */
    @Throws(Exception::class)
    private fun recentLibrary(max: Int): List<WatchCloud.Item> {
        var ids: JSONArray?
        try {
            val text = request("datastoreMeta", JSONObject().put("collection", "libraryItem"))
            ids = CloudRows.latest(text, RECENT_ITEMS)
            if (ids == null) ids = latestIds(result("datastoreMeta", text) as JSONArray)
        } catch (e: WatchCloud.NotSignedInException) {
            throw e
        } catch (e: Exception) {
            // Unexpected meta format: fall back to the whole library below.
            ids = null
        }

        if (ids != null && ids.length() == 0) return ArrayList<WatchCloud.Item>()
        val body = JSONObject().put("collection", "libraryItem")
            .put("ids", if (ids != null) ids else JSONArray()).put("all", ids == null)
        val text = request("datastoreGet", body)
        val items = CloudRows.stremio(text, max)
        if (items != null) return items
        val r = result("datastoreGet", text)
        return if (r is JSONArray) selectItems(r as JSONArray, max) else ArrayList<WatchCloud.Item>()
    }

    // ------------------------------------------------------------------ HTTP

    @Throws(Exception::class)
    private fun request(method: String, body: JSONObject): String {
        val auth = prefs.getString(K_AUTH, "")
        if (auth!!.isEmpty()) throw WatchCloud.NotSignedInException("Stremio")
        return post(API + method, body.put("authKey", auth))
    }

    @Throws(Exception::class)
    private fun result(method: String, text: String): Any? {
        val o = JSONObject(text)
        val err = o.optJSONObject("error")
        if (err != null) {
            if (err.optInt("code") == SESSION_GONE) {
                // Signed out elsewhere (or the key was revoked): show the QR again.
                val e = prefs.edit().remove(K_AUTH)
                clearCache(e)
                e.apply()
                throw WatchCloud.NotSignedInException("Stremio")
            }
            throw IllegalStateException("Stremio " + method + ": " + err.optString("message"))
        }
        return o.opt("result")
    }

    companion object {

        private const val API: String = "https://api.strem.io/api/"
        private const val LINK: String = "https://link.stremio.com/api/v2/"
        const val PREFS: String = "stremio_cloud"
        private const val K_AUTH: String = "auth_key"

        /** Only the most recently changed library items can be in continue watching; fetch just those. */
        private const val RECENT_ITEMS: Int = 60

        /** link.stremio.com error code while a code is waiting (and for unknown codes). */
        private const val LINK_PENDING: Int = 101

        /** api.strem.io error code for an unknown/expired session key. */
        private const val SESSION_GONE: Int = 1
        fun selectItems(lib: JSONArray, max: Int): List<WatchCloud.Item> {
            val latest = ContentRules.Newest(lib.length(), max)
            for (i in 0 until lib.length()) {
                val o = lib.optJSONObject(i)
                if (o != null && inContinueWatching(o) && !o.optString("_id", "").isNullOrEmpty())
                    latest.add(i, time(o.opt("_mtime")))
            }
            val n = latest.select()
            val out = ArrayList<WatchCloud.Item>(n)
            for (i in 0 until n) {
                val o = lib.optJSONObject(latest.row(i))
                val st = o.optJSONObject("state") ?: continue
                val it = WatchCloud.Item()
                it.contentId = o.optString("_id", "")
                it.type = o.optString("type", "movie")
                it.title = o.optString("name", "")
                it.poster = if (o.isNull("poster")) "" else o.optString("poster", "")
                it.videoId = if (st.isNull("video_id")) "" else st.optString("video_id", "")
                it.position = st.optLong("timeOffset")
                it.duration = st.optLong("duration")
                // Stremio uses a 1 ms offset for the next, unstarted episode.
                it.upNext = it.position <= 1_000L
                if (it.upNext) it.position = 0
                val watched = time(st.opt("lastWatched"))
                it.lastWatched = if (watched > 0) watched else latest.time(i)
                val episode = ContentRules.episode(it.contentId!!, it.videoId)
                it.season = (episode shr 32).toInt()
                it.episode = episode.toInt()
                out.add(it)
            }
            return out
        }

        /**
         * Stremio's rule (stremio-core LibraryItem::is_in_continue_watching): a real library item (or
         * one just watched without adding it) with a playback position. Live channels are skipped.
         */
        private fun inContinueWatching(o: JSONObject?): Boolean {
            val st = o!!.optJSONObject("state")
            if (st == null) return false
            val type = o.optString("type", "")
            if (type == "other" || type == "tv") return false
            val hints = o.optJSONObject("behaviorHints")
            if (hints != null && hints.optBoolean("isLive", false)) return false
            val removed = o.optBoolean("removed", false)
            val temp = o.optBoolean("temp", false)
            return (!removed || temp) && st.optLong("timeOffset") > 0
        }

        fun latestIds(meta: JSONArray): JSONArray {
            val latest = ContentRules.Newest(meta.length(), RECENT_ITEMS)
            for (i in 0 until meta.length()) {
                val m = meta.optJSONArray(i)
                if (m != null && m.length() >= 2) latest.add(i, time(m.opt(1)))
            }
            val ids = JSONArray()
            val n = latest.select()
            for (i in 0 until n) ids.put(meta.optJSONArray(latest.row(i)).optString(0))
            return ids
        }

        /** Stremio times are ISO-8601 strings ("2026-11-02T20:15:31.123Z") or epoch milliseconds. */
        fun time(v: Any?): Long {
            if (v is Number) return (v as Number).toLong()
            if (!(v is String) || (v as String).isEmpty()) return 0
            val s = v as String
            val parsed = ContentRules.time(s, ContentRules.LIBRARY)
            if (parsed != java.lang.Long.MIN_VALUE) return parsed
            return timeFallback(s)
        }

        fun timeFallback(s: String): Long {
            try {
                val f = SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss", Locale.US)
                f.setTimeZone(TimeZone.getTimeZone("UTC"))
                var t = f.parse(s).getTime() // parses the leading part; fraction + "Z" follow
                val dot = s.indexOf('.', 19)
                if (dot == 19) {
                    var end = dot + 1
                    while (end < s.length && end < dot + 4 && Character.isDigit(s[end])) end++
                    val ms = (s.substring(dot + 1, end) + "000").substring(0, 3)
                    t += Integer.parseInt(ms).toLong()
                }
                return t
            } catch (e: Exception) {
                return 0
            }
        }

        @Throws(Exception::class)
        private fun post(url: String, body: JSONObject): String {
            val con = URL(url).openConnection() as HttpURLConnection
            try {
                con.setRequestMethod("POST")
                con.setConnectTimeout(10000)
                con.setReadTimeout(20000)
                con.setDoOutput(true)
                con.setRequestProperty("Content-Type", "application/json")
                con.setRequestProperty("Accept", "application/json")
                con.getOutputStream().use({ os -> os.write(body.toString().toByteArray(StandardCharsets.UTF_8)) })
                val code = con.getResponseCode()
                val `in` = if (code < 400) con.getInputStream() else con.getErrorStream()
                val text = if (`in` == null) "" else WatchCloud.read(`in`)
                if (code < 200 || code >= 300) throw WatchCloud.HttpException(code, text)
                return text
            } finally
            {
                con.disconnect()
            }
        }
    }
}
