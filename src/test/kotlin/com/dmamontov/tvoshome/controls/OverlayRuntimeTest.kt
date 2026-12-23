package com.dmamontov.tvoshome

/** Exercise asynchronous receiver teardown and the actual deck destinations without Android UI. */
object OverlayRuntimeTest {
    private fun receiver() {
        val recovery = AirPlayRecovery()
        check(recovery.stopped(false) == null) // discovery, pairing or setup
        recovery.audio(false)
        check(recovery.stopped(true) == null) // audio-only handoff
        recovery.audio(true)
        fun stopped() = checkNotNull(recovery.stopped(true))
        val resumed = stopped()
        recovery.resumed()
        check(!recovery.claim(resumed, true))
        val audio = stopped()
        recovery.audio(false)
        check(!recovery.claim(audio, true))
        recovery.disconnected()
        val disconnected = stopped()
        recovery.disconnected()
        check(!recovery.claim(disconnected, true)) // a different sender connected
        check(!recovery.claim(stopped(), false))
        val stale = stopped()
        val current = stopped()
        check(!recovery.claim(stale, true))
        check(recovery.claim(current, true))
        check(!recovery.claim(current, true))

        val lifetime = AirPlayLifetime()
        val pkg = "test.home"
        val process = "$pkg:airplay"
        fun finish() = checkNotNull(lifetime.destroyed(true))
        check(lifetime.destroyed(true) == null)
        lifetime.opened()
        check(lifetime.destroyed(false) == null) // configuration change
        lifetime.opened()
        lifetime.opened()
        check(lifetime.destroyed(true) == null) // overlapping windows
        val old = finish()
        lifetime.opened()
        check(!lifetime.claim(old, pkg, process)) // rapid reopen
        val fresh = finish()
        check(!lifetime.claim(old, pkg, process))
        check(lifetime.claim(fresh, pkg, process))
        check(!lifetime.claim(fresh, pkg, process))
        for (other in arrayOf(null, pkg, "$pkg:other", "other:airplay")) {
            lifetime.opened()
            check(!lifetime.claim(finish(), pkg, other))
        }
    }

    private fun deck(apps: Int, screen: Int): Int {
        val motions = Array(apps) { DeckMotion() }
        val actual = FloatArray(4 * (apps + 1))
        val last = FloatArray(actual.size)
        val badges = BooleanArray(apps) { true }
        val titles = BooleanArray(apps)
        val width = screen * 3 / 4
        // The packaged runtime only retains Kotlin helpers used by tvOS Home.
        fun visit(focus: Int): Int {
            var skipped = 0
            val close = focus == apps
            val anchor = minOf(focus, apps - 1)
            TvGrid.deck(actual, apps + 1, focus, screen, width, close, screen / 960f, 0, screen, 0)
            for (i in motions.indices) {
                val changes = motions[i].move(i - anchor, close)
                if (changes and DeckMotion.CARD == 0) skipped++
                for (j in i * 4..i * 4 + 2) {
                    if (changes and DeckMotion.CARD != 0) last[j] = actual[j]
                    check(actual[j] == last[j])
                }
                if (changes and DeckMotion.BADGE != 0) badges[i] = i <= anchor
                if (changes and DeckMotion.TITLE != 0) titles[i] = i == focus
                check(badges[i] == (i <= anchor) && titles[i] == (i == focus))
                check(motions[i].move(i - anchor, close) == 0)
            }
            return skipped
        }
        var skipped = 0
        for (focus in 0..apps) skipped += visit(focus)
        for (focus in apps downTo 0) skipped += visit(focus)
        skipped += visit(0)
        skipped += visit(apps)
        skipped += visit(0)
        // Closing a card cancels the next animator and changes the starting X.
        motions[0].shifted()
        check(motions[0].move(0, false) and DeckMotion.CARD != 0)
        return skipped
    }

    @JvmStatic fun main(args: Array<String>) {
        receiver()
        var skipped = 0
        for (screen in intArrayOf(960, 1280, 1920, 3840))
            for (count in 1..RecentFrames.LIMIT) skipped += deck(count, screen)
        check(skipped > 0)
        println("Receiver lifetime and deck destinations passed, redundant card animations skipped=$skipped")
    }
}
