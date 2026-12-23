package com.dmamontov.tvoshome

import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Rect
import android.view.View
import android.view.ViewGroup
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView

/** The keyboard never scrolls. Keep the row title and the full focus animation in view. */
internal class SearchScroll(a: MainActivity) : ScrollView(a) {
    private val inset = a.dp(16f)
    private val hint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        typeface = Ui.font(a, "medium")
        textSize = a.dp(13f).toFloat()
        color = 0xBFFFFFFF.toInt()
        strokeWidth = a.dp(1.5f).toFloat()
        strokeCap = Paint.Cap.ROUND
    }
    private val side = a.side.toFloat()
    private val unit = a.unit
    init {
        isVerticalScrollBarEnabled = false
        overScrollMode = View.OVER_SCROLL_NEVER
    }

    override fun computeScrollDeltaToGetChildRectOnScreen(rect: Rect): Int {
        val list = getChildAt(0) as? LinearLayout ?: return 0
        val row = list.focusedChild ?: return 0
        val available = height - inset
        val i = list.indexOfChild(row)
        val heading = if (i > 0) list.getChildAt(i - 1) as? TextView else null
        val top = heading?.top ?: row.top
        if (top >= scrollY && row.bottom <= scrollY + available) return 0
        // Snap to a whole section, retaining earlier rows when they fit.
        var start = top
        for (n in i - 1 downTo 0) {
            val previous = list.getChildAt(n)
            if (row.bottom - previous.top > available) break
            if (previous is TextView || n == 0) start = previous.top
        }
        return start - scrollY
    }

    override fun dispatchDraw(canvas: Canvas) {
        // Android's ScrollView can draw children above its top when an ancestor
        // disables clipping for focus animations. Bound the result layer itself.
        val list = getChildAt(0) as? LinearLayout ?: return
        val edge = scrollY + height - inset
        var bottom = scrollY + height
        var next = list.childCount
        // Keep incomplete rows navigable with Down. In touch mode the user
        // scrolls directly and can stop at any position.
        if (!isInTouchMode) for (i in 0 until list.childCount) {
            val row = list.getChildAt(i)
            if (row !is SearchRail || row.bottom <= edge || row.hasFocus()) continue
            if (row.top < scrollY) continue
            next = if (i > 0 && list.getChildAt(i - 1) is TextView) i - 1 else i
            bottom = minOf(bottom, list.getChildAt(next).top)
            break
        }
        val save = canvas.save()
        canvas.clipRect(0, scrollY, width, bottom)
        super.dispatchDraw(canvas)
        canvas.restoreToCount(save)
        // Show the next section names instead of half an image or button.
        var y = bottom + 27f * unit
        for (i in next until list.childCount) {
            if (y + 5f * unit > edge) break
            val heading = list.getChildAt(i) as? TextView ?: continue
            val text = heading.text
            if (text.isEmpty() || hint.measureText(text, 0, text.length) > width - 2 * side - inset) continue
            canvas.drawLine(side, y - 6f * unit, side + 4f * unit, y - 2f * unit, hint)
            canvas.drawLine(side + 4f * unit, y - 2f * unit, side + 8f * unit, y - 6f * unit, hint)
            canvas.drawText(text, 0, text.length, side + inset, y, hint)
            y += 30f * unit
        }
    }
}

/** The side margins are part of the scrollable content, including at the last card. */
internal class SearchRail(a: MainActivity) : HorizontalScrollView(a) {
    private val side = a.side
    private val bleed = a.dp(9f)

    init {
        isHorizontalScrollBarEnabled = false
        overScrollMode = View.OVER_SCROLL_NEVER
        clipChildren = false
        clipToPadding = false
    }

    override fun computeScrollDeltaToGetChildRectOnScreen(rect: Rect): Int {
        val row = getChildAt(0) as? ViewGroup ?: return 0
        val cell = row.focusedChild ?: return 0
        val left = cell.left - side
        val right = cell.right + side - width
        return when {
            left < scrollX -> left - scrollX
            right > scrollX -> right - scrollX
            else -> 0
        }
    }

    override fun dispatchDraw(canvas: Canvas) {
        val row = getChildAt(0) as? ViewGroup
        if (row == null || row.width <= width) {
            super.dispatchDraw(canvas)
            return
        }
        // Keep whole cells at both ends. Do not clip the lift of the first or last one.
        var left = scrollX + side
        var right = scrollX + width - side
        for (i in 0 until row.childCount) {
            val cell = row.getChildAt(i)
            if (cell.left < left && cell.right > left) left = cell.right + bleed
            if (cell.left < right && cell.right > right) right = cell.left - bleed
        }
        val save = canvas.save()
        canvas.clipRect(left - bleed, 0, right + bleed, height)
        super.dispatchDraw(canvas)
        canvas.restoreToCount(save)
    }
}
