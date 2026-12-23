// Ported to Kotlin and modified by dmamontov for tvOS Home.
package com.dmamontov.tvoshome

import android.app.Activity
import android.app.AlertDialog
import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.content.pm.ActivityInfo
import android.content.pm.ApplicationInfo
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import android.content.pm.ResolveInfo
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Outline
import android.graphics.Paint
import android.graphics.Shader
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.Drawable
import android.os.Bundle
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
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import com.dmamontov.tvoshome.SettingsStyle.Companion.LIST_INSET
import com.dmamontov.tvoshome.SettingsStyle.Companion.LIST_TOP
import com.dmamontov.tvoshome.SettingsStyle.Companion.ROW_INSET
import com.dmamontov.tvoshome.SettingsStyle.Companion.ROW_RADIUS
import com.dmamontov.tvoshome.SettingsStyle.Companion.enterLevel
import com.dmamontov.tvoshome.SettingsStyle.Companion.focusRow
import com.dmamontov.tvoshome.SettingsStyle.Companion.styleArtwork
import com.dmamontov.tvoshome.SettingsStyle.Companion.styleRow
import com.dmamontov.tvoshome.SettingsStyle.Companion.styleTitle
import java.util.ArrayList
import java.util.Arrays
import java.util.Collections
import java.util.HashSet

/** Settings use a single navigation stack beside a large section illustration. */
class SettingsActivity : Activity() {

    private var layoutUnit: Float = 0.toFloat()
    private var labelSpace: Int = 0
    private var sideTitleView: TextView? = null
    private var sideList: LinearLayout? = null
    private lateinit var mainHeadView: TextView
    private var scroller: ScrollView? = null
    private var list: LinearLayout? = null
    private var msgView: TextView? = null
    private var hintView: TextView? = null

    private val refreshers: MutableList<Runnable> = ArrayList<Runnable>()
    private val thumbnailJobs: ThumbnailJobs = ThumbnailJobs(THUMB_EXEC, java.util.concurrent.Executor({ THUMB_HANDLER.post(it) }))

    // The sidebar owns these views in SIDEBAR_SECTIONS order. Zero means
    // unstyled, then idle / selected / focused. No extra view registry.
    private val sideState: ByteArray = ByteArray(SIDEBAR_SECTIONS.size)
    private var sideCol: LinearLayout? = null
    private var mainCol: LinearLayout? = null
    private lateinit var artwork: ImageView
    private var artworkKey: String? = null
    private lateinit var standardArtwork: Drawable

    private var currentSection: String? = LOOK_SCENES
    private var inRows: Boolean = false
    private var rebuilding: Boolean = false
    private var liftedSceneId: String? = null
    private var showingHiddenApps: Boolean = false
    private var activeSubMenu: String? = null
    private val subMenuStack: MutableList<String> = ArrayList<String>()
    private val subMenuParentFocusIdx: MutableList<Int> = ArrayList<Int>()
    private var cachedCheckWhite: Bitmap? = null
    private var cachedCheckDark: Bitmap? = null
    private var cytAutoContinueToDebloat: Boolean = false
    private var cytModelFilterQuery: String = ""
    private var cytAllModelsPage: Int = 0
    private var cytScannedMatches: List<CleanYourTv.ModelMatch>? = null
    private var cytScannedCount: Int = 0
    private var cytScanningApps: Boolean = false
    private var cytChecklistItems: List<CleanYourTv.DebloatItem>? = null
    private var cytChecklistSlug: String = ""
    private var cytChecklistLoading: Boolean = false
    private var cytChecklistIsGoogleTv: Boolean = false
    private var cytChecklistWifiOwnedBySetupwraith: Boolean = false
    private var cytCachedInstalledPkgs: Set<String> = HashSet<String>()
    private var cytCachedEnabledPkgs: MutableSet<String> = HashSet<String>()
    private var cytHomeAppsSyncedAdb: Boolean = false
    private var cytManualItems: List<CleanYourTv.DebloatItem>? = null
    private var cytManualLoading: Boolean = false
    private var cytManualFilterQuery: String = ""
    private var cytManualPage: Int = 0

    private val focusedRowIndex: Int
        get() {
            var count = 0
            for (i in 0 until list!!.getChildCount()) {
                val child = list!!.getChildAt(i)
                if (child.isFocusable()) {
                    if (child.hasFocus() || child.isFocused()) return count
                    count++
                }
            }
            return 0
        }

    @Volatile private var advHomeAppsSummary: String? = null

    @Volatile private var advDebloatSummary: String? = null

    @Volatile private var advSavedSummary: String? = null
    private var advSummariesLoading: Boolean = false

    private val checkingLatestRelease: Boolean = false

    // A single synchronous pass may update every wallpaper checkmark.
    // Never keep file availability across passes or individual focus events.
    private var sceneCheckDepth: Int = 0
    private var sceneChecks: List<String>? = null
    private var lockChecks: List<String>? = null

    private fun resolvePageExtra(pg: String?): String? {
        if (pg == null || pg.isEmpty()) return LOOK_SCENES
        if (INPUTS.equals(pg, ignoreCase = true) || "hdmi".equals(pg, ignoreCase = true)) return INPUTS
        if ("cp".equals(pg, ignoreCase = true) || "control_panel".equals(pg, ignoreCase = true)) {
            return CONTROL_PANEL
        } else if (LOCATION == pg || WEATHER == pg || "weather".equals(pg, ignoreCase = true)) {
            return WEATHER
        } else if (SHELF == pg || PRESENT == pg || WATCHING == pg || HOME == pg || PERMS == pg || "quick".equals(pg, ignoreCase = true)) {
            return QUICK
        } else if ("look".equals(pg, ignoreCase = true) || "scenes".equals(pg, ignoreCase = true)) {
            return LOOK_SCENES
        } else if ("bm".equals(pg, ignoreCase = true) || "button_mapper".equals(pg, ignoreCase = true)) {
            return BUTTON_MAPPER
        } else if ("advanced".equals(pg, ignoreCase = true)) {
            return ADVANCED
        } else if ("about".equals(pg, ignoreCase = true)) {
            return ABOUT
        } else if ("apps".equals(pg, ignoreCase = true)) {
            return APPS
        } else if ("profiles".equals(pg, ignoreCase = true) || "people".equals(pg, ignoreCase = true)) {
            return PROFILES
        } else if ("language".equals(pg, ignoreCase = true)) {
            return LANGUAGE
        }
        return pg
    }

    protected override fun onCreate(b: Bundle?) {
        super.onCreate(b)
        prewarmCache(getApplicationContext())
        val screen = Ui.screen(this)
        layoutUnit = Math.min(screen.x / 960f, screen.y / 540f)
        Clicks.init(this)
        val lang = getIntent().getStringExtra("lang")
        if (lang != null && !lang.isEmpty()) {
            I18n.setLang(this, lang)
        }
        val token = getIntent().getStringExtra("tmdb_token")
        if (token != null && !token.trim({ it <= ' ' }).isEmpty()) {
            Suggestions.prefs(this).edit().putString(Suggestions.K_TOKEN, token.trim({ it <= ' ' })).apply()
            Suggestions.changed(this)
            Toast.makeText(this, tr("TMDB connected", "TMDB bağlandı"), Toast.LENGTH_SHORT).show()
        }
        val pg = getIntent().getStringExtra("page")
        if (pg != null && !pg.isEmpty()) {
            currentSection = resolvePageExtra(pg)
        }
        buildUi()
        selectSection(currentSection, pg != null && !pg.isEmpty() && ROOT != pg, 0)
        val sub = getIntent().getStringExtra("submenu")
        if (sub != null && !sub.isEmpty()) {
            openSubMenu(sub)
        }
        val scrollY = getIntent().getIntExtra("scroll_y", 0)
        if (scrollY > 0 && scroller != null) {
            scroller!!.postDelayed({ scroller!!.scrollTo(0, u(scrollY.toFloat())) }, 200)
        }
    }

    protected override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        val lang = intent.getStringExtra("lang")
        if (lang != null && !lang.isEmpty()) {
            I18n.setLang(this, lang)
            updateSidebarTranslations()
        }
        val pg = intent.getStringExtra("page")
        if (pg != null && !pg.isEmpty()) {
            activeSubMenu = null
            subMenuStack.clear()
            subMenuParentFocusIdx.clear()
            selectSection(resolvePageExtra(pg), ROOT != pg, 0)
        }
        val sub = intent.getStringExtra("submenu")
        if (sub != null && !sub.isEmpty()) {
            openSubMenu(sub)
        }
        val scrollY = intent.getIntExtra("scroll_y", 0)
        if (scrollY > 0 && scroller != null) {
            scroller!!.postDelayed({ scroller!!.scrollTo(0, u(scrollY.toFloat())) }, 200)
        }
    }

    private fun tr(en: String, trStr: String): String {
        return I18n.s(this, en, trStr)
    }

    private fun u(dp: Float): Int {
        return Math.round(dp * layoutUnit)
    }

    public override fun onConfigurationChanged(config: android.content.res.Configuration) {
        super.onConfigurationChanged(config)
        // All row dimensions and the illustration are in screen pixels.
        if (layoutUnit != Ui.unit(this)) recreate()
    }

    private fun sectionTitle(sec: String?): String? {
        when (sec) {
            LOOK_SCENES -> return tr("Appearance and scenes", "Görünüm ve sahneler")
            GUIDE -> return PermissionGuide.title(this)
            OPTIMIZE -> return tr("TV optimization", "TV optimizasyonu")
            SYSTEM_SETTINGS -> return tr("System settings", "Sistem ayarları")
            LOCATION, WEATHER -> return tr("Weather and location", "Hava durumu ve konum")
            APPS -> return tr("Apps", "Uygulamalar")
            INPUTS -> return tr("Inputs", "Girişler")
            PROFILES -> return tr("People", "Kişiler")
            CONTROL_PANEL -> return tr("Control Panel", "Denetim Paneli")
            BUTTON_MAPPER -> return tr("Button mapper", "Düğme eşleyici")
            QUICK -> return tr("Quick settings", "Hızlı ayarlar")
            LANGUAGE -> return tr("Language", "Dil")
            ADVANCED -> return tr("Advanced", "Gelişmiş")
            ABOUT -> return tr("About", "Hakkında")
            else -> return sec
        }
    }

    private fun buildUi() {
        val style = SettingsStyle(this, layoutUnit)
        val root = style.root
        val pages = style.pages
        artwork = style.artwork
        standardArtwork = artwork.background
        labelSpace = style.labelSpace

        sideCol = LinearLayout(this)
        sideCol!!.setOrientation(LinearLayout.VERTICAL)
        // Keep the entire root list visible at normal scale. Clip scrolling rows
        // below the heading if larger system fonts need extra vertical space.
        sideCol!!.setPadding(0, u(68f), 0, 0)
        sideCol!!.setClipChildren(true)
        sideCol!!.setClipToPadding(true)
        pages.addView(sideCol)

        sideTitleView = style.heading(false)
        sideTitleView!!.setText(tr("Settings", "Ayarlar"))

        sideList = LinearLayout(this)
        sideList!!.setOrientation(LinearLayout.VERTICAL)
        sideList!!.setClipChildren(false)
        sideList!!.setClipToPadding(false)
        sideList!!.setPadding(u(LIST_INSET.toFloat()), u(8f), u(LIST_INSET.toFloat()), u(8f))
        // Keep the last section reachable even at large font sizes.
        val sections = ScrollView(this).apply {
            isVerticalScrollBarEnabled = false
            isFocusable = false
            overScrollMode = View.OVER_SCROLL_NEVER
            addView(sideList)
        }
        sideCol!!.addView(sections, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))

        buildSidebarRows()

        // ---------------- Right Main Column (.set-main) ----------------
        mainCol = LinearLayout(this)
        mainCol!!.setVisibility(View.GONE)
        mainCol!!.setOrientation(LinearLayout.VERTICAL)
        mainCol!!.setPadding(0, u(LIST_TOP.toFloat()) - u(8f), 0, 0)
        mainCol!!.setClipChildren(true)
        mainCol!!.setClipToPadding(true)
        pages.addView(mainCol)

        mainHeadView = style.heading(true)
        mainHeadView.setVisibility(View.GONE)

        scroller = ScrollView(this)
        scroller!!.setVerticalScrollBarEnabled(false)
        scroller!!.setOverScrollMode(View.OVER_SCROLL_NEVER)
        scroller!!.setClipChildren(true)
        scroller!!.setClipToPadding(true)
        scroller!!.setVerticalFadingEdgeEnabled(true)
        scroller!!.setFadingEdgeLength(u(17f))

        list = LinearLayout(this)
        list!!.setOrientation(LinearLayout.VERTICAL)
        list!!.setClipChildren(false)
        list!!.setClipToPadding(false)
        list!!.setPadding(u(LIST_INSET.toFloat()), u(8f), u(LIST_INSET.toFloat()), u(8f))
        scroller!!.addView(
            list,
            ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            )
        )
        mainCol!!.addView(
            scroller,
            LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                0,
                1f
            )
        )

        msgView = TextView(this)
        msgView!!.setTextColor(-0x702c01)
        msgView!!.setTypeface(Ui.font(this, "medium"))
        Ui.textSize(msgView, 11.5f)
        msgView!!.setSingleLine(true)
        msgView!!.setVisibility(View.GONE)
        val msgBg = GradientDrawable()
        msgBg.setCornerRadius(u(11f).toFloat())
        msgBg.setColor(-0x27e7e5dc)
        msgBg.setStroke(Math.max(1, u(1f)), 0x338FD3FF)
        msgView!!.setBackground(msgBg)
        msgView!!.setPadding(u(ROW_INSET.toFloat()), u(6f), u(ROW_INSET.toFloat()), u(6f))
        val msgLp = LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT,
            ViewGroup.LayoutParams.WRAP_CONTENT
        )
        msgLp.rightMargin = u(LIST_INSET.toFloat())
        msgLp.leftMargin = msgLp.rightMargin
        msgLp.topMargin = u(6f)
        mainCol!!.addView(msgView, msgLp)

        hintView = TextView(this)
        hintView!!.setTextColor(-0x47000001)
        hintView!!.setTypeface(Ui.font(this, "medium"))
        Ui.textSize(hintView, 11.5f)
        hintView!!.setMaxLines(2)
        hintView!!.setPadding(u(ROW_INSET.toFloat()), u(4f), u(ROW_INSET.toFloat()), u(4f))
        val hintLp = LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT,
            ViewGroup.LayoutParams.WRAP_CONTENT
        )
        hintLp.rightMargin = u(LIST_INSET.toFloat())
        hintLp.leftMargin = hintLp.rightMargin
        hintLp.topMargin = u(8f)
        mainCol!!.addView(hintView, hintLp)

        setContentView(root)
    }

    private fun buildSidebarRows() {
        sideList!!.removeAllViews()
        Arrays.fill(sideState, 0.toByte())

        for (i in SIDEBAR_SECTIONS.indices) {
            val secKey = SIDEBAR_SECTIONS[i][0]

            val row = LinearLayout(this)
            row.setOrientation(LinearLayout.HORIZONTAL)
            row.setGravity(Gravity.CENTER_VERTICAL)
            row.setFocusable(true)
            row.setClickable(true)
            row.setClipChildren(false)
            row.setClipToPadding(false)
            row.setMinimumHeight(u(28f))
            row.setPadding(u(ROW_INSET.toFloat()), 0, u(ROW_INSET.toFloat()), 0)

            val pillBg = GradientDrawable()
            pillBg.setCornerRadius(u(ROW_RADIUS.toFloat()).toFloat())
            pillBg.setColor(Color.TRANSPARENT)
            row.setBackground(pillBg)

            val label = TextView(this)
            label.setText(sectionTitle(secKey))
            label.setIncludeFontPadding(false)
            styleTitle(label, false)
            label.setTextColor(-0x3d000001)
            label.setSingleLine(true)
            label.setEllipsize(TextUtils.TruncateAt.END)
            row.addView(label, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            val arrow = ImageView(this)
            arrow.setScaleType(ImageView.ScaleType.CENTER)
            arrow.setImageBitmap(Glyphs.get("chevron", u(24f), Color.WHITE))
            arrow.setAlpha(0.37f)
            row.addView(arrow, LinearLayout.LayoutParams(u(19f), u(28f)))

            row.setOnFocusChangeListener({ v, has ->
                if (rebuilding) return@setOnFocusChangeListener
                if (has) {
                    inRows = false
                    liftedSceneId = null
                    val sectionChanged = secKey != currentSection || showingHiddenApps || activeSubMenu != null
                    if (sectionChanged) {
                        showingHiddenApps = false
                        activeSubMenu = null
                        subMenuStack.clear()
                        subMenuParentFocusIdx.clear()
                        currentSection = secKey
                        mainHeadView.setText(sectionTitle(currentSection))
                        scroller!!.scrollTo(0, 0)
                    }
                    updateSidebarStyles()
                    updateHintText(false)
                } else {
                    updateSidebarStyles()
                }
            })

            row.setOnClickListener { openRootItem(secKey) }

            val rlp = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            )
            if (i < SIDEBAR_SECTIONS.lastIndex) rlp.bottomMargin = u(2f)
            sideList!!.addView(row, rlp)
        }
    }

    private fun swapLevel(next: View?, previous: View?, forward: Boolean) {
        next!!.animate().cancel()
        previous!!.animate().cancel()
        val dx = u((if (forward) 44 else -44).toFloat())
        if (next.getVisibility() != View.VISIBLE) {
            next.setAlpha(0f)
            next.setTranslationX(dx.toFloat())
            next.setVisibility(View.VISIBLE)
        }
        next.animate().translationX(0f).alpha(1f).setInterpolator(MainActivity.EASE).setDuration(275).start()
        previous.animate().translationX((-dx).toFloat()).alpha(0f).setDuration(170)
            .withEndAction({ previous.setVisibility(View.GONE) }).start()
    }

    private fun enterSubmenu(forward: Boolean) {
        enterLevel(layoutUnit, forward, mainCol!!, mainHeadView)
    }

    private fun showLevel(details: Boolean) {
        inRows = details
        val next = if (details) mainCol else sideCol
        val previous = if (details) sideCol else mainCol
        if (next!!.getVisibility() != View.VISIBLE || next.getDescendantFocusability() == ViewGroup.FOCUS_BLOCK_DESCENDANTS) {
            previous!!.setDescendantFocusability(ViewGroup.FOCUS_BLOCK_DESCENDANTS)
            next.setDescendantFocusability(ViewGroup.FOCUS_BEFORE_DESCENDANTS)
            swapLevel(next, previous, details)
            swapLevel(if (details) mainHeadView else sideTitleView, if (details) sideTitleView else mainHeadView, details)
        }
        val key = if (details) currentSection else ROOT
        if (key == artworkKey) return
        if (artworkKey != null) {
            artwork.animate().cancel()
            artwork.setAlpha(0.6f)
            artwork.setScaleX(0.95f)
            artwork.setScaleY(0.95f)
            artwork.animate().scaleX(1f).scaleY(1f).alpha(1f).setDuration(215)
                .setInterpolator(MainActivity.FOCUS_CURVE).start()
        }
        artworkKey = key
        artwork.tag = null
        artwork.background = standardArtwork
        artwork.clipToOutline = false
        artwork.outlineProvider = ViewOutlineProvider.BACKGROUND
        if (!details) {
            // Fit the vector inside the illustration at any TV resolution.
            val inset = u(71f)
            artwork.setPadding(inset, 0, inset, 0)
            artwork.setScaleType(ImageView.ScaleType.FIT_CENTER)
            artwork.setImageResource(R.drawable.home_mark)
        } else {
            artwork.setPadding(0, 0, 0, 0)
            artwork.setScaleType(ImageView.ScaleType.CENTER)
            var glyph = "gear"
            for (pair in SIDEBAR_SECTIONS) if (key == pair[0]) glyph = pair[1]
            if (CONTROL_PANEL == key) glyph = "controls"
            if (PROFILES == key) glyph = "profileFill"
            if (APPS == key) glyph = "appsFill"
            styleArtwork(artwork, glyph, layoutUnit)
        }
    }

    private fun showSections() {
        showLevel(false)
        var index = 0
        for (i in 0 until sideList!!.getChildCount()) {
            if (SIDEBAR_SECTIONS[i][0] == currentSection) {
                index = i
                break
            }
        }
        val target = sideList!!.getChildAt(index)
        if (target != null) target.requestFocus()
        updateSidebarStyles()
    }

    private fun updateSidebarStyles() {
        for (i in 0 until sideList!!.getChildCount()) {
            val row = sideList!!.getChildAt(i) as LinearLayout
            val focused = row.isFocused()
            val state = if (focused) 3 else if (SIDEBAR_SECTIONS[i][0] == currentSection) 2 else 1
            if (sideState[i].toInt() == state) continue
            sideState[i] = state.toByte()
            styleRow(
                row,
                row.getBackground() as GradientDrawable,
                row.getChildAt(0) as TextView,
                row.getChildAt(1) as ImageView,
                focused
            )
        }
    }

    private fun updateSidebarTranslations() {
        sideTitleView!!.setText(tr("Settings", "Ayarlar"))
        for (i in 0 until sideList!!.getChildCount()) {
            val row = sideList!!.getChildAt(i) as LinearLayout
            (row.getChildAt(0) as TextView).setText(sectionTitle(SIDEBAR_SECTIONS[i][0]))
        }
    }

    private fun selectSection(sec: String?, focusRightPane: Boolean, rowIdx: Int) {
        currentSection = sec
        if (!focusRightPane) {
            showSections()
            return
        }
        showLevel(true)
        rebuildMainRows()
        focusRowAtIndex(rowIdx)
    }

    private fun openRootItem(key: String?) {
        if (key == GUIDE) {
            PermissionGuide.open(this)
        } else if (key == OPTIMIZE) {
            OptimizerFlow.openSettings(this)
        } else if (key != SYSTEM_SETTINGS) {
            selectSection(key, true, 0)
        } else if (!Suggestions.start(this, Intent(Settings.ACTION_SETTINGS))) {
            Toast.makeText(this, tr("Could not open system settings", "Sistem ayarları açılamadı"),
                Toast.LENGTH_SHORT).show()
        }
    }

    private fun focusFirstRow() {
        if (inRows)
            focusRowAtIndex(0)
        else
            selectSection(currentSection, true, 0)
    }

    private fun focusRowAtIndex(targetIdx: Int) {
        var target: View? = null
        var count = 0
        for (i in 0 until list!!.getChildCount()) {
            val child = list!!.getChildAt(i)
            if (child.isFocusable()) {
                if (target == null) target = child
                if (count++ == targetIdx) {
                    target = child
                    break
                }
            }
        }
        if (target != null) {
            showLevel(true)
            target.requestFocus()
            updateSidebarStyles()
        }
    }

    private fun updateHintText(movableRow: Boolean) {
        if (hintView == null) return
        if (liftedSceneId != null) {
            hintView!!.setText(
                tr(
                    "Up and down to move, OK when done",
                    "Taşımak için Yukarı ve Aşağı, bitince OK"
                )
            )
        } else if (!inRows) {
            hintView!!.setText(
                tr(
                    "Up and down to browse, OK to change, Back to close",
                    "Gezinmek için Yukarı ve Aşağı, değiştirmek için OK, kapatmak için Geri"
                )
            )
        } else if (APPS == currentSection && showingHiddenApps) {
            hintView!!.setText(
                tr(
                    "OK to open  ·  Hold OK to restore  ·  Back to go back",
                    "Açmak için OK  ·  Geri yüklemek için OK'e basılı tutun  ·  Dönmek için Geri"
                )
            )
        } else if (movableRow) {
            hintView!!.setText(
                tr(
                    "OK to change, hold OK to move, Back to go back",
                    "Değiştirmek için OK, taşımak için OK'e basılı tutun, dönmek için Geri"
                )
            )
        } else {
            hintView!!.setText(
                tr(
                    "OK to change, Back to go back",
                    "Değiştirmek için OK, dönmek için Geri"
                )
            )
        }
    }

    private fun showStatusMsg(text: String?) {
        if (msgView == null) return
        if (text == null || text.isEmpty()) {
            msgView!!.setVisibility(View.GONE)
        } else {
            msgView!!.setText(text)
            msgView!!.setVisibility(View.VISIBLE)
        }
    }

    fun openSubMenu(id: String?) {
        if (id == null || id.isEmpty()) return
        subMenuStack.add(activeSubMenu ?: "")
        subMenuParentFocusIdx.add(focusedRowIndex)
        activeSubMenu = id
        if (inRows) enterSubmenu(true)
        showLevel(true)
        rebuildMainRows()
        if ("dock_size" == id) {
            val count = Scenes.getDockColumns(this)
            val selected = if (count == 0) TvGrid.MAX_DOCK_COLUMNS + 1 else count
            focusRowAtIndex(selected - TvGrid.MIN_DOCK_COLUMNS)
        } else if ("dock_scale" == id) {
            focusRowAtIndex(Math.round((Scenes.getDockScalePercent(this) - 50) / 10f))
        } else if (AIRPLAY_VIDEO == id) {
            focusRowAtIndex(AirPlayMode.read(this) - AirPlayInput.INTERACTIVE)
        } else {
            focusFirstRow()
        }
    }

    fun closeSubMenu(): Boolean {
        if (showingHiddenApps) {
            showingHiddenApps = false
            rebuildMainRows()
            focusFirstRow()
            return true
        }
        if (activeSubMenu != null) {
            var prev: String? = ""
            var parentIdx = 0
            if (!subMenuStack.isEmpty()) {
                prev = subMenuStack.removeAt(subMenuStack.size - 1)
            }
            if (!subMenuParentFocusIdx.isEmpty()) {
                parentIdx = subMenuParentFocusIdx.removeAt(subMenuParentFocusIdx.size - 1)
            }
            activeSubMenu = if ((prev == null || prev.isEmpty())) null else prev
            inRows = true
            enterSubmenu(false)
            rebuildMainRows()
            focusRowAtIndex(parentIdx)
            return true
        }
        return false
    }

    fun openDefaultHomeSubMenu() {
        openSubMenu("default_home")
    }

    fun openSystemHomeAppsSubMenu() {
        openSubMenu("cyt_home_apps")
    }

    fun openButtonKeySubMenu(keyCode: Int) {
        openSubMenu("bm_key:" + keyCode)
    }

    private fun rebuildMainRows() {
        val wasInRows = inRows
        val prevFocusIdx = focusedRowIndex
        rebuilding = true
        if (sideList != null) {
            sideList!!.setDescendantFocusability(ViewGroup.FOCUS_BLOCK_DESCENDANTS)
        }
        list!!.setDescendantFocusability(ViewGroup.FOCUS_BLOCK_DESCENDANTS)
        thumbnailJobs.advance()
        list!!.removeAllViews()
        refreshers.clear()
        showStatusMsg(null)
        mainHeadView.setText(sectionTitle(currentSection))

        sceneCheckDepth++
        try {
            if (activeSubMenu != null) {
                renderSubMenu(activeSubMenu)
            } else {
                when (currentSection) {
                    LANGUAGE -> pageLanguage()
                    LOCATION, WEATHER -> pageWeather()
                    LOOK_SCENES -> pageLookAndScenes()
                    APPS -> pageApps()
                    INPUTS -> pageInputs()
                    PROFILES -> pageProfiles()
                    CONTROL_PANEL -> pageControlPanel()
                    BUTTON_MAPPER -> pageButtonMapper()
                    QUICK -> pageQuickAndHome()
                    ADVANCED -> pageAdvanced()
                    ABOUT -> pageAbout()
                    else -> pageAbout()
                }
            }
        } catch (t: Throwable) {
            android.util.Log.w("tvOSHome", "Settings section build error (" + currentSection + "): " + t)
        } finally
        {
            endSceneChecks()
        }
        list!!.setDescendantFocusability(ViewGroup.FOCUS_AFTER_DESCENDANTS)
        if (sideList != null) {
            sideList!!.setDescendantFocusability(ViewGroup.FOCUS_AFTER_DESCENDANTS)
        }
        rebuilding = false
        if (wasInRows) {
            focusRowAtIndex(prevFocusIdx)
        } else {
            scroller!!.scrollTo(0, 0)
        }
        if (!wasInRows) updateHintText(false)
    }

    // ================================================================ Section Pages

    fun pageLanguage() {
        val cur = I18n.getLang(this)
        for (i in I18n.LANGUAGES.indices) {
            val idx = i
            val code = I18n.LANGUAGES[i][0]
            val title = I18n.LANGUAGES[i][1]
            val sub = I18n.LANGUAGES[i][2]
            choiceRow(
                title,
                sub,
                code == cur,
                {
                    I18n.setLang(this, code)
                    updateSidebarTranslations()
                    selectSection(LANGUAGE, true, idx)
                }
            )
        }
        infoNote(
            tr(
                "Changes the words on the home screen, date, weather and settings.",
                "Ana ekrandaki, tarihteki, hava durumundaki ve ayarlardaki dili değiştirir."
            )
        )
    }

    fun pageWeather() {
        section(tr("WEATHER", "HAVA DURUMU"))
        row(
            tr("Weather on the home screen", "Ana ekranda hava durumu"),
            { if (Weather.enabled(this)) tr("On", "Açık") else tr("Off", "Kapalı") },
            {
                Weather.prefs(this).edit().putBoolean(Weather.K_ENABLED, !Weather.enabled(this)).apply()
                Weather.changed(this)
            }
        )
        row(tr("Temperature", "Sıcaklık birimi"), {
            val u = Weather.prefs(this).getString(Weather.K_UNITS, "c")
            if (u == "f") tr("°F (Fahrenheit)", "°F (Fahrenheit)") else tr("°C (Celsius)", "°C (Celsius)")
        }, {
            val cur = Weather.prefs(this).getString(Weather.K_UNITS, "c")
            val next = if ("f" == cur) "c" else "f"
            Weather.prefs(this).edit().putString(Weather.K_UNITS, next).apply()
            Weather.changed(this)
        })
        row(
            tr("Update every", "Güncelleme sıklığı"),
            { Weather.refreshMinutes(this).toString() + tr(" minutes", " dakika") },
            {
                val cur = Weather.refreshMinutes(this)
                val next = if (cur == 15) 30 else if (cur == 30) 60 else 15
                Weather.prefs(this).edit().putInt(Weather.K_REFRESH, next).apply()
            }
        )
        row(
            tr("Weather source", "Hava durumu kaynağı"),
            { Weather.sourceName(Weather.source(this)) },
            { openSubMenu("weather_source") }
        )

        section(tr("LOCATION", "KONUM"))
        val city = Weather.place(this)
        val isManual = Weather.manual(this)
        infoRow(
            tr("Current place", "Geçerli konum"),
            if (city.isEmpty()) tr("Automatic (from internet)", "Otomatik (internetten)") else city,
            if (isManual) tr("Set manually", "Elle ayarlandı") else tr("Detected automatically", "Otomatik algılandı")
        )

        row(
            tr("Search for a city or town…", "Şehir veya ilçe ara…"),
            { if (isManual) city else "›" },
            Runnable({ this.searchCity() })
        )

        if (isManual) {
            row(tr("Use automatic location", "Otomatik konumu kullan"), { "" }, {
                Weather.setPlace(this, null)
                Weather.refresh(this, true, Runnable({ this.rebuildMainRows() }))
                rebuildMainRows()
                focusRowAtIndex(4)
            })
        }

        infoNote(
            tr(
                "Used for the weather on the home screen and local headlines.",
                "Ana ekrandaki hava durumu ve yerel haberler için kullanılır."
            )
        )
    }

    /**
     * Exact Couch-TV "Look and scenes" layout (matching docs/screens/home-settings.jpg):
     * - DOCK: Dock resize option (-50% to +50%, default 100%)
     * - LOOK: Night scenes vs Classic
     * - SCENES: Night, Golden hour, Waterline, Fog, Rainforest dawn (with 16:9 thumbnails & green circular checkmarks)
     * - Each scene stays: 20 seconds
     * - Clock: 12 hour / 24 hour
     * - CLASSIC BACKGROUND: Couch-TV photos & ambient themes
     */
    fun pageLookAndScenes() {
        row(tr("Input", "Giriş"), { "›" }, { openSubMenu("tv_inputs") })

        val scenesLook = Scenes.isScenesLook(this)
        if (scenesLook) {
            section(tr("DOCK", "DOCK"))
            row(
                tr("Large clock on Home", "Ana ekranda büyük saat"),
                { if (Scenes.largeHomeClock(this)) tr("On", "Açık") else tr("Off", "Kapalı") },
                {
                    Scenes.setLargeHomeClock(this, !Scenes.largeHomeClock(this))
                    refreshAll()
                }
            )
            row(
                tr("Dock size", "Dock boyutu"),
                { dockSizeLabel() },
                { openSubMenu("dock_size") }
            )
            row(
                tr("Show app names", "Uygulama adlarını göster"),
                { if (Scenes.isDockNamesShown(this)) tr("On", "Açık") else tr("Off", "Kapalı") },
                {
                    Scenes.setDockNamesShown(this, !Scenes.isDockNamesShown(this))
                    refreshAll()
                }
            )
        }

        section(tr("TILE INDICATORS", "KUTUCUK GÖSTERGELERİ"))
        row(tr("Apps and folders", "Uygulamalar ve klasörler"),
            { if (Scenes.appIndicators(this)) tr("On", "Açık") else tr("Off", "Kapalı") },
            {
                Scenes.setAppIndicators(this, !Scenes.appIndicators(this))
                refreshAll()
            })
        row(tr("HDMI inputs", "HDMI girişleri"),
            { if (Scenes.hdmiIndicators(this)) tr("On", "Açık") else tr("Off", "Kapalı") },
            {
                Scenes.setHdmiIndicators(this, !Scenes.hdmiIndicators(this))
                refreshAll()
            })

        section(tr("LOOK", "GÖRÜNÜM"))
        row(tr("Smooth wake", "Yumuşak uyanış"),
            { if (Scenes.smoothWake(this)) tr("On", "Açık") else tr("Off", "Kapalı") },
            {
                Scenes.setSmoothWake(this, !Scenes.smoothWake(this))
                refreshAll()
            })
        choiceRow(
            tr("Night scenes", "Gece sahneleri"),
            tr("Rotating backgrounds and a floating dock", "Değişen arka planlar ve yüzen dock"),
            scenesLook,
            {
                Scenes.setLook(this, Scenes.LOOK_SCENES)
                selectSection(LOOK_SCENES, true, 1)
            }
        )
        choiceRow(
            tr("Classic", "Klasik"),
            tr("One photo and a grid of app banners", "Tek fotoğraf ve uygulama afişleri ızgarası"),
            !scenesLook,
            {
                Scenes.setLook(this, Scenes.LOOK_CLASSIC)
                selectSection(LOOK_SCENES, true, 1)
            }
        )

        section(tr("SCENES", "SAHNELER"))
        val order = Scenes.getSceneOrder(this)
        for (i in order.indices) {
            val id = order.get(i)
            if (Scenes.isCustomId(id)) continue
            val sceneIdx = i
            val spec = Scenes.byId(id)
            sceneCheckRow(spec, sceneIdx, order)
        }
        for (slot in 1..Scenes.MAX_CUSTOM_SCENES) {
            customSceneRow(slot)
            if (!Scenes.isSceneEnabled(this, Scenes.customId(slot))) {
                break
            }
        }
        folderShuffleSceneRow()

        if (Scenes.isAnyCustomSceneEnabled(this)) {
            row(
                tr("Clock position", "Saat konumu"),
                { Scenes.customClockPosLabel(this) },
                {
                    Scenes.cycleCustomClockPos(this)
                    refreshAll()
                }
            )
        }

        row(
            tr("Each scene stays", "Her sahne süresi"),
            { Scenes.getStaySeconds(this).toString() + tr(" seconds", " saniye") },
            {
                Scenes.cycleStaySeconds(this)
                refreshAll()
            }
        )

        row(
            tr("Clock", "Saat"),
            { if (Scenes.isClock24h(this)) tr("24 hour", "24 saat") else tr("12 hour", "12 saat") },
            {
                Scenes.setClock24h(this, !Scenes.isClock24h(this))
                refreshAll()
            }
        )

        row(
            tr("Clock font", "Saat yazı tipi"),
            { Scenes.clockStyleLabel(this) },
            {
                Scenes.cycleClockStyle(this)
                refreshAll()
            }
        )

        section(tr("CLASSIC BACKGROUND", "KLASİK ARKA PLAN"))
        val curWall = Profiles.homePrefs(this).getString("wallpaper", "photo:tessellated-pavement.jpg")
        for (i in Scenes.CLASSIC_PHOTOS.indices) {
            val photoFile = Scenes.CLASSIC_PHOTOS[i][0]
            val wallKey = "photo:" + photoFile
            val label = I18n.s(this, Scenes.CLASSIC_PHOTOS[i][1], Scenes.CLASSIC_PHOTOS[i][2])
            classicPhotoRow(label, "backgrounds/" + photoFile, wallKey == curWall, {
                Profiles.homePrefs(this).edit().putString("wallpaper", wallKey).apply()
                rebuildMainRows()
            })
        }
        row(tr("Ambient colour themes…", "Ortam renk temaları…"), {
            val k = Profiles.homePrefs(this).getString("wallpaper", "photo:tessellated-pavement.jpg")
            val idx = Arrays.asList<String>(*MainActivity.WALL_KEYS).indexOf(k)
            MainActivity.wallName(this, Math.max(0, idx))
        }, { openSubMenu("ambient_themes") })
        customClassicPhotoRow("custom" == curWall)
        folderShuffleClassicRow(MainActivity.FOLDER_SHUFFLE_WALL_KEY == curWall)
    }

    fun pageApps() {
        if (showingHiddenApps) {
            pageHiddenApps()
            return
        }
        row(tr("Search in apps", "Uygulamalarda ara"), { "›" }, { openSubMenu("app_search") })
        row(
            tr("Hidden apps", "Gizlenen uygulamalar"),
            {
                val hidden = Profiles.homePrefs(this).getStringSet(MainActivity.PREF_HIDDEN, emptySet<String>())
                val count = if (hidden != null) hidden.size else 0
                (if (count > 0) count.toString() + "  " else "") + "›"
            },
            {
                showingHiddenApps = true
                rebuildMainRows()
                focusFirstRow()
            }
        )
        row(
            tr("Reset app order & unhide all", "Uygulama sırasını sıfırla ve gizlenenleri göster"),
            { "" },
            {
                Profiles.homePrefs(this).edit()
                    .remove(MainActivity.PREF_ORDER)
                    .remove(MainActivity.PREF_OTHER)
                    .remove(MainActivity.PREF_HIDDEN)
                    .apply()
                showStatusMsg(tr("App layout reset to default.", "Uygulama düzeni varsayılana sıfırlandı."))
            }
        )
        row(
            tr("Show Continue Watching on Home", "Ana ekranda İzlemeye Devam Et'i göster"),
            { if (Profiles.homePrefs(this).getBoolean("cw_enabled", false)) tr("On", "Açık") else tr("Off", "Kapalı") },
            {
                val on = !Profiles.homePrefs(this).getBoolean("cw_enabled", false)
                Profiles.homePrefs(this).edit().putBoolean("cw_enabled", on).apply()
            }
        )
        row(
            tr("Home screen weather shortcut", "Ana ekranda hava durumu kısayolu"),
            { if (SceneHome.isWeatherShortcutEnabled(this)) tr("On", "Açık") else tr("Off", "Kapalı") },
            {
                val next = !SceneHome.isWeatherShortcutEnabled(this)
                SceneHome.setWeatherShortcutEnabled(this, next)
                refreshAll()
            }
        )
        row(tr("Classic Top Shelf suggestions", "Klasik Üst Raf önerileri"), {
            when (Suggestions.shelf(this)) {
                Suggestions.SHELF_RECS -> return@row tr("Recommendations", "Öneriler")
                Suggestions.SHELF_NEWS -> return@row tr("News", "Haberler")
                Suggestions.SHELF_NONE -> return@row tr("Off", "Kapalı")
                else -> return@row tr("Recommendations & News", "Öneriler ve Haberler")
            }
        }, { openSubMenu("top_shelf") })
        row(
            tr("Clear Continue Watching history", "İzlemeye Devam Et geçmişini temizle"),
            { "" },
            {
                MediaWatchService.Store.clear(this)
                showStatusMsg(tr("Continue Watching cleared.", "İzlemeye Devam Et geçmişi temizlendi."))
            }
        )
        row(
            tr("Manage system apps in TV settings…", "TV ayarlarında uygulamaları yönet…"),
            { "›" },
            { Suggestions.start(this, Intent(Settings.ACTION_APPLICATION_SETTINGS)) }
        )
        infoNote(
            tr(
                "Tip: Hold OK on any app on the home screen dock to move or hide it.",
                "İpucu: Ana ekran dock'undaki herhangi bir uygulamayı taşımak veya gizlemek için OK tuşuna basılı tutun."
            )
        )

        // One section per streaming app with a continue-watching popup on its dock tile.
        for (cloud in arrayOf<WatchCloud>(NuvioCloud(this), StremioCloud(this))) {
            section(cloud.name().uppercase(java.util.Locale.ROOT))
            row(
                tr("Continue Watching on dock", "Dock'ta İzlemeye Devam Et"),
                { if (cloud.popupEnabled()) tr("On", "Açık") else tr("Off", "Kapalı") },
                {
                    cloud.setPopupEnabled(!cloud.popupEnabled())
                    refreshAll()
                }
            )
            row(
                tr("Account", "Hesap"),
                {
                    if (cloud.isSignedIn)
                        tr("Signed in · Sign out", "Giriş yapıldı · Çıkış yap")
                    else
                        tr("Not signed in", "Giriş yapılmadı")
                },
                { confirmWatchSignOut(cloud) }
            )
        }
    }

    class HiddenAppItem {
        var key: String? = null
        var pkg: String? = null
        var label: String? = null
        var icon: android.graphics.drawable.Drawable? = null
        var launch: Intent? = null
    }

    private fun listHiddenAppItems(): List<HiddenAppItem> {
        val out = ArrayList<HiddenAppItem>()
        try {
            val hidden = Profiles.homePrefs(this).getStringSet(MainActivity.PREF_HIDDEN, emptySet<String>())
            if (hidden == null || hidden.isEmpty()) return out
            val pm = getPackageManager()
            LaunchCatalog.visit(this, pm, { info, leanback -> collectHiddenResolved(pm, info, hidden, leanback, out) })
            val inputPrefs = Inputs.prefs(this)
            val icons = CustomMedia.Icons(this)
            for (port in Inputs.list(this)) {
                val tile = InputTile.read(inputPrefs, port) ?: continue
                if (tile.key !in hidden) continue
                out.add(HiddenAppItem().apply {
                    key = tile.key
                    label = tile.label(this@SettingsActivity)
                    icon = InputArtwork.preview(this@SettingsActivity, tile, icons)
                    launch = Inputs.channelIntent(port)
                })
            }
            if (hidden.contains(MainActivity.INPUTS_KEY)) {
                val it = HiddenAppItem()
                it.key = MainActivity.INPUTS_KEY
                it.pkg = getPackageName()
                it.label = MainActivity.getCustomAppName(this, it.key, null, tr("Inputs", "Girişler"))
                it.icon = BitmapDrawable(getResources(), Glyphs.get("input", u(22f), Color.WHITE))
                out.add(it)
            }
            if (hidden.contains(MainActivity.PRESENT_KEY)) {
                val it = HiddenAppItem()
                it.key = MainActivity.PRESENT_KEY
                it.pkg = getPackageName()
                it.label = MainActivity.getCustomAppName(this, it.key, null, tr("Presentation", "Sunum"))
                it.icon = BitmapDrawable(getResources(), Glyphs.get("present", u(22f), Color.WHITE))
                it.launch = Intent(this, com.dmamontov.tvoshome.present.PresentationActivity::class.java)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                out.add(it)
            }
            Collections.sort<HiddenAppItem>(out, { a, b -> a.label!!.compareTo(b.label!!, ignoreCase = true) })
        } catch (ignored: Throwable) {}

        return out
    }

    private fun collectHiddenResolved(
        pm: PackageManager,
        ri: ResolveInfo,
        hidden: Set<String>?,
        leanback: Boolean,
        out: MutableList<HiddenAppItem>
    ) {
        val ai = ri.activityInfo
        val cn = android.content.ComponentName(ai.packageName, ai.name)
        val key = cn.flattenToShortString()
        if (!hidden!!.contains(key) && !hidden.contains(ai.packageName)) return
        val it = HiddenAppItem()
        it.key = key
        it.pkg = ai.packageName
        val defLabel = ri.loadLabel(pm).toString()
        it.label = MainActivity.getCustomAppName(this, key, ai.packageName, defLabel)
        it.icon = ri.loadIcon(pm)
        val launch = Intent(Intent.ACTION_MAIN)
            .setComponent(cn)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED)
        if (leanback) launch.addCategory(Intent.CATEGORY_LEANBACK_LAUNCHER)
        it.launch = launch
        out.add(it)
    }

    private fun pageHiddenApps() {
        mainHeadView.setText(tr("Hidden apps", "Gizlenen uygulamalar"))
        val hiddenList = listHiddenAppItems()
        if (hiddenList.isEmpty()) {
            row("←  " + tr("Back to Apps", "Uygulamalara dön"), { "" }, {
                showingHiddenApps = false
                rebuildMainRows()
                focusFirstRow()
            })
            infoNote(
                tr(
                    "No hidden apps. Hold OK on any app on the home screen dock and choose Hide.",
                    "Gizlenen uygulama yok. Ana ekran dock'undaki herhangi bir uygulamada OK tuşuna basılı tutup Gizle'yi seçin."
                )
            )
            return
        }
        for (i in hiddenList.indices) {
            val item = hiddenList.get(i)
            hiddenAppRow(item)
        }
        infoNote(
            tr(
                "OK to open  ·  Hold OK to restore",
                "Açmak için OK  ·  Geri yüklemek için OK'e basılı tutun"
            )
        )
    }

    private fun hiddenAppRow(item: HiddenAppItem) {
        val r = LinearLayout(this)
        r.setOrientation(LinearLayout.HORIZONTAL)
        r.setGravity(Gravity.CENTER_VERTICAL)
        r.setFocusable(true)
        r.setClickable(true)
        r.setLongClickable(true)
        r.setPadding(u(ROW_INSET.toFloat()), u(6f), u(ROW_INSET.toFloat()), u(6f))

        val bg = GradientDrawable()
        bg.setCornerRadius(u(18f).toFloat())
        bg.setColor(Ui.ROW)
        r.setBackground(bg)

        val icSz = u(28f)
        val iconIv = ImageView(this)
        iconIv.setScaleType(ImageView.ScaleType.FIT_CENTER)
        if (item.icon != null) iconIv.setImageDrawable(item.icon)
        val icRad = u(6.5f).toFloat()
        iconIv.setOutlineProvider(object : ViewOutlineProvider() {
            public override fun getOutline(v: View, o: Outline) {
                o.setRoundRect(0, 0, v.getWidth(), v.getHeight(), icRad)
            }
        })
        iconIv.setClipToOutline(true)
        val icLp = LinearLayout.LayoutParams(icSz, icSz)
        icLp.rightMargin = u(12f)
        r.addView(iconIv, icLp)

        val l = TextView(this)
        l.setText(item.label)
        l.setTextColor(Ui.FOCUS)
        l.setTypeface(Ui.font(this, "semibold"))
        Ui.textSize(l, 14f)
        l.setSingleLine(true)
        l.setEllipsize(TextUtils.TruncateAt.END)
        r.addView(l, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))

        val v = TextView(this)
        v.setText(tr("Open", "Aç"))
        v.setTextColor(Ui.SECONDARY)
        v.setTypeface(Ui.font(this, "medium"))
        Ui.textSize(v, 13.5f)
        v.setSingleLine(true)
        r.addView(v)

        r.setOnFocusChangeListener({ view, has ->
            if (has) {
                inRows = true
                updateSidebarStyles()
                updateHintText(false)
            }
            bg.setColor(if (has) Ui.FOCUS else Ui.ROW)
            l.setTextColor(if (has) Ui.INK else Ui.FOCUS)
            v.setTextColor(if (has) -0x67000000 else Ui.SECONDARY)
            focusRow(view, has)
        })

        r.setOnClickListener({ view ->
            if (MainActivity.INPUTS_KEY == item.key) {
                ControlPanelOverlay.openInputs(this, null)
                return@setOnClickListener
            }
            if (item.launch != null && Suggestions.start(this, item.launch)) {
                overridePendingTransition(R.anim.app_open_enter, R.anim.app_open_exit)
                return@setOnClickListener
            }
            if (item.pkg != null) {
                var launch: Intent? = getPackageManager().getLeanbackLaunchIntentForPackage(item.pkg!!)
                if (launch == null) launch = getPackageManager().getLaunchIntentForPackage(item.pkg!!)
                if (launch != null && Suggestions.start(this, launch)) {
                    overridePendingTransition(R.anim.app_open_enter, R.anim.app_open_exit)
                }
            }
        })

        r.setOnLongClickListener({ view ->
            val hidden = HashSet<String>(Profiles.homePrefs(this).getStringSet(MainActivity.PREF_HIDDEN, emptySet<String>()).orEmpty())
            val other = HashSet<String>(Profiles.homePrefs(this).getStringSet(MainActivity.PREF_OTHER, emptySet<String>()).orEmpty())
            if (item.key != null) {
                hidden.remove(item.key)
                other.remove(item.key)
            }
            if (item.pkg != null) {
                hidden.remove(item.pkg)
                other.remove(item.pkg)
            }
            Profiles.homePrefs(this).edit()
                .putStringSet(MainActivity.PREF_HIDDEN, hidden)
                .putStringSet(MainActivity.PREF_OTHER, other)
                .apply()
            rebuildMainRows()
            showStatusMsg(tr(item.label!! + " restored to Home Screen.", item.label!! + " Ana Ekran'a geri yüklendi."))
            true
        })

        val lp = LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            u(42f)
        )
        lp.bottomMargin = u(5f)
        list!!.addView(r, lp)
    }

    fun pageProfiles() {
        section(tr("PEOPLE", "KİŞİLER"))
        val ps = Profiles.list(this)
        val curId = Profiles.selection(this).id
        for (i in ps.indices) {
            val p = ps.get(i)
            val isActive = p.id == curId
            choiceRow(
                I18n.profileName(this, p.name),
                if (isActive)
                    tr("Watching now · OK to switch or rename", "Şu an izliyor · Değiştirmek veya yeniden adlandırmak için OK")
                else
                    tr("OK to switch or edit", "Geçiş yapmak veya düzenlemek için OK"),
                isActive,
                { openSubMenu("profile_actions:" + p.id) }
            )
        }
        if (ps.size < Profiles.MAX) {
            row(tr("Add a person…", "Kişi ekle…"), { "›" }, Runnable({ this.promptAddPerson() }))
        }
        section(tr("OPTIONS", "SEÇENEKLER"))
        row(
            tr("Ask who is watching on wake", "TV açıldığında kimin izlediğini sor"),
            { if (Profiles.askOnWake(this)) tr("On", "Açık") else tr("Off", "Kapalı") },
            { Profiles.setAskOnWake(this, !Profiles.askOnWake(this)) }
        )
        infoNote(
            tr(
                "Each person keeps their own Keep Watching row and app order.",
                "Her kişi kendi İzlemeye Devam Et satırını ve uygulama düzenini korur."
            )
        )
    }

    private fun promptRenamePerson(p: Profiles.Profile?, rowIdx: Int) {
        val `in` = android.widget.EditText(this)
        `in`.setSingleLine(true)
        `in`.setText(I18n.profileName(this, p!!.name))
        `in`.setSelection(`in`.getText().length)
        val pad = u(14f)
        val box = FrameLayout(this)
        box.setPadding(pad, pad / 2, pad, 0)
        box.addView(`in`)
        val dlg = dialog(tr("Rename person", "Kişiyi yeniden adlandır"))
            .setView(box)
            .setPositiveButton(tr("Save", "Kaydet"), { d, w ->
                val n = `in`.getText().toString().trim({ it <= ' ' })
                if (!n.isEmpty()) {
                    p.name = n
                    Profiles.update(this, p)
                    rebuildMainRows()
                }
            })
            .setNegativeButton(tr("Cancel", "İptal"), null)
            .show()
        Ui.setupDialogEditText(`in`, dlg)
        `in`.requestFocus()
    }

    private fun promptAddPerson() {
        val `in` = android.widget.EditText(this)
        `in`.setSingleLine(true)
        `in`.setHint(tr("Name", "Ad"))
        val pad = u(14f)
        val box = FrameLayout(this)
        box.setPadding(pad, pad / 2, pad, 0)
        box.addView(`in`)
        val dlg = dialog(tr("Add a person", "Kişi ekle"))
            .setView(box)
            .setPositiveButton(tr("Add", "Ekle"), { d, w ->
                val n = `in`.getText().toString().trim({ it <= ' ' })
                if (!n.isEmpty()) {
                    Profiles.add(this, n)
                    selectSection(PROFILES, true, Profiles.selection(this).count - 1)
                }
            })
            .setNegativeButton(tr("Cancel", "İptal"), null)
            .show()
        Ui.setupDialogEditText(`in`, dlg)
        `in`.requestFocus()
    }

    fun pageControlPanel() {
        section(tr("UNIVERSAL SHORTCUT ACTIONS", "EVRENSEL KISAYOL EYLEMLERİ"))
        row(
            tr("Wi-Fi", "Wi-Fi"),
            { ControlPanelOverlay.getActionSummary(this, ControlPanelOverlay.ACTION_WIFI)!! },
            { openSubMenu("cp_app:" + ControlPanelOverlay.ACTION_WIFI) }
        )
        row(
            tr("Bluetooth", "Bluetooth"),
            { ControlPanelOverlay.getActionSummary(this, ControlPanelOverlay.ACTION_BLUETOOTH)!! },
            { openSubMenu("cp_app:" + ControlPanelOverlay.ACTION_BLUETOOTH) }
        )
        row(
            tr("Sound", "Ses"),
            { ControlPanelOverlay.getActionSummary(this, ControlPanelOverlay.ACTION_SOUND)!! },
            { openSubMenu("cp_app:" + ControlPanelOverlay.ACTION_SOUND) }
        )
        row(
            tr("Inputs (Control Panel & Dock)", "Girişler (Denetim Paneli ve Dock)"),
            { ControlPanelOverlay.getActionSummary(this, ControlPanelOverlay.ACTION_INPUTS)!! },
            { openSubMenu("cp_app:" + ControlPanelOverlay.ACTION_INPUTS) }
        )
        row(
            tr("Ambient Mode", "Ortam Modu"),
            { ControlPanelOverlay.getActionSummary(this, ControlPanelOverlay.ACTION_AMBIENT)!! },
            { openSubMenu("cp_app:" + ControlPanelOverlay.ACTION_AMBIENT) }
        )
        if (ControlPanelOverlay.isAmbientLockScreenMode(this)) {
            row(
                tr("Lock screen settings…", "Kilit ekranı ayarları…"),
                { Scenes.lockClockPosLabel(this) + " · " + Scenes.lockIdleLabel(this) },
                { openSubMenu("lock_screen_settings") }
            )
        }

        section(tr("CONTROL PANEL ITEMS (SHOW / HIDE)", "DENETİM PANELİ ÖĞELERİ (GÖSTER / GİZLE)"))
        for (itemRow in ControlPanelOverlay.ALL_CP_ITEMS) {
            val itemKey = itemRow[0]
            row(
                ControlPanelOverlay.getItemTitle(this, itemKey),
                { if (ControlPanelOverlay.isItemEnabled(this, itemKey)) tr("On", "Açık") else tr("Off", "Kapalı") },
                {
                    val next = !ControlPanelOverlay.isItemEnabled(this, itemKey)
                    ControlPanelOverlay.setItemEnabled(this, itemKey, next)
                    refreshAll()
                }
            )
        }

        section(tr("INPUTS APP ON DOCK", "DOCK ÜZERİNDEKİ GİRİŞLER UYGULAMASI"))
        row(
            tr("Show Inputs app on Dock", "Dock'ta Girişler uygulamasını göster"),
            { if (Inputs.showCard(this)) tr("On", "Açık") else tr("Off", "Kapalı") },
            {
                val next = !Inputs.showCard(this)
                Inputs.prefs(this).edit().putBoolean(Inputs.K_CARD, next).apply()
                refreshAll()
            }
        )

        section(tr("RESET", "SIFIRLAMA"))
        row(
            tr("Reset Control Panel actions to default", "Denetim Paneli eylemlerini varsayılana sıfırla"),
            { "" },
            {
                ControlPanelOverlay.clearAllCustomActions(this)
                for (itemRow in ControlPanelOverlay.ALL_CP_ITEMS) {
                    ControlPanelOverlay.setItemEnabled(this, itemRow[0], true)
                }
                rebuildMainRows()
                showStatusMsg(
                    tr(
                        "Control Panel actions and items reset to default.",
                        "Denetim Paneli eylemleri ve öğeleri varsayılana sıfırlandı."
                    )
                )
            }
        )

        infoNote(
            tr(
                "Each TV brand uses different package and activity names for Wi-Fi, Bluetooth, Sound, Inputs, and Ambient Mode. You can also choose Lock Screen for Ambient Mode (for TVs without built-in Ambient Mode) and toggle individual Control Panel items on or off.",
                "Her TV markası Wi-Fi, Bluetooth, Ses, Girişler ve Ortam Modu için farklı paket ve etkinlik adları kullanır. Ayrıca Ortam Modu için Kilit Ekranı'nı seçebilir (yerleşik Ortam Modu olmayan TV'ler için) ve Denetim Paneli öğelerini tek tek açıp kapatabilirsiniz."
            )
        )
    }

    fun pageButtonMapper() {
        section(tr("ACCESSIBILITY SERVICE", "ERİŞİLEBİLİRLİK SERVİSİ"))
        row(
            tr("Button Mapper accessibility service", "Düğme Eşleyici erişilebilirlik servisi"),
            {
                if (ButtonMapper.isServiceEnabled(this))
                    tr("Active (works in all apps)", "Etkin (tüm uygulamalarda çalışır)")
                else
                    tr("Enable in Accessibility…", "Erişilebilirlik'te etkinleştir…")
            },
            { PermissionGuide.open(this, PermissionGuide.REMOTE) }
        )
        row(
            tr("Fix Home button (Launch tvOS Home)", "Ana Ekran tuşu düzeltmesi (tvOS Home'ı aç)"),
            { if (ButtonMapper.isHomeFixEnabled(this)) tr("On", "Açık") else tr("Off", "Kapalı") },
            {
                val next = !ButtonMapper.isHomeFixEnabled(this)
                ButtonMapper.setHomeFixEnabled(this, next)
                refreshAll()
                if (next && !ButtonMapper.isServiceEnabled(this)) {
                    showStatusMsg(
                        tr(
                            "Home button fix enabled — please also enable Accessibility service above so Home key can be intercepted.",
                            "Ana Ekran tuşu düzeltmesi açıldı — çalışması için yukarıdan Erişilebilirlik servisini de etkinleştirin."
                        )
                    )
                } else {
                    showStatusMsg(
                        if (next)
                            tr(
                                "Home button fix enabled — pressing Home will launch tvOS Home.",
                                "Ana Ekran tuşu düzeltmesi etkinleştirildi — Ana Ekran tuşu tvOS Home'ı açacak."
                            )
                        else
                            tr(
                                "Home button fix disabled.",
                                "Ana Ekran tuşu düzeltmesi kapatıldı."
                            )
                    )
                }
            }
        )
        row(
            tr("Long-press volume button fix", "Uzun basış ses tuşu düzeltmesi"),
            { if (ButtonMapper.isVolumeHoldFixEnabled(this)) tr("On", "Açık") else tr("Off", "Kapalı") },
            {
                val next = !ButtonMapper.isVolumeHoldFixEnabled(this)
                ButtonMapper.setVolumeHoldFixEnabled(this, next)
                refreshAll()
                showStatusMsg(
                    if (next)
                        tr(
                            "Long-press volume fix enabled (for TVs where holding volume stops repeating).",
                            "Uzun basış ses tuşu düzeltmesi etkinleştirildi."
                        )
                    else
                        tr(
                            "Long-press volume fix disabled (using native TV volume).",
                            "Uzun basış ses tuşu düzeltmesi kapatıldı (varsayılan TV sesi kullanılıyor)."
                        )
                )
            }
        )
        row(
            tr("Volume button fix mode", "Ses tuşu düzeltme modu"),
            { ButtonMapper.getVolumeHoldFixModeLabel(this) },
            Runnable({ this.showVolumeFixModeSelectorDialog() })
        )

        section(tr("BUTTON REMAPPING", "DÜĞME YENİDEN EŞLEME"))
        twoLineRow(
            ButtonMapper.keyLabel(this, KeyEvent.KEYCODE_ASSIST),
            { ButtonMapper.keySummaryLabel(this, KeyEvent.KEYCODE_ASSIST)!! },
            { openButtonKeySubMenu(KeyEvent.KEYCODE_ASSIST) }
        )
        // Back must still dismiss the capture dialog, so offer it explicitly.
        twoLineRow(
            ButtonMapper.keyLabel(this, KeyEvent.KEYCODE_BACK),
            { ButtonMapper.keySummaryLabel(this, KeyEvent.KEYCODE_BACK)!! },
            { openButtonKeySubMenu(KeyEvent.KEYCODE_BACK) }
        )
        row(
            tr("Add new button to remap", "Yeniden eşlemek için yeni düğme ekle"),
            { "＋" },
            { ButtonMapper.showCaptureAndConfigureDialog(this, Runnable({ this.rebuildMainRows() })) }
        )

        val mappedKeys = ButtonMapper.mappedCodes(this)
        if (mappedKeys.size != 0) {
            section(tr("REMAPPED BUTTONS (1X / 2X / 3X TAP)", "EŞLENMİŞ DÜĞMELER (1X / 2X / 3X BASIŞ)"))
            for (keyCode in mappedKeys) {
                if (keyCode == KeyEvent.KEYCODE_BACK || keyCode == KeyEvent.KEYCODE_ASSIST) continue
                twoLineRow(
                    ButtonMapper.keyLabel(this, keyCode),
                    { ButtonMapper.keySummaryLabel(this, keyCode)!! },
                    { openButtonKeySubMenu(keyCode) }
                )
            }
            row(
                tr("Clear all remapped buttons", "Tüm eşlenmiş düğmeleri temizle"),
                { "" },
                {
                    ButtonMapper.clearAll(this)
                    rebuildMainRows()
                    showStatusMsg(tr("All button mappings cleared.", "Tüm düğme eşlemeleri temizlendi."))
                }
            )
        }

        infoNote(
            tr(
                "Assign Single Tap (1x), Double Tap (2x) and Triple Tap (3x) actions for each remote button — such as opening the Control Panel overlay, the Recent Apps Switcher overlay, or any installed app.",
                "Her kumanda düğmesi için Tek Basış (1x), Çift Basış (2x) ve Üçlü Basış (3x) eylemleri atayın — örneğin Denetim Paneli katmanını, Son Uygulamalar Değiştiricisi katmanını veya yüklü herhangi bir uygulamayı açın."
            )
        )
    }

    fun pageQuickAndHome() {
        section(tr("HOME & PERMISSIONS", "ANA EKRAN VE İZİNLER"))
        row(
            tr("Default home screen", "Varsayılan ana ekran"),
            { if (Perms.isDefaultHome(this)) tr("Active", "Etkin") else tr("Set as default…", "Varsayılan yap…") },
            { Perms.requestDefaultHome(this) }
        )
        row(
            tr("Continue Watching", "İzlemeye Devam Et"),
            {
                if (Perms.hasListener(this))
                    tr("Allowed", "İzin verildi")
                else if (Perms.listenerSupported(this)) tr("Allow…", "İzin ver…") else tr("Not on this TV", "Bu TV'de yok")
            },
            { Perms.requestListener(this) }
        )
        row(
            tr("Navigation click sounds", "Gezinme tıklama sesleri"),
            { if (Clicks.enabled(this)) tr("On", "Açık") else tr("Off", "Kapalı") },
            { Clicks.setEnabled(this, !Clicks.enabled(this)) }
        )

        section(tr("PRESENTATION &CLASSIC SHELF", "SUNUM VE KLASİK ÜST RAF"))
        row(
            tr("Presentation mode", "Sunum modu"),
            { if (com.dmamontov.tvoshome.present.Presenter.enabled(this)) tr("On", "Açık") else tr("Off", "Kapalı") },
            {
                val on = !com.dmamontov.tvoshome.present.Presenter.enabled(this)
                com.dmamontov.tvoshome.present.Presenter.set(this, com.dmamontov.tvoshome.present.Presenter.KEY_ENABLED, on)
            }
        )
        row(
            tr("Presentation address & QR code", "Sunum adresi ve QR kodu"),
            {
                if (com.dmamontov.tvoshome.present.Presenter.enabled(this))
                    com.dmamontov.tvoshome.present.Presenter.address().replace("http://", "")
                else
                    tr("Turn on first", "Önce etkinleştirin")
            },
            Runnable({ this.showPresentInfo() })
        )
        row(tr("Classic Top Shelf content", "Klasik Üst Raf içeriği"), {
            when (Suggestions.shelf(this)) {
                Suggestions.SHELF_RECS -> return@row tr("Recommendations", "Öneriler")
                Suggestions.SHELF_NEWS -> return@row tr("News", "Haberler")
                Suggestions.SHELF_NONE -> return@row tr("Off", "Kapalı")
                else -> return@row tr("Recommendations & News", "Öneriler ve Haberler")
            }
        }, { openSubMenu("top_shelf") })
        row(
            tr("Run first-time setup again…", "İlk kurulumu tekrar çalıştır…"),
            { "›" },
            {
                getSharedPreferences("setup", Context.MODE_PRIVATE).edit().putInt("cur_step", 0).apply()
                startActivity(Intent(this, SetupActivity::class.java).putExtra("step", 0))
            }
        )
        section(tr("BACKUP & RESTORE", "YEDEKLEME VE GERİ YÜKLEME"))
        row(
            tr("Backup settings to Download", "Ayarları Download klasörüne yedekle"),
            { "Download/" + CustomMedia.SETTINGS_BACKUP_FILENAME },
            { CustomMedia.backupSettingsToDownload(this, Runnable({ this.refreshAll() })) }
        )
        row(
            tr("Restore settings from folder…", "Klasörden ayarları geri yükle…"),
            { tr("Choose folder ›", "Klasör seç ›") },
            { CustomMedia.showRestoreSettingsPicker(this, Runnable({ this.refreshAll() })) }
        )
    }

    fun pageAdvanced() {
        section(tr("ADB & SECURITY MODE", "ADB VE GÜVENLİK MODU"))
        twoLineRow(
            tr("ADB operating mode", "ADB çalışma modu"),
            { LocalAdb.getAdbModeLabel(this) },
            Runnable({ this.showAdbModeSelectorDialog() })
        )
        row(
            tr("ADB connection status", "ADB bağlantı durumu"),
            { LocalAdb.getStatusLabel(this) },
            Runnable({ PermissionGuide.open(this, PermissionGuide.ADB) })
        )
        row(
            tr("Pair / Repair ADB connection", "ADB bağlantısını eşleştir / onar"),
            { if (LocalAdb.isPaired(this)) tr("Repair", "Onar") else tr("Pair now", "Şimdi eşleştir") },
            Runnable({ this.pairOrRepairAdb() })
        )
        row(
            tr("Turn On / Off ADB", "ADB'yi Aç / Kapat"),
            {
                if ((LocalAdb.isAdbSettingEnabled(this) || LocalAdb.portReachable))
                    tr("On", "Açık")
                else
                    tr("Off", "Kapalı")
            },
            Runnable({ this.toggleAdbPort() })
        )
        row(
            tr("Check permissions", "İzinleri kontrol et"),
            { "›" },
            { PermissionGuide.open(this) }
        )
        row(
            tr("Remove / revoke all permissions", "Tüm izinleri kaldır / geri al"),
            { tr("Revoke ›", "Kaldır ›") },
            Runnable({ this.confirmRevokeAllPermissions() })
        )

        section(tr("STARTUP & KEEP ALIVE", "BAŞLANGIÇ VE KEEP ALIVE"))
        row(
            tr("Launch automatically on system boot", "Sistem açılışında otomatik başlat"),
            { if (com.dmamontov.tvoshome.present.BootReceiver.isLaunchOnBootEnabled(this)) tr("On", "Açık") else tr("Off", "Kapalı") },
            {
                val next = !com.dmamontov.tvoshome.present.BootReceiver.isLaunchOnBootEnabled(this)
                com.dmamontov.tvoshome.present.BootReceiver.setLaunchOnBootEnabled(this, next)
                refreshAll()
                showStatusMsg(
                    if (next)
                        tr(
                            "tvOS Home will launch immediately on system boot.",
                            "tvOS Home sistem açılışında anında otomatik başlatılacak."
                        )
                    else
                        tr(
                            "Automatic launch on boot disabled.",
                            "Sistem açılışında otomatik başlatma kapatıldı."
                        )
                )
            }
        )
        row(
            tr("Keep Alive (Auto-repair Accessibility)", "Keep Alive (Erişilebilirliği otomatik onar)"),
            { if (LocalAdb.isKeepAliveEnabled(this)) tr("On (Default)", "Açık (Varsayılan)") else tr("Off", "Kapalı") },
            Runnable({ this.toggleKeepAliveWithWarning() })
        )

        infoNote(
            tr(
                "Security Note: Keep Alive is enabled by default. In Secure Mode, tvOS Home uses WRITE_SECURE_SETTINGS to restore Accessibility directly in-process without touching ADB (even if ADB is enabled on the TV). In Persistent ADB Mode, Keep Alive can also use Local ADB on port 5555.",
                "Güvenlik Notu: Keep Alive varsayılan olarak açıktır. Güvenli Mod'da tvOS Home, ADB'yi hiç kullanmadan (TV'de ADB açık olsa bile) Erişilebilirliği doğrudan WRITE_SECURE_SETTINGS ile onarır. Kalıcı ADB Modu'nda ise port 5555 üzerinden yerel ADB'yi de kullanabilir."
            )
        )

        section(tr("CLEANYOURTV (BETA)", "CLEANYOURTV (BETA)"))
        twoLineRow(
            tr("Choose TV model", "TV modelini seçin"),
            { CleanYourTv.getSelectedModelSummary(this) },
            {
                cytAutoContinueToDebloat = false
                openSubMenu("cyt_models")
            }
        )
        row(
            tr("Debloat status", "Debloat durumu"),
            { if (advDebloatSummary != null) advDebloatSummary!! else "…" },
            { openSubMenu("cyt_saved") }
        )
        row(
            tr("Debloat TV…", "TV Debloat Başlat…"),
            { tr("Start ›", "Başlat ›") },
            {
                if (CleanYourTv.getSelectedModelSlug(this).isEmpty()) {
                    cytAutoContinueToDebloat = true
                    openSubMenu("cyt_models")
                } else {
                    cytChecklistItems = null
                    openSubMenu("cyt_debloat")
                }
            }
        )
        row(
            tr("Disable system home apps…", "Sistem başlatıcılarını devre dışı bırak…"),
            { if (advHomeAppsSummary != null) advHomeAppsSummary!! else "…" },
            { openSubMenu("cyt_home_apps") }
        )
        row(
            tr("Manual debloat (All system apps)…", "Manuel debloat (Tüm sistem uygulamaları)…"),
            { tr("Advanced ›", "Gelişmiş ›") },
            Runnable({ this.promptManualDebloatWarning() })
        )
        row(
            tr("Disabled apps backup", "Devre dışı bırakılan uygulamalar kaydı"),
            { if (advSavedSummary != null) advSavedSummary!! else "…" },
            { openSubMenu("cyt_saved") }
        )
        row(
            tr("Restore debloated apps…", "Debloat edilen uygulamaları geri yükle…"),
            { tr("Restore ›", "Geri Yükle ›") },
            { openSubMenu("cyt_restore") }
        )
        row(
            tr("Ad-blocking Private DNS (AdGuard)", "Reklam engelleyici Özel DNS (AdGuard)"),
            { if (CleanYourTv.isAdguardDnsActive(this)) tr("On", "Açık") else tr("Off", "Kapalı") },
            { CleanYourTv.toggleAdguardDns(this, Runnable({ this.refreshAll() })) }
        )

        infoNote(
            tr(
                "CleanYourTV (Beta) runs the CleanYourTV debloat profiles directly on your TV over Local ADB without needing a PC. Choose your TV model (or scan by installed system app packages), disable stock home apps or bloatware, and restore them anytime with one tap.",
                "CleanYourTV (Beta), bilgisayara ihtiyaç duymadan CleanYourTV debloat profillerini Yerel ADB üzerinden doğrudan TV'nizde çalıştırır. TV modelinizi seçin (veya yüklü sistem uygulaması paketlerine göre tarayın), stok başlatıcıları veya gereksiz uygulamaları devre dışı bırakın ve istediğiniz zaman tek dokunuşla geri yükleyin."
            )
        )

        // Expensive PackageManager scans (home apps, debloat status) run off the UI thread so the
        // page's first frames aren't blocked; rows show "…" until the values arrive.
        loadAdvancedSummariesAsync()
        if (LocalAdb.getAdbMode(this) == LocalAdb.ADB_MODE_PERSISTENT) {
            LocalAdb.probePortAsync(this, { runOnUiThread({ if (!isFinishing()) refreshAll() }) })
        } else {
            LocalAdb.portReachable = false
        }
    }

    private fun loadAdvancedSummariesAsync() {
        if (advSummariesLoading) return
        advSummariesLoading = true
        val app = this
        Thread({
            var homeApps: String
            var debloat: String
            var saved: String
            try {
                homeApps = CleanYourTv.getSystemHomeAppsSummary(app)
                debloat = CleanYourTv.getDebloatStatusSummary(app)
                saved = CleanYourTv.getSavedDisabledSummary(app)
            } catch (t: Throwable) {
                saved = ""
                debloat = saved
                homeApps = debloat
            }

            val l = homeApps
            val d = debloat
            val s = saved
            runOnUiThread({
                advSummariesLoading = false
                val changed = (
                    l != advHomeAppsSummary || d != advDebloatSummary ||
                        s != advSavedSummary
                    )
                advHomeAppsSummary = l
                advDebloatSummary = d
                advSavedSummary = s
                if (changed && !isFinishing()) refreshAll()
            })
        }, "adv-summaries").start()
    }

    private fun showVolumeFixModeSelectorDialog() {
        val curMode = ButtonMapper.getVolumeHoldFixMode(this)
        val opts = arrayOf<String>(
            (
                (if (curMode == ButtonMapper.VOLUME_FIX_MODE_1) "✓ " else "   ") + tr(
                    "Mode 1 — Standard (Default, for most Android TVs & IR remotes)",
                    "Mod 1 — Standart (Varsayılan, çoğu Android TV ve IR kumanda için)"
                )
                ),
            (
                (if (curMode == ButtonMapper.VOLUME_FIX_MODE_2) "✓ " else "   ") + tr(
                    "Mode 2 — HY320 / Projector (AudioService & IR pulse-burst mode)",
                    "Mod 2 — HY320 / Projeksiyon (AudioService ve IR darbe modu)"
                )
                )
        )
        dialog(tr("Volume Button Fix Mode", "Ses Tuşu Düzeltme Modu"))
            .setItems(opts, { d, which ->
                val nextMode = if ((which == 1)) ButtonMapper.VOLUME_FIX_MODE_2 else ButtonMapper.VOLUME_FIX_MODE_1
                ButtonMapper.setVolumeHoldFixMode(this, nextMode)
                refreshAll()
                if (nextMode == ButtonMapper.VOLUME_FIX_MODE_1) {
                    showStatusMsg(
                        tr(
                            "Volume Fix Mode 1 (Standard) selected.",
                            "Ses Tuşu Düzeltme Modu 1 (Standart) seçildi."
                        )
                    )
                } else {
                    showStatusMsg(
                        tr(
                            "Volume Fix Mode 2 (HY320 / Projector) selected.",
                            "Ses Tuşu Düzeltme Modu 2 (HY320 / Projeksiyon) seçildi."
                        )
                    )
                }
            })
            .setNegativeButton(tr("Cancel", "İptal"), null)
            .show()
    }

    fun pageAbout() {
        section(tr("APPLICATION", "UYGULAMA"))
        infoRow(tr("Home screen", "Ana ekran"), "tvOS Home", null)
        infoRow(tr("Developer", "Geliştirici"), "dmamontov", null)
        infoRow(tr("Version", "Sürüm"), version(), null)
        infoRow(tr("Settings kept", "Ayarların saklandığı yer"), tr("On this TV", "Bu TV'de"), null)

        section(tr("BACKUP & RESTORE", "YEDEKLEME VE GERİ YÜKLEME"))
        row(
            tr("Backup settings to Download", "Ayarları Download klasörüne yedekle"),
            { "Download/" + CustomMedia.SETTINGS_BACKUP_FILENAME },
            { CustomMedia.backupSettingsToDownload(this, Runnable({ this.refreshAll() })) }
        )
        row(
            tr("Restore settings from folder…", "Klasörden ayarları geri yükle…"),
            { tr("Choose folder ›", "Klasör seç ›") },
            { CustomMedia.showRestoreSettingsPicker(this, Runnable({ this.refreshAll() })) }
        )

        section(tr("RESET", "SIFIRLAMA"))
        row(
            tr("Reset settings to defaults", "Ayarları varsayılana sıfırla"),
            { "" },
            {
                TvDialog(this)
                    .setTitle(tr("Reset settings?", "Ayarlar sıfırlansın mı?"))
                    .setMessage(
                        tr(
                            "This resets look, scenes, clock and language settings back to defaults.",
                            "Bu işlem görünüm, sahne, saat ve dil ayarlarını varsayılana sıfırlar."
                        )
                    )
                    .setPositiveButton(tr("Reset", "Sıfırla"), { d, w -> resetAllAppDataAndReturnToSetup() })
                    .setNegativeButton(tr("Cancel", "İptal"), null)
                    .show()
            }
        )
    }

    /**
     * Signs the dock's continue-watching popup out of Nuvio/Stremio. Only the app's session
     * ends; the app itself stays signed in. Signing back in is the QR on the app's dock tile.
     */
    private fun confirmWatchSignOut(cloud: WatchCloud) {
        if (!cloud.isSignedIn) {
            showStatusMsg(
                tr(
                    "To sign in, focus the " + cloud.name() + " tile on the Home screen and scan the QR code.",
                    "Giriş yapmak için Ana ekranda " + cloud.name() + " simgesine gel ve QR kodu tara."
                )
            )
            return
        }
        TvDialog(this)
            .setTitle(tr("Sign out of " + cloud.name() + "?", cloud.name() + " hesabından çıkılsın mı?"))
            .setMessage(
                tr(
                    (
                        "Continue watching on the dock will stop showing your " + cloud.name() +
                            " titles. The " + cloud.name() + " app itself stays signed in."
                        ),
                    (
                        "Dock'taki izlemeye devam et artık " + cloud.name() + " içeriklerini göstermeyecek. " +
                            cloud.name() + " uygulamasının kendisinde oturum açık kalır."
                        )
                )
            )
            .setPositiveButton(tr("Sign out", "Çıkış yap"), { d, w ->
                Thread({
                    cloud.signOut() // tells the server too, so it can take a moment
                    runOnUiThread({
                        if (isFinishing()) return@runOnUiThread
                        refreshAll()
                        showStatusMsg(tr("Signed out of " + cloud.name() + ".", cloud.name() + " hesabından çıkıldı."))
                    })
                }, "watch-sign-out").start()
            })
            .setNegativeButton(tr("Cancel", "İptal"), null)
            .show()
    }

    private fun resetAllAppDataAndReturnToSetup() {
        try {
            val spDir = java.io.File(getApplicationInfo().dataDir, "shared_prefs")
            if (spDir.exists() && spDir.isDirectory()) {
                val files = spDir.listFiles()
                if (files != null) {
                    for (f in files) {
                        val name = f.getName()
                        if (name.endsWith(".xml")) {
                            val prefName = name.substring(0, name.length - 4)
                            getSharedPreferences(prefName, Context.MODE_PRIVATE).edit().clear().commit()
                        }
                    }
                }
            }
        } catch (ignored: Throwable) {}

        val knownPrefs = arrayOf<String>("settings", "setup", "profiles", "home", "home_default", "app_custom_names", "button_mapper", "control_panel", "weather", "suggestions", "inputs", "clicks", "media_watch", "cleanyourtv_prefs", "local_adb", "present", "custom_media")
        for (p in knownPrefs) {
            try {
                getSharedPreferences(p, Context.MODE_PRIVATE).edit().clear().commit()
            } catch (ignored: Throwable) {}
        }
        try {
            MediaWatchService.Store.clear(this)
        } catch (ignored: Throwable) {}

        I18n.resetCache()
        val setup = Intent(this, SetupActivity::class.java)
            .putExtra("step", 0)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK)
        startActivity(setup)
        finish()
    }

    private fun showAdbModeSelectorDialog() {
        val curMode = LocalAdb.getAdbMode(this)
        val opts = arrayOf<String>(
            (
                (if (curMode == LocalAdb.ADB_MODE_SECURE_CLOSE) "✓ " else "   ") + tr(
                    "Secure Mode — Grant WRITE_SECURE_SETTINGS & Close ADB (Recommended)",
                    "Güvenli Mod — WRITE_SECURE_SETTINGS Ver ve ADB'yi Kapat (Önerilen)"
                )
                ),
            (
                (if (curMode == LocalAdb.ADB_MODE_PERSISTENT) "✓ " else "   ") + tr(
                    "Persistent ADB Mode — Keep Network ADB Open (Optional)",
                    "Kalıcı ADB Modu — Ağ ADB'sini Açık Tut (İsteğe Bağlı)"
                )
                )
        )
        dialog(tr("ADB Operating Mode", "ADB Çalışma Modu"))
            .setItems(opts, { d, which ->
                val nextMode = if ((which == 1)) LocalAdb.ADB_MODE_PERSISTENT else LocalAdb.ADB_MODE_SECURE_CLOSE
                if ((
                    nextMode == LocalAdb.ADB_MODE_PERSISTENT &&
                        !LocalAdb.isAdbSettingEnabled(this) && !LocalAdb.portReachable
                    )
                ) {
                    dialog(tr("Enable ADB for Persistent Mode?", "Kalıcı Mod İçin ADB Açılsın mı?"))
                        .setMessage(
                            tr(
                                "ADB debugging is currently turned off. Persistent ADB Mode requires ADB to be enabled.\n\nWould you like to enable ADB and switch to Persistent ADB Mode?",
                                "ADB hata ayıklama şu anda kapalı. Kalıcı ADB Modu için ADB'nin açık olması gerekir.\n\nADB'yi açıp Kalıcı ADB Moduna geçmek ister misiniz?"
                            )
                        )
                        .setPositiveButton(tr("Enable ADB & Switch", "ADB'yi Aç ve Geç"), { d2, w2 ->
                            val progress = dialog(tr("Turning On ADB…", "ADB Açılıyor…"))
                                .setMessage(
                                    tr(
                                        "Enabling ADB debugging and switching to Persistent ADB Mode…",
                                        "ADB hata ayıklama açılıyor ve Kalıcı ADB Moduna geçiliyor…"
                                    )
                                )
                                .setCancelable(false)
                                .create()
                            progress.show()
                            LocalAdb.enableAdbPort(this, { success, msg ->
                                runOnUiThread({
                                    if (isFinishing()) return@runOnUiThread
                                    try {
                                        progress.dismiss()
                                    } catch (ignored: Throwable) {}

                                    LocalAdb.setAdbMode(this, LocalAdb.ADB_MODE_PERSISTENT)
                                    refreshAll()
                                    if (list != null) {
                                        list!!.postDelayed(Runnable({ this.refreshAll() }), 500)
                                    }
                                    if (success) {
                                        showStatusMsg(
                                            tr(
                                                "ADB enabled and switched to Persistent ADB Mode.",
                                                "ADB açıldı ve Kalıcı ADB Moduna geçildi."
                                            )
                                        )
                                    } else {
                                        dialog(tr("Turn On ADB Debugging", "ADB Hata Ayıklamayı Açın"))
                                            .setMessage(
                                                tr(
                                                    "Open Developer Options and turn on USB Debugging / Network Debugging to complete switching to Persistent ADB Mode.",
                                                    "Kalıcı ADB Moduna geçişi tamamlamak için Geliştirici Seçenekleri'nden USB / Ağ Hata Ayıklamayı açın."
                                                )
                                            )
                                            .setPositiveButton(tr("Open Developer Options…", "Geliştirici Seçeneklerini Aç…"), { d3, w3 ->
                                                val dev = Intent(Settings.ACTION_APPLICATION_DEVELOPMENT_SETTINGS)
                                                if (!Suggestions.start(this, dev)) {
                                                    val about = Intent(Settings.ACTION_DEVICE_INFO_SETTINGS)
                                                    if (!Suggestions.start(this, about)) {
                                                        Suggestions.start(this, Intent(Settings.ACTION_SETTINGS))
                                                    }
                                                }
                                            })
                                            .setNegativeButton(tr("Cancel", "İptal"), null)
                                            .show()
                                    }
                                })
                            })
                        })
                        .setNegativeButton(tr("Cancel", "İptal"), null)
                        .show()
                    return@setItems
                }
                LocalAdb.setAdbMode(this, nextMode)
                refreshAll()
                if (nextMode == LocalAdb.ADB_MODE_SECURE_CLOSE) {
                    showStatusMsg(
                        tr(
                            "Secure Mode selected — ADB will grant WRITE_SECURE_SETTINGS and close port 5555 when paired.",
                            "Güvenli Mod seçildi — Eşleştirildiğinde WRITE_SECURE_SETTINGS verilir ve port 5555 kapatılır."
                        )
                    )
                } else {
                    showStatusMsg(
                        tr(
                            "Persistent ADB Mode selected — Port 5555 stays open for CleanYourTV & ADB tools.",
                            "Kalıcı ADB Modu seçildi — Port 5555 CleanYourTV ve ADB araçları için açık kalır."
                        )
                    )
                }
            })
            .setNegativeButton(tr("Cancel", "İptal"), null)
            .show()
    }

    private fun toggleAdbPort() {
        val adbOn = LocalAdb.isAdbSettingEnabled(this) || LocalAdb.portReachable
        if (adbOn) {
            confirmCloseAdbPort()
        } else {
            val progress = dialog(tr("Turning On ADB…", "ADB Açılıyor…"))
                .setMessage(tr("Enabling ADB debugging…", "ADB hata ayıklama etkinleştiriliyor…"))
                .setCancelable(false)
                .create()
            progress.show()
            LocalAdb.enableAdbPort(this, { success, msg ->
                runOnUiThread({
                    if (isFinishing()) return@runOnUiThread
                    try {
                        progress.dismiss()
                    } catch (ignored: Throwable) {}

                    refreshAll()
                    if (list != null) {
                        list!!.postDelayed(Runnable({ this.refreshAll() }), 500)
                    }
                    if (success) {
                        showStatusMsg(tr("ADB debugging enabled.", "ADB hata ayıklama açıldı."))
                    } else {
                        dialog(tr("Turn On ADB Debugging", "ADB Hata Ayıklamayı Açın"))
                            .setMessage(
                                tr(
                                    "Open Developer Options and turn on USB Debugging / Network Debugging.",
                                    "Geliştirici Seçenekleri'ni açıp USB / Ağ Hata Ayıklamayı etkinleştirin."
                                )
                            )
                            .setPositiveButton(tr("Open Developer Options…", "Geliştirici Seçeneklerini Aç…"), { d, w ->
                                val dev = Intent(Settings.ACTION_APPLICATION_DEVELOPMENT_SETTINGS)
                                if (!Suggestions.start(this, dev)) {
                                    val about = Intent(Settings.ACTION_DEVICE_INFO_SETTINGS)
                                    if (!Suggestions.start(this, about)) {
                                        Suggestions.start(this, Intent(Settings.ACTION_SETTINGS))
                                    }
                                }
                            })
                            .setNegativeButton(tr("Cancel", "İptal"), null)
                            .show()
                    }
                })
            })
        }
    }

    private fun confirmCloseAdbPort() {
        dialog(tr("Close ADB (Disable Port 5555)", "ADB'yi Kapat (Port 5555'i Kapat)"))
            .setMessage(
                tr(
                    (
                        "This runs 'settings put global adb_enabled 0' over Local ADB and verifies that port 5555 is closed on your home network.\n\n" +
                            "If WRITE_SECURE_SETTINGS is already granted, tvOS Home will continue repairing Accessibility in-process without needing ADB!\n\n" +
                            "Tip: For maximum security, you can also open Developer Options and click 'Revoke USB debugging authorizations'."
                        ),
                    (
                        "Bu işlem Yerel ADB üzerinden 'settings put global adb_enabled 0' komutunu çalıştırır ve ev ağınızda port 5555'in kapandığını doğrular.\n\n" +
                            "WRITE_SECURE_SETTINGS izni zaten verilmişse tvOS Home, ADB'ye ihtiyaç duymadan Erişilebilirliği doğrudan uygulama içinden onarmaya devam eder!\n\n" +
                            "İpucu: Maksimum güvenlik için Geliştirici Seçenekleri'nden 'USB hata ayıklama yetkilerini geri al' seçeneğine de tıklayabilirsiniz."
                        )
                )
            )
            .setPositiveButton(tr("Close ADB Now", "ADB'yi Şimdi Kapat"), { d, w ->
                if (LocalAdb.getAdbMode(this) != LocalAdb.ADB_MODE_SECURE_CLOSE) {
                    LocalAdb.setAdbMode(this, LocalAdb.ADB_MODE_SECURE_CLOSE)
                }
                val progress = dialog(tr("Closing ADB…", "ADB Kapatılıyor…"))
                    .setMessage(
                        tr(
                            "Running settings put global adb_enabled 0 and verifying port 5555…",
                            "settings put global adb_enabled 0 çalıştırılıyor ve port 5555 kontrol ediliyor…"
                        )
                    )
                    .setCancelable(false)
                    .create()
                progress.show()
                LocalAdb.closeAdbPort(this, { success, msg ->
                    runOnUiThread({
                        if (isFinishing()) return@runOnUiThread
                        try {
                            progress.dismiss()
                        } catch (ignored: Throwable) {}

                        refreshAll()
                        showStatusMsg(msg)
                    })
                })
            })
            .setNeutralButton(tr("Developer Options…", "Geliştirici Seçenekleri…"), { d, w ->
                val dev = Intent(Settings.ACTION_APPLICATION_DEVELOPMENT_SETTINGS)
                if (!Suggestions.start(this, dev)) {
                    Suggestions.start(this, Intent(Settings.ACTION_SETTINGS))
                }
            })
            .setNegativeButton(tr("Cancel", "İptal"), null)
            .show()
    }

    private fun toggleKeepAliveWithWarning() {
        val currentlyOn = LocalAdb.isKeepAliveEnabled(this)
        if (currentlyOn) {
            LocalAdb.setKeepAliveEnabled(this, false)
            refreshAll()
            showStatusMsg(tr("Keep Alive disabled.", "Keep Alive devre dışı bırakıldı."))
            return
        }
        val hasSecure = LocalAdb.hasWriteSecureSettings(this)
        dialog(tr("Enable Keep Alive?", "Keep Alive Etkinleştirilsin mi?"))
            .setMessage(
                if (hasSecure)
                    tr(
                        ("Keep Alive monitors the Accessibility Service and automatically restores it if your TV turns it off.\n\n" + "✓ Because WRITE_SECURE_SETTINGS is granted on this TV, Keep Alive repairs Accessibility directly in-process without needing Network ADB (port 5555) to stay open."),
                        ("Keep Alive, Erişilebilirlik Servisini izler ve TV'niz kapatırsa otomatik olarak yeniden açar.\n\n" + "✓ Bu TV'de WRITE_SECURE_SETTINGS izni verildiği için Keep Alive, Ağ ADB'sinin (port 5555) açık kalmasına gerek duymadan Erişilebilirliği doğrudan uygulama içinden onarır.")
                    )
                else
                    tr(
                        (
                            "⚠️ Security Warning:\n\n" +
                                "Keep Alive monitors and restores permissions if your TV turns them off in the background.\n\n" +
                                "Without WRITE_SECURE_SETTINGS, Keep Alive requires Network Debugging (ADB on port 5555) to stay enabled on your home network. For better security, run Pair / Repair ADB in Secure Mode first so WRITE_SECURE_SETTINGS is granted and port 5555 can be closed.\n\n" +
                                "Enable Keep Alive anyway?"
                            ),
                        (
                            "⚠️ Güvenlik Uyarısı:\n\n" +
                                "Keep Alive, TV'niz arka planda izinleri kapatırsa otomatik olarak yeniden açar.\n\n" +
                                "WRITE_SECURE_SETTINGS izni olmadan Keep Alive'ın çalışması için Ağ Hata Ayıklamanın (port 5555) açık kalması gerekir. Daha yüksek güvenlik için önce Güvenli Mod'da ADB Eşleştir / Onar çalıştırarak WRITE_SECURE_SETTINGS iznini verin.\n\n" +
                                "Keep Alive yine de etkinleştirilsin mi?"
                            )
                    )
            )
            .setPositiveButton(tr("Enable Keep Alive", "Keep Alive'ı Etkinleştir"), { d, w ->
                LocalAdb.setKeepAliveEnabled(this, true)
                LocalAdb.checkAndRepairPermissionsIfNeeded(this, true)
                refreshAll()
                showStatusMsg(tr("Keep Alive enabled.", "Keep Alive etkinleştirildi."))
            })
            .setNegativeButton(tr("Cancel", "İptal"), null)
            .show()
    }

    private fun pairOrRepairAdb() = PermissionGuide.confirmGrant(this) { grantAfterConsent() }

    private fun grantAfterConsent() {
        val progress = dialog(tr("Pair / Repair ADB", "ADB Eşleştir / Onar"))
            .setMessage(PermissionGuide.prompt(this))
            .setCancelable(false)
            .create()
        progress.show()

        LocalAdb.grantAllPermissions(this, { success, msg ->
            runOnUiThread({
                if (isFinishing()) return@runOnUiThread
                try {
                    progress.dismiss()
                } catch (ignored: Exception) {}

                refreshAll()
                if (list != null) {
                    list!!.postDelayed(Runnable({ this.refreshAll() }), 350)
                    list!!.postDelayed(Runnable({ this.refreshAll() }), 900)
                }
                if (success) {
                    PermissionGuide.open(this)
                } else {
                    dialog(tr("ADB Debugging Needed", "ADB Hata Ayıklama Gerekli"))
                        .setMessage(
                            tr(
                                "Could not connect to local ADB on port 5555.\n\n1. Open Settings \u2192 System \u2192 About and click Build 7 times.\n2. Open Developer Options and turn on USB Debugging / Network Debugging.\n3. Return here and tap Pair / Repair again.",
                                "Port 5555 üzerinden yerel ADB'ye bağlanılamadı.\n\n1. Ayarlar \u2192 Sistem \u2192 Hakkında menüsünden Yapı Numarası'na 7 kez basın.\n2. Geliştirici Seçenekleri'nden USB / Ağ Hata Ayıklamayı açın.\n3. Buraya dönüp tekrar Eşleştir / Onar'a basın."
                            )
                        )
                        .setPositiveButton(tr("Open Developer Options…", "Geliştirici Seçeneklerini Aç…"), { d, w ->
                            val dev = Intent(Settings.ACTION_APPLICATION_DEVELOPMENT_SETTINGS)
                            if (!Suggestions.start(this, dev)) {
                                val about = Intent(Settings.ACTION_DEVICE_INFO_SETTINGS)
                                if (!Suggestions.start(this, about)) {
                                    Suggestions.start(this, Intent(Settings.ACTION_SETTINGS))
                                }
                            }
                        })
                        .setNegativeButton(tr("Cancel", "İptal"), null)
                        .show()
                }
            })
        })
    }

    private fun confirmRevokeAllPermissions() {
        dialog(tr("Remove / Revoke All Permissions", "Tüm İzinleri Kaldır / Geri Al"))
            .setMessage(
                tr(
                    "This will disable Keep Alive and remove Accessibility Service, Notification Access, Default Home Role, and tvOS Home permissions (both locally and via ADB).",
                    "Bu işlem Keep Alive'ı kapatır ve Erişilebilirlik Servisi, Bildirim Erişimi, Varsayılan Ana Ekran ve tüm başlatıcı izinlerini (hem yerel olarak hem ADB üzerinden) kaldırır."
                )
            )
            .setPositiveButton(tr("Revoke All Permissions", "Tüm İzinleri Kaldır"), { d, w ->
                val progress = dialog(tr("Revoking Permissions…", "İzinler Kaldırılıyor…"))
                    .setMessage(
                        tr(
                            "Revoking all permissions…",
                            "Tüm izinler kaldırılıyor…"
                        )
                    )
                    .setCancelable(false)
                    .create()
                progress.show()
                LocalAdb.revokeAllPermissions(this, { success, msg ->
                    runOnUiThread({
                        if (isFinishing()) return@runOnUiThread
                        try {
                            progress.dismiss()
                        } catch (ignored: Throwable) {}

                        refreshAll()
                        if (list != null) {
                            list!!.postDelayed(Runnable({ this.refreshAll() }), 350)
                            list!!.postDelayed(Runnable({ this.refreshAll() }), 900)
                        }
                        showStatusMsg(msg)
                    })
                })
            })
            .setNegativeButton(tr("Cancel", "İptal"), null)
            .show()
    }

    private fun promptManualDebloatWarning() {
        dialog(tr("⚠️ Manual Debloat Warning", "⚠️ Manuel Debloat Uyarısı"))
            .setMessage(
                tr(
                    (
                        "WARNING: Manual Debloat lists ALL system apps installed on your TV.\n\n" +
                            "• Only disable packages if you know exactly what you are doing.\n" +
                            "• Disabling core Android system services, TV input/tuner services, or Settings packages can break HDMI inputs, Wi-Fi, remote control, or cause a bootloop.\n\n" +
                            "Proceed at your own risk?"
                        ),
                    (
                        "UYARI: Manuel Debloat, TV'nizde yüklü olan TÜM sistem uygulamalarını listeler.\n\n" +
                            "• Yalnızca ne yaptığınızı tam olarak biliyorsanız paketleri devre dışı bırakın.\n" +
                            "• Temel Android sistem servislerini, TV giriş/tuner servislerini veya Ayarlar paketlerini devre dışı bırakmak HDMI girişlerini, Wi-Fi'yi, kumandayı bozabilir veya cihazın açılmamasına neden olabilir.\n\n" +
                            "Sorumluluk size ait olmak üzere devam edilsin mi?"
                        )
                )
            )
            .setPositiveButton(tr("I Understand — Open Manual Debloat", "Anladım — Manuel Debloat'u Aç"), { d, w ->
                cytManualItems = null
                cytManualFilterQuery = ""
                openSubMenu("cyt_manual")
            })
            .setNegativeButton(tr("Cancel", "İptal"), null)
            .show()
    }

    // ================================================================ Native Right-Side Sub-Menus

    private fun backSubMenuRow() {
        row("←  " + tr("Back", "Geri"), { "" }, Runnable({ this.closeSubMenu() }))
    }

    private fun renderSubMenu(subId: String?) {
        if (subId == null) return
        if ("app_search" == subId) {
            subMenuSearch()
        } else if ("tv_inputs" == subId) {
            subMenuTvInputs()
        } else if ("playstation" == subId) {
            pageInputs()
        } else if (subId.startsWith(PORT_PAGE)) {
            subMenuInput(subId.removePrefix(PORT_PAGE))
        } else if (AIRPLAY_VIDEO == subId) {
            subMenuAirPlayVideo()
        } else if ("dock_size" == subId) {
            subMenuDockSize()
        } else if ("dock_scale" == subId) {
            subMenuDockScale()
        } else if ("ambient_themes" == subId) {
            subMenuAmbientThemes()
        } else if ("lock_screen_settings" == subId) {
            subMenuLockScreenSettings()
        } else if ("weather_source" == subId) {
            subMenuWeatherSource()
        } else if ("top_shelf" == subId) {
            subMenuTopShelf()
        } else if (subId.startsWith("profile_actions:")) {
            subMenuProfileActions(subId.substring("profile_actions:".length))
        } else if (subId.startsWith("cp_app:")) {
            subMenuControlPanelApps(subId.substring("cp_app:".length))
        } else if (subId.startsWith("cp_act:")) {
            val start = "cp_act:".length
            val colon = subId.indexOf(':', start)
            if (colon > start) {
                subMenuControlPanelActivities(subId.substring(start, colon), subId.substring(colon + 1))
            }
        } else if (subId.startsWith("bm_key:")) {
            try {
                val code = Integer.parseInt(subId.substring("bm_key:".length))
                subMenuButtonKey(code)
            } catch (ignored: NumberFormatException) {
                closeSubMenu()
            }
        } else if (subId.startsWith("bm_tap:")) {
            val rest = subId.substring("bm_tap:".length)
            val colon = rest.indexOf(':')
            if (colon > 0) {
                try {
                    val code = Integer.parseInt(rest.substring(0, colon))
                    val tap = Integer.parseInt(rest.substring(colon + 1))
                    subMenuButtonTapTarget(code, tap)
                } catch (ignored: NumberFormatException) {
                    closeSubMenu()
                }
            }
        } else if ("default_home" == subId) {
            subMenuDefaultHome()
        } else if ("check_permissions" == subId) {
            subMenuCheckPermissions()
        } else if ("cyt_models" == subId) {
            subMenuCytModels()
        } else if ("cyt_models_all" == subId) {
            subMenuCytAllModels()
        } else if ("cyt_models_scan" == subId) {
            subMenuCytScannedModels()
        } else if ("cyt_debloat" == subId) {
            subMenuCytDebloat()
        } else if ("cyt_home_apps" == subId) {
            subMenuCytSystemHomeApps()
        } else if ("cyt_manual" == subId) {
            subMenuCytManualDebloat()
        } else if ("cyt_saved" == subId) {
            subMenuCytSavedDisabled()
        } else if ("cyt_restore" == subId) {
            subMenuCytRestore()
        }
    }

    private fun pageInputs() {
        mainHeadView.text = tr("Inputs", "Girişler")
        val ports = Inputs.list(this).filter(InputTile::eligible)
        if (ports.isEmpty()) {
            infoNote(tr("No external inputs.", "Harici giriş yok."))
        }
        val prefs = Inputs.prefs(this)
        val icons = CustomMedia.Icons(this)
        val hidden = Profiles.homePrefs(this).getStringSet(MainActivity.PREF_HIDDEN, emptySet()).orEmpty()
        for (port in ports) {
            val tile = InputTile.read(prefs, port)
            val name = when {
                tile == null -> tr("Hidden", "Gizli")
                tile.key in hidden -> tr("Hidden", "Gizli") + " · " + tile.label(this)
                else -> tile.label(this)
            }
            // The preset supplies the right-hand label, even if the TV names the
            // device in another language. Keep the system name in the port editor.
            val title = if (tile == null) Inputs.portTitle(port) else Inputs.connectorLabel(port) ?: port.label
            val item = row(title, { "$name ›" }, { openSubMenu(PORT_PAGE + port.id) })
            previewOnFocus(item, tile, icons)
        }
        section("AirPlay")
        val receiver = row(tr("Show on Home Screen", "Ana ekranda göster"), {
            if (InputTile.showAirPlay(this)) tr("On", "Açık") else tr("Off", "Kapalı")
        }, { InputTile.setAirPlay(this, !InputTile.showAirPlay(this)) })
        previewOnFocus(receiver, null, icons, airPlay = true)
        if (NativeCore.READY) {
            val video = row(tr("Video mode", "Video modu"), {
                AirPlayMode.label(this, AirPlayMode.read(this)) + " ›"
            }, { openSubMenu(AIRPLAY_VIDEO) })
            previewOnFocus(video, null, icons, airPlay = true)
        }
        infoNote(tr("Show the AirPlay tile on Home. AirPlay is always available in Control Center.",
            "AirPlay kutucuğunu ana ekranda gösterin. AirPlay her zaman Denetim Merkezi’nde kullanılabilir."))
    }

    private fun subMenuAirPlayVideo() {
        mainHeadView.text = "AirPlay · " + tr("Video mode", "Video modu")
        val current = AirPlayMode.read(this)
        val icons = CustomMedia.Icons(this)
        for (mode in AirPlayInput.INTERACTIVE..AirPlayInput.SMOOTH) {
            val hint = when (mode) {
                AirPlayInput.INTERACTIVE -> tr("Faster response when typing or moving the pointer.",
                    "Yazarken veya imleci hareket ettirirken daha hızlı tepki verir.")
                AirPlayInput.SMOOTH -> tr("Buffers a few frames for smoother playback.",
                    "Daha akıcı oynatma için birkaç kareyi arabelleğe alır.")
                else -> tr("Adjusts buffering as the connection changes.",
                    "Bağlantıya göre arabelleği otomatik ayarlar.")
            }
            val item = choiceRow(AirPlayMode.label(this, mode), hint, current == mode) {
                if (mode == current || AirPlayMode.save(this, mode)) closeSubMenu()
                else showStatusMsg(tr("Could not save video mode", "Video modu kaydedilemedi"))
            }
            previewOnFocus(item, null, icons, airPlay = true)
        }
    }

    private fun subMenuInput(id: String) {
        val port = Inputs.list(this).firstOrNull { it.id == id && InputTile.eligible(it) }
        if (port == null) {
            infoNote(tr("No external inputs.", "Harici giriş yok."))
            backSubMenuRow()
            return
        }
        mainHeadView.text = Inputs.connectorLabel(port) ?: port.label
        val prefs = Inputs.prefs(this)
        val active = InputTile.read(prefs, port)
        val base = active ?: InputTile.read(prefs, port, includeDisabled = true) ?: return
        val icons = CustomMedia.Icons(this)
        val home = Profiles.homePrefs(this)
        val shown = active != null &&
            active.key !in home.getStringSet(MainActivity.PREF_HIDDEN, emptySet()).orEmpty() &&
            active.key !in home.getStringSet(MainActivity.PREF_OTHER, emptySet()).orEmpty()
        val visibility = row(tr("Show in Dock", "Dock’ta göster"), {
            if (shown) tr("On", "Açık") else tr("Off", "Kapalı")
        }, {
            base.setShown(this, !shown)
            rebuildMainRows()
        })
        previewOnFocus(visibility, base, icons)
        val inputName = tr("Input name", "Giriş adı")
        val connector = Inputs.connectorLabel(port) ?: port.label.orEmpty()
        val renamePort = row(inputName, { (port.customLabel ?: connector) + " ›" }, {
            if (!LocalAdb.hasWriteSecureSettings(this)) {
                showStatusMsg(tr("Enable secure settings access in Permissions to rename TV inputs.",
                    "Giriş adını değiştirmek için İzinler bölümünden güvenli ayarlara erişim verin."))
            } else {
                editInputName("$inputName · $connector", port.customLabel.orEmpty(), connector) { value ->
                    val saved = InputLabels.save(this, port, value)
                    rebuildMainRows()
                    if (!saved) showStatusMsg(tr("Couldn't save the input name on this TV.",
                        "Giriş adı bu TV'ye kaydedilemedi."))
                }
            }
        })
        previewOnFocus(renamePort, base, icons)
        // Keep editing actions within reach even when the preset is last in the list.
        if (active != null) {
            val rename = row(tr("Tile name", "Kutucuk adı"), { active.label(this) + " ›" }, { renameInput(active) })
            previewOnFocus(rename, active, icons)
        }
        val edit = row(tr("Custom icon", "Özel simge"), { "›" }, {
            CustomMedia.editIcon(this, base.editKey, null, base.label(this), base.preset.middle or Color.BLACK) {
                if (active != null || CustomMedia.hasCustomAppIcon(this, base.editKey, null)) base.select(this)
                rebuildMainRows()
            }
        })
        previewOnFocus(edit, base, icons)
        for (preset in InputPreset.options) {
            when (preset) {
                InputPreset.PLAYSTATION -> section(tr("Game consoles", "Oyun konsolları"))
                InputPreset.STATION -> section(tr("Media players", "Medya oynatıcıları"))
                InputPreset.WINK -> section(tr("TV services", "TV hizmetleri"))
                InputPreset.PC -> section(tr("Other devices", "Diğer cihazlar"))
                else -> Unit
            }
            val selected = active?.preset == preset
            val tile = if (preset == base.preset) base else base.withPreset(preset)
            val title = if (preset == InputPreset.PORT) tr("Use TV label", "TV adını kullan") else preset.label(this, port)
            val detail = if (preset == InputPreset.PORT) port.label else null
            val option = choiceRow(title, detail, selected, {
                tile.select(this)
                closeSubMenu()
            })
            val thumb = ImageView(this).apply {
                scaleType = ImageView.ScaleType.FIT_CENTER
                outlineProvider = CARD_OUTLINE
                clipToOutline = true
                setImageDrawable(if (selected) InputArtwork.preview(this@SettingsActivity, tile, icons)
                                 else InputArtwork(this@SettingsActivity, preset))
            }
            option.addView(thumb, 0, LinearLayout.LayoutParams(u(40f), u(24f)).apply { rightMargin = u(11f) })
            previewOnFocus(option, tile, icons)
        }
    }

    private fun previewOnFocus(row: View, tile: InputTile?, icons: CustomMedia.Icons, airPlay: Boolean = false) {
        val style = row.onFocusChangeListener
        row.setOnFocusChangeListener { view, focused ->
            style?.onFocusChange(view, focused)
            if (!focused || rebuilding) return@setOnFocusChangeListener
            if (tile != null && artwork.tag === tile) return@setOnFocusChangeListener
            artwork.tag = tile
            val showTile = tile != null || airPlay
            artwork.background = if (showTile) null else standardArtwork
            artwork.clipToOutline = showTile
            if (!showTile) {
                artwork.scaleType = ImageView.ScaleType.CENTER
                styleArtwork(artwork, "hdmi", layoutUnit)
            } else {
                artwork.scaleType = ImageView.ScaleType.FIT_CENTER
                artwork.outlineProvider = CARD_OUTLINE
                artwork.setImageDrawable(if (airPlay) InputArtwork.airPlay(this) else InputArtwork.preview(this, tile!!, icons))
            }
        }
    }

    private fun renameInput(tile: InputTile) {
        val fallback = tile.preset.label(this, tile.port)
        editInputName(tr("Tile name", "Kutucuk adı"), tile.label(this), fallback) { value ->
            MainActivity.setCustomAppName(this, tile.editKey, null, value.trim().takeUnless { it == fallback })
            tile.select(this)
            rebuildMainRows()
        }
    }

    private fun editInputName(title: String, current: String, fallback: String, save: (String) -> Unit) {
        val name = android.widget.EditText(this).apply {
            setSingleLine(true)
            // Preserve an existing long name supplied by another TV settings app.
            filters = arrayOf(android.text.InputFilter.LengthFilter(maxOf(32, current.length)))
            setText(current)
            hint = fallback
        }
        val box = FrameLayout(this)
        box.setPadding(u(14f), u(7f), u(14f), 0)
        box.addView(name)
        val dlg = dialog(title).setView(box)
            .setPositiveButton(tr("Save", "Kaydet")) { _, _ -> save(name.text.toString()) }
            .setNeutralButton(tr("Reset", "Sıfırla")) { _, _ -> save("") }
            .setNegativeButton(tr("Cancel", "İptal"), null).show()
        Ui.setupDialogEditText(name, dlg)
        name.requestFocus()
        name.selectAll()
    }

    private fun subMenuTvInputs() {
        mainHeadView.setText(tr("Input", "Giriş"))
        backSubMenuRow()
        val found = Inputs.external(this)
        if (found.isEmpty()) {
            infoNote(tr("No external inputs.", "Harici giriş yok."))
            return
        }
        for (`in` in found) {
            val chosen = `in`
            row(chosen.label, { "" }, { Inputs.open(this, chosen) })
        }
    }

    private fun dockCountLabel(count: Int): String {
        if (I18n.LANG_RU == I18n.getLang(this)) {
            return count.toString() + (if (count < 5) " значка" else " значков")
        }
        return count.toString() + " " + tr("icons", "simge")
    }

    private fun dockSizeLabel(): String {
        val count = Scenes.getDockColumns(this)
        return if (count == 0) Scenes.getDockScalePercent(this).toString() + "%" else dockCountLabel(count)
    }

    private fun subMenuDockSize() {
        mainHeadView.setText(tr("Dock size", "Dock boyutu"))
        val current = Scenes.getDockColumns(this)
        for (n in TvGrid.MIN_DOCK_COLUMNS..TvGrid.MAX_DOCK_COLUMNS) {
            val count = n
            var label = dockCountLabel(count)
            if (count == TvGrid.HOME_COLUMNS) label += "  ·  " + tr("Default", "Varsayılan")
            choiceRow(label, null, current == count, {
                Scenes.setDockColumns(this, count)
                closeSubMenu()
            })
        }
        row(
            tr("Manual scale", "Manuel ölçek"),
            { if (current == 0) dockSizeLabel() + "  ›" else "›" },
            { openSubMenu("dock_scale") }
        )
    }

    private fun subMenuDockScale() {
        mainHeadView.setText(tr("Manual scale", "Manuel ölçek"))
        val current = if (Scenes.getDockColumns(this) == 0) Scenes.getDockScalePercent(this) else 0
        val width = Ui.screen(this).x
        var step = 50
        while (step <= 150) {
            val pct = step
            val count = TvGrid.apps(width, layoutUnit, pct / 100f)!!.columns
            choiceRow(pct.toString() + "%  ·  " + dockCountLabel(count), null, current == pct, {
                Scenes.setDockScalePercent(this, pct)
                closeSubMenu()
            })
            step += 10
        }
    }

    private fun subMenuAmbientThemes() {
        mainHeadView.setText(tr("Ambient colour themes", "Ortam renk temaları"))
        backSubMenuRow()
        section(tr("AMBIENT THEMES", "ORTAM TEMALARI"))
        val cur = Profiles.homePrefs(this).getString("wallpaper", "photo:tessellated-pavement.jpg")
        for (i in MainActivity.WALL_KEYS.indices) {
            val key = MainActivity.WALL_KEYS[i]
            val name = MainActivity.wallName(this, i)
            choiceRow(name, null, key == cur, {
                Profiles.homePrefs(this).edit().putString("wallpaper", key).apply()
                rebuildMainRows()
            })
        }
    }

    private fun subMenuWeatherSource() {
        mainHeadView.setText(tr("Weather source", "Hava durumu kaynağı"))
        backSubMenuRow()
        section(tr("FORECAST PROVIDER", "HAVA TAHMİNİ SAĞLAYICISI"))
        val cur = Weather.source(this)
        val keys = Weather.SOURCES
        val names = arrayOf<String>("Open-Meteo", "MET Norway (Yr)", "wttr.in  (3 days)")
        for (i in keys.indices) {
            val k = keys[i]
            val n = names[i]
            choiceRow(n, null, k == cur, {
                Weather.prefs(this).edit().putString(Weather.K_SOURCE, k).apply()
                Weather.changed(this)
                rebuildMainRows()
            })
        }
    }

    private fun subMenuSearch() {
        mainHeadView.text = tr("Search in apps", "Uygulamalarda ara")
        backSubMenuRow()
        val apps = LaunchCatalog.targets(this).associate { it.pkg to it.label }
        val sources = AppCatalogs.discover(this, apps)
        val catalogs = sources.filter { it.info != null }
        section(tr("POSTERS IN SEARCH", "ARAMADA AFİŞLER"))
        for (source in catalogs) {
            val pkg = source.pkg
            row(source.label, {
                if (pkg in AppCatalogs.enabled(this)) tr("On", "Açık") else tr("Off", "Kapalı")
            }, {
                AppCatalogs.setEnabled(this, pkg, pkg !in AppCatalogs.enabled(this))
            })
        }
        if (catalogs.isEmpty()) infoNote(tr("No apps share their catalogues.", "Katalog paylaşan uygulama yok."))
        else infoNote(tr("Selected apps receive the final voice query or typed text after a pause. Other apps only receive it when you select their button.",
            "Seçilen uygulamalar son sesli sorguyu veya durakladığınızda yazılan metni alır. Diğerleri yalnızca düğmelerine bastığınızda alır."))
        val manual = sources.filter { it.info == null }
        if (manual.isNotEmpty()) {
            section(tr("SEARCH BUTTON ONLY", "YALNIZCA ARAMA DÜĞMESİ"))
            infoNote(manual.joinToString("  ·  ") { it.label })
        }
        section(tr("OTHER CATALOGUES", "DİĞER KATALOGLAR"))
        row(tr("Posters from JustWatch", "JustWatch afişleri"),
            { if (AppCatalogs.fallback(this)) tr("On", "Açık") else tr("Off", "Kapalı") },
            { AppCatalogs.toggleFallback(this) })
        infoNote(tr("If your apps return no artwork, JustWatch receives the query. Select a poster to search in an installed app.",
            "Uygulamalar afiş döndürmezse sorgu JustWatch'a gönderilir. Yüklü bir uygulamada aramak için afişi seçin."))
        row(tr("All JustWatch services", "Tüm JustWatch hizmetleri"),
            { if (AppCatalogs.legacy(this)) tr("On", "Açık") else tr("Off", "Kapalı") },
            { AppCatalogs.toggleLegacy(this) })
        infoNote(tr("Includes services you haven't installed. Also searches Cinemeta if Stremio or Nuvio is installed.",
            "Yüklü olmayan hizmetler dahildir. Stremio veya Nuvio yüklüyse Cinemeta da aranır."))
        row(tr("Clear recent searches", "Son aramaları temizle"), { "" }, {
            Search.clearRecent(this)
            showStatusMsg(tr("Recent searches cleared", "Son aramalar temizlendi"))
        })
    }

    private fun subMenuTopShelf() {
        mainHeadView.setText(tr("Classic Top Shelf", "Klasik Üst Raf"))
        backSubMenuRow()
        section(tr("TOP SHELF CONTENT", "ÜST RAF İÇERİĞİ"))
        val cur = Suggestions.shelf(this)
        val opts = arrayOf<Array<String>>(arrayOf<String>(Suggestions.SHELF_BOTH, tr("Recommendations & News", "Öneriler ve Haberler")), arrayOf<String>(Suggestions.SHELF_RECS, tr("Recommendations", "Öneriler")), arrayOf<String>(Suggestions.SHELF_NEWS, tr("News", "Haberler")), arrayOf<String>(Suggestions.SHELF_NONE, tr("Off", "Kapalı")))
        for (pair in opts) {
            val k = pair[0]
            val n = pair[1]
            choiceRow(n, null, k == cur, {
                Suggestions.setShelf(this, k)
                rebuildMainRows()
            })
        }
    }

    private fun subMenuProfileActions(profileId: String) {
        var found: Profiles.Profile? = null
        var idx = 0
        val all = Profiles.list(this)
        for (i in all.indices) {
            if (all.get(i).id == profileId) {
                found = all.get(i)
                idx = i
                break
            }
        }
        if (found == null) {
            closeSubMenu()
            return
        }
        val p = found
        val rowIdx = idx
        val dispName = I18n.profileName(this, p.name)
        mainHeadView.setText(dispName)
        backSubMenuRow()
        section(dispName)
        row(
            tr("Switch to " + dispName, dispName + " profiline geç"),
            { if (Profiles.selection(this).id == p.id) tr("Active", "Etkin") else "›" },
            {
                Profiles.setCurrent(this, p.id)
                closeSubMenu()
            }
        )
        row(
            tr("Rename…", "Yeniden adlandır…"),
            { "›" },
            { promptRenamePerson(p, rowIdx) }
        )
        if (all.size > 1) {
            row(
                tr("Remove person", "Kişiyi kaldır"),
                { "" },
                {
                    Profiles.delete(this, p.id)
                    closeSubMenu()
                }
            )
        }
    }

    private fun controlPanelActionTitle(actionKey: String): String {
        if (ControlPanelOverlay.ACTION_WIFI == actionKey) return tr("Wi-Fi", "Wi-Fi")
        if (ControlPanelOverlay.ACTION_BLUETOOTH == actionKey) return tr("Bluetooth", "Bluetooth")
        if (ControlPanelOverlay.ACTION_SOUND == actionKey) return tr("Sound", "Ses")
        if (ControlPanelOverlay.ACTION_INPUTS == actionKey) return tr("Inputs", "Girişler")
        if (ControlPanelOverlay.ACTION_AMBIENT == actionKey) return tr("Ambient Mode", "Ortam Modu")
        return actionKey
    }

    private fun subMenuControlPanelApps(actionKey: String) {
        val actionTitle = controlPanelActionTitle(actionKey)
        mainHeadView.setText(actionTitle + " — " + tr("Choose Action", "Eylem Seçin"))
        backSubMenuRow()
        section(tr("TARGET ACTION / APPLICATION", "HEDEF EYLEM / UYGULAMA"))

        val curPkg = ControlPanelOverlay.getCustomPkg(this, actionKey)
        val isAmbient = ControlPanelOverlay.ACTION_AMBIENT == actionKey
        val isLockMode = isAmbient && ControlPanelOverlay.isAmbientLockScreenMode(this)

        choiceRow(
            (
                "↺  " + (
                    if (isAmbient)
                        tr("Default (Ambient Mode)", "Varsayılan (Ortam Modu)")
                    else
                        tr("Default (Automatic)", "Varsayılan (Otomatik)")
                    )
                ),
            if (isAmbient)
                tr(
                    "Open TV Ambient Mode / Screensaver (or built-in fallback)",
                    "TV Ortam Modunu / Ekran Koruyucuyu aç (veya yerleşik görünüm)"
                )
            else
                tr("Use built-in Android TV shortcut", "Yerleşik Android TV kısayolunu kullan"),
            curPkg!!.isEmpty() && !isLockMode,
            {
                ControlPanelOverlay.clearCustomAction(this, actionKey)
                closeSubMenu()
                showStatusMsg(actionTitle + ": " + tr("Default (Automatic)", "Varsayılan (Otomatik)"))
            }
        )

        if (isAmbient) {
            choiceRow(
                "🔒  " + tr("Lock Screen", "Kilit Ekranı"),
                tr(
                    "Show Clock, Date & Greeting over your chosen wallpaper (press any key to return)",
                    "Seçilen duvar kağıdı üzerinde Saat, Tarih ve Karşılama göster (dönmek için herhangi bir tuşa basın)"
                ),
                isLockMode,
                {
                    ControlPanelOverlay.setAmbientLockScreenMode(this, true)
                    closeSubMenu()
                    showStatusMsg(actionTitle + ": " + tr("Lock Screen", "Kilit Ekranı"))
                }
            )
        }

        val pm = getPackageManager()
        var rawPkgs: List<PackageInfo>
        try {
            rawPkgs = pm.getInstalledPackages(PackageManager.GET_ACTIVITIES)
        } catch (t: Throwable) {
            rawPkgs = emptyList<PackageInfo>()
        }

        val entries = ArrayList<Array<String>>()
        for (pi in rawPkgs) {
            if (pi == null || pi.packageName == null) continue
            var count = if ((pi.activities != null)) pi.activities.size else 0
            if (count == 0) {
                val q = Intent().setPackage(pi.packageName)
                val ris = pm.queryIntentActivities(q, 0)
                count = if ((ris != null)) ris.size else 0
            }
            if (count == 0) continue
            var label = pi.packageName
            if (pi.applicationInfo != null) {
                val cs = pi.applicationInfo.loadLabel(pm)
                if (cs != null && cs.length > 0) label = cs.toString().trim({ it <= ' ' })
            }
            entries.add(arrayOf<String>(pi.packageName, label))
        }
        Collections.sort<Array<String>>(entries, { a, b ->
            val cmp = a[1].compareTo(b[1], ignoreCase = true)
            if (cmp != 0) cmp else a[0].compareTo(b[0], ignoreCase = true)
        })

        for (entry in entries) {
            val pkg = entry[0]
            val label = entry[1]
            choiceRow(label, pkg, pkg == curPkg, { openSubMenu("cp_act:" + actionKey + ":" + pkg) })
        }
    }

    private fun subMenuControlPanelActivities(actionKey: String, pkg: String) {
        val actionTitle = controlPanelActionTitle(actionKey)
        val appLabel = CleanYourTv.resolvePackageLabel(this, pkg)
        mainHeadView.setText(appLabel + " — " + tr("Choose Activity", "Etkinlik Seçin"))
        backSubMenuRow()
        section(tr("ACTIVITIES IN ", "ETKİNLİKLER: ") + appLabel)

        val pm = getPackageManager()
        val actList = ArrayList<ActivityInfo>()
        val seenNames = HashSet<String>()
        try {
            val pi = pm.getPackageInfo(pkg, PackageManager.GET_ACTIVITIES)
            if (pi != null && pi.activities != null) {
                for (ai in pi.activities) {
                    if (ai != null && ai.name != null && seenNames.add(ai.name)) actList.add(ai)
                }
            }
        } catch (ignored: Throwable) {}

        try {
            val q = Intent().setPackage(pkg)
            val ris = pm.queryIntentActivities(q, 0)
            if (ris != null) {
                for (ri in ris) {
                    if (ri.activityInfo != null && ri.activityInfo.name != null && seenNames.add(ri.activityInfo.name)) {
                        actList.add(ri.activityInfo)
                    }
                }
            }
        } catch (ignored: Throwable) {}

        val curPkg = ControlPanelOverlay.getCustomPkg(this, actionKey)
        val curCls = ControlPanelOverlay.getCustomCls(this, actionKey)

        choiceRow(
            "★  " + tr("Default App Launch (Main Activity)", "Uygulamayı Normal Başlat (Ana Etkinlik)"),
            pkg,
            pkg == curPkg && curCls!!.isEmpty(),
            {
                ControlPanelOverlay.setCustomAction(this, actionKey, pkg, "", appLabel)
                if (ControlPanelOverlay.ACTION_INPUTS == actionKey) {
                    Inputs.prefs(this).edit().putBoolean(Inputs.K_CARD, true).apply()
                }
                closeSubMenu()
                closeSubMenu()
                showStatusMsg(actionTitle + " → " + appLabel)
            }
        )

        for (ai in actList) {
            val fullCls = ai.name
            val shortCls = if (fullCls.startsWith(pkg + ".")) fullCls.substring(pkg.length) else fullCls
            val actCs = ai.loadLabel(pm)
            val actTitle = if ((actCs != null && actCs.length > 0)) actCs.toString().trim({ it <= ' ' }) else ""
            val title = if ((!actTitle.isEmpty() && !actTitle.equals(appLabel, ignoreCase = true) && actTitle != fullCls))
                actTitle
            else
                shortCls
            val summary = appLabel + " · " + shortCls
            choiceRow(title, fullCls, pkg == curPkg && fullCls == curCls, {
                ControlPanelOverlay.setCustomAction(this, actionKey, pkg, fullCls, summary)
                if (ControlPanelOverlay.ACTION_INPUTS == actionKey) {
                    Inputs.prefs(this).edit().putBoolean(Inputs.K_CARD, true).apply()
                }
                closeSubMenu()
                closeSubMenu()
                showStatusMsg(actionTitle + " → " + summary)
            })
        }
    }

    private fun subMenuButtonKey(keyCode: Int) {
        val keyName = ButtonMapper.keyLabel(this, keyCode)
        mainHeadView.setText(keyName)
        backSubMenuRow()
        section(keyName + " — " + tr("TAP ACTIONS", "BASIŞ EYLEMLERİ"))

        for (tap in ButtonMapper.TAP_SINGLE..ButtonMapper.TAP_TRIPLE) {
            val t = tap
            row(
                ButtonMapper.tapTypeLabel(this, t),
                {
                    val target = ButtonMapper.getTarget(this, keyCode, t)
                    if (keyCode == KeyEvent.KEYCODE_BACK && t == ButtonMapper.TAP_SINGLE && target.isNullOrEmpty())
                        ButtonMapper.normalBackLabel(this)
                    else if (keyCode == KeyEvent.KEYCODE_ASSIST && t == ButtonMapper.TAP_SINGLE && !ButtonMapper.hasAnyMapping(this, keyCode))
                        ButtonMapper.systemButtonLabel(this)
                    else ButtonMapper.targetLabel(this, target)!!
                },
                { openSubMenu("bm_tap:" + keyCode + ":" + t) }
            )
        }
        if (keyCode == KeyEvent.KEYCODE_ASSIST) {
            if (ButtonMapper.hasAnyMapping(this, keyCode)) {
                val legacy = TvAssist.supported(this)
                row(if (legacy) tr("Replace Google Assistant", "Google Asistan'ın yerine kullan") else
                    tr("System button handler", "Sistem tuşu işleyicisi"),
                    { if (AssistButtonActivity.enabled(this)) tr("On", "Açık") else tr("Off", "Kapalı") },
                    {
                        if (legacy && PowerService.instance == null && !TvAssist.active(this))
                            showStatusMsg(tr("Enable the button service first.", "Önce tuş hizmetini etkinleştirin."))
                        else if (!AssistButtonActivity.setEnabled(this, !AssistButtonActivity.enabled(this)))
                            showStatusMsg(tr("Android did not apply the change.", "Android değişikliği uygulamadı."))
                        refreshAll()
                    })
                if (legacy) infoNote(tr("Closes the Google panel before running your action. It may appear briefly.",
                    "İşlemden önce Google panelini kapatır. Panel kısa süre görünebilir."))
                else infoNote(tr("If Android opens Google, enable this and choose tvOS Home when prompted.",
                    "Android Google'ı açıyorsa bunu etkinleştirin ve sorulduğunda başlatıcıyı seçin."))
            } else infoNote(tr(
                "Choose tvOS Home voice search for one tap. Remove the mapping to restore the system button.",
                "Tek basış için başlatıcıda sesli aramayı seçin. Eski işlev için eşlemeyi kaldırın."
            ))
        }
        if (keyCode == KeyEvent.KEYCODE_BACK) infoNote(tr(
            "Hold for Search on Home or to go back in apps. Back always exits tvOS Home menus.",
            "Ana ekranda arama, uygulamalarda geri dönüş için basılı tutun. Başlatıcı menülerinde Geri her zaman normal çalışır."
        ))

        if (ButtonMapper.hasAnyMapping(this, keyCode)) {
            section(tr("REMOVE", "KALDIR"))
            row(
                "🗑  " + tr("Remove button remap", "Düğme eşlemesini kaldır"),
                { "" },
                {
                    ButtonMapper.removeMapping(this, keyCode)
                    closeSubMenu()
                    showStatusMsg(tr("Removed remap for " + keyName + ".", keyName + " eşlemesi kaldırıldı."))
                }
            )
        }
    }

    private fun subMenuButtonTapTarget(keyCode: Int, tapCount: Int) {
        val keyName = ButtonMapper.keyLabel(this, keyCode)
        val tapName = ButtonMapper.tapTypeLabel(this, tapCount)
        val current = ButtonMapper.getTarget(this, keyCode, tapCount)
        mainHeadView.setText(keyName + " · " + tapName)
        backSubMenuRow()

        section(tr("BUILT-IN ACTIONS", "YERLEŞİK EYLEMLER"))
        choiceRow(
            if (keyCode == KeyEvent.KEYCODE_BACK && tapCount == ButtonMapper.TAP_SINGLE)
                ButtonMapper.normalBackLabel(this)
            else "🚫  " + tr("None (No action)", "Yok (Eylem yok)"),
            null,
            current!!.isEmpty(),
            {
                ButtonMapper.setTarget(this, keyCode, tapCount, "")
                closeSubMenu()
            }
        )
        choiceRow(
            ButtonMapper.targetLabel(this, ButtonMapper.TARGET_VOICE_SEARCH)!!,
            tr("Open Search and start dictation", "Aramayı aç ve sesle yazmaya başla"),
            ButtonMapper.TARGET_VOICE_SEARCH == current,
            {
                ButtonMapper.setTarget(this, keyCode, tapCount, ButtonMapper.TARGET_VOICE_SEARCH)
                closeSubMenu()
            }
        )
        choiceRow(
            "🎛  " + tr("Control Panel (Overlay)", "Denetim Paneli (Ekran Üstü)"),
            null,
            ButtonMapper.TARGET_CONTROL_PANEL == current,
            {
                ButtonMapper.setTarget(this, keyCode, tapCount, ButtonMapper.TARGET_CONTROL_PANEL)
                closeSubMenu()
            }
        )
        choiceRow(
            "🗂  " + tr("Recent Apps Switcher (Overlay)", "Son Uygulamalar Değiştiricisi (Ekran Üstü)"),
            null,
            ButtonMapper.TARGET_RECENT_APPS == current,
            {
                ButtonMapper.setTarget(this, keyCode, tapCount, ButtonMapper.TARGET_RECENT_APPS)
                closeSubMenu()
            }
        )
        choiceRow(
            "⇄  " + ButtonMapper.targetLabel(this, ButtonMapper.TARGET_PREVIOUS),
            tr("Switch between the last two apps", "Son iki uygulama arasında geçiş yap"),
            ButtonMapper.TARGET_PREVIOUS == current,
            {
                ButtonMapper.setTarget(this, keyCode, tapCount, ButtonMapper.TARGET_PREVIOUS)
                closeSubMenu()
            }
        )
        choiceRow(
            "🌙  " + tr("Ambient Mode / StandBy", "Ortam Modu / StandBy"),
            null,
            ButtonMapper.TARGET_AMBIENT == current,
            {
                ButtonMapper.setTarget(this, keyCode, tapCount, ButtonMapper.TARGET_AMBIENT)
                closeSubMenu()
            }
        )
        choiceRow(
            "🔒  " + tr("Lock Screen", "Kilit Ekranı"),
            null,
            ButtonMapper.TARGET_LOCK_SCREEN == current,
            {
                ButtonMapper.setTarget(this, keyCode, tapCount, ButtonMapper.TARGET_LOCK_SCREEN)
                closeSubMenu()
            }
        )
        choiceRow(
            "⏻  " + tr("Power Off (Screen Off)", "Kapat (Ekranı Kapat)"),
            null,
            ButtonMapper.TARGET_POWER_OFF == current,
            {
                ButtonMapper.setTarget(this, keyCode, tapCount, ButtonMapper.TARGET_POWER_OFF)
                closeSubMenu()
            }
        )
        choiceRow(
            "⌨  " + tr("Send Key Code (Remote / Media / System)…", "Tuş Kodu Gönder (Kumanda / Medya / Sistem)…"),
            if (current.startsWith(ButtonMapper.TARGET_KEYCODE_PREFIX)) ButtonMapper.targetLabel(this, current) else tr("Send any Android KeyEvent keycode without 3rd-party apps", "Üçüncü parti uygulamaya gerek kalmadan istediğiniz tuş kodunu gönderin"),
            current.startsWith(ButtonMapper.TARGET_KEYCODE_PREFIX),
            { ButtonMapper.showSendKeyCodePickerDialog(this, keyCode, tapCount, Runnable({ this.closeSubMenu() })) }
        )

        section(tr("INSTALLED APPS", "YÜKLÜ UYGULAMALAR"))
        val selected = if (current.startsWith(ButtonMapper.TARGET_APP_PREFIX))
            current.substring(ButtonMapper.TARGET_APP_PREFIX.length)
        else
            null
        for (app in LaunchCatalog.targets(this)) {
            val pkg = app.pkg
            choiceRow(app.label, pkg, pkg == selected, {
                ButtonMapper.setTarget(this, keyCode, tapCount, ButtonMapper.TARGET_APP_PREFIX + pkg)
                closeSubMenu()
            })
        }
    }

    private fun subMenuDefaultHome() {
        mainHeadView.setText(tr("Default home screen", "Varsayılan ana ekran"))
        backSubMenuRow()
        section(tr("DEFAULT HOME SETUP (TCL / PHILIPS / GOOGLE TV)", "VARSAYILAN BAŞLATICI KURULUMU (TCL / PHILIPS / GOOGLE TV)"))

        twoLineRow(
            tr("1. Set tvOS Home as Default via Local ADB", "1. Yerel ADB ile tvOS Home'ı Varsayılan Yap"),
            { if (Perms.isDefaultHome(this)) tr("Active", "Etkin") else tr("Run ROLE_HOME & set-home-activity ›", "ROLE_HOME ve set-home-activity çalıştır ›") },
            {
                val progress = dialog(tr("Setting Default Home…", "Varsayılan Başlatıcı Ayarlanıyor…"))
                    .setMessage(
                        tr(
                            "Setting ROLE_HOME and default home activity over Local ADB…",
                            "Yerel ADB üzerinden ROLE_HOME ve varsayılan ana ekran etkinliği ayarlanıyor…"
                        )
                    )
                    .setCancelable(false)
                    .create()
                progress.show()
                LocalAdb.setDefaultHomeViaAdb(this, { success, msg ->
                    runOnUiThread({
                        if (isFinishing()) return@runOnUiThread
                        try {
                            progress.dismiss()
                        } catch (ignored: Throwable) {}

                        refreshAll()
                        showStatusMsg(msg)
                    })
                })
            }
        )

        twoLineRow(
            tr("2. Disable System Home Apps (Google TV / Android TV / OEM)", "2. Sistem Başlatıcılarını Devre Dışı Bırak (Google TV / Android TV / OEM)"),
            { CleanYourTv.getSystemHomeAppsSummary(this) },
            { openSubMenu("cyt_home_apps") }
        )

        twoLineRow(
            tr("3. Fix Home Button via Accessibility (Button Mapper)", "3. Erişilebilirlik ile Ana Ekran Tuşu Düzeltmesi"),
            {
                if (ButtonMapper.isHomeFixEnabled(this))
                    tr("On — Pressing Home launches tvOS Home", "Açık — Ana Ekran tuşu tvOS Home'ı açar")
                else
                    tr("Off — Tap to enable Home button remap", "Kapalı — Ana Ekran tuşu yönlendirmesini açmak için dokunun")
            },
            {
                val next = !ButtonMapper.isHomeFixEnabled(this)
                ButtonMapper.setHomeFixEnabled(this, next)
                rebuildMainRows()
                showStatusMsg(
                    if (next)
                        tr("Home button fix enabled.", "Ana Ekran tuşu düzeltmesi etkinleştirildi.")
                    else
                        tr("Home button fix disabled.", "Ana Ekran tuşu düzeltmesi kapatıldı.")
                )
            }
        )

        twoLineRow(
            tr("4. Open Android System Home Settings", "4. Android Sistem Ana Ekran Ayarlarını Aç"),
            { tr("Open system selector (if supported by TV) ›", "Sistem seçicisini aç (TV destekliyorsa) ›") },
            { Perms.openSystemHomeSettingsUi(this) }
        )

        infoNote(
            tr(
                "On TCL and Philips Android 11/12 TVs, the OEM firmware often hides the Android Default Home UI and forces the stock home app when pressing Home. Disabling the stock home app (Option 2) or enabling the Home Button Fix (Option 3) guarantees pressing Home always opens tvOS Home.",
                "TCL ve Philips Android 11/12 TV'lerde üretici yazılımı genellikle Android Varsayılan Ana Ekran seçicisini gizler ve Home tuşuna basıldığında stok başlatıcıyı zorlar. Stok başlatıcıyı devre dışı bırakmak (2. Seçenek) veya Ana Ekran Tuşu Düzeltmesini açmak (3. Seçenek) Home tuşunun her zaman tvOS Home'ı açmasını sağlar."
            )
        )
    }

    private fun subMenuCheckPermissions() {
        mainHeadView.text = PermissionGuide.title(this)
        backSubMenuRow()
        row(PermissionGuide.title(this), { "›" }, { PermissionGuide.open(this) })
    }

    // ---------------- CleanYourTV Native Right-Side Sub-Menus ----------------

    private fun subMenuCytModels() {
        val hw = CleanYourTv.findHardwareMatches(this)
        mainHeadView.setText(tr("Choose TV model", "TV modelini seçin"))
        backSubMenuRow()

        section(tr("ACTIONS", "İŞLEMLER"))
        twoLineRow(
            tr("🔍 Scan Installed System Apps via ADB", "🔍 ADB ile Yüklü Sistem Uygulamalarını Tara"),
            {
                tr(
                    "Pull full app list from ADB and match models by OEM/system packages",
                    "ADB'den tam uygulama listesini çek ve sistem/üretici paketlerine göre eşleştir"
                )
            },
            {
                cytScannedMatches = null
                openSubMenu("cyt_models_scan")
            }
        )
        twoLineRow(
            tr("📋 Browse / Search All TV Models", "📋 Tüm TV Modeline Göz At / Ara"),
            {
                tr(
                    "View or filter the complete list of supported TV models",
                    "Desteklenen tüm TV modellerinin tam listesini görüntüle veya filtrele"
                )
            },
            {
                cytModelFilterQuery = ""
                openSubMenu("cyt_models_all")
            }
        )

        val currentSlug = CleanYourTv.getSelectedModelSlug(this)
        section(tr("MATCHING MODELS FOR ", "EŞLEŞEN MODELLER: ") + hw.deviceDescription)
        if (hw.candidates.isEmpty()) {
            infoNote(
                tr(
                    "No direct model name match for " + hw.deviceDescription + ". Use Scan Installed System Apps via ADB above to find the closest TV profile.",
                    hw.deviceDescription + " için doğrudan model adı eşleşmesi bulunamadı. En yakın TV profilini bulmak için yukarıdaki ADB ile Yüklü Sistem Uygulamalarını Tara seçeneğini kullanın."
                )
            )
        } else {
            for (m in hw.candidates) {
                val entry = m.entry
                val isCurrent = entry.slug.equals(currentSlug, ignoreCase = true)
                choiceRow(
                    entry.title,
                    "[" + entry.slug + "]  •  " + m.reason,
                    isCurrent,
                    { selectCytModelAndProceed(entry) }
                )
            }
        }
    }

    private fun selectCytModelAndProceed(entry: CleanYourTv.ModelEntry) {
        CleanYourTv.setSelectedModel(this, entry)
        cytChecklistItems = null
        showStatusMsg(tr("Selected model: " + entry.title, "Seçilen model: " + entry.title))
        if (cytAutoContinueToDebloat) {
            cytAutoContinueToDebloat = false
            activeSubMenu = "cyt_debloat"
            rebuildMainRows()
            focusFirstRow()
        } else {
            rebuildMainRows()
        }
    }

    private fun subMenuCytScannedModels() {
        mainHeadView.setText(tr("Models by System App Similarity", "Sistem Uygulaması Benzerliğine Göre Modeller"))
        backSubMenuRow()

        if (cytScannedMatches == null) {
            if (!cytScanningApps) {
                cytScanningApps = true
                Thread({
                    val installed = CleanYourTv.fetchInstalledPackages(this, null, null)
                    val matches = CleanYourTv.findPackageSimilarityMatches(this, installed)
                    runOnUiThread({
                        cytScanningApps = false
                        cytScannedCount = installed.size
                        cytScannedMatches = matches
                        if (!isFinishing() && "cyt_models_scan" == activeSubMenu) {
                            rebuildMainRows()
                        }
                    })
                }, "cyt-submenu-scan").start()
            }
            infoNote(
                tr(
                    "Scanning installed system packages over ADB and comparing across TV models…",
                    "ADB üzerinden yüklü sistem paketleri taranıyor ve TV modeliyle karşılaştırılıyor…"
                )
            )
            return
        }

        section(
            tr(
                "CLOSEST MATCHES (" + cytScannedCount + " APPS SCANNED)",
                "EN YAKIN EŞLEŞMELER (" + cytScannedCount + " UYGULAMA TARANDI)"
            )
        )
        val currentSlug = CleanYourTv.getSelectedModelSlug(this)
        for (m in cytScannedMatches!!) {
            val entry = m.entry
            val isCurrent = entry.slug.equals(currentSlug, ignoreCase = true)
            choiceRow(
                entry.title,
                "[" + entry.slug + "]  •  " + m.reason,
                isCurrent,
                { selectCytModelAndProceed(entry) }
            )
        }
    }

    private fun subMenuCytAllModels() {
        mainHeadView.setText(tr("All TV Models", "Tüm TV Modeli") + " · " + CleanYourTv.loadIndex(this).orEmpty().size)
        backSubMenuRow()

        row(
            tr("🔍 Search / Filter by brand or model…", "🔍 Marka veya modele göre ara / filtrele…"),
            { if (cytModelFilterQuery.isEmpty()) tr("All", "Tümü") + " (" + CleanYourTv.loadIndex(this).orEmpty().size + ")" else "\"" + cytModelFilterQuery + "\"" },
            Runnable({ this.promptCytModelFilter() })
        )
        if (!cytModelFilterQuery.isEmpty()) {
            row(
                tr("Clear filter (Show all)", "Filtreyi temizle (Tümünü göster)"),
                { "" },
                {
                    cytModelFilterQuery = ""
                    cytAllModelsPage = 0
                    rebuildMainRows()
                }
            )
        } else {
            section(tr("QUICK BRAND FILTERS", "HIZLI MARKA FİLTRELERİ"))
            val brands = arrayOf<Array<String>>(arrayOf<String>("TCL / FFALCON / Thomson", "tcl"), arrayOf<String>("Philips / TPVision", "philips"), arrayOf<String>("Sony Bravia", "sony"), arrayOf<String>("Xiaomi / Mi TV / Redmi", "xiaomi"), arrayOf<String>("Hisense / Toshiba", "hisense"), arrayOf<String>("Skyworth / Coocaa / Strong", "skyworth"))
            for (b in brands) {
                val bLabel = b[0]
                val bQuery = b[1]
                row("🏷  " + bLabel, { tr("Filter ›", "Filtrele ›") }, {
                    cytModelFilterQuery = bQuery
                    cytAllModelsPage = 0
                    rebuildMainRows()
                    focusFirstRow()
                })
            }
        }

        val filtered = ModelIndex.models(CleanYourTv.loadIndex(this), cytModelFilterQuery)
        val total = filtered.size
        val totalPages = Math.max(1, (total + CYT_PAGE_SIZE - 1) / CYT_PAGE_SIZE)
        if (cytAllModelsPage >= totalPages) cytAllModelsPage = totalPages - 1
        if (cytAllModelsPage < 0) cytAllModelsPage = 0
        val start = cytAllModelsPage * CYT_PAGE_SIZE
        val end = Math.min(total, start + CYT_PAGE_SIZE)

        if (totalPages > 1) {
            section(
                tr(
                    "PAGE " + (cytAllModelsPage + 1) + " OF " + totalPages + " (" + (start + 1) + "–" + end + " OF " + total + ")",
                    "SAYFA " + (cytAllModelsPage + 1) + " / " + totalPages + " (" + (start + 1) + "–" + end + " / " + total + ")"
                )
            )
            if (cytAllModelsPage > 0) {
                row(
                    "⬅  " + tr("Previous Page", "Önceki Sayfa"),
                    { (cytAllModelsPage).toString() + " / " + totalPages },
                    {
                        cytAllModelsPage--
                        rebuildMainRows()
                        focusFirstRow()
                    }
                )
            }
            if (cytAllModelsPage + 1 < totalPages) {
                row(
                    tr("Next Page", "Sonraki Sayfa") + "  ➡",
                    { (cytAllModelsPage + 2).toString() + " / " + totalPages },
                    {
                        cytAllModelsPage++
                        rebuildMainRows()
                        focusFirstRow()
                    }
                )
            }
        }

        val currentSlug = CleanYourTv.getSelectedModelSlug(this)
        section(tr("MODELS (" + total + ")", "MODELLER (" + total + ")"))
        val unit = tr("packages", "paket")
        for (i in start until end) {
            val entry = filtered.get(i)
            val isCurrent = entry.slug.equals(currentSlug, ignoreCase = true)
            choiceRow(
                entry.title,
                ModelIndex.caption(entry, unit),
                isCurrent,
                { selectCytModelAndProceed(entry) }
            )
        }

        if (totalPages > 1) {
            section(tr("PAGE NAVIGATION", "SAYFA GEÇİŞİ"))
            if (cytAllModelsPage + 1 < totalPages) {
                row(
                    tr("Next Page", "Sonraki Sayfa") + "  ➡",
                    {
                        tr(
                            "Page " + (cytAllModelsPage + 2) + " of " + totalPages,
                            "Sayfa " + (cytAllModelsPage + 2) + " / " + totalPages
                        )
                    },
                    {
                        cytAllModelsPage++
                        rebuildMainRows()
                        focusFirstRow()
                    }
                )
            }
            if (cytAllModelsPage > 0) {
                row(
                    "⬅  " + tr("Previous Page", "Önceki Sayfa"),
                    {
                        tr(
                            "Page " + cytAllModelsPage + " of " + totalPages,
                            "Sayfa " + cytAllModelsPage + " / " + totalPages
                        )
                    },
                    {
                        cytAllModelsPage--
                        rebuildMainRows()
                        focusFirstRow()
                    }
                )
            }
        }
    }

    private fun promptCytModelFilter() {
        val `in` = android.widget.EditText(this)
        `in`.setSingleLine(true)
        `in`.setHint(tr("e.g. tcl, philips, sony, hisense, xiaomi…", "örn. tcl, philips, sony, hisense, xiaomi…"))
        `in`.setText(cytModelFilterQuery)
        `in`.setSelection(`in`.getText().length)
        val pad = u(14f)
        val box = FrameLayout(this)
        box.setPadding(pad, pad / 2, pad, 0)
        box.addView(`in`)
        val dlg = dialog(tr("Filter TV Models", "TV Modellerini Filtrele"))
            .setView(box)
            .setPositiveButton(tr("Filter", "Filtrele"), { d, w ->
                cytModelFilterQuery = `in`.getText().toString().trim({ it <= ' ' })
                cytAllModelsPage = 0
                rebuildMainRows()
            })
            .setNegativeButton(tr("Cancel", "İptal"), null)
            .show()
        Ui.setupDialogEditText(`in`, dlg)
        `in`.requestFocus()
    }

    private fun subMenuCytDebloat() {
        val slug = CleanYourTv.getSelectedModelSlug(this)
        val model = CleanYourTv.findModelBySlug(this, slug)
        if (model == null) {
            cytAutoContinueToDebloat = true
            activeSubMenu = "cyt_models"
            subMenuCytModels()
            return
        }

        mainHeadView.setText(tr("Debloat TV — ", "TV Debloat — ") + model.title)
        backSubMenuRow()

        if (cytChecklistItems == null || slug != cytChecklistSlug) {
            if (!cytChecklistLoading) {
                cytChecklistLoading = true
                Thread({
                    val enabled = HashSet<String>()
                    val disabled = HashSet<String>()
                    val installed = CleanYourTv.fetchInstalledPackages(this, enabled, disabled)
                    val hasSetupwraith = installed.contains("com.google.android.tungsten.setupwraith")
                    val isGoogleTv = hasSetupwraith || installed.contains("com.google.android.apps.tv.launcherx")
                    var wifiOwned = false
                    if (isGoogleTv) {
                        try {
                            val wifiDump = LocalAdb.execShellOutput(this, "dumpsys wifi | grep -o 'cname=[^ ]*'")
                            if (wifiDump != null && wifiDump.contains("com.google.android.tungsten.setupwraith")) {
                                wifiOwned = true
                            }
                        } catch (ignored: Throwable) {}
                    }
                    val built = CleanYourTv.buildChecklistForModel(this, slug, installed, false)
                    val fGoogle = isGoogleTv
                    val fWifi = wifiOwned
                    runOnUiThread({
                        cytChecklistLoading = false
                        cytChecklistSlug = slug
                        cytCachedEnabledPkgs = enabled
                        cytChecklistIsGoogleTv = fGoogle
                        cytChecklistWifiOwnedBySetupwraith = fWifi
                        cytChecklistItems = built
                        if (!isFinishing() && "cyt_debloat" == activeSubMenu) {
                            rebuildMainRows()
                        }
                    })
                }, "cyt-submenu-debloat").start()
            }
            infoNote(
                tr(
                    "Checking installed packages over ADB for " + model.title + "…",
                    model.title + " için ADB üzerinden yüklü paketler kontrol ediliyor…"
                )
            )
            return
        }

        if (cytChecklistItems!!.isEmpty()) {
            infoNote(
                tr(
                    "None of the packages listed in " + model.title + " are installed on this TV.",
                    model.title + " profilindeki paketlerin hiçbiri bu TV'de yüklü değil."
                )
            )
            row(
                tr("🔍 Scan Installed System Apps to Find Matching Model", "🔍 Eşleşen Modeli Bulmak İçin Yüklü Uygulamaları Tara"),
                { "›" },
                {
                    cytScannedMatches = null
                    openSubMenu("cyt_models_scan")
                }
            )
            return
        }

        if (cytChecklistIsGoogleTv) {
            section(tr("GOOGLE TV WI-FI NOTICE", "GOOGLE TV WI-FI UYARISI"))
            infoNote(
                if (cytChecklistWifiOwnedBySetupwraith)
                    tr(
                        "⚠️ Your Wi-Fi network is currently owned by setupwraith. Before disabling setupwraith, open Wi-Fi Settings, Forget your Wi-Fi network, and re-connect so Wi-Fi stays saved.",
                        "⚠️ Mevcut Wi-Fi ağınız setupwraith tarafından kaydedilmiş. setupwraith'i devre dışı bırakmadan önce Wi-Fi Ayarları'ndan ağınızı unutup yeniden bağlanın."
                    )
                else
                    tr(
                        "On Google TV, if you disable setupwraith, make sure your Wi-Fi network was re-added in Wi-Fi Settings.",
                        "Google TV'de setupwraith'i devre dışı bırakacaksanız Wi-Fi ağınızı Wi-Fi Ayarları'ndan yeniden eklediğinizden emin olun."
                    )
            )
            row(
                tr("📶 Open Wi-Fi Settings…", "📶 Wi-Fi Ayarlarını Aç…"),
                { "›" },
                {
                    val wifi = Intent(Settings.ACTION_WIFI_SETTINGS)
                    if (!Suggestions.start(this, wifi)) {
                        Suggestions.start(this, Intent(Settings.ACTION_SETTINGS))
                    }
                }
            )
        }

        var selectedCount = 0
        for (it in cytChecklistItems!!) {
            if (it.checked) selectedCount++
        }
        val finalSelectedCount = selectedCount

        section(tr("ACTIONS", "İŞLEMLER"))
        row(
            tr("✅ Disable Selected Packages (" + finalSelectedCount + ")", "✅ Seçilen Paketleri Devre Dışı Bırak (" + finalSelectedCount + ")"),
            { tr("Run via ADB ›", "ADB ile Çalıştır ›") },
            {
                val toDisable = ArrayList<String>()
                for (it in cytChecklistItems!!) {
                    if (it.checked) toDisable.add(it.pkg)
                }
                if (toDisable.isEmpty()) {
                    showStatusMsg(tr("Select at least one package first.", "Önce en az bir paket seçin."))
                    return@row
                }
                CleanYourTv.executeDebloatPackages(this, model.title, toDisable, {
                    cytChecklistItems = null
                    rebuildMainRows()
                })
            }
        )
        row(
            tr("Select All / Select None", "Tümünü Seç / Seçimi Kaldır"),
            { finalSelectedCount.toString() + " / " + cytChecklistItems!!.size },
            {
                var anyUnchecked = false
                for (it in cytChecklistItems!!) {
                    if (!it.checked) {
                        anyUnchecked = true
                        break
                    }
                }
                for (it in cytChecklistItems!!) {
                    it.checked = anyUnchecked
                }
                rebuildMainRows()
            }
        )

        section(tr("PACKAGES ON THIS TV (" + cytChecklistItems!!.size + ")", "BU TV'DEKİ PAKETLER (" + cytChecklistItems!!.size + ")"))
        for (it in cytChecklistItems!!) {
            val item = it
            val alreadyDisabled = !cytCachedEnabledPkgs.isEmpty() && !cytCachedEnabledPkgs.contains(item.pkg)
            val tag = if (alreadyDisabled)
                tr(" [Already disabled]", " [Zaten devre dışı]")
            else
                (if (item.optionalChoice) tr(" [Optional]", " [İsteğe bağlı]") else "")
            val sub = item.pkg + (if (item.description.isEmpty()) "" else "  •  " + item.description)
            choiceRow(item.appLabel + tag, sub, item.checked, {
                item.checked = !item.checked
                rebuildMainRows()
            })
        }
    }

    private fun subMenuCytSystemHomeApps() {
        mainHeadView.setText(tr("Disable system home apps", "Sistem başlatıcılarını devre dışı bırak"))
        backSubMenuRow()

        if (!cytHomeAppsSyncedAdb) {
            cytHomeAppsSyncedAdb = true
            Thread({
                val enabled = HashSet<String>()
                val disabled = HashSet<String>()
                val installed = CleanYourTv.fetchInstalledPackages(this, enabled, disabled)
                runOnUiThread({
                    cytCachedInstalledPkgs = installed
                    cytCachedEnabledPkgs = enabled
                    if (!isFinishing() && "cyt_home_apps" == activeSubMenu) {
                        rebuildMainRows()
                    }
                })
            }, "cyt-sync-home-apps").start()
        }

        val homeApps = CleanYourTv.getInstalledSystemHomeApps(
            this,
            if (cytCachedInstalledPkgs.isEmpty()) null else cytCachedInstalledPkgs,
            if (cytCachedEnabledPkgs.isEmpty()) null else cytCachedEnabledPkgs
        )
        if (homeApps.isEmpty()) {
            infoNote(
                tr(
                    "No stock Android TV / Google TV / OEM home screen packages were detected on this TV.",
                    "Bu TV'de stok Android TV / Google TV / üretici başlatıcı paketi tespit edilmedi."
                )
            )
            return
        }

        section(tr("ONE-TAP ACTIONS", "TEK DOKUNUŞ İŞLEMLERİ"))
        twoLineRow(
            tr("Disable All Stock Home Apps & Set tvOS Home as Home", "Tüm Stok Başlatıcıları Devre Dışı Bırak ve tvOS'u Ana Ekran Yap"),
            { tr("Disable all ›", "Tümünü kapat ›") },
            {
                val toDisable = ArrayList<String>()
                for (it in homeApps) {
                    toDisable.add(it.pkg)
                }
                CleanYourTv.executeDebloatPackages(this, tr("System Home Apps", "Sistem Başlatıcıları"), toDisable, {
                    cytHomeAppsSyncedAdb = false
                    rebuildMainRows()
                })
            }
        )
        twoLineRow(
            tr("Re-enable All Stock Home Apps", "Tüm Stok Başlatıcıları Yeniden Etkinleştir"),
            { tr("Enable all ›", "Tümünü aç ›") },
            {
                val toEnable = ArrayList<String>()
                for (it in homeApps) {
                    toEnable.add(it.pkg)
                }
                CleanYourTv.enablePackagesList(this, toEnable, false, {
                    cytHomeAppsSyncedAdb = false
                    rebuildMainRows()
                })
            }
        )

        section(
            tr(
                "INSTALLED SYSTEM HOME APPS ON THIS TV (" + homeApps.size + ")",
                "BU TV'DE YÜKLÜ SİSTEM BAŞLATICILARI (" + homeApps.size + ")"
            )
        )
        for (it in homeApps) {
            val item = it
            val isEnabled = item.checked
            val badge = if (isEnabled)
                tr(" [Enabled — Tap to Disable]", " [Etkin — Devre Dışı Bırakmak İçin OK]")
            else
                tr(" [Disabled — Tap to Enable]", " [Devre Dışı — Etkinleştirmek İçin OK]")
            choiceRow(
                item.appLabel + badge,
                item.pkg + "  •  " + item.description,
                !isEnabled,
                {
                    CleanYourTv.toggleSinglePackage(this, item.pkg, isEnabled, false, {
                        cytHomeAppsSyncedAdb = false
                        rebuildMainRows()
                    })
                }
            )
        }

        infoNote(
            tr(
                "Checked items are currently DISABLED. Disabling the stock home app (e.g. Google TV Home / LauncherX + setupwraith, Android TV Home, or TCL/Philips OEM Home) forces Android to use tvOS Home when pressing the Home key.",
                "İşaretli öğeler şu anda DEVRE DIŞI bırakılmıştır. Stok sistem başlatıcısını devre dışı bırakmak, Home tuşuna basıldığında Android'in her zaman tvOS Home'ı kullanmasını sağlar."
            )
        )
    }

    private fun subMenuCytManualDebloat() {
        mainHeadView.setText(tr("Manual debloat (All system apps)", "Manuel debloat (Tüm sistem uygulamaları)"))
        backSubMenuRow()

        // Populate immediately from PackageManager (instant with QUERY_ALL_PACKAGES + cached labels)
        if (cytManualItems == null) {
            cytManualItems = CleanYourTv.getAllSystemAppsForManualDebloat(
                this,
                if (cytCachedInstalledPkgs.isEmpty()) null else cytCachedInstalledPkgs,
                if (cytCachedEnabledPkgs.isEmpty()) null else cytCachedEnabledPkgs
            )
            if (!cytManualLoading) {
                cytManualLoading = true
                Thread({
                    val enabled = HashSet<String>()
                    val disabled = HashSet<String>()
                    val installed = CleanYourTv.fetchInstalledPackages(this, enabled, disabled)
                    val allSys = CleanYourTv.getAllSystemAppsForManualDebloat(this, installed, enabled)
                    runOnUiThread({
                        cytManualLoading = false
                        cytCachedInstalledPkgs = installed
                        cytCachedEnabledPkgs = enabled
                        cytManualItems = allSys
                        if (!isFinishing() && "cyt_manual" == activeSubMenu) {
                            rebuildMainRows()
                        }
                    })
                }, "cyt-submenu-manual").start()
            }
        }

        row(
            tr("🔍 Filter system apps…", "🔍 Sistem uygulamalarını filtrele…"),
            { if (cytManualFilterQuery.isEmpty()) tr("All (" + cytManualItems!!.size + ")", "Tümü (" + cytManualItems!!.size + ")") else "\"" + cytManualFilterQuery + "\"" },
            Runnable({ this.promptCytManualFilter() })
        )
        if (!cytManualFilterQuery.isEmpty()) {
            row(
                tr("Clear filter", "Filtreyi temizle"),
                { "" },
                {
                    cytManualFilterQuery = ""
                    cytManualPage = 0
                    rebuildMainRows()
                }
            )
        }

        row(
            tr("↻ Refresh system app list", "↻ Sistem uygulama listesini yenile"),
            { "" },
            {
                cytManualItems = null
                cytManualPage = 0
                rebuildMainRows()
            }
        )

        val filtered = ModelIndex.apps(cytManualItems!!, cytManualFilterQuery)
        val total = filtered.size
        val totalPages = Math.max(1, (total + CYT_PAGE_SIZE - 1) / CYT_PAGE_SIZE)
        if (cytManualPage >= totalPages) cytManualPage = totalPages - 1
        if (cytManualPage < 0) cytManualPage = 0
        val start = cytManualPage * CYT_PAGE_SIZE
        val end = Math.min(total, start + CYT_PAGE_SIZE)

        if (totalPages > 1) {
            section(
                tr(
                    "PAGE " + (cytManualPage + 1) + " OF " + totalPages + " (" + (start + 1) + "–" + end + " OF " + total + ")",
                    "SAYFA " + (cytManualPage + 1) + " / " + totalPages + " (" + (start + 1) + "–" + end + " / " + total + ")"
                )
            )
            if (cytManualPage > 0) {
                row(
                    "⬅  " + tr("Previous Page", "Önceki Sayfa"),
                    { (cytManualPage).toString() + " / " + totalPages },
                    {
                        cytManualPage--
                        rebuildMainRows()
                        focusFirstRow()
                    }
                )
            }
            if (cytManualPage + 1 < totalPages) {
                row(
                    tr("Next Page", "Sonraki Sayfa") + "  ➡",
                    { (cytManualPage + 2).toString() + " / " + totalPages },
                    {
                        cytManualPage++
                        rebuildMainRows()
                        focusFirstRow()
                    }
                )
            }
        }

        section(tr("ALL SYSTEM APPS (" + total + " — TAP TO DISABLE / ENABLE)", "TÜM SİSTEM UYGULAMALARI (" + total + " — DEVRE DIŞI BIRAK / ETKİNLEŞTİR)"))
        for (i in start until end) {
            val item = filtered.get(i)
            val isCurrentlyEnabled = item.checked
            val isCritical = CleanYourTv.isCriticalProtectedService(item.pkg, item.appLabel)
            val statusTag = if (isCritical && isCurrentlyEnabled)
                tr(" [Critical System Service — Protected]", " [Kritik Sistem Servisi — Korumalı]")
            else
                (
                if (isCurrentlyEnabled)
                    tr(" [Enabled]", " [Etkin]")
                else
                    tr(" [Disabled]", " [Devre Dışı]")
                )
            val sub = item.pkg + "  •  " + item.description
            choiceRow(item.appLabel + statusTag, sub, !isCurrentlyEnabled, {
                if (isCurrentlyEnabled && isCritical) {
                    dialog(tr("🛑 Critical System Service", "🛑 Kritik Sistem Servisi"))
                        .setMessage(
                            tr(
                                item.appLabel + " (" + item.pkg + ") is a critical system service required for your TV remote and Bluetooth connectivity.\n\nIt cannot be disabled under any circumstances.",
                                item.appLabel + " (" + item.pkg + ") TV kumandanız ve Bluetooth bağlantısı için gerekli kritik bir sistem servisidir.\n\nHiçbir koşulda devre dışı bırakılamaz."
                            )
                        )
                        .setPositiveButton(tr("OK", "Tamam"), null)
                        .show()
                } else if (isCurrentlyEnabled && item.optionalChoice) {
                    dialog(tr("⚠️ Core System Package", "⚠️ Temel Sistem Paketi"))
                        .setMessage(
                            tr(
                                item.appLabel + " (" + item.pkg + ") is a core system package.\n\nDisabling it may break system settings, TV inputs, or cause instability. Disable anyway?",
                                item.appLabel + " (" + item.pkg + ") temel bir sistem paketidir.\n\nDevre dışı bırakmak sistem ayarlarını veya TV girişlerini bozabilir. Yine de devre dışı bırakılsın mı?"
                            )
                        )
                        .setPositiveButton(tr("Disable Anyway", "Yine de Devre Dışı Bırak"), { d, w ->
                            CleanYourTv.toggleSinglePackage(this, item.pkg, true, true, {
                                item.checked = false
                                cytCachedEnabledPkgs.remove(item.pkg)
                                rebuildMainRows()
                            })
                        })
                        .setNegativeButton(tr("Cancel", "İptal"), null)
                        .show()
                } else {
                    CleanYourTv.toggleSinglePackage(this, item.pkg, isCurrentlyEnabled, true, {
                        item.checked = !isCurrentlyEnabled
                        if (item.checked) {
                            cytCachedEnabledPkgs.add(item.pkg)
                        } else {
                            cytCachedEnabledPkgs.remove(item.pkg)
                        }
                        rebuildMainRows()
                    })
                }
            })
        }

        if (totalPages > 1) {
            section(tr("PAGE NAVIGATION", "SAYFA GEÇİŞİ"))
            if (cytManualPage + 1 < totalPages) {
                row(
                    tr("Next Page", "Sonraki Sayfa") + "  ➡",
                    {
                        tr(
                            "Page " + (cytManualPage + 2) + " of " + totalPages,
                            "Sayfa " + (cytManualPage + 2) + " / " + totalPages
                        )
                    },
                    {
                        cytManualPage++
                        rebuildMainRows()
                        focusFirstRow()
                    }
                )
            }
            if (cytManualPage > 0) {
                row(
                    "⬅  " + tr("Previous Page", "Önceki Sayfa"),
                    {
                        tr(
                            "Page " + cytManualPage + " of " + totalPages,
                            "Sayfa " + cytManualPage + " / " + totalPages
                        )
                    },
                    {
                        cytManualPage--
                        rebuildMainRows()
                        focusFirstRow()
                    }
                )
            }
        }
    }

    private fun promptCytManualFilter() {
        val `in` = android.widget.EditText(this)
        `in`.setSingleLine(true)
        `in`.setHint(tr("App name or package name…", "Uygulama adı veya paket adı…"))
        `in`.setText(cytManualFilterQuery)
        `in`.setSelection(`in`.getText().length)
        val pad = u(14f)
        val box = FrameLayout(this)
        box.setPadding(pad, pad / 2, pad, 0)
        box.addView(`in`)
        val dlg = dialog(tr("Filter System Apps", "Sistem Uygulamalarını Filtrele"))
            .setView(box)
            .setPositiveButton(tr("Filter", "Filtrele"), { d, w ->
                cytManualFilterQuery = `in`.getText().toString().trim({ it <= ' ' })
                cytManualPage = 0
                rebuildMainRows()
            })
            .setNegativeButton(tr("Cancel", "İptal"), null)
            .show()
        Ui.setupDialogEditText(`in`, dlg)
        `in`.requestFocus()
    }

    private fun subMenuCytSavedDisabled() {
        mainHeadView.setText(tr("Disabled apps backup", "Devre dışı bırakılan uygulamalar kaydı"))
        backSubMenuRow()

        val saved = CleanYourTv.getSavedDisabledPackages(this)
        if (saved.isEmpty()) {
            infoNote(
                tr(
                    "No disabled packages have been recorded by CleanYourTV yet.",
                    "CleanYourTV tarafından henüz kaydedilmiş devre dışı paket yok."
                )
            )
            return
        }

        section(tr("ACTIONS", "İŞLEMLER"))
        row(
            tr("Restore All Saved Packages (" + saved.size + ")", "Kaydedilen Tüm Paketleri Geri Yükle (" + saved.size + ")"),
            { tr("Restore all ›", "Tümünü yükle ›") },
            { CleanYourTv.enablePackagesList(this, saved, true, Runnable({ this.rebuildMainRows() })) }
        )

        section(tr("SAVED DISABLED PACKAGES (TAP TO RE-ENABLE)", "KAYITLI DEVRE DIŞI PAKETLER (ETKİNLEŞTİRMEK İÇİN OK)"))
        val pm = getPackageManager()
        for (pkg in saved) {
            val p = pkg
            val label = CleanYourTv.resolvePackageLabel(this, p)
            var enabledNow = false
            try {
                val ai = pm.getApplicationInfo(p, 0)
                enabledNow = (ai != null && ai.enabled)
            } catch (ignored: Throwable) {}

            val st = if (enabledNow) tr(" [Enabled]", " [Etkin]") else tr(" [Disabled — Tap to Enable]", " [Devre Dışı — Etkinleştir]")
            choiceRow(label + st, p, !enabledNow, { CleanYourTv.enablePackagesList(this, listOf<String>(p), false, Runnable({ this.rebuildMainRows() })) })
        }
    }

    private fun subMenuCytRestore() {
        mainHeadView.setText(tr("Restore debloated apps", "Debloat edilen uygulamaları geri yükle"))
        backSubMenuRow()

        val saved = CleanYourTv.getSavedDisabledPackages(this)
        val slug = CleanYourTv.getSelectedModelSlug(this)
        val model = CleanYourTv.findModelBySlug(this, slug)

        section(tr("RESTORE OPTIONS", "GERİ YÜKLEME SEÇENEKLERİ"))
        if (!saved.isEmpty()) {
            twoLineRow(
                tr(
                    "Restore Saved Disabled Apps (" + saved.size + " packages)",
                    "Kaydedilen Devre Dışı Uygulamaları Geri Yükle (" + saved.size + " paket)"
                ),
                {
                    tr(
                        "Re-enable all packages disabled by CleanYourTV over ADB",
                        "CleanYourTV ile devre dışı bırakılan tüm paketleri ADB üzerinden yeniden etkinleştir"
                    )
                },
                { CleanYourTv.enablePackagesList(this, saved, true, Runnable({ this.rebuildMainRows() })) }
            )
        }
        if (model != null && !model.packages.isEmpty()) {
            twoLineRow(
                tr(
                    "Restore Selected Model Profile (" + model.title + " — " + model.packages.size + " packages)",
                    "Seçili Model Profilini Geri Yükle (" + model.title + " — " + model.packages.size + " paket)"
                ),
                {
                    tr(
                        "Re-enable all packages in " + model.slug,
                        model.slug + " profilindeki tüm paketleri yeniden etkinleştir"
                    )
                },
                { CleanYourTv.enablePackagesList(this, model.packages, true, Runnable({ this.rebuildMainRows() })) }
            )
        }
        if (saved.isEmpty() && model == null) {
            infoNote(
                tr(
                    "No saved disabled-app backup was found, and no TV model is selected yet. Choose a TV model first if you want to restore by model profile.",
                    "Kaydedilmiş devre dışı uygulama yedeği bulunamadı ve henüz bir TV modeli seçilmedi."
                )
            )
            row(
                tr("Choose TV model…", "TV modelini seçin…"),
                { "›" },
                {
                    cytAutoContinueToDebloat = false
                    openSubMenu("cyt_models")
                }
            )
        }
    }

    private fun bindAssetThumbAsync(thumb: ImageView, assetPath: String?, reqW: Int, reqH: Int) {
        if (assetPath == null || assetPath.isEmpty()) return
        val key = assetPath + ":" + reqW + "x" + reqH
        val cached = SCENE_THUMB_CACHE.get(key)
        if (cached != null && !cached.isRecycled()) {
            thumb.setImageBitmap(cached)
            return
        }
        thumb.setImageBitmap(buildPlaceholderThumb(reqW, reqH))
        val generation = thumbnailGeneration
        val app = getApplicationContext()
        thumbnailJobs.submit<ImageView, Bitmap?>(
            thumb,
            { getSceneThumb(app, assetPath, reqW, reqH, generation) },
            java.util.function.BiConsumer<ImageView, Bitmap?>({ obj, bm -> obj.setImageBitmap(bm) })
        )
    }

    private fun bindCustomThumbAsync(
        thumb: ImageView,
        key: String,
        w: Int,
        h: Int,
        loader: java.util.function.Function<Context, Bitmap>
    ) {
        val cached = SCENE_THUMB_CACHE.get(key)
        if (cached != null && !cached.isRecycled()) {
            thumb.setImageBitmap(cached)
            return
        }
        thumb.setImageBitmap(buildPlaceholderThumb(w, h))
        val app = getApplicationContext()
        val generation = thumbnailGeneration
        thumbnailJobs.submit<ImageView, Bitmap?>(thumb, {
            try {
                return@submit loader.apply(app)
            } catch (ignored: Throwable) {
                return@submit null
            }
        }, { target, bitmap ->
            if (bitmap != null) cacheThumb(key, bitmap, generation)
            target.setImageBitmap(bitmap)
        })
    }

    private fun bindFolderSummary(label: TextView, title: String, scope: String) {
        val app = getApplicationContext()
        thumbnailJobs.submit<TextView, String>(
            label,
            { CustomMedia.getWallpaperShuffleFolderSummary(app, scope) },
            { target, summary -> if (!summary.isEmpty()) target.setText(title + "  ·  " + summary) }
        )
    }

    /** Sub-heading (.shead in couch-tv). */
    fun section(name: String?) {
        val t = TextView(this)
        t.setText(name!!.uppercase(I18n.locale(this)))
        t.setTextColor(0x75FFFFFF)
        t.setTypeface(Ui.font(this, "medium"))
        t.setLetterSpacing(0.008f)
        Ui.textSize(t, 14f)
        val lp = LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT,
            ViewGroup.LayoutParams.WRAP_CONTENT
        )
        lp.leftMargin = u(ROW_INSET.toFloat())
        lp.topMargin = if (list!!.getChildCount() == 0) 0 else u(12f)
        lp.bottomMargin = u(4f)
        list!!.addView(t, lp)
    }

    /** Choice row (.srow.k-choice in couch-tv): bold title, optional subtitle, and stroke checkmark on the right. */
    private fun choiceRow(titleText: String?, subText: String?, checked: Boolean, onClick: Runnable): LinearLayout {
        val r = LinearLayout(this)
        r.setOrientation(LinearLayout.HORIZONTAL)
        r.setGravity(Gravity.CENTER_VERTICAL)
        r.setFocusable(true)
        r.setClickable(true)
        r.setPadding(u(ROW_INSET.toFloat()), u(9f), u(ROW_INSET.toFloat()), u(9f))

        val bg = GradientDrawable()
        bg.setCornerRadius(u(18f).toFloat())
        bg.setColor(Ui.ROW)
        r.setBackground(bg)

        val texts = LinearLayout(this)
        texts.setOrientation(LinearLayout.VERTICAL)
        val t = TextView(this)
        t.setText(titleText)
        t.setTextColor(Ui.FOCUS)
        t.setIncludeFontPadding(false)
        styleTitle(t, false)
        texts.addView(t)

        var s: TextView? = null
        if (subText != null && !subText.isEmpty()) {
            s = TextView(this)
            s.setText(subText)
            s.setTextColor(Ui.SECONDARY)
            s.setIncludeFontPadding(false)
            Ui.type(s, "regular", 13.5f)
            val slp = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            )
            slp.topMargin = u(1f)
            texts.addView(s, slp)
        }
        r.addView(texts, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))

        val cs = u(17f)
        if (cachedCheckWhite == null) {
            cachedCheckWhite = Glyphs.get("check", cs, Color.WHITE)
        }
        if (cachedCheckDark == null) {
            cachedCheckDark = Glyphs.get("check", cs, Ui.INK)
        }
        val mark = ImageView(this)
        if (checked) {
            mark.setImageBitmap(cachedCheckWhite)
        }
        val markLp = LinearLayout.LayoutParams(cs, cs)
        markLp.leftMargin = u(10f)
        r.addView(mark, markLp)

        val sRef = s
        r.setOnFocusChangeListener({ view, has ->
            if (has) {
                inRows = true
                updateSidebarStyles()
                updateHintText(false)
            }
            bg.setColor(if (has) Ui.FOCUS else Ui.ROW)
            t.setTextColor(if (has) Ui.INK else Ui.FOCUS)
            styleTitle(t, has)
            if (sRef != null) sRef.setTextColor(if (has) -0x67000000 else Ui.SECONDARY)
            if (checked) {
                mark.setImageBitmap(if (has) cachedCheckDark else cachedCheckWhite)
            }
            focusRow(view, has)
        })
        r.setOnClickListener({ view -> onClick.run() })

        val lp = LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT
        )
        lp.bottomMargin = u(5f)
        list!!.addView(r, lp)
        return r
    }

    /**
     * Scene row (.srow.k-check in couch-tv):
     * 16:9 rounded thumbnail (.sthumb) + scene name + green circular check badge (.sbox.on).
     * Long-pressing OK lifts the row in-place so Up/Down reorders scenes directly.
     */
    private fun sceneCheckRow(spec: Scenes.Spec, sceneIdx: Int, order: List<String>) {
        val isLifted = spec.id == liftedSceneId

        val r = LinearLayout(this)
        r.setOrientation(LinearLayout.HORIZONTAL)
        r.setGravity(Gravity.CENTER_VERTICAL)
        r.setFocusable(true)
        r.setClickable(true)
        r.setLongClickable(true)
        r.setTag("scene:" + spec.id)
        r.setPadding(u(ROW_INSET.toFloat()), u(6f), u(ROW_INSET.toFloat()), u(6f))

        val bg = GradientDrawable()
        bg.setCornerRadius(u(18f).toFloat())
        bg.setColor(Ui.ROW)
        r.setBackground(bg)

        // 16:9 Scene Thumbnail (.sthumb: 5.5rem x 3.125rem -> 46dp x 26dp)
        val tw = u(46f)
        val th = u(26f)
        val thumb = ImageView(this)
        thumb.setScaleType(ImageView.ScaleType.CENTER_CROP)
        bindAssetThumbAsync(thumb, spec.bgAsset, tw * 2, th * 2)
        val trad = u(5.5f).toFloat()
        thumb.setOutlineProvider(object : ViewOutlineProvider() {
            public override fun getOutline(v: View, o: Outline) {
                o.setRoundRect(0, 0, v.getWidth(), v.getHeight(), trad)
            }
        })
        thumb.setClipToOutline(true)
        val thlp = LinearLayout.LayoutParams(tw, th)
        thlp.rightMargin = u(12f)
        r.addView(thumb, thlp)

        val l = TextView(this)
        l.setText(spec.title(this))
        l.setTextColor(Ui.FOCUS)
        l.setTypeface(Ui.font(this, "semibold"))
        Ui.textSize(l, 14f)
        l.setSingleLine(true)
        r.addView(l, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))

        val cs = u(20f)
        val check = ImageView(this)
        val updateCheck = Runnable {
            if (spec.id == liftedSceneId) {
                check.setImageBitmap(Glyphs.get("updown", cs, if (r.isFocused()) Ui.INK else Color.WHITE))
            } else {
                val on = sceneChecked(spec.id, false)
                if (on) {
                    check.setImageBitmap(Glyphs.get("check_on", cs, Color.WHITE))
                } else {
                    check.setImageBitmap(Glyphs.get(if (r.isFocused()) "check_off_dark" else "check_off", cs, Color.WHITE))
                }
            }
        }
        updateCheck.run()
        refreshers.add(updateCheck)
        r.addView(check, LinearLayout.LayoutParams(cs, cs))

        r.setOnFocusChangeListener({ view, has ->
            if (has) {
                inRows = true
                updateSidebarStyles()
                updateHintText(true)
            }
            bg.setColor(if (has) Ui.FOCUS else Ui.ROW)
            l.setTextColor(if (has) Ui.INK else Ui.FOCUS)
            updateCheck.run()
            val scale = if (has) (if (isLifted) 1.04f else 1.02f) else 1f
            val tx = if (has && isLifted) u(6f).toFloat() else 0f
            view.animate().scaleX(scale).scaleY(scale).translationX(tx)
                .setDuration(160).start()
        })

        r.setOnClickListener({ view ->
            if (liftedSceneId != null) {
                liftedSceneId = null
                updateHintText(true)
                refreshAll()
                view.animate().scaleX(1.02f).scaleY(1.02f).translationX(0f).setDuration(150).start()
                return@setOnClickListener
            }
            if (!Scenes.toggleScene(this, spec.id)) {
                showStatusMsg(tr("One scene has to stay on.", "En az bir sahne açık kalmalıdır."))
            } else {
                showStatusMsg(null)
            }
            refreshAll()
        })

        r.setOnLongClickListener({ view ->
            if (liftedSceneId != null) {
                liftedSceneId = null
            } else {
                liftedSceneId = spec.id
            }
            updateHintText(true)
            updateCheck.run()
            val nowLifted = spec.id == liftedSceneId
            view.animate().scaleX(if (nowLifted) 1.04f else 1.02f)
                .scaleY(if (nowLifted) 1.04f else 1.02f)
                .translationX(if (nowLifted) u(6f).toFloat() else 0f)
                .setDuration(160).start()
            true
        })

        val lp = LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            u(40f)
        )
        lp.bottomMargin = u(5f)
        list!!.addView(r, lp)
    }

    private fun buildPlaceholderThumb(w: Int, h: Int): Bitmap? {
        val cached = sPlaceholderThumb
        if (cached != null && !cached.isRecycled() && cached.getWidth() == w && cached.getHeight() == h) {
            return cached
        }
        val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val c = Canvas(bmp)
        val p = Paint(Paint.ANTI_ALIAS_FLAG)
        p.setShader(
            android.graphics.LinearGradient(
                0f,
                0f,
                w.toFloat(),
                h.toFloat(),
                -0xd7d4c6,
                -0xeae8de,
                android.graphics.Shader.TileMode.CLAMP
            )
        )
        c.drawRect(0f, 0f, w.toFloat(), h.toFloat(), p)
        val gsz = Math.min(w, h) * 3 / 5
        val glyph = Glyphs.get("image", gsz, -0x33000001)
        if (glyph != null) {
            c.drawBitmap(glyph, (w - gsz) / 2f, (h - gsz) / 2f, null)
        }
        sPlaceholderThumb = bmp
        return bmp
    }

    private fun customSceneTitle(slot: Int): String {
        if (slot <= 1) return tr("Custom", "Özel")
        return tr("Custom " + slot, "Özel " + slot)
    }

    private fun pickCustomSceneWallpaper(slot: Int) {
        CustomMedia.showWallpaperPicker(
            this,
            tr("Choose custom scene image", "Özel sahne görseli seçin") + (if (slot > 1) " (" + slot + ")" else ""),
            CustomMedia.SCOPE_SCENE,
            slot,
            { saved ->
                if (saved) {
                    invalidateThumb("custom_scene:" + slot)
                    Scenes.enableCustomScene(this, slot, true)
                    rebuildMainRows()
                    showStatusMsg(tr("Custom scene wallpaper updated.", "Özel sahne duvar kağıdı güncellendi."))
                } else {
                    Toast.makeText(
                        this,
                        tr("Could not load selected image.", "Seçilen görsel yüklenemedi."),
                        Toast.LENGTH_SHORT
                    ).show()
                }
            }
        )
    }

    private fun customSceneRow(slot: Int) {
        val cid = Scenes.customId(slot)
        val labelText = customSceneTitle(slot)

        val r = LinearLayout(this)
        r.setOrientation(LinearLayout.HORIZONTAL)
        r.setGravity(Gravity.CENTER_VERTICAL)
        r.setFocusable(true)
        r.setClickable(true)
        r.setLongClickable(true)
        r.setTag("scene:" + cid)
        r.setPadding(u(ROW_INSET.toFloat()), u(6f), u(ROW_INSET.toFloat()), u(6f))

        val bg = GradientDrawable()
        bg.setCornerRadius(u(18f).toFloat())
        bg.setColor(Ui.ROW)
        r.setBackground(bg)

        val tw = u(46f)
        val th = u(26f)
        val thumb = ImageView(this)
        thumb.setScaleType(ImageView.ScaleType.CENTER_CROP)
        if (CustomMedia.hasCustomSceneWallpaper(this, slot)) {
            bindCustomThumbAsync(
                thumb,
                "custom_scene:" + slot,
                tw * 2,
                th * 2,
                { app -> CustomMedia.wallpaperThumb(app, CustomMedia.SCOPE_SCENE, slot, tw * 2, th * 2)!! }
            )
        } else {
            thumb.setImageBitmap(buildPlaceholderThumb(tw * 2, th * 2))
        }
        val trad = u(5.5f).toFloat()
        thumb.setOutlineProvider(object : ViewOutlineProvider() {
            public override fun getOutline(v: View, o: Outline) {
                o.setRoundRect(0, 0, v.getWidth(), v.getHeight(), trad)
            }
        })
        thumb.setClipToOutline(true)
        val thlp = LinearLayout.LayoutParams(tw, th)
        thlp.rightMargin = u(12f)
        r.addView(thumb, thlp)

        val l = TextView(this)
        l.setText(labelText)
        l.setTextColor(Ui.FOCUS)
        l.setTypeface(Ui.font(this, "semibold"))
        Ui.textSize(l, 14f)
        l.setSingleLine(true)
        r.addView(l, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))

        val cs = u(20f)
        val check = ImageView(this)
        val updateCheck = Runnable {
            val on = sceneChecked(cid, false)
            if (on) {
                check.setImageBitmap(Glyphs.get("check_on", cs, Color.WHITE))
            } else {
                check.setImageBitmap(Glyphs.get(if (r.isFocused()) "check_off_dark" else "check_off", cs, Color.WHITE))
            }
        }
        updateCheck.run()
        refreshers.add(updateCheck)
        r.addView(check, LinearLayout.LayoutParams(cs, cs))

        r.setOnFocusChangeListener({ view, has ->
            if (has) {
                inRows = true
                updateSidebarStyles()
                updateHintText(false)
            }
            bg.setColor(if (has) Ui.FOCUS else Ui.ROW)
            l.setTextColor(if (has) Ui.INK else Ui.FOCUS)
            updateCheck.run()
            focusRow(view, has)
        })

        r.setOnClickListener({ view ->
            if (!CustomMedia.hasCustomSceneWallpaper(this, slot)) {
                pickCustomSceneWallpaper(slot)
                return@setOnClickListener
            }
            val enabled = Scenes.isSceneEnabled(this, cid)
            if (!enabled) {
                val opts = arrayOf<String>(tr("Turn on Custom scene", "Özel sahneyi aç"), tr("Choose image…", "Görsel seç…"))
                dialog(labelText)
                    .setItems(opts, { d, which ->
                        if (which == 0) {
                            Scenes.enableCustomScene(this, slot, true)
                            rebuildMainRows()
                        } else {
                            pickCustomSceneWallpaper(slot)
                        }
                    })
                    .show()
            } else {
                val opts = arrayOf<String>(tr("Choose image…", "Görsel seç…"), tr("Turn off Custom scene", "Özel sahneyi kapat"))
                dialog(labelText)
                    .setItems(opts, { d, which ->
                        if (which == 0) {
                            pickCustomSceneWallpaper(slot)
                        } else {
                            if (!Scenes.toggleScene(this, cid)) {
                                showStatusMsg(tr("One scene has to stay on.", "En az bir sahne açık kalmalıdır."))
                            } else {
                                rebuildMainRows()
                            }
                        }
                    })
                    .show()
            }
        })

        r.setOnLongClickListener({ view ->
            pickCustomSceneWallpaper(slot)
            true
        })

        val lp = LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            u(40f)
        )
        lp.bottomMargin = u(5f)
        list!!.addView(r, lp)
    }

    private fun pickCustomClassicWallpaper() {
        CustomMedia.showWallpaperPicker(
            this,
            tr("Choose custom background image", "Özel arka plan görseli seçin"),
            CustomMedia.SCOPE_CLASSIC,
            0,
            { saved ->
                if (saved) {
                    invalidateThumb("custom_classic")
                    Profiles.homePrefs(this).edit().putString("wallpaper", MainActivity.CUSTOM_WALL_KEY).apply()
                    rebuildMainRows()
                    showStatusMsg(tr("Custom background updated.", "Özel arka plan güncellendi."))
                } else {
                    Toast.makeText(
                        this,
                        tr("Could not load selected image.", "Seçilen görsel yüklenemedi."),
                        Toast.LENGTH_SHORT
                    ).show()
                }
            }
        )
    }

    private fun customClassicPhotoRow(checked: Boolean) {
        val r = LinearLayout(this)
        r.setOrientation(LinearLayout.HORIZONTAL)
        r.setGravity(Gravity.CENTER_VERTICAL)
        r.setFocusable(true)
        r.setClickable(true)
        r.setLongClickable(true)
        r.setPadding(u(ROW_INSET.toFloat()), u(6f), u(ROW_INSET.toFloat()), u(6f))

        val bg = GradientDrawable()
        bg.setCornerRadius(u(18f).toFloat())
        bg.setColor(Ui.ROW)
        r.setBackground(bg)

        val tw = u(46f)
        val th = u(26f)
        val thumb = ImageView(this)
        thumb.setScaleType(ImageView.ScaleType.CENTER_CROP)
        if (CustomMedia.hasCustomClassicWallpaper(this)) {
            bindCustomThumbAsync(
                thumb,
                "custom_classic",
                tw * 2,
                th * 2,
                { app -> CustomMedia.wallpaperThumb(app, CustomMedia.SCOPE_CLASSIC, 0, tw * 2, th * 2)!! }
            )
        } else {
            thumb.setImageBitmap(buildPlaceholderThumb(tw * 2, th * 2))
        }
        val trad = u(5.5f).toFloat()
        thumb.setOutlineProvider(object : ViewOutlineProvider() {
            public override fun getOutline(v: View, o: Outline) {
                o.setRoundRect(0, 0, v.getWidth(), v.getHeight(), trad)
            }
        })
        thumb.setClipToOutline(true)
        val thlp = LinearLayout.LayoutParams(tw, th)
        thlp.rightMargin = u(12f)
        r.addView(thumb, thlp)

        val l = TextView(this)
        l.setText(tr("Custom", "Özel"))
        l.setTextColor(Ui.FOCUS)
        l.setTypeface(Ui.font(this, "semibold"))
        Ui.textSize(l, 14f)
        l.setSingleLine(true)
        r.addView(l, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))

        val cs = u(17f)
        val mark = ImageView(this)
        if (checked) {
            mark.setImageBitmap(Glyphs.get("check", cs, Color.WHITE))
        }
        r.addView(mark, LinearLayout.LayoutParams(cs, cs))

        r.setOnFocusChangeListener({ view, has ->
            if (has) {
                inRows = true
                updateSidebarStyles()
                updateHintText(false)
            }
            bg.setColor(if (has) Ui.FOCUS else Ui.ROW)
            l.setTextColor(if (has) Ui.INK else Ui.FOCUS)
            if (checked) {
                mark.setImageBitmap(Glyphs.get("check", cs, if (has) Ui.INK else Color.WHITE))
            }
            focusRow(view, has)
        })

        r.setOnClickListener({ view ->
            if (!CustomMedia.hasCustomClassicWallpaper(this)) {
                pickCustomClassicWallpaper()
                return@setOnClickListener
            }
            if (!checked) {
                val opts = arrayOf<String>(tr("Use custom background", "Özel arka planı kullan"), tr("Choose image…", "Görsel seç…"))
                dialog(tr("Custom", "Özel"))
                    .setItems(opts, { d, which ->
                        if (which == 0) {
                            Profiles.homePrefs(this).edit().putString("wallpaper", MainActivity.CUSTOM_WALL_KEY).apply()
                            rebuildMainRows()
                        } else {
                            pickCustomClassicWallpaper()
                        }
                    })
                    .show()
            } else {
                pickCustomClassicWallpaper()
            }
        })

        r.setOnLongClickListener({ view ->
            pickCustomClassicWallpaper()
            true
        })

        val lp = LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            u(40f)
        )
        lp.bottomMargin = u(5f)
        list!!.addView(r, lp)
    }

    private fun pickFolderForSceneShuffle() {
        CustomMedia.showFolderPicker(
            this,
            CustomMedia.SCOPE_SCENE,
            tr("Choose wallpaper folder to shuffle", "Karıştırılacak duvar kağıdı klasörünü seçin"),
            { dir ->
                invalidateThumb("folder_scene")
                Scenes.enableFolderShuffleScene(this, true)
                rebuildMainRows()
                showStatusMsg(
                    tr(
                        "Folder shuffle enabled: " + dir!!.getName(),
                        "Klasör karıştırma etkinleştirildi: " + dir.getName()
                    )
                )
            }
        )
    }

    private fun folderShuffleSceneRow() {
        val fid = Scenes.FOLDER_SHUFFLE_ID
        val hasFolder = CustomMedia.hasWallpaperShuffleFolder(this, CustomMedia.SCOPE_SCENE)
        val baseTitle = tr("Folder shuffle", "Klasör karıştırma")

        val r = LinearLayout(this)
        r.setOrientation(LinearLayout.HORIZONTAL)
        r.setGravity(Gravity.CENTER_VERTICAL)
        r.setFocusable(true)
        r.setClickable(true)
        r.setLongClickable(true)
        r.setTag("scene:" + fid)
        r.setPadding(u(ROW_INSET.toFloat()), u(6f), u(ROW_INSET.toFloat()), u(6f))

        val bg = GradientDrawable()
        bg.setCornerRadius(u(18f).toFloat())
        bg.setColor(Ui.ROW)
        r.setBackground(bg)

        val tw = u(46f)
        val th = u(26f)
        val thumb = ImageView(this)
        thumb.setScaleType(ImageView.ScaleType.CENTER_CROP)
        if (hasFolder) {
            bindCustomThumbAsync(
                thumb,
                "folder_scene",
                tw * 2,
                th * 2,
                { app -> CustomMedia.getNextShuffledFolderBitmap(app, CustomMedia.SCOPE_SCENE, tw * 2, th * 2, false)!! }
            )
        } else {
            thumb.setImageBitmap(buildPlaceholderThumb(tw * 2, th * 2))
        }
        val trad = u(5.5f).toFloat()
        thumb.setOutlineProvider(object : ViewOutlineProvider() {
            public override fun getOutline(v: View, o: Outline) {
                o.setRoundRect(0, 0, v.getWidth(), v.getHeight(), trad)
            }
        })
        thumb.setClipToOutline(true)
        val thlp = LinearLayout.LayoutParams(tw, th)
        thlp.rightMargin = u(12f)
        r.addView(thumb, thlp)

        val l = TextView(this)
        l.setText(baseTitle)
        l.setTextColor(Ui.FOCUS)
        l.setTypeface(Ui.font(this, "semibold"))
        Ui.textSize(l, 14f)
        l.setSingleLine(true)
        l.setEllipsize(TextUtils.TruncateAt.END)
        r.addView(l, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        if (hasFolder) bindFolderSummary(l, baseTitle, CustomMedia.SCOPE_SCENE)

        val cs = u(20f)
        val check = ImageView(this)
        val updateCheck = Runnable {
            val on = sceneChecked(fid, false)
            if (on) {
                check.setImageBitmap(Glyphs.get("check_on", cs, Color.WHITE))
            } else {
                check.setImageBitmap(Glyphs.get(if (r.isFocused()) "check_off_dark" else "check_off", cs, Color.WHITE))
            }
        }
        updateCheck.run()
        refreshers.add(updateCheck)
        r.addView(check, LinearLayout.LayoutParams(cs, cs))

        r.setOnFocusChangeListener({ view, has ->
            if (has) {
                inRows = true
                updateSidebarStyles()
                updateHintText(false)
            }
            bg.setColor(if (has) Ui.FOCUS else Ui.ROW)
            l.setTextColor(if (has) Ui.INK else Ui.FOCUS)
            updateCheck.run()
            focusRow(view, has)
        })

        r.setOnClickListener({ view ->
            if (!CustomMedia.hasWallpaperShuffleFolder(this, CustomMedia.SCOPE_SCENE)) {
                pickFolderForSceneShuffle()
                return@setOnClickListener
            }
            val enabled = Scenes.isSceneEnabled(this, fid)
            if (!enabled) {
                val opts = arrayOf<String>(tr("Turn on Folder shuffle", "Klasör karıştırmayı aç"), tr("Choose folder…", "Klasör seç…"))
                dialog(tr("Folder shuffle", "Klasör karıştırma"))
                    .setItems(opts, { d, which ->
                        if (which == 0) {
                            Scenes.enableFolderShuffleScene(this, true)
                            rebuildMainRows()
                        } else {
                            pickFolderForSceneShuffle()
                        }
                    })
                    .show()
            } else {
                val opts = arrayOf<String>(tr("Choose folder…", "Klasör seç…"), tr("Turn off Folder shuffle", "Klasör karıştırmayı kapat"))
                dialog(tr("Folder shuffle", "Klasör karıştırma"))
                    .setItems(opts, { d, which ->
                        if (which == 0) {
                            pickFolderForSceneShuffle()
                        } else {
                            if (!Scenes.toggleScene(this, fid)) {
                                showStatusMsg(tr("One scene has to stay on.", "En az bir sahne açık kalmalıdır."))
                            } else {
                                rebuildMainRows()
                            }
                        }
                    })
                    .show()
            }
        })

        r.setOnLongClickListener({ view ->
            pickFolderForSceneShuffle()
            true
        })

        val lp = LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            u(40f)
        )
        lp.bottomMargin = u(5f)
        list!!.addView(r, lp)
    }

    private fun pickFolderForClassicShuffle() {
        CustomMedia.showFolderPicker(
            this,
            CustomMedia.SCOPE_CLASSIC,
            tr("Choose background folder to shuffle", "Karıştırılacak arka plan klasörünü seçin"),
            { dir ->
                invalidateThumb("folder_classic")
                Profiles.homePrefs(this).edit().putString("wallpaper", MainActivity.FOLDER_SHUFFLE_WALL_KEY).apply()
                rebuildMainRows()
                showStatusMsg(
                    tr(
                        "Folder shuffle enabled: " + dir!!.getName(),
                        "Klasör karıştırma etkinleştirildi: " + dir.getName()
                    )
                )
            }
        )
    }

    private fun folderShuffleClassicRow(checked: Boolean) {
        val hasFolder = CustomMedia.hasWallpaperShuffleFolder(this, CustomMedia.SCOPE_CLASSIC)
        val baseTitle = tr("Folder shuffle", "Klasör karıştırma")

        val r = LinearLayout(this)
        r.setOrientation(LinearLayout.HORIZONTAL)
        r.setGravity(Gravity.CENTER_VERTICAL)
        r.setFocusable(true)
        r.setClickable(true)
        r.setLongClickable(true)
        r.setPadding(u(ROW_INSET.toFloat()), u(6f), u(ROW_INSET.toFloat()), u(6f))

        val bg = GradientDrawable()
        bg.setCornerRadius(u(18f).toFloat())
        bg.setColor(Ui.ROW)
        r.setBackground(bg)

        val tw = u(46f)
        val th = u(26f)
        val thumb = ImageView(this)
        thumb.setScaleType(ImageView.ScaleType.CENTER_CROP)
        if (hasFolder) {
            bindCustomThumbAsync(
                thumb,
                "folder_classic",
                tw * 2,
                th * 2,
                { app -> CustomMedia.getNextShuffledFolderBitmap(app, CustomMedia.SCOPE_CLASSIC, tw * 2, th * 2, false)!! }
            )
        } else {
            thumb.setImageBitmap(buildPlaceholderThumb(tw * 2, th * 2))
        }
        val trad = u(5.5f).toFloat()
        thumb.setOutlineProvider(object : ViewOutlineProvider() {
            public override fun getOutline(v: View, o: Outline) {
                o.setRoundRect(0, 0, v.getWidth(), v.getHeight(), trad)
            }
        })
        thumb.setClipToOutline(true)
        val thlp = LinearLayout.LayoutParams(tw, th)
        thlp.rightMargin = u(12f)
        r.addView(thumb, thlp)

        val l = TextView(this)
        l.setText(baseTitle)
        l.setTextColor(Ui.FOCUS)
        l.setTypeface(Ui.font(this, "semibold"))
        Ui.textSize(l, 14f)
        l.setSingleLine(true)
        l.setEllipsize(TextUtils.TruncateAt.END)
        r.addView(l, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        if (hasFolder) bindFolderSummary(l, baseTitle, CustomMedia.SCOPE_CLASSIC)

        val cs = u(17f)
        val mark = ImageView(this)
        if (checked) {
            mark.setImageBitmap(Glyphs.get("check", cs, Color.WHITE))
        }
        r.addView(mark, LinearLayout.LayoutParams(cs, cs))

        r.setOnFocusChangeListener({ view, has ->
            if (has) {
                inRows = true
                updateSidebarStyles()
                updateHintText(false)
            }
            bg.setColor(if (has) Ui.FOCUS else Ui.ROW)
            l.setTextColor(if (has) Ui.INK else Ui.FOCUS)
            if (checked) {
                mark.setImageBitmap(Glyphs.get("check", cs, if (has) Ui.INK else Color.WHITE))
            }
            focusRow(view, has)
        })

        r.setOnClickListener({ view ->
            if (!CustomMedia.hasWallpaperShuffleFolder(this, CustomMedia.SCOPE_CLASSIC)) {
                pickFolderForClassicShuffle()
                return@setOnClickListener
            }
            if (!checked) {
                val opts = arrayOf<String>(tr("Use folder shuffle background", "Klasör karıştırma arka planını kullan"), tr("Choose folder…", "Klasör seç…"))
                dialog(tr("Folder shuffle", "Klasör karıştırma"))
                    .setItems(opts, { d, which ->
                        if (which == 0) {
                            Profiles.homePrefs(this).edit().putString("wallpaper", MainActivity.FOLDER_SHUFFLE_WALL_KEY).apply()
                            rebuildMainRows()
                        } else {
                            pickFolderForClassicShuffle()
                        }
                    })
                    .show()
            } else {
                pickFolderForClassicShuffle()
            }
        })

        r.setOnLongClickListener({ view ->
            pickFolderForClassicShuffle()
            true
        })

        val lp = LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            u(40f)
        )
        lp.bottomMargin = u(5f)
        list!!.addView(r, lp)
    }

    private fun subMenuLockScreenSettings() {
        mainHeadView.setText(tr("Lock screen settings", "Kilit ekranı ayarları"))
        backSubMenuRow()

        section(tr("LOCK SCREEN OPTIONS", "KİLİT EKRANI SEÇENEKLERİ"))
        row(
            tr("Clock position", "Saat konumu"),
            { Scenes.lockClockPosLabel(this) },
            {
                Scenes.cycleLockClockPos(this)
                refreshAll()
            }
        )
        row(
            tr("Auto-launch Lock Screen when idle", "Boşta kaldığında Kilit Ekranını otomatik başlat"),
            { Scenes.lockIdleLabel(this) },
            {
                Scenes.cycleLockIdleMinutes(this)
                refreshAll()
            }
        )
        row(
            tr("Each wallpaper stays", "Her duvar kağıdı süresi"),
            { Scenes.getStaySeconds(this).toString() + tr(" seconds", " saniye") },
            {
                Scenes.cycleStaySeconds(this)
                refreshAll()
            }
        )
        row(
            tr("Preview Lock Screen now", "Kilit Ekranını şimdi önizle"),
            { "›" },
            { MainActivity.triggerLockScreen(this) }
        )

        section(tr("NIGHT SCENES", "GECE SAHNELERİ"))
        for (spec in Scenes.ALL) {
            lockSceneCheckRow(spec.id, spec.title(this), spec.bgAsset)
        }

        section(tr("CLASSIC WALLPAPERS", "KLASİK DUVAR KAĞITLARI"))
        for (i in Scenes.CLASSIC_PHOTOS.indices) {
            val photoFile = Scenes.CLASSIC_PHOTOS[i][0]
            val id = "photo:" + photoFile
            val label = I18n.s(this, Scenes.CLASSIC_PHOTOS[i][1], Scenes.CLASSIC_PHOTOS[i][2])
            lockSceneCheckRow(id, label, "backgrounds/" + photoFile)
        }
        val gradIds = arrayOf<String>("aurora", "midnight", "sunset", "ocean", "graphite")
        for (gid in gradIds) {
            val gspec = Scenes.byId(gid)
            lockSceneCheckRow(gid, gspec.title(this), null)
        }

        section(tr("CUSTOM & FOLDER SHUFFLE", "ÖZEL GÖRSEL VE KLASÖR KARIŞTIRMA"))
        lockCustomImageRow()
        lockFolderShuffleRow()

        infoNote(
            tr(
                "On the Lock Screen, only Clock, Date, and Greeting are shown above your selected backgrounds. Pressing any remote button returns to where you were before.",
                "Kilit Ekranında yalnızca seçilen arka planların üzerinde Saat, Tarih ve Karşılama gösterilir. Kumandadaki herhangi bir tuşa basmak kaldığınız yere geri döner."
            )
        )
    }

    private fun lockSceneCheckRow(id: String, titleText: String?, assetPath: String?) {
        val r = LinearLayout(this)
        r.setOrientation(LinearLayout.HORIZONTAL)
        r.setGravity(Gravity.CENTER_VERTICAL)
        r.setFocusable(true)
        r.setClickable(true)
        r.setPadding(u(ROW_INSET.toFloat()), u(6f), u(ROW_INSET.toFloat()), u(6f))

        val bg = GradientDrawable()
        bg.setCornerRadius(u(18f).toFloat())
        bg.setColor(Ui.ROW)
        r.setBackground(bg)

        val tw = u(46f)
        val th = u(26f)
        val thumb = ImageView(this)
        thumb.setScaleType(ImageView.ScaleType.CENTER_CROP)
        if (assetPath != null && !assetPath.isEmpty()) {
            bindAssetThumbAsync(thumb, assetPath, tw * 2, th * 2)
        } else {
            val tbmp = MainActivity.makeWallpaperBase(id)
            if (tbmp != null) thumb.setImageBitmap(tbmp)
        }
        val trad = u(5.5f).toFloat()
        thumb.setOutlineProvider(object : ViewOutlineProvider() {
            public override fun getOutline(v: View, o: Outline) {
                o.setRoundRect(0, 0, v.getWidth(), v.getHeight(), trad)
            }
        })
        thumb.setClipToOutline(true)
        val thlp = LinearLayout.LayoutParams(tw, th)
        thlp.rightMargin = u(12f)
        r.addView(thumb, thlp)

        val l = TextView(this)
        l.setText(titleText)
        l.setTextColor(Ui.FOCUS)
        l.setTypeface(Ui.font(this, "semibold"))
        Ui.textSize(l, 14f)
        l.setSingleLine(true)
        r.addView(l, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))

        val cs = u(20f)
        val check = ImageView(this)
        val updateCheck = Runnable {
            val on = sceneChecked(id, true)
            if (on) {
                check.setImageBitmap(Glyphs.get("check_on", cs, Color.WHITE))
            } else {
                check.setImageBitmap(Glyphs.get(if (r.isFocused()) "check_off_dark" else "check_off", cs, Color.WHITE))
            }
        }
        updateCheck.run()
        refreshers.add(updateCheck)
        r.addView(check, LinearLayout.LayoutParams(cs, cs))

        r.setOnFocusChangeListener({ view, has ->
            if (has) {
                inRows = true
                updateSidebarStyles()
                updateHintText(false)
            }
            bg.setColor(if (has) Ui.FOCUS else Ui.ROW)
            l.setTextColor(if (has) Ui.INK else Ui.FOCUS)
            updateCheck.run()
            focusRow(view, has)
        })

        r.setOnClickListener({ view ->
            if (!Scenes.toggleLockScene(this, id)) {
                showStatusMsg(tr("One wallpaper has to stay on.", "En az bir duvar kağıdı açık kalmalıdır."))
            } else {
                showStatusMsg(null)
            }
            refreshAll()
        })

        val lp = LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            u(40f)
        )
        lp.bottomMargin = u(5f)
        list!!.addView(r, lp)
    }

    private fun pickCustomLockWallpaper() {
        CustomMedia.showWallpaperPicker(
            this,
            tr("Choose Lock Screen image", "Kilit Ekranı görseli seçin"),
            CustomMedia.SCOPE_LOCK,
            0,
            { saved ->
                if (saved) {
                    invalidateThumb("custom_lock")
                    Scenes.enableLockScene(this, Scenes.LOCK_CUSTOM_ID, true)
                    rebuildMainRows()
                    showStatusMsg(tr("Custom Lock Screen image updated.", "Özel Kilit Ekranı görseli güncellendi."))
                }
            }
        )
    }

    private fun lockCustomImageRow() {
        val cid = Scenes.LOCK_CUSTOM_ID
        val hasCustom = CustomMedia.hasCustomLockWallpaper(this)
        val r = LinearLayout(this)
        r.setOrientation(LinearLayout.HORIZONTAL)
        r.setGravity(Gravity.CENTER_VERTICAL)
        r.setFocusable(true)
        r.setClickable(true)
        r.setLongClickable(true)
        r.setPadding(u(ROW_INSET.toFloat()), u(6f), u(ROW_INSET.toFloat()), u(6f))

        val bg = GradientDrawable()
        bg.setCornerRadius(u(18f).toFloat())
        bg.setColor(Ui.ROW)
        r.setBackground(bg)

        val tw = u(46f)
        val th = u(26f)
        val thumb = ImageView(this)
        thumb.setScaleType(ImageView.ScaleType.CENTER_CROP)
        if (hasCustom) {
            bindCustomThumbAsync(
                thumb,
                "custom_lock",
                tw * 2,
                th * 2,
                { app -> CustomMedia.wallpaperThumb(app, CustomMedia.SCOPE_LOCK, 0, tw * 2, th * 2)!! }
            )
        } else {
            thumb.setImageBitmap(buildPlaceholderThumb(tw * 2, th * 2))
        }
        val trad = u(5.5f).toFloat()
        thumb.setOutlineProvider(object : ViewOutlineProvider() {
            public override fun getOutline(v: View, o: Outline) {
                o.setRoundRect(0, 0, v.getWidth(), v.getHeight(), trad)
            }
        })
        thumb.setClipToOutline(true)
        val thlp = LinearLayout.LayoutParams(tw, th)
        thlp.rightMargin = u(12f)
        r.addView(thumb, thlp)

        val l = TextView(this)
        l.setText(tr("Custom image", "Özel görsel"))
        l.setTextColor(Ui.FOCUS)
        l.setTypeface(Ui.font(this, "semibold"))
        Ui.textSize(l, 14f)
        l.setSingleLine(true)
        r.addView(l, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))

        val cs = u(20f)
        val check = ImageView(this)
        val updateCheck = Runnable {
            val on = sceneChecked(cid, true)
            if (on) {
                check.setImageBitmap(Glyphs.get("check_on", cs, Color.WHITE))
            } else {
                check.setImageBitmap(Glyphs.get(if (r.isFocused()) "check_off_dark" else "check_off", cs, Color.WHITE))
            }
        }
        updateCheck.run()
        refreshers.add(updateCheck)
        r.addView(check, LinearLayout.LayoutParams(cs, cs))

        r.setOnFocusChangeListener({ view, has ->
            if (has) {
                inRows = true
                updateSidebarStyles()
                updateHintText(false)
            }
            bg.setColor(if (has) Ui.FOCUS else Ui.ROW)
            l.setTextColor(if (has) Ui.INK else Ui.FOCUS)
            updateCheck.run()
            focusRow(view, has)
        })

        r.setOnClickListener({ view ->
            if (!CustomMedia.hasCustomLockWallpaper(this)) {
                pickCustomLockWallpaper()
                return@setOnClickListener
            }
            val enabled = Scenes.isLockSceneEnabled(this, cid)
            val opts = if (enabled)
                arrayOf<String>(tr("Choose image…", "Görsel seç…"), tr("Turn off Custom image", "Özel görseli kapat"))
            else
                arrayOf<String>(tr("Turn on Custom image", "Özel görseli aç"), tr("Choose image…", "Görsel seç…"))
            dialog(tr("Custom image", "Özel görsel"))
                .setItems(opts, { d, which ->
                    if (enabled) {
                        if (which == 0)
                            pickCustomLockWallpaper()
                        else {
                            Scenes.toggleLockScene(this, cid)
                            rebuildMainRows()
                        }
                    } else {
                        if (which == 0) {
                            Scenes.enableLockScene(this, cid, true)
                            rebuildMainRows()
                        } else {
                            pickCustomLockWallpaper()
                        }
                    }
                })
                .show()
        })
        r.setOnLongClickListener({ view ->
            pickCustomLockWallpaper()
            true
        })

        val lp = LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            u(40f)
        )
        lp.bottomMargin = u(5f)
        list!!.addView(r, lp)
    }

    private fun pickLockFolderShuffle() {
        CustomMedia.showFolderPicker(
            this,
            CustomMedia.SCOPE_LOCK,
            tr("Choose Lock Screen folder to shuffle", "Karıştırılacak Kilit Ekranı klasörünü seçin"),
            { dir ->
                invalidateThumb("folder_lock")
                Scenes.enableLockScene(this, Scenes.LOCK_FOLDER_SHUFFLE_ID, true)
                rebuildMainRows()
                showStatusMsg(
                    tr(
                        "Lock Screen folder shuffle enabled: " + dir!!.getName(),
                        "Kilit Ekranı klasör karıştırma etkinleştirildi: " + dir.getName()
                    )
                )
            }
        )
    }

    private fun lockFolderShuffleRow() {
        val fid = Scenes.LOCK_FOLDER_SHUFFLE_ID
        val hasFolder = CustomMedia.hasWallpaperShuffleFolder(this, CustomMedia.SCOPE_LOCK)
        val baseTitle = tr("Folder shuffle", "Klasör karıştırma")

        val r = LinearLayout(this)
        r.setOrientation(LinearLayout.HORIZONTAL)
        r.setGravity(Gravity.CENTER_VERTICAL)
        r.setFocusable(true)
        r.setClickable(true)
        r.setLongClickable(true)
        r.setPadding(u(ROW_INSET.toFloat()), u(6f), u(ROW_INSET.toFloat()), u(6f))

        val bg = GradientDrawable()
        bg.setCornerRadius(u(18f).toFloat())
        bg.setColor(Ui.ROW)
        r.setBackground(bg)

        val tw = u(46f)
        val th = u(26f)
        val thumb = ImageView(this)
        thumb.setScaleType(ImageView.ScaleType.CENTER_CROP)
        if (hasFolder) {
            bindCustomThumbAsync(
                thumb,
                "folder_lock",
                tw * 2,
                th * 2,
                { app -> CustomMedia.getNextShuffledFolderBitmap(app, CustomMedia.SCOPE_LOCK, tw * 2, th * 2, false)!! }
            )
        } else {
            thumb.setImageBitmap(buildPlaceholderThumb(tw * 2, th * 2))
        }
        val trad = u(5.5f).toFloat()
        thumb.setOutlineProvider(object : ViewOutlineProvider() {
            public override fun getOutline(v: View, o: Outline) {
                o.setRoundRect(0, 0, v.getWidth(), v.getHeight(), trad)
            }
        })
        thumb.setClipToOutline(true)
        val thlp = LinearLayout.LayoutParams(tw, th)
        thlp.rightMargin = u(12f)
        r.addView(thumb, thlp)

        val l = TextView(this)
        l.setText(baseTitle)
        l.setTextColor(Ui.FOCUS)
        l.setTypeface(Ui.font(this, "semibold"))
        Ui.textSize(l, 14f)
        l.setSingleLine(true)
        l.setEllipsize(TextUtils.TruncateAt.END)
        r.addView(l, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        if (hasFolder) bindFolderSummary(l, baseTitle, CustomMedia.SCOPE_LOCK)

        val cs = u(20f)
        val check = ImageView(this)
        val updateCheck = Runnable {
            val on = sceneChecked(fid, true)
            if (on) {
                check.setImageBitmap(Glyphs.get("check_on", cs, Color.WHITE))
            } else {
                check.setImageBitmap(Glyphs.get(if (r.isFocused()) "check_off_dark" else "check_off", cs, Color.WHITE))
            }
        }
        updateCheck.run()
        refreshers.add(updateCheck)
        r.addView(check, LinearLayout.LayoutParams(cs, cs))

        r.setOnFocusChangeListener({ view, has ->
            if (has) {
                inRows = true
                updateSidebarStyles()
                updateHintText(false)
            }
            bg.setColor(if (has) Ui.FOCUS else Ui.ROW)
            l.setTextColor(if (has) Ui.INK else Ui.FOCUS)
            updateCheck.run()
            focusRow(view, has)
        })

        r.setOnClickListener({ view ->
            if (!CustomMedia.hasWallpaperShuffleFolder(this, CustomMedia.SCOPE_LOCK)) {
                pickLockFolderShuffle()
                return@setOnClickListener
            }
            val enabled = Scenes.isLockSceneEnabled(this, fid)
            val opts = if (enabled)
                arrayOf<String>(tr("Choose folder…", "Klasör seç…"), tr("Turn off Folder shuffle", "Klasör karıştırmayı kapat"))
            else
                arrayOf<String>(tr("Turn on Folder shuffle", "Klasör karıştırmayı aç"), tr("Choose folder…", "Klasör seç…"))
            dialog(tr("Folder shuffle", "Klasör karıştırma"))
                .setItems(opts, { d, which ->
                    if (enabled) {
                        if (which == 0)
                            pickLockFolderShuffle()
                        else {
                            Scenes.toggleLockScene(this, fid)
                            rebuildMainRows()
                        }
                    } else {
                        if (which == 0) {
                            Scenes.enableLockScene(this, fid, true)
                            rebuildMainRows()
                        } else {
                            pickLockFolderShuffle()
                        }
                    }
                })
                .show()
        })
        r.setOnLongClickListener({ view ->
            pickLockFolderShuffle()
            true
        })

        val lp = LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            u(40f)
        )
        lp.bottomMargin = u(5f)
        list!!.addView(r, lp)
    }

    private fun classicPhotoRow(label: String?, assetPath: String, checked: Boolean, onClick: Runnable) {
        val r = LinearLayout(this)
        r.setOrientation(LinearLayout.HORIZONTAL)
        r.setGravity(Gravity.CENTER_VERTICAL)
        r.setFocusable(true)
        r.setClickable(true)
        r.setPadding(u(ROW_INSET.toFloat()), u(6f), u(ROW_INSET.toFloat()), u(6f))

        val bg = GradientDrawable()
        bg.setCornerRadius(u(18f).toFloat())
        bg.setColor(Ui.ROW)
        r.setBackground(bg)

        val tw = u(46f)
        val th = u(26f)
        val thumb = ImageView(this)
        thumb.setScaleType(ImageView.ScaleType.CENTER_CROP)
        bindAssetThumbAsync(thumb, assetPath, tw * 2, th * 2)
        val trad = u(5.5f).toFloat()
        thumb.setOutlineProvider(object : ViewOutlineProvider() {
            public override fun getOutline(v: View, o: Outline) {
                o.setRoundRect(0, 0, v.getWidth(), v.getHeight(), trad)
            }
        })
        thumb.setClipToOutline(true)
        val thlp = LinearLayout.LayoutParams(tw, th)
        thlp.rightMargin = u(12f)
        r.addView(thumb, thlp)

        val l = TextView(this)
        l.setText(label)
        l.setTextColor(Ui.FOCUS)
        l.setTypeface(Ui.font(this, "semibold"))
        Ui.textSize(l, 14f)
        l.setSingleLine(true)
        r.addView(l, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))

        val cs = u(17f)
        val mark = ImageView(this)
        if (checked) {
            mark.setImageBitmap(Glyphs.get("check", cs, Color.WHITE))
        }
        r.addView(mark, LinearLayout.LayoutParams(cs, cs))

        r.setOnFocusChangeListener({ view, has ->
            if (has) {
                inRows = true
                updateSidebarStyles()
                updateHintText(false)
            }
            bg.setColor(if (has) Ui.FOCUS else Ui.ROW)
            l.setTextColor(if (has) Ui.INK else Ui.FOCUS)
            if (checked) {
                mark.setImageBitmap(Glyphs.get("check", cs, if (has) Ui.INK else Color.WHITE))
            }
            focusRow(view, has)
        })
        r.setOnClickListener({ view -> onClick.run() })

        val lp = LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            u(40f)
        )
        lp.bottomMargin = u(5f)
        list!!.addView(r, lp)
    }

    fun interface Value {
        fun get(): String
    }

    /** Standard value/cycle row (.srow in couch-tv): bold label on left, muted value on right. */
    fun row(label: String?, value: Value, action: Runnable): View {
        val r = LinearLayout(this)
        r.setOrientation(LinearLayout.HORIZONTAL)
        r.setGravity(Gravity.CENTER_VERTICAL)
        r.setFocusable(true)
        r.setClickable(true)
        r.setPadding(u(ROW_INSET.toFloat()), u(4f), u(ROW_INSET.toFloat()), u(4f))
        r.setMinimumHeight(u(34f))
        r.setBaselineAligned(false)

        val bg = GradientDrawable()
        bg.setCornerRadius(u(18f).toFloat())
        bg.setColor(Ui.ROW)
        r.setBackground(bg)

        val l = TextView(this)
        l.setText(label)
        l.setTextColor(Ui.FOCUS)
        l.setIncludeFontPadding(false)
        styleTitle(l, false)
        l.setMaxLines(2)
        l.setEllipsize(TextUtils.TruncateAt.END)
        r.addView(l, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))

        val v = TextView(this)
        v.setTextColor(-0x7b000001)
        v.setTypeface(Ui.font(this, "regular"))
        v.setIncludeFontPadding(false)
        Ui.textSize(v, 17.5f)
        v.setMaxLines(2)
        v.setEllipsize(TextUtils.TruncateAt.END)
        val vlp = LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT,
            ViewGroup.LayoutParams.WRAP_CONTENT
        )
        vlp.leftMargin = u(10f)
        r.addView(v, vlp)

        val inlinePaint = android.text.TextPaint(v.getPaint())
        val labelWidth = l.getPaint().measureText(label)
        val maxValueWidth = u(185f)
        val valueGap = u(10f)
        val lineGap = u(2f)
        val refresh = Runnable {
            try {
                v.setText(value.get())
            } catch (ignored: Throwable) {
                v.setText("")
            }

            val rendered = v.getText().toString().trim({ it <= ' ' })
            val arrow = rendered.endsWith("›")
            if (arrow) v.setText(rendered.substring(0, rendered.length - 1).trim({ it <= ' ' }))
            var chevron: BitmapDrawable? = null
            if (arrow) {
                chevron = BitmapDrawable(getResources(), Glyphs.get("chevron", u(25f), Color.WHITE))
                chevron.setBounds(0, 0, u(25f), u(25f))
            }
            v.setCompoundDrawables(null, null, chevron, null)
            v.setCompoundDrawableTintList(
                android.content.res.ColorStateList.valueOf(
                    if (r.isFocused()) 0x66000000 else 0x66FFFFFF
                )
            )
            // Move a long localized value below its title instead of truncating both columns.
            val valueWidth = inlinePaint.measureText(v.getText().toString()) + (if (arrow) u(25f) else 0)
            val stacked = TvGrid.stackSetting(
                labelSpace,
                labelWidth,
                valueWidth,
                valueGap,
                u(70f),
                maxValueWidth
            )
            if (stacked != (r.getOrientation() == LinearLayout.VERTICAL)) {
                r.setOrientation(if (stacked) LinearLayout.VERTICAL else LinearLayout.HORIZONTAL)
                val wrap = ViewGroup.LayoutParams.WRAP_CONTENT
                val full = ViewGroup.LayoutParams.MATCH_PARENT
                l.setLayoutParams(LinearLayout.LayoutParams(if (stacked) full else 0, wrap, (if (stacked) 0 else 1).toFloat()))
                vlp.width = if (stacked) full else wrap
                vlp.leftMargin = if (stacked) 0 else valueGap
                vlp.topMargin = if (stacked) lineGap else 0
                v.setLayoutParams(vlp)
                Ui.type(v, "regular", if (stacked) 13.5f else 17.5f)
                val pad = u((if (stacked) 8 else 4).toFloat())
                r.setPadding(u(ROW_INSET.toFloat()), pad, u(ROW_INSET.toFloat()), pad)
            }
        }
        refresh.run()
        refreshers.add(refresh)

        r.setOnFocusChangeListener({ view, has ->
            if (has) {
                inRows = true
                updateSidebarStyles()
                updateHintText(false)
            }
            bg.setColor(if (has) Ui.FOCUS else Ui.ROW)
            l.setTextColor(if (has) Ui.INK else Ui.FOCUS)
            styleTitle(l, has)
            v.setTextColor(if (has) -0x78000000 else -0x7b000001)
            v.setCompoundDrawableTintList(
                android.content.res.ColorStateList.valueOf(
                    if (has) 0x66000000 else 0x66FFFFFF
                )
            )
            focusRow(view, has)
        })
        r.setOnClickListener({ view ->
            action.run()
            refreshAll()
        })

        val lp = LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT
        )
        lp.bottomMargin = u(6f)
        list!!.addView(r, lp)
        return r
    }

    /** Double-line row: 1st line is bold title (e.g. key name), 2nd line is muted subtitle (e.g. remapped functions). */
    fun twoLineRow(label: String, subValue: Value, action: Runnable): View {
        val r = LinearLayout(this)
        r.setOrientation(LinearLayout.HORIZONTAL)
        r.setGravity(Gravity.CENTER_VERTICAL)
        r.setFocusable(true)
        r.setClickable(true)
        r.setPadding(u(ROW_INSET.toFloat()), u(9f), u(ROW_INSET.toFloat()), u(9f))

        val bg = GradientDrawable()
        bg.setCornerRadius(u(18f).toFloat())
        bg.setColor(Ui.ROW)
        r.setBackground(bg)

        val texts = LinearLayout(this)
        texts.setOrientation(LinearLayout.VERTICAL)

        val l = TextView(this)
        l.setText(label)
        l.setTextColor(Ui.FOCUS)
        l.setIncludeFontPadding(false)
        styleTitle(l, false)
        l.setMaxLines(2)
        l.setEllipsize(TextUtils.TruncateAt.END)
        texts.addView(l)

        val v = TextView(this)
        v.setTextColor(Ui.SECONDARY)
        v.setIncludeFontPadding(false)
        Ui.type(v, "regular", 13.5f)
        v.setMaxLines(2)
        v.setEllipsize(TextUtils.TruncateAt.END)
        val vlp = LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT
        )
        vlp.topMargin = u(2f)
        texts.addView(v, vlp)

        r.addView(texts, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))

        val chev = ImageView(this)
        chev.setImageBitmap(Glyphs.get("chevron", u(24f), Color.WHITE))
        chev.setAlpha(0.37f)
        val clp = LinearLayout.LayoutParams(u(27f), u(27f))
        clp.leftMargin = u(10f)
        r.addView(chev, clp)

        val refresh = Runnable {
            try {
                v.setText(subValue.get())
            } catch (ignored: Throwable) {
                v.setText("")
            }
        }
        refresh.run()
        refreshers.add(refresh)

        r.setOnFocusChangeListener({ view, has ->
            if (has) {
                inRows = true
                updateSidebarStyles()
                updateHintText(false)
            }
            bg.setColor(if (has) Ui.FOCUS else Ui.ROW)
            l.setTextColor(if (has) Ui.INK else Ui.FOCUS)
            v.setTextColor(if (has) -0x67000000 else Ui.SECONDARY)
            styleTitle(l, has)
            chev.setColorFilter(if (has) Ui.INK else Color.WHITE)
            focusRow(view, has)
        })
        r.setOnClickListener({ view ->
            action.run()
            refreshAll()
        })

        val lp = LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT
        )
        lp.bottomMargin = u(5f)
        list!!.addView(r, lp)
        return r
    }

    /** Non-focusable info row (.srow.k-info in couch-tv). */
    private fun infoRow(label: String, `val`: String?, subText: String?) {
        val r = LinearLayout(this)
        r.setOrientation(LinearLayout.HORIZONTAL)
        r.setGravity(Gravity.CENTER_VERTICAL)
        r.setPadding(u(ROW_INSET.toFloat()), u(5f), u(ROW_INSET.toFloat()), u(5f))
        r.setMinimumHeight(u(32f))
        r.setBaselineAligned(false)

        val texts = LinearLayout(this)
        texts.setOrientation(LinearLayout.VERTICAL)
        val l = TextView(this)
        l.setText(label)
        l.setTextColor(-0x26000001)
        l.setIncludeFontPadding(false)
        l.setTypeface(Ui.font(this, "medium"))
        Ui.textSize(l, 14.5f)
        texts.addView(l)

        if (subText != null && !subText.isEmpty()) {
            val s = TextView(this)
            s.setText(subText)
            s.setTextColor(-0x7f000001)
            s.setTypeface(Ui.font(this, "regular"))
            Ui.textSize(s, 11.5f)
            texts.addView(s)
        }
        r.addView(texts, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))

        if (`val` != null && !`val`.isEmpty()) {
            val v = TextView(this)
            v.setText(`val`)
            v.setTextColor(Ui.SECONDARY)
            v.setTypeface(Ui.font(this, "medium"))
            Ui.textSize(v, 14f)
            addInfoValue(r, v)
        }

        val lp = LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT
        )
        lp.bottomMargin = u(3f)
        list!!.addView(r, lp)
    }

    private fun infoRowDynamic(label: String, `val`: Value, subText: String?) {
        val r = LinearLayout(this)
        r.setOrientation(LinearLayout.HORIZONTAL)
        r.setGravity(Gravity.CENTER_VERTICAL)
        r.setPadding(u(ROW_INSET.toFloat()), u(5f), u(ROW_INSET.toFloat()), u(5f))
        r.setMinimumHeight(u(32f))
        r.setBaselineAligned(false)

        val texts = LinearLayout(this)
        texts.setOrientation(LinearLayout.VERTICAL)
        val l = TextView(this)
        l.setText(label)
        l.setTextColor(-0x26000001)
        l.setIncludeFontPadding(false)
        l.setTypeface(Ui.font(this, "medium"))
        Ui.textSize(l, 14.5f)
        texts.addView(l)

        if (subText != null && !subText.isEmpty()) {
            val s = TextView(this)
            s.setText(subText)
            s.setTextColor(-0x7f000001)
            s.setTypeface(Ui.font(this, "regular"))
            Ui.textSize(s, 11.5f)
            texts.addView(s)
        }
        r.addView(texts, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))

        val v = TextView(this)
        v.setTextColor(Ui.SECONDARY)
        v.setTypeface(Ui.font(this, "medium"))
        Ui.textSize(v, 14f)
        addInfoValue(r, v)

        val refresh = Runnable {
            try {
                v.setText(`val`.get())
            } catch (ignored: Throwable) {
                v.setText("")
            }
        }
        refresh.run()
        refreshers.add(refresh)

        val lp = LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT
        )
        lp.bottomMargin = u(3f)
        list!!.addView(r, lp)
    }

    private fun addInfoValue(row: LinearLayout, value: TextView) {
        value.setMaxWidth(u(185f))
        value.setMaxLines(2)
        value.setGravity(Gravity.END)
        value.setEllipsize(TextUtils.TruncateAt.END)
        val lp = LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT,
            ViewGroup.LayoutParams.WRAP_CONTENT
        )
        lp.leftMargin = u(10f)
        row.addView(value, lp)
    }

    private fun infoNote(note: String) {
        val t = TextView(this)
        t.setText(note)
        t.setTextColor(-0x77000001)
        t.setTypeface(Ui.font(this, "regular"))
        Ui.textSize(t, 11.5f)
        val lp = LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT
        )
        lp.leftMargin = u(ROW_INSET.toFloat())
        lp.rightMargin = u(ROW_INSET.toFloat())
        lp.topMargin = u(6f)
        lp.bottomMargin = u(4f)
        list!!.addView(t, lp)
    }

    // ================================================================ Key Navigation

    public override fun dispatchKeyEvent(ev: KeyEvent): Boolean {
        MainActivity.navSound(this, ev)
        val k = ev.getKeyCode()
        val down = ev.getAction() == KeyEvent.ACTION_DOWN

        // If a scene row is picked up for moving, Up/Down moves it in the scene list
        if (liftedSceneId != null) {
            if (k == KeyEvent.KEYCODE_DPAD_UP || k == KeyEvent.KEYCODE_DPAD_DOWN) {
                if (down) {
                    moveLiftedScene(if (k == KeyEvent.KEYCODE_DPAD_UP) -1 else 1)
                }
                return true
            }
            if (k == KeyEvent.KEYCODE_BACK || k == KeyEvent.KEYCODE_ESCAPE) {
                if (!down) {
                    liftedSceneId = null
                    rebuildMainRows()
                    focusSceneById(currentSection)
                }
                return true
            }
        }

        // Left and Back pop one level and restore the selection.
        if (inRows) {
            if (k == KeyEvent.KEYCODE_DPAD_UP || k == KeyEvent.KEYCODE_DPAD_DOWN) {
                if (down) {
                    val dir = if ((k == KeyEvent.KEYCODE_DPAD_UP)) -1 else 1
                    val cur = getCurrentFocus()
                    val next = findAdjacentFocusable(list, cur, dir)
                    if (next != null) {
                        next.requestFocus()
                    } else if (dir > 0 && scroller != null && list != null) {
                        scroller!!.smoothScrollTo(0, list!!.getBottom())
                    } else if (dir < 0 && scroller != null) {
                        scroller!!.smoothScrollTo(0, 0)
                    }
                }
                return true
            }
            if (k == KeyEvent.KEYCODE_DPAD_LEFT) {
                if (down) {
                    if (!closeSubMenu()) showSections()
                }
                return true
            }
            if (k == KeyEvent.KEYCODE_BACK || k == KeyEvent.KEYCODE_ESCAPE) {
                if (!down) {
                    if (!closeSubMenu()) showSections()
                }
                return true
            }
        } else {
            if (k == KeyEvent.KEYCODE_DPAD_UP || k == KeyEvent.KEYCODE_DPAD_DOWN) {
                if (down) {
                    val dir = if ((k == KeyEvent.KEYCODE_DPAD_UP)) -1 else 1
                    val cur = getCurrentFocus()
                    val next = findAdjacentFocusable(sideList, cur, dir)
                    if (next != null) {
                        next.requestFocus()
                    }
                }
                return true
            }
            // Right activates the same root item as OK.
            if (k == KeyEvent.KEYCODE_DPAD_RIGHT) {
                if (down && ev.repeatCount == 0) openRootItem(currentSection)
                return true
            }
        }

        return super.dispatchKeyEvent(ev)
    }

    private fun findAdjacentFocusable(container: ViewGroup?, focused: View?, step: Int): View? {
        if (container == null || focused == null) return null
        var curIdx = -1
        for (i in 0 until container.getChildCount()) {
            val child = container.getChildAt(i)
            if (child === focused || isDescendantOf(focused, child)) {
                curIdx = i
                break
            }
        }
        if (curIdx < 0) return null
        var i = curIdx + step
        while (i >= 0 && i < container.getChildCount()) {
            val v = container.getChildAt(i)
            if (v.getVisibility() == View.VISIBLE && v.isFocusable()) {
                return v
            }
            i += step
        }
        return null
    }

    private fun isDescendantOf(target: View?, potentialParent: View): Boolean {
        if (!(potentialParent is ViewGroup)) return false
        var p: android.view.ViewParent? = target!!.getParent()
        while (p != null) {
            if (p === potentialParent) return true
            p = p.getParent()
        }
        return false
    }

    private fun moveLiftedScene(delta: Int) {
        if (liftedSceneId == null || Scenes.CUSTOM_ID == liftedSceneId) return
        if (!Scenes.moveScene(this, liftedSceneId!!, delta)) return
        val keepLifted = liftedSceneId
        rebuildMainRows()
        liftedSceneId = keepLifted
        focusSceneById(keepLifted)
    }

    private fun focusSceneById(sceneId: String?) {
        val tag = "scene:" + sceneId!!
        for (i in 0 until list!!.getChildCount()) {
            val v = list!!.getChildAt(i)
            if (tag == v.getTag()) {
                inRows = true
                v.requestFocus()
                updateSidebarStyles()
                return
            }
        }
        focusFirstRow()
    }

    protected override fun onStart() {
        super.onStart()
        THUMB_HANDLER.removeCallbacks(DROP_THUMBS)
    }

    protected override fun onStop() {
        super.onStop()
        THUMB_HANDLER.removeCallbacks(DROP_THUMBS)
        THUMB_HANDLER.postDelayed(DROP_THUMBS, 5000)
    }

    protected override fun onResume() {
        super.onResume()
        if (inRows && BUTTON_MAPPER == currentSection) {
            rebuildMainRows()
        } else {
            refreshAll()
        }
    }

    protected override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        CustomMedia.onActivityResult(this, requestCode, resultCode, data)
    }

    protected override fun onDestroy() {
        thumbnailJobs.advance()
        ControlPanelOverlay.releaseOwner(this)
        Weather.detach(this)
        CustomMedia.releasePicker(this)
        ButtonMapper.releaseCapture(this)
        super.onDestroy()
    }

    public override fun onRequestPermissionsResult(code: Int, perms: Array<String>, results: IntArray) {
        refreshAll()
    }

    private fun sceneChecked(id: String, lock: Boolean): Boolean {
        if (sceneCheckDepth == 0)
            return if (lock)
                Scenes.isLockSceneEnabled(this, id)
            else
                Scenes.isSceneEnabled(this, id)
        if (lock) {
            if (lockChecks == null) lockChecks = Scenes.getEnabledLockSceneIds(this)
            return lockChecks!!.contains(id)
        }
        if (sceneChecks == null) sceneChecks = Scenes.getEnabledSceneIds(this)
        return sceneChecks!!.contains(id)
    }

    private fun endSceneChecks() {
        if (--sceneCheckDepth == 0) {
            lockChecks = null
            sceneChecks = lockChecks
        }
    }

    fun refreshAll() {
        sceneCheckDepth++
        try {
            for (x in refreshers) x.run()
        } finally
        {
            endSceneChecks()
        }
    }

    fun dialog(title: String): AlertDialog.Builder {
        return TvDialog(this).setTitle(title)
    }

    fun version(): String {
        try {
            return getPackageManager().getPackageInfo(getPackageName(), 0).versionName
        } catch (e: Exception) {
            return "2.1.2"
        }
    }

    // ================================================================ Dialog Helpers

    fun searchCity() {
        val `in` = android.widget.EditText(this)
        `in`.setSingleLine(true)
        `in`.setHint(tr("City name, e.g. Istanbul", "Şehir adı, örn. İstanbul"))
        `in`.setInputType(android.text.InputType.TYPE_CLASS_TEXT or android.text.InputType.TYPE_TEXT_FLAG_CAP_WORDS)
        val pad = u(14f)
        val box = FrameLayout(this)
        box.setPadding(pad, pad / 2, pad, 0)
        box.addView(`in`)
        val dlg = dialog(tr("Choose City", "Şehir Seçin"))
            .setView(box)
            .setPositiveButton(tr("Search", "Ara"), { d, w ->
                val q = `in`.getText().toString().trim({ it <= ' ' })
                if (q.isEmpty()) return@setPositiveButton
                showStatusMsg(tr("Searching…", "Aranıyor…"))
                Thread({
                    var found: List<Weather.Place>?
                    try {
                        found = Weather.search(q)
                    } catch (e: Exception) {
                        found = null
                    }

                    val res = found
                    runOnUiThread({ showCities(q, res) })
                }).start()
            })
            .setNegativeButton(tr("Cancel", "İptal"), null)
            .show()
        Ui.setupDialogEditText(`in`, dlg)
        `in`.requestFocus()
    }

    fun showCities(q: String, res: List<Weather.Place>?) {
        if (isFinishing()) return
        showStatusMsg(null)
        if (res == null) {
            showStatusMsg(tr("Couldn't search. Check the internet connection.", "Arama yapılamadı. İnternet bağlantısını kontrol edin."))
            return
        }
        if (res.isEmpty()) {
            showStatusMsg(tr("No place found for \u201c" + q + "\u201d.", "\u201c" + q + "\u201d için konum bulunamadı."))
            return
        }
        val names = arrayOfNulls<String>(res.size)
        for (i in names.indices) {
            val pl = res.get(i)
            names[i] = if (pl.detail!!.isEmpty()) pl.name else pl.name + "  ·  " + pl.detail
        }
        dialog(tr("Matching places", "Eşleşen konumlar")).setItems(names, { d, w ->
            val picked = res.get(w)
            Weather.setPlace(this, picked)
            rebuildMainRows()
            focusFirstRow()
            showStatusMsg(tr("Location set to " + picked.name + ".", "Konum " + picked.name + " olarak ayarlandı."))
        }).setNegativeButton(tr("Cancel", "İptal"), null).show()
    }

    fun showPresentInfo() {
        if (!com.dmamontov.tvoshome.present.Presenter.enabled(this)) {
            Toast.makeText(this, tr("Turn on Presentation mode first", "Önce Sunum modunu açın"), Toast.LENGTH_SHORT).show()
            return
        }
        com.dmamontov.tvoshome.present.Presenter.ensureRunning(this)
        val box = LinearLayout(this)
        box.setOrientation(LinearLayout.HORIZONTAL)
        box.setGravity(Gravity.CENTER_VERTICAL)
        val pad = u(16f)
        box.setPadding(pad, pad, pad, pad / 2)
        val qr = ImageView(this)
        qr.setImageBitmap(com.dmamontov.tvoshome.present.Presenter.qr(u(110f)))
        qr.setBackgroundColor(Color.WHITE)
        qr.setPadding(u(6f), u(6f), u(6f), u(6f))
        box.addView(qr, LinearLayout.LayoutParams(u(122f), u(122f)))
        val info = TextView(this)
        val pin = com.dmamontov.tvoshome.present.Presenter.pin(this)
        info.setText(
            (
                tr("Open on a phone or computer on the same Wi-Fi:\n\n", "Aynı Wi-Fi ağındaki telefon veya bilgisayarda açın:\n\n") +
                    com.dmamontov.tvoshome.present.Presenter.address() + "\n\n" +
                    tr("Pairing code\n", "Eşleştirme kodu\n") +
                    pin.substring(0, 3) + " " + pin.substring(3)
                )
        )
        info.setTextColor(Color.WHITE)
        info.setTypeface(Ui.font(this, "medium"))
        Ui.textSize(info, 14f)
        info.setPadding(u(18f), 0, 0, 0)
        box.addView(info)
        dialog(tr("Send to this TV", "Bu TV'ye gönder")).setView(box).setPositiveButton(tr("Done", "Tamam"), null).show()
    }

    companion object {

        const val ROOT: String = "root"
        const val LANGUAGE: String = "Language"
        const val LOCATION: String = "Location"
        const val WEATHER: String = "Weather"
        const val LOOK_SCENES: String = "Look and scenes"
        const val APPS: String = "Apps"
        const val PROFILES: String = "Profiles"
        const val CONTROL_PANEL: String = "Control Panel"
        const val BUTTON_MAPPER: String = "Button mapper"
        const val QUICK: String = "Quick buttons"
        const val ADVANCED: String = "Advanced"
        const val ABOUT: String = "About"
        const val SHELF: String = "Top Shelf"
        const val PRESENT: String = "Presentation"
        const val INPUTS: String = "Inputs"
        private const val PORT_PAGE = "input_tile:"
        private const val AIRPLAY_VIDEO = "airplay_video"
        private val CARD_OUTLINE = object : ViewOutlineProvider() {
            override fun getOutline(view: View, outline: Outline) {
                val height = minOf(view.height, view.width * 3 / 5)
                val y = (view.height - height) / 2
                outline.setRoundRect(0, y, view.width, y + height, height * Ui.CARD_RADIUS)
            }
        }
        const val WATCHING: String = "Continue Watching"
        const val HOME: String = "Home"
        const val PERMS: String = "Permissions"
        private const val GUIDE = "permission_guide"
        private const val OPTIMIZE = "tv_optimization"
        private const val SYSTEM_SETTINGS = "system_settings"
        private val SIDEBAR_SECTIONS = arrayOf(
            arrayOf(LOOK_SCENES, "scene"),
            arrayOf(SYSTEM_SETTINGS, "gear"),
            arrayOf(OPTIMIZE, "sliders"),
            arrayOf(GUIDE, "shield"),
            arrayOf(WEATHER, "cloud"),
            arrayOf(APPS, "apps"),
            arrayOf(INPUTS, "hdmi"),
            arrayOf(PROFILES, "person"),
            arrayOf(CONTROL_PANEL, "sliders"),
            arrayOf(BUTTON_MAPPER, "remote"),
            arrayOf(QUICK, "bolt"),
            arrayOf(LANGUAGE, "globe"),
            arrayOf(ADVANCED, "shield"),
            arrayOf(ABOUT, "info")
        )
        private val SCENE_THUMB_CACHE: android.util.LruCache<String, Bitmap> = object : android.util.LruCache<String, Bitmap>(4 * 1024 * 1024) {
            protected override fun sizeOf(key: String, b: Bitmap): Int {
                return b.getAllocationByteCount()
            }
        }

        @Volatile private var thumbnailGeneration: Int = 0
        private var warmedWidth: Int = 0
        private var warmedHeight: Int = 0

        private val THUMB_HANDLER: android.os.Handler = android.os.Handler(android.os.Looper.getMainLooper())
        private val DROP_THUMBS: Runnable = Runnable({ trimThumbnails() })

        @Synchronized fun trimThumbnails() {
            thumbnailGeneration++
            SCENE_THUMB_CACHE.evictAll()
            sPlaceholderThumb = null
        }

        // Eviction and publication must agree on the same generation even when
        // one of the decoder threads finishes just as Settings goes away.
        @Synchronized private fun cacheThumb(key: String, bitmap: Bitmap, generation: Int) {
            if (generation == thumbnailGeneration) SCENE_THUMB_CACHE.put(key, bitmap)
        }

        @Synchronized private fun invalidateThumb(key: String) {
            thumbnailGeneration++
            SCENE_THUMB_CACHE.remove(key)
        }

        private val THUMB_EXEC: java.util.concurrent.ExecutorService = ThumbnailJobs.decoders()

        @Volatile private var sPlaceholderThumb: Bitmap? = null

        // Cached state for async right-side CleanYourTV sub-menus
        private const val CYT_PAGE_SIZE: Int = 40

        /** Preload once for this display size. After a memory trim, populate
         * only the pages the user actually opens. */
        fun prewarmCache(ctx: android.content.Context?) {
            if (ctx == null) return
            val w = Ui.px(ctx, 46f) * 2
            val h = Ui.px(ctx, 26f) * 2
            if (w == warmedWidth && h == warmedHeight) return
            warmedWidth = w
            warmedHeight = h
            val generation = ++thumbnailGeneration
            THUMB_EXEC.execute({
                for (spec in Scenes.ALL) {
                    if (generation != thumbnailGeneration) return@execute
                    if (spec.bgAsset != null && !spec.bgAsset.isEmpty()) getSceneThumb(ctx, spec.bgAsset, w, h, generation)
                }
                for (photo in Scenes.CLASSIC_PHOTOS) {
                    if (generation != thumbnailGeneration) return@execute
                    getSceneThumb(ctx, "backgrounds/" + photo[0], w, h, generation)
                }
            })
        }

        // ================================================================ Row Builders (.shead, .srow)

        private fun getSceneThumb(
            context: android.content.Context?,
            assetPath: String?,
            reqW: Int,
            reqH: Int,
            generation: Int
        ): Bitmap? {
            val key = assetPath + ":" + reqW + "x" + reqH
            val cached = SCENE_THUMB_CACHE.get(key)
            if (cached != null && !cached.isRecycled()) return cached
            val raw = Scenes.loadAssetBitmap(context!!, assetPath, reqW, reqH)
            if (raw != null) {
                val scaled = Bitmap.createScaledBitmap(raw, reqW, reqH, true)
                if (scaled != raw) raw.recycle()
                cacheThumb(key, scaled, generation)
                return scaled
            }
            return null
        }
    }
}
