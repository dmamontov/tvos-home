package com.dmamontov.tvoshome

import java.lang.ref.WeakReference
import java.util.concurrent.Executor
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import java.util.function.BiConsumer
import java.util.function.Supplier

/** The page owns its views. Neither callback may retain a view or its Activity. */
internal class ThumbnailJobs(private val worker: Executor, private val ui: Executor) {
    @Volatile private var page = 0

    fun advance() { page++ }

    fun <T : Any, R> submit(target: T, load: Supplier<R>, publish: BiConsumer<T, R>) {
        val request = page
        val view = WeakReference(target)
        worker.execute {
            if (request != page || view.get() == null) return@execute
            val value = load.get() ?: return@execute
            if (request != page) return@execute
            ui.execute {
                val current = view.get()
                if (current != null && request == page) publish.accept(current, value)
            }
        }
    }

    companion object {
        @JvmStatic fun decoders() = pool(2, 15)

        @JvmStatic fun serial() = pool(1, 15)

        // Survive minute ticks and the default wallpaper interval.
        @JvmStatic fun graphics() = pool(1, 90)

        private fun pool(threads: Int, idleSeconds: Long) =
            ThreadPoolExecutor(threads, threads, idleSeconds, TimeUnit.SECONDS, LinkedBlockingQueue()).apply {
                allowCoreThreadTimeOut(true)
            }
    }
}
