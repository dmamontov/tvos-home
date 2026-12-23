package com.dmamontov.tvoshome

import android.app.SearchManager
import android.app.SearchableInfo
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.database.Cursor
import android.net.Uri
import android.os.CancellationSignal

/** Android's public TV search contract. No catalogue requests during discovery. */
internal object AppCatalogs {
    private const val SOURCES = "search_catalogs"
    private const val LEGACY = "search_justwatch"
    private const val FALLBACK = "search_posters"
    private const val YOUTUBE = "com.google.android.youtube.tv"
    const val LIMIT = 6

    fun enabled(c: Context): Set<String> =
        Profiles.homePrefs(c).getStringSet(SOURCES, emptySet()).orEmpty()

    fun setEnabled(c: Context, pkg: String, enable: Boolean) {
        val updated = enabled(c).toMutableSet()
        if (enable) updated.add(pkg) else updated.remove(pkg)
        Profiles.homePrefs(c).edit().putStringSet(SOURCES, updated).apply()
    }

    fun legacy(c: Context) = Profiles.homePrefs(c).getBoolean(LEGACY, false)
    fun fallback(c: Context) = Profiles.homePrefs(c).getBoolean(FALLBACK, false) && !legacy(c)
    fun toggleFallback(c: Context) {
        val next = !fallback(c)
        Profiles.homePrefs(c).edit().putBoolean(FALLBACK, next).putBoolean(LEGACY, false).apply()
    }
    fun toggleLegacy(c: Context) {
        Profiles.homePrefs(c).edit().putBoolean(LEGACY, !legacy(c)).putBoolean(FALLBACK, false).apply()
    }

    class Source(val pkg: String, val label: String, val component: ComponentName,
                 val info: SearchableInfo?) {
        fun search(c: Context, q: String): Boolean {
            val i = if (pkg == YOUTUBE && info == null)
                youtube(q).setComponent(component)
            else Intent(Intent.ACTION_SEARCH).setComponent(component)
                .putExtra(SearchManager.QUERY, q).putExtra(SearchManager.USER_QUERY, q)
            return Suggestions.start(c, i)
        }

        fun open(c: Context, hit: Hit, q: String): Boolean {
            if (hit.data != null || hit.extra != null) {
                // Suggestions must only launch the searchable activity of their owner.
                val i = Intent(hit.action, hit.data).setComponent(component)
                    .putExtra(SearchManager.USER_QUERY, q)
                hit.extra?.let { i.putExtra(SearchManager.EXTRA_DATA_KEY, it) }
                if (hit.action == Intent.ACTION_SEARCH || hit.query != null)
                    i.putExtra(SearchManager.QUERY, hit.query ?: hit.title)
                if (Suggestions.start(c, i)) return true
            }
            return search(c, hit.query ?: hit.title)
        }
    }

    private fun youtube(q: String) = Intent(Intent.ACTION_VIEW,
        Uri.Builder().scheme("https").authority("www.youtube.com").path("results")
            .appendQueryParameter("search_query", q).build()).setPackage(YOUTUBE)

    fun discover(c: Context, apps: Map<String, String>): List<Source> {
        val pm = c.packageManager
        val sm = c.getSystemService(SearchManager::class.java)
        val sources = LinkedHashMap<String, Source>()
        // The system tuner can publish channel suggestions via SEARCH even
        // though its Activity cannot open a movie search.
        val channels = Intent(Intent.ACTION_VIEW).setType("vnd.android.cursor.item/channel")
        val tuners = pm.queryIntentActivities(channels, 0).mapNotNull { it.activityInfo?.packageName }.toSet()
        val search = Intent(Intent.ACTION_SEARCH)
        val activities = runCatching { pm.queryIntentActivities(search, 0) }.getOrNull().orEmpty()
        for (r in activities) {
            val a = r.activityInfo ?: continue
            val pkg = a.packageName
            val name = apps[pkg] ?: continue
            if (!a.exported || !a.enabled || !a.applicationInfo.enabled || pkg == c.packageName || pkg in tuners ||
                !allowed(c, a.permission) || sources[pkg]?.info != null) continue
            val component = ComponentName(pkg, a.name)
            val info = runCatching { sm.getSearchableInfo(component) }.getOrNull() ?: continue
            // An app declaring a private search index (e.g. a local file player)
            // is not an external TV catalogue. A global index may still offer
            // a public button when its suggestion path is system-only.
            if (info.searchActivity != component || !info.shouldIncludeInGlobalSearch()) continue
            val usable = readable(c, pkg, info, "test")
            if (usable || !sources.containsKey(pkg))
                sources[pkg] = Source(pkg, name, component, if (usable) info else null)
        }
        // YouTube TV registers a web results link without ACTION_SEARCH.
        if (YOUTUBE in apps && YOUTUBE !in sources) {
            val a = runCatching { youtube("test").resolveActivityInfo(pm, PackageManager.MATCH_DEFAULT_ONLY) }.getOrNull()
            if (a?.packageName == YOUTUBE && a.exported && allowed(c, a.permission))
                sources[YOUTUBE] = Source(YOUTUBE, apps.getValue(YOUTUBE), ComponentName(YOUTUBE, a.name), null)
        }
        return sources.values.sortedBy { it.label.lowercase() }
    }

    private fun allowed(c: Context, permission: String?): Boolean =
        permission.isNullOrEmpty() || c.checkSelfPermission(permission) == PackageManager.PERMISSION_GRANTED

    private fun endpoint(si: SearchableInfo, q: String): Uri {
        val path = Uri.Builder().scheme("content").authority(si.suggestAuthority)
        if (!si.suggestPath.isNullOrEmpty()) path.appendEncodedPath(si.suggestPath)
        path.appendPath(SearchManager.SUGGEST_URI_PATH_QUERY)
        if (si.suggestSelection == null) path.appendPath(q)
        return path.appendQueryParameter("limit", LIMIT.toString()).build()
    }

    // An exported provider can protect just /search_suggest_query with GLOBAL_SEARCH.
    // Keep its button, but never start the provider or send text to that path.
    private fun readable(c: Context, pkg: String, si: SearchableInfo, q: String): Boolean {
        val authority = si.suggestAuthority ?: return false
        val provider = runCatching { c.packageManager.resolveContentProvider(authority,
            PackageManager.GET_URI_PERMISSION_PATTERNS) }.getOrNull() ?: return false
        if (provider.packageName != pkg || !provider.enabled || !provider.exported ||
            !allowed(c, provider.readPermission)) return false
        val path = endpoint(si, q).path ?: return false
        return provider.pathPermissions.orEmpty().none { it.match(path) && !allowed(c, it.readPermission) }
    }

    class Hit(val title: String, val year: String, val poster: String, val action: String,
              val data: Uri?, val extra: String?, val query: String?)

    private fun Cursor.value(column: String, max: Int = 2048): String? {
        val i = getColumnIndex(column)
        if (i < 0 || isNull(i)) return null
        return getString(i)?.trim()?.takeIf { it.isNotEmpty() && it.length <= max && it != "null" }
    }

    private fun image(s: String?, source: Source): String? {
        val path = Uri.parse(s ?: return null)
        return when (path.scheme) {
            "https" -> if (path.host.isNullOrEmpty() || path.userInfo != null) null else s
            "content" -> if (path.authority == source.info?.suggestAuthority) s else null
            "android.resource" -> if (path.authority == source.pkg) s else null
            else -> null
        }
    }

    private fun read(cursor: Cursor, source: Source, si: SearchableInfo): Hit? {
        val title = cursor.value(SearchManager.SUGGEST_COLUMN_TEXT_1, 220)
            ?: cursor.value(SearchManager.SUGGEST_COLUMN_QUERY, 220) ?: return null
        val year = cursor.value(SearchManager.SUGGEST_COLUMN_PRODUCTION_YEAR, 4)
            ?.takeIf { it.length == 4 && it.all(Char::isDigit) }.orEmpty()
        val poster = image(cursor.value(SearchManager.SUGGEST_COLUMN_RESULT_CARD_IMAGE), source)
            ?: image(cursor.value(SearchManager.SUGGEST_COLUMN_ICON_1), source).orEmpty()
        val action = cursor.value(SearchManager.SUGGEST_COLUMN_INTENT_ACTION, 160)
            ?: si.suggestIntentAction ?: Intent.ACTION_VIEW
        val data = (cursor.value(SearchManager.SUGGEST_COLUMN_INTENT_DATA) ?: si.suggestIntentData)?.let {
            val uri = Uri.parse(it)
            val id = cursor.value(SearchManager.SUGGEST_COLUMN_INTENT_DATA_ID, 256)
            if (uri.scheme in listOf("file", "intent", "javascript", "data")) null
            else if (id == null) uri else uri.buildUpon().appendPath(id).build()
        }
        return Hit(title, year, poster, action, data, cursor.value(SearchManager.SUGGEST_COLUMN_INTENT_EXTRA_DATA),
            cursor.value(SearchManager.SUGGEST_COLUMN_QUERY, 220))
    }

    fun query(c: Context, source: Source, q: String, cancel: CancellationSignal): List<Hit> {
        val si = source.info ?: return emptyList()
        if (q.length < maxOf(2, si.suggestThreshold) || q.length > 256 || source.pkg !in enabled(c))
            return emptyList()
        if (!readable(c, source.pkg, si, q)) return emptyList()
        val where = si.suggestSelection
        val args = if (where == null) null else arrayOf(q)
        val uri = endpoint(si, q)
        val found = ArrayList<Hit>(LIMIT)
        cancel.throwIfCanceled()
        c.contentResolver.query(uri, null, where, args, null, cancel)?.use { rows ->
            while (found.size < LIMIT * 2 && rows.moveToNext() && rows.position < 24) {
                cancel.throwIfCanceled()
                val hit = read(rows, source, si) ?: continue
                found.add(hit)
            }
        }
        return CatalogRank.select(found, q)
    }
}
