// Ported to Kotlin and modified by dmamontov for tvOS Home.
package com.dmamontov.tvoshome

import android.Manifest
import android.app.Activity
import android.app.AlertDialog
import android.content.ComponentName
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.provider.Settings

/**
 * Permissions, asked for on screen wherever the TV allows it; adb is only the last resort.
 * - Location (Wi-Fi name): the normal runtime prompt.
 * - Notification access (Continue Watching): the system's notification-access
 *   screen (Android 11+ opens tvOS Home's own switch directly).
 */
object Perms {
    const val REQ_LOCATION: Int = 41
    // ---------------------------------------------------------------- default home screen

    val stockTvHomePackages: Array<String> = arrayOf<String>("com.google.android.tvlauncher", "com.google.android.apps.tv.launcherx", "com.google.android.leanbacklauncher", "org.droidtv.ui.home", "org.droidtv.home", "com.tpvision.home", "com.tcl.cyberui", "com.tcl.tv.launcher", "com.tcl.launcher", "com.falcon.launcher", "com.ffalcon.launcher", "com.hisense.tv.launcher", "com.mi.tv.launcher", "com.mitv.tvhome", "com.sony.dtv.homemenu", "com.skyworth.tvos.launcher", "com.coocaa.tv.launcher", "com.haier.tv.launcher", "com.homwee.launcher", "com.zeasn.whaleos.launcher", "com.sdmc.launcher", "com.amazon.tv.launcher", "com.amazon.firehomestarter")

    fun listener(a: Activity): ComponentName {
        return ComponentName(a, MediaWatchService::class.java)
    }

    fun hasLocation(a: Activity?): Boolean {
        try {
            return a != null && a.checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED
        } catch (t: Throwable) {
            return false
        }
    }

    fun accessibilityScreen(a: Activity?): Intent? {
        if (a == null) return null
        try {
            val i = Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)
            val cn = i.resolveActivity(a.getPackageManager())
            if (cn == null || cn.getClassName() == null || cn.getClassName().contains("Stub")) {
                return null
            }
            return i
        } catch (t: Throwable) {
            return null
        }
    }

    /**
     * Checks whether Notification / MediaSession listener can be enabled on this TV.
     * Even on low-RAM Android TVs (where ro.config.low_ram=true), MediaSessionManager.getActiveSessions()
     * works when enabled_notification_listeners is set via WRITE_SECURE_SETTINGS or ADB.
     */
    fun listenerSupported(a: Activity?): Boolean {
        return a != null
    }

    fun hasListener(a: Activity): Boolean {
        try {
            return MediaWatchService.granted(a)
        } catch (t: Throwable) {
            return false
        }
    }

    fun requestLocation(a: Activity) {
        if (!hasLocation(a)) a.requestPermissions(arrayOf<String>(Manifest.permission.ACCESS_FINE_LOCATION), REQ_LOCATION)
    }

    fun requestListener(a: Activity) {
        if (hasListener(a)) {
            MediaWatchService.ensureSessionTracking(a)
            return
        }
        if (LocalAdb.hasWriteSecureSettings(a) && LocalAdb.repairPermissionsViaSecureSettings(a) && hasListener(a)) {
            MediaWatchService.ensureSessionTracking(a)
            return
        }
        if (Build.VERSION.SDK_INT >= 30) {
            val detail = Intent(Settings.ACTION_NOTIFICATION_LISTENER_DETAIL_SETTINGS)
                .putExtra(Settings.EXTRA_NOTIFICATION_LISTENER_COMPONENT_NAME, listener(a).flattenToString())
            if (tryStart(a, detail)) return
        }
        if (tryStart(a, Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS))) return
        lastResort(
            a,
            I18n.s(a, "Continue Watching", "İzlemeye Devam Et"),
            "adb shell cmd notification allow_listener com.dmamontov.tvoshome/com.dmamontov.tvoshome.MediaWatchService"
        )
    }

    /** Starts a system screen if the TV really has it (many TVs map settings actions to empty stubs). */
    internal fun tryStart(a: Activity?, i: Intent?): Boolean {
        if (a == null || i == null) return false
        try {
            val cn = i.resolveActivity(a.getPackageManager())
            if (cn == null || cn.getClassName() == null || cn.getClassName().contains("Stub")) return false
            a.startActivity(i)
            return true
        } catch (e: Throwable) {
            return false
        }
    }

    fun hasEnabledStockHome(c: android.content.Context?): Boolean {
        if (c == null) return false
        val pm = c.getPackageManager()
        for (pkg in stockTvHomePackages) {
            try {
                val ai = pm.getApplicationInfo(pkg, 0)
                if (ai != null && ai.enabled) {
                    val state = pm.getApplicationEnabledSetting(pkg)
                    if ((state != PackageManager.COMPONENT_ENABLED_STATE_DISABLED && state != PackageManager.COMPONENT_ENABLED_STATE_DISABLED_USER)) {
                        return true
                    }
                }
            } catch (ignored: Throwable) {}
        }
        return false
    }

    private fun isOemLockedHomeTv(c: android.content.Context?): Boolean {
        val brand = (if (Build.BRAND != null) Build.BRAND else "").lowercase(java.util.Locale.US)
        val manuf = (if (Build.MANUFACTURER != null) Build.MANUFACTURER else "").lowercase(java.util.Locale.US)
        val model = (if (Build.MODEL != null) Build.MODEL else "").lowercase(java.util.Locale.US)
        if ((
            brand.contains("philips") || manuf.contains("philips") ||
                brand.contains("tpvision") || manuf.contains("tpvision") ||
                brand.contains("tpv") || manuf.contains("tpv") ||
                brand.contains("tcl") || manuf.contains("tcl") || model.contains("tcl")
            )
        ) {
            return true
        }
        if (c != null) {
            val pm = c.getPackageManager()
            val oemPkgs = arrayOf<String>("org.droidtv.ui.home", "org.droidtv.home", "org.droidtv.settings", "com.tpvision.home", "com.tcl.cyberui", "com.tcl.tv.launcher")
            for (p in oemPkgs) {
                try {
                    if (pm.getApplicationInfo(p, 0) != null) return true
                } catch (ignored: Throwable) {}
            }
        }
        return false
    }

    fun isDefaultHome(a: Activity): Boolean {
        return isDefaultHome(a as android.content.Context)
    }

    fun isDefaultHome(c: android.content.Context?): Boolean {
        if (c == null) return false
        try {
            // If Home Button Fix is enabled in Button Mapper and Accessibility is active, Home opens tvOS Home.
            if (ButtonMapper.isHomeFixEnabled(c) && ButtonMapper.isServiceEnabled(c)) {
                return true
            }
            val pm = c.getPackageManager()
            val home = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME)
            val ri = pm.resolveActivity(home, PackageManager.MATCH_DEFAULT_ONLY)
            val resolvedToUs = (
                ri != null && ri.activityInfo != null &&
                    c.getPackageName() == ri.activityInfo.packageName
                )
            if (!resolvedToUs) {
                return false
            }
            // On Android 10+ (API 29+), also verify RoleManager.ROLE_HOME
            if (Build.VERSION.SDK_INT >= 29) {
                val rm = c.getSystemService<android.app.role.RoleManager>(android.app.role.RoleManager::class.java)
                if (rm != null && rm.isRoleAvailable(android.app.role.RoleManager.ROLE_HOME)) {
                    if (!rm.isRoleHeld(android.app.role.RoleManager.ROLE_HOME)) {
                        return false
                    }
                }
            }
            // On TCL and Philips Android 11/12 TVs, the firmware intercepts HOME and launches the stock
            // Android TV / Google TV / OEM home as long as that stock home app package remains enabled.
            if (Build.VERSION.SDK_INT >= 30 && isOemLockedHomeTv(c) && hasEnabledStockHome(c)) {
                return false
            }
            return true
        } catch (t: Throwable) {
            return false
        }
    }

    /**
     * Become the home screen: offers reliable methods for all Android TVs including TCL & Philips
     * Android 11/12 TVs where standard RoleManager / Home Settings UI is stripped or ignored.
     */
    fun requestDefaultHome(a: Activity?) {
        if (a == null) return
        // If inside SettingsActivity or SetupActivity, open the native Default Home setup sub-menu
        if (a is SettingsActivity) {
            (a as SettingsActivity).openDefaultHomeSubMenu()
            return
        }
        if (a is SetupActivity) {
            (a as SetupActivity).openDefaultHomeSubMenu()
            return
        }

        val items = arrayOf<String>(I18n.s(a, "Set Default via Local ADB (Recommended)", "Yerel ADB ile Varsayılan Yap (Önerilen)"), I18n.s(a, "Disable Stock TV Home Apps (TCL / Philips / Google TV)", "Stok TV Başlatıcılarını Devre Dışı Bırak (TCL / Philips / Google TV)"), I18n.s(a, "Enable Home Button Fix (Accessibility Remap)", "Ana Ekran Tuşu Düzeltmesini Aç (Erişilebilirlik)"), I18n.s(a, "Open Android Default Home Settings", "Android Varsayılan Ana Ekran Ayarlarını Aç"))

        TvDialog(a)
            .setTitle(I18n.s(a, "Set Default Home", "Varsayılan Ana Ekran Yap"))
            .setItems(items, { d, which ->
                when (which) {
                    0 -> LocalAdb.setDefaultHomeViaAdb(a, { ok, msg ->
                        a.runOnUiThread({
                            if (a.isFinishing()) return@runOnUiThread
                            if (ok) {
                                android.widget.Toast.makeText(
                                    a,
                                    I18n.s(a, "Default home app set via ADB!", "Varsayılan ana ekran ADB ile ayarlandı!"),
                                    android.widget.Toast.LENGTH_SHORT
                                ).show()
                                if (hasEnabledStockHome(a)) {
                                    CleanYourTv.showDisableSystemHomeAppsDialog(a, null)
                                }
                            } else {
                                lastResort(
                                    a,
                                    I18n.s(a, "Home screen", "Ana ekran"),
                                    (
                                        "adb shell cmd role add-role-holder --user 0 android.app.role.HOME com.dmamontov.tvoshome\n" +
                                            "adb shell cmd package set-home-activity com.dmamontov.tvoshome/.MainActivity\n" +
                                            "adb shell pm disable-user --user 0 com.google.android.tvlauncher"
                                        )
                                )
                            }
                        })
                    })
                    1 -> CleanYourTv.showDisableSystemHomeAppsDialog(a, null)
                    2 -> {
                        ButtonMapper.setHomeFixEnabled(a, true)
                        if (!ButtonMapper.isServiceEnabled(a)) {
                            if (LocalAdb.hasWriteSecureSettings(a) && LocalAdb.repairPermissionsViaSecureSettings(a)) {
                                android.widget.Toast.makeText(
                                    a,
                                    I18n.s(a, "Home Button Fix & Accessibility enabled!", "Ana Ekran Tuşu Düzeltmesi ve Erişilebilirlik etkinleştirildi!"),
                                    android.widget.Toast.LENGTH_SHORT
                                ).show()
                                return@setItems
                            }
                            val acc = accessibilityScreen(a)
                            if (acc != null && tryStart(a, acc)) {
                                return@setItems
                            }
                            LocalAdb.grantAllPermissions(a, null)
                        }
                        android.widget.Toast.makeText(
                            a,
                            I18n.s(a, "Home Button Fix enabled!", "Ana Ekran Tuşu Düzeltmesi etkinleştirildi!"),
                            android.widget.Toast.LENGTH_SHORT
                        ).show()
                    }
                    3 -> openSystemHomeSettingsUi(a)
                }
            })
            .setNegativeButton(I18n.s(a, "Cancel", "İptal"), null)
            .show()
    }

    fun openSystemHomeSettingsUi(a: Activity?) {
        if (a == null) return
        if (tryStart(a, Intent(Settings.ACTION_HOME_SETTINGS))) return
        if (Build.VERSION.SDK_INT >= 24 && tryStart(a, Intent(Settings.ACTION_MANAGE_DEFAULT_APPS_SETTINGS))) return
        if (Build.VERSION.SDK_INT >= 29) {
            try {
                val rm = a.getSystemService<android.app.role.RoleManager>(android.app.role.RoleManager::class.java)
                if ((
                    rm != null && rm.isRoleAvailable(android.app.role.RoleManager.ROLE_HOME) &&
                        !rm.isRoleHeld(android.app.role.RoleManager.ROLE_HOME)
                    )
                ) {
                    val roleIntent = rm.createRequestRoleIntent(android.app.role.RoleManager.ROLE_HOME)
                    if (roleIntent != null) {
                        a.startActivityForResult(roleIntent, 42)
                        return
                    }
                }
            } catch (ignored: Throwable) {}
        }
        val home = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME)
        if (tryStart(a, Intent.createChooser(home, I18n.s(a, "Select Home App", "Ana Ekran Uygulamasını Seçin")))) return
        tryStart(a, Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:" + a.getPackageName())))
    }

    /** Only when the TV has no screen for it: explain plainly, with the command for whoever installs the TV. */
    private fun lastResort(a: Activity?, what: String, cmd: String) {
        TvDialog(a!!)
            .setTitle(what)
            .setMessage(
                (
                    I18n.s(
                        a,
                        "This TV's settings have no switch for this permission. Whoever set up the TV can turn it on once from a computer on the same network:\n\n",
                        "Bu TV'nin ayarlar\u0131nda bu izin i\u00e7in bir se\u00e7enek yok. TV'yi kuran ki\u015fi ayn\u0131 a\u011fdaki bir bilgisayardan bir kez etkinle\u015ftirebilir:\n\n"
                    ) + cmd
                    )
            )
            .setPositiveButton(I18n.s(a, "OK", "Tamam"), null)
            .setNeutralButton(I18n.s(a, "App info", "Uygulama bilgisi"), { d, w ->
                tryStart(
                    a,
                    Intent(
                        Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                        Uri.parse("package:" + a.getPackageName())
                    )
                )
            })
            .show()
    }
}
