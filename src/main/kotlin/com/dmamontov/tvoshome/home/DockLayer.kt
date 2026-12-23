package com.dmamontov.tvoshome

import android.graphics.Bitmap
import java.util.concurrent.Executor

/** Full-size private focus layer. Published once painting is finished. */
class DockLayer(@field:Volatile private var original: Bitmap?) {
    val width: Int
    val height: Int
    private var packed: NativePixels.Packed? = null

    init {
        width = original!!.getWidth()
        height = original!!.getHeight()
    }

    fun compactOn(worker: Executor) {
        if (NativeCore.READY && width * height >= 4096 && original != null)
            worker.execute(Runnable({ this.compact() }))
    }

    // Only workers serialize. A reader sees either the original (which a
    // display list can still be using) or an already published packed copy.
    @Synchronized fun compact() {
        val src = original
        if (src == null) return
        try {
            val copy = NativePixels.pack(src)
            if (copy != null) {
                packed = copy
                original = null
            }
        } catch (unavailable: OutOfMemoryError) {
            // Optional compaction. Keep the original intact.
        }
    }

    fun packedBytes(): Int {
        return if (original == null) packed!!.size else 0
    }

    fun bitmap(): Bitmap? {
        val src = original
        return if (src != null) src else packed!!.restore()
    }

    fun face(frame: DockFace): Bitmap {
        val src = original
        if (src != null) return frame.draw(src)
        // This one temporary is only consumed by the software Canvas.
        val temp = packed!!.restore()
        try {
            return frame.draw(temp)
        } finally
        {
            temp.recycle()
        }
    }

    companion object {

        fun solid(color: Int): DockLayer {
            val pixel = Bitmap.createBitmap(1, 1, Bitmap.Config.ARGB_8888)
            pixel.eraseColor(color)
            return DockLayer(pixel)
        }
    }
}
