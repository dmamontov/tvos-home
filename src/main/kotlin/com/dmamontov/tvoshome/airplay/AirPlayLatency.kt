package com.dmamontov.tvoshome

/** One decoder, two callback threads. Never retain pictures or log sender timestamps. */
internal class AirPlayLatency {
    private val pts = LongArray(64)
    private val queued = LongArray(64)
    private val valid = BooleanArray(64)
    private val histogram = IntArray(1001)
    private var cursor = 0
    private var samples = 0
    private var unmatched = 0
    private var peakMs = 0L
    private var maxWaitNs = 0L
    private var heldNs = 0L
    private var timeouts = 0

    @Synchronized fun input(ptsUs: Long, nowNs: Long, waitNs: Long) {
        maxWaitNs = maxOf(maxWaitNs, waitNs)
        pts[cursor] = ptsUs
        queued[cursor] = nowNs
        valid[cursor] = true
        cursor = (cursor + 1) % pts.size
    }

    @Synchronized fun timeout() { timeouts++ }

    @Synchronized fun output(ptsUs: Long, nowNs: Long, targetNs: Long) {
        heldNs += targetNs - nowNs
        // Output may be reordered, and configuration packets may have no output.
        for (i in pts.indices) {
            val slot = (cursor - 1 - i + pts.size) % pts.size
            if (!valid[slot] || pts[slot] != ptsUs) continue
            valid[slot] = false
            val ms = (nowNs - queued[slot]).coerceAtLeast(0) / 1_000_000L
            histogram[minOf(ms, histogram.lastIndex.toLong()).toInt()]++
            peakMs = maxOf(peakMs, ms)
            samples++
            return
        }
        unmatched++
    }

    private fun percentile(p: Int): String {
        if (samples == 0) return "-"
        var count = 0
        for (i in histogram.indices) {
            count += histogram[i]
            if (count * 100L >= samples * p.toLong()) {
                return if (i == histogram.lastIndex) "1000+" else i.toString()
            }
        }
        return "-"
    }

    @Synchronized fun summary(): String {
        val meanHoldUs = heldNs / maxOf(1, samples + unmatched) / 1000L
        return "codecMs p50=${percentile(50)} p95=${percentile(95)} max=$peakMs n=$samples" +
            " unmatched=$unmatched meanHoldUs=$meanHoldUs maxInputWaitMs=${maxWaitNs / 1_000_000L} timeouts=$timeouts"
    }
}
