package com.dmamontov.tvoshome

import android.app.ActivityManager
import android.app.AppOpsManager
import android.content.Context
import android.util.ArrayMap
import android.view.View
import android.view.ViewGroup
import java.lang.ref.WeakReference

/** Snapshot on Home entry / closing Recents. No timer, history file or thread per app. */
internal class AppSignals(private val host: MainActivity) {
    private var active: Map<String, Int> = emptyMap()
    private var generation = 0
    private var plan = 0
    val appsEnabled get() = plan and HomePlan.APPS != 0
    val hdmiEnabled get() = plan and HomePlan.HDMI != 0
    var source = "waiting"
        private set
    private val scan = Runnable {
        if (!appsEnabled || !host.resumed || host.io.isShutdown) return@Runnable
        val names = arrayOfNulls<String>(host.all.size)
        var i = 0
        for (e in host.all.values) names[i++] = e.pkg.takeIf { HomeFolders.eligible(e) && it != host.packageName }
        host.io.execute(Read(this, host.applicationContext, generation, names))
    }

    fun resume() {
        plan = HomePlan.signals(plan, Scenes.appIndicators(host), Scenes.hdmiIndicators(host))
        if (!appsEnabled) {
            active = emptyMap()
            source = "disabled"
        } else if (plan and HomePlan.REFRESH_APPS != 0) {
            source = "waiting"
        }
        schedule()
        val changes = plan and (HomePlan.REFRESH_APPS or HomePlan.REFRESH_HDMI)
        if (changes != 0) refresh(changes)
    }

    fun schedule() {
        stop()
        if (appsEnabled && host.resumed) host.handler.postDelayed(scan, 420L)
    }

    fun stop() {
        generation++
        host.handler.removeCallbacks(scan)
    }

    fun bind(tile: MainActivity.AppTile, app: MainActivity.AppEntry) {
        tile.entry = app
        val port = app.inputTile?.port?.takeIf { hdmiEnabled && Inputs.hdmi(it) }
        val signal = tile.hdmiSignal
        if (signal != null && signal.port !== port) {
            signal.detach()
            tile.hdmiSignal = null
            tile.contentDescription = app.label
        }
        if (port != null) {
            if (tile.hdmiSignal == null) tile.hdmiSignal = HdmiSignal(port).also { it.attach(tile) }
            return
        }
        if (!appsEnabled || app.inputTile != null) {
            tile.indicator = HomePlan.OFF
            return
        }
        var state = indicator(app.pkg)
        val children = app.members
        if (children != null) {
            for (i in children.indices) {
                state = maxOf(state, indicator(children[i].pkg))
                if (state == HomePlan.PLAYING) break
            }
        }
        tile.indicator = state
    }

    private fun indicator(pkg: String?): Int {
        if (pkg == null || pkg == host.packageName) return HomePlan.OFF
        return maxOf(active[pkg] ?: HomePlan.OFF, MediaWatchService.sessionIndicator(pkg))
    }

    private fun update(v: View?, groups: Int) {
        if (v is MainActivity.AppTile) {
            val entry = v.entry ?: return
            val group = if (entry.inputTile != null) HomePlan.REFRESH_HDMI else HomePlan.REFRESH_APPS
            if (groups and group != 0) bind(v, entry)
        } else if (v is ViewGroup) {
            for (i in 0 until v.childCount) update(v.getChildAt(i), groups)
        }
    }

    private fun refresh(groups: Int) {
        for (tile in host.currentAppTiles()) update(tile, groups)
        if (groups and HomePlan.REFRESH_APPS != 0) update(host.menuLayer, groups)
    }

    fun refreshDots() {
        if (appsEnabled && host.resumed) refresh(HomePlan.REFRESH_APPS)
    }

    private fun publish(id: Int, found: Map<String, Int>, from: String) {
        if (generation != id || !appsEnabled || !host.resumed) return
        active = found
        source = from
        refreshDots()
    }

    private class Read(signals: AppSignals, val app: Context, val id: Int, val names: Array<String?>) : Runnable {
        val owner = WeakReference(signals)
        // Android TV 9 exposes this system API on some builds. Call only the
        // public method, only with usage access, and respect an unavailable API.
        // It resolves nonstandard process names as well as private services.
        private fun importance(): Map<String, Int>? {
            val access = app.getSystemService(AppOpsManager::class.java) ?: return null
            if (access.checkOpNoThrow(AppOpsManager.OPSTR_GET_USAGE_STATS, android.os.Process.myUid(),
                    app.packageName) != AppOpsManager.MODE_ALLOWED) return null
            val am = app.getSystemService(ActivityManager::class.java) ?: return null
            val method = ActivityManager::class.java.getMethod("getPackageImportance", String::class.java)
            val result = ArrayMap<String, Int>()
            for (name in names) {
                if (name == null) continue
                val state = HomePlan.indicator(method.invoke(am, name) as Int)
                if (state != HomePlan.OFF) result[name] = state
            }
            return result
        }

        private var diagnostic = "none"
        private fun processes(): String? {
            if (!LocalAdb.hasDumpPermission(app)) return null
            diagnostic = "start"
            val p = ProcessBuilder("/system/bin/dumpsys", "-t", "1", "activity", "oom").redirectErrorStream(true).start()
            try {
                p.inputStream.use { input ->
                    val bytes = ByteArray(32768)
                    var n = 0
                    while (n < bytes.size) {
                        val count = input.read(bytes, n, bytes.size-n)
                        if (count < 1) break
                        n += count
                    }
                    diagnostic = "bytes-$n"
                    return HomePlan.processes(bytes, n, android.os.Process.myUid()/100000)
                }
            } finally { p.destroy() }
        }

        override fun run() {
            if (names.size <= 64) {
                val states = try { importance() } catch (_: Exception) { null }
                if (states != null) {
                    publish(states, "importance")
                    return
                }
            }
            var from = "oom"
            var lines = try { processes() } catch (e: Exception) { diagnostic += "-" + e.javaClass.simpleName; null }
            if (lines == null) {
                from = "paired"
                lines = try { LocalAdb.processNames(app) } catch (_: Exception) { null }
            }
            if (lines == null) {
                from = "visible-$diagnostic"
                val live = StringBuilder()
                try {
                    for (p in app.getSystemService(ActivityManager::class.java)?.runningAppProcesses.orEmpty()) {
                        for (pkg in p.pkgList.orEmpty()) live.append(pkg).append('\n')
                    }
                } catch (_: RuntimeException) {}
                lines = live.toString()
            }
            // A process name alone doesn't tell us that it is doing work.
            val matches = HomePlan.running(lines, names)
            val found = ArrayMap<String, Int>()
            for (i in names.indices) if (matches[i]) names[i]?.let { found[it] = HomePlan.RESIDENT }
            publish(found, from)
        }

        private fun publish(found: Map<String, Int>, from: String) {
            val summary = from + " matched=" + found.size + "/" + names.count { it != null }
            owner.get()?.host?.handler?.post { owner.get()?.publish(id, found, summary) }
        }
    }
}
