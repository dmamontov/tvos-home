package com.dmamontov.tvoshome

import java.io.IOException
import java.io.InputStream
import java.nio.charset.StandardCharsets
import java.util.regex.Matcher
import java.util.regex.Pattern

/** Match the same ASCII video IDs in metadata and UTF-8 search results. */
object VideoIds {
    private const val LENGTH: Int = 11
    private val PREFIX: ByteArray = "\"videoId\":\"".toByteArray(StandardCharsets.US_ASCII)
    private object Fallback {
        val LINK: Pattern = Pattern.compile(
            "(?:/vi/|/vi_webp/|v=|youtu\\.be/|/embed/|/shorts/)([a-zA-Z0-9_-]{11})"
        )
    }

    private fun valid(c: Int): Boolean {
        return c >= 'A'.toInt() && c <= 'Z'.toInt() || c >= 'a'.toInt() && c <= 'z'.toInt() || c >= '0'.toInt() && c <= '9'.toInt() || c == '_'.toInt() || c == '-'.toInt()
    }

    fun extract(raw: String?): String {
        if (raw == null || raw.isEmpty()) return ""
        val s = raw.trim({ it <= ' ' })
        if (NativeCore.READY) {
            val at = NativeCore.videoLink(s)
            if (at != -2) return if (at < 0) "" else s.substring(at, at + LENGTH)
        }
        return extractFallback(s)
    }

    fun extractFallback(s: String): String {
        if (s.length == LENGTH) {
            for (i in 0 until LENGTH) if (!valid(s[i].toInt())) return ""
            return s
        }
        val m = Fallback.LINK.matcher(s)
        return if (m.find()) m.group(1) else ""
    }

    @Throws(IOException::class)
    fun firstResult(input: InputStream): String {
        // Retain just enough bytes for a match straddling a network read.
        val suffix = PREFIX.size + LENGTH
        val buffer = ByteArray(8192 + suffix)
        var kept = 0
        while (true) {
            val n = input.read(buffer, kept, 8192)
            if (n <= 0) break
            val end = kept + n
            val at = if (NativeCore.READY) NativeCore.videoResult(buffer, end) else resultFallback(buffer, end)
            if (at >= 0) return String(buffer, at, LENGTH, StandardCharsets.US_ASCII)
            kept = Math.min(end, suffix)
            System.arraycopy(buffer, end - kept, buffer, 0, kept)
        }
        return ""
    }

    fun resultFallback(buffer: ByteArray, end: Int): Int {
        val suffix = PREFIX.size + LENGTH
        candidates@ for (i in 0 until end - suffix) {
            if (buffer[i] != '"'.toByte() || buffer[i + suffix] != '"'.toByte()) continue
            for (j in 1 until PREFIX.size)
                if (buffer[i + j] != PREFIX[j]) continue@candidates
            val start = i + PREFIX.size
            for (j in 0 until LENGTH) if (!valid(buffer[start + j].toInt())) continue@candidates
            return start
        }
        return -1
    }
}
