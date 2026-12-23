// Ported to Kotlin and modified by dmamontov for tvOS Home.
package com.dmamontov.tvoshome

import android.app.ActivityManager
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.Point
import android.graphics.drawable.GradientDrawable
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.wifi.WifiManager
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.text.TextUtils
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import java.util.ArrayList
import java.util.Arrays

/**
 * System-wide Control Panel overlay that can be displayed over ANY app using
 * {@link WindowManager.LayoutParams#TYPE_ACCESSIBILITY_OVERLAY} when {@link PowerService} is active,
 * or inside {@link MainActivity} when on the Home Screen.
 *
 * A shared tab strip sits above a two-column grid. The power tile spans
 * two rows. The last row has up to four circular shortcuts.
 */
object ControlPanelOverlay {

    private var activeWm: WindowManager? = null
    private var activeRoot: FrameLayout? = null
    private var activeCells: MutableList<View>? = ArrayList<View>()

    private var cachedSceneBlur: Bitmap? = null
    private val MAIN: Handler = Handler(Looper.getMainLooper())

    val isShowing: Boolean
        get() {
            return activeRoot != null
        }

    private val PROFILES: Any = Any()

    // Design units on a 960 x 540 canvas. Both overlays use the same safe area.
    val PANEL_WIDTH: Int = TvGrid.PANEL_WIDTH
    val PANEL_TOP: Int = TvGrid.PANEL_TOP
    val PANEL_END: Int = TvGrid.PANEL_END
    const val PROFILE_INSET: Int = 6
    private val HEADER: Float = TvGrid.PANEL_HEADER.toFloat()
    private val PICKER: Any = Any()

    private val POWER_TILE: Any = Any()

    // One reusable snapshot of the final layout. Both panel entry points run
    // on the main looper. Never retain the views after the panel is dismissed.
    private val centers: IntArray = IntArray(4 * 64)
    private val point: IntArray = IntArray(2)

    // ---------------------------------------------------------------- Custom Control Panel Actions & Visibility

    const val PREFS_CP: String = "control_panel"
    const val ACTION_WIFI: String = "wifi"
    const val ACTION_BLUETOOTH: String = "bluetooth"
    const val ACTION_SOUND: String = "sound"
    const val ACTION_INPUTS: String = "inputs"
    const val ACTION_AMBIENT: String = "ambient"
    const val AMBIENT_MODE_DEFAULT: String = "default"
    const val AMBIENT_MODE_LOCK_SCREEN: String = "lock_screen"
    const val AMBIENT_MODE_CUSTOM: String = "custom"
    const val ITEM_WIFI: String = "wifi"
    const val ITEM_BLUETOOTH: String = "bluetooth"
    const val ITEM_MEMORY: String = "memory"
    const val ITEM_MONITOR = "monitor"
    const val ITEM_AUDIO: String = "audio"

    // Reuse the stored visibility of the former power shortcut.
    const val ITEM_POWER: String = "power"
    const val ITEM_INPUTS: String = "inputs"

    // Preserve the old remote button's position and visibility preference.
    const val ITEM_FILES: String = "mapper"
    const val ITEM_SETTINGS: String = "settings"
    const val ITEM_SEARCH: String = "search"
    private const val ITEM_PREFIX: String = "item_enabled_"
    private val PANEL_KEYS: Array<String> = arrayOf<String>(ITEM_PREFIX + ITEM_POWER, ITEM_PREFIX + ITEM_WIFI, ITEM_PREFIX + ITEM_AUDIO, ITEM_PREFIX + ITEM_INPUTS, ITEM_PREFIX + ITEM_FILES, ITEM_PREFIX + ITEM_SETTINGS, ITEM_PREFIX + ITEM_SEARCH)

    val ALL_CP_ITEMS: Array<Array<String>> = arrayOf<Array<String>>(arrayOf<String>(ITEM_WIFI, "Wi-Fi", "Wi-Fi"), arrayOf<String>(ITEM_BLUETOOTH, "Bluetooth", "Bluetooth"), arrayOf<String>(ITEM_MONITOR, "Resource monitor", "Kaynak izleyici"), arrayOf<String>(ITEM_MEMORY, "Memory / Recent Apps", "Bellek / Son Uygulamalar"), arrayOf<String>(ITEM_AUDIO, "Audio Output", "Ses Çıkışı"), arrayOf<String>(ITEM_POWER, "Power Off", "Kapat"), arrayOf<String>(ITEM_INPUTS, "TV Inputs Shortcut", "TV Girişleri Kısayolu"), arrayOf<String>(ITEM_FILES, "Files", "Dosyalar"), arrayOf<String>(ITEM_SETTINGS, "Settings Shortcut", "Ayarlar Kısayolu"), arrayOf<String>(ITEM_SEARCH, "Smoothing", "Yumuşatma"))

    /**
     * Projector-safe Screen Off (Blackout mode): blanks the entire screen to 100% pure pitch-black (#000000)
     * and pauses active media playback without triggering hardware ACTION_SCREEN_OFF / HDMI-CEC power-down,
     * keeping projectors (such as Wanbo) running. Wakes immediately on any remote key press.
     */
    private var blackoutWm: WindowManager? = null
    private var blackoutView: View? = null
    var screenOffEnterTime: Long = 0L
        private set
    private val blackoutDownKeys: MutableSet<Int> = java.util.HashSet<Int>()

    val isScreenOffShowing: Boolean
        get() {
            return blackoutView != null
        }

    fun interface Status {
        fun get(): String
        fun focused(): String? {
            return null
        }
    }

    fun toggle(c: Context) {
        if (isShowing) {
            dismiss()
            return
        }
        if ((
            MainActivity.activeInstance != null &&
                MainActivity.activeInstance!!.resumed &&
                MainActivity.activeInstance!!.pickerLayer != null
            )
        ) {
            MainActivity.activeInstance!!.closeProfilePicker()
            return
        }
        show(c)
    }

    fun show(c: Context) {
        if (isShowing) {
            dismiss()
        }
        val host = MainActivity.activeInstance
        if (host != null && host.resumed) {
            host.runOnUiThread({ if (host === MainActivity.activeInstance && host.resumed) host.showControlCenter() })
            return
        }
        val svc = PowerService.instance
        if (svc != null) {
            try {
                showWindowOverlay(svc)
                return
            } catch (ignored: Exception) {
                // Fall back to MainActivity panel
            }
        }
        val i = MainActivity.homeIntent(c)
            .putExtra("panel", "cc")
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
        try {
            c.startActivity(i)
        } catch (ignored: Exception) {}
    }

    fun releaseOwner(owner: Context) {
        if (activeRoot != null && activeRoot!!.getContext() === owner) dismiss()
        if (blackoutView != null && blackoutView!!.getContext() === owner) dismissScreenOff()
        trimGlass()
    }

    // An attached window can still be sampling this texture.
    fun trimGlass() {
        cachedSceneBlur = null
    }

    fun dismiss() {
        if (activeRoot != null && activeWm != null) {
            val root = activeRoot
            val wm = activeWm
            activeRoot = null
            activeWm = null
            activeCells!!.clear()

            try {
                wm!!.removeViewImmediate(root)
            } catch (ignored: Exception) {}
        }
    }

    private fun dismissAll(c: Context?) {
        dismiss()
        if (c is MainActivity) {
            (c as MainActivity).closeProfilePicker()
        }
    }

    private fun getOverlayGlassBitmap(svcCtx: Context?, screenW: Int, screenH: Int): Bitmap? {
        val w = Math.max(1, screenW / 4)
        val h = Math.max(1, screenH / 4)
        val bw = Math.max(1, w / 2)
        val bh = Math.max(1, h / 2)
        var snap: Bitmap? = null
        try {
            if ((
                MainActivity.activeInstance != null &&
                    MainActivity.activeInstance!!.resumed &&
                    MainActivity.activeInstance!!.root != null
                )
            ) {
                snap = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
                val cv = android.graphics.Canvas(snap)
                cv.scale(w / screenW.toFloat(), h / screenH.toFloat())
                MainActivity.activeInstance!!.root!!.draw(cv)
                val blurred = Ui.blur(snap, bw, bh, 4, 3)
                if (blurred != null) return blurred
            }
        } catch (ignored: Throwable) {} finally
        {
            if (snap != null) snap.recycle()
        }
        if ((
            cachedSceneBlur != null && !cachedSceneBlur!!.isRecycled() &&
                cachedSceneBlur!!.getWidth() == bw && cachedSceneBlur!!.getHeight() == bh
            )
        ) {
            return cachedSceneBlur
        }
        var raw: Bitmap? = null
        try {
            val ids = Scenes.getEnabledSceneIds(svcCtx!!)
            val bgAsset = if ((ids != null && !ids.isEmpty()))
                Scenes.byId(ids.get(0)).bgAsset
            else
                "backgrounds/scene-night.jpg"
            raw = Scenes.loadAssetBitmap(svcCtx, bgAsset, w, h)
            if (raw != null) {
                cachedSceneBlur = Ui.blur(raw, bw, bh, 4, 3)
                return cachedSceneBlur
            }
        } catch (ignored: Throwable) {} finally
        {
            if (raw != null) raw.recycle()
        }
        return null
    }

    fun shade(): android.graphics.drawable.Drawable {
        // The old Mali renderer runs a fullscreen shader even for a tiny
        // change of focus. Use the centre stop as a solid scrim there.
        if (android.os.Build.VERSION.SDK_INT <= 28)
            return android.graphics.drawable.ColorDrawable(0x4B000000)
        return GradientDrawable(
            GradientDrawable.Orientation.LEFT_RIGHT,
            intArrayOf(0x46000000, 0x49000000, 0x52000000)
        )
    }

    private fun showWindowOverlay(svcCtx: Context?) {
        val wm = svcCtx!!.getSystemService(Context.WINDOW_SERVICE) as WindowManager?
        if (wm == null) return

        val screen = Ui.screen(svcCtx)
        val screenW = screen.x
        val screenH = screen.y
        val unit = Ui.unit(svcCtx)

        val layer = object : FrameLayout(svcCtx) {
            public override fun dispatchKeyEvent(ev: KeyEvent): Boolean {
                MainActivity.navSound(svcCtx, ev)
                val k = ev.getKeyCode()
                val down = ev.getAction() == KeyEvent.ACTION_DOWN
                if (k == KeyEvent.KEYCODE_BACK || k == KeyEvent.KEYCODE_ESCAPE) {
                    if (!down) {
                        val parent = getTag()
                        if (parent is Runnable)
                            (parent as Runnable).run()
                        else
                            dismiss()
                    }
                    return true
                }
                if ((
                    k == KeyEvent.KEYCODE_DPAD_UP || k == KeyEvent.KEYCODE_DPAD_DOWN ||
                        k == KeyEvent.KEYCODE_DPAD_LEFT || k == KeyEvent.KEYCODE_DPAD_RIGHT
                    )
                ) {
                    if (down) moveFocusInOverlay(svcCtx, k)
                    return true
                }
                return super.dispatchKeyEvent(ev)
            }
        }
        layer.setClickable(true)
        layer.setClipChildren(false)
        layer.setClipToPadding(false)
        layer.setOnClickListener({ v -> dismiss() })

        layer.setBackground(shade())

        val overlayBackdrop = object : MainActivity.LiquidGlass.Backdrop {
            private var fallback: Bitmap? = null
            private var requested: Boolean = false

            public override fun get(): Bitmap? {
                val home = MainActivity.activeInstance
                val live = if (home == null || home.glassSource == null) null else home.glassSource.get()
                if (live != null && !live.isRecycled()) return live
                if (!requested) {
                    requested = true
                    fallback = getOverlayGlassBitmap(svcCtx, screenW, screenH)
                }
                return fallback
            }
        }
        // If Home has no live texture, prepare the fallback before the first draw.
        overlayBackdrop.get()

        val cells = ArrayList<View>()
        val panel = buildControlPanelView(
            svcCtx, screenW, screenH, unit, overlayBackdrop, cells,
            {
                if (launchCustomAction(svcCtx, ACTION_INPUTS))
                    dismiss()
                else
                    showWindowPicker(svcCtx, PanelPicker.inputs(svcCtx), overlayBackdrop)
            },
            {
                dismiss()
                startExternal(svcCtx, Intent(svcCtx, SettingsActivity::class.java))
            },
            { showWindowPicker(svcCtx, PanelPicker.smoothing(svcCtx), overlayBackdrop) }
        )
        layer.addView(panel)
        val wlp = WindowManager.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
            (WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or WindowManager.LayoutParams.FLAG_WATCH_OUTSIDE_TOUCH),
            PixelFormat.TRANSLUCENT
        )
        wlp.gravity = Gravity.TOP or Gravity.END

        wm.addView(layer, wlp)
        activeWm = wm
        activeRoot = layer
        activeCells = cells

        panel.reveal(layer, false, false)
        if (!cells.isEmpty()) cells.get(0).requestFocus()
    }

    /**
     * Builds the unified Control Panel view used both by {@link MainActivity#showControlCenter()}
     * and the system-wide Accessibility Overlay.
     */
    fun buildControlPanelView(
        c: Context?,
        screenW: Int,
        screenH: Int,
        unit: Float,
        glassSource: MainActivity.LiquidGlass.Backdrop,
        outCells: MutableList<View>,
        onInputs: Runnable?,
        onSettings: Runnable?,
        onSearch: Runnable?
    ): PanelMotion {
        var mask = 0
        val prefs = cpPrefs(c)
        for (i in PANEL_KEYS.indices)
            if (prefs.getBoolean(PANEL_KEYS[i], true)) mask = mask or (1 shl i)
        if (!OptimizerAccess.motionSupported()) mask = mask and (1 shl PanelLayout.MOTION).inv()
        val boxes = PanelLayout.controls(unit, mask, outCells.isEmpty())
        val panel = PanelMotion(c!!, unit, dp(unit, HEADER))
        panel.setClipChildren(false)
        panel.setClipToPadding(false)

        for (slot in 0 until PanelLayout.SLOTS) {
            val offset = 2 + 4 * slot
            val x = boxes[offset]
            if (x < 0) continue
            val y = boxes[offset + 1]
            val width = boxes[offset + 2]
            val height = boxes[offset + 3]
            val glyph: String
            var title: String? = null
            var description: String? = null
            var status: Status? = null
            val click: View.OnClickListener
            when (slot) {
                PanelLayout.POWER -> {
                    glyph = "power"
                    title = I18n.s(c, "Power Off", "Kapat")
                    click = View.OnClickListener { v ->
                        if (c is MainActivity)
                            (c as MainActivity).showPowerPicker()
                        else
                            showWindowPicker(c, PanelPicker.power(c), glassSource)
                    }
                }
                PanelLayout.NETWORK -> {
                    val network = activeNetwork(c)
                    val wired = network != null && network.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET)
                    glyph = if (wired) "ethernet" else "wifi"
                    title = if (wired) I18n.s(c, "Network", "Ağ") else "Wi-Fi"
                    status = Status { networkState(c, network) }
                    click = View.OnClickListener { v ->
                        dismissAll(c)
                        openWifiSettings(c)
                    }
                }
                PanelLayout.AUDIO -> {
                    glyph = "audio"
                    title = if (I18n.LANG_RU == I18n.getLang(c)) "Аудио" else I18n.s(c, "Audio", "Ses")
                    click = View.OnClickListener { v -> showAudio(c, v, glassSource) }
                }
                PanelLayout.INPUTS -> {
                    glyph = "panelInput"
                    description = I18n.s(c, "Inputs", "Girişler")
                    click = View.OnClickListener { v -> if (onInputs != null) onInputs.run() }
                }
                PanelLayout.FILES -> {
                    glyph = "panelFiles"
                    description = I18n.s(c, "Files", "Dosyalar")
                    click = View.OnClickListener { v ->
                        dismissAll(c)
                        FilesActivity.open(c)
                    }
                }
                PanelLayout.SETTINGS -> {
                    glyph = "panelGear"
                    description = I18n.s(c, "Settings", "Ayarlar")
                    click = View.OnClickListener { v -> if (onSettings != null) onSettings.run() }
                }
                PanelLayout.MOTION -> {
                    glyph = "panelMotion"
                    description = I18n.s(c, "Smoothing", "Yumuşatma")
                    click = View.OnClickListener { v -> if (onSearch != null) onSearch.run() }
                }
                else -> throw AssertionError(slot)
            }
            val tile = makeTile(
                c, panel, x, y, width, height, unit, screenW, screenH, glassSource,
                glyph, title, status, click
            )
            if (slot == PanelLayout.POWER) tile.setTag(POWER_TILE)
            if (description != null) tile.setContentDescription(description)
            if (slot == PanelLayout.AUDIO) {
                tile.setContentDescription(title + ", " + audioState(c))
                tile.setOnLongClickListener({ v ->
                    dismissAll(c)
                    openSoundSettings(c)
                    true
                })
            }
            outCells.add(tile)
        }
        if (boxes[PanelLayout.SEPARATED] != 0) panel.useSeparateLayers()
        addTabs(c, panel, screenW, screenH, unit, glassSource, outCells, false)
        val plp = FrameLayout.LayoutParams(boxes[0], boxes[1], Gravity.TOP or Gravity.END)
        plp.topMargin = dp(unit, PANEL_TOP.toFloat())
        plp.rightMargin = dp(unit, PANEL_END.toFloat())
        panel.setLayoutParams(plp)
        return panel
    }

    private fun addTabs(
        c: Context?,
        panel: PanelMotion,
        screenW: Int,
        screenH: Int,
        unit: Float,
        glassSource: MainActivity.LiquidGlass.Backdrop,
        outCells: MutableList<View>,
        profiles: Boolean
    ): IntArray {
        val memory = isItemEnabled(c, ITEM_MEMORY)
        val bluetoothEnabled = isItemEnabled(c, ITEM_BLUETOOTH)
        val monitor = NativeCore.READY && isItemEnabled(c, ITEM_MONITOR)
        val pos = PanelLayout.tabs(unit, memory, bluetoothEnabled, if (profiles) outCells.size else 0, monitor)
        if (profiles) {
            for (i in outCells.indices) {
                val lp = FrameLayout.LayoutParams(
                    pos[PanelLayout.PORTRAIT],
                    ViewGroup.LayoutParams.WRAP_CONTENT
                )
                lp.leftMargin = pos[PanelLayout.PROFILES + 2 * i]
                lp.topMargin = pos[PanelLayout.PROFILES + 2 * i + 1]
                panel.addCell(outCells.get(i), lp)
            }
        }
        val diameter = pos[PanelLayout.DIAMETER]
        addClock(c, panel, pos[PanelLayout.CLOCK], unit, diameter)
        if (monitor) {
            val tab = makeTile(
                c, panel, pos[PanelLayout.MONITOR], 0, diameter, diameter, unit,
                screenW, screenH, glassSource, "monitor", null, null, { v ->
                    showMonitor(c!!, v, glassSource)
                }
            )
            tab.contentDescription = getItemTitle(c!!, ITEM_MONITOR)
            outCells.add(tab)
        }
        if (memory) {
            val ram = makeTile(
                c, panel, pos[PanelLayout.MEMORY], 0, diameter, diameter, unit,
                screenW, screenH, glassSource, "memory", null, null, { v ->
                    dismissAll(c)
                    RecentAppsOverlay.show(c!!)
                }
            )
            ram.setContentDescription(I18n.s(c!!, "Memory", "Bellek") + " " + memoryState(c))
            outCells.add(ram)
        }
        if (bluetoothEnabled) {
            val bluetooth = makeTile(
                c, panel, pos[PanelLayout.BLUETOOTH], 0, diameter, diameter, unit,
                screenW, screenH, glassSource, "bluetooth", null, null, { v ->
                    dismissAll(c)
                    openBluetoothSettings(c)
                }
            )
            bluetooth.setContentDescription("Bluetooth " + bluetoothState(c))
            outCells.add(bluetooth)
        }
        val account = makeTile(
            c, panel, pos[PanelLayout.ACCOUNT], 0, diameter, diameter, unit,
            screenW, screenH, glassSource, "person", null, null, { v ->
                if (c is MainActivity)
                    (c as MainActivity).showProfilePicker(false)
                else {
                    dismiss()
                    startExternal(c, MainActivity.homeIntent(c!!).putExtra("pick_profile", true))
                }
            }
        )
        panel.avatar = account
        val face = (account as LinearLayout).getChildAt(0) as ImageView
        Profiles.showAvatar(face, Profiles.selection(c!!), face.getLayoutParams().width)
        val border = GradientDrawable()
        border.setShape(GradientDrawable.OVAL)
        border.setStroke(Math.max(1, dp(unit, 1.25f)), -0x19000001)
        face.setForeground(border)
        account.setContentDescription(I18n.s(c, "Switch Profile", "Profil Değiştir"))
        outCells.add(account)
        val find = makeTile(
            c, panel, pos[PanelLayout.SEARCH], 0, diameter, diameter, unit,
            screenW, screenH, glassSource, "search", null, null, { v ->
                if (c is MainActivity)
                    (c as MainActivity).showSearch(null)
                else {
                    dismiss()
                    startExternal(c, MainActivity.homeIntent(c).putExtra("panel", "search"))
                }
            }
        )
        find.setContentDescription(I18n.s(c, "Search", "Ara"))
        outCells.add(find)
        val controls = makeTile(
            c, panel, pos[PanelLayout.CONTROLS], 0, diameter, diameter, unit,
            screenW, screenH, glassSource, "controls", null, null, { v ->
                if (profiles)
                    (c as MainActivity).showControlCenter()
                else
                    dismissAll(c)
            }
        )
        controls.setContentDescription(I18n.s(c, "Close", "Kapat"))
        if (profiles) {
            outCells.add(controls)
            account.setOnClickListener({ v -> outCells.get(0).requestFocus() })
        } else
            outCells.add(0, controls)
        return pos
    }

    fun profilePanel(host: MainActivity, cells: MutableList<View>): PanelMotion {
        val unit = host.unit
        val panel = PanelMotion(host, unit, dp(unit, HEADER))
        panel.setTag(PROFILES)
        panel.profiles = true
        panel.setClipChildren(false)
        val pos = addTabs(host, panel, host.screenW, host.screenH, unit, host.glassSource, cells, true)
        val lp = FrameLayout.LayoutParams(
            pos[PanelLayout.WIDTH],
            pos[PanelLayout.HEIGHT],
            Gravity.TOP or Gravity.END
        )
        lp.topMargin = dp(unit, PANEL_TOP.toFloat())
        lp.rightMargin = dp(unit, PANEL_END.toFloat())
        panel.setLayoutParams(lp)
        return panel
    }

    fun pickerShell(c: Context?, unit: Float, title: String, height: Int): PanelMotion {
        val panel = PanelMotion(c!!, unit, dp(unit, HEADER))
        panel.setTag(PICKER)
        panel.setClipChildren(false)
        val w = TvGrid.controls(unit).width
        val heading = TextView(c)
        panel.title = heading
        heading.setText(title)
        heading.setTypeface(Ui.font(c, "semibold"))
        heading.setTextColor(Color.WHITE)
        heading.setSingleLine(true)
        heading.setEllipsize(TextUtils.TruncateAt.END)
        heading.setGravity(Gravity.CENTER_VERTICAL)
        Ui.textSize(heading, 15f)
        panel.addView(heading, FrameLayout.LayoutParams(w, dp(unit, 30f)))
        val lp = FrameLayout.LayoutParams(w, height, Gravity.TOP or Gravity.END)
        lp.topMargin = dp(unit, PANEL_TOP.toFloat())
        lp.rightMargin = dp(unit, PANEL_END.toFloat())
        panel.setLayoutParams(lp)
        return panel
    }

    /** Shared by inputs, settings, smoothing and power actions. */
    fun buildPicker(
        c: Context?,
        screenW: Int,
        screenH: Int,
        unit: Float,
        source: MainActivity.LiquidGlass.Backdrop,
        cells: MutableList<View>,
        page: PanelPicker?,
        clicks: Array<View.OnClickListener?>
    ): PanelMotion {
        val columns = page!!.visibleColumns
        val grid = PanelLayout.picker(unit, screenH, page.labels.size, columns)
        val panel = pickerShell(c, unit, page.title, grid[2])
        for (i in page.labels.indices) {
            val x = if (i % columns == 0) 0 else grid[3]
            val y = grid[4 + i / columns]
            cells.add(
                makeTile(
                    c, panel, x, y, grid[0], grid[1], unit, screenW, screenH, source,
                    page.glyphs[i]!!, page.labels[i], page.statuses[i], clicks[i]!!, page.checked == i
                )
            )
        }
        return panel
    }

    private fun addClock(c: Context?, panel: PanelMotion, w: Int, unit: Float, diameter: Int) {
        val clock = StatusClock(c!!, true)
        panel.clock = clock
        clock.setTextColor(-0x29000001)
        Ui.type(clock, "medium", 13f)
        clock.setGravity(Gravity.CENTER_VERTICAL or Gravity.START)
        clock.setPadding(dp(unit, 2f), 0, 0, dp(unit, 1f))
        if (android.os.Build.VERSION.SDK_INT >= 26)
            clock.setAutoSizeTextTypeUniformWithConfiguration(
                dp(unit, 9f),
                dp(unit, 12.5f),
                1,
                android.util.TypedValue.COMPLEX_UNIT_PX
            )
        panel.addView(clock, FrameLayout.LayoutParams(w, diameter))
    }

    private fun makeTile(
        c: Context?,
        panel: PanelMotion,
        x: Int,
        y: Int,
        w: Int,
        h: Int,
        unit: Float,
        screenW: Int,
        screenH: Int,
        source: MainActivity.LiquidGlass.Backdrop,
        glyph: String,
        title: String?,
        status: Status?,
        click: View.OnClickListener
    ): View {
        return makeTile(c, panel, x, y, w, h, unit, screenW, screenH, source, glyph, title, status, click, false)
    }

    fun makeTile(
        c: Context?,
        panel: PanelMotion,
        x: Int,
        y: Int,
        w: Int,
        h: Int,
        unit: Float,
        screenW: Int,
        screenH: Int,
        glassSource: MainActivity.LiquidGlass.Backdrop?,
        glyph: String,
        title: String?,
        status: Status?,
        click: View.OnClickListener,
        checked: Boolean
    ): View {
        val iconOnly = title == null
        val picker = panel.getTag() === PICKER
        val output = !picker && "audio" == glyph
        val device = picker && ("speaker" == glyph || "headphones" == glyph)
        // Tabs use a bare symbol at rest. Shortcuts keep a circular glass surface.
        val square = !picker && "power" == glyph
        val portrait = "person" == glyph
        val tab = iconOnly && y == 0
        val activeTab = (tab && ((("person" == glyph && panel.getTag() === PROFILES) || ("controls" == glyph && panel.getTag() !== PROFILES))))
        val radius = if (square) h * 0.234f else Math.min(w, h) / 2f

        val idleBg: android.graphics.drawable.Drawable?
        val glass: MainActivity.LiquidGlass?
        if (tab) {
            glass = null
            idleBg = null
        } else if (glassSource != null) {
            val g = MainActivity.LiquidGlass(
                radius,
                0x22FFFFFF,
                glassSource,
                screenW,
                screenH,
                unit
            ).panelMaterial()
            g.refract()
            g.lens = dp(unit, if (square) 4f else 2.5f).toFloat()
            g.rimStrength = 0.50f
            glass = g
            idleBg = g
        } else {
            glass = null
            val darkGlass = GradientDrawable()
            darkGlass.setCornerRadius(radius)
            darkGlass.setColor(-0x27e1e1da)
            darkGlass.setStroke(Math.max(1, dp(unit, 1f)), 0x33FFFFFF)
            idleBg = darkGlass
        }

        val t = LinearLayout(c)
        t.setOrientation(if (square) LinearLayout.VERTICAL else LinearLayout.HORIZONTAL)
        t.setGravity(Gravity.CENTER)
        t.setBackground(idleBg)
        // Keep only the small lenses resident on low-end GPUs. Invalidating
        // a button (focus, status or scene change) refreshes its texture,
        // while the other buttons no longer redraw their paths each frame.
        if (!tab && glass != null && android.os.Build.VERSION.SDK_INT <= 28)
            t.setLayerType(View.LAYER_TYPE_HARDWARE, null)
        t.setFocusable(true)
        t.setClickable(true)
        // Reserve the checkmark column on every row of the two-column
        // selector. All labels should keep the same start when selection moves.
        val compactChoice = picker && "wave" == glyph
        val gs = dp(
            unit,
            (
                if (portrait)
                    20
                else if (tab)
                    16
                else if (square)
                    59
                else if (iconOnly)
                    24
                else if (device)
                    20
                else if (compactChoice) 19 else if ("wifi" == glyph) 24 else if ("audio" == glyph) 25 else 23
                ).toFloat()
        )
        val iconCenter = dp(unit, (if (compactChoice) 18 else if (device) 20 else 24).toFloat())
        val labelStart = dp(unit, (if (compactChoice) 32 else if (device) 36 else 43).toFloat())
        if (square)
            t.setPadding(0, dp(unit, 7f), 0, 0)
        else if (!iconOnly) t.setPadding(iconCenter - gs / 2, 0, dp(unit, (if (compactChoice) 8 else if (checked) 10 else 6).toFloat()), 0)
        val markSize = dp(unit, 14f)
        val markGap = dp(unit, 3f)
        val gi = ImageView(c)
        val powerOption = picker && ("power" == glyph || "restart" == glyph || "trash" == glyph)
        val baseIconColor = if (("wifi" == glyph || "ethernet" == glyph))
            -0xff2907
        else if (powerOption)
            -0x969f
        else
            Color.WHITE
        // The account tab gets its real avatar immediately after construction.
        if (!portrait || !tab) gi.setImageBitmap(Glyphs.get(glyph, gs, baseIconColor))
        t.addView(gi, LinearLayout.LayoutParams(gs, gs))

        var sub: TextView? = null
        var labelView: TextView? = null
        if (!iconOnly) {
            val texts = LinearLayout(c)
            texts.setOrientation(LinearLayout.VERTICAL)
            texts.setGravity(Gravity.START)

            val tt = TextView(c)
            Ui.type(tt, if (picker) "medium" else "regular", if (picker) (if (w > dp(unit, 110f)) 13f else 11.5f) else 12f)
            if (!picker && !square) tt.setLetterSpacing(-0.006f)
            tt.setIncludeFontPadding(false)
            tt.setTextColor(Color.WHITE)
            tt.setText(title)
            val wrap = !square && status == null && !output
            tt.setMaxLines(if (wrap && !compactChoice) 2 else 1)
            if (wrap) {
                tt.setBreakStrategy(android.text.Layout.BREAK_STRATEGY_SIMPLE)
                tt.setHyphenationFrequency(android.text.Layout.HYPHENATION_FREQUENCY_NONE)
                val available = (w - labelStart - t.getPaddingRight() - (if (checked || compactChoice) markSize + markGap else 0)).toFloat()
                val longest = if (compactChoice) tt.getPaint().measureText(title) else longestWord(tt, title)
                // Keep a little room for Android's per-glyph rounding in a narrow capsule.
                val safe = available - dp(unit, 1.5f)
                if (longest > safe) tt.setTextScaleX(Math.max(0.84f, safe / longest))
            }
            if (device) {
                // Reserve the checkmark even while disconnected, so a long name
                // keeps its distinguishing suffix and doesn't jump on connect.
                val room = (w - labelStart - dp(unit, 12f) - markGap - markSize).toFloat()
                val length = tt.getPaint().measureText(title)
                if (length > room) {
                    Ui.textSize(tt, Math.max(11f, 12.7f * room / length))
                    // TV TextView rounds glyph advances individually at small sizes.
                    tt.setTextScaleX(Math.max(0.86f, Math.min(0.94f, room * 0.94f / tt.getPaint().measureText(title))))
                }
                tt.setSingleLine(true)
            }
            tt.setEllipsize(if (device) TextUtils.TruncateAt.MIDDLE else TextUtils.TruncateAt.END)
            labelView = tt
            texts.addView(tt)

            if (status != null || output) {
                sub = TextView(c)
                Ui.type(sub, "regular", if (output) 9f else 11f)
                sub.setIncludeFontPadding(false)
                sub.setTextColor(-0x59000001)
                if (output)
                    sub.setVisibility(View.GONE)
                else
                    sub.setText(status!!.get())
                sub.setSingleLine(true)
                sub.setEllipsize(TextUtils.TruncateAt.END)
                texts.addView(sub)
                if (status is HdmiSignal) status.attach(sub)
            }

            val tlp = if (square)
                LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT)
            else
                LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            if (square)
                tlp.topMargin = dp(unit, 6f)
            else {
                tlp.leftMargin = labelStart - t.getPaddingLeft() - gs
                if (!picker) tlp.topMargin = dp(unit, 1f)
            }
            t.addView(texts, tlp)
            if (output) t.addOnAttachStateChangeListener(AudioTile(t, gi, sub, title, gs, unit))
        }

        val mark = if (checked) ImageView(c) else null
        if (checked) {
            mark!!.setImageBitmap(Glyphs.get("checkCircle", markSize, Color.WHITE))
            val mlp = LinearLayout.LayoutParams(markSize, markSize)
            mlp.leftMargin = markGap
            t.addView(mark, mlp)
            t.setSelected(true)
        }
        val subRef = sub
        val titleRef = labelView
        val focusHint = if (status == null) null else status.focused()
        // Fallback focus surface and selected tab.
        val focusBg = if (glass == null) GradientDrawable() else null
        if (focusBg != null) {
            focusBg.setCornerRadius(radius)
            focusBg.setColor(Ui.FOCUS)
            focusBg.setStroke(Math.max(1, dp(unit, 1f)), 0x66FFFFFF)
        }

        val ink = Ui.INK
        val selectedTab = if (activeTab) GradientDrawable() else null
        if (selectedTab != null) {
            selectedTab.setCornerRadius(radius)
            selectedTab.setColor(0x47FFFFFF)
            t.setBackground(selectedTab)
        }

        t.setOnFocusChangeListener({ v, has ->

            if (tab) {
                t.setBackground(if (has) focusBg else selectedTab)
            } else if (glass != null) {
                glass.setLit(has)
                glass.setRimStrength(if (has) 1.05f else 0.50f)
            } else {
                t.setBackground(if (has) focusBg else idleBg)
            }
            if (output && gi.getBackground() != null)
                gi.clearColorFilter()
            else if (has && ("wifi" == glyph || "ethernet" == glyph))
                gi.setColorFilter(-0xff7a1a)
            else if (has && !portrait && !powerOption)
                gi.setColorFilter(ink)
            else
                gi.clearColorFilter()
            if (mark != null) mark.setColorFilter(if (has) ink else Color.WHITE)
            val tt = titleRef
            if (tt != null) {
                tt.setTextColor(if (has) ink else Color.WHITE)
            }
            if (subRef != null) {
                subRef.setTextColor(if (has) -0x55e9e8e5 else -0x59000001)
                if (focusHint != null) subRef.setText(if (has) focusHint else status!!.get())
            }
            // The reference expands each edge by about 2.5 units, including
            // circular shortcuts. A constant scale made small buttons barely lift.
            val lift = if (!has) 1f else if (tab) 1.13f else if (square) TvGrid.powerLift(w, unit) else TvGrid.controlLift(w, unit)
            v.animate().scaleX(lift).scaleY(lift).translationZ((if (has) dp(unit, 4f) else 0).toFloat())
                .setDuration((if (has) 165 else 200).toLong()).setInterpolator(MainActivity.FOCUS_CURVE).start()
        })

        t.setOnClickListener({ v ->
            click.onClick(v)
            if (subRef != null && status != null && focusHint == null)
                v.postDelayed({ if (v.isAttachedToWindow()) subRef.setText(status.get()) }, 150)
        })

        val lp = FrameLayout.LayoutParams(w, h)
        lp.leftMargin = x
        lp.topMargin = y
        panel.addCell(t, lp)
        return t
    }

    // Measure the same ranges as splitting on spaces and newlines without
    // allocating a matcher, a string array and one temporary string per word.
    private fun longestWord(label: TextView, title: String?): Float {
        var longest = 0f
        var start = 0
        for (i in 0..title!!.length) {
            if (i < title.length && title[i] != ' ' && title[i] != '\n') continue
            if (start != i) longest = Math.max(longest, label.getPaint().measureText(title, start, i))
            start = i + 1
        }
        return longest
    }

    private fun showMonitor(c: Context, anchor: View, glass: MainActivity.LiquidGlass.Backdrop) {
        val home = c as? MainActivity
        val layer = (if (home == null) activeRoot else home.pickerLayer) ?: return
        if (!anchor.isShown || layer.tag is Runnable) return
        val tag = layer.tag
        val previous = if (home == null) activeCells else home.pickerCells
        val parent = layer.getChildAt(0) as PanelMotion
        val card = ResourcePanel(c, glass)
        val cells = arrayListOf<View>(card)
        if (home == null) activeCells = cells else home.pickerCells = cells
        val back = parent.push(layer, card.panel, anchor, card)
        val close = Runnable {
            card.close()
            card.setOnClickListener(null)
            layer.tag = tag
            if (home == null) activeCells = previous else home.pickerCells = previous
            back.run()
            if (anchor.isInTouchMode) anchor.requestFocusFromTouch()
        }
        layer.tag = close
        card.setOnClickListener { close.run() }
    }

    private fun showAudio(c: Context?, anchor: View, glass: MainActivity.LiquidGlass.Backdrop) {
        val home = if (c is MainActivity) c as MainActivity? else null
        val layer = if (home == null) activeRoot else home.pickerLayer
        if (layer == null || !anchor.isShown() || layer.getTag() is Runnable) return
        val previousTag = layer.getTag()
        val previous = if (home == null) activeCells else home.pickerCells
        val parent = layer.getChildAt(0) as PanelMotion
        val audio = AudioPanel(c!!, layer, glass)
        if (home == null)
            activeCells = audio.cells
        else
            home.pickerCells = audio.cells
        val back = parent.push(layer, audio.panel, anchor, audio.cells.get(0))
        layer.setTag(
            Runnable {
                if (audio.cancelForget()) return@Runnable
                audio.close()
                layer.setTag(previousTag)
                if (home == null)
                    activeCells = previous
                else
                    home.pickerCells = previous
                back.run()
                if (anchor.isInTouchMode()) anchor.requestFocusFromTouch()
            }
        )
        audio.start()
    }

    /** Keep the foreground app and the existing overlay window in place for submenus. */
    private fun showWindowPicker(c: Context?, page: PanelPicker?, source: MainActivity.LiquidGlass.Backdrop) {
        val layer = activeRoot
        if (layer == null || page == null || layer.getTag() != null) return
        val parent = layer.getChildAt(0) as PanelMotion
        val previous = layer.findFocus()
        val parentCells = activeCells
        val cells = ArrayList<View>()
        val clicks = arrayOfNulls<View.OnClickListener>(page.labels.size)
        for (i in page.labels.indices) {
            val action = page.actions[i]
            clicks[i] = View.OnClickListener { v ->
                if (layer !== activeRoot || !page.accepts(v)) return@OnClickListener
                dismiss()
                if (action != null) action.run()
            }
        }
        val screen = Ui.screen(c!!)
        val panel = buildPicker(
            c,
            screen.x,
            screen.y,
            Ui.unit(c),
            source,
            cells,
            page,
            clicks
        )
        activeCells = cells
        val back = parent.push(layer, panel, previous, cells.get(page.focus))
        layer.setTag(
            Runnable {
                layer.setTag(null)
                activeCells = parentCells
                back.run()
            }
        )
    }

    fun moveInPanel(cells: List<View>?, current: View?, key: Int, min: Int) {
        val count = cells!!.size
        val index = cells.indexOf(current)
        if (index < 0) return
        val data = if (count <= centers.size / 4) centers else IntArray(4 * count)
        for (i in 0 until count) {
            val view = cells.get(i)
            PanelMotion.center(view, point)
            data[4 * i] = point[0]
            data[4 * i + 1] = point[1]
            data[4 * i + 2] = view.getHeight()
            data[4 * i + 3] = if (view.getTag() === POWER_TILE) 1 else 0
        }
        val next = if (NativeCore.READY && count <= 64)
            NativeCore.move(data, count, index, key, min)
        else
            TvGrid.moveFallback(data, count, index, key, min)
        if (next >= 0) cells.get(next).requestFocus()
    }

    private fun moveFocusInOverlay(c: Context?, keyCode: Int) {
        if (activeCells == null || activeCells!!.isEmpty()) return
        var cur: View? = null
        for (v in activeCells!!) {
            if (v.isFocused()) {
                cur = v
                break
            }
        }
        if (cur == null) {
            activeCells!!.get(0).requestFocus()
            return
        }
        if (AudioPanel.move(cur, keyCode)) return
        moveInPanel(activeCells, cur, keyCode, 8)
    }

    // ---------------------------------------------------------------- Live States & Actions

    private fun activeNetwork(c: Context?): NetworkCapabilities? {
        try {
            val cm = c!!.getSystemService<ConnectivityManager>(ConnectivityManager::class.java)
            return if (cm == null) null else cm.getNetworkCapabilities(cm.getActiveNetwork())
        } catch (ignored: SecurityException) {
            return null
        }
    }

    private fun networkState(c: Context?, nc: NetworkCapabilities?): String {
        if (nc == null) return I18n.s(c!!, "Not Connected", "Bağlı Değil")
        if (nc.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET)) return "Ethernet"
        if (!nc.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)) return I18n.s(c!!, "Connected", "Bağlı")
        try {
            val wm = c!!.getApplicationContext().getSystemService<WifiManager>(WifiManager::class.java)
            val ssid = wm.getConnectionInfo().getSSID()
            if (ssid == null || ssid.contains("unknown ssid")) return I18n.s(c, "Connected", "Bağlı")
            return ssid.replace("\"", "")
        } catch (e: Exception) {
            return I18n.s(c!!, "Connected", "Bağlı")
        }
    }

    fun bluetoothState(c: Context?): String {
        try {
            val am = c!!.getSystemService<AudioManager>(AudioManager::class.java)
            if (am != null) {
                for (d in am.getDevices(AudioManager.GET_DEVICES_OUTPUTS)) {
                    if ((d.getType() == AudioDeviceInfo.TYPE_BLUETOOTH_A2DP || d.getType() == AudioDeviceInfo.TYPE_BLUETOOTH_SCO)) {
                        val name = d.getProductName()
                        if (name != null && name.length > 0) return name.toString()
                    }
                }
            }
            val ba = BluetoothAdapter.getDefaultAdapter()
            if (ba != null) {
                if (!ba.isEnabled()) return I18n.s(c, "Off", "Kapalı")
                try {
                    val bonded = ba.getBondedDevices()
                    if (bonded != null && !bonded.isEmpty()) {
                        return bonded.size.toString() + I18n.s(c, " paired", " eşleşmiş")
                    }
                } catch (ignored: SecurityException) {}

                return I18n.s(c, "On", "Açık")
            }
        } catch (ignored: Exception) {}

        return I18n.s(c!!, "Settings", "Ayarlar")
    }

    fun memoryUsed(c: Context?): Float {
        val am = c!!.getSystemService<ActivityManager>(ActivityManager::class.java)
        val mi = ActivityManager.MemoryInfo()
        am.getMemoryInfo(mi)
        return if (mi.totalMem > 0) 1f - mi.availMem / mi.totalMem.toFloat() else 0f
    }

    fun memoryState(c: Context?): String {
        val label = I18n.s(c!!, "% used · Recent Apps", "% kullanımda · Son Uygulamalar")
        val separator = label.indexOf(" · ")
        return Math.round(memoryUsed(c) * 100).toString() + (if (separator > 0) label.substring(0, separator) else label)
    }

    fun cleanMemory(c: Context) {
        RecentCapture.clearFrames()
        val am = c.getSystemService<ActivityManager>(ActivityManager::class.java)
        val apps = Suggestions.installedRecent(c)
        if (apps.isEmpty()) {
            Toast.makeText(c, I18n.s(c, "No apps to close", "Kapatılacak uygulama yok"), Toast.LENGTH_SHORT).show()
            return
        }
        val miBefore = ActivityManager.MemoryInfo()
        am.getMemoryInfo(miBefore)
        val before = miBefore.availMem
        for (pkg in apps) {
            try {
                am.killBackgroundProcesses(pkg)
            } catch (ignored: Exception) {}
        }
        MAIN.postDelayed({
            c.getSharedPreferences("clean", Context.MODE_PRIVATE).edit().remove("recent").apply()
            val miAfter = ActivityManager.MemoryInfo()
            am.getMemoryInfo(miAfter)
            val freed = Math.max(0, miAfter.availMem - before) / (1024 * 1024)

            Toast.makeText(
                c,
                I18n.s(
                    c,
                    "Closed " + apps.size + (if (apps.size == 1) " app" else " apps") + (if (freed > 0) " · freed " + freed + " MB" else ""),
                    apps.size.toString() + " uygulama kapatıldı" + (if (freed > 0) " · " + freed + " MB boşaltıldı" else "")
                ),
                Toast.LENGTH_SHORT
            ).show()
        }, 500)
    }

    fun audioState(c: Context?): String {
        val am = c!!.getSystemService<AudioManager>(AudioManager::class.java)
        for (d in am.getDevices(AudioManager.GET_DEVICES_OUTPUTS)) {
            when (d.getType()) {
                AudioDeviceInfo.TYPE_BLUETOOTH_A2DP -> return d.getProductName().toString()
                AudioDeviceInfo.TYPE_HDMI_ARC, AudioDeviceInfo.TYPE_HDMI_EARC -> return "HDMI ARC"
                else -> {}
            }
        }
        return I18n.s(c, "TV Speakers", "TV Hoparlörü")
    }

    fun cpPrefs(c: Context?): android.content.SharedPreferences {
        return c!!.getSharedPreferences(PREFS_CP, Context.MODE_PRIVATE)
    }

    fun getItemTitle(c: Context, itemKey: String): String {
        for (row in ALL_CP_ITEMS) {
            if (row[0] == itemKey) {
                return I18n.s(c, row[1], row[2])
            }
        }
        return itemKey
    }

    fun isItemEnabled(c: Context?, itemKey: String?): Boolean {
        if (c == null || itemKey == null) return true
        return cpPrefs(c).getBoolean(ITEM_PREFIX + itemKey, true)
    }

    fun setItemEnabled(c: Context?, itemKey: String?, enabled: Boolean) {
        if (c == null || itemKey == null) return
        cpPrefs(c).edit().putBoolean(ITEM_PREFIX + itemKey, enabled).apply()
    }

    fun isAmbientLockScreenMode(c: Context?): Boolean {
        if (c == null) return false
        return AMBIENT_MODE_LOCK_SCREEN == cpPrefs(c).getString("ambient_mode_type", AMBIENT_MODE_DEFAULT)
    }

    fun setAmbientLockScreenMode(c: Context?, lockScreen: Boolean) {
        if (c == null) return
        cpPrefs(c).edit()
            .putString("ambient_mode_type", if (lockScreen) AMBIENT_MODE_LOCK_SCREEN else AMBIENT_MODE_DEFAULT)
            .remove(ACTION_AMBIENT + "_pkg")
            .remove(ACTION_AMBIENT + "_cls")
            .remove(ACTION_AMBIENT + "_label")
            .apply()
    }

    fun hasCustomAction(c: Context, key: String): Boolean {
        if (ACTION_AMBIENT == key && isAmbientLockScreenMode(c)) {
            return false
        }
        val pkg = cpPrefs(c).getString(key + "_pkg", "")
        return pkg != null && !pkg.isEmpty()
    }

    fun getCustomPkg(c: Context?, key: String): String? {
        return cpPrefs(c).getString(key + "_pkg", "")
    }

    fun getCustomCls(c: Context?, key: String): String? {
        return cpPrefs(c).getString(key + "_cls", "")
    }

    fun getActionSummary(c: Context, key: String): String? {
        if (ACTION_AMBIENT == key && isAmbientLockScreenMode(c)) {
            return I18n.s(c, "Lock Screen", "Kilit Ekranı")
        }
        val pkg = getCustomPkg(c, key)
        if (pkg == null || pkg.isEmpty()) {
            return I18n.s(c, "Default (Automatic)", "Varsayılan (Otomatik)")
        }
        val label = cpPrefs(c).getString(key + "_label", "")
        if (label != null && !label.isEmpty()) return label
        val cls = getCustomCls(c, key)
        return if (cls != null && !cls.isEmpty()) (pkg + " · " + cls) else pkg
    }

    fun setCustomAction(c: Context, key: String, pkg: String?, cls: String?, label: String?) {
        val ed = cpPrefs(c).edit()
            .putString(key + "_pkg", if (pkg != null) pkg else "")
            .putString(key + "_cls", if (cls != null) cls else "")
            .putString(key + "_label", if (label != null) label else "")
        if (ACTION_AMBIENT == key) {
            ed.putString("ambient_mode_type", AMBIENT_MODE_CUSTOM)
        }
        ed.apply()
    }

    fun clearCustomAction(c: Context, key: String) {
        val ed = cpPrefs(c).edit()
            .remove(key + "_pkg")
            .remove(key + "_cls")
            .remove(key + "_label")
        if (ACTION_AMBIENT == key) {
            ed.putString("ambient_mode_type", AMBIENT_MODE_DEFAULT)
        }
        ed.apply()
    }

    fun clearAllCustomActions(c: Context) {
        val ed = cpPrefs(c).edit()
        for (k in arrayOf<String>(ACTION_WIFI, ACTION_BLUETOOTH, ACTION_SOUND, ACTION_INPUTS, ACTION_AMBIENT)) {
            ed.remove(k + "_pkg").remove(k + "_cls").remove(k + "_label")
        }
        ed.putString("ambient_mode_type", AMBIENT_MODE_DEFAULT)
        ed.apply()
    }

    /** Launches the user-configured app/activity for a Control Panel item if one is set. */
    fun launchCustomAction(c: Context?, key: String): Boolean {
        val pkg = getCustomPkg(c, key)
        if (pkg == null || pkg.isEmpty()) return false
        val cls = getCustomCls(c, key)
        try {
            if (cls != null && !cls.isEmpty()) {
                val i = Intent()
                i.setComponent(ComponentName(pkg, cls))
                i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                c!!.startActivity(i)
                return true
            }
            val pm = c!!.getPackageManager()
            var launch: Intent? = pm.getLeanbackLaunchIntentForPackage(pkg)
            if (launch == null) launch = pm.getLaunchIntentForPackage(pkg)
            if (launch != null) {
                launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                c.startActivity(launch)
                return true
            }
        } catch (e: Exception) {
            // Unexported OEM activity fallback via local ADB if paired
            if (LocalAdb.startActivityViaAdbAsync(c, pkg, cls)) {
                return true
            }
        }

        return false
    }

    fun openWifiSettings(c: Context?) {
        if (launchCustomAction(c, ACTION_WIFI)) return
        startExternal(c, Intent(Settings.ACTION_WIFI_SETTINGS), Intent(Settings.ACTION_SETTINGS))
    }

    /** Opens Bluetooth or Remotes & Accessories / Connected Devices settings on Android TV / Google TV. */
    fun openBluetoothSettings(c: Context?) {
        if (launchCustomAction(c, ACTION_BLUETOOTH)) return
        val connectedDevices = Intent("com.android.tv.settings.CONNECTED_DEVICES")
        val googleBtServices = Intent().setComponent(
            ComponentName(
                "com.droidlogic.android.tv.connecteddevices",
                "com.google.android.tv.btservices.settings.ConnectedDevicesSettingsActivity"
            )
        )
        val addAccessory = Intent().setComponent(
            ComponentName(
                "com.android.tv.settings",
                "com.android.tv.settings.accessories.AddAccessoryActivity"
            )
        )
        val btSettings = Intent(Settings.ACTION_BLUETOOTH_SETTINGS)
        startExternal(c, connectedDevices, googleBtServices, addAccessory, btSettings, Intent(Settings.ACTION_SETTINGS))
    }

    fun openSoundSettings(c: Context?) {
        if (launchCustomAction(c, ACTION_SOUND)) return
        startExternal(c, Intent("android.settings.SOUND_SETTINGS"), Intent(Settings.ACTION_SETTINGS))
    }

    fun openInputs(c: Context, defaultFallback: Runnable?) {
        if (launchCustomAction(c, ACTION_INPUTS)) return
        if (defaultFallback != null) defaultFallback.run()
    }

    /** Returns true if any dedicated Ambient Mode / Backdrop / Dream app is installed on this TV. */
    fun hasExternalAmbientApp(c: Context): Boolean {
        try {
            val pm = c.getPackageManager()
            val panoSleep = Intent("com.google.android.pano.action.SLEEP")
            val r1 = pm.resolveActivity(panoSleep, 0)
            if ((
                r1 != null && r1.activityInfo != null &&
                    (r1.activityInfo.name == null || !r1.activityInfo.name.contains("EmptyStubActivity"))
                )
            ) {
                return true
            }
            val ambientAct = Intent("com.google.android.tv.settings.ambient")
            val r2 = pm.resolveActivity(ambientAct, 0)
            if ((
                r2 != null && r2.activityInfo != null &&
                    (r2.activityInfo.name == null || !r2.activityInfo.name.contains("EmptyStubActivity"))
                )
            ) {
                return true
            }
            if (pm.getLaunchIntentForPackage("com.google.android.backdrop") != null) {
                return true
            }
            for (ai in pm.getInstalledApplications(0)) {
                if (ai == null || ai.packageName == null) continue
                val p = ai.packageName.lowercase(java.util.Locale.ROOT)
                if (p.contains("backdrop") || p.contains("dreamx") || p.contains("ambient")) {
                    return true
                }
            }
        } catch (ignored: Exception) {}

        return false
    }

    /**
     * Launches Lock Screen if configured for Lock Screen mode, or a custom app/activity if configured,
     * or Google Ambient Mode / Android TV Screensaver if an ambient app is installed on the TV;
     * otherwise enters tvOS Home's built-in Ambient Mode.
     */
    fun startAmbientMode(c: Context) {
        if (isAmbientLockScreenMode(c)) {
            MainActivity.triggerLockScreen(c)
            return
        }
        if (launchCustomAction(c, ACTION_AMBIENT)) {
            return
        }
        if (hasExternalAmbientApp(c)) {
            val panoSleep = Intent("com.google.android.pano.action.SLEEP")
            if (startExternal(c, panoSleep)) return

            val ambientAct = Intent("com.google.android.tv.settings.ambient")
            if (startExternal(c, ambientAct)) return

            val backdrop = c.getPackageManager().getLaunchIntentForPackage("com.google.android.backdrop")
            if (backdrop != null && startExternal(c, backdrop)) return

            val somnambulator = Intent(Intent.ACTION_MAIN)
                .setComponent(ComponentName("com.android.systemui", "com.android.systemui.Somnambulator"))
            if (startExternal(c, somnambulator)) return
        }
        MainActivity.triggerBuiltInAmbient(c)
    }

    fun showScreenOff(c: Context): Boolean {
        RecentCapture.clearFrames()
        dismiss()
        dismissScreenOff()
        screenOffEnterTime = android.os.SystemClock.uptimeMillis()
        blackoutDownKeys.clear()

        // Pause any active media playback so video/audio doesn't keep playing in the background
        try {
            val am = c.getSystemService<AudioManager>(AudioManager::class.java)
            if (am != null && am.isMusicActive()) {
                val now = android.os.SystemClock.uptimeMillis()
                am.dispatchMediaKeyEvent(KeyEvent(now, now, KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_MEDIA_PAUSE, 0))
                am.dispatchMediaKeyEvent(KeyEvent(now, now, KeyEvent.ACTION_UP, KeyEvent.KEYCODE_MEDIA_PAUSE, 0))
            }
        } catch (ignored: Exception) {}

        val overlayCtx = if (PowerService.instance != null) PowerService.instance else c
        val wm = overlayCtx!!.getSystemService(Context.WINDOW_SERVICE) as WindowManager?
        if (wm != null && (PowerService.instance != null || overlayCtx is android.app.Activity)) {
            try {
                val black = object : FrameLayout(overlayCtx) {
                    public override fun dispatchKeyEvent(event: KeyEvent?): Boolean {
                        if (event == null) return true
                        val action = event.getAction()
                        val code = event.getKeyCode()
                        if (action == KeyEvent.ACTION_DOWN) {
                            if ((android.os.SystemClock.uptimeMillis() - screenOffEnterTime > 600L && event.getRepeatCount() == 0)) {
                                blackoutDownKeys.add(code)
                            }
                            return true
                        }
                        if (action == KeyEvent.ACTION_UP) {
                            if (blackoutDownKeys.remove(code)) {
                                dismissScreenOff()
                            }
                            return true
                        }
                        return true
                    }
                }
                black.setBackgroundColor(-0x1000000)
                black.setFocusable(true)
                black.setFocusableInTouchMode(true)
                black.setClickable(true)
                black.setKeepScreenOn(true)
                black.setOnClickListener({ v -> dismissScreenOff() })

                val type = if (PowerService.instance != null)
                    WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY
                else
                    WindowManager.LayoutParams.TYPE_APPLICATION_PANEL
                val lp = WindowManager.LayoutParams(
                    WindowManager.LayoutParams.MATCH_PARENT,
                    WindowManager.LayoutParams.MATCH_PARENT,
                    type,
                    (
                        WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN
                            or WindowManager.LayoutParams.FLAG_FULLSCREEN
                            or WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON
                        ),
                    PixelFormat.OPAQUE
                )
                wm.addView(black, lp)
                black.requestFocus()
                blackoutWm = wm
                blackoutView = black
                return true
            } catch (ignored: Exception) {}
        }
        return false
    }

    fun dismissScreenOff() {
        if (blackoutView != null && blackoutWm != null) {
            val v = blackoutView
            val wm = blackoutWm
            blackoutView = null
            blackoutWm = null
            try {
                wm!!.removeViewImmediate(v)
            } catch (ignored: Exception) {}
        }
    }

    fun startExternal(c: Context?, vararg intents: Intent): Boolean {
        val pm = c!!.getPackageManager()
        for (i in intents) {
            if (i == null) continue
            try {
                val ri = pm.resolveActivity(i, 0)
                if (ri == null || ri.activityInfo == null) continue
                if (ri.activityInfo.name != null && ri.activityInfo.name.contains("EmptyStubActivity")) {
                    continue // Skip Android TV stub activities that immediately exit
                }
                i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                c.startActivity(i)
                return true
            } catch (ignored: Exception) {}
        }
        return false
    }

    private fun dp(unit: Float, u: Float): Int {
        return Math.round(u * unit)
    }
}
