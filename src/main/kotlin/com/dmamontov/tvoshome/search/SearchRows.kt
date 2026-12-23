package com.dmamontov.tvoshome

import java.io.InterruptedIOException
import java.util.ArrayList

/** One response, private to the worker. Resolve links only after the last
 * byte of the response is accepted. No partial rows survive fallback. */
class SearchRows private constructor(private val request: Search.Request, private val catalog: Boolean) {
    private val rows: MutableList<Search.Title>

    init {
        rows = ArrayList<Search.Title>(if (catalog) 10 else Search.MAX_TITLES)
    }

    @Throws(InterruptedIOException::class)
    private external fun read0(json: String, catalog: Boolean, series: Boolean): Boolean

    @Throws(InterruptedIOException::class)
    private fun title(
        series: Boolean,
        rating: Double,
        title: String?,
        overview: String?,
        backdrop: String?,
        poster: String?,
        year: String?,
        imdb: String?,
        first: String?,
        second: String?
    ) {
        request.check()
        val t = Search.Title()
        t.type = if (series) "tv" else "movie"
        t.rating = rating
        if (title != null) t.title = title
        if (overview != null) t.overview = overview
        if (year != null) t.year = year
        if (imdb != null) t.imdb = imdb
        if (backdrop != null) t.backdrop = if (catalog) backdrop else Search.JW_IMG + backdrop
        if (poster != null && !poster.isEmpty()) t.poster = if (catalog) poster else Search.JW_IMG + poster
        if (first != null) t.genres = if (second == null) first else first + ", " + second
        rows.add(t)
    }

    @Throws(InterruptedIOException::class)
    private fun offer(
        service: String?,
        technical: String?,
        monetization: String?,
        web: String?,
        deepLink: String?,
        icon: String?
    ) {
        request.check()
        val o = Search.Offer()
        if (service != null) o.service = service
        if (technical != null) o.tech = technical
        if (monetization != null) o.monetization = monetization
        if (web != null) o.web = web
        if (deepLink != null) o.deeplink = deepLink
        if (icon != null && !icon.isEmpty()) o.icon = Search.JW_IMG + icon
        rows.get(rows.size - 1).offers.add(o)
    }

    companion object {

        @Throws(InterruptedIOException::class)
        fun nativeRows(json: String, catalog: Boolean, series: Boolean, request: Search.Request): List<Search.Title>? {
            if (!NativeCore.READY) return null
            val sink = SearchRows(request, catalog)
            return if (sink.read0(json, catalog, series)) sink.rows else null
        }

        @Throws(Exception::class)
        fun read(json: String, catalog: Boolean, series: Boolean, request: Search.Request): List<Search.Title>? {
            request.check()
            val result = nativeRows(json, catalog, series, request)
            request.check()
            if (result != null) return result
            return if (catalog) Search.stremioFallback(json, series, request) else Search.titlesFallback(json, request)
        }
    }
}
