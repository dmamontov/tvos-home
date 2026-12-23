// Ported to Kotlin and modified by dmamontov for tvOS Home.
package com.dmamontov.tvoshome

import android.app.SearchManager
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.io.InputStream
import java.io.OutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.nio.charset.StandardCharsets
import java.util.ArrayList
import java.util.Arrays
import java.util.HashSet
import java.util.function.BooleanSupplier

/**
 * Top-shelf suggestions: what's popular in India on the user's streaming services, from TMDB
 * (themoviedb.org). Results and artwork are cached on disk; everything here runs off the UI thread.
 */
object Suggestions {

    const val PREFS: String = "suggestions"
    const val K_ENABLED: String = "enabled"
    const val K_TOKEN: String = "tmdb_token"
    const val K_TYPES: String = "types"
    const val K_PROVIDERS: String = "providers"
    const val K_LANGS: String = "languages"
    const val K_ADVANCE: String = "advance_sec"
    const val K_VERSION: String = "version"
    const val K_SOURCE: String = "source"
    const val K_SHELF: String = "shelf"

    /** What the top shelf shows: recommendations, news, both (alternating) or nothing. */
    const val SHELF_RECS: String = "recs"
    const val SHELF_NEWS: String = "news"
    const val SHELF_BOTH: String = "both"
    const val SHELF_NONE: String = "none"

    /**
     * Recommendation sources: JustWatch needs no key (unofficial API); TMDB needs a token; Stremio
     * is Cinemeta's public top lists, opened in the Stremio or Nuvio app.
     */
    const val SRC_JUSTWATCH: String = "justwatch"
    const val SRC_TMDB: String = "tmdb"
    const val SRC_STREMIO: String = "stremio"
    val MAX_AGE_MS: Long = 2L * 60 * 60 * 1000 // recommendations rotate every 2 hours

    /** POOL titles are fetched per service; PER_SOURCE of them are picked at random each refresh. */
    const val PER_SOURCE: Int = 3
    const val POOL: Int = 20
    const val MAX_ITEMS: Int = 10
    val PROVIDERS: List<Provider> = Arrays.asList<Provider>(
        Provider(8, "Netflix", "com.netflix.ninja", "nfx", "netflix"),
        Provider(119, "Prime Video", "com.amazon.amazonvideo.livingroom", "prv", "amazonprimevideo"),
        Provider(2336, "JioHotstar", "in.startv.hotstar", "jhs", "jiohotstar"),
        Provider(350, "Apple TV", "com.apple.atve.androidtv.appletv", "atp", "appletvplus"),
        Provider(232, "ZEE5", "com.graymatrix.did", "zee", "zee5"),
        Provider(237, "SonyLIV", "com.sonyliv", "snl", "sonyliv")
    )

    /**
     * Apps that open Cinemeta titles by IMDb id. Not streaming services, so they never appear in
     * PROVIDERS; Stremio comes first because it is the one on the Play Store.
     */
    const val STREMIO_ID: Int = -1
    const val NUVIO_ID: Int = -2
    val STREMIO: Provider = Provider(STREMIO_ID, "Stremio", "com.stremio.one", "", "")
    val NUVIO: Provider = Provider(NUVIO_ID, "Nuvio", "com.nuvio.tv", "", "")

    /** Original-language filters offered in settings (TMDB ISO 639-1 codes). */
    val LANG_CODES: Array<String> = arrayOf<String>("hi", "en", "ta", "te", "ml", "kn", "bn", "mr")
    val LANG_NAMES: Array<String> = arrayOf<String>("Hindi", "English", "Tamil", "Telugu", "Malayalam", "Kannada", "Bengali", "Marathi")

    val JW_QUERY: String = (
        "query P(\$country: Country!, \$language: Language!, \$first: Int!, \$filter: TitleFilter) {" +
            " popularTitles(country: \$country, filter: \$filter, first: \$first, sortBy: POPULAR, sortRandomSeed: 0) {" +
            " edges { node { id objectType content(country: \$country, language: \$language) {" +
            " title originalReleaseYear shortDescription genres { shortName } backdrops { backdropUrl } scoring { imdbScore } }" +
            " offers(country: \$country, platform: WEB) { standardWebURL package { technicalName } } } } } }"
        )

    /** A streaming service available in India: TMDB provider id, display name, Android TV package. */
    class Provider(val id: Int, val name: String, val pkg: String, val jwShort: String, val jwTech: String)

    class Item {
        var id: Int = 0
        var providerId: Int = 0
        var type: String? = null
        var title: String? = null
        var overview: String? = null
        var backdrop: String? = null
        var logo: String? = null
        var year: String? = null
        var genres: String? = null

        // Worker-only result. The published logo field remains stable while
        // MainActivity compares two successive lists on the UI thread.
        var fetchedLogo: String? = null

        /** Exact title page on the service (JustWatch), opened directly in the app when it supports it. */
        var link: String? = ""

        /** Continue Watching entries: the app that played it, its store key, and progress. */
        var pkg: String? = ""
        var key: String? = ""
        var progress: Float = -1f
        var remainingMin: Int = -1
        var rating: Double = 0.toDouble()

        /** News: when the story was published (ms), for "2 h ago". */
        var published: Long = 0

        @Throws(Exception::class)
        fun toJson(): JSONObject {
            return JSONObject().put("id", id).put("providerId", providerId).put("type", type)
                .put("title", title).put("overview", overview).put("backdrop", backdrop)
                .put("logo", if (logo == null) "" else logo).put("year", year).put("genres", genres).put("rating", rating)
                .put("link", link).put("pub", published)
        }

        fun provider(): Provider? {
            for (p in PROVIDERS) if (p.id == providerId) return p
            return null
        }

        /** The app that opens this title: its service, or for Stremio titles whichever player is installed. */
        fun provider(c: Context): Provider? {
            return if (providerId == STREMIO_ID) stremioApp(c) else provider()
        }

        companion object {

            fun fromJson(o: JSONObject): Item {
                val i = Item()
                i.id = o.optInt("id")
                i.providerId = o.optInt("providerId")
                i.type = o.optString("type")
                i.title = o.optString("title")
                i.overview = o.optString("overview")
                i.backdrop = o.optString("backdrop")
                i.logo = o.optString("logo")
                if (i.logo!!.isEmpty()) i.logo = null
                i.year = o.optString("year")
                i.genres = o.optString("genres")
                i.rating = o.optDouble("rating", 0.0)
                i.link = o.optString("link")
                i.published = o.optLong("pub")
                return i
            }
        }
    }

    // ------------------------------------------------------------------ settings

    fun prefs(c: Context): SharedPreferences {
        return c.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
    }

    /** What this profile's top shelf shows (each profile chooses; older global setting as fallback; off by default). */
    fun shelf(c: Context): String? {
        val own = Profiles.homePrefs(c).getString(K_SHELF, null)
        if (own != null) return own
        val p = prefs(c)
        if (!p.contains(K_SHELF)) return SHELF_NONE
        return p.getString(K_SHELF, SHELF_NONE)
    }

    fun setShelf(c: Context, value: String) {
        Profiles.homePrefs(c).edit().putString(K_SHELF, value).apply()
        changed(c)
    }

    /** Recommendations and/or news for this profile, as two switches. */
    fun setShelf(c: Context, recs: Boolean, news: Boolean) {
        setShelf(c, if (recs && news) SHELF_BOTH else if (recs) SHELF_RECS else if (news) SHELF_NEWS else SHELF_NONE)
    }

    fun showRecs(c: Context): Boolean {
        val s = shelf(c)
        return s == SHELF_RECS || s == SHELF_BOTH
    }

    fun showNews(c: Context): Boolean {
        val s = shelf(c)
        return s == SHELF_NEWS || s == SHELF_BOTH
    }

    fun enabled(c: Context): Boolean {
        return shelf(c) != SHELF_NONE
    }

    fun source(c: Context): String {
        return prefs(c).getString(K_SOURCE, SRC_JUSTWATCH) ?: SRC_JUSTWATCH
    }

    /** Stremio when installed (or neither is), else Nuvio. */
    fun stremioApp(c: Context): Provider {
        return if (!installed(c, STREMIO.pkg) && installed(c, NUVIO.pkg)) NUVIO else STREMIO
    }

    fun sourceName(s: String): String {
        return if (s == SRC_TMDB) "TMDB" else if (s == SRC_STREMIO) "Stremio" else "JustWatch"
    }

    /** Whether the chosen source is usable right now (JustWatch and Stremio always; TMDB once a token is set). */
    fun ready(c: Context): Boolean {
        return showNews(c) || source(c) != SRC_TMDB || hasToken(c)
    }

    fun hasToken(c: Context): Boolean {
        return !prefs(c).getString(K_TOKEN, "")!!.trim({ it <= ' ' }).isEmpty()
    }

    /** "both", "movie" or "tv". */
    fun types(c: Context): String {
        return prefs(c).getString(K_TYPES, "both") ?: "both"
    }

    fun providers(c: Context): Set<String> {
        val def = HashSet<String>()
        for (p in PROVIDERS) def.add((p.id).toString())
        return HashSet<String>(prefs(c).getStringSet(K_PROVIDERS, def).orEmpty())
    }

    fun languages(c: Context): Set<String> {
        return HashSet<String>(prefs(c).getStringSet(K_LANGS, HashSet<String>()).orEmpty())
    }

    fun advanceSeconds(c: Context): Int {
        return prefs(c).getInt(K_ADVANCE, 8)
    }

    /** Bumped on every settings change so the home screen knows to refetch. */
    @Synchronized fun changed(c: Context) {
        val p = prefs(c)
        p.edit().putInt(K_VERSION, p.getInt(K_VERSION, 0) + 1).apply()
        cacheFile(c).delete()
    }

    fun version(c: Context): Int {
        return prefs(c).getInt(K_VERSION, 0)
    }

    // ------------------------------------------------------------------ data

    /** One cache per content mix, so profiles with different choices don't overwrite each other. */
    fun cacheFile(c: Context): File {
        return cacheFile(c, shelf(c))
    }

    private fun cacheFile(c: Context, selection: String?): File {
        return File(c.getFilesDir(), "suggestions_" + selection + ".json")
    }

    fun cached(c: Context): ShelfCache? {
        val maxAge = if (showNews(c)) Math.min(News.refreshMinutes(c) * 60000L, MAX_AGE_MS) else MAX_AGE_MS
        return ShelfCache.read(cacheFile(c), maxAge, System.currentTimeMillis())
    }

    /** Fetches fresh suggestions from the chosen source (blocking; call off the UI thread). */
    @Throws(Exception::class)
    fun fetch(c: Context, selection: String, revision: Int, active: BooleanSupplier): List<Item>? {
        val recommendations = SHELF_RECS == selection || SHELF_BOTH == selection
        val stories = SHELF_NEWS == selection || SHELF_BOTH == selection
        var recs = emptyList<Item>()
        var news = emptyList<Item>()
        var err: Exception? = null
        if (recommendations && (source(c) != SRC_TMDB || hasToken(c))) {
            try {
                recs = fetchRecs(c, active)
            } catch (e: Exception) {
                err = e
            }
        }
        if (!active.getAsBoolean()) return emptyList<Item>()
        if (stories) news = News.fetch(c, if (recommendations) 6 else MAX_ITEMS + 2, active)
        if (!active.getAsBoolean()) return emptyList<Item>()
        val out = ShelfCache.combine(recs, news, true)
        android.util.Log.i("TvHome", "top shelf: " + recs.size + " recommendations, " + news.size + " news")
        if (out!!.isEmpty() && err != null) throw err
        // A refresh or profile change can happen during network I/O. Publish
        // only a complete file, under the original mix, at the same revision.
        if (revision != version(c) || selection != shelf(c)) return out
        val target = cacheFile(c, selection)
        val part = File.createTempFile("shelf-", ".part", c.getFilesDir())
        try {
            FileOutputStream(part).use({ os -> os.write(CardWriter.shelf(out)) })
            synchronized(Suggestions) {
                if ((
                    active.getAsBoolean() && revision == version(c) && selection == shelf(c) &&
                        !part.renameTo(target)
                    )
                )
                    throw java.io.IOException("Cannot publish shelf")
            }
        } finally
        {
            part.delete()
        }
        return out
    }

    /** Recommendations from the chosen source, interleaved across services. */
    @Throws(Exception::class)
    private fun fetchRecs(c: Context, active: BooleanSupplier): List<Item> {
        val from = source(c)
        val rows = FeedRows(java.util.concurrent.ThreadLocalRandom.current().nextLong())
        if (from == SRC_TMDB)
            fetchTmdb(c, rows, active)
        else if (from == SRC_STREMIO)
            fetchStremio(c, rows, active)
        else
            fetchJustWatch(c, rows, active)
        return if (active.getAsBoolean()) rows.pick() else emptyList<Item>()
    }

    /** What's popular in India per service, from JustWatch's public GraphQL endpoint (no key). */
    @Throws(Exception::class)
    private fun fetchJustWatch(c: Context, rows: FeedRows, active: BooleanSupplier) {
        val t = types(c)
        val kinds = if (t == "both") Arrays.asList<String>("tv", "movie") else Arrays.asList<String>(t)
        val provs = providers(c)
        for (p in PROVIDERS) {
            if (!provs.contains((p.id).toString())) continue
            for (kind in kinds) {
                if (!active.getAsBoolean()) return
                val filter = JSONObject()
                    .put("packages", JSONArray().put(p.jwShort))
                    .put("objectTypes", JSONArray().put(if (kind == "tv") "SHOW" else "MOVIE"))
                    .put("monetizationTypes", JSONArray().put("FLATRATE").put("FREE").put("ADS"))
                val vars = JSONObject().put("country", "IN").put("language", "en")
                    .put("first", POOL).put("filter", filter)
                val body = JSONObject().put("query", JW_QUERY).put("variables", vars)
                val json = post("https://apis.justwatch.com/graphql", body.toString())
                rows.add(json, FeedRows.JUSTWATCH, p, kind, null)
            }
        }
    }

    @Throws(Exception::class)
    fun justWatchFallback(json: String, p: Provider, kind: String): List<Item> {
        val res = JSONObject(json)
        val edges = res.getJSONObject("data").getJSONObject("popularTitles").getJSONArray("edges")
        val list = ArrayList<Item>()
        var i = 0
        while (i < edges.length() && list.size < POOL) {
            val n = edges.getJSONObject(i).getJSONObject("node")
            val ct = n.getJSONObject("content")
            val bds = ct.optJSONArray("backdrops")
            if (bds == null || bds.length() == 0) {
                i++
                continue
            }
            val it = Item()
            it.id = Math.abs(n.optString("id").hashCode())
            it.type = kind
            it.providerId = p.id
            it.title = ct.optString("title")
            it.overview = ct.optString("shortDescription")
            it.backdrop = justWatchImage(bds.getJSONObject(0).getString("backdropUrl"))
            it.logo = ""
            val y = ct.optInt("originalReleaseYear", 0)
            it.year = if (y > 0) (y).toString() else ""
            val sc = ct.optJSONObject("scoring")
            it.rating = if (sc == null) 0.0 else sc.optDouble("imdbScore", 0.0)
            it.genres = jwGenres(ct.optJSONArray("genres"))
            val offers = n.optJSONArray("offers")
            var k = 0
            while (offers != null && k < offers.length()) {
                val o = offers.getJSONObject(k)
                if (p.jwTech == o.getJSONObject("package").optString("technicalName")) {
                    it.link = o.optString("standardWebURL")
                    break
                }
                k++
            }
            list.add(it)
            i++
        }
        return list
    }

    fun justWatchImage(path: String): String {
        return "https://images.justwatch.com" + path.replace("{profile}", "s1440").replace("{format}", "jpg")
    }

    fun jwGenre(code: String): String? {
        when (code) {
            "act" -> return "Action"
            "ani" -> return "Animation"
            "cmy" -> return "Comedy"
            "crm" -> return "Crime"
            "doc" -> return "Documentary"
            "drm" -> return "Drama"
            "fml" -> return "Family"
            "fnt" -> return "Fantasy"
            "hst" -> return "History"
            "hrr" -> return "Horror"
            "msc" -> return "Music"
            "trl" -> return "Thriller"
            "rma" -> return "Romance"
            "scf" -> return "Sci-Fi"
            "spt" -> return "Sport"
            "war" -> return "War"
            "wsn" -> return "Western"
            "rly" -> return "Reality"
            else -> return null
        }
    }

    fun jwGenres(g: JSONArray?): String? {
        var first: String? = null
        var i = 0
        while (g != null && i < g.length()) {
            val name = jwGenre(g.optJSONObject(i).optString("shortName"))
            if (name == null) {
                i++
                continue
            }
            if (first != null) return first + " \u00b7 " + name
            first = name
            i++
        }
        return if (first == null) "" else first
    }

    @Throws(Exception::class)
    private fun post(url: String, json: String): String {
        val con = URL(url).openConnection() as HttpURLConnection
        con.setConnectTimeout(8000)
        con.setReadTimeout(12000)
        con.setDoOutput(true)
        con.setRequestMethod("POST")
        con.setRequestProperty("Content-Type", "application/json")
        con.setRequestProperty("User-Agent", "Mozilla/5.0 (Linux; Android TV)")
        try {
            con.getOutputStream().use({ os -> os.write(json.toByteArray(StandardCharsets.UTF_8)) })
            val code = con.getResponseCode()
            if (code != 200) throw IllegalStateException("HTTP " + code)
            return CacheFiles.readResponse(con.getInputStream())
        } finally
        {
            con.disconnect()
        }
    }

    /**
     * Stremio's Cinemeta "Popular" lists (public, no key): one per kind. Backdrops and logos are
     * absolute metahub.space URLs; the IMDb id goes in link for the deep link.
     */
    @Throws(Exception::class)
    private fun fetchStremio(c: Context, rows: FeedRows, active: BooleanSupplier) {
        val t = types(c)
        val kinds = if (t == "both") Arrays.asList<String>("tv", "movie") else Arrays.asList<String>(t)
        for (kind in kinds) {
            if (!active.getAsBoolean()) return
            val url = "https://v3-cinemeta.strem.io/catalog/" + (if (kind == "tv") "series" else "movie") + "/top.json"
            val con = URL(url).openConnection() as HttpURLConnection
            con.setConnectTimeout(8000)
            con.setReadTimeout(20000)
            val json: String
            try {
                if (con.getResponseCode() != 200) throw IllegalStateException("Cinemeta HTTP " + con.getResponseCode())
                json = CacheFiles.readResponse(con.getInputStream())
            } finally
            {
                con.disconnect()
            }
            rows.add(json, FeedRows.CINEMETA, STREMIO, kind, null)
        }
    }

    @Throws(Exception::class)
    fun cinemetaFallback(json: String, kind: String): List<Item> {
        val metas = JSONObject(json).optJSONArray("metas")
        val list = ArrayList<Item>()
        var i = 0
        while (metas != null && i < metas.length() && list.size < POOL) {
            val m = metas.getJSONObject(i)
            val id = m.optString("id")
            val backdrop = m.optString("background")
            if (!id.startsWith("tt") || backdrop.isEmpty()) {
                i++
                continue
            }
            val it = Item()
            it.id = id.hashCode()
            it.type = kind
            it.providerId = STREMIO_ID
            it.title = m.optString("name")
            it.overview = m.optString("description")
            it.backdrop = backdrop
            it.logo = m.optString("logo")
            val year = m.optString("releaseInfo", m.optString("year"))
            it.year = if (year.length >= 4) year.substring(0, 4) else ""
            it.rating = m.optDouble("imdbRating", 0.0)
            val g = m.optJSONArray("genres")
            it.genres = if (g == null || g.length() == 0)
                ""
            else if (g.length() == 1)
                g.optString(0)
            else
                g.optString(0) + ", " + g.optString(1)
            it.link = id
            list.add(it)
            i++
        }
        return list
    }

    @Throws(Exception::class)
    private fun fetchTmdb(c: Context, rows: FeedRows, active: BooleanSupplier) {
        var movieGenres: FeedRows.Genres? = null
        var tvGenres: FeedRows.Genres? = null
        val t = types(c)
        val kinds = if (t == "both") Arrays.asList<String>("tv", "movie") else Arrays.asList<String>(t)
        val provs = providers(c)
        val langs = languages(c)
        val originalLanguage = if (langs.isEmpty())
            ""
        else
            ("&with_original_language=" + URLEncoder.encode(langs.joinToString("|"), "UTF-8"))

        // One popular list per (service, kind), then interleave so every service gets a turn.
        for (p in PROVIDERS) {
            if (!provs.contains((p.id).toString())) continue
            for (kind in kinds) {
                if (!active.getAsBoolean()) return
                if ("tv" == kind) {
                    if (tvGenres == null) tvGenres = genres(c, "tv")
                } else if (movieGenres == null) {
                    movieGenres = genres(c, "movie")
                }
                if (!active.getAsBoolean()) return
                val q = StringBuilder("/discover/").append(kind)
                    .append("?watch_region=IN&with_watch_monetization_types=flatrate&sort_by=popularity.desc")
                    .append("&language=en-IN&include_adult=false&with_watch_providers=").append(p.id)
                q.append(originalLanguage)
                val json = getText(c, q.toString())
                rows.add(json, FeedRows.TMDB, p, kind, if (kind == "tv") tvGenres else movieGenres)
            }
        }
    }

    @Throws(Exception::class)
    fun tmdbFallback(json: String, p: Provider, kind: String, names: FeedRows.Genres): List<Item> {
        val results = JSONObject(json).optJSONArray("results")
        val list = ArrayList<Item>()
        var i = 0
        while (results != null && i < results.length() && list.size < POOL) {
            val r = results.getJSONObject(i)
            val backdrop = r.optString("backdrop_path", "")
            if (backdrop.isEmpty() || backdrop == "null") {
                i++
                continue
            }
            val it = Item()
            it.id = r.getInt("id")
            it.type = kind
            it.providerId = p.id
            it.title = r.optString(if (kind == "tv") "name" else "title")
            it.overview = r.optString("overview")
            it.backdrop = backdrop
            val date = r.optString(if (kind == "tv") "first_air_date" else "release_date", "")
            it.year = if (date.length >= 4) date.substring(0, 4) else ""
            it.rating = r.optDouble("vote_average", 0.0)
            it.genres = genreNames(r.optJSONArray("genre_ids"), names)
            list.add(it)
            i++
        }
        return list
    }

    /** Title-treatment logo for an item (English preferred), fetched once and cached in the list. */
    fun logoFor(c: Context, it: Item): String? {
        if (it.logo != null) return it.logo
        if (it.fetchedLogo != null) return it.fetchedLogo
        if (source(c) != SRC_TMDB) return ""
        try {
            it.fetchedLogo = FeedRows.logo(getText(c, "/" + it.type + "/" + it.id + "/images?include_image_language=en,hi,null"))
        } catch (e: Exception) {
            it.fetchedLogo = ""
        }

        return it.fetchedLogo
    }

    @Throws(Exception::class)
    fun logoFallback(json: String): String {
        val logos = JSONObject(json).optJSONArray("logos")
        var best = ""
        var i = 0
        while (logos != null && i < logos.length()) {
            val l = logos.getJSONObject(i)
            if (best.isEmpty() || "en" == l.optString("iso_639_1")) {
                best = l.optString("file_path")
                if ("en" == l.optString("iso_639_1")) break
            }
            i++
        }
        return best
    }

    fun genres(c: Context, kind: String): FeedRows.Genres? {
        val f = File(c.getFilesDir(), "genres_" + kind + ".json")
        try {
            if (f.isFile()) {
                try {
                    return FeedRows.genres(CacheFiles.readPrivate(f))
                } catch (invalid: Exception) {
                    // A previous interrupted write may have left a partial dictionary.
                }
            }
            val json = getText(c, "/genre/" + kind + "/list?language=en")
            val table = FeedRows.genres(json)
            var part: File? = null
            try {
                part = File.createTempFile("genres-", ".part", c.getFilesDir())
                FileOutputStream(part).use({ os -> os.write(json.toByteArray(StandardCharsets.UTF_8)) })
                part!!.renameTo(f)
            } catch (ignored: java.io.IOException) {
                // The current refresh can still show the downloaded labels.
            } finally
            {
                if (part != null) part.delete()
            }
            return table
        } catch (e: Exception) {
            return FeedRows.Genres.EMPTY
        }
    }

    fun displayGenre(n: String): String {
        return n.replace("Action & Adventure", "Action").replace("Sci-Fi & Fantasy", "Sci-Fi")
    }

    fun genreNames(ids: JSONArray?, names: FeedRows.Genres): String? {
        var first: String? = null
        var i = 0
        while (ids != null && i < ids.length()) {
            val n = names.find(ids.optInt(i))
            if (n == null) {
                i++
                continue
            }
            if (first != null) return first + " \u00b7 " + n
            first = n
            i++
        }
        return if (first == null) "" else first
    }

    /** TMDB GET. Accepts either a v4 read-access token (eyJ\u2026) or a v3 API key. */
    @Throws(Exception::class)
    fun get(c: Context, path: String): JSONObject {
        return JSONObject(getText(c, path))
    }

    @Throws(Exception::class)
    private fun getText(c: Context, path: String): String {
        val token = prefs(c).getString(K_TOKEN, "")!!.trim({ it <= ' ' })
        if (token.isEmpty()) throw IllegalStateException("No TMDB token")
        var url = "https://api.themoviedb.org/3" + path
        val bearer = token.startsWith("eyJ")
        if (!bearer) url += (if (url.contains("?")) "&" else "?") + "api_key=" + URLEncoder.encode(token, "UTF-8")
        val con = URL(url).openConnection() as HttpURLConnection
        con.setConnectTimeout(8000)
        con.setReadTimeout(10000)
        con.setRequestProperty("Accept", "application/json")
        if (bearer) con.setRequestProperty("Authorization", "Bearer " + token)
        try {
            val code = con.getResponseCode()
            if (code != 200) throw IllegalStateException("TMDB HTTP " + code)
            return CacheFiles.readResponse(con.getInputStream())
        } finally
        {
            con.disconnect()
        }
    }

    // ------------------------------------------------------------------ images

    fun shelfPath(c: Context, item: Item, path: String?, size: String): String? {
        if (path == null || !path.startsWith("/") || !item.pkg!!.isEmpty()) return path
        return ShelfArt.path(path, size, SRC_TMDB == source(c), item)
    }

    @JvmOverloads fun image(c: Context, path: String?, size: String, maxWidth: Int, mutable: Boolean = false): Bitmap? {
        var path = path
        if (path == null || path.isEmpty()) return null
        if (path.startsWith("file://")) {
            path = Uri.parse(path).getPath()
            if (path == null || path.isEmpty()) return null
        }
        if (path.startsWith("content://") || path.startsWith("android.resource://")) {
            try {
                c.getContentResolver().openInputStream(Uri.parse(path)).use({ `in` -> return if (`in` == null) null else decodeProvider(`in`, maxWidth, mutable) })
            } catch (e: Exception) {
                return null
            }
        }
        if (!path.startsWith("/")) {
            val f = prefetchImage(c, path, size)
            if (f == null) return null
            path = f.getPath()
        }
        val o = BitmapFactory.Options()
        o.inJustDecodeBounds = true
        BitmapFactory.decodeFile(path, o)
        if (o.outWidth <= 0 || o.outHeight <= 0) return null
        preparePixels(o, maxWidth, mutable)
        return BitmapFactory.decodeFile(path, o)
    }

    @Throws(java.io.IOException::class)
    fun decodeProvider(source: InputStream?, maxWidth: Int, mutable: Boolean): Bitmap? {
        // A provider can return a one-shot pipe. Replay only the bytes read
        // for dimensions, then let the decoder consume the rest directly.
        val `in` = ImageInput.provider(source, false)
        `in`.beginBounds()
        val o = BitmapFactory.Options()
        o.inJustDecodeBounds = true
        BitmapFactory.decodeStream(`in`, null, o)
        if (o.outWidth <= 0 || o.outHeight <= 0) return null
        if (!`in`.rewindForPixels()) return null
        preparePixels(o, maxWidth, mutable)
        return BitmapFactory.decodeStream(`in`, null, o)
    }

    private fun preparePixels(o: BitmapFactory.Options, maxWidth: Int, mutable: Boolean) {
        o.inSampleSize = DisplayRules.sample(o.outWidth, o.outHeight, maxWidth, 0)
        o.inJustDecodeBounds = false
        o.inMutable = mutable
    }

    // Warm the same disk entry without allocating an unused bitmap. Local
    // files and provider images have never had a disk entry here.
    fun prefetchImage(c: Context, path: String?, size: String): File? {
        if ((
            path == null || path.isEmpty() || path.startsWith("/") || path.startsWith("file://") ||
                path.startsWith("content://") || path.startsWith("android.resource://")
            )
        )
            return null
        try {
            val dir = File(c.getCacheDir(), "tmdb")
            dir.mkdirs()
            val abs = path.startsWith("http")
            val f = File(dir, (if (abs) "u" + Integer.toHexString(path.hashCode()) else size + "_" + path.replace("/", "")) + ".img")
            if (!f.exists()) {
                val con = URL(if (abs) path else "https://image.tmdb.org/t/p/" + size + path).openConnection() as HttpURLConnection
                con.setInstanceFollowRedirects(true)
                con.setConnectTimeout(8000)
                con.setReadTimeout(15000)
                con.setRequestProperty("User-Agent", "Mozilla/5.0 (Linux; Android 11; Android TV) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/122.0.0.0 Safari/537.36")
                try {
                    if (con.getResponseCode() != 200) return null
                    con.getInputStream().use({ input -> CacheFiles.storeImage(input, f) })
                } finally
                {
                    con.disconnect()
                }
            }
            return f
        } catch (e: Exception) {
            return null
        }
    }

    // ------------------------------------------------------------------ deep links

    fun installedRecent(c: Context): List<String> {
        val recent = c.getSharedPreferences("clean", Context.MODE_PRIVATE).getString("recent", "")
        val packages = PackageLists.parse(recent, PackageLists.RECENT)
        val result = ArrayList<String>(packages!!.size)
        for (pkg in packages) if (pkg != null && installed(c, pkg)) result.add(pkg)
        return result
    }

    fun installed(c: Context, pkg: String?): Boolean {
        try {
            c.getPackageManager().getPackageInfo(pkg!!, 0)
            return true
        } catch (e: PackageManager.NameNotFoundException) {
            return false
        }
    }

    /**
     * Opens the title in its streaming app as directly as the app allows: the app's own search
     * for the title (search intent, then its web-search link), falling back to launching the app,
     * and to its Play Store page when it isn't installed. TMDB has no per-service title ids, so
     * search is the most precise link available.
     */
    fun open(c: Context, it: Item) {
        val p = it.provider(c)
        if (p == null) return
        if (!installed(c, p.pkg)) {
            start(c, Intent(Intent.ACTION_VIEW, Uri.parse("market://details?id=" + p.pkg)))
            return
        }
        if (it.providerId == STREMIO_ID) {
            openStremio(c, it, p)
            return
        }
        val q = it.title
        val tries = ArrayList<Intent>()
        if (it.link != null && !it.link!!.isEmpty()) tries.add(view(it.link, p.pkg))
        val search = Intent(Intent.ACTION_SEARCH).setPackage(p.pkg).putExtra(SearchManager.QUERY, q)
        tries.add(search)
        var enc: String
        try {
            enc = URLEncoder.encode(q, "UTF-8")
        } catch (e: Exception) {
            enc = q!!
        }

        when (p.id) {
            8 -> tries.add(view("https://www.netflix.com/search?q=" + enc, p.pkg))
            119 -> tries.add(view("https://www.primevideo.com/search/?phrase=" + enc, p.pkg))
            2336 -> tries.add(view("https://www.hotstar.com/in/search?q=" + enc, p.pkg))
            350 -> tries.add(view("https://tv.apple.com/search?term=" + enc, p.pkg))
            232 -> tries.add(view("https://www.zee5.com/search?q=" + enc, p.pkg))
            237 -> tries.add(view("https://www.sonyliv.com/search?searchTerm=" + enc, p.pkg))
            else -> {}
        }
        val pm = c.getPackageManager()
        for (i in tries) {
            if (i.resolveActivity(pm) != null && start(c, i)) return
        }
        var launch: Intent? = pm.getLeanbackLaunchIntentForPackage(p.pkg)
        if (launch == null) launch = pm.getLaunchIntentForPackage(p.pkg)
        if (launch != null) start(c, launch)
    }

    /**
     * Stremio titles open on their detail page: Stremio takes stremio:///detail/{type}/{id}/{videoId},
     * Nuvio takes nuvio://detail/{type}/{id} (its stremio:// handler only installs add-ons).
     */
    fun openStremio(c: Context, it: Item, p: Provider?) {
        val type = if (it.type == "tv") "series" else "movie"
        val url = if (p!!.id == NUVIO_ID)
            "nuvio://detail/" + type + "/" + it.link
        else
            "stremio:///detail/" + type + "/" + it.link + (if (type == "movie") "/" + it.link!! else "")
        val pm = c.getPackageManager()
        val i = view(url, p.pkg)
        if (i.resolveActivity(pm) != null && start(c, i)) return
        var launch: Intent? = pm.getLeanbackLaunchIntentForPackage(p.pkg)
        if (launch == null) launch = pm.getLaunchIntentForPackage(p.pkg)
        if (launch != null) start(c, launch)
    }

    fun view(url: String?, pkg: String?): Intent {
        return Intent(Intent.ACTION_VIEW, Uri.parse(url)).setPackage(pkg)
    }

    fun start(c: Context, i: Intent?): Boolean {
        try {
            c.startActivity(i!!.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            return true
        } catch (e: ActivityNotFoundException) {
            return false
        } catch (e: SecurityException) {
            return false
        }
    }
}
