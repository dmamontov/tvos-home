package com.dmamontov.tvoshome

import com.dmamontov.tvoshome.FileInbox.Failure
import java.io.BufferedInputStream
import java.io.EOFException
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.nio.charset.StandardCharsets
import java.util.HashMap
import java.util.Locale

/** Private to one request. Only the wire format is handled here. */
class ReceiveInput(`in`: InputStream, private val nativeParser: Boolean) : BufferedInputStream(`in`, 16384) {

    @Throws(IOException::class)
    fun header(): Array<String?> {
        // Keep every byte in the existing stream buffer until we know where
        // the body starts. Legal headers longer than the buffer can still be
        // read from the beginning using the original line reader.
        if (nativeParser) {
            val spans = IntArray(SLOTS)
            while (count < buf.size) {
                val n = `in`.read(buf, count, buf.size - count)
                if (n <= 0) break
                count += n
                val end = header0(buf, count, spans)
                if (end < 0) throw Failure(400)
                if (end == 0) continue
                pos = end
                val fields = arrayOfNulls<String>(SLOTS)
                for (i in fields.indices) {
                    val span = spans[i]
                    if (span >= 0)
                        fields[i] = String(buf, span.ushr(16), span and 65535, StandardCharsets.US_ASCII)
                }
                return fields
            }
        }
        val request = ReceiveServer.line(this).split((" ").toRegex()).dropLastWhile({ it.isEmpty() }).toTypedArray()
        if (request.size != 3 || !request[2].startsWith("HTTP/1.")) throw Failure(400)
        val fields = HashMap<String, String>()
        var left = 16384
        while (true) {
            val header = ReceiveServer.line(this)
            if (header.isEmpty()) break
            val sep = header.indexOf(':')
            left -= header.length + 2
            if (left < 0 || sep <= 0 || fields.size >= 64) throw Failure(400)
            val key = header.substring(0, sep).lowercase(Locale.ROOT)
            if (fields.put(key, header.substring(sep + 1).trim({ it <= ' ' })) != null) throw Failure(400)
        }
        val values = arrayOf<String?>(request[0], request[1], fields.get("host"), fields.get("origin"), fields.get("content-length"), fields.get("transfer-encoding"), fields.get("expect"), fields.get("x-file-size"), null, null, null, null, null)
        if ("POST" == request[0]) {
            val parts = request[1].split(("/").toRegex(), 4).toTypedArray()
            if (parts.size >= 3 && parts[0].isEmpty()) {
                values[PATH] = null
                values[ACTION] = parts[1]
                values[TOKEN] = parts[2]
                if (parts.size == 4) {
                    val item = parts[3].split(("\\?ext=").toRegex(), 2).toTypedArray()
                    values[ITEM] = item[0]
                    if (item.size == 2) {
                        val details = item[1].split(("&bytes=").toRegex(), 2).toTypedArray()
                        values[EXT] = details[0]
                        if (details.size == 2) values[SIZE] = details[1]
                    }
                }
            }
        }
        return values
    }

    fun body(chunked: Boolean): InputStream {
        if (chunked && !nativeParser) return ReceiveServer.Chunks(this)
        return Body(this, chunked)
    }

    // After the last header this connection carries a single body. Preserve
    // prefetched bytes and use the same array for all subsequent socket reads.
    fun transferBuffer(chunked: Boolean, total: Long): ByteArray {
        var capacity = if (total < 0) 65536 else Math.min(65536, total).toInt()
        if (chunked) capacity = Math.max(1024, capacity)
        // The fallback chunk reader calls BufferedInputStream.read repeatedly
        // for framing, so its destination must stay separate.
        if (chunked && !nativeParser) return ByteArray(capacity)
        if (capacity > buf.size) {
            val next = ByteArray(capacity)
            System.arraycopy(buf, pos, next, 0, count - pos)
            count -= pos
            pos = 0
            buf = next
        }
        return buf
    }

    @Throws(IOException::class)
    private fun readBlock(data: ByteArray?, off: Int, length: Int): Int {
        if (data != buf) return super.read(data, off, length)
        // A borrowed buffer always receives the payload at offset zero. The
        // bytes after the current fragment must survive a short read.
        if (off != 0) throw IndexOutOfBoundsException()
        if (pos >= count) return `in`.read(data, 0, length)
        val n = Math.min(length, count - pos)
        if (pos != 0) System.arraycopy(data, pos, data, 0, n)
        pos += n
        return n
    }

    // A GET is the last request on this connection. Its header buffer can
    // be reused for the response, even if the browser sent more input.
    @Throws(IOException::class)
    fun copyAsset(asset: InputStream, out: OutputStream, remaining: Int) {
        var remaining = remaining
        while (remaining > 0) {
            val n = asset.read(buf, 0, Math.min(remaining, buf.size))
            if (n <= 0) throw EOFException()
            out.write(buf, 0, n)
            remaining -= n
        }
        out.flush()
    }

    // The decoder can compact multiple chunks directly in the read buffer.
    private class Body(private val source: ReceiveInput, chunked: Boolean) : InputStream() {
        private val state: LongArray?
        private var one: ByteArray? = null

        init {
            state = if (chunked) LongArray(3) else null
        }

        @Throws(IOException::class)
        public override fun read(): Int {
            if (one == null) one = ByteArray(1)
            return if (read(one, 0, 1) < 0) -1 else one!![0].toInt() and 255
        }

        @Throws(IOException::class)
        public override fun read(data: ByteArray?, off: Int, len: Int): Int {
            if (off < 0 || len < 0 || off > data!!.size - len) throw IndexOutOfBoundsException()
            if (len == 0) return 0
            if (state == null) return source.readBlock(data, off, len)
            while (state[0] != DONE.toLong()) {
                var n = source.readBlock(data, off, Math.min(len, 65536))
                if (n < 0) throw EOFException()
                if (n == 0) {
                    val first = source.read()
                    if (first < 0) throw EOFException()
                    data[off] = first.toByte()
                    n = 1
                }
                val written = decode0(data, off, n, state)
                if (written < 0) throw Failure(400)
                if (written > 0) return written
            }
            return -1
        }

        companion object {
            private const val DONE: Int = 8
        }
    }

    companion object {
        const val METHOD: Int = 0
        const val PATH: Int = 1
        const val HOST: Int = 2
        const val ORIGIN: Int = 3
        const val LENGTH: Int = 4
        const val TRANSFER: Int = 5
        const val EXPECT: Int = 6
        const val FILE_SIZE: Int = 7
        const val ACTION: Int = 8
        const val TOKEN: Int = 9
        const val ITEM: Int = 10
        const val EXT: Int = 11
        const val SIZE: Int = 12
        private const val SLOTS: Int = 13

        @JvmStatic external fun header0(input: ByteArray, count: Int, spans: IntArray): Int

        @JvmStatic external fun decode0(block: ByteArray?, off: Int, n: Int, state: LongArray?): Int
    }
}
