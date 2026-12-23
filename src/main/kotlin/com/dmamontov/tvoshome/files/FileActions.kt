package com.dmamontov.tvoshome

import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException
import java.io.InterruptedIOException
import java.util.ArrayList

/** Local remote-control operations. No paths are accepted from intents or the network. */
object FileActions {
    enum class Problem {
        INVALID_NAME, EXISTS, READ_ONLY, CHANGED, PARTIAL_DELETE, NO_SPACE, ORIGINAL_KEPT
    }

    class Failure(val problem: Problem) : IOException(problem.name)

    fun interface Progress {
        fun update(percent: Int)
    }

    @Throws(InterruptedIOException::class)
    private fun checkCancelled() {
        if (Thread.currentThread().isInterrupted()) throw InterruptedIOException()
    }

    @Throws(IOException::class)
    private fun writable(root: File, dir: File?) {
        checkCancelled()
        if (dir == null || !FileTree.inside(root, dir) || !dir.isDirectory()) throw Failure(Problem.CHANGED)
        if (!dir.canWrite()) throw Failure(Problem.READ_ONLY)
    }

    // A picker or a confirmation can stay open while a different app changes this path.
    @Throws(IOException::class)
    private fun check(root: File, item: FileTree.Entry) {
        if (item.file!!.isHidden()) throw Failure(Problem.CHANGED)
        checkEntry(root, item, true)
    }

    @Throws(IOException::class)
    private fun checkEntry(root: File, item: FileTree.Entry, compareFolderTime: Boolean) {
        checkCancelled()
        val file = item.file
        if ((
            !FileTree.inside(root, file) || file == root ||
                (if (item.folder) !file!!.isDirectory() else !file!!.isFile() || file.length() != item.bytes) ||
                ((!item.folder || compareFolderTime) && file.lastModified() != item.modified)
            )
        )
            throw Failure(Problem.CHANGED)
    }

    @Throws(IOException::class)
    private fun destination(root: File, dir: File, name: String): File {
        if (!FileTree.validName(name)) throw Failure(Problem.INVALID_NAME)
        writable(root, dir)
        val file = File(dir, name)
        if (file.exists() || !FileTree.inside(root, file)) throw Failure(Problem.EXISTS)
        return file
    }

    @Throws(IOException::class)
    fun createFolder(root: File, dir: File?, name: String): File {
        val folder = destination(root, dir!!, name)
        if (!folder.mkdir()) throw IOException()
        return folder
    }

    /** The confirmation and subsequent deletion refer to the very same set of paths. */
    class Deletion
    @Throws(IOException::class)
    constructor(private val root: File, selected: FileTree.Entry) {
        private val entries: MutableList<FileTree.Entry> = ArrayList<FileTree.Entry>()
        val files: Int
        val folders: Int
        val bytes: Long
        val includesHidden: Boolean

        init {
            check(root, selected)
            entries.add(selected)
            var count = 0
            var size: Long = 0
            var hidden = false
            // Parent first, without recursion. The normal browser filters hidden files,
            // but the confirmation must account for everything, including .nomedia.
            var cursor = 0
            while (cursor < entries.size) {
                val entry = entries[cursor++]
                checkCancelled()
                if (!entry.folder) {
                    count++
                    size += entry.bytes
                    continue
                }
                checkEntry(root, entry, true)
                val names = entry.file!!.list()
                if (names == null) throw Failure(Problem.READ_ONLY)
                for (name in names) {
                    checkCancelled()
                    val child = File(entry.file, name)
                    if ((
                        !FileTree.inside(selected.file, child) || child == selected.file ||
                            (!child.isFile() && !child.isDirectory())
                        )
                    )
                        throw Failure(Problem.CHANGED)
                    hidden = hidden or child.isHidden()
                    entries.add(FileTree.Entry(child))
                }
            }
            files = count
            folders = entries.size - count - (if (selected.folder) 1 else 0)
            bytes = size
            includesHidden = hidden
        }

        @Throws(IOException::class)
        fun delete(progress: Progress) {
            writable(root, entries.get(0).file!!.getParentFile())
            // Check the entire selection again before the first removal. The count
            // also catches additions on volumes with coarse timestamp resolution.
            var children: Long = 0
            for (entry in entries) {
                checkEntry(root, entry, true)
                if (entry.folder) {
                    val names = entry.file!!.list()
                    if (names == null || (names.size != 0 && !entry.file.canWrite()))
                        throw Failure(Problem.READ_ONLY)
                    children += names.size.toLong()
                }
            }
            if (children != (entries.size - 1).toLong()) throw Failure(Problem.CHANGED)

            var removed = 0
            var last = 0
            try {
                for (i in entries.indices.reversed()) {
                    val entry = entries.get(i)
                    // Removing a child changes its parent's timestamp. Never enumerate
                    // again here: a new, unconfirmed file must stay where it is.
                    checkEntry(root, entry, false)
                    if (!entry.file!!.delete()) throw IOException()
                    removed++
                    val percent = (100L * removed / entries.size).toInt()
                    if (percent > last) {
                        last = percent
                        progress.update(percent)
                    }
                }
            } catch (failure: IOException) {
                if (removed > 0) throw Failure(Problem.PARTIAL_DELETE)
                throw failure
            } catch (failure: SecurityException) {
                if (removed > 0) throw Failure(Problem.PARTIAL_DELETE)
                throw failure
            }
        }
    }

    // File.renameTo can replace an existing file. Reserve the name exclusively first.
    @Throws(IOException::class)
    private fun publish(from: File, to: File, folder: Boolean): File {
        if (!(if (folder) to.mkdir() else to.createNewFile())) throw Failure(Problem.EXISTS)
        if (from.renameTo(to)) return to
        to.delete() // Only our empty reservation.
        throw IOException()
    }

    @Throws(IOException::class)
    fun rename(root: File, item: FileTree.Entry, name: String): File {
        check(root, item)
        if (item.name == name) return item.file!!
        val target = destination(root, item.file!!.parentFile ?: throw Failure(Problem.CHANGED), name)
        return publish(item.file, target, item.folder)
    }

    @Throws(IOException::class)
    fun transfer(
        sourceRoot: File?,
        item: FileTree.Entry,
        root: File,
        dir: File?,
        move: Boolean,
        progress: Progress
    ): File {
        check(sourceRoot!!, item)
        if (item.folder) throw IOException()
        if (move) writable(sourceRoot, item.file!!.getParentFile())
        val target = destination(root, dir!!, item.name)
        // Downloads is also a shortcut into TV storage. Moving on the same volume
        // should work even when there isn't room for a second copy of a large video.
        if (move && (FileTree.inside(sourceRoot, dir) || FileTree.inside(root, item.file)))
            return publish(item.file!!, target, false)

        if (item.bytes > dir.getUsableSpace()) throw Failure(Problem.NO_SPACE)
        val part = File.createTempFile(".tvos-copy-", ".part", dir)
        var published = false
        try {
            FileInputStream(item.file).use({ `in` ->
                FileOutputStream(part).use({ out ->
                    val copied = (
                        NativeCore.READY && "Dalvik" == System.getProperty("java.vm.name") &&
                            copyNative(`in`, out, item.bytes, progress)
                        )
                    if (!copied) copyFallback(`in`, out, item.bytes, progress)
                    out.getFD().sync()
                })
            })
            check(sourceRoot, item)
            if (!FileTree.inside(root, part) || !part.isFile() || part.length() != item.bytes)
                throw Failure(Problem.CHANGED)
            publish(part, target, false)
            published = true
            if (move) {
                try {
                    check(sourceRoot, item)
                    if (!target.isFile() || target.length() != item.bytes || !item.file!!.delete())
                        throw Failure(Problem.ORIGINAL_KEPT)
                } catch (kept: IOException) {
                    throw Failure(Problem.ORIGINAL_KEPT)
                } catch (kept: SecurityException) {
                    throw Failure(Problem.ORIGINAL_KEPT)
                }
            }
            return target
        } finally
        {
            if (!published && FileTree.inside(root, part)) part.delete()
        }
    }

    @Throws(IOException::class)
    @JvmStatic
    private external fun copyDescriptors(from: Int, to: Int, length: Long, progress: Progress): Int

    @Throws(InterruptedIOException::class)
    @JvmStatic
    private fun copyProgress(progress: Progress, percent: Int) {
        checkCancelled()
        if (percent >= 0) progress.update(percent)
    }

    @Throws(IOException::class)
    fun copyNative(`in`: FileInputStream, out: FileOutputStream, length: Long, progress: Progress): Boolean {
        // Android owns both files. Only duplicate already opened descriptors, never reopen by path.
        var started = false
        try {
            android.os.ParcelFileDescriptor.dup(`in`.getFD()).use({ from ->
                android.os.ParcelFileDescriptor.dup(out.getFD()).use({ to ->
                    started = true
                    val status = copyDescriptors(from.getFd(), to.getFd(), length, progress)
                    if (status == 1) throw Failure(Problem.CHANGED)
                    if (status != 0) throw IOException()
                    return true
                })
            })
        } catch (unavailable: IOException) {
            if (started) throw unavailable
            return false
        }
    }

    @Throws(IOException::class)
    private fun copyFallback(`in`: FileInputStream, out: FileOutputStream, length: Long, progress: Progress) {
        val buffer = ByteArray(65536)
        var count: Long = 0
        var last = -1
        while (true) {
            val n = `in`.read(buffer)
            if (n == -1) break
            checkCancelled()
            count += n.toLong()
            if (count > length) throw Failure(Problem.CHANGED)
            out.write(buffer, 0, n)
            val percent = (100.0 * count / length).toInt()
            if (percent != last) {
                last = percent
                progress.update(percent)
            }
        }
        if (count != length) throw Failure(Problem.CHANGED)
    }
}
