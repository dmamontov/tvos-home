package com.dmamontov.tvoshome

import android.app.Activity
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Bundle
import android.speech.RecognizerIntent

/** On Android TV the window policy can consume Assist before the key service.
 * Only the system may invoke this component. No caller extras are forwarded. */
class AssistButtonActivity : Activity() {
    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        val action = intent.action
        finish()
        if (state != null || intent.flags and Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY != 0) return
        if (action != Intent.ACTION_ASSIST && action != "android.intent.action.VOICE_ASSIST" &&
            action != RecognizerIntent.ACTION_WEB_SEARCH) return
        ButtonMapper.systemAssist(applicationContext, false)
    }

    companion object {
        private fun registered(c: Context): Boolean = c.packageManager.getComponentEnabledSetting(
            ComponentName(c, AssistButtonActivity::class.java)) == PackageManager.COMPONENT_ENABLED_STATE_ENABLED

        fun enabled(c: Context) = if (TvAssist.supported(c)) TvAssist.active(c) else registered(c)

        fun setEnabled(c: Context, enable: Boolean): Boolean = try {
            val legacy = TvAssist.supported(c)
            val register = enable && !legacy
            if (registered(c) != register) {
                c.packageManager.setComponentEnabledSetting(ComponentName(c, AssistButtonActivity::class.java),
                    if (register) PackageManager.COMPONENT_ENABLED_STATE_ENABLED else PackageManager.COMPONENT_ENABLED_STATE_DEFAULT,
                    PackageManager.DONT_KILL_APP)
            }
            if (!enable) TvAssist.restore(c)
            else if (legacy) TvAssist.enable(c) else registered(c)
        } catch (_: RuntimeException) { false }
    }
}
