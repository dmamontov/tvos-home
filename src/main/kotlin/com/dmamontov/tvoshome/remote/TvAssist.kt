package com.dmamontov.tvoshome

import android.accessibilityservice.AccessibilityService
import android.app.KeyguardManager
import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.media.AudioManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.os.SystemClock
import android.provider.Settings
import android.view.KeyEvent
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityWindowInfo

/**
 * Android TV 9 dispatches ASSIST to the first system VoiceInteractionService
 * before accessibility can see the key. Window policy also announces the
 * assist gesture to registered receivers. Listen only to platform senders.
 * Unbinding VoiceInteractionService does not prevent the direct start.
 * Close only that focused panel and wait for it to release the remote mic.
 */
internal object TvAssist : BroadcastReceiver() {
    private const val UI = "voice_interaction_service"
    private const val STORE = "tv_assist_local"
    private const val PREVIOUS = "previous_ui"
    private const val ENABLED = "route_assist"
    private const val GOOGLE = "com.google.android.katniss"
    private var listening = false
    var signals = 0
        private set

    private fun prefs(c: Context) = c.getSharedPreferences(STORE, Context.MODE_PRIVATE)
    private fun ui(c: Context) = Settings.Secure.getString(c.contentResolver, UI)
    private fun google(value: String?) = value?.let { ComponentName.unflattenFromString(it) }?.packageName == GOOGLE
    fun supported(c: Context): Boolean = prefs(c).contains(PREVIOUS) || (Build.VERSION.SDK_INT == 28 &&
        c.packageManager.hasSystemFeature(PackageManager.FEATURE_LEANBACK) && google(ui(c)))

    fun active(c: Context) = prefs(c).getBoolean(ENABLED, false) && google(ui(c))

    private fun attach(c: Context) {
        if (listening) return
        // Unprivileged applications must never be able to trigger the microphone.
        c.applicationContext.registerReceiver(this, IntentFilter(Intent.ACTION_CLOSE_SYSTEM_DIALOGS),
            "android.permission.BIND_VOICE_INTERACTION", null)
        listening = true
    }

    private fun detach(c: Context) {
        cancel()
        if (!listening) return
        c.applicationContext.unregisterReceiver(this)
        listening = false
    }

    fun enable(c: Context): Boolean {
        if (PowerService.instance == null || !ButtonMapper.hasAnyMapping(c, KeyEvent.KEYCODE_ASSIST) ||
            !restoreLegacy(c) || !supported(c)) return false
        attach(c)
        prefs(c).edit().putBoolean(ENABLED, true).apply()
        return true
    }

    // Migrate the legacy setting once without overwriting a newer choice.
    private fun restoreLegacy(c: Context): Boolean {
        val old = prefs(c).getString(PREVIOUS, null) ?: return true
        val migrated = ui(c) == "" && google(old)
        if (migrated) {
            if (!Settings.Secure.putString(c.contentResolver, UI, old) || ui(c) != old) return false
        }
        prefs(c).edit().remove(PREVIOUS).putBoolean(ENABLED, migrated).apply()
        return true
    }

    fun restore(c: Context): Boolean {
        detach(c)
        if (!restoreLegacy(c)) return false
        prefs(c).edit().remove(ENABLED).apply()
        return true
    }

    fun connected(c: Context) {
        try {
            if (!restoreLegacy(c) || !prefs(c).getBoolean(ENABLED, false)) return
            if (active(c) && ButtonMapper.hasAnyMapping(c, KeyEvent.KEYCODE_ASSIST)) attach(c)
            else restore(c)
        } catch (_: RuntimeException) { runCatching { restore(c) } }
    }

    fun disconnected(c: Context) {
        detach(c)
    }

    private fun interactive(c: Context) = c.getSystemService(PowerManager::class.java).isInteractive &&
        !c.getSystemService(KeyguardManager::class.java).isKeyguardLocked

    override fun onReceive(c: Context, intent: Intent) {
        if (intent.action != Intent.ACTION_CLOSE_SYSTEM_DIALOGS || intent.getStringExtra("reason") != "assist" ||
            isInitialStickyBroadcast || PowerService.instance == null || !active(c)) return
        if (!interactive(c)) return
        ++signals
        cancel()
        ButtonMapper.systemAssist(c.applicationContext, true)
    }

    private val main = Handler(Looper.getMainLooper())
    private var pending: Handoff? = null
    var phase = "idle"
        private set
    var elapsed = 0L
        private set
    var closedAt = 0L
        private set

    fun cancel() {
        pending?.finish("cancelled")
    }

    fun route(target: String?) {
        if (target.isNullOrEmpty() || !listening) return
        cancel()
        val next = Handoff(target, PowerService.instance ?: return)
        pending = next
        elapsed = 0L
        closedAt = 0L
        phase = "waiting"
        main.post(next)
    }

    // Inspect only the window type and owner. Never read node text or traverse a user's UI.
    private fun focus(service: PowerService): Int {
        // Accessibility window snapshots can lag a full second behind
        // WindowManager. A focused Home window always rules out a Google panel.
        val home = MainActivity.activeInstance
        if (home?.resumed == true && home.hasWindowFocus()) return 1
        val windows = service.windows
        try {
            val w = windows.firstOrNull { it.isFocused } ?: return 0
            if (w.type == AccessibilityWindowInfo.TYPE_APPLICATION) return 1
            if (w.type != AccessibilityWindowInfo.TYPE_SYSTEM) return 3
            val root = w.root ?: return 0
            try {
                if (root.windowId != w.id) return 0
                return if (root.packageName?.toString() == GOOGLE) 2 else 3
            } finally { root.recycle() }
        } finally { windows.forEach { it.recycle() } }
    }

    private class Handoff(val target: String, val service: PowerService) : Runnable {
        private val started = SystemClock.elapsedRealtime()
        private var attempts = 0
        private var sawApp = false
        private var quietSince = -1L
        private var originalTimeout = -1L
        private var originalEvents = 0

        // Window updates normally coalesce for 1000 ms. Request immediate
        // invalidation only for this key, restoring the service on every exit.
        private fun watch() {
            if (originalTimeout >= 0) return
            val info = service.serviceInfo ?: return
            originalTimeout = info.notificationTimeout
            originalEvents = info.eventTypes
            info.notificationTimeout = 0L
            info.eventTypes = originalEvents or AccessibilityEvent.TYPE_WINDOWS_CHANGED
            service.serviceInfo = info
        }

        fun finish(result: String) {
            if (pending !== this) return
            pending = null
            main.removeCallbacks(this)
            phase = result
            elapsed = SystemClock.elapsedRealtime() - started
            if (originalTimeout >= 0) try {
                val info = service.serviceInfo ?: return
                info.notificationTimeout = originalTimeout
                info.eventTypes = originalEvents
                service.serviceInfo = info
            } catch (_: RuntimeException) { /* The service has disconnected. */ }
        }

        override fun run() {
            if (pending !== this) return
            try {
                if (PowerService.instance !== service || !active(service) || !interactive(service) ||
                    !ButtonMapper.hasAnyMapping(service, KeyEvent.KEYCODE_ASSIST)) return cancel()
                watch()
                val window = focus(service)
                val busy = (window == 2 || attempts > 0) && target == ButtonMapper.TARGET_VOICE_SEARCH &&
                    service.getSystemService(AudioManager::class.java).activeRecordingConfigurations.isNotEmpty()
                val now = SystemClock.elapsedRealtime()
                if (window == 1 && attempts > 0) sawApp = true
                if (busy || window != 1 || attempts == 0) quietSince = -1L
                else if (quietSince < 0) quietSince = now
                val quiet = if (quietSince < 0) 0L else now - quietSince
                when (RemoteTaps.assistStep(window, now - started, attempts, sawApp, quiet, busy)) {
                    RemoteTaps.ASSIST_WAIT -> main.postDelayed(this, if (attempts > 0) 65L else 38L)
                    RemoteTaps.ASSIST_DISMISS -> {
                        // Do not send Back if the panel disappeared while obtaining its root.
                        if (focus(service) != 2 || !service.performGlobalAction(AccessibilityService.GLOBAL_ACTION_BACK))
                            return cancel()
                        ++attempts
                        sawApp = false
                        closedAt = SystemClock.elapsedRealtime() - started
                        phase = "dismissed"
                        main.postDelayed(this, 65L)
                    }
                    RemoteTaps.ASSIST_READY -> {
                        finish("ready")
                        ButtonMapper.executeTarget(service.applicationContext, target)
                    }
                    else -> {
                        finish(if (busy) "busy" else if (attempts > 0) "still-open" else "no-panel")
                    }
                }
            } catch (_: RuntimeException) {
                finish("unavailable")
            }
        }
    }
}
