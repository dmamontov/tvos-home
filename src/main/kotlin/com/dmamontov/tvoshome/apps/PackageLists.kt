package com.dmamontov.tvoshome

import java.util.ArrayList

/** Read package lists only. Android retains ownership of permissions and package actions. */
object PackageLists {

    const val RECENT: Int = 0
    const val DISABLED: Int = 1
    const val REPORT: Int = 2

    @JvmStatic external fun parse0(raw: String, mode: Int): Array<String?>?

    fun parse(raw: String?, mode: Int): Array<String?> {
        if (NativeCore.READY) {
            val result = parse0(raw!!, mode)
            if (result != null) return result
        }
        return parseFallback(raw!!, mode)
    }

    fun parseFallback(raw: String, mode: Int): Array<String?> {
        val packages = ArrayList<String?>()
        if (mode == REPORT) {
            var disabled = false
            for (line in raw.split(("\\r?\\n").toRegex()).dropLastWhile({ it.isEmpty() }).toTypedArray()) {
                val s = line.trim({ it <= ' ' })
                if ("__CYT_DISABLED__" == s) {
                    if (!disabled) packages.add(null)
                    disabled = true
                } else if (s.startsWith("package:")) {
                    val pkg = s.substring("package:".length).trim({ it <= ' ' })
                    if (!pkg.isEmpty()) packages.add(pkg)
                }
            }
        } else {
            for (token in raw.split((",").toRegex()).dropLastWhile({ it.isEmpty() }).toTypedArray()) {
                val pkg = if (mode == DISABLED) token.trim { it <= ' ' } else token
                if (!pkg.isEmpty() && (mode != DISABLED || !packages.contains(pkg))) packages.add(pkg)
            }
        }
        return packages.toArray<String?>(arrayOfNulls<String>(0))
    }

    fun mergeReport(report: String, all: MutableSet<String>, enabled: MutableSet<String>?, disabled: MutableSet<String>?): Boolean {
        var second = false
        var found = false
        for (pkg in parse(report, REPORT)!!) {
            if (pkg == null) {
                second = true
                continue
            }
            found = true
            all.add(pkg)
            if (second) {
                if (disabled != null) disabled.add(pkg)
                if (enabled != null) enabled.remove(pkg)
            } else if (enabled != null) enabled.add(pkg)
        }
        return found
    }
}
