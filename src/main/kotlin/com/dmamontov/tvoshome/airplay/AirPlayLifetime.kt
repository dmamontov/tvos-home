package com.dmamontov.tvoshome

/** A mirror can time out while its control socket still owns the receiver. */
internal class AirPlayRecovery {
    @Volatile private var pending: Any? = null
    private var audioOnly = false

    @Synchronized fun audio(screen: Boolean) {
        audioOnly = !screen
        pending = null
    }

    @Synchronized fun disconnected() {
        audioOnly = false
        pending = null
    }

    fun resumed() {
        val ticket = pending ?: return
        synchronized(this) {
            if (pending === ticket) pending = null
        }
    }

    @Synchronized fun stopped(hadVideo: Boolean): Any? {
        if (!hadVideo || audioOnly) return null
        return Any().also { pending = it }
    }

    @Synchronized fun claim(ticket: Any, connected: Boolean): Boolean {
        if (pending !== ticket) return false
        pending = null
        return connected && !audioOnly
    }

    companion object {
        const val GRACE_MS = 5_000L
    }
}

/** Main-thread state of the private receiver process. A ticket never owns an Activity. */
internal class AirPlayLifetime {
    private var windows = 0
    private var pending: Any? = null

    fun opened() {
        pending = null
        windows++
    }

    fun destroyed(finishing: Boolean): Any? {
        if (windows == 0) return null
        windows--
        if (!finishing || windows != 0) return null
        return Any().also { pending = it }
    }

    fun claim(ticket: Any, pkg: String, process: String?): Boolean {
        if (windows != 0 || pending !== ticket) return false
        pending = null
        return process == pkg + PROCESS
    }

    companion object {
        const val PROCESS = ":airplay"
        const val IDLE_MS = 10_000L
    }
}
