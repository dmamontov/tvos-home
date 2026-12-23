package com.dmamontov.tvoshome

import java.io.File
import java.io.IOException
import java.nio.charset.StandardCharsets
import java.util.ArrayList
import java.util.Comparator
import java.util.Locale

/** A directory is read only when opened. Don't walk the whole disk or follow links. */
object FileTree {

    const val OTHER: Int = 0
    const val PHOTO: Int = 1
    const val APK: Int = 2
    private val PLAIN = Factory<Entry> { file, name, folder, bytes, modified, kind -> Entry(file, name, folder, bytes, modified) }
    open class Entry(val file: File?, val name: String, val folder: Boolean, val bytes: Long, val modified: Long) {

        constructor(file: File) : this(file, file.getName(), file.isDirectory()) {}

        private constructor(file: File, name: String, folder: Boolean) : this(file, name, folder, if (folder) 0 else file.length(), file.lastModified()) {}
    }

    fun validName(name: String): Boolean {
        if (NativeCore.READY) {
            val valid = NativeCore.fileName(name)
            if (valid >= 0) return valid == 1
        }
        return validNameFallback(name)
    }

    fun validNameFallback(name: String?): Boolean {
        return (
            name != null && !name.isEmpty() && !name.startsWith(".") && !name.endsWith(".") &&
                name == name.trim({ it <= ' ' }) && name.toByteArray(StandardCharsets.UTF_8).size <= 238 &&
                !name.matches(("(?s).*[\\p{Cc}\\p{Cf}/\\\\:*?\"<>|\\uFFFD].*").toRegex())
            )
    }

    fun extension(name: String): String {
        val dot = name.lastIndexOf('.')
        return if (dot <= 0) "" else name.substring(dot + 1).lowercase(Locale.ROOT)
    }

    @JvmStatic private external fun fileKind(name: String): Int

    fun kind(name: String): Int {
        if (NativeCore.READY) {
            val result = fileKind(name)
            if (result >= 0) return result
        }
        return kindFallback(name)
    }

    fun image(name: String): Boolean {
        return kind(name) == PHOTO
    }

    fun kindFallback(name: String): Int {
        when (extension(name)) {
            "jpg", "jpeg", "png", "webp", "bmp", "heic", "heif", "avif", "gif" -> return PHOTO
            "apk" -> return APK
            else -> return OTHER
        }
    }

    fun inside(root: File?, file: File?): Boolean {
        if (root == null || file == null) return false
        try {
            return (
                root == root.getCanonicalFile() && file == file.getCanonicalFile() &&
                    (file == root || file.getPath().startsWith(root.getPath() + File.separator))
                )
        } catch (inaccessible: IOException) {
            return false
        } catch (inaccessible: SecurityException) {
            return false
        }
    }

    @Throws(InterruptedException::class)
    @JvmStatic
    private external fun scan0(path: ByteArray, reader: Listing<*>, previous: Array<out String?>?): Boolean

    @JvmStatic private external fun window0(total: Int, position: Int, span: Int): Long

    fun window(total: Int, position: Int, span: Int): Long {
        if (NativeCore.READY) return window0(total, position, span)
        if (total <= 0 || position < 0 || position >= total || span < 1) return 0
        val anchor = position - position % span
        return (Math.max(0, anchor - span).toLong() shl 32) or Math.min(total.toLong(), anchor + 2L * span)
    }

    @Throws(InterruptedException::class)
    @JvmStatic
    private fun checkListing() {
        if (Thread.interrupted()) throw InterruptedException()
    }

    fun interface Factory<T : Entry> {
        fun create(file: File, name: String, folder: Boolean, bytes: Long, modified: Long, kind: Int): T
    }

    // A refreshed listing may share immutable, unchanged rows with its
    // immediately preceding snapshot. Always recheck access and metadata.
    class Listing<T : Entry>(private val directory: File, private val previous: List<T>?, private val factory: Factory<T>) {
        val files: ArrayList<T> = ArrayList<T>()
        private var shared: Int = 0
        private var expected: Int = 0
        var ordered: Boolean = false

        @Throws(InterruptedException::class)
        fun read(): Boolean {
            checkListing()
            var names: Array<String?>? = null
            if (previous != null && !previous.isEmpty() && previous.size <= 4096) {
                names = arrayOfNulls<String>(previous.size)
                for (i in names.indices) names[i] = previous.get(i).name
            }
            return scan0(directory.getAbsolutePath().toByteArray(StandardCharsets.UTF_8), this, names)
        }

        private fun prepare(count: Int, sorted: Boolean) {
            if (files.isEmpty() && shared == 0) expected = count
            ordered = sorted
        }

        // JNI supplies an index only after an exact UTF-16 name match.
        // An old name says nothing about the file's current kind or access.
        @Throws(InterruptedException::class)
        private fun reuse(index: Int, folder: Boolean, bytes: Long, kind: Int) {
            checkListing()
            val old = previous!!.get(index)
            inspect(old.name, folder, bytes, kind, old)
        }

        @Throws(InterruptedException::class)
        private fun add(name: String, folder: Boolean, bytes: Long, kind: Int) {
            checkListing()
            inspect(name, folder, bytes, kind, if (previous == null) null else find(name, folder))
        }

        private fun samePath(file: File, name: String): Boolean {
            val parent = directory.getPath()
            val path = file.getPath()
            val separator = parent.length
            val start = separator + (if (parent.endsWith(File.separator)) 0 else 1)
            return (
                path.length == start + name.length && path.startsWith(parent) &&
                    (start == separator || path[separator] == File.separatorChar) &&
                    path.endsWith(name)
                )
        }

        private fun inspect(name: String, folder: Boolean, bytes: Long, kind: Int, old: T?) {
            val child = if (old != null && samePath(old.file!!, name)) old.file else File(directory, name)
            try {
                if (child.canRead() && child.getPath() == child.getCanonicalPath())
                    accept(child, name, folder, bytes, kind, old)
            } catch (unavailable: IOException) {
                // The entry disappeared during the scan.
            } catch (unavailable: SecurityException) {}
        }

        private fun accept(child: File, name: String, folder: Boolean, bytes: Long, kind: Int, old: T?) {
            // Preserve java.io.File's timestamp precision for FileActions.
            val modified = child.lastModified()
            if ((
                old != null && old.folder == folder && old.bytes == bytes && old.modified == modified &&
                    child == old.file
                )
            ) {
                if (files.isEmpty() && shared < previous!!.size && previous.get(shared) === old) {
                    ++shared
                    return
                }
                append(old)
            } else {
                append(factory.create(child, name, folder, bytes, modified, kind))
            }
        }

        // Delay allocating a second reference array until something changes.
        private fun materialize() {
            if (files.isEmpty()) files.ensureCapacity(Math.max(expected, shared))
            for (i in 0 until shared) files.add(previous!!.get(i))
            shared = 0
        }

        private fun append(row: T?) {
            if (files.isEmpty()) materialize()
            files.add(row!!)
        }

        // A new file can shift the rest of a sorted page. The prior snapshot
        // is always in display order, even when the platform sorts this scan.
        private fun find(name: String, folder: Boolean): T? {
            val index = shared + files.size
            if (index < previous!!.size) {
                val old = previous.get(index)
                if (folder == old.folder && name == old.name) return old
            }
            var lo = 0
            var hi = previous.size
            while (lo < hi) {
                val mid = (lo + hi).ushr(1)
                val old = previous.get(mid)
                val cmp = compare(folder, name, old.folder, old.name)
                if (cmp == 0) return old
                if (cmp < 0)
                    hi = mid
                else
                    lo = mid + 1
            }
            return null
        }

        fun finish(): List<T>? {
            if (files.isEmpty() && previous != null && shared == previous.size) return previous
            if (shared != 0) materialize()
            if (!ordered) {
                files.sortWith(Order.BY_NAME)
                if (previous != null && previous.size == files.size) {
                    for (i in files.indices)
                        if (files.get(i) !== previous.get(i)) return files
                    return previous
                }
            }
            return files
        }

        @Throws(IOException::class, InterruptedException::class)
        fun fallback(): List<T>? {
            files.clear()
            shared = 0
            ordered = false
            val children = directory.listFiles()
            if (children == null) throw IOException()
            expected = children.size
            for (child in children) {
                checkListing()
                try {
                    if (child.isHidden() || !child.canRead()) continue
                    val folder = child.isDirectory()
                    if ((folder || child.isFile()) && child.getPath() == child.getCanonicalPath()) {
                        val name = child.getName()
                        accept(
                            child,
                            name,
                            folder,
                            if (folder) 0 else child.length(),
                            -1,
                            if (previous == null) null else find(name, folder)
                        )
                    }
                } catch (unavailable: IOException) {
                    // A file removed during enumeration doesn't hide its neighbours.
                } catch (unavailable: SecurityException) {}
            }
            return finish()
        }
    }

    private fun compare(aFolder: Boolean, a: String, bFolder: Boolean, b: String): Int {
        if (aFolder != bFolder) return if (aFolder) -1 else 1
        val order = String.CASE_INSENSITIVE_ORDER.compare(a, b)
        return if (order != 0) order else a.compareTo(b)
    }

    private object Order {
        val BY_NAME = Comparator<Entry> { a, b -> compare(a.folder, a.name, b.folder, b.name) }
    }

    fun listing(directory: File): Listing<Entry> {
        return Listing<Entry>(directory, null, PLAIN)
    }

    @Throws(IOException::class, InterruptedException::class)
    fun read(root: File, directory: File): List<Entry>? {
        return read<Entry>(root, directory, null, PLAIN)
    }

    @Throws(IOException::class, InterruptedException::class)
    fun <T : Entry> read(root: File, directory: File?, previous: List<T>?, factory: Factory<T>): List<T>? {
        if (!inside(root, directory)) throw IOException()
        val reader = Listing<T>(directory!!, previous, factory)
        if (NativeCore.READY && directory.isAbsolute() && reader.read()) return reader.finish()
        return reader.fallback()
    }

    @Throws(IOException::class, InterruptedException::class)
    fun readFallback(directory: File): List<Entry>? {
        return listing(directory).fallback()
    }

    fun sample(width: Int, height: Int): Int {
        if (NativeCore.READY && width > 0 && height > 0) return NativeCore.sample(width, height, false)
        var sample = 1
        while ((((width + sample.toLong() - 1) / sample) * ((height + sample.toLong() - 1) / sample) > 2400000 || Math.max(width, height) / sample > 4096))
            sample *= 2
        return sample
    }
}
