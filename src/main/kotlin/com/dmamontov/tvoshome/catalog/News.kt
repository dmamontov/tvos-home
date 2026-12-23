// Ported to Kotlin and modified by dmamontov for tvOS Home.
package com.dmamontov.tvoshome

import android.content.Context
import android.content.SharedPreferences
import org.xmlpull.v1.XmlPullParser
import org.xmlpull.v1.XmlPullParserFactory
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URL
import java.text.SimpleDateFormat
import java.util.ArrayList
import java.util.HashSet
import java.util.Locale

/**
 * News for the top shelf from Indian newsrooms' RSS feeds, which carry a large image per story
 * (free, no key): India, Local (the city from the internet address or the city chosen for
 * weather) and World stories mixed together. Each story becomes a carousel item \u2014 headline, summary, image,
 * section, source and age (no button: stories are read on the shelf).
 */
object News {
    const val K_SOURCES: String = "news_sources"
    const val INDIA: String = "india"
    const val LOCAL: String = "local"
    const val WORLD: String = "world"
    val SECTIONS: Array<String> = arrayOf<String>(INDIA, LOCAL, WORLD)

    val SOURCES: MutableList<Source> = ArrayList<Source>()

    const val K_REFRESH: String = "news_refresh_min"
    val REFRESH_CHOICES: IntArray = intArrayOf(15, 30, 60)

    /** A newsroom and its feed for each section ({city} is the local city's slug; null = none). */
    class Source(val id: String, val name: String, val india: String, val world: String, val local: String?)

    /** City identifiers are fixed. Keep the table out of the heap on a normal home screen. */
    fun toiCity(slug: String?): String? {
        when (slug) {
            "delhi" -> return "-2128839596"
            "mumbai" -> return "-2128838597"
            "bengaluru" -> return "-2128833038"
            "chennai" -> return "2950623"
            "kolkata" -> return "-2128830821"
            "hyderabad" -> return "-2128816011"
            "pune" -> return "-2128821991"
            "ahmedabad" -> return "-2128821153"
            "lucknow" -> return "-2128819658"
            "chandigarh" -> return "-2128816762"
            "jaipur" -> return "3012544"
            "patna" -> return "-2128817995"
            "noida" -> return "8021716"
            "gurugram" -> return "6547154"
            "nagpur" -> return "442002"
            "thiruvananthapuram" -> return "878156304"
            else -> return null
        }
    }

    init {
        SOURCES.add(
            Source(
                "toi",
                "Times of India",
                "https://timesofindia.indiatimes.com/rssfeeds/-2128936835.cms",
                "https://timesofindia.indiatimes.com/rssfeeds/296589292.cms",
                "https://timesofindia.indiatimes.com/rssfeeds/{toi}.cms"
            )
        )
        SOURCES.add(
            Source(
                "ht",
                "Hindustan Times",
                "https://www.hindustantimes.com/feeds/rss/india-news/rssfeed.xml",
                "https://www.hindustantimes.com/feeds/rss/world-news/rssfeed.xml",
                "https://www.hindustantimes.com/feeds/rss/cities/{ht}-news/rssfeed.xml"
            )
        )
        SOURCES.add(
            Source(
                "ie",
                "The Indian Express",
                "https://indianexpress.com/section/india/feed/",
                "https://indianexpress.com/section/world/feed/",
                "https://indianexpress.com/section/cities/{ie}/feed/"
            )
        )
        SOURCES.add(
            Source(
                "indiatoday",
                "India Today",
                "https://www.indiatoday.in/rss/1206578",
                "https://www.indiatoday.in/rss/1206577",
                null
            )
        )
        SOURCES.add(
            Source(
                "news18",
                "News18",
                "https://www.news18.com/commonfeeds/v1/eng/rss/india.xml",
                "https://www.news18.com/commonfeeds/v1/eng/rss/world.xml",
                null
            )
        )
        SOURCES.add(
            Source(
                "ndtv",
                "NDTV",
                "https://feeds.feedburner.com/ndtvnews-india-news",
                "https://feeds.feedburner.com/ndtvnews-world-news",
                null
            )
        )
        SOURCES.add(
            Source(
                "hindu",
                "The Hindu",
                "https://www.thehindu.com/news/national/feeder/default.rss",
                "https://www.thehindu.com/news/international/feeder/default.rss",
                null
            )
        )
    }

    /** The local city for news: the weather location (from the internet address or chosen). */
    fun city(c: Context): String {
        return Weather.place(c)
    }

    /** City slugs as each newsroom spells them in its URLs. */
    fun slug(city: String, indianExpress: Boolean): String? {
        val lower = city.lowercase(Locale.ROOT)
        if (NativeCore.READY) {
            val value = slug0(lower, indianExpress)
            if (value != null) return value
        }
        return slugFallback(lower, indianExpress)
    }

    @JvmStatic external fun slug0(lower: String, indianExpress: Boolean): String?

    fun slugFallback(lower: String, indianExpress: Boolean): String {
        var s = lower.trim({ it <= ' ' }).replace(("[^a-z ]").toRegex(), "").replace(' ', '-')
        if (s == "new-delhi") s = "delhi"
        if (indianExpress) {
            when (s) {
                "bengaluru" -> return "bangalore"
                "gurugram" -> return "gurgaon"
                "mysuru" -> return "mysore"
                "thiruvananthapuram" -> return "thiruvananthapuram"
                else -> return s
            }
        }
        when (s) {
            "bangalore" -> return "bengaluru"
            "gurgaon" -> return "gurugram"
            "bombay" -> return "mumbai"
            else -> return s
        }
    }

    /** Minutes between news updates (30 by default). */
    fun refreshMinutes(c: Context): Int {
        return Suggestions.prefs(c).getInt(K_REFRESH, 30)
    }

    fun sources(c: Context): Set<String> {
        val chosen = Suggestions.prefs(c).getStringSet(K_SOURCES, null)
        return HashSet<String>(
            if (chosen != null)
                chosen
            else
                java.util.Arrays.asList<String>("toi", "ht", "ie", "indiatoday", "news18")
        )
    }

    fun setSources(c: Context, ids: Set<String>) {
        val p = Suggestions.prefs(c)
        p.edit().putStringSet(K_SOURCES, ids).apply()
    }

    /** Latest stories: India, local and world mixed together, alternating between newsrooms. Blocking. */
    fun fetch(c: Context, max: Int, active: java.util.function.BooleanSupplier): List<Suggestions.Item> {
        val lists = ArrayList<List<Suggestions.Item>>()
        val chosen = sources(c)
        val city = city(c)
        val feed = Feed()
        for (sec in SECTIONS) {
            val local = sec == LOCAL
            if (local && city.isEmpty()) continue
            val standard = if (local && (chosen.contains("ht") || chosen.contains("toi"))) slug(city, false) else null
            val label = if (local) city else if (sec == WORLD) "World" else "India"
            for (s in SOURCES) {
                if (!active.getAsBoolean()) return emptyList<Suggestions.Item>()
                if (!chosen.contains(s.id)) continue
                var url: String? = if (sec == INDIA) s.india else if (sec == WORLD) s.world else s.local
                if (url == null) continue
                if (url.contains("{toi}")) {
                    val id = toiCity(standard)
                    if (id == null) continue
                    url = url.replace("{toi}", id)
                }
                if (url.contains("{ie}")) url = url.replace("{ie}", slug(city, true)!!)
                if (url.contains("{ht}")) url = url.replace("{ht}", standard!!)
                try {
                    val maxAge = (if (sec == LOCAL) 7 else 2) * 86400000L // city news moves slower
                    val l = read(url, label + "  \u00b7  " + s.name, maxAge, feed)
                    if (!l.isEmpty()) lists.add(l)
                } catch (e: Exception) {
                    // skip a feed that can't be reached (or a city without its own feed)
                    android.util.Log.w("TvHome", "news feed " + url + ": " + e)
                }
            }
        }
        return mix(lists, max)
    }

    fun mix(lists: List<List<Suggestions.Item>>, max: Int): List<Suggestions.Item> {
        var count = 0
        for (list in lists) count += list.size
        val limit = Math.max(0, Math.min(max, count))
        val out = ArrayList<Suggestions.Item>(limit)
        val seen = arrayOfNulls<String>(limit)
        var round = 0
        while (out.size < limit) {
            var any = false
            var i = 0
            while (i < lists.size && out.size < limit) {
                val list = lists.get(i)
                if (round >= list.size) {
                    ++i
                    continue
                }
                any = true
                val item = list.get(round)
                val key = item.title!!.lowercase(Locale.ROOT)
                var j = 0
                while (j < out.size && key != seen[j]) ++j
                if (j == out.size) {
                    seen[j] = key
                    out.add(item)
                }
                ++i
            }
            if (!any) break
            ++round
        }
        return out
    }

    // Reuse the selection buffers across feeds in one fetch, never across profiles.
    class Feed {
        private val items: Array<Suggestions.Item?> = arrayOfNulls<Suggestions.Item>(30)
        private val newest: ContentRules.Newest = ContentRules.Newest(items.size, 8)
        private var size: Int = 0

        fun full(): Boolean {
            return size == items.size
        }

        fun add(item: Suggestions.Item?) {
            newest.add(size, item!!.published)
            items[size++] = item
        }

        fun finish(): List<Suggestions.Item> {
            val count = newest.select()
            val out = ArrayList<Suggestions.Item>(count)
            for (i in 0 until count) out.add(items[newest.row(i)]!!)
            return out
        }

        fun clear() {
            java.util.Arrays.fill(items, 0, size, null)
            newest.clear()
            size = 0
        }
    }

    @Throws(Exception::class)
    private fun read(url: String?, label: String, maxAge: Long, feed: Feed): List<Suggestions.Item> {
        val con = URL(url).openConnection() as HttpURLConnection
        con.setConnectTimeout(8000)
        con.setReadTimeout(12000)
        con.setRequestProperty("User-Agent", "Mozilla/5.0 (Linux; Android TV) tvOSHome")
        try {
            con.getInputStream().use({ `in` ->
                val x = XmlPullParserFactory.newInstance().newPullParser()
                x.setFeature(XmlPullParser.FEATURE_PROCESS_NAMESPACES, false)
                x.setInput(`in`, null)
                var cur: Suggestions.Item? = null
                var tag: String? = null
                var seenItems = 0
                var ev = x.getEventType()
                while (ev != XmlPullParser.END_DOCUMENT && !feed.full() && seenItems < 80) {
                    if (ev == XmlPullParser.START_TAG) {
                        tag = x.getName()
                        if (tag == "item") {
                            seenItems++
                            cur = Suggestions.Item()
                            cur.type = "news"
                            cur.year = ""
                            cur.backdrop = cur.year
                            cur.overview = cur.backdrop!!
                            cur.title = cur.overview
                            cur.genres = label
                            cur.logo = ""
                        } else if (cur != null && (tag == "media:content" || tag == "media:thumbnail" || tag == "enclosure")) {
                            val u = x.getAttributeValue(null, "url")
                            val type = x.getAttributeValue(null, "type")
                            if (u != null && (type == null || type.startsWith("image")) && cur.backdrop!!.isEmpty()) cur.backdrop = bigger(u)
                        }
                    } else if (ev == XmlPullParser.TEXT && cur != null && tag != null) {
                        val t = x.getText()
                        when (tag) {
                            "title" -> cur.title += t
                            "link" -> cur.link += t.trim({ it <= ' ' })
                            "description" -> cur.overview += t
                            "pubDate" -> cur.published = parseDate(t.trim({ it <= ' ' }))
                            else -> {}
                        }
                    } else if (ev == XmlPullParser.END_TAG) {
                        if (x.getName() == "item" && cur != null) {
                            cur.title = clean(cur.title!!)
                            if (cur.backdrop!!.isEmpty()) {
                                val urlFromImage = imageSource(cur.overview.orEmpty())
                                if (!urlFromImage.isEmpty()) cur.backdrop = bigger(urlFromImage)
                            }
                            cur.overview = clean(cur.overview.orEmpty())
                            val fresh = cur.published == 0L || System.currentTimeMillis() - cur.published < maxAge
                            if (!cur.title!!.isEmpty() && !cur.backdrop!!.isEmpty() && fresh) feed.add(cur)
                            cur = null
                        }
                        tag = null
                    }
                    ev = x.next()
                }
                return feed.finish()
            })
        } finally
        {
            feed.clear()
            con.disconnect()
        }
    }

    /** Ask for a larger rendition where the newsroom's image URLs allow it. */
    fun bigger(u: String?): String? {
        val picture = ContentRules.picture(u)
        return if (picture != null) picture else biggerFallback(u)
    }

    fun biggerFallback(u: String?): String {
        val toi = java.util.regex.Pattern.compile("toiimg\\.com/photo/msid-(\\d+)").matcher(u)
        if (toi.find()) return "https://static.toiimg.com/thumb/msid-" + toi.group(1) + ",width-1280,height-720,resizemode-4/photo.jpg"
        return u!!.replace(("/LANDSCAPE_\\d+/").toRegex(), "/LANDSCAPE_1200/")
    }

    @JvmStatic private external fun paragraph(source: String): String?

    @JvmStatic private external fun imageRange(source: String): Long

    fun imageSource(text: String): String {
        if (NativeCore.READY) {
            val range = imageRange(text)
            if (range == 0L) return ""
            if (range > 0) return text.substring((range.ushr(32)).toInt(), range.toInt()).replace("&amp;", "&")
        }
        return imageFallback(text)
    }

    fun imageFallback(text: String): String {
        val m = java.util.regex.Pattern.compile("<img[^>]+src=\"([^\"]+)\"").matcher(text)
        return if (m.find()) m.group(1).replace("&amp;", "&") else ""
    }

    /** Strip tags and entities; keep one short paragraph. */
    fun clean(s: String): String? {
        if (NativeCore.READY) {
            val result = paragraph(s)
            if (result != null) return result
        }
        return cleanFallback(s)
    }

    fun cleanFallback(s: String): String {
        val t = s.replace(("(?s)<[^>]*>").toRegex(), " ").replace("&nbsp;", " ").replace("&amp;", "&")
            .replace("&quot;", "\"").replace("&#39;", "'").replace("&lt;", "<").replace("&gt;", ">")
            .replace(("\\s+").toRegex(), " ").trim({ it <= ' ' })
        return if (t.length > 260) t.substring(0, 257).trim({ it <= ' ' }) + "\u2026" else t
    }

    /** RSS dates: RFC 822 ("Thu, 22 Oct 2026 13:33:54 +0530") or ISO 8601 (Times of India). */
    fun parseDate(pub: String): Long {
        val parsed = ContentRules.time(pub, ContentRules.NEWS)
        return if (parsed != java.lang.Long.MIN_VALUE) parsed else parseDateFallback(pub)
    }

    fun parseDateFallback(pub: String): Long {
        val fmts = arrayOf<String>("EEE, dd MMM yyyy HH:mm:ss Z", "EEE, d MMM yyyy HH:mm:ss Z", "EEE, dd MMM yyyy HH:mm:ss zzz", "yyyy-MM-dd'T'HH:mm:ssXXX", "yyyy-MM-dd'T'HH:mm:ss.SSSXXX")
        for (f in fmts) {
            try {
                return SimpleDateFormat(f, Locale.US).parse(pub).getTime()
            } catch (ignored: Exception) {
                // try the next format
            }
        }
        return 0
    }
}
