package com.dmamontov.tvoshome

import android.content.Context
import android.content.Intent
import android.provider.Settings
import android.widget.Toast

/** One set of choices for Home and for Control Center above a running app. */
class PanelPicker private constructor(val title: String, count: Int, val columns: Int, val focus: Int) {
    val glyphs: Array<String?>
    val labels: Array<String?>
    val actions: Array<Runnable?>
    val statuses: Array<ControlPanelOverlay.Status?>
    // A pair of half-width capsules leaves only 54 units for both the input
    // name and its live status. Use the full width when the rows fit.
    val visibleColumns: Int
        get() = if (labels.size <= 8 && statuses.any { it is HdmiSignal }) 1 else columns
    var checked: Int = -1
    private var powerReadyAt: Long = 0

    fun accepts(view: android.view.View): Boolean {
        return (view.isShown() && ((powerReadyAt == 0L || ((view.isFocused() && android.os.SystemClock.uptimeMillis() >= powerReadyAt)))))
    }

    init {
        glyphs = arrayOfNulls<String>(count)
        labels = arrayOfNulls<String>(count)
        actions = arrayOfNulls<Runnable>(count)
        statuses = arrayOfNulls<ControlPanelOverlay.Status>(count)
    }

    private fun option(i: Int, glyph: String, label: String?, action: Runnable?) {
        glyphs[i] = glyph
        labels[i] = label
        actions[i] = action
    }

    companion object {

        fun inputs(c: Context): PanelPicker? {
            val receiver = Intent(c, AirPlayActivity::class.java)
            val page = inputChoices(
                c,
                I18n.s(c, "Inputs", "Girişler"),
                Inputs.external(c),
                { if (!ControlPanelOverlay.startExternal(c, receiver)) switchFailed(c, "AirPlay") }
            )
            if (page == null) {
                Toast.makeText(c, I18n.s(c, "This TV has no inputs", "Bu TV'de giriş bulunmuyor"), Toast.LENGTH_SHORT).show()
            }
            return page
        }

        // Keep wireless sources out of the list of configurable hardware ports.
        fun inputChoices(c: Context?, title: String, list: List<Inputs.Input>, airPlay: Runnable?): PanelPicker? {
            val count = list.size + (if (airPlay == null) 0 else 1)
            if (count == 0) return null
            val page = PanelPicker(title, count, Math.min(2, count), 0)
            for (i in list.indices) {
                val `in` = list.get(i)
                page.option(i, Inputs.glyph(`in`), `in`.label, { if (c != null && !Inputs.open(c, `in`)) switchFailed(c, `in`.label) })
                if (Inputs.hdmi(`in`)) page.statuses[i] = HdmiSignal(`in`)
                else if (`in`.disconnected) page.statuses[i] = { I18n.s(c, "Not connected", "Bağlı değil") }
            }
            if (airPlay != null) page.option(list.size, "airplay", "AirPlay", airPlay)
            return page
        }

        private fun switchFailed(c: Context, label: String?) {
            Toast.makeText(c, I18n.s(c, "Can't switch to ", "Geçilemiyor: ") + label, Toast.LENGTH_SHORT).show()
        }

        fun power(c: Context): PanelPicker {
            val page = PanelPicker(I18n.s(c, "Power", "Güç"), 2, 1, 0)
            // Ignore a second OK from the same remote press during the transition.
            page.powerReadyAt = android.os.SystemClock.uptimeMillis() + 320
            page.option(0, "power", I18n.s(c, "Power Off", "Kapat"), { LocalAdb.powerOffTv(c) })
            page.option(1, "restart", I18n.s(c, "Restart", "Yeniden başlat"), { LocalAdb.restartTv(c) })
            return page
        }

        fun smoothing(c: Context): PanelPicker {
            var current = 2
            try {
                current = Settings.Global.getInt(c.getContentResolver(), MainActivity.MJC_EFFECT, 2)
            } catch (ignored: SecurityException) {}

            val levels = MainActivity.MJC_LEVELS
            if (current < 0 || current >= levels.size) current = 2
            val page = PanelPicker(I18n.s(c, "Smoothing", "Yumuşatma"), levels.size, 2, current)
            page.checked = current
            for (i in levels.indices) {
                val level = i
                page.option(i, "wave", I18n.t(c, levels[i]), {
                    try {
                        Settings.Global.putInt(c.getContentResolver(), MainActivity.MJC_EFFECT, level)
                    } catch (ignored: SecurityException) {}
                })
            }
            return page
        }
    }
}
