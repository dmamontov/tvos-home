package com.dmamontov.tvoshome

import android.graphics.Bitmap
import android.os.Build
import java.nio.ByteBuffer

/** Optional fast paths for private software images. */
object NativePixels {

    private val LOADED: Boolean = NativeCore.READY

    fun srgb(src: Bitmap): Boolean {
        // Android getPixels converts from wide colour spaces to sRGB.
        return (LOADED && src.getConfig() == Bitmap.Config.ARGB_8888 && ((Build.VERSION.SDK_INT < 26 || (src.getColorSpace() != null && src.getColorSpace()!!.isSrgb()))))
    }

    fun blur(dst: Bitmap, radius: Int, passes: Int): Boolean {
        return srgb(dst) && dst.isMutable() && blur0(dst, radius, passes)
    }

    fun panel(dst: Bitmap): Boolean {
        return srgb(dst) && dst.isMutable() && panel0(dst)
    }

    fun blank(src: Bitmap): Int {
        if (!src.hasAlpha()) return 0
        return if (srgb(src)) blank0(src) else -1
    }

    @JvmStatic private external fun corner0(src: Bitmap): Int

    @JvmStatic private external fun launchEdge0(src: Bitmap, opaque: Boolean): Int

    fun roundedCorner(src: Bitmap?): Boolean {
        if (!src!!.hasAlpha()) return false
        if (srgb(src)) {
            val result = corner0(src)
            if (result >= 0) return result == 1
        }
        val w = src.getWidth()
        val h = src.getHeight()
        return (
            (
                (
                    (src.getPixel(0, 0).ushr(24)) < 180 || (src.getPixel(w - 1, 0).ushr(24)) < 180 ||
                        (src.getPixel(0, h - 1).ushr(24)) < 180 || (src.getPixel(w - 1, h - 1).ushr(24)) < 180
                    )
                ) &&
                (src.getPixel(w / 2, 0).ushr(24)) >= 200 && (src.getPixel(w / 2, h - 1).ushr(24)) >= 200 &&
                (src.getPixel(0, h / 2).ushr(24)) >= 200 && (src.getPixel(w - 1, h / 2).ushr(24)) >= 200
            )
    }

    fun launchEdge(src: Bitmap): Int {
        return if (srgb(src)) launchEdge0(src, !src.hasAlpha()) else 1
    }

    fun accent(src: Bitmap, banner: Boolean): Int {
        return if (srgb(src)) accent0(src, !src.hasAlpha(), banner) else 1
    }

    fun iconColor(icon: Bitmap, scratch: IntArray?): Int {
        val color = accent(icon, false)
        if (color != 1) return color
        // Use Android's exact unpremultiplication for translucent content.
        if (scratch != null) icon.getPixels(scratch, 0, 16, 0, 0, 16, 16)
        var r = 0
        var g = 0
        var b = 0
        var n = 0
        for (i in 0..255) {
            val p = if (scratch != null) scratch[i] else icon.getPixel(i % 16, i / 16)
            if ((p.ushr(24)) < 128) continue
            r += (p shr 16) and 255
            g += (p shr 8) and 255
            b += p and 255
            n++
        }
        return if (n == 0) 0 else android.graphics.Color.rgb(r / n, g / n, b / n)
    }

    // A negative result requests the platform implementation. Zero is a
    // successful scan with no matching pixels. Bounds use exclusive ends.
    fun bounds(src: Bitmap?, flat: Boolean, result: IntArray): Int {
        if (!LOADED || src!!.getConfig() != Bitmap.Config.ARGB_8888 || (flat && !srgb(src))) return -1
        return bounds0(src, !src.hasAlpha(), flat, result)
    }

    fun edge(src: Bitmap, x: Int, y: Int): Int {
        return if (srgb(src)) edge0(src, !src.hasAlpha(), x, y) else 1
    }

    fun logoBounds(src: Bitmap, result: IntArray): Int {
        return if (srgb(src) && (!src.hasAlpha() || src.isPremultiplied()))
            logoBounds0(src, !src.hasAlpha(), result)
        else
            -1
    }

    fun logo(src: Bitmap, x: Int, y: Int, dst: Bitmap, peak: Int, ink: Int): Boolean {
        return LOADED && dst.isMutable() && logo0(src, x, y, dst, peak, ink)
    }

    fun solid(src: Bitmap, inset: Int, size: Int): Int {
        return if (canMask(src)) solid0(src, inset, size) else -1
    }

    fun extract(src: Bitmap, left: Int, top: Int, width: Int, height: Int, white: Boolean): Bitmap? {
        if (!LOADED || width < 1 || height < 1) return null
        val out = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        if (extract0(src, left, top, out, white)) return out
        out.recycle()
        return null
    }

    fun wordmark(src: Bitmap, top: Int, end: Int, youtube: Boolean, result: IntArray): Int {
        return if (srgb(src) && src.isMutable() && src.hasAlpha() && src.isPremultiplied())
            wordmark0(src, top, end, youtube, result)
        else
            -1
    }

    fun visible(plane: ByteBuffer, stride: Int, w: Int, h: Int): Int {
        return if (LOADED && plane.isDirect())
            visible0(plane, plane.position(), plane.limit(), stride, w, h)
        else
            -1
    }

    fun startsVideo(data: ByteArray, hevc: Boolean): Int {
        return if (LOADED) startsVideo0(data, hevc) else -1
    }

    fun canMask(fg: Bitmap): Boolean {
        return LOADED && fg.hasAlpha() && fg.getConfig() == Bitmap.Config.ARGB_8888
    }

    fun mask(fg: Bitmap, dst: Bitmap, left: Int, top: Int): Boolean {
        return canMask(fg) && dst.isMutable() && mask0(fg, dst, left, top)
    }

    fun copy(plane: ByteBuffer, stride: Int, dst: Bitmap): Boolean {
        return (
            LOADED && plane.isDirect() && dst.isMutable() &&
                copy0(plane, plane.position(), plane.limit(), stride, dst)
            )
    }

    /** Private in-memory snapshot. Preserve premultiplied channels byte for byte. */
    class Packed constructor(src: Bitmap, private val data: ByteArray) {
        private val width: Int
        private val height: Int
        private val density: Int
        private val alpha: Boolean

        init {
            width = src.getWidth()
            height = src.getHeight()
            density = src.getDensity()
            alpha = src.hasAlpha()
        }

        val size: Int get() {
            return data.size
        }
        fun rawSize(): Int {
            return width * height * 4
        }

        fun restore(): Bitmap {
            val result = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
            result.setDensity(density)
            result.setHasAlpha(alpha)
            if (unpack0(data, result)) return result
            result.recycle()
            throw IllegalStateException("Invalid in-memory bitmap")
        }
    }

    fun pack(src: Bitmap?, preview: Boolean = false): Packed? {
        if ((
            !LOADED || src == null || src.isRecycled() || src.getConfig() != Bitmap.Config.ARGB_8888 ||
                (src.hasAlpha() && !src.isPremultiplied()) || src.hasMipMap() ||
                src.getNinePatchChunk() != null
            )
        )
            return null
        if (Build.VERSION.SDK_INT >= 26 && (src.getColorSpace() == null || !src.getColorSpace()!!.isSrgb()))
            return null
        val data = pack0(src, preview)
        return if (data == null) null else Packed(src, data)
    }

    fun icon(data: ByteArray?, offset: Int, size: Int, w: Int, h: Int): Bitmap? {
        if (!LOADED) return null
        val dst = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        if (icon0(data!!, offset, size, dst)) return dst
        dst.recycle()
        return null
    }

    @JvmStatic private external fun icon0(data: ByteArray, offset: Int, size: Int, dst: Bitmap): Boolean

    @JvmStatic private external fun panel0(dst: Bitmap): Boolean

    @JvmStatic private external fun blank0(src: Bitmap): Int

    @JvmStatic private external fun accent0(src: Bitmap, opaque: Boolean, banner: Boolean): Int

    @JvmStatic private external fun bounds0(src: Bitmap, opaque: Boolean, flat: Boolean, result: IntArray): Int

    @JvmStatic private external fun edge0(src: Bitmap, opaque: Boolean, x: Int, y: Int): Int

    @JvmStatic private external fun logoBounds0(src: Bitmap, opaque: Boolean, result: IntArray): Int

    @JvmStatic private external fun logo0(src: Bitmap, x: Int, y: Int, dst: Bitmap, peak: Int, ink: Int): Boolean

    @JvmStatic private external fun solid0(src: Bitmap, inset: Int, size: Int): Int

    @JvmStatic private external fun extract0(src: Bitmap, left: Int, top: Int, dst: Bitmap, white: Boolean): Boolean

    @JvmStatic private external fun wordmark0(src: Bitmap, top: Int, end: Int, youtube: Boolean, result: IntArray): Int

    @JvmStatic private external fun visible0(plane: ByteBuffer, start: Int, end: Int, stride: Int, w: Int, h: Int): Int

    @JvmStatic private external fun startsVideo0(data: ByteArray, hevc: Boolean): Int

    @JvmStatic private external fun pack0(src: Bitmap, preview: Boolean): ByteArray?

    @JvmStatic private external fun unpack0(data: ByteArray, dst: Bitmap): Boolean

    @JvmStatic private external fun blur0(dst: Bitmap, radius: Int, passes: Int): Boolean

    @JvmStatic private external fun mask0(fg: Bitmap, dst: Bitmap, left: Int, top: Int): Boolean

    @JvmStatic private external fun copy0(plane: ByteBuffer, start: Int, limit: Int, stride: Int, dst: Bitmap): Boolean
}
