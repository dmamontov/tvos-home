package com.dmamontov.tvoshome

import java.io.InputStream
import java.io.OutputStream

/** A PNG owned by one recent card. Android encodes into fixed-size blocks.
 * Freeze before publishing. Each decoder gets an independent cursor. */
class PreviewBytes(private val limit: Int) : OutputStream() {
    private var blocks: Array<ByteArray?>? = arrayOfNulls<ByteArray>(4)
    private var discarded: Boolean = false
    private var frozen: Boolean = false
    var length: Int = 0

    private fun accept(count: Int): Boolean {
        if (frozen) throw IllegalStateException()
        if (discarded) return false
        if (count < limit - length) return true
        // Keeping the old LZ4 block or bitmap is cheaper. Let the platform
        // finish encoding without allocating or retaining any more output.
        blocks = null
        discarded = true
        return false
    }

    private fun block(): ByteArray {
        val index = length / BLOCK
        if (index == blocks!!.size) blocks = blocks!!.copyOf(index * 2)
        if (blocks!![index] == null) {
            // The exclusive limit may be smaller than a block, for example
            // when trying to improve on a very small LZ4 image.
            val remaining = limit - 1 - index * BLOCK
            blocks!![index] = ByteArray(Math.min(BLOCK, remaining))
        }
        return blocks!![index]!!
    }

    public override fun write(value: Int) {
        if (!accept(1)) return
        block()[length % BLOCK] = value.toByte()
        ++length
    }

    public override fun write(bytes: ByteArray, offset: Int, count: Int) {
        var offset = offset
        var count = count
        if (offset < 0 || count < 0 || count > bytes.size - offset) throw IndexOutOfBoundsException()
        if (!accept(count)) return
        while (count > 0) {
            val p = length % BLOCK
            val n = Math.min(count, BLOCK - p)
            System.arraycopy(bytes, offset, block(), p, n)
            length += n
            offset += n
            count -= n
        }
    }

    fun finish(): PreviewBytes? {
        frozen = true
        if (discarded || length == 0) return null
        val tail = length % BLOCK
        if (tail != 0 && blocks!![length / BLOCK]!!.size != tail)
            blocks!![length / BLOCK] = blocks!![length / BLOCK]!!.copyOf(tail)
        return this
    }

    fun decode(): android.graphics.Bitmap? {
        if (!frozen || discarded || length == 0) throw IllegalStateException()
        if (length <= BLOCK) return android.graphics.BitmapFactory.decodeByteArray(blocks!![0], 0, length)
        return android.graphics.BitmapFactory.decodeStream(open())
    }

    fun open(): InputStream {
        if (!frozen || discarded) throw IllegalStateException()
        return object : InputStream() {
            private var position: Int = 0
            private var mark: Int = 0
            public override fun available(): Int {
                return length - position
            }
            public override fun markSupported(): Boolean {
                return true
            }
            public override fun mark(readLimit: Int) {
                mark = position
            }
            public override fun reset() {
                position = mark
            }
            public override fun read(): Int {
                if (position == length) return -1
                val i = position++
                return blocks!![i / BLOCK]!![i % BLOCK].toInt() and 255
            }
            public override fun skip(count: Long): Long {
                val n = Math.min(available().toLong(), Math.max(0, count)).toInt()
                position += n
                return n.toLong()
            }
            public override fun read(dst: ByteArray, offset: Int, count: Int): Int {
                var offset = offset
                if (offset < 0 || count < 0 || count > dst.size - offset) throw IndexOutOfBoundsException()
                if (count == 0) return 0
                if (position == length) return -1
                val total = Math.min(count, available())
                var left = total
                while (left > 0) {
                    val p = position % BLOCK
                    val n = Math.min(left, BLOCK - p)
                    System.arraycopy(blocks!![position / BLOCK]!!, p, dst, offset, n)
                    position += n
                    offset += n
                    left -= n
                }
                return total
            }
        }
    }

    companion object {
        private const val BLOCK: Int = 16384
    }
}
