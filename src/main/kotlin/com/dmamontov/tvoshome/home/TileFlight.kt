package com.dmamontov.tvoshome

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.ValueAnimator
import android.graphics.*
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.Drawable
import android.os.SystemClock
import android.view.View
import android.view.animation.LinearInterpolator

/** WindowManager owns the real app transition. Draw a brief continuation of the
 * tile behind it, borrowing its existing face without capturing either window. */
internal class TileFlight(private val host: MainActivity) {
    private var key: String? = null
    private var profile: String? = null
    private var started = 0L
    private var paused = false
    var returns = 0
        private set
    private var animation: ValueAnimator? = null
    private val forget = Runnable { if (!paused) clear() }

    fun start(tile: View, app: MainActivity.AppEntry) {
        clear()
        if (android.os.Build.VERSION.SDK_INT >= 26 && !ValueAnimator.areAnimatorsEnabled()) return
        key = app.key ?: return
        profile = Profiles.selection(host).id
        started = SystemClock.elapsedRealtime()
        host.handler.postDelayed(forget, 2400L)
        draw(tile, app, true)
    }

    fun pause() {
        host.handler.removeCallbacks(forget)
        paused = key != null
        animation?.cancel()
    }

    fun clear() {
        host.handler.removeCallbacks(forget)
        animation?.cancel()
        key = null
        profile = null
        paused = false
    }

    fun resume() {
        val target = key ?: return
        val valid = paused && profile == Profiles.selection(host).id &&
            SystemClock.elapsedRealtime() - started < 6 * 3600_000L
        clear()
        if (!valid || host.pickerLayer != null || host.menuLayer != null || RecentAppsOverlay.isShowing) return
        // Wait for a rebuilt grid's layout, without holding a detached view across activities.
        host.root?.postOnAnimation {
            if (!host.resumed || host.isDestroyed || key != null || host.menuLayer != null ||
                host.pickerLayer != null || ControlPanelOverlay.isShowing || RecentAppsOverlay.isShowing) return@postOnAnimation
            val tiles = host.currentAppTiles()
            for (view in tiles) {
                val entry = (view as? MainActivity.AppTile)?.entry ?: continue
                val source = if (entry.key == target) entry else entry.members?.firstOrNull { it.key == target } ?: continue
                if (view.isShown) draw(view, source, false)
                break
            }
        }
    }

    private fun draw(tile: View, entry: MainActivity.AppEntry, opening: Boolean) {
        val root = host.root ?: return
        val area = Rect()
        if (!tile.isAttachedToWindow || !tile.getGlobalVisibleRect(area) || area.isEmpty ||
            root.width == 0 || root.height == 0) return
        val point = IntArray(2)
        root.getLocationInWindow(point)
        area.offset(-point[0], -point[1])
        val image = entry.dockArt ?: (entry.banner as? BitmapDrawable)?.bitmap ?: entry.restored?.get()
        val face = Face(image?.takeUnless { it.isRecycled }, entry.color, area)
        face.setBounds(0, 0, root.width, root.height)
        face.progress = if (opening) 1f else 0f
        root.overlay.add(face)
        if (!opening) ++returns
        val animator = ValueAnimator.ofFloat(0f, 1f)
        animation = animator
        animator.duration = if (opening) 185L else 265L
        animator.interpolator = LinearInterpolator()
        animator.addUpdateListener {
            val t = it.animatedFraction
            face.progress = if (opening) 1f - t else t
            face.invalidateSelf()
        }
        animator.addListener(object : AnimatorListenerAdapter() {
            override fun onAnimationEnd(a: Animator) {
                root.overlay.remove(face)
                if (animation === a) animation = null
            }
        })
        animator.start()
    }

    private class Face(val image: Bitmap?, color: Int, val tile: Rect) : Drawable() {
        private val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
        private val matrix = Matrix()
        private val f = FloatArray(6)
        var progress = 0f
        init {
            paint.color = color or Color.BLACK
            if (image != null) paint.shader = BitmapShader(image, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP)
        }
        override fun draw(c: Canvas) {
            HomePlan.frame(f, progress, tile.left.toFloat(), tile.top.toFloat(), tile.width().toFloat(),
                tile.height().toFloat(), bounds.width().toFloat(), bounds.height().toFloat())
            if (image != null) {
                if (image.isRecycled) return
                val scale = minOf(f[2], tile.width() * 1.8f) / image.width
                matrix.setScale(scale, scale)
                matrix.postTranslate(f[0] + (f[2]-scale*image.width)*.5f, f[1] + (f[3]-scale*image.height)*.5f)
                paint.shader.setLocalMatrix(matrix)
            }
            paint.alpha = (f[4] * 255f).toInt()
            val r = f[5] * Ui.CARD_RADIUS
            c.drawRoundRect(f[0], f[1], f[0]+f[2], f[1]+f[3], r, r, paint)
        }
        override fun getOpacity() = PixelFormat.TRANSLUCENT
        override fun setAlpha(alpha: Int) { paint.alpha = alpha }
        override fun setColorFilter(filter: ColorFilter?) { paint.colorFilter = filter }
    }
}
