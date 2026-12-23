package com.dmamontov.tvoshome

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.drawable.Drawable
import android.text.TextPaint
import android.text.TextUtils

/** Idle artwork in the app switcher. Lay it out in the real card's pixels,
 * independently of the small cached texture used for the background. */
class RecentMark(context: Context, pkg: String?, label: String?, bundled: Bitmap?, custom: Bitmap?) {
    private var type: TextPaint? = null
    private var image: Paint? = null
    private val bounds: Rect = Rect()
    private val name: String?
    private val symbol: Drawable?
    private val logo: Bitmap?
    private var caption: String = ""
    private var left: Float = 0.toFloat()
    private var baseline: Float = 0.toFloat()
    private var showLogo: Boolean = false

    init {
        var title = if (TextUtils.isEmpty(label)) pkg else DisplayRules.singleLine(label!!, DisplayRules.APP_NAME)
        var vector = 0
        if ("com.android.vending" == pkg)
            vector = R.drawable.recent_play_store
        else if ((
            "com.mediatek.wwtv.tvcenter" == pkg || "com.android.tv" == pkg ||
                "com.google.android.tv" == pkg
            )
        )
            vector = R.drawable.recent_tv
        else if ("de.cyberdream.androidtv.notifications.google" == pkg) {
            vector = R.drawable.recent_notification
            // The full product name is already in the switcher header.
            if (title == "Notifications for Android TV") title = "Notifications"
        } else if ("net.filmix.filmix" == pkg && custom == null) {
            vector = R.drawable.recent_filmix
            title = ""
        }
        name = title
        symbol = if (vector == 0 || custom != null) null else context.getDrawable(vector)!!.mutate()
        if (custom != null)
            logo = custom
        else if (MainActivity.TV_SETTINGS == pkg)
            logo = Glyphs.get("gear", 224, Color.WHITE)
        else
            logo = bundled
    }

    private fun nativeBounds(w: Int, h: Int, iw: Int, ih: Int, vector: Boolean): Boolean {
        if (!NativeCore.READY) return false
        val edges = NativeCore.markBounds(w, h, iw, ih, vector)
        if (edges < 0) return false
        if (edges > 0) {
            bounds.set(
                (edges.ushr(48)).toInt(),
                (edges.ushr(32)).toInt() and 65535,
                (edges.ushr(16)).toInt() and 65535,
                edges.toInt() and 65535
            )
            if (vector)
                symbol!!.setBounds(bounds)
            else
                showLogo = true
        }
        return true
    }

    fun layout(context: Context, w: Int, h: Int) {
        showLogo = false
        caption = ""
        if (w <= 0 || h <= 0) return
        val cx = w * .5f
        val cy = h * .5f
        val raster = logo != null && !logo.isRecycled()
        if (raster && !nativeBounds(w, h, logo!!.getWidth(), logo.getHeight(), false)) {
            // Never enlarge a low-resolution raster to fill the card. At
            // higher display densities switch to live type if it gets too small.
            val scale = Math.min(1f, Math.min(.24f * w / logo.getWidth(), .148f * h / logo.getHeight()))
            val dw = logo.getWidth() * scale
            val dh = logo.getHeight() * scale
            if (dw >= w * .065f && dh >= h * .04f) {
                bounds.set(
                    Math.round(cx - dw / 2),
                    Math.round(cy - dh / 2),
                    Math.round(cx + dw / 2),
                    Math.round(cy + dh / 2)
                )
                showLogo = true
            }
        }
        if (showLogo) {
            if (image == null) image = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
            return
        }

        // Use a crisp wordmark for apps that provide only a small app icon.
        // Keep the symbol and the baseline in proportion as a long name shrinks.
        val ratio = if (symbol == null) 0f else symbol.getIntrinsicWidth() / symbol.getIntrinsicHeight().toFloat()
        if (symbol != null && name!!.isEmpty()) {
            if (nativeBounds(w, h, symbol.getIntrinsicWidth(), symbol.getIntrinsicHeight(), true)) return
            val dy = h * .05f
            val dx = dy * ratio
            symbol.setBounds(
                Math.round(cx - dx),
                Math.round(cy - dy),
                Math.round(cx + dx),
                Math.round(cy + dy)
            )
            return
        }
        if (type == null) {
            type = TextPaint(Paint.ANTI_ALIAS_FLAG or Paint.SUBPIXEL_TEXT_FLAG)
            type!!.setTypeface(Ui.font(context, if (symbol == null) "display" else "semibold"))
            type!!.setLetterSpacing(if (symbol == null) -0.012f else -0.038f)
            type!!.setColor(-0x50401)
        }
        var size = h * (if (symbol != null) .083f else .089f)
        type!!.setTextSize(size)
        val extra = if (symbol == null) 0f else ratio * 1.13f + .28f
        val maxWidth = w * .53f
        val width = type!!.measureText(name) + size * extra
        if (width > maxWidth) size = Math.max(h * .052f, size * .97f * maxWidth / width)
        type!!.setTextSize(size)
        caption = TextUtils.ellipsize(name, type, maxWidth - size * extra, TextUtils.TruncateAt.END).toString()
        left = cx - (type!!.measureText(caption) + size * extra) * .5f
        type!!.getTextBounds(caption, 0, caption.length, bounds)
        baseline = Math.round(cy - bounds.exactCenterY()).toFloat()
        if (symbol != null) {
            val sh = size * 1.13f
            symbol.setBounds(
                Math.round(left),
                Math.round(cy - sh / 2),
                Math.round(left + ratio * sh),
                Math.round(cy + sh / 2)
            )
            left += size * extra
        }
    }

    fun draw(canvas: Canvas) {
        if (showLogo) {
            canvas.drawBitmap(logo!!, null, bounds, image)
        } else {
            if (symbol != null) symbol.draw(canvas)
            if (!caption.isEmpty()) canvas.drawText(caption, left, baseline, type!!)
        }
    }

    companion object {

        /** Only the app's own 256px artwork enters this path. Reject
         * photographic/gradient plates instead of thresholding their edges. */
        fun logo(b: Bitmap, ink: Int): Bitmap? {
            val box = IntArray(4)
            val peak = NativePixels.logoBounds(b, box)
            if (peak == 0) return null
            if (peak > 0) {
                val mark = Bitmap.createBitmap(box[2] - box[0], box[3] - box[1], Bitmap.Config.ARGB_8888)
                if (NativePixels.logo(b, box[0], box[1], mark, peak, ink)) return mark
                mark.recycle()
            }
            return logoFallback(b, ink)
        }

        fun logoFallback(b: Bitmap, ink: Int): Bitmap? {
            val w = b.getWidth()
            val h = b.getHeight()
            val bg = b.getPixel(0, 0)
            val transparent = Color.alpha(bg) == 0
            val pixels = IntArray(w * h)
            b.getPixels(pixels, 0, w, 0, 0, w, h)
            var peak = 0
            if (!transparent) {
                for (y in 0 until h) {
                    for (x in 0 until w) {
                        val diff = distance(pixels[y * w + x], bg)
                        if ((y == 0 || y == h - 1 || x == 0 || x == w - 1) && diff > 8) return null
                        peak = Math.max(peak, diff)
                    }
                }
                if (peak < 64) return null
            }
            val crop = Rect()
            for (i in pixels.indices) {
                var color = pixels[i]
                if (!transparent) {
                    val alpha = Math.min(255, Math.max(0, distance(color, bg) - 4) * 255 / (peak - 4))
                    color = (alpha shl 24) or ink
                    pixels[i] = color
                }
                if (Color.alpha(color) >= 12) crop.union(i % w, i / w, i % w + 1, i / w + 1)
            }
            if (crop.isEmpty()) return null
            return Bitmap.createBitmap(
                pixels,
                crop.top * w + crop.left,
                w,
                crop.width(),
                crop.height(),
                Bitmap.Config.ARGB_8888
            )
        }

        private fun distance(a: Int, b: Int): Int {
            return Math.max(
                Math.abs(Color.red(a) - Color.red(b)),
                Math.max(Math.abs(Color.green(a) - Color.green(b)), Math.abs(Color.blue(a) - Color.blue(b)))
            )
        }
    }
}
