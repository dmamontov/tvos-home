package com.dmamontov.tvoshome

import android.graphics.drawable.BitmapDrawable
import android.os.Handler
import android.os.Looper
import java.util.ArrayDeque
import java.util.concurrent.Executor

/** Optional compaction for one app catalog. Yield to foreground loads after
 * each bitmap, and release pending layers when the catalog is replaced. */
class ArtworkQueue(private val worker: Executor) : Executor, Runnable {
    private val ui: Handler = Handler(Looper.getMainLooper())
    private val pending: ArrayDeque<Runnable> = ArrayDeque<Runnable>()
    private var cancelled: Boolean = false
    private var busy: Boolean = false

    fun schedule(collect: Runnable) {
        if (NativeCore.READY) ui.postDelayed(collect, 1200L)
    }

    fun banner(entry: MainActivity.AppEntry, original: BitmapDrawable?) {
        execute({
            try {
                val packed = NativePixels.pack(original!!.getBitmap())
                if (packed == null) return@execute
                synchronized(this) {
                    if (!cancelled) ui.post({ entry.storeBanner(original, packed) })
                }
            } catch (unavailable: OutOfMemoryError) {
                // Keep the original intact.
            }
        })
    }

    @Synchronized public override fun execute(command: Runnable) {
        if (cancelled) return
        pending.addLast(command)
        if (busy) return
        busy = true
        worker.execute(this)
    }

    public override fun run() {
        val next: Runnable
        synchronized(this) {
            if (cancelled) return
            next = pending.removeFirst()
        }
        try {
            next.run()
        } finally
        {
            synchronized(this) {
                if (pending.isEmpty())
                    busy = false
                else
                    worker.execute(this)
            }
        }
    }

    // Called on the main thread before a reload or before closing the pool.
    @Synchronized fun cancel() {
        cancelled = true
        pending.clear()
        ui.removeCallbacksAndMessages(null)
    }
}
