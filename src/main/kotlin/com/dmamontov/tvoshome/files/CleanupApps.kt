package com.dmamontov.tvoshome

import android.app.AppOpsManager
import android.app.usage.StorageStatsManager
import android.content.Context
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import android.os.Build
import android.os.Process
import android.os.storage.StorageManager
import java.io.IOException
import java.util.Locale

/** Primary storage only. The scan and the final check both run on the Files worker. */
internal class CleanupApps(private val c: Context, private val report: StorageReport) {
    private val pm = c.packageManager
    private val groups = Array(StorageReport.GROUPS - StorageReport.APP_CACHE) { ArrayList<Entry>() }
    class Entry(val app: InstalledApps.App, val size: Long)
    var partial = false
        private set

    fun entries(group: Int): List<Entry> = groups[group - StorageReport.APP_CACHE]

    fun load() {
        val packages = try {
            pm.getInstalledPackages(PackageManager.MATCH_DISABLED_COMPONENTS)
        } catch (_: RuntimeException) {
            partial = true
            return
        }
        val usage = hasUsage()
        partial = !usage
        val sizes = LongArray(groups.size)
        for (info in packages) {
            if (Thread.currentThread().isInterrupted) throw InterruptedException()
            val app = try { measure(info, usage, sizes) } catch (_: RuntimeException) {
                partial = true
                null
            } ?: continue
            for (i in sizes.indices) if (sizes[i] > 0) groups[i].add(Entry(app, sizes[i]))
        }
        for ((i, entries) in groups.withIndex()) {
            val bytes = LongArray(entries.size) { entries[it].size }
            val ordered = RecentOrder.byUsage(bytes).map { entries[it] }
            entries.clear()
            entries.addAll(ordered)
            report.appTotals(StorageReport.APP_CACHE + i, bytes)
        }
    }

    private fun hasUsage() = Build.VERSION.SDK_INT >= 26 && try {
        c.getSystemService(AppOpsManager::class.java)?.checkOpNoThrow(
            AppOpsManager.OPSTR_GET_USAGE_STATS, Process.myUid(), c.packageName) == AppOpsManager.MODE_ALLOWED
    } catch (_: RuntimeException) { false }

    private fun measure(info: PackageInfo, usage: Boolean, sizes: LongArray): InstalledApps.App? {
        val ai = info.applicationInfo ?: return null
        if (ai.flags and ApplicationInfo.FLAG_INSTALLED == 0 || ai.uid % 100000 < 10000 ||
            info.sharedUserId != null || info.packageName == c.packageName ||
            ai.flags and ApplicationInfo.FLAG_EXTERNAL_STORAGE != 0) return null
        if (Build.VERSION.SDK_INT >= 26 && ai.storageUuid != StorageManager.UUID_DEFAULT) return null
        val flags = ApplicationInfo.FLAG_SYSTEM or ApplicationInfo.FLAG_UPDATED_SYSTEM_APP
        val update = !ai.enabled && ai.flags and flags == flags && ai.sourceDir?.startsWith("/data/app/") == true &&
            pm.queryIntentActivities(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME)
                .setPackage(info.packageName), PackageManager.MATCH_DISABLED_COMPONENTS).isEmpty()
        var cache = -1L
        var data = -1L
        if (usage && Build.VERSION.SDK_INT >= 26) {
            // Shared UIDs are excluded above. One UID query avoids repeated per-package directory walks.
            try {
                val stats = c.getSystemService(StorageStatsManager::class.java).queryStatsForUid(ai.storageUuid, ai.uid)
                cache = stats.cacheBytes
                data = stats.dataBytes
            } catch (_: IOException) { partial = true }
            catch (_: RuntimeException) { partial = true }
        }
        val updated = if (update) InstalledApps.App(c, info) else null
        report.review(info.packageName, update, updated?.apkBytes ?: 0, data, cache, sizes)
        if (sizes.none { it > 0L }) return null
        return updated ?: InstalledApps.App(c, info)
    }

    fun current(group: Int, app: InstalledApps.App): Entry? {
        if (group !in StorageReport.APP_CACHE until StorageReport.GROUPS) return null
        val info = pm.getPackageInfo(app.pkg, PackageManager.MATCH_DISABLED_COMPONENTS)
        if (info.lastUpdateTime != app.updated || info.applicationInfo?.enabled != app.enabled) return null
        val sizes = LongArray(groups.size)
        val fresh = measure(info, hasUsage(), sizes) ?: return null
        val bytes = sizes[group - StorageReport.APP_CACHE]
        return if (bytes > 0) Entry(fresh, bytes) else null
    }

    companion object {
        // Exact Android TV action rows only. Never a confirmation or a substring.
        fun matches(group: Int, value: CharSequence?): Boolean {
            val label = value?.toString()?.trim()?.lowercase(Locale.ROOT) ?: return false
            return when (group) {
                StorageReport.APP_CACHE -> AppAction.CACHE.matches(label)
                StorageReport.SPEECH_DATA -> label == "удалить данные" || label == "очистить данные" ||
                    label == "clear data" || label == "verileri temizle"
                StorageReport.UPDATES -> label == "удалить обновления" || label == "uninstall updates" ||
                    label == "güncellemeleri kaldır"
                else -> false
            }
        }
    }
}
