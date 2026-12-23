// Ported to Kotlin and modified by dmamontov for tvOS Home.
package com.dmamontov.tvoshome

import android.app.SearchManager
import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.content.pm.PackageManager
import android.content.pm.ResolveInfo
import android.net.Uri
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.nio.charset.StandardCharsets
import java.util.ArrayList
import java.util.HashMap
import java.util.HashSet
import java.util.Locale

/**
 * Search data: titles from JustWatch (every service in India, with each service's link) and
 * Stremio's Cinemeta catalogue, plus the generic matching of a streaming service to the app that
 * plays it. Nothing here touches views; network calls block and run off the UI thread.
 */
object Search {

    const val K_TITLES: String = "search_titles"
    const val K_RECENT: String = "search_recent"
    const val K_APP: String = "search_app_"
    const val JW_IMG: String = "https://images.justwatch.com"
    const val MAX_TITLES: Int = 20
    const val MAX_RECENT: Int = 8
    private const val POSTER_QUERY = "query Find(\$q: String!, \$first: Int!, \$country: Country!, \$language: Language!) { popularTitles(country: \$country, first: \$first, filter: {searchQuery: \$q}) { edges { node { objectType content(country: \$country, language: \$language) { title originalReleaseYear shortDescription posterUrl(profile: S332, format: JPG) backdrops(profile: S1440, format: JPG) { backdropUrl } genres { translation(language: \$language) } externalIds { imdbId } scoring { imdbScore } } } } } }"
    // ------------------------------------------------------------------ titles

    val JW_SEARCH: String = (
        "query S(\$q: String!, \$first: Int!) { popularTitles(country: IN, first: \$first," +
            " filter: {searchQuery: \$q}) { edges { node { objectType" +
            " content(country: IN, language: \"en\") { title originalReleaseYear shortDescription" +
            " posterUrl(profile: S332, format: JPG) backdrops(profile: S1440, format: JPG) { backdropUrl }" +
            " genres { translation(language: \"en\") } externalIds { imdbId } scoring { imdbScore } }" +
            " offers(country: IN, platform: WEB) { monetizationType standardWebURL deeplinkURL(platform: ANDROID_TV)" +
            " package { clearName technicalName icon(profile: S100, format: PNG) } } } } } }"
        )

    /** One way to watch a title: a service, how it is offered, and its links. */
    class Offer {
        var service: String = ""
        var tech: String = ""
        var monetization: String = ""
        var web: String? = ""
        var deeplink: String? = ""
        var icon: String = ""

        /** The app that plays it ("" when none is installed) and the app to get otherwise. */
        var pkg: String? = ""
        var getPkg: String = ""

        fun installed(): Boolean {
            return !pkg!!.isEmpty()
        }

        /** Subscription first, then free, rent and buy (lower is better). */
        fun rank(): Int {
            when (monetization) {
                "FLATRATE" -> return 0
                "FREE" -> return 1
                "ADS" -> return 2
                "RENT" -> return 3
                "BUY" -> return 4
                else -> return 5
            }
        }

        fun label(): String {
            when (monetization) {
                "FLATRATE" -> return "Subscription"
                "FREE" -> return "Free"
                "ADS" -> return "Free with ads"
                "RENT" -> return "Rent"
                "BUY" -> return "Buy"
                "STREMIO" -> return "Add-ons"
                else -> return ""
            }
        }
    }

    class Title {
        var catalogOnly = false
        var title: String = ""
        var type: String = "movie"
        var year: String = ""
        var overview: String? = ""
        var genres: String = ""
        var poster: String = ""
        var backdrop: String = ""
        var imdb: String? = ""
        var rating: Double = 0.toDouble()

        /** One offer per app, best first (installed apps, then subscription before rent/buy). */
        var offers: MutableList<Offer> = ArrayList<Offer>()
    }

    fun prefs(c: Context): SharedPreferences {
        return Suggestions.prefs(c)
    }

    fun titlesEnabled(c: Context): Boolean {
        return prefs(c).getBoolean(K_TITLES, true)
    }

    // ------------------------------------------------------------------ recent searches

    /** This profile's recent searches, newest first. */
    fun recent(c: Context): List<String> {
        try {
            return QueryHistory.read(savedSearches(Profiles.homePrefs(c)))
        } catch (unavailable: RuntimeException) {
            return ArrayList<String>()
        }
    }

    private fun savedSearches(p: SharedPreferences): String {
        try {
            return p.getString(K_RECENT, "[]") ?: "[]"
        } catch (legacy: ClassCastException) {
            return "[]"
        }
    }

    fun remember(c: Context, q: String) {
        var q = q
        q = q.trim({ it <= ' ' })
        if (q.length < 2) return
        val p = Profiles.homePrefs(c)
        val saved = QueryHistory.prepend(savedSearches(p), q)
        p.edit().putString(K_RECENT, saved).apply()
    }

    fun clearRecent(c: Context) {
        Profiles.homePrefs(c).edit().remove(K_RECENT).apply()
    }

    // ------------------------------------------------------------------ text matching

    /** Lower case, letters and digits only (so "Sony LIV" == "sonyliv"). */
    fun norm(s: String): String {
        val low = s.lowercase(Locale.ROOT)
        var start = 0
        while (start < low.length && Character.isLetterOrDigit(low[start])) ++start
        if (start == low.length) return low
        val b = StringBuilder(low.length).append(low, 0, start)
        for (i in start + 1 until low.length) {
            val ch = low[i]
            if (Character.isLetterOrDigit(ch)) b.append(ch)
        }
        return b.toString()
    }

    /**
     * How well a name matches what was typed: 0 starts with it, 1 a word starts with it,
     * 2 contains it, 3 a keyword starts with it; -1 no match.
     */
    fun score(name: String, keywords: String, q: String): Int {
        val n = name.lowercase(Locale.ROOT)
        val query = q.lowercase(Locale.ROOT).trim({ it <= ' ' })
        if (query.isEmpty()) return -1
        if (NativeCore.READY) {
            val result = NativeCore.match(n, keywords, query)
            if (result != -2) return result
        }
        return scoreFallback(n, keywords, query)
    }

    private object Words {
        val RUN: java.util.regex.Pattern = java.util.regex.Pattern.compile("[\\p{L}\\p{N}]+")
    }

    fun scoreFallback(n: String, keywords: String?, query: String): Int {
        if (n.startsWith(query)) return 0
        val name = norm(n)
        val key = norm(query)
        if (name.startsWith(key)) return 0
        val words = Words.RUN.matcher(n)
        while (words.find()) {
            if (words.end() - words.start() >= query.length && n.startsWith(query, words.start())) return 1
        }
        if (key.length >= 2 && name.contains(key)) return 2
        if (keywords != null && query.indexOf(' ') < 0) {
            var pos = 0
            while (pos < keywords.length) {
                if (keywords.startsWith(query, pos)) return 3
                val end = keywords.indexOf(' ', pos)
                if (end < 0) break
                pos = end + 1
            }
        }
        return -1
    }

    /** Only title metadata. Where the user can watch it is up to the selected app. */
    fun posters(c: Context, q: String, request: Request): List<Title> {
        val locale = I18n.locale(c)
        val language = locale.language
        val region = when (language) {
            "ru" -> "RU"
            "tr" -> "TR"
            "hi" -> "IN"
            else -> locale.country.ifEmpty { java.util.Locale.getDefault().country }.ifEmpty { "US" }
        }
        val variables = JSONObject().put("q", q).put("first", 12)
            .put("country", region).put("language", language)
        val text = request.fetch("https://apis.justwatch.com/graphql",
            JSONObject().put("query", POSTER_QUERY).put("variables", variables).toString())
        val rows = SearchRows.read(text, false, false, request).orEmpty()
            .filter { it.title.isNotBlank() && it.poster.startsWith(JW_IMG + "/") }
        for (t in rows) {
            t.catalogOnly = true
            t.offers.clear()
        }
        return rows
    }

    /** Optional legacy JustWatch catalogue, including app installation offers. */
    @Throws(Exception::class)
    fun titles(c: Context, q: String, apps: Apps, request: Request): List<Title>? {
        val vars = JSONObject().put("q", q).put("first", MAX_TITLES)
        val text = request.fetch(
            "https://apis.justwatch.com/graphql",
            JSONObject().put("query", JW_SEARCH).put("variables", vars).toString()
        )
        val out = SearchRows.read(text, false, false, request)
        val groups = OfferGroups()
        val player = if (out!!.isEmpty()) null else installedPlayer(c)
        for (i in out.indices) {
            request.check()
            val t = out.get(i)
            for (j in t.offers.indices) {
                request.check()
                resolve(c, t.offers.get(j), apps)
            }
            t.offers = groups.select(t.offers)
            if (!t.imdb!!.isEmpty()) addStremio(player, t)
        }
        return out
    }

    @Throws(Exception::class)
    fun titlesFallback(text: String, request: Request): List<Title> {
        val res = JSONObject(text)
        val edges = res.getJSONObject("data").getJSONObject("popularTitles").getJSONArray("edges")
        val out = ArrayList<Title>(Math.min(MAX_TITLES, edges.length()))
        for (i in 0 until edges.length()) {
            request.check()
            val n = edges.getJSONObject(i).getJSONObject("node")
            val ct = n.optJSONObject("content")
            if (ct == null) continue
            val t = Title()
            t.title = ct.optString("title")
            t.type = if ("SHOW" == n.optString("objectType")) "tv" else "movie"
            val y = ct.optInt("originalReleaseYear")
            t.year = if (y > 0) (y).toString() else ""
            t.overview = clean(ct.optString("shortDescription"))
            val poster = clean(ct.optString("posterUrl"))
            if (!poster!!.isEmpty()) t.poster = JW_IMG + poster
            val bd = ct.optJSONArray("backdrops")
            if (bd != null && bd.length() > 0) t.backdrop = JW_IMG + bd.getJSONObject(0).optString("backdropUrl")
            val g = ct.optJSONArray("genres")
            if (g != null && g.length() > 0) {
                t.genres = g.getJSONObject(0).optString("translation")
                if (g.length() > 1) t.genres += ", " + g.getJSONObject(1).optString("translation")
            }
            val ids = ct.optJSONObject("externalIds")
            if (ids != null) t.imdb = clean(ids.optString("imdbId"))
            val sc = ct.optJSONObject("scoring")
            if (sc != null) t.rating = sc.optDouble("imdbScore", 0.0)
            if (java.lang.Double.isNaN(t.rating)) t.rating = 0.0
            val offers = n.optJSONArray("offers")
            var j = 0
            while (offers != null && j < offers.length()) {
                val o = offers.getJSONObject(j)
                val p = o.optJSONObject("package")
                if (p == null) {
                    j++
                    continue
                }
                val of = Offer()
                of.service = tidyService(p.optString("clearName"))
                of.tech = p.optString("technicalName")
                of.monetization = o.optString("monetizationType")
                of.web = clean(o.optString("standardWebURL"))
                of.deeplink = clean(o.optString("deeplinkURL"))
                val icon = clean(p.optString("icon"))
                of.icon = if (icon!!.isEmpty()) "" else JW_IMG + icon
                t.offers.add(of)
                j++
            }
            out.add(t)
        }
        return out
    }

    /**
     * Stremio's catalogue search (Cinemeta), for titles JustWatch doesn't list. Only used when
     * Stremio or Nuvio is installed, since those are the only apps that can open them.
     */
    @Throws(Exception::class)
    fun stremio(c: Context, q: String, request: Request): List<Title> {
        val enc = URLEncoder.encode(q, "UTF-8").replace("+", "%20")
        val out = ArrayList<Title>(20)
        for (kind in arrayOf<String>("movie", "series")) {
            val text = request.fetch("https://v3-cinemeta.strem.io/catalog/" + kind + "/top/search=" + enc + ".json", null)
            val rows = SearchRows.read(text, true, kind == "series", request)
            val player = if (rows!!.isEmpty()) null else installedPlayer(c)
            for (i in rows.indices) {
                request.check()
                val t = rows.get(i)
                addStremio(player, t)
                out.add(t)
            }
        }
        return out
    }

    @Throws(Exception::class)
    fun stremioFallback(text: String, series: Boolean, request: Request): List<Title> {
        val metas = JSONObject(text).optJSONArray("metas")
        val out = ArrayList<Title>(10)
        var i = 0
        while (metas != null && i < metas.length() && i < 10) {
            request.check()
            val m = metas.getJSONObject(i)
            val id = m.optString("id")
            if (!id.startsWith("tt")) {
                i++
                continue
            }
            val t = Title()
            t.title = m.optString("name")
            t.type = if (series) "tv" else "movie"
            val yr = m.optString("releaseInfo", m.optString("year"))
            t.year = if (yr.length >= 4) yr.substring(0, 4) else ""
            t.overview = m.optString("description")
            t.poster = m.optString("poster")
            t.backdrop = m.optString("background")
            t.imdb = id
            t.rating = m.optDouble("imdbRating", 0.0)
            if (java.lang.Double.isNaN(t.rating)) t.rating = 0.0
            val g = m.optJSONArray("genres")
            if (g != null && g.length() > 0) {
                t.genres = g.optString(0)
                if (g.length() > 1) t.genres += ", " + g.optString(1)
            }
            out.add(t)
            i++
        }
        return out
    }

    // Each catalogue response gets a fresh snapshot, shared only within that response.
    private fun installedPlayer(c: Context): Suggestions.Provider? {
        if (Suggestions.installed(c, Suggestions.STREMIO.pkg)) return Suggestions.STREMIO
        return if (Suggestions.installed(c, Suggestions.NUVIO.pkg)) Suggestions.NUVIO else null
    }

    fun hasStremioApp(c: Context): Boolean {
        return installedPlayer(c) != null
    }

    /** "Open in Stremio" (or Nuvio) by IMDb id, after the services, when one of them is installed. */
    fun addStremio(p: Suggestions.Provider?, t: Title) {
        if (p == null) return
        val o = Offer()
        o.service = p.name
        o.tech = "stremio"
        o.monetization = "STREMIO"
        o.pkg = p.pkg
        t.offers.add(o)
    }

    fun tidyService(s: String): String {
        return s.replace(" Free with Ads", "").replace(" with Ads", "").replace(" Amazon Channel", "").trim({ it <= ' ' })
    }

    fun clean(s: String?): String? {
        return if (s == null || s == "null") "" else s
    }

    // ------------------------------------------------------------------ services -> apps

    /** Share repeated provider metadata, never an individual film's links. */
    private class Resolved(source: Offer) {
        val tech: String
        val service: String
        val icon: String
        val monetization: String
        val pkg: String
        val getPkg: String

        init {
            tech = source.tech
            service = source.service
            icon = source.icon
            monetization = source.monetization
            pkg = source.pkg!!
            getPkg = source.getPkg
        }

        fun apply(offer: Offer) {
            offer.tech = tech
            offer.pkg = pkg
            offer.getPkg = getPkg
            if (service == offer.service) offer.service = service
            if (icon == offer.icon) offer.icon = icon
            if (monetization == offer.monetization) offer.monetization = monetization
        }
    }

    /** The installed home apps, by normalised label, and the browsers to ignore as handlers. */
    class Apps(capacity: Int) {
        val services: SearchMatches.Services
        private var browsers: Set<String>? = null
        private val resolved: MutableMap<String, Resolved> = HashMap<String, Resolved>()
        private var closed: Boolean = false

        init {
            services = SearchMatches.Services(capacity)
        }

        fun reuse(offer: Offer): Boolean {
            val memo: Resolved?
            synchronized(resolved) {
                memo = resolved.get(offer.tech)
            }
            if (memo == null) return false
            memo.apply(offer)
            return true
        }

        fun remember(offer: Offer) {
            synchronized(resolved) {
                if (!closed) resolved.put(offer.tech, Resolved(offer))
            }
        }

        fun close() {
            // Do not wait on the lock used by browser() for a PackageManager call.
            synchronized(resolved) {
                closed = true
                resolved.clear()
            }
        }

        // Called from the worker only when a handler actually needs classification.
        @Synchronized fun browser(pm: PackageManager, pkg: String): Boolean {
            if (browsers == null) {
                val names = HashSet<String>()
                val web = Intent(Intent.ACTION_VIEW, Uri.parse("https://www.example.com/"))
                for (r in pm.queryIntentActivities(web, 0)) names.add(r.activityInfo.packageName)
                browsers = names
            }
            return browsers!!.contains(pkg)
        }
    }

    fun apps(all: Map<String, MainActivity.AppEntry>): Apps {
        val a = Apps(all.size)
        for (e in all.values) {
            if (e.pkg != null && e.launch != null && !e.key!!.startsWith("special:")) a.services.add(e.label, e.pkg!!)
        }
        return a
    }

    /** Resolve a service by deep link, web handler, previous choice or installed label. */
    fun resolve(c: Context, o: Offer, apps: Apps) {
        if (apps.reuse(o)) return
        val pm = c.getPackageManager()
        var named = ""
        if (!o.deeplink!!.isEmpty()) {
            try {
                val i = Intent.parseUri(o.deeplink, Intent.URI_INTENT_SCHEME)
                if (i.getPackage() != null) named = i.getPackage()!!
                if (named.isEmpty()) {
                    val r = pm.resolveActivity(i, 0)
                    if (r != null && !apps.browser(pm, r.activityInfo.packageName)) named = r.activityInfo.packageName
                }
            } catch (ignored: Exception) {}
        }
        if (!named.isEmpty() && Suggestions.installed(c, named)) o.pkg = named
        if (o.pkg!!.isEmpty() && !o.web!!.isEmpty()) {
            val r = pm.resolveActivity(Intent(Intent.ACTION_VIEW, Uri.parse(o.web)), 0)
            if ((
                r != null && !apps.browser(pm, r.activityInfo.packageName) &&
                    "android" != r.activityInfo.packageName
                )
            )
                o.pkg = r.activityInfo.packageName
        }
        if (o.pkg!!.isEmpty()) {
            val saved = prefs(c).getString(K_APP + o.tech, "")
            if (!saved!!.isEmpty() && Suggestions.installed(c, saved)) o.pkg = saved
        }
        if (o.pkg!!.isEmpty()) o.pkg = apps.services.find(o.service)
        if (o.pkg!!.isEmpty()) {
            // Known services from the recommendations list, by JustWatch's own technical name.
            for (p in Suggestions.PROVIDERS) {
                if (p.jwTech == o.tech && Suggestions.installed(c, p.pkg)) o.pkg = p.pkg
            }
        }
        if (!o.pkg!!.isEmpty()) prefs(c).edit().putString(K_APP + o.tech, o.pkg).apply()
        o.getPkg = if (o.pkg!!.isEmpty()) named else o.pkg!!
        if (o.getPkg.isEmpty()) {
            for (p in Suggestions.PROVIDERS) if (p.jwTech == o.tech) o.getPkg = p.pkg
        }
        apps.remember(o)
    }

    // ------------------------------------------------------------------ opening

    /**
     * Opens the title in the offer's app as directly as it allows: the title's page on the
     * service (in the app), JustWatch's Android TV link, the app's own search, or the app itself.
     */
    fun open(c: Context, t: Title, o: Offer) {
        if (o.monetization == "STREMIO") {
            val it = Suggestions.Item()
            it.type = t.type
            it.link = t.imdb
            it.providerId = Suggestions.STREMIO_ID
            Suggestions.openStremio(c, it, Suggestions.stremioApp(c))
            return
        }
        val pm = c.getPackageManager()
        val tries = ArrayList<Intent>()
        if (!o.web!!.isEmpty()) tries.add(Suggestions.view(o.web, o.pkg))
        if (!o.deeplink!!.isEmpty()) {
            try {
                val i = Intent.parseUri(o.deeplink, Intent.URI_INTENT_SCHEME)
                i.setSelector(null)
                i.setComponent(null)
                i.setPackage(o.pkg)
                tries.add(i)
            } catch (ignored: Exception) {}
        }
        tries.add(Intent(Intent.ACTION_SEARCH).setPackage(o.pkg).putExtra(SearchManager.QUERY, t.title))
        for (i in tries) {
            if (i.resolveActivity(pm) != null && Suggestions.start(c, i)) return
        }
        var launch: Intent? = pm.getLeanbackLaunchIntentForPackage(o.pkg!!)
        if (launch == null) launch = pm.getLaunchIntentForPackage(o.pkg!!)
        if (launch != null) Suggestions.start(c, launch)
    }

    /** The service's app on the Play Store: its exact page when the app is known, else a search for it. */
    fun get(c: Context, o: Offer) {
        val u = if (!o.getPkg.isEmpty())
            Uri.parse("market://details?id=" + o.getPkg)
        else
            Uri.parse("market://search?q=" + Uri.encode(o.service) + "&c=apps")
        if (!Suggestions.start(c, Intent(Intent.ACTION_VIEW, u))) {
            Suggestions.start(
                c,
                Intent(
                    Intent.ACTION_VIEW,
                    Uri.parse(
                        (
                            "https://play.google.com/store/search?q=" +
                                Uri.encode(o.service) + "&c=apps"
                            )
                    )
                )
            )
        }
    }

    // ------------------------------------------------------------------ http

    /** Two workers per query. A completed or cancelled query retains no connections. */
    class Request {
        @Volatile private var cancelled: Boolean = false
        private var titles: HttpURLConnection? = null
        private var catalog: HttpURLConnection? = null

        @Throws(java.io.InterruptedIOException::class)
        fun check() {
            if (cancelled) throw java.io.InterruptedIOException("Search cancelled")
        }

        @Synchronized
        @Throws(java.io.InterruptedIOException::class)
        fun attach(con: HttpURLConnection, post: Boolean) {
            check()
            if (post)
                titles = con
            else
                catalog = con
        }

        @Synchronized fun detach(con: HttpURLConnection) {
            if (titles === con) titles = null
            if (catalog === con) catalog = null
        }

        fun cancel() {
            val first: HttpURLConnection?
            val second: HttpURLConnection?
            synchronized(this) {
                cancelled = true
                first = titles
                second = catalog
                catalog = null
                titles = catalog
            }
            if (first != null) first.disconnect()
            if (second != null) second.disconnect()
        }

        @Throws(Exception::class)
        fun fetch(url: String, body: String?): String {
            check()
            val con = URL(url).openConnection() as HttpURLConnection
            try {
                con.setConnectTimeout(4000)
                con.setReadTimeout(6000)
                if (body != null) {
                    con.setRequestMethod("POST")
                    con.setDoOutput(true)
                    con.setRequestProperty("Content-Type", "application/json")
                }
                attach(con, body != null)
                if (body != null) {
                    con.getOutputStream().use({ out -> out.write(body.toByteArray(StandardCharsets.UTF_8)) })
                }
                val code = con.getResponseCode()
                if (code != 200) throw IllegalStateException("HTTP " + code)
                val text = CacheFiles.readResponse(con.getInputStream())
                check()
                return text
            } finally
            {
                detach(con)
                con.disconnect()
            }
        }
    }
}
