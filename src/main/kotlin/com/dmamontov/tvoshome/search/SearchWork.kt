package com.dmamontov.tvoshome

import android.content.Context
import android.graphics.Bitmap
import android.os.Handler
import android.os.Looper
import android.util.LruCache
import android.view.View
import android.widget.ImageView
import java.lang.ref.WeakReference
import java.util.concurrent.ThreadPoolExecutor

/** One open search. Neither a blocked network read nor a poster decode owns the Activity. */
class SearchWork(panel: SearchPanel) {
    private val app: Context
    private val owner: WeakReference<SearchPanel>
    private val ui: Handler = Handler(Looper.getMainLooper())
    private val net: ThreadPoolExecutor = ThumbnailJobs.decoders()
    private val images: ThreadPoolExecutor = ThumbnailJobs.serial()
    private val posters: Posters = Posters()
    private val apps: Search.Apps
    private var pending: Search.Request? = null

    @Volatile private var page: Int = 0
    private var posterRevision: Int = 0
    private var closed: Boolean = false

    init {
        owner = WeakReference<SearchPanel>(panel)
        app = panel.a.getApplicationContext()
        apps = Search.apps(panel.a.all)
    }

    // Only the UI thread advances the page. The lock covers publication, never I/O.
    fun advance() {
        synchronized(this) {
            ++page
            ui.removeCallbacksAndMessages(null)
        }
        net.getQueue().clear()
        images.getQueue().clear()
        if (pending != null) pending!!.cancel()
        pending = null
    }

    // A visible card still owns its bitmap. Let in-flight reads reach their
    // target, but do not refill an evicted cache while the TV is low on memory.
    @Synchronized fun trimPosters() {
        ++posterRevision
        posters.evictAll()
    }

    fun close() {
        synchronized(this) {
            closed = true
            owner.clear()
            posters.evictAll()
        }
        advance()
        net.shutdownNow()
        images.shutdownNow()
        apps.close()
    }

    fun fetch(query: String, key: String, primary: Boolean, extra: Boolean, postersOnly: Boolean = false) {
        val current = page
        pending = Search.Request()
        val request = pending
        if (primary) net.execute({ fetch(query, key, current, request, false, postersOnly) })
        if (extra) net.execute({ fetch(query, key, current, request, true, false) })
    }

    private fun fetch(query: String, key: String, current: Int, request: Search.Request?, extra: Boolean, postersOnly: Boolean) {
        if (current != page) return
        var rows: List<Search.Title>? = null
        try {
            rows = when {
                postersOnly -> Search.posters(app, query, request!!)
                extra -> Search.stremio(app, query, request!!)
                else -> Search.titles(app, query, apps, request!!)
            }
        } catch (e: Exception) {
            if (current != page) return
            if (!extra) android.util.Log.w("TvHome", "search: " + e.javaClass.simpleName)
        }

        val result = rows
        synchronized(this) {
            if (closed || current != page) return
            ui.post({
                val panel = owner.get()
                if (panel != null && current == page && !panel.a.isDestroyed())
                    panel.received(query, key, extra, result)
            })
        }
    }

    private class Artwork(val bitmap: Bitmap, requested: Int) {
        val width: Int

        init {
            width = Math.max(requested, bitmap.getWidth())
        }
    }

    private class Posters : LruCache<String, Artwork>((Runtime.getRuntime().maxMemory() / 12).toInt()) {
        protected override fun sizeOf(key: String, art: Artwork): Int {
            return art.bitmap.getByteCount()
        }

        fun ready(url: String, requested: Int): Bitmap? {
            val art = get(url)
            return if (art != null && art.width >= requested) art.bitmap else null
        }
    }

    fun showCached(view: ImageView, url: String, width: Int): Boolean {
        val ready = posters.ready(url, Math.max(64, width))
        if (ready == null) return false
        view.setTag(url)
        view.setImageBitmap(ready)
        return true
    }

    fun load(view: ImageView, url: String, width: Int) {
        if (!showCached(view, url, width)) enqueue(view, url, width, null)
    }

    fun enqueue(view: ImageView, url: String, width: Int, fallback: View?) {
        view.setTag(url)
        val target = WeakReference<ImageView>(view)
        val label = if (fallback == null) null else WeakReference<View>(fallback)
        val current = page
        val revision = posterRevision
        val requested = Math.max(64, width)
        images.execute({
            if (current != page || target.get() == null) return@execute
            // Another card may have decoded this logo since it was enqueued.
            val ready = posters.ready(url, requested)
            val bitmap = if (ready == null) Suggestions.image(app, url, "", requested) else ready
            if (bitmap == null) return@execute
            synchronized(this) {
                if (closed || current != page) return@execute
                if (ready == null && revision == posterRevision) posters.put(url, Artwork(bitmap, requested))
                ui.post({
                    val panel = owner.get()
                    val image = target.get()
                    if ((
                        panel == null || panel.a.isDestroyed() || current != page ||
                            image == null || url != image.getTag()
                        )
                    )
                        return@post
                    image.setImageBitmap(bitmap)
                    image.setAlpha(0f)
                    image.animate().alpha(1f).setDuration(160).start()
                    val text = if (label == null) null else label.get()
                    if (text != null) text.setVisibility(View.GONE)
                })
            }
        })
    }
}
