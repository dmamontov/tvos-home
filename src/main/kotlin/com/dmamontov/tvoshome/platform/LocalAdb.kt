// Ported to Kotlin and modified by dmamontov for tvOS Home.
package com.dmamontov.tvoshome

import android.content.Context
import android.provider.Settings
import android.util.Base64
import java.io.DataInputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.OutputStream
import java.math.BigInteger
import java.net.InetSocketAddress
import java.net.Socket
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.charset.StandardCharsets
import java.security.KeyFactory
import java.security.KeyPair
import java.security.KeyPairGenerator
import java.security.interfaces.RSAPrivateKey
import java.security.interfaces.RSAPublicKey
import java.security.spec.PKCS8EncodedKeySpec
import java.security.spec.X509EncodedKeySpec
import java.util.ArrayList
import java.util.Collections
import javax.crypto.Cipher

/**
 * Pure-Kotlin local ADB client (127.0.0.1:5555) for granting tvOS Home's system permissions
 * automatically during Easy Setup when ADB / Network Debugging is enabled on the TV.
 */
object LocalAdb {
    private const val A_CNXN: Int = 0x4e584e43
    private const val A_AUTH: Int = 0x48545541
    private const val A_OPEN: Int = 0x4e45504f
    private const val A_OKAY: Int = 0x59414b4f
    private const val A_CLSE: Int = 0x45534c43
    private const val A_WRTE: Int = 0x45545257

    private const val A_VERSION: Int = 0x01000000
    private const val MAX_PAYLOAD: Int = 4096
    private const val ADB_AUTH_TOKEN: Int = 1
    private const val ADB_AUTH_SIGNATURE: Int = 2
    private const val ADB_AUTH_RSAPUBLICKEY: Int = 3

    // ASN.1 DigestInfo prefix for SHA-1 (15 bytes) + 20-byte SHA-1 token = 35 bytes
    private val SHA1_DIGEST_INFO_PREFIX: ByteArray = byteArrayOf(0x30, 0x21, 0x30, 0x09, 0x06, 0x05, 0x2b, 0x0e, 0x03, 0x02, 0x1a, 0x05, 0x00, 0x04, 0x14)

    /** Mode 0: Grant WRITE_SECURE_SETTINGS once via ADB, then close ADB port 5555 (Recommended / Secure). */
    const val ADB_MODE_SECURE_CLOSE: Int = 0

    /** Mode 1: Keep network ADB enabled on port 5555 for runtime ADB features (CleanYourTV, etc.). */
    const val ADB_MODE_PERSISTENT: Int = 1

    @Volatile var portReachable: Boolean = false

    @Volatile var volWatchConnected: Boolean = false
    private val KEEP_ALIVE_HANDLER: android.os.Handler = android.os.Handler(android.os.Looper.getMainLooper())
    private var keepAliveAppCtx: Context? = null
    private var keepAliveWatchdogScheduled: Boolean = false
    private var accSettingsObserver: android.database.ContentObserver? = null

    @Volatile private var repairInProgress: Boolean = false

    @Volatile private var lastRepairAttemptMs: Long = 0L
    private val KEEP_ALIVE_INTERVAL_MS: Long = 12_000L
    private val REPAIR_COOLDOWN_MS: Long = 2_500L

    private val KEEP_ALIVE_TICK: Runnable = object : Runnable {
        public override fun run() {
            KEEP_ALIVE_HANDLER.removeCallbacks(this)
            if (keepAliveAppCtx == null || !shouldAutoRepairAccessibility(keepAliveAppCtx)) {
                keepAliveWatchdogScheduled = false
                return
            }
            try {
                val pm = keepAliveAppCtx!!.getSystemService<android.os.PowerManager>(android.os.PowerManager::class.java)
                if (pm == null || pm.isInteractive()) {
                    checkAndRepairPermissionsIfNeeded(keepAliveAppCtx, false)
                }
            } catch (ignored: Throwable) {}

            KEEP_ALIVE_HANDLER.postDelayed(this, KEEP_ALIVE_INTERVAL_MS)
        }
    }

    private val powerPending: java.util.concurrent.atomic.AtomicBoolean = java.util.concurrent.atomic.AtomicBoolean()

    val isAdbPortCurrentlyOpen: Boolean
        get() {
            val hosts = arrayOf("127.0.0.1", localLanIp())
            for (h in hosts) {
                if (h == null || h.isEmpty()) continue
                if (isPortOpen(h, 5555, 450)) {
                    portReachable = true
                    return true
                }
            }
            portReachable = false
            return false
        }

    @Volatile private var cachedKeyPair: KeyPair? = null

    fun interface Callback {
        fun onResult(success: Boolean, message: String?)
    }

    fun interface VolumeKeyListener {
        fun onVolumeKey(dir: Int, down: Boolean, isRepeat: Boolean)
    }

    fun interface BooleanSupplier {
        fun getAsBoolean(): Boolean
    }

    fun isPaired(c: Context?): Boolean {
        return c != null && c.getSharedPreferences("adb_state", Context.MODE_PRIVATE).getBoolean("paired", false)
    }

    private fun setPaired(c: Context?, `val`: Boolean) {
        if (c == null) return
        c.getSharedPreferences("adb_state", Context.MODE_PRIVATE).edit().putBoolean("paired", `val`).apply()
    }

    fun getAdbMode(c: Context?): Int {
        if (c == null) return ADB_MODE_SECURE_CLOSE
        return c.getSharedPreferences("adb_state", Context.MODE_PRIVATE)
            .getInt("adb_mode", ADB_MODE_SECURE_CLOSE)
    }

    fun getAdbModeLabel(c: Context): String {
        if (getAdbMode(c) == ADB_MODE_PERSISTENT) {
            return I18n.s(
                c,
                "Persistent ADB Mode (Keep port 5555 open)",
                "Kalıcı ADB Modu (Port 5555 açık kalır)"
            )
        }
        return I18n.s(
            c,
            "Secure Mode — WRITE_SECURE_SETTINGS & Close ADB (Recommended)",
            "Güvenli Mod — WRITE_SECURE_SETTINGS ve ADB Kapat (Önerilen)"
        )
    }

    fun setAdbMode(c: Context?, mode: Int) {
        if (c == null) return
        c.getSharedPreferences("adb_state", Context.MODE_PRIVATE)
            .edit()
            .putInt("adb_mode", mode)
            .apply()
        if (mode == ADB_MODE_SECURE_CLOSE) {
            portReachable = false
            volWatchConnected = false
        }
        if (PowerService.instance != null) {
            PowerService.instance!!.syncVolumeHoldFix()
        }
    }

    fun isIntentionalRevokeActive(c: Context?): Boolean {
        if (c == null) return false
        return c.getSharedPreferences("adb_state", Context.MODE_PRIVATE)
            .getBoolean("intentional_revoke", false)
    }

    fun setIntentionalRevokeActive(c: Context?, `val`: Boolean) {
        if (c == null) return
        c.getSharedPreferences("adb_state", Context.MODE_PRIVATE)
            .edit()
            .putBoolean("intentional_revoke", `val`)
            .apply()
    }

    fun hasWriteSecureSettings(c: Context?): Boolean {
        if (c == null) return false
        try {
            return (c.checkSelfPermission(android.Manifest.permission.WRITE_SECURE_SETTINGS) == android.content.pm.PackageManager.PERMISSION_GRANTED)
        } catch (t: Throwable) {
            return false
        }
    }

    /**
     * Keep Alive is ON by default since v2.0.7 (works with Secure Mode via WRITE_SECURE_SETTINGS
     * without touching ADB, or via Local ADB when Persistent ADB Mode is selected).
     */
    fun isKeepAliveEnabled(c: Context?): Boolean {
        if (c == null) return true
        val sp = c.getSharedPreferences("adb_state", Context.MODE_PRIVATE)
        if (!sp.getBoolean("keep_alive_v207_default_on", false)) {
            sp.edit()
                .putBoolean("keep_alive_v207_default_on", true)
                .putBoolean("keep_alive", true)
                .apply()
        }
        return sp.getBoolean("keep_alive", true)
    }

    fun shouldAutoRepairAccessibility(c: Context?): Boolean {
        if (c == null || isIntentionalRevokeActive(c)) return false
        return isKeepAliveEnabled(c) && !OptimizerAccess.managed(c)
    }

    fun setKeepAliveEnabled(c: Context?, enabled: Boolean) {
        if (c == null) return
        c.getSharedPreferences("adb_state", Context.MODE_PRIVATE)
            .edit()
            .putBoolean("keep_alive_v207_default_on", true)
            .putBoolean("keep_alive", enabled)
            .apply()
        if (enabled) {
            setIntentionalRevokeActive(c, false)
            ensureKeepAliveWatchdog(c)
            checkAndRepairPermissionsIfNeeded(c, true)
        } else {
            KEEP_ALIVE_HANDLER.removeCallbacks(KEEP_ALIVE_TICK)
            keepAliveWatchdogScheduled = false
        }
    }

    fun ensureKeepAliveWatchdog(c: Context?) {
        if (c == null) return
        keepAliveAppCtx = c.getApplicationContext()
        registerAccessibilityObserverIfNeeded(keepAliveAppCtx)
        if (!shouldAutoRepairAccessibility(keepAliveAppCtx)) return
        if (!keepAliveWatchdogScheduled) {
            keepAliveWatchdogScheduled = true
            KEEP_ALIVE_HANDLER.removeCallbacks(KEEP_ALIVE_TICK)
            KEEP_ALIVE_HANDLER.postDelayed(KEEP_ALIVE_TICK, 3_000L)
        }
    }

    private fun registerAccessibilityObserverIfNeeded(appCtx: Context?) {
        if (appCtx == null || accSettingsObserver != null) return
        try {
            accSettingsObserver = object : android.database.ContentObserver(KEEP_ALIVE_HANDLER) {
                public override fun onChange(selfChange: Boolean) {
                    if (keepAliveAppCtx == null || !shouldAutoRepairAccessibility(keepAliveAppCtx)) return
                    if ((!ButtonMapper.isServiceEnabled(keepAliveAppCtx!!) || hasConflictingAccessibilityService(keepAliveAppCtx))) {
                        KEEP_ALIVE_HANDLER.postDelayed({
                            if (keepAliveAppCtx != null && shouldAutoRepairAccessibility(keepAliveAppCtx)) {
                                checkAndRepairPermissionsIfNeeded(keepAliveAppCtx, true)
                            }
                        }, 900L)
                    }
                }
            }
            val cr = appCtx.getContentResolver()
            cr.registerContentObserver(
                Settings.Secure.getUriFor(Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES),
                false,
                accSettingsObserver!!
            )
            cr.registerContentObserver(
                Settings.Secure.getUriFor(Settings.Secure.ACCESSIBILITY_ENABLED),
                false,
                accSettingsObserver!!
            )
        } catch (ignored: Throwable) {}
    }

    fun scheduleKeepAliveRepair(c: Context?, delayMs: Long) {
        if (c == null) return
        val appCtx = c.getApplicationContext()
        keepAliveAppCtx = appCtx
        registerAccessibilityObserverIfNeeded(appCtx)
        if (!shouldAutoRepairAccessibility(appCtx)) return
        KEEP_ALIVE_HANDLER.postDelayed(
            { checkAndRepairPermissionsIfNeeded(appCtx, true) },
            Math.max(1_000L, delayMs)
        )
    }

    /**
     * Checks whether a known conflicting firmware AccessibilityService (such as Wanbo's
     * {@code com.sdt.projector.observer/com.sdt.hdmi.MyAccessibilityService}, which swallows all
     * D-Pad, OK, and Back key events in its {@code onKeyEvent}) is currently enabled alongside ours.
     */
    fun hasConflictingAccessibilityService(c: Context?): Boolean {
        if (c == null) return false
        try {
            val existingAcc = Settings.Secure.getString(
                c.getContentResolver(),
                Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES
            )
            if ((existingAcc != null && ((existingAcc.contains("com.sdt.hdmi.MyAccessibilityService") || existingAcc.contains("com.sdt.projector.observer"))))) {
                return true
            }
        } catch (ignored: Throwable) {}

        return false
    }

    fun buildCleanAccessibilityServicesList(c: Context?, existingAcc: String?): String {
        val pkg = c!!.getPackageName()
        val ourAcc = pkg + "/" + pkg + ".PowerService"
        val ourShort = pkg + "/.PowerService"
        val sb = StringBuilder()
        if (existingAcc != null && !existingAcc.trim({ it <= ' ' }).isEmpty() && !"null".equals(existingAcc.trim({ it <= ' ' }), ignoreCase = true)) {
            for (part in existingAcc.split((":").toRegex()).dropLastWhile({ it.isEmpty() }).toTypedArray()) {
                val trimmed = if (part == null) "" else part.trim({ it <= ' ' })
                if (trimmed.isEmpty() || "null".equals(trimmed, ignoreCase = true)) continue
                if (trimmed == ourAcc || trimmed == ourShort) continue
                if (sb.length > 0) sb.append(':')
                sb.append(trimmed)
            }
        }
        if (sb.length > 0) sb.append(':')
        sb.append(ourAcc)
        return sb.toString()
    }

    /**
     * Restores the Accessibility Service (and Notification Listener if supported) directly in-process
     * using WRITE_SECURE_SETTINGS (ServiceRepair / GuardKeep style), without needing ADB or port 5555!
     */
    fun repairPermissionsViaSecureSettings(c: Context?): Boolean {
        if (c == null || isIntentionalRevokeActive(c) || !hasWriteSecureSettings(c) || OptimizerAccess.managed(c)) return false
        try {
            val cr = c.getContentResolver()
            val existingAcc = Settings.Secure.getString(cr, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES)
            val newAcc = buildCleanAccessibilityServicesList(c, existingAcc)
            Settings.Secure.putString(cr, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES, newAcc)
            Settings.Secure.putInt(cr, Settings.Secure.ACCESSIBILITY_ENABLED, 1)

            // Also restore NotificationListener in-process (even on low-RAM TVs where ro.config.low_ram=true,
            // setting enabled_notification_listeners allows MediaSessionManager.getActiveSessions to work!)
            try {
                if (!MediaWatchService.granted(c)) {
                    val pkg = c.getPackageName()
                    val ourNotif = pkg + "/" + pkg + ".MediaWatchService"
                    val curNotif = Settings.Secure.getString(cr, "enabled_notification_listeners")
                    if (curNotif == null || curNotif.trim({ it <= ' ' }).isEmpty() || "null".equals(curNotif.trim({ it <= ' ' }), ignoreCase = true)) {
                        Settings.Secure.putString(cr, "enabled_notification_listeners", ourNotif)
                    } else if (!curNotif.contains(ourNotif)) {
                        Settings.Secure.putString(cr, "enabled_notification_listeners", curNotif + ":" + ourNotif)
                    }
                }
                // Do not reschedule the permission check forever if Android rejects the listener.
                if (MediaWatchService.granted(c)) MediaWatchService.ensureSessionTracking(c)
            } catch (ignored: Throwable) {}

            return true
        } catch (t: Throwable) {
            return false
        }
    }

    /**
     * Lightweight, zero-allocation permission status check for background Keep Alive / ServiceRepair.
     */
    fun needsPermissionRepair(c: Context?): Boolean {
        if (c == null || isIntentionalRevokeActive(c)) return false
        if (!ButtonMapper.isServiceEnabled(c)) {
            return true
        }
        return false
    }

    fun checkAndRepairPermissionsIfNeeded(c: Context?, forceNow: Boolean) {
        if (c == null) return
        val appCtx = c.getApplicationContext()
        if (isIntentionalRevokeActive(appCtx) || OptimizerAccess.managed(appCtx)) return
        if (!forceNow && !shouldAutoRepairAccessibility(appCtx)) return
        if (!needsPermissionRepair(appCtx)) {
            return
        }
        // 1. First try in-process ServiceRepair via WRITE_SECURE_SETTINGS (instant, no network ADB needed!)
        if (hasWriteSecureSettings(appCtx)) {
            if (repairPermissionsViaSecureSettings(appCtx)) {
                return
            }
        }
        // 2. If Secure Mode is selected, never connect to ADB port 5555 in the background even if ADB is enabled on the TV
        if (getAdbMode(appCtx) == ADB_MODE_SECURE_CLOSE) {
            return
        }
        // 3. Fallback to Local ADB in Persistent ADB Mode only if Keep Alive (or forceNow) is active
        if (!forceNow && !isKeepAliveEnabled(appCtx)) return
        if (repairInProgress) return
        val now = android.os.SystemClock.uptimeMillis()
        if (!forceNow && lastRepairAttemptMs > 0L && (now - lastRepairAttemptMs) < REPAIR_COOLDOWN_MS) {
            return
        }
        repairInProgress = true
        lastRepairAttemptMs = now
        repairAccessibilityOnly(appCtx, { success, msg -> repairInProgress = false })
    }

    private fun repairAccessibilityOnly(c: Context, cb: Callback?) {
        if (hasWriteSecureSettings(c) && repairPermissionsViaSecureSettings(c)) {
            if (cb != null) cb.onResult(true, "SECURE_SETTINGS")
            return
        }
        Thread({
            val pkg = c.getPackageName()
            var existingAcc = ""
            try {
                existingAcc = Settings.Secure.getString(c.getContentResolver(), "enabled_accessibility_services")
            } catch (ignored: Exception) {}

            val newAcc = buildCleanAccessibilityServicesList(c, existingAcc)
            val script = (
                "pm grant " + pkg + " android.permission.WRITE_SECURE_SETTINGS 2>/dev/null; " +
                    "appops set " + pkg + " ACCESS_RESTRICTED_SETTINGS allow 2>/dev/null; " +
                    "settings put secure enabled_accessibility_services '" + newAcc + "'; " +
                    "settings put secure accessibility_enabled 1"
                )
            val hosts = arrayOf("127.0.0.1", localLanIp())
            for (h in hosts) {
                if (h == null || h.isEmpty()) continue
                if (!isPortOpen(h, 5555, 600)) continue
                try {
                    runShellCommand(c, h, 5555, script)
                    portReachable = true
                    setPaired(c, true)
                    if (cb != null) cb.onResult(true, null)
                    return@Thread
                } catch (ignored: Exception) {}
            }
            if (cb != null) cb.onResult(false, "PORT_CLOSED")
        }, "local-adb-acc").start()
    }

    /**
     * Streams `getevent -l` over a persistent LocalAdb shell session to detect hardware/IR/BT
     * KEY_VOLUMEUP / KEY_VOLUMEDOWN press, release, and repeat states in real time.
     * Required on Android TV because PhoneWindowManager intercepts volume keys before AccessibilityService.onKeyEvent,
     * while AccessibilityService key filtering disables Android's default volume repeat in InputDispatcher.
     */
    fun watchVolumeKeys(c: Context, listener: VolumeKeyListener, shouldRun: BooleanSupplier) {
        while (shouldRun.getAsBoolean()) {
            var connectedOnce = false
            val hosts = arrayOf("127.0.0.1", localLanIp())
            for (host in hosts) {
                if (!shouldRun.getAsBoolean()) break
                if (host == null || host.isEmpty()) continue
                if (!isPortOpen(host, 5555, 600)) continue
                try {
                    val kp = getOrCreateKeyPair(c)
                    Socket().use({ s ->
                        s.connect(InetSocketAddress(host, 5555), 1500)
                        s.setSoTimeout(0)
                        s.setTcpNoDelay(true)
                        val `in` = DataInputStream(s.getInputStream())
                        val out = s.getOutputStream()

                        val banner = "host::tvoshome\u0000".toByteArray(StandardCharsets.UTF_8)
                        sendPacket(out, A_CNXN, A_VERSION, MAX_PAYLOAD, banner)

                        var msg = readPacket(`in`)
                        if (msg.command == A_AUTH && msg.arg0 == ADB_AUTH_TOKEN) {
                            val sig = signToken(kp!!.getPrivate() as RSAPrivateKey, msg.data)
                            sendPacket(out, A_AUTH, ADB_AUTH_SIGNATURE, 0, sig)
                            msg = readPacket(`in`)
                            if (msg.command == A_AUTH) {
                                val pubKey = encodeAndroidRsaPublicKey(kp.getPublic() as RSAPublicKey)
                                sendPacket(out, A_AUTH, ADB_AUTH_RSAPUBLICKEY, 0, pubKey)
                                msg = readPacket(`in`)
                            }
                        }
                        if (msg.command != A_CNXN) {
                            return@use
                        }
                        portReachable = true
                        setPaired(c, true)
                        connectedOnce = true

                        val localId = 77
                        val openPayload = "shell:getevent -l 2>/dev/null\u0000".toByteArray(StandardCharsets.UTF_8)
                        sendPacket(out, A_OPEN, localId, 0, openPayload)
                        volWatchConnected = true

                        val stream = VolumeStream()
                        while (shouldRun.getAsBoolean() && stream.read(`in`, out, localId, listener)) {
                            // One complete packet was consumed.
                        }
                    })
                    if (connectedOnce) break
                } catch (ignored: Exception) {} finally
                {
                    volWatchConnected = false
                    listener.onVolumeKey(0, false, false)
                }
            }
            if (!shouldRun.getAsBoolean()) break
            try {
                Thread.sleep(if (connectedOnce) 2000L else 5000L)
            } catch (ie: InterruptedException) {
                break
            }
        }
    }

    fun hasDumpPermission(c: Context?): Boolean {
        if (c == null) return false
        try {
            return (c.checkSelfPermission(android.Manifest.permission.DUMP) == android.content.pm.PackageManager.PERMISSION_GRANTED)
        } catch (t: Throwable) {
            return false
        }
    }

    fun hasVolumeLongPressPermission(c: Context?): Boolean {
        if (c == null) return false
        try {
            return (c.checkSelfPermission("android.permission.SET_VOLUME_KEY_LONG_PRESS_LISTENER") == android.content.pm.PackageManager.PERMISSION_GRANTED)
        } catch (t: Throwable) {
            return false
        }
    }

    fun grantVolumeLongPressPermissionIfNeeded(c: Context?, onGranted: Runnable?) {
        if (c == null || OptimizerAccess.managed(c)) return
        if (hasDumpPermission(c) && hasVolumeLongPressPermission(c)) {
            if (onGranted != null) onGranted.run()
            return
        }
        if (getAdbMode(c) == ADB_MODE_SECURE_CLOSE) {
            return
        }
        Thread({
            val pkg = c.getPackageName()
            val script = (
                "pm grant " + pkg + " android.permission.WRITE_SECURE_SETTINGS 2>/dev/null; " +
                    "pm grant " + pkg + " android.permission.DUMP 2>/dev/null; " +
                    "pm grant " + pkg + " android.permission.SET_VOLUME_KEY_LONG_PRESS_LISTENER 2>/dev/null; " +
                    "pm grant " + pkg + " android.permission.READ_TV_LISTINGS 2>/dev/null; " +
                    "appops set " + pkg + " READ_TV_LISTINGS allow 2>/dev/null"
                )
            val hosts = arrayOf("127.0.0.1", localLanIp())
            for (h in hosts) {
                if (h == null || h.isEmpty()) continue
                if (!isPortOpen(h, 5555, 500)) continue
                try {
                    runShellCommand(c, h, 5555, script)
                    break
                } catch (ignored: Exception) {}
            }
            if ((hasDumpPermission(c) || hasVolumeLongPressPermission(c)) && onGranted != null) {
                KEEP_ALIVE_HANDLER.post(onGranted)
            }
        }, "local-adb-volperm").start()
    }

    fun probePortAsync(c: Context?, onDone: Runnable?) {
        if (c != null && getAdbMode(c) == ADB_MODE_SECURE_CLOSE) {
            portReachable = false
            if (onDone != null) onDone.run()
            return
        }
        Thread({
            val hosts = arrayOf("127.0.0.1", localLanIp())
            var open = false
            for (h in hosts) {
                if (h == null || h.isEmpty()) continue
                if (isPortOpen(h, 5555, 500)) {
                    open = true
                    break
                }
            }
            portReachable = (c == null || getAdbMode(c) == ADB_MODE_PERSISTENT) && open
            if (onDone != null) onDone.run()
        }, "adb-probe").start()
    }

    fun getStatusLabel(c: Context): String {
        val secureGranted = hasWriteSecureSettings(c)
        if (getAdbMode(c) == ADB_MODE_SECURE_CLOSE) {
            if (secureGranted) {
                return I18n.s(c, "Secure Mode Active (ADB Not Used · Self-Repair Ready)", "Güvenli Mod Aktif (ADB Kullanılmıyor · Otomatik Onarım Hazır)")
            }
            return I18n.s(c, "Secure Mode (Needs One-Time Pair to Grant Permissions)", "Güvenli Mod (İzinler İçin Tek Seferlik Eşleştirme Gerekli)")
        }
        val adbOn = isAdbSettingEnabled(c)
        val paired = isPaired(c)
        if (portReachable && paired) {
            return I18n.s(c, "Connected & Paired (Port 5555 Open)", "Bağlı ve Eşleşti (Port 5555 Açık)")
        }
        if (portReachable) {
            return I18n.s(c, "Port 5555 Open · Ready to Pair", "Port 5555 Açık · Eşleşmeye Hazır")
        }
        if (adbOn && paired) {
            return I18n.s(c, "Paired · ADB Enabled", "Eşleşti · ADB Açık")
        }
        if (adbOn) {
            return I18n.s(c, "ADB Enabled · Not Paired", "ADB Açık · Eşleşmedi")
        }
        return I18n.s(c, "Disconnected (ADB Off)", "Bağlı Değil (ADB Kapalı)")
    }

    fun isAdbSettingEnabled(c: Context?): Boolean {
        try {
            if (Settings.Global.getInt(c!!.getContentResolver(), Settings.Global.ADB_ENABLED, 0) == 1) {
                return true
            }
        } catch (ignored: Exception) {}

        return false
    }

    fun isPortOpen(host: String?, port: Int, timeoutMs: Int): Boolean {
        try {
            Socket().use({ s ->
                s.connect(InetSocketAddress(host, port), timeoutMs)
                return true
            })
        } catch (e: Exception) {
            return false
        }
    }

    private fun localLanIp(): String? {
        try {
            for (ni in java.util.Collections.list<java.net.NetworkInterface>(java.net.NetworkInterface.getNetworkInterfaces())) {
                if (!ni.isUp() || ni.isLoopback()) continue
                for (a in java.util.Collections.list<java.net.InetAddress>(ni.getInetAddresses())) {
                    if (a is java.net.Inet4Address && !a.isLoopbackAddress()) {
                        return a.getHostAddress()
                    }
                }
            }
        } catch (ignored: Exception) {}

        return null
    }

    /**
     * Closes ADB on port 5555 after granting WRITE_SECURE_SETTINGS, DUMP,
     * and SET_VOLUME_KEY_LONG_PRESS_LISTENER, switches to Secure Mode, and verifies port 5555 is closed.
     */
    fun closeAdbPort(c: Context?, cb: Callback?) {
        if (c != null) {
            setAdbMode(c, ADB_MODE_SECURE_CLOSE)
        }
        Thread({
            val pkg = c!!.getPackageName()
            val script = (
                "pm grant " + pkg + " android.permission.WRITE_SECURE_SETTINGS 2>/dev/null; " +
                    "pm grant " + pkg + " android.permission.DUMP 2>/dev/null; " +
                    "pm grant " + pkg + " android.permission.SET_VOLUME_KEY_LONG_PRESS_LISTENER 2>/dev/null; " +
                    "pm grant " + pkg + " android.permission.READ_TV_LISTINGS 2>/dev/null; " +
                    "appops set " + pkg + " READ_TV_LISTINGS allow 2>/dev/null; " +
                    "settings put global adb_enabled 0 2>/dev/null"
                )
            val hosts = arrayOf("127.0.0.1", localLanIp())
            for (h in hosts) {
                if (h == null || h.isEmpty()) continue
                if (!isPortOpen(h, 5555, 600)) continue
                try {
                    runShellCommand(c, h, 5555, script)
                    break
                } catch (ignored: Exception) {}
            }
            if (hasWriteSecureSettings(c)) {
                try {
                    val cr = c.getContentResolver()
                    Settings.Global.putInt(cr, Settings.Global.ADB_ENABLED, 0)
                } catch (ignored: Throwable) {}
            }
            try {
                Thread.sleep(500L)
            } catch (ignored: InterruptedException) {}

            var stillOpen = isPortOpen("127.0.0.1", 5555, 350)
            val lan = localLanIp()
            if (!stillOpen && lan != null && !lan.isEmpty()) {
                stillOpen = isPortOpen(lan, 5555, 350)
            }
            portReachable = stillOpen
            if (PowerService.instance != null) {
                PowerService.instance!!.syncVolumeHoldFix()
            }
            if (cb != null) {
                cb.onResult(!stillOpen, if (stillOpen) "PORT_STILL_OPEN" else "CLOSED")
            }
        }, "local-adb-close").start()
    }

    /**
     * Turns USB Debugging (ADB) back ON when WRITE_SECURE_SETTINGS is granted (without enabling Wireless Debugging).
     * If WRITE_SECURE_SETTINGS is not granted, invokes cb.onResult(false, "NO_PERMISSION")
     * so the caller can open Developer Options.
     */
    fun enableAdbPort(c: Context?, cb: Callback?) {
        if (c == null) {
            if (cb != null) cb.onResult(false, "NO_CONTEXT")
            return
        }
        Thread({
            var enabledSetting = false
            if (hasWriteSecureSettings(c)) {
                try {
                    val cr = c.getContentResolver()
                    Settings.Global.putInt(cr, Settings.Global.ADB_ENABLED, 1)
                    enabledSetting = true
                } catch (ignored: Throwable) {}
            }
            if (!enabledSetting && !isAdbSettingEnabled(c) && !isPortOpen("127.0.0.1", 5555, 350)) {
                if (cb != null) cb.onResult(false, "NO_PERMISSION")
                return@Thread
            }
            try {
                Thread.sleep(550L)
            } catch (ignored: InterruptedException) {}

            var open = isPortOpen("127.0.0.1", 5555, 450)
            if (!open) {
                val lan = localLanIp()
                if (lan != null && !lan.isEmpty()) {
                    open = isPortOpen(lan, 5555, 450)
                }
            }
            portReachable = open
            if (PowerService.instance != null) {
                PowerService.instance!!.syncVolumeHoldFix()
            }
            if (cb != null) {
                cb.onResult(true, if (open) "PORT_OPEN" else "ADB_ENABLED")
            }
        }, "local-adb-enable").start()
    }

    fun grantAllPermissions(c: Context?, cb: Callback?) {
        grantAllPermissions(c, c != null && getAdbMode(c) == ADB_MODE_SECURE_CLOSE, cb)
    }

    fun grantAllPermissions(c: Context?, closeAdbAfter: Boolean, cb: Callback?) {
        if (c == null) {
            if (cb != null) cb.onResult(false, "NO_CONTEXT")
            return
        }
        if (android.os.Process.myUserHandle().hashCode()!=0) {
            cb?.onResult(false, "USE_SYSTEM_SETTINGS")
            return
        }
        setIntentionalRevokeActive(c, false)
        // If Secure Mode is active and WRITE_SECURE_SETTINGS + DUMP are already granted, repair in-process without touching ADB!
        if ((
            getAdbMode(c) == ADB_MODE_SECURE_CLOSE &&
                hasWriteSecureSettings(c) &&
                hasDumpPermission(c) &&
                MediaWatchService.granted(c) &&
                repairPermissionsViaSecureSettings(c)
            )
        ) {
            portReachable = false
            ensureKeepAliveWatchdog(c)
            if (PowerService.instance != null) {
                PowerService.instance!!.syncVolumeHoldFix()
            }
            if (cb != null) cb.onResult(true, "SECURE_SETTINGS")
            return
        }
        Thread({
            val pkg = c.getPackageName()
            val cmds = ArrayList<String>()

            // 0. Grant WRITE_SECURE_SETTINGS, DUMP, SET_VOLUME_KEY_LONG_PRESS_LISTENER, and READ_TV_LISTINGS
            cmds.add("pm grant " + pkg + " android.permission.WRITE_SECURE_SETTINGS 2>/dev/null")
            cmds.add("pm grant " + pkg + " android.permission.DUMP 2>/dev/null")
            cmds.add("pm grant " + pkg + " android.permission.SET_VOLUME_KEY_LONG_PRESS_LISTENER 2>/dev/null")
            cmds.add("pm grant " + pkg + " android.permission.READ_TV_LISTINGS 2>/dev/null")
            cmds.add("appops set " + pkg + " READ_TV_LISTINGS allow 2>/dev/null")

            // 1. Runtime Location permissions (only if not already granted)
            try {
                if ((c.checkSelfPermission(android.Manifest.permission.ACCESS_FINE_LOCATION) != android.content.pm.PackageManager.PERMISSION_GRANTED)) {
                    cmds.add("pm grant " + pkg + " android.permission.ACCESS_FINE_LOCATION 2>/dev/null")
                    cmds.add("pm grant " + pkg + " android.permission.ACCESS_COARSE_LOCATION 2>/dev/null")
                }
            } catch (ignored: Throwable) {}

            // 2. Storage permissions (only if not already granted — avoids Android 11/12 StorageManagerService killUid loop!)
            try {
                if (android.os.Build.VERSION.SDK_INT >= 30) {
                    if (!android.os.Environment.isExternalStorageManager()) {
                        cmds.add("appops set " + pkg + " MANAGE_EXTERNAL_STORAGE allow 2>/dev/null")
                    }
                } else {
                    if ((c.checkSelfPermission(android.Manifest.permission.READ_EXTERNAL_STORAGE) != android.content.pm.PackageManager.PERMISSION_GRANTED)) {
                        cmds.add("pm grant " + pkg + " android.permission.READ_EXTERNAL_STORAGE 2>/dev/null")
                        cmds.add("pm grant " + pkg + " android.permission.WRITE_EXTERNAL_STORAGE 2>/dev/null")
                    }
                }
            } catch (ignored: Throwable) {}

            cmds.add("appops set " + pkg + " GET_USAGE_STATS allow 2>/dev/null")
            cmds.add("appops set " + pkg + " ACCESS_RESTRICTED_SETTINGS allow 2>/dev/null")

            // 3. Notification Listener & MediaSession access (both cmd notification allow_listener and
            // enabled_notification_listeners setting, so low-RAM Android TVs also allow MediaSessionManager!)
            cmds.add("pm grant " + pkg + " android.permission.MEDIA_CONTENT_CONTROL 2>/dev/null")
            if (!MediaWatchService.granted(c)) {
                cmds.add("cmd notification allow_listener " + pkg + "/" + pkg + ".MediaWatchService 2>/dev/null")
                val ourNotif = pkg + "/" + pkg + ".MediaWatchService"
                var curNotif: String? = ""
                try {
                    curNotif = Settings.Secure.getString(c.getContentResolver(), "enabled_notification_listeners")
                } catch (ignored: Throwable) {}

                val newNotif = if ((curNotif == null || curNotif.trim({ it <= ' ' }).isEmpty() || "null".equals(curNotif.trim({ it <= ' ' }), ignoreCase = true)))
                    ourNotif
                else
                    (if (curNotif.contains(ourNotif)) curNotif else (curNotif + ":" + ourNotif))
                cmds.add("settings put secure enabled_notification_listeners '" + newNotif + "'")
            }

            // 4. Accessibility Service (never toggle accessibility_enabled 0, only update if needed)
            var existingAcc = ""
            try {
                existingAcc = Settings.Secure.getString(c.getContentResolver(), "enabled_accessibility_services")
            } catch (ignored: Exception) {}

            val newAcc = buildCleanAccessibilityServicesList(c, existingAcc)
            cmds.add("settings put secure enabled_accessibility_services '" + newAcc + "'")
            cmds.add("settings put secure accessibility_enabled 1")

            // Home is chosen separately on the next screen.
            if (closeAdbAfter) {
                cmds.add("settings put global adb_enabled 0 2>/dev/null")
            }

            val hosts = arrayOf("127.0.0.1", localLanIp())
            var lastErr: Exception? = null
            for (h in hosts) {
                if (h == null || h.isEmpty()) continue
                if (!isPortOpen(h, 5555, 800)) continue
                try {
                    runShellCommandsOnHost(c, h, 5555, cmds, null)
                    setPaired(c, true)
                    repairPermissionsViaSecureSettings(c)
                    ensureKeepAliveWatchdog(c)
                    if (closeAdbAfter || getAdbMode(c) == ADB_MODE_SECURE_CLOSE) {
                        try {
                            Thread.sleep(350L)
                        } catch (ignored: InterruptedException) {}

                        portReachable = false
                    } else {
                        portReachable = true
                    }
                    if (PowerService.instance != null) {
                        PowerService.instance!!.syncVolumeHoldFix()
                    }
                    if (cb != null) cb.onResult(true, if (closeAdbAfter) "CLOSED_ADB" else null)
                    return@Thread
                } catch (e: Exception) {
                    lastErr = e
                }
            }

            // If ADB port is already closed, check if WRITE_SECURE_SETTINGS is already granted!
            if (hasWriteSecureSettings(c) && repairPermissionsViaSecureSettings(c)) {
                ensureKeepAliveWatchdog(c)
                if (cb != null) cb.onResult(true, "SECURE_SETTINGS")
                return@Thread
            }

            if (cb != null) {
                if (lastErr != null) {
                    cb.onResult(false, lastErr.message)
                } else {
                    cb.onResult(false, "PORT_CLOSED")
                }
            }
        }, "local-adb").start()
    }

    fun setDefaultHomeViaAdb(c: Context, cb: Callback?) {
        Thread({
            val success=runCatching {
                OptimizerDevice(c,true).use { target ->
                    target.requestHome()
                }
            }.getOrDefault(false)
            cb?.onResult(success, if(success) null else "USE_SYSTEM_HOME")
        }, "local-adb-home").start()
    }

    /**
     * Revokes Device Admin, Accessibility, Notification Listener, and Default Home cleanly
     * so the user can uninstall the app on any TV without crashing the app process or locking out ADB on Android 9.
     *
     * IMPORTANT (Android 9 fix):
     * - Never run `pm revoke` on runtime permissions of our own live UID process (Android 9 PackageManagerService
     *   immediately calls `killUid("permissions revoked")`, crashing the app to the home screen and wedging the open ADB socket).
     * - Never call `PowerService.instance.disableSelf()` while ADB is running (on Android 9 it can lock out re-enabling).
     * - Instead, update `enabled_accessibility_services` cleanly via `WRITE_SECURE_SETTINGS` or `settings put secure`.
     */
    fun revokeAllPermissions(c: Context?, cb: Callback?) {
        if (c == null) {
            if (cb != null) cb.onResult(false, "NO_CONTEXT")
            return
        }
        val appCtx = c.getApplicationContext()
        // 1. Mark intentional revoke and disable Keep Alive so auto-repair does not re-enable Accessibility
        setIntentionalRevokeActive(appCtx, true)
        setKeepAliveEnabled(appCtx, false)

        // 2. Clear the preferred Home activity.
        try {
            appCtx.getPackageManager().clearPackagePreferredActivities(appCtx.getPackageName())
        } catch (ignored: Throwable) {}

        val pkg = appCtx.getPackageName()
        var existingAcc: String? = ""
        try {
            existingAcc = Settings.Secure.getString(appCtx.getContentResolver(), Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES)
        } catch (ignored: Exception) {}

        val ourAcc = pkg + "/" + pkg + ".PowerService"
        val ourShort = pkg + "/.PowerService"
        val cleanAcc = StringBuilder()
        if (existingAcc != null && !existingAcc.trim({ it <= ' ' }).isEmpty() && !"null".equals(existingAcc.trim({ it <= ' ' }), ignoreCase = true)) {
            for (part in existingAcc.split((":").toRegex()).dropLastWhile({ it.isEmpty() }).toTypedArray()) {
                val trimmed = if (part == null) "" else part.trim({ it <= ' ' })
                if ((
                    trimmed.isEmpty() || "null".equals(trimmed, ignoreCase = true) ||
                        trimmed == ourAcc || trimmed == ourShort
                    )
                ) {
                    continue
                }
                if (cleanAcc.length > 0) cleanAcc.append(':')
                cleanAcc.append(trimmed)
            }
        }
        val cleanAccStr = cleanAcc.toString()

        // 3. If WRITE_SECURE_SETTINGS is granted, cleanly remove our Accessibility & Notification Listener in-process
        var updatedInProcess = false
        if (hasWriteSecureSettings(appCtx)) {
            try {
                val cr = appCtx.getContentResolver()
                Settings.Secure.putString(cr, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES, cleanAccStr)
                if (cleanAccStr.isEmpty()) {
                    Settings.Secure.putInt(cr, Settings.Secure.ACCESSIBILITY_ENABLED, 0)
                }
                val ourNotif = pkg + "/" + pkg + ".MediaWatchService"
                val curNotif = Settings.Secure.getString(cr, "enabled_notification_listeners")
                if (curNotif != null && curNotif.contains(ourNotif)) {
                    val cleanNotif = StringBuilder()
                    for (p in curNotif.split((":").toRegex()).dropLastWhile({ it.isEmpty() }).toTypedArray()) {
                        val t = if (p == null) "" else p.trim({ it <= ' ' })
                        if (t.isEmpty() || t == ourNotif) continue
                        if (cleanNotif.length > 0) cleanNotif.append(':')
                        cleanNotif.append(t)
                    }
                    Settings.Secure.putString(cr, "enabled_notification_listeners", cleanNotif.toString())
                }
                updatedInProcess = true
            } catch (ignored: Throwable) {}
        }

        val localUpdated = updatedInProcess
        // 4. Also run non-destructive ADB cleanup commands if port 5555 is open (NO `pm revoke` so Android 9 never kills the app!)
        Thread({
            val cmds = ArrayList<String>()
            cmds.add("settings put secure enabled_accessibility_services '" + cleanAccStr + "'")
            if (cleanAccStr.isEmpty()) {
                cmds.add("settings put secure accessibility_enabled 0")
            }
            cmds.add("cmd notification disallow_listener " + pkg + "/" + pkg + ".MediaWatchService 2>/dev/null")
            cmds.add("cmd role remove-role-holder --user 0 android.app.role.HOME " + pkg + " 2>/dev/null")
            cmds.add("cmd package clear-package-preferred-activities " + pkg + " 2>/dev/null")

            val hosts = arrayOf("127.0.0.1", localLanIp())
            var adbRan = false
            for (h in hosts) {
                if (h == null || h.isEmpty()) continue
                if (!isPortOpen(h, 5555, 600)) continue
                try {
                    runShellCommandsOnHost(appCtx, h, 5555, cmds, null)
                    adbRan = true
                    break
                } catch (ignored: Exception) {}
            }
            if (cb != null) cb.onResult(true, if ((adbRan || localUpdated)) "ADB_AND_LOCAL" else "LOCAL_ONLY")
        }, "local-adb-revoke").start()
    }

    fun forceStopPackagesAsync(c: Context?, pkgs: List<String>?) {
        if (c == null || getAdbMode(c) == ADB_MODE_SECURE_CLOSE || pkgs == null || pkgs.isEmpty() || !isPaired(c)) return
        Thread({
            val sb = StringBuilder()
            for (p in pkgs) {
                if (p == null || p.isEmpty() || p == c.getPackageName()) continue
                if (sb.length > 0) sb.append("; ")
                sb.append("am force-stop ").append(p)
            }
            if (sb.length == 0) return@Thread
            val hosts = arrayOf("127.0.0.1", localLanIp())
            for (h in hosts) {
                if (h == null || h.isEmpty()) continue
                if (!isPortOpen(h, 5555, 400)) continue
                try {
                    runShellCommand(c, h, 5555, sb.toString())
                    return@Thread
                } catch (ignored: Exception) {}
            }
        }, "local-adb-forcestop").start()
    }

    fun startActivityViaAdbAsync(c: Context?, pkg: String?, cls: String?): Boolean {
        if (c == null || getAdbMode(c) == ADB_MODE_SECURE_CLOSE || pkg == null || pkg.isEmpty() || !isPaired(c)) return false
        Thread({
            val cmd = if ((cls != null && !cls.isEmpty()))
                ("am start -n " + pkg + "/" + cls)
            else
                ("monkey -p " + pkg + " -c android.intent.category.LAUNCHER 1")
            val hosts = arrayOf("127.0.0.1", localLanIp())
            for (h in hosts) {
                if (h == null || h.isEmpty()) continue
                if (!isPortOpen(h, 5555, 400)) continue
                try {
                    runShellCommand(c, h, 5555, cmd)
                    return@Thread
                } catch (ignored: Exception) {}
            }
        }, "local-adb-start").start()
        return true
    }

    fun restartTv(c: Context) {
        requestPower(c, true)
    }

    fun powerOffTv(c: Context) {
        requestPower(c, false)
    }

    /** One explicit selection, one local connection, no retries or settings changes. */
    private fun requestPower(c: Context, restart: Boolean) {
        if (!powerPending.compareAndSet(false, true)) return
        val app = c.getApplicationContext()
        Thread({
            var waitMs: Long = 0
            try {
                if (isIntentionalRevokeActive(app)) throw java.io.IOException("ADB access revoked")
                Socket().use({ socket ->
                    socket.connect(InetSocketAddress("127.0.0.1", 5555), 1500)
                    socket.setSoTimeout(35000)
                    val `in` = DataInputStream(socket.getInputStream())
                    val out = socket.getOutputStream()
                    authenticate(getOrCreateKeyPair(app), `in`, out)
                    socket.setSoTimeout(8000)
                    // adbd's reboot service takes a reason, not shell options.
                    // Only Android's reboot executable understands -p as power off.
                    val service = if (restart) "reboot:" else "shell:/system/bin/reboot -p"
                    sendPacket(out, A_OPEN, 1, 0, (service + "\u0000").toByteArray(StandardCharsets.UTF_8))
                    waitMs = 12000
                    val reply = readPacket(`in`)
                    if (reply.command != A_OKAY || reply.arg1 != 1 || reply.arg0 == 0) {
                        waitMs = 0
                        throw java.io.IOException("ADB refused power request")
                    }
                    android.util.Log.i("HomePower", if (restart) "ADB accepted restart" else "ADB accepted power off")
                    // Successful shutdown normally drops this connection without a final packet.
                    val result = readPacket(`in`)
                    if (result.command == A_WRTE && result.data!!.size > 0) {
                        waitMs = 0
                        android.util.Log.w("HomePower", "ADB reported a power command error")
                    }
                })
            } catch (e: Exception) {
                if (waitMs == 0L) android.util.Log.w("HomePower", "Local ADB power request failed", e)
            } finally
            {
                // A closed socket alone does not confirm success. Never retry a power command.
                KEEP_ALIVE_HANDLER.postDelayed({
                    powerPending.set(false)
                    val message = if (restart)
                        I18n.s(app, "Restart unavailable. Check local ADB.", "Yeniden başlatılamadı. Yerel ADB'yi kontrol edin.")
                    else
                        I18n.s(app, "Could not turn off the TV.", "TV kapatılamadı.")
                    android.widget.Toast.makeText(
                        app,
                        message,
                        android.widget.Toast.LENGTH_LONG
                    ).show()
                }, waitMs)
            }
        }, "local-adb-power").start()
    }

    fun sendKeyEventViaAdbAsync(c: Context?, keyCode: Int): Boolean {
        if (c == null || getAdbMode(c) == ADB_MODE_SECURE_CLOSE || keyCode <= 0 || !isPaired(c)) return false
        Thread({
            val cmd = "input keyevent " + keyCode
            val hosts = arrayOf("127.0.0.1", localLanIp())
            for (h in hosts) {
                if (h == null || h.isEmpty()) continue
                if (!isPortOpen(h, 5555, 350)) continue
                try {
                    runShellCommand(c, h, 5555, cmd)
                    return@Thread
                } catch (ignored: Exception) {}
            }
        }, "local-adb-keyevent").start()
        return true
    }

    fun interface BatchProgressListener {
        fun onStep(index: Int, total: Int, cmd: String, output: String)
    }

    // Files only talks to this TV. Never open a port, change the pairing mode,
    // or issue a second write when reading the result of a policy change.
    @Throws(Exception::class)
    fun backgroundPolicy(c: Context, pkg: String, target: AppStartup.Mode?): AppStartup.Mode {
        if (isIntentionalRevokeActive(c)) return AppStartup.Mode.UNKNOWN
        val commands = java.util.ArrayList<String>()
        if (target != null) commands.add(AppStartup.command(pkg, target))
        commands.add(AppStartup.command(pkg, null))
        val result = runShellCommandsOnHost(c, "127.0.0.1", 5555, commands, null, 4000)
        if (result.size != commands.size) return AppStartup.Mode.UNKNOWN
        return AppStartup.parse(result.get(result.size - 1))
    }

    /** A single explicitly authorized endpoint. Never replay a write on a second host. */
    internal class Session(private val socket: Socket) : java.io.Closeable {
        private val input = DataInputStream(socket.getInputStream())
        private val output = socket.getOutputStream()
        private var sequence = 0
        fun run(command: String): String {
            check(!socket.isClosed)
            return try {
                // Require an end marker to distinguish a missing response from empty stdout.
                val reply=stream("($command); echo __tvos_done__", ++sequence, input, output).trim()
                check(reply.endsWith("__tvos_done__")) { "TRUNCATED" }
                reply.removeSuffix("__tvos_done__").trim()
            } catch (error: Exception) {
                close()
                throw error
            }
        }
        override fun close() = socket.close()
    }

    internal fun localPortOpen() = listOfNotNull("127.0.0.1",localLanIp()).distinct().any { isPortOpen(it,5555,650) }

    internal fun openSession(c: Context, prompt: Boolean): Session {
        val app = c.applicationContext
        for (host in listOfNotNull("127.0.0.1", localLanIp()).distinct()) {
            if (!isPortOpen(host, 5555, 650)) continue
            val socket = Socket()
            try {
                socket.connect(InetSocketAddress(host,5555),2500)
                socket.soTimeout = if (prompt) 20000 else 2500
                authenticate(getOrCreateKeyPair(app), DataInputStream(socket.getInputStream()),
                    socket.getOutputStream(),prompt)
                socket.soTimeout = 6000
                val session = Session(socket)
                check(session.run("echo tvos_ok") == "tvos_ok")
                return session
            } catch (error: Exception) {
                socket.close()
                throw error
            }
        }
        error("PORT_CLOSED")
    }

    @Throws(Exception::class)
    fun execShellOutput(c: Context, shellCmd: String): String? {
        val hosts = arrayOf("127.0.0.1", localLanIp())
        var lastErr: Exception? = null
        for (h in hosts) {
            if (h == null || h.isEmpty()) continue
            if (!isPortOpen(h, 5555, 600)) continue
            try {
                val out = runShellCommandOutput(c, h, 5555, shellCmd)
                portReachable = true
                setPaired(c, true)
                return out
            } catch (e: Exception) {
                lastErr = e
            }
        }
        if (lastErr != null) throw lastErr
        throw Exception("PORT_CLOSED")
    }

    /**
     * Runs each shell command in its own separate `shell:` stream over a single authenticated ADB socket
     * (matching CleanYourTV's rule: "Run pm commands one per shell call, chained commands may silently stop after the first").
     */
    fun execShellSequential(c: Context, commands: List<String>, progress: BatchProgressListener?): Boolean {
        val hosts = arrayOf("127.0.0.1", localLanIp())
        for (h in hosts) {
            if (h == null || h.isEmpty()) continue
            if (!isPortOpen(h, 5555, 600)) continue
            try {
                runShellCommandsOnHost(c, h, 5555, commands, progress)
                portReachable = true
                setPaired(c, true)
                return true
            } catch (ignored: Exception) {}
        }
        return false
    }

    @Throws(Exception::class)
    private fun runShellCommand(c: Context?, host: String?, port: Int, shellCmd: String) {
        runShellCommandOutput(c, host, port, shellCmd)
    }

    @Throws(Exception::class)
    private fun runShellCommandOutput(c: Context?, host: String?, port: Int, shellCmd: String): String? {
        val res = runShellCommandsOnHost(c, host, port, listOf<String>(shellCmd), null)
        return if (res.isEmpty()) "" else res.get(0)
    }

    @Throws(Exception::class)
    /** A Home refresh must never initiate pairing or probe the LAN. */
    internal fun processNames(c: Context): String? {
        if (getAdbMode(c) != ADB_MODE_PERSISTENT || !isPaired(c) || isIntentionalRevokeActive(c)) return null
        // Android 7 toolbox ps rejects -A and -o. Its process name is the final column.
        val legacy = android.os.Build.VERSION.SDK_INT < 26
        val rows = runShellCommandsOnHost(c, "127.0.0.1", 5555, listOf(if (legacy) "ps" else "ps -A -o NAME"), null,
            authTimeoutMs = 900, allowPairing = false).firstOrNull() ?: return null
        return HomePlan.processNames(rows,legacy)
    }

    private fun authenticate(kp: KeyPair?, `in`: DataInputStream, out: OutputStream, allowPairing: Boolean = true) {
        val banner = "host::\u0000".toByteArray(StandardCharsets.UTF_8)
        sendPacket(out, A_CNXN, A_VERSION, MAX_PAYLOAD, banner)

        var sentSignature = false
        while (true) {
            val p = readPacket(`in`)
            if (p.command == A_CNXN) {
                break
            } else if (p.command == A_AUTH) {
                if (p.arg0 == ADB_AUTH_TOKEN) {
                    if (!sentSignature) {
                        sentSignature = true
                        val sig = signToken(kp!!.getPrivate() as RSAPrivateKey, p.data)
                        sendPacket(out, A_AUTH, ADB_AUTH_SIGNATURE, 0, sig)
                    } else {
                        if (!allowPairing) throw java.io.IOException("Not paired")
                        val pubKeyPayload = encodeAndroidRsaPublicKey(kp!!.getPublic() as RSAPublicKey)
                        sendPacket(out, A_AUTH, ADB_AUTH_RSAPUBLICKEY, 0, pubKeyPayload)
                    }
                } else {
                    throw Exception("Unexpected AUTH arg0: " + p.arg0)
                }
            } else {
                throw Exception("Unexpected ADB response: " + p.command)
            }
        }
    }

    @Throws(Exception::class)
    private fun runShellCommandsOnHost(
        c: Context?,
        host: String?,
        port: Int,
        commands: List<String>,
        progress: BatchProgressListener?,
        authTimeoutMs: Int = 35000,
        allowPairing: Boolean = true
    ): List<String> {
        val kp = getOrCreateKeyPair(c)
        Socket().use { socket ->
            socket.connect(InetSocketAddress(host, port), 2500)
            socket.setSoTimeout(authTimeoutMs)
            val `in` = DataInputStream(socket.getInputStream())
            val out = socket.getOutputStream()

            authenticate(kp, `in`, out, allowPairing)
            socket.setSoTimeout(Math.min(15000, authTimeoutMs))
            return commands.mapIndexed { i, command ->
                val reply = stream(command, i+1, `in`, out)
                progress?.onStep(i+1,commands.size,command,reply)
                reply
            }
        }
    }

    private fun stream(shellCmd:String, localId:Int, `in`:DataInputStream, out:OutputStream):String {
        val openData = ("shell:" + shellCmd + "\u0000").toByteArray(StandardCharsets.UTF_8)
        sendPacket(out, A_OPEN, localId, 0, openData)
        val sb = StringBuilder()
        while (true) {
            val p = readPacket(`in`)
            // Replies to a previous stream may arrive after its close acknowledgement.
            if (p.arg1 != localId) continue
            if (p.command == A_WRTE) {
                sendPacket(out, A_OKAY, localId, p.arg0, null)
                if (p.data != null && p.data!!.size > 0) {
                    sb.append(String(p.data!!, StandardCharsets.UTF_8))
                }
            } else if (p.command == A_CLSE) {
                sendPacket(out, A_CLSE, localId, p.arg0, null)
                break
            }
        }
        return sb.toString()
    }

    @Throws(Exception::class)
    private fun sendPacket(out: OutputStream, command: Int, arg0: Int, arg1: Int, data: ByteArray?) {
        Packet.send(ByteBuffer.allocate(24).order(ByteOrder.LITTLE_ENDIAN), out, command, arg0, arg1, data)
    }

    private class Packet {
        var command: Int = 0
        var arg0: Int = 0
        var arg1: Int = 0
        var data: ByteArray? = null

        companion object {

            @Throws(Exception::class)
            fun send(hdr: ByteBuffer, out: OutputStream, command: Int, arg0: Int, arg1: Int, data: ByteArray?) {
                val len = if (data == null) 0 else data.size
                var sum = 0
                if (data != null) {
                    for (b in data) sum += (b.toInt() and 0xFF)
                }
                hdr.putInt(0, command)
                hdr.putInt(4, arg0)
                hdr.putInt(8, arg1)
                hdr.putInt(12, len)
                hdr.putInt(16, sum)
                hdr.putInt(20, command.inv())
                out.write(hdr.array())
                if (len > 0) out.write(data)
                out.flush()
            }
        }
    }

    // Do not retain a fresh Packet, header or text per hardware event.
    // The connection owns both buffers. A larger exceptional payload is
    // consumed once without raising the retained capacity above MAX_PAYLOAD.
    class VolumeStream {
        private val hdr: ByteBuffer = ByteBuffer.allocate(24).order(ByteOrder.LITTLE_ENDIAN)
        private val keys: VolumeKeys = VolumeKeys(NativeCore.READY)
        private var payload: ByteArray = ByteArray(256)

        @Throws(Exception::class)
        fun read(`in`: DataInputStream, out: OutputStream, localId: Int, listener: VolumeKeyListener): Boolean {
            `in`.readFully(hdr.array())
            val command = hdr.getInt(0)
            val remote = hdr.getInt(4)
            val len = hdr.getInt(12)
            var data = payload
            if (len > payload.size) {
                if (len > MAX_PAYLOAD)
                    data = ByteArray(len)
                else {
                    payload = ByteArray(Math.min(MAX_PAYLOAD, Math.max(len, payload.size * 2)))
                    data = payload
                }
            }
            if (len > 0) `in`.readFully(data, 0, len)
            if (command == A_OKAY) return true
            if (command == A_WRTE) {
                Packet.send(hdr, out, A_OKAY, localId, remote, null)
                if (len > 0) {
                    keys.accept(data, len, listener)
                    java.util.Arrays.fill(data, 0, len, 0.toByte())
                }
                return true
            }
            if (command == A_CLSE) Packet.send(hdr, out, A_CLSE, localId, remote, null)
            return false
        }
    }

    @Throws(Exception::class)
    private fun readPacket(`in`: DataInputStream): Packet {
        val hdrBytes = ByteArray(24)
        `in`.readFully(hdrBytes)
        val hdr = ByteBuffer.wrap(hdrBytes).order(ByteOrder.LITTLE_ENDIAN)
        val p = Packet()
        p.command = hdr.getInt()
        p.arg0 = hdr.getInt()
        p.arg1 = hdr.getInt()
        val len = hdr.getInt()
        hdr.getInt() // checksum
        check(hdr.getInt()==p.command.inv() && len in 0..1048576) { "INVALID_PACKET" }
        if (len > 0) {
            p.data = ByteArray(len)
            `in`.readFully(p.data)
        } else {
            p.data = ByteArray(0)
        }
        return p
    }

    @Throws(Exception::class)
    private fun signToken(privKey: RSAPrivateKey, token: ByteArray?): ByteArray {
        val digestInfo = ByteArray(SHA1_DIGEST_INFO_PREFIX.size + token!!.size)
        System.arraycopy(SHA1_DIGEST_INFO_PREFIX, 0, digestInfo, 0, SHA1_DIGEST_INFO_PREFIX.size)
        System.arraycopy(token, 0, digestInfo, SHA1_DIGEST_INFO_PREFIX.size, token.size)
        val cipher = Cipher.getInstance("RSA/ECB/PKCS1Padding")
        cipher.init(Cipher.ENCRYPT_MODE, privKey)
        return cipher.doFinal(digestInfo)
    }

    /**
     * Encodes an RSAPublicKey into Android's 524-byte RSAPublicKey struct (Base64 + " tvoshome@tv\0").
     */
    private fun encodeAndroidRsaPublicKey(pub: RSAPublicKey): ByteArray {
        val n = pub.getModulus()
        val r32 = BigInteger.ONE.shiftLeft(32)
        val n0inv = r32.subtract(n.mod(r32).modInverse(r32)).mod(r32)
        val r = BigInteger.ONE.shiftLeft(2048)
        val rr = r.multiply(r).mod(n)

        val buf = ByteBuffer.allocate(524).order(ByteOrder.LITTLE_ENDIAN)
        buf.putInt(64) // 2048 bits / 32 bits
        buf.putInt(n0inv.toLong().toInt())
        buf.put(toLittleEndian256(n))
        buf.put(toLittleEndian256(rr))
        buf.putInt(pub.getPublicExponent().toInt())

        val b64 = Base64.encodeToString(buf.array(), Base64.NO_WRAP)
        return (b64 + " tvoshome@tv\u0000").toByteArray(StandardCharsets.US_ASCII)
    }

    private fun toLittleEndian256(`val`: BigInteger): ByteArray {
        val be = `val`.toByteArray()
        val le = ByteArray(256)
        val srcEnd = be.size
        val copyLen = Math.min(256, srcEnd)
        for (i in 0 until copyLen) {
            le[i] = be[srcEnd - 1 - i]
        }
        return le
    }

    @Throws(Exception::class)
    private fun getOrCreateKeyPair(c: Context?): KeyPair? {
        if (cachedKeyPair != null) return cachedKeyPair
        val privFile = File(c!!.getFilesDir(), "adb_rsa.priv")
        val pubFile = File(c.getFilesDir(), "adb_rsa.pub")
        if (privFile.exists() && pubFile.exists()) {
            try {
                val privBytes = readAll(privFile)
                val pubBytes = readAll(pubFile)
                val kf = KeyFactory.getInstance("RSA")
                cachedKeyPair = KeyPair(
                    kf.generatePublic(X509EncodedKeySpec(pubBytes)),
                    kf.generatePrivate(PKCS8EncodedKeySpec(privBytes))
                )
                return cachedKeyPair
            } catch (ignored: Exception) {}
        }
        val kpg = KeyPairGenerator.getInstance("RSA")
        kpg.initialize(2048)
        val kp = kpg.generateKeyPair()
        FileOutputStream(privFile).use({ fos -> fos.write(kp.getPrivate().getEncoded()) })
        FileOutputStream(pubFile).use({ fos -> fos.write(kp.getPublic().getEncoded()) })
        cachedKeyPair = kp
        return kp
    }

    @Throws(Exception::class)
    private fun readAll(f: File): ByteArray {
        val b = ByteArray(f.length().toInt())
        FileInputStream(f).use({ fis ->
            var off = 0
            while (off < b.size) {
                val r = fis.read(b, off, b.size - off)
                if (r <= 0) break
                off += r
            }
        })
        return b
    }
}
