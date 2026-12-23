package com.dmamontov.tvoshome

import android.content.Context
import android.os.CancellationSignal
import android.os.Handler
import android.os.Looper
import android.view.View
import java.lang.ref.WeakReference
import java.util.concurrent.ThreadPoolExecutor

/** An open search owns only the current query. Providers may block or ignore cancellation. */
internal class CatalogShelf(private val panel: SearchPanel) {
    private val ui = Handler(Looper.getMainLooper())
    private val app = panel.a.applicationContext
    private var version = -1
    private var discovering = false
    private var page = 0
    private var sources: List<AppCatalogs.Source> = emptyList()
    private val jobs = LinkedHashMap<String, Lookup>()
    private val counts = LinkedHashMap<String, String>()
    private var q = ""
    private var eligible = false
    private var requested = false
    private var artwork = false
    private var status: View? = null
    private val submit = Runnable { start() }
    private val timeout = Runnable {
        for (job in jobs.values) {
            counts[job.source.pkg] = "timeout"
            job.stop()
        }
        jobs.clear()
        updateStatus()
    }

    // One bounded pool even when several slow providers outlive their search screen.
    private companion object {
        val pool: ThreadPoolExecutor by lazy { ThumbnailJobs.decoders() }
        val cancellations: ThreadPoolExecutor by lazy { ThumbnailJobs.serial() }
    }

    private class Lookup(val owner: WeakReference<CatalogShelf>, val ui: Handler, val context: Context,
                         val source: AppCatalogs.Source, val q: String, val page: Int) : Runnable {
        private val cancel = CancellationSignal()
        @Volatile private var stopped = false
        fun stop() {
            stopped = true
            if (!pool.remove(this)) cancellations.execute { cancel.cancel() }
        }
        override fun run() {
            if (stopped || owner.get() == null) return
            val hits = try { AppCatalogs.query(context, source, q, cancel) }
                catch (_: RuntimeException) { null }
            if (!stopped) ui.post { owner.get()?.accept(this, hits) }
        }
    }

    fun discover() {
        val home = panel.a
        if (home.searchRevision == version) return
        version = home.searchRevision
        discovering = true
        val revision = version
        val labels = LinkedHashMap<String, String>()
        for (entry in home.all.values) {
            val pkg = entry.pkg ?: continue
            if (entry.launch != null && !entry.key.orEmpty().startsWith("special:"))
                labels[pkg] = entry.label ?: pkg
        }
        val weak = WeakReference(this)
        val context = app
        val handler = ui
        pool.execute {
            val result = try { AppCatalogs.discover(context, labels) } catch (_: RuntimeException) { emptyList() }
            handler.post {
                val shelf = weak.get() ?: return@post
                if (shelf.panel.closed || shelf.version != revision) return@post
                shelf.discovering = false
                shelf.sources = result
                if (shelf.q.isNotEmpty()) shelf.buttons()
            }
        }
    }

    fun display(query: String, auto: Boolean) {
        stop()
        requested = false
        artwork = false
        counts.clear()
        q = query
        eligible = auto
        status = null
        if (version != panel.a.searchRevision) {
            sources = emptyList()
            discover()
        }
        if (q.isNotEmpty()) buttons()
    }

    private fun buttons() {
        if (discovering) return
        if (sources.isEmpty()) {
            if (q.length > 1) panel.addNote(panel.tr("No compatible search apps", "Uyumlu arama uygulaması yok"))
            return
        }
        val text = q
        panel.addChips(panel.tr("Search in an app", "Uygulamada ara"), choices(text))
        if (eligible) schedule()
    }

    fun choices(text: String): List<View> = sources.map { source ->
        panel.chip(source.label) { launch(source, null, text) }
    }

    private fun launch(source: AppCatalogs.Source, item: AppCatalogs.Hit?, query: String) {
        val a = panel.a
        val ok = if (item == null) source.search(a, query) else source.open(a, item, query)
        if (ok) {
            a.noteLaunched(source.pkg)
            Search.remember(a, query)
        } else a.toast(panel.tr("Search unavailable in this app", "Bu uygulamada arama kullanılamıyor"))
    }

    fun schedule(immediate: Boolean = false) {
        ui.removeCallbacks(submit)
        if (!eligible || panel.listening || requested || q.length !in 2..256 || sources.isEmpty()) return
        ui.postDelayed(submit, if (immediate) 0L else 1200L)
    }

    private fun start() {
        if (panel.closed || panel.listening || !panel.a.resumed || !panel.a.hasWindowFocus() ||
            panel.a.search !== panel || !Search.titlesEnabled(app)) return
        val selected = AppCatalogs.enabled(app)
        requested = true
        for (source in sources) {
            if (source.pkg !in selected || source.info == null || q.length < source.info.suggestThreshold) continue
            val job = Lookup(WeakReference(this), ui, app, source, q, page)
            jobs[source.pkg] = job
            pool.execute(job)
        }
        if (jobs.isEmpty() && !AppCatalogs.fallback(app)) return
        if (jobs.isNotEmpty()) ui.postDelayed(timeout, 10500L)
        updateStatus()
    }

    private fun accept(job: Lookup, hits: List<AppCatalogs.Hit>?) {
        val source = job.source
        if (panel.closed || page != job.page || jobs[source.pkg] !== job) return
        jobs.remove(source.pkg)
        counts[source.pkg] = if (hits == null) "unavailable" else
            "${hits.size} posters=${hits.count { it.poster.isNotEmpty() }} links=${hits.count { it.data != null || it.extra != null }}"
        if (!hits.isNullOrEmpty() && source.pkg in AppCatalogs.enabled(app)) {
            val hasArt = hits.any { it.poster.isNotEmpty() }
            if (hasArt) artwork = true
            val text = job.q
            val cards = hits.map { item ->
                val open = Runnable { launch(source, item, text) }
                if (hasArt) panel.catalogCard(item, open)
                else panel.chip(CatalogRank.caption(item.title, item.year), open)
            }
            if (hasArt) panel.addPosters(source.label, cards)
            else panel.addChips(source.label, cards)
        }
        updateStatus()
    }

    private fun updateStatus() {
        status?.let { panel.list.removeView(it) }
        status = null
        if (jobs.isEmpty()) {
            ui.removeCallbacks(timeout)
            if (!artwork && AppCatalogs.fallback(app) && panel.a.resumed && panel.a.hasWindowFocus()) {
                panel.generalPosters(q)
                return
            }
        }
        val hasCards = counts.values.any { it.firstOrNull() in '1'..'9' }
        val text = when {
            hasCards -> return
            jobs.isNotEmpty() -> panel.tr("Searching your apps…", "Uygulamalarınızda aranıyor…")
            counts.values.any { it == "timeout" || it == "unavailable" } ->
                panel.tr("Some apps didn't respond. Try opening their search.", "Bazı uygulamalar yanıt vermedi. Uygulamada aramayı deneyin.")
            else -> panel.tr("No matches. Try searching inside an app.", "Eşleşme yok. Uygulamada aramayı deneyin.")
        }
        panel.addNote(text)
        status = panel.list.getChildAt(panel.list.childCount - 1)
    }

    fun stop() {
        ++page
        ui.removeCallbacks(submit)
        ui.removeCallbacks(timeout)
        for (job in jobs.values) job.stop()
        jobs.clear()
        status?.let { panel.list.removeView(it) }
        status = null
    }

    fun dump(prefix: String, out: java.io.PrintWriter) {
        out.println(prefix + "Search buttons=" + sources.joinToString(",") { it.pkg } + " pending=" + jobs.size)
        for ((pkg, count) in counts) out.println(prefix + "Catalog " + pkg + " count=" + count)
    }
}
