package com.dmamontov.tvoshome

import android.content.Context
import android.os.Build
import android.os.Environment
import android.os.storage.StorageManager
import android.os.storage.StorageVolume
import java.io.File
import java.io.IOException
import java.util.ArrayList
import java.util.LinkedHashMap

object TvStorage {
    class Place(val root: File, val name: String, val glyph: String)

    fun removableRoot(volume: StorageVolume): File? {
        if (volume.isPrimary || !volume.isRemovable) return null
        val state = volume.state
        if (state != Environment.MEDIA_MOUNTED && state != Environment.MEDIA_MOUNTED_READ_ONLY) return null
        if (Build.VERSION.SDK_INT >= 30) volume.directory?.let { return it }
        val id = volume.uuid?.takeIf { it.isNotEmpty() && it != "." && it != ".." && '/' !in it }
        return id?.let { File("/storage", it) }
    }

    private fun add(places: MutableMap<File, Place>, directory: File?, name: String, glyph: String) {
        if (directory == null) return
        try {
            val root = directory.getCanonicalFile()
            if (root.getParent() == null || !root.isDirectory() || !root.canRead() || places.containsKey(root)) return
            places.put(root, Place(root, name, glyph))
        } catch (unavailable: IOException) { /* Removed while enumerating. */ } catch (unavailable: SecurityException) {}
    }

    fun mounted(c: Context, shortcuts: Boolean = false): List<Place> {
        val places = LinkedHashMap<File, Place>()
        if (!shortcuts) {
            val primary = Environment.getExternalStorageDirectory()
            add(places, primary, I18n.s(c, "TV storage", "TV depolaması"), "memory")
            val downloads = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS)
            add(places, downloads, I18n.s(c, "Downloads", "İndirilenler"), "folder")
        }
        val manager = c.getSystemService<StorageManager>(StorageManager::class.java)
        if (manager != null) {
            for (volume in manager.getStorageVolumes()) {
                val directory = removableRoot(volume) ?: continue
                val name = volume.getDescription(c).orEmpty().ifBlank { "USB" }
                // A shortcut can exist before file access is granted. Only Files
                // resolves it to a readable, canonical volume after permission.
                if (shortcuts) {
                    val root = try { directory.canonicalFile } catch (_: IOException) { directory }
                    places[root] = Place(root, name, "usb")
                } else add(places, directory, name, "usb")
            }
        }
        // Older TV firmware sometimes publishes USB volumes only as mount points.
        for (path in arrayOf<String>("/storage", "/mnt/usb", "/mnt/usb_storage")) {
            val volumes = File(path).listFiles()
            if (volumes == null) continue
            for (volume in volumes) {
                val name = volume.getName()
                if ((
                    name.startsWith(".") || name == "self" || name == "emulated" ||
                        name == "enc_emulated"
                    )
                )
                    continue
                add(places, volume, "USB · " + name, "usb")
            }
        }
        return ArrayList<Place>(places.values)
    }
}
