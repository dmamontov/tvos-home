// Ported to Kotlin and modified by dmamontov for tvOS Home.
package com.dmamontov.tvoshome

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.ObjectAnimator
import android.animation.ValueAnimator
import android.app.Activity
import android.app.ActivityOptions
import android.app.AlertDialog
import android.content.ActivityNotFoundException
import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.SharedPreferences
import android.content.pm.ActivityInfo
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.content.pm.ResolveInfo
import android.content.res.Resources
import android.content.res.TypedArray
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Outline
import android.graphics.Paint
import android.graphics.PorterDuff
import android.graphics.RadialGradient
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.RenderEffect
import android.graphics.Shader
import android.graphics.Typeface
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.LayerDrawable
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.text.TextUtils
import android.util.DisplayMetrics
import android.util.TypedValue
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.view.ViewOutlineProvider
import android.view.animation.PathInterpolator
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import java.lang.ref.WeakReference
import java.util.ArrayList
import java.util.Arrays
import java.util.Collections
import java.util.HashSet
import java.util.LinkedHashMap

/** tvOS-style home screen: blurred backdrop, top shelf title, rounded app tile grid. */
class MainActivity : Activity() {

    var prefs: SharedPreferences? = null
    val all: MutableMap<String, AppEntry> = LinkedHashMap<String, AppEntry>()

    // Includes the input list rebuilt with the catalogue. Search keeps one
    // prepared index until the catalogue or a displayed app label changes.
    var searchRevision: Int = 0

    /** Visible home apps, in user order. */
    val apps: MutableList<AppEntry> = ArrayList<AppEntry>()
    internal var savedAppOrder: String? = null
    internal val appSignals = AppSignals(this)
    private val homeWake = HomeWake(this)
    internal val usbTiles = UsbTiles(this)
    internal val flight = TileFlight(this)
    internal var crossedApp: AppEntry? = null

    /** Apps moved to "Other Apps" (not on first dock row / main grid, reachable from Other Apps button). */
    val otherApps: MutableList<AppEntry> = ArrayList<AppEntry>()

    /** Other apps including any dock overflow when the dock is enlarged (> 100%). */
    val effectiveOtherApps: MutableList<AppEntry> = ArrayList<AppEntry>()
    var currentDockCols: Int = COLS

    /** Apps the user hid; reachable through tvOS Home Settings > Apps > Hidden apps. */
    val hiddenApps: MutableList<AppEntry> = ArrayList<AppEntry>()

    /** What the grid currently shows: home apps (+ folder tile) or the folder's contents. */
    val shown: MutableList<AppEntry> = ArrayList<AppEntry>()
    val tiles: MutableList<View> = ArrayList<View>()
    internal fun currentAppTiles(): List<View> =
        if (activeLook == Scenes.LOOK_SCENES) sceneHome?.dockTiles ?: tiles else tiles

    // Workers may finish after an Activity recreation. Ignore their old UI
    // callbacks, including any that would enqueue more work on closed pools.
    val handler: Handler = object : Handler(Looper.getMainLooper()) {
        public override fun dispatchMessage(message: android.os.Message) {
            if (!isDestroyed()) super.dispatchMessage(message)
        }
    }

    var root: HomeRoot? = null
    var wallView: ImageView? = null

    /** Top shelf carousel: two crossfading backdrops + info panel. */
    var heroBack: ImageView? = null
    var heroFront: ImageView? = null
    lateinit var heroScrim: View
    lateinit var shade: View
    lateinit var shelfView: FrameLayout
    var heroInfo: LinearLayout? = null
    var heroDots: LinearLayout? = null
    lateinit var heroLogo: ImageView
    lateinit var heroTitle: TextView
    lateinit var heroMeta: TextView
    lateinit var heroOverview: TextView
    lateinit var heroRemove: TextView
    lateinit var heroRemoveBg: GradientDrawable
    var removeSelected: Boolean = false

    /** tvOS-style capsule button: glass when idle, solid white with dark text when focused. */
    lateinit var heroButton: LinearLayout
    lateinit var heroBtnText: TextView
    lateinit var heroBtnIcon: ImageView
    lateinit var heroProvider: ImageView
    lateinit var heroBtnBg: GradientDrawable
    private var heroItems: List<Suggestions.Item>? = emptyList<Suggestions.Item>()
    private var sceneTrends: Array<String>? = null
    private var heroDisplayed: Suggestions.Item? = null

    @Volatile private var shelfRequest: Int = 0

    @Volatile private var shelfEdition: Int = 0
    private var activeDot: Int = -1
    var heroIndex: Int = 0

    @Volatile private var heroLoad: HeroLoad? = null

    @JvmField var heroShown: Boolean = false // carousel currently forms the background
    var heroVersion: Int = -1 // Suggestions.version() the items were loaded for
    lateinit var wallStyle: String

    /** What Liquid Glass samples: a blurred copy of the wallpaper or of the carousel artwork. */
    var wallBlur: Bitmap? = null
    var heroBlur: Bitmap? = null

    @JvmField var glassBg: Bitmap? = null
    private var blendedGlass: GlassBlend? = null
    val glassSource: LiquidGlass.Backdrop = LiquidGlass.Backdrop { if (blendedGlass != null) blendedGlass!!.buffer else glassBg }
    var dockRow: DockSurface? = null
    var returningFromSettings: Boolean = false
    val io: java.util.concurrent.ThreadPoolExecutor = ThumbnailJobs.serial()
    val dockLifts: DockLifts = DockLifts(BACKDROP_WORKER)
    val heroAdvance: Runnable = Runnable {
        if (this.search != null)
            scheduleAdvance() // nothing to see under search; keep the slot
        else
            heroStep(1, false)
    }
    var scroll: ShelfScrollView? = null
    lateinit var content: LinearLayout
    var clockBox: LinearLayout? = null
    lateinit var titleBox: LinearLayout
    var chevron: View? = null
    lateinit var shelfTitle: TextView
    lateinit var shelfHint: TextView
    var unit: Float = 2f
    lateinit var homeGrid: TvGrid
    var screenW: Int = 0
    var screenH: Int = 0
    var tileW: Int = 0
    var tileH: Int = 0
    var side: Int = 0
    var shelfH: Int = 0
    var labelH: Int = 0
    var radius: Int = 0
    var dockPadV: Int = 0
    var dockInset: Int = 0
    var dockOuter: Int = 0
    var focusedIndex: Int = 0
    var moveIndex: Int = -1
    var folderMode: Boolean = false
    var resumed: Boolean = false
    var wiggle: ObjectAnimator? = null
    var shelfEntry: AppEntry? = null
    var pkgReceiver: BroadcastReceiver? = null

    var sceneHome: SceneHome? = null
    private var sceneLayers: FrameLayout? = null
    lateinit var activeLang: String
    lateinit var activeLook: String

    val shelfUpdate: Runnable = Runnable {
        if (focusedIndex >= 0 && focusedIndex < shown.size) {
            updateShelf(shown.get(focusedIndex))
            if (!folderMode && prefs != null) {
                prefs!!.edit().putInt("last_classic_idx", focusedIndex).apply()
            }
        }
    }
    val reloadRun: Runnable = Runnable { reload(currentKey()) }

    private val previewConsent: Runnable = Runnable({ this.requestPreviewConsent() })

    // Keep the full wallpaper and visible views for instant Home. Give brief
    // trips to Files or Settings time to return before dropping derived art.
    private val trimHiddenArt: Runnable = Runnable {
        if (resumed) return@Runnable
        dockLifts.clear()
        if (this.search != null) this.search!!.trimPosters()
        if (sceneHome != null) sceneHome!!.trimCaches()
    }

    // The 5:3 cards all share the same highlight. Rasterize once at focus
    // resolution so animated perspective needs one textured quad per card.
    private var focusReflection: Bitmap? = null

    /** tvOS-style ambient colour field: soft glows of indigo, teal, magenta and amber on navy. */
    var wallPrefetch: java.util.concurrent.FutureTask<Bitmap>? = null
    lateinit var wallPrefetchStyle: String

    var grainBitmap: Bitmap? = null

    private var heroInterrupted: Boolean = false

    /** Carousel focused: the dock slides away and the artwork takes the whole screen (tvOS Top Shelf). */
    var heroRequested: Boolean = false

    var avatarView: ImageView? = null
    var ccButton: ImageView? = null
    var refreshButton: ImageView? = null
    var searchButton: ImageView? = null
    var netIcon: ImageView? = null
    var timeChipView: View? = null
    internal var statusClock: StatusClock? = null

    /** The search screen while it is open (its layer is also pickerLayer, so Home and idle treat it as an overlay). */
    var search: SearchPanel? = null
    var netCallback: android.net.ConnectivityManager.NetworkCallback? = null
    var weatherCard: WeatherView? = null
    private val forecastCache: ForecastCache = ForecastCache()
    var classicWeatherBtn: WeatherButton? = null
    lateinit var weatherGlass: LiquidGlass
    var avatarSize: Int = 0
    var pickerLayer: FrameLayout? = null
    var wakeReceiver: BroadcastReceiver? = null

    /** Top shelf content: "suggest" (carousel) or "continue" (Continue Watching). */
    @JvmField var shelfMode: String = "suggest"
    var switcher: LinearLayout? = null
    lateinit var tabSuggest: TextView
    lateinit var tabContinue: TextView
    lateinit var tabSuggestBg: GradientDrawable
    lateinit var tabContinueBg: GradientDrawable
    lateinit var heroStrip: LinearLayout
    lateinit var shelfEmpty: TextView

    /** Carousel and capsule navigation: LEFT/RIGHT browse, OK opens, UP/DOWN move between capsule, carousel and dock. */
    private val navigation: HomeNavigation = HomeNavigation()

    // ---------------------------------------------------------------- launch

    var launchDimView: View? = null

    // ---------------------------------------------------------------- focus & shelf

    var scrollAnim: ObjectAnimator? = null

    // ---------------------------------------------------------------- apps

    // Only private artwork. Stock drawables may carry theme, tint or state.
    // DockLifts keeps marks for the current focus and its neighbours ready.
    private var compaction: ArtworkQueue? = null
    private val compactBanners: Runnable = Runnable {
        for (e in all.values) {
            if (e.customArtwork != null) e.customArtwork!!.pixels.compactOn(compaction!!)
            if (e.plate != null) e.plate!!.compactOn(compaction!!)
            if (e.symbol != null) e.symbol!!.pixels.compactOn(compaction!!)
            if (!e.generated || !(e.banner is BitmapDrawable)) continue
            if ((
                e.dockArt == null && !hiddenApps.contains(e) && !otherApps.contains(e) &&
                    !(TV_SETTINGS == e.pkg && Scenes.LOOK_SCENES == activeLook)
                )
            )
                continue
            compaction!!.banner(e, e.banner as BitmapDrawable?)
        }
    }

    var inputs: List<Inputs.Input> = ArrayList<Inputs.Input>()
    private var loadedInputRevision = 0

    var memBarFill: View? = null

    var netState: Int = -1
    var netBars: Int = -1
    var netEthernet: Boolean = false

    // ---------------------------------------------------------------- built-in ambient mode & idle carousel

    var ambientShowcase: Boolean = false
    var lockScreenActive: Boolean = false
    var lockScreenFromExternal: Boolean = false
    var ambientEnterTime: Long = 0
    val ambientDownKeys: MutableSet<Int> = HashSet<Int>()
    var idle: Boolean = false
    var swallowUp: Boolean = false
    var idleScrollY: Float = 0.toFloat()
    var idleInfoY: Float = 0.toFloat()
    var idleDotsY: Float = 0.toFloat()
    var idleOverviewShown: Boolean = false

    val idleRunnable: Runnable = Runnable({ this.enterIdle() })
    val lockIdleRunnable: Runnable = Runnable {
        if (resumed && !ambientShowcase) {
            enterLockScreen(false)
        }
    }

    // ---------------------------------------------------------------- weather

    /**
     * Once a minute: fetch when the forecast is due (every 15 minutes by default), move "Now" on,
     * and pick up Wi-Fi signal changes.
     */
    var tickCount: Int = 0
    val weatherTick: Runnable = object : Runnable {
        public override fun run() {
            Weather.refresh(this@MainActivity, false, Runnable({ this@MainActivity.updateWeather() }))
            updateWeather()
            // Carousel content rotates even if Home stays open for hours (fetches only when stale).
            if (++tickCount % 5 == 0 && !shelfView.hasFocus()) loadHero()
            if (!Scenes.isScenesLook(this@MainActivity) && FOLDER_SHUFFLE_WALL_KEY == wallStyle) {
                setWallpaper(wallStyle)
            }
            if (tickCount % 15 == 0) AirPlayGuard.check(this@MainActivity, false)
            LocalAdb.checkAndRepairPermissionsIfNeeded(this@MainActivity, false)
            updateNet()
            handler.postDelayed(this, 60 * 1000L)
        }
    }

    // ---------------------------------------------------------------- profiles

    var pickerCells: MutableList<View>? = ArrayList<View>()

    /**
     * tvOS 26 profile switcher (per Apple's UI): a popover under the top-right status area with a
     * two-column grid of round avatars, names in soft grey, a green check on the current profile,
     * and a glass "+" Add User. Content stays visible behind it.
     */
    var profileAvatarSize: Int = 0
    private var backdropView: ImageView? = null

    @Volatile private var backdropJob: BackdropJob? = null

    private var backdropDim: Int = 0

    /** Back pressed on Home and held for BACK_HOLD_MS: open Search (the release is swallowed). */
    val backHold: Runnable = Runnable {
        backDown = null
        swallowUp = true
        showSearch(null)
    }
    var backDown: KeyEvent? = null
    var replayingBack: Boolean = false

    val hiddenUnderSearch: MutableList<View> = ArrayList<View>()

    var popoverReturn: View? = null

    // ---------------------------------------------------------------- tvOS context menu

    var menuLayer: FrameLayout? = null
    var menuReturnFocus: View? = null

    /**
     * tvOS-style context menu: a dark Liquid Glass panel beside the focused card, title on top,
     * rows below; the focused row becomes a white pill with dark text. Back closes it.
     */
    internal var menuParent: Runnable? = null

    // Press feedback must also work on remotes which send only a down and an
    // up event. Keep Android's click, long-click and key cancellation handling.
    class AppTile(c: Context) : FrameLayout(c) {
        internal var entry: AppEntry? = null
        internal var hdmiSignal: HdmiSignal? = null
        internal var indicator = HomePlan.OFF
            set(value) {
                if (field == value) return
                field = value
                invalidate()
            }
        private var symbol: TvArtwork.Symbol? = null
        private val lightBounds: RectF = RectF()
        private var fromX: Float = 0.toFloat()
        private var fromY: Float = 0.toFloat()
        private var depth: Boolean = false
        private var shadowDrawn: Boolean = false
        private var raisedArt: DockLifts.Lift? = null
        var plate: DockLayer? = null
        var sheen: Bitmap? = null
        var lifts: DockLifts? = null
        private var dockBounds: FloatArray? = null

        // One small, shared alpha mask. Sample the banner edges once, avoiding
        // both drawing the artwork again and blurring in the key event path.
        var accent: Paint? = null
        private var tintedHalo: Bitmap? = null

        var still: Bitmap? = null
        private val artPaint: Paint = Paint(Paint.FILTER_BITMAP_FLAG)

        fun warmLift() {
            if (still != null) lifts!!.warm(still!!, plate, sheen, symbol)
        }

        fun liftKey(): Bitmap? {
            return still
        }

        public override fun setForeground(value: Drawable?) {
            if (still != null) raisedArt = if (value == null) null else lifts!!.focused(still!!, plate, sheen, symbol)
            super.setForeground(value)
        }

        // The mark and background share a single focus animation.
        fun prepareDepth(mark: TvArtwork.Symbol?) {
            depth = true
            symbol = mark
            if (glint == null) {
                glint = Bitmap.createBitmap(96, 96, Bitmap.Config.ARGB_8888)
                val light = Paint(Paint.DITHER_FLAG)
                light.setShader(
                    RadialGradient(
                        48f,
                        48f,
                        48f,
                        intArrayOf(0x48FFFFFF, 0x1AFFFFFF, 0),
                        floatArrayOf(0f, 0.45f, 1f),
                        Shader.TileMode.CLAMP
                    )
                )
                Canvas(glint!!).drawPaint(light)
            }
            // Read the tile's actual lean from its existing focus animator.
            // This keeps the mark and light in sync even on repeated keys,
            // with no ImageView layers or second animator to cancel.
            animate().setUpdateListener({ animation ->
                // Once the outgoing halo is gone, scaling the recorded
                // artwork needs no further display list updates.
                if (if (getForeground() == null) shadowDrawn else raisedArt == null || fromX != 0f || fromY != 0f)
                    invalidate()
            })
        }

        // Tip the incoming face towards the departing one. The existing
        // lift animator settles it, including when a key repeat interrupts it.
        fun leanFrom(dx: Int, dy: Int) {
            if (getWidth() <= 0 || (dx == 0 && dy == 0)) return
            setCameraDistance(getWidth() * 5f)
            // A rapid reversal finds the old card still raised. Only tip
            // the part of its travel that is left, retaining its current lean.
            TvGrid.lean(light, dx, dy, getScaleX(), getRotationX(), getRotationY())
            setRotationX(light[0])
            setRotationY(light[1])
            if (!depth) return
            fromX = light[2]
            fromY = light[3]
            invalidate()
        }

        public override fun onDrawForeground(canvas: Canvas) {
            if (raisedArt == null || getForeground() == null) super.onDrawForeground(canvas)
            if (getForeground() == null || !depth) return
            val w = getWidth()
            val h = getHeight()
            val rx = getRotationX()
            val ry = getRotationY()
            if (rx == 0f && ry == 0f) {
                if (symbol != null) symbol!!.draw(canvas, raisedArt!!.mark, lightBounds, dockBounds!!, 0f, 0f, artPaint)
                return
            }
            val alpha = DisplayRules.glint(light, w, h, rx, ry, fromX, fromY)
            if (symbol != null) symbol!!.draw(canvas, raisedArt!!.mark, lightBounds, dockBounds!!, light[0], light[1], artPaint)
            // Let the logo settle past centre without flashing the light again.
            if (alpha < 0) return
            lightBounds.set(light[2], light[3], light[4], light[5])
            artPaint.setAlpha(alpha)
            canvas.drawBitmap(glint!!, null, lightBounds, artPaint)
            artPaint.setAlpha(255)
        }

        public override fun setPressed(pressed: Boolean) {
            val change = pressed != isPressed()
            super.setPressed(pressed)
            if ((
                change && (
                    (
                        isFocused() || (
                            (
                                !isFocusable() && getParent() is View &&
                                    (getParent() as View).isFocused()
                                )
                            )
                        )
                    )
                )
            )
                animateAppFocus(this, true)
        }

        // A departing tile only changes the shadow's opacity. Bake its colour
        // once for the two visible rows instead of running a filter on every
        // pixel under a moving tile. Leave large libraries on the shared mask.
        fun prepareShadow(art: Bitmap) {
            val color = bannerColor(art)
            if (Build.VERSION.SDK_INT <= 28) {
                // Only the pixels are shared. Opacity changes independently per tile.
                tintedHalo = if (color == Color.BLACK && neutralHalo != null) neutralHalo!!.get() else null
                if (tintedHalo == null) {
                    val tint = bannerTint(color)
                    tintedHalo = Bitmap.createBitmap(halo!!.getWidth(), halo!!.getHeight(), Bitmap.Config.ARGB_8888)
                    Canvas(tintedHalo!!).drawBitmap(halo!!, 0f, 0f, tint)
                    if (color == Color.BLACK) neutralHalo = java.lang.ref.WeakReference<Bitmap>(tintedHalo)
                }
                accent = Paint(Paint.FILTER_BITMAP_FLAG)
            } else
                accent = bannerTint(color)
        }

        protected override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
            super.onSizeChanged(w, h, oldw, oldh)
            if (still == null) return
            if (dockBounds == null) dockBounds = FloatArray(DockGeometry.SIZE)
            if (symbol != null)
                symbol!!.layout(dockBounds!!, w, h, still!!.getWidth(), still!!.getHeight())
            else
                DockGeometry.layout(
                    dockBounds!!, w, h, still!!.getWidth(), still!!.getHeight(),
                    1, 1, 0, 0, 0, 0
                )
        }

        public override fun draw(canvas: Canvas) {
            // A departing tile has already lost its foreground. Fade just
            // the shadow under the still art, leaving the wordmark opaque.
            val focused = getForeground() != null
            val lift = TvGrid.liftFraction(getScaleX())
            // Below this point the outer penumbra is less than one shade.
            shadowDrawn = accent != null && lift > 0.05f && (!focused || raisedArt == null)
            if (shadowDrawn) {
                if (dockBounds != null) lightBounds.set(dockBounds!![0], dockBounds!![1], dockBounds!![2], dockBounds!![3])
                else lightBounds.set(-width/6f, -height/4f, width*7f/6f, height*1.25f)
                val alpha = accent!!.getAlpha()
                accent!!.setAlpha(Math.round(alpha * lift))
                canvas.drawBitmap(tintedHalo ?: halo!!, null, lightBounds, accent)
                accent!!.setAlpha(alpha)
            }
            if (still != null) {
                val up = raisedArt != null && getForeground() != null
                if (up)
                    lightBounds.set(dockBounds!![4], dockBounds!![5], dockBounds!![6], dockBounds!![7])
                else
                    lightBounds.set(0f, 0f, getWidth().toFloat(), getHeight().toFloat())
                canvas.drawBitmap(if (up) raisedArt!!.face else still!!, null, lightBounds, artPaint)
            }
            super.draw(canvas)
            if (indicator != HomePlan.OFF) {
                val dot = when (indicator) {
                    HomePlan.DISCONNECTED -> offline
                    HomePlan.PLAYING -> mint
                    HomePlan.PAUSED -> amber
                    HomePlan.WORKING -> sky
                    else -> pearl
                }
                // Equal insets keep the light clear of both the wordmark and the rounded edge.
                val inset = height * .145f
                val radius = height * .115f
                val checkpoint = canvas.save()
                canvas.translate(width - inset, height - inset)
                canvas.scale(radius, radius)
                canvas.drawCircle(0f, 0f, 1f, dot)
                canvas.restoreToCount(checkpoint)
            }
        }

        companion object {
            // Shared between tiles of all sizes. The thin dark rim also reads on white art.
            private val pearl = lightPaint(0xffffff, 0xedf3fa, 0xd3dfec)
            private val sky = lightPaint(0xace7ff, 0x4bbdff, 0x239aff)
            private val amber = lightPaint(0xffecae, 0xffc44d, 0xffa520)
            private val mint = lightPaint(0xafffde, 0x59ffbe, 0x2be5a6)
            private val offline = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                shader = RadialGradient(0f, 0f, 1f,
                    intArrayOf(0x60081423, 0x60081423, 0xd1e8eff9.toInt(), 0xd1e8eff9.toInt(), 0x64081423, 0),
                    floatArrayOf(0f, .22f, .27f, .36f, .41f, .53f), Shader.TileMode.CLAMP)
            }

            private fun lightPaint(core: Int, body: Int, edge: Int) = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                shader = RadialGradient(
                    0f, 0f, 1f,
                    intArrayOf(Color.BLACK or core, Color.BLACK or body, Color.BLACK or edge,
                        0xa0040b17.toInt(), 0x86040b17.toInt(), 0x56000000 or body, body),
                    floatArrayOf(0f, .25f, .34f, .41f, .46f, .55f, 1f),
                    Shader.TileMode.CLAMP
                )
            }
            private var halo: Bitmap? = null
            private var glint: Bitmap? = null
            private val light: FloatArray = FloatArray(6) // UI-thread scratch, no per-frame allocation
            private var neutralHalo: java.lang.ref.WeakReference<Bitmap>? = null

            fun bannerAccent(art: Bitmap): Paint {
                return bannerTint(bannerColor(art))
            }

            private fun bannerTint(color: Int): Paint {
                if (halo == null) {
                    // Room for a diffuse pool of light underneath and a tighter
                    // contact shadow. Both are baked into the same alpha mask.
                    halo = Bitmap.createBitmap(144, 106, Bitmap.Config.ARGB_8888)
                    val p = Paint(Paint.ANTI_ALIAS_FLAG)
                    p.setColor(Color.WHITE)
                    val mask = Canvas(halo!!)
                    p.setShadowLayer(14f, 0f, 7f, -0x4f000001)
                    mask.drawRoundRect(24f, 19f, 120f, 76f, 11f, 11f, p)
                    p.setShadowLayer(4f, 0f, 2f, -0x52000001)
                    mask.drawRoundRect(22f, 18f, 122f, 78f, 11f, 11f, p)
                }
                val tint = Paint(Paint.FILTER_BITMAP_FLAG)
                tint.setColorFilter(android.graphics.PorterDuffColorFilter(color, PorterDuff.Mode.SRC_IN))
                tint.setAlpha(if (color == Color.BLACK) 150 else 144)
                return tint
            }

            private fun bannerColor(art: Bitmap): Int {
                val accent = NativePixels.accent(art, true)
                if (accent != 1) return accent
                var r = 0
                var g = 0
                var b = 0
                for (i in 1..5) {
                    var y = 1
                    while (y <= 9) {
                        val color = art.getPixel(i * art.getWidth() / 6, y * art.getHeight() / 10)
                        r += Color.red(color)
                        g += Color.green(color)
                        b += Color.blue(color)
                        y += 8
                    }
                }
                val chroma = (Math.max(r, Math.max(g, b)) - Math.min(r, Math.min(g, b))) / 10
                return if (chroma < 32) Color.BLACK else Color.rgb(r / 10, g / 10, b / 10)
            }

            fun bakeLift(art: Bitmap, sheen: Bitmap): Bitmap {
                val tint = bannerAccent(art)
                // The tinted shadow, face and stationary highlight move together.
                // Keep the face at native focus resolution, including its corners.
                val w = art.getWidth()
                val h = art.getHeight()
                val side = Math.round(w * 0.22f)
                val top = Math.round(w * 0.18f)
                val raised = Bitmap.createBitmap(
                    w + 2 * side,
                    h + top + Math.round(w * 0.28f),
                    Bitmap.Config.ARGB_8888
                )
                val c = Canvas(raised)
                c.drawBitmap(halo!!, null, Rect(0, 0, raised.getWidth(), raised.getHeight()), tint)
                c.drawBitmap(art, side.toFloat(), top.toFloat(), null)
                c.drawBitmap(sheen, null, Rect(side, top, side + w, top + h), Paint(Paint.FILTER_BITMAP_FLAG))
                return raised
            }
        }
    }

    /** Keep the banners fixed on their grid. Only the glass behind them
     * stretches, and only when a focused card touches one of its ends. */
    class DockSurface(context: Context, background: Drawable?) : View(context) {
        private var leftExtra: Int = 0
        private var rightExtra: Int = 0

        init {
            setBackground(background)
        }

        fun follow(first: Boolean, last: Boolean, extension: Int) {
            val left = if (first) extension else 0
            val right = if (last) extension else 0
            if (leftExtra == left && rightExtra == right) return
            leftExtra = left
            rightExtra = right
            if (getWidth() > 0) positionEdges(true)
        }

        protected override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
            super.onSizeChanged(w, h, oldw, oldh)
            if (w > 0) positionEdges(false)
        }

        private fun positionEdges(animate: Boolean) {
            val sx = 1f + (leftExtra + rightExtra) / getWidth().toFloat()
            val tx = (rightExtra - leftExtra) * 0.5f
            animate().cancel()
            if (animate) {
                val lifting = leftExtra + rightExtra > 0
                val ms = if (lifting) APP_FOCUS_MS else APP_SETTLE_MS
                animate().scaleX(sx).translationX(tx)
                    .setDuration((if (Build.VERSION.SDK_INT <= 28) 100 else ms).toLong())
                    .setInterpolator(if (lifting) APP_LIFT else FOCUS_CURVE).start()
            } else {
                setScaleX(sx)
                setTranslationX(tx)
            }
        }
    }

    class AppEntry {
        var members: List<AppEntry>? = null
        var key: String? = null
        var pkg: String? = null
        var label: String? = null
        var defaultLabel: String? = null
        var banner: Drawable? = null
        var icon: Drawable? = null
        var flat: NativePixels.Packed? = null
        var generated: Boolean = false
        var restored: java.lang.ref.WeakReference<Bitmap>? = null
        var dockArt: Bitmap? = null
        var plate: DockLayer? = null
        var symbol: TvArtwork.Symbol? = null
        var launch: Intent? = null
        var color: Int = 0
        var system: Boolean = false
        var inDock: Boolean = false
        var customArtwork: CustomMedia.Icon? = null
        var inputTile: InputTile? = null
        var usbRoot: java.io.File? = null
        val editKey: String? get() = inputTile?.editKey ?: key

        fun newSymbol(w: Int, h: Int, bounds: RectF): Canvas {
            symbol = TvArtwork.Symbol(w, h, bounds)
            return Canvas(symbol!!.pixels.bitmap()!!)
        }

        fun hasBanner(): Boolean {
            return banner != null || flat != null
        }

        fun banner(resources: android.content.res.Resources): Drawable? {
            if (banner != null || flat == null) return banner
            var b: Bitmap? = if (restored == null) null else restored!!.get()
            if (b == null || b.isRecycled()) {
                b = flat!!.restore()
                restored = java.lang.ref.WeakReference<Bitmap>(b)
            }
            return BitmapDrawable(resources, b)
        }

        fun storeBanner(original: BitmapDrawable, packed: NativePixels.Packed?) {
            if (banner !== original || packed == null) return
            flat = packed
            restored = java.lang.ref.WeakReference<Bitmap>(original.getBitmap())
            if (icon === banner) icon = null
            // A search result, a crossfade or a display list can still use the original.
            banner = null
        }
    }

    /** Scroll position is driven by focus changes, not by ScrollView's own key handling. */
    class ShelfScrollView(c: Context) : ScrollView(c) {
        protected override fun computeScrollDeltaToGetChildRectOnScreen(r: Rect): Int {
            return 0
        }
        public override fun executeKeyEvent(e: KeyEvent): Boolean {
            return false
        }
    }

    private fun redirectDirectLaunch(): Boolean {
        val source = getIntent()
        if ((
            source == null || source.hasCategory(Intent.CATEGORY_HOME) ||
                source.hasCategory("android.intent.category.LEANBACK_HOME") || !isTaskRoot()
            )
        )
            return false
        // An external app or a direct adb launch may still use the component.
        // Keep ordinary app launches working when another home owns HOME.
        try {
            val owner = getPackageManager().resolveActivity(
                Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME),
                PackageManager.MATCH_DEFAULT_ONLY
            )
            if ((
                owner == null || owner.activityInfo == null ||
                    getPackageName() != owner.activityInfo.packageName
                )
            )
                return false
            val home = homeIntent(this).addFlags(Intent.FLAG_ACTIVITY_NO_ANIMATION)
            // Only pass the app's own arguments through to the HOME task.
            for (key in arrayOf<String>("panel", "lang", "perf", "q"))
                if (source.hasExtra(key)) home.putExtra(key, source.getStringExtra(key))
            for (key in arrayOf<String>("pick_profile", "lock_from_external"))
                if (source.hasExtra(key)) home.putExtra(key, source.getBooleanExtra(key, false))
            if (source.hasExtra("dock_scale")) home.putExtra("dock_scale", source.getIntExtra("dock_scale", 100))
            startActivity(home)
            finish()
            return true
        } catch (unavailable: ActivityNotFoundException) {
            return false
        } catch (unavailable: SecurityException) {
            return false
        }
    }

    protected override fun onCreate(b: Bundle?) {
        super.onCreate(b)
        if (b == null && redirectDirectLaunch()) return
        activeInstance = this
        // The wallpaper/artwork always covers the screen: skip the window's own full-screen fill
        // (this Mali-450 GPU is fill-rate bound, so every hidden full-screen layer costs frames).
        getWindow().setBackgroundDrawable(null)
        prefs = Profiles.homePrefs(this)
        val initLang = if (getIntent() != null) getIntent().getStringExtra("lang") else null
        if (initLang != null && !initLang.isEmpty()) {
            I18n.setLang(this, initLang)
        }
        focusedIndex = Math.max(0, prefs!!.getInt("last_classic_idx", 0))
        activeLang = I18n.getLang(this)
        activeLook = Scenes.getLook(this)

        val size = Ui.screen(this)
        screenW = size.x
        screenH = size.y
        unit = Ui.unit(this)
        // Leave room on both sides for the raised first and last cards.
        dockOuter = dp(25f)
        homeGrid = TvGrid.apps(screenW, unit, 1f)!!
        side = dp(TvGrid.HOME_INSET.toFloat())
        dockInset = side - dockOuter
        tileW = homeGrid.tile
        tileH = Math.round(tileW * 0.6f)
        labelH = 2 * dp(TvGrid.CAPTION_CENTER.toFloat())
        radius = Math.round(tileH * Ui.CARD_RADIUS)
        dockPadV = dp(TvGrid.DOCK_PAD.toFloat())
        shelfH = screenH - tileH - 2 * dockPadV - dp(33f)

        Clicks.init(this)
        // Startup: the app list (package manager, banners, icon colours) and the wallpaper are
        // prepared in the background while the window's views are built (~250 ms saved on 1 GHz TVs).
        val appsTask = io.submit(Runnable({ this.loadApps() }))
        if (!Scenes.isScenesLook(this)) {
            val wall = prefs!!.getString("wallpaper", "photo:tessellated-pavement.jpg")
            wallPrefetch = java.util.concurrent.FutureTask<Bitmap>({ makeWallpaper(wall) })
            wallPrefetchStyle = wall!!
            Thread(wallPrefetch as Runnable?, "tvos-wallpaper").start()
        }
        // After an update that changes what the top shelf holds, start from a fresh carousel.
        if (Suggestions.prefs(this).getInt("cache_format", 0) != 3) {
            Suggestions.changed(this)
            Suggestions.prefs(this).edit().putInt("cache_format", 3).apply()
        }
        buildChrome()
        try {
            appsTask.get()
        } catch (e: Exception) {
            loadApps()
        }

        if (!Scenes.isScenesLook(this)) buildGrid()
        applyLookMode()
        registerPackageReceiver()
        if (Build.VERSION.SDK_INT <= 28) io.execute(Runnable({ RecentAppsOverlay.shadowTemplate() }))
        // Presentation mode: run the admin server if enabled, and honour "Start on boot".
        com.dmamontov.tvoshome.present.Presenter.ensureRunning(this)
        if (com.dmamontov.tvoshome.present.Presenter.justBooted()) {
            handler.postDelayed({ com.dmamontov.tvoshome.present.Presenter.openOnBootOnce(this) }, 1500)
        }
        wakeReceiver = object : BroadcastReceiver() {
            public override fun onReceive(c: Context, i: Intent) {
                AirPlayGuard.check(c, true)
                LocalAdb.scheduleKeepAliveRepair(c, 1500L)
                if (!Profiles.askOnWake(c) || Profiles.selection(c).count < 2) {
                    homeWake.screenOn()
                    return
                }
                if (resumed) {
                    showProfilePicker(true)
                } else {
                    startActivity(
                        MainActivity.homeIntent(c).putExtra("pick_profile", true)
                            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    )
                }
            }
        }
        registerReceiver(wakeReceiver, IntentFilter(Intent.ACTION_SCREEN_ON))
        LocalAdb.ensureKeepAliveWatchdog(this)
    }

    protected override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        if (intent.hasExtra("dock_scale")) {
            Scenes.setDockScalePercent(this, intent.getIntExtra("dock_scale", 100))
        }
        val lang = intent.getStringExtra("lang")
        if (lang != null && !lang.isEmpty()) {
            I18n.setLang(this, lang)
            activeLang = I18n.getLang(this)
            recreate()
            return
        }
        if (intent.getBooleanExtra("pick_profile", false)) {
            closeMenu()
            flight.clear()
            showProfilePicker(true)
            return
        }
        // adb perf probe: --es perf weather|status|hero|dockglass|shadows hides one layer to measure its GPU cost.
        val perf = intent.getStringExtra("perf")
        if (perf != null) {
            when (perf) {
                "weather" -> weatherCard!!.setVisibility(View.GONE)
                "status" -> clockBox!!.setVisibility(View.GONE)
                "hero" -> {
                    heroFront!!.setVisibility(View.GONE)
                    heroBack!!.setVisibility(View.GONE)
                }
                "dockglass" -> if (dockRow != null) dockRow!!.setBackground(null)
                "shadows" -> for (t in tiles) t.setElevation(0f)
                else -> recreate()
            }
            return
        }
        // adb hook for screenshots: am start -a android.intent.action.MAIN -c android.intent.category.HOME -p com.dmamontov.tvoshome --es panel cc|inputs|weather|recents
        val panel = intent.getStringExtra("panel")
        if (panel != null) {
            closeMenu()
            RecentAppsOverlay.dismiss()
            ControlPanelOverlay.dismiss()
            if (panel == "cc")
                showControlCenter()
            else if (panel == "recents")
                RecentAppsOverlay.showInActivity(this)
            else if (panel == "inputs")
                ControlPanelOverlay.openInputs(this, { showInputs(ccButton) })
            else if (panel == "weather")
                showWeather()
            else if (panel == "present")
                com.dmamontov.tvoshome.present.Presenter.open(this)
            else if (panel == "search")
                showSearch(intent.getStringExtra("q"))
            else if (panel == "ambient") {
                setIntent(intent)
                enterAmbientShowcase()
            } else if (panel == "lock") {
                val ext = intent.getBooleanExtra("lock_from_external", false)
                setIntent(intent)
                enterLockScreen(ext)
            }
            return
        }
        if (ambientShowcase) exitAmbientShowcase()
        if (idle) exitIdle()
        resetIdle()
        RecentAppsOverlay.dismiss()
        ControlPanelOverlay.dismiss()
        // Return to the user's last tile. Close any overlay first
        // (Control Center, profiles, Inputs, weather forecast, menus, move mode, folder).
        if (pickerLayer != null) {
            popoverReturn = null
            val l = pickerLayer
            releaseSearch()
            pickerLayer = null
            pickerCells = ArrayList<View>()
            root!!.removeView(l)
            weatherCard!!.setAlpha(weatherAlpha())
        }
        closeMenu()
        // Leave edit mode before restoring focus.
        if (moveIndex >= 0) endMove()
        if (folderMode) {
            folderMode = false
            switcher!!.setAlpha(1f)
            weatherCard!!.setAlpha(weatherAlpha())
            buildGrid()
            shelfEntry = null
            scroll!!.scrollTo(0, 0)
            focusIndex(0)
        } else {
            closeMenu()
            goTop()
        }
    }

    /** A different display, resolution or density: rebuild so every size is recomputed. */
    public override fun onConfigurationChanged(c: android.content.res.Configuration) {
        super.onConfigurationChanged(c)
        val size = Ui.screen(this)
        if (size.x != screenW || size.y != screenH || Ui.unit(this) != unit) recreate()
    }

    protected override fun onResume() {
        super.onResume()
        if (I18n.getLang(this) != activeLang || Scenes.getLook(this) != activeLook) {
            recreate()
            return
        }
        resumed = true
        activeInstance = this
        appSignals.resume()
        usbTiles.start()
        clearLaunchDim()
        settleInterruptedHero()
        val wasReturningFromSettings = returningFromSettings
        if (!Scenes.isScenesLook(this)) {
            val ws = Profiles.homePrefs(this).getString("wallpaper", "photo:tessellated-pavement.jpg")
            if ((
                ws != wallStyle || wallView!!.getDrawable() == null ||
                    (wasReturningFromSettings && ("custom" == ws || FOLDER_SHUFFLE_WALL_KEY == ws))
                )
            ) {
                wallStyle = ws!!
                setWallpaper(ws)
            }
        }
        val portChanged = loadedInputRevision != InputTile.revision(this)
        val dockChanged = sceneHome != null && Scenes.isScenesLook(this) && sceneHome!!.dockSizeChanged()
        val reloaded = (
            (portChanged || dockChanged || (returningFromSettings && !folderMode)) &&
                moveIndex < 0
            )
        if (reloaded) reload(currentKey())
        returningFromSettings = false
        if (statusClock != null) statusClock!!.refresh()
        refreshClassicAvatar()
        // Signed in to Nuvio/Stremio: refresh continue watching in the background. Signed out: no-op.
        ensureTvListingsPermission()
        MediaWatchService.ensureSessionTracking(this)
        if (sceneHome != null) sceneHome!!.onWatchPopupsResume()
        if (Scenes.isScenesLook(this) && sceneHome != null) {
            sceneHome!!.sceneView.syncSettings()
            sceneHome!!.sceneView.start()
            sceneHome!!.warmGridFade()
            sceneHome!!.refreshWhoBar()
            sceneHome!!.refreshMoonBtn()
            if ((!reloaded && wasReturningFromSettings) || sceneHome!!.dockTiles.isEmpty()) {
                sceneHome!!.rebuildDock()
            }
            sceneHome!!.refreshKeepWatching()
            if (!RecentAppsOverlay.inActivity(this) && pickerLayer == null && menuLayer == null) {
                sceneHome!!.focusDock(sceneHome!!.focusedDockIdx)
            }
        } else {
            loadHero()
            if (!RecentAppsOverlay.inActivity(this) && pickerLayer == null && menuLayer == null && !statusFocused() && !shelfView.hasFocus()) {
                focusIndex(focusedIndex)
            }
        }
        flight.resume()
        homeWake.resume()
        // Setup not finished (e.g. Home was pressed during it): pick it up again.
        if (!SetupActivity.done(this)) {
            startActivity(Intent(this, SetupActivity::class.java))
            return
        }
        // Screensaver: tvOS Home never holds the screen on unless the user turned the screensaver off here.
        if (getSharedPreferences("screensaver", Context.MODE_PRIVATE).getBoolean("allow", true)) {
            getWindow().clearFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        } else {
            getWindow().addFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        }
        updateWeather()
        applyTabs()
        resetIdle()
        if (heroShown) scheduleAdvance()
        // Opened from the app list while another home is the home screen: offer once to take over.
        if (!OptimizerAccess.managed(this) && SetupActivity.done(this) && !Perms.isDefaultHome(this) && !prefs!!.getBoolean("asked_default_home", false)) {
            prefs!!.edit().putBoolean("asked_default_home", true).apply()
            TvDialog(this)
                .setTitle(I18n.s(this, "Make tvOS Home your home screen?", "tvOS Home ana ekranınız yapılsın mı?"))
                .setMessage(I18n.s(this, "The Home button on the remote will open tvOS Home.", "Kumandadaki Ana Ekran düğmesi tvOS Home'ı açacaktır."))
                .setPositiveButton(I18n.s(this, "Make Home Screen", "Ana Ekran Yap"), { d, w -> Perms.requestDefaultHome(this) })
                .setNegativeButton(I18n.s(this, "Not Now", "Şimdi Değil"), null).show()
        }
        handler.removeCallbacks(weatherTick)
        handler.post(weatherTick)
        LocalAdb.ensureKeepAliveWatchdog(this)
        LocalAdb.scheduleKeepAliveRepair(this, 1000L)
        schedulePreviewConsent()
        if (ambientShowcase || (getIntent() != null && "ambient" == getIntent().getStringExtra("panel"))) {
            if (getIntent() != null) getIntent().removeExtra("panel")
            enterAmbientShowcase()
        } else if (getIntent() != null && "lock" == getIntent().getStringExtra("panel")) {
            val ext = getIntent().getBooleanExtra("lock_from_external", false)
            getIntent().removeExtra("panel")
            getIntent().removeExtra("lock_from_external")
            enterLockScreen(ext)
        }
        consumeVoiceSearch()
    }

    private fun requestPreviewConsent() {
        if ((
            !resumed || !hasWindowFocus() || isFinishing() || isDestroyed() ||
                ambientShowcase || lockScreenActive || idle || pickerLayer != null ||
                menuLayer != null || moveIndex >= 0 ||
                RecentAppsOverlay.isShowing || ControlPanelOverlay.isShowing ||
                ControlPanelOverlay.isScreenOffShowing || !SetupActivity.done(this)
            )
        )
            return
        PreviewPermissionActivity.request(this, false)
    }

    fun schedulePreviewConsent() {
        handler.removeCallbacks(previewConsent)
        if (!OptimizerAccess.managed(this) && resumed && !RecentCapture.enabled() && PowerService.instance != null)
            handler.postDelayed(previewConsent, 1400)
    }

    public override fun onWindowFocusChanged(focused: Boolean) {
        super.onWindowFocusChanged(focused)
        if (focused) consumeVoiceSearch()
        if (focused) homeWake.resume()
        if (focused) usbTiles.afterInteraction()
        if (focused)
            schedulePreviewConsent()
        else
            handler.removeCallbacks(previewConsent)
    }

    private fun ensureTvListingsPermission() {
        if (OptimizerAccess.managed(this)) return
        try {
            if (checkSelfPermission("android.permission.READ_TV_LISTINGS") == PackageManager.PERMISSION_GRANTED) {
                return
            }
            if (LocalAdb.getAdbMode(this) == LocalAdb.ADB_MODE_PERSISTENT) {
                LocalAdb.grantVolumeLongPressPermissionIfNeeded(this, {
                    if (sceneHome != null && Scenes.isScenesLook(this)) {
                        sceneHome!!.refreshKeepWatching()
                    } else {
                        loadHero()
                    }
                })
                return
            }
            if (SetupActivity.done(this) && cwEnabled() && !prefs!!.getBoolean("asked_tv_listings_perm", false)) {
                prefs!!.edit().putBoolean("asked_tv_listings_perm", true).apply()
                requestPermissions(arrayOf<String>("android.permission.READ_TV_LISTINGS"), 901)
            }
        } catch (ignored: Throwable) {}
    }

    protected override fun onStart() {
        super.onStart()
        handler.removeCallbacks(trimHiddenArt)
    }

    protected override fun onStop() {
        super.onStop()
        settleInterruptedHero()
        handler.removeCallbacks(trimHiddenArt)
        dockLifts.cancelWarmup()
        if (!isFinishing()) handler.postDelayed(trimHiddenArt, 5000)
    }

    protected override fun onPause() {
        super.onPause()
        resumed = false
        search?.catalogs?.stop()
        search?.cancelDictation()
        ButtonMapper.cancelBack()
        homeWake.cancel()
        usbTiles.stop()
        appSignals.stop()
        flight.pause()
        handler.removeCallbacks(previewConsent)
        handler.removeCallbacks(backHold)
        backDown = null
        swallowUp = false
        if (ambientShowcase && (android.os.SystemClock.uptimeMillis() - ambientEnterTime > 1000L)) {
            exitAmbientShowcase()
        }
        if (sceneHome != null && !ambientShowcase) sceneHome!!.sceneView.stop()
        if (sceneHome != null) sceneHome!!.onWatchPopupsPause()
        handler.removeCallbacks(heroAdvance)
        handler.removeCallbacks(weatherTick)
        handler.removeCallbacks(idleRunnable)
        handler.removeCallbacks(lockIdleRunnable)
        if (idle) exitIdle()
    }

    public override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        if (level >= android.content.ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW) RecentAppsOverlay.trimPreviews()
        if ((
            level == android.content.ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW || level == android.content.ComponentCallbacks2.TRIM_MEMORY_RUNNING_CRITICAL ||
                level >= android.content.ComponentCallbacks2.TRIM_MEMORY_BACKGROUND || (level == android.content.ComponentCallbacks2.TRIM_MEMORY_UI_HIDDEN && !resumed)
            )
        ) {
            Glyphs.trimCache()
            WeatherIcons.trimCache()
            SettingsActivity.trimThumbnails()
            if (search != null) search!!.trimPosters()
            ModelIndex.cached = null
            CustomMedia.trimIcons()
            if (level != android.content.ComponentCallbacks2.TRIM_MEMORY_UI_HIDDEN) {
                dockLifts.clear()
                if (sceneHome != null) sceneHome!!.trimCaches()
            }
        }
        if (level >= android.content.ComponentCallbacks2.TRIM_MEMORY_UI_HIDDEN) {
            GlassLens.trim()
            if (Scenes.isScenesLook(this)) {
                if (wallView != null && wallView!!.getDrawable() is BitmapDrawable) {
                    val wb = (wallView!!.getDrawable() as BitmapDrawable).getBitmap()
                    wallView!!.setImageDrawable(null)
                    if (wb != null && !wb.isRecycled()) wb.recycle()
                }
            } else if (sceneHome != null) {
                sceneHome!!.sceneView.releaseCache()
            }
        }
        if (level >= android.content.ComponentCallbacks2.TRIM_MEMORY_BACKGROUND && !resumed && sceneHome != null) {
            sceneHome!!.sceneView.releaseCache()
        }
    }

    protected override fun onDestroy() {
        flight.clear()
        appSignals.stop()
        if (compaction != null) compaction!!.cancel()
        ControlPanelOverlay.releaseOwner(this)
        Weather.detach(this)
        CustomMedia.releasePicker(this)
        if (activeInstance === this) activeInstance = null
        if (RecentAppsOverlay.inActivity(this)) RecentAppsOverlay.dismiss()
        if (search != null) releaseSearch()
        cancelBackdrop()
        backdropView = null
        stopWiggle()
        if (sceneHome != null) sceneHome!!.release()
        dockLifts.clear()
        ++shelfRequest
        ++shelfEdition
        cancelHeroLoad()
        io.shutdown()
        super.onDestroy()
        if (pkgReceiver != null) unregisterReceiver(pkgReceiver)
        if (netCallback != null) {
            try {
                getSystemService<android.net.ConnectivityManager>(android.net.ConnectivityManager::class.java).unregisterNetworkCallback(netCallback!!)
            } catch (ignored: Exception) {
                // already unregistered
            }
        }
        if (wakeReceiver != null) unregisterReceiver(wakeReceiver)
        handler.removeCallbacksAndMessages(null)
    }

    // ---------------------------------------------------------------- layout

    inner class HomeRoot : FrameLayout(this@MainActivity) {

        protected override fun drawChild(canvas: Canvas, child: View, drawingTime: Long): Boolean {
            if (RecentAppsOverlay.covers(this, child)) return false
            if (child === sceneLayers) {
                val front = getChildAt(getChildCount() - 1)
                val bg = front.getBackground()
                if ((
                    front.getVisibility() == View.VISIBLE && front.getAlpha() == 1f &&
                        bg is PanelBackdrop && bg.getAlpha() == 255
                    )
                )
                    return false
            }
            return super.drawChild(canvas, child, drawingTime)
        }

        fun drawHome(canvas: Canvas, forecast: Boolean) {
            if (sceneHome!!.sceneView.getVisibility() == View.VISIBLE) {
                // Include the current crossfade and dock, but no departing popovers.
                sceneLayers!!.draw(canvas)
                return
            }
            // Classic Home ends at sceneLayers. Every overlay is added after it.
            val now = getDrawingTime()
            for (i in 0 until getChildCount()) {
                val child = getChildAt(i)
                if (child === sceneLayers) break
                if (child.getVisibility() == View.VISIBLE && !(forecast && child === weatherCard))
                    super.drawChild(canvas, child, now)
            }
        }
    }

    fun buildChrome() {
        root = HomeRoot()
        root!!.setBackground(null)

        // One ambient wallpaper for every app. It is drawn tiny and upscaled, so it is already
        // soft; a slow drift keeps it alive without a per-frame blur on this weak GPU.
        wallView = ImageView(this)
        wallView!!.setScaleType(ImageView.ScaleType.CENTER_CROP)
        wallStyle = Profiles.homePrefs(this).getString("wallpaper", "photo:tessellated-pavement.jpg") ?: "photo:tessellated-pavement.jpg"
        if (!Scenes.isScenesLook(this)) {
            setWallpaper(wallStyle)
        }
        root!!.addView(wallView, match())

        sceneHome = SceneHome(this)
        sceneLayers = FrameLayout(this)
        sceneLayers!!.addView(sceneHome!!.sceneView, match())

        heroBack = heroLayer()
        heroFront = heroLayer()
        root!!.addView(heroBack, match())
        root!!.addView(heroFront, match())

        shade = View(this)
        shade.setBackground(
            GradientDrawable(
                GradientDrawable.Orientation.TOP_BOTTOM,
                intArrayOf(0x14000000, 0x40000000, -0x4d000000)
            )
        )
        root!!.addView(shade, match())
        shade.setVisibility(View.GONE) // baked into wallpaper + artwork instead

        // Left-side scrim so the carousel's title and text stay legible over any artwork.
        heroScrim = View(this)
        heroScrim.setBackground(
            GradientDrawable(
                GradientDrawable.Orientation.LEFT_RIGHT,
                intArrayOf(-0x34000000, 0x66000000, 0x00000000)
            )
        )
        heroScrim.setAlpha(0f)
        root!!.addView(heroScrim, FrameLayout.LayoutParams(screenW * 3 / 4, ViewGroup.LayoutParams.MATCH_PARENT))

        scroll = ShelfScrollView(this)
        scroll!!.setVerticalScrollBarEnabled(false)
        scroll!!.setOverScrollMode(View.OVER_SCROLL_NEVER)
        scroll!!.setClipChildren(false)
        scroll!!.setFillViewport(true)
        scroll!!.setOnScrollChangeListener({ v, x, y, ox, oy ->
            if (y == oy) return@setOnScrollChangeListener
            val ca = clockAlpha()
            if (!statusFocused() && Math.abs(clockBox!!.getAlpha() - ca) > 0.005f) {
                clockBox!!.setAlpha(ca)
            }
            if (!switcher!!.isFocused()) {
                val sa = if (folderMode) 0f else ca
                if (Math.abs(switcher!!.getAlpha() - sa) > 0.005f) switcher!!.setAlpha(sa)
            }
            if (weatherCard != null && !weatherCard!!.isFocused()) {
                val wa = weatherAlpha()
                if (Math.abs(weatherCard!!.getAlpha() - wa) > 0.005f) weatherCard!!.setAlpha(wa)
            }
            val dockMaxY = shelfH + tileH + 2 * dockPadV
            if (dockRow != null && (y < dockMaxY || oy < dockMaxY)) {
                dockRow!!.invalidate()
            }
        })

        content = LinearLayout(this)
        content.setOrientation(LinearLayout.VERTICAL)
        content.setClipChildren(false)
        content.setClipToPadding(false)
        content.setPadding(0, 0, 0, dp(80f))
        scroll!!.addView(
            content,
            ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            )
        )
        root!!.addView(scroll, match())

        // Top shelf: header shown only inside the More Apps folder.
        val shelf = FrameLayout(this)
        shelfView = shelf
        buildHeroInfo(shelf)
        titleBox = LinearLayout(this)
        titleBox.setOrientation(LinearLayout.VERTICAL)
        titleBox.setPadding(side, 0, side, dp(26f))
        shelfTitle = text(46f, Ui.font(this, "display"), 1f)
        shelfTitle.setSingleLine(true)
        shelfTitle.setEllipsize(TextUtils.TruncateAt.END)
        shelfHint = text(15f, Ui.font(this, "regular"), 0.6f)
        titleBox.addView(shelfTitle)
        titleBox.addView(shelfHint)
        shelf.addView(
            titleBox,
            FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
                Gravity.BOTTOM
            )
        )
        // Wide, thin chevron above the dock, as on tvOS.
        val cw = dp(30f)
        val ch = dp(9f)
        val cb = Bitmap.createBitmap(cw, ch, Bitmap.Config.ARGB_8888)
        val cp = Paint(Paint.ANTI_ALIAS_FLAG)
        cp.setColor(-0x33000001)
        cp.setStyle(Paint.Style.STROKE)
        cp.setStrokeWidth(dp(2f).toFloat())
        cp.setStrokeCap(Paint.Cap.ROUND)
        cp.setStrokeJoin(Paint.Join.ROUND)
        val cpath = android.graphics.Path()
        val pad = dp(2f).toFloat()
        cpath.moveTo(pad, ch - pad)
        cpath.lineTo(cw / 2f, pad)
        cpath.lineTo(cw - pad, ch - pad)
        Canvas(cb).drawPath(cpath, cp)
        val chevronView = ImageView(this)
        chevronView.setImageBitmap(cb)
        chevron = chevronView
        val chp = FrameLayout.LayoutParams(
            cw,
            ch,
            Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL
        )
        chp.bottomMargin = dp(14f)
        shelf.addView(chevron, chp)
        content.addView(shelf, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, shelfH))

        // tvOS 26 status row (per Apple's Control Center reference): plain time, then a glass
        // Control Center button and the profile avatar; each turns white/lifts when focused.
        val btn = dp(34f)
        clockBox = LinearLayout(this)
        clockBox!!.setOrientation(LinearLayout.HORIZONTAL)
        clockBox!!.setGravity(Gravity.CENTER_VERTICAL)
        clockBox!!.setClipChildren(false)
        classicWeatherBtn = WeatherButton(this, btn, 16f, null)
        val weatherLp = LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, btn)
        weatherLp.rightMargin = dp(8f)
        clockBox!!.addView(classicWeatherBtn, weatherLp)
        val time = StatusClock(this, false)
        statusClock = time
        Ui.type(time, "medium", 16f)
        time.setTextColor(Color.WHITE)
        time.setShadowLayer(dp(6f).toFloat(), 0f, dp(1f).toFloat(), 0x66000000)
        time.setAllCaps(true)
        // Internet status, left of the time: white when online, orange when there is no internet.
        netIcon = ImageView(this)
        val nlp = LinearLayout.LayoutParams(dp(24f), dp(20f))
        nlp.rightMargin = dp(8f)
        // Liquid Glass capsule behind the network icon and time, matching the top-right glass buttons.
        val timeChip = LinearLayout(this)
        timeChip.setOrientation(LinearLayout.HORIZONTAL)
        timeChip.setGravity(Gravity.CENTER_VERTICAL)
        timeChip.setPadding(dp(12f), 0, dp(14f), 0)
        val chipGlass = LiquidGlass(btn / 2f, 0x1F000000, glassSource, screenW, screenH, unit).adaptive()
        chipGlass.lens = dp(4f).toFloat()
        timeChip.setBackground(chipGlass)
        timeChipView = timeChip
        time.setShadowLayer(dp(8f).toFloat(), 0f, dp(1f).toFloat(), -0x67000000)
        timeChip.addView(netIcon, nlp)
        timeChip.addView(time)
        clockBox!!.addView(timeChip, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, btn))

        // Refresh: reloads every part of the carousel (recommendations, news, Continue Watching) and weather.
        refreshButton = ImageView(this)
        refreshButton!!.setScaleType(ImageView.ScaleType.CENTER)
        refreshButton!!.setImageBitmap(Glyphs.get("refresh", dp(20f), Color.WHITE))
        val rfGlass = LiquidGlass(btn / 2f, 0x1F000000, glassSource, screenW, screenH, unit).adaptive()
        rfGlass.lens = dp(4f).toFloat()
        refreshButton!!.setBackground(rfGlass)
        refreshButton!!.setFocusable(true)
        refreshButton!!.setClickable(true)
        val rblp = LinearLayout.LayoutParams(btn, btn)
        rblp.leftMargin = dp(18f)
        clockBox!!.addView(refreshButton, rblp)
        val rfLit = GradientDrawable()
        rfLit.setShape(GradientDrawable.OVAL)
        rfLit.setColor(Color.WHITE)
        refreshButton!!.setOnFocusChangeListener({ v, has ->
            refreshButton!!.setBackground(if (has) rfLit else rfGlass)
            refreshButton!!.setImageBitmap(Glyphs.get("refresh", dp(20f), if (has) -0xeeeeec else Color.WHITE))
            v.animate().scaleX(if (has) 1.12f else 1f).scaleY(if (has) 1.12f else 1f).setDuration(200).setInterpolator(LIFT).start()
        })
        refreshButton!!.setOnClickListener({ v -> refreshAll() })

        // Search, beside Control Center: apps, settings, and movies and shows on every service.
        searchButton = ImageView(this)
        searchButton!!.setScaleType(ImageView.ScaleType.CENTER)
        searchButton!!.setImageBitmap(Glyphs.get("search", dp(20f), Color.WHITE))
        val seGlass = LiquidGlass(btn / 2f, 0x1F000000, glassSource, screenW, screenH, unit).adaptive()
        seGlass.lens = dp(4f).toFloat()
        searchButton!!.setBackground(seGlass)
        searchButton!!.setFocusable(true)
        searchButton!!.setClickable(true)
        val sblp = LinearLayout.LayoutParams(btn, btn)
        sblp.leftMargin = dp(12f)
        clockBox!!.addView(searchButton, sblp)
        val seLit = GradientDrawable()
        seLit.setShape(GradientDrawable.OVAL)
        seLit.setColor(Color.WHITE)
        searchButton!!.setOnFocusChangeListener({ v, has ->
            searchButton!!.setBackground(if (has) seLit else seGlass)
            searchButton!!.setImageBitmap(Glyphs.get("search", dp(20f), if (has) -0xeeeeec else Color.WHITE))
            v.animate().scaleX(if (has) 1.12f else 1f).scaleY(if (has) 1.12f else 1f).setDuration(200).setInterpolator(LIFT).start()
        })
        searchButton!!.setOnClickListener({ v -> showSearch(null) })

        ccButton = ImageView(this)
        ccButton!!.setScaleType(ImageView.ScaleType.CENTER)
        ccButton!!.setImageBitmap(Glyphs.get("controls", dp(20f), Color.WHITE))
        val ccGlass = LiquidGlass(btn / 2f, 0x1F000000, glassSource, screenW, screenH, unit).adaptive()
        ccGlass.lens = dp(4f).toFloat()
        ccButton!!.setBackground(ccGlass)
        ccButton!!.setFocusable(true)
        ccButton!!.setClickable(true)
        val cblp = LinearLayout.LayoutParams(btn, btn)
        cblp.leftMargin = dp(12f)
        clockBox!!.addView(ccButton, cblp)
        val ccLit = GradientDrawable()
        ccLit.setShape(GradientDrawable.OVAL)
        ccLit.setColor(Color.WHITE)
        ccButton!!.setOnFocusChangeListener({ v, has ->
            ccButton!!.setBackground(if (has) ccLit else ccGlass)
            ccButton!!.setImageBitmap(Glyphs.get("controls", dp(20f), if (has) -0xeeeeec else Color.WHITE))
            v.animate().scaleX(if (has) 1.12f else 1f).scaleY(if (has) 1.12f else 1f).setDuration(200).setInterpolator(LIFT).start()
        })
        ccButton!!.setOnClickListener({ v -> showControlCenter() })

        val av = btn
        val avatar = ImageView(this)
        avatar.setFocusable(true)
        avatar.setClickable(true)
        avatar.setOutlineProvider(object : ViewOutlineProvider() {
            public override fun getOutline(v: View, o: Outline) {
                o.setOval(0, 0, v.getWidth(), v.getHeight())
            }
        })
        avatar.setClipToOutline(true)
        avatarView = avatar
        avatarSize = av
        refreshClassicAvatar()
        val alp = LinearLayout.LayoutParams(av, av)
        alp.leftMargin = dp(12f)
        clockBox!!.addView(avatar, alp)
        val avRing = GradientDrawable()
        avRing.setShape(GradientDrawable.OVAL)
        avRing.setColor(Color.TRANSPARENT)
        avRing.setStroke(dp(2f), Color.WHITE)
        avatar.setOnFocusChangeListener({ v, has ->
            avatar.setForeground(if (has) avRing else null)
            v.animate().withLayer().scaleX(if (has) 1.14f else 1f).scaleY(if (has) 1.14f else 1f)
                .setDuration(180).setInterpolator(LIFT).start()
        })
        avatar.setOnClickListener({ v -> showProfilePicker(false) })

        // Room around the buttons for their focus growth (1.12x / 1.18x) so nothing is clipped;
        // the margins shrink by the same amount, so the row sits exactly where it did.
        val grow = dp(6f)
        clockBox!!.setPadding(grow, grow, grow, grow)
        clockBox!!.setClipToPadding(false)
        val clp = FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT,
            btn + 2 * grow,
            Gravity.TOP or Gravity.END
        )
        clp.topMargin = dp(ControlPanelOverlay.PANEL_TOP.toFloat()) - grow
        clp.rightMargin = dp(26f) - grow
        root!!.addView(clockBox, clp)
        watchNetwork()

        // Weather overview in the top-left corner, over the top shelf; OK opens the forecast.
        weatherCard = WeatherView(this, false, unit)
        weatherGlass = LiquidGlass(dp(WeatherView.COMPACT_H) / 2f, 0x7310141A, glassSource, screenW, screenH, unit)
        weatherGlass.lens = dp(6f).toFloat()
        weatherGlass.rimStrength = 0.65f
        weatherCard!!.setBackground(weatherGlass)
        weatherCard!!.setFocusable(true)
        weatherCard!!.setClickable(true)
        weatherCard!!.setOnFocusChangeListener({ v, has ->
            weatherGlass.setRimStrength(if (has) 1.65f else 0.65f)
            if (has) v.setAlpha(1f)
            v.animate().scaleX(if (has) 1.05f else 1f).scaleY(if (has) 1.05f else 1f).translationZ((if (has) dp(10f) else 0).toFloat())
                .setDuration(200).setInterpolator(LIFT).start()
        })
        weatherCard!!.setPivotX(0f)
        weatherCard!!.setPivotY(0f)
        weatherCard!!.setOnClickListener({ v -> showWeather() })
        // Top left, level with the status row and inside the same 48 px edge margin.
        val wlp = FrameLayout.LayoutParams(
            dp(WeatherView.COMPACT_W),
            dp(WeatherView.COMPACT_H),
            Gravity.TOP or Gravity.START
        )
        wlp.topMargin = dp(ControlPanelOverlay.PANEL_TOP.toFloat())
        wlp.leftMargin = dp(26f)
        root!!.addView(weatherCard, wlp)
        sceneLayers!!.addView(sceneHome!!.overlay, match())
        root!!.addView(sceneLayers, match())
        updateWeather()

        setContentView(root)
    }

    fun applyLookMode() {
        val scenes = Scenes.isScenesLook(this)
        if (sceneHome != null) {
            sceneHome!!.sceneView.setVisibility(if (scenes) View.VISIBLE else View.GONE)
            sceneHome!!.overlay.setVisibility(if (scenes) View.VISIBLE else View.GONE)
            if (scenes) {
                sceneHome!!.sceneView.syncSettings()
                sceneHome!!.sceneView.start()
                sceneHome!!.refreshWhoBar()
                sceneHome!!.refreshMoonBtn()
                sceneHome!!.rebuildDock()
                sceneHome!!.refreshKeepWatching()
            } else {
                sceneHome!!.sceneView.releaseCache()
            }
        }
        if (scenes) {
            if (wallView!!.getDrawable() is BitmapDrawable) {
                val wb = (wallView!!.getDrawable() as BitmapDrawable).getBitmap()
                wallView!!.setImageDrawable(null)
                if (wb != null && !wb.isRecycled()) wb.recycle()
            }
            if (wallBlur != null && !wallBlur!!.isRecycled()) {
                wallBlur!!.recycle()
                wallBlur = null
            }
        } else if (wallView!!.getDrawable() == null) {
            setWallpaper(wallStyle)
        }
        wallView!!.setVisibility(if (scenes) View.GONE else View.VISIBLE)
        heroBack!!.setVisibility(if (scenes || !heroShown) View.GONE else View.VISIBLE)
        heroFront!!.setVisibility(if (scenes || !heroShown) View.GONE else View.VISIBLE)
        scroll!!.setVisibility(if (scenes) View.GONE else View.VISIBLE)
        heroInfo!!.setVisibility(if (scenes) View.GONE else View.VISIBLE)
        heroDots!!.setVisibility(if (scenes) View.GONE else View.VISIBLE)
        if (switcher != null) switcher!!.setVisibility(if (scenes || !tabsShown()) View.GONE else View.VISIBLE)
        clockBox!!.setVisibility(if (scenes) View.GONE else View.VISIBLE)
        if (weatherCard != null) {
            weatherCard!!.setVisibility(if (scenes) View.GONE else (if (Weather.cached(this, forecastCache) != null) View.VISIBLE else View.GONE))
        }
        if (scenes && sceneHome != null) {
            sceneHome!!.focusDock(sceneHome!!.focusedDockIdx)
        } else {
            focusIndex(focusedIndex)
        }
    }

    fun buildGrid() {
        stopWiggle()
        shown.clear()
        effectiveOtherApps.clear()

        // Classic appearance uses fixed 100% scale (dock resizing is only for Night Scenes dock).
        val dockPadH = dockInset
        val dockPadVScaled = dockPadV
        currentDockCols = COLS

        effectiveOtherApps.addAll(otherApps)
        if (folderMode && effectiveOtherApps.isEmpty()) {
            folderMode = false
        }
        if (folderMode) {
            shown.addAll(effectiveOtherApps)
        } else {
            shown.addAll(apps)
            shown.addAll(usbTiles.entries)
            if (!effectiveOtherApps.isEmpty()) shown.add(folderEntry())
        }
        // Like tvOS, the home grid has no big title; only the folder gets a header.
        titleBox.setVisibility(if (folderMode) View.VISIBLE else View.GONE)
        chevron!!.setVisibility(if (folderMode) View.GONE else View.VISIBLE)
        shelfTitle.setText(I18n.s(this, "Other Apps", "Diğer Uygulamalar"))
        shelfHint.setText(I18n.s(this, "Back to return   \u00b7   Hold OK for options", "Dönmek için Geri   \u00b7   Seçenekler için OK'e basılı tutun"))

        // Removing the focused card would make Android hand focus to the first card (and scroll
        // to the top); block that while rebuilding \u2014 callers focus the right card afterwards.
        content.setDescendantFocusability(ViewGroup.FOCUS_BLOCK_DESCENDANTS)
        while (content.getChildCount() > 1) content.removeViewAt(1)
        tiles.clear()
        var row: LinearLayout? = null
        dockRow = null
        val rowInnerW = homeGrid.width
        for (i in shown.indices) {
            val inDockRow = hasDock() && i < COLS
            val startNewRow = (i % COLS == 0)
            if (startNewRow) {
                row = LinearLayout(this)
                row.setOrientation(LinearLayout.HORIZONTAL)
                row.setClipChildren(false)
                row.setClipToPadding(false)
                if (i == 0 && hasDock()) {
                    // tvOS dock: the top row sits on one frosted glass panel, centered with symmetrical focus margins.
                    row.setPadding(dockPadH, dockPadVScaled, dockPadH, dockPadVScaled)
                    // A MATCH_PARENT glass child otherwise makes the wrapping
                    // FrameLayout as wide as the screen on Android TV. Keep
                    // partial rows centred on the same axis as full ones.
                    val lastColumn = Math.min(COLS, shown.size) - 1
                    val trayWidth = homeGrid.start(lastColumn) + tileW + 2 * dockPadH
                    val rlp = LinearLayout.LayoutParams(
                        trayWidth,
                        tileH + 2 * dockPadVScaled
                    )
                    rlp.gravity = Gravity.CENTER_HORIZONTAL
                    rlp.bottomMargin = dockGapBelow()
                    val tray = FrameLayout(this)
                    tray.setClipChildren(false)
                    dockRow = DockSurface(this, dockBackground(tileH + 2 * dockPadVScaled))
                    tray.addView(dockRow, match())
                    tray.addView(
                        row,
                        FrameLayout.LayoutParams(
                            ViewGroup.LayoutParams.WRAP_CONTENT,
                            ViewGroup.LayoutParams.WRAP_CONTENT
                        )
                    )
                    content.addView(tray, rlp)
                } else {
                    row.setPadding(dockPadH, 0, dockPadH, 0)
                    val rlp = LinearLayout.LayoutParams(
                        rowInnerW + 2 * dockPadH,
                        ViewGroup.LayoutParams.WRAP_CONTENT
                    )
                    rlp.gravity = Gravity.CENTER_HORIZONTAL
                    rlp.bottomMargin = dp(TvGrid.ROW_GAP.toFloat()) - labelH
                    content.addView(row, rlp)
                }
            }
            val lp = LinearLayout.LayoutParams(tileW, ViewGroup.LayoutParams.WRAP_CONTENT)
            lp.leftMargin = homeGrid.gapBefore(i % COLS)
            row!!.addView(makeCell(shown.get(i), i, inDockRow, tileW, tileH, radius.toFloat(), labelH), lp)
        }
        content.setDescendantFocusability(ViewGroup.FOCUS_AFTER_DESCENDANTS)
    }

    // Shared by app cards and search. Scale a banner without cutting off its wordmark.
    private class BannerArt(private val bitmap: Bitmap, private val radius: Float) : Drawable() {
        private val paint: Paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
        private val shader: Shader
        private var outline: android.graphics.Path? = null
        override fun getOpacity(): Int {
            return android.graphics.PixelFormat.TRANSLUCENT
        }

        init {
            shader = android.graphics.BitmapShader(bitmap, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP)
            paint.setShader(shader)
        }

        protected override fun onBoundsChange(bounds: Rect) {
            outline = Ui.surfacePath(RectF(bounds), radius, 0f)
            val sx = bounds.width() / bitmap.getWidth().toFloat()
            val sy = bounds.height() / bitmap.getHeight().toFloat()
            val aspect = bitmap.getWidth() / bitmap.getHeight().toFloat()
            // Android TV wordmarks extend to the edges of a 16:9 banner.
            // The shader extends its border colours around the smaller artwork.
            val scale = if (aspect > 1.69f && aspect < 2.05f) sx * 0.81f else Math.max(sx, sy)
            val matrix = android.graphics.Matrix()
            matrix.setScale(scale, scale)
            matrix.postTranslate(
                bounds.exactCenterX() - bitmap.getWidth() * scale / 2,
                bounds.exactCenterY() - bitmap.getHeight() * scale / 2
            )
            shader.setLocalMatrix(matrix)
        }

        public override fun draw(c: Canvas) {
            val b = getBounds()
            if (outline == null)
                c.drawRoundRect(b.left.toFloat(), b.top.toFloat(), b.right.toFloat(), b.bottom.toFloat(), radius, radius, paint)
            else
                c.drawPath(outline!!, paint)
        }

        public override fun setAlpha(alpha: Int) {
            paint.setAlpha(alpha)
            invalidateSelf()
        }
        public override fun setColorFilter(filter: android.graphics.ColorFilter?) {
            paint.setColorFilter(filter)
            invalidateSelf()
        }
    }

    fun appHighlight(tile: View, height: Int): Drawable {
        if (tile.getClipToOutline()) return Ui.cardSheen(height * Ui.CARD_RADIUS, unit)
        return BitmapDrawable(getResources(), reflectionFor(height))
    }

    private fun reflectionFor(height: Int): Bitmap? {
        val h = Math.min(288, Math.round(height * TvGrid.APP_FOCUS))
        if (focusReflection == null || focusReflection!!.getHeight() != h) {
            val w = Math.round(h / 0.6f)
            focusReflection = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
            val canvas = Canvas(focusReflection!!)
            val area = RectF(0f, 0f, w.toFloat(), h.toFloat())
            val radius = h * Ui.CARD_RADIUS
            val stroke = Math.max(1f, unit * 0.75f * h.toFloat() / height)
            val p = Paint(Paint.ANTI_ALIAS_FLAG)
            p.setShader(LinearGradient(0f, 0f, w * 0.5f, h.toFloat(), 0x28FFFFFF, 0x00FFFFFF, Shader.TileMode.CLAMP))
            canvas.drawPath(Ui.surfacePath(area, radius, 0f)!!, p)
            p.setStyle(Paint.Style.STROKE)
            p.setStrokeWidth(stroke)
            p.setShader(
                LinearGradient(
                    0f,
                    0f,
                    w.toFloat(),
                    h.toFloat(),
                    intArrayOf(-0x35000001, 0x40FFFFFF, 0x1AFFFFFF, -0x73000001),
                    floatArrayOf(0f, 0.34f, 0.65f, 1f),
                    Shader.TileMode.CLAMP
                )
            )
            canvas.drawPath(Ui.surfacePath(area, radius, stroke / 2f)!!, p)
        }
        return focusReflection
    }

    fun bindBanner(image: ImageView, banner: Drawable?) {
        if (banner is BitmapDrawable) {
            image.setScaleType(ImageView.ScaleType.FIT_XY)
            image.setImageDrawable(BannerArt((banner as BitmapDrawable).getBitmap(), 0f))
            return
        }
        image.setScaleType(ImageView.ScaleType.CENTER_CROP)
        image.setImageDrawable(
            if (banner == null || banner.getConstantState() == null)
                banner
            else
                banner.getConstantState()!!.newDrawable(getResources())
        )
    }

    // Layer and vector banners need the same 5:3 contour as bitmap banners.
    // Match CENTER_CROP without stretching the wordmark or changing the app's drawable.
    private fun bannerBitmap(banner: Drawable?, w: Int, h: Int): Bitmap? {
        if (banner is BitmapDrawable) return (banner as BitmapDrawable).getBitmap()
        if (banner == null || banner.getConstantState() == null) return null
        val copy = banner.getConstantState()!!.newDrawable(getResources()).mutate()
        var iw = copy.getIntrinsicWidth()
        var ih = copy.getIntrinsicHeight()
        if (iw <= 0 || ih <= 0) {
            iw = w
            ih = h
        }
        val size = TvGrid.bannerSize(iw, ih, w, h)
        val dw = (size.ushr(32)).toInt()
        val dh = size.toInt()
        val x = (w - dw) / 2
        val y = (h - dh) / 2
        copy.setBounds(x, y, x + dw, y + dh)
        val bitmap = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        canvas.setDrawFilter(
            android.graphics.PaintFlagsDrawFilter(
                0,
                Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG
            )
        )
        try {
            copy.draw(canvas)
            return bitmap
        } catch (unsupported: IllegalArgumentException) {
            // A layered drawable can reference hardware-only bitmaps.
            return null
        } catch (unsupported: IllegalStateException) {
            return null
        }
    }

    // Stills are shared with search and recent apps. The larger, raised versions
    // are only needed as focus moves through this part of the grid.
    fun addDockArtwork(tile: AppTile, a: AppEntry, width: Int, height: Int) {
        val w = Math.min(480, Math.round(width * TvGrid.APP_FOCUS))
        val h = Math.round(w * 0.6f)
        if (a.dockArt == null || a.dockArt!!.getWidth() != w) {
            var source: Bitmap? = null
            if (a.plate == null) {
                val flat = a.banner(getResources())
                source = bannerBitmap(flat, w, h)
                if (source == null || (Build.VERSION.SDK_INT >= 26 && source.getConfig() == Bitmap.Config.HARDWARE)) {
                    bindAppArtwork(tile, a, height, source)
                    return
                }
                if (a.customArtwork == null && flat is BitmapDrawable) TvArtwork.splitFlatBanner(a, source, w, h)
            }
            val art = dockLifts.face(source, a.plate, w, h)
            if (a.symbol != null) {
                a.symbol!!.drawOnCard(Canvas(art), Paint(Paint.FILTER_BITMAP_FLAG))
            }
            a.dockArt = art
        }
        tile.setClipToOutline(false)
        tile.setBackground(null)
        tile.setWillNotDraw(false)
        tile.still = a.dockArt
        tile.plate = if (a.symbol == null) null else a.plate
        tile.sheen = reflectionFor(height)
        tile.lifts = dockLifts
        tile.prepareShadow(a.dockArt!!)
        tile.prepareDepth(a.symbol)
    }

    fun addAppArtwork(tile: FrameLayout, a: AppEntry, cardH: Int) {
        val h = Math.min(288, Math.round(cardH * TvGrid.APP_FOCUS))
        bindAppArtwork(tile, a, cardH, bannerBitmap(a.banner(getResources()), Math.round(h / 0.6f), h))
    }

    private fun bindAppArtwork(tile: FrameLayout, a: AppEntry, cardH: Int, bitmap: Bitmap?) {
        if (bitmap != null) {
            val art = BannerArt(bitmap, cardH * Ui.CARD_RADIUS)
            if (tile is AppTile && (Build.VERSION.SDK_INT < 26 || bitmap.getConfig() != Bitmap.Config.HARDWARE))
                (tile as AppTile).accent = AppTile.bannerAccent(bitmap)
            tile.setClipToOutline(false)
            if (bitmap.hasAlpha()) {
                val image = View(this)
                image.setBackground(art)
                tile.addView(image, match())
            } else {
                tile.setBackground(art)
            }
            return
        }
        val iv = ImageView(this)
        if (a.hasBanner()) {
            bindBanner(iv, a.banner(getResources()))
            tile.addView(iv, match())
        } else {
            iv.setScaleType(ImageView.ScaleType.FIT_CENTER)
            iv.setImageDrawable(a.icon)
            val s = cardH * 55 / 100
            tile.addView(iv, FrameLayout.LayoutParams(s, s, Gravity.CENTER))
        }
    }

    fun makeCell(a: AppEntry, index: Int, inDock: Boolean, cardW: Int, cardH: Int, cardRadius: Float, cellLabelH: Int): View {
        val cell = LinearLayout(this)
        cell.setOrientation(LinearLayout.VERTICAL)
        cell.setClipChildren(false)

        val tile = AppTile(this)
        appSignals.bind(tile, a)
        tile.setFocusable(true)
        tile.setClickable(true)
        tile.setLongClickable(true)
        val bg = GradientDrawable()
        bg.setCornerRadius(cardRadius)
        bg.setColor(if (a.hasBanner()) -0xe3e3e2 else a.color)
        tile.setBackground(bg)
        tile.setOutlineProvider(roundedOutline(floatArrayOf(cardRadius)))
        tile.setClipToOutline(true)

        tile.setContentDescription(a.label)
        if (a.symbol != null)
            addDockArtwork(tile, a, cardW, cardH)
        else {
            addAppArtwork(tile, a, cardH)
            tile.prepareDepth(null)
        }
        val sheen = appHighlight(tile, cardH)

        val label = Ui.tileCaption(this, true)
        label.setAlpha(0f)
        label.setShadowLayer(dp(5f).toFloat(), 0f, dp(1f).toFloat(), -0x67000000)
        label.setText(a.label)

        cell.addView(tile, LinearLayout.LayoutParams(cardW, cardH))
        if (!inDock) cell.addView(label, LinearLayout.LayoutParams(cardW, cellLabelH))

        tile.setOnFocusChangeListener({ v, has ->
            if (!has && menuLayer != null && menuReturnFocus === v) return@setOnFocusChangeListener
            if (inDock && dockRow != null) {
                dockRow!!.follow(
                    has && index == 0,
                    has && index == Math.min(COLS, shown.size) - 1,
                    TvGrid.dockExtension(cardW, cardH, dockInset, dockPadV)
                )
            }
            if (has) {
                cell.setTranslationZ(dp(10f).toFloat())
                if (moveIndex >= 0) {
                    // Rebuilt while moving: appear already lifted, or every step would "pop".
                    v.setScaleX(TvGrid.APP_FOCUS)
                    v.setScaleY(TvGrid.APP_FOCUS)
                    label.setAlpha(1f)
                    label.setTranslationY(TvGrid.focusExtra(cardH))
                } else {
                    val cols = Math.max(1, currentDockCols)
                    tile.leanFrom(index % cols - focusedIndex % cols, index / cols - focusedIndex / cols)
                    animateAppFocus(v, true)
                    label.animate().alpha(1f).translationY(TvGrid.focusExtra(cardH))
                        .setInterpolator(EASE).setDuration(APP_FOCUS_MS.toLong()).start()
                }
                tile.setForeground(sheen)
                onTileFocused(index)
            } else {
                cell.setTranslationZ(0f)
                animateAppFocus(v, false)
                label.animate().alpha(0f).setInterpolator(FOCUS_CURVE).setDuration(APP_SETTLE_MS.toLong()).start()
                tile.setForeground(null)
            }
        })
        tile.setCameraDistance(9000 * unit)
        tile.setOnClickListener({ v ->
            if (moveIndex >= 0) return@setOnClickListener
            if (FOLDER_KEY == a.key) {
                enterFolder()
            } else {
                launchAnimated(v, a)
            }
        })
        tile.setOnLongClickListener({ v ->
            if (moveIndex < 0 && FOLDER_KEY != a.key) showOptions(index)
            true
        })
        tiles.add(tile)
        return cell
    }

    fun setWallpaper(style: String?) {
        var wp: Bitmap? = null
        if (wallPrefetch != null && style == wallPrefetchStyle) {
            try {
                wp = wallPrefetch!!.get()
            } catch (ignored: Exception) {
                // generate below
            }
        }
        wallPrefetch = null
        if (wp == null) wp = makeWallpaper(style)
        val oldWp = if (wallView!!.getDrawable() is BitmapDrawable)
            (wallView!!.getDrawable() as BitmapDrawable).getBitmap()
        else
            null
        wallView!!.setImageBitmap(wp)
        if (oldWp != null && oldWp != wp && !oldWp.isRecycled()) oldWp.recycle()
        val oldBlur = wallBlur
        wallBlur = Ui.glassBackdrop(wp, 192, 108)
        if (!heroShown || heroBlur == null) setGlassBg(wallBlur)
        if (oldBlur != null && oldBlur != wallBlur && !oldBlur.isRecycled()) oldBlur.recycle()
        invalidateGlass()
    }

    fun invalidateGlass() {
        if (dockRow != null) dockRow!!.invalidate()
        if (clockBox != null) clockBox!!.invalidate()
        if (timeChipView != null) timeChipView!!.invalidate()
        if (classicWeatherBtn != null) classicWeatherBtn!!.invalidate()
        if (refreshButton != null) refreshButton!!.invalidate()
        if (searchButton != null) searchButton!!.invalidate()
        if (ccButton != null) ccButton!!.invalidate()
        if (weatherCard != null) weatherCard!!.invalidate()
        if (sceneHome != null) sceneHome!!.invalidateSceneGlass()
        invalidatePanelGlass()
    }

    private fun invalidatePanelGlass() {
        if (menuLayer != null && menuLayer!!.getChildCount() > 0) menuLayer!!.getChildAt(menuLayer!!.getChildCount() - 1).invalidate()
        // The glass of an open overlay samples the wallpaper: it has to be redrawn when the
        // wallpaper changes, not only when the focus moves.
        if (pickerLayer != null) {
            refreshPanelBackdrop()
            pickerLayer!!.invalidate()
            if (pickerCells != null) {
                for (c in pickerCells!!) {
                    if (c is WeatherView) c.invalidateArtwork() else c.invalidate()
                }
            }
        }
    }

    /**
     * The blurred wallpaper the glass samples changed: redraw the glass and take the blurred
     * backdrop of an open overlay again, so it follows the new wallpaper instead of staying
     * frozen on the one from the moment it opened.
     */
    fun setGlassBg(b: Bitmap?) {
        blendedGlass = null
        glassBg = b
        invalidateGlass()
        refreshBackdrop()
    }

    fun updateSceneGlass(next: Bitmap, progress: Float) {
        if (progress >= 1f || glassBg == null || glassBg!!.isRecycled()) {
            setGlassBg(next)
            return
        }
        // Composite the 192x108 texture only. Keep the panel attached, and
        // leave the search snapshot and app grid alone until the final frame.
        if (blendedGlass == null) blendedGlass = GlassBlend()
        blendedGlass!!.draw(glassBg, next, progress)
        if (sceneHome != null) {
            sceneHome!!.dockSurface!!.invalidate()
            sceneHome!!.moonBtn!!.invalidate()
            sceneHome!!.weatherBtn!!.invalidate()
        }
        invalidatePanelGlass()
    }

    // Keep the drawing state for one transition only. setGlassBg drops the
    // entire blend, including the Canvas reference to its destination bitmap.
    class GlassBlend {
        private val paint: Paint = Paint(Paint.FILTER_BITMAP_FLAG)
        private val bounds: Rect = Rect()
        private var canvas: Canvas? = null
        var buffer: Bitmap? = null

        fun draw(from: Bitmap?, to: Bitmap, progress: Float): Bitmap? {
            val w = from!!.getWidth()
            val h = from.getHeight()
            if (buffer == null || buffer!!.getWidth() != w || buffer!!.getHeight() != h) {
                buffer = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
                canvas = Canvas(buffer!!)
                bounds.set(0, 0, w, h)
            }
            // Always start from the original photo, never the previous blend.
            buffer!!.eraseColor(Color.TRANSPARENT)
            canvas!!.drawBitmap(from, null, bounds, null)
            paint.setAlpha(Math.round(255 * progress))
            canvas!!.drawBitmap(to, null, bounds, paint)
            return buffer
        }
    }

    fun makeWallpaper(style: String?): Bitmap? {
        if (FOLDER_SHUFFLE_WALL_KEY == style) {
            val folderBmp = CustomMedia.getNextShuffledFolderBitmap(this, CustomMedia.SCOPE_CLASSIC, 1920, 1080, true)
            if (folderBmp != null && !folderBmp.isRecycled()) {
                return bakeShade(folderBmp)
            }
        }
        if (CUSTOM_WALL_KEY == style) {
            val custom = CustomMedia.classicForShading(this)
            if (custom != null && !custom.isRecycled()) {
                return bakeShade(custom)
            }
        }
        if (style != null && style.startsWith("photo:")) {
            val ph = Scenes.loadAssetBitmap(this, "backgrounds/" + style.substring(6), 1280, 720, true)
            if (ph != null) return bakeShade(ph)
        }
        return bakeShade(makeWallpaperBase(if (style != null) style else "aurora"))
    }

    fun startWallpaperDrift() {
        val dx = ObjectAnimator.ofFloat<View>(wallView, View.TRANSLATION_X, -dp(60f).toFloat(), dp(60f).toFloat())
        dx.setDuration(38000)
        val dy = ObjectAnimator.ofFloat<View>(wallView, View.TRANSLATION_Y, dp(30f).toFloat(), -dp(30f).toFloat())
        dy.setDuration(29000)
        for (an in arrayOf<ObjectAnimator>(dx, dy)) {
            an.setRepeatCount(ValueAnimator.INFINITE)
            an.setRepeatMode(ValueAnimator.REVERSE)
            an.setInterpolator(PathInterpolator(0.45f, 0f, 0.55f, 1f))
            an.start()
        }
    }

    /** Round profile avatar: indigo-to-pink gradient with a person glyph. */
    fun avatarBitmap(size: Int): Bitmap {
        val b = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
        val c = Canvas(b)
        val p = Paint(Paint.ANTI_ALIAS_FLAG)
        p.setShader(LinearGradient(0f, 0f, 0f, size.toFloat(), -0x575750, -0x7c7c77, Shader.TileMode.CLAMP))
        val r = size / 2f
        c.drawCircle(r, r, r, p)
        p.setShader(null)
        p.setColor(-0xd000001)
        c.drawCircle(r, size * 0.40f, size * 0.17f, p)
        c.save()
        val clip = android.graphics.Path()
        clip.addCircle(r, r, r, android.graphics.Path.Direction.CW)
        c.clipPath(clip)
        c.drawOval(size * 0.20f, size * 0.64f, size * 0.80f, size * 1.10f, p)
        c.restore()
        return b
    }

    /**
     * tvOS-style card: soft vertical gradient with a top sheen and the app's glyph centred.
     * Settings gets the silver card with a drawn gear, like tvOS.
     */
    fun tvosCard(e: AppEntry): Bitmap {
        val w = 360
        val h = 216
        val b = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val c = Canvas(b)
        val p = Paint(Paint.ANTI_ALIAS_FLAG or Paint.DITHER_FLAG)
        val settings = TV_SETTINGS == e.pkg
        val playStore = "com.android.vending" == e.pkg
        val spotify = "com.spotify.tv.android" == e.pkg || "com.spotify.music" == e.pkg
        val top: Int
        val bottom: Int
        if (settings) { // tvOS Settings: silver
            top = -0x4c4b49
            bottom = -0x9e9d9b
        } else if (playStore) {
            top = -0xed3f01
            bottom = -0xff9811
        } else if (spotify) { // Spotify: inverted dark background + green logo
            top = -0xe1e1de
            bottom = -0xededec
        } else { // vivid gradient in the app's own hue
            val hsv = FloatArray(3)
            Color.colorToHSV(e.color, hsv)
            val sat = if (hsv[1] < 0.15f) 0.12f else 0.7f // greys stay neutral
            top = Color.HSVToColor(floatArrayOf(hsv[0], sat * 0.85f, 0.92f))
            bottom = Color.HSVToColor(floatArrayOf((hsv[0] + 8f) % 360f, Math.min(1f, sat * 1.15f), if (sat < 0.2f) 0.42f else 0.68f))
        }
        p.setShader(LinearGradient(0f, 0f, 0f, h.toFloat(), top, bottom, Shader.TileMode.CLAMP))
        c.drawRect(0f, 0f, w.toFloat(), h.toFloat(), p)
        p.setShader(null)

        if (settings || playStore) {
            val name = if (settings) "gear" else "store"
            val edge = Math.round(h * (if (settings) 0.84f else 0.68f))
            val x = (w - edge) / 2f
            val y = (h - edge) / 2f
            // SceneHome exposes Settings through the panel, never as a
            // focusable tile. Search and recents only use its flat banner.
            val layered = !settings || Scenes.LOOK_SCENES != activeLook
            if (layered) e.plate = DockLayer(b.copy(Bitmap.Config.ARGB_8888, false))
            val icon = e.newSymbol(w, h, RectF(x, y, x + edge, y + edge.toFloat() + 3f))
            icon.drawBitmap(Glyphs.get(name, edge, if (settings) 0x40373439 else 0x44205493)!!, x, y + 3, p)
            icon.drawBitmap(Glyphs.get(name, edge, if (settings) -0x90906 else Color.WHITE)!!, x, y, p)
            c.drawBitmap(e.symbol!!.pixels.bitmap()!!, 0f, 0f, p)
            if (!layered) {
                e.symbol!!.pixels.bitmap()!!.recycle()
                e.symbol = null
            }
            return b
        }
        if (spotify) {
            val spLogo = Scenes.loadAssetBitmap(this, "app-logos/com.spotify.tv.android.png", 192, 192)
            if (spLogo != null) {
                val sz = (h * 0.54f).toInt()
                val left = (w - sz) / 2f
                val topY = (h - sz) / 2f
                val bounds = RectF(left, topY, left + sz, topY + sz)
                e.plate = DockLayer(b.copy(Bitmap.Config.ARGB_8888, false))
                val icon = e.newSymbol(w, h, bounds)
                val oval = android.graphics.Path()
                oval.addOval(bounds, android.graphics.Path.Direction.CW)
                icon.clipPath(oval)
                icon.drawBitmap(
                    spLogo,
                    null,
                    bounds,
                    Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
                )
                c.drawBitmap(e.symbol!!.pixels.bitmap()!!, 0f, 0f, p)
                spLogo.recycle()
                return b
            }
        }
        val glyph = whiteGlyph(e, (h * 0.5f).toInt())
        if (glyph != null) {
            // Soft drop shadow under the glyph, like tvOS system icons.
            val sp = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
            sp.setColorFilter(android.graphics.PorterDuffColorFilter(0x38000000, android.graphics.PorterDuff.Mode.SRC_IN))
            sp.setMaskFilter(android.graphics.BlurMaskFilter(h * 0.025f, android.graphics.BlurMaskFilter.Blur.NORMAL))
            val x = (w - glyph.getWidth()) / 2f
            val y = (h - glyph.getHeight()) / 2f
            val shadow = glyph.extractAlpha()
            c.drawBitmap(shadow, x, y + h * 0.015f, sp)
            shadow.recycle()
            c.drawBitmap(glyph, x, y, Paint(Paint.FILTER_BITMAP_FLAG))
            glyph.recycle()
        } else if (e.icon != null) {
            val sz = (h * 0.46f).toInt()
            val old = e.icon!!.copyBounds()
            e.icon!!.setBounds((w - sz) / 2, (h - sz) / 2, (w + sz) / 2, (h + sz) / 2)
            e.icon!!.draw(c)
            e.icon!!.setBounds(old)
        }
        return b
    }

    /**
     * The app's glyph as a flat white shape (tvOS system-icon style): uses the adaptive icon's
     * foreground layer when there is one. Returns null for full-bleed artwork that can't be
     * reduced to a glyph, so it is shown as-is instead of becoming a white blob.
     */
    fun whiteGlyph(e: AppEntry, size: Int): Bitmap? {
        if (e.icon == null) return null
        var d = e.icon
        var zoom = 1f
        if (Build.VERSION.SDK_INT >= 26 && d is android.graphics.drawable.AdaptiveIconDrawable) {
            val fg = d.foreground
            if (fg != null) {
                d = fg
                zoom = 1.5f // adaptive foregrounds keep the glyph in the centre 2/3
            }
        }
        val big = Math.round(size * zoom)
        val full = Bitmap.createBitmap(big, big, Bitmap.Config.ARGB_8888)
        val old = d!!.copyBounds()
        d.setBounds(0, 0, big, big)
        d.draw(Canvas(full))
        d.setBounds(old)
        val inset = (big - size) / 2
        try {
            return whiteCenter(full, inset, size)
        } finally
        {
            full.recycle()
        }
    }

    fun hasDock(): Boolean {
        return !folderMode
    }

    fun dockGapBelow(): Int {
        return dp(TvGrid.HOME_GAP.toFloat())
    }

    fun statusGlass(height: Int): LiquidGlass {
        val glass = LiquidGlass(
            height / 2f,
            0x5914161C,
            glassSource,
            screenW,
            screenH,
            unit
        ).adaptive().darker(0x42)
        glass.lens = dp(5f).toFloat()
        glass.rimStrength = 0.48f
        return glass
    }

    /** Frosted glass dock (tvOS): lush rounded corner radius, translucent fill, sheen and rim. */
    fun dockBackground(height: Int): LiquidGlass {
        val g = LiquidGlass(TvGrid.trayRadius(height), 0x381F2124, glassSource, screenW, screenH, unit)
        g.refract()
        g.lens = dp(5f).toFloat()
        g.rimStrength = 0.48f
        return g
    }

    /** Fine monochrome noise, tiled over glass to give it a frosted texture. */
    fun grain(): Bitmap? {
        if (grainBitmap != null) return grainBitmap
        val n = 96
        val px = IntArray(n * n)
        val rnd = java.util.Random(7)
        for (i in px.indices) {
            val a = rnd.nextInt(14)
            px[i] = if (rnd.nextBoolean()) Color.argb(a, 255, 255, 255) else Color.argb(a, 0, 0, 0)
        }
        grainBitmap = Bitmap.createBitmap(px, n, n, Bitmap.Config.ARGB_8888)
        return grainBitmap
    }

    /**
     * Liquid Glass (iOS/tvOS 26), drawn from what is actually behind the surface: a blurred,
     * colour-boosted copy of the backdrop aligned to the surface's screen position; a band along
     * the edges that magnifies it (lensing, like thick glass); a light tint; and a specular rim
     * that is bright top-left and softer bottom-right. No grain.
     */
    class LiquidGlass(val r: Float, val baseTint: Int, val backdrop: Backdrop, val screenW: Int, val screenH: Int, val density: Float) : Drawable() {
        var lens: Float = 0.toFloat()
        private var surface: android.graphics.Path? = null
        private var rimPath: android.graphics.Path? = null
        private var lensPath: android.graphics.Path? = null
        private var innerPath: android.graphics.Path? = null
        private var inner: Paint? = null
        private var innerShader: android.graphics.BitmapShader? = null
        private var panel: Boolean = false
        private var menu: Boolean = false

        @JvmField var rimStrength: Float = 1f

        // Every layer is a single rounded-rect draw (shader-filled), which the GPU does cheaply;
        // there is no clipping and no off-screen/software rendering at draw time.
        val body: Paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
        val lens1: Paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
        val fill: Paint = Paint(Paint.ANTI_ALIAS_FLAG)
        val glow: Paint = Paint(Paint.ANTI_ALIAS_FLAG)
        val rim: Paint = Paint(Paint.ANTI_ALIAS_FLAG)
        val box: android.graphics.RectF = android.graphics.RectF()
        val tmp: android.graphics.RectF = android.graphics.RectF()
        val m: android.graphics.Matrix = android.graphics.Matrix()
        val loc: IntArray = IntArray(2)
        private var anchoredY: Int = Integer.MIN_VALUE
        var shaderFor: Bitmap? = null
        var shaderGeneration: Int = 0
        private var shader1: android.graphics.BitmapShader? = null
        private var edge: GlassLens? = null
        private var refracted = false
        fun refract() {
            if (NativeCore.READY) edge = GlassLens()
        }
        var shader2: android.graphics.BitmapShader? = null

        @JvmField var lit: Boolean = false
        var adaptive: Boolean = false
        var adaptiveTint: Int = 0
        var minBlack: Int = 0
        var lumX: Int = Integer.MIN_VALUE
        var lumY: Int = 0
        private var reflection: Int = 0xFFFFFF
        private var rimDirty: Boolean = true
        var matLocX: Int = Integer.MIN_VALUE
        var matLocY: Int = Integer.MIN_VALUE
        var matBoxW: Float = -1f
        var matBoxH: Float = -1f
        override fun getOpacity(): Int {
            return android.graphics.PixelFormat.TRANSLUCENT
        }
        fun interface Backdrop {
            fun get(): Bitmap?
        }

        fun anchorY(y: Int) {
            if (anchoredY == y) return
            anchoredY = y
            invalidateSelf()
        }

        init {
            fill.setColor(baseTint)
            lens1.setStyle(Paint.Style.STROKE)
            lens1.setAlpha(150)
            rim.setStyle(Paint.Style.STROKE)
            rim.setStrokeWidth(1.1f * density)
        }

        fun panelMaterial(): LiquidGlass {
            panel = true
            // A narrow highlight at the edge, with a gentler change in
            // magnification just inside it. Both use the same small texture.
            inner = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
            inner!!.setStyle(Paint.Style.STROKE)
            inner!!.setAlpha(138)
            lens1.setAlpha(226)
            applyTint()
            rim.setStrokeWidth(Math.max(1f, 0.78f * density))
            return adaptive().darker(0x49)
        }

        fun menuMaterial(): LiquidGlass {
            menu = true
            return panelMaterial()
        }

        /** Never lighter than this much black: for text-heavy tiles (Control Center). */
        fun darker(alpha: Int): LiquidGlass {
            minBlack = alpha
            return this
        }

        /**
         * Glass for small controls (Liquid Glass "regular"): the tint follows the
         * brightness behind it \u2014 darker over bright artwork so white text stays legible, a light
         * frost over dark artwork so the control stays visible.
         */
        fun adaptive(): LiquidGlass {
            adaptive = true
            return this
        }

        fun setLit(lit: Boolean) {
            this.lit = lit
            applyTint()
            invalidateSelf()
        }

        /**
         * The tint of the surface. A lit (focused) control keeps the glass material: over dark
         * artwork it gets a brighter frost, over bright artwork a touch more shade, so the text
         * on it stays readable in both cases.
         */
        private fun applyTint() {
            val t = if (adaptive && adaptiveTint != 0) adaptiveTint else baseTint
            if (!lit) {
                fill.setColor(if (panel && adaptiveTint == 0) -0x5de2e1df else t)
                return
            }
            if (minBlack > 0) {
                // Control Center uses dark lettering on a luminous, translucent lens.
                fill.setColor(-0x14000001)
            } else if ((t and 0xFFFFFF) == 0) {
                fill.setColor(Math.max(t.ushr(24), 0x0D) shl 24)
            } else {
                fill.setColor(0x66FFFFFF)
            }
        }

        /** The rim catches more light on a focused control. */
        fun setRimStrength(s: Float) {
            if (Math.abs(s - rimStrength) < 0.01f) return
            rimStrength = s
            rimDirty = true
            invalidateSelf()
        }

        private fun adaptiveColor(b: Bitmap?): Int {
            val sx = b!!.getWidth() / screenW.toFloat()
            val sy = b.getHeight() / screenH.toFloat()
            val x0 = Math.max(0, ((loc[0] + box.left) * sx).toInt())
            val y0 = Math.max(0, ((loc[1] + box.top) * sy).toInt())
            val x1 = Math.min(b.getWidth() - 1, ((loc[0] + box.right) * sx).toInt())
            val y1 = Math.min(b.getHeight() - 1, ((loc[1] + box.bottom) * sy).toInt())
            if (x1 < x0 || y1 < y0) {
                // Off-screen cells used a fixed luminance of 0.3, with no new reflection.
                return DisplayRules.offscreen(panel, menu, minBlack)
            }
            val colors = sampleGlass(b, x0, y0, x1, y1, panel, menu, minBlack)
            val rgb = (colors.ushr(32)).toInt()
            if (panel && reflection != rgb) {
                reflection = rgb
                rimDirty = true
            }
            return colors.toInt()
        }

        fun rimA(a: Int): Int {
            return (Math.min(255, Math.round(a * rimStrength)) shl 24) or (if (lit) 0xFFFFFF else reflection)
        }

        protected override fun onBoundsChange(b: Rect) {
            box.set(b)
            matBoxW = -1f
            val h = box.height()
            if (h <= 0 || box.width() <= 0) return
            glow.setShader(
                if (panel)
                    LinearGradient(
                        box.left,
                        box.top,
                        box.left + h * 0.14f,
                        box.bottom,
                        PANEL_GLOW,
                        GLOW_STOPS,
                        Shader.TileMode.CLAMP
                    )
                else
                    LinearGradient(
                        0f,
                        box.top,
                        0f,
                        box.top + h * 0.5f,
                        0x1FFFFFFF,
                        0x00FFFFFF,
                        Shader.TileMode.CLAMP
                    )
            )
            rimDirty = true
            val l = Math.min(lens, Math.min(box.width(), box.height()) / 3f)
            lens1.setStrokeWidth(l)
            surface = Ui.surfacePath(box, r, 0f)
            rimPath = Ui.surfacePath(box, r, rim.getStrokeWidth() / 2f)
            lensPath = Ui.surfacePath(box, r, l / 2f)
            if (inner != null) {
                inner!!.setStrokeWidth(l)
                innerPath = Ui.surfacePath(box, r, l * 1.5f)
            }
        }

        /** The rim gradient, rebuilt when the rim strength changes (focus). */
        private fun buildRim() {
            if (box.isEmpty()) return
            if (panel) {
                rim.setShader(
                    LinearGradient(
                        box.left,
                        box.top,
                        box.right,
                        box.bottom,
                        intArrayOf(rimA(238), rimA(107), rimA(24), rimA(57), rimA(26), rimA(176)),
                        PANEL_STOPS,
                        Shader.TileMode.CLAMP
                    )
                )
                return
            }
            rim.setShader(
                LinearGradient(
                    box.left,
                    box.top,
                    box.right,
                    box.bottom,
                    intArrayOf(rimA(0xD9), rimA(0x40), rimA(0x14), rimA(0x26), rimA(0x8C)),
                    RIM_STOPS,
                    Shader.TileMode.CLAMP
                )
            )
        }

        /** Maps the full-screen backdrop onto this surface's on-screen spot, optionally magnified. */
        fun place(sh: android.graphics.BitmapShader?, b: Bitmap?, zoom: Float) {
            m.reset()
            m.setScale(screenW / b!!.getWidth().toFloat(), screenH / b.getHeight().toFloat())
            m.postTranslate(box.left - loc[0], box.top - loc[1])
            if (zoom != 1f) m.postScale(zoom, zoom, box.centerX(), box.centerY())
            sh!!.setLocalMatrix(m)
        }

        public override fun draw(c: Canvas) {
            val cb = getCallback()
            if (cb is View && !(panel && PanelMotion.glassOrigin(cb as View, loc)))
                (cb as View).getLocationOnScreen(loc)
            if (anchoredY != Integer.MIN_VALUE) {
                loc[0] = (screenW - getBounds().width()) / 2
                loc[1] = anchoredY
            }
            drawAt(c, loc[0], loc[1])
        }

        /** A custom-drawn panel can sample each pane at its resting screen position. */
        fun drawAt(c: Canvas, left: Int, top: Int) {
            loc[0] = left
            loc[1] = top
            val b = backdrop.get()
            if (b != null && !b.isRecycled()) {
                val generation = b.getGenerationId()
                val changed = b != shaderFor || generation != shaderGeneration
                if (changed) {
                    shaderFor = b
                    shaderGeneration = generation
                }
                if ((
                    adaptive && (
                        (
                            changed || lumX == Integer.MIN_VALUE ||
                                Math.abs(loc[0] - lumX) > 32 || Math.abs(loc[1] - lumY) > 32
                            )
                        )
                    )
                ) {
                    lumX = loc[0]
                    lumY = loc[1]
                    val t = adaptiveColor(b)
                    if (t != adaptiveTint) {
                        adaptiveTint = t
                        applyTint()
                    }
                }
                if ((
                    changed || loc[0] != matLocX || loc[1] != matLocY ||
                        box.width() != matBoxW || box.height() != matBoxH
                    )
                ) {
                    matLocX = loc[0]
                    matLocY = loc[1]
                    matBoxW = box.width()
                    matBoxH = box.height()
                    val warped = edge?.shader(b, screenW, screenH, loc[0], loc[1], bounds, r, lens, density, m)
                    if (warped != null) {
                        body.shader = warped
                        if (!refracted) {
                            shader1 = null
                            shader2 = null
                            innerShader = null
                            lens1.shader = null
                            inner?.shader = null
                        }
                    } else {
                        if (changed || shader1 == null) {
                            shader1 = android.graphics.BitmapShader(b, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP)
                            body.shader = shader1
                            if ((!adaptive || panel) && lens > 0) {
                                shader2 = android.graphics.BitmapShader(b, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP)
                                lens1.shader = shader2
                                if (inner != null) {
                                    innerShader = android.graphics.BitmapShader(b, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP)
                                    inner!!.shader = innerShader
                                }
                            }
                        }
                        place(shader1, b, 1f)
                        if (shader2 != null) place(shader2, b, if (panel) 1.40f else 1.04f)
                        if (innerShader != null) place(innerShader, b, 1.13f)
                    }
                    refracted = warped != null
                }
                if (surface == null)
                    c.drawRoundRect(box, r, r, body)
                else
                    c.drawPath(surface!!, body)
                if ((!adaptive || panel) && lens > 0 && shader2 != null) {
                    val w1 = lens1.getStrokeWidth()
                    if (inner != null && innerShader != null) {
                        val inset = 1.5f * w1
                        if (innerPath != null)
                            c.drawPath(innerPath!!, inner!!)
                        else
                            c.drawRoundRect(
                                box.left + inset,
                                box.top + inset,
                                box.right - inset,
                                box.bottom - inset,
                                r - inset,
                                r - inset,
                                inner!!
                            )
                    }
                    tmp.set(box.left + w1 / 2, box.top + w1 / 2, box.right - w1 / 2, box.bottom - w1 / 2)
                    if (lensPath == null)
                        c.drawRoundRect(tmp, r - w1 / 2, r - w1 / 2, lens1)
                    else
                        c.drawPath(lensPath!!, lens1)
                }
            } else if (shaderFor != null) {
                body.setShader(null)
                lens1.setShader(null)
                if (inner != null) inner!!.setShader(null)
                innerShader = null
                shader2 = null
                shader1 = null
                refracted = false
                shaderFor = null
            }
            // Bounds, focus and reflection can all change before one draw.
            if (rimDirty && !box.isEmpty()) {
                buildRim()
                rimDirty = false
            }
            if (surface == null) {
                c.drawRoundRect(box, r, r, fill)
                c.drawRoundRect(box, r, r, glow)
            } else {
                c.drawPath(surface!!, fill)
                c.drawPath(surface!!, glow)
            }
            val `in` = rim.getStrokeWidth() / 2f
            if (rimPath != null)
                c.drawPath(rimPath!!, rim)
            else
                c.drawRoundRect(box.left + `in`, box.top + `in`, box.right - `in`, box.bottom - `in`, r - `in`, r - `in`, rim)
        }

        public override fun setAlpha(a: Int) {}
        public override fun setColorFilter(cf: android.graphics.ColorFilter?) {}

        companion object {
            private val PANEL_GLOW: IntArray = intArrayOf(0x1DFFFFFF, 0x05FFFFFF, 0x00FFFFFF, 0x10060710, 0x09FFFFFF)
            private val GLOW_STOPS: FloatArray = floatArrayOf(0f, 0.17f, 0.42f, 0.88f, 1f)
            private val PANEL_STOPS: FloatArray = floatArrayOf(0f, 0.13f, 0.35f, 0.59f, 0.75f, 1f)
            private val RIM_STOPS: FloatArray = floatArrayOf(0f, 0.22f, 0.5f, 0.78f, 1f)

            // Shared only by UI-thread drawing. Android supplies converted sRGB samples
            // without locking or changing the generation of the shared wallpaper.
            private val samples: IntArray = IntArray(16)

            fun sampleGlass(
                b: Bitmap?,
                x0: Int,
                y0: Int,
                x1: Int,
                y1: Int,
                panel: Boolean,
                menu: Boolean,
                minBlack: Int
            ): Long {
                for (j in 0..3) {
                    val py = y0 + (y1 - y0) * j / 3
                    for (i in 0..3)
                        samples[j * 4 + i] = b!!.getPixel(x0 + (x1 - x0) * i / 3, py)
                }
                return DisplayRules.glass(samples, panel, menu, minBlack)
            }
        }
    }

    /**
     * Frosted Liquid Glass surface: tinted luminosity lift, fine frost grain, a soft inner glow
     * at the top, gentle shade at the bottom, and a rim that catches light on the top edge and
     * fades down the sides (no uniform outline).
     */
    class FrostedGlass(val r: Float, val tint: Int, grain: Bitmap, val density: Float) : Drawable() {
        val fill: Paint = Paint(Paint.ANTI_ALIAS_FLAG)
        val grainPaint: Paint = Paint(Paint.ANTI_ALIAS_FLAG)
        val glow: Paint = Paint(Paint.ANTI_ALIAS_FLAG)
        val shade: Paint = Paint(Paint.ANTI_ALIAS_FLAG)
        val rim: Paint = Paint(Paint.ANTI_ALIAS_FLAG)
        val box: android.graphics.RectF = android.graphics.RectF()
        val clip: android.graphics.Path = android.graphics.Path()

        /** 1 = full light-catching rim (dock); lower for small controls like the capsule. */
        @JvmField var rimStrength: Float = 1f
        override fun getOpacity(): Int {
            return android.graphics.PixelFormat.TRANSLUCENT
        }

        init {
            fill.setColor(tint)
            grainPaint.setShader(android.graphics.BitmapShader(grain, Shader.TileMode.REPEAT, Shader.TileMode.REPEAT))
            rim.setStyle(Paint.Style.STROKE)
            rim.setStrokeWidth(1.2f * density)
        }

        protected override fun onBoundsChange(b: Rect) {
            box.set(b)
            clip.reset()
            clip.addRoundRect(box, r, r, android.graphics.Path.Direction.CW)
            val h = box.height()
            glow.setShader(
                LinearGradient(
                    0f,
                    box.top,
                    0f,
                    box.top + h * 0.45f,
                    0x24FFFFFF,
                    0x00FFFFFF,
                    Shader.TileMode.CLAMP
                )
            )
            shade.setShader(
                LinearGradient(
                    0f,
                    box.bottom - h * 0.4f,
                    0f,
                    box.bottom,
                    0x00000000,
                    0x1F000000,
                    Shader.TileMode.CLAMP
                )
            )
            rim.setShader(
                LinearGradient(
                    0f,
                    box.top,
                    0f,
                    box.bottom,
                    intArrayOf(rimA(0x8C), rimA(0x26), rimA(0x0D), rimA(0x1F)),
                    floatArrayOf(0f, 0.25f, 0.75f, 1f),
                    Shader.TileMode.CLAMP
                )
            )
        }

        fun rimA(a: Int): Int {
            return (Math.min(255, Math.round(a * rimStrength)) shl 24) or 0xFFFFFF
        }

        public override fun draw(c: Canvas) {
            c.save()
            c.clipPath(clip)
            c.drawRect(box, fill)
            c.drawRect(box, grainPaint)
            c.drawRect(box, glow)
            c.drawRect(box, shade)
            c.restore()
            val inset = rim.getStrokeWidth() / 2f
            c.drawRoundRect(
                box.left + inset,
                box.top + inset,
                box.right - inset,
                box.bottom - inset,
                r - inset,
                r - inset,
                rim
            )
        }

        /** Focused: brighter glass (tvOS lifts and lightens focused glass controls). */
        fun setLit(lit: Boolean) {
            fill.setColor(if (lit) 0x59FFFFFF else tint)
            invalidateSelf()
        }

        public override fun setAlpha(a: Int) {}
        public override fun setColorFilter(cf: android.graphics.ColorFilter?) {}

        public override fun getPadding(padding: Rect): Boolean {
            padding.set(0, 0, 0, 0)
            return false
        }
    }

    /** Liquid-glass surface: translucent fill, top sheen and a bright hairline rim. */
    fun glassBackground(fill: GradientDrawable): LayerDrawable {
        fill.setCornerRadius(radius.toFloat())
        fill.setColor(0x26FFFFFF)
        val sheen = GradientDrawable(
            GradientDrawable.Orientation.TOP_BOTTOM,
            intArrayOf(0x38FFFFFF, 0x08FFFFFF, 0x00FFFFFF)
        )
        sheen.setCornerRadius(radius.toFloat())
        val rim = GradientDrawable()
        rim.setCornerRadius(radius.toFloat())
        rim.setColor(Color.TRANSPARENT)
        rim.setStroke(Math.max(1, dp(1f)), 0x66FFFFFF)
        return LayerDrawable(arrayOf<Drawable>(fill, sheen, rim))
    }

    /** Outline whose corner radius can be changed while animating (radius[0]). */
    fun roundedOutline(r: FloatArray): ViewOutlineProvider {
        return object : ViewOutlineProvider() {
            public override fun getOutline(v: View, o: Outline) {
                o.setRoundRect(0, 0, v.getWidth(), v.getHeight(), r[0])
            }
        }
    }

    // ---------------------------------------------------------------- suggestions carousel

    fun heroLayer(): ImageView {
        val v = ImageView(this)
        v.setScaleType(ImageView.ScaleType.CENTER_CROP)
        v.setAlpha(0f)
        return v
    }

    /** Title logo (or title), meta line, overview, "Open in \u2026" capsule and page dots, bottom-left of the shelf. */
    fun buildHeroInfo(shelf: FrameLayout) {
        heroInfo = LinearLayout(this)
        heroInfo!!.setOrientation(LinearLayout.VERTICAL)
        heroInfo!!.setClipChildren(false)
        heroInfo!!.setClipToPadding(false)
        heroInfo!!.setAlpha(0f)
        heroProvider = ImageView(this)
        heroProvider.setScaleType(ImageView.ScaleType.CENTER_CROP)
        heroProvider.setOutlineProvider(roundedOutline(floatArrayOf(dp(7f).toFloat())))
        heroProvider.setClipToOutline(true)
        heroProvider.setElevation(dp(2f).toFloat())
        val pvlp = LinearLayout.LayoutParams(dp(30f), dp(30f))
        pvlp.bottomMargin = dp(12f)
        heroInfo!!.addView(heroProvider, pvlp)
        heroLogo = ImageView(this)
        heroLogo.setAdjustViewBounds(true)
        heroLogo.setScaleType(ImageView.ScaleType.FIT_START)
        heroLogo.setMaxWidth(dp(260f))
        heroLogo.setMaxHeight(dp(90f))
        heroInfo!!.addView(heroLogo, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        heroTitle = text(36f, Ui.font(this, "display"), 1f)
        heroTitle.setLetterSpacing(-0.02f)
        heroTitle.setIncludeFontPadding(false)
        heroTitle.setMaxLines(2)
        heroTitle.setEllipsize(TextUtils.TruncateAt.END)
        heroInfo!!.addView(heroTitle, LinearLayout.LayoutParams(dp(420f), ViewGroup.LayoutParams.WRAP_CONTENT))
        heroMeta = text(12.5f, Ui.font(this, "medium"), 0.8f)
        val mlp = LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT)
        mlp.topMargin = dp(10f)
        heroInfo!!.addView(heroMeta, mlp)
        heroOverview = text(12.5f, Ui.font(this, "regular"), 0.8f)
        heroOverview.setMaxLines(2)
        heroOverview.setEllipsize(TextUtils.TruncateAt.END)
        heroOverview.setLineSpacing(0f, 1.15f)
        val olp = LinearLayout.LayoutParams(dp(380f), ViewGroup.LayoutParams.WRAP_CONTENT)
        olp.topMargin = dp(6f)
        heroInfo!!.addView(heroOverview, olp)
        heroButton = LinearLayout(this)
        heroButton.setOrientation(LinearLayout.HORIZONTAL)
        heroButton.setGravity(Gravity.CENTER_VERTICAL)
        heroButton.setPadding(dp(18f), 0, dp(20f), 0)
        heroBtnBg = GradientDrawable()
        heroBtnBg.setCornerRadius(dp(16f).toFloat())
        heroBtnBg.setColor(0x47FFFFFF)
        heroButton.setBackground(heroBtnBg)
        heroBtnText = text(13f, Ui.font(this, "semibold"), 1f)
        heroBtnText.setShadowLayer(0f, 0f, 0f, 0)
        heroButton.addView(heroBtnText)
        heroBtnIcon = ImageView(this)
        heroBtnIcon.setScaleType(ImageView.ScaleType.CENTER_CROP)
        heroBtnIcon.setOutlineProvider(roundedOutline(floatArrayOf(dp(5f).toFloat())))
        heroBtnIcon.setClipToOutline(true)
        val iclp = LinearLayout.LayoutParams(dp(22f), dp(22f))
        iclp.leftMargin = dp(9f)
        heroButton.addView(heroBtnIcon, iclp)
        // Resume / Open capsule, plus a Remove capsule on Continue Watching items (Right reaches it).
        val btnRow = LinearLayout(this)
        btnRow.setOrientation(LinearLayout.HORIZONTAL)
        btnRow.setClipChildren(false)
        btnRow.addView(heroButton, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dp(32f)))
        heroRemove = text(13f, Ui.font(this, "semibold"), 1f)
        heroRemove.setShadowLayer(0f, 0f, 0f, 0)
        heroRemove.setText("\u2715  Remove")
        heroRemove.setGravity(Gravity.CENTER)
        heroRemove.setPadding(dp(16f), 0, dp(18f), 0)
        heroRemoveBg = GradientDrawable()
        heroRemoveBg.setCornerRadius(dp(16f).toFloat())
        heroRemoveBg.setColor(0x47FFFFFF)
        heroRemove.setBackground(heroRemoveBg)
        heroRemove.setVisibility(View.GONE)
        val rlp2 = LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dp(32f))
        rlp2.leftMargin = dp(10f)
        btnRow.addView(heroRemove, rlp2)
        val blp = LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dp(32f))
        blp.topMargin = dp(14f)
        heroInfo!!.addView(btnRow, blp)
        // Overview and button only show while the carousel itself is focused (tvOS).
        heroOverview.setAlpha(0f)
        heroButton.setAlpha(0f)
        heroOverview.setVisibility(View.GONE)
        heroButton.setVisibility(View.GONE)
        val ilp = FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT,
            ViewGroup.LayoutParams.WRAP_CONTENT,
            Gravity.BOTTOM or Gravity.START
        )
        val room = dp(12f)
        heroInfo!!.setPadding(room, room, room, room)
        ilp.leftMargin = side - room
        ilp.bottomMargin = dp(40f) - room
        root!!.addView(heroInfo, ilp)
        heroInfo!!.setTranslationY(heroInfoRestY())

        heroDots = LinearLayout(this)
        heroDots!!.setOrientation(LinearLayout.HORIZONTAL)
        heroDots!!.setAlpha(0f)
        val dlp = FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT,
            ViewGroup.LayoutParams.WRAP_CONTENT,
            Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL
        )
        dlp.bottomMargin = dp(22f)
        root!!.addView(heroDots, dlp)
        heroDots!!.setTranslationY(heroDotsRestY())

        // Up Next strip (Continue Watching): thumbnails with progress, shown while the shelf is focused.
        heroStrip = LinearLayout(this)
        heroStrip.setOrientation(LinearLayout.HORIZONTAL)
        heroStrip.setClipChildren(false)
        heroStrip.setClipToPadding(false)
        heroStrip.setVisibility(View.GONE)
        val slp = LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dp(64f))
        slp.topMargin = dp(16f)
        heroInfo!!.addView(heroStrip, slp)

        // Empty state for Continue Watching.
        shelfEmpty = text(15f, Ui.font(this, "medium"), 0f)
        shelfEmpty.setGravity(Gravity.CENTER)
        val elp = FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT,
            ViewGroup.LayoutParams.WRAP_CONTENT,
            Gravity.CENTER
        )
        shelf.addView(shelfEmpty, elp)

        buildSwitcher()

        // The shelf itself is the carousel's focus target (UP from the dock).
        shelf.setFocusable(false)
        shelf.setOnFocusChangeListener({ v, has -> heroFocused(has) })
    }

    /** Info block sits just above the dock while a dock app is focused... */
    fun heroInfoRestY(): Float {
        return (-(screenH - shelfH) + dp(40f) - dp(36f)).toFloat()
    }

    /** ...and the page dots sit centred between the info and the dock. */
    fun heroDotsRestY(): Float {
        return (-(screenH - shelfH) + dp(22f) - dp(12f)).toFloat()
    }

    /** tvOS-style top tab bar: a glass capsule, top centre, with two text tabs. */
    fun buildSwitcher() {
        shelfMode = Profiles.homePrefs(this).getString("shelf_mode", "suggest") ?: "suggest"
        switcher = LinearLayout(this)
        switcher!!.setOrientation(LinearLayout.HORIZONTAL)
        switcher!!.setGravity(Gravity.CENTER_VERTICAL)
        val h = dp(30f)
        switcher!!.setPadding(dp(3f), 0, dp(3f), 0)
        val g = LiquidGlass(h / 2f, 0x1F000000, glassSource, screenW, screenH, unit).adaptive()
        g.rimStrength = 0.6f
        g.lens = dp(5f).toFloat()
        switcher!!.setBackground(g)
        switcher!!.setFocusable(true)
        tabSuggestBg = GradientDrawable()
        tabContinueBg = GradientDrawable()
        tabSuggest = tab("Suggestions", tabSuggestBg)
        tabContinue = tab("Continue Watching", tabContinueBg)
        switcher!!.addView(tabSuggest, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, h - dp(6f)))
        switcher!!.addView(tabContinue, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, h - dp(6f)))
        val lp = FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT,
            h,
            Gravity.TOP or Gravity.CENTER_HORIZONTAL
        )
        lp.topMargin = dp(26f)
        root!!.addView(switcher, lp)
        switcher!!.setOnFocusChangeListener({ v, has ->
            styleTabs()
            v.animate().scaleX(if (has) 1.08f else 1f).scaleY(if (has) 1.08f else 1f).setDuration(200).setInterpolator(LIFT).start()
            if (has) setHeroShown(!heroItems!!.isEmpty())
        })
        styleTabs()
    }

    fun tab(label: String, bg: GradientDrawable): TextView {
        val t = text(12.5f, Ui.font(this, "medium"), 1f)
        t.setText(label)
        t.setShadowLayer(0f, 0f, 0f, 0)
        t.setGravity(Gravity.CENTER)
        t.setPadding(dp(14f), 0, dp(14f), 0)
        bg.setCornerRadius(dp(12f).toFloat())
        t.setBackground(bg)
        return t
    }

    /** Selected tab: soft glass pill; white with dark text while the tab bar has focus (tvOS). */
    fun styleTabs() {
        val focused = switcher!!.isFocused()
        val sug = "continue" != shelfMode
        val on = if (sug) tabSuggest else tabContinue
        val off = if (sug) tabContinue else tabSuggest
        val onBg = if (sug) tabSuggestBg else tabContinueBg
        val offBg = if (sug) tabContinueBg else tabSuggestBg
        onBg.setColor(if (focused) -0x1 else 0x33FFFFFF)
        on.setTextColor(if (focused) -0xeeeeec else Color.WHITE)
        offBg.setColor(Color.TRANSPARENT)
        off.setTextColor(-0x4c000001)
    }

    fun setShelfMode(mode: String) {
        if (mode == shelfMode) return
        shelfMode = mode
        Profiles.homePrefs(this).edit().putString("shelf_mode", mode).apply()
        styleTabs()
        clearHero(true)
        loadHero()
    }

    /** Continue Watching can be switched off per profile (Settings -> Continue Watching); off by default. */
    fun cwEnabled(): Boolean {
        return Profiles.homePrefs(this).getBoolean("cw_enabled", false)
    }

    /** The tab bar only appears when there are two things to switch between. */
    fun tabsShown(): Boolean {
        return false // one carousel mixes everything; no Suggestions / Continue Watching tabs
    }

    /** Applies the profile's choices: hides the tab bar and picks the one remaining mode. */
    fun applyTabs() {
        if (switcher == null) return
        if ("suggest" != shelfMode) setShelfMode("suggest")
        val show = tabsShown()
        if (!show && switcher!!.isFocused()) ccButton!!.requestFocus()
        switcher!!.setVisibility(if (show) View.VISIBLE else View.GONE)
    }

    /** Down from the status row: the tab bar, or (when it's hidden) the carousel or the dock. */
    fun focusBelowStatus() {
        if (switcher != null && switcher!!.getVisibility() == View.VISIBLE) {
            switcher!!.requestFocus()
        } else if (shelfView.isFocusable() && !folderMode) {
            heroRequested = true
            shelfView.requestFocus()
        } else {
            focusIndex(Math.min(focusedIndex, COLS - 1))
        }
    }

    /** Up from the shelf/dock: the tab bar, or the status row when the tab bar is hidden. */
    fun focusTop() {
        (if (switcher != null && switcher!!.getVisibility() == View.VISIBLE) switcher else ccButton)!!.requestFocus()
    }

    fun continueMode(): Boolean {
        return "continue" == shelfMode
    }

    fun searchTrends(): Array<String> {
        sceneTrends?.let { if (heroVersion == Suggestions.version(this)) return it }
        return if (heroItems!!.isEmpty())
            ShelfCache.readTrends(Suggestions.cacheFile(this))
        else
            ShelfCache.trends(heroItems!!)
    }

    private fun clearHero(immediately: Boolean) {
        ++shelfRequest
        sceneTrends = null
        heroVersion = -1
        if ((
            !immediately && heroItems!!.isEmpty() && heroDisplayed == null && heroFront!!.getDrawable() == null &&
                heroStrip.getChildCount() == 0 && heroDots!!.getChildCount() == 0
            )
        )
            return
        ++shelfEdition
        cancelHeroLoad()
        heroItems = emptyList<Suggestions.Item>()
        heroDisplayed = null
        heroIndex = 0
        shelfView.setFocusable(false)
        setHeroShown(false)
        // Let a normal dismissal finish. Never carry a profile's artwork
        // through a profile or mode switch.
        if (immediately || heroFront!!.getAlpha() <= 0f) releaseHeroArt()
    }

    private fun releaseHeroArt() {
        heroFront!!.setImageDrawable(null)
        heroBack!!.setImageDrawable(null)
        heroLogo.setImageDrawable(null)
        heroProvider.setImageDrawable(null)
        heroStrip.removeAllViews()
        heroDots!!.removeAllViews()
        activeDot = -1
        heroBlur = null
        heroTitle.setText(null)
        heroMeta.setText(null)
        heroOverview.setText(null)
    }

    /** Resume titles first, then recommendations and news. Show stale results during refresh. */
    fun loadHero() {
        if (io.isShutdown()) return
        updateEmpty()
        val shelf = Suggestions.enabled(this) && Suggestions.ready(this)
        val cw = cwEnabled()
        if (!shelf && !cw) {
            clearHero(false)
            return
        }
        io.execute(ShelfLoad(this, ++shelfRequest, shelf, cw))
    }

    // A slow provider may outlive this instance of Home. Only borrow the
    // screen while checking the request or dispatching a completed list.
    private class ShelfLoad(screen: MainActivity, val request: Int, val shelf: Boolean, val cw: Boolean) : Runnable, java.util.function.BooleanSupplier {
        val host: WeakReference<MainActivity>
        val app: Context
        val revision: Int
        val profile: String?
        val selection: String?

        override fun getAsBoolean(): Boolean {
            val screen = host.get()
            return screen != null && request == screen.shelfRequest
        }

        init {
            host = WeakReference<MainActivity>(screen)
            app = screen.getApplicationContext()
            revision = Suggestions.version(app)
            profile = Profiles.selection(app).id
            selection = Suggestions.shelf(app)
        }

        private fun publish(base: List<Suggestions.Item>?, resume: List<Suggestions.Item>) {
            val screen = host.get()
            if (screen != null) screen.publishShelf(request, revision, profile!!, base, resume)
        }

        public override fun run() {
            if (!getAsBoolean()) return
            val resume = if (cw)
                MediaWatchService.Store.list(app, ShelfCache.RESUME_LIMIT)
            else
                emptyList<Suggestions.Item>()
            if (!getAsBoolean()) return
            val cache = if (shelf) Suggestions.cached(app) else null
            publish(if (cache == null) null else cache.items, resume)
            if (!getAsBoolean() || !shelf || (cache != null && !cache.stale)) return
            try {
                val fresh = Suggestions.fetch(app, selection!!, revision, this)
                if (getAsBoolean()) publish(fresh, resume)
            } catch (e: Exception) {
                if (getAsBoolean()) android.util.Log.w("TvHome", "suggestions: " + e)
            }
        }
    }

    private fun publishShelf(
        request: Int,
        revision: Int,
        profile: String,
        base: List<Suggestions.Item>?,
        resume: List<Suggestions.Item>
    ) {
        if (request != shelfRequest) return
        val rows = ShelfCache.mix(base, resume)
        val scenes = Scenes.LOOK_SCENES == activeLook
        // In Scenes only Search consumes the mixed list. Never post its
        // descriptions, playback links and artwork fields to the UI thread.
        val titles = if (scenes && !rows!!.isEmpty()) ShelfCache.trends(rows) else null
        val classic = if (scenes) null else rows
        handler.post({
            if ((
                request != shelfRequest || io.isShutdown() || revision != Suggestions.version(this) ||
                    profile != Profiles.selection(this).id
                )
            )
                return@post
            if (scenes) {
                sceneTrends = titles
            } else {
                setHeroItems(classic, heroVersion != revision)
            }
            heroVersion = revision
        })
    }

    fun updateEmpty() {
        val show = continueMode() && heroItems!!.isEmpty() && !folderMode
        if (show) {
            shelfEmpty.setText(
                if (MediaWatchService.granted(this))
                    "Shows and movies you play will appear here."
                else if (!Perms.listenerSupported(this))
                    "Continue Watching isn't available on this TV (Android limits it on low-memory TVs)."
                else
                    "To see what you watch here, allow it in Settings \u2192 Permissions."
            )
        }
        shelfEmpty.animate().alpha(if (show) 0.75f else 0f).setDuration(250).start()
    }

    private fun setHeroItems(items: List<Suggestions.Item>?, refresh: Boolean) {
        if (isDestroyed() || io.isShutdown()) return
        if (!refresh && (heroDisplayed != null || items!!.isEmpty()) && ShelfCache.sameRows(heroItems, items))
            return
        val edition = ++shelfEdition
        cancelHeroLoad()
        val restartTimer = heroShown && (heroItems!!.size < 2 || refresh)
        val wasNews = heroIsNews()
        val title = if (heroItems!!.isEmpty()) null else heroItems!!.get(heroIndex).title
        heroItems = items
        heroIndex = ShelfCache.position(items, title)
        shelfView.setFocusable(!items!!.isEmpty())
        if (items.isEmpty()) {
            heroDisplayed = null
            setHeroShown(false)
            if (heroFront!!.getAlpha() <= 0f) releaseHeroArt()
            return
        }
        updateHeroDots(if (continueMode() || items.size < 2) 0 else items.size)
        buildStrip(items)
        val f = getCurrentFocus()
        val i = tiles.indexOf(f)
        val dock = f === shelfView || (hasDock() && i >= 0 && i < COLS)
        setHeroShown(dock)
        if (heroShown && (restartTimer || wasNews != heroIsNews())) scheduleAdvance()
        val current = items.get(heroIndex)
        val sameArt = ShelfCache.sameArt(heroDisplayed, current)
        if (removeSelected && !sameArt) selectRemove(false)
        if (!refresh && sameArt && heroFront!!.getDrawable() != null) {
            heroDisplayed = current
            applyHeroInfo(current, null, 0, true)
        } else {
            showHero(heroIndex, 0)
        }
        io.execute(HeroPrefetch(this, edition, items))
    }

    private fun updateHeroDots(count: Int) {
        val old = heroDots!!.getChildCount()
        if (old > count) heroDots!!.removeViews(count, old - count)
        for (i in old until count) {
            val d = View(this)
            val g = GradientDrawable()
            g.setShape(GradientDrawable.OVAL)
            g.setColor(Color.WHITE)
            d.setBackground(g)
            val lp = LinearLayout.LayoutParams(dp(5f), dp(5f))
            lp.rightMargin = dp(5f)
            heroDots!!.addView(d, lp)
        }
        for (i in 0 until count) {
            val dot = heroDots!!.getChildAt(i)
            dot.animate().cancel()
            dot.setAlpha(if (i == heroIndex) 1f else 0.35f)
        }
        activeDot = if (count == 0) -1 else heroIndex
    }

    // A single small job walks the visible strip, then warms the disk cache.
    // Yield between requests, including between a backdrop and a logo lookup.
    private class HeroPrefetch(screen: MainActivity, val edition: Int, rows: List<Suggestions.Item>) : Runnable {
        val host: WeakReference<MainActivity>
        val rows: WeakReference<List<Suggestions.Item>>
        val app: Context
        val thumbs: Int
        val count: Int
        var thumb: Int = 0
        var index: Int = 0
        var logo: Boolean = false

        init {
            host = WeakReference<MainActivity>(screen)
            app = screen.getApplicationContext()
            this.rows = WeakReference<List<Suggestions.Item>>(rows)
            thumbs = screen.heroStrip.getChildCount()
            count = rows.size
        }

        private fun item(position: Int): Suggestions.Item? {
            val screen = host.get()
            val items = rows.get()
            return if (screen != null && screen.shelfEdition == edition && items != null)
                items.get(position)
            else
                null
        }

        private fun thumbnail(position: Int, image: Bitmap?) {
            val screen = host.get()
            if (screen == null || screen.shelfEdition != edition || position >= screen.heroStrip.getChildCount()) {
                image!!.recycle()
                return
            }
            val cell = screen.heroStrip.getChildAt(position) as FrameLayout
            (cell.getChildAt(0) as ImageView).setImageBitmap(image)
        }

        public override fun run() {
            if (thumb < thumbs) {
                val position = thumb++
                val row = item(position)
                if (row == null) return
                val path = Suggestions.shelfPath(app, row, row.backdrop, "w300")
                val image = Suggestions.image(app, path, "w300", 240)
                if ((image != null && ((item(position) == null || !HeroLoad.UI.post({ thumbnail(position, image) })))))
                    image.recycle()
            } else {
                val row = item(index)
                if (row == null) return
                if (logo) {
                    Suggestions.logoFor(app, row)
                    logo = false
                } else {
                    val path = Suggestions.shelfPath(app, row, row.backdrop, "w1280")
                    Suggestions.prefetchImage(app, path, "w1280")
                    logo = row.pkg!!.isEmpty() && "news" != row.type && row.logo == null
                }
                if (!logo) ++index
            }
            val screen = host.get()
            if (index < count && screen != null && screen.shelfEdition == edition) {
                try {
                    screen.io.execute(this)
                } catch (stopped: java.util.concurrent.RejectedExecutionException) {
                    if (!screen.io.isShutdown()) throw stopped
                }
            }
        }
    }

    /** Carousel vs home background: crossfade between them. */
    fun setHeroShown(show: Boolean) {
        var show = show
        show = show && !heroItems!!.isEmpty() && !folderMode
        if (show == heroShown) return
        heroShown = show
        setGlassBg(if (show && heroBlur != null) heroBlur else wallBlur)
        val a = if (show) 1f else 0f
        if (show) {
            heroFront!!.setVisibility(View.VISIBLE)
        } else {
            wallView!!.setVisibility(View.VISIBLE)
        }
        val dur = if (show) 360 else 220
        heroFront!!.animate().alpha(a).setDuration(dur.toLong()).withEndAction({
            if (heroShown && heroFront!!.getAlpha() >= 1f) {
                wallView!!.setVisibility(View.INVISIBLE)
            } else if (!heroShown && heroFront!!.getAlpha() <= 0f) {
                heroFront!!.setVisibility(View.GONE)
                heroBack!!.setVisibility(View.GONE)
                if (heroItems!!.isEmpty()) releaseHeroArt()
            }
        }).start()
        heroScrim.setVisibility(View.GONE)

        heroInfo!!.animate().alpha(a).setDuration(dur.toLong()).start()
        heroDots!!.animate().alpha(a).setDuration(dur.toLong()).start()
        chevron!!.animate().alpha(1f - a).setDuration(dur.toLong()).start()
        val outgoing = heroBack
        outgoing!!.animate().alpha(0f).setDuration(dur.toLong())
            .withEndAction({ releaseHeroBack(outgoing) }).start()
        handler.removeCallbacks(heroAdvance)
        if (show) scheduleAdvance()
    }

    fun scheduleAdvance() {
        handler.removeCallbacks(heroAdvance)
        val delay = HomeNavigation.advanceDelay(
            Suggestions.advanceSeconds(this),
            heroItems!!.size,
            heroIsNews(),
            heroShown,
            resumed,
            continueMode(),
            shelfView.hasFocus(),
            idle
        )
        if (delay > 0) handler.postDelayed(heroAdvance, delay)
    }

    fun heroStep(dir: Int, user: Boolean) {
        val next = HomeNavigation.carousel(heroIndex, heroItems!!.size, dir, user, heroIsContinue(), removeSelected)
        if (next == HomeNavigation.HOLD) return
        if (next < 0) {
            selectRemove(next == HomeNavigation.REMOVE)
            return
        }
        showHero(next, dir)
        if (!user || !shelfView.hasFocus()) scheduleAdvance()
    }

    /** dir: +1 next, -1 previous, 0 first show (no slide). */
    fun showHero(index: Int, dir: Int) {
        heroIndex = index
        val it = heroItems!!.get(index)
        if (activeDot >= 0 && activeDot != index) {
            heroDots!!.getChildAt(activeDot).animate().alpha(0.35f).setDuration(250).start()
            heroDots!!.getChildAt(index).animate().alpha(1f).setDuration(250).start()
            activeDot = index
        }
        cancelHeroLoad()
        heroLoad = HeroLoad(this, it, index, dir)
        io.execute(heroLoad)
    }

    private fun cancelHeroLoad() {
        val old = heroLoad
        if (old == null) return
        heroLoad = null
        io.remove(old)
        old.cancelDelivery()
    }

    // A slow image request never owns Home. Only a private, unpublished
    // frame may be recycled. The two live views own both sides of a fade.
    private class HeroLoad(screen: MainActivity, val item: Suggestions.Item, val index: Int, val direction: Int) : Runnable {
        val host: WeakReference<MainActivity>
        val app: Context
        val width: Int
        val height: Int
        private val deliver: Runnable = Runnable({ this.present() })
        private var art: Bitmap? = null
        private var blur: Bitmap? = null
        private var logo: Bitmap? = null
        private var queued: Boolean = false

        init {
            host = WeakReference<MainActivity>(screen)
            app = screen.getApplicationContext()
            width = screen.screenW
            height = screen.screenH
        }

        private fun current(): Boolean {
            val screen = host.get()
            return screen != null && screen.heroLoad == this
        }

        public override fun run() {
            if (!current()) return
            var posted = false
            try {
                val path = Suggestions.shelfPath(app, item, item.backdrop, "w1280")
                art = Suggestions.image(app, path, "w1280", Math.min(1280, width), true)
                if (!current()) return
                val news = "news" == item.type
                art = if (news) bakeNews(art, width, height) else bakeScrims(art)
                if (!current()) return
                blur = Ui.glassBackdrop(art, 160, 90)
                if (!current()) return
                if (!news && item.pkg!!.isEmpty()) {
                    val mark = Suggestions.logoFor(app, item)
                    if (!current()) return
                    if (!mark!!.isEmpty()) {
                        logo = Suggestions.image(app, Suggestions.shelfPath(app, item, mark, "w500"), "w500", 500)
                    }
                }
                posted = post()
            } finally
            {
                if (!posted) discard()
            }
        }

        // Synchronize only the handoff. Neither download nor pixel work
        // holds a lock needed by the remote-control thread.
        @Synchronized private fun post(): Boolean {
            if (!current()) return false
            queued = UI.post(deliver)
            return queued
        }

        @Synchronized fun cancelDelivery() {
            if (!queued) return
            UI.removeCallbacks(deliver)
            queued = false
            discard()
        }

        private fun discard() {
            if (art != null && !art!!.isRecycled()) art!!.recycle()
            if (blur != null) blur!!.recycle()
            if (logo != null) logo!!.recycle()
            logo = null
            blur = logo
            art = blur
        }

        private fun present() {
            synchronized(this) {
                queued = false
            }
            val screen = host.get()
            if (screen == null || screen.heroLoad != this) {
                discard()
                return
            }
            screen.heroLoad = null
            if (screen.heroIndex != index || index >= screen.heroItems!!.size || screen.heroItems!!.get(index) != item) {
                discard()
                return
            }
            screen.heroDisplayed = if (art == null) null else item
            screen.applyHeroInfo(item, logo, direction, false)
            if (art != null) screen.crossfadeHero(art, direction)
            if (blur != null) {
                screen.heroBlur = blur
                if (screen.heroShown) screen.setGlassBg(blur)
            }
            logo = null
            blur = logo
            art = blur
        }

        companion object {
            val UI: Handler = Handler(Looper.getMainLooper())
        }
    }

    /** Title/meta/overview for an item, applied in the same frame as its artwork. */
    fun applyHeroInfo(it: Suggestions.Item, logo: Bitmap?, dir: Int, reuseLogo: Boolean) {
        val news = "news" == it.type
        if (removeSelected && !reuseLogo) selectRemove(false)
        heroRemove.setVisibility(if (!it.pkg!!.isEmpty() && shelfView.isFocused()) View.VISIBLE else View.GONE)
        if (shelfView.isFocused()) {
            heroButton.setVisibility(if (news) View.GONE else View.VISIBLE)
            if (!news) heroButton.setAlpha(1f)
        }
        Ui.textSize(heroTitle, (if (news) 26 else 36).toFloat()) // headlines are long: smaller, up to four lines
        heroTitle.setMaxLines(if (news) 4 else 2)
        if (!news) {
            heroOverview.setMaxLines(2)
            Ui.textSize(heroOverview, 12.5f)
            if (!shelfView.isFocused()) { // titles keep tvOS behaviour: overview only when focused
                heroOverview.animate().cancel()
                heroOverview.setAlpha(0f)
                heroOverview.setVisibility(View.GONE)
            }
        }
        heroTitle.setText(it.title)
        heroTitle.setVisibility(View.VISIBLE)
        if (!reuseLogo) {
            heroLogo.setImageDrawable(null)
            heroLogo.setVisibility(View.GONE)
        }
        selectStrip(heroIndex)
        if (!it.pkg!!.isEmpty()) { // Continue Watching entry
            heroMeta.setText(Captions.remaining(appLabel(it.pkg), it.remainingMin))
            heroOverview.setText(it.overview)
            heroBtnText.setText("\u25B6  Resume")
            try {
                heroProvider.setImageDrawable(getPackageManager().getApplicationIcon(it.pkg!!))
                heroProvider.setVisibility(View.VISIBLE)
            } catch (e: PackageManager.NameNotFoundException) {
                heroProvider.setImageDrawable(null)
                heroProvider.setVisibility(View.GONE)
            }

            heroBtnIcon.setVisibility(View.GONE)
            if (heroShown && dir != 0) {
                heroInfo!!.animate().cancel()
                heroInfo!!.setAlpha(0f)
                heroInfo!!.setTranslationX((dp(28f) * dir).toFloat())
                heroInfo!!.animate().withLayer().alpha(1f).translationX(0f).setDuration(520).setInterpolator(EASE).start()
            }
            return
        }
        if ("news" == it.type) {
            // News: section and newsroom, how long ago. No button: stories are read on the shelf.
            heroMeta.setText(Captions.news(it.genres, System.currentTimeMillis(), it.published))
            heroOverview.setText(it.overview)
            // Stories are for reading: the summary stays visible, up to four lines.
            heroOverview.setMaxLines(4)
            Ui.textSize(heroOverview, 13.5f)
            heroOverview.animate().cancel()
            heroOverview.setVisibility(if (it.overview.isNullOrEmpty()) View.GONE else View.VISIBLE)
            heroOverview.setAlpha(0.85f)
            heroProvider.setImageDrawable(null)
            heroProvider.setVisibility(View.GONE)
            heroBtnIcon.setVisibility(View.GONE)
            if (heroShown && dir != 0) {
                heroInfo!!.animate().cancel()
                heroInfo!!.setAlpha(0f)
                heroInfo!!.setTranslationX((dp(28f) * dir).toFloat())
                heroInfo!!.animate().withLayer().alpha(1f).translationX(0f).setDuration(520).setInterpolator(EASE).start()
            }
            return
        }
        heroMeta.setText(
            Captions.movie(
                it.year.orEmpty(),
                if (it.type == "tv") "Series" else "Movie",
                it.genres,
                it.rating,
                false
            )
        )
        heroOverview.setText(it.overview)
        val p = it.provider(this)
        heroBtnText.setText(if (p != null && !Suggestions.installed(this, p.pkg)) "Get" else "\u25B6  Open")
        val icon = if (p == null) 0 else getResources().getIdentifier("provider_" + p.jwShort, "drawable", getPackageName())
        heroProvider.setImageResource(icon)
        heroProvider.setVisibility(if (icon == 0) View.GONE else View.VISIBLE)
        heroBtnIcon.setVisibility(View.GONE)
        if (logo != null || (reuseLogo && heroLogo.getDrawable() != null)) {
            if (logo != null) heroLogo.setImageBitmap(logo)
            heroLogo.setVisibility(View.VISIBLE)
            heroTitle.setVisibility(View.GONE)
        }
        if (heroShown && dir != 0) {
            // Text glides in from the side you pressed, like the artwork.
            heroInfo!!.animate().cancel()
            heroInfo!!.setAlpha(0f)
            heroInfo!!.setTranslationX((dp(28f) * dir).toFloat())
            heroInfo!!.animate().withLayer().alpha(1f).translationX(0f).setDuration(520).setInterpolator(EASE).start()
        }
    }

    /**
     * Artwork transition (tvOS carousel): the new image slides in from the side you pressed and
     * fades up over the old one, which drifts the other way and fades out.
     */
    fun crossfadeHero(bd: Bitmap?, dir: Int) {
        val next = heroBack
        heroBack = heroFront
        heroFront = next
        val old = heroBack
        next!!.animate().cancel()
        next.setImageBitmap(bd)
        if (heroShown) next.setVisibility(View.VISIBLE)
        val target = if (heroShown) 1f else 0f
        if (dir == 0 || !heroShown) {
            next.setTranslationX(0f)
            next.setAlpha(target)
            old!!.animate().cancel()
            old.setAlpha(0f)
            releaseHeroBack(old)
            return
        }
        next.setTranslationX(screenW.toFloat() * 0.12f * dir.toFloat())
        next.setAlpha(0f)
        next.animate().translationX(0f).alpha(1f).setDuration(650).setInterpolator(EASE).start()
        old!!.animate().cancel()
        old.animate().translationX((-screenW).toFloat() * 0.06f * dir.toFloat()).alpha(0f).setDuration(650)
            .setInterpolator(EASE).withEndAction({ releaseHeroBack(old) }).start()
    }

    private fun releaseHeroBack(old: ImageView?) {
        // A quick reversal may already have reused the outgoing view.
        if (old !== heroBack || old!!.getAlpha() != 0f) return
        old.setTranslationX(0f)
        old.setImageDrawable(null)
    }

    // Cancelling ViewPropertyAnimator also cancels its end action. Complete
    // the handoff offscreen so a launch mid-fade cannot pin the outgoing image
    // or leave the returning title and background halfway across the screen.
    private fun settleInterruptedHero() {
        if (!heroInterrupted) return
        heroInterrupted = false
        if (Scenes.LOOK_SCENES == activeLook || heroFront == null) return
        heroBack!!.animate().cancel()
        heroFront!!.animate().cancel()
        heroBack!!.setAlpha(0f)
        releaseHeroBack(heroBack)
        heroFront!!.setTranslationX(0f)
        heroFront!!.setAlpha(if (heroShown) 1f else 0f)
        heroFront!!.setVisibility(if (heroShown) View.VISIBLE else View.GONE)
        wallView!!.setVisibility(if (heroShown && heroFront!!.getDrawable() != null) View.INVISIBLE else View.VISIBLE)
        heroInfo!!.setTranslationX(0f)
        heroInfo!!.setAlpha(if (heroShown) 1f else 0f)
        heroDots!!.setAlpha(if (heroShown) 1f else 0f)
        chevron!!.setAlpha(if (heroShown) 0f else 1f)
        if (heroItems!!.isEmpty()) releaseHeroArt()
    }

    fun heroFocused(has: Boolean) {
        if (has && !heroRequested) {
            // Android parked focus here on its own (startup/rebuild): hand it back to the dock.
            handler.post({ focusIndex(Math.min(focusedIndex, Math.max(0, tiles.size - 1))) })
            return
        }
        if (!has) heroRequested = false
        if (has) {
            setHeroShown(true)
            heroButton.animate().scaleX(1.08f).scaleY(1.08f).setDuration(220).setInterpolator(LIFT).start()
            heroButton.setElevation(dp(10f).toFloat())
            heroBtnBg.setColor(-0x1)
            heroBtnText.setTextColor(-0xeeeeec)
            scroll!!.smoothScrollTo(0, 0)
            scroll!!.animate().translationY((screenH - shelfH + dp(30f)).toFloat()).setDuration(380).setInterpolator(EASE)
                .setUpdateListener(null).withEndAction(Runnable({ this.invalidateGlass() })).start()
            heroInfo!!.animate().translationY(0f).setDuration(380).setInterpolator(EASE).start()
            heroDots!!.animate().translationY(0f).setDuration(380).setInterpolator(EASE).start()
            heroOverview.setVisibility(View.VISIBLE)
            heroButton.setVisibility(if (heroIsNews()) View.GONE else View.VISIBLE)
            heroRemove.setVisibility(if (heroIsContinue()) View.VISIBLE else View.GONE)
            heroRemove.setAlpha(1f)
            if (continueMode() && heroStrip.getChildCount() > 0) heroStrip.setVisibility(View.VISIBLE)
            heroOverview.animate().alpha(0.85f).setDuration(320).setStartDelay(80).start()
            heroButton.animate().alpha(1f).setDuration(320).setStartDelay(80).start()
            handler.removeCallbacks(heroAdvance)
        } else {
            heroButton.animate().scaleX(1f).scaleY(1f).setDuration(180).start()
            heroButton.setElevation(0f)
            heroBtnBg.setColor(0x47FFFFFF)
            heroBtnText.setTextColor(Color.WHITE)
            scroll!!.animate().translationY(0f).setDuration(340).setInterpolator(EASE)
                .setUpdateListener(null).withEndAction(Runnable({ this.invalidateGlass() })).start()
            heroInfo!!.animate().translationY(heroInfoRestY()).setDuration(340).setInterpolator(EASE).start()
            heroDots!!.animate().translationY(heroDotsRestY()).setDuration(340).setInterpolator(EASE).start()
            if (!heroIsNews()) {
                heroOverview.animate().alpha(0f).setDuration(160).setStartDelay(0)
                    .withEndAction({ heroOverview.setVisibility(View.GONE) }).start()
            }
            heroButton.animate().alpha(0f).setDuration(160).setStartDelay(0)
                .withEndAction({ heroButton.setVisibility(View.GONE) }).start()
            if (removeSelected) selectRemove(false)
            heroRemove.setVisibility(View.GONE)
            heroStrip.setVisibility(View.GONE)
            scheduleAdvance()
        }
    }

    fun heroIsContinue(): Boolean {
        return heroIndex >= 0 && heroIndex < heroItems!!.size && !heroItems!!.get(heroIndex).pkg!!.isEmpty()
    }

    /** Moves the highlight between Resume and Remove (the carousel keeps focus). */
    fun selectRemove(on: Boolean) {
        removeSelected = on
        heroBtnBg.setColor(if (on) 0x47FFFFFF else -0x1)
        heroBtnText.setTextColor(if (on) Color.WHITE else -0xeeeeec)
        heroRemoveBg.setColor(if (on) -0x1 else 0x47FFFFFF)
        heroRemove.setTextColor(if (on) -0xeeeeec else Color.WHITE)
        heroButton.animate().scaleX(if (on) 1f else 1.08f).scaleY(if (on) 1f else 1.08f).setDuration(180).start()
        heroRemove.animate().scaleX(if (on) 1.08f else 1f).scaleY(if (on) 1.08f else 1f).setDuration(180).start()
    }

    fun removeHeroItem(it: Suggestions.Item) {
        it.key?.let { key -> MediaWatchService.Store.remove(this, key) }
        selectRemove(false)
        heroVersion = -1
        toast("Removed " + it.title)
        loadHero()
    }

    /** News stories have no button: they are read right on the shelf. */
    fun heroIsNews(): Boolean {
        return heroIndex >= 0 && heroIndex < heroItems!!.size && "news" == heroItems!!.get(heroIndex).type
    }

    fun heroKeys(ev: KeyEvent?): Boolean {
        if (moveIndex >= 0) return false
        val k = ev!!.getKeyCode()
        val down = ev.getAction() == KeyEvent.ACTION_DOWN
        val f = getCurrentFocus()
        val heroActive = shelfView.isFocusable() && !folderMode
        if (f === shelfView) {
            when (k) {
                KeyEvent.KEYCODE_DPAD_LEFT -> {
                    if (down) heroStep(-1, true)
                    return true
                }
                KeyEvent.KEYCODE_DPAD_RIGHT -> {
                    if (down) heroStep(1, true)
                    return true
                }
                KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER -> {
                    if (!down && !heroItems!!.isEmpty()) {
                        if (removeSelected)
                            removeHeroItem(heroItems!!.get(heroIndex))
                        else
                            openHeroItem(heroItems!!.get(heroIndex))
                    }
                    return true
                }
                KeyEvent.KEYCODE_MENU -> {
                    if (!down && !heroItems!!.isEmpty() && !heroItems!!.get(heroIndex).pkg!!.isEmpty()) {
                        val it = heroItems!!.get(heroIndex)
                        showMenu(heroButton, it.title, intArrayOf(2, MenuPlan.CLASSIC_RESUME, MenuPlan.CLASSIC_REMOVE), { action ->
                            if (action == MenuPlan.CLASSIC_RESUME)
                                openHeroItem(it)
                            else if (action == MenuPlan.CLASSIC_REMOVE) {
                                it.key?.let { key -> MediaWatchService.Store.remove(this, key) }
                                heroVersion = -1
                                loadHero()
                            }
                        })
                    }
                    return true
                }
                KeyEvent.KEYCODE_DPAD_UP -> {
                    if (down) focusTop()
                    return true
                }
                KeyEvent.KEYCODE_DPAD_DOWN, KeyEvent.KEYCODE_BACK -> {
                    if (down) focusIndex(Math.min(focusedIndex, Math.max(1, currentDockCols) - 1))
                    return true
                }
                else -> return false
            }
        }
        if (f === switcher) {
            when (k) {
                KeyEvent.KEYCODE_DPAD_LEFT -> {
                    if (down) {
                        if (continueMode())
                            setShelfMode("suggest")
                        else if (weatherShown()) weatherCard!!.requestFocus()
                    }
                    return true
                }
                KeyEvent.KEYCODE_DPAD_RIGHT -> {
                    // Past the last tab, Right continues to the status row (Control Center).
                    if (down) {
                        if (continueMode())
                            ccButton!!.requestFocus()
                        else
                            setShelfMode("continue")
                    }
                    return true
                }
                KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER -> {
                    if (!down) setShelfMode(if (continueMode()) "suggest" else "continue")
                    return true
                }
                KeyEvent.KEYCODE_DPAD_UP -> {
                    if (down) ccButton!!.requestFocus()
                    return true
                }
                KeyEvent.KEYCODE_DPAD_DOWN, KeyEvent.KEYCODE_BACK -> {
                    if (down) {
                        if (heroActive) {
                            heroRequested = true
                            shelfView.requestFocus()
                        } else {
                            focusIndex(Math.min(focusedIndex, Math.max(1, currentDockCols) - 1))
                        }
                    }
                    return true
                }
                else -> return false
            }
        }
        if (statusFocused()) {
            // Status row, left to right: Weather, Refresh, Search, Control Center, profile.
            if (k == KeyEvent.KEYCODE_DPAD_LEFT) {
                if (down) {
                    if (f === avatarView)
                        ccButton!!.requestFocus()
                    else if (f === ccButton)
                        searchButton!!.requestFocus()
                    else if (f === searchButton)
                        refreshButton!!.requestFocus()
                    else if (f === refreshButton && classicWeatherBtn!!.isShown())
                        classicWeatherBtn!!.requestFocus()
                    else if (switcher!!.getVisibility() == View.VISIBLE)
                        switcher!!.requestFocus()
                    else if (weatherShown()) weatherCard!!.requestFocus()
                }
                return true
            }
            if (k == KeyEvent.KEYCODE_DPAD_RIGHT) {
                if (down) {
                    if (f === classicWeatherBtn)
                        refreshButton!!.requestFocus()
                    else if (f === refreshButton)
                        searchButton!!.requestFocus()
                    else if (f === searchButton)
                        ccButton!!.requestFocus()
                    else if (f === ccButton && avatarView != null && avatarView!!.getVisibility() == View.VISIBLE) avatarView!!.requestFocus()
                }
                return true
            }
            if (k == KeyEvent.KEYCODE_DPAD_DOWN || k == KeyEvent.KEYCODE_BACK) {
                if (down) focusBelowStatus()
                return true
            }
            return k == KeyEvent.KEYCODE_DPAD_UP
        }
        if (f === weatherCard) {
            when (k) {
                KeyEvent.KEYCODE_DPAD_RIGHT -> {
                    if (down) focusTop()
                    return true
                }
                KeyEvent.KEYCODE_DPAD_DOWN, KeyEvent.KEYCODE_BACK -> {
                    if (down) {
                        if (heroActive) {
                            heroRequested = true
                            shelfView.requestFocus()
                        } else {
                            focusIndex(Math.min(focusedIndex, Math.max(1, currentDockCols) - 1))
                        }
                    }
                    return true
                }
                KeyEvent.KEYCODE_DPAD_UP, KeyEvent.KEYCODE_DPAD_LEFT -> return true
                else -> return false
            }
        }
        val i = tiles.indexOf(f)
        if (i < 0 || k < HomeNavigation.UP || k > HomeNavigation.RIGHT) return false
        if (down) {
            val target = navigation.next(
                HomeNavigation.CLASSIC, k, i, tiles.size, currentDockCols,
                -1, if (heroActive) 1 else 0, false, false
            )
            if (target == HomeNavigation.DOCK)
                focusIndex(navigation.index())
            else if (target == HomeNavigation.SHELF) {
                heroRequested = true
                shelfView.requestFocus()
            } else if (target == HomeNavigation.CLOCK) focusTop()
        }
        return true
    }

    fun openHeroItem(it: Suggestions.Item) {
        if ("news" == it.type) return // news is read on the shelf; there is nothing to open
        if (it.pkg!!.isEmpty()) {
            Suggestions.open(this, it)
            return
        }
        MediaWatchService.Store.openContinueItem(this, it, {
            for (e in all.values) {
                if (it.pkg == e.pkg && e.launch != null) {
                    launchAnimated(heroButton, e)
                    return@openContinueItem
                }
            }
            var i: Intent? = getPackageManager().getLeanbackLaunchIntentForPackage(it.pkg!!)
            if (i == null) i = getPackageManager().getLaunchIntentForPackage(it.pkg!!)
            if (i != null) {
                prepareForAppLaunch()
                Suggestions.start(this, i)
                overridePendingTransition(R.anim.app_open_enter, R.anim.app_open_exit)
                val pkg = it.pkg
                io.execute({ noteLaunched(pkg) })
            }
        })
    }

    /**
     * Immediately halts all home animations and timers before starting an external app
     * (cleanyourtv style) so 100% of CPU/GPU goes to the opening app and WindowManager transition.
     */
    fun prepareForAppLaunch() {
        if (!folderMode && prefs != null) {
            prefs!!.edit().putInt("last_classic_idx", focusedIndex).apply()
        }
        if (sceneHome != null) sceneHome!!.sceneView.stop()
        if (scroll != null) scroll!!.animate().cancel()
        heroInterrupted = heroFront != null && Scenes.LOOK_SCENES != activeLook
        if (heroFront != null) heroFront!!.animate().cancel()
        if (heroBack != null) heroBack!!.animate().cancel()
        if (heroInfo != null) heroInfo!!.animate().cancel()
        if (heroDots != null) heroDots!!.animate().cancel()
        if (chevron != null) chevron!!.animate().cancel()
        handler.removeCallbacks(shelfUpdate)
        handler.removeCallbacks(heroAdvance)
        handler.removeCallbacks(weatherTick)
        handler.removeCallbacks(idleRunnable)
    }

    fun showLaunchDim() {
        prepareForAppLaunch()
    }

    fun clearLaunchDim() {
        if (root != null) {
            root!!.animate().cancel()
            root!!.setScaleX(1f)
            root!!.setScaleY(1f)
        }
        if (launchDimView != null) {
            launchDimView!!.animate().cancel()
            launchDimView!!.setAlpha(0f)
            launchDimView!!.setVisibility(View.GONE)
        }
    }

    private fun openFromTile(tile: View?, intent: Intent?) {
        if (tile != null && tile.isAttachedToWindow() && tile.getWidth() > 0 && tile.getHeight() > 0) {
            // Include parent scale, scrolling and the perspective of an OK
            // press during the lift. WindowManager adds the source's screen
            // location, while getGlobalVisibleRect is in root coordinates.
            var source: View? = tile.getRootView()
            val area = Rect()
            if (!tile.getGlobalVisibleRect(area) || area.isEmpty()) {
                source = tile
                area.set(
                    0,
                    0,
                    Math.round(tile.getWidth() * tile.getScaleX()),
                    Math.round(tile.getHeight() * tile.getScaleY())
                )
            }
            val options = ActivityOptions.makeScaleUpAnimation(
                source,
                area.left,
                area.top,
                area.width(),
                area.height()
            )
            startActivity(intent, options.toBundle())
        } else {
            startActivity(intent)
            overridePendingTransition(R.anim.app_open_enter, R.anim.app_open_exit)
        }
    }

    // Let WindowManager expand the real window from the current tile bounds.
    // Do not delay the launch to play a separate full-screen animation.
    fun launchAnimated(tile: View, a: AppEntry?) {
        if (a == null) return
        if (a.members != null) {
            HomeFolders.open(this, tile, a)
            return
        }
        if (INPUTS_KEY == a.key) {
            ControlPanelOverlay.openInputs(this, { showInputs(tile) })
            return
        }
        if (a.launch == null) return
        try {
            prepareForAppLaunch()
            openFromTile(tile, a.launch)
            flight.start(tile, a)
            val pkg = a.pkg
            if (pkg != null) io.execute({ noteLaunched(pkg) })
        } catch (e: ActivityNotFoundException) {
            settleInterruptedHero()
            if (Scenes.isScenesLook(this) && sceneHome != null) sceneHome!!.sceneView.start()
            toast(I18n.s(this, "Can't open ", "Açılamıyor: ") + a.label!!)
        } catch (e: SecurityException) {
            settleInterruptedHero()
            if (Scenes.isScenesLook(this) && sceneHome != null) sceneHome!!.sceneView.start()
            toast(I18n.s(this, "Can't open ", "Açılamıyor: ") + a.label!!)
        }
    }

    /**
     * The colour the app paints first: its Android 12 splash background, else its window
     * background. Ending the zoom on this colour makes the handoff to the app seamless.
     */
    fun launchBackground(a: AppEntry, fallback: Int): Int {
        val cn = a.launch!!.getComponent()
        if (cn == null) return fallback
        try {
            val ai = getPackageManager().getActivityInfo(cn, 0)
            val pc = createPackageContext(cn.getPackageName(), 0)
            val theme = pc.getResources().newTheme()
            theme.applyStyle(ai.getThemeResource(), true)
            val attrs = if (Build.VERSION.SDK_INT >= 31)
                intArrayOf(android.R.attr.windowSplashScreenBackground, android.R.attr.windowBackground)
            else
                intArrayOf(android.R.attr.windowBackground)
            val ta = theme.obtainStyledAttributes(attrs)
            try {
                for (i in attrs.indices) {
                    val v = ta.peekValue(i)
                    if (v == null) continue
                    var color = 0
                    if (v.type >= TypedValue.TYPE_FIRST_COLOR_INT && v.type <= TypedValue.TYPE_LAST_COLOR_INT) {
                        color = v.data
                    } else {
                        val d = ta.getDrawable(i)
                        if (d is ColorDrawable) color = (d as ColorDrawable).getColor()
                    }
                    if (Color.alpha(color) > 200) return color or -0x1000000
                }
            } finally
            {
                ta.recycle()
            }
        } catch (e: Exception) {
            // Theme unreadable: keep the banner colour.
        }

        return fallback
    }

    /** Colour along the banner's edges, so the zoomed card blends with the banner art. */
    fun edgeColor(a: AppEntry): Int {
        val b = backdropSharp(a, 96, 54)
        val nativeColor = NativePixels.launchEdge(b)
        if (nativeColor != 1) {
            b.recycle()
            return nativeColor
        }
        val w = b.getWidth() - 3
        val h = b.getHeight() - 3
        val px = intArrayOf(b.getPixel(2, 2), b.getPixel(w, 2), b.getPixel(2, h), b.getPixel(w, h), b.getPixel(w / 2, 2), b.getPixel(w / 2, h))
        var r = 0
        var g = 0
        var bl = 0
        for (p in px) {
            r += Color.red(p)
            g += Color.green(p)
            bl += Color.blue(p)
        }
        b.recycle()
        return Color.rgb(r / px.size, g / px.size, bl / px.size)
    }

    fun appLabel(pkg: String?): String? {
        val label = catalogLabel(pkg!!)
        return if (label != null) label else packageLabel(this, pkg)
    }

    fun catalogLabel(pkg: String): String? {
        var result: String? = null
        for (a in all.values) if (pkg == a.pkg) result = a.label
        return result
    }

    /** Up Next strip: one thumbnail per entry with a progress bar; the current one is lifted. */
    fun buildStrip(items: List<Suggestions.Item>?) {
        heroStrip.removeAllViews()
        if (!continueMode()) return
        var i = 0
        while (i < items!!.size && i < 8) {
            val it = items.get(i)
            val th = FrameLayout(this)
            val tbg = GradientDrawable()
            tbg.setCornerRadius(dp(6f).toFloat())
            tbg.setColor(0x33FFFFFF)
            th.setBackground(tbg)
            th.setOutlineProvider(roundedOutline(floatArrayOf(dp(6f).toFloat())))
            th.setClipToOutline(true)
            val iv = ImageView(this)
            iv.setScaleType(ImageView.ScaleType.CENTER_CROP)
            th.addView(iv, match())
            if (it.progress >= 0) {
                val track = View(this)
                track.setBackgroundColor(0x4DFFFFFF)
                val tlp = FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    dp(3f),
                    Gravity.BOTTOM
                )
                tlp.setMargins(dp(6f), 0, dp(6f), dp(5f))
                th.addView(track, tlp)
                val bar = View(this)
                bar.setBackgroundColor(Color.WHITE)
                val blp = FrameLayout.LayoutParams(
                    Math.max(dp(3f), Math.round((dp(100f) - dp(12f)) * it.progress)),
                    dp(3f),
                    Gravity.BOTTOM or Gravity.START
                )
                blp.setMargins(dp(6f), 0, 0, dp(5f))
                th.addView(bar, blp)
            }
            val lp = LinearLayout.LayoutParams(dp(100f), dp(56f))
            lp.rightMargin = dp(10f)
            heroStrip.addView(th, lp)
            i++
        }
    }

    fun selectStrip(index: Int) {
        for (i in 0 until heroStrip.getChildCount()) {
            val v = heroStrip.getChildAt(i)
            val on = i == index
            v.animate().scaleX(if (on) 1.12f else 1f).scaleY(if (on) 1.12f else 1f).alpha(if (on) 1f else 0.6f).setDuration(220)
                .setInterpolator(LIFT).start()
        }
    }

    /** Banner rendered sharp, minus a hairline border so anti-aliased edges don't get extended. */
    fun bannerArt(a: AppEntry): Bitmap {
        val w = 640
        val h = 360
        val `in` = 3
        val full = backdropSharp(a, w, h)
        val art = Bitmap.createBitmap(full, `in`, `in`, w - 2 * `in`, h - 2 * `in`)
        if (art != full) full.recycle()
        return art
    }

    /**
     * The launch card, drawn in one pass so nothing distorts: a rounded rect that grows from the
     * card's on-screen rect to full screen while its corners flatten. Banner apps draw the banner
     * centre-cropped exactly like the card, with its edge pixels clamped outward, so the whole
     * screen continues the card's own background; the logo settles at ~42% of the screen.
     */
    class LaunchCard(val card: RectF, val r0: Float, val art: Bitmap?, val icon: Drawable?, val color0: Int, val color1: Int) : Drawable() {
        val artPaint: Paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
        val fill: Paint = Paint(Paint.ANTI_ALIAS_FLAG)
        val m: android.graphics.Matrix = android.graphics.Matrix()
        val clip: android.graphics.Path = android.graphics.Path()
        val o: RectF = RectF()
        val br: RectF = RectF()
        var f: Float = 0.toFloat()
        override fun getOpacity(): Int {
            return android.graphics.PixelFormat.TRANSLUCENT
        }

        init {
            if (art != null) {
                artPaint.setShader(android.graphics.BitmapShader(art, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP))
            }
        }

        fun setProgress(f: Float) {
            this.f = f
            invalidateSelf()
        }

        public override fun draw(c: Canvas) {
            val b = getBounds()
            val W = b.width().toFloat()
            val H = b.height().toFloat()
            o.set(lerp(card.left, 0f, f), lerp(card.top, 0f, f), lerp(card.right, W, f), lerp(card.bottom, H, f))
            val rad = r0 * (1f - f)
            if (art != null) {
                // Banner rect: starts as the card itself, ends centred at 42% of the screen.
                val bw = lerp(card.width(), W * 0.42f, f)
                val bh = lerp(card.height(), H * 0.42f, f)
                br.set(o.centerX() - bw / 2, o.centerY() - bh / 2, o.centerX() + bw / 2, o.centerY() + bh / 2)
                val scale = Math.max(br.width() / art.getWidth(), br.height() / art.getHeight())
                m.setScale(scale, scale)
                m.postTranslate(br.centerX() - art.getWidth() * scale / 2, br.centerY() - art.getHeight() * scale / 2)
                artPaint.getShader().setLocalMatrix(m)
                c.drawRoundRect(o, rad, rad, artPaint)
            } else {
                val t = Math.max(0f, Math.min(1f, (f - 0.55f) / 0.45f))
                fill.setColor(blend(color0, color1, t))
                c.drawRoundRect(o, rad, rad, fill)
                if (icon != null) {
                    val s = lerp(card.height() * 0.55f, H * 0.27f, f)
                    val old = icon.copyBounds()
                    icon.setBounds(
                        (o.centerX() - s / 2).toInt(),
                        (o.centerY() - s / 2).toInt(),
                        (o.centerX() + s / 2).toInt(),
                        (o.centerY() + s / 2).toInt()
                    )
                    icon.draw(c)
                    icon.setBounds(old)
                }
            }
        }

        public override fun setAlpha(a: Int) {}
        public override fun setColorFilter(cf: android.graphics.ColorFilter?) {}

        companion object {

            fun lerp(a: Float, b: Float, t: Float): Float {
                return a + (b - a) * t
            }
        }
    }

    fun copyOf(d: Drawable): Drawable {
        val cs = d.getConstantState()
        return if (cs != null) cs.newDrawable(getResources()).mutate() else d
    }

    fun clockAlpha(): Float {
        return Math.max(0f, 1f - scroll!!.getScrollY() / (shelfH * 0.4f))
    }

    fun onTileFocused(index: Int) {
        focusedIndex = index
        val cols = Math.max(1, currentDockCols)
        val dock = hasDock() && index < cols
        setHeroShown(dock && !heroItems!!.isEmpty())
        val row = index / cols
        scrollToRow(row)
        handler.removeCallbacks(shelfUpdate)
        handler.postDelayed(shelfUpdate, 90)
    }

    /**
     * Row tops come from the fixed grid geometry rather than getTop(), so this also works right
     * after buildGrid() (e.g. while moving a card), before the new rows have been laid out.
     * Uses an explicit ObjectAnimator on scrollY instead of ScrollView.smoothScrollTo because
     * Android's ScrollView aborts smooth scroll and jumps immediately if called twice within 250ms.
     */
    fun scrollToRow(row: Int) {
        val rowH = tileH + dp(TvGrid.ROW_GAP.toFloat())
        val rowTop = if (!hasDock())
            shelfH + row * rowH
        else if (row == 0)
            shelfH
        else
            shelfH + tileH + 2 * dockPadV + dockGapBelow() + (row - 1) * rowH
        val gridTop = dp(30f) + dockPadV + rowH
        val target = Math.max(0, if (row == 0) 0 else rowTop - gridTop)
        if (dockRow != null && dockRow!!.getParent() is View) {
            val tray = dockRow!!.getParent() as View
            val offset = if (row == 0) 0 else TvGrid.peekOffset(dockPadV, unit)
            tray.animate().translationY(offset.toFloat()).setDuration(220).setInterpolator(EASE).start()
        }
        val cur = scroll!!.getScrollY()
        if (scrollAnim != null) {
            scrollAnim!!.cancel()
            scrollAnim = null
        }
        if (Math.abs(cur - target) <= 2) {
            scroll!!.scrollTo(0, target)
            return
        }
        scrollAnim = ObjectAnimator.ofInt(scroll, "scrollY", cur, target)
        scrollAnim!!.setDuration(380)
        scrollAnim!!.setInterpolator(EASE)
        scrollAnim!!.start()
    }

    fun updateShelf(a: AppEntry) {
        shelfEntry = a
    }

    fun focusIndex(i: Int) {
        var i = i
        if (tiles.isEmpty()) return
        i = Math.max(0, Math.min(i, tiles.size - 1))
        tiles.get(i).requestFocus()
        focusedIndex = i
        updateShelf(shown.get(i))
        val cols = Math.max(1, currentDockCols)
        val row = i / cols
        if (content.isLayoutRequested()) {
            scroll!!.post({ scrollToRow(row) })
        }
    }

    fun goTop() {
        if (Scenes.isScenesLook(this) && sceneHome != null) {
            sceneHome!!.focusDock(sceneHome!!.focusedDockIdx)
            return
        }
        focusIndex(focusedIndex)
    }

    fun currentKey(): String? {
        return if (focusedIndex >= 0 && focusedIndex < shown.size) shown.get(focusedIndex).key else null
    }

    fun indexOfKey(key: String?): Int {
        for (j in shown.indices) if (shown.get(j).key == key) return j
        return -1
    }

    // ---------------------------------------------------------------- folder of hidden apps

    fun folderEntry(): AppEntry {
        val f = AppEntry()
        f.key = FOLDER_KEY
        f.label = I18n.s(this, "Other Apps", "Diğer Uygulamalar")
        f.color = -0xc5c5c4
        f.banner = BitmapDrawable(getResources(), folderArt())
        f.icon = f.banner
        return f
    }

    /** Folder card: dark glass gradient, 3x3 app-grid glyph, title and hidden-app count. */
    fun folderArt(): Bitmap {
        val w = 360
        val h = 216
        val b = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val c = Canvas(b)
        val p = Paint(Paint.ANTI_ALIAS_FLAG or Paint.DITHER_FLAG)
        // tvOS system-icon style: a vivid vertical gradient, white glyph, no words.
        p.setShader(LinearGradient(0f, 0f, 0f, h.toFloat(), -0x91840e, -0xc5c038, Shader.TileMode.CLAMP))
        c.drawRect(0f, 0f, w.toFloat(), h.toFloat(), p)
        p.setShader(null)

        val cell = 28
        val gapPx = 11
        val grid = cell * 3 + gapPx * 2
        val gx = (w - grid) / 2f
        val gy = (h - grid) / 2f
        val sh = Paint(Paint.ANTI_ALIAS_FLAG)
        sh.setColor(0x33000000)
        sh.setMaskFilter(android.graphics.BlurMaskFilter(6f, android.graphics.BlurMaskFilter.Blur.NORMAL))
        p.setColor(Color.WHITE)
        for (i in 0..8) {
            val x = gx + (i % 3) * (cell + gapPx)
            val y = gy + (i / 3) * (cell + gapPx)
            c.drawRoundRect(x, y + 3, x + cell, y + cell.toFloat() + 3f, 8f, 8f, sh)
            c.drawRoundRect(x, y, x + cell, y + cell, 8f, 8f, p)
        }
        return b
    }

    fun backdropSharp(e: AppEntry, w: Int, h: Int): Bitmap {
        val b = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val c = Canvas(b)
        c.drawColor(if (e.hasBanner()) -0xe3e3e2 else e.color)
        val d = if (e.hasBanner()) e.banner(getResources()) else e.icon
        if (d != null) {
            val old = d.copyBounds()
            if (e.hasBanner()) {
                d.setBounds(0, 0, w, h)
            } else {
                val s = h * 6 / 10
                d.setBounds((w - s) / 2, (h - s) / 2, (w + s) / 2, (h + s) / 2)
            }
            d.draw(c)
            d.setBounds(old)
        }
        return b
    }

    fun enterFolder() {
        if (effectiveOtherApps.isEmpty()) return
        animateGridSwap({
            folderMode = true
            setHeroShown(false)
            switcher!!.setAlpha(0f)
            weatherCard!!.setAlpha(0f)
            shelfEmpty.setAlpha(0f)
            buildGrid()
            shelfEntry = null
            scroll!!.scrollTo(0, 0)
            focusIndex(0)
        })
    }

    fun exitFolder() {
        animateGridSwap({
            folderMode = false
            switcher!!.animate().alpha(1f).setDuration(250).start()
            weatherCard!!.animate().alpha(weatherAlpha()).setDuration(250).start()
            buildGrid()
            shelfEntry = null
            val i = indexOfKey(FOLDER_KEY)
            focusIndex(if (i >= 0) i else 0)
        })
    }

    /** Quick zoom-through between home and folder, so it reads as "opening" the folder. */
    fun animateGridSwap(swap: Runnable) {
        scroll!!.animate().alpha(0f).scaleX(0.94f).scaleY(0.94f).setDuration(140).setInterpolator(EASE)
            .withEndAction({
                swap.run()
                scroll!!.setScaleX(1.04f)
                scroll!!.setScaleY(1.04f)
                scroll!!.animate().alpha(1f).scaleX(1f).scaleY(1f).setDuration(260).setInterpolator(EASE)
                    .withEndAction(null).start()
            }).start()
    }

    // ---------------------------------------------------------------- keys

    public override fun dispatchKeyEvent(ev: KeyEvent?): Boolean {
        if (ev?.action == KeyEvent.ACTION_DOWN) homeWake.cancel()
        if (ev?.action == KeyEvent.ACTION_UP) usbTiles.afterInteraction()
        if (ambientShowcase) {
            if (ev == null) return true
            val action = ev.getAction()
            val code = ev.getKeyCode()
            if (action == KeyEvent.ACTION_DOWN) {
                if ((android.os.SystemClock.uptimeMillis() - ambientEnterTime > 600L && ev.getRepeatCount() == 0)) {
                    ambientDownKeys.add(code)
                }
                return true
            }
            if (action == KeyEvent.ACTION_UP) {
                if (ambientDownKeys.remove(code)) {
                    exitAmbientShowcase()
                }
                return true
            }
            return true
        }
        if (!replayingBack && PowerService.instance == null && ButtonMapper.handleKeyEvent(this, ev)) {
            return true
        }
        // Idle full-screen carousel: the first press only brings the Home Screen back.
        if (idle) {
            if (ev!!.getAction() == KeyEvent.ACTION_DOWN) {
                exitIdle()
                swallowUp = true
            }
            return true
        }
        if (swallowUp && ev!!.getAction() == KeyEvent.ACTION_UP) {
            swallowUp = false
            return true
        }
        resetIdle()
        if (RecentAppsOverlay.routeKey(this, ev)) return true
        if (!replayingBack) navSound(this, ev) // a replayed Back already clicked
        if (search != null && pickerLayer === search!!.layer && menuLayer == null) {
            return search!!.dispatch(ev) || super.dispatchKeyEvent(ev)
        }
        if (pickerLayer == null && menuLayer == null && moveIndex < 0 && keyboardSearch(ev)) return true
        if (pickerLayer == null && menuLayer == null && moveIndex < 0 && holdBackSearch(ev)) return true
        if (ev!!.getKeyCode() == KeyEvent.KEYCODE_SEARCH && pickerLayer == null && menuLayer == null && moveIndex < 0) {
            // The remote's search/mic button: open Search and start listening, like tvOS's Siri button.
            if (ev.getAction() == KeyEvent.ACTION_UP) {
                openVoiceSearch()
            }
            return true
        }
        if (pickerLayer != null && menuLayer == null) {
            val pk = ev.getKeyCode()
            val pd = ev.getAction() == KeyEvent.ACTION_DOWN
            if (pk == KeyEvent.KEYCODE_BACK) {
                if (!pd) {
                    val parent = pickerLayer!!.getTag()
                    if (parent is Runnable)
                        (parent as Runnable).run()
                    else if (parent is Int)
                        showControlCenter(parent as Int)
                    else
                        closeProfilePicker()
                }
                return true
            }
            if (pk == KeyEvent.KEYCODE_MENU) {
                if (!pd) profileMenu(getCurrentFocus())
                return true
            }
            if ((
                pk == KeyEvent.KEYCODE_DPAD_UP || pk == KeyEvent.KEYCODE_DPAD_DOWN ||
                    pk == KeyEvent.KEYCODE_DPAD_LEFT || pk == KeyEvent.KEYCODE_DPAD_RIGHT
                )
            ) {
                if (pd) pickerMove(pk)
                return true
            }
            return super.dispatchKeyEvent(ev)
        }
        if (menuLayer != null) {
            val mk = ev.getKeyCode()
            if (ev.action == KeyEvent.ACTION_DOWN && ev.isLongPress &&
                (mk == KeyEvent.KEYCODE_DPAD_CENTER || mk == KeyEvent.KEYCODE_ENTER)) {
                val tile = currentFocus as? AppTile
                if (tile != null && tile.performLongClick()) {
                    tile.cancelLongPress()
                    tile.isPressed = false
                    swallowUp = true
                    return true
                }
            }
            if ((
                mk == KeyEvent.KEYCODE_BACK || mk == KeyEvent.KEYCODE_MENU || mk == KeyEvent.KEYCODE_ESCAPE ||
                    (menuParent != null && mk == KeyEvent.KEYCODE_DPAD_LEFT)
                )
            ) {
                if (ev.getAction() == KeyEvent.ACTION_UP) {
                    val parent = menuParent
                    closeMenu()
                    if (parent != null && (mk == KeyEvent.KEYCODE_BACK || mk == KeyEvent.KEYCODE_DPAD_LEFT)) parent.run()
                }
                return true
            }
            return super.dispatchKeyEvent(ev)
        }
        if (Scenes.isScenesLook(this) && sceneHome != null) {
            if (sceneHome!!.dispatchKey(ev)) return true
            return super.dispatchKeyEvent(ev)
        }
        if (heroKeys(ev)) return true
        val k = ev.getKeyCode()
        val down = ev.getAction() == KeyEvent.ACTION_DOWN

        if (moveIndex >= 0) {
            if (k == KeyEvent.KEYCODE_MENU) {
                if (!down) crossedApp?.let { target ->
                    val selected = apps.getOrNull(moveIndex) ?: return@let
                    endMove()
                    if (target.members != null) HomeFolders.join(this, target, selected)
                    else HomeFolders.join(this, selected, target)
                }
                return true
            }
            val delta = HomeNavigation.move(k, currentDockCols)
            if (delta == 0) return super.dispatchKeyEvent(ev)
            if (down) {
                if (delta == HomeNavigation.END_MOVE)
                    endMove()
                else
                    moveTo(moveIndex + delta)
            }
            return true
        }
        if (k == KeyEvent.KEYCODE_MENU) {
            if (!down) {
                val i = tiles.indexOf(getCurrentFocus())
                if (i >= 0 && FOLDER_KEY != shown.get(i).key) showOptions(i)
            }
            return true
        }
        if (k == KeyEvent.KEYCODE_BACK) {
            if (!down) {
                if (folderMode)
                    exitFolder()
                else
                    goTop()
            }
            return true
        }
        return super.dispatchKeyEvent(ev)
    }

    public override fun dump(prefix: String, fd: java.io.FileDescriptor?, out: java.io.PrintWriter, args: Array<out String>?) {
        super.dump(prefix, fd, out, args)
        out.println(prefix + "Home search open=" + (search != null) + " voice=" + (search?.mic != null) +
            " listening=" + (search?.listening == true))
        search?.catalogs?.dump(prefix, out)
        if (search != null) out.println(prefix + "Catalog posters=" + search!!.posterCount +
            " sheet=" + (search!!.sheet != null))
        out.println(prefix + "App setting focus=" + PowerService.focusResult)
        out.println(prefix + "TV assist active=" + TvAssist.active(this) + " signals=" + TvAssist.signals +
            " dictation=" + (search?.voiceStatus ?: "closed") + " panel=" + TvAssist.phase +
            " backMs=" + TvAssist.closedAt + " elapsedMs=" + TvAssist.elapsed)
        for (id in android.view.InputDevice.getDeviceIds()) {
            val device = android.view.InputDevice.getDevice(id) ?: continue
            if (device.isVirtual) continue
            val keys = device.hasKeys(KeyEvent.KEYCODE_ASSIST, KeyEvent.KEYCODE_VOICE_ASSIST, KeyEvent.KEYCODE_SEARCH)
            if (keys.any { it }) out.println(prefix + "Assist keys device=" + id + " assist=" + keys[0] +
                " voice=" + keys[1] + " search=" + keys[2])
        }
        val dots = IntArray(HomePlan.PLAYING + 1)
        val ports = IntArray(HomePlan.DISCONNECTED + 1)
        for (view in currentAppTiles()) if (view is AppTile) {
            if (view.entry?.inputTile == null) dots[view.indicator]++ else ports[view.indicator]++
        }
        out.println(prefix + "Tile indicators apps=" + appSignals.appsEnabled + " hdmi=" + appSignals.hdmiEnabled +
            " portListeners=" + currentAppTiles().count { it is AppTile && it.hdmiSignal != null })
        out.println(prefix + "Home HDMI connected=" + ports[HomePlan.PLAYING] +
            " standby=" + ports[HomePlan.PAUSED] + " disconnected=" + ports[HomePlan.DISCONNECTED] +
            " unknown=" + ports[HomePlan.OFF] + " usb=" + usbTiles.entries.size)
        out.println(prefix + "Home indicators source=" + appSignals.source + " marked=" + (dots.sum() - dots[0]) +
            " resident=" + dots[HomePlan.RESIDENT] + " working=" + dots[HomePlan.WORKING] +
            " paused=" + dots[HomePlan.PAUSED] + " playing=" + dots[HomePlan.PLAYING] +
            " shelf=" + (sceneHome?.shelfCards?.size ?: 0) + " returns=" + flight.returns)
        var packed = 0
        var raw = 0
        var count = 0
        var live = 0
        var layers = 0
        var layerRaw = 0
        var layerPacked = 0
        var iconRaw = 0
        var iconPacked = 0
        val icons = android.util.ArraySet<CustomMedia.Icon>()
        for (e in all.values) {
            if (e.customArtwork != null) {
                val size = e.customArtwork!!.pixels.packedBytes()
                if (size != 0 && icons.add(e.customArtwork)) {
                    iconRaw += e.customArtwork!!.bytes
                    iconPacked += size
                }
            }
            for (i in 0..1) {
                val layer = if (i == 0) e.plate else if (e.symbol == null) null else e.symbol!!.pixels
                val size = if (layer == null) 0 else layer.packedBytes()
                if (size == 0) continue
                layers++
                layerRaw += layer!!.width * layer.height * 4
                layerPacked += size
            }
            if (e.flat == null) continue
            count++
            raw += e.flat!!.rawSize()
            packed += e.flat!!.size
            if (e.restored != null && e.restored!!.get() != null) live++
        }
        out.println(
            (
                prefix + "Flat banners count=" + count + " raw=" + raw + " packed=" + packed +
                    " live=" + live
                )
        )
        out.println(prefix + "Packed custom icons count=" + icons.size + " raw=" + iconRaw + " packed=" + iconPacked)
        out.println(
            (
                prefix + "Focus layers count=" + layers + " raw=" + layerRaw +
                    " packed=" + layerPacked + " warmMarks=" + dockLifts.warmMarkBytes() +
                    " warmFaces=" + dockLifts.warmFaceBytes()
                )
        )
        out.println(prefix + "Dictionary " + I18n.dictionaryStats())
        if (sceneHome != null) sceneHome!!.sceneView.dumpMemory(prefix, out)
    }

    fun loadApps() {
        ++searchRevision
        if (compaction != null) compaction!!.cancel()
        dockLifts.clear()
        all.clear()
        apps.clear()
        savedAppOrder = null
        otherApps.clear()
        hiddenApps.clear()
        val pm = getPackageManager()
        val hasSettings: Boolean
        val sample = Bitmap.createBitmap(16, 16, Bitmap.Config.ARGB_8888)
        val colors = IntArray(16 * 16)
        try {
            hasSettings = LaunchCatalog.visit(
                this,
                pm,
                { info, leanback -> addResolved(pm, info, leanback, sample, colors) }
            )
        } finally
        {
            sample.recycle()
        }
        if (!hasSettings) addSettingsEntry(pm)
        if (com.dmamontov.tvoshome.present.Presenter.enabled(this)) addPresentEntry()
        loadedInputRevision = InputTile.revision(this)
        val inputPrefs = Inputs.prefs(this)
        // Search indexes configured ports through their app card, only once.
        inputs = Inputs.list(this).filter { port ->
            val tile = InputTile.read(inputPrefs, port)
            if (tile != null) addInputEntry(tile)
            tile == null
        }
        if (InputTile.showAirPlay(this)) {
            all[InputTile.AIRPLAY_KEY] = AppEntry().apply {
                key = InputTile.AIRPLAY_KEY
                label = "AirPlay"
                defaultLabel = label
                system = true
                color = InputArtwork.AIRPLAY_COLOR or Color.BLACK
                launch = Intent(this@MainActivity, AirPlayActivity::class.java)
            }
        }
        val icons = CustomMedia.Icons(this)
        for (e in all.values) {
            if (e.key == InputTile.AIRPLAY_KEY) {
                e.generated = true
                e.banner = BitmapDrawable(resources, InputArtwork.airPlay(this).banner(e))
                continue
            }
            val custom = icons.find(e.editKey, e.pkg)
            val banner = if (custom == null) null else custom.banner(e.color)
            if (banner != null) {
                e.customArtwork = custom
                e.generated = true
                e.icon = null
                e.banner = BitmapDrawable(getResources(), banner)
                continue
            }
            if (e.inputTile != null) {
                e.generated = true
                e.banner = BitmapDrawable(getResources(), InputArtwork(this, e.inputTile!!.preset).banner(e))
                e.icon = e.banner
                continue
            }
            val mark = TvArtwork.wordmark(e.pkg, e.banner, e)
            if (mark != null) {
                e.generated = true
                e.banner = BitmapDrawable(getResources(), mark)
            } else if (e.banner == null || TVOS_CARD_PKGS.contains(e.pkg)) {
                e.generated = true
                e.banner = BitmapDrawable(getResources(), tvosCard(e))
            }
            // The stock icon has supplied the tint and any fallback glyph.
            // Keep custom originals above for RecentMark. PackageManager may
            // share the stock drawable with another caller, so never recycle it.
            if (e.banner != null) e.icon = null
        }

        val hidden = prefs!!.getStringSet(PREF_HIDDEN, emptySet<String>())
        val other = prefs!!.getStringSet(PREF_OTHER, emptySet<String>())
        val pool = ArrayList<AppEntry>(all.size)
        for (e in all.values) {
            if (hidden!!.contains(e.key) || (e.pkg != null && hidden.contains(e.pkg))) {
                // A hidden app keeps its flat banner for Search and Recents.
                // Restoring it always reloads the app list and its focus layers.
                e.plate = null
                e.symbol = null
                hiddenApps.add(e)
            } else if (other!!.contains(e.key) || (e.pkg != null && other.contains(e.pkg))) {
                otherApps.add(e)
            } else {
                pool.add(e)
            }
        }
        Collections.sort<AppEntry>(hiddenApps, { x, y -> x.label!!.compareTo(y.label!!, ignoreCase = true) })
        Collections.sort<AppEntry>(otherApps, { x, y -> x.label!!.compareTo(y.label!!, ignoreCase = true) })

        // Keep platform case folding for labels. The catalog merges this default
        // ordering with the user's saved positions and first-assignment shortcuts.
        pool.sortWith { x, y ->
            val a = x.inputTile
            val b = y.inputTile
            when {
                x.key == InputTile.AIRPLAY_KEY -> if (y.key == x.key) 0 else 1
                y.key == InputTile.AIRPLAY_KEY -> -1
                a == null && b == null -> x.label!!.compareTo(y.label!!, ignoreCase = true)
                a == null -> -1
                b == null -> 1
                else -> InputTile.portOrder.compare(a.port, b.port)
            }
        }
        val saved = HomeFolders.project(this, pool, prefs!!.getString(PREF_ORDER, "").orEmpty())
        val scenes = Scenes.isScenesLook(this)
        val keys = arrayOfNulls<String>(pool.size)
        val flags = IntArray(keys.size)
        val slots = if (scenes && pool.any { it.inputTile != null || it.key == InputTile.AIRPLAY_KEY })
            Scenes.dockGrid(this, screenW, unit)!!.columns else COLS
        for (i in keys.indices) {
            val e = pool.get(i)
            keys[i] = e.key
            flags[i] = CatalogOrder.group(e) shl 3
            if (INPUTS_KEY == e.key) flags[i] = flags[i] or CatalogOrder.INPUTS
            if (e.key == PLAYSTATION_KEY) flags[i] = flags[i] or CatalogOrder.INPUT_TILE
            else if (e.inputTile != null || e.key == InputTile.AIRPLAY_KEY) flags[i] = flags[i] or CatalogOrder.GRID_TILE
            e.inDock = CatalogOrder.inDock(e)
            if (scenes && !e.inDock) flags[i] = flags[i] or CatalogOrder.SKIP_SLOT
        }
        for (index in CatalogOrder.order(keys, saved, keys.size, flags, slots)!!)
            apps.add(pool.get(index))
        savedAppOrder = CatalogOrder.snapshot(saved, apps)
        CatalogOrder.prepareExtras(apps, otherApps)
        compaction = ArtworkQueue(io)
        compaction!!.schedule(compactBanners)
    }

    /** Fallback Settings tile for TVs whose settings app has no home entry. */
    fun addSettingsEntry(pm: PackageManager) {
        val s = AppEntry()
        s.key = SETTINGS_KEY
        s.pkg = TV_SETTINGS
        s.defaultLabel = I18n.s(this, "Settings", "Ayarlar")
        s.label = getCustomAppName(this, s.key, s.pkg, s.defaultLabel)
        s.system = true
        s.launch = Intent(Settings.ACTION_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        try {
            s.banner = pm.getApplicationBanner(s.pkg!!)
            s.icon = pm.getApplicationIcon(s.pkg!!)
        } catch (e: PackageManager.NameNotFoundException) {
            s.icon = getDrawable(android.R.drawable.ic_menu_preferences)
        }

        s.color = -0xc5c5c4
        all.put(s.key!!, s)
    }

    fun isSettings(e: AppEntry): Boolean {
        return SETTINGS_KEY == e.key || TV_SETTINGS == e.pkg || PRESENT_KEY == e.key
    }

    private fun addInputEntry(tile: InputTile) {
        val e = AppEntry()
        e.inputTile = tile
        e.key = tile.key
        e.defaultLabel = tile.preset.label(this, tile.port)
        e.label = tile.label(this)
        e.system = true
        e.color = tile.preset.middle or Color.BLACK
        // Leave pkg null so the player cannot lend its watch history or uninstall action.
        e.launch = Inputs.channelIntent(tile.port)
        all[tile.key] = e
    }

    /** Inputs card: a graphite tvOS-style card with the input glyph; OK opens the input picker. */
    fun addInputsEntry() {
        val e = AppEntry()
        e.key = INPUTS_KEY
        e.pkg = getPackageName()
        e.defaultLabel = I18n.s(this, "Inputs", "Girişler")
        e.label = getCustomAppName(this, e.key, null, e.defaultLabel)
        e.system = true
        e.color = -0xb7b7b6
        val w = 360
        val h = 216
        val b = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val c = Canvas(b)
        val p = Paint(Paint.ANTI_ALIAS_FLAG or Paint.DITHER_FLAG)
        p.setShader(LinearGradient(0f, 0f, 0f, h.toFloat(), -0x91918d, -0xd3d3d2, Shader.TileMode.CLAMP))
        c.drawRect(0f, 0f, w.toFloat(), h.toFloat(), p)
        val g = Glyphs.get("input", (h * 0.5f).toInt(), Color.WHITE)
        c.drawBitmap(g!!, (w - g.getWidth()) / 2f, (h - g.getHeight()) / 2f, null)
        e.banner = BitmapDrawable(getResources(), b)
        e.icon = e.banner
        all.put(e.key!!, e)
    }

    /** Presentation tile (shown while Presentation mode is on): tvOS-style card. */
    fun addPresentEntry() {
        val e = AppEntry()
        e.key = PRESENT_KEY
        e.pkg = getPackageName()
        e.defaultLabel = I18n.s(this, "Presentation", "Sunum")
        e.label = getCustomAppName(this, e.key, null, e.defaultLabel)
        e.system = true
        e.color = -0xbc8f01
        e.launch = Intent(this, com.dmamontov.tvoshome.present.PresentationActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        val b = com.dmamontov.tvoshome.present.PresentIcon.banner(360, 216)
        e.banner = BitmapDrawable(getResources(), b)
        e.icon = e.banner
        all.put(e.key!!, e)
    }

    private fun addResolved(pm: PackageManager, ri: ResolveInfo, leanback: Boolean, sample: Bitmap, colors: IntArray) {
        val ai = ri.activityInfo
        val e = AppEntry()
        val cn = ComponentName(ai.packageName, ai.name)
        e.pkg = ai.packageName
        e.key = cn.flattenToShortString()
        e.defaultLabel = if (TV_SETTINGS == e.pkg)
            I18n.s(this, "Settings", "Ayarlar")
        else
            ri.loadLabel(pm).toString()
        e.label = getCustomAppName(this, e.key, e.pkg, e.defaultLabel)
        e.banner = if (leanback) ai.loadBanner(pm) else null
        val icon = ri.loadIcon(pm)
        e.color = tintFrom(icon, sample, colors)
        if (e.banner == null || TVOS_CARD_PKGS.contains(e.pkg)) e.icon = icon
        e.system = (ai.applicationInfo.flags and ApplicationInfo.FLAG_SYSTEM) != 0
        val launch = Intent(Intent.ACTION_MAIN)
            .setComponent(cn)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED)
        if (leanback) launch.addCategory(Intent.CATEGORY_LEANBACK_LAUNCHER)
        e.launch = launch
        all.put(e.key!!, e)
    }

    fun reload(focusKey: String?) {
        loadApps()
        if (folderMode && otherApps.isEmpty()) folderMode = false
        if (!Scenes.isScenesLook(this))
            buildGrid()
        else if (sceneHome != null) sceneHome!!.rebuildDock()
        shelfEntry = null
        if (Scenes.isScenesLook(this) && sceneHome != null) {
            sceneHome!!.focusDock(Math.min(sceneHome!!.focusedDockIdx, Math.max(0, sceneHome!!.dockTiles.size - 1)))
        } else {
            val i = if (focusKey == null) -1 else indexOfKey(focusKey)
            focusIndex(if (i >= 0) i else Math.min(focusedIndex, Math.max(0, shown.size - 1)))
        }
    }

    fun moveApp(from: Int, to: Int) {
        crossedApp = apps[to].takeIf { (it.members != null || HomeFolders.eligible(it)) && HomeFolders.eligible(apps[from]) }
        apps.add(to, apps.removeAt(from))
        val value = CatalogOrder.moved(savedAppOrder, apps, from, to)
        if (NativeCore.READY) savedAppOrder = if (savedAppOrder != null) value else CatalogOrder.snapshot(value, apps)
        prefs!!.edit().putString(PREF_ORDER, value).apply()
    }

    internal fun refreshFolderLayout(key: String?) {
        crossedApp = null
        val home = sceneHome
        if (home != null && Scenes.isScenesLook(this)) {
            home.hideShelfImmediate()
            home.rebuildDock()
            home.focusDock(home.dockEntries.indexOfFirst { it.key == key }.coerceAtLeast(0))
        } else {
            buildGrid()
            focusIndex(indexOfKey(key).coerceAtLeast(0))
        }
    }

    fun setOtherApp(a: AppEntry?, toOther: Boolean) {
        if (a == null) return
        val other = HashSet<String>(prefs!!.getStringSet(PREF_OTHER, emptySet<String>()).orEmpty())
        val hidden = HashSet<String>(prefs!!.getStringSet(PREF_HIDDEN, emptySet<String>()).orEmpty())
        if (toOther) {
            other.add(a.key!!)
            hidden.remove(a.key)
            if (a.pkg != null) hidden.remove(a.pkg)
        } else {
            other.remove(a.key)
            if (a.pkg != null) other.remove(a.pkg)
            hidden.remove(a.key)
            if (a.pkg != null) hidden.remove(a.pkg)
        }
        prefs!!.edit().putStringSet(PREF_OTHER, other).putStringSet(PREF_HIDDEN, hidden).apply()
        val i = focusedIndex
        loadApps()
        if (!toOther) {
            // Ensure restored app sits in the first dock row (top 10 non-settings apps)
            ensureInFirstDockRow(a.key)
        }
        if (folderMode && otherApps.isEmpty()) folderMode = false
        shelfEntry = null
        if (!Scenes.isScenesLook(this)) {
            buildGrid()
            focusIndex(Math.min(i, Math.max(0, shown.size - 1)))
        }
        toast(
            (
                a.label!! + (
                    if (toOther)
                        I18n.s(this, " moved to Other Apps", " Diğer Uygulamalar'a taşındı")
                    else
                        I18n.s(this, " is back on Home", " Ana Ekran'a geri döndü")
                    )
                )
        )
    }

    fun ensureInFirstDockRow(key: String?) {
        if (key == null) return
        var curIdx = -1
        var dockPos = 0
        var tenthRealIdx = -1
        for (idx in apps.indices) {
            val e = apps.get(idx)
            if (SETTINGS_KEY == e.key || TV_SETTINGS == e.pkg) continue
            if (dockPos == 9) tenthRealIdx = idx
            if (key == e.key) {
                curIdx = idx
                if (dockPos < 10) return // Already on first dock row!
            }
            dockPos++
        }
        if (curIdx >= 0 && tenthRealIdx >= 0 && curIdx > tenthRealIdx) {
            moveApp(curIdx, tenthRealIdx)
        }
    }

    fun setHidden(a: AppEntry?, hide: Boolean) {
        if (a == null) return
        val hidden = HashSet<String>(prefs!!.getStringSet(PREF_HIDDEN, emptySet<String>()).orEmpty())
        val other = HashSet<String>(prefs!!.getStringSet(PREF_OTHER, emptySet<String>()).orEmpty())
        if (hide) {
            hidden.add(a.key!!)
            other.remove(a.key)
            if (a.pkg != null) other.remove(a.pkg)
        } else {
            hidden.remove(a.key)
            if (a.pkg != null) hidden.remove(a.pkg)
            other.remove(a.key)
            if (a.pkg != null) other.remove(a.pkg)
        }
        prefs!!.edit().putStringSet(PREF_HIDDEN, hidden).putStringSet(PREF_OTHER, other).apply()
        val i = focusedIndex
        loadApps()
        if (folderMode && otherApps.isEmpty()) folderMode = false
        shelfEntry = null
        if (!Scenes.isScenesLook(this)) {
            buildGrid()
            focusIndex(Math.min(i, Math.max(0, shown.size - 1)))
        }
        toast(
            (
                a.label!! + (
                    if (hide)
                        I18n.s(
                            this,
                            " hidden (Settings > Apps > Hidden apps)",
                            " gizlendi (Ayarlar > Uygulamalar > Gizlenen uygulamalar)"
                        )
                    else
                        I18n.s(this, " is back on Home", " Ana Ekran'a geri döndü")
                    )
                )
        )
    }

    fun registerPackageReceiver() {
        pkgReceiver = object : BroadcastReceiver() {
            public override fun onReceive(c: Context, i: Intent) {
                if (i.getData() != null) RecentCapture.forget(i.getData()!!.getSchemeSpecificPart())
                handler.removeCallbacks(reloadRun)
                handler.postDelayed(reloadRun, 600)
            }
        }
        val f = IntentFilter()
        f.addAction(Intent.ACTION_PACKAGE_ADDED)
        f.addAction(Intent.ACTION_PACKAGE_REMOVED)
        f.addAction(Intent.ACTION_PACKAGE_CHANGED)
        f.addAction(Intent.ACTION_PACKAGE_REPLACED)
        f.addDataScheme("package")
        if (Build.VERSION.SDK_INT >= 33) {
            registerReceiver(pkgReceiver, f, Context.RECEIVER_EXPORTED)
        } else {
            registerReceiver(pkgReceiver, f)
        }
    }

    // ---------------------------------------------------------------- options

    fun promptRenameApp(a: AppEntry?, onDone: Runnable?) {
        if (a == null) return
        val `in` = android.widget.EditText(this)
        `in`.setSingleLine(true)
        `in`.setText(if (a.label != null) a.label else "")
        `in`.setSelection(`in`.getText().length)
        val box = FrameLayout(this)
        val pad = dp(16f)
        box.setPadding(pad, pad / 2, pad, 0)
        box.addView(`in`)

        val fallback = if ((a.defaultLabel != null && !a.defaultLabel!!.isEmpty())) a.defaultLabel else a.label
        val b = TvDialog(this)
            .setTitle(I18n.s(this, "Rename App", "Uygulamayı Yeniden Adlandır"))
            .setView(box)
            .setPositiveButton(I18n.s(this, "Save", "Kaydet"), { d, w ->
                var n = `in`.getText().toString().trim({ it <= ' ' })
                if (n.length > 32) n = n.substring(0, 32)
                if (n.isEmpty() || (fallback != null && n == fallback)) {
                    setCustomAppName(this, a.editKey, a.pkg, "")
                    a.label = fallback
                } else {
                    setCustomAppName(this, a.editKey, a.pkg, n)
                    a.label = n
                }
                ++searchRevision
                if (onDone != null) onDone.run()
            })
            .setNegativeButton(I18n.s(this, "Cancel", "İptal"), { d, w -> if (onDone != null) onDone.run() })
            .setOnCancelListener({ d -> if (onDone != null) onDone.run() })

        if (hasCustomAppName(this, a.editKey, a.pkg)) {
            b.setNeutralButton(I18n.s(this, "Reset", "Sıfırla"), { d, w ->
                setCustomAppName(this, a.editKey, a.pkg, "")
                if (fallback != null) a.label = fallback
                ++searchRevision
                if (onDone != null) onDone.run()
            })
        }

        val dlg = b.show()
        Ui.setupDialogEditText(`in`, dlg)
        `in`.requestFocus()
    }

    fun promptChangeAppIcon(a: AppEntry?, onDone: Runnable?) {
        if (a == null) return
        CustomMedia.editIcon(this, a.editKey, a.pkg, a.label, a.color) {
            sceneHome?.invalidateAppLogoCache(a)
            onDone?.run()
        }
    }

    fun showOptions(index: Int) {
        val a = shown.get(index)
        if (a.usbRoot != null) return
        val tile = tiles.get(index)
        val plan = MenuPlan.apps(a, false, isSettings(a), folderMode, !folderMode)
        showMenu(tile, a.label, plan, { action ->
            when (action) {
                MenuPlan.OPEN -> launchAnimated(tile, a)
                MenuPlan.GROUP, MenuPlan.ADD -> HomeFolders.choose(this, a)
                MenuPlan.DISSOLVE -> HomeFolders.dissolve(this, a)
                MenuPlan.RENAME -> if (a.members != null) HomeFolders.rename(this, a) else promptRenameApp(a, { reload(a.key) })
                MenuPlan.ICON -> promptChangeAppIcon(a, { reload(a.key) })
                MenuPlan.SHOW -> setOtherApp(a, false)
                MenuPlan.OTHER -> setOtherApp(a, true)
                MenuPlan.MOVE -> startMove(index)
                MenuPlan.HIDE -> setHidden(a, true)
                MenuPlan.INFO -> startSafe(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:" + a.pkg!!)))
                MenuPlan.UNINSTALL -> startSafe(Intent(Intent.ACTION_DELETE, Uri.parse("package:" + a.pkg!!)))
                MenuPlan.RESET -> {
                    prefs!!.edit().remove(PREF_ORDER).apply()
                    reload(a.key)
                }
            }
        })
    }

    // ---------------------------------------------------------------- Control Center

    /** Weather and Control Center share a lightly softened, dimmed copy of Home. */
    private fun addPanelShade(layer: FrameLayout, shared: PanelBackdrop? = null) {
        if (shared != null) {
            // The previous tab detached this drawable before the new one
            // acquired it. Home and the hidden status row have not changed.
            layer.background = shared
            return
        }
        val status = if (Scenes.isScenesLook(this) && sceneHome != null) sceneHome!!.topRightRow else clockBox
        val settling = !status!!.hasFocus() && pickerLayer == null
        if (status.getVisibility() == View.VISIBLE) {
            status.clearAnimation()
            hiddenUnderSearch.add(status)
            status.setVisibility(View.INVISIBLE)
        }
        val w = Math.max(2, Math.min(480, screenW / 4))
        val h = Math.max(2, Math.round(w * screenH / screenW.toFloat()))
        val bg = PanelBackdrop(w, h)
        if (!bg.render(layer is WeatherLayer)) {
            layer.setBackground(ControlPanelOverlay.shade())
            return
        }
        layer.setBackground(bg)
        // Opening from a tile can leave it raised until its focus animation ends.
        if (settling) handler.postDelayed({
            if (pickerLayer?.background === bg) refreshPanelBackdrop()
        }, 240)
    }

    fun refreshPanelBackdrop() {
        if (pickerLayer == null || !(pickerLayer!!.getBackground() is PanelBackdrop)) return
        val bg = pickerLayer!!.getBackground() as PanelBackdrop
        if (!bg.render(pickerLayer is WeatherLayer)) {
            val fallback = ControlPanelOverlay.shade()
            fallback.setAlpha(bg.getAlpha())
            pickerLayer!!.setBackground(fallback)
        }
    }

    // Filter the background in place at quarter resolution. Only the finished texture is
    // uploaded, and opening/closing animates its opacity without another blur.
    inner class PanelBackdrop(w: Int, h: Int) : BitmapDrawable(this@MainActivity.getResources(), Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)) {
        private val source: Canvas
        private val dim: Drawable = ControlPanelOverlay.shade()

        init {
            setFilterBitmap(true)
            source = Canvas(getBitmap())
            dim.setBounds(0, 0, w, h)
        }

        private val filter = android.graphics.PaintFlagsDrawFilter(0, Paint.FILTER_BITMAP_FLAG)

        override fun draw(canvas: Canvas) {
            if (alpha != 0) super.draw(canvas)
        }

        public override fun setAlpha(alpha: Int) {
            // Re-record Home at both ends of the opaque interval. Keep the
            // scene itself visible so its clock and photo rotation continue.
            if ((getAlpha() == 255) != (alpha == 255)) root!!.invalidate()
            super.setAlpha(alpha)
        }

        fun render(forecast: Boolean): Boolean {
            val sample = getBitmap()
            sample.setHasAlpha(true)
            sample.eraseColor(Color.TRANSPARENT)
            val save = source.save()
            try {
                source.drawFilter = filter
                source.scale(sample.getWidth() / screenW.toFloat(), sample.getHeight() / screenH.toFloat())
                root!!.drawHome(source, forecast)
            } catch (unsupportedSoftwareDraw: RuntimeException) {
                return false
            } finally
            {
                source.restoreToCount(save)
                source.drawFilter = null
            }
            if (isBlank(sample)) return false
            PanelFilter.apply(sample, source)
            dim.draw(source)
            // Both filter paths have opaque output. Allow the GPU to skip
            // blending the whole background while the panel is stationary.
            sample.setHasAlpha(false)
            sample.prepareToDraw()
            invalidateSelf()
            return true
        }
    }

    // Keep a cell index instead of retaining a detached panel and all its views.
    private fun panelParent(): Int? {
        if (pickerLayer == null) return null
        val tag = pickerLayer!!.getTag()
        if (tag === CONTROL_CENTER) return Math.max(0, pickerCells!!.indexOf(getCurrentFocus()))
        return if (tag is Int) tag as Int else null
    }

    fun showControlCenter() {
        showControlCenter(0)
    }

    private fun showControlCenter(focusIndex: Int) {
        ControlPanelOverlay.dismiss()
        val changingTab = panelParent() != null
        val previous = getCurrentFocus()
        val shared = replacePanel(changingTab)
        if (!changingTab) popoverReturn = if (previous != null) previous else ccButton
        val layer = FrameLayout(this)
        layer.setClickable(true)
        layer.setClipChildren(false)
        addPanelShade(layer, shared)
        layer.setTag(CONTROL_CENTER)

        val cells = ArrayList<View>()
        val panel = ControlPanelOverlay.buildControlPanelView(
            this,
            screenW,
            screenH,
            unit,
            glassSource,
            cells,
            {
                val anchor = popoverReturn
                if (ControlPanelOverlay.launchCustomAction(this, ControlPanelOverlay.ACTION_INPUTS))
                    closeProfilePicker()
                else
                    showInputs(anchor)
            },
            { openHomeSettings(currentFocus) },
            {
                val anchor = if (Scenes.isScenesLook(this) && sceneHome != null) sceneHome!!.moonBtn else ccButton
                showSmoothingPicker(anchor)
            }
        )

        val plp = panel.getLayoutParams() as FrameLayout.LayoutParams
        plp.gravity = Gravity.TOP or Gravity.END
        layer.addView(panel, plp)

        root!!.addView(layer, match())
        pickerLayer = layer
        pickerCells = cells
        panel.reveal(layer, sceneHome != null && Scenes.isScenesLook(this), changingTab)
        if (!cells.isEmpty()) cells.get(if (focusIndex < cells.size) focusIndex else 0).requestFocus()
    }

    // ---------------------------------------------------------------- memory

    fun memoryUsed(): Float {
        val am = getSystemService<android.app.ActivityManager>(android.app.ActivityManager::class.java)
        val mi = android.app.ActivityManager.MemoryInfo()
        am.getMemoryInfo(mi)
        return if (mi.totalMem > 0) 1f - mi.availMem / mi.totalMem.toFloat() else 0f
    }

    fun memoryState(): String {
        return Math.round(memoryUsed() * 100).toString() + I18n.s(this, "% used  \u00b7  Clean", "% kullanımda  \u00b7  Temizle")
    }

    /** A thin usage bar under the Memory tile's text. */
    fun addMemoryBar(tile: View) {
        if (!(tile is LinearLayout) || (tile as LinearLayout).getChildCount() < 2) return
        val texts = (tile as LinearLayout).getChildAt(1)
        if (!(texts is LinearLayout)) return
        val track = FrameLayout(this)
        val tb = GradientDrawable()
        tb.setCornerRadius(dp(2f).toFloat())
        tb.setColor(0x40FFFFFF)
        track.setBackground(tb)
        memBarFill = View(this)
        val fb = GradientDrawable()
        fb.setCornerRadius(dp(2f).toFloat())
        fb.setColor(Color.WHITE)
        memBarFill!!.setBackground(fb)
        track.addView(memBarFill, FrameLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT))
        val lp = LinearLayout.LayoutParams(dp(78f), dp(4f))
        lp.topMargin = dp(4f)
        (texts as LinearLayout).addView(track, lp)
        track.post(Runnable({ this.updateMemoryBar() }))
    }

    fun updateMemoryBar() {
        if (memBarFill == null || memBarFill!!.getParent() == null) return
        val track = memBarFill!!.getParent() as View
        val used = memoryUsed()
        val lp = memBarFill!!.getLayoutParams()
        lp.width = Math.round(track.getWidth() * used)
        memBarFill!!.setLayoutParams(lp)
        (memBarFill!!.getBackground() as GradientDrawable).setColor(if (used > 0.85f) -0x60f6 else Color.WHITE)
    }

    /** Apps opened from Home recently, newest first (Android hides other apps' processes). */
    fun noteLaunched(pkg: String?) {
        if (pkg == null || pkg == getPackageName()) return
        if (!RecentAppsOverlay.recordAppUsed(this, pkg)) RecentAppsOverlay.updateCleanList(this, pkg, true)
    }

    fun recentApps(): List<String> {
        return Suggestions.installedRecent(this)
    }

    /**
     * Clean: close the apps you've opened since the last clean. With tvOS Home's accessibility switch on,
     * it presses Force stop on each app's info page (what you'd do by hand); otherwise Android is
     * asked to drop their background processes. The memory freed is measured.
     */
    fun cleanMemory() {
        RecentCapture.clearFrames()
        val am = getSystemService<android.app.ActivityManager>(android.app.ActivityManager::class.java)
        val apps = recentApps()
        if (apps.isEmpty()) {
            toast(I18n.s(this, "No apps to close", "Kapatılacak uygulama yok"))
            return
        }
        val before = availMem(am)
        for (pkg in apps) {
            try {
                am.killBackgroundProcesses(pkg)
            } catch (ignored: Exception) {
                // not allowed for this one
            }
        }
        val done = Runnable {
            getSharedPreferences("clean", Context.MODE_PRIVATE).edit().remove("recent").apply()
            val freed = Math.max(0, availMem(am) - before) / (1024 * 1024)
            updateMemoryBar()
            toast(
                I18n.s(
                    this,
                    "Closed " + apps.size + (if (apps.size == 1) " app" else " apps") + (if (freed > 0) " \u00b7 freed " + freed + " MB" else ""),
                    apps.size.toString() + " uygulama kapatıldı" + (if (freed > 0) " \u00b7 " + freed + " MB boşaltıldı" else "")
                )
            )
        }
        if (PowerService.instance != null) {
            closeProfilePicker()
            PowerService.forceStop(this, apps, { handler.postDelayed(done, 600) })
        } else {
            handler.postDelayed(done, 800)
        }
    }

    fun availMem(am: android.app.ActivityManager): Long {
        val mi = android.app.ActivityManager.MemoryInfo()
        am.getMemoryInfo(mi)
        return mi.availMem
    }

    fun wifiName(): String {
        try {
            val cm = getSystemService<android.net.ConnectivityManager>(android.net.ConnectivityManager::class.java)
            val nc = cm.getNetworkCapabilities(cm.getActiveNetwork())
            if (nc == null) return I18n.s(this, "Not Connected", "Bağlı Değil")
            if (nc.hasTransport(android.net.NetworkCapabilities.TRANSPORT_ETHERNET)) return "Ethernet"
            if (!nc.hasTransport(android.net.NetworkCapabilities.TRANSPORT_WIFI)) return I18n.s(this, "Connected", "Bağlı")
            val wm = getApplicationContext().getSystemService<android.net.wifi.WifiManager>(android.net.wifi.WifiManager::class.java)
            val ssid = wm.getConnectionInfo().getSSID()
            if (ssid == null || ssid.contains("unknown ssid")) return I18n.s(this, "Connected", "Bağlı")
            return ssid.replace("\"", "")
        } catch (e: Exception) {
            return I18n.s(this, "Connected", "Bağlı")
        }
    }

    fun audioOutput(): String {
        val am = getSystemService<android.media.AudioManager>(android.media.AudioManager::class.java)
        for (d in am.getDevices(android.media.AudioManager.GET_DEVICES_OUTPUTS)) {
            when (d.getType()) {
                android.media.AudioDeviceInfo.TYPE_BLUETOOTH_A2DP -> return d.getProductName().toString()
                android.media.AudioDeviceInfo.TYPE_HDMI_ARC, android.media.AudioDeviceInfo.TYPE_HDMI_EARC -> return "HDMI ARC"
                else -> {}
            }
        }
        return I18n.s(this, "TV Speakers", "TV Hoparlörü")
    }

    // ---------------------------------------------------------------- inputs

    /** Input picker under the status row: Control Center capsules, two columns. */
    fun showInputs(from: View?) {
        showCapsulePicker(PanelPicker.inputs(this), from)
    }

    private fun showCapsulePicker(page: PanelPicker?, from: View?) {
        if (page == null) return
        val nested = pickerLayer != null && pickerLayer!!.getTag() === CONTROL_CENTER
        val layer: FrameLayout?
        if (nested)
            layer = pickerLayer
        else {
            dropPicker()
            popoverReturn = if (from != null) from else (if (Scenes.isScenesLook(this) && sceneHome != null) sceneHome!!.moonBtn else ccButton)
            layer = FrameLayout(this)
            layer.setClickable(true)
            layer.setClipChildren(false)
            addPanelShade(layer)
        }
        val cells = ArrayList<View>()
        val clicks = arrayOfNulls<View.OnClickListener>(page.labels.size)
        for (i in page.labels.indices) {
            val action = page.actions[i]
            clicks[i] = View.OnClickListener { v ->
                if (pickerLayer !== layer || !page.accepts(v)) return@OnClickListener
                closeProfilePicker()
                if (action != null) action.run()
            }
        }
        val panel = ControlPanelOverlay.buildPicker(
            this,
            screenW,
            screenH,
            unit,
            glassSource,
            cells,
            page,
            clicks
        )
        val focus = cells.get(page.focus)
        if (nested) {
            val parent = layer!!.getChildAt(0) as PanelMotion
            val previous = pickerCells
            pickerCells = cells
            val back = parent.push(layer, panel, getCurrentFocus(), focus)
            layer.setTag({
                layer.setTag(CONTROL_CENTER)
                pickerCells = previous
                back.run()
            })
        } else {
            layer!!.addView(panel)
            root!!.addView(layer, match())
            pickerLayer = layer
            pickerCells = cells
            panel.reveal(layer, false, false)
            focus.requestFocus()
        }
    }

    fun showPowerPicker() {
        showCapsulePicker(PanelPicker.power(this), popoverReturn)
    }

    fun openHomeSettings(from: View?) {
        if (pickerLayer != null) closeProfilePicker()
        returningFromSettings = true
        openFromTile(from, Intent(this, SettingsActivity::class.java))
    }

    fun showSmoothingPicker(from: View?) {
        showCapsulePicker(PanelPicker.smoothing(this), from)
    }

    // ---------------------------------------------------------------- internet status

    /** Follows the default network; Android marks it "validated" once the internet is reachable. */
    fun watchNetwork() {
        updateNet()
        if (netCallback != null) return
        netCallback = object : android.net.ConnectivityManager.NetworkCallback() {
            public override fun onAvailable(n: android.net.Network) {
                handler.post(Runnable({ this@MainActivity.updateNet() }))
            }
            public override fun onLost(n: android.net.Network) {
                handler.post(Runnable({ this@MainActivity.updateNet() }))
            }
            public override fun onCapabilitiesChanged(n: android.net.Network, nc: android.net.NetworkCapabilities) {
                handler.post(Runnable({ this@MainActivity.updateNet() }))
            }
        }
        try {
            getSystemService<android.net.ConnectivityManager>(android.net.ConnectivityManager::class.java).registerDefaultNetworkCallback(netCallback!!)
        } catch (e: Exception) {
            netCallback = null
        }
    }

    fun updateNet() {
        if (netIcon == null) return
        val cm = getSystemService<android.net.ConnectivityManager>(android.net.ConnectivityManager::class.java)
        val nc = cm.getNetworkCapabilities(cm.getActiveNetwork())
        val state = if (nc == null)
            0
        else if (nc.hasCapability(android.net.NetworkCapabilities.NET_CAPABILITY_VALIDATED)) 2 else 1
        val eth = nc != null && nc.hasTransport(android.net.NetworkCapabilities.TRANSPORT_ETHERNET)
        var bars = 3
        if (nc != null && !eth) {
            try {
                val wm = getApplicationContext().getSystemService<android.net.wifi.WifiManager>(android.net.wifi.WifiManager::class.java)
                val level = android.net.wifi.WifiManager.calculateSignalLevel(wm.getConnectionInfo().getRssi(), 4)
                bars = if (level <= 1) 1 else if (level == 2) 2 else 3
            } catch (ignored: Exception) {
                // keep full bars
            }
        }
        val back = netState == 0 || netState == 1
        if (state == netState && eth == netEthernet && bars == netBars) return
        netState = state
        netEthernet = eth
        netBars = bars
        netIcon!!.setImageBitmap(netGlyph(state, eth, bars, dp(20f)))
        netIcon!!.setContentDescription(if (state == 2) "Online" else if (state == 1) "No internet" else "Offline")
        // Back online: refresh what needs the internet.
        if (state == 2) AirPlayGuard.check(this, back)
        if (state == 2 && back) {
            Weather.refresh(this, true, Runnable({ this.updateWeather() }))
            loadHero()
        }
    }

    /**
     * Apple-style network symbol, white only: Wi-Fi as a dot-wedge and two bands lit by signal
     * strength (unlit at 30%), or Ethernet; "!" beside it without internet (wifi.exclamationmark)
     * and a slash through dimmed bands with no network (wifi.slash).
     */
    fun netGlyph(state: Int, eth: Boolean, bars: Int, s: Int): Bitmap {
        val w = Math.round(s * 1.2f)
        val b = Bitmap.createBitmap(w, s, Bitmap.Config.ARGB_8888)
        val c = Canvas(b)
        val on = Color.WHITE
        val off = 0x4DFFFFFF
        if (eth && state != 0)
            drawEthernet(c, s.toFloat(), if (state == 2) on else off)
        else
            drawWifi(c, s.toFloat(), if (state == 2) bars else 0, on, off)
        val p = Paint(Paint.ANTI_ALIAS_FLAG)
        p.setColor(on)
        p.setStrokeCap(Paint.Cap.ROUND)
        if (state == 1) { // exclamation mark to the right
            p.setStrokeWidth(s * 0.13f)
            val x = s * 1.08f
            c.drawLine(x, s * 0.2f, x, s * 0.6f, p)
            c.drawCircle(x, s * 0.82f, s * 0.075f, p)
        } else if (state == 0) { // slash with a clear gap around it
            val cut = Paint(Paint.ANTI_ALIAS_FLAG)
            cut.setXfermode(android.graphics.PorterDuffXfermode(android.graphics.PorterDuff.Mode.CLEAR))
            cut.setStrokeCap(Paint.Cap.ROUND)
            cut.setStrokeWidth(s * 0.24f)
            c.drawLine(s * 0.12f, s * 0.1f, s * 0.9f, s * 0.92f, cut)
            p.setStrokeWidth(s * 0.1f)
            c.drawLine(s * 0.12f, s * 0.1f, s * 0.9f, s * 0.92f, p)
        }
        // Soft shadow behind everything, like the time's.
        val out = Bitmap.createBitmap(w, s, Bitmap.Config.ARGB_8888)
        val oc = Canvas(out)
        val sh = Paint(Paint.ANTI_ALIAS_FLAG)
        sh.setColorFilter(android.graphics.PorterDuffColorFilter(0x40000000, android.graphics.PorterDuff.Mode.SRC_IN))
        oc.drawBitmap(b, 0f, s * 0.05f, sh)
        oc.drawBitmap(b, 0f, 0f, null)
        return out
    }

    /** SF-style Wi-Fi: a wedge and two equal bands fanning 90 degrees from a point near the bottom. */
    fun drawWifi(c: Canvas, s: Float, lit: Int, on: Int, off: Int) {
        val cx = s * 0.5f
        val cy = s * 0.88f
        val rw = s * 0.24f
        val t = s * 0.15f
        val gap = s * 0.075f
        val p = Paint(Paint.ANTI_ALIAS_FLAG)
        p.setStrokeJoin(Paint.Join.ROUND)
        p.setStrokeWidth(s * 0.05f)
        p.setStyle(Paint.Style.FILL_AND_STROKE)
        val r = RectF()
        for (i in 0..2) {
            val path = android.graphics.Path()
            if (i == 0) {
                path.moveTo(cx, cy)
                r.set(cx - rw, cy - rw, cx + rw, cy + rw)
                path.arcTo(r, -135f, 90f)
            } else {
                val inner = rw + gap + (i - 1) * (t + gap)
                val outer = inner + t
                r.set(cx - outer, cy - outer, cx + outer, cy + outer)
                path.arcTo(r, -135f, 90f, true)
                r.set(cx - inner, cy - inner, cx + inner, cy + inner)
                path.arcTo(r, -45f, -90f)
            }
            path.close()
            // Unlit bands: drawn opaque on a faded layer so fill and rounded edge don't overlap.
            val dim = i >= lit
            if (dim) c.saveLayerAlpha(0f, 0f, c.getWidth().toFloat(), c.getHeight().toFloat(), Color.alpha(off))
            p.setColor(if (dim) (off or -0x1000000) else on)
            c.drawPath(path, p)
            if (dim) c.restore()
        }
    }

    /** Ethernet: three solid nodes joined by lines, drawn bolder to match the Wi-Fi weight. */
    fun drawEthernet(c: Canvas, s: Float, col: Int) {
        val p = Paint(Paint.ANTI_ALIAS_FLAG)
        p.setColor(col)
        p.setStrokeWidth(s * 0.09f)
        p.setStrokeCap(Paint.Cap.ROUND)
        val m = s * 0.5f
        c.drawLine(m, s * 0.36f, m, s * 0.52f, p)
        c.drawLine(s * 0.24f, s * 0.52f, s * 0.76f, s * 0.52f, p)
        c.drawLine(s * 0.24f, s * 0.52f, s * 0.24f, s * 0.64f, p)
        c.drawLine(s * 0.76f, s * 0.52f, s * 0.76f, s * 0.64f, p)
        val r = RectF(m - s * 0.15f, s * 0.08f, m + s * 0.15f, s * 0.36f)
        c.drawRoundRect(r, s * 0.06f, s * 0.06f, p)
        r.set(s * 0.09f, s * 0.62f, s * 0.39f, s * 0.9f)
        c.drawRoundRect(r, s * 0.06f, s * 0.06f, p)
        r.set(s * 0.61f, s * 0.62f, s * 0.91f, s * 0.9f)
        c.drawRoundRect(r, s * 0.06f, s * 0.06f, p)
    }

    /** Refresh button: fetch fresh recommendations and news, reload Continue Watching and weather. */
    fun refreshAll() {
        refreshButton!!.animate().cancel()
        refreshButton!!.setRotation(0f)
        refreshButton!!.animate().rotation(360f).setDuration(700).setInterpolator(EASE).start()
        Suggestions.changed(this)
        heroVersion = -1
        loadHero()
        Weather.refresh(this, true, Runnable({ this.updateWeather() }))
        toast("Refreshing")
    }

    fun enterLockScreen(fromExternal: Boolean) {
        lockScreenActive = true
        lockScreenFromExternal = fromExternal
        if (sceneHome != null) {
            sceneHome!!.sceneView.isLockScreenMode = true
        }
        enterAmbientShowcase()
    }

    /**
     * Built-in Ambient Mode fallback when the TV has no external Ambient Mode app installed:
     * hides the dock and Control Panel icon so the background scene, giant glass clock,
     * date, weather, and greeting are showcased full-screen. Any key press restores the UI.
     */
    fun enterAmbientShowcase() {
        ControlPanelOverlay.dismiss()
        closeProfilePicker()
        closeMenu()
        if (idle) exitIdle()
        handler.removeCallbacks(idleRunnable)
        handler.removeCallbacks(lockIdleRunnable)
        ambientShowcase = true
        ambientEnterTime = android.os.SystemClock.uptimeMillis()
        ambientDownKeys.clear()
        if (root != null) root!!.setKeepScreenOn(true)

        if (sceneHome != null) {
            sceneHome!!.sceneView.setVisibility(View.VISIBLE)
            sceneHome!!.sceneView.setGridCovered(false)
            sceneHome!!.sceneView.syncSettings()
            sceneHome!!.sceneView.start()
            updateWeather()
            sceneHome!!.overlay.animate().cancel()
            sceneHome!!.overlay.animate().alpha(0f).setDuration(320).setInterpolator(EASE)
                .withEndAction({
                    if (ambientShowcase && sceneHome != null) {
                        sceneHome!!.overlay.setVisibility(View.INVISIBLE)
                    }
                }).start()
        }
        if (!Scenes.isScenesLook(this)) {
            scroll!!.setVisibility(View.GONE)
            clockBox!!.setVisibility(View.GONE)
            if (weatherCard != null) weatherCard!!.setVisibility(View.GONE)
            if (switcher != null) switcher!!.setVisibility(View.GONE)
            heroInfo!!.setVisibility(View.GONE)
            heroDots!!.setVisibility(View.GONE)
            heroFront!!.setVisibility(View.GONE)
            heroBack!!.setVisibility(View.GONE)
        }
    }

    fun exitAmbientShowcase() {
        if (!ambientShowcase) return
        ambientShowcase = false
        val wasLock = lockScreenActive
        val wasExternal = lockScreenFromExternal
        lockScreenActive = false
        lockScreenFromExternal = false
        if (sceneHome != null && wasLock) {
            sceneHome!!.sceneView.isLockScreenMode = false
        }
        if (root != null) root!!.setKeepScreenOn(false)
        if (Scenes.isScenesLook(this)) {
            if (sceneHome != null) {
                sceneHome!!.overlay.animate().cancel()
                sceneHome!!.overlay.setVisibility(View.VISIBLE)
                sceneHome!!.overlay.setAlpha(0f)
                sceneHome!!.overlay.animate().alpha(1f).setDuration(260).setInterpolator(EASE).start()
                sceneHome!!.focusDock(sceneHome!!.focusedDockIdx)
            }
        } else {
            if (sceneHome != null) {
                sceneHome!!.overlay.animate().cancel()
                sceneHome!!.overlay.setAlpha(1f)
            }
            applyLookMode()
        }
        resetIdle()
        if (wasLock && wasExternal) {
            moveTaskToBack(true)
        }
    }

    /** Seconds without input before the dock slides away (Settings -> Home); 0 = never. */
    fun idleSeconds(): Int {
        var sec = Profiles.homePrefs(this).getInt("idle_sec", 20)
        // tvOS Home carousel chosen as the screensaver: it always takes over when idle.
        if (sec == 0 && !getSharedPreferences("screensaver", Context.MODE_PRIVATE).getBoolean("allow", true)) sec = 20
        return sec
    }

    fun resetIdle() {
        handler.removeCallbacks(idleRunnable)
        handler.removeCallbacks(lockIdleRunnable)
        val sec = idleSeconds()
        if (sec > 0 && resumed) handler.postDelayed(idleRunnable, sec * 1000L)
        val lockMin = Scenes.getLockIdleMinutes(this)
        if (lockMin > 0 && resumed && !ambientShowcase) {
            handler.postDelayed(lockIdleRunnable, lockMin * 60_000L)
        }
    }

    /**
     * No input for a while: the dock and grid slide down off screen, the weather card and tab bar
     * fade, and the carousel keeps playing full screen with its title and summary at the bottom.
     */
    fun enterIdle() {
        if ((
            idle || !resumed || !heroShown || heroItems!!.isEmpty() || continueMode() || folderMode ||
                pickerLayer != null || menuLayer != null || moveIndex >= 0
            )
        ) {
            resetIdle()
            return
        }
        idle = true
        idleScrollY = scroll!!.getTranslationY()
        idleInfoY = heroInfo!!.getTranslationY()
        idleDotsY = heroDots!!.getTranslationY()
        idleOverviewShown = heroOverview.getVisibility() == View.VISIBLE
        scroll!!.animate().cancel()
        scroll!!.animate().withLayer().translationY(screenH.toFloat()).alpha(0f).setDuration(900).setInterpolator(EASE)
            .setUpdateListener(null).start()
        heroInfo!!.animate().withLayer().translationY(0f).setDuration(900).setInterpolator(EASE).start()
        heroDots!!.animate().withLayer().translationY(dp(4f).toFloat()).setDuration(900).setInterpolator(EASE).start()
        weatherCard!!.animate().alpha(0f).setDuration(500).start()
        switcher!!.animate().alpha(0f).setDuration(500).start()
        heroButton.animate().alpha(0f).setDuration(300).start()
        heroOverview.animate().cancel()
        heroOverview.setVisibility(if (heroOverview.getText().length > 0) View.VISIBLE else View.GONE)
        heroOverview.animate().alpha(0.85f).setDuration(600).start()
        handler.removeCallbacks(heroAdvance)
        scheduleAdvance()
    }

    fun exitIdle() {
        if (!idle) return
        idle = false
        scroll!!.animate().cancel()
        scroll!!.animate().withLayer().translationY(idleScrollY).alpha(1f).setDuration(450).setInterpolator(EASE)
            .setUpdateListener(null).withEndAction(Runnable({ this.invalidateGlass() })).start()
        heroInfo!!.animate().withLayer().translationY(idleInfoY).setDuration(450).setInterpolator(EASE).start()
        heroDots!!.animate().withLayer().translationY(idleDotsY).setDuration(450).setInterpolator(EASE).start()
        weatherCard!!.animate().alpha(weatherAlpha()).setDuration(350).start()
        switcher!!.animate().alpha(if (folderMode) 0f else clockAlpha()).setDuration(350).start()
        if (shelfView.isFocused()) {
            heroButton.animate().alpha(1f).setDuration(300).start()
            handler.removeCallbacks(heroAdvance) // browsing by hand: no auto-advance
        }
        if (!idleOverviewShown && !heroIsNews()) {
            heroOverview.animate().alpha(0f).setDuration(200)
                .withEndAction({ heroOverview.setVisibility(View.GONE) }).start()
        }
        resetIdle()
    }

    fun weatherShown(): Boolean {
        return weatherCard != null && weatherCard!!.getVisibility() == View.VISIBLE && weatherAlpha() > 0.5f
    }

    fun weatherAlpha(): Float {
        return if (folderMode || pickerLayer is WeatherLayer) 0f else clockAlpha()
    }

    /** Shows the cached forecast (hidden when weather is off or nothing has loaded yet). */
    fun updateWeather() {
        if (weatherCard == null) return
        val d = Weather.cached(this, forecastCache)
        val scenes = Scenes.isScenesLook(this)
        val button = if (scenes) sceneHome!!.weatherBtn else classicWeatherBtn
        val shortcut = SceneHome.isWeatherShortcutEnabled(this) && Weather.enabled(this)
        if (!shortcut && button!!.isFocused()) {
            if (scenes)
                sceneHome!!.moonBtn!!.requestFocus()
            else
                refreshButton!!.requestFocus()
        }
        button!!.setVisibility(if (shortcut) View.VISIBLE else View.GONE)
        if (shortcut) button.setWeather(if (d != null && Weather.current(this)) d else null)
        if (pickerLayer is WeatherLayer) (pickerLayer as WeatherLayer).panel.setData(d)
        if (sceneHome != null) {
            if (d != null) {
                sceneHome!!.sceneView.setWeather(d.temp.toString() + "\u00b0", Weather.describe(this, d.code, d.day), d.code)
            } else {
                sceneHome!!.sceneView.setWeather(null, null, -1)
            }
        }
        val show = d != null && !scenes
        if (!show && weatherCard!!.isFocused()) focusTop()
        weatherCard!!.setVisibility(if (show) View.VISIBLE else View.GONE)
        weatherCard!!.setData(d)
        if (show && !weatherCard!!.isFocused()) weatherCard!!.setAlpha(weatherAlpha())
    }

    /** Animate the forecast independently from the shared backdrop. */
    private inner class WeatherLayer(val fromButton: Boolean) : FrameLayout(this@MainActivity) {
        val panel: WeatherView
        private var shade: ObjectAnimator? = null
        private var panelFade: ObjectAnimator? = null

        init {
            setClickable(true)
            setClipChildren(false)
            panel = WeatherView(this@MainActivity, true, unit * ForecastLayout.SCALE)
        }

        fun reveal() {
            // The forecast contains overlapping glass, text, icons and range bars.
            // Keep only this small surface cached until it leaves the window.
            val lp = panel.getLayoutParams()
            if ((
                Build.VERSION.SDK_INT <= 28 && isHardwareAccelerated() &&
                    lp.width.toLong() * lp.height <= 1024 * 1024
                )
            ) {
                panel.cacheArtwork(true)
            }
            shade = PanelMotion.revealShade(this)
            panel.setAlpha(0f)
            panel.setTranslationY((-dp(10f)).toFloat())
            panelFade = ObjectAnimator.ofFloat<View>(panel, View.ALPHA, 0f, 1f)
            panelFade!!.setDuration(200).start()
            panel.animate().scaleX(1f).scaleY(1f).translationY(0f).setDuration(245).setInterpolator(EASE).start()
        }

        fun collapse() {
            // Back can arrive mid-reveal. Start from the current opacity and scale.
            shade = PanelMotion.collapseShade(this, shade, forecast = true)
            panelFade!!.cancel()
            panel.animate().cancel()
            setDescendantFocusability(ViewGroup.FOCUS_BLOCK_DESCENDANTS)
            setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS)
            if (fromButton) panel.animate().scaleX(.91f).scaleY(.91f).translationY((-dp(10f)).toFloat())
            panel.animate().alpha(0f).setDuration(185)
                .setInterpolator(android.view.animation.AccelerateDecelerateInterpolator())
                .withEndAction({ root!!.removeView(this) }).start()
        }

        protected override fun onDetachedFromWindow() {
            if (shade != null) shade!!.cancel()
            if (panelFade != null) panelFade!!.cancel()
            panel.animate().cancel()
            panel.cacheArtwork(false)
            super.onDetachedFromWindow()
        }
    }

    /** Open from the status button, or from the overview at the left of Classic Home. */
    fun showWeather() {
        if (!Weather.enabled(this)) return
        val d = Weather.cached(this, forecastCache)
        val scenes = Scenes.isScenesLook(this)
        val button = if (scenes) sceneHome!!.weatherBtn else classicWeatherBtn
        val fromButton = button!!.isShown() && (scenes || button.isFocused())
        dropPicker()
        popoverReturn = if (fromButton) button else weatherCard
        val layer = WeatherLayer(fromButton)
        val panel = layer.panel
        if (Build.VERSION.SDK_INT >= 26) panel.setDefaultFocusHighlightEnabled(false)
        panel.setFocusable(true)
        Weather.refresh(this, d == null, Runnable({ this.updateWeather() }))
        panel.setData(d)
        panel.setOnClickListener({ v ->
            if (panel.data == null && !Weather.refreshing()) {
                Weather.refresh(this, true, Runnable({ this.updateWeather() }))
                panel.setData(null)
            }
        })
        val plp = FrameLayout.LayoutParams(
            Math.round(ForecastLayout.WIDTH * panel.u),
            Math.round(ForecastLayout.HEIGHT * panel.u),
            Gravity.TOP or (if (fromButton) Gravity.END else Gravity.START)
        )
        plp.topMargin = dp(ControlPanelOverlay.PANEL_TOP.toFloat())
        if (fromButton) {
            plp.rightMargin = dp(ControlPanelOverlay.PANEL_END.toFloat())
            val pos = IntArray(2)
            button.getLocationInWindow(pos)
            val center = pos[0] + button.getWidth() * button.getScaleX() / 2f
            panel.setPivotX(Math.max(0f, Math.min(plp.width.toFloat(), center - (screenW - plp.rightMargin - plp.width))))
            panel.setPivotY(0f)
            panel.setScaleX(.91f)
            panel.setScaleY(.91f)
        } else {
            plp.leftMargin = dp(ControlPanelOverlay.PANEL_END.toFloat())
        }
        // Measure the opening pivot before the shade hides the weather button.
        addPanelShade(layer)
        layer.addView(panel, plp)

        root!!.addView(layer, match())
        pickerLayer = layer
        pickerCells = ArrayList<View>()
        pickerCells!!.add(panel)
        if (weatherCard!!.getVisibility() == View.VISIBLE)
            weatherCard!!.animate().alpha(0f).setDuration(150).start()
        layer.reveal()
        panel.requestFocus()
    }

    fun addBlurredBackdrop(layer: FrameLayout, dim: Int) {
        val iv = ImageView(this)
        iv.setScaleType(ImageView.ScaleType.FIT_XY)
        // Display the pre-blurred wallpaper immediately while the full snapshot is processed.
        val bg = glassSource.get()
        if (bg != null && !bg.isRecycled()) {
            iv.setImageBitmap(bg)
            iv.setColorFilter(dim, PorterDuff.Mode.SRC_OVER)
        } else {
            iv.setBackgroundColor(dim)
        }
        iv.addOnAttachStateChangeListener(object : View.OnAttachStateChangeListener {
            public override fun onViewAttachedToWindow(v: View) {}
            public override fun onViewDetachedFromWindow(v: View) {
                if (backdropView === v) {
                    backdropView = null
                    cancelBackdrop()
                }
            }
        })
        backdropView = iv
        layer.addView(iv, match())
        updateBackdrop(iv, dim, false)
    }

    private fun cancelBackdrop() {
        val old = backdropJob
        if (old == null) return
        backdropJob = null
        // Once dequeued the worker owns the snapshot until its finally block.
        if (BACKDROP_WORKER.remove(old)) old.snapshot.recycle()
    }

    private fun updateBackdrop(iv: ImageView?, dim: Int, refresh: Boolean) {
        backdropDim = dim
        cancelBackdrop()
        val w = Math.max(2, Math.min(480, screenW / 4))
        val h = Math.max(2, Math.round(w * screenH / screenW.toFloat()))
        val snap = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(snap)
        canvas.scale(w / screenW.toFloat(), h / screenH.toFloat())
        try {
            if (sceneHome != null && Scenes.isScenesLook(this)) {
                // hideUnderOverlay makes Home invisible. Draw the destination scene directly,
                // without hiding the focused panel or sampling the previous crossfade frame.
                sceneHome!!.sceneView.drawCurrentFrame(canvas)
                if (sceneHome!!.overlay.isShown() || sceneLayers?.let { hiddenUnderSearch.contains(it) } == true) {
                    sceneHome!!.overlay.draw(canvas)
                }
            } else if (!refresh) {
                // The new layer is not attached yet.
                root!!.draw(canvas)
            } else {
                val bg = glassSource.get()
                if (bg != null && !bg.isRecycled()) {
                    canvas.drawBitmap(bg, null, Rect(0, 0, screenW, screenH), null)
                }
            }
        } catch (e: RuntimeException) {
            snap.recycle()
            return
        }

        if (iv !== backdropView || backdropJob != null) {
            snap.recycle()
            return
        }
        backdropJob = BackdropJob(this, snap, dim)
        BACKDROP_WORKER.execute(backdropJob)
    }

    private class BackdropJob(home: MainActivity, val snapshot: Bitmap, val dim: Int) : Runnable {
        val host: WeakReference<MainActivity>

        init {
            host = WeakReference<MainActivity>(home)
        }

        private fun current(): Boolean {
            val home = host.get()
            return home != null && home.backdropJob == this
        }

        public override fun run() {
            val blurred: Bitmap?
            try {
                if (!current()) return
                // Test alpha before blurring, which always writes opaque pixels.
                blurred = if (isBlank(snapshot))
                    null
                else
                    Ui.blur(snapshot, snapshot.getWidth() / 2, snapshot.getHeight() / 2, 4, 3)
            } finally
            {
                snapshot.recycle()
            }
            if (blurred != null && current()) {
                Canvas(blurred).drawColor(dim)
                blurred.prepareToDraw()
            }
            if ((!current() || !UI.post({ publish(blurred) })) && blurred != null) blurred.recycle()
        }

        private fun publish(blurred: Bitmap?) {
            val home = host.get()
            if (home == null || home.backdropJob != this || home.backdropView == null || home.isDestroyed()) {
                if (blurred != null) blurred.recycle()
                return
            }
            home.backdropJob = null
            if (blurred == null) return
            val iv = home.backdropView
            iv!!.clearColorFilter()
            iv.setBackground(null)
            iv.setImageBitmap(blurred)
        }

        companion object {
            private val UI: Handler = Handler(Looper.getMainLooper())
        }
    }

    /**
     * The wallpaper behind an open overlay changed: take its blurred backdrop again, so the blur
     * follows the new scene instead of staying on the one from the moment the overlay opened.
     */
    fun refreshBackdrop() {
        val iv = backdropView
        if (iv != null && iv.isAttachedToWindow()) updateBackdrop(iv, backdropDim, true)
    }

    /** Full-screen on wake, otherwise the profile tab of Control Center. */
    fun showProfilePicker(onWake: Boolean) {
        val parent = panelParent()
        val shared = replacePanel(!onWake && parent != null)
        if (onWake)
            popoverReturn = null
        else if (parent == null)
            popoverReturn = if (Scenes.isScenesLook(this) && sceneHome != null)
                (if (sceneHome!!.whoBar!!.isShown()) sceneHome!!.whoBar else sceneHome!!.moonBtn)
            else
                avatarView
        val layer = FrameLayout(this)
        layer.setClickable(true)
        layer.setClipChildren(false)
        if (onWake) {
            // An opaque, soft colour field stays stable across wallpaper rotations.
            val sky = GradientDrawable(
                GradientDrawable.Orientation.TL_BR,
                intArrayOf(-0x413525, -0x734a2d, -0x9f7651, -0x7f6051)
            )
            layer.setBackground(sky)
            val glow = View(this)
            val bloom = GradientDrawable(
                GradientDrawable.Orientation.TOP_BOTTOM,
                intArrayOf(-0xe3654, -0x5a082430, 0x0088B4D4)
            )
            bloom.setGradientType(GradientDrawable.RADIAL_GRADIENT)
            bloom.setGradientCenter(0.18f, 0.09f)
            bloom.setGradientRadius(screenH * 0.59f)
            glow.setBackground(bloom)
            layer.addView(glow, match())
        } else {
            layer.setTag(parent)
            addPanelShade(layer, shared)
        }
        layer.setContentDescription(
            if (onWake)
                I18n.s(this, "Who\u2019s Watching?", "Kim İzliyor?")
            else
                I18n.s(this, "Switch Profile", "Profil Değiştir")
        )

        profileAvatarSize = dp(87f)
        val ps = Profiles.list(this)
        val cur = Profiles.selection(this).id
        val cells = ArrayList<View>()
        for (p in ps) {
            val cell = profileCell(Profiles.avatar(this, p, profileAvatarSize), I18n.profileName(this, p.name), false, p.id == cur, onWake)
            cell.setTag(p.id)
            cell.setOnClickListener({ v ->
                switchProfile(p.id)
                popoverReturn = null
                closeProfilePicker()
            })
            // Long-press OK (like the Menu key): Change Emoji, Rename, Change Colour, Delete.
            cell.setOnLongClickListener({ v ->
                profileMenu(v)
                true
            })
            cells.add(cell)
        }
        if (ps.size < Profiles.MAX) {
            val add = profileCell(null, I18n.s(this, "Add User", "Kullanıcı Ekle"), true, false, onWake)
            add.setOnClickListener({ v ->
                askName(I18n.s(this, "New Profile", "Yeni Profil"), "", { name ->
                    if (Profiles.add(this, name) != null) {
                        refreshAvatar()
                        showProfilePicker(false)
                    }
                })
            })
            cells.add(add)
        }
        val content: View
        if (onWake) {
            val row = LinearLayout(this)
            row.setGravity(Gravity.CENTER)
            row.setClipChildren(false)
            val profileStep = TvGrid.controls(unit).start(2)
            for (cell in cells)
                row.addView(
                    cell,
                    LinearLayout.LayoutParams(
                        profileStep,
                        ViewGroup.LayoutParams.WRAP_CONTENT
                    )
                )
            layer.addView(
                row,
                FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                    Gravity.CENTER
                )
            )
            content = row
        } else {
            content = ControlPanelOverlay.profilePanel(this, cells)
            layer.addView(content)
        }
        profileAvatarSize = 0
        pickerCells = cells
        root!!.addView(layer, match())
        pickerLayer = layer
        if (onWake) {
            layer.setAlpha(0f)
            content.setScaleX(0.96f)
            content.setScaleY(0.96f)
            layer.animate().alpha(1f).setDuration(380).withEndAction({ hideUnderOverlay(layer) }).start()
            content.animate().scaleX(1f).scaleY(1f).setDuration(420).setInterpolator(EASE).start()
        } else {
            (content as PanelMotion).reveal(layer, true, parent != null)
        }
        var focus: View? = if (cells.isEmpty()) null else cells.get(0)
        for (c in cells) if (cur == c.getTag()) focus = c
        if (focus != null) {
            focus.requestFocus()
            // Rebuilt from a dialog (Add User / Rename): take focus once the dialog has gone.
            val f = focus
            handler.postDelayed({ if (pickerLayer === layer && !pickerCells!!.contains(getCurrentFocus())) f.requestFocus() }, 350)
        }
    }

    // ---------------------------------------------------------------- Search

    private fun consumeVoiceSearch() {
        if (voiceDeadline == 0L || !resumed || !hasWindowFocus() || activeInstance !== this) return
        val deadline = voiceDeadline
        voiceDeadline = 0L
        if (android.os.SystemClock.elapsedRealtime() > deadline || lockScreenActive || ambientShowcase ||
            isFinishing || isDestroyed || ControlPanelOverlay.isScreenOffShowing) return
        openVoiceSearch()
    }

    private fun openVoiceSearch() {
        if (idle) exitIdle()
        resetIdle()
        if (moveIndex >= 0) endMove()
        if (search == null || pickerLayer !== search?.layer) showSearch(null)
        search?.apply {
            closeSheet()
            mic?.requestFocus()
            if (!listening) listen()
        }
    }

    /** Opens search over the blurred Home Screen; q (adb hook, voice) starts with that text. */
    fun showSearch(q: String?) {
        // Back should land on the actual source, including a lower row whose
        // status bar is transparent. When entered from a panel keep its anchor.
        val from = if (pickerLayer != null)
            popoverReturn
        else if (menuLayer != null) menuReturnFocus else getCurrentFocus()
        dropPicker()
        closeMenu()
        popoverReturn = from
        search = SearchPanel(this, q)
        pickerLayer = search!!.layer
        pickerCells = ArrayList<View>()
        root!!.addView(search!!.layer, match())
        search!!.firstKey()!!.requestFocus() // only possible once the layer is attached
        val opened = search
        search!!.layer.setAlpha(0f)
        // Once search covers the screen, the Home layers under it stop drawing (the backdrop is a snapshot).
        search!!.layer.animate().alpha(1f).setDuration((if (Build.VERSION.SDK_INT <= 28) 115 else 200).toLong()).withEndAction({
            if (search != opened) return@withEndAction
            hiddenUnderSearch.clear()
            for (i in 0 until root!!.getChildCount()) {
                val c = root!!.getChildAt(i)
                if (c !== opened!!.layer && c.getVisibility() == View.VISIBLE) {
                    c.setVisibility(View.INVISIBLE)
                    hiddenUnderSearch.add(c)
                }
            }
        }).start()
    }

    /**
     * The remote shortcut for Search: hold Back on Home. A short press must still behave exactly
     * as before, so Back is held back until it is released (or held long enough), then replayed.
     */
    fun holdBackSearch(ev: KeyEvent?): Boolean {
        if (ev!!.getKeyCode() != KeyEvent.KEYCODE_BACK || replayingBack) return false
        if (ev.getAction() == KeyEvent.ACTION_DOWN) {
            if (ev.getRepeatCount() == 0) {
                backDown = KeyEvent(ev)
                handler.removeCallbacks(backHold)
                handler.postDelayed(backHold, BACK_HOLD_MS)
            }
            return true
        }
        handler.removeCallbacks(backHold)
        val d = backDown
        backDown = null
        if (d == null) return true
        replayBack(d, ev)
        return true
    }

    internal fun replayBack(d: KeyEvent, ev: KeyEvent) {
        replayingBack = true
        try {
            dispatchKeyEvent(d)
            dispatchKeyEvent(ev)
        } finally
        {
            replayingBack = false
        }
    }

    /**
     * Keyboard shortcuts on Home (a USB/Bluetooth keyboard, not the remote): typing a letter or
     * digit opens Search with it typed; "/", Ctrl+F and Ctrl+K open it empty.
     */
    fun keyboardSearch(ev: KeyEvent?): Boolean {
        if (ev!!.getAction() != KeyEvent.ACTION_DOWN || ev.getRepeatCount() > 0) return false
        val dev = ev.getDevice()
        if (dev == null || dev.getKeyboardType() != android.view.InputDevice.KEYBOARD_TYPE_ALPHABETIC) return false
        val k = ev.getKeyCode()
        val shortcut = ((ev.isCtrlPressed() && (k == KeyEvent.KEYCODE_F || k == KeyEvent.KEYCODE_K)) || (k == KeyEvent.KEYCODE_SLASH && !ev.isCtrlPressed() && !ev.isAltPressed()))
        val ch = if (ev.isCtrlPressed() || ev.isAltPressed() || ev.isMetaPressed()) 0 else ev.getUnicodeChar()
        if (!shortcut && !Character.isLetterOrDigit(ch)) return false
        swallowUp = true // the key's release must not reach the search screen
        showSearch(if (shortcut) null else (ch.toChar()).toString().lowercase())
        return true
    }

    fun closeSearch() {
        if (search == null) return
        val l = search!!.layer
        releaseSearch()
        if (pickerLayer === l) {
            pickerLayer = null
            l.animate().alpha(0f).setDuration((if (Build.VERSION.SDK_INT <= 28) 105 else 200).toLong())
                .withEndAction({ root!!.removeView(l) }).start()
        }
        restoreHomeFocus(popoverReturn)
        popoverReturn = null
    }

    fun restoreHomeFocus(from: View?) {
        if (from == null || !from.isAttachedToWindow() || !from.isShown() || !from.requestFocus()) {
            goTop()
        }
    }

    fun hideUnderOverlay(activeLayer: FrameLayout?) {
        if (pickerLayer !== activeLayer || activeLayer == null) return
        hiddenUnderSearch.clear()
        for (i in 0 until root!!.getChildCount()) {
            val c = root!!.getChildAt(i)
            if (c !== activeLayer && c.getVisibility() == View.VISIBLE) {
                c.setVisibility(View.INVISIBLE)
                hiddenUnderSearch.add(c)
            }
        }
    }

    fun restoreUnderOverlay() {
        for (c in hiddenUnderSearch) {
            if (c != null) c.setVisibility(View.VISIBLE)
        }
        hiddenUnderSearch.clear()
    }

    fun releaseSearch() {
        restoreUnderOverlay()
        if (search == null) return
        search!!.release()
        search = null
    }

    private fun replacePanel(changingTab: Boolean): PanelBackdrop? {
        val old = pickerLayer
        val panel = old?.getChildAt(0) as? PanelMotion
        if (changingTab && panel != null && old != null) {
            val shared = old.background as? PanelBackdrop
            panel.depart(old, root!!)
            return shared?.takeIf { it.alpha == 255 }
        }
        dropPicker()
        return null
    }

    /** Removes whichever overlay is open (stopping search's work if it was search). */
    fun dropPicker() {
        restoreUnderOverlay()
        if (pickerLayer == null) return
        val weather = pickerLayer is WeatherLayer
        if (search != null && pickerLayer === search!!.layer) releaseSearch()
        root!!.removeView(pickerLayer)
        pickerLayer = null
        if (weather) {
            weatherCard!!.animate().cancel()
            weatherCard!!.setAlpha(weatherAlpha())
        }
        pickerCells = ArrayList<View>()
    }

    protected override fun onActivityResult(req: Int, res: Int, data: Intent?) {
        super.onActivityResult(req, res, data)
        if (CustomMedia.onActivityResult(this, req, res, data)) return
        if (req == SearchPanel.REQ_VOICE && res == Activity.RESULT_OK && search != null) search!!.onVoice(data)
    }

    public override fun onRequestPermissionsResult(req: Int, perms: Array<String>, results: IntArray) {
        super.onRequestPermissionsResult(req, perms, results)
        if (req == SearchPanel.REQ_MIC && search != null) {
            search!!.onMicPermission(results.size > 0 && results[0] == PackageManager.PERMISSION_GRANTED)
        } else if (req == 901) {
            if (sceneHome != null && Scenes.isScenesLook(this)) {
                sceneHome!!.refreshKeepWatching()
            } else {
                loadHero()
            }
        }
    }

    fun statusFocused(): Boolean {
        val f = getCurrentFocus()
        return (
            f != null && (
                (
                    f === ccButton || f === avatarView || f === refreshButton ||
                        f === searchButton || f === classicWeatherBtn
                    )
                )
            )
    }

    /** Directional focus inside a popover: nearest cell whose centre lies in that direction. */
    fun pickerMove(keyCode: Int): Boolean {
        val cur = getCurrentFocus()
        if (!pickerCells!!.contains(cur)) {
            if (!pickerCells!!.isEmpty()) pickerCells!!.get(0).requestFocus()
            return true
        }
        if (AudioPanel.move(cur, keyCode)) return true
        ControlPanelOverlay.moveInPanel(pickerCells, cur, keyCode, dp(4f))
        return true
    }

    /** Avatar (or glass +) with the name below; the current profile gets a green check. */
    fun profileCell(avatar: Bitmap?, name: String?, isAdd: Boolean, current: Boolean, onWake: Boolean): View {
        val big = profileAvatarSize
        val cell = LinearLayout(this)
        cell.setOrientation(LinearLayout.VERTICAL)
        cell.setGravity(Gravity.CENTER_HORIZONTAL)
        cell.setFocusable(true)
        cell.setClickable(true)
        cell.setClipChildren(false)
        val size = if (big > 0) big else dp(80f)
        val picBox = FrameLayout(this)
        picBox.setClipChildren(false)
        val pic: View
        if (isAdd) {
            val plus = ImageView(this)
            plus.setScaleType(ImageView.ScaleType.CENTER)
            plus.setImageBitmap(Glyphs.get("plus", dp((if (onWake) 29 else 36).toFloat()), if (onWake) -0x11eac4a3 else -0x11000001))
            plus.setBackground(Ui.surface(size / 2f, unit, 0x3AFFFFFF, 0x13FFFFFF))
            pic = plus
        } else {
            val iv = ImageView(this)
            iv.setImageBitmap(avatar)
            pic = iv
            pic.setOutlineProvider(object : ViewOutlineProvider() {
                public override fun getOutline(v: View, o: Outline) {
                    o.setOval(0, 0, v.getWidth(), v.getHeight())
                }
            })
            pic.setElevation(dp(3f).toFloat())
        }
        picBox.addView(pic, FrameLayout.LayoutParams(size, size))
        if (current && !onWake) {
            val badge = ImageView(this)
            badge.setImageBitmap(checkBadge(dp(20f)))
            // The avatar casts a shadow at 3 units. Keep its status above it.
            badge.setTranslationZ(dp(4f).toFloat())
            picBox.addView(badge, FrameLayout.LayoutParams(dp(20f), dp(20f), Gravity.END or Gravity.TOP))
        }
        cell.setSelected(current)
        cell.addView(picBox, LinearLayout.LayoutParams(size, size))
        val label = text(if (onWake) 12f else 11.5f, Ui.font(this, "regular"), 1f)
        label.setShadowLayer(0f, 0f, 0f, 0)
        label.setTextColor(if (onWake) -0xefd3bc else Color.WHITE)
        if (!onWake) label.setAlpha(0.62f)
        label.setText(name)
        label.setGravity(Gravity.CENTER)
        label.setSingleLine(true)
        label.setEllipsize(TextUtils.TruncateAt.END)
        val llp = LinearLayout.LayoutParams(size + dp(10f), ViewGroup.LayoutParams.WRAP_CONTENT)
        llp.topMargin = dp(5f)
        if (isAdd && onWake) label.setVisibility(View.INVISIBLE)
        cell.setContentDescription(name)
        cell.addView(label, llp)
        val halo = GradientDrawable()
        halo.setShape(GradientDrawable.OVAL)
        halo.setStroke(Math.max(1, dp(0.7f)), 0x66FFFFFF)
        cell.setOnFocusChangeListener({ v, has ->
            pic.setForeground(if (has) halo else null)
            val scale = if (!has) 1f else if (onWake) 1.12f else 1.10f
            picBox.animate().scaleX(scale).scaleY(scale).translationZ((if (has) dp(12f) else 0).toFloat())
                .setDuration(220).setInterpolator(LIFT).start()
            if (isAdd && onWake) label.setVisibility(if (has) View.VISIBLE else View.INVISIBLE)
            label.setTextColor(if (has || !onWake) Color.WHITE else -0xefd3bc)
            label.animate().alpha(if (has) 1f else if (onWake) 0.88f else 0.63f).translationY((if (has) dp(5f) else 0).toFloat()).setDuration(200).start()
        })
        val lp = LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT)
        lp.leftMargin = dp(8f)
        lp.rightMargin = dp(8f)
        cell.setLayoutParams(lp)
        return cell
    }

    /** Green circle with a white check (current profile). */
    fun checkBadge(s: Int): Bitmap {
        val b = Bitmap.createBitmap(s, s, Bitmap.Config.ARGB_8888)
        val c = Canvas(b)
        val p = Paint(Paint.ANTI_ALIAS_FLAG)
        p.setColor(-0xcb38a7)
        c.drawCircle(s / 2f, s / 2f, s / 2f, p)
        p.setColor(Color.WHITE)
        p.setStyle(Paint.Style.STROKE)
        p.setStrokeWidth(s * 0.08f)
        p.setStrokeCap(Paint.Cap.ROUND)
        p.setStrokeJoin(Paint.Join.ROUND)
        val path = android.graphics.Path()
        path.moveTo(s * 0.28f, s * 0.52f)
        path.lineTo(s * 0.44f, s * 0.67f)
        path.lineTo(s * 0.73f, s * 0.35f)
        c.drawPath(path, p)
        return b
    }

    fun closeProfilePicker() {
        restoreUnderOverlay()
        if (pickerLayer == null) return
        val l = pickerLayer
        pickerLayer = null
        pickerCells = ArrayList<View>()
        if (l!!.getChildAt(0) is PanelMotion) {
            // The travelling header owns the clock until it reaches Home.
            // Give focus back immediately, but reveal the original tick only once.
            val status = if (sceneHome != null && Scenes.isScenesLook(this)) sceneHome!!.topRightRow else clockBox
            val reveal = android.view.animation.AlphaAnimation(0f, 1f)
            reveal.setStartOffset(140)
            reveal.setDuration(75)
            status!!.startAnimation(reveal)
            (l.getChildAt(0) as PanelMotion).collapse(l, root!!)
        } else if (l is WeatherLayer) {
            (l as WeatherLayer).collapse()
        } else {
            l.animate().alpha(0f).setDuration(185).withEndAction({ root!!.removeView(l) }).start()
        }
        if (weatherCard!!.getVisibility() == View.VISIBLE)
            weatherCard!!.animate().alpha(weatherAlpha()).setDuration(220).start()
        restoreHomeFocus(popoverReturn)
        popoverReturn = null
    }

    /** Menu on a profile: Rename, Change Colour, Delete. */
    fun profileMenu(cell: View?) {
        if (cell == null || !(cell.getTag() is String)) return
        val id = cell.getTag() as String
        var p: Profiles.Profile? = null
        for (x in Profiles.list(this)) if (x.id == id) p = x
        if (p == null) return
        val prof = p
        val plan = if (Profiles.selection(this).count > 1)
            intArrayOf(4, MenuPlan.RENAME, MenuPlan.EMOJI, MenuPlan.COLOUR, MenuPlan.DELETE)
        else
            intArrayOf(3, MenuPlan.RENAME, MenuPlan.EMOJI, MenuPlan.COLOUR)
        showMenu(cell, I18n.profileName(this, prof.name), plan, { action ->
            if (action == MenuPlan.RENAME) {
                askName(I18n.s(this, "Rename Profile", "Profili Yeniden Adlandır"), prof.name, { name ->
                    prof.name = name
                    Profiles.update(this, prof)
                    refreshAvatar()
                    showProfilePicker(false)
                })
            } else if (action == MenuPlan.EMOJI || action == MenuPlan.COLOUR) {
                showAvatarChoices(prof, action == MenuPlan.EMOJI)
            } else if (action == MenuPlan.DELETE) {
                TvDialog(this)
                    .setTitle(I18n.s(this, "Delete \u201C", "\u201C") + I18n.profileName(this, prof.name) + I18n.s(this, "\u201D?", "\u201D silinsin mi?"))
                    .setMessage(I18n.s(this, "Its layout and Continue Watching list will be removed.", "Düzeni ve İzlemeye Devam Et listesi kaldırılacak."))
                    .setPositiveButton(I18n.s(this, "Delete", "Sil"), { d, w ->
                        val wasCurrent = Profiles.selection(this).id == prof.id
                        Profiles.delete(this, prof.id)
                        if (wasCurrent)
                            switchProfile(Profiles.selection(this).id)
                        else
                            refreshAvatar()
                        showProfilePicker(false)
                    })
                    .setNegativeButton(I18n.s(this, "Cancel", "İptal"), null).show()
            }
        })
    }

    /** Show the actual avatar in each option, without writing a preview to the profile. */
    private fun showAvatarChoices(prof: Profiles.Profile?, emojis: Boolean) {
        val available = Profiles.freeEmojis(this, prof!!.id)
        val count = if (emojis) available.size else Profiles.COLORS.size
        val cols = if (emojis) 5 else 4
        val size = dp((if (emojis) 60 else 72).toFloat())
        val selected = if (emojis) available.indexOf(prof.emoji) else prof.color
        val grid = LinearLayout(this)
        grid.setOrientation(LinearLayout.VERTICAL)
        grid.setPadding(dp(12f), dp(4f), dp(12f), dp(16f))
        grid.setGravity(Gravity.CENTER_HORIZONTAL)
        val dialog = TvDialog(this)
            .setTitle(
                if (emojis)
                    I18n.s(this, "Change Emoji", "Emojiyi Değiştir")
                else
                    I18n.s(this, "Change Colour", "Rengi Değiştir")
            )
            .setView(grid).create()
        var row: LinearLayout? = null
        var current: View? = null
        for (i in 0 until count) {
            if (i % cols == 0) {
                row = LinearLayout(this)
                row.setGravity(Gravity.CENTER)
                grid.addView(row)
            }
            val preview = Profiles.Profile()
            preview.name = prof.name
            preview.emoji = if (emojis) available.get(i) else prof.emoji
            preview.color = if (emojis) prof.color else i
            val cell = FrameLayout(this)
            cell.setFocusable(true)
            cell.setContentDescription(if (emojis) preview.emoji else I18n.t(this, Profiles.COLOR_NAMES[i]))
            val face = ImageView(this)
            face.setImageBitmap(Profiles.avatar(this, preview, size))
            cell.addView(face, FrameLayout.LayoutParams(size, size, Gravity.CENTER))
            val ring = GradientDrawable()
            ring.setShape(GradientDrawable.OVAL)
            ring.setStroke(dp(2.5f), Ui.FOCUS)
            cell.setOnFocusChangeListener({ v, has ->
                face.setForeground(if (has) ring else null)
                val scale = if (has) 1.12f else 1f
                face.animate().scaleX(scale).scaleY(scale).setDuration(155).setInterpolator(LIFT).start()
            })
            if (i == selected) {
                current = cell
                val badge = ImageView(this)
                badge.setImageBitmap(checkBadge(dp(17f)))
                val lp = FrameLayout.LayoutParams(dp(17f), dp(17f), Gravity.END or Gravity.TOP)
                lp.rightMargin = dp(6f)
                lp.topMargin = lp.rightMargin
                cell.addView(badge, lp)
            }
            cell.setOnClickListener({ v ->
                prof.emoji = preview.emoji
                prof.color = preview.color
                Profiles.update(this, prof)
                refreshAvatar()
                dialog.dismiss()
                showProfilePicker(false)
            })
            row!!.addView(cell, LinearLayout.LayoutParams(size + dp(22f), size + dp(22f)))
        }
        dialog.show()
        if (current != null) current.requestFocus()
    }

    fun interface NameResult {
        fun ok(name: String)
    }

    fun askName(title: String, current: String?, r: NameResult) {
        val `in` = android.widget.EditText(this)
        `in`.setSingleLine(true)
        `in`.setText(current)
        `in`.setSelection(`in`.getText().length)
        val box = FrameLayout(this)
        val pad = dp(14f)
        box.setPadding(pad, pad / 2, pad, 0)
        box.addView(`in`)
        val dlg = TvDialog(this)
            .setTitle(title)
            .setView(box)
            .setPositiveButton(I18n.s(this, "Save", "Kaydet"), { d, w ->
                val n = `in`.getText().toString().trim({ it <= ' ' })
                if (!n.isEmpty()) r.ok(if (n.length > 20) n.substring(0, 20) else n)
            })
            .setNegativeButton(I18n.s(this, "Cancel", "İptal"), null)
            .show()
        Ui.setupDialogEditText(`in`, dlg)
        `in`.requestFocus()
    }

    private fun refreshClassicAvatar() {
        if (avatarView == null) return
        val selected = Profiles.selection(this)
        val multi = selected.count > 1
        if (multi)
            Profiles.showAvatar(avatarView!!, selected, avatarSize)
        else if (avatarView!!.getDrawable() != null) {
            avatarView!!.setImageDrawable(null)
            avatarView!!.setTag(null)
        }
        avatarView!!.setVisibility(if (multi) View.VISIBLE else View.GONE)
    }

    fun refreshAvatar() {
        refreshClassicAvatar()
        if (sceneHome != null) {
            sceneHome!!.refreshWhoBar()
            sceneHome!!.refreshMoonBtn()
        }
    }

    /** Switch to a profile: its layout, background, top-shelf tab and Continue Watching. */
    fun switchProfile(id: String?) {
        if (id == Profiles.selection(this).id && prefs != null) {
            refreshAvatar()
            return
        }
        Profiles.setCurrent(this, id)
        prefs = Profiles.homePrefs(this)
        schedulePreviewConsent()
        refreshAvatar()
        updateWeather()
        wallStyle = prefs!!.getString("wallpaper", "aurora") ?: "aurora"
        if (!Scenes.isScenesLook(this)) setWallpaper(wallStyle)
        folderMode = false
        moveIndex = -1
        val mode = prefs!!.getString("shelf_mode", "suggest")
        shelfMode = mode!!
        styleTabs()
        clearHero(true)
        loadApps()
        if (!Scenes.isScenesLook(this)) buildGrid()
        shelfEntry = null
        if (Scenes.isScenesLook(this) && sceneHome != null) {
            sceneHome!!.refreshWhoBar()
            sceneHome!!.rebuildDock()
            sceneHome!!.refreshKeepWatching()
            sceneHome!!.focusDock(0)
        } else {
            focusIndex(0)
            loadHero()
        }
    }

    private fun menuLabel(command: Int): String {
        when (command) {
            MenuPlan.GROUP -> return I18n.s(this, "Move to folder", "Klasöre taşı")
            MenuPlan.ADD -> return I18n.s(this, "Add app", "Uygulama ekle")
            MenuPlan.EXTRACT -> return I18n.s(this, "Move out of folder", "Klasörden çıkar")
            MenuPlan.DISSOLVE -> return I18n.s(this, "Unpack folder", "Klasörü dağıt")
            MenuPlan.MORE -> return I18n.s(this, "More actions", "Diğer işlemler")
            MenuPlan.MOVE -> return I18n.s(this, "Move", "Taşı")
            MenuPlan.OPEN -> return I18n.s(this, "Open", "Aç")
            MenuPlan.RENAME -> return I18n.s(this, "Rename", "Yeniden Adlandır")
            MenuPlan.HIDE -> return I18n.s(this, "Hide", "Gizle")
            MenuPlan.RESET -> return I18n.s(this, "Reset Layout", "Düzeni Sıfırla")
            MenuPlan.OTHER -> return I18n.s(this, "Move to Other Apps", "Diğer Uygulamalara Taşı")
            MenuPlan.SHOW -> return I18n.s(this, "Show on Home Screen", "Ana Ekranda Göster")
            MenuPlan.ICON -> return I18n.s(this, "Change app icon", "Uygulama simgesini değiştir")
            MenuPlan.INFO -> return I18n.s(this, "App Info", "Uygulama Bilgileri")
            MenuPlan.UNINSTALL -> return I18n.s(this, "Uninstall", "Kaldır")
            MenuPlan.EMOJI -> return I18n.s(this, "Change Emoji", "Emojiyi Değiştir")
            MenuPlan.COLOUR -> return I18n.s(this, "Change Colour", "Rengi Değiştir")
            MenuPlan.DELETE -> return I18n.s(this, "Delete", "Sil")
            MenuPlan.RESUME -> return I18n.s(this, "Resume", "Devam Et")
            MenuPlan.REMOVE -> return I18n.s(this, "Remove from Keep Watching", "İzlemeye Devam Et'ten Kaldır")
            MenuPlan.CLASSIC_RESUME -> return "Resume"
            MenuPlan.CLASSIC_REMOVE -> return "Remove from Continue Watching"
            else -> throw IllegalArgumentException("Unknown menu action " + command)
        }
    }

    fun showMenu(anchor: View?, title: String?, plan: IntArray?, handler: MenuPlan.Action) {
        showMenu(anchor, title, plan!!, handler, false, 0)
    }

    private fun showMenu(anchor: View?, caption: String?, plan: IntArray, handler: MenuPlan.Action, extra: Boolean, focus: Int) {
        val first = if (extra) plan[0] + 1 else 1
        val count = if (extra) plan.size - first else plan[0]
        val title = if (extra || plan.size == plan[0] + 1) caption else null
        closeMenu()
        menuReturnFocus = anchor
        menuLayer = FrameLayout(this)
        if (sceneHome != null && sceneHome!!.dockTiles.contains(anchor)) {
            val bounds = Rect()
            anchor!!.getGlobalVisibleRect(bounds)
            val shade = Ui.surfacePath(RectF(bounds), bounds.height() * Ui.CARD_RADIUS, 0f)
            if (shade != null) {
                shade.addRect(0f, 0f, screenW.toFloat(), screenH.toFloat(), android.graphics.Path.Direction.CW)
                shade.setFillType(android.graphics.Path.FillType.EVEN_ODD)
                val dim = object : View(this) {
                    val paint: Paint = Paint(Paint.ANTI_ALIAS_FLAG)
                    protected override fun onDraw(canvas: Canvas) {
                        paint.setColor(0x5202070D)
                        canvas.drawPath(shade, paint)
                    }
                }
                menuLayer!!.addView(dim, match())
            }
        } else
            menuLayer!!.setBackgroundColor(0x4802070D)
        menuLayer!!.setClickable(true)

        val panel = LinearLayout(this)
        panel.setOrientation(LinearLayout.VERTICAL)
        panel.setPadding(dp(6f), dp(6f), dp(6f), dp(6f))
        // "Regular" Liquid Glass: heavier dimming so the menu text stays legible over anything.
        val glass = LiquidGlass(dp(21f).toFloat(), -0x3feae8e5, glassSource, screenW, screenH, unit).menuMaterial()
        glass.lens = dp(4f).toFloat()
        glass.rimStrength = 0.54f
        panel.setBackground(glass)
        panel.setClipChildren(false)
        panel.setClipToPadding(false)

        if (title != null) {
            val head = text(12.5f, Ui.font(this, "semibold"), 0.82f)
            head.setText(title)
            head.setShadowLayer(0f, 0f, 0f, 0)
            head.setPadding(dp(10f), dp(3f), dp(10f), dp(7f))
            head.setSingleLine(true)
            head.setEllipsize(TextUtils.TruncateAt.END)
            panel.addView(head)
        }

        val start = panel.getChildCount()
        for (i in 0 until count) {
            val index = i
            val command = plan[first + i]
            val destructive = MenuPlan.destructive(command)
            val row = text(13.5f, Ui.font(this, "regular"), 1f)
            row.setId(View.generateViewId())
            row.setText(menuLabel(command))
            val glyph = MenuPlan.glyph(command)
            if (glyph != null) {
                val mark = android.graphics.drawable.BitmapDrawable(getResources(), Glyphs.get(glyph, dp(16f), Color.WHITE))
                mark.setBounds(0, 0, dp(16f), dp(16f))
                row.setCompoundDrawables(null, null, mark, null)
                row.setCompoundDrawablePadding(dp(6f))
            }
            row.setShadowLayer(0f, 0f, 0f, 0)
            row.setGravity(Gravity.CENTER_VERTICAL)
            row.setMinHeight(dp(31f))
            row.setPadding(dp(10f), dp(6f), dp(10f), dp(6f))
            row.setLineSpacing(0f, 1.08f)
            row.setFocusable(true)
            row.setClickable(true)
            val base = if (destructive) -0x94a2 else Color.WHITE
            row.setTextColor(base)
            row.setCompoundDrawableTintList(android.content.res.ColorStateList.valueOf(base))
            val pill = GradientDrawable()
            pill.setCornerRadius(dp(16f).toFloat())
            pill.setColor(Color.TRANSPARENT)
            row.setBackground(pill)
            row.setOnFocusChangeListener({ v, has ->
                pill.setColor(if (has) Ui.FOCUS else Color.TRANSPARENT)
                row.setTextColor(if (has) (if (destructive) -0x28c8d6 else -0xeeeeec) else base)
                row.setCompoundDrawableTintList(android.content.res.ColorStateList.valueOf(row.getCurrentTextColor()))
            })
            if (command == MenuPlan.MORE) {
                row.setOnKeyListener({ v, key, event ->
                    if (key != KeyEvent.KEYCODE_DPAD_RIGHT) return@setOnKeyListener false
                    if (event.getAction() == KeyEvent.ACTION_UP) v.performClick()
                    true
                })
            }
            row.setOnClickListener({ v ->
                closeMenu()
                if (command == MenuPlan.MORE) {
                    showMenu(anchor, caption, plan, handler, true, 0)
                    menuParent = Runnable { showMenu(anchor, caption, plan, handler, false, index) }
                } else
                    handler.run(command)
            })
            val rlp = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            )
            if (i > 0) rlp.topMargin = dp(2f)
            panel.addView(row, rlp)
        }
        // Wrap focus top <-> bottom and keep it inside the menu.
        for (i in 0 until count) {
            val r = panel.getChildAt(start + i)
            r.setNextFocusUpId(panel.getChildAt(start + (i - 1 + count) % count).getId())
            r.setNextFocusDownId(panel.getChildAt(start + (i + 1) % count).getId())
            r.setNextFocusLeftId(r.getId())
            r.setNextFocusRightId(r.getId())
        }

        val w = dp((if (title == null) 202 else ControlPanelOverlay.PANEL_WIDTH).toFloat())
        val loc = IntArray(5)
        anchor!!.getLocationInWindow(loc)
        val aw = anchor.getWidth() * anchor.getScaleX()
        val ah = anchor.getHeight() * anchor.getScaleY()
        panel.measure(View.MeasureSpec.makeMeasureSpec(w, View.MeasureSpec.EXACTLY), View.MeasureSpec.UNSPECIFIED)
        MenuPlan.place(loc, aw, ah, w, panel.getMeasuredHeight(), dp(16f), dockOuter, screenW, screenH, title == null)
        val h = loc[2]
        // Keep the glass stationary when translated actions need more than one screen.
        var surface: View = panel
        if (panel.getMeasuredHeight() > h) {
            val scroll = ScrollView(this)
            scroll.setVerticalScrollBarEnabled(false)
            scroll.setOverScrollMode(View.OVER_SCROLL_NEVER)
            scroll.setFocusable(false)
            scroll.setPadding(0, dp(6f), 0, dp(6f))
            panel.setPadding(dp(6f), 0, dp(6f), 0)
            panel.setBackground(null)
            scroll.setBackground(glass)
            scroll.addView(panel)
            surface = scroll
        }
        val plp = FrameLayout.LayoutParams(w, h)
        plp.leftMargin = loc[0]
        plp.topMargin = loc[1]
        menuLayer!!.addView(surface, plp)
        root!!.addView(menuLayer, match())

        // Pop in from the card's side.
        surface.setPivotX(loc[3].toFloat())
        surface.setPivotY(java.lang.Float.intBitsToFloat(loc[4]))
        surface.setAlpha(0f)
        surface.setScaleX(0.82f)
        surface.setScaleY(0.82f)
        surface.animate().alpha(1f).scaleX(1f).scaleY(1f).setDuration(210).setInterpolator(APP_LIFT).start()
        if (count > 0) panel.getChildAt(start + focus).requestFocus()
    }

    fun closeMenu() {
        if (menuLayer == null) return
        menuParent = null
        val m = menuLayer
        menuLayer = null
        val surface = m!!.getChildAt(m.getChildCount() - 1)
        if (surface != null) {
            surface.animate().cancel()
            surface.animate().scaleX(0.86f).scaleY(0.86f).alpha(0f).setDuration(130)
                .setInterpolator(FOCUS_CURVE).start()
        }
        m.setDescendantFocusability(ViewGroup.FOCUS_BLOCK_DESCENDANTS)
        m.animate().alpha(0f).setDuration(145).withEndAction({ root!!.removeView(m) }).start()
        if (menuReturnFocus != null && menuReturnFocus!!.isAttachedToWindow()) menuReturnFocus!!.requestFocus()
        menuReturnFocus = null
    }

    fun startSafe(i: Intent) {
        try {
            startActivity(i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        } catch (e: ActivityNotFoundException) {
            toast("Not available on this TV")
        }
    }

    // ---------------------------------------------------------------- move mode

    fun startMove(index: Int) {
        crossedApp = null
        moveIndex = index
        focusIndex(index)
        startWiggle(tiles.get(index))
        toast("Use arrows to move \u00b7 OK when done")
    }

    fun moveTo(to: Int) {
        var to = to
        val cols = Math.max(1, currentDockCols)
        val last = apps.size - 1 // the folder tile always stays at the end
        if (to > last && moveIndex / cols < last / cols) to = last
        if (to < 0 || to > last || to == moveIndex) return
        val before = TileMotion(tiles.size, moveIndex, to)
        for (i in tiles.indices) {
            tiles.get(i).getLocationInWindow(before.point)
            before.remember(i, shown.get(i).key)
        }
        moveApp(moveIndex, to)
        moveIndex = to
        buildGrid()
        focusIndex(to)
        startWiggle(tiles.get(to))
        slideFrom(before)
    }

    /**
     * tvOS-style reflow: after the grid is rebuilt in its new order, every card starts at its old
     * on-screen position and glides to its new slot, so neighbours visibly make room.
     */
    fun slideFrom(before: TileMotion) {
        content.getViewTreeObserver().addOnPreDrawListener(object : android.view.ViewTreeObserver.OnPreDrawListener {
            public override fun onPreDraw(): Boolean {
                content.getViewTreeObserver().removeOnPreDrawListener(this)
                before.begin(tiles.size)
                for (i in tiles.indices) {
                    tiles.get(i).getLocationInWindow(before.point)
                    before.place(i, shown.get(i).key)
                }
                before.finish(tileW, tileH)
                for (i in tiles.indices) {
                    val mode = before.mode(i)
                    if (mode == TileMotion.STILL) continue
                    val t = tiles.get(i)
                    if (mode == TileMotion.SETTLE) {
                        // Wrapped to another row (end of a row): a slide would streak across the
                        // whole screen, so settle into the new slot instead, as tvOS does.
                        val cell = t.getParent() as View
                        cell.setAlpha(0f)
                        cell.setScaleX(0.86f)
                        cell.setScaleY(0.86f)
                        cell.animate().alpha(1f).scaleX(1f).scaleY(1f).setDuration(240).setInterpolator(EASE).start()
                        continue
                    }
                    t.setTranslationX(before.dx(i))
                    t.setTranslationY(before.dy(i))
                    t.animate().translationX(0f).translationY(0f).setDuration(260).setInterpolator(EASE).start()
                }
                return true
            }
        })
    }

    fun endMove() {
        crossedApp = null
        stopWiggle()
        moveIndex = -1
    }

    fun startWiggle(v: View) {
        stopWiggle()
        wiggle = ObjectAnimator.ofFloat<View>(v, View.ROTATION, -1.5f, 1.5f)
        wiggle!!.setDuration(130)
        wiggle!!.setRepeatCount(ValueAnimator.INFINITE)
        wiggle!!.setRepeatMode(ValueAnimator.REVERSE)
        wiggle!!.start()
    }

    fun stopWiggle() {
        if (wiggle != null) {
            wiggle!!.cancel()
            val t = wiggle!!.getTarget()
            if (t is View) (t as View).setRotation(0f)
            wiggle = null
        }
    }

    // ---------------------------------------------------------------- helpers

    fun text(sp: Float, tf: Typeface, alpha: Float): TextView {
        val t = TextView(this)
        t.setTypeface(tf)
        Ui.textSize(t, sp)
        t.setTextColor(Color.WHITE)
        t.setAlpha(alpha)
        t.setShadowLayer(10f, 0f, 2f, -0x67000000)
        return t
    }

    fun match(): FrameLayout.LayoutParams {
        return FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
    }

    /** Design units (1/960 of the screen width), so layout follows the display's resolution. */
    fun dp(v: Float): Int {
        return Math.round(v * unit)
    }

    fun toast(s: String) {
        Toast.makeText(this, s, Toast.LENGTH_SHORT).show()
    }

    companion object {

        val COLS: Int = TvGrid.HOME_COLUMNS
        const val SETTINGS_KEY: String = "special:settings"
        const val PRESENT_KEY: String = "special:present"
        const val INPUTS_KEY: String = "special:inputs"
        const val PLAYSTATION_KEY: String = "special:playstation"
        const val FOLDER_KEY: String = "special:folder"
        const val PREF_ORDER: String = "order"
        const val PREF_HIDDEN: String = "hidden"
        const val PREF_OTHER: String = "other_apps"
        const val TV_SETTINGS: String = "com.android.tv.settings"
        const val MJC_EFFECT: String = "tv_picture_advance_video_mjc_effect"
        val MJC_LEVELS: Array<String> = arrayOf<String>("MFC off", "MFC low", "MFC mid", "MFC high", "MFC bypass")

        val EASE: PathInterpolator = PathInterpolator(0.2f, 0f, 0f, 1f)
        val FOCUS_CURVE: PathInterpolator = PathInterpolator(0.22f, 0.62f, 0.24f, 1f)
        val APP_FOCUS_MS: Int = if (Build.VERSION.SDK_INT <= 28) TvGrid.SHORT_LIFT_MS else 170
        val APP_SETTLE_MS: Int = if (Build.VERSION.SDK_INT <= 28) TvGrid.SHORT_LIFT_MS else 235
        private val APP_LIFT: android.animation.TimeInterpolator = android.animation.TimeInterpolator({ TvGrid.focusProgress(it) })
        private val TILE_LIFT: android.animation.TimeInterpolator = if (Build.VERSION.SDK_INT <= 28) android.animation.TimeInterpolator({ TvGrid.shortFocusProgress(it) }) else APP_LIFT

        fun animateAppFocus(tile: View, focused: Boolean) {
            val pressed = focused && tile.isPressed()
            val scale = if (pressed) TvGrid.APP_PRESSED else if (focused) TvGrid.APP_FOCUS else 1f
            tile.animate().scaleX(scale).scaleY(scale).rotationX(0f).rotationY(0f)
                .setDuration((if (pressed) 85 else if (focused) APP_FOCUS_MS else APP_SETTLE_MS).toLong())
                .setInterpolator(if (focused && !pressed) TILE_LIFT else FOCUS_CURVE).start()
        }

        /** Focus lift with a slight spring, like tvOS. */
        val LIFT: android.view.animation.OvershootInterpolator = android.view.animation.OvershootInterpolator(1.3f)

        fun customNamePrefs(c: Context): SharedPreferences {
            return c.getSharedPreferences("app_custom_names", Context.MODE_PRIVATE)
        }

        fun getCustomAppName(c: Context, key: String?, pkg: String?, fallback: String?): String? {
            val sp = customNamePrefs(c)
            if (key != null && !key.isEmpty()) {
                val byKey = sp.getString("key:" + key, null)
                if (byKey != null && !byKey.trim({ it <= ' ' }).isEmpty()) return byKey.trim({ it <= ' ' })
            }
            if (pkg != null && !pkg.isEmpty()) {
                val byPkg = sp.getString("pkg:" + pkg, null)
                if (byPkg != null && !byPkg.trim({ it <= ' ' }).isEmpty()) return byPkg.trim({ it <= ' ' })
            }
            return fallback
        }

        fun hasCustomAppName(c: Context, key: String?, pkg: String?): Boolean {
            val sp = customNamePrefs(c)
            if (key != null && !key.isEmpty() && sp.contains("key:" + key)) return true
            return pkg != null && !pkg.isEmpty() && sp.contains("pkg:" + pkg)
        }

        fun setCustomAppName(c: Context, key: String?, pkg: String?, customName: String?) {
            val ed = customNamePrefs(c).edit()
            val trimmed = if (customName == null) "" else customName.trim({ it <= ' ' })
            if (trimmed.isEmpty()) {
                if (key != null && !key.isEmpty()) ed.remove("key:" + key)
                if (pkg != null && !pkg.isEmpty()) ed.remove("pkg:" + pkg)
            } else {
                if (key != null && !key.isEmpty()) ed.putString("key:" + key, trimmed)
                if (pkg != null && !pkg.isEmpty() && pkg != c.getPackageName()) {
                    ed.putString("pkg:" + pkg, trimmed)
                }
            }
            ed.apply()
        }
        var activeInstance: MainActivity? = null

        // Only a local key action may arm dictation. No exported intent extra
        // can request the microphone, including after activity recreation.
        private var voiceDeadline = 0L
        fun requestVoiceSearch(c: Context) {
            val home = activeInstance
            if (home?.lockScreenActive == true || ControlPanelOverlay.isScreenOffShowing) return
            RecentAppsOverlay.dismiss()
            ControlPanelOverlay.dismiss()
            voiceDeadline = android.os.SystemClock.elapsedRealtime() + 4000L
            if (home?.resumed == true && home.hasWindowFocus()) {
                home.consumeVoiceSearch()
                return
            }
            try {
                c.startActivity(homeIntent(c).addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP))
            } catch (_: RuntimeException) {
                voiceDeadline = 0L
            }
        }

        // Android TV can have a HOME task and an ordinary task even with singleTask.
        // Keep HOME semantics and constrain resolution to our own application.
        fun homeIntent(c: Context): Intent {
            return Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME)
                .setPackage(c.getPackageName()).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }

        val WALL_KEYS: Array<String> = arrayOf<String>("photo:tessellated-pavement.jpg", "photo:grose-valley.jpg", "photo:albury-storm.jpg", "photo:aresquiers-beach.jpg", "photo:vang-vieng-sunset.jpg", "aurora", "midnight", "sunset", "ocean", "graphite")
        val WALL_NAMES: Array<String> = arrayOf<String>("Tessellated Pavement", "Grose Valley", "Albury Storm", "Aresquiers Beach", "Vang Vieng Sunset", "Aurora", "Midnight", "Sunset", "Ocean", "Graphite")
        val WALL_NAMES_TR: Array<String> = arrayOf<String>("Tessellated Pavement", "Grose Vadisi", "Albury F\u0131rt\u0131nas\u0131", "Aresquiers Plaj\u0131", "Vang Vieng G\u00fcn Bat\u0131m\u0131", "Kuzey I\u015f\u0131klar\u0131", "Gece Yar\u0131s\u0131", "G\u00fcn Bat\u0131m\u0131", "Okyanus", "Grafit")

        fun wallName(c: Context, i: Int): String {
            if (i < 0 || i >= WALL_NAMES.size) return ""
            return if (I18n.isTr(c)) WALL_NAMES_TR[i] else WALL_NAMES[i]
        }

        const val CUSTOM_WALL_KEY: String = "custom"
        const val FOLDER_SHUFFLE_WALL_KEY: String = "folder_shuffle"

        /** The bottom darkening that keeps the dock and labels legible, painted into the image. */
        fun bakeShade(b: Bitmap?): Bitmap? {
            val p = Paint(Paint.DITHER_FLAG)
            p.setShader(LinearGradient(0f, 0f, 0f, b!!.getHeight().toFloat(), intArrayOf(0x14000000, 0x40000000, -0x4d000000), null, Shader.TileMode.CLAMP))
            Canvas(b).drawRect(0f, 0f, b.getWidth().toFloat(), b.getHeight().toFloat(), p)
            return b
        }

        fun makeWallpaperBase(style: String?): Bitmap {
            val w = 192
            val h = 108
            val b = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
            val c = Canvas(b)
            val base: Int
            val colors: IntArray
            when (style) {
                "midnight" -> {
                    base = -0xfbf9f1
                    colors = intArrayOf(-0xe4d595, -0xf0c29d, -0xd4e4a2, -0xebdab1, -0xddcf92)
                }
                "sunset" -> {
                    base = -0xebf7ee
                    colors = intArrayOf(-0x4fbed2, -0x71d392, -0x2f75d2, -0x94d572, -0x3fa9c6)
                }
                "ocean" -> {
                    base = -0xfcebe8
                    colors = intArrayOf(-0xf3917a, -0xf4738a, -0xe5b060, -0xf1a192, -0xd58050)
                }
                "graphite" -> {
                    base = -0xf3f3f2
                    colors = intArrayOf(-0xc5c5be, -0xd5d3cc, -0xb5b5ae, -0xd9d9d4, -0xcbc9c2)
                }
                else -> {
                    base = -0xf7f3e2
                    colors = intArrayOf(-0xb4d250, -0xf48074, -0x4fd092, -0x3d85d4, -0xdeaf40)
                }
            }
            c.drawColor(base)
            val blobs = arrayOf<FloatArray>( // centre x, centre y, radius (fractions of width)
                floatArrayOf(0.14f, 0.18f, 0.62f),
                floatArrayOf(0.88f, 0.22f, 0.50f),
                floatArrayOf(0.72f, 0.92f, 0.55f),
                floatArrayOf(0.20f, 0.95f, 0.42f),
                floatArrayOf(0.50f, 0.45f, 0.38f)
            )
            val p = Paint(Paint.ANTI_ALIAS_FLAG or Paint.DITHER_FLAG)
            for (i in colors.indices) {
                val col = colors[i]
                p.setShader(
                    RadialGradient(
                        blobs[i][0] * w,
                        blobs[i][1] * h,
                        blobs[i][2] * w,
                        intArrayOf(col and -0x26000001, col and 0x59FFFFFF, col and 0x00FFFFFF),
                        floatArrayOf(0f, 0.55f, 1f),
                        Shader.TileMode.CLAMP
                    )
                )
                c.drawRect(0f, 0f, w.toFloat(), h.toFloat(), p)
            }
            return b
        }

        /** System/utility apps that get a drawn tvOS-style card instead of their Android art. */
        val TVOS_CARD_PKGS: Set<String> = HashSet<String>(
            Arrays.asList<String>(
                TV_SETTINGS,
                "com.android.vending",
                "com.mitv.dream",
                "com.spotify.tv.android",
                "com.spotify.music"
            )
        )

        fun whiteCenter(full: Bitmap, inset: Int, size: Int): Bitmap? {
            val solid = NativePixels.solid(full, inset, size)
            if (solid >= 0) {
                if (solid > size.toFloat() * size.toFloat() * 0.6f || solid < size.toFloat() * size.toFloat() * 0.02f) return null
                val glyph = NativePixels.extract(full, inset, inset, size, size, true)
                if (glyph != null) return glyph
            }
            return whiteCenterFallback(full, inset, size)
        }

        fun whiteCenterFallback(full: Bitmap, inset: Int, size: Int): Bitmap? {
            val px = IntArray(size * size)
            full.getPixels(px, 0, size, inset, inset, size, size)
            var solid = 0
            for (v in px) if (Color.alpha(v) > 128) solid++
            if (solid > px.size * 0.6f || solid < px.size * 0.02f) return null
            for (i in px.indices) px[i] = (Color.alpha(px[i]) shl 24) or 0xFFFFFF
            return Bitmap.createBitmap(px, size, size, Bitmap.Config.ARGB_8888)
        }

        /**
         * Darkening for legibility (left side for the text, bottom for the dock), painted into the
         * artwork once when it loads, so the GPU draws one full-screen image instead of three layers.
         */
        fun bakeScrims(src: Bitmap?): Bitmap? {
            if (src == null) return null
            val b = if (src.isMutable() && src.getConfig() == Bitmap.Config.ARGB_8888)
                src
            else
                src.copy(Bitmap.Config.ARGB_8888, true)
            if (b != src) src.recycle()
            val w = b!!.getWidth()
            val h = b.getHeight()
            val c = Canvas(b)
            val p = Paint(Paint.DITHER_FLAG)
            p.setShader(LinearGradient(0f, 0f, w * 0.75f, 0f, intArrayOf(-0x34000000, 0x66000000, 0x00000000), null, Shader.TileMode.CLAMP))
            c.drawRect(0f, 0f, w * 0.75f, h.toFloat(), p)
            p.setShader(LinearGradient(0f, 0f, 0f, h.toFloat(), intArrayOf(0x14000000, 0x40000000, -0x4d000000), null, Shader.TileMode.CLAMP))
            c.drawRect(0f, 0f, w.toFloat(), h.toFloat(), p)
            topShade(c, w, h)
            return b
        }

        /** A soft shade along the top so the time and status icons stay legible over bright artwork. */
        fun topShade(c: Canvas, w: Int, h: Int) {
            val p = Paint(Paint.DITHER_FLAG)
            p.setShader(LinearGradient(0f, 0f, 0f, h * 0.2f, 0x66000000, 0x00000000, Shader.TileMode.CLAMP))
            c.drawRect(0f, 0f, w.toFloat(), h * 0.2f, p)
        }

        /**
         * News layout (editorial, built for reading): a blurred, darkened copy of the photo fills the
         * screen, the photo itself sits sharp on the right ~60% and fades in from the left, and the left
         * side is a near-solid dark panel for the headline and summary. Baked once per story.
         */
        fun bakeNews(src: Bitmap?, screenW: Int, screenH: Int): Bitmap? {
            if (src == null) return null
            val plan = FloatArray(ShelfArt.FIELDS)
            ShelfArt.story(plan, screenW, screenH, src.getWidth(), src.getHeight())
            val tw = plan[ShelfArt.WIDTH].toInt()
            val th = plan[ShelfArt.HEIGHT].toInt()
            val out = Bitmap.createBitmap(tw, th, Bitmap.Config.ARGB_8888)
            val c = Canvas(out)
            val p = Paint(Paint.FILTER_BITMAP_FLAG or Paint.DITHER_FLAG)
            // Background: the photo shrunk to a few dozen pixels and stretched back (a cheap blur), darkened.
            val tiny = Bitmap.createScaledBitmap(src, 32, plan[ShelfArt.BLUR_HEIGHT].toInt(), true)
            val dst = RectF(0f, 0f, tw.toFloat(), th.toFloat())
            c.drawBitmap(tiny, null, dst, p)
            if (tiny != src) tiny.recycle()
            c.drawColor(-0x4cf4f4f0)
            // The photo, centre-cropped into the right 60%, with a soft left edge.
            dst.left = plan[ShelfArt.LEFT]
            val from = Rect(
                plan[ShelfArt.SRC_LEFT].toInt(),
                plan[ShelfArt.SRC_TOP].toInt(),
                plan[ShelfArt.SRC_RIGHT].toInt(),
                plan[ShelfArt.SRC_BOTTOM].toInt()
            )
            val layer = c.saveLayer(dst, null)
            c.drawBitmap(src, from, dst, p)
            val mask = Paint()
            mask.setXfermode(android.graphics.PorterDuffXfermode(android.graphics.PorterDuff.Mode.DST_IN))
            mask.setShader(LinearGradient(dst.left, 0f, plan[ShelfArt.FADE_END], 0f, 0x00000000, -0x1000000, Shader.TileMode.CLAMP))
            c.drawRect(dst, mask)
            c.restoreToCount(layer)
            src.recycle()
            // Reading panel on the left, then the usual bottom shade for the dock.
            p.setShader(
                LinearGradient(
                    0f,
                    0f,
                    plan[ShelfArt.PANEL_END],
                    0f,
                    intArrayOf(-0xdf4f4f0, -0x26f4f4f0, 0x000B0B10),
                    floatArrayOf(0f, 0.6f, 1f),
                    Shader.TileMode.CLAMP
                )
            )
            c.drawRect(0f, 0f, plan[ShelfArt.PANEL_END], th.toFloat(), p)
            p.setShader(LinearGradient(0f, 0f, 0f, th.toFloat(), intArrayOf(0x00000000, 0x26000000, -0x4d000000), null, Shader.TileMode.CLAMP))
            c.drawRect(0f, 0f, tw.toFloat(), th.toFloat(), p)
            topShade(c, tw, th)
            return out
        }

        fun colorDistance(x: Int, y: Int): Int {
            return (
                Math.abs(Color.red(x) - Color.red(y)) + Math.abs(Color.green(x) - Color.green(y)) +
                    Math.abs(Color.blue(x) - Color.blue(y))
                )
        }

        fun blend(x: Int, y: Int, t: Float): Int {
            return Color.rgb(
                (Color.red(x) + (Color.red(y) - Color.red(x)) * t).toInt(),
                (Color.green(x) + (Color.green(y) - Color.green(x)) * t).toInt(),
                (Color.blue(x) + (Color.blue(y) - Color.blue(x)) * t).toInt()
            )
        }

        fun packageLabel(context: Context, pkg: String?): String {
            try {
                val pm = context.getPackageManager()
                return pm.getApplicationLabel(pm.getApplicationInfo(pkg!!, 0)).toString()
            } catch (ex: PackageManager.NameNotFoundException) {
                return pkg!!
            }
        }

        /** Average colour of the icon, darkened so white logos stay readable on top of it. */
        fun tintFrom(d: Drawable?, b: Bitmap, colors: IntArray): Int {
            if (d == null) return -0xd3d3d2
            b.eraseColor(Color.TRANSPARENT)
            val old = d.copyBounds()
            d.setBounds(0, 0, 16, 16)
            d.draw(Canvas(b))
            d.setBounds(old)
            val color = NativePixels.iconColor(b, colors)
            if (color == 0) return -0xd3d3d2
            val hsv = FloatArray(3)
            Color.colorToHSV(color, hsv)
            hsv[1] = Math.min(hsv[1], 0.8f)
            hsv[2] = Math.min(hsv[2], 0.5f)
            return Color.HSVToColor(hsv)
        }

        private val CONTROL_CENTER: Any = Any()

        /** Android TV's system click on D-pad moves, select and Back (Settings -> Home -> Navigation sounds). */
        fun navSound(c: Context, ev: KeyEvent?) {
            if (ev!!.getAction() != KeyEvent.ACTION_DOWN) return
            when (ev.getKeyCode()) {
                KeyEvent.KEYCODE_DPAD_UP, KeyEvent.KEYCODE_DPAD_DOWN, KeyEvent.KEYCODE_DPAD_LEFT, KeyEvent.KEYCODE_DPAD_RIGHT -> Clicks.move(c, ev.getKeyCode())
                KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER -> if (ev.getRepeatCount() == 0) Clicks.select(c)
                KeyEvent.KEYCODE_BACK -> if (ev.getRepeatCount() == 0) Clicks.back(c)
                else -> {}
            }
        }

        fun triggerBuiltInAmbient(c: Context) {
            val host = activeInstance
            if (host != null && host.resumed) {
                host.runOnUiThread({
                    if (host !== activeInstance || !host.resumed) return@runOnUiThread
                    host.lockScreenActive = false
                    host.lockScreenFromExternal = false
                    if (host.sceneHome != null) {
                        host.sceneHome!!.sceneView.isLockScreenMode = false
                    }
                    host.enterAmbientShowcase()
                })
                return
            }
            try {
                val i = MainActivity.homeIntent(c)
                    .putExtra("panel", "ambient")
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
                c.startActivity(i)
            } catch (ignored: Exception) {}
        }

        fun triggerLockScreen(c: Context) {
            val host = activeInstance
            if (host != null && host.resumed) {
                host.runOnUiThread({ if (host === activeInstance && host.resumed) host.enterLockScreen(false) })
                return
            }
            try {
                val i = MainActivity.homeIntent(c)
                    .putExtra("panel", "lock")
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
                c.startActivity(i)
            } catch (ignored: Exception) {}
        }

        // Keep blur independent of the queue that also downloads posters and queries TV providers.
        private val BACKDROP_WORKER: java.util.concurrent.ThreadPoolExecutor = ThumbnailJobs.graphics()

        /** True when the bitmap has nothing in it at all. */
        private fun isBlank(b: Bitmap): Boolean {
            val blank = NativePixels.blank(b)
            if (blank >= 0) return blank == 1
            val stepX = Math.max(1, b.getWidth() / 24)
            val stepY = Math.max(1, b.getHeight() / 14)
            var y = 0
            while (y < b.getHeight()) {
                var x = 0
                while (x < b.getWidth()) {
                    if (Color.alpha(b.getPixel(x, y)) > 8) return false
                    x += stepX
                }
                y += stepY
            }
            return true
        }

        /** How long Back is held on Home to open Search. */
        const val BACK_HOLD_MS: Long = 1000
    }
}
