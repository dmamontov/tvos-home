// Ported to Kotlin and modified by dmamontov for tvOS Home.
package com.dmamontov.tvoshome.present

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import com.dmamontov.tvoshome.MainActivity

/**
 * Starts tvOS Home (or presentation mode) as early as possible when the TV boots up.
 * Supports Direct Boot (LOCKED_BOOT_COMPLETED) and multi-stage foreground re-assertion
 * for Chinese OEM TVs where the stock home app cannot be disabled and launches at startup.
 */
class BootReceiver : BroadcastReceiver() {

    public override fun onReceive(context: Context, intent: Intent?) {
        if (intent == null || intent.getAction() == null) return
        val a = intent.getAction()
        val isBootEvent = (
            Intent.ACTION_LOCKED_BOOT_COMPLETED == a ||
                Intent.ACTION_BOOT_COMPLETED == a ||
                "android.intent.action.QUICKBOOT_POWERON" == a ||
                "com.htc.intent.action.QUICKBOOT_POWERON" == a ||
                (Intent.ACTION_USER_PRESENT == a && SystemClock.elapsedRealtime() < 150_000L)
            )

        if (!isBootEvent && Intent.ACTION_MY_PACKAGE_REPLACED != a) {
            return
        }
        try {
            Presenter.ensureRunning(context)
        } catch (ignored: Throwable) {}

        if (isBootEvent) {
            try {
                if (Presenter.enabled(context) && Presenter.startOnBoot(context)) {
                    Presenter.open(context)
                    return
                }
            } catch (ignored: Throwable) {}

            if (isLaunchOnBootEnabled(context)) {
                triggerFastBootSequenceIfNeeded(context)
            }
        }
    }

    companion object {

        private const val PREF_BOOT: String = "boot_prefs"
        private const val KEY_LAUNCH_ON_BOOT: String = "launch_on_boot"

        @Volatile private var bootLaunchTriggeredThisSession: Boolean = false

        private fun getDeviceBootPrefs(c: Context?): SharedPreferences {
            if (Build.VERSION.SDK_INT >= 24) {
                try {
                    val dpCtx = c!!.createDeviceProtectedStorageContext()
                    return dpCtx.getSharedPreferences(PREF_BOOT, Context.MODE_PRIVATE)
                } catch (ignored: Throwable) {}
            }
            return c!!.getSharedPreferences(PREF_BOOT, Context.MODE_PRIVATE)
        }

        fun isLaunchOnBootEnabled(c: Context?): Boolean {
            if (c == null) return false
            try {
                val dp = getDeviceBootPrefs(c)
                if (dp.contains(KEY_LAUNCH_ON_BOOT)) {
                    return dp.getBoolean(KEY_LAUNCH_ON_BOOT, false)
                }
            } catch (ignored: Throwable) {}

            try {
                val `val` = c.getSharedPreferences(PREF_BOOT, Context.MODE_PRIVATE)
                    .getBoolean(KEY_LAUNCH_ON_BOOT, false)
                if (`val`) {
                    getDeviceBootPrefs(c).edit().putBoolean(KEY_LAUNCH_ON_BOOT, true).apply()
                }
                return `val`
            } catch (ignored: Throwable) {
                return false
            }
        }

        fun setLaunchOnBootEnabled(c: Context?, enabled: Boolean) {
            if (c == null) return
            try {
                c.getSharedPreferences(PREF_BOOT, Context.MODE_PRIVATE)
                    .edit()
                    .putBoolean(KEY_LAUNCH_ON_BOOT, enabled)
                    .apply()
            } catch (ignored: Throwable) {}

            try {
                getDeviceBootPrefs(c)
                    .edit()
                    .putBoolean(KEY_LAUNCH_ON_BOOT, enabled)
                    .apply()
            } catch (ignored: Throwable) {}
        }

        fun launchHomeImmediately(context: Context?) {
            if (context == null) return
            try {
                val i = MainActivity.homeIntent(context)
                i.addFlags(
                    (
                        Intent.FLAG_ACTIVITY_NEW_TASK
                            or Intent.FLAG_ACTIVITY_CLEAR_TOP
                            or Intent.FLAG_ACTIVITY_SINGLE_TOP
                            or Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED
                            or Intent.FLAG_ACTIVITY_NO_ANIMATION
                        )
                )
                context.startActivity(i)
            } catch (ignored: Throwable) {}
        }

        fun triggerFastBootSequenceIfNeeded(context: Context?) {
            if (context == null || !isLaunchOnBootEnabled(context)) return
            if (SystemClock.elapsedRealtime() > 180_000L && bootLaunchTriggeredThisSession) return
            bootLaunchTriggeredThisSession = true
            val appCtx = context.getApplicationContext()
            launchHomeImmediately(appCtx)
            val h = Handler(Looper.getMainLooper())
            // Multi-stage rapid re-assertion so if an OEM/Chinese TV stock home app starts slightly later
            // during boot, tvOS Home immediately takes the foreground on top of it.
            val delays = longArrayOf(500L, 1400L, 2800L, 5000L)
            for (d in delays) {
                h.postDelayed({ launchHomeImmediately(appCtx) }, d)
            }
        }
    }
}
