package com.dmamontov.tvoshome

import android.graphics.*
import android.graphics.drawable.BitmapDrawable
import android.text.TextUtils
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import java.util.UUID
import com.dmamontov.tvoshome.MainActivity.AppEntry

/** Folder rows are a profile-specific projection. Search, history and the app
 * manager continue to see the original components in MainActivity.all. */
internal object HomeFolders {
    private const val ROWS = "home_folders_v1"
    private const val PREFIX = "group:"

    fun eligible(a: AppEntry) = a.key?.contains('/') == true && a.pkg != null &&
        a.pkg != MainActivity.TV_SETTINGS && a.inputTile == null && a.launch != null &&
        a.key?.startsWith("demo_app:") != true

    fun project(host: MainActivity, pool: MutableList<AppEntry>, saved: String): String {
        val groups = host.prefs!!.getStringSet(ROWS, null) ?: return saved
        if (groups.isEmpty()) return saved
        // The native catalog accepts empty placeholders, not null Java strings.
        val keys = Array(pool.size) { i -> if (eligible(pool[i])) pool[i].key.orEmpty() else "" }
        val result = ArrayList<AppEntry>()
        val order = restore(keys, groups, saved) { id, indices ->
            result.add(folder(host, id, indices.map { pool[it] }))
        }
        if (result.isNotEmpty()) {
            var i = 0
            pool.removeAll { keys[i++].isEmpty() && eligible(it) }
            pool.addAll(result)
        }
        return order
    }

    fun restore(keys: Array<String>, groups: Set<String>, saved: String, add: (String, IntArray) -> Unit): String {
        var order = saved
        val used = HashSet<String>()
        for (record in groups) {
            val id = record.substringBefore(',')
            if (!id.startsWith(PREFIX) || !used.add(id)) continue
            val indices = CatalogOrder.order(keys, record.substringAfter(',', ""), 0, null, 0) ?: continue
            if (indices.size < 2) {
                // A removed / hidden partner must not make the last app disappear.
                if (indices.size == 1) order = order.split(',').joinToString(",") {
                    if (it == id) keys[indices[0]] else it
                }
                continue
            }
            add(id, indices)
            for (i in indices) keys[i] = ""
        }
        return order
    }

    private fun folder(host: MainActivity, id: String, children: List<AppEntry>): AppEntry = AppEntry().apply {
        key = id
        members = children
        defaultLabel = I18n.s(host, "New folder", "Yeni klasör")
        label = host.prefs!!.getString(id, defaultLabel)
        inDock = true
        generated = true
        system = true
        color = 0xff344153.toInt()
        banner = BitmapDrawable(host.resources, mosaic(host, children))
    }

    // One small opaque mosaic, never a stack of retained ImageViews or activity snapshots.
    private fun mosaic(host: MainActivity, children: List<AppEntry>): Bitmap {
        val art = Bitmap.createBitmap(240, 144, Bitmap.Config.ARGB_8888)
        val c = Canvas(art)
        val p = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
        p.shader = LinearGradient(0f, 0f, 36f, 144f, 0xff788698.toInt(), 0xff313a4c.toInt(), Shader.TileMode.CLAMP)
        c.drawPaint(p)
        p.shader = null
        val r = RectF()
        val path = Path()
        for (i in 0 until 4) {
            val x = 17f + (i % 2) * 107f
            val y = 10f + (i / 2) * 64f
            r.set(x, y, x + 99f, y + 59f)
            p.color = 0x2affffff
            c.drawRoundRect(r, 10f, 10f, p)
            val e = children.getOrNull(i) ?: continue
            path.rewind()
            path.addRoundRect(r, 10f, 10f, Path.Direction.CW)
            c.save()
            c.clipPath(path)
            c.drawColor(e.color)
            val face = e.banner(host.resources)
            val raw = (face as? BitmapDrawable)?.bitmap
            if (raw != null && !raw.isRecycled && (android.os.Build.VERSION.SDK_INT < 26 || raw.config != Bitmap.Config.HARDWARE)) {
                p.alpha = 255
                c.drawBitmap(raw, null, r, p)
            } else {
                val icon = (if (raw == null) face else null) ?: e.icon
                icon?.constantState?.newDrawable(host.resources)?.mutate()?.let {
                    val pad = if (face === icon) 0 else 24
                    it.setBounds(x.toInt() + pad, y.toInt()+4, x.toInt()+99-pad, y.toInt()+55)
                    try { it.draw(c) } catch (_: IllegalArgumentException) { /* Hardware-only drawable. */ }
                }
            }
            c.restore()
        }
        return art
    }

    fun choose(host: MainActivity, source: AppEntry) {
        if (!host.apps.contains(source)) return
        val adding = source.members != null
        val choices = host.apps.filter { it !== source && (eligible(it) || !adding && it.members != null) }
            .sortedBy { it.members == null }
        if (choices.isEmpty()) {
            host.toast(I18n.s(host, "No other apps on Home", "Ana ekranda başka uygulama yok"))
            return
        }
        TvDialog(host).setTitle(if (adding) I18n.s(host, "Add app", "Uygulama ekle")
            else I18n.s(host, "Choose a folder or another app", "Klasör veya başka bir uygulama seçin"))
            .setRows(choices.map { if (it.members == null) it.label.orEmpty() else it.label + "  ·  " + it.members!!.size }) { _, i ->
                val other = choices[i]
                if (other.members != null) join(host, other, source) else join(host, source, other)
            }.show()
    }

    fun join(host: MainActivity, anchor: AppEntry, other: AppEntry) {
        if ((anchor.members == null && !eligible(anchor)) || !eligible(other)) return
        edit(host, anchor, HomePlan.JOIN, host.apps.indexOf(other))
    }

    fun rename(host: MainActivity, group: AppEntry) {
        host.askName(I18n.s(host, "Rename folder", "Klasörü yeniden adlandır"), group.label) { name ->
            if (host.apps.contains(group)) {
                group.label = name
                host.prefs!!.edit().putString(group.key, name).apply()
                host.refreshFolderLayout(group.key)
            }
        }
    }

    fun dissolve(host: MainActivity, group: AppEntry) = edit(host, group, HomePlan.DISSOLVE, -1)

    private fun edit(host: MainActivity, anchor: AppEntry, op: Int, item: Int) {
        val list = host.apps
        val children = anchor.members.orEmpty()
        val plan = HomePlan.layout(op, list.size, list.indexOf(anchor), item, children.size) ?: return
        val id = if (children.isEmpty()) PREFIX + UUID.randomUUID() else anchor.key!!
        val updated = when (op) {
            HomePlan.JOIN -> (if (children.isEmpty()) listOf(anchor) else children) + list[item]
            HomePlan.EXTRACT -> children.filterIndexed { i, _ -> i != item }
            else -> emptyList()
        }
        val group = if (updated.size > 1) folder(host, id, updated) else null
        val home = plan.map { when (it) {
            -1 -> group!!
            in 0..Int.MAX_VALUE -> list[it]
            else -> children[-it-2]
        } }
        val rows = LinkedHashSet<String>()
        for (e in home) if (e.members != null) rows.add(e.key + "," + CatalogOrder.appOrder(e.members!!))
        val change = host.prefs!!.edit().putStringSet(ROWS, rows)
        if (group == null) change.remove(id)
        val saved = CatalogOrder.appOrder(home)
        change.putString(MainActivity.PREF_ORDER, saved).apply()
        list.clear()
        list.addAll(home)
        host.savedAppOrder = CatalogOrder.snapshot(saved, home)
        host.refreshFolderLayout(when (op) {
            HomePlan.EXTRACT -> children[item].key
            HomePlan.DISSOLVE -> children[0].key
            else -> id
        })
    }

    fun open(host: MainActivity, anchor: View, group: AppEntry, index: Int = 0) {
        val children = group.members ?: return
        if (children.isEmpty() || !host.apps.contains(group)) return
        host.closeMenu()
        val layer = FrameLayout(host)
        layer.isClickable = true
        layer.setBackgroundColor(0x6603070e)
        host.menuReturnFocus = anchor
        host.menuLayer = layer
        val panel = LinearLayout(host)
        panel.orientation = LinearLayout.VERTICAL
        panel.clipChildren = false
        panel.gravity = Gravity.CENTER_HORIZONTAL
        val pad = host.dp(16f)
        panel.setPadding(pad, pad, pad, pad)
        panel.background = MainActivity.LiquidGlass(host.dp(26f).toFloat(), 0xc0191d27.toInt(),
            host.glassSource, host.screenW, host.screenH, host.unit).menuMaterial()
        val title = host.text(19f, Ui.font(host, "semibold"), 1f)
        title.setSingleLine()
        title.ellipsize = TextUtils.TruncateAt.END
        title.gravity = Gravity.CENTER
        panel.addView(title)
        val body = LinearLayout(host)
        body.orientation = LinearLayout.VERTICAL
        body.clipChildren = false
        panel.addView(body)
        val hint = host.text(11.5f, Ui.font(host, "regular"), .74f)
        hint.text = I18n.s(host, "Hold OK for actions", "İşlemler için OK tuşuna basılı tutun")
        panel.addView(hint)
        val w = host.dp(124f)
        val h = w * 3 / 5
        val gap = host.dp(10f)
        val columns = minOf(4, children.size)
        val tiles = ArrayList<View>(8)
        var page = -1
        fun select(slot: Int) {
            if (host.menuLayer !== layer) return
            if (slot / 8 != page) {
                page = slot / 8
                title.text = if (children.size <= 8) group.label else group.label + "    " + (page+1) + " / " + ((children.size+7)/8)
                tiles.clear()
                body.removeAllViews()
                var row: LinearLayout? = null
                for (i in page*8 until minOf(page*8+8, children.size)) {
                    if (i % 4 == 0) {
                        row = LinearLayout(host)
                        row.clipChildren = false
                        body.addView(row)
                    }
                    val e = children[i]
                    val cell = LinearLayout(host)
                    cell.orientation = LinearLayout.VERTICAL
                    cell.clipChildren = false
                    cell.clipToPadding = false
                    cell.setPadding(gap, gap + gap/2, gap, gap)
                    val tile = MainActivity.AppTile(host)
                    tile.contentDescription = e.label
                    tile.isFocusable = true
                    tile.background = android.graphics.drawable.GradientDrawable().apply {
                        cornerRadius = h * Ui.CARD_RADIUS
                        setColor(e.color)
                    }
                    tile.outlineProvider = host.roundedOutline(floatArrayOf(h * Ui.CARD_RADIUS))
                    tile.clipToOutline = true
                    host.addAppArtwork(tile, e, h)
                    host.appSignals.bind(tile, e)
                    val shine = host.appHighlight(tile, h)
                    cell.addView(tile, w, h)
                    val label = Ui.tileCaption(host, true)
                    label.text = e.label
                    label.gravity = Gravity.CENTER
                    cell.addView(label, w, host.dp(25f))
                    tile.setOnFocusChangeListener { _, has ->
                        tile.foreground = if (has) shine else null
                        label.alpha = if (has) 1f else .64f
                        MainActivity.animateAppFocus(tile, has)
                    }
                    tile.setOnClickListener {
                        host.launchAnimated(tile, e)
                        host.closeMenu()
                    }
                    tile.setOnLongClickListener {
                        host.showMenu(anchor, e.label, intArrayOf(3, MenuPlan.OPEN, MenuPlan.EXTRACT, MenuPlan.INFO)) { action ->
                            when (action) {
                                MenuPlan.EXTRACT -> edit(host, group, HomePlan.EXTRACT, i)
                                MenuPlan.OPEN -> host.launchAnimated(anchor, e)
                                MenuPlan.INFO -> host.startSafe(android.content.Intent(android.provider.Settings.ACTION_APPLICATION_DETAILS_SETTINGS, android.net.Uri.parse("package:" + e.pkg)))
                            }
                        }
                        host.menuParent = Runnable { open(host, anchor, group, i) }
                        true
                    }
                    tile.setOnKeyListener { _, code, ev ->
                        if (code !in 19..22) false else {
                            if (ev.action == KeyEvent.ACTION_DOWN) select(HomePlan.next(i, children.size, code))
                            true
                        }
                    }
                    row!!.addView(cell)
                    tiles.add(tile)
                }
            }
            tiles[slot % 8].requestFocus()
        }
        val panelW = maxOf(host.dp(334f), columns * (w + 2*gap) + 2*pad)
        layer.addView(panel, FrameLayout.LayoutParams(panelW, -2, Gravity.CENTER))
        host.root!!.addView(layer, host.match())
        select(index.coerceIn(0, children.lastIndex))
        val at = Rect()
        anchor.getGlobalVisibleRect(at)
        panel.pivotX = (at.centerX() - (host.screenW-panelW)/2).toFloat()
        panel.pivotY = (at.centerY() - host.screenH/2 + host.dp(100f)).toFloat()
        panel.scaleX = .65f
        panel.scaleY = .65f
        panel.alpha = 0f
        panel.animate().alpha(1f).scaleX(1f).scaleY(1f).setDuration(235).setInterpolator(MainActivity.LIFT).start()
    }
}
