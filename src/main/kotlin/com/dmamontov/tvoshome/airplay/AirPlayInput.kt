package com.dmamontov.tvoshome

/**
 * One producer (the receiver) and one consumer (codec input) per decoder.
 * The upstream JNI callback makes a new byte array for every access unit.
 * Only references to compressed data are retained, never decoded surfaces.
 */
internal class AirPlayInput(
    private val submit: (ByteArray, Long) -> Unit,
    private val failure: (Exception) -> Unit
) {
    private val lock = java.lang.Object()
    private val state = LongArray(12) // airplay::Slots
    private val packets = arrayOfNulls<ByteArray>(12)
    private val stamps = LongArray(packets.size)
    private val due = LongArray(packets.size)
    private var head = 0
    private var size = 0
    private var bytes = 0
    private var peak = 0
    private var flush = false
    private var stopped = false
    private var pressure = 0
    private var accepted = 0L
    private val worker = Thread({ consume() }, "AirPlay input")

    fun start() = worker.start()

    fun enqueue(data: ByteArray, ptsUs: Long, arrivalNs: Long, mode: Int, audioMs: Int): Boolean {
        synchronized(lock) {
            if (stopped || data.size > BYTE_LIMIT) return false
            if (size == packets.size || bytes + data.size > BYTE_LIMIT) {
                // Keep compressed reference pictures in order. Shed the time
                // reserve before applying bounded backpressure to the producer.
                pressure++
                flush = true
                lock.notifyAll()
                val end = System.nanoTime() + 300_000_000L
                while (size == packets.size || bytes + data.size > BYTE_LIMIT) {
                    val left = end - System.nanoTime()
                    if (stopped || left <= 0) return false
                    waitNs(left)
                }
                if (stopped) return false
            }
            val holdUs = if (NativeCore.READY)
                NativeCore.airPlayDelayUs(state, ptsUs, arrivalNs / 1000, mode, audioMs)
            else 0L
            val tail = (head + size) % packets.size
            packets[tail] = data
            stamps[tail] = ptsUs
            due[tail] = arrivalNs + holdUs * 1000
            bytes += data.size
            size++
            accepted++
            peak = maxOf(peak, size)
            if (size == 1) lock.notifyAll()
            return true
        }
    }

    private fun waitNs(left: Long) = lock.wait(left / 1_000_000L, (left % 1_000_000L).toInt())

    private fun consume() {
        try {
            while (true) {
                val packet: ByteArray
                val pts: Long
                synchronized(lock) {
                    while (!stopped) {
                        if (size == 0) lock.wait()
                        else {
                            val left = due[head] - System.nanoTime()
                            if (left <= 0 || flush) break
                            waitNs(left)
                        }
                    }
                    if (stopped) return
                    packet = packets[head]!!
                    pts = stamps[head]
                    packets[head] = null
                    head = (head + 1) % packets.size
                    bytes -= packet.size
                    size--
                    if (flush) {
                        flush = size != 0
                        lock.notifyAll()
                    }
                }
                submit(packet, pts)
            }
        } catch (error: Exception) {
            if (synchronized(lock) { !stopped }) failure(error)
        } finally {
            cancel()
        }
    }

    private fun cancel() = synchronized(lock) {
        stopped = true
        packets.fill(null)
        size = 0
        bytes = 0
        lock.notifyAll()
    }

    // No codec calls can outlive release(), even on an interrupted shutdown.
    fun close() {
        cancel()
        worker.interrupt()
        var interrupted = false
        while (worker.isAlive) {
            try { worker.join() } catch (_: InterruptedException) { interrupted = true }
        }
        if (interrupted) Thread.currentThread().interrupt()
    }

    fun summary(): String = synchronized(lock) {
        "rx=$accepted mode=${state[8]} reserveMs=${state[6] / 1000} peakHoldMs=${state[10] / 1000}" +
            " gaps=${state[9]} peakQueue=$peak pressure=$pressure audioCapMs=${state[11] / 1000}"
    }

    companion object {
        const val INTERACTIVE = 0
        const val AUTO = 1
        const val SMOOTH = 2
        private const val BYTE_LIMIT = 8 * 1024 * 1024
    }
}
