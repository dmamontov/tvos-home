package com.dmamontov.tvoshome

import android.graphics.Bitmap
import android.util.LruCache

/** Visible cards keep ownership of their bitmaps when the cache is trimmed. */
internal class WatchArt(bytes: Int) : LruCache<String, Bitmap>(bytes) {
    @Volatile private var generation = 0

    override fun sizeOf(key: String, image: Bitmap) = image.allocationByteCount

    fun generation() = generation

    @Synchronized fun store(request: Int, key: String, image: Bitmap) {
        if (request == generation) put(key, image)
    }

    @Synchronized fun discard() {
        generation++
        evictAll()
    }
}
