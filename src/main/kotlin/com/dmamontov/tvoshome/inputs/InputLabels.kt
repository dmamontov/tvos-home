package com.dmamontov.tvoshome

import android.content.Context
import android.media.tv.TvInputManager
import android.net.Uri
import android.provider.Settings

/** Android TV stores the current user's input labels together, including hidden and CEC inputs. */
internal object InputLabels {
    private const val KEY = "tv_input_custom_labels"

    fun save(c: Context, port: Inputs.Input, text: String): Boolean {
        val id = port.id ?: return false
        if (!InputTile.eligible(port) || !LocalAdb.hasWriteSecureSettings(c)) return false
        val label = text.trim().takeIf { it.isNotEmpty() }
        if (label?.any { it.isISOControl() } == true) return false
        return try {
            val manager = c.getSystemService(TvInputManager::class.java) ?: return false
            val info = manager.getTvInputInfo(id) ?: return false
            if (!info.isPassthroughInput || info.parentId != null || info.isHidden(c) ||
                info.loadCustomLabel(c)?.toString() != port.customLabel) return false
            if (label == port.customLabel) return true

            val resolver = c.contentResolver
            val raw = Settings.Secure.getString(resolver, KEY)
            val next = rewrite(raw.orEmpty(), id, port.customLabel, label, Uri::encode, Uri::decode)
                ?: return false
            // Never write a table captured when the editor opened.
            if (Settings.Secure.getString(resolver, KEY) != raw ||
                !Settings.Secure.putString(resolver, KEY, next)) return false

            InputTile.invalidate(c)
            // Some vendors only allow the service owner to send this notification.
            try {
                manager.updateTvInputInfo(info)
            } catch (_: RuntimeException) { }
            info.loadCustomLabel(c)?.toString() == label
        } catch (_: RuntimeException) {
            false
        }
    }

    /** Keep unrelated entries byte-for-byte. Reject a stale or ambiguous edit. */
    internal fun rewrite(
        raw: String, id: String, previous: String?, label: String?,
        encode: (String) -> String, decode: (String) -> String
    ): String? {
        if (id.isEmpty() || label?.isBlank() == true) return null
        val entries = if (raw.isEmpty()) mutableListOf() else raw.split(':').toMutableList()
        var index = -1
        for ((i, entry) in entries.withIndex()) {
            val comma = entry.indexOf(',')
            if (comma <= 0 || comma == entry.lastIndex || comma != entry.lastIndexOf(',')) return null
            if (decode(entry.substring(0, comma)) != id) continue
            if (index >= 0 || decode(entry.substring(comma + 1)) != previous) return null
            index = i
        }
        if (index < 0 && previous != null) return null
        if (previous == label) return raw
        if (label == null) {
            entries.removeAt(index)
        } else {
            val pair = "${encode(id)},${encode(label)}"
            if (index < 0) entries.add(pair) else entries[index] = pair
        }
        return entries.joinToString(":")
    }
}
