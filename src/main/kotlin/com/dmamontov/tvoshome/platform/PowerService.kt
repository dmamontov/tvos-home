// Ported to Kotlin and modified by dmamontov for tvOS Home.
package com.dmamontov.tvoshome

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.AccessibilityServiceInfo
import android.content.Context
import android.content.Intent
import android.media.AudioManager
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.provider.Settings
import android.view.KeyEvent
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import com.dmamontov.tvoshome.present.BootReceiver
import java.util.ArrayList

/**
 * AccessibilityService for:
 *  - Global remote key interception & remapping (Button Mapper: 1x, 2x, 3x tap over any app + Send Key Code)
 *  - Control Panel overlay & Recent Apps overlay over any app
 *  - Fast boot launch & stock home app interception on boot (when Launch on System Boot is enabled)
 *  - Volume key hold repeat fix (including Android 9 projectors like Magcubic HY320, without ADB getevent)
 *  - Turning the screen off (Android 9+ GLOBAL_ACTION_LOCK_SCREEN)
 *  - Pressing Force stop -> OK when cleaning background apps
 */
class PowerService : AccessibilityService() {

    // Volume hold repeat state (handles both LocalAdb getevent and Android 9 IR projector repeat/pulses)
    private var audioManager: AudioManager? = null
    private val volume: VolumeSequence = VolumeSequence()

    @Volatile private var volWatchActive: Boolean = false

    @Volatile private var volLongPressRegistered: Boolean = false
    private var volLongPressProxy: Any? = null
    private var volWatchThread: Thread? = null

    @Volatile private var audioDumpWatchActive: Boolean = false

    @Volatile private var audioDumpWatchThread: Thread? = null

    @Volatile private var serviceConnectedElapsedMs: Long = 0L

    private val volRepeatRunnable: Runnable = Runnable { dispatchVolume(VolumeSequence.TIMER, 0, false, false) }

    private var appWindow: Int = -1
    private var appPackage: String? = null
    internal var switchSource: String? = null
        private set

    private fun stepVolume(dir: Int) {
        if (dir == 0) return
        if (audioManager == null) {
            audioManager = getSystemService(Context.AUDIO_SERVICE) as AudioManager?
        }
        if (audioManager == null) return
        volume.stepped(SystemClock.uptimeMillis())
        val adjust = if (dir > 0) AudioManager.ADJUST_RAISE else AudioManager.ADJUST_LOWER
        try {
            var before = -1
            if (Build.VERSION.SDK_INT <= 28) {
                try {
                    before = audioManager!!.getStreamVolume(AudioManager.STREAM_MUSIC)
                } catch (ignored: Throwable) {}
            }
            audioManager!!.adjustSuggestedStreamVolume(
                adjust,
                AudioManager.USE_DEFAULT_STREAM_TYPE,
                AudioManager.FLAG_SHOW_UI
            )
            if (Build.VERSION.SDK_INT <= 28) {
                val after = audioManager!!.getStreamVolume(AudioManager.STREAM_MUSIC)
                if (before >= 0 && after == before) {
                    audioManager!!.adjustStreamVolume(
                        AudioManager.STREAM_MUSIC,
                        adjust,
                        AudioManager.FLAG_SHOW_UI
                    )
                }
            }
        } catch (t: Throwable) {
            try {
                audioManager!!.adjustStreamVolume(
                    AudioManager.STREAM_MUSIC,
                    adjust,
                    AudioManager.FLAG_SHOW_UI
                )
            } catch (ignored: Throwable) {}
        }
    }

    private fun cancelVolume() {
        volume.cancel()
        handler.removeCallbacks(volRepeatRunnable)
    }

    private fun dispatchVolume(source: Int, dir: Int, down: Boolean, repeat: Boolean) {
        val command = volume.change(source, dir, down, repeat, SystemClock.uptimeMillis())
        if (command == 0) return
        val direction = volume.direction()
        if ((command and VolumeSequence.STEP) != 0) stepVolume(direction)
        if ((command and VolumeSequence.CANCEL) != 0) handler.removeCallbacks(volRepeatRunnable)
        val delay = command and VolumeSequence.DELAY
        if (delay > 0 && direction != 0 && volume.direction() == direction)
            handler.postDelayed(volRepeatRunnable, delay.toLong())
    }

    private fun onVolumeKeyState(dir: Int, down: Boolean, isRepeat: Boolean) {
        if (!ButtonMapper.isVolumeHoldFixEnabled(this)) {
            cancelVolume()
            return
        }
        val source = if (ButtonMapper.getVolumeHoldFixMode(this) == ButtonMapper.VOLUME_FIX_MODE_1)
            VolumeSequence.STANDARD
        else
            VolumeSequence.PROJECTOR
        dispatchVolume(source, dir, down, isRepeat)
    }

    protected override fun onServiceConnected() {
        instance = this
        TvAssist.connected(this)
        serviceConnectedElapsedMs = SystemClock.elapsedRealtime()
        audioManager = getSystemService(Context.AUDIO_SERVICE) as AudioManager?
        try {
            val info = getServiceInfo()
            if (info != null) {
                info.flags = info.flags or (AccessibilityServiceInfo.FLAG_REQUEST_FILTER_KEY_EVENTS or AccessibilityServiceInfo.FLAG_RETRIEVE_INTERACTIVE_WINDOWS)
                setServiceInfo(info)
            }
        } catch (ignored: Throwable) {}

        syncVolumeHoldFix()
        LocalAdb.ensureKeepAliveWatchdog(this)
        MediaWatchService.ensureSessionTracking(this)
        val home = MainActivity.activeInstance
        if (home != null) home.schedulePreviewConsent()

        // If "Launch Automatically on System Boot" is enabled and the system just booted,
        // AccessibilityService connects much earlier than BOOT_COMPLETED on many TVs: launch Home immediately!
        if (SystemClock.elapsedRealtime() < 150_000L && BootReceiver.isLaunchOnBootEnabled(this)) {
            BootReceiver.triggerFastBootSequenceIfNeeded(this)
        }
    }

    private fun releaseService() {
        unregisterVolumeLongPressListener()
        stopVolumeWatcher()
        stopAudioDumpVolumeWatcher()
        if (instance === this) {
            cancelSettingFocus()
            ButtonMapper.cancelPendingTaps()
            // No more events can complete a pending cleanup. Its callback may
            // capture the Home activity and must not survive a service restart.
            handler.removeCallbacks(timeout)
            queue.clear()
            current = null
            onDone = null
            instance = null
            TvAssist.disconnected(this)
            RecentCapture.stopSession()
        }
        ControlPanelOverlay.releaseOwner(this)
        RecentAppsOverlay.releaseOwner(this)
    }

    public override fun onUnbind(intent: Intent): Boolean {
        releaseService()
        return super.onUnbind(intent)
    }

    public override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        if (level >= android.content.ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW) ControlPanelOverlay.trimGlass()
    }

    public override fun onDestroy() {
        releaseService()
        val appCtx = getApplicationContext()
        if (LocalAdb.shouldAutoRepairAccessibility(appCtx)) {
            LocalAdb.scheduleKeepAliveRepair(appCtx, 1000L)
        }
        super.onDestroy()
    }

    fun syncVolumeHoldFix() {
        cancelVolume()
        if (ButtonMapper.isVolumeHoldFixEnabled(this)) {
            val mode = ButtonMapper.getVolumeHoldFixMode(this)
            val persistentAdbMode = LocalAdb.getAdbMode(this) == LocalAdb.ADB_MODE_PERSISTENT
            registerVolumeLongPressListener()
            // Only connect to Local ADB in the background when Persistent ADB Mode is selected
            if (persistentAdbMode && (!LocalAdb.hasDumpPermission(this) || !LocalAdb.hasVolumeLongPressPermission(this))) {
                LocalAdb.grantVolumeLongPressPermissionIfNeeded(this, {
                    if (instance === this && ButtonMapper.isVolumeHoldFixEnabled(this)) {
                        registerVolumeLongPressListener()
                        startAudioDumpVolumeWatcher()
                        if ((ButtonMapper.getVolumeHoldFixMode(this) == ButtonMapper.VOLUME_FIX_MODE_2 && LocalAdb.hasDumpPermission(this))) {
                            stopVolumeWatcher()
                        }
                    }
                })
            }
            if (mode == ButtonMapper.VOLUME_FIX_MODE_2) {
                // Mode 2 (HY320 / Projector): AudioService binder dump watcher for both Secure & Persistent modes
                startAudioDumpVolumeWatcher()
                if (persistentAdbMode && !LocalAdb.hasDumpPermission(this)) {
                    startVolumeWatcher()
                } else {
                    stopVolumeWatcher()
                }
            } else {
                // Mode 1 (Standard - Default): LocalAdb getevent only in Persistent ADB Mode; AudioService + InputReader dump in Secure Mode
                if (persistentAdbMode) {
                    startVolumeWatcher()
                } else {
                    stopVolumeWatcher()
                }
                startAudioDumpVolumeWatcher()
            }
        } else {
            unregisterVolumeLongPressListener()
            stopVolumeWatcher()
            stopAudioDumpVolumeWatcher()
        }
    }

    @Synchronized private fun registerVolumeLongPressListener(): Boolean {
        if (volLongPressRegistered) return true
        if (!LocalAdb.hasVolumeLongPressPermission(this)) return false
        try {
            val msm = getSystemService(Context.MEDIA_SESSION_SERVICE) as android.media.session.MediaSessionManager?
            if (msm == null) return false
            val listenerClass = Class.forName(
                "android.media.session.MediaSessionManager\$OnVolumeKeyLongPressListener"
            )
            val setMethod = android.media.session.MediaSessionManager::class.java
                .getMethod("setOnVolumeKeyLongPressListener", listenerClass, Handler::class.java)
            if (volLongPressProxy == null) {
                volLongPressProxy = java.lang.reflect.Proxy.newProxyInstance(
                    listenerClass.getClassLoader(),
                    arrayOf<Class<*>>(listenerClass),
                    { proxy, method, args ->
                        val mName = method.getName()
                        if ((
                            "onVolumeKeyLongPress" == mName &&
                                args != null && args.size == 1 && args[0] is KeyEvent
                            )
                        ) {
                            onSystemVolumeKeyLongPress(args[0] as KeyEvent)
                            return@newProxyInstance null
                        }
                        if ("equals" == mName && args != null && args.size == 1) {
                            return@newProxyInstance proxy === args[0]
                        }
                        if ("hashCode" == mName) {
                            return@newProxyInstance System.identityHashCode(proxy)
                        }
                        if ("toString" == mName) {
                            return@newProxyInstance "PowerServiceVolumeKeyLongPressListener"
                        }
                        null
                    }
                )
            }
            setMethod.invoke(msm, volLongPressProxy, handler)
            volLongPressRegistered = true
            return true
        } catch (t: Throwable) {
            volLongPressRegistered = false
            return false
        }
    }

    @Synchronized private fun unregisterVolumeLongPressListener() {
        cancelVolume()
        if (!volLongPressRegistered) return
        volLongPressRegistered = false
        try {
            val msm = getSystemService(Context.MEDIA_SESSION_SERVICE) as android.media.session.MediaSessionManager?
            if (msm != null) {
                val listenerClass = Class.forName(
                    "android.media.session.MediaSessionManager\$OnVolumeKeyLongPressListener"
                )
                val setMethod = android.media.session.MediaSessionManager::class.java
                    .getMethod("setOnVolumeKeyLongPressListener", listenerClass, Handler::class.java)
                setMethod.invoke(msm, null, null)
            }
        } catch (ignored: Throwable) {}
    }

    private fun onSystemVolumeKeyLongPress(event: KeyEvent?) {
        if (event == null || !ButtonMapper.isVolumeHoldFixEnabled(this)) {
            cancelVolume()
            return
        }
        val code = event.getKeyCode()
        if (ButtonMapper.isKeyCustomMapped(this, code)) {
            return
        }
        val dir = if ((code == KeyEvent.KEYCODE_VOLUME_UP))
            1
        else
            (if (code == KeyEvent.KEYCODE_VOLUME_DOWN) -1 else 0)
        if (dir == 0) return
        val action = event.getAction()
        if (action == KeyEvent.ACTION_DOWN || action == KeyEvent.ACTION_UP)
            dispatchVolume(VolumeSequence.LONG_PRESS, dir, action == KeyEvent.ACTION_DOWN, false)
    }

    @Synchronized private fun startVolumeWatcher() {
        if (volWatchActive && volWatchThread != null && volWatchThread!!.isAlive()) {
            return
        }
        volWatchActive = true
        val appCtx = getApplicationContext()
        volWatchThread = Thread({
            LocalAdb.watchVolumeKeys(
                appCtx,
                { dir, down, isRepeat -> handler.post({ onVolumeKeyState(dir, down, isRepeat) }) },
                {
                    (
                        instance === this && volWatchActive &&
                            LocalAdb.getAdbMode(appCtx) == LocalAdb.ADB_MODE_PERSISTENT &&
                            ButtonMapper.isVolumeHoldFixEnabled(appCtx) &&
                            ((ButtonMapper.getVolumeHoldFixMode(appCtx) == ButtonMapper.VOLUME_FIX_MODE_1 || !LocalAdb.hasDumpPermission(appCtx)))
                        )
                }
            )
        }, "vol-hold-watch")
        volWatchThread!!.setDaemon(true)
        volWatchThread!!.start()
    }

    @Synchronized private fun stopVolumeWatcher() {
        volWatchActive = false
        cancelVolume()
        if (volWatchThread != null) {
            volWatchThread!!.interrupt()
            volWatchThread = null
        }
    }

    private fun deliverVolume(
        owner: Thread,
        poll: VolumePoll,
        standard: Boolean,
        direction: Int,
        physical: Int,
        single: Boolean,
        keysOnly: Boolean
    ) {
        val now = SystemClock.uptimeMillis()
        val action = poll.next(standard, direction, physical, single, now, keysOnly)
        if (action == VolumePoll.NONE || owner !== audioDumpWatchThread) return
        if (action == VolumePoll.PRESS || action == VolumePoll.ACTIVE) volume.active(now)
        if (action == VolumePoll.ACTIVE) return
        handler.post({
            // A mode change can replace the watcher between the read and this callback.
            if (owner !== audioDumpWatchThread || instance !== this) return@post
            if (action == VolumePoll.BOOST)
                stepVolume(direction)
            else if (action == VolumePoll.PRESS)
                onVolumeKeyState(direction, true, false)
            else
                onVolumeKeyState(0, false, false)
        })
    }

    /**
     * Volume Hold Fix Engine using AudioService + InputManagerService Binder dumps:
     * - Mode 1 (Standard - Default): Active when LocalAdb getevent is NOT connected (Secure Mode).
     *   Matches both "Audio event log: volume changes" (Android 9-12) and "Events log: volume changes"
     *   (Android 13-14+), and uses InputManagerService InputReader ("KeyDowns: N keys currently down")
     *   for instant, deterministic key-hold and key-release detection.
     * - Mode 2 (HY320 / Projector): Active in both Secure Mode and Persistent ADB Mode, matching
     *   "volume changes" plus IR pulse-burst handling.
     */
    @Synchronized private fun startAudioDumpVolumeWatcher() {
        if (audioDumpWatchActive && audioDumpWatchThread != null && audioDumpWatchThread!!.isAlive()) {
            return
        }
        audioDumpWatchActive = true
        val appCtx = getApplicationContext()
        audioDumpWatchThread = Thread({ VolumeDump().use({ dump -> watchAudio(appCtx, dump) }) }, "vol-audio-dump-watch")
        audioDumpWatchThread!!.setDaemon(true)
        audioDumpWatchThread!!.start()
    }

    private fun watchAudio(appCtx: Context, dump: VolumeDump) {
        var audioBinder: android.os.IBinder? = null
        var inputBinder: android.os.IBinder? = null
        val pm = appCtx.getSystemService(Context.POWER_SERVICE) as android.os.PowerManager?
        val owner = Thread.currentThread()
        val poll = VolumePoll()
        var prevLastWmLine: String? = null
        var baselineInitialized = false

        while ((
                instance === this && owner === audioDumpWatchThread && audioDumpWatchActive &&
                    ButtonMapper.isVolumeHoldFixEnabled(appCtx)
                )
        ) {
            try {
                val standard = ButtonMapper.getVolumeHoldFixMode(appCtx) == ButtonMapper.VOLUME_FIX_MODE_1
                val useAdb = standard && LocalAdb.volWatchConnected
                if (useAdb || !LocalAdb.hasDumpPermission(appCtx) || (pm != null && !pm.isInteractive())) {
                    if (poll.held()) deliverVolume(owner, poll, standard, 0, -1, false, false)
                    prevLastWmLine = null
                    baselineInitialized = false
                    Thread.sleep(if (useAdb) 1000L else 1200L)
                    continue
                }
                if (audioBinder == null || inputBinder == null) {
                    try {
                        val sm = Class.forName("android.os.ServiceManager")
                        val getService = sm.getMethod("getService", String::class.java)
                        if (audioBinder == null) {
                            audioBinder = getService.invoke(null, Context.AUDIO_SERVICE) as android.os.IBinder
                        }
                        if (inputBinder == null) {
                            inputBinder = getService.invoke(null, Context.INPUT_SERVICE) as android.os.IBinder
                        }
                    } catch (ignored: Throwable) {}

                    if (audioBinder == null) {
                        Thread.sleep(2000L)
                        continue
                    }
                }

                val result = dump.read(audioBinder, false)
                val lastWmLine = if (result < 0) null else dump.reader.last
                if (!baselineInitialized) {
                    prevLastWmLine = lastWmLine
                    baselineInitialized = true
                } else if (lastWmLine == null) {
                    if (!poll.held()) prevLastWmLine = null
                } else if (lastWmLine != prevLastWmLine) {
                    val dir = if (lastWmLine.contains("dir:ADJUST_RAISE"))
                        1
                    else if (lastWmLine.contains("dir:ADJUST_LOWER")) -1 else 0
                    val single = dump.reader.previous == prevLastWmLine
                    val physical = if (standard && dir == 0) -1 else dump.read(inputBinder, true)
                    prevLastWmLine = lastWmLine
                    deliverVolume(owner, poll, standard, dir, physical, single, false)
                }
                if (poll.held()) {
                    val physical = dump.read(inputBinder, true)
                    deliverVolume(owner, poll, standard, 0, physical, false, true)
                }
                Thread.sleep(if (poll.held()) 45L else 60L)
            } catch (ie: InterruptedException) {
                break
            } catch (t: Throwable) {
                try {
                    Thread.sleep(500L)
                } catch (ie: InterruptedException) {
                    break
                }
            }
        }
        if (poll.held()) deliverVolume(owner, poll, true, 0, -1, false, false)
    }

    @Synchronized private fun stopAudioDumpVolumeWatcher() {
        audioDumpWatchActive = false
        cancelVolume()
        if (audioDumpWatchThread != null) {
            audioDumpWatchThread!!.interrupt()
            audioDumpWatchThread = null
        }
    }

    /** Match the focused application against the last launchable window
     * event. Never read text from another app or capture the keyboard. */
    fun previewSource(): String? {
        if (appPackage == null || appWindow < 0 || current != null) return null
        var matched = false
        val windows = getWindows()
        try {
            for (window in windows) {
                if (window.getType() == android.view.accessibility.AccessibilityWindowInfo.TYPE_INPUT_METHOD)
                    return null
                if (window.isFocused()) {
                    matched = (window.getType() == android.view.accessibility.AccessibilityWindowInfo.TYPE_APPLICATION && window.getId() == appWindow)
                }
            }
        } finally
        {
            for (window in windows) window.recycle()
        }
        return if (matched) appPackage else null
    }

    // Map Back only inside the same focused, launchable app. In particular,
    // a keyboard, a system dialog or the app's own settings keep Back.
    internal fun backWindow(): Int? = if (previewSource() != null) appWindow else null

    protected override fun onKeyEvent(event: KeyEvent?): Boolean {
        if (event == null) return false
        if (event.getAction() == KeyEvent.ACTION_DOWN) cancelSettingFocus()
        val code = event.getKeyCode()
        if (event.action == KeyEvent.ACTION_DOWN && event.deviceId > 0 &&
            code != KeyEvent.KEYCODE_ASSIST && code != KeyEvent.KEYCODE_VOICE_ASSIST) TvAssist.cancel()
        if (event.getAction() == KeyEvent.ACTION_DOWN && event.getRepeatCount() == 0)
            RecentCapture.onDepartureKey(code)
        if ((
            event.getAction() == KeyEvent.ACTION_DOWN &&
                event.getRepeatCount() == 0 &&
                (
                    (
                        code == KeyEvent.KEYCODE_BACK ||
                            code == KeyEvent.KEYCODE_HOME ||
                            code == KeyEvent.KEYCODE_ESCAPE ||
                            code == KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE ||
                            code == KeyEvent.KEYCODE_MEDIA_STOP ||
                            code == KeyEvent.KEYCODE_MEDIA_PAUSE ||
                            code == KeyEvent.KEYCODE_DPAD_CENTER
                        )
                    )
            )
        ) {
            MediaWatchService.pollActiveSessionsImmediate(this)
        }
        // Fallback when LocalAdb getevent watcher is not connected (Mode 1 or when DUMP permission is not active)
        if ((
            (code == KeyEvent.KEYCODE_VOLUME_UP || code == KeyEvent.KEYCODE_VOLUME_DOWN) &&
                !LocalAdb.volWatchConnected &&
                (ButtonMapper.getVolumeHoldFixMode(this) == ButtonMapper.VOLUME_FIX_MODE_1 || !LocalAdb.hasDumpPermission(this)) &&
                ButtonMapper.isVolumeHoldFixEnabled(this) &&
                !ButtonMapper.isKeyCustomMapped(this, code)
            )
        ) {
            val dir = if ((code == KeyEvent.KEYCODE_VOLUME_UP)) 1 else -1
            val action = event.getAction()
            if (action == KeyEvent.ACTION_DOWN) {
                onVolumeKeyState(dir, true, event.getRepeatCount() > 0)
            } else if (action == KeyEvent.ACTION_UP) {
                onVolumeKeyState(dir, false, false)
            }
            return false
        }
        if (ButtonMapper.handleKeyEvent(this, event)) {
            return true
        }
        return super.onKeyEvent(event)
    }

    public override fun onAccessibilityEvent(e: AccessibilityEvent?) {
        if (e != null && e.getEventType() == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED && e.getPackageName() != null) {
            val fgPkg = e.getPackageName().toString()
            val app = RecentAppsOverlay.recordAppUsed(this, fgPkg)
            // Ignore transient IME and system windows when switching between apps.
            if (app) switchSource = fgPkg
            else if (fgPkg == packageName && MainActivity.activeInstance?.resumed == true) switchSource = null
            appPackage = if ((
                app && fgPkg != MainActivity.TV_SETTINGS &&
                    fgPkg != "com.android.settings"
                )
            )
                fgPkg
            else
                null
            appWindow = e.getWindowId()
            MediaWatchService.pollActiveSessionsAsync(this)

            // Fire TV Stick ("Home on Fire" style) & OEM Home Button Fix:
            // On Fire OS 7/8, Amazon intercepts KEYCODE_HOME before onKeyEvent and launches com.amazon.tv.launcher
            // or com.amazon.firehomestarter. When Home Button Fix is enabled, intercept its window immediately!
            if ((ButtonMapper.isHomeFixEnabled(this) && ("com.amazon.tv.launcher" == fgPkg || "com.amazon.firehomestarter" == fgPkg))) {
                BootReceiver.launchHomeImmediately(this)
                return
            }

            // Fast boot guard: during the first 40s after system boot, if "Launch on System Boot" is enabled
            // and a stock OEM/Chinese TV home pops to the foreground, immediately bring tvOS Home to front!
            if ((
                SystemClock.elapsedRealtime() < 160_000L &&
                    (SystemClock.elapsedRealtime() - serviceConnectedElapsedMs) < 40_000L &&
                    BootReceiver.isLaunchOnBootEnabled(this)
                )
            ) {
                for (stockHomeApp in Perms.stockTvHomePackages) {
                    if (stockHomeApp == fgPkg) {
                        BootReceiver.launchHomeImmediately(this)
                        break
                    }
                }
            }
        }
        if (current == null) return
        val root = getRootInActiveWindow()
        if (root == null) return
        try {
            if (!clickedStop) {
                val stop = clickButton(
                    root,
                    "force stop", "force_stop", "forcestop",
                    "zorla durdur", "durdurmaya zorla",
                    "arr\u00eater", "forzar detenci\u00f3n", "beenden erzwingen", "\u5f3a\u884c\u505c\u6b62"
                )
                if (stop != ButtonResult.MISSING) {
                    if (stop == ButtonResult.DISABLED) {
                        advance()
                        return
                    }
                    clickedStop = true
                    handler.removeCallbacks(timeout)
                    handler.postDelayed(timeout, 1500)
                    return
                }
            }
            if (clickedStop && !clickedOk) {
                val ok = clickButton(
                    root,
                    "android:id/button1",
                    "ok",
                    "tamam",
                    "force stop",
                    "zorla durdur"
                )
                if (ok == ButtonResult.PRESSED) {
                    clickedOk = true
                    handler.removeCallbacks(timeout)
                    handler.postDelayed(timeout, 250)
                }
            }
        } finally
        {
            root.recycle()
        }
    }

    private enum class ButtonResult {
        MISSING, DISABLED, PRESSED
    }

    public override fun onInterrupt() {}

    companion object {
        var instance: PowerService? = null

        private val queue: MutableList<String> = ArrayList<String>()
        private var onDone: Runnable? = null
        private var current: String? = null
        private var clickedStop: Boolean = false
        private var clickedOk: Boolean = false
        private val handler: Handler = Handler(Looper.getMainLooper())
        private val timeout: Runnable = Runnable({ advance() })
        private var settingFocus: Runnable? = null
        var focusResult = "idle"
            private set

        fun sleep(): Boolean {
            val s = instance
            return s != null && Build.VERSION.SDK_INT >= 28 && s.performGlobalAction(AccessibilityService.GLOBAL_ACTION_LOCK_SCREEN)
        }

        fun sendGlobalAction(action: Int): Boolean {
            val s = instance
            return s != null && s.performGlobalAction(action)
        }

        private fun cancelSettingFocus() {
            if (settingFocus != null) handler.removeCallbacks(settingFocus!!)
            settingFocus = null
        }

        /** Help the remote land on the requested system row. Never activate it or a confirmation. */
        fun focusAppSetting(label: String, pkg: String, matches: (CharSequence?) -> Boolean) {
            cancelSettingFocus()
            focusResult = "unavailable"
            if (instance == null || current != null) return
            focusResult = "scheduled"
            settingFocus = object : Runnable {
                var remaining: Int = 8
                var stable = 0
                public override fun run() {
                    if (this != settingFocus) return
                    if (instance == null || current != null) {
                        cancelSettingFocus()
                        return
                    }
                    var root: AccessibilityNodeInfo? = null
                    try {
                        root = settingsRoot(instance!!)
                        if (root != null) {
                            // TV Settings rebuilds its preference list when sizes arrive.
                            // Verify the focus survives that rebuild. Any real key cancels this task.
                            root.refresh()
                            focusResult = "waiting-title"
                            if (hasAppTitle(root, label) || hasAppTitle(root, pkg)) {
                                focusResult = "waiting-row"
                                if (focusRow(root, matches)) ++stable else stable = 0
                            }
                        } else focusResult = "waiting-window"
                    } catch (ignored: RuntimeException) {
                        // Android can replace the window while its app statistics load.
                    } finally
                    {
                        if (root != null) root.recycle()
                    }
                    if (--remaining > 0 && stable < 3)
                        handler.postDelayed(this, 260)
                    else
                        cancelSettingFocus()
                }
            }
            handler.postDelayed(settingFocus!!, 480)
        }

        // On a translucent TV settings panel the active root can still be
        // Files. Only the focused system settings window is a valid target.
        private fun settingsRoot(service: PowerService): AccessibilityNodeInfo? {
            val active = service.rootInActiveWindow
            if (active?.packageName?.toString() == MainActivity.TV_SETTINGS) return active
            active?.recycle()
            val windows = service.windows
            try {
                for (window in windows) {
                    if (!window.isFocused || window.type != android.view.accessibility.AccessibilityWindowInfo.TYPE_APPLICATION) continue
                    val root = window.root ?: continue
                    if (root.packageName?.toString() == MainActivity.TV_SETTINGS) return root
                    root.recycle()
                }
            } finally { windows.forEach { it.recycle() } }
            return null
        }

        private fun hasAppTitle(root: AccessibilityNodeInfo?, title: String): Boolean {
            if (title.isEmpty()) return false
            val matches = root!!.findAccessibilityNodeInfosByText(title)
            var found = false
            for (n in matches) {
                if (n.isVisibleToUser && (title == n.text?.toString()?.trim() || title == n.contentDescription?.toString()?.trim()))
                    found = true
                n.recycle()
            }
            return found
        }

        private fun focusRow(node: AccessibilityNodeInfo?, matches: (CharSequence?) -> Boolean): Boolean {
            if (node == null) return false
            if (node.isVisibleToUser && (matches(node.text) || matches(node.contentDescription))) {
                focusResult = "matched"
                var row: AccessibilityNodeInfo? = AccessibilityNodeInfo.obtain(node)
                var distance = 0
                while (row != null) {
                    val examined = row
                    try {
                        if (distance++ > 4 || row.isScrollable || !row.isEnabled) return false
                        if (row.isFocusable && row.isVisibleToUser) {
                            val focused = row.isFocused || row.performAction(AccessibilityNodeInfo.ACTION_FOCUS)
                            focusResult = if (focused) "focused" else "declined"
                            return focused
                        }
                        row = row.getParent()
                    } finally
                    {
                        examined.recycle()
                    }
                }
            }
            for (i in 0 until node.getChildCount()) {
                val child = node.getChild(i)
                try {
                    if (focusRow(child, matches)) return true
                } finally
                {
                    if (child != null) child.recycle()
                }
            }
            return false
        }

        fun forceStop(c: Context, pkgs: List<String>, done: Runnable?) {
            if (instance == null || pkgs.isEmpty()) {
                if (done != null) done.run()
                return
            }
            queue.clear()
            queue.addAll(pkgs)
            onDone = done
            next(c)
        }

        private fun next(c: Context?) {
            handler.removeCallbacks(timeout)
            if (queue.isEmpty() || instance == null) {
                current = null
                val r = onDone
                onDone = null
                if (c != null) {
                    c.startActivity(
                        MainActivity.homeIntent(c)
                            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
                    )
                }
                if (r != null) r.run()
                return
            }
            current = queue.removeAt(0)
            clickedStop = false
            clickedOk = false
            try {
                c!!.startActivity(
                    Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:" + current!!))
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_NO_ANIMATION)
                )
                handler.postDelayed(timeout, 2500)
            } catch (e: Exception) {
                next(c)
            }
        }

        private fun advance() {
            if (instance != null) next(instance)
        }

        // The caller owns n. Finish with the matched node before unwinding so each
        // temporary child and parent is recycled even on early return on Android 9.
        private fun clickButton(n: AccessibilityNodeInfo?, vararg needles: String): ButtonResult {
            if (n == null) return ButtonResult.MISSING
            val viewId = n.getViewIdResourceName()
            val text = n.getText()
            val description = n.getContentDescription()
            val id = if (viewId != null) viewId.lowercase() else ""
            val txt = if (text != null) text.toString().lowercase() else ""
            val desc = if (description != null) description.toString().lowercase() else ""
            for (s in needles) {
                if (id.contains(s) || txt == s || desc == s) {
                    var p = n
                    while (p != null) {
                        val examined = p
                        try {
                            if (p.isClickable()) {
                                if (!p.isEnabled()) return ButtonResult.DISABLED
                                p.performAction(AccessibilityNodeInfo.ACTION_CLICK)
                                return ButtonResult.PRESSED
                            }
                            p = p.getParent()
                        } finally
                        {
                            if (examined !== n) examined.recycle()
                        }
                    }
                    break
                }
            }
            for (i in 0 until n.getChildCount()) {
                val child = n.getChild(i)
                try {
                    val result = clickButton(child, *needles)
                    if (result != ButtonResult.MISSING) return result
                } finally
                {
                    if (child != null) child.recycle()
                }
            }
            return ButtonResult.MISSING
        }
    }
}
