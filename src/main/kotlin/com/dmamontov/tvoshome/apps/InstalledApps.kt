package com.dmamontov.tvoshome

import android.app.usage.StorageStats
import android.app.usage.StorageStatsManager
import android.content.Context
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.drawable.Drawable
import android.net.Uri
import android.os.Build
import android.os.Process
import android.provider.Settings
import java.io.File
import java.io.IOException
import java.text.Collator
import java.util.ArrayList

/** Virtual entries only. No access to other apps' private data directories. */
object InstalledApps {
    class App(context: Context, info: PackageInfo) {
        val pkg: String
        val label: String
        val version: String
        val system: Boolean
        val enabled: Boolean
        val self: Boolean
        val apkBytes: Long
        val updated: Long

        init {
            val ai = info.applicationInfo
            pkg = info.packageName
            var name = pkg
            try {
                val loaded = ai.loadLabel(context.getPackageManager())
                if (loaded != null && loaded.length > 0) name = loaded.toString().trim({ it <= ' ' })
            } catch (unavailable: RuntimeException) { /* missing localized resources */ }

            label = name
            version = if (info.versionName == null) "" else info.versionName
            self = pkg == context.getPackageName()
            system = isSystem(ai)
            enabled = ai.enabled
            updated = info.lastUpdateTime
            var bytes = if (ai.sourceDir == null) 0 else File(ai.sourceDir).length()
            if (ai.splitSourceDirs != null)
                for (path in ai.splitSourceDirs!!) if (path != null) bytes += File(path).length()
            apkBytes = bytes
        }
    }

    private fun isSystem(info: ApplicationInfo?): Boolean {
        return (info!!.flags and (ApplicationInfo.FLAG_SYSTEM or ApplicationInfo.FLAG_UPDATED_SYSTEM_APP)) != 0
    }

    @Throws(InterruptedException::class)
    fun list(context: Context, system: Boolean): List<App> {
        val apps = ArrayList<App>()
        for (info in context.getPackageManager().getInstalledPackages(PackageManager.MATCH_DISABLED_COMPONENTS)) {
            if (Thread.currentThread().isInterrupted()) throw InterruptedException()
            val ai = info.applicationInfo
            if (ai == null || (ai.flags and ApplicationInfo.FLAG_INSTALLED) == 0 || isSystem(ai) != system) continue
            apps.add(App(context, info))
        }
        val collator = Collator.getInstance(I18n.locale(context))
        apps.sortWith({ a, b ->
            val order = collator.compare(a.label, b.label)
            if (order != 0) order else a.pkg.compareTo(b.pkg)
        })
        return apps
    }

    fun launch(pm: PackageManager, pkg: String): Intent? {
        var intent: Intent? = pm.getLeanbackLaunchIntentForPackage(pkg)
        if (intent == null) intent = pm.getLaunchIntentForPackage(pkg)
        return intent
    }

    class Details
    @Throws(PackageManager.NameNotFoundException::class)
    constructor(c: Context, pkg: String) {
        val app: App
        val actions: List<AppAction>
        var cache: Long = -1
        var total: Long = -1

        init {
            val pm = c.getPackageManager()
            val info = pm.getPackageInfo(pkg, PackageManager.MATCH_DISABLED_COMPONENTS)
            app = App(c, info)
            actions = AppAction.menu(app.self, app.system, app.enabled, app.pkg)
            if (Build.VERSION.SDK_INT >= 26) {
                try {
                    val stats = c.getSystemService<StorageStatsManager>(StorageStatsManager::class.java).queryStatsForPackage(
                        info.applicationInfo.storageUuid,
                        pkg,
                        Process.myUserHandle()
                    )
                    cache = stats.getCacheBytes()
                    total = stats.getAppBytes() + stats.getDataBytes() // Data already includes the cache.
                } catch (denied: IOException) {
                    // Usage access is optional. Android's app info still displays actual cache size.
                } catch (denied: RuntimeException) {} catch (denied: PackageManager.NameNotFoundException) {}
            }
        }
    }

    fun icon(pm: PackageManager, pkg: String, side: Int): Bitmap? {
        try {
            val icon = pm.getApplicationIcon(pkg).mutate()
            val bitmap = Bitmap.createBitmap(side, side, Bitmap.Config.ARGB_8888)
            icon.setBounds(0, 0, side, side)
            icon.draw(Canvas(bitmap))
            return bitmap
        } catch (unavailable: PackageManager.NameNotFoundException) {
            return null
        } catch (unavailable: RuntimeException) {
            return null
        }
    }

    fun registeredAtBoot(pm: PackageManager, pkg: String): Boolean {
        // Include stopped apps. Force Stop must not make a registration look removed.
        for (action in arrayOf<String>(Intent.ACTION_BOOT_COMPLETED, Intent.ACTION_LOCKED_BOOT_COMPLETED, "android.intent.action.QUICKBOOT_POWERON", "com.htc.intent.action.QUICKBOOT_POWERON")) {
            val query = Intent(action).setPackage(pkg).addFlags(Intent.FLAG_INCLUDE_STOPPED_PACKAGES)
            if (!pm.queryBroadcastReceivers(query, 0).isEmpty()) return true
        }
        return false
    }

    @Throws(Exception::class)
    fun backgroundPolicy(c: Context, app: App, target: AppStartup.Mode?): AppStartup.Mode {
        if (Build.VERSION.SDK_INT < 28) return AppStartup.Mode.UNKNOWN
        val pm = c.getPackageManager()
        val info = pm.getPackageInfo(app.pkg, 0)
        val ai = info.applicationInfo
        if ((
            app.updated != info.lastUpdateTime || ai == null || !ai.enabled ||
                !AppAction.STARTUP.available(c.getPackageName() == app.pkg, isSystem(ai), ai.enabled, app.pkg)
            )
        )
            return AppStartup.Mode.UNKNOWN
        val owners = pm.getPackagesForUid(ai.uid)
        if (owners == null || owners.size != 1 || app.pkg != owners[0]) return AppStartup.Mode.UNKNOWN
        return LocalAdb.backgroundPolicy(c, app.pkg, target)
    }

    fun perform(c: Context, app: App?, action: AppAction?): Boolean {
        var action = action
        val pm = c.getPackageManager()
        try {
            val current = pm.getPackageInfo(app!!.pkg, PackageManager.MATCH_DISABLED_COMPONENTS)
            if (current.lastUpdateTime != app.updated || current.applicationInfo.enabled != app.enabled) return false
            val ai = current.applicationInfo
            val self = c.getPackageName() == app.pkg
            if (action == AppAction.OPEN) {
                val open = if (!self && ai.enabled) launch(pm, app.pkg) else null
                action = AppAction.primary(self, ai.enabled, open != null)
                if (action == AppAction.OPEN) {
                    c.startActivity(open)
                    return true
                }
            }
            if ((
                action == null || action == AppAction.STARTUP ||
                    !action.available(self, isSystem(ai), ai.enabled, app.pkg)
                )
            )
                return false
            val uri = Uri.fromParts("package", app.pkg, null)
            if (action == AppAction.UNINSTALL)
                c.startActivity(Intent(Intent.ACTION_DELETE, uri))
            else {
                c.startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, uri))
                if (action == AppAction.CACHE || action == AppAction.STOP)
                    PowerService.focusAppSetting(app.label, app.pkg, action::matches)
            }
            return true
        } catch (missing: PackageManager.NameNotFoundException) {
            return false
        } catch (missing: RuntimeException) {
            return false
        }
    }
}
