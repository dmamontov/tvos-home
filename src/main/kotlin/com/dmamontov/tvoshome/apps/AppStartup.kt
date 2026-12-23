package com.dmamontov.tvoshome

import java.util.regex.Matcher
import java.util.regex.Pattern

/** Android 9+ background job policy. A boot receiver can remain registered in either mode. */
object AppStartup {
    enum class Mode {
        ALLOWED, RESTRICTED, UNKNOWN
    }

    private object Patterns {
        val PACKAGE: Pattern = Pattern.compile("[a-zA-Z][a-zA-Z0-9_]*(?:\\.[a-zA-Z][a-zA-Z0-9_]*)+")
        val MODE: Pattern = Pattern.compile("RUN_ANY_IN_BACKGROUND:\\s*(allow|ignore)(?:;.*)?")
    }

    fun parse(value: String?): Mode {
        if (value == null) return Mode.UNKNOWN
        if (NativeCore.READY) {
            val result = NativeCore.backgroundMode(value)
            if (result >= 0) return if (result == 0) Mode.ALLOWED else if (result == 1) Mode.RESTRICTED else Mode.UNKNOWN
        }
        return parseFallback(value)
    }

    fun parseFallback(value: String?): Mode {
        val text = value!!.replace("\r", "").trim({ it <= ' ' })
        if (text == "No operations.\nDefault mode: allow") return Mode.ALLOWED
        val match = Patterns.MODE.matcher(text)
        if (!match.matches()) return Mode.UNKNOWN
        return if ("ignore" == match.group(1)) Mode.RESTRICTED else Mode.ALLOWED
    }

    fun validPackage(pkg: String?): Boolean {
        if (pkg == null) return false
        return if (NativeCore.READY && pkg.length <= 512)
            NativeCore.backgroundPackage(pkg)
        else
            Patterns.PACKAGE.matcher(pkg).matches()
    }

    fun command(pkg: String?, target: Mode?): String {
        if (!validPackage(pkg) || target == Mode.UNKNOWN)
            throw IllegalArgumentException("Invalid background policy request")
        val args = " --user current " + pkg + " RUN_ANY_IN_BACKGROUND"
        if (target == null) return "cmd appops get" + args
        return "cmd appops set" + args + (if (target == Mode.RESTRICTED) " ignore" else " allow")
    }
}
