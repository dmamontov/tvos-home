package com.dmamontov.tvoshome

import android.content.Context
import android.content.SharedPreferences
import java.util.UUID

/** IDs are persisted. Labels and the position of an option may change. */
enum class InputPreset(
    val id: String, val title: String, val mark: Int,
    val light: Int, val middle: Int, val dark: Int
) {
    PORT("port", "", R.drawable.input_port, 0x677489, 0x384351, 0x202733),
    PLAYSTATION("ps", "PlayStation", R.drawable.playstation_mark, 0x087CEE, 0x0053C5, 0x012F94),
    XBOX("xbox", "Xbox", R.drawable.input_xbox, 0x30BC64, 0x107C36, 0x065129),
    SWITCH("switch", "Nintendo Switch", R.drawable.input_switch, 0xFF454A, 0xE60012, 0xAB0013),
    RETRO("retro", "Retro", R.drawable.input_retro, 0xB785F7, 0x7046CA, 0x3F2289),
    STATION("station", "Yandex Station", R.drawable.input_station, 0xB376FF, 0x7438EA, 0x4320A6),
    MODULE("module", "Yandex Module", R.drawable.input_module, 0xFF7338, 0xFC3523, 0xCC141B),
    SBER("sber", "SberBox", R.drawable.input_sber, 0x102F33, 0x0D1B29, 0x050915),
    XIAOMI("xiaomi", "Xiaomi TV", R.drawable.input_xiaomi, 0xFFAA35, 0xFF6900, 0xDF4206),
    APPLE("apple", "Apple TV", R.drawable.input_tv, 0x55565C, 0x1F2025, 0x060609),
    ANDROID("android", "Android TV", R.drawable.input_android, 0x365573, 0x162C46, 0x07162D),
    WINK("wink", "Wink", R.drawable.input_wink, 0x48148C, 0x24045E, 0x0D0732),
    TRICOLOR("tricolor", "Tricolor", R.drawable.input_tricolor, 0xFFFFFF, 0xF2F6FF, 0xD5DDEA),
    MTS("mts", "MTS TV", R.drawable.input_mts, 0xFF514A, 0xF31120, 0xCD0024),
    PC("pc", "Computer", R.drawable.input_pc, 0x5DAEF8, 0x1961CA, 0x19398A),
    BEELINK("beelink", "Beelink", R.drawable.input_beelink, 0xFFFFFF, 0xF4F3F2, 0xD6D8DD),
    LAPTOP("laptop", "Laptop", R.drawable.input_laptop, 0x69C7D8, 0x1C8FA1, 0x145776),
    SOUNDBAR("soundbar", "Soundbar", R.drawable.input_audio, 0x596175, 0x24293C, 0x121522);

    fun label(c: Context, port: Inputs.Input): String = when (this) {
        PORT -> port.label ?: "HDMI"
        STATION -> I18n.s(c, title, "Yandex Station")
        MODULE -> I18n.s(c, title, "Yandex Module")
        TRICOLOR -> I18n.s(c, title, "Tricolor")
        MTS -> I18n.s(c, title, "MTS TV")
        PC -> I18n.s(c, title, "Bilgisayar")
        LAPTOP -> I18n.s(c, title, "Dizüstü bilgisayar")
        RETRO -> I18n.s(c, title, "Retro konsol")
        SOUNDBAR -> I18n.s(c, title, "Ses çubuğu")
        else -> title
    }

    companion object {
        val options = values()
    }
}

/** The port owns its position. Each device on that port owns its name and artwork. */
class InputTile private constructor(val port: Inputs.Input, val key: String, val preset: InputPreset) {
    val editKey: String = if (key == MainActivity.PLAYSTATION_KEY && preset == InputPreset.PLAYSTATION)
        key else "$key.${preset.id}"

    fun label(c: Context): String {
        val fallback = preset.label(c, port)
        return MainActivity.getCustomAppName(c, editKey, null, fallback) ?: fallback
    }

    fun withPreset(value: InputPreset) = InputTile(port, key, value)

    /** Editing a saved preset must not undo a profile's choice to hide it. */
    fun select(c: Context) {
        val prefs = Inputs.prefs(c)
        prefs.edit().putString(PREFIX + port.id, preset.id)
            .putInt(REVISION, revision(c) + 1).apply()
    }

    /** Use the same membership as the long-press menu and Hidden Apps. Keep
     * the port, order key, label and custom art intact across hide/show. */
    fun setShown(c: Context, shown: Boolean) {
        val home = Profiles.homePrefs(c)
        val hidden = home.getStringSet(MainActivity.PREF_HIDDEN, emptySet()).orEmpty()
        val other = home.getStringSet(MainActivity.PREF_OTHER, emptySet()).orEmpty()
        val change = home.edit().putStringSet(MainActivity.PREF_HIDDEN, if (shown) hidden - key else hidden + key)
        if (key in other) change.putStringSet(MainActivity.PREF_OTHER, other - key)
        change.apply()
        select(c)
    }

    companion object {
        private const val PREFIX = "tile:"
        const val AIRPLAY_KEY = "special:airplay"
        private const val SHOW_AIRPLAY = "airplay_tile"
        private const val REVISION = "tile_revision"
        private const val LEGACY = "playstation_hdmi"

        // Keep the same physical order on Home and in Settings, even after renaming a tile.
        val portOrder = compareBy<Inputs.Input>({ Inputs.rank(it) }, { it.portLabel }, { it.id })

        fun revision(c: Context): Int = Inputs.prefs(c).getInt(REVISION, 0)

        fun showAirPlay(c: Context) = Profiles.homePrefs(c).getBoolean(SHOW_AIRPLAY, false)

        fun setAirPlay(c: Context, enabled: Boolean) {
            Profiles.homePrefs(c).edit().putBoolean(SHOW_AIRPLAY, enabled).apply()
            invalidate(c)
        }

        fun invalidate(c: Context) {
            Inputs.prefs(c).edit().putInt(REVISION, revision(c) + 1).apply()
        }

        fun eligible(port: Inputs.Input): Boolean =
            !port.id.isNullOrBlank() && port.passthrough && !port.usb && (Inputs.hdmi(port) || !Inputs.tuner(port))

        fun read(prefs: SharedPreferences, port: Inputs.Input, includeDisabled: Boolean = false): InputTile? {
            return resolve(port, prefs.getString(LEGACY, null), prefs.getString(PREFIX + port.id, null), includeDisabled)
        }

        internal fun resolve(port: Inputs.Input, previous: String?, stored: String?, includeDisabled: Boolean = false): InputTile? {
            if (!eligible(port)) return null
            val legacy = previous == port.id && Inputs.hdmi(port)
            val preset = if (stored == null && legacy) InputPreset.PLAYSTATION
                         else InputPreset.options.firstOrNull { it.id == stored }
            if (preset == null && !includeDisabled) return null
            // Provider IDs can contain commas, slashes and non-ASCII characters.
            // Keep order tokens and custom icon filenames independent of labels.
            val key = if (legacy) MainActivity.PLAYSTATION_KEY else
                "special:input:" + UUID.nameUUIDFromBytes(port.id!!.toByteArray(Charsets.UTF_8))
            return InputTile(port, key, preset ?: InputPreset.PORT)
        }
    }
}
