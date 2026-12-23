package com.dmamontov.tvoshome

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.ValueAnimator
import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import android.os.Build
import android.os.SystemClock
import android.view.View
import android.view.animation.AlphaAnimation
import android.view.animation.DecelerateInterpolator

/** One short, interruptible entrance on a real wake. Never starts an activity. */
internal class HomeWake(private val host: MainActivity) {
    private var deadline = 0L
    private var fade: ValueAnimator? = null

    fun screenOn() {
        cancel()
        if (!Scenes.smoothWake(host)) return
        deadline = SystemClock.uptimeMillis() + 1400L
        resume()
    }

    fun resume() {
        if (deadline == 0L || !host.resumed || !host.hasWindowFocus()) return
        val expires = deadline
        deadline = 0L
        val root = host.root ?: return
        if (SystemClock.uptimeMillis() > expires || root.width == 0 || host.idle || host.lockScreenActive ||
            host.ambientShowcase || host.pickerLayer != null || host.menuLayer != null || host.search != null ||
            RecentAppsOverlay.isShowing || ControlPanelOverlay.isShowing || ControlPanelOverlay.isScreenOffShowing ||
            (Build.VERSION.SDK_INT >= 26 && !ValueAnimator.areAnimatorsEnabled())) return

        val scene = host.sceneHome.takeIf { host.activeLook == Scenes.LOOK_SCENES }
        val dock = scene?.dockContainer ?: host.scroll
        val status = scene?.topRightRow ?: host.clockBox
        // View animations multiply existing alpha, so an expanded grid keeps its clock hidden.
        val ease = DecelerateInterpolator(1.5f)
        fun reveal(view: View?, delay: Long): AlphaAnimation? {
            if (view == null || !view.isShown || view.animation != null) return null
            return AlphaAnimation(0f, 1f).apply {
                interpolator = ease
                duration = 275
                startOffset = delay
                view.startAnimation(this)
            }
        }
        val tray = reveal(dock, 62)
        val clock = reveal(status, 132)
        val shade = ColorDrawable(Color.BLACK)
        shade.setBounds(0, 0, root.width, root.height)
        root.overlay.add(shade)
        val animation = ValueAnimator.ofInt(225, 0)
        fade = animation
        animation.duration = 430
        animation.interpolator = ease
        animation.addUpdateListener { shade.alpha = it.animatedValue as Int }
        animation.addListener(object : AnimatorListenerAdapter() {
            override fun onAnimationEnd(a: Animator) {
                root.overlay.remove(shade)
                if (tray != null && dock?.animation === tray) dock.clearAnimation()
                if (clock != null && status?.animation === clock) status.clearAnimation()
                fade = null
            }
        })
        animation.start()
    }

    fun cancel() {
        deadline = 0L
        fade?.cancel()
    }
}
