// Ported to Kotlin and modified by dmamontov for tvOS Home.
package com.dmamontov.tvoshome.present

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import com.dmamontov.tvoshome.QrRaster
import io.nayuki.qrcodegen.QrCode

/** Common QR generator for file reception, presentations and sign-in. */
object Qr {

    /** Square modules with a border, centered on whole pixels. */
    fun bitmap(text: String, size: Int, border: Int): Bitmap {
        return render(text, size, border, true)
    }

    /** Preserve the fractional Canvas edges used by presentations and sign-in. */
    fun bitmap(text: String?, size: Int): Bitmap {
        return render(text!!, size, 0, false)
    }

    private fun render(text: String, size: Int, border: Int, centered: Boolean): Bitmap {
        val bits = QrRaster.modules(text)
        val qr = if (bits == null) QrCode.encodeText(text, QrCode.Ecc.MEDIUM) else null
        val n = if (bits == null) qr!!.size else Math.sqrt(bits.size.toDouble()).toInt()
        val b = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
        if (centered && (if (bits != null) QrRaster.draw(bits, b, border) else QrRaster.draw(qr!!, b, border))) return b

        val canvas = Canvas(b)
        canvas.drawColor(Color.WHITE)
        val paint = Paint()
        paint.setColor(Color.BLACK)
        val cell = if (centered) Math.max(1, size / (n + 2 * border)) else 0
        val margin = (size - cell * n) / 2
        val step = size / n.toFloat()
        for (y in 0 until n) {
            for (x in 0 until n) {
                if (if (bits != null) bits[y * n + x].toInt() == 0 else !qr!!.getModule(x, y)) continue
                if (centered) {
                    canvas.drawRect(
                        (margin + cell * x).toFloat(),
                        (margin + cell * y).toFloat(),
                        (margin + cell * (x + 1)).toFloat(),
                        (margin + cell * (y + 1)).toFloat(),
                        paint
                    )
                } else {
                    canvas.drawRect(x * step, y * step, (x + 1) * step + 0.5f, (y + 1) * step + 0.5f, paint)
                }
            }
        }
        return b
    }
}
