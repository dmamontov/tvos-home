package com.dmamontov.tvoshome

/** One timeline per decoder. Keep sender timestamps independent of Android's clock. */
internal class AirPlayFrames {
    private var previousUs = Long.MIN_VALUE
    private var previousReadyNs = 0L
    private var previousTargetNs = 0L

    fun presentationNs(ptsUs: Long, nowNs: Long, latestInputUs: Long = ptsUs): Long {
        val stepUs = if (previousUs == Long.MIN_VALUE) 0L else ptsUs - previousUs
        val target = when {
            NativeCore.READY -> NativeCore.presentation(stepUs, nowNs, previousReadyNs, previousTargetNs,
                ptsUs, latestInputUs)
            stepUs !in 1L..100_000L -> nowNs
            nowNs - previousReadyNs < stepUs * 500L ||
                (latestInputUs > ptsUs && (latestInputUs - ptsUs).toULong() > 100_000uL) ->
                maxOf(nowNs, previousTargetNs)
            else -> {
                val anchor = maxOf(previousReadyNs, previousTargetNs - 1_000_000L)
                val paced = anchor + stepUs * 1000
                maxOf(nowNs, previousTargetNs, minOf(paced, nowNs + JITTER_NS))
            }
        }
        previousUs = ptsUs
        previousReadyNs = nowNs
        previousTargetNs = target
        return target
    }

    companion object {
        private const val JITTER_NS = 3_000_000L

        // A slow but draining codec can still return an input slot. Give it
        // one bounded retry before sacrificing a compressed reference picture.
        internal inline fun inputSlot(first: Boolean, outputCount: () -> Long, poll: (Long) -> Int?): Int? {
            val before = outputCount()
            val slot = poll(if (first) 1000L else 200L)
            if (slot != null || first || outputCount() == before) return slot
            return poll(100L)
        }

        // Parameter sets can arrive separately from the first picture.
        @JvmStatic fun canStart(data: ByteArray, hevc: Boolean): Boolean {
            val result = NativePixels.startsVideo(data, hevc)
            if (result >= 0) return result != 0
            for (i in 2 until data.size - 1) {
                if (data[i] != 1.toByte() || data[i - 1] != 0.toByte() || data[i - 2] != 0.toByte()) continue
                val header = data[i + 1].toInt()
                if (hevc) {
                    val type = (header ushr 1) and 63
                    if (type in 16..21 || type == 32 || type == 33) return true
                } else {
                    val type = header and 31
                    if (type == 5 || type == 7) return true
                }
            }
            return false
        }
    }
}
