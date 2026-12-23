package com.dmamontov.tvoshome

/** One dialog owns the control values and the destination edges for Canvas. */
class IconEdit(private val sw: Int, private val sh: Int, private val rounded: Boolean, private val colors: Int) {
    // Zoom, pan percentages and palette index are exact integers in both implementations.
    val frame: FloatArray = floatArrayOf(100f, 0f, 0f, 0f, 0f, 0f, 0f, 0f)

    fun zoom(): Int {
        return frame[0].toInt()
    }
    fun x(): Int {
        return frame[1].toInt()
    }
    fun y(): Int {
        return frame[2].toInt()
    }
    fun color(): Int {
        return frame[3].toInt()
    }

    fun move(action: Int, w: Int, h: Int): Boolean {
        if (NativeCore.READY) {
            val changed = move0(frame, action, colors, rounded, sw, sh, w, h)
            if (changed >= 0) return changed != 0
        }
        var zoom = zoom()
        var x = x()
        var y = y()
        var color = color()
        when (action) {
            DRAW -> {}
            PREVIOUS -> color = (color + colors - 1) % colors
            NEXT -> color = (color + 1) % colors
            ZOOM_OUT -> zoom = Math.max(25, zoom - 8)
            ZOOM_IN -> zoom = Math.min(300, zoom + 8)
            RESET -> {
                zoom = 100
                color = 0
                y = color
                x = y
            }
            LEFT -> x = Math.max(-80, x - 4)
            RIGHT -> x = Math.min(80, x + 4)
            UP -> y = Math.max(-80, y - 4)
            DOWN -> y = Math.min(80, y + 4)
            else -> return false
        }
        if (action != DRAW && zoom == zoom() && x == x() && y == y() && color == color()) return false
        frame[0] = zoom.toFloat()
        frame[1] = x.toFloat()
        frame[2] = y.toFloat()
        frame[3] = color.toFloat()
        val base = Math.max(w / sw.toFloat(), h / sh.toFloat()) * (if (rounded) 1.06f else 1f)
        val scale = base * (zoom / 100f)
        val dw = sw * scale
        val dh = sh * scale
        frame[4] = (w - dw) * .5f + (x / 100f) * w
        frame[5] = (h - dh) * .5f + (y / 100f) * h
        frame[6] = frame[4] + dw
        frame[7] = frame[5] + dh
        return true
    }

    fun status(): String {
        val x = x()
        val y = y()
        return zoom().toString() + "%  ·  X:" + (if (x >= 0) "+" else "") + x + "  Y:" + (if (y >= 0) "+" else "") + y
    }

    companion object {
        const val DRAW: Int = 0
        const val PREVIOUS: Int = 1
        const val NEXT: Int = 2
        const val ZOOM_OUT: Int = 3
        const val ZOOM_IN: Int = 4
        const val RESET: Int = 5
        const val LEFT: Int = 6
        const val RIGHT: Int = 7
        const val UP: Int = 8
        const val DOWN: Int = 9

        @JvmStatic external fun move0(
            frame: FloatArray,
            action: Int,
            colors: Int,
            rounded: Boolean,
            sw: Int,
            sh: Int,
            w: Int,
            h: Int
        ): Int
    }
}
