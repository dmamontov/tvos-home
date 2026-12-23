package com.dmamontov.tvoshome

import android.Manifest
import android.app.Activity
import android.app.AlertDialog
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.GradientDrawable
import android.media.ExifInterface
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.provider.Settings
import android.text.TextUtils
import android.text.format.Formatter
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.ViewGroup
import android.widget.BaseAdapter
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ListView
import android.widget.ProgressBar
import android.widget.TextView
import android.widget.Toast
import java.io.File
import java.io.IOException
import java.util.ArrayList
import java.util.Collections
import java.util.concurrent.ExecutorService
import java.util.concurrent.Future

/** A one-directory-at-a-time browser for the TV remote. */
class FilesActivity : Activity() {
    private var returnToReceive: Boolean = false
    private var receivedName: String? = null
    private val worker: ExecutorService = ThumbnailJobs.serial()
    private var job: Future<*>? = null
    private var sizeJob: Future<*>? = null
    private var sizeGroup: Int = -1
    private var groupSpan: Int = 0
    private var generation: Int = 0
    private var listening: Boolean = false
    private var visible: Boolean = false
    private var busy: Boolean = false
    private var unit: Float = 0.toFloat()
    private lateinit var pane: LinearLayout
    private var artworkKey: String? = null
    private var list: ListView? = null
    private var initialSelection: Int = -1
    private var initialTop: Int = DEFAULT_TOP
    private val history: FolderHistory<Item> = FolderHistory<Item>()
    private var page: Page = Page.STORAGE
    private var shownPage: String? = null
    private var heldApp: Runnable? = null
    private var iconRequest: Runnable? = null
    private var folder: ImageView? = null
    private var photo: ImageView? = null
    private lateinit var title: TextView
    private var trail: TextView? = null
    private lateinit var hint: TextView
    private lateinit var empty: TextView
    private var volume: TvStorage.Place? = null
    private var directory: File? = null
    private var items: List<Item> = emptyList<Item>()
    private var imageIndex: Int = -1
    private var dialog: AlertDialog? = null
    private var afterPermission: Runnable? = null
    private var picked: FileTree.Entry? = null
    private var pickedRoot: File? = null
    private var moving: Boolean = false
    private var inspector: StorageInspector? = null
    private var returningFromAppReview = false
    private var returnReport: StorageInspector? = null

    private val media: BroadcastReceiver = object : BroadcastReceiver() {
        public override fun onReceive(c: Context, intent: Intent) {
            if (!visible) return
            history.clear()
            if (page != Page.STORAGE || !allowed()) return
            val attached = Intent.ACTION_MEDIA_MOUNTED == intent.getAction()
            if (!attached && (inspector?.place?.glyph == "usb" || returnReport?.place?.glyph == "usb")) {
                returnReport = null
                leaveReport()
                return
            }
            if (inspector != null) return
            if (!attached && picked != null) {
                clearPick()
                dismissDialog()
                if (busy) {
                    show(null, null, null)
                    return
                }
                updateHint()
            }
            if (volume == null || (!attached && "usb" == volume!!.glyph)) show(null, null, null)
        }
    }

    private val adapter: BaseAdapter = object : BaseAdapter() {
        override fun getCount(): Int {
            return items.size
        }
        public override fun getItem(position: Int): Item {
            return items.get(position)
        }
        public override fun getItemId(position: Int): Long {
            return position.toLong()
        }
        public override fun getView(position: Int, convertView: View?, parent: ViewGroup): View {
            val row = if (convertView is Row) convertView as Row else Row()
            row.bind(getItem(position))
            return row
        }
    }
    private enum class Page {
        STORAGE, APPS, SYSTEM
    }

    private fun tr(en: String, tr: String): String {
        return I18n.s(this, en, tr)
    }
    private fun dp(v: Float): Int {
        return Math.round(unit * v)
    }

    private fun label(size: Float, face: String, color: Int): TextView {
        val text = TextView(this)
        Ui.type(text, face, size)
        text.setTextColor(color)
        text.setIncludeFontPadding(false)
        text.setEllipsize(TextUtils.TruncateAt.END)
        text.setMaxLines(1)
        return text
    }

    protected override fun onCreate(saved: Bundle?) {
        super.onCreate(saved)
        unit = Ui.unit(this)
        val style = SettingsStyle(this, unit)
        val root = style.root
        folder = style.artwork
        title = style.heading(false)
        title.setMaxWidth(dp(840f))
        pane = LinearLayout(this)
        pane.setOrientation(LinearLayout.VERTICAL)
        pane.setPadding(0, dp(SettingsStyle.LIST_TOP.toFloat()) - dp(8f), 0, 0)
        pane.setClipChildren(false)
        pane.setClipToPadding(false)
        style.pages.addView(pane)

        val content = FrameLayout(this)
        pane.addView(content, LinearLayout.LayoutParams(MATCH, 0, 1f))
        list = ListView(this)
        list!!.setBackgroundColor(Color.TRANSPARENT)
        list!!.setDivider(ColorDrawable(Color.TRANSPARENT))
        list!!.setDividerHeight(dp(SettingsStyle.ROW_GAP.toFloat()))
        list!!.setSelector(ColorDrawable(Color.TRANSPARENT))
        list!!.setPadding(dp(SettingsStyle.LIST_INSET.toFloat()), dp(8f), dp(SettingsStyle.LIST_INSET.toFloat()), dp(8f))
        list!!.setClipChildren(false)
        list!!.setFadingEdgeLength(dp(17f))
        list!!.setClipToPadding(false)
        list!!.setVerticalScrollBarEnabled(false)
        list!!.setOverScrollMode(View.OVER_SCROLL_NEVER)
        list!!.setAdapter(adapter)
        list!!.setOnScrollListener(object : android.widget.AbsListView.OnScrollListener {
            public override fun onScrollStateChanged(view: android.widget.AbsListView, state: Int) {}
            public override fun onScroll(view: android.widget.AbsListView, first: Int, shown: Int, total: Int) {
                if (shown > 0) prepareNearby(first)
            }
        })
        list!!.setOnItemClickListener({ parent, view, position, id -> openItem(position) })
        list!!.setOnItemLongClickListener({ parent, view, position, id -> actions(position) })
        list!!.setOnItemSelectedListener(object : android.widget.AdapterView.OnItemSelectedListener {
            public override fun onItemSelected(parent: android.widget.AdapterView<*>, view: View?, i: Int, id: Long) {
                if (i >= 0 && i < items.size) artwork(items.get(i))
            }
            public override fun onNothingSelected(parent: android.widget.AdapterView<*>) {}
        })
        content.addView(list, FrameLayout.LayoutParams(MATCH, MATCH))
        empty = label(16f, "medium", Ui.SECONDARY)
        empty.setGravity(Gravity.CENTER_VERTICAL)
        empty.setMaxLines(2)
        empty.setPadding(dp(SettingsStyle.ROW_INSET.toFloat()), 0, dp(SettingsStyle.ROW_INSET.toFloat()), 0)
        val emptyPos = FrameLayout.LayoutParams(MATCH, dp(SettingsStyle.ROW_HEIGHT.toFloat()))
        emptyPos.rightMargin = dp(SettingsStyle.LIST_INSET.toFloat())
        emptyPos.leftMargin = emptyPos.rightMargin
        emptyPos.topMargin = dp(8f)
        content.addView(empty, emptyPos)
        list!!.setEmptyView(empty)
        trail = label(11.5f, "medium", -0x47000001)
        trail!!.setSingleLine(true)
        trail!!.setEllipsize(TextUtils.TruncateAt.START)
        trail!!.setPadding(dp(SettingsStyle.ROW_INSET.toFloat()), dp(4f), dp(SettingsStyle.ROW_INSET.toFloat()), dp(4f))
        val foot = LinearLayout.LayoutParams(MATCH, WRAP)
        foot.rightMargin = dp(SettingsStyle.LIST_INSET.toFloat())
        foot.leftMargin = foot.rightMargin
        foot.topMargin = dp(8f)
        pane.addView(trail, foot)
        hint = label(11.5f, "medium", Ui.SECONDARY)
        hint.setSingleLine(true)
        hint.setEllipsize(TextUtils.TruncateAt.MIDDLE)
        hint.setPadding(dp(SettingsStyle.ROW_INSET.toFloat()), 0, dp(SettingsStyle.ROW_INSET.toFloat()), 0)
        val help = LinearLayout.LayoutParams(MATCH, WRAP)
        help.rightMargin = dp(SettingsStyle.LIST_INSET.toFloat())
        help.leftMargin = help.rightMargin
        pane.addView(hint, help)

        photo = ImageView(this)
        photo!!.setScaleType(ImageView.ScaleType.FIT_CENTER)
        photo!!.setBackgroundColor(Color.BLACK)
        photo!!.setVisibility(View.GONE)
        root.addView(photo, FrameLayout.LayoutParams(MATCH, MATCH))
        setContentView(root)
    }

    protected override fun onStart() {
        super.onStart()
        returningFromAppReview = false
        visible = true
        val storage = IntentFilter()
        storage.addAction(Intent.ACTION_MEDIA_MOUNTED)
        storage.addAction(Intent.ACTION_MEDIA_EJECT)
        storage.addAction(Intent.ACTION_MEDIA_UNMOUNTED)
        storage.addAction(Intent.ACTION_MEDIA_REMOVED)
        storage.addAction(Intent.ACTION_MEDIA_BAD_REMOVAL)
        storage.addDataScheme("file")
        if (Build.VERSION.SDK_INT >= 33)
            registerReceiver(media, storage, Context.RECEIVER_NOT_EXPORTED)
        else
            registerReceiver(media, storage)
        listening = true
        refreshFiles()
    }

    // A TV settings panel can be translucent. Returning then skips onStart.
    protected override fun onResume() {
        super.onResume()
        if (returningFromAppReview) {
            returningFromAppReview = false
            refreshFiles()
        }
    }

    private fun refreshFiles() {
        if (!allowed()) {
            history.clear()
            inspector = null
            returnReport = null
        }
        inspector?.let {
            startReport(it.place, it.cleanup, it)
            return
        }
        if (page != Page.STORAGE) {
            showPage(page, null, null, null, false)
        } else if (!allowed()) {
            show(null, null, null)
        } else if (receivedName != null) {
            val downloads = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS)
            val place = TvStorage.Place(downloads, tr("Downloads", "İndirilenler"), "folder")
            show(place, downloads, File(downloads, requireNotNull(receivedName)))
            receivedName = null
            returnToReceive = false
        } else
            show(volume, directory, selectedFile())
    }

    protected override fun onActivityResult(request: Int, result: Int, data: Intent?) {
        super.onActivityResult(request, result, data)
        if (request != RECEIVE) return
        returnToReceive = true
        if (result == Activity.RESULT_OK && data != null) receivedName = data.getStringExtra("received")
        if (visible) refreshFiles()
    }

    protected override fun onStop() {
        visible = false
        returnReport?.dirty = true
        cancelAppHold()
        if (iconRequest != null) folder!!.removeCallbacks(iconRequest)
        artworkKey = null
        dismissDialog()
        afterPermission = null
        cancelJob()
        if (listening) unregisterReceiver(media)
        listening = false
        hideImage()
        super.onStop()
    }

    protected override fun onDestroy() {
        worker.shutdownNow()
        super.onDestroy()
    }

    public override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        if (level >= android.content.ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW && level != android.content.ComponentCallbacks2.TRIM_MEMORY_UI_HIDDEN) history.clear()
    }

    private fun allowed(): Boolean {
        return if (Build.VERSION.SDK_INT >= 30)
            Environment.isExternalStorageManager()
        else
            checkSelfPermission(Manifest.permission.READ_EXTERNAL_STORAGE) == PackageManager.PERMISSION_GRANTED
    }

    private fun access() {
        try {
            if (Build.VERSION.SDK_INT >= 30)
                startActivity(
                    Intent(
                        Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION,
                        Uri.parse("package:" + getPackageName())
                    )
                )
            else
                requestPermissions(arrayOf<String>(Manifest.permission.READ_EXTERNAL_STORAGE), 1)
        } catch (unavailable: RuntimeException) {
            notice()
        }
    }

    public override fun onRequestPermissionsResult(code: Int, permissions: Array<String>, results: IntArray) {
        super.onRequestPermissionsResult(code, permissions, results)
        if (code == 1 && visible && allowed()) show(null, null, null)
        if (code == WRITE && visible && afterPermission != null) {
            val resume = afterPermission
            afterPermission = null
            if (results.size > 0 && results[0] == PackageManager.PERMISSION_GRANTED)
                resume!!.run()
            else
                toast(tr("Write access required", "Yazma izni gerekli"))
        }
    }

    class Item(
        file: File?,
        name: String,
        folder: Boolean,
        bytes: Long,
        modified: Long,
        val kind: Int, // -1 for storage shortcuts and installed applications.

        @field:Volatile var detail: String?,
        val glyph: String,
        val place: TvStorage.Place?,
        val app: InstalledApps.App?
    ) : FileTree.Entry(file, name, folder, bytes, modified), FolderHistory.Row {

        constructor(file: File?, place: TvStorage.Place?, name: String, detail: String, glyph: String, folder: Boolean) : this(file, name, folder, 0, 0, -1, detail, glyph, place, null) {}

        constructor(app: InstalledApps.App, detail: String) : this(null, app.label, false, 0, 0, -1, detail, "apps", null, app) {}

        public override fun key(): String {
            if (file != null) return file.getPath()
            return if (app != null) app.pkg else glyph
        }

        // A fast jump may bind a row before the worker reaches it. Always
        // supply its real localized label on that first frame.
        fun detail(context: Context): String? {
            var value = detail
            if (value == null) {
                value = Formatter.formatFileSize(context, bytes)
                detail = value
            }
            return value
        }
    }

    private fun prepareNearby(first: Int) {
        if ((
            !visible || busy || directory == null || groupSpan <= 0 || first < 0 || first >= items.size ||
                first / groupSpan == sizeGroup || worker.isShutdown()
            )
        )
            return
        sizeGroup = first / groupSpan
        if (sizeJob != null) sizeJob!!.cancel(true)
        val rows = items
        val window = FileTree.window(rows.size, first, groupSpan)
        for (i in (window.ushr(32)).toInt() until window.toInt()) {
            if (rows.get(i).detail == null) {
                sizeJob = worker.submit({ formatSizes(this, rows, window) })
                break
            }
        }
    }

    private fun selectedFile(): File? {
        val position = list!!.getSelectedItemPosition()
        return if (position < 0 || position >= items.size) null else items.get(position).file
    }

    private fun artwork(item: Item?) {
        val report = inspector
        if (report != null) {
            if (item != null && !busy) report.show(folder!!, trail!!, hint, item)
            return
        }
        var glyph = if (item == null || volume == null) "panelFiles" else item.glyph
        if (item != null && item.place != null && "usb" == item.glyph) glyph = "usb"
        if (item != null && item.file == null) glyph = item.glyph
        if ("folder" == glyph) glyph = "panelFiles"
        val app = if (item == null) null else item.app
        val key = if (app == null) glyph else app.pkg + "/" + app.updated
        if (page != Page.STORAGE) {
            trail!!.setText(if (app == null) "" else app.pkg + (if (app.version.isEmpty()) "" else "   ·   " + app.version))
            hint.setText(if (app == null) "" else tr("Hold OK for actions", "İşlemler için OK tuşunu basılı tutun"))
        }
        if (key == artworkKey) return
        if (iconRequest != null) folder!!.removeCallbacks(iconRequest)
        if (artworkKey != null) {
            folder!!.animate().cancel()
            folder!!.setAlpha(.6f)
            folder!!.setScaleX(.95f)
            folder!!.setScaleY(.95f)
            folder!!.animate().alpha(1f).scaleX(1f).scaleY(1f).setDuration(215)
                .setInterpolator(MainActivity.FOCUS_CURVE).start()
        }
        artworkKey = key
        SettingsStyle.styleArtwork(folder, glyph, unit)
        if (app != null) {
            iconRequest = Runnable {
                if (!visible || key != artworkKey) return@Runnable
                worker.execute({
                    val icon = InstalledApps.icon(getPackageManager(), app.pkg, dp(112f))
                    if (icon != null)
                        runOnUiThread({
                            if (visible && key == artworkKey)
                                folder!!.setImageBitmap(icon)
                            else
                                icon.recycle()
                        })
                })
            }
            folder!!.postDelayed(iconRequest, 75)
        }
    }

    private fun header() {
        val home = volume == null
        if (page != Page.STORAGE) {
            title.setTextColor(0x72FFFFFF)
            title.setText(
                if (page == Page.SYSTEM)
                    tr("System apps", "Sistem uygulamaları")
                else
                    tr("Apps", "Uygulamalar")
            )
            trail!!.setVisibility(View.VISIBLE)
            trail!!.setText("")
            hint.setVisibility(View.VISIBLE)
            hint.setText("")
            return
        }
        title.setTextColor(if (home) 0x4BFFFFFF else 0x72FFFFFF)
        title.setText(
            if (home)
                tr("Files", "Dosyalar")
            else if (directory == volume!!.root) volume!!.name else directory!!.getName()
        )
        trail!!.setVisibility(if (home) View.GONE else View.VISIBLE)
        if (!home)
            trail!!.setText((volume!!.name + directory!!.getPath().substring(volume!!.root.getPath().length).replace("/", "  ›  ")))
        updateHint()
    }

    private fun updateHint() {
        hint.setVisibility(if (directory == null && picked == null) View.GONE else View.VISIBLE)
        if (picked == null)
            hint.setText(tr("Hold OK for actions", "İşlemler için OK tuşunu basılı tutun"))
        else
            hint.setText(
                (
                    (
                        if (directory == null)
                            tr("Choose a folder", "Klasör seçin")
                        else
                            tr("Hold OK to paste", "Yapıştırmak için OK tuşunu basılı tutun")
                        ) + "  ·  " + picked!!.name
                    )
            )
    }

    private fun cancelJob() {
        generation++
        initialSelection = -1
        if (sizeJob != null) sizeJob!!.cancel(true)
        sizeJob = null
        sizeGroup = -1
        if (job != null) job!!.cancel(true)
        job = null
        busy = false
    }

    public override fun onWindowFocusChanged(focused: Boolean) {
        super.onWindowFocusChanged(focused)
        if (!focused) cancelAppHold()
        if (focused && list != null) list!!.post(Runnable({ this.focusList() }))
    }

    private fun focusList() {
        if (!visible || busy || initialSelection < 0 || !list!!.hasWindowFocus() || !list!!.isShown()) return
        list!!.requestFocusFromTouch()
        if (initialTop == DEFAULT_TOP)
            list!!.setSelection(initialSelection)
        else
            list!!.setSelectionFromTop(initialSelection, initialTop)
        initialSelection = -1
    }

    // A touch click clears ListView's selected position. Save the actual row and
    // offset before opening a directory, a dialog or a system activity.
    private fun rememberRow(position: Int) {
        val row = list!!.getChildAt(position - list!!.getFirstVisiblePosition())
        initialSelection = position
        initialTop = if (row == null) DEFAULT_TOP else row.getTop() - list!!.getPaddingTop()
    }

    private fun cursor(): FolderHistory.Cursor {
        val index = if (initialSelection >= 0) initialSelection else list!!.getSelectedItemPosition()
        val selected = list!!.getSelectedView()
        val offset = if (initialSelection >= 0)
            initialTop
        else if (selected == null)
            DEFAULT_TOP
        else
            selected.getTop() - list!!.getPaddingTop()
        val key = if (index < 0 || index >= items.size) null else items.get(index).key()
        return FolderHistory.Cursor(key, index, offset)
    }

    private fun show(place: TvStorage.Place?, dir: File?, focus: File?) {
        var key: String? = if (focus == null) null else focus.getPath()
        if (dir == null && returnToReceive) {
            key = "receive"
            returnToReceive = false
        }
        showPage(Page.STORAGE, place, dir, key, false)
    }

    private fun showPage(target: Page, place: TvStorage.Place?, dir: File?, focus: String?, back: Boolean) {
        if (target != Page.STORAGE || dir == null) returnReport = null
        val id = if (target == Page.STORAGE && dir != null) dir.getPath() else target.name
        val same = id == shownPage
        val restorePending = same && initialSelection >= 0
        val previous = cursor()
        if (!same && !back && shownPage != null && !busy && (directory == null || allowed()))
            history.remember(shownPage!!, items, previous)
        val cached = if (back) history.take(id) else null
        dismissDialog()
        afterPermission = null
        cancelJob()
        hideImage()
        if (!same) {
            // A restored list is already in place. Never replay the slide from the
            // previous directory or animate through an empty adapter on Back.
            pane.animate().cancel()
            title.animate().cancel()
            pane.setTranslationX(0f)
            title.setTranslationX(0f)
            pane.setAlpha(1f)
            title.setAlpha(1f)
        }
        page = target
        volume = place
        directory = dir
        header()
        empty.setFocusable(false)
        empty.setOnClickListener(null)
        empty.setBackground(null)
        empty.setTextColor(Ui.SECONDARY)
        val request = generation
        var desired: FolderHistory.Cursor = if (cached != null) cached.cursor else previous
        if (focus != null)
            desired = FolderHistory.Cursor(
                focus,
                desired.position,
                if (cached != null || same) desired.top else DEFAULT_TOP
            )
        else if (!same && cached == null) desired = FolderHistory.Cursor(null, 0, DEFAULT_TOP)
        val initial = desired
        val immediate = cached != null || same
        if (immediate) {
            if (!same)
                display(id, cached!!.rows, initial)
            else if (!items.isEmpty()) {
                val position = initial.resolve(items)
                artwork(items.get(position))
                if (restorePending) {
                    initialSelection = position
                    initialTop = initial.top
                    list!!.post(Runnable({ this.focusList() }))
                }
            }
        } else {
            shownPage = null
            busy = true
            list!!.postDelayed({
                if (!visible || generation != request || !busy) return@postDelayed
                empty.setText(tr("Loading…", "Yükleniyor…"))
                items = emptyList<Item>()
                adapter.notifyDataSetChanged()
            }, 230)
        }

        val previousRows = if (immediate && dir != null) items else null
        val span = 4 + Math.max(10, list!!.getHeight() / Math.max(1, dp((SettingsStyle.ROW_HEIGHT + SettingsStyle.ROW_GAP).toFloat())))
        groupSpan = span
        job = worker.submit({
            val loaded: MutableList<Item>
            try {
                if (target == Page.APPS || target == Page.SYSTEM) {
                    loaded = ArrayList<Item>()
                    for (installed in InstalledApps.list(this, target == Page.SYSTEM))
                        loaded.add(
                            Item(
                                installed,
                                if (installed.enabled)
                                    apkSize(installed)
                                else
                                    tr("Disabled", "Devre dışı")
                            )
                        )
                    if (target == Page.APPS)
                        loaded.add(Item(null, null, tr("System apps", "Sistem uygulamaları"), "", "gear", true))
                } else if (dir == null) {
                    loaded = ArrayList<Item>()
                    val access = allowed()
                    if (access) {
                        for (source in TvStorage.mounted(this)) {
                            val space = if ("folder" == source.glyph)
                                ""
                            else
                                Formatter.formatFileSize(this, source.root.getUsableSpace()) + tr(" free", " boş")
                            loaded.add(Item(source.root, source, source.name, space, source.glyph, true))
                        }
                    } else
                        loaded.add(
                            Item(
                                null,
                                null,
                                tr("Allow storage access", "Depolama erişimine izin ver"),
                                "",
                                "memory",
                                true
                            )
                        )
                    loaded.add(Item(null, null, tr("Apps", "Uygulamalar"), "", "apps", true))
                    if (access) loaded.add(Item(null, null, tr("Receive files", "Dosya al"), "", "receive", true))
                    if (access && NativeCore.READY) {
                        loaded.add(Item(null, null, tr("Storage analysis", "Depolama analizi"), "", "analysis", true))
                        loaded.add(Item(null, null, tr("Junk scan", "Gereksiz dosyaları bul"), "", "cleanup", true))
                    }
                } else {
                    loaded = folderRows(this, place!!.root, dir, previousRows, initial, span)
                }
            } catch (cancelled: InterruptedException) {
                return@submit
            } catch (unavailable: IOException) {
                runOnUiThread({
                    if (generation != request || !visible) return@runOnUiThread
                    busy = false
                    if (target != Page.STORAGE || dir != null)
                        showPage(Page.STORAGE, null, null, null, true)
                    else
                        empty.setText(tr("Storage unavailable", "Depolamaya erişilemiyor"))
                    notice()
                })
                return@submit
            } catch (unavailable: RuntimeException) {
                runOnUiThread({
                    if (generation != request || !visible) return@runOnUiThread
                    busy = false
                    if (target != Page.STORAGE || dir != null)
                        showPage(Page.STORAGE, null, null, null, true)
                    else
                        empty.setText(tr("Storage unavailable", "Depolamaya erişilemiyor"))
                    notice()
                })
                return@submit
            }

            runOnUiThread({
                if (generation != request || !visible) return@runOnUiThread
                busy = false
                // A mount can disappear between OK on Home and this async read.
                // Never use an intent path directly as a browsing root.
                if (target == Page.STORAGE && dir == null && intent.hasExtra(USB_ROOT) && allowed()) {
                    val selected = intent.getStringExtra(USB_ROOT)
                    intent.removeExtra(USB_ROOT)
                    val drive = loaded.firstOrNull { it.glyph == "usb" && it.place?.root?.path == selected }?.place
                    if (drive != null) {
                        show(drive, drive.root, null)
                        return@runOnUiThread
                    }
                    notice()
                }
                if (immediate && !loaded.isEmpty() && sameRows(loaded)) {
                    items = loaded
                    sizeGroup = -1
                    prepareNearby(list!!.getFirstVisiblePosition())
                    return@runOnUiThread
                }
                val where = if (immediate && (!same || focus == null)) cursor() else initial
                display(id, loaded, where)
                if (!back && !immediate && (target != Page.STORAGE || dir != null))
                    SettingsStyle.enterLevel(unit, true, pane, title)
            })
        })
    }

    private fun sameRows(loaded: List<Item>): Boolean {
        if (items === loaded) return true
        if (items.size != loaded.size) return false
        for (i in items.indices) {
            val a = items.get(i)
            val b = loaded.get(i)
            if (a == b) continue
            if ((
                a.key() != b.key() || a.name != b.name ||
                    a.glyph != b.glyph || a.folder != b.folder ||
                    (a.app != null && b.app != null && a.app.updated != b.app.updated)
                )
            )
                return false
            if (a.kind >= 0 && b.kind >= 0 && (a.bytes == b.bytes || a.detail == null)) continue
            if (a.detail(this) != b.detail(this)) return false
        }
        return true
    }

    private fun display(id: String, rows: List<Item>, where: FolderHistory.Cursor) {
        shownPage = id
        items = rows
        sizeGroup = -1
        adapter.notifyDataSetChanged()
        if (rows.isEmpty()) {
            artwork(null)
            empty.setText(
                if (page == Page.STORAGE && directory != null)
                    tr("This folder is empty", "Bu klasör boş")
                else
                    tr("No apps found", "Uygulama bulunamadı")
            )
            if (directory != null) {
                empty.setFocusable(true)
                empty.setBackground(Ui.surface(dp(SettingsStyle.ROW_RADIUS.toFloat()).toFloat(), unit, Color.WHITE, Ui.FOCUS))
                empty.setTextColor(Ui.INK)
                empty.setOnClickListener({ v -> actions(-1) })
                empty.requestFocus()
            }
            return
        }
        initialSelection = where.resolve(rows)
        initialTop = where.top
        artwork(rows.get(initialSelection))
        focusList()
        if (initialSelection >= 0) list!!.post(Runnable({ this.focusList() }))
    }

    private fun apkSize(app: InstalledApps.App): String {
        return if (app.apkBytes > 0) "APK  " + Formatter.formatFileSize(this, app.apkBytes) else ""
    }

    private fun actionName(action: AppAction): String {
        when (action) {
            AppAction.CACHE -> return tr("Clear cache", "Önbelleği temizle")
            AppAction.STOP -> return tr("Force stop", "Zorla durdur")
            AppAction.STARTUP -> return tr("Autostart", "Otomatik başlatma")
            AppAction.INFO -> return tr("App Info", "Uygulama Bilgileri")
            AppAction.UNINSTALL -> return tr("Uninstall", "Kaldır")
            else -> throw AssertionError(action)
        }
    }

    private fun chooseReport(item: Item) {
        // Use the volume list already loaded on the worker. Downloads is a
        // shortcut inside the primary volume and must not be scanned twice.
        val places = items.mapNotNull { it.place }.filter { it.glyph != "folder" }
        val cleanup = item.glyph == "cleanup"
        fun begin(place: TvStorage.Place) {
            history.remember(Page.STORAGE.name, items, cursor())
            startReport(place, cleanup, null)
        }
        when (places.size) {
            0 -> toast(tr("Storage unavailable", "Depolamaya erişilemiyor"))
            1 -> begin(places.first())
            else -> present(TvDialog(this).setTitle(item.name).setRows(places.map { it.name }) { _, index ->
                begin(places[index])
            }.create())
        }
    }

    private fun startReport(place: TvStorage.Place, cleanup: Boolean, previous: StorageInspector?) {
        cancelJob()
        dismissDialog()
        val view = StorageInspector(this, place, cleanup)
        if (previous != null) {
            view.group = previous.group
            view.focus = previous.focus
            view.overviewFocus = previous.overviewFocus
        }
        inspector = view
        val request = generation
        busy = true
        shownPage = null
        title.setTextColor(0x72FFFFFF)
        title.text = view.heading
        artworkKey = null
        folder!!.animate().cancel()
        folder!!.alpha = 1f
        folder!!.scaleX = 1f
        folder!!.scaleY = 1f
        SettingsStyle.styleArtwork(folder, view.key, unit)
        trail!!.visibility = View.VISIBLE
        trail!!.text = place.name
        hint.visibility = View.VISIBLE
        hint.text = tr("Back to cancel", "İptal için Geri")
        items = emptyList()
        empty.text = tr("Scanning storage…", "Depolama taranıyor…")
        empty.isFocusable = false
        adapter.notifyDataSetChanged()
        job = worker.submit {
            val success = try {
                view.load()
                true
            } catch (_: InterruptedException) {
                return@submit
            } catch (_: IOException) {
                false
            } catch (_: RuntimeException) {
                false
            }
            runOnUiThread {
                if (request != generation || inspector !== view || !visible) return@runOnUiThread
                if (success) displayReport(view)
                else {
                    leaveReport()
                    toast(tr("Storage unavailable", "Depolamaya erişilemiyor"))
                }
            }
        }
    }

    private fun displayReport(view: StorageInspector) {
        cancelJob()
        inspector = view
        val rows = view.rows()
        title.text = view.title
        title.setTextColor(0x72FFFFFF)
        trail!!.visibility = View.VISIBLE
        hint.visibility = View.VISIBLE
        artworkKey = null
        display(view.key, rows, FolderHistory.Cursor(null, view.focus, DEFAULT_TOP))
    }

    private fun leaveReport() {
        val key = (inspector ?: returnReport)?.key
        inspector = null
        returnReport = null
        artworkKey = null
        showPage(Page.STORAGE, null, null, key, true)
    }

    private fun inspectItem(view: StorageInspector, position: Int, item: Item) {
        if (item.app != null) {
            view.focus = position
            if (view.group >= StorageReport.APP_CACHE) reviewApp(view, position, item.app)
            else appActions(position, item.app)
            return
        }
        if (item.glyph == "rescan") {
            startReport(view.place, view.cleanup, null)
            return
        }
        if (view.group < 0) {
            val next = StorageInspector.index(item)
            if (next >= StorageReport.APP_CACHE && view.report.count(next) == 0L) {
                toast(view.appNote(next))
                return
            }
            view.overviewFocus = position
            view.focus = 0
            view.group = next
            displayReport(view)
            SettingsStyle.enterLevel(unit, true, pane, title)
            return
        }
        val hit = view.report.rows[view.group].getOrNull(position) ?: return
        view.focus = position
        fun locate(path: String) {
            val file = File(view.place.root, path)
            if (!FileTree.inside(view.place.root, file) || !file.exists() || file == view.place.root) {
                toast(tr("Item changed. Scan again.", "Öğe değişti. Yeniden tarayın."))
                startReport(view.place, view.cleanup, view)
                return
            }
            inspector = null
            view.returnFolder = file.parentFile
            returnReport = view
            shownPage = null
            artworkKey = null
            showPage(Page.STORAGE, view.place, file.parentFile, file.path, false)
        }
        val note = buildString {
            append(view.place.name).append("  ·  ").append(Formatter.formatFileSize(this@FilesActivity, hit.size))
            append("\n").append(hit.relative)
            if (hit.other != null) append("\n\n").append(tr("Identical copy", "Aynı kopya")).append("\n").append(hit.other)
            if (view.group == StorageReport.REMNANTS)
                append("\n\n").append(tr("May contain app data or backups.", "Uygulama verileri veya yedekler içerebilir."))
            append("\n\n").append(tr("Hold OK in the folder for actions.", "İşlemler için klasörde OK tuşunu basılı tutun."))
        }
        val box = TvDialog(this).setTitle(view.title).setMessage(note)
            .setPositiveButton(tr("Show in folder", "Klasörde göster")) { _, _ -> locate(hit.relative) }
            .setNegativeButton(tr("Cancel", "İptal"), null)
        if (hit.other != null) box.setNeutralButton(tr("Other copy", "Diğer kopya")) { _, _ -> locate(hit.other) }
        present(box.create())
    }

    private fun openItem(position: Int) {
        if (busy || position < 0 || position >= items.size) return
        val item = items.get(position)
        if (list!!.isInTouchMode() || item.app != null) rememberRow(position)
        if (inspector != null) {
            inspectItem(inspector!!, position, item)
        } else if (item.app != null) {
            performApp(item.app, AppAction.OPEN)
        } else if (page == Page.APPS) {
            showPage(Page.SYSTEM, null, null, null, false)
        } else if (item.file == null && "apps" == item.glyph) {
            showPage(Page.APPS, null, null, null, false)
        } else if (item.file == null && "memory" == item.glyph) {
            access()
        } else if (item.file == null && (item.glyph == "analysis" || item.glyph == "cleanup")) {
            chooseReport(item)
        } else if (item.file == null) {
            startActivityForResult(Intent(this, ReceiveActivity::class.java), RECEIVE)
        } else if (item.folder) {
            show(if (item.place == null) volume else item.place, item.file, null)
        } else if (item.kind == FileTree.PHOTO) {
            openImage(position)
        } else {
            val uri = SelectedFileProvider.select(volume!!.root, item.file)
            val view = Intent(Intent.ACTION_VIEW)
                .setDataAndType(uri, SelectedFileProvider.typeOf(item.name))
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            // The package installer is responsible for consent. Never install via ADB.
            if (item.kind == FileTree.APK) {
                for (app in getPackageManager().queryIntentActivities(view, 0)) {
                    if (((app.activityInfo.applicationInfo.flags and android.content.pm.ApplicationInfo.FLAG_SYSTEM) != 0 && app.activityInfo.packageName.endsWith("packageinstaller"))) {
                        view.setPackage(app.activityInfo.packageName)
                        break
                    }
                }
            }
            try {
                startActivity(view)
            } catch (unavailable: RuntimeException) {
                notice()
            }
        }
    }

    private fun notice() {
        toast(tr("Unable to open this item", "Bu öğe açılamadı"))
    }

    private fun toast(message: String) {
        Toast.makeText(this, message, Toast.LENGTH_SHORT).show()
    }

    private fun dismissDialog() {
        if (dialog != null) dialog!!.dismiss()
        dialog = null
    }

    private fun present(next: AlertDialog) {
        dismissDialog()
        dialog = next
        next.setOnDismissListener({ d -> if (dialog === next) dialog = null })
        next.show()
    }

    private fun performApp(app: InstalledApps.App?, action: AppAction) {
        if (action == AppAction.STARTUP) {
            showStartup(app)
            return
        }
        if (!InstalledApps.perform(this, app, action)) {
            toast(tr("App unavailable", "Uygulama kullanılamıyor"))
            refreshFiles()
        }
    }

    private fun showStartup(app: InstalledApps.App?) {
        val name = TextUtils.ellipsize(app!!.label, hint.getPaint(), dp(165f).toFloat(), TextUtils.TruncateAt.END)
        val box = TvDialog(this).stackActions()
            .setTitle(actionName(AppAction.STARTUP) + "   ·   " + name)
            .setMessage(tr("Loading…", "Yükleniyor…"))
            .setNegativeButton(tr("Close", "Kapat"), null)
            .setPositiveButton(tr("Restrict background activity", "Arka planı kısıtla"), null)
            .create()
        present(box)
        updateStartup(box, app, null)
    }

    private fun updateStartup(box: AlertDialog, app: InstalledApps.App?, target: AppStartup.Mode?) {
        val request = generation
        val change = box.getButton(AlertDialog.BUTTON_POSITIVE)
        change.setEnabled(false)
        change.setVisibility(View.INVISIBLE)
        box.getButton(AlertDialog.BUTTON_NEGATIVE).requestFocus()
        if (target != null) box.setMessage(tr("Applying…", "Uygulanıyor…"))
        worker.execute({
            var registered: Boolean? = null
            var mode: AppStartup.Mode = AppStartup.Mode.UNKNOWN
            try {
                registered = InstalledApps.registeredAtBoot(getPackageManager(), app!!.pkg)
                mode = InstalledApps.backgroundPolicy(getApplicationContext(), app, target)
            } catch (unavailable: Exception) {
                // A missing connection or an unreadable mode is never treated as permission to run.
            }

            val boot = registered
            val actual = mode
            runOnUiThread({
                if (!visible || request != generation || dialog !== box || !box.isShowing()) return@runOnUiThread
                val status = if (boot == null)
                    tr("Could not check boot registration.", "Başlangıç kaydı kontrol edilemedi.")
                else if (boot)
                    tr("Registered to run when the TV starts.", "TV açıldığında çalışmak üzere kayıtlı.")
                else
                    tr("No boot registration found.", "Başlangıç kaydı bulunamadı.")
                if (actual == AppStartup.Mode.UNKNOWN) {
                    val reason = if (Build.VERSION.SDK_INT < 28)
                        tr("Requires Android 9 or later.", "Android 9 veya üzeri gerekir.")
                    else
                        tr("Cannot verify background activity. Check local ADB.", "Arka plan durumu doğrulanamadı. Yerel ADB bağlantısını kontrol edin.")
                    box.setMessage(status + "\n\n" + reason)
                    change.setVisibility(View.GONE)
                    return@runOnUiThread
                }
                val limited = actual == AppStartup.Mode.RESTRICTED
                val background = if (limited)
                    tr("Background jobs are restricted.", "Arka plan işleri kısıtlı.")
                else
                    tr("Background jobs are allowed.", "Arka plan işlerine izin veriliyor.")
                val note = tr(
                    "This limits background jobs but does not block all launches. Downloads and notifications may be delayed.",
                    "Kısıtlama tüm açılışları engellemez. İndirmeler ve bildirimler gecikebilir."
                )
                box.setMessage(status + "\n" + background + "\n\n" + note)
                if (target != null && target != actual)
                    toast(tr("Android did not apply the change.", "Android değişikliği uygulamadı."))
                change.setText(
                    if (limited)
                        tr("Allow background activity", "Arka plana izin ver")
                    else
                        tr("Restrict background activity", "Arka planı kısıtla")
                )
                change.setOnClickListener({ v ->
                    if (visible && dialog === box && change.isEnabled())
                        updateStartup(box, app, if (limited) AppStartup.Mode.ALLOWED else AppStartup.Mode.RESTRICTED)
                })
                change.setEnabled(true)
                change.setVisibility(View.VISIBLE)
            })
        })
    }

    private fun reviewApp(view: StorageInspector, position: Int, app: InstalledApps.App) {
        val review = view.appReview ?: return
        val request = generation
        val group = view.group
        worker.execute {
            val current = try { review.current(group, app) }
                catch (_: PackageManager.NameNotFoundException) { null }
                catch (_: RuntimeException) { null }
            runOnUiThread {
                if (!visible || !hasWindowFocus() || generation != request || dialog != null ||
                    inspector !== view || view.group != group || items.getOrNull(position)?.app !== app ||
                    (!list!!.isInTouchMode && list!!.selectedItemPosition != position)) return@runOnUiThread
                fun changed() {
                    toast(tr("Item changed. Scan again.", "Öğe değişti. Yeniden tarayın."))
                    startReport(view.place, true, view)
                }
                if (current == null) {
                    changed()
                    return@runOnUiThread
                }
                fun openSettings() {
                    if (!visible || generation != request || inspector !== view || view.group != group) return
                    val fresh = current.app
                    if (!InstalledApps.perform(this, fresh, AppAction.INFO)) {
                        changed()
                        return
                    }
                    returningFromAppReview = true
                    PowerService.focusAppSetting(fresh.label, fresh.pkg) { CleanupApps.matches(group, it) }
                }
                if (group == StorageReport.APP_CACHE) {
                    openSettings()
                    return@runOnUiThread
                }
                val warning = if (group == StorageReport.SPEECH_DATA)
                    tr("Clear data resets all speech settings and voices. Voices may download again.",
                        "Verileri temizlemek tüm sesleri ve ayarları sıfırlar. Sesler yeniden indirilebilir.")
                else tr("Uninstall updates restores the factory version. Android may erase app data and enable the app again.",
                    "Güncellemeleri kaldırmak fabrika sürümünü geri yükler. Android verileri silip uygulamayı yeniden etkinleştirebilir.")
                val box = TvDialog(this).stackActions()
                    .setTitle(view.title)
                    .setMessage(current.app.label + "   ·   " + Formatter.formatShortFileSize(this, current.size) + "\n\n" + warning)
                    .setNegativeButton(tr("Cancel", "İptal"), null)
                    .setPositiveButton(tr("Open app settings", "Uygulama ayarlarını aç")) { d, _ ->
                        if (dialog === d) openSettings()
                    }.create()
                present(box)
                box.getButton(AlertDialog.BUTTON_NEGATIVE).requestFocus()
            }
        }
    }

    private fun appActions(position: Int, app: InstalledApps.App?) {
        val request = generation
        worker.execute({
            val details: InstalledApps.Details
            try {
                details = InstalledApps.Details(this, app!!.pkg)
            } catch (missing: PackageManager.NameNotFoundException) {
                runOnUiThread({
                    if (!visible || request != generation) return@runOnUiThread
                    toast(tr("App unavailable", "Uygulama kullanılamıyor"))
                    refreshFiles()
                })
                return@execute
            } catch (missing: RuntimeException) {
                runOnUiThread({
                    if (!visible || request != generation) return@runOnUiThread
                    toast(tr("App unavailable", "Uygulama kullanılamıyor"))
                    refreshFiles()
                })
                return@execute
            }

            runOnUiThread({
                if ((
                    !visible || !hasWindowFocus() || request != generation || dialog != null ||
                        position >= items.size || app.pkg != items.get(position).key() ||
                        (!list!!.isInTouchMode() && position != list!!.getSelectedItemPosition())
                    )
                )
                    return@runOnUiThread
                if (app.updated != details.app.updated) {
                    refreshFiles()
                    return@runOnUiThread
                }
                rememberRow(position)
                artwork(items.get(position))
                val labels = arrayOfNulls<String>(details.actions.size)
                for (i in labels.indices) {
                    val action = details.actions.get(i)
                    var label = actionName(action)
                    val size = if (action == AppAction.CACHE)
                        details.cache
                    else if (action == AppAction.INFO) details.total else -1
                    if (size >= 0) label += "   ·   " + Formatter.formatFileSize(this, size)
                    labels[i] = label
                }
                showActions(app.label, labels, { which -> performApp(details.app, details.actions.get(which)) })
            })
        })
    }

    private fun actions(position: Int): Boolean {
        val report = inspector
        if (report != null) {
            if (!busy && visible && position in items.indices) inspectItem(report, position, items[position])
            return true
        }
        if (page != Page.STORAGE) {
            if (!visible || busy || position < 0 || position >= items.size) return true
            val app = items.get(position).app
            if (app != null) appActions(position, app)
            return true
        }
        if (!visible || busy || directory == null || imageIndex >= 0 || !allowed()) return false
        val entry = if (position >= 0 && position < items.size && items.get(position).kind >= 0)
            items.get(position)
        else
            null
        if (entry == null && !items.isEmpty()) return false
        val root = volume!!.root
        val dir = directory
        val downloads = (picked == null && entry != null && entry.file == Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS))
        val mask = FileMenu.files(entry != null, entry != null && entry.folder, downloads, picked != null, moving)
        val heading = if (picked == null && entry != null) entry.name else title.getText().toString()
        val labels = arrayOfNulls<String>(Integer.bitCount(mask))
        for (i in labels.indices) labels[i] = fileActionName(FileMenu.at(mask, i))
        showActions(heading, labels, { which ->
            if (dir != directory) return@showActions
            when (FileMenu.at(mask, which)) {
                FileMenu.PASTE, FileMenu.MOVE_HERE -> paste(root, dir)
                FileMenu.CANCEL -> {
                    clearPick()
                    updateHint()
                }
                FileMenu.COPY -> pick(root, entry, false)
                FileMenu.MOVE -> pick(root, entry, true)
                FileMenu.RENAME -> editName(root, dir, entry)
                FileMenu.DELETE -> prepareDelete(root, entry, position)
                FileMenu.CREATE -> editName(root, dir, null)
            }
        })
        return true
    }

    private fun fileActionName(action: Int): String {
        when (action) {
            FileMenu.PASTE -> return tr("Paste here", "Buraya yapıştır")
            FileMenu.MOVE_HERE -> return tr("Move here", "Buraya taşı")
            FileMenu.CANCEL -> return tr("Cancel", "İptal")
            FileMenu.COPY -> return tr("Copy", "Kopyala")
            FileMenu.MOVE -> return tr("Move", "Taşı")
            FileMenu.RENAME -> return tr("Rename", "Yeniden adlandır")
            FileMenu.DELETE -> return tr("Delete", "Sil")
            FileMenu.CREATE -> return tr("New folder", "Yeni klasör")
            else -> throw AssertionError(action)
        }
    }

    private fun showActions(heading: String, labels: Array<String?>, choose: java.util.function.IntConsumer) {
        val shortTitle = TextUtils.ellipsize(heading, hint.getPaint(), dp(240f).toFloat(), TextUtils.TruncateAt.MIDDLE)
        val menu = TvDialog(this).setTitle(shortTitle)
            .setItems(labels.requireNoNulls(), { d, which -> if (visible && dialog === d) choose.accept(which) }).create()
        // Only a fresh press may choose an action. A held OK can keep repeating
        // after the TV has switched the input window from the list to the menu.
        menu.setOnKeyListener(object : android.content.DialogInterface.OnKeyListener {
            var pressed: Boolean = false
            public override fun onKey(d: android.content.DialogInterface, key: Int, e: KeyEvent): Boolean {
                if (!isOk(key)) return false
                if (e.getAction() == KeyEvent.ACTION_DOWN) {
                    if (e.getRepeatCount() != 0) return true
                    pressed = true
                } else if (e.getAction() == KeyEvent.ACTION_UP) {
                    if (!pressed) return true
                    pressed = false
                }
                return false
            }
        })
        present(menu)
    }

    private fun pick(root: File, entry: FileTree.Entry?, move: Boolean) {
        pickedRoot = root
        picked = entry
        moving = move
        updateHint()
        toast(tr("Open the destination folder and hold OK", "Hedef klasörü açın ve OK tuşunu basılı tutun"))
    }

    private fun clearPick() {
        picked = null
        pickedRoot = null
        moving = false
        afterPermission = null
    }

    private fun prepareDelete(root: File, entry: FileTree.Entry?, position: Int) {
        val neighbour = if (position + 1 < items.size)
            items.get(position + 1).file
        else if (position > 0) items.get(position - 1).file else null
        cancelJob()
        val request = generation
        busy = true
        // Avoid flashing a second dialog for small folders. Back stops a slow scan.
        if (entry!!.folder)
            list!!.postDelayed({
                if (!visible || request != generation || !busy) return@postDelayed
                val stop = Runnable { if (request == generation) cancelJob() }
                present(
                    TvDialog(this)
                        .setTitle(tr("Checking folder…", "Klasör kontrol ediliyor…"))
                        .setMessage(entry.name)
                        .setNegativeButton(tr("Cancel", "İptal"), { d, w -> stop.run() })
                        .setOnCancelListener({ d -> stop.run() }).create()
                )
            }, 300)
        job = worker.submit({
            try {
                val plan = FileActions.Deletion(root, entry)
                runOnUiThread({
                    if (!visible || request != generation) return@runOnUiThread
                    busy = false
                    confirmDelete(entry, neighbour, plan)
                })
            } catch (unavailable: IOException) {
                runOnUiThread({
                    if (!visible || request != generation) return@runOnUiThread
                    toast(
                        tr(
                            "Cannot check the contents. Nothing was deleted.",
                            "İçerik kontrol edilemedi. Hiçbir şey silinmedi."
                        )
                    )
                    show(volume, directory, entry.file)
                })
            } catch (unavailable: SecurityException) {
                runOnUiThread({
                    if (!visible || request != generation) return@runOnUiThread
                    toast(tr("Cannot check the contents. Nothing was deleted.", "İçerik kontrol edilemedi. Hiçbir şey silinmedi."))
                    show(volume, directory, entry.file)
                })
            }
        })
    }

    private fun confirmDelete(entry: FileTree.Entry?, neighbour: File?, plan: FileActions.Deletion) {
        val hasContents = entry!!.folder && (plan.files > 0 || plan.folders > 0)
        var message = entry.name
        if (hasContents) {
            message += (
                "\n" + tr("Files", "Dosyalar") + "  " + plan.files + "   ·   " +
                    tr("Subfolders", "Alt klasörler") + "  " + plan.folders + "   ·   " +
                    Formatter.formatFileSize(this, plan.bytes)
                )
            if (plan.includesHidden) message += "\n" + tr("Includes hidden items", "Gizli öğeler dahil")
        } else if (!entry.folder) message += "  ·  " + Formatter.formatFileSize(this, entry.bytes)
        message += "\n" + tr("This cannot be undone.", "Bu işlem geri alınamaz.")
        val confirm = TvDialog(this)
            .setTitle(
                if (hasContents)
                    tr("Delete folder and contents?", "Klasör ve içeriği silinsin mi?")
                else if (entry.folder)
                    tr("Delete folder?", "Klasör silinsin mi?")
                else
                    tr("Delete file?", "Dosya silinsin mi?")
            )
            .setMessage(message)
            .setNegativeButton(tr("Cancel", "İptal"), null)
            .setPositiveButton(tr("Delete", "Sil"), { d, which ->
                if (dialog !== d) return@setPositiveButton
                change(if (hasContents) tr("Deleting…", "Siliniyor…") else null, entry.name, { progress ->
                    plan.delete(progress)
                    neighbour
                })
            }).create()
        present(confirm)
        confirm.getButton(AlertDialog.BUTTON_NEGATIVE).requestFocus()
    }

    private fun editName(root: File, dir: File?, entry: FileTree.Entry?) {
        val input = EditText(this)
        input.setSingleLine(true)
        if (entry == null) input.setHint(tr("New folder", "Yeni klasör"))
        if (entry != null) {
            input.setText(entry.name)
            val dot = entry.name.lastIndexOf('.')
            input.setSelection(0, if (!entry.folder && dot > 0) dot else entry.name.length)
        }
        val box = FrameLayout(this)
        box.setPadding(dp(14f), dp(7f), dp(14f), 0)
        box.addView(input, FrameLayout.LayoutParams(MATCH, WRAP))
        val editor = TvDialog(this)
            .setTitle(if (entry == null) tr("New folder", "Yeni klasör") else tr("Rename", "Yeniden adlandır"))
            .setView(box)
            .setNegativeButton(tr("Cancel", "İptal"), null)
            .setPositiveButton(tr("Save", "Kaydet"), null).create()
        present(editor)
        Ui.setupDialogEditText(input, editor)
        editor.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener({ v ->
            val name = input.getText().toString().trim({ it <= ' ' })
            if (!FileTree.validName(name)) {
                input.setError(problem(FileActions.Problem.INVALID_NAME))
                input.requestFocus()
                return@setOnClickListener
            }
            editor.dismiss()
            change(null, null, { progress ->
                if (entry == null)
                    FileActions.createFolder(root, dir, name)
                else
                    FileActions.rename(root, entry, name)
            })
        })
        input.requestFocus()
    }

    private fun paste(root: File, dir: File?) {
        val source = pickedRoot
        val entry = picked
        val move = moving
        if (entry == null) return
        change(
            if (move) tr("Moving…", "Taşınıyor…") else tr("Copying…", "Kopyalanıyor…"),
            entry.name,
            { progress -> FileActions.transfer(source, entry, root, dir, move, progress) }
        )
    }

    private fun interface Edit {
        @Throws(IOException::class)
        fun apply(progress: FileActions.Progress): File?
    }

    private fun change(operation: String?, name: String?, edit: Edit) {
        if (!visible || busy || directory == null || !allowed()) return
        if ((Build.VERSION.SDK_INT < 30 && (checkSelfPermission(Manifest.permission.WRITE_EXTERNAL_STORAGE) != PackageManager.PERMISSION_GRANTED))) {
            afterPermission = Runnable { change(operation, name, edit) }
            requestPermissions(arrayOf<String>(Manifest.permission.WRITE_EXTERNAL_STORAGE), WRITE)
            return
        }
        cancelJob()
        busy = true
        val request = generation
        val focus = selectedFile()
        returnReport?.dirty = true
        val bar = if (operation == null) null else progressDialog(operation, name, request, focus)
        job = worker.submit({
            var result = focus
            var failure: IOException? = null
            try {
                result = edit.apply({ percent -> runOnUiThread({ if (generation == request && bar != null) bar.setProgress(percent) }) })
            } catch (unavailable: IOException) {
                failure = unavailable
            } catch (denied: SecurityException) {
                failure = FileActions.Failure(FileActions.Problem.READ_ONLY)
            }

            val next = result
            val error = failure
            runOnUiThread({
                if (!visible || generation != request) return@runOnUiThread
                if (error is FileActions.Failure) {
                    val reason = (error as FileActions.Failure).problem
                    toast(problem(reason))
                    if (reason == FileActions.Problem.ORIGINAL_KEPT || reason == FileActions.Problem.CHANGED)
                        clearPick()
                } else if (error != null) {
                    toast(tr("Cannot change this item. Check storage access.", "Öğe değiştirilemiyor. Depolama erişimini kontrol edin."))
                } else if (operation != null) clearPick()
                show(volume, directory, next)
            })
        })
    }

    private fun progressDialog(title: String?, name: String?, request: Int, focus: File?): ProgressBar {
        val bar = ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal)
        bar.setMax(100)
        bar.setPadding(dp(22f), dp(8f), dp(22f), dp(8f))
        val stop = Runnable {
            if (generation != request) return@Runnable
            if (picked == null)
                toast(
                    tr(
                        "Deletion stopped. Some items may already be deleted.",
                        "Silme durduruldu. Bazı öğeler silinmiş olabilir."
                    )
                )
            show(volume, directory, focus)
        }
        present(
            TvDialog(this).setTitle(title).setMessage(name).setView(bar)
                .setNegativeButton(if (picked == null) tr("Stop", "Durdur") else tr("Cancel", "İptal"), { d, w -> stop.run() })
                .setOnCancelListener({ d -> stop.run() }).create()
        )
        return bar
    }

    private fun problem(reason: FileActions.Problem): String {
        when (reason) {
            FileActions.Problem.INVALID_NAME -> return tr("Invalid name", "Geçersiz ad")
            FileActions.Problem.EXISTS -> return tr("This name is already in use", "Bu ad zaten kullanılıyor")
            FileActions.Problem.READ_ONLY -> return tr("This folder is read-only", "Bu klasör salt okunur")
            FileActions.Problem.CHANGED -> return tr("Item changed or unavailable", "Öğe değişti veya kullanılamıyor")
            FileActions.Problem.PARTIAL_DELETE -> return tr("Some items could not be deleted", "Bazı öğeler silinemedi")
            FileActions.Problem.NO_SPACE -> return tr("Not enough space in this folder", "Bu klasörde yeterli alan yok")
            FileActions.Problem.ORIGINAL_KEPT -> return tr("File copied. Original kept.", "Dosya kopyalandı. Aslı korundu.")
            else -> throw AssertionError(reason)
        }
    }

    private fun openImage(index: Int) {
        cancelJob()
        val request = generation
        imageIndex = index
        val file = items.get(index).file
        val root = volume!!.root
        job = worker.submit({
            var result: Bitmap? = null
            try {
                if (FileTree.inside(root, file) && file!!.isFile()) result = decode(file)
            } catch (ignored: RuntimeException) {} catch (ignored: OutOfMemoryError) {}

            val bitmap = result
            if (Thread.currentThread().isInterrupted()) {
                if (bitmap != null) bitmap.recycle()
                return@submit
            }
            val orientation = if (bitmap == null) ExifInterface.ORIENTATION_NORMAL else orientation(file!!)
            runOnUiThread({
                if (request != generation) {
                    if (bitmap != null) bitmap.recycle()
                    return@runOnUiThread
                }
                if (bitmap == null) {
                    hideImage()
                    notice()
                    return@runOnUiThread
                }
                photo!!.setImageDrawable(FilePhoto.wrap(getResources(), bitmap, orientation))
                photo!!.setVisibility(View.VISIBLE)
                list!!.setSelection(index)
            })
        })
    }

    private fun hideImage() {
        imageIndex = -1
        photo!!.setVisibility(View.GONE)
        photo!!.setImageDrawable(null)
    }

    private fun navigateUp() {
        if (imageIndex >= 0) {
            cancelJob()
            hideImage()
        } else if (inspector != null) {
            val view = inspector!!
            if (view.group < 0 || busy) leaveReport()
            else {
                view.group = -1
                view.focus = view.overviewFocus
                displayReport(view)
            }
        } else if (returnReport != null && directory == returnReport!!.returnFolder) {
            val view = returnReport!!
            returnReport = null
            volume = null
            directory = null
            if (view.dirty) startReport(view.place, view.cleanup, view)
            else displayReport(view)
        } else if (page == Page.SYSTEM) {
            showPage(Page.APPS, null, null, "gear", true)
        } else if (page == Page.APPS) {
            showPage(Page.STORAGE, null, null, "apps", true)
        } else if (directory == null)
            finish()
        else if (directory == volume!!.root)
            showPage(Page.STORAGE, null, null, directory!!.getPath(), true)
        else
            showPage(Page.STORAGE, volume, directory!!.getParentFile(), directory!!.getPath(), true)
    }

    public override fun onBackPressed() {
        navigateUp()
    }

    private fun cancelAppHold() {
        if (heldApp != null) list!!.removeCallbacks(heldApp)
        heldApp = null
    }

    // Some TV remotes flag a long press, others only send down and up.
    // Consume both paths so releasing OK cannot also launch the app.
    private fun appKey(event: KeyEvent): Boolean {
        val position = list!!.getSelectedItemPosition()
        if (position < 0 || position >= items.size || items.get(position).app == null) return false
        if (event.getAction() == KeyEvent.ACTION_DOWN) {
            if (event.getRepeatCount() == 0) {
                cancelAppHold()
                val pkg = items.get(position).key()
                heldApp = Runnable {
                    cancelAppHold()
                    if ((
                        hasWindowFocus() && list!!.getSelectedItemPosition() == position &&
                            position < items.size && pkg == items.get(position).key()
                        )
                    )
                        actions(position)
                }
                list!!.postDelayed(heldApp, ViewConfiguration.getLongPressTimeout().toLong())
            }
            if (event.isLongPress() && heldApp != null) heldApp!!.run()
        } else if (event.getAction() == KeyEvent.ACTION_UP && heldApp != null) {
            cancelAppHold()
            if (!event.isCanceled()) openItem(position)
        }
        return true
    }

    public override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        MainActivity.navSound(this, event)
        val key = event.getKeyCode()
        val left = key == KeyEvent.KEYCODE_DPAD_LEFT
        val right = key == KeyEvent.KEYCODE_DPAD_RIGHT
        val ok = isOk(key)
        if (!ok && event.getAction() == KeyEvent.ACTION_DOWN) cancelAppHold()
        if (ok && page != Page.STORAGE && !busy && appKey(event)) return true
        if ((
            key == KeyEvent.KEYCODE_MENU && (directory != null || page == Page.APPS || page == Page.SYSTEM) &&
                imageIndex < 0
            )
        ) {
            if (event.getAction() == KeyEvent.ACTION_UP && !event.isCanceled()) actions(list!!.getSelectedItemPosition())
            return true
        }
        if ((
            imageIndex >= 0 && (
                (
                    left || right || ok || key == KeyEvent.KEYCODE_DPAD_UP ||
                        key == KeyEvent.KEYCODE_DPAD_DOWN
                    )
                )
            )
        ) {
            if (event.getAction() == KeyEvent.ACTION_UP) {
                if (ok)
                    navigateUp()
                else if (left || right) {
                    val step = if (left) -1 else 1
                    var i = imageIndex + step
                    while (i >= 0 && i < items.size) {
                        if (items.get(i).kind == FileTree.PHOTO) {
                            openImage(i)
                            break
                        }
                        i += step
                    }
                }
            }
            return true
        }
        if (left || right || key == KeyEvent.KEYCODE_ESCAPE) {
            if (event.getAction() == KeyEvent.ACTION_UP) {
                if (right)
                    openItem(list!!.getSelectedItemPosition())
                else
                    navigateUp()
            }
            return true
        }
        return super.dispatchKeyEvent(event)
    }

    private inner class Row : LinearLayout(this@FilesActivity) {
        private val arrow: ImageView
        private val name: TextView
        private val detail: TextView
        private val pill: GradientDrawable?
        init {
            setPadding(dp(SettingsStyle.ROW_INSET.toFloat()), 0, dp(SettingsStyle.ROW_INSET.toFloat()), 0)
            setGravity(Gravity.CENTER_VERTICAL)
            setBaselineAligned(false)
            setLayoutParams(android.widget.AbsListView.LayoutParams(MATCH, dp(SettingsStyle.ROW_HEIGHT.toFloat())))
            pill = GradientDrawable()
            pill.setCornerRadius(dp(SettingsStyle.ROW_RADIUS.toFloat()).toFloat())
            setBackground(pill)
            name = label(18.5f, "medium", Color.WHITE)
            name.setSingleLine(true)
            name.setEllipsize(TextUtils.TruncateAt.MIDDLE)
            addView(name, LinearLayout.LayoutParams(0, WRAP, 1f))
            detail = label(16f, "regular", Ui.SECONDARY)
            detail.setMaxWidth(dp(154f))
            detail.setPadding(dp(10f), 0, dp(3f), 0)
            addView(detail, LinearLayout.LayoutParams(WRAP, WRAP))
            arrow = ImageView(getContext())
            arrow.setScaleType(ImageView.ScaleType.CENTER)
            arrow.setImageBitmap(Glyphs.get("chevron", dp(24f), Color.WHITE))
            arrow.setAlpha(.37f)
            addView(arrow, LinearLayout.LayoutParams(dp(19f), dp(28f)))
        }

        fun bind(item: Item) {
            val text = item.detail(this@FilesActivity)
            val tint = if (inspector != null) StorageInspector.color(StorageInspector.index(item)) else 0
            if (tint != 0) {
                val dot = GradientDrawable().apply {
                    shape = GradientDrawable.OVAL
                    setColor(tint)
                    setBounds(0, 0, dp(9f), dp(9f))
                }
                name.compoundDrawablePadding = dp(9f)
                name.setCompoundDrawables(dot, null, null, null)
            } else if (name.compoundDrawablePadding != 0) {
                name.compoundDrawablePadding = 0
                name.setCompoundDrawables(null, null, null, null)
            }
            detail.setVisibility(if (text!!.isEmpty()) View.GONE else View.VISIBLE)
            name.setText(item.name)
            detail.setText(text)
            arrow.setVisibility(if (item.folder) View.VISIBLE else View.GONE)
            style(isSelected())
        }

        public override fun setSelected(selected: Boolean) {
            super.setSelected(selected)
            if (pill != null) style(selected)
        }

        private fun style(on: Boolean) {
            SettingsStyle.styleRow(this, pill, name, arrow, on)
            detail.setTextColor(if (on) -0x78000000 else -0x7b000001)
        }
    }

    companion object {
        private const val USB_ROOT = "usb_root"
        fun usbIntent(c: Context, path: String) = Intent(c, FilesActivity::class.java).putExtra(USB_ROOT, path)

        private const val RECEIVE: Int = 2
        private const val WRITE: Int = 3
        private val MATCH: Int = ViewGroup.LayoutParams.MATCH_PARENT
        private val WRAP: Int = ViewGroup.LayoutParams.WRAP_CONTENT
        private val DEFAULT_TOP: Int = Integer.MIN_VALUE

        fun open(c: Context) {
            val files = Intent(c, FilesActivity::class.java)
            if (!(c is Activity)) files.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            c.startActivity(files)
        }

        @Throws(IOException::class, InterruptedException::class)
        fun folderRows(
            context: Context,
            root: File,
            dir: File?,
            previous: List<Item>?,
            initial: FolderHistory.Cursor,
            span: Int
        ): MutableList<Item> {
            val rows = FileTree.read<Item>(root, dir, previous, FileTree.Factory<Item>({ file, name, folder, bytes, modified, kind -> fileItem(file, name, folder, bytes, modified, kind) }))
            formatSizes(context, rows, FileTree.window(rows!!.size, initial.resolve(rows), span))
            return rows!!.toMutableList()
        }

        private fun fileItem(file: File, name: String, folder: Boolean, bytes: Long, modified: Long, kind: Int): Item {
            var kind = kind
            if (kind < 0) kind = if (folder) FileTree.OTHER else FileTree.kindFallback(name)
            val mime = if (!folder && kind == FileTree.OTHER) SelectedFileProvider.typeOf(name) else ""
            val glyph = if (folder)
                "folder"
            else if (kind == FileTree.PHOTO)
                "filePhoto"
            else if (kind == FileTree.APK)
                "apps"
            else if (mime!!.startsWith("video/"))
                "present"
            else if (mime.startsWith("audio/")) "speaker" else "filePage"
            val detail = if (folder) "" else null
            return Item(file, name, folder, bytes, modified, kind, detail, glyph, null, null)
        }

        fun formatSizes(context: Context, rows: List<Item>?, window: Long) {
            for (i in (window.ushr(32)).toInt() until window.toInt()) {
                if (Thread.currentThread().isInterrupted()) return
                rows!!.get(i).detail(context)
            }
        }

        private fun decode(file: File): Bitmap? {
            val options = BitmapFactory.Options()
            options.inJustDecodeBounds = true
            BitmapFactory.decodeFile(file.getPath(), options)
            if (options.outWidth <= 0 || options.outHeight <= 0 || Thread.currentThread().isInterrupted()) return null
            options.inSampleSize = FileTree.sample(options.outWidth, options.outHeight)
            options.inJustDecodeBounds = false
            return BitmapFactory.decodeFile(file.getPath(), options)
        }

        private fun orientation(file: File): Int {
            try {
                val exif = ExifInterface(file.getPath())
                return exif.getAttributeInt(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL)
            } catch (noOrientation: IOException) {
                return ExifInterface.ORIENTATION_NORMAL
            } catch (noOrientation: RuntimeException) {
                return ExifInterface.ORIENTATION_NORMAL
            } catch (noOrientation: OutOfMemoryError) {
                return ExifInterface.ORIENTATION_NORMAL
            }
        }

        private fun isOk(key: Int): Boolean {
            return (
                key == KeyEvent.KEYCODE_DPAD_CENTER || key == KeyEvent.KEYCODE_ENTER ||
                    key == KeyEvent.KEYCODE_NUMPAD_ENTER
                )
        }
    }
}
