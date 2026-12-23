package com.dmamontov.tvoshome

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.drawable.Drawable

/** Composes the installed apps' art on the 5:3 home cards. */
object TvArtwork {

    /** Keep the full source coordinates. On Mi TV a cropped bitmap snaps
     * differently during fractional translations, even with padding. */
    class Symbol(w: Int, h: Int, bounds: RectF) {
        val pixels: DockLayer
        private val area: Rect = Rect()

        init {
            pixels = DockLayer(Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888))
            bounds.roundOut(area)
            area.inset(-2, -2)
            if (!area.intersect(0, 0, w, h)) area.set(0, 0, w, h)
        }

        fun layout(bounds: FloatArray, w: Int, h: Int, sw: Int, sh: Int) {
            DockGeometry.layout(
                bounds, w, h, sw, sh, pixels.width, pixels.height,
                area.left, area.top, area.right, area.bottom
            )
        }

        fun draw(canvas: Canvas, mark: Bitmap?, dest: RectF, bounds: FloatArray, dx: Float, dy: Float, paint: Paint) {
            dest.set(bounds[8], bounds[9], bounds[10], bounds[11])
            dest.offset(dx, dy)
            canvas.drawBitmap(mark!!, area, dest, paint)
        }

        fun drawOnCard(canvas: Canvas, paint: Paint) {
            canvas.drawBitmap(pixels.bitmap()!!, null, Rect(0, 0, canvas.getWidth(), canvas.getHeight()), paint)
        }
    }

    // Only split a native 16:9 banner when its entire outer band is one
    // opaque colour. Keep the exact antialiasing and the same 81% fit as
    // BannerArt. No thresholding of letter edges or moving rectangular matte.
    fun splitFlatBanner(entry: MainActivity.AppEntry, source: Bitmap, w: Int, h: Int): Boolean {
        val sw = source.getWidth()
        val sh = source.getHeight()
        if (sw < 64 || sw > 640 || sw <= 1.69f * sh || sw >= 2.05f * sh) return false
        val matte = source.getPixel(0, 0)
        if (Color.alpha(matte) != 255 || source.getPixel(sw - 1, sh - 1) != matte) return false
        val region = Rect()
        val mark = flatMark(source, region)
        if (mark == null) return false
        val scale = w * 0.81f / sw
        val dest = RectF(region.left * scale, region.top * scale, region.right * scale, region.bottom * scale)
        dest.offset((w - sw * scale) / 2f, (h - sh * scale) / 2f)
        entry.plate = DockLayer.solid(matte)
        entry.newSymbol(w, h, dest).drawBitmap(mark, null, dest, Paint(Paint.FILTER_BITMAP_FLAG))
        mark.recycle()
        return true
    }

    fun flatMark(source: Bitmap, region: Rect): Bitmap? {
        val bounds = IntArray(4)
        val found = NativePixels.bounds(source, true, bounds)
        if (found == 0) return null
        if (found > 0) {
            region.set(bounds[0] - 1, bounds[1] - 1, bounds[2] + 1, bounds[3] + 1)
            val mark = NativePixels.extract(
                source,
                region.left,
                region.top,
                region.width(),
                region.height(),
                false
            )
            if (mark != null) return mark
        }
        return flatMarkFallback(source, region)
    }

    fun flatMarkFallback(source: Bitmap, region: Rect): Bitmap? {
        val sw = source.getWidth()
        val sh = source.getHeight()
        val matte = source.getPixel(0, 0)
        val pixels = IntArray(sw * sh)
        source.getPixels(pixels, 0, sw, 0, 0, sw, sh)
        var left = sw
        var right = 0
        var top = sh
        var bottom = 0
        var y = 0
        var i = 0
        while (y < sh) {
            var x = 0
            while (x < sw) {
                if (pixels[i] == matte) {
                    pixels[i] = 0
                    x++
                    i++
                    continue
                }
                if (x < 2 || x >= sw - 2 || y < 2 || y >= sh - 2 || Color.alpha(pixels[i]) != 255)
                    return null
                left = Math.min(left, x)
                right = Math.max(right, x + 1)
                top = Math.min(top, y)
                bottom = Math.max(bottom, y + 1)
                x++
                i++
            }
            y++
        }
        if (right <= left || bottom <= top) return null
        region.set(left - 1, top - 1, right + 1, bottom + 1)
        return Bitmap.createBitmap(
            pixels,
            region.top * sw + region.left,
            sw,
            region.width(),
            region.height(),
            Bitmap.Config.ARGB_8888
        )
    }

    // These Android TV banners have extra padding or a second line of text.
    // Use only the primary mark if its expected margins are actually present.
    // A replacement banner from the app falls back to the normal crop.
    fun wordmark(pkg: String?, banner: Drawable?, home: MainActivity.AppEntry?): Bitmap? {
        val youtube = "com.google.android.youtube.tv" == pkg
        if (banner == null || (!youtube && "ru.kinopoisk.tv" != pkg)) return null
        val w = 360
        val h = 216
        val src = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        try {
            return composeWordmark(banner, home, youtube, src)
        } finally
        {
            src.recycle()
        }
    }

    private fun composeWordmark(
        banner: Drawable?,
        home: MainActivity.AppEntry?,
        youtube: Boolean,
        src: Bitmap
    ): Bitmap? {
        val w = src.getWidth()
        val h = src.getHeight()
        val old = banner!!.copyBounds()
        try {
            val iw = banner.getIntrinsicWidth()
            val ih = banner.getIntrinsicHeight()
            if (iw < 1 || ih < 1) return null
            val scale = Math.max(w / iw.toFloat(), h / ih.toFloat())
            val x = Math.round((w - iw * scale) / 2)
            val y = Math.round((h - ih * scale) / 2)
            banner.setBounds(x, y, w - x, h - y)
            val raster = Canvas(src)
            if (youtube) raster.drawColor(Color.WHITE)
            banner.draw(raster)
        } catch (unsupported: IllegalArgumentException) {
            return null
        } catch (unsupported: IllegalStateException) {
            return null
        } finally
        {
            banner.setBounds(old)
        }
        val top = if (youtube) 40 else 55
        val bottom = if (youtube) 176 else 121
        val bounds = IntArray(4)
        var ink = NativePixels.wordmark(src, top, bottom, youtube, bounds)
        val mark = Rect(bounds[0], bounds[1], bounds[2], bounds[3])
        if (ink < 0) ink = wordmarkFallback(src, top, bottom, youtube, mark)
        if ((
            mark.width() < 165 || mark.width() > 310 || Math.abs(mark.centerX() - w / 2) > 10 ||
                mark.top < top + 3 || mark.bottom > bottom - 3 ||
                mark.height() < 19 || mark.height() > (if (youtube) 78 else 37) ||
                ink < mark.width() * mark.height() / 5
            )
        )
            return null
        if (youtube && (mark.width() < mark.height() * 3 || mark.width() > mark.height() * 6))
            return null
        val out = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(out)
        val p = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG or Paint.DITHER_FLAG)
        if (youtube) {
            canvas.drawColor(Color.WHITE)
        } else {
            p.setShader(
                LinearGradient(
                    w * 0.52f,
                    h * 0.67f,
                    w * 0.62f,
                    h * 1.09f,
                    intArrayOf(-0xfcfcfd, -0xd7ebf9, -0x40b5fa, -0x8000),
                    floatArrayOf(0f, 0.35f, 0.78f, 1f),
                    Shader.TileMode.CLAMP
                )
            )
            canvas.drawPaint(p)
            p.setShader(null)
        }
        val scale = w * (if (youtube) 0.70f else 0.735f) / mark.width()
        mark.inset(-2, -2)
        val dx = scale * mark.width() / 2
        val dy = scale * mark.height() / 2
        val dest = RectF(w / 2f - dx, h / 2f - dy, w / 2f + dx, h / 2f + dy)
        if (home != null) {
            if (youtube) {
                home.plate = DockLayer.solid(Color.WHITE)
            } else {
                home.plate = DockLayer(out.copy(Bitmap.Config.ARGB_8888, false))
            }
            home.newSymbol(w, h, dest).drawBitmap(src, mark, dest, p)
        }
        canvas.drawBitmap(src, mark, dest, p)
        return out
    }

    fun wordmarkFallback(src: Bitmap, top: Int, bottom: Int, youtube: Boolean, mark: Rect): Int {
        val w = src.getWidth()
        val pixels = IntArray(w * (bottom - top))
        src.getPixels(pixels, 0, w, 0, top, w, bottom - top)
        var ink = 0
        for (y in top until bottom) {
            for (x in 0 until w) {
                val i = (y - top) * w + x
                val c = pixels[i]
                val min = Math.min(Color.red(c), Math.min(Color.green(c), Color.blue(c)))
                if (Color.alpha(c) < 240) return 0
                if (youtube) {
                    // The source has a pale grey matte. Extend its white point
                    // to the card without hard clipping the edges of letters.
                    pixels[i] = Color.rgb(
                        whitePoint(Color.red(c)),
                        whitePoint(Color.green(c)),
                        whitePoint(Color.blue(c))
                    )
                } else {
                    // Preserve the antialiased edge of the white lettering.
                    val alpha = Math.max(0, Math.min(255, (min - 24) * 255 / 215))
                    pixels[i] = Color.argb(alpha, 255, 255, 255)
                }
                if (if (youtube) min < 158 else min > 155) {
                    mark.union(x, y, x + 1, y + 1)
                    ink++
                }
            }
        }
        src.setPixels(pixels, 0, w, 0, top, w, bottom - top)
        return ink
    }

    private fun whitePoint(channel: Int): Int {
        return Math.min(255, channel * 255 / 232)
    }
}
