// Ported to Kotlin and modified by dmamontov for tvOS Home.
package com.dmamontov.tvoshome

import android.content.Context
import android.media.AudioManager
import android.view.KeyEvent

/**
 * Navigation sounds using Android TV's own system sounds (the same clicks Google's home and
 * Settings use): a per-direction focus sound when moving and the key click on select and Back,
 * played at 60% of the normal sound-effect level. Settings -> Home -> Navigation sounds.
 */
object Clicks {
    const val VOLUME: Float = 0.6f
    private var audio: AudioManager? = null

    fun enabled(c: Context): Boolean {
        return c.getSharedPreferences("sounds", Context.MODE_PRIVATE).getBoolean("nav_sounds", false)
    }

    fun setEnabled(c: Context, on: Boolean) {
        c.getSharedPreferences("sounds", Context.MODE_PRIVATE).edit().putBoolean("nav_sounds", on).apply()
    }

    fun init(c: Context) {
        if (audio == null) audio = c.getApplicationContext().getSystemService<AudioManager>(AudioManager::class.java)
    }

    private fun play(c: Context, effect: Int) {
        init(c)
        if (audio != null && enabled(c)) audio!!.playSoundEffect(effect, VOLUME)
    }

    /** Focus moved: Android's focus sound for that direction. */
    fun move(c: Context, keyCode: Int) {
        val fx: Int
        when (keyCode) {
            KeyEvent.KEYCODE_DPAD_UP -> fx = AudioManager.FX_FOCUS_NAVIGATION_UP
            KeyEvent.KEYCODE_DPAD_DOWN -> fx = AudioManager.FX_FOCUS_NAVIGATION_DOWN
            KeyEvent.KEYCODE_DPAD_LEFT -> fx = AudioManager.FX_FOCUS_NAVIGATION_LEFT
            else -> fx = AudioManager.FX_FOCUS_NAVIGATION_RIGHT
        }
        play(c, fx)
    }

    /** Something was chosen. */
    fun select(c: Context) {
        play(c, AudioManager.FX_KEY_CLICK)
    }

    /** Back. */
    fun back(c: Context) {
        play(c, AudioManager.FX_KEY_CLICK)
    }
}
