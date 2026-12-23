package com.dmamontov.tvoshome

import java.util.ArrayList
import java.util.Arrays
import java.util.LinkedHashMap
import java.util.Random

/** Compare references, not only strings: ties must retain the correct link. */
object OfferGroupsTest {
    private var checks: Int = 0
    private val TYPES: Array<String> = arrayOf<String>("FLATRATE", "FREE", "ADS", "RENT", "BUY", "other", "")

    private fun check(ok: Boolean) {
        if (!ok) throw AssertionError("offers " + checks)
        ++checks
    }

    private fun offer(key: String, flag: Int, rank: Int): Search.Offer {
        val o = Search.Offer()
        o.service = key
        if (flag == 1) o.getPkg = key
        if (flag == 2) o.pkg = key
        o.monetization = TYPES[rank]
        return o
    }

    private fun verify(groups: OfferGroups, rows: List<Search.Offer>) {
        val expected = OfferGroups.selectFallback(rows)
        val actual = groups.select(rows.toMutableList())
        check(expected == actual)
        val extra = Search.Offer()
        actual.add(extra)
        check(actual.removeAt(actual.size - 1) == extra)
    }

    private class Connection
    @Throws(Exception::class)
    constructor() : java.net.HttpURLConnection(java.net.URL("http://localhost/")) {
        var closed: Int = 0
        public override fun disconnect() {
            ++closed
        }
        public override fun connect() {
            throw AssertionError()
        }
        public override fun usingProxy(): Boolean {
            return false
        }
    }

    @Throws(Exception::class)
    private fun cancellation() {
        val request = Search.Request()
        val next = Search.Request()
        val titles = Connection()
        val movies = Connection()
        val series = Connection()
        val later = Connection()
        request.attach(titles, true)
        request.attach(movies, false)
        request.detach(movies)
        request.attach(series, false)
        next.attach(later, true)
        request.cancel()
        request.cancel()
        check(titles.closed == 1 && movies.closed == 0 && series.closed == 1 && later.closed == 0)
        try {
            request.attach(movies, false)
            throw AssertionError("reattached after cancellation")
        } catch (expected: java.io.InterruptedIOException) {
            check(movies.closed == 0)
        }

        next.detach(later)
        next.cancel()
        check(later.closed == 0)
    }

    private fun services() {
        val names = arrayOf<String>("TV", "Sony LIV HD", "Sony", "Sony Music", "Sony-LIV", "SONY Liv H.D.", "apple", "Apple tv", "ёжик", "Ёжик! ТВ", "東京 TV", "A\u0000BC")
        val expected = LinkedHashMap<String, String>()
        val services = SearchMatches.Services(names.size)
        for (i in names.indices) {
            expected.put(Search.norm(names[i]), "app" + i)
            services.add(names[i], "app" + i)
        }
        for (name in arrayOf<String>("", "tv", "Sony", "Sony Liv", "son", "sony-liv-hd", "Sony Liv HD 2", "SONY MUSIC", "appl", "apple TV", "ЁЖИК", "ёжик tv", "ABC", "東京 TV", "none")) {
            val key = Search.norm(name)
            var pkg: String? = ""
            if (key.length >= 3) {
                pkg = expected.get(key)
                if (pkg == null) {
                    pkg = ""
                    for (entry in expected.entries) {
                        val label = entry.key
                        if (label.length >= 3 && (key.startsWith(label) || label.startsWith(key))) {
                            pkg = entry.value
                            break
                        }
                    }
                }
            }
            check(services.find(name) == pkg)
        }
        val large = SearchMatches.Services(2)
        val longName = CharArray(8192)
        Arrays.fill(longName, 'a')
        large.add(String(longName), "long")
        large.add("AAA", "short")
        check(large.find("aaa") == "short")
        check(large.find("aaaa") == "long")
        if (NativeCore.READY) {
            check(NativeCore.serviceIndex("abc\u0000abcd\u0000abc\u0000", 3, "abc") == 2)
            check(NativeCore.serviceIndex("abc\u0000abcd\u0000abc\u0000", 3, "abcd") == 1)
            check(NativeCore.serviceIndex("abc\u0000abcd\u0000abc\u0000", 3, "abcde") == 2)
            check(NativeCore.serviceIndex("abc\u0000abcd", 2, "abcd") == -2)
            check(NativeCore.serviceIndex("abc\u0000abcd\u0000", 1, "abcd") == -2)
        }
    }

    private fun title(id: String): Search.Title {
        val t = Search.Title()
        t.imdb = id
        return t
    }

    private fun titles() {
        val matcher = SearchMatches()
        val primary = Arrays.asList<Search.Title>(title("tt1"), title(""), title("tt1"), title("tt12"), title("tt\u0000a"))
        val extra = Arrays.asList<Search.Title>(title("tt12"), title("tt1"), title(""), title("tt1"), title("tt\u0000a"), title("tt"))
        val index = matcher.compare(primary, extra)
        check(Arrays.equals(Arrays.copyOf(index, 6), intArrayOf(3, 0, -1, 0, 4, -1)))
        check(matcher.compare(null, extra) == index)
        for (i in extra.indices) check(index[i] == -1)
        for (n in intArrayOf(1, 10, 20, 21)) {
            val list = ArrayList<Search.Title>()
            for (i in 0 until n) list.add(title("tt" + i))
            val same = matcher.compare(list, list)
            for (i in 0 until n) check(same[i] == i)
        }
        val huge = CharArray(1024)
        Arrays.fill(huge, 'x')
        val one = Arrays.asList<Search.Title>(title(String(huge)))
        check(matcher.compare(one, one)[0] == 0)
        if (NativeCore.READY) {
            val ids = charArrayOf(2.toChar(), 'a', 'b', 2.toChar(), 'a', 'b', 0.toChar())
            Arrays.fill(index, -99)
            for (n in ids.indices) {
                check(!NativeCore.titleMatches(ids, n, 1, 2, index))
                check(index[0] == -99)
            }
            check(NativeCore.titleMatches(ids, 7, 1, 2, index) && index[0] == 0 && index[1] == -1)
            check(!NativeCore.titleMatches(ids, 7, 1, 2, IntArray(1)))
            check(!NativeCore.titleMatches(ids, 7, -1, 2, index))
            check(!NativeCore.titleMatches(ids, 7, 1, 1, index))
        }
    }

    private fun providerCache() {
        val first = Search.Apps(0)
        val next = Search.Apps(0)
        val a = offer("Movie", 2, 0)
        val b = offer(String("Movie".toCharArray()), 0, 3)
        b.tech = "movie"
        a.tech = b.tech
        a.web = "first"
        b.web = "second"
        b.icon = "new"
        first.remember(a)
        check(!next.reuse(b) && first.reuse(b))
        check(b.pkg == a.pkg && b.service === a.service && b.icon == "new")
        check(b.web == "second" && b.rank() == 3)
        first.close()
        first.remember(a)
        check(!first.reuse(b))
    }

    @Throws(Exception::class)
    @JvmStatic
    fun main(args: Array<String>) {
        check(NativeCore.READY == (args.size == 0 || args[0] == "native"))
        cancellation()
        services()
        titles()
        providerCache()
        val groups = OfferGroups()
        val a = offer("X", 1, 4)
        val b = offer("Y", 2, 0)
        val c = offer("X", 2, 0)
        val d = offer("X", 2, 0)
        val e = offer("Z", 1, 1)
        val f = offer("Q", 2, 3)
        check(groups.select(ArrayList<Search.Offer>(Arrays.asList<Search.Offer>(a, b, c, d, e, f))) == Arrays.asList<Search.Offer>(c, b, f, e))
        check(groups.select(ArrayList<Search.Offer>(Arrays.asList<Search.Offer>(a, c, offer("X", 1, 0)))).get(0) == c)
        val labels = arrayOf<String>("", "Кино 1", "кино1", "İ TV", "i tv", "🛰️", "AB", "A.B.", "a\u0000b", "Aa", "BB", "東京 TV", "東京tv", "x", "x1", "x10", "X", "ⓔ", "ẹ", "xyz")
        val random = Random(908)
        val device = "Dalvik" == System.getProperty("java.vm.name")
        for (run in 0 until (if (device) 100 else 2000)) {
            val count = if (run < 6) intArrayOf(0, 1, 128, 129, 3, 127)[run] else random.nextInt(if (device) 27 else 100)
            val rows = ArrayList<Search.Offer>()
            for (j in 0 until count)
                rows.add(offer(labels[random.nextInt(labels.size)], random.nextInt(3), random.nextInt(7)))
            verify(groups, rows)
        }
        for (length in intArrayOf(8187, 8188, 8189, 20000)) {
            val huge = CharArray(length)
            Arrays.fill(huge, 'x')
            verify(groups, ArrayList<Search.Offer>(Arrays.asList<Search.Offer>(offer(String(huge), 2, 5), offer("", 0, 1))))
        }
        if (NativeCore.READY) {
            val order = IntArray(3)
            val packed = charArrayOf(1.toChar(), 10.toChar(), 'x', 1.toChar(), 0.toChar(), 'y', 1.toChar(), 0.toChar(), 'x')
            for (len in -1..10) {
                val n = OfferGroups.order0(packed, len, 3, order)
                check(if (len == 9) n == 2 && order[0] == 2 && order[1] == 1 else n == -1)
            }
            check(OfferGroups.order0(packed, 9, 3, IntArray(2)) == -1)
            check(OfferGroups.order0(packed, 9, 129, order) == -1)
            check(OfferGroups.order0(packed, 9, -1, order) == -1)
            check(OfferGroups.order0(null, 0, 0, order) == -1)
            packed[1] = 12.toChar()
            check(OfferGroups.order0(packed, 9, 3, order) == -1)
            packed[0] = 65535.toChar()
            packed[1] = 1.toChar()
            check(OfferGroups.order0(packed, 9, 3, order) == -1)
        }
        println("Offers checks=" + checks + " native=" + NativeCore.READY)
    }
}
