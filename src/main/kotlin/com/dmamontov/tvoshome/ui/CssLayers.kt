package com.dmamontov.tvoshome

/** Compatibility transform shared with the presentation WebView. */
object CssLayers {
    /** The caller owns the buffer. A negative result leaves it unchanged. */
    @JvmStatic fun unwrap(data: ByteArray?, length: Int): Int =
        if (data != null && NativeCore.READY) unwrap0(data, length) else -1

    @JvmStatic private external fun unwrap0(data: ByteArray, length: Int): Int
}
