package com.dmamontov.tvoshome

import android.content.Context
import android.os.Handler
import android.view.KeyEvent

/** Only allocated for a configured Back. Never retain an Activity or service across taps. */
internal class BackGesture(
    private val app: Context,
    private val handler: Handler,
    private val owner: Int,
    private val device: Int
) : Runnable {
    companion object {
        private const val HOME = -2

        fun window(): Int? {
            if (RecentAppsOverlay.isShowing || ControlPanelOverlay.isShowing ||
                ControlPanelOverlay.isScreenOffShowing) return null
            val home = MainActivity.activeInstance
            if (home == null || !home.resumed) return PowerService.instance?.backWindow()
            if (!home.hasWindowFocus() || home.currentFocus !is MainActivity.AppTile ||
                home.menuLayer != null || home.pickerLayer != null || home.moveIndex >= 0 ||
                home.idle || home.ambientShowcase || home.lockScreenActive || home.folderMode ||
                home.swallowUp || home.replayingBack) return null
            return HOME
        }
    }

    private var count = 0
    private var downAt = -1L
    private var lastUp = -1L
    private var held = false

    fun matches(event: KeyEvent) = event.deviceId == device && downAt == event.downTime

    fun continues(window: Int, event: KeyEvent) = owner == window && device == event.deviceId &&
        downAt < 0 && event.eventTime - lastUp in 0..ButtonMapper.MULTI_TAP_WINDOW_MS

    fun press(event: KeyEvent) {
        handler.removeCallbacks(this)
        downAt = event.downTime
        count++
        if (owner == HOME) MainActivity.activeInstance?.let {
            it.resetIdle()
            MainActivity.navSound(it, event)
        }
        handler.postAtTime(this, downAt + MainActivity.BACK_HOLD_MS)
    }

    fun release(event: KeyEvent) {
        handler.removeCallbacks(this)
        if (event.isCanceled || held) {
            ButtonMapper.cancelBack()
            return
        }
        lastUp = event.eventTime
        val longPress = lastUp - downAt >= MainActivity.BACK_HOLD_MS
        downAt = -1L
        resolve(false, longPress)
    }

    override fun run() {
        // A timer while pressed is a hold. A timer between releases ends the sequence.
        try {
            held = downAt >= 0
            resolve(!held, held)
        } catch (_: Exception) {
            ButtonMapper.cancelBack()
        }
    }

    private fun resolve(timeout: Boolean, longPress: Boolean) {
        if (owner != window()) {
            ButtonMapper.cancelBack()
            return
        }
        val code = KeyEvent.KEYCODE_BACK
        val one = ButtonMapper.getTarget(app, code, 1).orEmpty()
        val two = ButtonMapper.getTarget(app, code, 2).orEmpty()
        val three = ButtonMapper.getTarget(app, code, 3).orEmpty()
        val mask = (if (one.isEmpty()) 0 else 1) or (if (two.isEmpty()) 0 else 2) or
            (if (three.isEmpty()) 0 else 4)
        val result = RemoteTaps.back(mask, count, timeout, longPress)
        if (result < 0) {
            handler.postAtTime(this, lastUp + ButtonMapper.MULTI_TAP_WINDOW_MS)
            return
        }
        // Keep a held key until its matching release so Search never receives an orphan Up.
        if (!held) ButtonMapper.cancelBack()
        val target = when (result) {
            1 -> one
            2 -> two
            3 -> three
            else -> ""
        }
        when {
            result == 0 -> return
            target.isNotEmpty() && target != ButtonMapper.TARGET_KEYCODE_PREFIX + code ->
                ButtonMapper.executeTarget(app, target)
            owner != HOME -> ButtonMapper.sendKeyCode(app, code)
            result == RemoteTaps.HELD_BACK -> MainActivity.activeInstance?.showSearch(null)
            else -> MainActivity.activeInstance?.replayBack(
                KeyEvent(KeyEvent.ACTION_DOWN, code), KeyEvent(KeyEvent.ACTION_UP, code))
        }
    }
}
