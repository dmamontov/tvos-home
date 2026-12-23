// Ported to Kotlin and modified by dmamontov for tvOS Home.
package com.dmamontov.tvoshome

import android.animation.ObjectAnimator
import android.app.ActivityManager
import android.app.usage.UsageStats
import android.app.usage.UsageStatsManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.content.pm.ActivityInfo
import android.content.pm.PackageManager
import android.content.pm.ResolveInfo
import android.graphics.Bitmap
import android.graphics.BlurMaskFilter
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Outline
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.Point
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.text.TextUtils
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.view.ViewOutlineProvider
import android.view.WindowManager
import android.view.animation.AccelerateInterpolator
import android.view.animation.PathInterpolator
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import java.util.ArrayList
import java.util.Collections
import java.util.Locale

/**
 * tvOS Recent Apps Manager / App Switcher overlay (ported from tvOS_2.0.3-standard-release)
 * with blurry Liquid Glass UI. Can be opened over ANY app via Button Mapper
 * ({@link WindowManager.LayoutParams#TYPE_ACCESSIBILITY_OVERLAY}) or on the Home Screen.
 */
object RecentAppsOverlay {

    private var activeWm: WindowManager? = null
    private var activeRoot: DeckLayer? = null
    private var returnFocus: View? = null
    private var activeScroll: HorizontalScrollView? = null
    private var activeRow: LinearLayout? = null
    private var activeRamText: TextView? = null
    private var activeRamTrack: View? = null
    private var activeRamFill: View? = null
    private var activeEmptyView: View? = null
    private var activeHintView: View? = null
    private var scrollAnimator: ObjectAnimator? = null
    private var currentScrollX: Int = 0
    private var cachedShadowBmp: Bitmap? = null

    // Only static artwork, never the MediaController, live cover or an
    // Activity. Bound reuse to the first four pictures (under 3 MiB).
    private val previewCache: android.util.LruCache<String, Bitmap> = android.util.LruCache<String, Bitmap>(4)

    private val MAIN: Handler = Handler(Looper.getMainLooper())
    private val SCROLL_EASE: PathInterpolator = PathInterpolator(0.22f, 1f, 0.36f, 1f)
    private val DECK_MS: Int = if (android.os.Build.VERSION.SDK_INT <= 28) 315 else 365

    val isShowing: Boolean
        get() {
            return activeRoot != null
        }

    private val APP_CATEGORIES: Array<String> = arrayOf<String>(Intent.CATEGORY_LEANBACK_LAUNCHER, Intent.CATEGORY_LAUNCHER)

    private val cardLayout: FloatArray = FloatArray((RecentFrames.LIMIT + 1) * 4)

    private val trimPosters: Runnable = Runnable {
        if (activeRoot == null || activeRow == null || activeScroll == null || activeScroll!!.getWidth() == 0) return@Runnable
        val focus = activeRow!!.indexOfChild(activeRow!!.getFocusedChild())
        if (focus < 0) return@Runnable
        val anchor = Math.min(focus, activeRow!!.getChildCount() - 2)
        for (i in 0 until activeRow!!.getChildCount()) {
            val child = activeRow!!.getChildAt(i)
            if (!(child.getTag() is RecentAppItem) || child.getWidth() == 0) continue
            if (activeRoot!!.warm(i - anchor, activeScroll!!.getWidth(), child.getWidth())) continue
            // A delayed animation or removal can leave the card on screen.
            if ((child.getAlpha() == 0f || (child.getX() - activeScroll!!.getScrollX() > activeScroll!!.getWidth() + child.getWidth() * .1f)))
                (child.getTag() as RecentAppItem).dropPoster()
        }
    }

    // Only the top child may suppress Home. An exiting deck has already
    // given input back and can overlap a new one during a rapid reopen.
    private open class DeckLayer(context: Context) : FrameLayout(context) {
        var coversHome: Boolean = false
        var closingAll: Boolean = false
        var screenWidth: Int = 0
        var cardWidth: Int = 0
        var lastWarm: Int = 0
        val previews: RecentPreview.Deck = RecentPreview.Deck()
        fun warm(relative: Int, screen: Int, width: Int): Boolean {
            return if (screen == screenWidth && width == cardWidth)
                relative >= -3 && relative <= lastWarm
            else
                TvGrid.warmPreview(relative, screen, width)
        }
        fun cover(cover: Boolean) {
            if (coversHome == cover) return
            coversHome = cover
            if (getParent() is ViewGroup) (getParent() as ViewGroup).invalidate()
        }
    }

    @Synchronized fun trimPreviews() {
        previewCache.evictAll()
        cachedShadowBmp = null
    }

    private class RecentAppItem {
        val motion = DeckMotion()
        var pkg: String? = null
        var label: String? = null
        var component: ComponentName? = null
        var banner: Drawable? = null
        var icon: Drawable? = null
        var home: MainActivity.AppEntry? = null
        var preview: RecentPreview? = null
        var badge: Bitmap? = null
        var posterKey: String? = null

        fun warmPoster(ahead: Boolean) {
            preview!!.nearStack(true)
            if (preview!!.hasPoster()) return
            var art: Bitmap? = if (posterKey == null) null else previewCache.get(posterKey)
            if (art == null) {
                if (ahead) {
                    preview!!.preloadPoster(badge)
                    return
                }
                art = renderPreview(badge)
                if (posterKey != null) previewCache.put(posterKey, art)
            }
            preview!!.setPoster(art)
        }

        fun dropPoster() {
            preview!!.nearStack(false)
            if (posterKey != null) previewCache.remove(posterKey)
            // RenderThread may still be reading the last display list.
            preview!!.setPoster(null)
        }
    }

    fun toggle(c: Context) {
        if (isShowing) {
            dismiss()
            return
        }
        ControlPanelOverlay.dismiss()
        show(c)
    }

    fun show(c: Context) {
        if (isShowing) {
            dismiss()
        }
        ControlPanelOverlay.dismiss()
        val svc = PowerService.instance
        if (svc != null) {
            try {
                showWindowOverlay(svc)
                return
            } catch (ignored: Exception) {}
        }
        val host = MainActivity.activeInstance
        if (host != null && host.resumed) {
            host.runOnUiThread({ if (host === MainActivity.activeInstance && host.resumed) showInActivity(host) })
            return
        }
        val i = MainActivity.homeIntent(c)
            .putExtra("panel", "recents")
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
        try {
            c.startActivity(i)
        } catch (ignored: Exception) {}
    }

    fun dismiss() {
        dismiss(false)
    }

    private fun dismiss(returningHome: Boolean) {
        MAIN.removeCallbacksAndMessages(null)
        // A service overlay may open and close while Home stays hidden, so
        // Activity.onTrimMemory won't necessarily run again. Keep rapid reopens fast.
        MAIN.postDelayed({ if (activeRoot == null) trimPreviews() }, 5000)
        if (scrollAnimator != null) {
            scrollAnimator!!.cancel()
            scrollAnimator = null
        }
        if (activeRoot != null) {
            MainActivity.activeInstance?.appSignals?.schedule()
            val root = activeRoot
            val wm = activeWm
            val from = returnFocus
            returnFocus = null
            val deck = activeScroll
            activeRoot = null
            activeWm = null
            activeScroll = null
            activeRow = null
            activeRamText = null
            activeRamTrack = null
            activeRamFill = null
            activeEmptyView = null
            activeHintView = null
            if (wm != null) {
                try {
                    wm.removeViewImmediate(root)
                } catch (ignored: Exception) {}
            } else if (root!!.getParent() is ViewGroup) {
                try {
                    val parent = root.getParent() as ViewGroup
                    parent.invalidate()
                    if (returningHome && root.isAttachedToWindow()) {
                        // Release input immediately. A rapid reopen creates a
                        // different layer and cannot be removed by this exit.
                        root.setDescendantFocusability(ViewGroup.FOCUS_BLOCK_DESCENDANTS)
                        root.setFocusable(false)
                        root.setClickable(false)
                        root.animate().cancel()
                        // On older TVs let the stack lift and start fading
                        // while the field still covers Home. Most of the
                        // following reveal then costs a single solid tint.
                        val lead = if (Build.VERSION.SDK_INT <= 28 && root.coversHome) 118 else 0
                        if (deck != null && lead > 0) {
                            deck.animate().cancel()
                            deck.animate().alpha(0f).scaleX(1.07f).scaleY(1.07f)
                                .setDuration(lead.toLong()).setInterpolator(AccelerateInterpolator(1.12f)).start()
                        } else {
                            root.animate().scaleX(1.065f).scaleY(1.065f)
                        }
                        root.animate().alpha(0f).setStartDelay(lead.toLong()).setDuration((175 - lead).toLong())
                            .setInterpolator(MainActivity.FOCUS_CURVE)
                            .withStartAction({
                                if (lead > 0 && deck != null) deck.setVisibility(View.INVISIBLE)
                                root.cover(false)
                            })
                            .withEndAction({ parent.removeView(root) }).start()
                    } else
                        parent.removeView(root)
                    if (root.getContext() is MainActivity) {
                        val host = root.getContext() as MainActivity
                        if (host.resumed && host.pickerLayer == null && host.menuLayer == null)
                            host.restoreHomeFocus(from)
                    }
                } catch (ignored: Exception) {}
            }
        }
    }

    /** Records an app package as recently opened/used (newest first, up to 12 apps). */
    fun recordAppUsed(c: Context?, pkg: String?): Boolean {
        if (c == null || pkg == null || pkg.isEmpty()) return false
        val myPkg = c.getPackageName()
        if ((
            pkg == myPkg ||
                pkg == "com.android.systemui" ||
                pkg.startsWith("com.google.android.inputmethod") ||
                pkg.startsWith("com.android.inputmethod")
            )
        ) {
            return false
        }
        if (!isLaunchableApp(c, pkg)) return false

        // 1. Update SharedPreferences("recents") order & clear any old closed_ timestamp
        val recSp = c.getSharedPreferences("recents", Context.MODE_PRIVATE)
        val saved = recSp.getString("order", "")
        val order = RecentOrder.update(saved, pkg, true)
        val closed = "closed_" + pkg
        if (order != saved || recSp.contains(closed))
            recSp.edit().putString("order", order).remove(closed).apply()
        updateCleanList(c, pkg, true)
        return true
    }

    fun updateCleanList(c: Context?, pkg: String?, add: Boolean) {
        val clean = c!!.getSharedPreferences("clean", Context.MODE_PRIVATE)
        val saved = clean.getString("recent", "")
        val updated = RecentOrder.update(saved, pkg, add)
        if (updated != saved) clean.edit().putString("recent", updated).apply()
    }

    private fun isLaunchableApp(c: Context?, pkg: String?): Boolean {
        try {
            val pm = c!!.getPackageManager()
            if (pm.getLeanbackLaunchIntentForPackage(pkg!!) != null) return true
            if (pm.getLaunchIntentForPackage(pkg) != null) return true
        } catch (ignored: Exception) {}

        return false
    }

    private fun resolveRecentItems(c: Context?, maxCount: Int): List<RecentAppItem> {
        // The same package can appear in all three sources. Resolve each
        // at most once, reusing Home's package and artwork data when present.
        val result = ArrayList<RecentAppItem>(maxCount)
        var home: MainActivity? = if (c is MainActivity) c as MainActivity? else MainActivity.activeInstance
        if (home != null && (!home.resumed || home.isDestroyed())) home = null
        val pm = c!!.getPackageManager()
        val myPkg = c.getPackageName()
        val recSp = c.getSharedPreferences("recents", Context.MODE_PRIVATE)

        val savedOrder = recSp.getString("order", "")
        val cleanOrder = c.getSharedPreferences("clean", Context.MODE_PRIVATE).getString("recent", "")
        val candidates = RecentOrder.candidates(savedOrder, cleanOrder, myPkg)
        var secondary = false
        var attempted = 0
        for (pkg in candidates) {
            if (pkg == null) {
                secondary = true
                continue
            }
            if (secondary && recSp.getLong("closed_" + pkg!!, 0L) > 0) continue
            candidates[attempted++] = pkg
            addRecent(result, pm, pkg, homeEntry(home, pkg))
            if (result.size >= maxCount) return result
        }

        // 3. UsageStatsManager (matches I4.M in tvOS_2.0.3-standard-release)
        try {
            val usm = c.getSystemService(Context.USAGE_STATS_SERVICE) as UsageStatsManager?
            if (usm != null) {
                val now = System.currentTimeMillis()
                val weekAgo = now - 604800000L
                val stats = usm.queryUsageStats(UsageStatsManager.INTERVAL_BEST, weekAgo, now)
                if (stats != null && !stats.isEmpty()) {
                    val times = LongArray(stats.size)
                    val packages = arrayOfNulls<String>(times.size)
                    var index = 0
                    for (us in stats) {
                        ++index
                        val last = us.getLastTimeUsed()
                        if (last <= 0 || us.getTotalTimeInForeground() <= 0) continue
                        val pkg = us.getPackageName()
                        if (pkg == null || pkg == myPkg) continue
                        packages[index - 1] = pkg
                        times[index - 1] = last
                    }
                    for (pos in RecentOrder.byUsage(times, packages, candidates, attempted)) {
                        val pkg = packages[pos]
                        if (times[pos] <= recSp.getLong("closed_" + pkg, 0L)) continue
                        addRecent(result, pm, pkg, homeEntry(home, pkg))
                        if (result.size >= maxCount) break
                    }
                }
            }
        } catch (ignored: Exception) {}

        return result
    }

    // The shelf holds at most twelve items. Reuse Home's existing collection
    // instead of building a second map of every installed app on each opening.
    private fun homeEntry(home: MainActivity?, pkg: String?): MainActivity.AppEntry? {
        if (home == null) return null
        var found: MainActivity.AppEntry? = null
        for (e in home.all.values) {
            if (pkg == e.pkg && e.launch != null && e.launch!!.getComponent() != null) found = e
        }
        return found
    }

    private fun addRecent(
        items: MutableList<RecentAppItem>,
        pm: PackageManager,
        pkg: String?,
        entry: MainActivity.AppEntry?
    ) {
        if ((
            entry == null || (!entry.hasBanner() && entry.icon == null) ||
                pkg != entry.launch!!.getComponent()!!.getPackageName()
            )
        ) {
            val item = resolvePackage(pm, pkg)
            if (item != null) items.add(item)
            return
        }
        val item = RecentAppItem()
        item.home = entry
        item.pkg = pkg
        item.component = entry.launch!!.getComponent()
        item.icon = entry.icon
        item.label = entry.label
        items.add(item)
    }

    private fun resolvePackage(pm: PackageManager, pkg: String?): RecentAppItem? {
        try {
            for (cat in APP_CATEGORIES) {
                val q = Intent(Intent.ACTION_MAIN).addCategory(cat).setPackage(pkg)
                val list = pm.queryIntentActivities(q, 0)
                if (list != null && !list.isEmpty()) {
                    val ri = list.get(0)
                    val ai = ri.activityInfo
                    if (ai == null) continue
                    val item = RecentAppItem()
                    item.pkg = pkg
                    item.label = (ri.loadLabel(pm)).toString()
                    item.component = ComponentName(pkg!!, ai.name)
                    var banner: Drawable? = ai.loadBanner(pm)
                    if (banner == null && ai.applicationInfo != null) {
                        banner = ai.applicationInfo.loadBanner(pm)
                    }
                    item.banner = banner
                    if (banner == null) item.icon = ri.loadIcon(pm)
                    return item
                }
            }
        } catch (ignored: Exception) {}

        return null
    }

    private fun showWindowOverlay(svcCtx: Context?) {
        val wm = svcCtx!!.getSystemService(Context.WINDOW_SERVICE) as WindowManager?
        if (wm == null) return

        val screen = Ui.screen(svcCtx)
        val screenW = screen.x
        val screenH = screen.y
        val unit = Ui.unit(svcCtx)

        val layer = buildRecentsLayer(svcCtx, screenW, screenH, unit)

        val wlp = WindowManager.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
            (
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN
                    or WindowManager.LayoutParams.FLAG_WATCH_OUTSIDE_TOUCH
                    or WindowManager.LayoutParams.FLAG_BLUR_BEHIND
                ),
            PixelFormat.TRANSLUCENT
        )
        wlp.gravity = Gravity.CENTER
        if (Build.VERSION.SDK_INT >= 31) {
            try {
                wlp.setBlurBehindRadius(dp(unit, 32f))
            } catch (ignored: Throwable) {}
        }

        wm.addView(layer, wlp)
        activeWm = wm
        activeRoot = layer
        animateEntrance()
    }

    fun releaseOwner(owner: Context) {
        if (activeRoot != null && activeRoot!!.getContext() === owner) dismiss()
    }

    fun inActivity(host: MainActivity): Boolean {
        return host.root != null && activeRoot != null && activeRoot!!.getParent() === host.root
    }

    fun covers(parent: ViewGroup, child: View): Boolean {
        val last = parent.getChildAt(parent.getChildCount() - 1)
        return last !== child && last is DeckLayer && (last as DeckLayer).coversHome
    }

    fun routeKey(host: MainActivity, event: KeyEvent?): Boolean {
        if (!inActivity(host)) return false
        // A resume or an async dock rebuild may have taken focus after opening.
        // Never send an overlay keystroke through to the application behind it.
        if (!activeRoot!!.hasFocus()) focusFirstCard()
        activeRoot!!.dispatchKeyEvent(event)
        return true
    }

    private fun focusFirstCard() {
        if (activeRow != null && activeRow!!.getChildCount() > 0)
            activeRow!!.getChildAt(0).requestFocus()
        else if (activeRoot != null) activeRoot!!.requestFocus()
    }

    fun showInActivity(act: MainActivity?) {
        if (act == null || act.root == null) return
        dismiss()
        returnFocus = act.getCurrentFocus()
        val layer = buildRecentsLayer(act, act.screenW, act.screenH, act.unit)
        act.root!!.addView(
            layer,
            FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
        )
        activeWm = null
        activeRoot = layer
        animateEntrance()
    }

    fun frameReady(pkg: String) {
        if (activeRoot != null) activeRoot!!.previews.refresh(pkg)
    }

    fun framesChanged() {
        if (activeRoot != null) activeRoot!!.previews.refresh()
        if (activeHintView is TextView) {
            val hint = activeHintView as TextView?
            val value = shortcuts(hint!!.getContext())
            if (!TextUtils.equals(hint.getText(), value)) hint.setText(value)
        }
    }

    private fun shortcuts(c: Context?): String {
        if (PowerService.instance == null && !RecentCapture.enabled())
            return I18n.s(c!!, "Press ▲ on an app to close it", "Kapatmak için uygulamanın üzerinde ▲ tuşuna basın")
        return if (RecentCapture.enabled())
            I18n.s(c!!, "↑ Close app     ↓ Stop and clear previews", "↑ Kapat     ↓ Önizlemeleri durdur ve temizle")
        else
            I18n.s(c!!, "↑ Close app     ↓ Enable previews", "↑ Kapat     ↓ Önizlemeleri aç")
    }

    private fun togglePreviews(c: Context?) {
        if (RecentCapture.enabled()) {
            PreviewPermissionActivity.remember(c!!, false)
            RecentCapture.stopSession()
            Toast.makeText(
                c,
                I18n.s(c, "Previews off and cleared", "Önizlemeler kapatıldı ve temizlendi"),
                Toast.LENGTH_SHORT
            ).show()
        } else if (PowerService.instance != null) {
            dismiss()
            PreviewPermissionActivity.request(c!!, true)
        }
    }

    private fun buildRecentsLayer(c: Context?, screenW: Int, screenH: Int, unit: Float): DeckLayer {
        RecentCapture.prepareDeck()
        val root = object : DeckLayer(c!!) {
            // Let the backdrop and deck dissolve separately. Otherwise Android
            // composites a full 1080p intermediate texture on every fade frame.
            public override fun hasOverlappingRendering(): Boolean {
                return false
            }

            public override fun dispatchKeyEvent(ev: KeyEvent): Boolean {
                MainActivity.navSound(c!!, ev)
                val k = ev.getKeyCode()
                val down = ev.getAction() == KeyEvent.ACTION_DOWN
                if (k == KeyEvent.KEYCODE_DPAD_DOWN) {
                    if (ev.getAction() == KeyEvent.ACTION_UP && !ev.isCanceled() && activeRoot === this)
                        togglePreviews(c)
                    return true
                }
                if (k == KeyEvent.KEYCODE_BACK || k == KeyEvent.KEYCODE_ESCAPE) {
                    if (!down && activeRoot === this) dismiss(true)
                    return true
                }
                return super.dispatchKeyEvent(ev)
            }
        }
        root.setClickable(true)
        root.setFocusable(true)
        root.setDescendantFocusability(ViewGroup.FOCUS_AFTER_DESCENDANTS)
        root.setClipChildren(false)
        root.setClipToPadding(false)
        root.setOnClickListener({ v -> if (activeRoot === v) dismiss(true) })

        // Same cool, dark field as Settings. Avoid taking a software
        // screenshot of Home on the UI thread to cover it with an opaque deck.
        root.setBackgroundColor(-0xfdf7f7)
        val glassBackdrop = MainActivity.LiquidGlass.Backdrop({ Ui.systemField() })

        root.setContentDescription(I18n.s(c, "Recent Apps", "Son Uygulamalar"))

        // Temporary memory indicator, below the previews and clear of their badges.
        val ramPill = LinearLayout(c)
        ramPill.setOrientation(LinearLayout.HORIZONTAL)
        ramPill.setGravity(Gravity.CENTER_VERTICAL)
        val pillH = dp(unit, 26f)
        val pillGlass = MainActivity.LiquidGlass(
            pillH / 2f,
            0x28FFFFFF,
            glassBackdrop,
            screenW,
            screenH,
            unit
        ).adaptive().darker(0x55)
        pillGlass.lens = dp(unit, 6f).toFloat()
        ramPill.setBackground(pillGlass)
        ramPill.setPadding(dp(unit, 12f), 0, dp(unit, 12f), 0)

        val ramText = TextView(c)
        ramText.setTextColor(Color.WHITE)
        ramText.setTypeface(Ui.font(c, "medium"))
        Ui.textSize(ramText, 11.5f)
        ramPill.addView(
            ramText,
            LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            )
        )

        val ramTrack = FrameLayout(c)
        val trackBg = GradientDrawable()
        trackBg.setCornerRadius(dp(unit, 3f).toFloat())
        trackBg.setColor(0x4DFFFFFF)
        ramTrack.setBackground(trackBg)

        val ramFill = View(c)
        val fillBg = GradientDrawable()
        fillBg.setCornerRadius(dp(unit, 3f).toFloat())
        fillBg.setColor(Color.WHITE)
        ramFill.setBackground(fillBg)
        ramTrack.addView(ramFill, FrameLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT))

        val rklp = LinearLayout.LayoutParams(dp(unit, 64f), dp(unit, 4f))
        rklp.leftMargin = dp(unit, 12f)
        ramPill.addView(ramTrack, rklp)

        val rplp = FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT,
            pillH,
            Gravity.BOTTOM or Gravity.END
        )
        rplp.bottomMargin = dp(unit, 10f)
        rplp.rightMargin = dp(unit, ControlPanelOverlay.PANEL_END.toFloat())
        root.addView(ramPill, rplp)

        activeRamText = ramText
        activeRamTrack = ramTrack
        activeRamFill = ramFill
        updateRamUsage(c)

        // 4. Empty Text ("No recent apps yet")
        val emptyView = TextView(c)
        emptyView.setText(I18n.s(c, "No recent apps yet", "Henüz son kullanılan uygulama yok"))
        emptyView.setTextColor(-0x4c000001)
        emptyView.setTypeface(Ui.font(c, "medium"))
        Ui.textSize(emptyView, 16f)
        val elp = FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT,
            ViewGroup.LayoutParams.WRAP_CONTENT,
            Gravity.CENTER
        )
        root.addView(emptyView, elp)
        activeEmptyView = emptyView

        // 5. HorizontalScrollView + recentsRow
        val scroll = object : HorizontalScrollView(c) {
            public override fun hasOverlappingRendering(): Boolean {
                return false
            }
            protected override fun computeScrollDeltaToGetChildRectOnScreen(rect: Rect): Int {
                return 0 // Disable Android's automatic focus-snap so smoothScrollToCard controls scrolling
            }
        }
        scroll.setHorizontalScrollBarEnabled(false)
        scroll.setOverScrollMode(View.OVER_SCROLL_NEVER)
        scroll.setClipChildren(false)
        scroll.setClipToPadding(false)

        val row = object : LinearLayout(c) {
            protected override fun drawChild(canvas: Canvas, child: View, drawingTime: Long): Boolean {
                val i = indexOfChild(child)
                if (i >= 0 && i + 1 < getChildCount() && child.getTag() is RecentAppItem) {
                    val next = getChildAt(i + 1)
                    // A 1440x810 card can be almost entirely behind the next
                    // one. Keep the rounded leading edge and the drop shadow.
                    if ((
                        next.getTag() is RecentAppItem && next.getAlpha() >= 0.999f &&
                            next.getScaleY() >= child.getScaleY() && next.getTranslationY() == 0f
                        )
                    ) {
                        val edge = next.getX() + next.getPivotX() * (1f - next.getScaleX())
                        val save = canvas.save()
                        canvas.clipRect((-screenW).toFloat(), (-screenH).toFloat(), Math.ceil((edge + unit * 17).toDouble()).toFloat(), (screenH * 2).toFloat())
                        val more = super.drawChild(canvas, child, drawingTime)
                        canvas.restoreToCount(save)
                        return more
                    }
                }
                return super.drawChild(canvas, child, drawingTime)
            }
        }
        row.setOrientation(LinearLayout.HORIZONTAL)
        row.setGravity(Gravity.CENTER_VERTICAL)
        row.setClipChildren(false)
        row.setClipToPadding(false)

        scroll.addView(
            row,
            FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            )
        )
        val slp = FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT,
            Gravity.CENTER_VERTICAL
        )
        root.addView(scroll, slp)

        activeScroll = scroll
        activeRow = row

        // 6. Bottom Hint ("Press ▲ on an app to close it")
        val hintView = TextView(c)
        hintView.setText(shortcuts(c))
        hintView.setTextColor(-0x66000001)
        hintView.setTypeface(Ui.font(c, "medium"))
        Ui.textSize(hintView, 11.5f)
        val hlp = FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT,
            ViewGroup.LayoutParams.WRAP_CONTENT,
            Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL
        )
        hlp.bottomMargin = dp(unit, 14f)
        root.addView(hintView, hlp)
        activeHintView = hintView
        // Leave the deck clear once the shortcuts have been shown.
        MAIN.postDelayed({
            if (activeRoot !== root) return@postDelayed
            hintView.animate().alpha(0f).setDuration(300).start()
            ramPill.animate().alpha(0f).setDuration(300).start()
        }, 2400)

        // 7. Populate Recent App Cards + Close All button
        val metrics = SwitcherLayout.dimensions(screenW, screenH, unit)
        val cardW = metrics[SwitcherLayout.WIDTH]
        root.screenWidth = screenW
        root.cardWidth = cardW
        root.lastWarm = metrics[SwitcherLayout.LAST_WARM]
        scroll.setPadding(metrics[SwitcherLayout.LEFT], 0, metrics[SwitcherLayout.RIGHT], 0)
        row.setPadding(0, metrics[SwitcherLayout.TOP], 0, metrics[SwitcherLayout.BOTTOM])

        val items = resolveRecentItems(c, RecentFrames.LIMIT)
        val previews = root.previews
        root.addOnAttachStateChangeListener(previews)
        for (item in items) {
            val card = buildRecentCard(c, item, metrics, screenH, unit, previews)
            if (row.getChildCount() <= root.lastWarm) item.warmPoster(false)
            row.addView(card)
        }

        if (!items.isEmpty()) {
            val closeAllBtn = buildCloseAllButton(c, metrics, screenH, unit)
            row.addView(closeAllBtn)
        }

        val empty = items.isEmpty()
        emptyView.setVisibility(if (empty) View.VISIBLE else View.GONE)
        hintView.setVisibility(if (empty) View.GONE else View.VISIBLE)

        return root
    }

    private fun buildRecentCard(
        c: Context?,
        item: RecentAppItem,
        metrics: IntArray,
        screenH: Int,
        unit: Float,
        previews: RecentPreview.Deck
    ): View {
        val cardW = metrics[SwitcherLayout.WIDTH]
        val cardH = metrics[SwitcherLayout.HEIGHT]

        val container = object : LinearLayout(c) {
            // Avoid an extra screen-sized compositing layer for every
            // receding preview. Badge and preview occupy separate rows.
            public override fun hasOverlappingRendering(): Boolean {
                return false
            }
        }
        container.setOrientation(LinearLayout.VERTICAL)
        container.setFocusable(true)
        container.setClickable(true)
        container.setClipChildren(false)
        container.setClipToPadding(false)
        container.setTag(item)

        // Top header row: small 48x29 rounded badge + App Name
        val header = LinearLayout(c)
        header.setOrientation(LinearLayout.HORIZONTAL)
        header.setGravity(Gravity.CENTER_VERTICAL)

        val badgeW = metrics[SwitcherLayout.BADGE_W]
        val badgeH = metrics[SwitcherLayout.BADGE_H]
        val badgeIv = ImageView(c)
        badgeIv.setScaleType(ImageView.ScaleType.CENTER_CROP)
        // Prefer the exact Home artwork (including custom icons) for the badge.
        val app = item.home
        var smallBmp: Bitmap? = if (app == null) null else app.dockArt
        if (smallBmp == null && app != null) {
            item.banner = app.banner(c!!.getResources())
            if (item.banner is android.graphics.drawable.BitmapDrawable)
                smallBmp = (item.banner as android.graphics.drawable.BitmapDrawable).getBitmap()
        }
        // A service window may need both the small header and the central
        // mark. Decode the bundled image once, then release just that source.
        var custom: Bitmap? = null
        if (app == null)
            custom = CustomMedia.getCustomAppIcon(c, null, item.pkg)
        else if (app.customArtwork != null) custom = app.customArtwork!!.bitmap()
        val renderBadge = smallBmp == null || smallBmp.isRecycled()
        val wordmark = if (renderBadge) TvArtwork.wordmark(item.pkg, item.banner, null) else null
        val path = AppLogos.path(item.pkg, true)
        val raw = if (path != null && (custom == null || (renderBadge && wordmark == null)))
            Scenes.loadAssetBitmap(c!!, path, 256, 256)
        else
            null
        val mark: RecentMark
        try {
            if (renderBadge)
                smallBmp = renderCardBitmap(item, badgeW * 2, badgeH * 2, wordmark, raw)
            val logo = if (raw == null || custom != null) null else RecentMark.logo(raw, AppLogos.ink(path))
            mark = RecentMark(c!!, item.pkg, item.label, logo, custom)
        } finally
        {
            if (wordmark != null) wordmark.recycle()
            if (raw != null) raw.recycle()
        }
        badgeIv.setImageBitmap(smallBmp)
        val badgeRad = metrics[SwitcherLayout.RADIUS].toFloat()
        badgeIv.setOutlineProvider(object : ViewOutlineProvider() {
            public override fun getOutline(v: View, o: Outline) {
                o.setRoundRect(0, 0, v.getWidth(), v.getHeight(), badgeRad)
            }
        })
        badgeIv.setClipToOutline(true)
        header.addView(badgeIv, LinearLayout.LayoutParams(badgeW, badgeH))

        val nameTv = TextView(c)
        nameTv.setText(item.label)
        nameTv.setTextColor(Color.WHITE)
        Ui.type(nameTv, "medium", 18.5f)
        nameTv.setIncludeFontPadding(false)
        nameTv.setSingleLine(true)
        nameTv.setEllipsize(TextUtils.TruncateAt.END)
        nameTv.setAlpha(0f)
        val nlp = LinearLayout.LayoutParams(
            metrics[SwitcherLayout.TITLE_W],
            ViewGroup.LayoutParams.WRAP_CONTENT
        )
        nlp.leftMargin = metrics[SwitcherLayout.INSET]
        header.addView(nameTv, nlp)

        val hlp = LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT,
            ViewGroup.LayoutParams.WRAP_CONTENT
        )
        hlp.bottomMargin = metrics[SwitcherLayout.GAP]
        hlp.leftMargin = metrics[SwitcherLayout.INSET]
        container.addView(header, hlp)

        // Card frame with drop shadow + rounded 16:9 artwork
        val cardFrame = FrameLayout(c!!)
        cardFrame.setClipChildren(false)
        cardFrame.setClipToPadding(false)

        val cardIv = RecentPreview(c, item.pkg, mark)
        previews.add(item.pkg, cardIv)
        // Use the existing badge's generation so replacing a custom banner
        // does not return an old background for the same package.
        val reuse = item.home != null && activeRow != null && activeRow!!.getChildCount() < 4
        item.posterKey = if (reuse)
            (
            item.pkg + "/" + smallBmp!!.getGenerationId() + "/" +
                System.identityHashCode(if (app!!.customArtwork != null) app.customArtwork else item.icon)
            )
        else
            null
        item.preview = cardIv
        item.badge = smallBmp
        // The header and mark already own their exact pixels. In a service
        // window the larger package drawables are otherwise pinned by the tag.
        item.home = null
        item.icon = null
        item.banner = item.icon
        cardFrame.addView(cardIv, FrameLayout.LayoutParams(cardW, cardH))

        container.addView(cardFrame, LinearLayout.LayoutParams(cardW, cardH))
        // Scale around the picture, excluding the badge and its gap.
        container.setPivotX(cardW / 2f)
        container.setPivotY(cardH / 2f + badgeH.toFloat() + hlp.bottomMargin.toFloat())

        val clp = LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT,
            ViewGroup.LayoutParams.WRAP_CONTENT
        )
        clp.setMarginEnd(metrics[SwitcherLayout.MARGIN])
        container.setLayoutParams(clp)

        container.setOnFocusChangeListener({ v, hasFocus ->
            if (hasFocus) {
                // A card moving back on screen resumes its progress clock.
                cardIv.invalidate()
                updateDeckFocus(v, cardW, unit)
            }
        })

        container.setOnClickListener({ v ->
            dismiss()
            launchRecentApp(c, item)
        })

        container.setOnKeyListener({ v, keyCode, ev ->
            if (ev.getAction() != KeyEvent.ACTION_DOWN) return@setOnKeyListener false
            if (activeRow == null) return@setOnKeyListener false
            val idx = activeRow!!.indexOfChild(v)
            if (keyCode == KeyEvent.KEYCODE_DPAD_LEFT || keyCode == KeyEvent.KEYCODE_DPAD_RIGHT) {
                val nextIdx = idx + (if (keyCode == KeyEvent.KEYCODE_DPAD_LEFT) -1 else 1)
                if (nextIdx >= 0 && nextIdx < activeRow!!.getChildCount()) {
                    activeRow!!.getChildAt(nextIdx).requestFocus()
                }
                return@setOnKeyListener true
            }
            if (keyCode == KeyEvent.KEYCODE_DPAD_UP) {
                closeSingleCard(c, v, cardW, screenH, unit, true)
                return@setOnKeyListener true
            }
            if (keyCode == KeyEvent.KEYCODE_DPAD_DOWN) {
                return@setOnKeyListener true
            }
            false
        })

        return container
    }

    private fun buildCloseAllButton(c: Context?, metrics: IntArray, screenH: Int, unit: Float): View {
        val cardW = metrics[SwitcherLayout.WIDTH]
        val btn = LinearLayout(c)
        btn.setOrientation(LinearLayout.VERTICAL)
        btn.setGravity(Gravity.CENTER_HORIZONTAL)
        btn.setFocusable(true)
        btn.setClickable(true)
        btn.setAlpha(0.7f)

        val circleSize = metrics[SwitcherLayout.CIRCLE]
        val circle = FrameLayout(c!!)
        val circleBg = GradientDrawable()
        circleBg.setShape(GradientDrawable.OVAL)
        circleBg.setColor(0x33FFFFFF)
        circleBg.setStroke(Math.max(1, dp(unit, 1f)), 0x59FFFFFF)
        circle.setBackground(circleBg)

        val iconSize = metrics[SwitcherLayout.TRASH]
        val trashIv = ImageView(c)
        trashIv.setImageBitmap(Glyphs.get("trash", iconSize, Color.WHITE))
        circle.addView(trashIv, FrameLayout.LayoutParams(iconSize, iconSize, Gravity.CENTER))
        btn.addView(circle, LinearLayout.LayoutParams(circleSize, circleSize))

        val label = TextView(c)
        label.setText(I18n.s(c, "Close All", "Tümünü Kapat"))
        label.setTextColor(Color.WHITE)
        label.setTypeface(Ui.font(c, "semibold"))
        Ui.textSize(label, 14f)
        val llp = LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT,
            ViewGroup.LayoutParams.WRAP_CONTENT
        )
        llp.topMargin = metrics[SwitcherLayout.LABEL_TOP]
        btn.addView(label, llp)

        val blp = LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT,
            ViewGroup.LayoutParams.WRAP_CONTENT
        )
        blp.topMargin = metrics[SwitcherLayout.CLOSE_TOP]
        blp.setMarginStart(metrics[SwitcherLayout.CLOSE_MARGIN])
        btn.setLayoutParams(blp)

        btn.setOnFocusChangeListener({ v, hasFocus ->
            v.animate()
                .scaleX(if (hasFocus) 1.12f else 1f)
                .scaleY(if (hasFocus) 1.12f else 1f)
                .alpha(if (hasFocus) 1f else 0.7f)
                .setDuration(220)
                .start()
            circleBg.setColor(if (hasFocus) -0xd000001 else 0x33FFFFFF)
            trashIv.setImageBitmap(Glyphs.get("trash", iconSize, if (hasFocus) -0xe3e3e2 else Color.WHITE))
            if (hasFocus) {
                updateDeckFocus(v, cardW, unit)
            }
        })

        btn.setOnKeyListener({ v, keyCode, ev ->
            if (ev.getAction() != KeyEvent.ACTION_DOWN) return@setOnKeyListener false
            if (keyCode == KeyEvent.KEYCODE_DPAD_LEFT && activeRow != null) {
                val idx = activeRow!!.indexOfChild(v)
                if (idx > 0) activeRow!!.getChildAt(idx - 1).requestFocus()
                return@setOnKeyListener true
            }
            if ((
                keyCode == KeyEvent.KEYCODE_DPAD_RIGHT ||
                    keyCode == KeyEvent.KEYCODE_DPAD_UP ||
                    keyCode == KeyEvent.KEYCODE_DPAD_DOWN
                )
            ) {
                return@setOnKeyListener true
            }
            false
        })

        btn.setOnClickListener({ v -> closeAllCards(c, cardW, screenH, unit) })
        return btn
    }

    /** The two preceding previews remain visible behind the selected card. */
    private fun updateDeckFocus(focusedView: View?, cardW: Int, unit: Float) {
        if (activeRow == null) return
        val focusedIdx = activeRow!!.indexOfChild(focusedView)
        if (focusedIdx < 0) return
        val count = activeRow!!.getChildCount()
        val isCloseAll = !(focusedView!!.getTag() is RecentAppItem)
        val deckAnchorIdx = if (isCloseAll) Math.max(0, count - 2) else focusedIdx
        var viewport = activeScroll!!.getWidth()
        val screenW = if (viewport > 0) viewport else Ui.screen(focusedView.getContext()).x
        val left = if (isCloseAll) activeScroll!!.getPaddingLeft() else 0
        if (isCloseAll && viewport == 0) viewport = cardW + left + activeScroll!!.getPaddingRight()
        val layout = if (count * 4 <= cardLayout.size) cardLayout else FloatArray(count * 4)
        val target = TvGrid.deck(
            layout, count, focusedIdx, screenW, cardW, isCloseAll, unit,
            if (isCloseAll) focusedView.getWidth() else 0, viewport, left
        )
        val owner = activeRow ?: return
        val redraw = android.animation.ValueAnimator.AnimatorUpdateListener { owner.invalidate() }

        for (i in 0 until count) {
            val child = owner.getChildAt(i)
            val item = child.tag as? RecentAppItem
            if (item == null) {
                // Ensure Close All button glides back to translationX = 0f after a card is removed
                if (child.translationX != 0f && child.translationY == 0f) {
                    child.animate().translationX(0f).setDuration(DECK_MS.toLong())
                        .setInterpolator(SCROLL_EASE).start()
                }
                continue
            }
            val rel = i - deckAnchorIdx
            val base = i * 4
            if (layout[base + 3] != 0f)
                item.warmPoster(layout[base + 3] == 2f)
            val changes = item.motion.move(rel, isCloseAll)
            if (changes == 0) continue
            val opacity = layout[base + 2]
            val headerAlpha = if (!isCloseAll && rel == 0) 1f else 0f
            val transX = layout[base]
            val depth = layout[base + 1]
            // Keep translations and the row's clipping rectangle on the same frame.
            if (changes and DeckMotion.CARD != 0) {
                child.animate().setUpdateListener(redraw)
                    .scaleX(depth).scaleY(depth).alpha(opacity).translationX(transX)
                    .setDuration(DECK_MS.toLong()).setInterpolator(SCROLL_EASE).start()
            }
            val header = (child as ViewGroup).getChildAt(0) as ViewGroup
            if (changes and DeckMotion.BADGE != 0)
                header.getChildAt(0).animate().alpha(if (rel > 0) 0f else 1f).setDuration(160).start()
            if (changes and DeckMotion.TITLE != 0)
                header.getChildAt(1).animate().alpha(headerAlpha).setDuration(175).start()
        }
        smoothScrollToCard(target)
        // Let outgoing cards finish moving. A fast reversal reuses their
        // posters and cancels the trim. Live media and captures are separate.
        MAIN.removeCallbacks(trimPosters)
        MAIN.postDelayed(trimPosters, (DECK_MS + 80).toLong())
    }

    private fun smoothScrollToCard(targetX: Int) {
        if (activeScroll == null) return
        if (scrollAnimator != null) {
            scrollAnimator!!.cancel()
            scrollAnimator = null
        }
        if (Math.abs(targetX - currentScrollX) <= 1) {
            currentScrollX = targetX
            activeScroll!!.scrollTo(targetX, 0)
            return
        }
        activeScroll!!.scrollTo(currentScrollX, 0)
        scrollAnimator = ObjectAnimator.ofInt(activeScroll, "scrollX", currentScrollX, targetX)
        scrollAnimator!!.addUpdateListener({ anim ->
            val `val` = anim.getAnimatedValue()
            if (`val` is Int) currentScrollX = `val` as Int
        })
        scrollAnimator!!.setDuration(DECK_MS.toLong())
        scrollAnimator!!.setInterpolator(SCROLL_EASE)
        scrollAnimator!!.start()
    }

    private fun closeSingleCard(c: Context?, cardView: View, cardW: Int, screenH: Int, unit: Float, refocusAfter: Boolean) {
        if (activeRow == null || !(cardView.getTag() is RecentAppItem)) return
        val item = cardView.getTag() as RecentAppItem
        RecentCapture.forget(item.pkg)
        cardView.setTag(null)
        val idx = activeRow!!.indexOfChild(cardView)
        val step = cardW + Math.round(cardW * -0.06f)

        cardView.animate()
            .translationY(-screenH * 0.62f)
            .alpha(0f)
            .setStartDelay(0)
            .setDuration(250)
            .setInterpolator(AccelerateInterpolator(1.35f))
            .withEndAction({
                if (activeRow == null || cardView.getParent() !== activeRow) return@withEndAction
                // Prevent Android ViewGroup from auto-jumping focus to child 0 during removeView
                activeRow!!.setDescendantFocusability(ViewGroup.FOCUS_BLOCK_DESCENDANTS)
                activeRow!!.removeView(cardView)
                activeRow!!.setDescendantFocusability(ViewGroup.FOCUS_AFTER_DESCENDANTS)

                var lastAppIdx = -1
                for (i in 0 until activeRow!!.getChildCount()) {
                    if (activeRow!!.getChildAt(i).getTag() is RecentAppItem) {
                        lastAppIdx = i
                    }
                }
                if (lastAppIdx < 0) {
                    activeRow!!.removeAllViews()
                    if (activeHintView != null) {
                        activeHintView!!.setVisibility(View.GONE)
                    }
                    if (activeEmptyView != null) {
                        activeEmptyView!!.setAlpha(0f)
                        activeEmptyView!!.setVisibility(View.VISIBLE)
                        activeEmptyView!!.animate().alpha(1f).setDuration(200).start()
                    }
                    if (activeRoot != null) {
                        activeRoot!!.setFocusable(true)
                        activeRoot!!.requestFocus()
                    }
                    val appCtx = c!!.getApplicationContext()
                    MAIN.postDelayed({ dismissAndReturnHome(appCtx) }, 1500L)
                    return@withEndAction
                }
                if (refocusAfter) {
                    // Offset cards that shifted left by +step so they smoothly glide into place
                    for (i in idx until activeRow!!.getChildCount()) {
                        val shifted = activeRow!!.getChildAt(i)
                        shifted.animate().cancel()
                        (shifted.tag as? RecentAppItem)?.motion?.shifted()
                        shifted.setTranslationX(shifted.getTranslationX() + step)
                    }
                    val nextIdx = Math.min(idx, lastAppIdx)
                    val nextChild = activeRow!!.getChildAt(nextIdx)
                    if (nextChild != null) {
                        nextChild.requestFocus()
                        updateDeckFocus(nextChild, cardW, unit)
                    }
                }
            })
            .start()

        // Close All already submitted these packages together. Its staggered
        // animations still update each app's history and Android state.
        removeAndKillApp(c, item.pkg, activeRoot == null || !activeRoot!!.closingAll)
        MAIN.postDelayed({ updateRamUsage(c) }, 600)
    }

    private fun closeAllCards(c: Context?, cardW: Int, screenH: Int, unit: Float) {
        if (activeRow == null || activeRoot == null || activeRoot!!.closingAll) return
        activeRoot!!.closingAll = true
        val total = activeRow!!.getChildCount()
        RecentCapture.clearFrames()
        val lastAppIdx = total - 2
        val allPkgs = ArrayList<String>(Math.max(0, total - 1))
        for (i in lastAppIdx downTo 0) {
            val child = activeRow!!.getChildAt(i)
            if (child.getTag() is RecentAppItem) {
                allPkgs.add((child.getTag() as RecentAppItem).pkg!!)
            } else
                continue
            val delay = (lastAppIdx - i).toLong() * 70L
            MAIN.postDelayed({ closeSingleCard(c, child, cardW, screenH, unit, false) }, delay)
        }
        if (!allPkgs.isEmpty()) {
            LocalAdb.forceStopPackagesAsync(c!!.getApplicationContext(), allPkgs)
        } else {
            val appCtx = c!!.getApplicationContext()
            MAIN.postDelayed({ dismissAndReturnHome(appCtx) }, 1500L)
        }
    }

    private fun dismissAndReturnHome(c: Context?) {
        dismiss()
        if (c == null) return
        if (MainActivity.activeInstance != null && MainActivity.activeInstance!!.resumed) {
            return
        }
        try {
            val home = MainActivity.homeIntent(c)
                .addFlags(
                    (
                        Intent.FLAG_ACTIVITY_NEW_TASK
                            or Intent.FLAG_ACTIVITY_REORDER_TO_FRONT
                            or Intent.FLAG_ACTIVITY_SINGLE_TOP
                        )
                )
            c.startActivity(home)
        } catch (ignored: Exception) {}
    }

    private fun removeAndKillApp(c: Context?, pkg: String?, sendStop: Boolean) {
        if (pkg == null || pkg.isEmpty()) return
        val now = System.currentTimeMillis()

        val recSp = c!!.getSharedPreferences("recents", Context.MODE_PRIVATE)
        val order = RecentOrder.update(recSp.getString("order", "") ?: "", pkg, false)
        recSp.edit()
            .putString("order", order)
            .putLong("closed_" + pkg, now)
            .apply()

        updateCleanList(c, pkg, false)

        try {
            val am = c.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager?
            if (am != null) {
                am.killBackgroundProcesses(pkg)
            }
        } catch (ignored: Exception) {}

        if (sendStop) LocalAdb.forceStopPackagesAsync(c.getApplicationContext(), listOf<String>(pkg))
    }

    internal fun switchPrevious(c: Context) {
        val home = MainActivity.activeInstance
        if (home?.lockScreenActive == true || ControlPanelOverlay.isScreenOffShowing ||
            c.getSystemService(android.app.KeyguardManager::class.java)?.isKeyguardLocked == true) return
        val foreground = if (home?.resumed == true) null else PowerService.instance?.switchSource
        val sp = c.getSharedPreferences("recents", Context.MODE_PRIVATE)
        val pm = c.packageManager
        // Do not open the switcher, decode a poster or query a week of usage stats.
        RecentCapture.onDepartureKey(KeyEvent.KEYCODE_APP_SWITCH)
        val opened = RecentOrder.previous(sp.getString("order", ""), foreground, c.packageName) { pkg ->
            if (sp.contains("closed_" + pkg)) return@previous false
            try {
                val intent = pm.getLeanbackLaunchIntentForPackage(pkg) ?: pm.getLaunchIntentForPackage(pkg)
                    ?: return@previous false
                c.startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            } catch (_: RuntimeException) {
                return@previous false
            }
            ControlPanelOverlay.dismiss()
            dismiss()
            recordAppUsed(c, pkg)
            true
        }
        if (!opened) Toast.makeText(c, I18n.s(c, "No previous app", "Önceki uygulama yok"), Toast.LENGTH_SHORT).show()
    }

    private fun launchRecentApp(c: Context?, item: RecentAppItem?) {
        if (item == null || item.pkg == null) return
        recordAppUsed(c, item.pkg)
        val pm = c!!.getPackageManager()
        var launch: Intent? = pm.getLeanbackLaunchIntentForPackage(item.pkg!!)
        if (launch == null) launch = pm.getLaunchIntentForPackage(item.pkg!!)
        if (launch == null && item.component != null) {
            launch = Intent(Intent.ACTION_MAIN)
                .addCategory(Intent.CATEGORY_LEANBACK_LAUNCHER)
                .setComponent(item.component)
        }
        if (launch != null) {
            launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED)
            try {
                c.startActivity(launch)
            } catch (ignored: Exception) {}
        }
    }

    private fun updateRamUsage(c: Context?) {
        if (activeRamText == null || activeRamTrack == null || activeRamFill == null) return
        try {
            val am = c!!.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager?
            if (am == null) return
            val mi = ActivityManager.MemoryInfo()
            am.getMemoryInfo(mi)
            val usedBytes = Math.max(0L, mi.totalMem - mi.availMem)
            val gb = 1073741824.0
            val language = I18n.getLang(c)
            val caption = Captions.ram(language, usedBytes, mi.totalMem)
            if (caption != null) {
                activeRamText!!.setText(caption)
            } else if (I18n.LANG_RU == language) {
                activeRamText!!.setText(
                    String.format(
                        Locale.forLanguageTag("ru"),
                        "Память  %.1f из %.1f ГБ",
                        usedBytes / gb,
                        mi.totalMem / gb
                    )
                )
            } else {
                val usedStr = String.format(Locale.US, "%.1f GB", usedBytes / gb)
                val totalStr = String.format(Locale.US, "%.1f GB", mi.totalMem / gb)
                activeRamText!!.setText(
                    I18n.s(
                        c,
                        "RAM " + usedStr + " used of " + totalStr,
                        "RAM " + totalStr + " içinde " + usedStr + " kullanımda"
                    )
                )
            }
            val track = activeRamTrack
            val ratio = if (mi.totalMem > 0) Math.min(1f, usedBytes.toFloat() / mi.totalMem.toFloat()) else 0f
            track!!.post({
                if (activeRamTrack !== track || activeRamFill == null) return@post
                val width = Math.round(track.getWidth() * ratio)
                val lp = activeRamFill!!.getLayoutParams()
                if (lp.width == width) return@post
                lp.width = width
                activeRamFill!!.setLayoutParams(lp)
            })
        } catch (ignored: Exception) {}
    }

    private fun animateEntrance() {
        if (activeRoot == null) return
        val owner = activeRoot
        // If traversal won the race with a ready image's main-loop callback,
        // allow one vsync for it. Never wait on the decoder or block input.
        if (RecentCapture.openingPreview()) {
            val tree = owner!!.getViewTreeObserver()
            tree.addOnPreDrawListener(object : android.view.ViewTreeObserver.OnPreDrawListener {
                public override fun onPreDraw(): Boolean {
                    (if (tree.isAlive()) tree else owner.getViewTreeObserver()).removeOnPreDrawListener(this)
                    return owner !== activeRoot || !RecentCapture.openingPreview()
                }
            })
        }
        currentScrollX = 0
        if (activeScroll != null) activeScroll!!.scrollTo(0, 0)
        if (Build.VERSION.SDK_INT <= 28 && activeWm == null) {
            // Open on the first solid preview and let it recede into the
            // stack. Avoid blending two complete scenes for the entire zoom.
            owner!!.cover(true)
        } else {
            owner!!.setAlpha(0f)
            owner.animate().alpha(1f).setDuration(220).setInterpolator(SCROLL_EASE)
                .withEndAction({ if (owner === activeRoot) owner.cover(true) }).start()
        }
        if (activeRow != null && activeRow!!.getChildCount() > 0) {
            // Scale the complete stack as a unit. Per-card delays would
            // otherwise carry over to a D-pad animation during entrance.
            activeScroll!!.setScaleX(1.22f)
            activeScroll!!.setScaleY(1.22f)
            activeScroll!!.animate().scaleX(1f).scaleY(1f).setDuration((if (Build.VERSION.SDK_INT <= 28) 235 else 325).toLong())
                .setInterpolator(MainActivity.EASE).start()
        }
        owner.post({ if (activeRoot === owner && !owner.hasFocus()) focusFirstCard() })
        focusFirstCard()
    }

    // Also prepared by the app's background executor on slow TVs.
    @Synchronized fun shadowTemplate(): Bitmap? {
        val cardW = RecentPreview.WIDTH
        val cardH = RecentPreview.HEIGHT
        val pad = RecentPreview.PAD
        val fullW = cardW + pad * 2
        val fullH = cardH + pad * 2
        if ((
            cachedShadowBmp != null &&
                !cachedShadowBmp!!.isRecycled() &&
                cachedShadowBmp!!.getWidth() == fullW &&
                cachedShadowBmp!!.getHeight() == fullH
            )
        ) {
            return cachedShadowBmp
        }
        // Blur in colour first. Android 9 rounds a direct ALPHA_8 blur
        // differently. The finished black template only needs opacity.
        val bmp = Bitmap.createBitmap(fullW, fullH, Bitmap.Config.ARGB_8888)
        val cv = Canvas(bmp)
        val p = Paint(Paint.ANTI_ALIAS_FLAG)
        p.setColor(-0x74000000)
        p.setMaskFilter(BlurMaskFilter(pad * 0.6f, BlurMaskFilter.Blur.NORMAL))
        val ox = pad * 0.18f
        val oy = pad * 0.12f
        val rf = RectF(pad + ox, pad + oy, pad + cardW - ox, pad.toFloat() + cardH.toFloat() + oy)
        val rad = RecentPreview.RADIUS.toFloat()
        cv.drawRoundRect(rf, rad, rad, p)
        cachedShadowBmp = bmp.extractAlpha()
        bmp.recycle()
        return cachedShadowBmp
    }

    // Fallback for apps without an active media session.
    fun renderPreview(badge: Bitmap?): Bitmap {
        val shadow = shadowTemplate()
        val preview = Bitmap.createBitmap(shadow!!.getWidth(), shadow.getHeight(), Bitmap.Config.ARGB_8888)
        val canvas = Canvas(preview)
        canvas.drawBitmap(shadow, 0f, 0f, null)
        canvas.translate(RecentPreview.PAD.toFloat(), RecentPreview.PAD.toFloat())
        val p = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
        // Make a soft field from the installed app's own Home art. Never
        // take a screenshot of a third-party app to manufacture a preview.
        val field = if (Build.VERSION.SDK_INT >= 26 && badge!!.getConfig() == Bitmap.Config.HARDWARE)
            Ui.systemField()
        else
            Ui.blur(badge, 48, 27, 5, 3)
        val shader = android.graphics.BitmapShader(
            field!!,
            Shader.TileMode.CLAMP,
            Shader.TileMode.CLAMP
        )
        val scale = android.graphics.Matrix()
        val w = RecentPreview.WIDTH.toFloat()
        val h = RecentPreview.HEIGHT.toFloat()
        scale.setScale(w / field.getWidth(), h / field.getHeight())
        shader.setLocalMatrix(scale)
        p.setShader(shader)
        val radius = RecentPreview.RADIUS
        canvas.drawRoundRect(0f, 0f, w, h, radius.toFloat(), radius.toFloat(), p)
        // Keep the idle background quiet, including on nearly white banners.
        // Only soft colour and shadow are enlarged. The mark is drawn by the view.
        p.setDither(true)
        p.setShader(
            LinearGradient(
                0f,
                0f,
                0f,
                h,
                intArrayOf(-0x59f6ecdf, -0x43f7eee1, -0x5f9f6f1),
                null,
                Shader.TileMode.CLAMP
            )
        )
        canvas.drawRoundRect(0f, 0f, w, h, radius.toFloat(), radius.toFloat(), p)
        p.setShader(
            android.graphics.RadialGradient(
                w * .5f,
                h * .34f,
                w * .6f,
                intArrayOf(0x0001040A, 0x3001040A, -0x47fefbf6),
                floatArrayOf(0f, .52f, 1f),
                Shader.TileMode.CLAMP
            )
        )
        canvas.drawRoundRect(0f, 0f, w, h, radius.toFloat(), radius.toFloat(), p)
        p.setStyle(Paint.Style.STROKE)
        p.setStrokeWidth(0.65f)
        p.setShader(LinearGradient(0f, 0f, 55f, 220f, 0x33FFFFFF, 0x00FFFFFF, Shader.TileMode.CLAMP))
        canvas.drawRoundRect(0.4f, 0.4f, w - .4f, h - .4f, radius.toFloat(), radius.toFloat(), p)
        preview.prepareToDraw()
        return preview
    }

    private fun renderCardBitmap(item: RecentAppItem, w: Int, h: Int, wordmark: Bitmap?, logo: Bitmap?): Bitmap {
        val out = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val cv = Canvas(out)

        // Match the Home badge when the switcher is shown over a different app.
        if (wordmark != null) {
            cv.drawBitmap(wordmark, null, Rect(0, 0, w, h), Paint(Paint.FILTER_BITMAP_FLAG))
            return out
        }
        // 1. Check if we have a crisp HD app-logo asset or 16:9 banner
        if (logo != null) {
            cv.drawColor(sampleEdgeColor(logo))
            val s = Math.round(h * 0.65f)
            val dst = Rect((w - s) / 2, (h - s) / 2, (w + s) / 2, (h + s) / 2)
            cv.drawBitmap(logo, null, dst, Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG))
            return out
        }

        if (item.banner != null) {
            drawCenterCropDrawable(cv, item.banner, w, h)
            return out
        }

        // 2. Fallback: vivid tvOS gradient in the app's dominant color + centered icon
        val baseCol = dominantColor(item.icon)
        val hsv = FloatArray(3)
        Color.colorToHSV(baseCol, hsv)
        val sat = if (hsv[1] < 0.15f) 0.12f else 0.72f
        hsv[1] = sat * 0.85f
        hsv[2] = 0.78f
        val topCol = Color.HSVToColor(hsv)
        hsv[0] = (hsv[0] + 8f) % 360f
        hsv[1] = Math.min(1f, sat * 1.1f)
        hsv[2] = 0.42f
        val botCol = Color.HSVToColor(hsv)
        val bgP = Paint(Paint.ANTI_ALIAS_FLAG or Paint.DITHER_FLAG)
        bgP.setShader(LinearGradient(0f, 0f, 0f, h.toFloat(), topCol, botCol, Shader.TileMode.CLAMP))
        cv.drawRect(0f, 0f, w.toFloat(), h.toFloat(), bgP)

        if (item.icon != null) {
            val s = Math.round(h * 0.46f)
            val old = item.icon!!.copyBounds()
            item.icon!!.setBounds((w - s) / 2, (h - s) / 2, (w + s) / 2, (h + s) / 2)
            item.icon!!.draw(cv)
            item.icon!!.setBounds(old)
        }
        return out
    }

    private fun drawCenterCropDrawable(cv: Canvas, d: Drawable?, w: Int, h: Int) {
        val dw = if (d!!.getIntrinsicWidth() > 0) d.getIntrinsicWidth() else 16
        val dh = if (d.getIntrinsicHeight() > 0) d.getIntrinsicHeight() else 9
        val size = TvGrid.bannerSize(dw, dh, w, h)
        val sw = (size.ushr(32)).toInt()
        val sh = size.toInt()
        val left = (w - sw) / 2
        val top = (h - sh) / 2
        val old = d.copyBounds()
        try {
            d.setBounds(left, top, left + sw, top + sh)
            d.draw(cv)
        } finally
        {
            d.setBounds(old)
        }
    }

    private fun sampleEdgeColor(b: Bitmap?): Int {
        if (b == null || b.getWidth() < 4 || b.getHeight() < 4) return -0xe3e3e2
        val p = b.getPixel(b.getWidth() / 2, 2)
        if (Color.alpha(p) > 200) return p
        return -0xe3e3e2
    }

    private fun dominantColor(d: Drawable?): Int {
        if (d == null) return -0xd3d3d2
        val b = Bitmap.createBitmap(16, 16, Bitmap.Config.ARGB_8888)
        val old = d.copyBounds()
        d.setBounds(0, 0, 16, 16)
        d.draw(Canvas(b))
        d.setBounds(old)
        try {
            val color = NativePixels.iconColor(b, null)
            return if (color == 0) -0xd3d3d2 else color
        } finally
        {
            b.recycle()
        }
    }

    private fun dp(unit: Float, v: Float): Int {
        return Math.round(v * unit)
    }
}
