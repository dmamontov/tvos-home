package com.dmamontov.tvoshome

/** Package lists in the two preferences can differ after clearing recent apps. */
object RecentOrder {
    private const val LIMIT: Int = 12

    // Native merge keeps the most recent distinct packages and drops the
    // foreground one. Do not revive an app from usage history after a close.
    fun previous(recent: String?, foreground: String?, own: String, launch: (String) -> Boolean): Boolean {
        for (pkg in candidates(recent, "", foreground ?: own)) {
            if (pkg == null) break
            if (pkg != own && pkg !in Perms.stockTvHomePackages && launch(pkg)) return true
        }
        return false
    }

    @JvmStatic private external fun merge(recent: String?, clean: String?, own: String): Array<String?>?

    @JvmStatic private external fun rank0(times: LongArray, packages: Array<out String?>?, attempted: Array<out String?>?, prefix: Int): IntArray?

    // A single null marks the transition to the secondary list. Only those
    // packages need the persisted manual-close timestamp checked.
    fun candidates(recent: String?, clean: String?, own: String): Array<String?> {
        val first = recent.orEmpty()
        val second = clean.orEmpty()
        if (NativeCore.READY) merge(first, second, own)?.let { return it }
        return candidatesFallback(first, second, own)
    }

    fun candidatesFallback(recent: String, clean: String, own: String): Array<String?> {
        val out = LinkedHashSet<String?>()
        fun append(packages: String) {
            var start = 0
            while (start < packages.length) {
                val end = packages.indexOf(',', start).let { if (it < 0) packages.length else it }
                if (end > start) {
                    val pkg = packages.substring(start, end)
                    if (pkg != own) out.add(pkg)
                }
                start = end + 1
            }
        }
        append(recent)
        out.add(null)
        append(clean)
        return out.toTypedArray()
    }

    @JvmOverloads fun byUsage(times: LongArray, packages: Array<String?>? = null, attempted: Array<out String?>? = null, prefix: Int = 0): IntArray {
        if (NativeCore.READY) {
            val result = rank0(times, packages, attempted, prefix)
            if (result != null) return result
        }
        val valid = java.util.ArrayList<Int>()
        for (i in times.indices) if (times[i] > 0) valid.add(i)
        valid.sortWith({ a, b -> java.lang.Long.compare(times[b], times[a]) })
        if (packages != null) {
            val seen = HashSet<String?>()
            for (i in 0 until prefix) seen.add(attempted!![i])
            valid.removeIf({ i -> packages[i] == null || !seen.add(packages[i]!!) })
        }
        val result = IntArray(valid.size)
        for (i in result.indices) result[i] = valid.get(i)
        return result
    }

    private fun unchanged(saved: String, pkg: String, add: Boolean): Boolean {
        if (saved.isEmpty()) return !add
        val length = saved.length
        var count = 0
        var start = 0
        while (start <= length) {
            var end = saved.indexOf(',', start)
            if (end < 0) end = length
            count++
            if (start == end || (add && count > LIMIT)) return false
            val match = end - start == pkg.length && saved.startsWith(pkg, start)
            if (match != (add && start == 0)) return false
            start = end + 1
        }
        return true
    }

    fun update(saved: String?, pkg: String?, add: Boolean): String? {
        if (NativeCore.READY) {
            val result = NativeCore.recent(saved, pkg, add, LIMIT)
            if (result != null) return result
        }
        return updateFallback(saved!!, pkg!!, add)
    }

    fun updateFallback(saved: String, pkg: String, add: Boolean): String {
        // Most window changes are inside the same app.
        if (unchanged(saved, pkg, add)) return saved
        val length = saved.length
        val out = StringBuilder(length + pkg.length + 1)
        if (add) out.append(pkg)
        var count = if (add) 1 else 0
        var start = 0
        while (start < length && (!add || count < LIMIT)) {
            var end = saved.indexOf(',', start)
            if (end < 0) end = length
            if (end > start && (end - start != pkg.length || !saved.startsWith(pkg, start))) {
                if (count++ > 0) out.append(',')
                out.append(saved, start, end)
            }
            start = end + 1
        }
        return out.toString()
    }
}
