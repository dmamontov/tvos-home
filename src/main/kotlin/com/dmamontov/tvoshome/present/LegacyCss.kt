// Ported to Kotlin and modified by dmamontov for tvOS Home.
package com.dmamontov.tvoshome.present

import com.dmamontov.tvoshome.CssLayers
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.nio.charset.StandardCharsets

/**
 * Removes CSS cascade layers (@layer) for WebViews older than Chrome 99, which ignore layered
 * rules entirely (port of LegacyWebViewCss.kt): statement layers are dropped, block layers are
 * unwrapped in place.
 */
class LegacyCss private constructor() : ByteArrayOutputStream(16 * 1024) {

    private fun open(): ByteArrayInputStream {
        val length = CssLayers.unwrap(buf, count)
        if (length >= 0) {
            // WebView may retain the stream after this request has returned.
            val result = if (buf.size - length > 8192) java.util.Arrays.copyOf(buf, length) else buf
            return ByteArrayInputStream(result, 0, length)
        }
        val css = unwrapCascadeLayers(String(buf, 0, count, StandardCharsets.UTF_8))
        return ByteArrayInputStream(css.toByteArray(StandardCharsets.UTF_8))
    }

    companion object {

        @Throws(IOException::class)
        fun read(`in`: InputStream): ByteArrayInputStream {
            val data = LegacyCss()
            val block = ByteArray(16 * 1024)
            while (true) {
                val n = `in`.read(block)
                if (n <= 0) break
                data.write(block, 0, n)
            }
            return data.open()
        }

        private const val LAYER: String = "@layer"
        fun unwrapCascadeLayers(css: String): String {
            if (!css.contains(LAYER)) return css
            val out = StringBuilder(css.length)
            var i = 0
            while (i < css.length) {
                val at = css.indexOf(LAYER, i)
                if (at == -1) {
                    out.append(css, i, css.length)
                    break
                }
                out.append(css, i, at)
                val end = preludeEnd(css, at + LAYER.length)
                if (end == -1) {
                    out.append(css, at, css.length)
                    break
                }
                val c = css[end]
                if (c == ';') {
                    i = end + 1
                } else if (c == '{') {
                    val close = matchingBrace(css, end)
                    if (close == -1) {
                        out.append(css, at, css.length)
                        break
                    }
                    out.append(unwrapCascadeLayers(css.substring(end + 1, close)))
                    i = close + 1
                } else {
                    out.append(css, at, end + 1)
                    i = end + 1
                }
            }
            return out.toString()
        }

        private fun preludeEnd(css: String, start: Int): Int {
            var i = start
            while (i < css.length) {
                val c = css[i]
                if (c == ';' || c == '{') return i
                if (c == '\'' || c == '"')
                    i = skipString(css, i)
                else if (c == '/' && i + 1 < css.length && css[i + 1] == '*') i = skipComment(css, i)
                i++
            }
            return -1
        }

        private fun matchingBrace(css: String, open: Int): Int {
            var depth = 0
            var i = open
            while (i < css.length) {
                val c = css[i]
                if (c == '{')
                    depth++
                else if (c == '}') {
                    depth--
                    if (depth == 0) return i
                } else if (c == '\'' || c == '"')
                    i = skipString(css, i)
                else if (c == '/' && i + 1 < css.length && css[i + 1] == '*') i = skipComment(css, i)
                i++
            }
            return -1
        }

        private fun skipString(css: String, q: Int): Int {
            val quote = css[q]
            var i = q + 1
            while (i < css.length) {
                if (css[i] == '\\') {
                    i++
                    i++
                    continue
                }
                if (css[i] == quote) return i
                i++
            }
            return css.length - 1
        }

        private fun skipComment(css: String, start: Int): Int {
            val end = css.indexOf("*/", start + 2)
            return if (end == -1) css.length - 1 else end + 1
        }
    }
}
