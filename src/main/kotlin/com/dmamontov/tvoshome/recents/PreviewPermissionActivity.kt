package com.dmamontov.tvoshome

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.Bundle
import android.widget.Toast

/** Remember only the profile's preference. A session always gets a fresh Android grant. */
class PreviewPermissionActivity : Activity() {

    protected override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        if (RecentCapture.enabled() || PowerService.instance == null || !sameProfile()) {
            finish()
            return
        }
        attemptedProfile = getIntent().getStringExtra(PROFILE)
        if (state != null) return
        try {
            val manager = getSystemService<MediaProjectionManager>(MediaProjectionManager::class.java)
            val prompt = if (Build.VERSION.SDK_INT >= 34)
                manager.createScreenCaptureIntent(android.media.projection.MediaProjectionConfig.createConfigForDefaultDisplay())
            else
                manager.createScreenCaptureIntent()
            startActivityForResult(prompt, REQUEST)
        } catch (unavailable: RuntimeException) {
            failed(this)
            finish()
        }
    }

    protected override fun onActivityResult(request: Int, result: Int, grant: Intent?) {
        super.onActivityResult(request, result, grant)
        if (request != REQUEST || !sameProfile()) {
            finish()
            return
        }
        val approved = result == Activity.RESULT_OK && grant != null
        remember(this, approved)
        if (approved && PowerService.instance != null) {
            try {
                val service = Intent(this, RecentCapture::class.java).putExtra(RecentCapture.GRANT, grant)
                    .putExtra(PROFILE, getIntent().getStringExtra(PROFILE))
                if (Build.VERSION.SDK_INT >= 26)
                    startForegroundService(service)
                else
                    startService(service)
            } catch (denied: RuntimeException) {
                failed(this)
            }
        }
        finish()
    }

    private fun sameProfile(): Boolean {
        return matches(this, getIntent())
    }

    companion object {
        private const val REQUEST: Int = 1
        private const val PREFERENCE: String = "recent_screen_previews"
        private const val PROFILE: String = "preview_profile"
        private var attemptedProfile: String? = null

        fun remember(context: Context, on: Boolean) {
            Profiles.homePrefs(context).edit().putBoolean(PREFERENCE, on).apply()
        }

        fun request(c: Context, manual: Boolean) {
            if (RecentCapture.enabled() || PowerService.instance == null) return
            val profile = Profiles.selection(c).id
            if ((!manual && ((profile == attemptedProfile || !Profiles.homePrefs(c).getBoolean(PREFERENCE, true)))))
                return
            // A revoked projection or a startup error must not cause a prompt loop.
            attemptedProfile = profile
            try {
                c.startActivity(
                    Intent(c, PreviewPermissionActivity::class.java)
                        .putExtra(PROFILE, profile)
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_NO_ANIMATION)
                )
            } catch (unavailable: RuntimeException) {
                failed(c)
            }
        }

        fun matches(c: Context, intent: Intent): Boolean {
            return Profiles.selection(c).id == intent.getStringExtra(PROFILE)
        }

        private fun failed(c: Context) {
            Toast.makeText(
                c,
                I18n.s(c, "Screen previews unavailable", "Ekran önizlemesi kullanılamıyor"),
                Toast.LENGTH_SHORT
            ).show()
        }
    }
}
