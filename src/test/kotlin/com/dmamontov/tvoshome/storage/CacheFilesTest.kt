package com.dmamontov.tvoshome

import java.io.File
import java.io.FileOutputStream
import java.nio.charset.StandardCharsets
import java.util.Arrays

/** JVM and Android. A single private temporary file, no home data. */
object CacheFilesTest {
    private fun check(ok: Boolean) {
        if (!ok) throw AssertionError("private cache input")
    }

    @Throws(Exception::class)
    private fun compare(file: File, data: ByteArray, fast: Boolean) {
        FileOutputStream(file).use({ stream -> stream.write(data) })
        val expected = String(data, StandardCharsets.UTF_8)
        check(expected == CacheFiles.readPrivate(file))
        if (!NativeCore.READY) return
        val path = file.getAbsolutePath().toByteArray(StandardCharsets.UTF_8)
        val actual = CacheFiles.smallText0(path, data.size)
        check(if (fast) expected == actual else actual == null)
        check(CacheFiles.smallText0(path, data.size + 1) == null)
        check(CacheFiles.smallText0(path, data.size - 1) == null)
    }

    @Throws(Exception::class)
    @JvmStatic
    fun main(args: Array<String>) {
        check(NativeCore.READY == (args.size == 0 || "fallback" != args[0]))
        val file = File.createTempFile("кэш-🎬-", ".json", if (args.size > 1) File(args[1]) else null)
        try {
            for (n in intArrayOf(0, 1, 127, 4095, 4096, 8191, 8192, 8193, 16384)) {
                val input = ByteArray(n)
                for (i in 0 until n) input[i] = (i % 128).toByte()
                compare(file, input, n != 0 && n <= 8192)
            }
            val suffix = "👩‍🎤\u0000東京 Мой фильм".toByteArray(StandardCharsets.UTF_8)
            val input = ByteArray(8192)
            Arrays.fill(input, 'a'.toByte())
            System.arraycopy(suffix, 0, input, input.size - suffix.size, suffix.size)
            compare(file, input, true)
            compare(file, Arrays.copyOf(input, input.size - 1), false)
            compare(file, byteArrayOf(0xff.toByte()), false)
            compare(file, "�".toByteArray(StandardCharsets.UTF_8), false)
            if (NativeCore.READY) {
                check(CacheFiles.smallText0(null, 1) == null)
                check(CacheFiles.smallText0(byteArrayOf('/'.toByte(), 0, 'a'.toByte()), 1) == null)
                check(CacheFiles.smallText0(byteArrayOf('a'.toByte()), 1) == null)
            }
        } finally
        {
            check(file.delete())
        }
        println("Private cache text native=" + NativeCore.READY)
    }
}
