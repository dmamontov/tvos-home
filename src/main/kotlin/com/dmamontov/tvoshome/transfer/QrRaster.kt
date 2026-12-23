package com.dmamontov.tvoshome

import android.graphics.Bitmap
import io.nayuki.qrcodegen.QrCode
import kotlin.math.sqrt

/** Common short links go directly from C++ to a row-major module matrix. */
object QrRaster {
    @JvmStatic fun modules(text: String?): ByteArray? =
        if (NativeCore.READY) modules0(text) else null

    @JvmStatic fun draw(bits: ByteArray?, out: Bitmap, border: Int): Boolean {
        if (!NativeCore.READY || bits == null || !out.isMutable || out.config != Bitmap.Config.ARGB_8888)
            return false
        return draw0(out, bits, sqrt(bits.size.toDouble()).toInt(), border)
    }

    @JvmStatic fun draw(qr: QrCode, out: Bitmap, border: Int): Boolean {
        if (!NativeCore.READY || !out.isMutable || out.config != Bitmap.Config.ARGB_8888 ||
            border !in 0..8192 || out.width < qr.size + 2 * border
        ) return false
        val bits = ByteArray(qr.size * qr.size)
        var i = 0
        for (y in 0 until qr.size) for (x in 0 until qr.size)
            bits[i++] = if (qr.getModule(x, y)) 1 else 0
        return draw0(out, bits, qr.size, border)
    }

    @JvmStatic private external fun modules0(text: String?): ByteArray?

    @JvmStatic private external fun draw0(out: Bitmap, bits: ByteArray, count: Int, border: Int): Boolean
}
