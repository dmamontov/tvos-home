package com.dmamontov.tvoshome

import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ResolveInfo
import java.util.ArrayList
import java.util.Arrays

/** Resolve the first launchable activity per package, preferring TV activities.
 * Keep package names between queries, never the previous list of Android objects. */
object LaunchCatalog {

    fun interface Visitor {
        fun accept(info: ResolveInfo, leanback: Boolean)
    }

    // Return whether the device provided its own Settings entry. The home
    // screen adds the existing fallback shortcut only when it was absent.
    fun visit(owner: Context, pm: PackageManager, visitor: Visitor): Boolean {
        var previous = arrayOf<String>(owner.getPackageName())
        var settings = false
        for (pass in 0..1) {
            val leanback = pass == 0
            val category = if (leanback) Intent.CATEGORY_LEANBACK_LAUNCHER else Intent.CATEGORY_LAUNCHER
            val apps = pm.queryIntentActivities(Intent(Intent.ACTION_MAIN).addCategory(category), 0)
            if (apps == null || apps.isEmpty()) continue
            val prefix = previous.size
            val names = Arrays.copyOf<String>(previous, prefix + apps.size)
            for (i in apps.indices) {
                val info = apps.get(i)
                if (info != null && info.activityInfo != null) names[prefix + i] = info.activityInfo.packageName
            }
            val fresh = CatalogOrder.extras(names, prefix)
            for (i in fresh!!.indices) {
                val pkg = names[prefix + i]
                if (!fresh[i] || pkg == null) continue
                visitor.accept(apps.get(i), leanback)
                if (MainActivity.TV_SETTINGS == pkg) settings = true
            }
            previous = names
        }
        return settings
    }

    class Target(val label: String, val pkg: String)

    fun targets(owner: Context): List<Target> {
        val pm = owner.getPackageManager()
        val targets = ArrayList<Target>()
        visit(owner, pm, { info, leanback -> targets.add(Target(info.loadLabel(pm).toString(), info.activityInfo.packageName)) })
        targets.sortWith({ a, b -> a.label.compareTo(b.label, ignoreCase = true) })
        return targets
    }
}
