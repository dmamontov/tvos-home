package com.dmamontov.tvoshome

import android.content.Context
import android.text.TextUtils
import android.widget.TextClock

/** One moving label for the status capsule and the Control Center header. */
internal class StatusClock(context: Context, private val leadingZero: Boolean) : TextClock(context) {
    init {
        setSingleLine(true)
        includeFontPadding = false
        refresh()
    }

    fun refresh() {
        val format = when {
            !Scenes.isClock24h(context) -> "h:mm a"
            leadingZero -> "HH:mm"
            else -> "H:mm"
        }
        if (!TextUtils.equals(format, format12Hour)) format12Hour = format
        if (!TextUtils.equals(format, format24Hour)) format24Hour = format
    }
}
