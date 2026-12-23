package com.dmamontov.tvoshome

import java.util.Random

/** A direct clamped convolution, independent of both sliding-window implementations. */
object PixelBlurTest {
    private fun reference(source: IntArray, w: Int, h: Int, r: Int, horizontal: Boolean): IntArray {
        val count = 2 * r + 1
        return IntArray(source.size) { index ->
            val x = index % w
            val y = index / w
            var red = 0
            var green = 0
            var blue = 0
            for (delta in -r..r) {
                val sx = if (horizontal) (x + delta).coerceIn(0, w - 1) else x
                val sy = if (horizontal) y else (y + delta).coerceIn(0, h - 1)
                val c = source[sy * w + sx]
                red += (c ushr 16) and 255
                green += (c ushr 8) and 255
                blue += c and 255
            }
            -0x1000000 or ((red / count) shl 16) or ((green / count) shl 8) or (blue / count)
        }
    }

    @JvmStatic
    fun main(args: Array<String>) {
        val random = Random(87)
        var compared = 0
        var count = 0
        val sizes = listOf(
            1 to 1, 1 to 17, 13 to 1, 3 to 5, 41 to 12, 48 to 27,
            160 to 90, 192 to 108, 240 to 135, 480 to 270
        )
        for ((w, h) in sizes) {
            for (radius in intArrayOf(0, 2, 3, 4, 5)) {
                val input = IntArray(w * h) { random.nextInt() }
                var expected = input
                val passes = if (w == 480) 2 else 3
                repeat(passes) {
                    expected = reference(expected, w, h, radius, true)
                    expected = reference(expected, w, h, radius, false)
                }
                val actual = input.clone()
                PixelBlur.apply(actual, w, h, radius, passes)
                check(actual.contentEquals(expected)) { "$w x $h r=$radius" }
                if (NativeCore.READY) {
                    val direct = input.clone()
                    val done = NativeCore.blurArgb(direct, w, h, radius, passes)
                    check(done == (radius in 2..5))
                    check(direct.contentEquals(if (done) expected else input))
                    check(!NativeCore.blurArgb(direct, w + 1, h, 3, passes))
                    check(!NativeCore.blurArgb(direct, w, h, 3, 9))
                    check(direct.contentEquals(if (done) expected else input))
                }
                compared += input.size
                count++
            }
        }
        println("Blur: $count images, $compared identical pixels")
    }
}
