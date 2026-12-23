// Ported to Kotlin and modified by dmamontov for tvOS Home.
package com.dmamontov.tvoshome

import android.animation.ObjectAnimator
import android.animation.ValueAnimator
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Outline
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.provider.Settings
import android.text.TextUtils
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.view.ViewOutlineProvider
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import java.lang.ref.WeakReference
import java.util.ArrayList
import java.util.HashMap

/**
 * Couch-TV "Night scenes" Home Screen layout and interactions:
 * - Multi-layer scene background with giant refractive glass clock & foreground depth cutouts
 * - Top-left profile pill switcher ("Person 1 | Person 2")
 * - Top-right clock and Control Center button
 * - "Keep watching" horizontal frosted glass notification cards with artwork & progress bars
 * - Bottom frosted glass dock with landscape app cards, Settings gear popup, and More (...)
 */
class SceneHome(val host: MainActivity) {
    val sceneView: Scenes.SceneView
    val overlay: FrameLayout

    /** Continue-watching / QR-login popups shown above the Nuvio and Stremio dock tiles. */
    val watchPopups: MutableList<WatchPopup> = ArrayList<WatchPopup>()

    var whoBar: LinearLayout? = null
    var weatherBtn: WeatherButton? = null
    var moonBtn: LinearLayout? = null
    var moonIcon: ImageView? = null
    internal lateinit var homeTime: StatusClock
    lateinit var topRightRow: LinearLayout
    private val gridBackdrop: GridBackdrop
    private var gridSource: Bitmap? = null
    private var gridArt: Bitmap? = null
    private val gridFade: SceneFades.Grid?
    private var gridOpen: Boolean = false
    private var dockTarget: Int = Integer.MIN_VALUE
    private var refreshAfterLayout: Boolean = false
    private var returnColumn: Int = -1

    var shelfBox: LinearLayout? = null
    var shelfHeader: TextView? = null
    var shelfScroll: android.widget.HorizontalScrollView? = null
    var shelfRow: LinearLayout? = null
    val shelfCards: MutableList<View> = ArrayList<View>()

    // Only the main thread reads and publishes rows. A provider job owns
    // strings, an application context and a weak reference to this screen.
    private val pkgWatchCache: android.util.ArrayMap<String, WatchShelf> = android.util.ArrayMap<String, WatchShelf>()
    private val shelfOwner: WeakReference<SceneHome> = WeakReference<SceneHome>(this)
    private var shelfProfile: Profiles.Selection? = null
    private var shelfPackages: List<String>? = null
    private val shelfThumbs: WatchArt = WatchArt(6 * 1024 * 1024)

    @Volatile private var preloadGeneration: Int = 0
    private var activeShelfTile: View? = null
    private var activeShelfPkg: String? = null

    @Volatile private var shelfLoadGen: Int = 0
    private val pendingShelfLoad: Runnable = Runnable({ this.readFocusedShelf() })
    private val saveDockIndex: Runnable = Runnable({ this.persistDockIndex() })
    private val liftTargets: IntArray = IntArray(4)
    private val trimDock: Runnable = Runnable({ this.trimDistantLifts() })

    var dockContainer: LinearLayout? = null
    var dockBox: LinearLayout? = null
    var dockSurface: MainActivity.DockSurface? = null
    private var dockLabel: TextView? = null
    private var previousLabel: TextView? = null
    private var captionY: Float = 0.toFloat()
    private var captionIndex: Int = -1
    val dockTiles: MutableList<View> = ArrayList<View>()
    val dockEntries: MutableList<MainActivity.AppEntry> = ArrayList<MainActivity.AppEntry>()

    private val logoCache: MutableMap<String, Bitmap> = HashMap<String, Bitmap>()
    private val demoArt1: Bitmap? = null
    private val demoArt2: Bitmap? = null
    private val demoArt3: Bitmap? = null

    var moreExpanded: Boolean = false
    var backDownInHome: Boolean = false
    var focusedDockIdx: Int = 0
    var focusedShelfIdx: Int = 0
    var moveDockIdx: Int = -1
    var currentDockCols: Int = TvGrid.HOME_COLUMNS
    private var dockGrid: TvGrid? = null
    private var dockMetrics: IntArray? = null
    private val dockPosition: IntArray = IntArray(4)
    private var moveCells: IntArray? = null
    var dockHeight: Int = 0
    lateinit var dockViewport: android.widget.ScrollView
    var moveWiggle: ObjectAnimator? = null

    /** Uptime until which Continue Watching rows show/hide instantly (set on resume). */
    private var suppressCwAnimUntil: Long = 0

    private var shelfHiding: Boolean = false

    /** Whether the Keep Watching shelf is on screen (and not fading away). */
    val isShelfShowing: Boolean
        get() {
            return shelfBox != null && shelfBox!!.getVisibility() == View.VISIBLE && !shelfHiding && !shelfCards.isEmpty()
        }

    val isAnyPopupShowing: Boolean
        get() {
            for (p in watchPopups) if (p.isShowing) return true
            return false
        }

    private val afterDockLayout: Runnable = Runnable({ this.finishDockLayout() })

    private val isAnyDockTileFocused: Boolean
        get() {
            val f = host.getCurrentFocus()
            return f != null && dockTiles.contains(f)
        }

    // ---------------------------------------------------------------- D-pad Key Handling in Scenes Mode

    private val navigation: HomeNavigation = HomeNavigation()

    private fun persistDockIndex() {
        if (dockEntries.getOrNull(focusedDockIdx)?.usbRoot != null) return
        if (host.prefs!!.getInt("last_dock_idx", 0) != focusedDockIdx) {
            host.prefs!!.edit().putInt("last_dock_idx", focusedDockIdx).apply()
        }
    }

    init {
        this.focusedDockIdx = host.prefs!!.getInt("last_dock_idx", 0)
        this.sceneView = Scenes.SceneView(host)
        this.sceneView.setOnSceneChangedListener({ glass, progress ->
            if (!Scenes.isScenesLook(host)) return@setOnSceneChangedListener
            if (glass == null)
                host.refreshPanelBackdrop()
            else
                host.updateSceneGlass(glass, progress)
        })

        this.overlay = FrameLayout(host)
        this.overlay.setClipChildren(false)
        this.overlay.setClipToPadding(false)

        gridFade = if (SHORT_TRANSITIONS && !Scenes.compactBitmaps && Scenes.LOOK_SCENES == host.activeLook)
            SceneFades.Grid()
        else
            null
        gridBackdrop = GridBackdrop()
        updateGridBackdrop()
        gridBackdrop.setVisibility(View.INVISIBLE)
        overlay.addView(gridBackdrop, host.match())
        buildTopBar()
        buildKeepWatchingShelf()
        buildBottomDock()
        watchPopups.add(WatchPopup(this, NuvioCloud(host)))
        watchPopups.add(WatchPopup(this, StremioCloud(host)))
    }

    /** The continue-watching popup for a dock tile's app, or null when it has none. */
    fun watchPopupFor(pkg: String?): WatchPopup? {
        if (pkg == null) return null
        for (p in watchPopups) if (p.owns(pkg)) return p
        return null
    }

    /** DPAD Up on a dock tile: moves into that tile's popup row, if one is open. */
    private fun focusWatchPopupRow(tile: View): Boolean {
        for (p in watchPopups) if (p.focusRow(tile)) return true
        return false
    }

    fun onWatchPopupsResume() {
        // Home pressed / home resumed: rows reappear in place, without the entrance slide.
        suppressCwAnimUntil = android.os.SystemClock.uptimeMillis() + 700L
        for (p in watchPopups) p.onHomeResume()
    }

    fun cwAnimSuppressed(): Boolean {
        return android.os.SystemClock.uptimeMillis() < suppressCwAnimUntil
    }

    fun trimCaches() {
        preloadGeneration++
        shelfThumbs.discard()
        logoCache.clear()
        for (popup in watchPopups) popup.trimThumbnails()
        sceneView.trimTransitions()
        if (!host.resumed && gridFade != null) gridFade.trim()
    }

    fun warmGridFade() {
        if (gridFade != null) gridFade.prepare(gridArt)
    }

    fun release() {
        host.handler.removeCallbacks(trimDock)
        if (dockBox != null) dockBox!!.removeCallbacks(afterDockLayout)
        shelfPackages = null
        shelfOwner.clear()
        cancelFocusedRead()
        preloadGeneration++
        shelfThumbs.discard()
        pkgWatchCache.clear()
        stopDockWiggle()
        if (gridBackdrop.animator != null) gridBackdrop.animator!!.cancel()
        sceneView.setOnSceneChangedListener(null)
        sceneView.stop()
        sceneView.trimTransitions()
        for (popup in watchPopups) popup.release()
    }

    fun onWatchPopupsPause() {
        preloadGeneration++
        host.handler.removeCallbacks(saveDockIndex)
        host.handler.removeCallbacks(trimDock)
        persistDockIndex()
        cancelFocusedRead()
        for (p in watchPopups) p.onHomePause()
        // Keep the shelf exactly as it is: on Home / return the focused tile is usually the same,
        // and Android won't re-fire its focus listener, so hiding here made the row slide in again.
        if (shelfBox != null && shelfBox!!.getVisibility() == View.VISIBLE) {
            shelfBox!!.animate().cancel()
            if (shelfHiding) {
                hideShelfImmediate()
            } else {
                shelfBox!!.setAlpha(1f)
                shelfBox!!.setTranslationY(0f)
            }
        }
    }

    // On older TV GPUs, reading and blending two screen-sized layers can
    // stall the next frame. Fade through the grid's neutral shade in a single
    // textured draw. Both sides meet at exactly the same opaque colour.
    private inner class GridBackdrop : View(this@SceneHome.host) {
        private val paint: Paint = Paint(Paint.FILTER_BITMAP_FLAG or Paint.DITHER_FLAG)
        private val dockPaint: Paint = Paint()
        private val opaque: Paint = Paint(Paint.FILTER_BITMAP_FLAG)
        private val target: Rect = Rect()
        var animator: ValueAnimator? = null
        private var mix: Float = 0.toFloat()
        private var fromMix: Float = 0.toFloat()
        private var toMix: Float = 0.toFloat()
        private var dockTint: Int = -1
        private var singlePass: Boolean = false
        private var frame: Int = 0

        public override fun hasOverlappingRendering(): Boolean {
            return false
        }

        protected override fun onDraw(canvas: Canvas) {
            if (gridArt == null) return
            val fadingPhoto = singlePass && (frame and SceneGeometry.PHOTO) != 0
            var bitmap: Bitmap? = if (fadingPhoto) sceneView.fadeFrame((frame.ushr(16)) and 15) else gridArt
            val shadePhoto = fadingPhoto && bitmap == null
            if (shadePhoto) {
                // During initial loading and wallpaper changes the thumbnail
                // may not be ready. Shade the current photo only in that case.
                bitmap = sceneView.homeFrame()
                val dim = (frame.ushr(8)) and 255
                paint.setColorFilter(
                    if (dim == 0)
                        null
                    else
                        android.graphics.PorterDuffColorFilter(
                            (dim shl 24) or TvGrid.GRID_SHADE,
                            android.graphics.PorterDuff.Mode.SRC_OVER
                        )
                )
            }
            if (singlePass && !fadingPhoto) bitmap = gridFade!!.at(gridArt!!, (frame.ushr(20)) and 15)
            if (bitmap == null || bitmap.isRecycled()) bitmap = gridArt
            target.set(0, 0, getWidth(), getHeight())
            canvas.drawBitmap(bitmap!!, null, target, if (shadePhoto) paint else opaque)
        }

        private fun apply(fraction: Float) {
            val step = SceneGeometry.slide(
                fromMix,
                toMix,
                fraction,
                mix,
                singlePass,
                gridArt != null,
                host.ambientShowcase
            )
            frame = step.toInt()
            mix = java.lang.Float.intBitsToFloat((step.ushr(32)).toInt())
            // The cached dock previously carried the sky to the top of the
            // grid, then changed colour in a single frame after settling.
            val tint = frame and 255
            if (dockSurface != null && tint != dockTint) {
                dockTint = tint
                dockPaint.setColorFilter(
                    if (tint == 0)
                        null
                    else
                        android.graphics.PorterDuffColorFilter(
                            (tint shl 24) or 0x30312F,
                            android.graphics.PorterDuff.Mode.SRC_ATOP
                        )
                )
                dockSurface!!.setLayerPaint(if (tint == 0) null else dockPaint)
            }
            if (singlePass) {
                // Once both values refer to the same precomposited frame,
                // only the dock and moving cards still need to redraw.
                if ((frame and SceneGeometry.REDRAW) != 0) invalidate()
            } else
                setAlpha(mix)
            setVisibility(if ((frame and SceneGeometry.VISIBLE) != 0) View.VISIBLE else View.INVISIBLE)
            sceneView.setGridCovered((frame and SceneGeometry.COVERED) != 0)
        }

        fun transition(expanded: Boolean, slideMs: Int) {
            if (animator != null) animator!!.cancel()
            toMix = if (expanded) 1f else 0f
            fromMix = if (slideMs == 0) toMix else mix
            singlePass = gridFade != null && sceneView.homeFrame() != null && gridArt != null
            paint.setColorFilter(null)
            if (singlePass) setAlpha(1f)
            if (fromMix == toMix) {
                apply(1f)
                return
            }
            if (animator == null) {
                animator = ValueAnimator.ofFloat(0f, 1f)
                animator!!.addUpdateListener({ a -> apply(a.getAnimatedFraction()) })
            }
            // On the way back, keep the softer frames until the tray is
            // nearly at rest. Revealing the full photo too early makes the
            // GPU read a 1080p texture for most of the slide.
            val returning = singlePass && !expanded
            animator!!.setDuration((if (returning) slideMs else Math.round(slideMs * 0.9f)).toLong())
            animator!!.setInterpolator(if (returning) RETURN_PHOTO else SLIDE)
            animator!!.start()
        }
    }

    // Composite the scrim once at the blur texture's small resolution. During
    // a transition the GPU only has to blend one image, without a saveLayer.
    private fun updateGridBackdrop() {
        // Classic owns its own grid. Its hidden scene overlay never draws this artwork.
        if (Scenes.LOOK_SCENES != host.activeLook) return
        val source = host.glassSource.get()
        if (source == gridSource || source == null || source.isRecycled()) return
        gridSource = source
        // The grid and its glass share the same dimmed image. Sampling the
        // original bright sky a second time made the dock look like a cutout.
        val art = source.copy(Bitmap.Config.ARGB_8888, true)
        val scrim = GradientDrawable(
            GradientDrawable.Orientation.TOP_BOTTOM,
            intArrayOf(-0x11e6e4e8, -0x10f3f1f3, -0x4f9f8fb)
        )
        scrim.setBounds(0, 0, art.getWidth(), art.getHeight())
        val canvas = Canvas(art)
        scrim.draw(canvas)
        // Very soft reflection on the grid, independent of the wallpaper's
        // horizon. Bake at texture resolution rather than drawing per frame.
        val glow = Paint(Paint.DITHER_FLAG)
        canvas.scale(art.getWidth().toFloat(), art.getHeight().toFloat())
        canvas.scale(0.56f, 0.78f, 0.46f, 0.34f)
        glow.setShader(
            android.graphics.RadialGradient(
                0.46f,
                0.34f,
                0.49f,
                intArrayOf(0x48B1B2AE, 0x19999D9A, 0x00999D9A),
                null,
                android.graphics.Shader.TileMode.CLAMP
            )
        )
        canvas.drawPaint(glow)
        if (gridFade != null) {
            art.setHasAlpha(false)
            gridFade.trim()
            if (host.resumed) gridFade.prepare(art)
        }
        gridArt = art
        gridBackdrop.invalidate()
    }

    fun invalidateSceneGlass() {
        updateGridBackdrop()
        if (whoBar != null) whoBar!!.invalidate()
        if (weatherBtn != null) weatherBtn!!.invalidate()
        if (moonBtn != null) moonBtn!!.invalidate()
        if (dockSurface != null) dockSurface!!.invalidate()
        for (c in shelfCards) c.invalidate()
        for (p in watchPopups) p.invalidateGlass()
    }

    private fun dp(u: Float): Int {
        return host.dp(u)
    }

    // ---------------------------------------------------------------- Top Bar (Profile pill & Control Panel in top-right)

    private fun buildTopBar() {
        topRightRow = LinearLayout(host)
        topRightRow.setOrientation(LinearLayout.HORIZONTAL)
        topRightRow.setGravity(Gravity.CENTER_VERTICAL)
        topRightRow.setClipChildren(false)
        topRightRow.setClipToPadding(false)
        val grow = dp(6f)
        topRightRow.setPadding(grow, grow, grow, grow)

        // Top-right Profile Switcher Pill (next to Control Panel button; hidden if only 1 person)
        whoBar = LinearLayout(host)
        whoBar!!.setOrientation(LinearLayout.HORIZONTAL)
        whoBar!!.setGravity(Gravity.CENTER_VERTICAL)
        val pad = dp(3f)
        whoBar!!.setPadding(pad, pad, pad, pad)
        val whoGlass = MainActivity.LiquidGlass(
            dp(22f).toFloat(),
            0x6614161C,
            host.glassSource,
            host.screenW,
            host.screenH,
            host.unit
        )
        whoGlass.lens = dp(5f).toFloat()
        whoGlass.rimStrength = 0.45f
        whoBar!!.setBackground(whoGlass)
        whoBar!!.setFocusable(true)
        whoBar!!.setClickable(true)
        whoBar!!.setLongClickable(true)

        val whoFocusRing = GradientDrawable()
        whoFocusRing.setCornerRadius(dp(22f).toFloat())
        whoFocusRing.setColor(Color.TRANSPARENT)
        whoFocusRing.setStroke(dp(2f), Color.WHITE)

        whoBar!!.setOnFocusChangeListener({ v, has ->
            updateStatusButtons()
            v.setForeground(if (has) whoFocusRing else null)
            v.animate().scaleX(if (has) 1.05f else 1f).scaleY(if (has) 1.05f else 1f)
                .setDuration(180).setInterpolator(MainActivity.LIFT).start()
        })
        whoBar!!.setOnClickListener({ v ->
            val ps = Profiles.list(host)
            if (ps.size == 2) {
                val cur = Profiles.selection(host).id
                val next = if (ps.get(0).id == cur) ps.get(1).id else ps.get(0).id
                // switchProfile rebuilds the dock and refreshes the row.
                host.switchProfile(next)
                whoBar!!.requestFocus()
            } else {
                host.showProfilePicker(false)
            }
        })
        whoBar!!.setOnLongClickListener({ v ->
            host.showProfilePicker(false)
            true
        })

        val wlp = LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT,
            ViewGroup.LayoutParams.WRAP_CONTENT
        )
        wlp.rightMargin = dp(10f)
        topRightRow.addView(whoBar, wlp)
        refreshWhoBar()

        val mSize = dp(30f)
        weatherBtn = WeatherButton(host, mSize, 13f, Runnable({ this.updateStatusButtons() }))
        val wxlp = LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, mSize)
        wxlp.rightMargin = dp(8f)
        topRightRow.addView(weatherBtn, wxlp)

        // Top-right Control Panel Button
        moonBtn = LinearLayout(host)
        moonBtn!!.setOrientation(LinearLayout.HORIZONTAL)
        moonBtn!!.setGravity(Gravity.CENTER)
        val moonGlass = host.statusGlass(mSize)
        moonBtn!!.setBackground(moonGlass)
        moonBtn!!.setFocusable(true)
        moonBtn!!.setClickable(true)
        moonBtn!!.setLongClickable(true)

        homeTime = StatusClock(host, true)
        Ui.type(homeTime, "medium", 13f)
        homeTime.setTextColor(Color.WHITE)
        homeTime.setPadding(0, 0, dp(6f), 0)
        moonBtn!!.addView(homeTime)
        moonIcon = ImageView(host)
        moonIcon!!.setImageBitmap(Glyphs.get("controls", dp(19f), -0xb0b0a))
        moonBtn!!.addView(moonIcon, LinearLayout.LayoutParams(dp(25f), dp(25f)))

        // Focus: the glass lights up and catches more light on its rim - the button stays glass.
        moonBtn!!.setOnFocusChangeListener({ v, has ->
            moonGlass.setLit(has)
            moonGlass.setRimStrength(if (has) 1.5f else 0.48f)
            updateStatusButtons()
            homeTime.setTextColor(if (has) Ui.INK else Color.WHITE)
            v.animate().scaleX(if (has) 1.08f else 1f).scaleY(if (has) 1.08f else 1f)
                .setDuration(180).setInterpolator(MainActivity.LIFT).start()
        })
        moonBtn!!.setOnClickListener({ v -> host.showControlCenter() })
        moonBtn!!.setOnLongClickListener({ v ->
            host.showControlCenter()
            true
        })

        val mlp = LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT,
            mSize
        )
        topRightRow.addView(moonBtn, mlp)
        refreshMoonBtn()

        val trlp = FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT,
            ViewGroup.LayoutParams.WRAP_CONTENT,
            Gravity.TOP or Gravity.END
        )
        trlp.rightMargin = dp(ControlPanelOverlay.PANEL_END + ControlPanelOverlay.PROFILE_INSET - 15.5f) - grow
        trlp.topMargin = dp((ControlPanelOverlay.PANEL_TOP - 2).toFloat()) - grow
        overlay.addView(topRightRow, trlp)
    }

    fun refreshWhoBar() {
        if (whoBar == null) return
        if (whoBar!!.getChildCount() != 0) whoBar!!.removeAllViews()
        val selected = Profiles.selection(host)
        if (selected.count <= 1) {
            whoBar!!.setVisibility(View.GONE)
            return
        }
        whoBar!!.setVisibility(View.VISIBLE)
        val curId = selected.id
        for (p in Profiles.list(host)) {
            val active = p.id == curId
            val pill = TextView(host)
            Ui.type(pill, "semibold", 11f)
            pill.setText(I18n.profileName(host, p.name))
            pill.setPadding(dp(13f), dp(6f), dp(13f), dp(6f))
            pill.setSingleLine(true)
            if (active) {
                val abg = GradientDrawable()
                abg.setCornerRadius(dp(18f).toFloat())
                abg.setColor(-0xd000001)
                pill.setBackground(abg)
                pill.setTextColor(-0xeeeeec)
            } else {
                pill.setTextColor(-0x470b0b0a)
            }
            whoBar!!.addView(
                pill,
                LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                )
            )
        }
    }

    private fun updateStatusButtons() {
        val active = whoBar!!.isFocused() || weatherBtn!!.isFocused() || moonBtn!!.isFocused()
        whoBar!!.setAlpha(if (active) 1f else 0f)
        if (moonIcon == null) return
        if (active) {
            moonIcon!!.setTag(null)
            moonIcon!!.setImageBitmap(Glyphs.get("controls", dp(20f), if (moonBtn!!.hasFocus()) Ui.INK else Color.WHITE))
        } else {
            Profiles.showAvatar(moonIcon!!, Profiles.selection(host), dp(25f))
        }
    }

    fun refreshMoonBtn() {
        if (moonBtn == null) return
        homeTime.refresh()
        val large = Scenes.largeHomeClock(host)
        homeTime.setVisibility(if (large) View.GONE else View.VISIBLE)
        moonBtn!!.setPadding(if (large) dp(3f) else dp(15f), 0, dp(3f), 0)
        moonBtn!!.setMinimumWidth(dp(30f))
        updateStatusButtons()
    }

    fun shelfTop(): Int {
        return Math.min(dp(SHELF_TOP_DP), host.screenH - dp(150f) - dockHeight)
    }

    private fun buildKeepWatchingShelf() {
        val pad = dp(SHELF_HEADER_GAP_DP)
        shelfBox = object : LinearLayout(host) {
            public override fun hasOverlappingRendering(): Boolean {
                return false
            }
        }
        shelfBox!!.setOrientation(LinearLayout.VERTICAL)
        shelfBox!!.setClipChildren(false)
        shelfBox!!.setClipToPadding(false)
        shelfBox!!.setVisibility(View.GONE)

        shelfHeader = TextView(host)
        Ui.type(shelfHeader, "semibold", 14f)
        shelfHeader!!.setTextColor(-0xa0a0a09)
        shelfHeader!!.setShadowLayer(dp(6f).toFloat(), 0f, dp(1f).toFloat(), -0x80000000)
        shelfHeader!!.setText(I18n.s(host, "Continue watching", "İzlemeye devam et"))
        val hlp = LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT,
            ViewGroup.LayoutParams.WRAP_CONTENT
        )
        hlp.bottomMargin = 0
        hlp.leftMargin = pad
        shelfBox!!.addView(shelfHeader, hlp)

        shelfRow = object : LinearLayout(host) {
            public override fun hasOverlappingRendering(): Boolean {
                return false
            }
        }
        shelfRow!!.setOrientation(LinearLayout.HORIZONTAL)
        shelfRow!!.setClipChildren(false)
        shelfRow!!.setClipToPadding(false)
        shelfRow!!.setPadding(pad, pad, pad, pad)

        shelfScroll = android.widget.HorizontalScrollView(host)
        shelfScroll!!.setHorizontalScrollBarEnabled(false)
        shelfScroll!!.setOverScrollMode(View.OVER_SCROLL_NEVER)
        shelfScroll!!.setFocusable(false)
        shelfScroll!!.setClipChildren(false)
        shelfScroll!!.setClipToPadding(false)
        shelfScroll!!.addView(
            shelfRow,
            FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            )
        )
        shelfBox!!.addView(
            shelfScroll,
            LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            )
        )

        val slp = FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT,
            Gravity.TOP or Gravity.START
        )
        slp.leftMargin = dp(SHELF_LEFT_DP) - pad
        slp.rightMargin = dp(SHELF_LEFT_DP) - pad
        slp.topMargin = dp(SHELF_TOP_DP)
        overlay.addView(shelfBox, slp)
    }

    // Multiple launch activities can share one package. A preload queries the
    // package once. A background job can finish iterating the previous snapshot.
    private fun shelfPackages(): List<String>? {
        if (shelfPackages != null) return shelfPackages
        // Only the first row can show the shelf. Never query the providers
        // of every installed app merely because the grid exists below it.
        val packages = arrayOfNulls<String>(Math.min(currentDockCols, dockEntries.size))
        for (i in packages.indices) {
            val e = dockEntries.get(i)
            if ((
                e != null && e.pkg != null && !e.pkg!!.isEmpty() && GEAR_KEY != e.key &&
                    MORE_KEY != e.key && watchPopupFor(e.pkg) == null
                )
            )
                packages[i] = e.pkg
        }
        val first = CatalogOrder.extras(packages, 0)
        var n = 0
        for (i in first!!.indices)
            if (first[i] && packages[i] != null) packages[n++] = packages[i]
        return List(n) { packages[it]!! }.also { shelfPackages = it }
    }

    private fun cancelFocusedRead() {
        ++shelfLoadGen
        host.handler.removeCallbacks(pendingShelfLoad)
    }

    private fun syncShelfProfile() {
        val profile = Profiles.selection(host)
        if (shelfProfile != null && shelfProfile!!.id != profile.id) {
            ++preloadGeneration
            cancelFocusedRead()
            pkgWatchCache.clear()
            shelfThumbs.discard()
            // Never fade a previous profile's cards over the new selection.
            // Keep the current tile as the destination for its new row.
            clearShelfRow()
        }
        shelfProfile = profile
    }

    fun refreshKeepWatching() {
        if (shelfRow == null || host.io.isShutdown()) return
        refreshAfterLayout = false
        syncShelfProfile()
        ++preloadGeneration
        cancelFocusedRead()
        shelfHeader!!.setText(I18n.s(host, "Continue watching", "İzlemeye devam et"))
        if (!host.cwEnabled() || moreExpanded) {
            pkgWatchCache.clear()
            hideShelf()
            return
        }
        val packages = shelfPackages()
        for (i in pkgWatchCache.size - 1 downTo 0) {
            if (!packages!!.contains(pkgWatchCache.keyAt(i))) pkgWatchCache.removeAt(i)
        }
        if (activeShelfPkg != null || !packages!!.isEmpty()) host.io.execute(ShelfRead(this, packages))
    }

    private fun readFocusedShelf() {
        if (activeShelfPkg != null && !host.io.isShutdown() && host.cwEnabled() && !moreExpanded)
            host.io.execute(ShelfRead(this, null))
    }

    // Focused reads and preloads share one serial worker. Return to its queue
    // after each provider or cover, so moving the remote need not wait for a
    // full dock of thumbnails. No View or Activity crosses a blocking read.
    private class ShelfRead(home: SceneHome, private val packages: List<String>?) : Runnable, java.util.function.BooleanSupplier {
        private val owner: WeakReference<SceneHome>
        private val app: Context
        private val profile: Profiles.Selection?
        private val generation: Int
        private val batch: Int
        private val artwork: Int
        private val cache: WatchArt
        private val focus: String?
        private val focusLabel: String?
        private val labels: Array<String?>?
        private val history: WatchHistory.Batch?
        private var next: Int = 0
        private var cover: Int = 0
        private var pending: WatchShelf? = null

        override fun getAsBoolean(): Boolean {
            val home = owner.get()
            return (
                home != null && (
                    if (packages == null)
                        generation == home.shelfLoadGen
                    else
                        batch == home.preloadGeneration
                    )
                )
        }

        init {
            owner = home.shelfOwner
            app = home.host.getApplicationContext()
            profile = home.shelfProfile
            generation = home.shelfLoadGen
            batch = home.preloadGeneration
            cache = home.shelfThumbs
            artwork = cache.generation()
            focus = home.activeShelfPkg
            // Snapshot names while the UI owns the catalogue. A package
            // install or a rename may rebuild it while a cursor is blocked.
            focusLabel = if (focus == null) null else home.host.catalogLabel(focus)
            labels = if (packages == null) null else arrayOfNulls<String>(packages.size)
            if (packages != null) {
                for (i in labels!!.indices) labels[i] = home.host.catalogLabel(packages.get(i))
            }
            history = if (packages == null) null else WatchHistory.Batch()
            next = if (focus == null) 0 else -1
        }

        private fun read(pkg: String?, label: String?): WatchShelf {
            var label = label
            val rows = MediaWatchService.Store.listForPackage(app, profile, pkg, history, this)
            if (rows.isEmpty() || !getAsBoolean()) return WatchShelf.EMPTY
            if (label == null) label = MainActivity.packageLabel(app, pkg)
            return WatchShelf(
                pkg,
                label,
                rows,
                I18n.s(app, " min left", " dk kaldı"),
                I18n.s(app, "Resume playback", "Oynatmaya devam et")
            )
        }

        private fun publish(pkg: String?, cards: WatchShelf?, focused: Boolean) {
            val home = owner.get()
            if (home == null || !getAsBoolean()) return
            home.host.handler.post({
                val current = owner.get()
                if (current == null || !getAsBoolean() || profile!!.id != Profiles.selection(app).id) return@post
                current.pkgWatchCache.put(pkg, cards)
                if (focused && generation == current.shelfLoadGen && pkg == current.activeShelfPkg)
                    current.populateWatchRow(pkg, cards)
            })
        }

        private fun yieldWorker() {
            val home = owner.get()
            if (home == null || !getAsBoolean()) return
            try {
                home.host.io.execute(this)
            } catch (stopped: java.util.concurrent.RejectedExecutionException) {
                if (!home.host.io.isShutdown()) throw stopped
            }
        }

        public override fun run() {
            if (!getAsBoolean() || profile!!.id != Profiles.selection(app).id) return
            if (next < 0) {
                next = 0
                publish(focus, read(focus, focusLabel), true)
                if (packages != null && !packages.isEmpty()) yieldWorker()
                return
            }
            while (pending != null && cover < pending!!.size) {
                val url = pending!!.item(cover++).backdrop
                if (url == null || url.isEmpty() || cache.get(url) != null) continue
                val bitmap = Suggestions.image(app, url, "w300", 240)
                if (bitmap != null && getAsBoolean()) cache.store(artwork, url, bitmap)
                if (cover < pending!!.size || next < packages!!.size) yieldWorker()
                return
            }
            pending = null
            while (next < packages!!.size) {
                val index = next++
                val pkg = packages.get(index)
                if (pkg == focus) continue
                pending = read(pkg, labels!![index])
                cover = 0
                publish(pkg, pending, false)
                if (!pending!!.isEmpty || next < packages.size) yieldWorker()
                return
            }
        }
    }

    fun onDockTileFocusForShelf(tile: View, a: MainActivity.AppEntry?, isGear: Boolean, isMore: Boolean, popup: WatchPopup?, has: Boolean) {
        if (has) {
            if ((
                isGear || isMore || dockTiles.indexOf(tile) !in 0 until currentDockCols || a == null || a.pkg.isNullOrEmpty() ||
                    moveDockIdx >= 0 || !host.cwEnabled() || moreExpanded ||
                    (popup != null && popup.isShowing)
                )
            ) {
                hideShelf()
                return
            }
            showShelfForPackage(tile, a.pkg)
        } else {
            overlay.post(Runnable({ this.hideShelfIfFocusLeft() }))
        }
    }

    private fun showShelfForPackage(tile: View, pkg: String?) {
        syncShelfProfile()
        activeShelfTile = tile
        activeShelfPkg = pkg
        shelfHeader!!.setText(I18n.s(host, "Continue watching", "İzlemeye devam et"))
        val cached = pkgWatchCache.get(pkg)
        if (cached != null && !cached.isEmpty) {
            populateWatchRow(pkg, cached)
        } else {
            // Clear the previous app’s focus targets before the new provider responds.
            animateShelfOut()
        }
        // Do not query every tile crossed while a direction is held.
        cancelFocusedRead()
        host.handler.postDelayed(pendingShelfLoad, 130L)
    }

    private fun hideShelfIfFocusLeft() {
        val f = host.getCurrentFocus()
        if ((
            f != null && (
                (
                    f === activeShelfTile || shelfCards.contains(f) ||
                        host.menuLayer != null
                    )
                )
            )
        ) {
            return
        }
        if (f != null && dockTiles.contains(f)) {
            return
        }
        hideShelf()
    }

    fun hideShelf() {
        // A continue-watching popup took over (or tvOS Home just resumed): swap instantly.
        if (isAnyPopupShowing || cwAnimSuppressed()) {
            hideShelfImmediate()
            return
        }
        cancelFocusedRead()
        activeShelfTile = null
        activeShelfPkg = null
        animateShelfOut()
    }

    fun isOtherPopupShowing(self: WatchPopup): Boolean {
        for (p in watchPopups) if (p != self && p.isShowing) return true
        return false
    }

    fun hideShelfImmediate() {
        cancelFocusedRead()
        activeShelfTile = null
        activeShelfPkg = null
        clearShelfRow()
    }

    private fun clearShelfRow() {
        shelfHiding = false
        if (shelfRow != null) shelfRow!!.removeAllViews()
        shelfCards.clear()
        if (shelfBox != null) {
            shelfBox!!.animate().cancel()
            shelfBox!!.setAlpha(1f)
            shelfBox!!.setTranslationY(0f)
            shelfBox!!.setVisibility(View.GONE)
        }
    }

    private fun animateShelfOut() {
        shelfCards.clear()
        if (shelfBox == null || shelfBox!!.getVisibility() != View.VISIBLE) {
            shelfHiding = false
            if (shelfRow != null) shelfRow!!.removeAllViews()
            if (shelfBox != null) shelfBox!!.setVisibility(View.GONE)
            return
        }
        if (shelfHiding) return
        shelfHiding = true
        shelfBox!!.animate().cancel()
        shelfBox!!.animate()
            .alpha(0f)
            .translationY(dp(8f).toFloat())
            .setDuration(140)
            .withEndAction({
                if (shelfHiding) {
                    shelfHiding = false
                    shelfBox!!.setVisibility(View.GONE)
                    shelfBox!!.setTranslationY(0f)
                    if (shelfRow != null) shelfRow!!.removeAllViews()
                }
            })
            .start()
    }

    private fun populateWatchRow(pkg: String?, cards: WatchShelf?) {
        if ((
            cards == null || cards.isEmpty || !host.cwEnabled() || moreExpanded || moveDockIdx >= 0 ||
                pkg == null || pkg != activeShelfPkg
            )
        ) {
            val wasFocusedInShelf = shelfCards.contains(host.getCurrentFocus())
            animateShelfOut()
            if (wasFocusedInShelf) {
                focusDock(focusedDockIdx)
            }
            return
        }
        val wasVisible = shelfBox!!.getVisibility() == View.VISIBLE && !shelfHiding
        if ((
            wasVisible && shelfCards.size == cards.size &&
                cards.samePresentation(shelfCards.firstOrNull()?.tag as? WatchShelf)
            )
        ) {
            // A deep link or an exact resume position can change independently
            // of the picture, labels and the rounded progress on screen.
            for (i in shelfCards.indices) shelfCards.get(i).setTag(cards)
            return
        }
        val focusedSlot = shelfCards.indexOf(host.getCurrentFocus())
        shelfRow!!.removeAllViews()
        shelfCards.clear()
        if (shelfScroll != null) shelfScroll!!.scrollTo(0, 0)
        val cardW = dp(SHELF_CARD_W_DP)
        val cardH = dp(SHELF_CARD_H_DP)
        val gap = dp(SHELF_CARD_GAP_DP)
        val appLabel = watchAppLabel(cards.appName)
        for (i in 0 until cards.size) {
            val card = buildWatchCard(cards, appLabel, i, cardW, cardH)
            val lp = LinearLayout.LayoutParams(cardW, cardH)
            if (i > 0) lp.leftMargin = gap
            shelfRow!!.addView(card, lp)
            shelfCards.add(card)
        }
        val wasHiding = shelfHiding
        shelfHiding = false
        shelfBox!!.animate().cancel()
        shelfBox!!.setVisibility(View.VISIBLE)
        if (wasVisible || isAnyPopupShowing || cwAnimSuppressed()) {
            // Switching between apps that both have a continue-watching row: no re-animation.
            shelfBox!!.setAlpha(1f)
            shelfBox!!.setTranslationY(0f)
        } else {
            if (!wasHiding) {
                shelfBox!!.setAlpha(0f)
                shelfBox!!.setTranslationY(dp(10f).toFloat())
            }
            shelfBox!!.animate()
                .alpha(1f)
                .translationY(0f)
                .setDuration(180)
                .setInterpolator(MainActivity.LIFT)
                .withEndAction(null)
                .start()
        }
        if (focusedSlot >= 0 && !shelfCards.isEmpty()) {
            shelfCards.get(Math.min(focusedSlot, shelfCards.size - 1)).requestFocus()
        }
    }

    fun watchAppLabel(name: String?): String {
        return if (name != null) name.uppercase(I18n.locale(host)) else ""
    }

    private fun buildWatchCard(cards: WatchShelf?, appLabel: String, index: Int, cardW: Int, cardH: Int): View {
        val item = cards!!.item(index)
        val card = watchCard(cards.pkg, appLabel, item.title, cards.subtitle(index), cards.progress(index), null, cardW, cardH, { v, has ->
            if (has) {
                focusedShelfIdx = index
            } else {
                overlay.post(Runnable({ this.hideShelfIfFocusLeft() }))
            }
        })
        card.setLongClickable(true)
        card.setTag(cards)
        card.setOnClickListener({ v -> host.openHeroItem((v.getTag() as WatchShelf).item(index)) })
        card.setOnLongClickListener({ v ->
            val current = v.getTag() as WatchShelf
            showWatchCardMenu(v, current.pkg, current.item(index))
            true
        })
        // The package map holds metadata only. Visible cards own their
        // pictures, and a single bounded cache handles offscreen reuse.
        if (item.backdrop != null && !item.backdrop!!.isEmpty()) {
            val thumbIv = card.findViewWithTag<ImageView>(WATCH_THUMB)
            val url = item.backdrop
            val cached = shelfThumbs.get(url)
            if (thumbIv != null && cached != null)
                thumbIv.setImageBitmap(cached)
            else if (thumbIv != null && !host.io.isShutdown()) {
                loadCover(shelfOwner, host, shelfThumbs, url!!, thumbIv)
            }
        }
        return card
    }

    /**
     * The Keep Watching glass card: thumbnail, app name, title, subtitle, progress bar.
     * WatchPopup uses it too, so both rows look the same. Callers set click handling.
     */
    fun watchCard(
        pkg: String?,
        appLabel: String,
        title: String?,
        subtitle: String?,
        progress: Float,
        picture: Bitmap?,
        cardW: Int,
        cardH: Int,
        onFocus: View.OnFocusChangeListener?
    ): View {
        val card = object : LinearLayout(host) {
            public override fun hasOverlappingRendering(): Boolean {
                return false
            }
        }
        card.setOrientation(LinearLayout.HORIZONTAL)
        card.setGravity(Gravity.CENTER_VERTICAL)
        val pad = dp(8f)
        card.setPadding(pad, pad, dp(12f), pad)
        card.setFocusable(true)
        card.setClickable(true)

        val r = dp(15f).toFloat()
        val glass = MainActivity.LiquidGlass(
            r,
            -0x7de9e6de,
            host.glassSource,
            host.screenW,
            host.screenH,
            host.unit
        )
        glass.lens = dp(6f).toFloat()
        glass.rimStrength = 0.42f
        card.setBackground(glass)

        val sheen = Ui.cardSheen(r, host.unit)

        // Left thumbnail (16:9)
        val tw = dp(84f)
        val th = dp(48f)
        val thumb = ImageView(host)
        thumb.setScaleType(ImageView.ScaleType.CENTER_CROP)
        val tbg = GradientDrawable()
        tbg.setCornerRadius(dp(8.5f).toFloat())
        tbg.setColor(-0xe5e3de)
        thumb.setBackground(tbg)
        thumb.setOutlineProvider(host.roundedOutline(floatArrayOf(dp(8.5f).toFloat())))
        thumb.setClipToOutline(true)
        thumb.setTag(WATCH_THUMB)
        if (picture != null) thumb.setImageBitmap(picture)
        card.addView(thumb, LinearLayout.LayoutParams(tw, th))

        // Right text column + progress bar
        val body = LinearLayout(host)
        body.setOrientation(LinearLayout.VERTICAL)
        body.setGravity(Gravity.CENTER_VERTICAL)
        val blp = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        blp.leftMargin = dp(10f)
        card.addView(body, blp)

        // App icon + uppercase app name
        val metaRow = LinearLayout(host)
        metaRow.setOrientation(LinearLayout.HORIZONTAL)
        metaRow.setGravity(Gravity.CENTER_VERTICAL)
        val appLogo = getSquareAppLogo(pkg!!)
        if (appLogo != null) {
            val aiv = ImageView(host)
            aiv.setScaleType(ImageView.ScaleType.CENTER_CROP)
            aiv.setImageBitmap(appLogo)
            aiv.setOutlineProvider(host.roundedOutline(floatArrayOf(dp(2.5f).toFloat())))
            aiv.setClipToOutline(true)
            val alp = LinearLayout.LayoutParams(dp(10f), dp(10f))
            alp.rightMargin = dp(4.5f)
            metaRow.addView(aiv, alp)
        }
        val appTxt = TextView(host)
        Ui.type(appTxt, "semibold", 8f)
        appTxt.setTextColor(-0x470b0b0a)
        appTxt.setLetterSpacing(0.06f)
        appTxt.setSingleLine(true)
        appTxt.setEllipsize(TextUtils.TruncateAt.END)
        appTxt.setText(appLabel)
        metaRow.addView(appTxt)
        body.addView(metaRow)

        // Title
        val titleTxt = TextView(host)
        Ui.type(titleTxt, "semibold", 11.5f)
        titleTxt.setTextColor(-0xb0b0a)
        titleTxt.setSingleLine(true)
        titleTxt.setEllipsize(TextUtils.TruncateAt.END)
        titleTxt.setText(title)
        val tlp = LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT
        )
        tlp.topMargin = dp(1f)
        body.addView(titleTxt, tlp)

        // Subtitle
        val subTxt = TextView(host)
        Ui.type(subTxt, "regular", 9.2f)
        subTxt.setTextColor(-0x470b0b0a)
        subTxt.setSingleLine(true)
        subTxt.setEllipsize(TextUtils.TruncateAt.END)
        subTxt.setText(subtitle)
        body.addView(subTxt)

        // Progress bar
        val barTrack = FrameLayout(host)
        val trBg = GradientDrawable()
        trBg.setCornerRadius(dp(1.5f).toFloat())
        trBg.setColor(0x2EFFFFFF)
        barTrack.setBackground(trBg)
        val barFill = View(host)
        val flBg = GradientDrawable()
        flBg.setCornerRadius(dp(1.5f).toFloat())
        flBg.setColor(-0x14000001)
        barFill.setBackground(flBg)
        val maxBarW = cardW - tw - dp(30f)
        val fillW = Math.max(dp(6f), Math.round(maxBarW * Math.max(0.05f, Math.min(1f, progress))))
        barTrack.addView(barFill, FrameLayout.LayoutParams(fillW, ViewGroup.LayoutParams.MATCH_PARENT))
        val prlp = LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            dp(2.5f)
        )
        prlp.topMargin = dp(4.5f)
        body.addView(barTrack, prlp)

        card.setOnFocusChangeListener({ v, has ->
            v.setForeground(if (has) sheen else null)
            v.setTranslationZ((if (has) dp(9f) else 0).toFloat())
            v.animate().scaleX(if (has) 1.035f else 1f).scaleY(if (has) 1.035f else 1f)
                .translationY((if (has) -dp(2f) else 0).toFloat())
                .setDuration(180).setInterpolator(MainActivity.LIFT).start()
            if (onFocus != null) onFocus.onFocusChange(v, has)
        })
        return card
    }

    /**
     * Placeholder version of {@link #watchCard}: same glass card and layout, with soft blocks
     * where the thumbnail, app name, title, subtitle and progress bar go. The blocks pulse
     * gently; {@code index} staggers the pulse so a row of them ripples. Not focusable.
     */
    fun ghostWatchCard(index: Int): View {
        val card = LinearLayout(host)
        card.setOrientation(LinearLayout.HORIZONTAL)
        card.setGravity(Gravity.CENTER_VERTICAL)
        val pad = dp(8f)
        card.setPadding(pad, pad, dp(12f), pad)
        val glass = MainActivity.LiquidGlass(
            dp(15f).toFloat(),
            -0x7de9e6de,
            host.glassSource,
            host.screenW,
            host.screenH,
            host.unit
        )
        glass.lens = dp(6f).toFloat()
        glass.rimStrength = 0.42f
        card.setBackground(glass)

        val thumb = ghostBlock(dp(8.5f).toFloat())
        card.addView(thumb, LinearLayout.LayoutParams(dp(84f), dp(48f)))

        val body = LinearLayout(host)
        body.setOrientation(LinearLayout.VERTICAL)
        body.setGravity(Gravity.CENTER_VERTICAL)
        val blp = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        blp.leftMargin = dp(10f)
        card.addView(body, blp)

        // App name, title, subtitle: widths vary a little per card so the row doesn't look stamped.
        ghostLine(body, 44, 7, 0)
        ghostLine(body, if (index % 2 == 0) 132 else 108, 11, 5)
        ghostLine(body, if (index % 2 == 0) 78 else 92, 8, 5)
        val bar = ghostBlock(dp(1.5f).toFloat())
        val plp = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(2.5f))
        plp.topMargin = dp(7f)
        body.addView(bar, plp)

        val pulse = ValueAnimator.ofFloat(0.45f, 1f)
        pulse.setDuration(850)
        pulse.setStartDelay(index * 140L)
        pulse.setRepeatMode(ValueAnimator.REVERSE)
        pulse.setRepeatCount(ValueAnimator.INFINITE)
        pulse.addUpdateListener({ a ->
            val alpha = a.getAnimatedValue() as Float
            thumb.setAlpha(alpha)
            for (i in 0 until body.getChildCount()) body.getChildAt(i).setAlpha(alpha)
        })
        card.addOnAttachStateChangeListener(object : View.OnAttachStateChangeListener {
            public override fun onViewAttachedToWindow(v: View) {
                if (!pulse.isStarted()) pulse.start()
            }

            public override fun onViewDetachedFromWindow(v: View) {
                pulse.cancel()
            }
        })
        return card
    }

    private fun ghostLine(body: LinearLayout, width: Int, height: Int, top: Int) {
        val lp = LinearLayout.LayoutParams(dp(width.toFloat()), dp(height.toFloat()))
        lp.topMargin = dp(top.toFloat())
        body.addView(ghostBlock(dp(3.5f).toFloat()), lp)
    }

    private fun ghostBlock(radius: Float): View {
        val v = View(host)
        val bg = GradientDrawable()
        bg.setCornerRadius(radius)
        bg.setColor(0x2EFFFFFF)
        v.setBackground(bg)
        return v
    }

    /**
     * Fades the Keep Watching row out while a continue-watching popup sits in front of it.
     * Checks all popups, so moving from one app's tile straight to another's keeps it hidden.
     */
    fun updateShelfDim() {
        var dim = false
        for (p in watchPopups) dim = dim or p.isShowing
        val a = if (dim) 0f else 1f
        if (shelfHeader != null) {
            shelfHeader!!.animate().cancel()
            shelfHeader!!.setAlpha(a)
        }
        if (shelfRow != null) {
            shelfRow!!.animate().cancel()
            shelfRow!!.setAlpha(a)
        }
    }

    private fun showWatchCardMenu(anchor: View, pkg: String?, item: Suggestions.Item) {
        val plan = if (item.key != null)
            intArrayOf(2, MenuPlan.RESUME, MenuPlan.REMOVE)
        else
            intArrayOf(1, MenuPlan.RESUME)
        host.showMenu(anchor, item.title, plan, { action ->
            if (action == MenuPlan.RESUME)
                host.openHeroItem(item)
            else if (action == MenuPlan.REMOVE) {
                item.key?.let { key -> MediaWatchService.Store.remove(host, key) }
                if (pkg != null) pkgWatchCache.remove(pkg)
                refreshKeepWatching()
            }
        })
    }

    // ---------------------------------------------------------------- Bottom Frosted Glass Dock

    private fun buildBottomDock() {
        dockContainer = LinearLayout(host)
        dockContainer!!.setOrientation(LinearLayout.VERTICAL)
        dockContainer!!.setGravity(Gravity.CENTER_HORIZONTAL)
        dockContainer!!.setClipChildren(false)
        dockContainer!!.setClipToPadding(false)

        val captions = FrameLayout(host)
        captions.setClipChildren(false)
        captions.setClipToPadding(false)
        previousLabel = newCaption()
        captions.addView(previousLabel, host.match())
        dockLabel = newCaption()
        captions.addView(dockLabel, host.match())
        val llp = LinearLayout.LayoutParams(
            dp(340f),
            dp(23f)
        )
        llp.topMargin = dp(2f)

        dockBox = LinearLayout(host)
        dockBox!!.setOrientation(LinearLayout.VERTICAL)
        dockBox!!.setGravity(Gravity.START)
        dockBox!!.setClipChildren(false)
        dockBox!!.setClipToPadding(false)
        // In More, large libraries scroll inside a stationary sheet. The label
        // and the top shortcuts stay outside the scrolling area.
        dockViewport = object : android.widget.ScrollView(host) {
            protected override fun onMeasure(widthSpec: Int, heightSpec: Int) {
                val max = Math.min(dp(475f), View.MeasureSpec.getSize(heightSpec))
                super.onMeasure(widthSpec, View.MeasureSpec.makeMeasureSpec(max, View.MeasureSpec.AT_MOST))
            }

            protected override fun dispatchDraw(canvas: Canvas) {
                // Clip only the rows outside the scrollable library. Leave
                // breathing room for the coloured shadow on the outer edges.
                if (dockBox!!.getHeight() <= getHeight()) {
                    super.dispatchDraw(canvas)
                    return
                }
                val saved = canvas.save()
                val overscan = dp(24f)
                canvas.clipRect(
                    -overscan,
                    getScrollY() - overscan,
                    getWidth() + overscan,
                    getScrollY() + getHeight() + overscan
                )
                super.dispatchDraw(canvas)
                canvas.restoreToCount(saved)
            }
        }
        dockViewport.setClipChildren(false)
        dockViewport.setClipToPadding(false)
        dockViewport.setFocusable(false)
        dockViewport.setSmoothScrollingEnabled(false)
        dockViewport.setOnScrollChangeListener({ v, x, y, oldX, oldY ->
            dockSurface!!.setTranslationY((-y).toFloat())
            positionDock(false)
        })
        dockViewport.setVerticalScrollBarEnabled(false)
        dockViewport.setOverScrollMode(View.OVER_SCROLL_NEVER)
        dockViewport.addView(
            dockBox,
            FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            )
        )

        // Cache only the stationary glass. Moving focus must not redraw five
        // full-width shader passes or clip every tile against two round outlines.
        val tray = object : FrameLayout(host) {
            protected override fun onMeasure(widthSpec: Int, heightSpec: Int) {
                measureChild(dockViewport, widthSpec, heightSpec)
                val w = dockViewport.getMeasuredWidth()
                val h = dockViewport.getMeasuredHeight()
                dockSurface!!.measure(
                    View.MeasureSpec.makeMeasureSpec(w, View.MeasureSpec.EXACTLY),
                    View.MeasureSpec.makeMeasureSpec(dockHeight, View.MeasureSpec.EXACTLY)
                )
                setMeasuredDimension(w, h)
            }
        }
        tray.setClipChildren(false)
        dockSurface = MainActivity.DockSurface(host, null)
        dockSurface!!.setLayerType(View.LAYER_TYPE_HARDWARE, null)
        tray.addView(dockSurface, host.match())
        tray.addView(
            dockViewport,
            FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            )
        )
        dockContainer!!.addView(
            tray,
            LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            )
        )

        dockContainer!!.addView(captions, llp)
        val dlp = FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT,
            ViewGroup.LayoutParams.WRAP_CONTENT,
            Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL
        )
        dlp.bottomMargin = dp(8f)
        dockContainer!!.addOnLayoutChangeListener({ v, l, t, r, b, ol, ot, or, ob -> positionDock(false) })
        overlay.addView(dockContainer, dlp)
    }

    // Home exposes just the edge of row two. In the library the dock sits
    // at the upper safe area, even if only a couple of apps follow it.
    private fun positionDock(animate: Boolean) {
        if (dockViewport.getHeight() == 0 || focusedDockIdx >= dockTiles.size) return
        val expanded = focusedDockIdx >= currentDockCols
        val row = dockTiles.get(focusedDockIdx).getParent() as View
        DockGeometry.position(
            dockPosition, expanded, host.unit, dockViewport.getHeight(), dockHeight,
            dockContainer!!.getTop(), row.getBottom(), row.getHeight(), dockViewport.getScrollY(),
            dockLabel!!.getHeight(), dockBox!!.getPaddingBottom(), if (animate) dockContainer!!.getTranslationY() else 0f,
            if (animate) GRID_MS else 0
        )
        captionY = java.lang.Float.intBitsToFloat(dockPosition[0])
        val anchor = dockPosition[1]
        val offset = dockPosition[2]
        val duration = dockPosition[3]
        // A layout pass can arrive during the fade back to an unlabelled
        // dock. The departing name still belongs under its original row.
        if (!animate && captionIndex == focusedDockIdx) dockLabel!!.setTranslationY(captionY)
        // Cache the glass at its Home location even if the wallpaper rotates
        // while the dock is raised. Only the layer tint travels with the grid.
        (dockSurface!!.getBackground() as MainActivity.LiquidGlass).anchorY(anchor)
        // A caption change requests layout. That callback used to cancel a
        // just-started slide and jump the whole grid to its final position.
        if (gridOpen == expanded && dockTarget == offset) return
        dockTarget = offset
        gridOpen = expanded
        gridBackdrop.transition(expanded, duration)
        val next = dockBox!!.getChildAt(1)
        // The tip of row two and a dock caption occupy the same strip.
        val peek = if (expanded || moveDockIdx >= 0 || Scenes.isDockNamesShown(host))
            0
        else
            dockMetrics!![DockGeometry.PEEK]
        dockContainer!!.animate().cancel()
        topRightRow.animate().cancel()
        if (next != null) next.animate().cancel()
        if (duration > 0) {
            dockContainer!!.animate().translationY(offset.toFloat()).setDuration(duration.toLong()).setInterpolator(SLIDE).start()
            if (next != null) next.animate().translationY(peek.toFloat()).setDuration(duration.toLong()).setInterpolator(SLIDE).start()
            topRightRow.animate().alpha((if (expanded) 0 else 1).toFloat()).setDuration(Math.min(155, duration).toLong()).start()
        } else {
            dockContainer!!.setTranslationY(offset.toFloat())
            if (next != null) next.setTranslationY(peek.toFloat())
            topRightRow.setAlpha(if (expanded) 0f else 1f)
        }
    }

    private fun newCaption(): TextView {
        val label = Ui.tileCaption(host, true)
        label.setPadding(dp(13f), 0, dp(13f), 0)
        label.setShadowLayer(dp(5f).toFloat(), 0f, dp(1f).toFloat(), -0x11000000)
        label.setVisibility(View.INVISIBLE)
        return label
    }

    private fun hideCaption(label: TextView?, duration: Int) {
        if (label!!.getVisibility() != View.VISIBLE) return
        label.animate().cancel()
        label.animate().alpha(0f).setDuration(duration.toLong()).setInterpolator(MainActivity.FOCUS_CURVE)
            .withEndAction({ label.setVisibility(View.INVISIBLE) }).start()
    }

    private fun updateDockTooltip(tile: View?, text: String?) {
        if (dockLabel == null) return
        val showName = if (focusedDockIdx >= currentDockCols) Scenes.isGridNamesShown(host) else Scenes.isDockNamesShown(host)
        if (text == null || text.isEmpty() || tile == null || (moveDockIdx < 0 && !showName)) {
            captionIndex = -1
            hideCaption(dockLabel, 115)
            return
        }
        // Keep the departing title anchored to its own column and row.
        val outgoing = dockLabel
        dockLabel = previousLabel
        previousLabel = outgoing
        hideCaption(outgoing, Math.min(175, MainActivity.APP_SETTLE_MS))
        val incoming = dockLabel
        captionIndex = focusedDockIdx
        incoming!!.animate().cancel()
        incoming.setText(text)
        incoming.setTranslationY(captionY)
        incoming.setVisibility(View.VISIBLE)
        incoming.setAlpha(0f)
        incoming.animate().alpha(1f).setDuration(Math.min(145, MainActivity.APP_FOCUS_MS).toLong())
            .setInterpolator(MainActivity.FOCUS_CURVE).start()
        if ((
            dockBox != null && dockBox!!.getWidth() > 0 && tile.getWidth() > 0 &&
                !dockBox!!.isLayoutRequested() && !tile.isLayoutRequested()
            )
        ) {
            alignCaption(incoming, tile, text)
        } else {
            val target = if (dockBox != null) dockBox else tile
            target!!.post({ alignCaption(incoming, tile, text) })
        }
    }

    private fun alignCaption(incoming: TextView?, tile: View?, text: String?) {
        if (incoming !== dockLabel || captionIndex != focusedDockIdx) return
        if (dockBox == null || dockBox!!.getWidth() <= 0 || tile!!.getWidth() <= 0) return
        val parent = tile.getParent() as? View
        val rowLeft = if (parent != null) parent.getLeft() else 0
        val tileCenterInDock = rowLeft.toFloat() + tile.getLeft().toFloat() + tile.getWidth() / 2f
        val dockCenter = dockBox!!.getWidth() / 2f
        val labelW = Math.min(dp(340f).toFloat(), dockLabel!!.getPaint().measureText(text) + dp(26f))
        val limit = Math.max(0f, (host.screenW - labelW) / 2f - dp(12f))
        dockLabel!!.setTranslationX(Math.max(-limit, Math.min(limit, tileCenterInDock - dockCenter)))
    }

    fun dockSizeChanged(): Boolean {
        if (dockGrid == null) return false
        val next = Scenes.dockGrid(host, host.screenW, host.unit)
        return (
            next!!.columns != dockGrid!!.columns || next.width != dockGrid!!.width || next.tile != dockGrid!!.tile ||
                next.padX != dockGrid!!.padX || next.padY != dockGrid!!.padY
            )
    }

    fun rebuildDock() {
        if (dockBox == null) return
        host.handler.removeCallbacks(trimDock)
        ++preloadGeneration
        cancelFocusedRead()
        val savedFocusIdx = focusedDockIdx
        returnColumn = -1
        stopDockWiggle()
        dockBox!!.setDescendantFocusability(ViewGroup.FOCUS_BLOCK_DESCENDANTS)
        dockBox!!.removeAllViews()
        dockTiles.clear()
        dockEntries.clear()
        shelfPackages = null

        for (i in host.apps.indices) {
            val entry = host.apps.get(i)
            if (entry.inDock) dockEntries.add(entry)
        }
        dockEntries.addAll(host.usbTiles.entries)
        var hasOther = false
        for (i in host.otherApps.indices) {
            val entry = host.otherApps.get(i)
            if (!entry.inDock) continue
            hasOther = true
            if (!moreExpanded) break
            dockEntries.add(entry)
        }

        // The number of installed apps never changes the size of a favourite.
        val grid = Scenes.dockGrid(host, host.screenW, host.unit)
        dockGrid = grid
        val tileW = grid!!.tile
        dockMetrics = DockGeometry.row(dockMetrics, grid, host.unit)
        val tileH = dockMetrics!![DockGeometry.HEIGHT]
        val padH = grid.padX
        val padV = grid.padY
        dockTarget = Integer.MIN_VALUE
        dockSurface!!.follow(false, false, 0)
        dockBox!!.setPadding(padH, padV, padH, padV)
        val trayHeight = dockMetrics!![DockGeometry.TRAY]
        if (dockHeight != trayHeight || dockSurface!!.getBackground() == null) {
            dockHeight = trayHeight
            dockSurface!!.setBackground(host.dockBackground(dockHeight))
        }
        val cols = grid.columns
        currentDockCols = cols
        if (!hasOther) moreExpanded = false
        if (hasOther) {
            val moreEntry = MainActivity.AppEntry()
            moreEntry.key = MORE_KEY
            moreEntry.label = if (moreExpanded)
                I18n.s(host, "Fewer apps", "Daha az uygulama")
            else
                I18n.s(host, "Other apps", "Diğer uygulamalar")
            dockEntries.add(moreEntry)
        }

        var row: LinearLayout? = null
        for (i in dockEntries.indices) {
            if (i % cols == 0) {
                row = LinearLayout(host)
                row.setOrientation(LinearLayout.HORIZONTAL)
                row.setGravity(Gravity.CENTER_VERTICAL)
                row.setClipChildren(false)
                row.setClipToPadding(false)
                val rlp = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                )
                if (i > 0) rlp.topMargin = dockMetrics!![DockGeometry.ROW_GAP]
                dockBox!!.addView(row, rlp)
            }
            val tile = buildDockTile(dockEntries.get(i), i, tileW, tileH)
            val tlp = LinearLayout.LayoutParams(tileW, tileH)
            tlp.leftMargin = dockMetrics!![DockGeometry.GAPS + i % cols]
            row!!.addView(tile, tlp)
            dockTiles.add(tile)
        }
        dockBox!!.setDescendantFocusability(ViewGroup.FOCUS_AFTER_DESCENDANTS)
        focusedDockIdx = Math.max(0, Math.min(savedFocusIdx, dockTiles.size - 1))
        // The previous tile would keep its whole detached row alive.
        if (activeShelfPkg != null) {
            activeShelfTile = null
            var i = 0
            while (!moreExpanded && i < cols && i < dockEntries.size) {
                if (activeShelfPkg == dockEntries.get(i).pkg) {
                    activeShelfTile = dockTiles.get(i)
                    break
                }
                ++i
            }
            if (activeShelfTile == null) hideShelfImmediate()
        }
        refreshAfterLayout = !moreExpanded && moveDockIdx < 0
        val shelfLp = shelfBox!!.getLayoutParams() as FrameLayout.LayoutParams
        shelfLp.topMargin = shelfTop()
        shelfBox!!.setLayoutParams(shelfLp)
        for (popup in watchPopups) popup.rebindDock()
        requestDockLayout()
    }

    private fun finishDockLayout() {
        positionDock(false)
        if (dockBox!!.isAttachedToWindow()) warmNeighbours()
        if (refreshAfterLayout && host.resumed && Scenes.LOOK_SCENES == host.activeLook)
            refreshKeepWatching()
    }

    private fun requestDockLayout() {
        dockBox!!.removeCallbacks(afterDockLayout)
        dockBox!!.post(afterDockLayout)
        dockBox!!.requestLayout()
        dockBox!!.invalidate()
        if (dockContainer != null) {
            dockContainer!!.requestLayout()
            dockContainer!!.invalidate()
        }
    }

    private fun warmNeighbours() {
        if (!host.resumed || currentDockCols < 1) return
        host.handler.removeCallbacks(trimDock)
        host.dockLifts.cancelWarmup()
        HomeNavigation.neighbours(liftTargets, focusedDockIdx, dockTiles.size, currentDockCols, returnColumn)
        for (index in liftTargets) {
            if (index >= 0) (dockTiles.get(index) as MainActivity.AppTile).warmLift()
        }
        // Leave the full cache available for key repeats, reversals and edits.
        if (moveDockIdx < 0) host.handler.postDelayed(trimDock, 2000L)
    }

    private fun liftKey(index: Int): Bitmap? {
        return if (index >= 0 && index < dockTiles.size)
            (dockTiles.get(index) as MainActivity.AppTile).liftKey()
        else
            null
    }

    private fun trimDistantLifts() {
        if (!host.resumed || moveDockIdx >= 0 || !dockBox!!.isAttachedToWindow()) return
        host.dockLifts.retain(
            liftKey(focusedDockIdx),
            liftKey(liftTargets[0]),
            liftKey(liftTargets[1]),
            liftKey(liftTargets[2]),
            liftKey(liftTargets[3])
        )
    }

    private fun buildDockTile(a: MainActivity.AppEntry, index: Int, width: Int, size: Int): View {
        val tile = MainActivity.AppTile(host)
        host.appSignals.bind(tile, a)
        tile.setFocusable(true)
        tile.setClickable(true)
        tile.setLongClickable(true)
        tile.setPivotX(width / 2f)
        tile.setPivotY(size / 2f)
        val rad = size * Ui.CARD_RADIUS
        tile.setContentDescription(a.label)

        val isGear = GEAR_KEY == a.key
        val isMore = MORE_KEY == a.key

        val bg = GradientDrawable()
        bg.setCornerRadius(rad)
        if (isGear || isMore) {
            bg.setColor(0x1EFFFFFF)
            bg.setStroke(Math.max(1, dp(0.8f)), 0x24FFFFFF)
        } else {
            bg.setColor(if (a.hasBanner()) Ui.INK else a.color)
        }
        tile.setBackground(bg)
        tile.setOutlineProvider(host.roundedOutline(floatArrayOf(rad)))
        tile.setClipToOutline(true)
        // Zero elevation on dock tiles avoids Android's dark inner/outer shadow artifact bleeding through translucent Gear/More tiles
        tile.setElevation(0f)

        if (isGear || isMore) {
            val iv = ImageView(host)
            iv.setScaleType(ImageView.ScaleType.CENTER)
            iv.setImageBitmap(Glyphs.get(if (isGear) "gear" else "more", Math.round(size * 0.48f), Color.WHITE))
            tile.addView(iv, host.match())
        } else if (a.members == null && (index < currentDockCols * 2 || a.symbol != null)) {
            host.addDockArtwork(tile, a, width, size)
        } else {
            host.addAppArtwork(tile, a, size)
            tile.prepareDepth(null)
        }
        val sheen = host.appHighlight(tile, size)

        tile.setOnFocusChangeListener({ v, has ->
            val popup = if (isGear || isMore || index >= currentDockCols) null else watchPopupFor(a.pkg)
            if (popup != null) popup.onTileFocus(v, a.pkg, has && moveDockIdx < 0)
            onDockTileFocusForShelf(v, a, isGear, isMore, popup, has)
            v.setPivotX(if (v.getWidth() > 0) v.getWidth() / 2f else width / 2f)
            v.setPivotY(if (v.getHeight() > 0) v.getHeight() / 2f else size / 2f)
            if (!has && host.menuLayer != null && host.menuReturnFocus === v) return@setOnFocusChangeListener
            if (index < currentDockCols) {
                val end = Math.min(currentDockCols, dockEntries.size) - 1
                dockSurface!!.follow(has && index == 0, has && index == end, dockMetrics!![DockGeometry.EXTENSION])
            }
            v.setForeground(if (has) sheen else null)
            if (has && moveDockIdx < 0 && currentDockCols > 0) {
                tile.leanFrom(
                    index % currentDockCols - focusedDockIdx % currentDockCols,
                    index / currentDockCols - focusedDockIdx / currentDockCols
                )
            }
            MainActivity.animateAppFocus(v, has)
            if (has) {
                val changeLevel = (focusedDockIdx < currentDockCols) != (index < currentDockCols)
                focusedDockIdx = index
                warmNeighbours()
                if (changeLevel || gridOpen || focusedDockIdx >= currentDockCols) positionDock(true)
                host.handler.removeCallbacks(saveDockIndex)
                host.handler.postDelayed(saveDockIndex, 300L)
                if (moveDockIdx >= 0) {
                    updateDockTooltip(v, moveCaption(a.label))
                } else {
                    updateDockTooltip(v, a.label)
                }
            } else {
                overlay.post({ if (!isAnyDockTileFocused) updateDockTooltip(null, "") })
            }
        })

        tile.setOnClickListener({ v ->
            if (moveDockIdx >= 0) {
                endDockMove()
                return@setOnClickListener
            }
            if (isGear) {
                host.openHomeSettings(v)
            } else if (isMore) {
                toggleMoreApps()
            } else {
                openDockApp(v, a)
            }
        })

        tile.setOnLongClickListener({ v ->
            if (!isGear && !isMore && moveDockIdx < 0) {
                showDockAppMenu(index, a, v)
                return@setOnLongClickListener true
            }
            false
        })

        return tile
    }

    private fun openDockApp(tile: View, a: MainActivity.AppEntry) {
        if (a.key != null && a.key!!.startsWith("demo_app:")) {
            for (e in host.all.values) {
                if (a.pkg != null && a.pkg == e.pkg && e.launch != null) {
                    host.launchAnimated(tile, e)
                    return
                }
            }
            var launch: Intent? = host.getPackageManager().getLeanbackLaunchIntentForPackage(a.pkg!!)
            if (launch == null) launch = host.getPackageManager().getLaunchIntentForPackage(a.pkg!!)
            if (launch != null) {
                host.prepareForAppLaunch()
                if (Suggestions.start(host, launch)) {
                    host.overridePendingTransition(R.anim.app_open_enter, R.anim.app_open_exit)
                    val pkg = a.pkg
                    host.io.execute({ host.noteLaunched(pkg) })
                }
                return
            }
            // Try opening Play Store or Settings if not installed on this device
            if (!Suggestions.start(host, a.launch)) {
                host.toast(a.label + I18n.s(host, " is not installed on this TV", " bu TV'de yüklü değil"))
            }
            return
        }
        host.launchAnimated(tile, a)
    }

    private fun toggleMoreApps() {
        moreExpanded = !moreExpanded
        if (moreExpanded) {
            hideShelf()
        }
        rebuildDock()
        focusDock(Math.min(focusedDockIdx, dockTiles.size - 1))
    }

    private fun showDockAppMenu(index: Int, a: MainActivity.AppEntry, tile: View) {
        if (a.usbRoot != null) return
        val plan = MenuPlan.apps(a, true, host.isSettings(a), host.otherApps.contains(a), host.apps.contains(a))
        host.showMenu(tile, a.label, plan, { action ->
            when (action) {
                MenuPlan.OPEN -> openDockApp(tile, a)
                MenuPlan.MOVE -> startDockMove(index)
                MenuPlan.GROUP, MenuPlan.ADD -> HomeFolders.choose(host, a)
                MenuPlan.DISSOLVE -> HomeFolders.dissolve(host, a)
                MenuPlan.RENAME -> if (a.members != null) HomeFolders.rename(host, a) else host.promptRenameApp(a, {
                    rebuildDock()
                    val targetIdx = Math.min(index, Math.max(0, dockTiles.size - 1))
                    focusDock(targetIdx)
                    if (targetIdx >= 0 && targetIdx < dockTiles.size && targetIdx < dockEntries.size)
                        updateDockTooltip(dockTiles.get(targetIdx), dockEntries.get(targetIdx).label)
                })
                MenuPlan.ICON -> host.promptChangeAppIcon(a, {
                    invalidateAppLogoCache(a)
                    host.loadApps()
                    rebuildDock()
                    focusDock(Math.min(index, Math.max(0, dockTiles.size - 1)))
                })
                MenuPlan.SHOW, MenuPlan.OTHER, MenuPlan.HIDE -> {
                    if (action == MenuPlan.HIDE)
                        host.setHidden(a, true)
                    else
                        host.setOtherApp(a, action == MenuPlan.OTHER)
                    rebuildDock()
                    focusDock(Math.min(index, Math.max(0, dockTiles.size - 1)))
                }
                MenuPlan.INFO -> host.startSafe(
                    Intent(
                        Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                        Uri.parse("package:" + a.pkg)
                    )
                )
                MenuPlan.UNINSTALL -> host.startSafe(Intent(Intent.ACTION_DELETE, Uri.parse("package:" + a.pkg)))
                MenuPlan.RESET -> {
                    host.prefs!!.edit().remove(MainActivity.PREF_ORDER).remove(MainActivity.PREF_OTHER).apply()
                    host.loadApps()
                    rebuildDock()
                    focusDock(0)
                }
            }
        })
    }

    private fun moveCaption(label: String?): String {
        if (host.crossedApp != null) return I18n.s(host, "MENU to group", "Klasör için MENÜ") + "  ·  " + host.crossedApp!!.label
        if (I18n.LANG_RU == I18n.getLang(host)) return "Стрелки — переместить  ·  ОК — готово"
        return (
            I18n.s(host, "Move ", "Taşı ") + label +
                I18n.s(host, "  ·  Left/Right, OK when done", "  ·  Sol/Sağ, bitince OK")
            )
    }

    private fun startDockMove(index: Int) {
        host.crossedApp = null
        moveDockIdx = index
        ++preloadGeneration
        refreshAfterLayout = false
        hideShelf()
        dockTarget = Integer.MIN_VALUE
        focusDock(index)
        if (index >= 0 && index < dockTiles.size) {
            updateDockTooltip(dockTiles.get(index), moveCaption(dockEntries.get(index).label))
            startDockWiggle(dockTiles.get(index))
        }
    }

    private fun moveDockBy(delta: Int) {
        if (moveDockIdx < 0 || moveDockIdx >= dockEntries.size) return
        val cur = dockEntries.get(moveDockIdx)
        val fromReal = host.apps.indexOf(cur)
        val target = moveDockIdx + delta
        if (target < 0 || target >= dockEntries.size) return
        val toReal = host.apps.indexOf(dockEntries.get(target))
        if (fromReal < 0 || toReal < 0) return
        val from = moveDockIdx
        host.moveApp(fromReal, toReal)
        moveDockIdx = target
        if (!replaceMovedTiles(from, target)) rebuildDock()
        focusDock(moveDockIdx)
        if (moveDockIdx >= 0 && moveDockIdx < dockTiles.size) {
            startDockWiggle(dockTiles.get(moveDockIdx))
        }
    }

    // Retain the rows and all untouched views. Recreate changed tiles in their
    // destination slots because listeners and artwork depend on the row/index.
    private fun replaceMovedTiles(from: Int, to: Int): Boolean {
        val count = dockEntries.size
        if ((
            dockGrid == null || dockBox == null || dockTiles.size != count ||
                dockSizeChanged() || currentDockCols != dockGrid!!.columns
            )
        )
            return false
        if (moveCells == null) moveCells = IntArray(HomeNavigation.MOVE_SLOTS)
        val n = HomeNavigation.replacements(moveCells, from, to, count, currentDockCols)
        if (n == 0) return false
        val first = moveCells!![0]
        // The saved list also contains hidden shortcuts. Validate the projected
        // visible order by object identity before touching any view.
        var index = 0
        for (i in host.apps.indices) {
            val entry = host.apps.get(i)
            if (!entry.inDock) continue
            val j = index - first
            val previous = if (j >= 0 && j < n) moveCells!![1 + 3 * j] else index
            if (previous >= count || dockEntries.get(previous) !== entry) return false
            ++index
        }
        if (index < first + n) return false
        for (drive in host.usbTiles.entries) {
            if (index >= count || dockEntries[index++] !== drive) return false
        }
        var others = false
        for (i in host.otherApps.indices) {
            val entry = host.otherApps.get(i)
            if (!entry.inDock) continue
            others = true
            if (!moreExpanded) break
            if (index >= count || dockEntries.get(index++) !== entry) return false
        }
        if (others && (index >= count || MORE_KEY != dockEntries.get(index++).key)) return false
        if (index != count) return false
        for (j in 0 until n) {
            val row = dockBox!!.getChildAt(moveCells!![2 + 3 * j])
            if ((!(row is LinearLayout) || ((row as LinearLayout).getChildAt(moveCells!![3 + 3 * j]) !== dockTiles.get(first + j))))
                return false
        }

        host.handler.removeCallbacks(trimDock)
        returnColumn = -1
        stopDockWiggle()
        dockTarget = Integer.MIN_VALUE
        dockSurface!!.follow(false, false, 0)
        dockBox!!.setDescendantFocusability(ViewGroup.FOCUS_BLOCK_DESCENDANTS)
        dockEntries.add(to, dockEntries.removeAt(from))
        shelfPackages = null
        for (j in 0 until n) {
            val slot = first + j
            val column = moveCells!![3 + 3 * j]
            val row = dockBox!!.getChildAt(moveCells!![2 + 3 * j]) as LinearLayout
            val params = dockTiles.get(slot).getLayoutParams()
            row.removeViewAt(column)
            val tile = buildDockTile(dockEntries.get(slot), slot, dockGrid!!.tile, dockMetrics!![DockGeometry.HEIGHT])
            row.addView(tile, column, params)
            dockTiles.set(slot, tile)
        }
        dockBox!!.setDescendantFocusability(ViewGroup.FOCUS_AFTER_DESCENDANTS)
        for (popup in watchPopups) popup.rebindDock()
        requestDockLayout()
        return true
    }

    private fun endDockMove() {
        host.crossedApp = null
        stopDockWiggle()
        val idx = moveDockIdx
        moveDockIdx = -1
        dockTarget = Integer.MIN_VALUE
        if (idx >= 0 && idx < dockEntries.size && idx < dockTiles.size) {
            updateDockTooltip(dockTiles.get(idx), dockEntries.get(idx).label)
            focusDock(idx)
        }
        if (!moreExpanded && host.resumed) refreshKeepWatching()
    }

    private fun startDockWiggle(v: View) {
        stopDockWiggle()
        moveWiggle = ObjectAnimator.ofFloat<View>(v, View.ROTATION, -2f, 2f)
        moveWiggle!!.setDuration(120)
        moveWiggle!!.setRepeatCount(ValueAnimator.INFINITE)
        moveWiggle!!.setRepeatMode(ValueAnimator.REVERSE)
        moveWiggle!!.start()
    }

    private fun stopDockWiggle() {
        if (moveWiggle != null) {
            moveWiggle!!.cancel()
            val t = moveWiggle!!.getTarget()
            if (t is View) (t as View).setRotation(0f)
            moveWiggle = null
        }
    }

    fun focusDock(idx: Int) {
        if (dockTiles.isEmpty()) return
        val clamped = Math.max(0, Math.min(idx, dockTiles.size - 1))
        val tile = dockTiles.get(clamped)
        val alreadyFocused = tile.isFocused()
        tile.requestFocus()
        // Coming back to Home with focus still on the same dock tile fires no focus change,
        // so the popup/shelf has to be told directly.
        if (alreadyFocused) {
            positionDock(false)
            warmNeighbours()
        }
        if (alreadyFocused && moveDockIdx < 0 && clamped < dockEntries.size) {
            val entry = dockEntries.get(clamped)
            val pkg = entry.pkg
            val isGear = GEAR_KEY == entry.key
            val isMore = MORE_KEY == entry.key
            val popup = if (isGear || isMore || clamped >= currentDockCols) null else watchPopupFor(pkg)
            if (popup != null) popup.onTileFocus(tile, pkg, true)
            onDockTileFocusForShelf(tile, entry, isGear, isMore, popup, true)
        }
    }

    fun invalidateAppLogoCache(a: MainActivity.AppEntry?) {
        if (a == null) {
            logoCache.clear()
            return
        }
        if (a.key != null) logoCache.remove(AppLogos.path(a.key, false))
        if (a.pkg != null) logoCache.remove(AppLogos.path(a.pkg, false))
    }

    fun getSquareAppLogo(pkg: String): Bitmap? {
        val assetName = AppLogos.path(pkg, false)
        if (assetName == null) return null
        if (logoCache.containsKey(assetName)) return logoCache.get(assetName)
        var bmp: Bitmap? = null
        val raw = Scenes.loadAssetBitmap(host, assetName, 256, 256)
        if (raw != null) {
            val s = 256
            val out = Bitmap.createBitmap(s, s, Bitmap.Config.ARGB_8888)
            val cv = Canvas(out)
            val p = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
            if ("app-logos/com.google.android.youtube.tv.png" == assetName) {
                // Official YouTube squircle look: crisp white tile with centered red YouTube badge
                cv.drawColor(-0x1)
                val padX = Math.round(s * 0.16f)
                val badgeW = s - padX * 2
                val badgeH = Math.round(badgeW * (raw.getHeight().toFloat() / Math.max(1, raw.getWidth())))
                val topY = (s - badgeH) / 2
                cv.drawBitmap(raw, null, Rect(padX, topY, padX + badgeW, topY + badgeH), p)
            } else {
                val zoom = 6
                cv.drawBitmap(raw, null, Rect(-zoom, -zoom, s + zoom, s + zoom), p)
            }
            if (raw != out) raw.recycle()
            bmp = out
        }
        logoCache.put(assetName, bmp!!)
        return bmp
    }

    fun dispatchKey(ev: KeyEvent): Boolean {
        val k = ev.getKeyCode()
        val down = ev.getAction() == KeyEvent.ACTION_DOWN

        if (moveDockIdx >= 0) {
            if (k == KeyEvent.KEYCODE_MENU) {
                if (!down) host.crossedApp?.let { target ->
                    val selected = dockEntries.getOrNull(moveDockIdx) ?: return@let
                    endDockMove()
                    if (target.members != null) HomeFolders.join(host, target, selected)
                    else HomeFolders.join(host, selected, target)
                }
                return true
            }
            if (down) {
                val delta = HomeNavigation.move(k, currentDockCols)
                if (delta == HomeNavigation.END_MOVE)
                    endDockMove()
                else if (delta != 0) moveDockBy(delta)
            }
            return true
        }

        val f = host.getCurrentFocus()

        // Some remotes send FLAG_LONG_PRESS before Android's view timeout.
        // Consume the release so a held OK never also launches the app.
        if ((
            down && ev.isLongPress() && (k == KeyEvent.KEYCODE_DPAD_CENTER || k == KeyEvent.KEYCODE_ENTER) &&
                dockTiles.contains(f) && f!!.performLongClick()
            )
        ) {
            f.cancelLongPress()
            f.setPressed(false)
            host.swallowUp = true
            return true
        }
        if (k == KeyEvent.KEYCODE_MENU && !down) {
            val dIdx = dockTiles.indexOf(f)
            if (dIdx >= 0 && dIdx < dockEntries.size) {
                val a = dockEntries.get(dIdx)
                if (GEAR_KEY != a.key && MORE_KEY != a.key) {
                    showDockAppMenu(dIdx, a, f!!)
                    return true
                }
            }
            host.showControlCenter()
            return true
        }

        if (k == KeyEvent.KEYCODE_BACK) {
            if (down) {
                backDownInHome = true
            } else if (backDownInHome) {
                backDownInHome = false
                if (moreExpanded) {
                    toggleMoreApps()
                } else if (focusedDockIdx >= currentDockCols && isAnyDockTileFocused) {
                    focusDock(focusedDockIdx % currentDockCols)
                } else if (!isAnyDockTileFocused) {
                    focusDock(focusedDockIdx)
                }
            }
            return true
        }

        if (k < HomeNavigation.UP || k > HomeNavigation.RIGHT) return false
        val zone: Int
        var index = focusedDockIdx
        if (f === whoBar)
            zone = HomeNavigation.PROFILE
        else if (f === weatherBtn)
            zone = HomeNavigation.WEATHER
        else if (f === moonBtn)
            zone = HomeNavigation.CLOCK
        else if (shelfCards.indexOf(f).also { index = it } >= 0)
            zone = HomeNavigation.SHELF
        else if (dockTiles.indexOf(f).also { index = it } >= 0)
            zone = HomeNavigation.DOCK
        else
            return false
        if (!down) return true
        if (zone == HomeNavigation.DOCK && k == HomeNavigation.UP && focusWatchPopupRow(f!!)) return true
        val shelf = if (zone == HomeNavigation.SHELF || shelfBox!!.getVisibility() == View.VISIBLE)
            shelfCards.size
        else
            0
        val target = navigation.next(
            zone, k, index, dockTiles.size, currentDockCols, returnColumn, shelf,
            whoBar != null && whoBar!!.getVisibility() == View.VISIBLE,
            weatherBtn != null && weatherBtn!!.getVisibility() == View.VISIBLE
        )
        returnColumn = navigation.column()
        when (target) {
            HomeNavigation.PROFILE -> whoBar!!.requestFocus()
            HomeNavigation.WEATHER -> weatherBtn!!.requestFocus()
            HomeNavigation.CLOCK -> moonBtn!!.requestFocus()
            HomeNavigation.SHELF -> shelfCards.get(navigation.index()).requestFocus()
            HomeNavigation.DOCK -> focusDock(if (zone == HomeNavigation.DOCK) navigation.index() else focusedDockIdx)
        }
        return true
    }

    companion object {

        const val GEAR_KEY: String = "scene:gear"
        const val MORE_KEY: String = "scene:more"

        // Android 9 Mi TV queues late frames during long, overlapping scale animations.
        // Finish both sides of a focus move before the next remote repeat.
        private val SHORT_TRANSITIONS: Boolean = android.os.Build.VERSION.SDK_INT <= 28
        private val GRID_MS: Int = if (SHORT_TRANSITIONS) TvGrid.SHORT_LIFT_MS else 360

        // Match the initial velocity on older GPUs and reach the last pixel
        // before the queue of nearly identical end frames delays the next key.
        private val SLIDE: android.view.animation.Interpolator = if (SHORT_TRANSITIONS)
            android.view.animation.PathInterpolator(0.235f, 0f, 0.105f, 1f)
        else
            MainActivity.EASE
        private val RETURN_PHOTO: android.view.animation.Interpolator = android.view.animation.AccelerateDecelerateInterpolator()

        private const val KEY_WEATHER_SHORTCUT: String = "home_weather_shortcut"
        fun isWeatherShortcutEnabled(c: android.content.Context?): Boolean {
            if (c == null) return true
            return Profiles.homePrefs(c).getBoolean(KEY_WEATHER_SHORTCUT, true)
        }

        fun setWeatherShortcutEnabled(c: android.content.Context?, enabled: Boolean) {
            if (c == null) return
            Profiles.homePrefs(c).edit().putBoolean(KEY_WEATHER_SHORTCUT, enabled).apply()
        }

        // ---------------------------------------------------------------- Keep Watching Glass Shelf

        /** Where the Keep Watching shelf sits. WatchPopup lines its row up with the same spot. */
        val SHELF_LEFT_DP: Float = TvGrid.HOME_INSET.toFloat()
        const val SHELF_TOP_DP: Float = 276f
        const val SHELF_HEADER_GAP_DP: Float = 7f
        const val SHELF_CARD_W_DP: Float = 282f
        const val SHELF_CARD_H_DP: Float = 64f
        const val SHELF_CARD_GAP_DP: Float = 12f

        // A queued read must not retain the old view hierarchy after a row change.
        private fun loadCover(
            owner: WeakReference<SceneHome>,
            host: MainActivity,
            cache: WatchArt,
            url: String,
            thumb: ImageView?
        ) {
            val target = WeakReference<ImageView>(thumb)
            val app = host.getApplicationContext()
            val request = cache.generation()
            host.io.execute({
                if (owner.get() == null || target.get() == null) return@execute
                var image: Bitmap? = cache.get(url)
                if (image == null) {
                    image = Suggestions.image(app, url, "w300", 240)
                    if (image == null) return@execute
                    cache.store(request, url, image)
                }
                val result = image
                val home = owner.get()
                if (home == null) return@execute
                home.host.handler.post({
                    val view = target.get()
                    if (owner.get() != null && view != null && view.isAttachedToWindow()) view.setImageBitmap(result)
                })
            })
        }

        /** Tag on a watch card's thumbnail ImageView, for art that loads after the card is built. */
        const val WATCH_THUMB: String = "watch_thumb"
    }
}
