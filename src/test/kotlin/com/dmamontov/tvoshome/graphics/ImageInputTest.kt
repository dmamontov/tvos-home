package com.dmamontov.tvoshome

import java.io.ByteArrayInputStream
import java.io.InputStream

/** Run with -Xmx12m to catch buffering the entire 20 MiB stream. */
object ImageInputTest {
    private fun check(ok: Boolean) {
        if (!ok) throw AssertionError()
    }

    private class Pipe : InputStream() {
        var pos: Int = 0
        var closed: Boolean = false

        public override fun read(): Int {
            return pos++ and 255
        }

        public override fun read(b: ByteArray, offset: Int, len: Int): Int {
            val n = Math.min(len, 701)
            for (i in 0 until n) b[offset + i] = read().toByte()
            return n
        }

        public override fun close() {
            closed = true
        }
    }

    @Throws(Exception::class)
    private fun header(icon: Boolean, vararg bytes: Byte) {
        ImageInput(ByteArrayInputStream(bytes)).use({ `in` ->
            check(`in`.isIcon == icon)
            for (b in bytes) check(`in`.read() == (b.toInt() and 255))
            check(`in`.read() == -1)
        })
    }

    @Throws(Exception::class)
    @JvmStatic
    fun main(args: Array<String>) {
        header(false)
        header(false, *byteArrayOf(0, 0, 1, 0, 1))
        header(true, *byteArrayOf(0, 0, 1, 0, 1, 0))
        header(true, *byteArrayOf(0, 0, 2, 0, 0, 1))
        header(false, *byteArrayOf(0, 0, 1, 0, 1, 1))
        val source = Pipe()
        ImageInput(source).use({ `in` ->
            check(!`in`.isIcon)
            `in`.beginBounds()
            for (i in 0..97999) check(`in`.read() == (i and 255))
            `in`.rewindForPixels()
            val buf = ByteArray(16384)
            var pos = 0
            while (true) {
                val n = `in`.read(buf)
                if (n < 0) break
                for (i in 0 until n) check((buf[i].toInt() and 255) == (pos++ and 255))
            }
            check(pos == ImageInput.LIMIT && source.pos == pos)
            check(`in`.read() == -1 && `in`.skip(5) == 0L)
        })
        check(source.closed)
        println("Image stream: short reads, ICO/CUR, header replay, ceiling and close OK")
    }
}
