package com.dmamontov.tvoshome

import java.io.File
import java.nio.charset.StandardCharsets
import java.util.AbstractList
import java.util.ArrayList
import java.util.Locale
import java.util.function.Consumer

/** Flat, visible rows for the three custom media dialogs. Preserve Android's Unicode ordering. */
class MediaPicker {

    val folders: ArrayList<String> = ArrayList<String>()
    val files: ArrayList<Item> = ArrayList<Item>()

    private var ordered: Boolean = false

    class Item(val name: String, bytes: Long) {
        val kb: Long
        init {
            this.kb = Math.max(1L, bytes / 1024L)
        }
    }

    /** Only shortcuts have individual callbacks. Regular rows use one pair
     * of handlers and produce their labels when the adapter asks for them. */
    class Choices : AbstractList<CharSequence>() {
        val labels: MutableList<String> = ArrayList<String>()
        val actions: MutableList<Runnable> = ArrayList<Runnable>()
        private var picker: MediaPicker? = null
        private var backup: Boolean = false
        private var badges: IntArray? = null
        private var suffix: String? = null
        private var openFolder: Consumer<String>? = null
        private var openFile: Consumer<String>? = null

        fun entries(
            picker: MediaPicker,
            mode: Int,
            badges: IntArray?,
            suffix: String?,
            openFolder: Consumer<String>,
            openFile: Consumer<String>?
        ) {
            this.picker = picker
            this.backup = mode == BACKUPS
            this.badges = badges
            this.suffix = suffix
            this.openFolder = openFolder
            this.openFile = openFile
        }

        public override val size: Int get() {
            return labels.size + (if (picker == null) 0 else picker!!.folders.size + picker!!.files.size)
        }

        // A nonnegative index selects a folder. A complemented index selects
        // a file. Only the restore dialog lists files ahead of directories.
        private fun index(row: Int): Int {
            val i = row - labels.size
            if (backup) return if (i < picker!!.files.size) i.inv() else i - picker!!.files.size
            return if (i < picker!!.folders.size) i else (i - picker!!.folders.size).inv()
        }

        public override fun get(row: Int): CharSequence? {
            if (row < 0 || row >= size) throw IndexOutOfBoundsException()
            if (row < labels.size) return labels.get(row)
            val index = index(row)
            if (index >= 0)
                return label(
                    picker!!.folders.get(index),
                    true,
                    backup,
                    (if (badges == null) 0 else badges!![index]).toLong(),
                    suffix
                )
            val item = picker!!.files.get(index.inv())
            return label(item.name, false, backup, item.kb, null)
        }

        fun choose(row: Int) {
            if (row < 0 || row >= size) return
            if (row < labels.size) {
                actions.get(row).run()
                return
            }
            val index = index(row)
            if (index >= 0)
                openFolder!!.accept(picker!!.folders.get(index))
            else
                openFile!!.accept(picker!!.files.get(index.inv()).name)
        }
    }

    private fun prepare(count: Int, directories: Int, sorted: Boolean) {
        folders.ensureCapacity(folders.size + directories)
        files.ensureCapacity(files.size + count - directories)
        ordered = sorted
    }

    private fun add(name: String, folder: Boolean, bytes: Long, kind: Int) {
        if (folder)
            folders.add(name)
        else
            files.add(Item(name, bytes))
    }

    private fun sorted(): MediaPicker {
        folders.sortWith(String.CASE_INSENSITIVE_ORDER)
        files.sortWith({ a, b -> a.name.compareTo(b.name, ignoreCase = true) })
        return this
    }

    companion object {
        const val FOLDERS: Int = 1
        const val PHOTOS: Int = 2
        const val ICONS: Int = 3
        const val BACKUPS: Int = 4

        @JvmStatic external fun scan0(path: ByteArray, sink: MediaPicker, mode: Int): Boolean

        @JvmStatic private external fun label0(name: String, folder: Boolean, backup: Boolean, value: Long, suffix: String?): String?

        fun label(name: String, folder: Boolean, backup: Boolean, value: Long, suffix: String?): String? {
            if (NativeCore.READY) {
                val text = label0(name, folder, backup, value, suffix)
                if (text != null) return text
            }
            if (!folder) return (if (backup) "📄  " else "🖼️  ") + name + "  (" + value + " KB)"
            if (value <= 0) return "📁  " + name
            return "📁  " + name + "  (" + (if (backup) suffix else value.toString() + " " + suffix) + ")"
        }

        fun read(dir: File, mode: Int): MediaPicker {
            val picker = MediaPicker()
            if ((
                NativeCore.READY && dir.isAbsolute() &&
                    scan0(dir.getPath().toByteArray(StandardCharsets.UTF_8), picker, mode)
                )
            )
                return if (picker.ordered) picker else picker.sorted()
            // A symlink, nonstandard encoding or unsupported volume requires platform File semantics.
            picker.folders.clear()
            picker.files.clear()
            val children = dir.listFiles()
            if (children != null)
                for (child in children) {
                    if (child == null) continue
                    val name = child.getName()
                    if (name.startsWith(".")) continue
                    if (child.isDirectory())
                        picker.folders.add(name)
                    else if ((
                        mode != FOLDERS && child.isFile() &&
                            (
                                if (mode == BACKUPS)
                                    name.lowercase(Locale.US).endsWith(".json")
                                else
                                    WallpaperFiles.image(name, mode == ICONS)
                                )
                        )
                    )
                        picker.files.add(Item(name, child.length()))
                }
            return picker.sorted()
        }
    }
}
