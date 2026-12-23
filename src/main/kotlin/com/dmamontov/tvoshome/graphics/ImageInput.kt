package com.dmamontov.tvoshome

import java.io.FilterInputStream
import java.io.IOException
import java.io.InputStream
import java.util.ArrayDeque

/** Read bounds and pixels from one provider stream, including a non-seekable pipe.
 * Only the header is replayed. Extra blocks drop as soon as the decoder consumes them. */
class ImageInput private constructor(private val source: InputStream, private val maxBlocks: Int) : InputStream() {
    private var buffer: ByteArray? = ByteArray(BLOCK)
    private var extra: ArrayDeque<ByteArray>? = null
    private var position: Int = 0
    private var end: Int = 0
    private var last: Int = 0
    private var recording: Boolean = false
    private var overflow: Boolean = false

    // Peek without disturbing the cursor or consuming the ICO directory.
    val isIcon: Boolean
        @Throws(IOException::class)
        get() {
            if (buffer == null) throw IOException("Closed stream")
            while (end < 6) if (!append()) return false
            val count = (buffer!![4].toInt() and 255) or ((buffer!![5].toInt() and 255) shl 8)
            return (
                buffer!![0].toInt() == 0 && buffer!![1].toInt() == 0 && (buffer!![2].toInt() == 1 || buffer!![2].toInt() == 2) &&
                    buffer!![3].toInt() == 0 && count > 0 && count <= 256
                )
        }

    constructor(source: InputStream) : this(Limited(source), LIMIT / BLOCK) {}

    fun beginBounds() {
        recording = true
    }

    fun rewindForPixels(): Boolean {
        if (overflow || !recording || buffer == null) return false
        recording = false
        position = 0
        if (extra != null) {
            // Every block except the last is full, including on short reads.
            last = end
            extra!!.addLast(buffer)
            buffer = extra!!.removeFirst()
            end = BLOCK
        }
        return true
    }

    @Throws(IOException::class)
    private fun append(): Boolean {
        val n = source.read(buffer, end, BLOCK - end)
        if (n < 0) return false
        if (n == 0) {
            val b = source.read()
            if (b < 0) return false
            buffer!![end++] = b.toByte()
        } else
            end += n
        return true
    }

    @Throws(IOException::class)
    private fun fill(): Boolean {
        if (buffer == null) throw IOException("Closed stream")
        if (position < end) return true
        if (recording) {
            if (end < BLOCK) return append()
            // Check for EOF before growing or declaring the header too large.
            val next = source.read()
            if (next < 0) return false
            if (extra == null) extra = ArrayDeque<ByteArray>()
            if (extra!!.size + 1 == maxBlocks) {
                overflow = true
                recording = false
                extra = null
            } else {
                extra!!.addLast(buffer)
                buffer = ByteArray(BLOCK)
            }
            position = 0
            end = 1
            buffer!![0] = next.toByte()
            return true
        }
        position = 0
        if (extra != null) {
            buffer = extra!!.removeFirst()
            end = if (extra!!.isEmpty()) last else BLOCK
            if (extra!!.isEmpty()) extra = null
            return true
        }
        end = 0
        return append()
    }

    @Throws(IOException::class)
    public override fun read(): Int {
        return if (fill()) buffer!![position++].toInt() and 255 else -1
    }

    @Throws(IOException::class)
    public override fun read(out: ByteArray, offset: Int, count: Int): Int {
        if (buffer == null) throw IOException("Closed stream")
        if (offset < 0 || count < 0 || count > out.size - offset) throw IndexOutOfBoundsException()
        if (count == 0) return 0
        if (!recording && extra == null && position == end && count >= BLOCK)
            return source.read(out, offset, count)
        if (!fill()) return -1
        val n = Math.min(count, end - position)
        System.arraycopy(buffer, position, out, offset, n)
        position += n
        return n
    }

    @Throws(IOException::class)
    public override fun skip(count: Long): Long {
        if (buffer == null) throw IOException("Closed stream")
        if (count <= 0) return 0
        var skipped: Long = 0
        while (skipped < count) {
            if (!recording && extra == null && position == end)
                return skipped + source.skip(count - skipped)
            if (!fill()) break
            val n = Math.min(count - skipped, (end - position).toLong()).toInt()
            position += n
            skipped += n.toLong()
        }
        return skipped
    }

    @Throws(IOException::class)
    public override fun available(): Int {
        if (buffer == null) throw IOException("Closed stream")
        var bytes = (end - position).toLong()
        if (!recording && extra != null) bytes += (extra!!.size - 1).toLong() * BLOCK + last
        return Math.min(Integer.MAX_VALUE.toLong(), bytes + source.available()).toInt()
    }

    @Throws(IOException::class)
    public override fun close() {
        if (buffer == null) return
        extra = null
        buffer = null
        source.close()
    }

    /** Keep the same input ceiling on reads and skips, including when rewinding. */
    private class Limited(source: InputStream) : FilterInputStream(source) {
        private var remaining: Int = LIMIT

        @Throws(IOException::class)
        public override fun read(): Int {
            if (remaining == 0) return -1
            val b = super.read()
            if (b >= 0) remaining--
            return b
        }

        @Throws(IOException::class)
        public override fun read(b: ByteArray, offset: Int, len: Int): Int {
            if (len == 0) return 0
            if (remaining == 0) return -1
            val n = super.read(b, offset, Math.min(remaining, len))
            if (n > 0) remaining -= n
            return n
        }

        @Throws(IOException::class)
        public override fun skip(n: Long): Long {
            val skipped = super.skip(Math.min(remaining.toLong(), n))
            remaining -= skipped.toInt()
            return skipped
        }

        @Throws(IOException::class)
        public override fun available(): Int {
            return Math.min(remaining, super.available())
        }
    }

    companion object {
        val LIMIT: Int = 20 * 1024 * 1024
        private const val BLOCK: Int = 16384
        fun provider(source: InputStream?, canReopen: Boolean): ImageInput {
            // The player can be asked again for unusually long headers. Shelf
            // providers may be single-use, so keep their original replay range.
            return ImageInput(source!!, if (canReopen) 4 else Integer.MAX_VALUE / BLOCK + 1)
        }
    }
}
