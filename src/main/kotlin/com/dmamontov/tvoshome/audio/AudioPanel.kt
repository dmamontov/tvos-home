package com.dmamontov.tvoshome

import android.content.Context
import android.graphics.Point
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.ResultReceiver
import android.util.ArrayMap
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.TextView
import com.dmamontov.tvoshome.AudioDevices.Kind
import com.dmamontov.tvoshome.AudioDevices.Row
import com.dmamontov.tvoshome.AudioDevices.Status
import com.dmamontov.tvoshome.BluetoothAudio.Mode
import java.lang.ref.WeakReference
import java.util.ArrayList
import java.util.Collections
import java.util.Objects

/** A live subpage of the same glass control panel on Home and over video. */
class AudioPanel(private val context: Context, private val layer: FrameLayout, private val glass: MainActivity.LiquidGlass.Backdrop) : BluetoothAudio.Listener, View.OnAttachStateChangeListener {
    val cells: MutableList<View> = ArrayList<View>()
    val panel: PanelMotion
    private val screen: Point
    private val unit: Float
    private val grid: TvGrid
    private val header: Int
    private val section: Int
    private val capacity: Int
    private val rowStep: Int
    private val positions: IntArray
    private val mine: TextView
    private val other: TextView
    private val forgetHint: TextView
    private val buttons: ArrayMap<String, Tile> = ArrayMap<String, Tile>()
    private var rows: List<Row> = emptyList<Row>()
    private var session: BluetoothAudio? = null
    private var mode: Mode = Mode.LOADING
    private var first: Int = 0
    private var lastFocus: String = SCAN
    private var beforePrompt: String = SCAN
    private var asked: Boolean = false
    private var waiting: Boolean = false
    private var pairing: Boolean = false
    private var hidden: Boolean = false
    private var permission: AccessRequest? = null
    private var confirming: String? = null
    private var closeConfirmation: Runnable? = null

    private val promptTimeout: Runnable = Runnable {
        waiting = false
        showPrompt()
    }

    init {
        screen = Ui.screen(context)
        unit = Ui.unit(context)
        grid = TvGrid.controls(unit)
        header = dp(TvGrid.PANEL_HEADER)
        section = dp(24)
        val height = screen.y - 2 * dp(TvGrid.PANEL_TOP)
        // Reserve both section captions, the hold hint and the search action. A long
        // list costs at most one screenful of glass textures.
        capacity = AudioDevices.capacity(grid, height - header - 3 * section)
        rowStep = grid.start(1)
        positions = IntArray(AudioDevices.ROWS + capacity)
        panel = ControlPanelOverlay.pickerShell(context, unit, "Bluetooth", height)
        mine = caption()
        other = caption()
        forgetHint = caption()
        Ui.type(forgetHint, "medium", 10.5f)
        forgetHint.setTextColor(-0x37000001)
        forgetHint.setText(tr("Hold OK to forget a device", "Aygıtı unutmak için OK tuşunu basılı tutun"))
        render(SCAN)
        panel.addOnAttachStateChangeListener(this)
    }

    fun start() {
        session = BluetoothAudio(context, this)
        session!!.search()
    }

    public override fun onViewAttachedToWindow(view: View) {}
    public override fun onViewDetachedFromWindow(view: View) {
        close()
    }

    fun close() {
        if (session == null) return
        session!!.close()
        session = null
        closeConfirmation = null
        confirming = null
        permission = null
        rows = emptyList<Row>()
        buttons.clear()
        panel.removeCallbacks(promptTimeout)
        panel.removeOnAttachStateChangeListener(this)
        pairing = false
        waiting = pairing
        showPrompt()
    }

    private fun dp(value: Int): Int {
        return Math.round(unit * value)
    }
    private fun tr(en: String, tr: String): String {
        return I18n.s(context, en, tr)
    }

    private fun caption(): TextView {
        val text = TextView(context)
        Ui.type(text, "semibold", 12f)
        text.setTextColor(-0x21000001)
        text.setShadowLayer(dp(3).toFloat(), 0f, dp(1).toFloat(), 0x78000000)
        text.setGravity(Gravity.CENTER_VERTICAL)
        text.setPadding(dp(10), 0, 0, 0)
        val lp = FrameLayout.LayoutParams(grid.width, section)
        lp.topMargin = header
        panel.addCell(text, lp)
        return text
    }

    // An accessibility window sits above Android's permission and PIN dialogs.
    // Let the system own the screen and the remote until its dialog returns.
    private fun showPrompt() {
        val hide = !(context is MainActivity) && (waiting || pairing)
        if (hidden == hide) return
        if (hide) beforePrompt = focusedId()
        hidden = hide
        layer.setVisibility(if (hide) View.INVISIBLE else View.VISIBLE)
        val previous = buttons.get(beforePrompt)
        if (!hide && session != null && previous != null) previous.view!!.requestFocus()
    }

    // The system dialog can outlive the whole glass panel. A result is valid
    // after a timeout only if this page hasn't issued another request.
    private class AccessRequest(page: AudioPanel) : ResultReceiver(Handler(Looper.getMainLooper())) {
        private val owner: WeakReference<AudioPanel>

        init {
            owner = WeakReference<AudioPanel>(page)
        }

        protected override fun onReceiveResult(code: Int, data: Bundle) {
            val page = owner.get()
            if (page == null || page.permission != this || page.session == null) return
            page.permission = null
            page.panel.removeCallbacks(page.promptTimeout)
            page.promptTimeout.run()
            page.session!!.search()
        }
    }

    private fun ask(enable: Boolean) {
        if (waiting) return
        waiting = true
        if (!enable) asked = true
        showPrompt()
        panel.postDelayed(promptTimeout, 60000)
        try {
            permission = AccessRequest(this)
            AudioAccessActivity.ask(context, enable, permission!!)
        } catch (unavailable: RuntimeException) {
            permission = null
            panel.removeCallbacks(promptTimeout)
            promptTimeout.run()
        }
    }

    public override fun display(value: Mode, devices: List<Row>, systemPairing: Boolean) {
        if (session == null) return
        var focus = if (hidden) beforePrompt else focusedId()
        if (rows.isEmpty() && !devices.isEmpty() && devices.get(0).paired) focus = devices.get(0).id
        mode = value
        rows = devices
        pairing = systemPairing
        showPrompt()
        if (confirming != null) {
            if (!eligible(confirming)) cancelForget()
            return
        }
        render(focus)
        if (mode == Mode.ACCESS && !asked) ask(false)
    }

    private fun focusedId(): String {
        for (i in 0 until buttons.size)
            if (buttons.valueAt(i).view!!.isFocused()) return buttons.keyAt(i)
        return lastFocus
    }

    private fun position(id: String?): Int {
        if (SCAN == id) return rows.size
        for (i in rows.indices) if (rows.get(i).id == id) return i
        return 0
    }

    private fun render(focus: String?) {
        val index = position(focus)
        first = AudioDevices.firstVisible(first, index, rows.size, capacity)
        val last = Math.min(rows.size, first + capacity)
        cells.clear()
        for (i in first until last)
            positions[AudioDevices.ROWS + i - first] = if (rows.get(i).paired) 1 else 0
        AudioDevices.positions(positions, last - first, section, rowStep)
        val mineY = positions[AudioDevices.MINE]
        val otherY = positions[AudioDevices.OTHER]
        mine.setVisibility(if (mineY >= 0) View.VISIBLE else View.GONE)
        if (mineY >= 0) {
            mine.setText(tr("My Devices", "Aygıtlarım") + scrollHint())
            place(mine, mineY)
        }
        showOther(otherY, mineY < 0 || otherY < mineY)
        for (i in first until last) {
            val row = rows.get(i)
            val y = positions[AudioDevices.ROWS + i - first]
            val headset = row.kind == Kind.HEADPHONES
            val name = if (!row.name.isEmpty())
                row.name
            else if (headset) tr("Headphones", "Kulaklık") else tr("Speaker", "Hoparlör")
            val hint = if (row.status == Status.CONNECTED)
                tr("OK · Disconnect", "OK · Bağlantıyı kes")
            else if (row.status == Status.SAVED) tr("OK · Connect", "OK · Bağlan") else null
            button(
                row.id,
                y,
                if (headset) "headphones" else "speaker",
                name,
                status(row.status),
                row.connected,
                hint,
                row.canForget()
            )
        }
        searchButton(positions[AudioDevices.SEARCH])
        forgetHint.setVisibility(mine.getVisibility())
        place(forgetHint, positions[AudioDevices.HINT])
        lastFocus = if (index == rows.size) SCAN else rows.get(index).id
        val selected = buttons.get(lastFocus)!!.view
        if (!hidden && panel.isAttachedToWindow() && !selected!!.isFocused()) {
            if (selected.isInTouchMode())
                selected.requestFocusFromTouch()
            else
                selected.requestFocus()
        }
        for (i in buttons.size - 1 downTo 0) {
            val view = buttons.valueAt(i).view
            if (cells.contains(view)) continue
            buttons.removeAt(i)
            remove(view)
        }
    }

    private fun showOther(y: Int, showScroll: Boolean) {
        val hasSaved = !rows.isEmpty() && rows.get(0).paired
        val label = if (hasSaved) tr("Other Devices", "Diğer Aygıtlar") else tr("Bluetooth Audio", "Bluetooth Ses")
        other.setText(label + (if (showScroll) scrollHint() else ""))
        other.setVisibility(View.VISIBLE)
        place(other, y)
    }

    private fun scrollHint(): String {
        return (if (first > 0) "  ↑" else "") + (if (first + capacity < rows.size) "  ↓" else "")
    }

    private fun remove(view: View?) {
        view!!.animate().cancel()
        (view.getParent() as ViewGroup).removeView(view)
    }

    internal class Tile(val glyph: String, val title: String, val subtitle: String, val hint: String?) : ControlPanelOverlay.Status {
        var view: View? = null

        public override fun get(): String {
            return subtitle
        }
        // Search and unpaired devices keep their subtitle when focused.
        override fun focused(): String? = hint
    }

    private fun button(
        id: String,
        y: Int,
        glyph: String,
        title: String,
        subtitle: String,
        checked: Boolean,
        hint: String?,
        canForget: Boolean
    ) {
        var tile: Tile? = buttons.get(id)
        if ((
            tile != null && tile.glyph == glyph && tile.title == title &&
                tile.subtitle == subtitle && tile.hint == hint &&
                tile.view!!.isSelected() == checked && tile.view!!.isLongClickable() == canForget
            )
        ) {
            place(tile.view, y)
        } else {
            if (tile != null) remove(tile.view)
            tile = Tile(glyph, title, subtitle, hint)
            val view = ControlPanelOverlay.makeTile(
                context, panel, 0, header + y,
                grid.width, grid.tile, unit, screen.x, screen.y, glass, glyph, title,
                tile, { v -> press(id, checked) }, checked
            )
            tile.view = view
            view.setContentDescription(title + ", " + subtitle)
            view.setTag(this)
            if (canForget)
                view.setOnLongClickListener({ v ->
                    confirmForget(id, title, v)
                    true
                })
            buttons.put(id, tile)
        }
        cells.add(tile.view!!)
    }

    private fun eligible(id: String?): Boolean {
        if (session == null || waiting || mode == Mode.BUSY) return false
        for (row in rows) if (row.id == id) return row.canForget()
        return false
    }

    private fun confirmForget(id: String, name: String, anchor: View) {
        val current = buttons.get(id)
        if ((
            confirming != null || !eligible(id) || !anchor.isShown() ||
                current == null || current.view !== anchor
            )
        )
            return
        confirming = id
        lastFocus = id
        val prompt = ControlPanelOverlay.pickerShell(
            context,
            unit,
            "Bluetooth",
            header + dp(74) + grid.start(2)
        )
        val device = TextView(context)
        Ui.type(device, "semibold", 13f)
        device.setText(name)
        device.setTextColor(-0x1)
        device.setShadowLayer(dp(3).toFloat(), 0f, dp(1).toFloat(), -0x67000000)
        device.setSingleLine(true)
        device.setEllipsize(android.text.TextUtils.TruncateAt.MIDDLE)
        device.setGravity(Gravity.CENTER_VERTICAL)
        device.setPadding(dp(8), 0, dp(8), 0)
        val namePos = FrameLayout.LayoutParams(grid.width, section)
        namePos.topMargin = header
        prompt.addCell(device, namePos)

        val note = TextView(context)
        Ui.type(note, "regular", 11.5f)
        note.setText(
            tr(
                "You will need to pair this device again to connect.",
                "Bağlanmak için bu aygıtı tekrar eşleştirmeniz gerekecek."
            )
        )
        note.setTextColor(-0x19000001)
        note.setShadowLayer(dp(3).toFloat(), 0f, dp(1).toFloat(), -0x67000000)
        note.setPadding(dp(8), 0, dp(8), 0)
        val messagePos = FrameLayout.LayoutParams(grid.width, dp(48))
        messagePos.topMargin = header + section
        prompt.addCell(note, messagePos)

        val y = header + dp(68)
        cells.clear()
        val cancel = ControlPanelOverlay.makeTile(
            context, prompt, 0, y, grid.width, grid.tile,
            unit, screen.x, screen.y, glass, "back", tr("Cancel", "İptal"), null,
            { v -> if (id == confirming) cancelForget() }, false
        )
        cells.add(cancel)
        val ready = android.os.SystemClock.uptimeMillis() + 350
        cells.add(
            ControlPanelOverlay.makeTile(
                context, prompt, 0, y + grid.start(1), grid.width,
                grid.tile, unit, screen.x, screen.y, glass, "trash", tr("Forget device", "Aygıtı unut"), null, { v ->
                    if ((
                        id != confirming || !eligible(id) || !v.isShown() || !cells.contains(v) ||
                            android.os.SystemClock.uptimeMillis() < ready
                        )
                    )
                        return@makeTile
                    cancelForget()
                    session!!.forget(id)
                }, false
            )
        )
        closeConfirmation = panel.push(layer, prompt, anchor, cancel)
        if (cancel.isInTouchMode()) cancel.requestFocusFromTouch()
    }

    fun cancelForget(): Boolean {
        if (closeConfirmation == null) return false
        val id = confirming
        val back = closeConfirmation
        confirming = null
        closeConfirmation = null
        back!!.run()
        render(id)
        return true
    }

    private fun press(id: String, checked: Boolean) {
        if (session == null || waiting || confirming != null || mode == Mode.BUSY) return
        lastFocus = id
        if (SCAN != id) {
            session!!.choose(id, !checked)
            return
        }
        when (mode) {
            BluetoothAudio.Mode.ACCESS -> ask(false)
            BluetoothAudio.Mode.OFF -> ask(true)
            BluetoothAudio.Mode.SCANNING -> session!!.stopSearch()
            else -> session!!.search()
        }
    }

    private fun status(value: Status): String {
        when (value) {
            AudioDevices.Status.PAIRING -> return tr("Pairing…", "Eşleştiriliyor…")
            AudioDevices.Status.CONNECTING -> return tr("Connecting…", "Bağlanıyor…")
            AudioDevices.Status.DISCONNECTING -> return tr("Disconnecting…", "Bağlantı kesiliyor…")
            AudioDevices.Status.FORGETTING -> return tr("Forgetting device…", "Aygıt unutuluyor…")
            AudioDevices.Status.FORGET_FAILED -> return tr("Could not forget device", "Aygıt unutulamadı")
            AudioDevices.Status.FORGET_UNAVAILABLE -> return tr("Unavailable on this TV", "Bu TV desteklemiyor")
            AudioDevices.Status.CONNECTED -> return tr("Connected", "Bağlı")
            AudioDevices.Status.PAIRED -> return tr("Paired", "Eşleştirildi")
            AudioDevices.Status.SAVED -> return tr("Not connected", "Bağlı değil")
            AudioDevices.Status.PAIR_FAILED -> return tr("Pairing failed", "Eşleştirilemedi")
            AudioDevices.Status.CONNECT_FAILED -> return tr("Could not connect", "Bağlanamadı")
            AudioDevices.Status.DISCONNECT_FAILED -> return tr("Could not disconnect", "Bağlantı kesilemedi")
            AudioDevices.Status.RESTRICTED -> return tr("Unavailable on this TV", "Bu TV desteklemiyor")
            else -> return tr("Pair and connect", "Eşleştir ve bağlan")
        }
    }

    private fun searchButton(y: Int) {
        var icon = "bluetooth"
        var title = "Bluetooth"
        val sub: String
        when (mode) {
            BluetoothAudio.Mode.ABSENT -> sub = tr("Unavailable on this TV", "Bu TV desteklemiyor")
            BluetoothAudio.Mode.ACCESS -> {
                title = tr("Allow access", "Erişime izin ver")
                sub = if (android.os.Build.VERSION.SDK_INT >= 31)
                    tr("Nearby devices", "Yakındaki cihazlar")
                else
                    tr("Location for discovery", "Arama için konum")
            }
            BluetoothAudio.Mode.OFF -> {
                title = tr("Turn on Bluetooth", "Bluetooth’u aç")
                sub = tr("Off", "Kapalı")
            }
            BluetoothAudio.Mode.STARTING -> sub = tr("Turning on…", "Açılıyor…")
            BluetoothAudio.Mode.LOADING -> sub = tr("Searching…", "Aranıyor…")
            BluetoothAudio.Mode.BUSY -> sub = tr("Please wait…", "Lütfen bekleyin…")
            BluetoothAudio.Mode.SCANNING -> {
                title = tr("Searching…", "Aranıyor…")
                sub = tr("OK to stop search", "Durdurmak için OK")
            }
            else -> {
                icon = "refresh"
                title = tr("Search again", "Yeniden ara")
                sub = if (mode == Mode.FAILED)
                    tr("Search failed", "Arama başarısız")
                else if (mode == Mode.LOCATION)
                    tr("Location is off", "Konum kapalı")
                else
                    tr("Use pairing mode", "Eşleştirme modunu açın")
            }
        }
        button(SCAN, y, icon, title, sub, false, null, false)
    }

    companion object {
        private const val SCAN: String = "scan"
        fun move(current: View?, key: Int): Boolean {
            if (current == null || !(current.getTag() is AudioPanel)) return false
            val page = current.getTag() as AudioPanel
            val delta = if (key == KeyEvent.KEYCODE_DPAD_UP) -1 else if (key == KeyEvent.KEYCODE_DPAD_DOWN) 1 else 0
            if (delta == 0 || page.rows.size <= page.capacity) return false
            val index = page.position(page.focusedId()) + delta
            if (index >= 0 && index <= page.rows.size)
                page.render(if (index == page.rows.size) SCAN else page.rows.get(index).id)
            return true
        }

        private fun place(view: View?, y: Int) {
            val lp = view!!.getLayoutParams() as FrameLayout.LayoutParams
            if (lp.topMargin != y) {
                lp.topMargin = y
                view.setLayoutParams(lp)
                view.invalidate()
            }
        }
    }
}
