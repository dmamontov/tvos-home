package com.dmamontov.tvoshome

/** Pure JVM regression checks. Input is synthetic and contains no sender data. */
object AirPlayFramesTest {
    private fun check(ok: Boolean, message: String) {
        if (!ok) throw AssertionError(message)
    }

    @JvmStatic fun main(args: Array<String>) {
        if (NativeCore.READY) {
            fun fill(w:Int, h:Int, kind:Int=1, choice:Int=0) =
                NativeCore.mirrorFill(w,h,1920,1080,kind,choice)
            check(!fill(1920,884),"Whole phone screen by default")
            check(fill(1920,884,1,1),"Manual landscape zoom")
            check(!fill(1920,884,2,1),"Keep desktop at fit")
            check(fill(1920,884,0,1),"Missing model with a phone raster")
            check(!fill(1920,884,2),"Do not zoom a Mac desktop")
            check(!fill(1920,884,1,-1),"Keep phone controls visible on request")
            check(!fill(498,1080,1,1),"Never zoom portrait")
            check(!fill(1920,1080) && !fill(1440,1080) && !fill(1919,0),"Ordinary and invalid frames")
            val size=TvGrid.scaledSize(1920,884,1920,1080,true)
            check(size.toInt()==1080 && size.ushr(32)==2346L,"Centered landscape zoom")
        }
        for (hevc in booleanArrayOf(true, false)) {
            check(!AirPlayFrames.canStart(byteArrayOf(0, 0, 1), hevc), "truncated start")
            check(!AirPlayFrames.canStart(byteArrayOf(0, 0, 0, 1, 2), hevc), "inter frame")
            for (boundary in intArrayOf(64, 64 + 8189, 64 + 100 * 8189, 8192, 8192 + 8189, 8192 + 100 * 8189)) {
                for (marker in boundary - 2..boundary + 2) {
                    val packet = ByteArray(marker + 2)
                    packet[marker] = 1
                    packet[marker + 1] = (if (hevc) 0x42 else 0x67).toByte()
                    check(AirPlayFrames.canStart(packet, hevc), "NAL at JNI block edge")
                    packet[marker + 1] = 2
                    check(!AirPlayFrames.canStart(packet, hevc), "ordinary frame at JNI block edge")
                }
            }
            for (size in intArrayOf(4095, 4096, 65536)) {
                for (marker in intArrayOf(63, 64, 65, size - 2)) {
                    val packet = ByteArray(size)
                    packet[marker] = 1
                    packet[marker + 1] = (if (hevc) 0x40 else 0x65).toByte()
                    check(AirPlayFrames.canStart(packet, hevc), "start across search boundary")
                    packet[marker - 2] = 1
                    check(!AirPlayFrames.canStart(packet, hevc), "incomplete prefix")
                }
            }
        }
        check(AirPlayFrames.canStart(byteArrayOf(0, 0, 1, 0x67), false), "AVC SPS")
        check(AirPlayFrames.canStart(byteArrayOf(0, 0, 0, 1, 9, 0, 0, 1, 0x65), false), "AVC IDR after AUD")
        check(AirPlayFrames.canStart(byteArrayOf(0, 0, 0, 1, 0x40), true), "HEVC VPS")
        check(AirPlayFrames.canStart(byteArrayOf(0, 0, 1, 0x26), true), "HEVC IDR")
        val clock = AirPlayFrames()
        val start = 10_000_000_000L
        check(clock.presentationNs(0, start) == start, "no startup buffering")
        check(clock.presentationNs(16667, start + 14000000) == start + 16667000, "small jitter")
        var now = start + 40000000
        check(clock.presentationNs(33333, now) == now, "late frame")
        check(clock.presentationNs(50000, now + 6667000) == now + 6667000, "immediate recovery after 10ms stall")
        check(clock.presentationNs(66667, now + 23334000) == now + 23334000, "no persistent lag")
        now += 50000000
        check(clock.presentationNs(300000000, now) == now, "sender clock jump")
        check(clock.presentationNs(0, now) == now, "reconnect")
        for (i in 1..2999) {
            now += (if (i % 4 == 0) 50000000 else 3000000).toLong()
            val t = clock.presentationNs(i * 16_667L, now)
            check(t >= now && t - now <= 3_000_000L, "unbounded buffer")
        }
        recovery()
        inputWait()
        inputQueue()
        if (NativeCore.READY) adaptiveClock()
        metrics()
        println("AirPlay frames OK: AVC, HEVC, jitter, idle, reset, burst recovery, input queue, waits and metrics")
    }

    private fun adaptiveClock() {
        val state = LongArray(12)
        val auto = AirPlayInput.AUTO
        check(NativeCore.airPlayDelayUs(LongArray(1), 0, 0, auto, 0) == 0L, "short clock state")
        var previous = 0L
        var stalls = 0
        for (i in 0..360) {
            val pts = i * 16667L
            val late = if (i in 32..191 && i % 32 < 6) 90_000L - i % 32 * 16_000L else 0L
            val now = pts + late
            val hold = NativeCore.airPlayDelayUs(state, pts, now, auto, 0)
            check(hold in 0L..100000L, "bounded delay")
            if (i == 120) check(hold > 80000, "build a reserve on repeated stalls")
            if (i == 360) check(hold == 0L, "release reserve after stable delivery")
            if (now + hold - previous > 70000L) stalls++
            previous = now + hold
        }
        check(stalls == 2, "adapt after two distinct stalls")
    }

    private fun inputQueue() {
        val first = java.util.concurrent.CountDownLatch(1)
        val resume = java.util.concurrent.CountDownLatch(1)
        val done = java.util.concurrent.CountDownLatch(13)
        val seen = mutableListOf<Long>()
        val failure = java.util.concurrent.atomic.AtomicReference<Exception>()
        val input = AirPlayInput({ bytes, pts ->
            if (pts == 0L) {
                first.countDown()
                resume.await()
            }
            check(bytes[0].toLong() == pts, "packet identity")
            seen.add(pts)
            done.countDown()
        }, { failure.set(it) })
        fun offer(i: Int) = input.enqueue(byteArrayOf(i.toByte()), i.toLong(), System.nanoTime(), AirPlayInput.AUTO, 0)
        input.start()
        try {
            check(offer(0) && first.await(2, java.util.concurrent.TimeUnit.SECONDS), "first frame")
            for (i in 1..12) check(offer(i), "queue while codec blocked")
            check(!offer(13), "bounded backpressure")
            resume.countDown()
            check(done.await(2, java.util.concurrent.TimeUnit.SECONDS), "drain without another packet")
            check(seen == (0L..12L).toList(), "ordered delivery")
            check("peakQueue=12 pressure=1" in input.summary(), "queue statistics")
        } finally {
            resume.countDown()
            input.close()
        }
        check(!offer(14) && failure.get() == null, "closed decoder")
        val blocked = java.util.concurrent.CountDownLatch(1)
        val stop = AirPlayInput({ _, _ ->
            blocked.countDown()
            java.util.concurrent.CountDownLatch(1).await()
        }, { failure.set(it) })
        stop.start()
        try {
            check(stop.enqueue(byteArrayOf(1), 1, System.nanoTime(), AirPlayInput.AUTO, 0), "feed")
            check(blocked.await(2, java.util.concurrent.TimeUnit.SECONDS), "worker running")
        } finally {
            stop.close()
        }
        check(failure.get() == null, "close interrupts a waiting worker")
    }

    private fun recovery() {
        val clock = AirPlayFrames()
        val start = 5_000_000_000L
        clock.presentationNs(0, start)
        // After a 45 ms stall, four pictures arrive in a burst.
        for (i in 1..4) {
            val ready = start + 61_667_000L + (i - 1) * 300_000L
            check(clock.presentationNs(i * 16_667L, ready, 12 * 16_667L) == ready, "stale burst $i")
        }
        val ready = start + 76_567_000L
        check(clock.presentationNs(83_335, ready, 200_005) == ready, "deep decoder queue")
        val early = ready + 14_000_000L
        check(clock.presentationNs(100_002, early, 166_670) == early + 2_667_000L, "normal queue jitter")
        for (i in 1..4) {
            val t = early + i * 16_667_000L
            val wait = clock.presentationNs(100_002L + i * 16_667L, t) - t
            check(wait == maxOf(0L, 2_667_000L - i * 1_000_000L), "phase decay $i")
        }
        check(clock.presentationNs(0, early + 70_000_000L, 900_000L) == early + 70_000_000L, "reset with stale input")
    }

    private fun inputWait() {
        var outputs = 0L
        val waits = mutableListOf<Long>()
        val slot = AirPlayFrames.inputSlot(false, { outputs }) { timeout ->
            waits.add(timeout)
            if (waits.size == 1) { outputs++; null } else 7
        }
        check(slot == 7 && waits == listOf(200L, 100L), "preserve packet while decoder drains")
        for (first in listOf(true, false)) {
            waits.clear()
            val stalled = AirPlayFrames.inputSlot(first, { outputs }) { waits.add(it); null }
            check(stalled == null && waits == listOf(if (first) 1000L else 200L), "stalled codec")
        }
        waits.clear()
        val exhausted = AirPlayFrames.inputSlot(false, { outputs }) { outputs++; waits.add(it); null }
        check(exhausted == null && waits.size == 2, "no unlimited retries")
        check(AirPlayFrames.inputSlot(false, { 0L }) { -1 } == -1, "codec failure sentinel")
    }

    private fun metrics() {
        val stats = AirPlayLatency()
        stats.input(100, 0, 2_000_000)
        stats.input(200, 5_000_000, 4_000_000)
        stats.output(200, 15_000_000, 16_000_000)
        stats.output(100, 1_100_000_000, 1_100_000_000)
        stats.output(100, 1_200_000_000, 1_200_000_000)
        stats.timeout()
        check(stats.summary() == "codecMs p50=10 p95=1000+ max=1100 n=2 unmatched=1 " +
            "meanHoldUs=333 maxInputWaitMs=4 timeouts=1", "reordering, unmatched output and overflow bucket")
        for (i in 1L..65L) stats.input(i, 0, 0)
        stats.output(1, 0, 0)
        check("unmatched=2" in stats.summary(), "bounded input history")
    }
}
