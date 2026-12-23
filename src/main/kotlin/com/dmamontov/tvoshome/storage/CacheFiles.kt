package com.dmamontov.tvoshome

import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.nio.charset.StandardCharsets

object CacheFiles {

    @JvmStatic external fun smallText0(path: ByteArray?, expected: Int): String?

    // The fast path only serves the app's internal JSON. The system file
    // chooser and external backups keep their normal Android I/O semantics.
    @Throws(IOException::class)
    fun readPrivate(file: File): String? {
        if (NativeCore.READY && file.isAbsolute()) {
            val length = file.length()
            if (length > 0 && length <= 8192) {
                val value = smallText0(file.getPath().toByteArray(StandardCharsets.UTF_8), length.toInt())
                if (value != null) return value
            }
        }
        return readText(file)
    }

    // If the file grows during a read, keep the additional data too.
    @Throws(IOException::class)
    fun readText(file: File): String {
        FileInputStream(file).use({ `in` ->
            val size = Math.min(file.length(), (1024 * 1024).toLong()).toInt()
            val data = ByteArray(size)
            var count = 0
            while (count < size) {
                val n = `in`.read(data, count, size - count)
                if (n <= 0) break
                count += n
            }
            val extra = `in`.read()
            if (extra == -1) return String(data, 0, count, StandardCharsets.UTF_8)
            val more = ByteArrayOutputStream()
            more.write(data, 0, count)
            more.write(extra)
            copy(`in`, more)
            return more.toString("UTF-8")
        })
    }

    // Decode from the actual filled prefix. A separate transfer buffer and
    // ByteArrayOutputStream.toByteArray() would both duplicate the response.
    @Throws(IOException::class)
    fun readResponse(input: InputStream): String {
        input.use({ `in` ->
            var bytes = ByteArray(8192)
            var count = 0
            while (true) {
                if (count == bytes.size) {
                    val extra = `in`.read()
                    if (extra < 0) break
                    if (count == Integer.MAX_VALUE) throw IOException("Response too large")
                    bytes = java.util.Arrays.copyOf(bytes, Math.min(2L * count, Integer.MAX_VALUE.toLong()).toInt())
                    bytes[count++] = extra.toByte()
                }
                val n = `in`.read(bytes, count, bytes.size - count)
                if (n < 0) break
                if (n == 0) {
                    val one = `in`.read()
                    if (one < 0) break
                    bytes[count++] = one.toByte()
                } else
                    count += n
            }
            return String(bytes, 0, count, StandardCharsets.UTF_8)
        })
    }

    // Independent partial files let two simultaneous requests finish safely.
    @Throws(IOException::class)
    fun storeImage(source: InputStream, target: File) {
        val part = File.createTempFile("poster-", ".part", target.getParentFile())
        try {
            FileOutputStream(part).use({ out -> copy(source, out) })
            if (!part.renameTo(target) && !target.isFile()) throw IOException("Cannot publish poster")
        } finally
        {
            part.delete()
        }
    }

    @Throws(IOException::class)
    private fun copy(`in`: InputStream, out: OutputStream) {
        val data = ByteArray(16384)
        while (true) {
            val n = `in`.read(data)
            if (n <= 0) break
            out.write(data, 0, n)
        }
    }
}
