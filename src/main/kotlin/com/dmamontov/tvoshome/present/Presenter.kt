// Ported to Kotlin and modified by dmamontov for tvOS Home.
package com.dmamontov.tvoshome.present

import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.util.Log

/**
 * Presentation feature entry point (replaces AppGraph.kt). Owns the repository, pairing and the
 * admin server, and forwards web commands to the on-screen player when it is open.
 * All user-facing options live in the app's Settings \u2192 Presentation.
 */
object Presenter {

    private var repo: Repo? = null
    private var pairing: Pairing? = null
    private var server: AdminServer? = null

    @Volatile private var player: AdminServer.Gateway? = null

    const val PREFS: String = "presentation"
    const val K_ENABLED: String = "enabled"
    const val K_BOOT: String = "start_on_boot"
    const val K_AWAKE: String = "keep_awake"
    const val K_INFO: String = "show_info_on_start"
    val KEY_ENABLED: String = K_ENABLED
    val KEY_BOOT: String = K_BOOT
    val KEY_AWAKE: String = K_AWAKE
    val KEY_INFO: String = K_INFO

    private var bootHandled: Boolean = false

    fun prefs(c: Context): SharedPreferences {
        return c.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
    }

    /** Feature switch: the admin server runs (and browsers can send content) only while on. */
    fun enabled(c: Context): Boolean {
        return prefs(c).getBoolean(K_ENABLED, false)
    }

    fun startOnBoot(c: Context): Boolean {
        return prefs(c).getBoolean(K_BOOT, false)
    }

    fun keepAwake(c: Context): Boolean {
        return prefs(c).getBoolean(K_AWAKE, true)
    }

    fun showInfoOnStart(c: Context): Boolean {
        return true // the address and pairing code always show when a presentation starts
    }

    fun set(c: Context, key: String, on: Boolean) {
        prefs(c).edit().putBoolean(key, on).apply()
        if (K_ENABLED == key) {
            if (on)
                ensureRunning(c)
            else
                stop()
        }
    }

    @Synchronized fun init(c: Context) {
        if (repo != null) return
        val app = c.getApplicationContext()
        repo = Repo(app)
        pairing = Pairing(app)
    }

    fun repo(c: Context): Repo? {
        init(c)
        return repo
    }

    /** Starts the admin server when the feature is enabled (call from home start and boot). */
    @Synchronized fun ensureRunning(c: Context) {
        if (!enabled(c)) return
        init(c)
        if (server == null) {
            server = AdminServer(
                c,
                repo,
                pairing,
                object : AdminServer.Gateway {
                    public override fun reload() {
                        val p = player
                        if (p != null) p.reload()
                    }

                    public override fun control(command: String): Boolean {
                        val p = player
                        return p != null && p.control(command)
                    }

                    public override fun status(): Model.Status {
                        val p = player
                        if (p != null) return p.status()
                        val s = Model.Status()
                        s.available = false
                        s.state = "not_on_screen"
                        s.error = "Presentation isn\u2019t on screen"
                        return s
                    }
                }
            )
        }
        try {
            server!!.start()
        } catch (e: Exception) {
            Log.w("tvOSPresent", "server start: " + e)
        }
    }

    @Synchronized fun stop() {
        if (server != null) server!!.stop()
    }

    fun serverRunning(): Boolean {
        return server != null && server!!.running()
    }

    /** First admin URL for the TV screen / Settings (e.g. http://192.168.1.13:8080). */
    fun address(): String {
        return Net.urls(AdminServer.PORT).get(0)
    }

    fun pin(c: Context): String {
        init(c)
        return pairing!!.pin
    }

    /** QR code for the admin address (Settings shows it with the pairing code). */
    fun qr(size: Int): android.graphics.Bitmap {
        return Qr.bitmap(address(), size)
    }

    fun attach(g: AdminServer.Gateway) {
        player = g
    }

    fun detach(g: AdminServer.Gateway) {
        if (player === g) player = null
    }

    /**
     * "Start on boot": opens the presentation once per boot (whichever comes first \u2014 the boot
     * broadcast or the Home screen starting up shortly after boot).
     */
    @Synchronized fun openOnBootOnce(c: Context) {
        if (bootHandled) return
        bootHandled = true
        if (enabled(c) && startOnBoot(c)) open(c)
    }

    /** True for the first few minutes after the TV booted. */
    fun justBooted(): Boolean {
        return android.os.SystemClock.elapsedRealtime() < 5 * 60_000L
    }

    /** Opens the full-screen presentation. */
    fun open(c: Context) {
        ensureRunning(c)
        c.startActivity(Intent(c, PresentationActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    }
}
