package com.dmamontov.tvoshome.present

import com.dmamontov.tvoshome.CssLayers
import java.io.ByteArrayInputStream
import java.io.IOException
import java.nio.charset.StandardCharsets
import java.util.Arrays
import java.util.Random

object LegacyCssTest {
    private var count: Int = 0

    private fun check(ok: Boolean) {
        if (!ok) throw AssertionError("CSS " + count)
        ++count
    }

    @Throws(IOException::class)
    private fun compare(source: ByteArray, nativePath: Boolean) {
        val expected = LegacyCss.unwrapCascadeLayers(String(source, StandardCharsets.UTF_8))
            .toByteArray(StandardCharsets.UTF_8)
        val input = Arrays.copyOf(source, source.size + 7)
        Arrays.fill(input, source.size, input.size, 72.toByte())
        val length = CssLayers.unwrap(input, source.size)
        if (nativePath) {
            check(length == expected.size)
            check(Arrays.equals(expected, Arrays.copyOf(input, length)))
        } else {
            check(length == -1)
            check(Arrays.equals(source, Arrays.copyOf(input, source.size)))
        }
        check(input[source.size].toInt() == 72)
        val body = LegacyCss.read(ByteArrayInputStream(source))
        check(body.available() == expected.size)
        for (b in expected) check(body.read() == (b.toInt() and 255))
        check(body.read() == -1)
    }

    @Throws(Exception::class)
    @JvmStatic
    fun main(args: Array<String>) {
        val nativeMode = args.size == 0 || "fallback" != args[0]
        val patterns = arrayOf<String>("", "x", "a { font: 'текст 🎨' }", "@layer;", "@layer a,b; .a { color:green }", "@layer a { @layer b { .c { test:'}'; } } @layer q; }", "@layer", "@layer a /*{*/{a}", "@layer t{ /**/ /*}*/ .b { color:red } }", "x@layer \"a;\\\"\" { hello }", "@layer {'unterminated}", "/* @layer hidden; */", "@layer /* never", "@layer {{a}", "@layer a; @layer a{ b } tail", "@layer 雪 {a{content:'🔔'}}", "a\u0000@layer b;z")
        for (s in patterns) compare(s.toByteArray(StandardCharsets.UTF_8), nativeMode)
        val random = Random(607)
        for (n in 0..259) {
            val css = StringBuilder()
            for (i in 0..8) css.append(patterns[random.nextInt(patterns.size)])
            compare(css.toString().toByteArray(StandardCharsets.UTF_8), nativeMode)
        }
        val bad = byteArrayOf(0xc0.toByte(), 0xaf.toByte(), 0, 31)
        compare(bad, false)
        var nested = "p{}"
        for (i in 0..64) nested = "@layer{" + nested + "}"
        compare(nested.toByteArray(StandardCharsets.UTF_8), false)
        check(CssLayers.unwrap(ByteArray(1), 2) < 0)
        check(CssLayers.unwrap(null, 0) < 0)
        println("Legacy CSS checks=" + count + " native=" + nativeMode)
    }
}
