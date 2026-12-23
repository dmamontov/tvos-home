package com.dmamontov.tvoshome

import java.util.ArrayList
import java.util.LinkedHashMap
import java.util.Objects
import java.util.Random

/** Plain JVM checks for the session cache. Uses synthetic time and no screenshots. */
object RecentFramesTest {
    private fun check(ok: Boolean, label: String) {
        if (!ok) throw AssertionError(label)
    }

    // Compare the array cache to an independent insertion-ordered model. Mix
    // retries, package removal and bursts that evict entries before expiry.
    private fun sequence() {
        val cache = RecentFrames<Long>()
        val reference = LinkedHashMap<String, Long>()
        val random = Random(108)
        var now: Long = 0
        for (i in 0..3999) {
            now += random.nextInt(25000).toLong()
            var key = "demo" + random.nextInt(36)
            var id = cache.begin(key)
            reference.remove(key)
            val action = random.nextInt(50)
            if (action == 0) {
                cache.clear()
                reference.clear()
            } else if (action <= 4) {
                cache.remove(key)
            } else {
                if (action <= 10) {
                    val stale = id
                    key = "demo" + random.nextInt(36)
                    id = cache.begin(key)
                    reference.remove(key)
                    check(!cache.publish(stale, now, now), "superseded frame")
                }
                check(cache.publish(id, now, now), "new frame")
                reference.put(key, now)
            }
            check(!cache.publish(id, now, now), "late or duplicate")
            while (!reference.isEmpty()) {
                val first = reference.keys.iterator().next()
                if (reference.size <= RecentFrames.LIMIT && reference.get(first)!! + RecentFrames.LIFETIME > now)
                    break
                reference.remove(first)
            }
            val delay = if (reference.isEmpty())
                0
            else
                reference.values.iterator().next() + RecentFrames.LIFETIME - now
            check(cache.expire(now) == delay && cache.size == reference.size, "next expiry")
            val order = ArrayList<String>()
            cache.forEachCold({ pkg, value -> order.add(pkg) })
            check(order.size == Math.max(0, reference.size - 2), "cold count")
            cache.forEachHot({ pkg, value -> order.add(pkg) })
            check(order == ArrayList<String>(reference.keys), "cache order")
            for (pkg in order) check(cache.get(pkg, now) == reference.get(pkg), "frame")
        }
    }

    @JvmStatic fun main(args: Array<String>) {
        sequence()
        discards()
        val cache = RecentFrames<String>()
        val ttl = RecentFrames.LIFETIME
        check(ttl == 600000L && RecentFrames.LIMIT == 12, "session bounds")
        for (i in 0..12) {
            val id = cache.begin("app" + i)
            check(cache.publish(id, "frame" + i, (i * 100).toLong()), "capture")
            check(!cache.publish(id, "duplicate", 500), "one result per request")
        }
        check(cache.size == 12 && cache.get("app0", 1500) == null, "oldest evicted")
        val cold = java.util.ArrayList<String>()
        cache.forEachCold({ pkg, frame -> cold.add(pkg) })
        check(cold.size == 10 && cold.get(0) == "app1" && cold.get(9) == "app10", "hot frames")
        val hot = java.util.ArrayList<String>()
        cache.forEachHot({ pkg, frame -> hot.add(pkg) })
        check(hot == java.util.Arrays.asList<String>("app11", "app12"), "warm only latest two")
        check(cache.anyHot(java.util.function.Predicate<String>({ "frame11" == it })) && !cache.anyHot(java.util.function.Predicate<String>({ "frame10" == it })), "first draw")
        for (i in 1..12) check(("frame" + i) == cache.get("app" + i, 1500), "all 12")
        check("frame1" == cache.get("app1", ttl), "reading does not renew")
        check(cache.get("app1", ttl + 100) == null, "expired on draw")
        check(cache.expire(ttl + 100) == 100L && cache.size == 11, "timer and next delay")
        check(cache.expire(ttl + 1200) == 0L && cache.size == 0, "idle expiry")
        var request = cache.begin("x")
        check(cache.awaiting(request), "accept the first copy")
        check(cache.publish(request, "old", ttl + 500), "initial")
        check(!cache.awaiting(request), "no second copy held")
        request = cache.begin("x")
        check(cache.get("x", ttl + 505) == null, "no stale picture after blocked capture")
        cache.remove("x")
        check(!cache.publish(request, "late", ttl + 600), "close during read")
        request = cache.begin("a")
        val next = cache.begin("b")
        check(!cache.awaiting(request) && cache.awaiting(next), "only hold the latest Back frame")
        check(!cache.publish(request, "late", ttl + 700), "superseded")
        check(cache.publish(next, "active", ttl + 710), "latest only")
        request = cache.begin("a")
        cache.clear()
        check(!cache.anyHot({ frame-> true }), "no pending decode after clear")
        check(!cache.awaiting(next), "no deferred frame after clear")
        check(!cache.publish(request, "late", ttl + 720) && cache.size == 0, "clear cancels pending")
        println("Recent previews OK: limit, expiry, close, clear, delayed callbacks")
    }

    private fun discards() {
        val dropped = ArrayList<Int>()
        val frames = RecentFrames<Int>(java.util.function.Consumer<Int>({ dropped.add(it) }))
        for (i in 0..RecentFrames.LIMIT) {
            val request = frames.begin("item" + i)
            check(frames.publish(request, i, i.toLong()), "insert")
        }
        check(dropped == java.util.Arrays.asList<Int>(0), "discard overflow")
        val stale = frames.begin("item6")
        val next = frames.begin("item5")
        check(!frames.publish(stale, 20, 20), "ignore stale callback")
        frames.remove("item7")
        frames.remove("item7")
        check(frames.publish(next, 21, RecentFrames.LIFETIME + 1), "discard during publish")
        frames.expire(RecentFrames.LIFETIME + 3)
        check(dropped == java.util.Arrays.asList<Int>(0, 6, 5, 7, 1, 2, 3), "discard before shifting")
        frames.clear()
        frames.clear()
        check(dropped == java.util.Arrays.asList<Int>(0, 6, 5, 7, 1, 2, 3, 4, 8, 9, 10, 11, 12, 21), "discard once")
    }
}
