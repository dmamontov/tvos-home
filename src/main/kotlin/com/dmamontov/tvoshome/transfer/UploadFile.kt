package com.dmamontov.tvoshome

import android.os.ParcelFileDescriptor
import java.io.Closeable
import java.io.EOFException
import java.io.FileDescriptor
import java.io.FileOutputStream
import java.io.IOException
import java.io.RandomAccessFile

/** Bounded search and extraction over a completed presentation upload. */
class UploadFile
@Throws(IOException::class)
constructor(private val file: RandomAccessFile) : Closeable {
    private val input: ParcelFileDescriptor?
    private val size: Long
    private var scratch: ByteArray? = null

    init {
        size = file.length()
        input = if (NativeCore.READY && "Dalvik" == System.getProperty("java.vm.name"))
            duplicate(file.getFD())
        else
            null
    }

    private fun duplicate(fd: FileDescriptor): ParcelFileDescriptor? {
        try {
            return ParcelFileDescriptor.dup(fd)
        } catch (unavailable: IOException) {
            return null
        }
    }

    @Throws(IOException::class)
    public override fun close() {
        if (input != null) input.close()
    }

    private fun buffer(): ByteArray? {
        if (scratch == null) scratch = ByteArray(16384)
        return scratch
    }

    @Throws(IOException::class)
    fun find(needle: ByteArray, start: Long): Long {
        var start = start
        if (start < 0 || needle.size == 0) throw IOException("Invalid boundary")
        if (size - start < needle.size) return -1
        if (input != null && needle.size <= 4096) {
            val result = find0(input.getFd(), needle, start, size)
            if (result >= -1) return result
        }
        // Carry a partial match over short reads. Always advance, including
        // when the delimiter itself exceeds the size of the read buffer.
        val prefix = IntArray(needle.size)
        run({
            var i = 1
            var j = 0
            while (i < needle.size) {
                while (j > 0 && needle[i] != needle[j]) j = prefix[j - 1]
                if (needle[i] == needle[j]) ++j
                prefix[i] = j
                i++
            }
        })
        file.seek(start)
        val bytes = buffer()
        var matched = 0
        while (start < size) {
            val count = file.read(bytes, 0, Math.min(size - start, bytes!!.size.toLong()).toInt())
            if (count <= 0) throw EOFException()
            for (i in 0 until count) {
                while (matched > 0 && bytes[i] != needle[matched]) matched = prefix[matched - 1]
                if (bytes[i] == needle[matched] && ++matched == needle.size)
                    return start + i.toLong() + 1 - needle.size
            }
            start += count.toLong()
        }
        return -1
    }

    @Throws(IOException::class)
    fun copy(out: FileOutputStream, start: Long, end: Long) {
        var start = start
        if (start < 0 || end < start || end > size) throw EOFException()
        if (input != null) {
            duplicate(out.getFD())!!.use({ output ->
                if (output != null) {
                    // Never retry a partial write on the same output.
                    if (!extract0(input.getFd(), output.getFd(), start, end))
                        throw IOException("Incomplete upload")
                    return
                }
            })
        }
        file.seek(start)
        val bytes = buffer()
        while (start < end) {
            val n = Math.min(end - start, bytes!!.size.toLong()).toInt()
            file.readFully(bytes, 0, n)
            out.write(bytes, 0, n)
            start += n.toLong()
        }
    }

    companion object {
        @JvmStatic private external fun find0(fd: Int, needle: ByteArray, start: Long, end: Long): Long

        @JvmStatic private external fun extract0(input: Int, output: Int, start: Long, end: Long): Boolean
    }
}
