// Ported to Kotlin and modified by dmamontov for tvOS Home.
package com.dmamontov.tvoshome

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.util.LruCache

/** SF Symbols\u2013style line glyphs for Control Center, drawn in code (no image assets). */
object Glyphs {
    // Symbols range from tiny chevrons to large Settings artwork.
    private val CACHE: LruCache<String, Bitmap> = object : LruCache<String, Bitmap>(2 * 1024 * 1024) {
        protected override fun sizeOf(key: String, value: Bitmap): Int {
            return value.getAllocationByteCount()
        }
    }

    fun trimCache() {
        CACHE.evictAll() // A visible ImageView may still own the bitmap.
    }

    /** Bottom Control Center row. A 24-unit canvas keeps stroke and optical margins consistent. */
    private fun drawShortcut(c: Canvas, p: Paint, name: String, size: Int) {
        c.scale(size / 24f, size / 24f)
        p.setStrokeWidth(1.95f)
        val path = Path()
        when (name) {
            "monitor" -> {
                p.strokeWidth = 2.3f
                path.moveTo(1.5f, 12.5f)
                path.lineTo(6f, 12.5f)
                path.lineTo(9.5f, 3.4f)
                path.lineTo(14.2f, 20.6f)
                path.lineTo(17.6f, 12.5f)
                path.lineTo(22.5f, 12.5f)
                c.drawPath(path, p)
            }
            "analysis" -> {
                p.strokeWidth = 1.65f
                c.drawArc(2.6f, 3.6f, 20.4f, 21.4f, 0f, 270f, true, p)
                c.drawArc(4.8f, 1.4f, 22.6f, 19.2f, -90f, 90f, true, p)
            }
            "cleanup" -> {
                p.strokeWidth = 1.7f
                fun star(x: Float, y: Float, r: Float) {
                    path.rewind()
                    path.moveTo(x,y-r)
                    path.quadTo(x+r*.13f,y-r*.13f,x+r,y)
                    path.quadTo(x+r*.13f,y+r*.13f,x,y+r)
                    path.quadTo(x-r*.13f,y+r*.13f,x-r,y)
                    path.quadTo(x-r*.13f,y-r*.13f,x,y-r)
                    c.drawPath(path,p)
                }
                star(10f,14f,7.8f)
                star(18f,5.5f,3.5f)
            }
            "panelInput" -> {
                path.moveTo(6.5f, 7.5f)
                path.lineTo(6.5f, 6.75f)
                path.quadTo(6.5f, 4.25f, 9f, 4.25f)
                path.lineTo(19f, 4.25f)
                path.quadTo(21.5f, 4.25f, 21.5f, 6.75f)
                path.lineTo(21.5f, 17.25f)
                path.quadTo(21.5f, 19.75f, 19f, 19.75f)
                path.lineTo(9f, 19.75f)
                path.quadTo(6.5f, 19.75f, 6.5f, 17.25f)
                path.lineTo(6.5f, 16.5f)
                path.moveTo(2.5f, 12f)
                path.lineTo(15f, 12f)
                path.moveTo(11.25f, 8.25f)
                path.lineTo(15f, 12f)
                path.lineTo(11.25f, 15.75f)
                c.drawPath(path, p)
            }
            "panelFiles" -> {
                path.moveTo(2.45f, 7.1f)
                path.quadTo(2.45f, 4.4f, 5.15f, 4.4f)
                path.lineTo(8.55f, 4.4f)
                path.cubicTo(10.3f, 4.4f, 10.4f, 6.65f, 12.25f, 6.65f)
                path.lineTo(18.85f, 6.65f)
                path.quadTo(21.55f, 6.65f, 21.55f, 9.35f)
                path.lineTo(21.55f, 17.25f)
                path.quadTo(21.55f, 19.95f, 18.85f, 19.95f)
                path.lineTo(5.15f, 19.95f)
                path.quadTo(2.45f, 19.95f, 2.45f, 17.25f)
                path.close()
                c.drawPath(path, p)
                p.setStrokeWidth(1.6f)
                c.drawLine(2.6f, 9.9f, 21.4f, 9.9f, p)
            }
            "panelGear" -> {
                // Eight rounded notches stay legible at TV viewing distance.
                val turn = android.graphics.Matrix()
                turn.setRotate(-45f)
                path.moveTo(0f, -9.5f)
                for (i in 0..7) {
                    path.cubicTo(2.7f, -9.5f, 1.25f, -8.05f, 3.06f, -7.39f)
                    path.cubicTo(4.88f, -6.73f, 4.82f, -8.62f, 6.718f, -6.718f)
                    path.transform(turn)
                }
                path.close()
                path.offset(12f, 12f)
                c.drawPath(path, p)
                c.drawCircle(12f, 12f, 3.2f, p)
            }
            "panelMotion" -> {
                for (i in 0..2) {
                    val y = 6.4f + 5.6f * i
                    path.moveTo(2.7f, y + 0.75f)
                    path.cubicTo(9f, y - 5.75f, 15f, y + 5.75f, 21.3f, y - 0.75f)
                }
                c.drawPath(path, p)
            }
        }
    }

    fun get(name: String, s: Int, color: Int): Bitmap? {
        var s = s
        if (s <= 0) s = 1
        val key = name + ':'.toString() + s + ':'.toString() + color
        synchronized(CACHE) {
            val cached = CACHE.get(key)
            if (cached != null && !cached.isRecycled()) {
                return cached
            }
        }
        val b = Bitmap.createBitmap(s, s, Bitmap.Config.ARGB_8888)
        val c = Canvas(b)
        val p = Paint(Paint.ANTI_ALIAS_FLAG)
        p.setColor(color)
        p.setStyle(Paint.Style.STROKE)
        p.setStrokeWidth(s * (if (s >= 110) 0.060f else 0.077f))
        p.setStrokeCap(Paint.Cap.ROUND)
        p.setStrokeJoin(Paint.Join.ROUND)
        val m = s / 2f
        val r = RectF()
        val path = Path()
        when (name) {
            "panelInput", "panelFiles", "panelGear", "panelMotion", "monitor", "analysis", "cleanup" -> drawShortcut(c, p, name, s)
            "receive" -> {
                c.scale(s / 24f, s / 24f)
                p.setStrokeWidth(1.9f)
                path.moveTo(12f, 3f)
                path.lineTo(12f, 15f)
                path.moveTo(7.5f, 10.8f)
                path.lineTo(12f, 15.3f)
                path.lineTo(16.5f, 10.8f)
                path.moveTo(3f, 14.5f)
                path.lineTo(3f, 18f)
                path.quadTo(3f, 21f, 6f, 21f)
                path.lineTo(18f, 21f)
                path.quadTo(21f, 21f, 21f, 18f)
                path.lineTo(21f, 14.5f)
                c.drawPath(path, p)
            }
            "rise" -> {
                p.setStrokeWidth(s * 0.09f)
                c.drawLine(s * 0.1f, s * 0.56f, m, s * 0.42f, p)
                c.drawLine(m, s * 0.42f, s * 0.9f, s * 0.56f, p)
            }
            "power" -> {
                p.setStrokeWidth(s * 0.079f)
                r.set(s * 0.136f, s * 0.147f, s * 0.864f, s * 0.875f)
                c.drawArc(r, -51f, 282f, false, p)
                c.drawLine(m, s * 0.115f, m, s * 0.497f, p)
            }
            "wifi" -> {
                // Two broad bands and a solid fan share the same centre.
                val cy = s * 0.86f
                p.setStrokeWidth(s * 0.128f)
                p.setStrokeCap(Paint.Cap.BUTT)
                for (i in 0..1) {
                    val rad = s * (0.425f + i * 0.22f)
                    r.set(m - rad, cy - rad, m + rad, cy + rad)
                    c.drawArc(r, -135f, 90f, false, p)
                }
                p.setStyle(Paint.Style.FILL)
                c.drawArc(m - s * 0.26f, cy - s * 0.26f, m + s * 0.26f, cy + s * 0.26f, -135f, 90f, true, p)
            }
            "ethernet" // three linked network nodes
            -> {
                p.setStrokeWidth(s * 0.075f)
                c.drawLine(m, s * 0.36f, m, s * 0.5f, p)
                c.drawLine(s * 0.27f, s * 0.5f, s * 0.73f, s * 0.5f, p)
                c.drawLine(s * 0.27f, s * 0.5f, s * 0.27f, s * 0.62f, p)
                c.drawLine(s * 0.73f, s * 0.5f, s * 0.73f, s * 0.62f, p)
                p.setStyle(Paint.Style.FILL)
                r.set(m - s * 0.12f, s * 0.14f, m + s * 0.12f, s * 0.36f)
                c.drawRoundRect(r, s * 0.04f, s * 0.04f, p)
                r.set(s * 0.15f, s * 0.62f, s * 0.39f, s * 0.84f)
                c.drawRoundRect(r, s * 0.04f, s * 0.04f, p)
                r.set(s * 0.61f, s * 0.62f, s * 0.85f, s * 0.84f)
                c.drawRoundRect(r, s * 0.04f, s * 0.04f, p)
            }
            "focusMoon" -> {
                p.setColor((color and 0xFFFFFF) or 0x4D000000)
                p.setStyle(Paint.Style.FILL)
                c.drawCircle(m, m, s * 0.47f, p)
                p.setColor(color)
                c.scale(0.85f, 0.85f, m, m)
                p.setStyle(Paint.Style.FILL)
                path.addCircle(m, m, s * 0.34f, Path.Direction.CW)
                val cut = Path()
                cut.addCircle(m + s * 0.2f, m - s * 0.14f, s * 0.3f, Path.Direction.CW)
                path.op(cut, Path.Op.DIFFERENCE)
                c.drawPath(path, p)
            }
            // fall through
            "moon" -> {
                p.setStyle(Paint.Style.FILL)
                path.addCircle(m, m, s * 0.34f, Path.Direction.CW)
                val cut = Path()
                cut.addCircle(m + s * 0.2f, m - s * 0.14f, s * 0.3f, Path.Direction.CW)
                path.op(cut, Path.Op.DIFFERENCE)
                c.drawPath(path, p)
            }
            "headphones" -> {
                p.setStrokeWidth(s * 0.075f)
                c.drawArc(s * .12f, s * .10f, s * .88f, s * .86f, 180f, 180f, false, p)
                c.drawLine(s * .12f, s * .48f, s * .12f, s * .69f, p)
                c.drawLine(s * .88f, s * .48f, s * .88f, s * .69f, p)
                p.setStyle(Paint.Style.FILL)
                c.drawRoundRect(s * .095f, s * .50f, s * .335f, s * .91f, s * .096f, s * .096f, p)
                c.drawRoundRect(s * .665f, s * .50f, s * .905f, s * .91f, s * .096f, s * .096f, p)
            }
            "audio" -> {
                p.setStrokeWidth(s * 0.047f)
                for (i in 0..2) {
                    val rad = s * (0.18f + 0.115f * i)
                    r.set(m - rad, m - rad, m + rad, m + rad)
                    c.drawArc(r, 126f, 288f, false, p)
                }
                p.setStyle(Paint.Style.FILL)
                path.moveTo(m, s * 0.51f)
                path.lineTo(m + s * 0.22f, s * 0.89f)
                path.lineTo(m - s * 0.22f, s * 0.89f)
                path.close()
                c.drawPath(path, p)
            }
            "store" -> {
                p.setStyle(Paint.Style.FILL)
                path.moveTo(s * 0.135f, s * 0.13f)
                path.quadTo(s * 0.135f, s * 0.024f, s * 0.231f, s * 0.079f)
                path.lineTo(s * 0.88f, s * 0.45f)
                path.quadTo(s * 0.966f, m, s * 0.88f, s * 0.55f)
                path.lineTo(s * 0.231f, s * 0.921f)
                path.quadTo(s * 0.135f, s * 0.976f, s * 0.135f, s * 0.87f)
                path.close()
                c.drawPath(path, p)
                p.setStyle(Paint.Style.STROKE)
                p.setStrokeWidth(s * 0.037f)
                p.setXfermode(android.graphics.PorterDuffXfermode(android.graphics.PorterDuff.Mode.CLEAR))
                c.drawLine(s * 0.12f, s * 0.05f, s * 0.74f, s * 0.67f, p)
                c.drawLine(s * 0.12f, s * 0.95f, s * 0.74f, s * 0.33f, p)
            }
            "speaker" -> {
                p.setStyle(Paint.Style.FILL)
                path.moveTo(s * 0.09f, s * 0.36f)
                path.lineTo(s * 0.25f, s * 0.36f)
                path.lineTo(s * 0.43f, s * 0.19f)
                path.quadTo(s * 0.49f, s * 0.14f, s * 0.49f, s * 0.22f)
                path.lineTo(s * 0.49f, s * 0.78f)
                path.quadTo(s * 0.49f, s * 0.86f, s * 0.43f, s * 0.81f)
                path.lineTo(s * 0.25f, s * 0.64f)
                path.lineTo(s * 0.09f, s * 0.64f)
                path.close()
                c.drawPath(path, p)
                p.setStyle(Paint.Style.STROKE)
                p.setStrokeWidth(s * 0.078f)
                for (i in 0..1) {
                    val rad = (0.23f + i * 0.18f) * s
                    c.drawArc(m - rad, m - rad, m + rad, m + rad, -36f, 72f, false, p)
                }
            }
            "timer" -> {
                p.setStrokeWidth(s * 0.068f)
                c.drawCircle(m, m, s * 0.412f, p)
                c.drawLine(m, m, m - s * 0.21f, m - s * 0.255f, p)
                p.setStyle(Paint.Style.FILL)
                c.drawCircle(m, m, s * 0.062f, p)
            }
            "gamepad" -> {
                r.set(s * 0.08f, s * 0.3f, s * 0.92f, s * 0.74f)
                p.setStyle(Paint.Style.FILL)
                c.drawRoundRect(r, s * 0.2f, s * 0.2f, p)
                p.setColor(-0x1000000)
                p.setXfermode(android.graphics.PorterDuffXfermode(android.graphics.PorterDuff.Mode.CLEAR))
                p.setStyle(Paint.Style.STROKE)
                p.setStrokeWidth(s * 0.06f)
                c.drawLine(s * 0.24f, m + s * 0.02f, s * 0.38f, m + s * 0.02f, p)
                c.drawLine(s * 0.31f, m - s * 0.05f, s * 0.31f, m + s * 0.09f, p)
                p.setStyle(Paint.Style.FILL)
                c.drawCircle(s * 0.66f, m - s * 0.03f, s * 0.035f, p)
                c.drawCircle(s * 0.74f, m + s * 0.06f, s * 0.035f, p)
                p.setXfermode(null)
            }
            "accessibility" -> {
                c.drawCircle(m, m, s * 0.38f, p)
                p.setStyle(Paint.Style.FILL)
                c.drawCircle(m, s * 0.3f, s * 0.05f, p)
                p.setStyle(Paint.Style.STROKE)
                p.setStrokeWidth(s * 0.06f)
                c.drawLine(s * 0.32f, s * 0.42f, s * 0.68f, s * 0.42f, p)
                c.drawLine(m, s * 0.42f, m, s * 0.58f, p)
                c.drawLine(m, s * 0.58f, s * 0.4f, s * 0.74f, p)
                c.drawLine(m, s * 0.58f, s * 0.6f, s * 0.74f, p)
            }
            "gear" -> {
                // Hollow toothed ring with three curved spokes, also used at large sizes in Settings.
                val teeth = if (s >= 96) 36 else 24
                p.setStrokeWidth(s * (if (teeth == 36) 0.034f else 0.046f))
                c.save()
                for (i in 0 until teeth) {
                    c.drawLine(m, s * 0.051f, m, s * 0.105f, p)
                    c.rotate(360f / teeth, m, m)
                }
                c.restore()
                p.setStrokeWidth(s * 0.058f)
                c.drawCircle(m, m, s * 0.378f, p)
                p.setStrokeWidth(s * 0.055f)
                path.moveTo(m, m)
                path.cubicTo(s * 0.65f, s * 0.475f, s * 0.74f, s * 0.51f, s * 0.85f, s * 0.47f)
                c.save()
                for (i in 0..2) {
                    c.drawPath(path, p)
                    c.rotate(120f, m, m)
                }
                c.restore()
                p.setStyle(Paint.Style.FILL)
                c.drawCircle(m, m, s * 0.089f, p)
                val hole = Paint(Paint.ANTI_ALIAS_FLAG)
                hole.setXfermode(android.graphics.PorterDuffXfermode(android.graphics.PorterDuff.Mode.CLEAR))
                c.drawCircle(m, m, s * 0.035f, hole)
            }
            "airplay" -> {
                c.scale(s / 24f, s / 24f)
                path.moveTo(5.5f, 17.5f)
                path.lineTo(4.5f, 17.5f)
                path.quadTo(2f, 17.5f, 2f, 15f)
                path.lineTo(2f, 6f)
                path.quadTo(2f, 3.5f, 4.5f, 3.5f)
                path.lineTo(19.5f, 3.5f)
                path.quadTo(22f, 3.5f, 22f, 6f)
                path.lineTo(22f, 15f)
                path.quadTo(22f, 17.5f, 19.5f, 17.5f)
                path.lineTo(18.5f, 17.5f)
                p.setStrokeWidth(1.85f)
                c.drawPath(path, p)
                path.rewind()
                path.moveTo(11.45f, 13.45f)
                path.quadTo(12f, 12.75f, 12.55f, 13.45f)
                path.lineTo(17.6f, 19.8f)
                path.quadTo(18.3f, 20.75f, 17f, 20.75f)
                path.lineTo(7f, 20.75f)
                path.quadTo(5.7f, 20.75f, 6.4f, 19.8f)
                path.close()
                p.setStyle(Paint.Style.FILL)
                c.drawPath(path, p)
            }
            "input" // a screen with an arrow coming in from the left (Inputs)
            -> {
                r.set(s * 0.3f, s * 0.2f, s * 0.88f, s * 0.8f)
                path.moveTo(s * 0.3f, s * 0.36f)
                path.lineTo(s * 0.3f, s * 0.28f)
                path.quadTo(s * 0.3f, s * 0.2f, s * 0.38f, s * 0.2f)
                path.lineTo(s * 0.8f, s * 0.2f)
                path.quadTo(s * 0.88f, s * 0.2f, s * 0.88f, s * 0.28f)
                path.lineTo(s * 0.88f, s * 0.72f)
                path.quadTo(s * 0.88f, s * 0.8f, s * 0.8f, s * 0.8f)
                path.lineTo(s * 0.38f, s * 0.8f)
                path.quadTo(s * 0.3f, s * 0.8f, s * 0.3f, s * 0.72f)
                path.lineTo(s * 0.3f, s * 0.64f)
                c.drawPath(path, p)
                c.drawLine(s * 0.1f, m, s * 0.6f, m, p)
                c.drawLine(s * 0.47f, s * 0.37f, s * 0.6f, m, p)
                c.drawLine(s * 0.47f, s * 0.63f, s * 0.6f, m, p)
            }
            "antenna" // tuner: a mast with signal arcs
            -> {
                c.drawLine(m, s * 0.42f, m, s * 0.86f, p)
                c.drawLine(s * 0.36f, s * 0.86f, s * 0.64f, s * 0.86f, p)
                for (i in 0..1) {
                    val rad = s * (0.14f + 0.14f * i)
                    r.set(m - rad, s * 0.36f - rad, m + rad, s * 0.36f + rad)
                    c.drawArc(r, -150f, 120f, false, p)
                }
                p.setStyle(Paint.Style.FILL)
                c.drawCircle(m, s * 0.36f, s * 0.06f, p)
            }
            "house" // Home
            -> {
                path.moveTo(s * 0.16f, s * 0.48f)
                path.lineTo(m, s * 0.16f)
                path.lineTo(s * 0.84f, s * 0.48f)
                c.drawPath(path, p)
                r.set(s * 0.26f, s * 0.42f, s * 0.74f, s * 0.84f)
                c.drawRoundRect(r, s * 0.04f, s * 0.04f, p)
                c.drawLine(m, s * 0.84f, m, s * 0.64f, p)
            }
            "shield" // Permissions
            -> {
                path.moveTo(m, s * 0.12f)
                path.lineTo(s * 0.8f, s * 0.26f)
                path.cubicTo(s * 0.8f, s * 0.58f, s * 0.68f, s * 0.78f, m, s * 0.9f)
                path.cubicTo(s * 0.32f, s * 0.78f, s * 0.2f, s * 0.58f, s * 0.2f, s * 0.26f)
                path.close()
                c.drawPath(path, p)
                c.drawLine(s * 0.38f, s * 0.5f, s * 0.47f, s * 0.6f, p)
                c.drawLine(s * 0.47f, s * 0.6f, s * 0.64f, s * 0.4f, p)
            }
            "shelf" // Top Shelf: a wide card above a row of small ones
            -> {
                r.set(s * 0.12f, s * 0.2f, s * 0.88f, s * 0.58f)
                c.drawRoundRect(r, s * 0.06f, s * 0.06f, p)
                p.setStyle(Paint.Style.FILL)
                for (i in 0..2) {
                    r.set(s * (0.12f + i * 0.27f), s * 0.68f, s * (0.34f + i * 0.27f), s * 0.82f)
                    c.drawRoundRect(r, s * 0.03f, s * 0.03f, p)
                }
            }
            "hdmi" -> { // HDMI port: wide top, tapered lower corners, contact strip
                path.moveTo(s * 0.12f, s * 0.34f)
                path.lineTo(s * 0.88f, s * 0.34f)
                path.lineTo(s * 0.88f, s * 0.52f)
                path.lineTo(s * 0.76f, s * 0.66f)
                path.lineTo(s * 0.24f, s * 0.66f)
                path.lineTo(s * 0.12f, s * 0.52f)
                path.close()
                c.drawPath(path, p)
                p.setStrokeWidth(s * 0.06f)
                c.drawLine(s * 0.3f, s * 0.47f, s * 0.7f, s * 0.47f, p)
            }
            "av" -> { // composite: three RCA jacks
                for (i in 0..2) {
                    val x = s * (0.22f + i * 0.28f)
                    c.drawCircle(x, m, s * 0.11f, p)
                    val dot = Paint(p)
                    dot.setStyle(Paint.Style.FILL)
                    c.drawCircle(x, m, s * 0.035f, dot)
                }
            }
            "component" -> { // component video: three jacks in a triangle
                val at = arrayOf<FloatArray>(floatArrayOf(0.5f, 0.3f), floatArrayOf(0.3f, 0.66f), floatArrayOf(0.7f, 0.66f))
                for (q in at) {
                    c.drawCircle(s * q[0], s * q[1], s * 0.12f, p)
                    val dot = Paint(p)
                    dot.setStyle(Paint.Style.FILL)
                    c.drawCircle(s * q[0], s * q[1], s * 0.035f, dot)
                }
            }
            "svideo" -> { // S-Video: round mini-DIN with four pins
                c.drawCircle(m, m, s * 0.32f, p)
                val dot = Paint(p)
                dot.setStyle(Paint.Style.FILL)
                val pins = arrayOf<FloatArray>(floatArrayOf(0.38f, 0.42f), floatArrayOf(0.62f, 0.42f), floatArrayOf(0.36f, 0.6f), floatArrayOf(0.64f, 0.6f))
                for (q in pins) c.drawCircle(s * q[0], s * q[1], s * 0.04f, dot)
                r.set(s * 0.45f, s * 0.68f, s * 0.55f, s * 0.76f)
                c.drawRect(r, dot)
            }
            "vga" -> { // VGA / DVI: D-sub with rows of pins
                path.moveTo(s * 0.1f, s * 0.3f)
                path.lineTo(s * 0.9f, s * 0.3f)
                path.lineTo(s * 0.8f, s * 0.7f)
                path.lineTo(s * 0.2f, s * 0.7f)
                path.close()
                c.drawPath(path, p)
                val dot = Paint(p)
                dot.setStyle(Paint.Style.FILL)
                for (row in 0..1) {
                    for (i in 0 until 5 - row) {
                        c.drawCircle(s * (0.3f + row * 0.05f + i * 0.1f), s * (0.44f + row * 0.13f), s * 0.025f, dot)
                    }
                }
            }
            "displayport" -> { // DisplayPort: rectangle with one cut corner
                path.moveTo(s * 0.12f, s * 0.32f)
                path.lineTo(s * 0.88f, s * 0.32f)
                path.lineTo(s * 0.88f, s * 0.68f)
                path.lineTo(s * 0.26f, s * 0.68f)
                path.lineTo(s * 0.12f, s * 0.54f)
                path.close()
                c.drawPath(path, p)
                p.setStrokeWidth(s * 0.06f)
                c.drawLine(s * 0.32f, s * 0.5f, s * 0.72f, s * 0.5f, p)
            }
            "scart" -> { // SCART: wide connector with one slanted corner
                path.moveTo(s * 0.08f, s * 0.34f)
                path.lineTo(s * 0.92f, s * 0.34f)
                path.lineTo(s * 0.92f, s * 0.66f)
                path.lineTo(s * 0.2f, s * 0.66f)
                path.lineTo(s * 0.08f, s * 0.5f)
                path.close()
                c.drawPath(path, p)
                val dot = Paint(p)
                dot.setStyle(Paint.Style.FILL)
                for (i in 0..5) c.drawCircle(s * (0.28f + i * 0.11f), m, s * 0.025f, dot)
            }
            "usb" -> { // USB trident
                c.drawLine(m, s * 0.86f, m, s * 0.18f, p)
                val fill = Paint(p)
                fill.setStyle(Paint.Style.FILL)
                path.moveTo(m, s * 0.1f)
                path.lineTo(m - s * 0.08f, s * 0.22f)
                path.lineTo(m + s * 0.08f, s * 0.22f)
                path.close()
                c.drawPath(path, fill)
                c.drawCircle(m, s * 0.86f, s * 0.07f, fill)
                c.drawLine(m, s * 0.64f, s * 0.28f, s * 0.48f, p)
                c.drawLine(s * 0.28f, s * 0.48f, s * 0.28f, s * 0.38f, p)
                c.drawCircle(s * 0.28f, s * 0.33f, s * 0.055f, fill)
                c.drawLine(m, s * 0.54f, s * 0.72f, s * 0.4f, p)
                c.drawLine(s * 0.72f, s * 0.4f, s * 0.72f, s * 0.32f, p)
                r.set(s * 0.66f, s * 0.22f, s * 0.78f, s * 0.32f)
                c.drawRect(r, fill)
            }
            "memory" // Two windows in the app switcher.
            -> {
                p.setStrokeWidth(s * 0.073f)
                c.drawRoundRect(s * 0.30f, s * 0.19f, s * 0.92f, s * 0.65f, s * 0.09f, s * 0.09f, p)
                path.moveTo(s * 0.15f, s * 0.38f)
                path.quadTo(s * 0.08f, s * 0.38f, s * 0.08f, s * 0.46f)
                path.lineTo(s * 0.08f, s * 0.73f)
                path.quadTo(s * 0.08f, s * 0.82f, s * 0.17f, s * 0.82f)
                path.lineTo(s * 0.62f, s * 0.82f)
                c.drawPath(path, p)
            }
            "cancel" -> {
                c.drawLine(s * 0.25f, s * 0.25f, s * 0.75f, s * 0.75f, p)
                c.drawLine(s * 0.25f, s * 0.75f, s * 0.75f, s * 0.25f, p)
            }
            "restart" -> {
                p.setStrokeWidth(s * 0.079f)
                r.set(s * 0.137f, s * 0.167f, s * 0.863f, s * 0.893f)
                c.drawArc(r, -85f, 300f, false, p)
                path.moveTo(s * 0.623f, s * 0.054f)
                path.lineTo(s * 0.50f, s * 0.167f)
                path.lineTo(s * 0.623f, s * 0.283f)
                c.drawPath(path, p)
            }
            "refresh" -> { // circular arrow
                r.set(s * 0.2f, s * 0.2f, s * 0.8f, s * 0.8f)
                c.drawArc(r, -60f, 300f, false, p)
                val ax = m + s.toFloat() * 0.3f * Math.cos(Math.toRadians(-60.0)).toFloat()
                val ay = m + s.toFloat() * 0.3f * Math.sin(Math.toRadians(-60.0)).toFloat()
                path.moveTo(ax - s * 0.16f, ay - s * 0.04f)
                path.lineTo(ax, ay)
                path.lineTo(ax - s * 0.02f, ay + s * 0.16f)
                c.drawPath(path, p)
            }
            "back" -> {
                p.setStrokeWidth(s * 0.119f)
                path.moveTo(s * 0.64f, s * 0.20f)
                path.lineTo(s * 0.34f, m)
                path.lineTo(s * 0.64f, s * 0.80f)
                c.drawPath(path, p)
            }
            "deleteLeft" -> {
                p.setStrokeWidth(s * 0.074f)
                path.moveTo(s * 0.32f, s * 0.17f)
                path.lineTo(s * 0.81f, s * 0.17f)
                path.quadTo(s * 0.94f, s * 0.17f, s * 0.94f, s * 0.30f)
                path.lineTo(s * 0.94f, s * 0.70f)
                path.quadTo(s * 0.94f, s * 0.83f, s * 0.81f, s * 0.83f)
                path.lineTo(s * 0.32f, s * 0.83f)
                path.lineTo(s * 0.055f, m)
                path.close()
                c.drawPath(path, p)
                c.drawLine(s * 0.48f, s * 0.39f, s * 0.70f, s * 0.61f, p)
                c.drawLine(s * 0.48f, s * 0.61f, s * 0.70f, s * 0.39f, p)
            }
            "search" -> {
                p.setStrokeWidth(s * 0.077f)
                c.drawCircle(s * 0.411f, s * 0.411f, s * 0.305f, p)
                p.setStrokeWidth(s * 0.095f)
                c.drawLine(s * 0.637f, s * 0.637f, s * 0.89f, s * 0.89f, p)
            }
            "wave" -> { // one smooth arc
                path.moveTo(s * 0.08f, s * 0.62f)
                path.cubicTo(s * 0.28f, s * 0.26f, s * 0.46f, s * 0.28f, s * 0.58f, s * 0.52f)
                path.cubicTo(s * 0.72f, s * 0.78f, s * 0.82f, s * 0.56f, s * 0.94f, s * 0.34f)
                c.drawPath(path, p)
            }
            "mic" // dictation: capsule on a stand
            -> {
                r.set(s * 0.38f, s * 0.12f, s * 0.62f, s * 0.58f)
                c.drawRoundRect(r, s * 0.12f, s * 0.12f, p)
                r.set(s * 0.26f, s * 0.3f, s * 0.74f, s * 0.72f)
                c.drawArc(r, 0f, 180f, false, p)
                c.drawLine(m, s * 0.72f, m, s * 0.88f, p)
            }
            "present" // Presentation: screen with a play triangle
            -> {
                r.set(s * 0.1f, s * 0.2f, s * 0.9f, s * 0.74f)
                c.drawRoundRect(r, s * 0.08f, s * 0.08f, p)
                c.drawLine(s * 0.36f, s * 0.86f, s * 0.64f, s * 0.86f, p)
                p.setStyle(Paint.Style.FILL)
                path.moveTo(s * 0.43f, s * 0.35f)
                path.lineTo(s * 0.62f, s * 0.47f)
                path.lineTo(s * 0.43f, s * 0.59f)
                path.close()
                c.drawPath(path, p)
            }
            "controls" // Control Center glyph: two toggles
            -> {
                p.setStrokeWidth(s * 0.055f)
                r.set(s * 0.125f, s * 0.14f, s * 0.875f, s * 0.405f)
                c.drawRoundRect(r, s * 0.14f, s * 0.14f, p)
                p.setStyle(Paint.Style.FILL)
                c.drawCircle(s * 0.736f, s * 0.2725f, s * 0.079f, p)
                r.set(s * 0.098f, s * 0.55f, s * 0.902f, s * 0.87f)
                c.drawRoundRect(r, s * 0.16f, s * 0.16f, p)
                val knob = Paint(Paint.ANTI_ALIAS_FLAG)
                knob.setXfermode(android.graphics.PorterDuffXfermode(android.graphics.PorterDuff.Mode.CLEAR))
                c.drawCircle(s * 0.263f, s * 0.71f, s * 0.087f, knob)
            }
            "scene" // Landscape frame with mountain peaks and sun (Look and scenes)
            -> {
                r.set(s * 0.12f, s * 0.18f, s * 0.88f, s * 0.82f)
                c.drawRoundRect(r, s * 0.1f, s * 0.1f, p)
                c.drawCircle(s * 0.34f, s * 0.38f, s * 0.07f, p)
                path.moveTo(s * 0.16f, s * 0.78f)
                path.lineTo(s * 0.42f, s * 0.50f)
                path.lineTo(s * 0.58f, s * 0.66f)
                path.lineTo(s * 0.72f, s * 0.46f)
                path.lineTo(s * 0.86f, s * 0.78f)
                c.drawPath(path, p)
            }
            "globe" // Globe icon for Language
            -> {
                c.drawCircle(m, m, s * 0.36f, p)
                c.drawLine(s * 0.14f, m, s * 0.86f, m, p)
                r.set(s * 0.32f, s * 0.14f, s * 0.68f, s * 0.86f)
                c.drawOval(r, p)
            }
            "more" // Three horizontal dots (...) for More apps tile
            -> {
                p.setStyle(Paint.Style.FILL)
                c.drawCircle(s * 0.25f, m, s * 0.08f, p)
                c.drawCircle(m, m, s * 0.08f, p)
                c.drawCircle(s * 0.75f, m, s * 0.08f, p)
            }
            "check_on" // Green circle check badge (#30D158) with white checkmark
            -> {
                p.setStyle(Paint.Style.FILL)
                p.setColor(-0xcf2ea8)
                c.drawCircle(m, m, s * 0.42f, p)
                p.setStyle(Paint.Style.STROKE)
                p.setColor(-0x1)
                p.setStrokeWidth(s * 0.10f)
                path.moveTo(s * 0.30f, s * 0.52f)
                path.lineTo(s * 0.44f, s * 0.66f)
                path.lineTo(s * 0.70f, s * 0.36f)
                c.drawPath(path, p)
            }
            "check_off" // Subtle empty circle when scene is unchecked
            -> {
                p.setStyle(Paint.Style.STROKE)
                p.setColor(0x6BFFFFFF)
                p.setStrokeWidth(s * 0.08f)
                c.drawCircle(m, m, s * 0.38f, p)
            }
            "check_off_dark" // Subtle empty dark circle when focused row is unchecked
            -> {
                p.setStyle(Paint.Style.STROKE)
                p.setColor(0x52000000)
                p.setStrokeWidth(s * 0.08f)
                c.drawCircle(m, m, s * 0.38f, p)
            }
            "checkCircle" -> {
                p.setStyle(Paint.Style.FILL)
                c.drawCircle(m, m, s * 0.48f, p)
                p.setStyle(Paint.Style.STROKE)
                p.setXfermode(android.graphics.PorterDuffXfermode(android.graphics.PorterDuff.Mode.CLEAR))
                c.scale(0.84f, 0.84f, m, m)
                p.setStrokeWidth(s * 0.10f)
                path.moveTo(s * 0.225f, s * 0.51f)
                path.lineTo(s * 0.426f, s * 0.725f)
                path.lineTo(s * 0.775f, s * 0.265f)
                c.drawPath(path, p)
            }
            // fall through
            "check" -> {
                p.setStrokeWidth(s * 0.10f)
                path.moveTo(s * 0.225f, s * 0.51f)
                path.lineTo(s * 0.426f, s * 0.725f)
                path.lineTo(s * 0.775f, s * 0.265f)
                c.drawPath(path, p)
            }
            "plus" -> {
                p.setStrokeWidth(s * 0.115f)
                c.drawLine(m, 0.125f * s, m, 0.875f * s, p)
                c.drawLine(0.125f * s, m, 0.875f * s, m, p)
            }
            "move" -> {
                p.setStrokeWidth(s * 0.078f)
                c.save()
                for (i in 0..3) {
                    c.drawLine(m, m, m, s * 0.08f, p)
                    c.drawLine(m, s * 0.08f, s * 0.36f, s * 0.22f, p)
                    c.drawLine(m, s * 0.08f, s * 0.64f, s * 0.22f, p)
                    c.rotate(90f, m, m)
                }
                c.restore()
            }
            "open" -> {
                c.drawLine(s * 0.18f, s * 0.82f, s * 0.82f, s * 0.18f, p)
                c.drawLine(s * 0.28f, s * 0.18f, s * 0.82f, s * 0.18f, p)
                c.drawLine(s * 0.82f, s * 0.72f, s * 0.82f, s * 0.18f, p)
            }
            "pencil" -> {
                c.save()
                c.rotate(45f, m, m)
                c.drawRoundRect(s * 0.399f, s * 0.045f, s * 0.601f, s * 0.767f, s * 0.055f, s * 0.055f, p)
                c.drawLine(s * 0.4f, s * 0.217f, s * 0.6f, s * 0.217f, p)
                c.drawLine(s * 0.41f, s * 0.765f, m, s * 0.94f, p)
                c.drawLine(s * 0.59f, s * 0.765f, m, s * 0.94f, p)
                c.restore()
            }
            "filePhoto" -> {
                p.setStrokeWidth(.065f * s)
                c.drawRoundRect(.07f * s, .15f * s, .93f * s, .85f * s, .115f * s, .115f * s, p)
                path.moveTo(.09f * s, .71f * s)
                path.lineTo(.34f * s, .47f * s)
                path.lineTo(.52f * s, .64f * s)
                path.lineTo(.65f * s, .51f * s)
                path.lineTo(.91f * s, .76f * s)
                c.drawPath(path, p)
                p.setStyle(Paint.Style.FILL)
                c.drawCircle(.65f * s, .35f * s, .069f * s, p)
            }
            "filePage" -> {
                p.setStrokeWidth(.064f * s)
                path.moveTo(.56f * s, .08f * s)
                path.lineTo(.82f * s, .34f * s)
                path.lineTo(.82f * s, .83f * s)
                path.quadTo(.82f * s, .92f * s, .73f * s, .92f * s)
                path.lineTo(.27f * s, .92f * s)
                path.quadTo(.18f * s, .92f * s, .18f * s, .83f * s)
                path.lineTo(.18f * s, .17f * s)
                path.quadTo(.18f * s, .08f * s, .27f * s, .08f * s)
                path.close()
                path.moveTo(.56f * s, .08f * s)
                path.lineTo(.56f * s, .34f * s)
                path.lineTo(.82f * s, .34f * s)
                c.drawPath(path, p)
                c.drawLine(.34f * s, .55f * s, .66f * s, .55f * s, p)
                c.drawLine(.34f * s, .70f * s, .54f * s, .70f * s, p)
            }
            "folder" -> {
                path.moveTo(s * 0.09f, s * 0.39f)
                path.lineTo(s * 0.09f, s * 0.23f)
                path.quadTo(s * 0.09f, s * 0.14f, s * 0.18f, s * 0.14f)
                path.lineTo(s * 0.37f, s * 0.14f)
                path.lineTo(s * 0.49f, s * 0.26f)
                path.lineTo(s * 0.82f, s * 0.26f)
                path.quadTo(s * 0.91f, s * 0.26f, s * 0.91f, s * 0.38f)
                c.drawPath(path, p)
                c.drawRoundRect(s * 0.09f, s * 0.39f, s * 0.91f, s * 0.85f, s * 0.08f, s * 0.08f, p)
            }
            "hide" -> {
                path.moveTo(s * 0.09f, m)
                path.cubicTo(s * 0.3f, s * 0.14f, s * 0.7f, s * 0.14f, s * 0.91f, m)
                path.cubicTo(s * 0.7f, s * 0.86f, s * 0.3f, s * 0.86f, s * 0.09f, m)
                p.setStrokeWidth(s * 0.067f)
                c.drawPath(path, p)
                c.drawCircle(m, m, s * 0.12f, p)
                p.setXfermode(android.graphics.PorterDuffXfermode(android.graphics.PorterDuff.Mode.CLEAR))
                p.setStrokeWidth(s * 0.21f)
                c.drawLine(s * 0.15f, s * 0.15f, s * 0.85f, s * 0.85f, p)
                p.setXfermode(null)
                p.setStrokeWidth(s * 0.081f)
                c.drawLine(s * 0.15f, s * 0.15f, s * 0.85f, s * 0.85f, p)
            }
            "updown" // Up and down arrows when row is picked up (.smark updown in couch-tv)
            -> {
                p.setStrokeWidth(s * 0.09f)
                path.moveTo(s * 0.33f, s * 0.40f)
                path.lineTo(m, s * 0.23f)
                path.lineTo(s * 0.67f, s * 0.40f)
                path.moveTo(s * 0.33f, s * 0.60f)
                path.lineTo(m, s * 0.77f)
                path.lineTo(s * 0.67f, s * 0.60f)
                c.drawPath(path, p)
            }
            "chevron" // Right chevron
            -> {
                p.setStrokeWidth(s * 0.087f)
                path.moveTo(s * 0.40f, s * 0.25f)
                path.lineTo(s * 0.65f, m)
                path.lineTo(s * 0.40f, s * 0.75f)
                c.drawPath(path, p)
            }
            "pin" // Location map pin
            -> {
                p.setStrokeWidth(s * 0.075f)
                path.moveTo(m, s * 0.88f)
                path.cubicTo(s * 0.23f, s * 0.63f, s * 0.23f, s * 0.44f, s * 0.23f, s * 0.42f)
                r.set(s * 0.23f, s * 0.15f, s * 0.77f, s * 0.69f)
                path.arcTo(r, 180f, 180f, false)
                path.cubicTo(s * 0.77f, s * 0.44f, s * 0.77f, s * 0.63f, m, s * 0.88f)
                path.close()
                c.drawPath(path, p)
                c.drawCircle(m, s * 0.42f, s * 0.10f, p)
            }
            "cloud" // Weather cloud
            -> {
                p.setStrokeWidth(s * 0.075f)
                path.moveTo(s * 0.30f, s * 0.76f)
                path.lineTo(s * 0.72f, s * 0.76f)
                r.set(s * 0.56f, s * 0.46f, s * 0.86f, s * 0.76f)
                path.arcTo(r, 90f, -180f, false)
                r.set(s * 0.32f, s * 0.24f, s * 0.74f, s * 0.66f)
                path.arcTo(r, 15f, -185f, false)
                r.set(s * 0.14f, s * 0.44f, s * 0.46f, s * 0.76f)
                path.arcTo(r, 270f, -180f, false)
                path.close()
                c.drawPath(path, p)
            }
            "appsFill" -> {
                p.setStyle(Paint.Style.FILL)
                for (i in 0..3) {
                    val x = s * (0.106f + (i % 2) * 0.434f)
                    val y = s * (0.106f + (i / 2) * 0.434f)
                    r.set(x, y, x + s * 0.354f, y + s * 0.354f)
                    c.drawPath(Ui.surfacePath(r, s * 0.079f, 0f)!!, p)
                }
            }
            "apps" // 2x2 rounded squares grid
            -> {
                p.setStrokeWidth(s * 0.058f)
                r.set(s * 0.15f, s * 0.15f, s * 0.44f, s * 0.44f)
                c.drawRoundRect(r, s * 0.08f, s * 0.08f, p)
                r.set(s * 0.56f, s * 0.15f, s * 0.85f, s * 0.44f)
                c.drawRoundRect(r, s * 0.08f, s * 0.08f, p)
                r.set(s * 0.15f, s * 0.56f, s * 0.44f, s * 0.85f)
                c.drawRoundRect(r, s * 0.08f, s * 0.08f, p)
                r.set(s * 0.56f, s * 0.56f, s * 0.85f, s * 0.85f)
                c.drawRoundRect(r, s * 0.08f, s * 0.08f, p)
            }
            "profileFill" -> {
                p.setStyle(Paint.Style.FILL)
                c.drawOval(s * 0.315f, s * 0.079f, s * 0.685f, s * 0.502f, p)
                path.moveTo(s * 0.197f, s * 0.89f)
                path.cubicTo(s * 0.028f, s * 0.89f, s * 0.116f, s * 0.569f, m, s * 0.569f)
                path.cubicTo(s * 0.884f, s * 0.569f, s * 0.972f, s * 0.89f, s * 0.803f, s * 0.89f)
                path.close()
                c.drawPath(path, p)
            }
            "person" // Person head and shoulders
            -> {
                p.setStrokeWidth(s * 0.059f)
                c.drawOval(s * 0.34f, s * 0.115f, s * 0.66f, s * 0.49f, p)
                path.moveTo(s * 0.235f, s * 0.867f)
                path.cubicTo(s * 0.10f, s * 0.867f, s * 0.185f, s * 0.576f, m, s * 0.576f)
                path.cubicTo(s * 0.815f, s * 0.576f, s * 0.90f, s * 0.867f, s * 0.765f, s * 0.867f)
                path.close()
                c.drawPath(path, p)
            }
            "bolt" // Quick buttons / lightning bolt
            -> {
                p.setStrokeWidth(s * 0.075f)
                path.moveTo(s * 0.54f, s * 0.12f)
                path.lineTo(s * 0.23f, s * 0.55f)
                path.lineTo(s * 0.47f, s * 0.55f)
                path.lineTo(s * 0.44f, s * 0.88f)
                path.lineTo(s * 0.77f, s * 0.44f)
                path.lineTo(s * 0.52f, s * 0.44f)
                path.close()
                c.drawPath(path, p)
            }
            "info" // Circle with "i"
            -> {
                p.setStrokeWidth(s * 0.059f)
                c.drawCircle(m, m, s * 0.388f, p)
                p.setStrokeWidth(s * 0.069f)
                path.moveTo(s * 0.45f, s * 0.464f)
                path.lineTo(m, s * 0.464f)
                path.lineTo(m, s * 0.70f)
                c.drawPath(path, p)
                c.drawLine(s * 0.44f, s * 0.70f, s * 0.56f, s * 0.70f, p)
                p.setStyle(Paint.Style.FILL)
                c.drawCircle(m, s * 0.302f, s * 0.048f, p)
            }
            "sliders" // Horizontal sliders for Home settings popup
            -> {
                p.setStrokeWidth(s * 0.075f)
                c.drawLine(s * 0.16f, s * 0.30f, s * 0.54f, s * 0.30f, p)
                c.drawLine(s * 0.72f, s * 0.30f, s * 0.84f, s * 0.30f, p)
                c.drawCircle(s * 0.63f, s * 0.30f, s * 0.085f, p)
                c.drawLine(s * 0.16f, s * 0.70f, s * 0.28f, s * 0.70f, p)
                c.drawLine(s * 0.46f, s * 0.70f, s * 0.84f, s * 0.70f, p)
                c.drawCircle(s * 0.37f, s * 0.70f, s * 0.085f, p)
            }
            "bluetooth" // Classic Bluetooth rune
            -> {
                p.setStrokeWidth(s * 0.08f)
                path.moveTo(s * 0.30f, s * 0.32f)
                path.lineTo(s * 0.70f, s * 0.68f)
                path.lineTo(m, s * 0.86f)
                path.lineTo(m, s * 0.14f)
                path.lineTo(s * 0.70f, s * 0.32f)
                path.lineTo(s * 0.30f, s * 0.68f)
                c.drawPath(path, p)
            }
            "ambient" // Google Ambient Mode / Screensaver (sparkles / stars)
            -> {
                p.setStyle(Paint.Style.FILL)
                // Main 4-point star
                val sx = s * 0.44f
                val sy = s * 0.52f
                val sr = s * 0.30f
                val si = s * 0.08f
                path.moveTo(sx, sy - sr)
                path.quadTo(sx, sy, sx + sr, sy)
                path.quadTo(sx, sy, sx, sy + sr)
                path.quadTo(sx, sy, sx - sr, sy)
                path.quadTo(sx, sy, sx, sy - sr)
                path.close()
                c.drawPath(path, p)
                // Small top-right 4-point star
                val star2 = Path()
                val sx2 = s * 0.74f
                val sy2 = s * 0.26f
                val sr2 = s * 0.14f
                star2.moveTo(sx2, sy2 - sr2)
                star2.quadTo(sx2, sy2, sx2 + sr2, sy2)
                star2.quadTo(sx2, sy2, sx2, sy2 + sr2)
                star2.quadTo(sx2, sy2, sx2 - sr2, sy2)
                star2.quadTo(sx2, sy2, sx2, sy2 - sr2)
                star2.close()
                c.drawPath(star2, p)
            }
            "remote" -> {
                p.setStyle(Paint.Style.FILL)
                c.drawRoundRect(s * 0.286f, s * 0.035f, s * 0.714f, s * 0.965f, s * 0.12f, s * 0.12f, p)
                p.setXfermode(android.graphics.PorterDuffXfermode(android.graphics.PorterDuff.Mode.CLEAR))
                p.setStyle(Paint.Style.STROKE)
                p.setStrokeWidth(s * 0.043f)
                c.drawCircle(m, s * 0.295f, s * 0.126f, p)
                p.setStyle(Paint.Style.FILL)
                for (i in 0..2) c.drawCircle(s * 0.418f, s * (0.546f + 0.135f * i), s * 0.044f, p)
                c.drawCircle(s * 0.582f, s * 0.546f, s * 0.044f, p)
                c.drawRoundRect(s * 0.538f, s * 0.637f, s * 0.626f, s * 0.86f, s * 0.044f, s * 0.044f, p)
            }
            "trash" -> { // Trash / Delete icon (matches ic_delete.xml in tvOS_2.0.3)
                p.setStyle(Paint.Style.FILL)
                val u = s / 24f
                // Body: M6,7 h12 v12 c0,1.1 -0.9,2 -2,2 H8 c-1.1,0 -2,-0.9 -2,-2 Z
                r.set(6f * u, 7f * u, 18f * u, 21f * u)
                c.drawRoundRect(r, 2f * u, 2f * u, p)
                c.drawRect(6f * u, 7f * u, 18f * u, 10f * u, p)
                // Lid: M19,4h-3.5l-1,-1h-5l-1,1H5v2h14V4z
                path.moveTo(19f * u, 4f * u)
                path.lineTo(15.5f * u, 4f * u)
                path.lineTo(14.5f * u, 3f * u)
                path.lineTo(9.5f * u, 3f * u)
                path.lineTo(8.5f * u, 4f * u)
                path.lineTo(5f * u, 4f * u)
                path.lineTo(5f * u, 6f * u)
                path.lineTo(19f * u, 6f * u)
                path.close()
                c.drawPath(path, p)
            }
            "recents" -> { // App Switcher / Recent Apps 3 cards icon (matches ic_recents.xml)
                p.setStyle(Paint.Style.FILL)
                val u = s / 24f
                r.set(3f * u, 5f * u, 7f * u, 19f * u)
                c.drawRoundRect(r, 1.2f * u, 1.2f * u, p)
                r.set(9f * u, 3f * u, 15f * u, 21f * u)
                c.drawRoundRect(r, 1.5f * u, 1.5f * u, p)
                r.set(17f * u, 5f * u, 21f * u, 19f * u)
                c.drawRoundRect(r, 1.2f * u, 1.2f * u, p)
            }
            else -> {}
        }
        synchronized(CACHE) {
            CACHE.put(key, b)
        }
        return b
    }
}
