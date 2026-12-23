package com.dmamontov.tvoshome

/** Separable box filter on the straight ARGB values supplied by Bitmap.getPixels(). */
internal object PixelBlur {
    @JvmStatic fun apply(pixels: IntArray, width: Int, height: Int, radius: Int, passes: Int) {
        if (NativeCore.READY && NativeCore.blurArgb(pixels, width, height, radius, passes)) return
        fallback(pixels, width, height, radius, passes)
    }

    @JvmStatic fun fallback(pixels: IntArray, width: Int, height: Int, radius: Int, passes: Int) {
        val line = IntArray(maxOf(width, height))
        repeat(passes) {
            for (y in 0 until height) {
                val base = y * width
                System.arraycopy(pixels, base, line, 0, width)
                blur(line, width, radius, pixels, base, 1)
            }
            for (x in 0 until width) {
                for (y in 0 until height) line[y] = pixels[y * width + x]
                blur(line, height, radius, pixels, x, width)
            }
        }
    }

    private fun blur(line: IntArray, length: Int, r: Int, pixels: IntArray, base: Int, stride: Int) {
        val n = 2 * r + 1
        var red = 0
        var green = 0
        var blue = 0
        for (i in -r..r) {
            val c = line[maxOf(0, minOf(length - 1, i))]
            red += (c ushr 16) and 255
            green += (c ushr 8) and 255
            blue += c and 255
        }
        var dest = base
        for (i in 0 until length) {
            pixels[dest] = -0x1000000 or ((red / n) shl 16) or ((green / n) shl 8) or (blue / n)
            val old = line[maxOf(0, i - r)]
            val next = line[minOf(length - 1, i + r + 1)]
            red += ((next ushr 16) and 255) - ((old ushr 16) and 255)
            green += ((next ushr 8) and 255) - ((old ushr 8) and 255)
            blue += (next and 255) - (old and 255)
            dest += stride
        }
    }
}
