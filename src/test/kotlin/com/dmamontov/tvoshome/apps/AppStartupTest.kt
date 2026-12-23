package com.dmamontov.tvoshome

import com.dmamontov.tvoshome.AppStartup.Mode.*
import com.dmamontov.tvoshome.AppStartup.command
import com.dmamontov.tvoshome.AppStartup.parse

object AppStartupTest {
    private fun check(ok: Boolean) {
        if (!ok) throw AssertionError()
    }

    @JvmStatic fun main(args: Array<String>) {
        check(parse("No operations.\r\nDefault mode: allow\r\n") == ALLOWED)
        check(parse("RUN_ANY_IN_BACKGROUND: ignore\n") == RESTRICTED)
        check(parse("RUN_ANY_IN_BACKGROUND: allow; time=+4m32s ago") == ALLOWED)
        check(parse("RUN_ANY_IN_BACKGROUND: ignore; rejectTime=+8s ago") == RESTRICTED)
        for (invalid in arrayOf<String?>(null, "", "No operations.", "Permission denied", "RUN_IN_BACKGROUND: allow", "RUN_ANY_IN_BACKGROUND: foreground", "Error\nRUN_ANY_IN_BACKGROUND: ignore", "Uid mode: ignore\nRUN_ANY_IN_BACKGROUND: allow"))
            check(parse(invalid) == UNKNOWN)
        val p = "com.google.android.youtube.tv"
        val params = " --user current " + p + " RUN_ANY_IN_BACKGROUND"
        check(command(p, null) == "cmd appops get" + params)
        check(command(p, ALLOWED) == "cmd appops set" + params + " allow")
        check(command(p, RESTRICTED) == "cmd appops set" + params + " ignore")
        for (invalid in arrayOf<String?>(null, "", "tv.app;", "tv.app foo", "tv.app\n", "../system", "android")) {
            try {
                command(invalid, RESTRICTED)
                throw AssertionError()
            } catch (expected: IllegalArgumentException) {}
        }
        println("Background policy read, restrict, restore, unknown responses and package validation OK")
    }
}
