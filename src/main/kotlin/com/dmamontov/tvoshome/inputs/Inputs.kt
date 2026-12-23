// Ported to Kotlin and modified by dmamontov for tvOS Home.
package com.dmamontov.tvoshome

import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.media.tv.TvContract
import android.media.tv.TvInputInfo
import android.media.tv.TvInputManager
import android.net.Uri
import java.util.ArrayList

/**
 * TV inputs (HDMI, AV, component, tuner) from Android's TV input framework, and switching to
 * one the way the stock home app does: VIEW the input's passthrough "channel" so the TV app
 * shows it. Boxes without inputs (e.g. a Mi Box) report none, and the Inputs card and button hide.
 */
object Inputs {
    const val K_CARD: String = "inputs_card"
    const val K_BUTTON: String = "inputs_button"
    private val GLYPHS: Array<String> = arrayOf<String>("input", "usb", "antenna", "hdmi", "av", "component", "svideo", "scart", "vga", "displayport")

    /** File/media apps that can browse a USB drive, in order of preference. */
    val USB_APPS: Array<String> = arrayOf<String>("com.droidlogic.mediacenter", "com.droidlogic.FileBrower", "com.yunfang.files", "nextapp.fx", "com.android.documentsui")

    class Input {
        var id: String? = null
        var label: String? = null
        var customLabel: String? = null
        var portLabel: String? = null
        var type: Int = 0
        var passthrough: Boolean = false
        var state = -1
        var disconnected: Boolean
            get() = state == TvInputManager.INPUT_STATE_DISCONNECTED
            set(value) { state = if (value) TvInputManager.INPUT_STATE_DISCONNECTED else -1 }
        var usb: Boolean = false
        var usbPath: String? = null
        var classification: Int = -1

        fun classifyPort() {
            // A user label like "Cable" must never turn a physical input into a tuner.
            if (NativeCore.READY) classification = classify(type, usb, id, portLabel ?: label)
        }
    }

    @JvmStatic private external fun classify(type: Int, usb: Boolean, id: String?, label: String?): Int

    @JvmStatic private external fun port0(label: String): String?

    fun prefs(c: Context): SharedPreferences {
        return c.getSharedPreferences("inputs", Context.MODE_PRIVATE)
    }

    fun showCard(c: Context): Boolean {
        return prefs(c).getBoolean(K_CARD, true)
    }

    fun showButton(c: Context): Boolean {
        return prefs(c).getBoolean(K_BUTTON, true)
    }

    fun hdmi(input: Input): Boolean = input.passthrough && input.type == TvInputInfo.TYPE_HDMI

    fun portTitle(input: Input): String? {
        val connector = connectorLabel(input) ?: return input.label
        if (input.label.isNullOrBlank() || connector.equals(input.label, ignoreCase = true) ||
            input.portLabel.equals(input.label, ignoreCase = true)) return connector
        return "$connector · ${input.label}"
    }

    // Some TV providers report e.g. "HDMI 2(ARC)". Keep the actual ID and custom name untouched.
    fun connectorLabel(input: Input): String? {
        val label = input.portLabel?.takeIf { it.isNotBlank() } ?: return null
        val bracket = label.indexOf('(')
        return if (bracket > 0 && label[bracket - 1].isDigit())
            label.substring(0, bracket) + " " + label.substring(bracket) else label
    }

    /** HDMI and other external sources. Tuners (antenna, cable, satellite, analog/digital) stay out of the picker. */
    fun external(c: Context): List<Input> {
        val out = ArrayList<Input>()
        for (`in` in list(c)) if (!tuner(`in`)) out.add(`in`)
        return out
    }

    fun tuner(`in`: Input?): Boolean {
        if (`in` == null || `in`.usb) return false
        if (`in`.classification >= 0) return (`in`.classification and 16) != 0
        if (`in`.type == TvInputInfo.TYPE_TUNER) return true
        val id = if (`in`.id == null) "" else `in`.id!!.lowercase(java.util.Locale.ROOT)
        val label = (`in`.portLabel ?: `in`.label).orEmpty().lowercase(java.util.Locale.ROOT)
        if (id.contains("hdmi") || label.contains("hdmi")) return false
        val blob = label + " " + id
        val keys = arrayOf<String>("tuner", "antenna", "aerial", "cable", "satellite", "dvb", "atsc", "isdb", "analog", "atv", "dtv", "broadcast", "эфир", "антен", "кабель", "спутник")
        for (k in keys) if (blob.contains(k)) return true
        return false
    }

    /** Hardware inputs in a natural order: HDMI first, then AV and the rest, tuner last. */
    fun list(c: Context): List<Input> {
        val out = ArrayList<Input>()
        val tm: TvInputManager?
        try {
            tm = c.getSystemService(Context.TV_INPUT_SERVICE) as TvInputManager?
        } catch (e: Exception) {
            return out
        }

        if (tm == null) return out
        val infos: List<TvInputInfo>
        try {
            infos = tm.getTvInputList()
        } catch (e: Exception) {
            return out
        }

        for (info in infos) {
            try {
                if (info.isHidden(c) || info.getParentId() != null) continue
                if (!info.isPassthroughInput() && info.getType() != TvInputInfo.TYPE_TUNER) continue
                // Only the TV's own hardware (HDMI, AV, built-in tuner): their ids end in "/HW<n>".
                // App-provided channel sources (Mi TV+, VLC previews...) are not inputs.
                if (!info.getId().contains("/HW")) continue
                val `in` = Input()
                `in`.id = info.getId()
                `in`.type = info.getType()
                `in`.passthrough = info.isPassthroughInput()
                `in`.customLabel = info.loadCustomLabel(c)?.toString()?.takeIf { it.isNotEmpty() }
                val label = info.loadLabel(c)
                `in`.portLabel = if (label == null) null else tidy(label.toString().trim({ it <= ' ' }), `in`.type)
                `in`.label = `in`.customLabel ?: `in`.portLabel ?: "Input"
                `in`.state = try { tm.getInputState(info.id) } catch (_: RuntimeException) { -1 }
                `in`.classifyPort()
                out.add(`in`)
            } catch (ignored: Exception) {
                // skip inputs that can't be read
            }
        }
        out.sortWith(InputTile.portOrder)
        // A plugged-in USB drive shows as its own source (opens the TV's file or media app).
        if (!out.isEmpty()) {
            try {
                val sm = c.getSystemService<android.os.storage.StorageManager>(android.os.storage.StorageManager::class.java)
                for (v in sm.getStorageVolumes()) {
                    val root = TvStorage.removableRoot(v) ?: continue
                    val `in` = Input()
                    `in`.id = "usb:" + v.getUuid()
                    `in`.usb = true
                    `in`.usbPath = root.path
                    val d = v.getDescription(c)
                    `in`.label = if (d == null || d.isEmpty()) "USB" else "USB \u00b7 " + d
                    `in`.classifyPort()
                    out.add(`in`)
                }
            } catch (ignored: Exception) {
                // no storage info
            }
        }
        return out
    }

    fun rank(`in`: Input): Int {
        if (`in`.classification >= 0) return `in`.classification.ushr(8)
        when (`in`.type) {
            TvInputInfo.TYPE_HDMI -> return 0
            TvInputInfo.TYPE_DISPLAY_PORT -> return 1
            TvInputInfo.TYPE_COMPONENT -> return 2
            TvInputInfo.TYPE_COMPOSITE -> return 3
            TvInputInfo.TYPE_TUNER -> return 9
            else -> return 5
        }
    }

    /** "HDMI1" -> "HDMI 1", "AV1" -> "AV 1"; tuners read "TV". */
    fun tidy(s: String, type: Int): String? {
        if (type == TvInputInfo.TYPE_TUNER && (s.uppercase().contains("TV") || s.isEmpty())) return "TV"
        if (NativeCore.READY) {
            val label = port0(s)
            if (label != null) return label
        }
        return s.replace(("^([A-Za-z]+)(\\d+)$").toRegex(), "$1 $2")
    }

    /** Glyph for an input: from its type, or its name when the type is generic (e.g. "USB", "AV"). */
    fun glyph(`in`: Input): String {
        if (`in`.classification >= 0) return GLYPHS[`in`.classification and 15]
        if (`in`.usb) return "usb"
        when (`in`.type) {
            TvInputInfo.TYPE_TUNER -> return "antenna"
            TvInputInfo.TYPE_HDMI -> return "hdmi"
            TvInputInfo.TYPE_COMPOSITE -> return "av"
            TvInputInfo.TYPE_COMPONENT -> return "component"
            TvInputInfo.TYPE_SVIDEO -> return "svideo"
            TvInputInfo.TYPE_SCART -> return "scart"
            TvInputInfo.TYPE_VGA, TvInputInfo.TYPE_DVI -> return "vga"
            TvInputInfo.TYPE_DISPLAY_PORT -> return "displayport"
            else -> {}
        }
        val l = (`in`.portLabel ?: `in`.label).orEmpty().uppercase(java.util.Locale.ROOT)
        if (l.contains("USB") || l.contains("MEDIA")) return "usb"
        if (l.contains("HDMI")) return "hdmi"
        if (l.startsWith("AV") || l.contains("COMPOSITE")) return "av"
        if (l.contains("YPBPR") || l.contains("COMPONENT")) return "component"
        if (l.contains("VGA") || l.contains("PC")) return "vga"
        if (l.contains("SCART")) return "scart"
        if (l.contains("TV") || l.contains("DTV") || l.contains("ATV")) return "antenna"
        return "input"
    }

    fun channelIntent(`in`: Input?): Intent {
        val uri = if (`in`!!.passthrough) TvContract.buildChannelUriForPassthroughInput(`in`.id) else TvContract.buildChannelsUriForInput(`in`.id)
        return Intent(Intent.ACTION_VIEW)
            .setDataAndType(uri, if (`in`.passthrough) TvContract.Channels.CONTENT_ITEM_TYPE else TvContract.Channels.CONTENT_TYPE)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    }

    /** Switches the TV to the input. Returns false when no app can show it. */
    fun open(c: Context, `in`: Input): Boolean {
        if (`in`.usb) {
            `in`.usbPath?.let { path ->
                try {
                    c.startActivity(FilesActivity.usbIntent(c, path).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                    return true
                } catch (_: RuntimeException) { /* Keep vendor browsers as fallback. */ }
            }
            for (pkg in USB_APPS) {
                var l: Intent? = c.getPackageManager().getLeanbackLaunchIntentForPackage(pkg)
                if (l == null) l = c.getPackageManager().getLaunchIntentForPackage(pkg)
                if (l != null) {
                    c.startActivity(l.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                    return true
                }
            }
            return false
        }
        val i = channelIntent(`in`)
        try {
            c.startActivity(i)
            return true
        } catch (e: Exception) {
            try {
                c.startActivity(Intent(Intent.ACTION_VIEW, i.getData()).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                return true
            } catch (e2: Exception) {
                return false
            }
        }
    }
}
