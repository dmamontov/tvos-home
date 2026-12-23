// Ported to Kotlin and modified by dmamontov for tvOS Home.
package com.dmamontov.tvoshome

import android.app.Activity
import android.app.AlertDialog
import android.content.Context
import android.content.DialogInterface
import android.content.Intent
import android.content.SharedPreferences
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.util.SparseArray
import android.view.KeyEvent
import android.widget.Toast
import java.lang.ref.WeakReference
import java.util.AbstractList
import java.util.LinkedHashMap

/**
 * System-wide Remote Button Mapper powered by {@link PowerService} (AccessibilityService).
 * Remaps any remote control button with independent actions for Single Tap (1x),
 * Double Tap (2x), and Triple Tap (3x) to open the Control Panel overlay, Recent Apps Switcher
 * overlay, or launch any installed app.
 */
object ButtonMapper {

    const val TARGET_CONTROL_PANEL: String = "control_panel"
    const val TARGET_RECENT_APPS: String = "recent_apps"
    const val TARGET_PREVIOUS = "previous_app"
    const val TARGET_VOICE_SEARCH = "home_voice_search"
    const val TARGET_AMBIENT: String = "ambient"
    const val TARGET_LOCK_SCREEN: String = "lock_screen"
    const val TARGET_STANDBY: String = "standby"
    const val TARGET_POWER_OFF: String = "power_off"
    const val TARGET_APP_PREFIX: String = "app:"
    const val TARGET_KEYCODE_PREFIX: String = "keycode:"
    const val TARGET_PICK_KEYCODE: String = "__pick_keycode__"

    @Volatile private var injectedKeyCode: Int = -1

    @Volatile private var injectedKeyTimeMs: Long = 0L

    const val TAP_SINGLE: Int = 1
    const val TAP_DOUBLE: Int = 2
    const val TAP_TRIPLE: Int = 3

    /** Mode 1 (Default): Original standard volume hold repeat timing (320ms delay, no IR pulse-burst injection). */
    const val VOLUME_FIX_MODE_1: Int = 1

    /** Mode 2 (HY320 / Projector): AudioService dump watcher (Android 9-14) + IR pulse-burst handling. */
    const val VOLUME_FIX_MODE_2: Int = 2
    internal const val MULTI_TAP_WINDOW_MS: Long = 300L
    private const val PREFS: String = "button_mapper"
    private const val KEY_ORDER: String = "mapped_keys"
    private const val KEY_VOLUME_HOLD_FIX: String = "volume_hold_fix"
    private const val KEY_VOLUME_HOLD_FIX_MODE: String = "volume_hold_fix_mode"
    private val MAIN: Handler = Handler(Looper.getMainLooper())

    private val pendingTaps: SparseArray<PendingTap> = SparseArray<PendingTap>(2)
    private var backGesture: BackGesture? = null

    // Only the open dialog owns the callback. The accessibility service must
    // never keep a finished settings/setup activity alive or dispatch a stale key.
    @Volatile private var captureRef: WeakReference<Capture>? = null

    private const val KEY_HOME_FIX: String = "home_button_fix"

    // Avoid loading the menu and an array per code on the first global key event.
    private object Picker {
        val CODES: IntArray = intArrayOf(KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE, KeyEvent.KEYCODE_MEDIA_PLAY, KeyEvent.KEYCODE_MEDIA_PAUSE, KeyEvent.KEYCODE_MEDIA_STOP, KeyEvent.KEYCODE_MEDIA_NEXT, KeyEvent.KEYCODE_MEDIA_PREVIOUS, KeyEvent.KEYCODE_MEDIA_FAST_FORWARD, KeyEvent.KEYCODE_MEDIA_REWIND, KeyEvent.KEYCODE_VOLUME_MUTE, KeyEvent.KEYCODE_VOLUME_UP, KeyEvent.KEYCODE_VOLUME_DOWN, KeyEvent.KEYCODE_TV_INPUT, KeyEvent.KEYCODE_GUIDE, KeyEvent.KEYCODE_INFO, KeyEvent.KEYCODE_CAPTIONS, KeyEvent.KEYCODE_MEDIA_AUDIO_TRACK, KeyEvent.KEYCODE_CHANNEL_UP, KeyEvent.KEYCODE_CHANNEL_DOWN, KeyEvent.KEYCODE_LAST_CHANNEL, KeyEvent.KEYCODE_MENU, KeyEvent.KEYCODE_SETTINGS, KeyEvent.KEYCODE_SEARCH, KeyEvent.KEYCODE_BACK, KeyEvent.KEYCODE_HOME, KeyEvent.KEYCODE_APP_SWITCH, KeyEvent.KEYCODE_NOTIFICATION, KeyEvent.KEYCODE_SLEEP, KeyEvent.KEYCODE_PROG_RED, KeyEvent.KEYCODE_PROG_GREEN, KeyEvent.KEYCODE_PROG_YELLOW, KeyEvent.KEYCODE_PROG_BLUE)
        val TARGETS = arrayOf(TARGET_CONTROL_PANEL, TARGET_RECENT_APPS, TARGET_PREVIOUS, TARGET_AMBIENT, TARGET_POWER_OFF, TARGET_PICK_KEYCODE, TARGET_VOICE_SEARCH, "")
    }

    fun sendKeyCodeName(c: Context, code: Int): String {
        when (code) {
            KeyEvent.KEYCODE_VOLUME_MUTE -> return I18n.s(c, "Mute / Unmute (164)", "Sesi Kapat / Aç (164)")
            KeyEvent.KEYCODE_VOLUME_UP -> return I18n.s(c, "Volume Up (24)", "Sesini Aç (24)")
            KeyEvent.KEYCODE_VOLUME_DOWN -> return I18n.s(c, "Volume Down (25)", "Sesini Kıs (25)")
            KeyEvent.KEYCODE_MEDIA_AUDIO_TRACK -> return I18n.s(c, "Audio Track (222)", "Ses Parçası / Dil (222)")
            KeyEvent.KEYCODE_BACK -> return I18n.s(c, "Back (4)", "Geri (4)")
            KeyEvent.KEYCODE_HOME -> return I18n.s(c, "Home (3)", "Ana Ekran (3)")
            KeyEvent.KEYCODE_APP_SWITCH -> return I18n.s(c, "App Switch / Recents (187)", "Son Uygulamalar (187)")
            KeyEvent.KEYCODE_NOTIFICATION -> return I18n.s(c, "Notifications (83)", "Bildirimler (83)")
            KeyEvent.KEYCODE_SLEEP -> return I18n.s(c, "Sleep / Standby (223)", "Uyku / Bekleme (223)")
            else -> return keyLabel(c, code) + " (" + code + ")"
        }
    }

    private class PendingTap(val app: Context, val code: Int, val count: Int, val viaPanel: Boolean) : Runnable {

        public override fun run() {
            if (pendingTaps.get(code) != this) return
            pendingTaps.remove(code)
            // A mapping can change during the multi-tap window.
            val sp = prefs(app)
            val names = RemoteKeys.names(code)
            val one = target(sp, names, TAP_SINGLE)
            val two = if (count >= 2) target(sp, names, TAP_DOUBLE) else ""
            val mask = (if (one!!.isEmpty()) 0 else 1) or (if (two!!.isEmpty()) 0 else 2)
            val selected = RemoteTaps.tap(mask, count, true)
            if (selected > 0) mappedTarget(app, if (selected == TAP_DOUBLE) two else one, viaPanel)
        }
    }

    private fun currentCapture(): Capture? {
        val reference = captureRef
        return if (reference == null) null else reference.get()
    }

    fun releaseCapture(owner: Activity) {
        val active = currentCapture()
        if (active != null && active.owner === owner) active.close()
    }

    private class Capture(val owner: Activity, val dialog: AlertDialog, val changed: Runnable) : DialogInterface.OnKeyListener {

        fun active(): Boolean {
            return (
                currentCapture() == this && dialog.isShowing() &&
                    !owner.isFinishing() && !owner.isDestroyed()
                )
        }

        fun forget() {
            if (currentCapture() == this) captureRef = null
        }

        fun close() {
            forget()
            if (dialog.isShowing()) {
                try {
                    dialog.dismiss()
                } catch (ignored: Exception) {}
            }
        }

        fun select(rawCode: Int) {
            if (!active()) return
            val code = mappingKey(owner, rawCode)
            close()
            if (owner is SettingsActivity)
                (owner as SettingsActivity).openButtonKeySubMenu(code)
            else
                showConfigureKeyDialog(owner, code, changed)
        }

        public override fun onKey(ignored: DialogInterface, code: Int, event: KeyEvent): Boolean {
            if (code == KeyEvent.KEYCODE_BACK || code == KeyEvent.KEYCODE_ESCAPE) {
                if (event.getAction() == KeyEvent.ACTION_UP) close()
                return true
            }
            if (!isCapturableKey(code)) return false
            if (event.getAction() == KeyEvent.ACTION_DOWN && event.getRepeatCount() == 0) select(code)
            return true
        }
    }

    private fun prefs(c: Context?): SharedPreferences {
        return c!!.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
    }

    fun isVolumeHoldFixEnabled(c: Context): Boolean {
        val sp = prefs(c)
        if (!sp.getBoolean("volume_hold_fix_default_on", false)) {
            sp.edit()
                .putBoolean("volume_hold_fix_default_on", true)
                .putBoolean(KEY_VOLUME_HOLD_FIX, true)
                .apply()
        }
        return sp.getBoolean(KEY_VOLUME_HOLD_FIX, true)
    }

    fun setVolumeHoldFixEnabled(c: Context, enabled: Boolean) {
        prefs(c).edit().putBoolean(KEY_VOLUME_HOLD_FIX, enabled).apply()
        if (PowerService.instance != null) {
            PowerService.instance!!.syncVolumeHoldFix()
        }
    }

    fun getVolumeHoldFixMode(c: Context?): Int {
        if (c == null) return VOLUME_FIX_MODE_1
        val m = prefs(c).getInt(KEY_VOLUME_HOLD_FIX_MODE, VOLUME_FIX_MODE_1)
        return if ((m == VOLUME_FIX_MODE_2)) VOLUME_FIX_MODE_2 else VOLUME_FIX_MODE_1
    }

    fun setVolumeHoldFixMode(c: Context?, mode: Int) {
        if (c == null) return
        val valid = if ((mode == VOLUME_FIX_MODE_2)) VOLUME_FIX_MODE_2 else VOLUME_FIX_MODE_1
        prefs(c).edit().putInt(KEY_VOLUME_HOLD_FIX_MODE, valid).apply()
        if (PowerService.instance != null) {
            PowerService.instance!!.syncVolumeHoldFix()
        }
    }

    fun getVolumeHoldFixModeLabel(c: Context): String {
        if (getVolumeHoldFixMode(c) == VOLUME_FIX_MODE_2) {
            return I18n.s(c, "Mode 2 (HY320 / Projector)", "Mod 2 (HY320 / Projeksiyon)")
        }
        return I18n.s(c, "Mode 1 (Standard · Default)", "Mod 1 (Standart · Varsayılan)")
    }

    fun isKeyCustomMapped(c: Context, keyCode: Int): Boolean {
        return hasAnyMapping(c, keyCode)
    }

    /**
     * Home button fix (off by default): when on, tvOS Home's accessibility service catches the
     * remote's HOME key and opens tvOS Home, for TVs whose firmware keeps sending HOME to the
     * stock home app even after another home app was chosen.
     */
    fun isHomeFixEnabled(c: Context?): Boolean {
        return c != null && prefs(c).getBoolean(KEY_HOME_FIX, false)
    }

    fun setHomeFixEnabled(c: Context?, enabled: Boolean) {
        if (c == null) return
        prefs(c).edit().putBoolean(KEY_HOME_FIX, enabled).apply()
    }

    /** Opens tvOS Home's Home screen from anywhere (used by the Home button fix). */
    fun launchHome(c: Context?) {
        if (c == null) return
        try {
            ControlPanelOverlay.dismiss()
            RecentAppsOverlay.dismiss()
        } catch (ignored: Throwable) {}

        try {
            val home = MainActivity.homeIntent(c)
                .addFlags(
                    (
                        Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED
                            or Intent.FLAG_ACTIVITY_CLEAR_TOP
                        )
                )
            c.startActivity(home)
        } catch (ignored: Throwable) {}
    }

    fun isServiceEnabled(c: Context): Boolean {
        if (PowerService.instance != null) return true
        try {
            val enabled = Settings.Secure.getString(
                c.getContentResolver(),
                Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES
            )
            if (enabled != null) {
                val comp1 = c.getPackageName() + "/" + PowerService::class.java.getName()
                val comp2 = c.getPackageName() + "/.PowerService"
                return enabled.contains(comp1) || enabled.contains(comp2)
            }
        } catch (ignored: Exception) {}

        return false
    }

    private fun mappingKey(c: Context, code: Int): Int =
        if (code == KeyEvent.KEYCODE_VOICE_ASSIST) RemoteTaps.mappingKey(code, hasAnyMapping(c, code)) else code

    fun isCapturableKey(keyCode: Int): Boolean {
        when (keyCode) {
            KeyEvent.KEYCODE_UNKNOWN, KeyEvent.KEYCODE_DPAD_UP, KeyEvent.KEYCODE_DPAD_DOWN, KeyEvent.KEYCODE_DPAD_LEFT, KeyEvent.KEYCODE_DPAD_RIGHT, KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER, KeyEvent.KEYCODE_NUMPAD_ENTER, KeyEvent.KEYCODE_BACK, KeyEvent.KEYCODE_ESCAPE, KeyEvent.KEYCODE_HOME, KeyEvent.KEYCODE_POWER, KeyEvent.KEYCODE_VOLUME_UP, KeyEvent.KEYCODE_VOLUME_DOWN, KeyEvent.KEYCODE_VOLUME_MUTE -> return false
            else -> return keyCode > 0
        }
    }

    /** Returns ordered list of all keyCodes that have at least one tap action (1x, 2x, or 3x) mapped. */
    fun getMappedKeys(c: Context): List<Int> {
        val saved = prefs(c).getAll()
        val order = saved.get(KEY_ORDER)
        return RemoteKeys.read(saved, if (order is String) order as String else "")
    }

    fun mappedCodes(c: Context): IntArray {
        return mappedCodes(prefs(c))!!
    }

    private fun mappedCodes(sp: SharedPreferences): IntArray? {
        val saved = sp.getAll()
        val order = saved.get(KEY_ORDER)
        return RemoteKeys.codes(saved, if (order is String) order as String else "")
    }

    /** Backward-compatible map of keyCode -> summary or primary target. */
    fun getMappings(c: Context): Map<Int, String> {
        val out = LinkedHashMap<Int, String>()
        for (code in mappedCodes(c)) {
            out.put(code, keySummaryLabel(c, code)!!)
        }
        return out
    }

    fun hasAnyMapping(c: Context, keyCode: Int): Boolean {
        val sp = prefs(c)
        val names = RemoteKeys.names(keyCode)
        return (
            !target(sp, names, TAP_SINGLE).isEmpty() ||
                !target(sp, names, TAP_DOUBLE).isEmpty() ||
                !target(sp, names, TAP_TRIPLE).isEmpty()
            )
    }

    @JvmOverloads fun getTarget(c: Context, keyCode: Int, tapCount: Int = TAP_SINGLE): String? {
        return target(prefs(c), RemoteKeys.names(keyCode), tapCount)
    }

    private fun target(sp: SharedPreferences, names: RemoteKeys.Names?, tapCount: Int): String {
        if (tapCount == TAP_SINGLE) {
            val t1 = sp.getString(names!!.single, null)
            if (t1 != null) return t1
            val legacy = sp.getString(names.legacy, "")
            return if (legacy != null) legacy else ""
        }
        val t = sp.getString(names!!.key(tapCount), "")
        return if (t != null) t else ""
    }

    fun setMapping(c: Context, keyCode: Int, target: String) {
        setTarget(c, keyCode, TAP_SINGLE, target)
    }

    fun setTarget(c: Context, keyCode: Int, tapCount: Int, target: String?) {
        val sp = prefs(c)
        val order = mappedCodes(sp)
        val ed = sp.edit()
        val names = RemoteKeys.names(keyCode)
        val cleanTarget = if (target == null) "" else target.trim({ it <= ' ' })
        if (cleanTarget.isEmpty()) {
            ed.remove(names.key(tapCount))
            if (tapCount == TAP_SINGLE) ed.remove(names.legacy)
        } else {
            ed.putString(names.key(tapCount), cleanTarget)
            if (tapCount == TAP_SINGLE) ed.putString(names.legacy, cleanTarget)
        }
        // Commit the targets and their display order in one preference write.
        val mapped = (
            (!cleanTarget.isEmpty() && tapCount >= TAP_SINGLE && tapCount <= TAP_TRIPLE) ||
                (tapCount != TAP_SINGLE && !target(sp, names, TAP_SINGLE).isEmpty()) ||
                (tapCount != TAP_DOUBLE && !target(sp, names, TAP_DOUBLE).isEmpty()) ||
                (tapCount != TAP_TRIPLE && !target(sp, names, TAP_TRIPLE).isEmpty())
            )
        ed.putString(KEY_ORDER, RemoteKeys.edited(order!!, keyCode, mapped)).apply()
        if (!mapped && keyCode == KeyEvent.KEYCODE_ASSIST) AssistButtonActivity.setEnabled(c, false)
    }

    fun removeMapping(c: Context, keyCode: Int) {
        val sp = prefs(c)
        val order = mappedCodes(sp)
        val ed = sp.edit()
        val names = RemoteKeys.names(keyCode)
        ed.remove(names.legacy)
        ed.remove(names.single)
        ed.remove(names.twice)
        ed.remove(names.triple)
        ed.putString(KEY_ORDER, RemoteKeys.edited(order!!, keyCode, false)).apply()
        if (keyCode == KeyEvent.KEYCODE_ASSIST) AssistButtonActivity.setEnabled(c, false)
    }

    fun clearAll(c: Context) {
        AssistButtonActivity.setEnabled(c, false)
        val volFix = isVolumeHoldFixEnabled(c)
        val homeFix = isHomeFixEnabled(c)
        prefs(c).edit().clear()
            .putBoolean(KEY_VOLUME_HOLD_FIX, volFix)
            .putBoolean("volume_hold_fix_default_on", true)
            .putBoolean(KEY_HOME_FIX, homeFix)
            .apply()
        cancelPendingTaps()
    }

    /** Drops any half-finished multi-tap detection so no key can stay swallowed. */
    fun cancelPendingTaps() {
        cancelBack()
        try {
            for (i in 0 until pendingTaps.size()) MAIN.removeCallbacks(pendingTaps.valueAt(i))
        } catch (ignored: Throwable) {}

        pendingTaps.clear()
    }

    internal fun cancelBack() {
        backGesture?.let { MAIN.removeCallbacks(it) }
        backGesture = null
    }

    private fun back(c: Context, event: KeyEvent): Boolean {
        val gesture = backGesture
        if (event.action == KeyEvent.ACTION_UP) {
            if (gesture == null || !gesture.matches(event)) return false
            gesture.release(event)
            return true
        }
        if (event.action != KeyEvent.ACTION_DOWN) return false
        if (event.repeatCount != 0) return gesture?.matches(event) == true
        if (currentCapture()?.active() == true || !hasAnyMapping(c, KeyEvent.KEYCODE_BACK)) {
            cancelBack()
            return false
        }
        val window = BackGesture.window()
        if (window == null) {
            cancelBack()
            return false
        }
        if (gesture != null && gesture.continues(window, event)) {
            gesture.press(event)
        } else {
            cancelBack()
            val next = BackGesture(c.applicationContext, MAIN, window, event.deviceId)
            backGesture = next
            next.press(event)
        }
        return true
    }

    fun tapTypeLabel(c: Context, tapCount: Int): String {
        when (tapCount) {
            TAP_SINGLE -> return I18n.s(c, "Single Tap (1x)", "Tek Basış (1x)")
            TAP_DOUBLE -> return I18n.s(c, "Double Tap (2x)", "Çift Basış (2x)")
            TAP_TRIPLE -> return I18n.s(c, "Triple Tap (3x)", "Üçlü Basış (3x)")
            else -> return tapCount.toString() + "x"
        }
    }

    /** Human-readable summary of all configured tap actions on a key (e.g. "1x: Control Panel · 2x: Recent Apps"). */
    fun keySummaryLabel(c: Context, keyCode: Int): String? {
        val sp = prefs(c)
        val names = RemoteKeys.names(keyCode)
        val t1 = target(sp, names, TAP_SINGLE)
        val t2 = target(sp, names, TAP_DOUBLE)
        val t3 = target(sp, names, TAP_TRIPLE)
        if (t1.isEmpty() && t2.isEmpty() && t3.isEmpty())
            return when (keyCode) {
                KeyEvent.KEYCODE_BACK -> normalBackLabel(c)
                KeyEvent.KEYCODE_ASSIST -> systemButtonLabel(c)
                else -> I18n.s(c, "None", "Yok")
            }
        return RemoteKeys.summary(
            if (t1.isEmpty()) null else targetLabel(c, t1),
            if (t2!!.isEmpty()) null else targetLabel(c, t2),
            if (t3!!.isEmpty()) null else targetLabel(c, t3)
        )
    }

    fun normalBackLabel(c: Context) = I18n.s(c, "Normal Back", "Normal geri dönüş")
    fun systemButtonLabel(c: Context) = I18n.s(c, "System default", "Sistem varsayılanı")

    fun keyLabel(c: Context, keyCode: Int): String {
        when (keyCode) {
            KeyEvent.KEYCODE_BACK -> return I18n.s(c, "Back button", "Geri tuşu")
            KeyEvent.KEYCODE_ASSIST -> return I18n.s(c, "Assistant button", "Asistan tuşu")
            KeyEvent.KEYCODE_VOICE_ASSIST -> return I18n.s(c, "Voice assistant (231)", "Sesli asistan (231)")
            KeyEvent.KEYCODE_PROG_RED -> return I18n.s(c, "Red Button", "Kırmızı Tuş")
            KeyEvent.KEYCODE_PROG_GREEN -> return I18n.s(c, "Green Button", "Yeşil Tuş")
            KeyEvent.KEYCODE_PROG_YELLOW -> return I18n.s(c, "Yellow Button", "Sarı Tuş")
            KeyEvent.KEYCODE_PROG_BLUE -> return I18n.s(c, "Blue Button", "Mavi Tuş")
            KeyEvent.KEYCODE_MENU -> return I18n.s(c, "Menu Button", "Menü Tuşu")
            KeyEvent.KEYCODE_GUIDE -> return I18n.s(c, "Guide Button", "Rehber Tuşu")
            KeyEvent.KEYCODE_INFO -> return I18n.s(c, "Info Button", "Bilgi Tuşu")
            KeyEvent.KEYCODE_CAPTIONS -> return I18n.s(c, "Subtitles / CC", "Altyazı Tuşu")
            KeyEvent.KEYCODE_TV_INPUT -> return I18n.s(c, "TV Input / Source", "Giriş / Kaynak Tuşu")
            KeyEvent.KEYCODE_CHANNEL_UP -> return I18n.s(c, "Channel Up", "Kanal Yukarı")
            KeyEvent.KEYCODE_CHANNEL_DOWN -> return I18n.s(c, "Channel Down", "Kanal Aşağı")
            KeyEvent.KEYCODE_BOOKMARK -> return I18n.s(c, "Bookmark / Favorite", "Favori Tuşu")
            KeyEvent.KEYCODE_DVR -> return "DVR"
            KeyEvent.KEYCODE_LAST_CHANNEL -> return I18n.s(c, "Last Channel", "Son Kanal")
            KeyEvent.KEYCODE_SETTINGS -> return I18n.s(c, "Settings Button", "Ayarlar Tuşu")
            KeyEvent.KEYCODE_SEARCH -> return I18n.s(c, "Search Button", "Arama Tuşu")
            KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE -> return I18n.s(c, "Play / Pause", "Oynat / Duraklat")
            KeyEvent.KEYCODE_MEDIA_PLAY -> return I18n.s(c, "Play", "Oynat")
            KeyEvent.KEYCODE_MEDIA_PAUSE -> return I18n.s(c, "Pause", "Duraklat")
            KeyEvent.KEYCODE_MEDIA_STOP -> return I18n.s(c, "Stop", "Durdur")
            KeyEvent.KEYCODE_MEDIA_REWIND -> return I18n.s(c, "Rewind", "Geri Sar")
            KeyEvent.KEYCODE_MEDIA_FAST_FORWARD -> return I18n.s(c, "Fast Forward", "İleri Sar")
            KeyEvent.KEYCODE_MEDIA_NEXT -> return I18n.s(c, "Next Track", "Sonraki Parça")
            KeyEvent.KEYCODE_MEDIA_PREVIOUS -> return I18n.s(c, "Previous Track", "Önceki Parça")
            KeyEvent.KEYCODE_MEDIA_RECORD -> return I18n.s(c, "Record Button", "Kayıt Tuşu")
            else -> {
                var raw: String? = KeyEvent.keyCodeToString(keyCode)
                if (raw != null && raw.startsWith("KEYCODE_")) {
                    raw = raw.substring(8).replace('_', ' ')
                }
                return raw + " (#" + keyCode + ")"
            }
        }
    }

    fun targetLabel(c: Context, target: String?): String? {
        if (target == null || target.isEmpty()) return I18n.s(c, "None", "Yok")
        if (TARGET_CONTROL_PANEL == target) {
            return I18n.s(c, "Control Panel", "Denetim Paneli")
        }
        if (TARGET_RECENT_APPS == target) {
            return I18n.s(c, "Recent Apps Switcher", "Son Uygulamalar")
        }
        if (target == TARGET_PREVIOUS) return I18n.s(c, "Previous app", "Önceki uygulama")
        if (target == TARGET_VOICE_SEARCH) return I18n.s(c, "tvOS Home voice search", "tvOS Home sesli arama")
        if (TARGET_AMBIENT == target || TARGET_STANDBY == target) {
            return I18n.s(c, "Ambient Mode / StandBy", "Ortam Modu / StandBy")
        }
        if (TARGET_LOCK_SCREEN == target) {
            return I18n.s(c, "Lock Screen", "Kilit Ekranı")
        }
        if (TARGET_POWER_OFF == target) {
            return I18n.s(c, "Power Off (Screen Off)", "Kapat (Ekranı Kapat)")
        }
        if (target.startsWith(TARGET_KEYCODE_PREFIX)) {
            try {
                val kc = RemoteKeys.targetCode(target, TARGET_KEYCODE_PREFIX.length)
                return I18n.s(c, "Key: ", "Tuş: ") + sendKeyCodeName(c, kc)
            } catch (ignored: Exception) {
                return target
            }
        }
        if (target.startsWith(TARGET_APP_PREFIX)) {
            val pkg = target.substring(TARGET_APP_PREFIX.length)
            try {
                val pm = c.getPackageManager()
                val ai = pm.getApplicationInfo(pkg, 0)
                return pm.getApplicationLabel(ai).toString()
            } catch (e: Exception) {
                return pkg
            }
        }
        return target
    }

    /**
     * Intercepts key events from {@link PowerService#onKeyEvent(KeyEvent)} or {@link MainActivity#dispatchKeyEvent(KeyEvent)}.
     * Supports Single Tap (1x), Double Tap (2x), and Triple Tap (3x) detection per key.
     * Returns true if the key event was consumed.
     */
    fun handleKeyEvent(c: Context, ev: KeyEvent?): Boolean {
        // Never let a bug in remapping lock the remote: any failure lets the key through untouched.
        try {
            return handleKeyEventInner(c, ev)
        } catch (t: Throwable) {
            cancelPendingTaps()
            return false
        }
    }

    private var lastAssistSource = 0
    private var lastAssistTime = 0L

    internal fun systemAssist(c: Context, fromBroadcast: Boolean) {
        if (!hasAnyMapping(c, KeyEvent.KEYCODE_ASSIST)) return
        handleKeyEventInner(c, KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_ASSIST), if (fromBroadcast) 3 else 2)
    }

    private fun handleKeyEventInner(c: Context?, ev: KeyEvent?, assistSource: Int = 1): Boolean {
        if (ev == null || c == null) return false
        val code = mappingKey(c, ev.keyCode)
        val action = ev.getAction()

        // Do not intercept key events synthesized by our own "Send Key Code" action
        if (ev.keyCode == injectedKeyCode && (android.os.SystemClock.uptimeMillis() - injectedKeyTimeMs) < 600L &&
            (code != KeyEvent.KEYCODE_BACK || ev.deviceId <= 0)) {
            return false
        }
        if (backGesture != null && action == KeyEvent.ACTION_DOWN && code != KeyEvent.KEYCODE_BACK)
            cancelBack()

        // While StandBy / Ambient Mode or Screen Off Blackout is active:
        // ignore trailing events within 600ms of entry, and after 600ms let any key press wake/exit cleanly.
        if ((
            MainActivity.activeInstance != null &&
                MainActivity.activeInstance!!.resumed &&
                MainActivity.activeInstance!!.ambientShowcase
            )
        ) {
            val elapsed = android.os.SystemClock.uptimeMillis() - MainActivity.activeInstance!!.ambientEnterTime
            if (elapsed <= 600L) {
                return true
            }
            return false
        }
        if (ControlPanelOverlay.isScreenOffShowing) {
            val elapsed = android.os.SystemClock.uptimeMillis() - ControlPanelOverlay.screenOffEnterTime
            if (elapsed <= 600L) {
                return true
            }
            return false
        }

        if (code == KeyEvent.KEYCODE_BACK) return back(c, ev)
        // Always leave the other navigation, selection and volume keys alone.
        when (code) {
            KeyEvent.KEYCODE_DPAD_UP, KeyEvent.KEYCODE_DPAD_DOWN, KeyEvent.KEYCODE_DPAD_LEFT, KeyEvent.KEYCODE_DPAD_RIGHT, KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER, KeyEvent.KEYCODE_NUMPAD_ENTER, KeyEvent.KEYCODE_ESCAPE, KeyEvent.KEYCODE_VOLUME_UP, KeyEvent.KEYCODE_VOLUME_DOWN, KeyEvent.KEYCODE_VOLUME_MUTE -> return false
        }

        // Home button fix (off by default): intercept KEYCODE_HOME via Accessibility to launch tvOS Home
        if (code == KeyEvent.KEYCODE_HOME) {
            if (isHomeFixEnabled(c)) {
                if (action == KeyEvent.ACTION_DOWN && ev.getRepeatCount() == 0) {
                    val appCtx = c.getApplicationContext()
                    MAIN.post({ launchHome(appCtx) })
                }
                return true
            }
            return false
        }

        val cap = currentCapture()
        if (cap != null) {
            if (!cap.active())
                cap.forget()
            else {
                if (!isCapturableKey(code)) return false
                if (action == KeyEvent.ACTION_DOWN && ev.getRepeatCount() == 0)
                    MAIN.post({ cap.select(code) })
                return true
            }
        }

        val sp = prefs(c)
        val names = RemoteKeys.names(code)
        val t1 = target(sp, names, TAP_SINGLE)
        val t2 = target(sp, names, TAP_DOUBLE)
        val t3 = target(sp, names, TAP_TRIPLE)
        if (t1!!.isEmpty() && t2!!.isEmpty() && t3!!.isEmpty()) {
            return false
        }

        if (action == KeyEvent.ACTION_DOWN && ev.getRepeatCount() == 0) {
            if (code == KeyEvent.KEYCODE_ASSIST) {
                val now = android.os.SystemClock.elapsedRealtime()
                if (!RemoteTaps.assistantTap(assistSource, lastAssistSource, now - lastAssistTime)) return true
                lastAssistSource = assistSource
                lastAssistTime = now
            }
            val appCtx = c.getApplicationContext()
            val pending = pendingTaps.get(code)
            if (pending != null) {
                pendingTaps.remove(code)
                MAIN.removeCallbacks(pending)
            }
            val count = if (pending == null) 1 else pending.count + 1
            val mask = (if (t1.isEmpty()) 0 else 1) or (if (t2!!.isEmpty()) 0 else 2) or (if (t3!!.isEmpty()) 0 else 4)
            val selected = RemoteTaps.tap(mask, count, false)
            if (selected < 0) {
                val dispatch = PendingTap(appCtx, code, count, assistSource == 3)
                pendingTaps.put(code, dispatch)
                MAIN.postDelayed(dispatch, MULTI_TAP_WINDOW_MS)
            } else if (selected > 0) {
                val target = if (selected == TAP_TRIPLE) t3 else if (selected == TAP_DOUBLE) t2 else t1
                MAIN.post({ mappedTarget(appCtx, target, assistSource == 3) })
            }
        }
        return true
    }

    private fun mappedTarget(c: Context, target: String?, viaPanel: Boolean) {
        if (viaPanel) TvAssist.route(target) else executeTarget(c, target)
    }

    fun executeTarget(c: Context, target: String?) {
        if (target == null || target.isEmpty()) return
        if (target == TARGET_VOICE_SEARCH) {
            MainActivity.requestVoiceSearch(c)
            return
        }
        if (target == TARGET_PREVIOUS) {
            RecentAppsOverlay.switchPrevious(c)
            return
        }
        if (TARGET_CONTROL_PANEL == target) {
            RecentCapture.beforeOverlay({
                RecentAppsOverlay.dismiss()
                ControlPanelOverlay.toggle(c)
            })
            return
        }
        if (TARGET_RECENT_APPS == target) {
            RecentCapture.beforeOverlay({
                ControlPanelOverlay.dismiss()
                RecentAppsOverlay.toggle(c)
            })
            return
        }
        if (TARGET_AMBIENT == target || TARGET_STANDBY == target) {
            ControlPanelOverlay.dismiss()
            RecentAppsOverlay.dismiss()
            ControlPanelOverlay.startAmbientMode(c)
            return
        }
        if (TARGET_LOCK_SCREEN == target) {
            ControlPanelOverlay.dismiss()
            RecentAppsOverlay.dismiss()
            MainActivity.triggerLockScreen(c)
            return
        }
        if (TARGET_POWER_OFF == target) {
            ControlPanelOverlay.dismiss()
            RecentAppsOverlay.dismiss()
            if (!ControlPanelOverlay.showScreenOff(c)) PowerService.sleep()
            return
        }
        if (target.startsWith(TARGET_KEYCODE_PREFIX)) {
            try {
                val kc = RemoteKeys.targetCode(target, TARGET_KEYCODE_PREFIX.length)
                sendKeyCode(c, kc)
            } catch (ignored: Exception) {}

            return
        }
        if (target.startsWith(TARGET_APP_PREFIX)) {
            ControlPanelOverlay.dismiss()
            RecentAppsOverlay.dismiss()
            val pkg = target.substring(TARGET_APP_PREFIX.length)
            RecentAppsOverlay.recordAppUsed(c, pkg)
            val pm = c.getPackageManager()
            var launch: Intent? = pm.getLeanbackLaunchIntentForPackage(pkg)
            if (launch == null) launch = pm.getLaunchIntentForPackage(pkg)
            if (launch != null) {
                launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED)
                try {
                    c.startActivity(launch)
                } catch (ignored: Exception) {}
            }
        }
    }

    // ---------------------------------------------------------------- Shared UI Dialogs (Settings & Setup Assistant)

    private fun themedDialog(a: Activity, title: String): TvDialog {
        return TvDialog(a)
            .setTitle(title)
    }

    /** Shows the "Press any button on your remote" capture dialog, then opens the 1x/2x/3x tap editor. */
    fun showCaptureAndConfigureDialog(a: Activity, onChanged: Runnable) {
        if (a.isFinishing() || a.isDestroyed()) return
        val previous = currentCapture()
        if (previous != null) previous.close()
        val dlg = themedDialog(a, I18n.s(a, "Add new button to remap", "Yeniden eşlemek için yeni düğme ekle"))
            .setMessage(
                I18n.s(
                    a,
                    "Press the button on your remote that you want to remap…\n\n(D-pad navigation, OK and Back are kept for normal navigation.)",
                    "Yeniden eşlemek istediğiniz kumanda düğmesine basın…\n\n(Yön tuşları, OK ve Geri tuşu normal gezinme için korunur.)"
                )
            )
            .setNegativeButton(I18n.s(a, "Cancel", "İptal"), null)
            .create()
        val capture = Capture(a, dlg, onChanged)
        dlg.setOnKeyListener(capture)
        dlg.setOnDismissListener({ d -> capture.forget() })
        captureRef = WeakReference<Capture>(capture)
        dlg.show()
    }

    /** Shows the Single Tap (1x) / Double Tap (2x) / Triple Tap (3x) action configuration dialog for a key. */
    fun showConfigureKeyDialog(a: Activity, keyCode: Int, onChanged: Runnable?) {
        val keyName = keyLabel(a, keyCode)
        val t1 = getTarget(a, keyCode, TAP_SINGLE)
        val t2 = getTarget(a, keyCode, TAP_DOUBLE)
        val t3 = getTarget(a, keyCode, TAP_TRIPLE)
        val hasAny = !t1!!.isEmpty() || !t2!!.isEmpty() || !t3!!.isEmpty()

        val items = arrayOfNulls<String>(if (hasAny) 5 else 4)
        items[0] = tapTypeLabel(a, TAP_SINGLE) + ":  " + targetLabel(a, t1)
        items[1] = tapTypeLabel(a, TAP_DOUBLE) + ":  " + targetLabel(a, t2)
        items[2] = tapTypeLabel(a, TAP_TRIPLE) + ":  " + targetLabel(a, t3)
        items[3] = "✓  " + I18n.s(a, "Done", "Tamam")
        if (hasAny) items[4] = "🗑  " + I18n.s(a, "Remove button remap", "Düğme eşlemesini kaldır")

        themedDialog(a, keyName)
            .setItems(items.requireNoNulls(), { d, which ->
                if (which == 0) {
                    showTargetPickerForKeyTap(a, keyCode, TAP_SINGLE, onChanged)
                } else if (which == 1) {
                    showTargetPickerForKeyTap(a, keyCode, TAP_DOUBLE, onChanged)
                } else if (which == 2) {
                    showTargetPickerForKeyTap(a, keyCode, TAP_TRIPLE, onChanged)
                } else if (which == 3) {
                    if (onChanged != null) onChanged.run()
                } else if (which == 4) {
                    removeMapping(a, keyCode)
                    if (onChanged != null) onChanged.run()
                    Toast.makeText(
                        a,
                        I18n.s(a, "Removed remap for " + keyName + ".", keyName + " eşlemesi kaldırıldı."),
                        Toast.LENGTH_SHORT
                    ).show()
                }
            })
            .setNegativeButton(I18n.s(a, "Close", "Kapat"), { d, w -> if (onChanged != null) onChanged.run() })
            .show()
    }

    /** Shows the target action picker (Control Panel Overlay, Recent Apps Switcher Overlay, Installed Apps, or None) for a specific tap count. */
    fun showTargetPickerForKeyTap(a: Activity, keyCode: Int, tapCount: Int, onChanged: Runnable?) {
        val keyName = keyLabel(a, keyCode)
        val tapName = tapTypeLabel(a, tapCount)
        val current = getTarget(a, keyCode, tapCount)

        // The last built-in action clears an existing assignment.
        val fixed = arrayOfNulls<String>(Picker.TARGETS.size - if (current!!.isEmpty()) 1 else 0)
        fixed[0] = "🎛  " + I18n.s(a, "Control Panel (Overlay)", "Denetim Paneli (Ekran Üstü)")
        fixed[1] = "🗂  " + I18n.s(a, "Recent Apps Switcher (Overlay)", "Son Uygulamalar Değiştiricisi (Ekran Üstü)")
        fixed[2] = "⇄  " + targetLabel(a, TARGET_PREVIOUS)
        fixed[3] = "🌙  " + I18n.s(a, "Ambient Mode / StandBy", "Ortam Modu / StandBy")
        fixed[4] = "⏻  " + I18n.s(a, "Power Off (Screen Off)", "Kapat (Ekranı Kapat)")
        fixed[5] = "⌨  " + I18n.s(a, "Send Key Code…", "Tuş Kodu Gönder…")
        fixed[6] = targetLabel(a, TARGET_VOICE_SEARCH)
        if (!current.isEmpty()) fixed[7] = "🚫  " + I18n.s(a, "None (Clear action)", "Yok (Eylemi temizle)")

        val apps = LaunchCatalog.targets(a)
        val rows = object : AbstractList<CharSequence>() {
            public override val size: Int get() {
                return fixed.size + apps.size
            }
            public override fun get(i: Int): CharSequence {
                return if (i < fixed.size) fixed[i]!! else apps.get(i - fixed.size).label
            }
        }
        themedDialog(a, keyName + " · " + tapName)
            .setRows(rows, { d, which ->
                val chosenTarget = if (which < fixed.size)
                    Picker.TARGETS[which]
                else
                    TARGET_APP_PREFIX + apps.get(which - fixed.size).pkg
                if (TARGET_PICK_KEYCODE == chosenTarget) {
                    showSendKeyCodePickerDialog(a, keyCode, tapCount, {
                        if (onChanged != null) onChanged.run()
                        showConfigureKeyDialog(a, keyCode, onChanged)
                    })
                    return@setRows
                }
                setTarget(a, keyCode, tapCount, chosenTarget)
                if (onChanged != null) onChanged.run()
                // Re-open the key's 1x/2x/3x tap dialog so user can easily configure double/triple tap too
                showConfigureKeyDialog(a, keyCode, onChanged)
            })
            .setNegativeButton(I18n.s(a, "Back", "Geri"), { d, w -> showConfigureKeyDialog(a, keyCode, onChanged) })
            .show()
    }

    fun showSendKeyCodePickerDialog(a: Activity, keyCode: Int, tapCount: Int, onDone: Runnable?) {
        val items = object : AbstractList<CharSequence>() {
            public override val size: Int get() {
                return 1 + Picker.CODES.size
            }
            public override fun get(i: Int): CharSequence {
                if (i == 0) return "🔢  " + I18n.s(a, "Custom Key Code (Enter Number…)", "Özel Tuş Kodu (Sayı Girin…)")
                return sendKeyCodeName(a, Picker.CODES[i - 1])
            }
        }
        themedDialog(a, I18n.s(a, "Send Key Code", "Tuş Kodu Gönder"))
            .setRows(items, { d, which ->
                if (which == 0) {
                    showCustomKeyCodeInputDialog(a, keyCode, tapCount, onDone)
                } else {
                    setTarget(a, keyCode, tapCount, TARGET_KEYCODE_PREFIX + Picker.CODES[which - 1])
                    if (onDone != null) onDone.run()
                }
            })
            .setNegativeButton(I18n.s(a, "Cancel", "İptal"), null)
            .show()
    }

    fun showCustomKeyCodeInputDialog(a: Activity, keyCode: Int, tapCount: Int, onDone: Runnable?) {
        val `in` = android.widget.EditText(a)
        `in`.setSingleLine(true)
        `in`.setInputType(android.text.InputType.TYPE_CLASS_NUMBER)
        `in`.setHint(I18n.s(a, "e.g. 85 (Play/Pause), 164 (Mute), 178 (TV Input)", "örn. 85 (Oynat/Duraklat), 164 (Sessiz), 178 (TV Girişi)"))
        val box = android.widget.FrameLayout(a)
        val pad = Math.round(16 * Ui.unit(a))
        box.setPadding(pad, pad / 2, pad, 0)
        box.addView(`in`)
        val dlg = themedDialog(a, I18n.s(a, "Enter Android Key Code", "Android Tuş Kodunu Girin"))
            .setView(box)
            .setPositiveButton(I18n.s(a, "Save", "Kaydet"), { d, w ->
                try {
                    val customKc = Integer.parseInt(`in`.getText().toString().trim({ it <= ' ' }))
                    if (customKc > 0) {
                        setTarget(a, keyCode, tapCount, TARGET_KEYCODE_PREFIX + customKc)
                        if (onDone != null) onDone.run()
                    }
                } catch (ignored: Exception) {}
            })
            .setNegativeButton(I18n.s(a, "Cancel", "İptal"), null)
            .show()
        Ui.setupDialogEditText(`in`, dlg)
        `in`.requestFocus()
    }

    /**
     * Dispatches any Android KeyEvent keycode across the system:
     * 1. Uses AccessibilityService global actions for Back/Home/Recents/Notifications/Sleep.
     * 2. Uses AudioManager for Volume Up/Down/Mute and Media keys (Play/Pause/Next/Prev/Stop/FF/Rew)
     *    so it works immediately across all apps without needing root or ADB.
     * 3. Uses Instrumentation / Local ADB fallback for arbitrary hardware keycodes.
     */
    fun sendKeyCode(c: Context?, keyCode: Int) {
        if (c == null || keyCode <= 0) return
        injectedKeyCode = keyCode
        injectedKeyTimeMs = android.os.SystemClock.uptimeMillis()

        // 1. System / Navigation Global Actions via AccessibilityService
        when (keyCode) {
            KeyEvent.KEYCODE_BACK -> if (PowerService.sendGlobalAction(android.accessibilityservice.AccessibilityService.GLOBAL_ACTION_BACK)) {
                return
            }
            KeyEvent.KEYCODE_HOME -> {
                if (PowerService.sendGlobalAction(android.accessibilityservice.AccessibilityService.GLOBAL_ACTION_HOME)) {
                    return
                }
                launchHome(c)
                return
            }
            KeyEvent.KEYCODE_APP_SWITCH -> {
                if (PowerService.sendGlobalAction(android.accessibilityservice.AccessibilityService.GLOBAL_ACTION_RECENTS)) {
                    return
                }
                RecentAppsOverlay.toggle(c)
                return
            }
            KeyEvent.KEYCODE_NOTIFICATION -> if (PowerService.sendGlobalAction(android.accessibilityservice.AccessibilityService.GLOBAL_ACTION_NOTIFICATIONS)) {
                return
            }
            KeyEvent.KEYCODE_SLEEP -> {
                if (!ControlPanelOverlay.showScreenOff(c)) PowerService.sleep()
                return
            }
        }

        // 2. Volume & Media Session keys via AudioManager (works over every app with zero ADB requirement!)
        try {
            val am = c.getSystemService(Context.AUDIO_SERVICE) as android.media.AudioManager?
            if (am != null) {
                if (keyCode == KeyEvent.KEYCODE_VOLUME_UP) {
                    am.adjustStreamVolume(
                        android.media.AudioManager.STREAM_MUSIC,
                        android.media.AudioManager.ADJUST_RAISE,
                        android.media.AudioManager.FLAG_SHOW_UI
                    )
                    return
                }
                if (keyCode == KeyEvent.KEYCODE_VOLUME_DOWN) {
                    am.adjustStreamVolume(
                        android.media.AudioManager.STREAM_MUSIC,
                        android.media.AudioManager.ADJUST_LOWER,
                        android.media.AudioManager.FLAG_SHOW_UI
                    )
                    return
                }
                if (keyCode == KeyEvent.KEYCODE_VOLUME_MUTE) {
                    am.adjustStreamVolume(
                        android.media.AudioManager.STREAM_MUSIC,
                        android.media.AudioManager.ADJUST_TOGGLE_MUTE,
                        android.media.AudioManager.FLAG_SHOW_UI
                    )
                    return
                }
                when (keyCode) {
                    KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE, KeyEvent.KEYCODE_MEDIA_PLAY, KeyEvent.KEYCODE_MEDIA_PAUSE, KeyEvent.KEYCODE_MEDIA_STOP, KeyEvent.KEYCODE_MEDIA_NEXT, KeyEvent.KEYCODE_MEDIA_PREVIOUS, KeyEvent.KEYCODE_MEDIA_FAST_FORWARD, KeyEvent.KEYCODE_MEDIA_REWIND, KeyEvent.KEYCODE_MEDIA_RECORD, KeyEvent.KEYCODE_MEDIA_AUDIO_TRACK, KeyEvent.KEYCODE_CAPTIONS -> {
                        val now = android.os.SystemClock.uptimeMillis()
                        am.dispatchMediaKeyEvent(KeyEvent(now, now, KeyEvent.ACTION_DOWN, keyCode, 0))
                        am.dispatchMediaKeyEvent(KeyEvent(now, now, KeyEvent.ACTION_UP, keyCode, 0))
                        if (keyCode != KeyEvent.KEYCODE_CAPTIONS && keyCode != KeyEvent.KEYCODE_MEDIA_AUDIO_TRACK) {
                            return
                        }
                    }
                }
            }
        } catch (ignored: Throwable) {}

        // 3. Inject via Instrumentation (if inside our own process) or Local ADB (if paired & open),
        //    plus intent fallbacks for Settings / TV Input
        val appCtx = c.getApplicationContext()
        Thread({
            var sent = false
            try {
                android.app.Instrumentation().sendKeyDownUpSync(keyCode)
                sent = true
            } catch (ignored: Throwable) {}

            if (!sent) {
                if (LocalAdb.portReachable && LocalAdb.isPaired(appCtx)) {
                    LocalAdb.sendKeyEventViaAdbAsync(appCtx, keyCode)
                    return@Thread
                }
                // Non-ADB fallback for Settings / TV Input / Search keycodes
                MAIN.post({
                    try {
                        if (keyCode == KeyEvent.KEYCODE_SETTINGS) {
                            appCtx.startActivity(Intent(Settings.ACTION_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                        } else if (keyCode == KeyEvent.KEYCODE_TV_INPUT) {
                            ControlPanelOverlay.openInputs(appCtx, null)
                        } else if (keyCode == KeyEvent.KEYCODE_SEARCH) {
                            val s = MainActivity.homeIntent(appCtx)
                                .putExtra("panel", "search")
                                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
                            appCtx.startActivity(s)
                        }
                    } catch (ignored: Throwable) {}
                })
            }
        }, "btn-send-keycode").start()
    }
}
