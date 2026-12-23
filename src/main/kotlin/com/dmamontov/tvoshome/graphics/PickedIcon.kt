package com.dmamontov.tvoshome

import java.io.IOException
import java.io.InputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.Arrays

/** A picker can supply a non-seekable ICO/CUR stream. Keep the prefix so a
 * truncated winning entry can still yield an earlier, complete resolution. */
class PickedIcon {
    var data: ByteArray = ByteArray(6 + 16 * 256)
    var size: Int = 0
    private var ended: Boolean = false

    private fun choose(fileLength: Int): Long {
        if (fileLength < 22) return 0
        if (NativeCore.READY) return NativeCore.iconDirectory(data, fileLength)
        return iconEntryFallback(data, ByteBuffer.wrap(data).order(ByteOrder.LITTLE_ENDIAN), fileLength)
    }

    @Throws(IOException::class)
    fun read(`in`: ImageInput): Long {
        fill(`in`, data.size)
        if (ended) return choose(size)
        // No later entry can beat this one within the existing picker limit.
        val best = choose(ImageInput.LIMIT)
        if (best == 0L) return 0
        val end = (best.ushr(32)).toInt() + best.toInt()
        fill(`in`, end)
        return if (size < end) choose(size) else best
    }

    // Preserve BitmapFactory's full-input fallback for unrecognised payloads.
    @Throws(IOException::class)
    fun finish(`in`: ImageInput) {
        fill(`in`, ImageInput.LIMIT)
    }

    @Throws(IOException::class)
    private fun fill(`in`: InputStream, target: Int) {
        while (!ended && size < target) {
            if (size == data.size) {
                val next = `in`.read()
                if (next < 0) {
                    ended = true
                    break
                }
                // A declared offset alone must never allocate a multi-MiB array.
                data = Arrays.copyOf(data, Math.min(target, Math.max(16384, size * 2)))
                data[size++] = next.toByte()
                continue
            }
            val n = `in`.read(data, size, Math.min(target, data.size) - size)
            if (n < 0)
                ended = true
            else if (n > 0)
                size += n
            else {
                val next = `in`.read()
                if (next < 0)
                    ended = true
                else
                    data[size++] = next.toByte()
            }
        }
    }

    companion object {

        fun iconEntryFallback(data: ByteArray?, buf: ByteBuffer, length: Int): Long {
            val reserved = buf.getShort(0).toInt() and 0xFFFF
            val type = buf.getShort(2).toInt() and 0xFFFF
            val count = buf.getShort(4).toInt() and 0xFFFF
            if (reserved != 0 || (type != 1 && type != 2) || count <= 0 || count > 256) {
                return 0
            }
            var bestOffset = -1
            var bestSize = -1
            var bestScore = -1
            for (i in 0 until count) {
                val dirPos = 6 + i * 16
                if (dirPos + 16 > data!!.size || dirPos + 16 > length) break
                var w = data[dirPos].toInt() and 0xFF
                if (w == 0) w = 256
                var h = data[dirPos + 1].toInt() and 0xFF
                if (h == 0) h = 256
                val bpp = buf.getShort(dirPos + 6).toInt() and 0xFFFF
                val bytesInRes = buf.getInt(dirPos + 8)
                val imgOffset = buf.getInt(dirPos + 12)
                if (imgOffset < 0 || bytesInRes <= 0 || imgOffset > length - bytesInRes) continue
                val score = w * h * Math.max(1, bpp)
                if (score > bestScore) {
                    bestScore = score
                    bestOffset = imgOffset
                    bestSize = bytesInRes
                }
            }
            return if (bestOffset < 0) 0 else (bestOffset.toLong() shl 32) or bestSize.toLong()
        }
    }
}
