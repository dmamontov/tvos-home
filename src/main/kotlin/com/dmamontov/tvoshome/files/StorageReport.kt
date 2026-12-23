package com.dmamontov.tvoshome

import java.io.File
import java.io.IOException

/** A bounded snapshot of one volume. No file descriptors survive the scan. */
internal class StorageReport(val root: File, val cleanup: Boolean) {
    class Hit(val relative: String, val size: Long, val other: String?)
    val rows = Array(GROUPS) { ArrayList<Hit>() }
    private val stats = LongArray(2 * GROUPS + 2)
    val arcs = FloatArray(GROUPS + 1)
    var displayed = 0L
        private set
    private var installed: Set<String>? = null
    var total = 0L
        private set
    var free = 0L
        private set
    var packagesChecked = false
        private set

    private external fun scan0(path: ByteArray, cleanup: Boolean, now: Long, stats: LongArray): Boolean
    private external fun chart0(stats: LongArray, cleanup: Boolean, total: Long, free: Long, arcs: FloatArray): Long
    private external fun review0(pkg: String, disabledUpdate: Boolean, apk: Long, data: Long, cache: Long, out: LongArray)
    fun review(pkg: String, disabledUpdate: Boolean, apk: Long, data: Long, cache: Long, out: LongArray) {
        require(cleanup && out.size == GROUPS - APP_CACHE)
        review0(pkg, disabledUpdate, apk, data, cache, out)
    }

    fun appTotals(group: Int, sizes: LongArray) {
        require(cleanup && group in APP_CACHE until GROUPS)
        stats[group] = sizes.sum()
        stats[GROUPS + group] = sizes.size.toLong()
    }
    private fun stopped() = Thread.currentThread().isInterrupted
    private fun absent(pkg: String) = installed?.let { pkg !in it } == true
    private fun entry(group: Int, path: String, bytes: Long, other: String?) {
        rows[group].add(Hit(path, bytes, other))
    }

    fun bytes(group: Int) = stats[group]
    fun count(group: Int) = stats[GROUPS + group]
    val partial get() = stats[GROUPS * 2] != 0L || (cleanup && !packagesChecked)
    val limited get() = stats[GROUPS * 2 + 1] != 0L

    fun complete(appSizes: LongArray) {
        stats[APPS] = appSizes.sum()
        stats[GROUPS + APPS] = appSizes.size.toLong()
        displayed = chart0(stats, cleanup, total, free, arcs)
    }

    fun read(packages: Set<String>?, now: Long = System.currentTimeMillis() / 1000L) {
        if (!NativeCore.READY || !root.isAbsolute || root != root.canonicalFile || root.parent == null)
            throw IOException("Storage unavailable")
        installed = packages?.takeIf { it.isNotEmpty() }
        packagesChecked = installed != null
        try {
            rows.forEach { it.clear() }
            if (stopped()) throw InterruptedException()
            val ok = scan0(root.path.toByteArray(Charsets.UTF_8), cleanup, now, stats)
            if (stopped()) throw InterruptedException()
            if (!ok) throw IOException("Storage unavailable")
            total = root.totalSpace
            free = root.usableSpace.coerceIn(0, total)
        } finally {
            installed = null
        }
    }

    companion object {
        const val FOLDERS = 6
        const val LARGEST = 7
        const val OLD_APK = 8
        const val REMNANTS = 11
        const val COPIES = 12
        const val APPS = 13
        const val APP_CACHE = 14
        const val SPEECH_DATA = 15
        const val UPDATES = 16
        const val GROUPS = 17
    }
}
