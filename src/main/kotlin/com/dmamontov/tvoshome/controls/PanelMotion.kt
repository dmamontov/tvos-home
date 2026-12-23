package com.dmamontov.tvoshome

import android.animation.ObjectAnimator
import android.content.Context
import android.graphics.drawable.Drawable
import android.view.View
import android.view.animation.PathInterpolator
import android.widget.FrameLayout
import android.widget.TextClock

/** The header stays at the safe area while the buttons open underneath it. */
class PanelMotion(context: Context, private val unit: Float, private val header: Int) : FrameLayout(context) {
    private val body: FrameLayout
    private val width: Int
    private var shade: ObjectAnimator? = null
    var clock: TextClock? = null
    var avatar: View? = null
    var title: View? = null
    var profiles: Boolean = false

    init {
        width = Math.round(unit * TvGrid.PANEL_WIDTH)
        setClipChildren(false)
        setClipToPadding(false)
        body = FrameLayout(context)
        body.setClipChildren(false)
        body.setClipToPadding(false)
        val lp = FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT)
        lp.topMargin = header
        addView(body, lp)
    }

    fun addCell(cell: View, lp: FrameLayout.LayoutParams) {
        if (lp.topMargin == 0)
            addView(cell, lp)
        else {
            lp.topMargin -= header
            body.addView(cell, lp)
        }
    }

    // Only the main controls are eligible. During the reveal and collapse
    // each glass tile is already a separate hardware texture on Android 9.
    fun useSeparateLayers() {
        if (android.os.Build.VERSION.SDK_INT > 28 || body.getChildCount() == 0) return
        for (i in 0 until body.getChildCount()) {
            if (body.getChildAt(i).getLayerType() != View.LAYER_TYPE_HARDWARE) return
        }
        body.forceHasOverlappingRendering(false)
    }

    // Home ends beside the avatar. The expanded clock starts at the
    // leading edge of the grid regardless of the number of enabled tabs.
    private fun clockTravel(): Float {
        val advance = clock!!.getPaint().measureText(clock!!.getText().toString())
        return (
            width.toFloat() - unit * (ControlPanelOverlay.PROFILE_INSET.toFloat() + 12.5f + 6f) -
                clock!!.getPaddingLeft().toFloat() - advance
            )
    }

    fun reveal(layer: FrameLayout, fromHome: Boolean, changeTab: Boolean) {
        if (!changeTab) shade = revealShade(layer)
        // Adjacent tabs share a header. Only travel from the home clock
        // during the initial reveal. The avatar is already on its final axis.
        if (fromHome && !changeTab && clock != null) {
            clock!!.setTranslationX(clockTravel())
            clock!!.animate().translationX(0f).setDuration(285).setInterpolator(OPEN).start()
            for (i in 0 until getChildCount()) {
                val tab = getChildAt(i)
                if (tab === clock || tab === avatar || tab === body) continue
                val fade = android.view.animation.AlphaAnimation(0f, 1f)
                fade.setStartOffset(85)
                fade.setDuration(135)
                tab.startAnimation(fade)
            }
        }
        body.setPivotX(width / 2f)
        body.setPivotY(header * 0.25f)
        body.setScaleX(if (changeTab) 0.94f else 0.74f)
        body.setScaleY(body.getScaleX())
        body.setAlpha(0f)
        if (changeTab) body.setTranslationX((if (profiles) 23 else -23) * unit)
        body.animate().scaleX(1f).scaleY(1f).translationX(0f).alpha(1f)
            .setDuration((if (changeTab) 210 else 285).toLong()).setInterpolator(if (changeTab) OPEN else EXPAND).start()
    }

    private fun refreshGlass() {
        // Each button samples the wallpaper at its final screen coordinates.
        for (i in 0 until body.getChildCount()) body.getChildAt(i).invalidate()
    }

    // Leave only the departing controls visible while the adjacent tab
    // slides in. The new panel owns input and the header immediately.
    fun depart(layer: FrameLayout, root: FrameLayout) {
        if (shade != null) shade!!.cancel()
        layer.setDescendantFocusability(android.view.ViewGroup.FOCUS_BLOCK_DESCENDANTS)
        layer.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS)
        layer.setBackground(null)
        for (i in 0 until getChildCount()) {
            val tab = getChildAt(i)
            if (tab !== body) {
                tab.clearAnimation()
                tab.setVisibility(View.INVISIBLE)
            }
        }
        body.animate().cancel()
        body.animate().translationX((if (profiles) 23 else -23) * unit).scaleX(0.94f).scaleY(0.94f)
            .alpha(0f).setDuration(145).setInterpolator(MainActivity.FOCUS_CURVE)
            .withEndAction({ root.removeView(layer) }).start()
    }

    fun collapse(layer: FrameLayout, root: FrameLayout) {
        shade = collapseShade(layer, shade)
        layer.setDescendantFocusability(android.view.ViewGroup.FOCUS_BLOCK_DESCENDANTS)
        for (i in 1 until layer.getChildCount()) {
            layer.getChildAt(i).animate().alpha(0f).setDuration(145).start()
        }
        body.animate().cancel()
        body.setPivotX(width / 2f)
        body.setPivotY(header * 0.25f)
        body.animate().scaleX(0.74f).scaleY(0.74f).alpha(0f).setDuration(175)
            .setInterpolator(android.view.animation.AccelerateInterpolator())
            .withEndAction({ root.removeView(layer) }).start()
        if (title != null) title!!.animate().alpha(0f).setDuration(120).start()
        if (clock != null) {
            for (i in 0 until getChildCount()) {
                val tab = getChildAt(i)
                if (tab === clock || tab === body) continue
                tab.clearAnimation()
                tab.animate().alpha(0f).setStartDelay((if (tab === avatar) 95 else 0).toLong())
                    .setDuration((if (tab === avatar) 75 else 50).toLong()).start()
            }
            // Clear the tabs before the clock crosses their positions.
            clock!!.animate().cancel()
            clock!!.animate().translationX(clockTravel()).setStartDelay(50)
                .setDuration(110).setInterpolator(MainActivity.EASE).start()
        }
    }

    protected override fun onDetachedFromWindow() {
        if (shade != null) shade!!.cancel()
        super.onDetachedFromWindow()
    }

    // Keep the parent attached, and animate only its content. The picker
    // expands from the selected button and collapses back to the same button.
    fun push(layer: FrameLayout, page: PanelMotion, anchor: View?, focus: View): Runnable {
        val at = intArrayOf(width / 2, header)
        if (anchor != null) center(anchor, at)
        body.animate().cancel()
        body.setPivotX(width / 2f)
        body.setPivotY((getLayoutParams().height - header) / 2f)
        body.animate().scaleX(0.79f).scaleY(0.79f).alpha(0f).setDuration(175)
            .withEndAction({ body.setVisibility(View.INVISIBLE) }).start()
        // All nested choices share the parent clock and tabs.
        page.title!!.setVisibility(View.INVISIBLE)
        layer.addView(page)
        val list = page.body
        // Expand around the actual selected option (including a checked
        // option on row two), rather than the centre of a two-column list.
        val target = focus.getLayoutParams() as FrameLayout.LayoutParams
        list.setPivotX(target.leftMargin + target.width / 2f)
        list.setPivotY(target.topMargin + target.height / 2f)
        val dx = at[0] - list.getPivotX()
        val dy = at[1].toFloat() - header.toFloat() - list.getPivotY()
        val start = if (anchor == null) 0.65f else Math.max(0.4f, anchor.getWidth() / target.width.toFloat())
        list.setTranslationX(dx)
        list.setTranslationY(dy)
        list.setScaleX(start)
        list.setScaleY(0.82f)
        list.setAlpha(0f)
        list.animate().translationX(0f).translationY(0f).scaleX(1f).scaleY(1f).alpha(1f)
            .setDuration(255).setInterpolator(OPEN).withEndAction(Runnable({ page.refreshGlass() })).start()
        focus.requestFocus()
        setDescendantFocusability(android.view.ViewGroup.FOCUS_BLOCK_DESCENDANTS)
        setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS)
        return Runnable {
            body.animate().cancel()
            body.setVisibility(View.VISIBLE)
            refreshGlass()
            setDescendantFocusability(android.view.ViewGroup.FOCUS_BEFORE_DESCENDANTS)
            setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_AUTO)
            if (anchor != null) anchor.requestFocus()
            page.setDescendantFocusability(android.view.ViewGroup.FOCUS_BLOCK_DESCENDANTS)
            page.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS)
            list.animate().cancel()
            list.animate().translationX(dx).translationY(dy).scaleX(start).scaleY(0.82f).alpha(0f)
                .setDuration(180).setInterpolator(MainActivity.EASE)
                .withEndAction({ layer.removeView(page) }).start()
            body.animate().scaleX(1f).scaleY(1f).alpha(1f).setDuration(225).setInterpolator(OPEN)
                .withEndAction(Runnable({ this.refreshGlass() })).start()
        }
    }

    companion object {
        private val OPEN: PathInterpolator = PathInterpolator(0.18f, 0.68f, 0.22f, 1f)
        private val EXPAND: PathInterpolator = PathInterpolator(0.24f, 0.32f, 0.21f, 1f)

        // Only the body moves. Sample each lens at its resting position even
        // on the first frame, while the body and focused cell are both scaled.
        fun glassOrigin(cell: View, out: IntArray): Boolean {
            val parent = cell.getParent()
            if (parent == null || !(parent.getParent() is PanelMotion)) return false
            val panel = parent.getParent() as PanelMotion
            if (parent !== panel.body) return false
            panel.getLocationOnScreen(out)
            out[0] += panel.body.getLeft() + cell.getLeft()
            out[1] += panel.body.getTop() + cell.getTop()
            return true
        }

        // Navigation uses final layout positions even during the first frames of
        // the reveal. A scaled button's screen location would bias the next key.
        fun center(cell: View?, point: IntArray) {
            val parent = cell!!.getParent()
            val inBody = parent != null && parent.getParent() is PanelMotion
            if (!(parent is PanelMotion) && !inBody) {
                cell.getLocationOnScreen(point)
                point[0] += cell.getWidth() / 2
                point[1] += cell.getHeight() / 2
                return
            }
            val lp = cell.getLayoutParams() as FrameLayout.LayoutParams
            point[0] = lp.leftMargin + (if (lp.width > 0) lp.width else cell.getWidth()) / 2
            point[1] = lp.topMargin + (if (lp.height > 0) lp.height else cell.getHeight()) / 2
            if (inBody) point[1] += (parent!!.getParent() as PanelMotion).header
        }

        // Both Control Center and Weather fade just the drawable. Fading the
        // whole layer requires a full-screen intermediate texture on older TVs.
        fun revealShade(layer: FrameLayout): ObjectAnimator {
            val dim = layer.getBackground()
            dim.setAlpha(0)
            val fade = ObjectAnimator.ofInt(dim, "alpha", 0, 255)
            fade.setDuration((if (android.os.Build.VERSION.SDK_INT <= 28) 150 else 195).toLong()).start()
            return fade
        }

        fun collapseShade(layer: FrameLayout, entering: ObjectAnimator?, forecast: Boolean = false): ObjectAnimator? {
            if (entering != null) entering.cancel()
            val dim = layer.getBackground()
            if (dim == null) return null
            // ColorDrawable reports effective opacity, whereas setAlpha() takes a
            // multiplier. A quick Back must resume from the actual reveal progress.
            val opacity = if (entering != null && entering.getAnimatedValue() is Int)
                entering.getAnimatedValue() as Int
            else
                255
            val fade = ObjectAnimator.ofInt(dim, "alpha", opacity, 0)
            // With an opaque backdrop the first part of the forecast zoom
            // can run while Home is still culled. Leave the full 120 ms fade
            // inside the existing 185 ms exit. Quick reversals start immediately.
            if (forecast && android.os.Build.VERSION.SDK_INT <= 28 && opacity == 255 &&
                dim is MainActivity.PanelBackdrop && dim.alpha == 255
            ) fade.startDelay = 48L
            fade.setDuration((if (android.os.Build.VERSION.SDK_INT <= 28) 120 else 170).toLong()).start()
            return fade
        }
    }
}
