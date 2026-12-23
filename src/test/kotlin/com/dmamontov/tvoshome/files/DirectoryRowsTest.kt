package com.dmamontov.tvoshome

import java.io.File
import java.io.RandomAccessFile
import java.nio.file.Files
import java.util.ArrayList
import java.util.Collections
import java.util.Comparator

/** Differential directory tests in a new, private folder only. */
object DirectoryRowsTest {
    private var checks: Int = 0
    private fun check(ok: Boolean, label: String) {
        if (!ok) throw AssertionError(label + " at " + checks)
        ++checks
    }

    class Row(file: File, name: String, folder: Boolean, bytes: Long, modified: Long, type: Int) : FileTree.Entry(file, name, folder, bytes, modified) {
        val kind: Int
        init {
            kind = if (folder) 0 else if (type < 0) FileTree.kindFallback(name) else type
        }
    }

    @Throws(Exception::class)
    fun read(dir: File, previous: List<Row>?): List<Row> {
        return checkNotNull(FileTree.read<Row>(dir, dir, previous, FileTree.Factory<Row>({ file, name, folder, bytes, modified, type -> Row(file, name, folder, bytes, modified, type) })))
    }

    @Throws(Exception::class)
    private fun compare(dir: File, ascii: Boolean) {
        val expected = FileTree.readFallback(dir)!!.toMutableList()
        expected.sortWith(
            Comparator.comparing<FileTree.Entry, Boolean>({ e: FileTree.Entry -> !e.folder })
                .thenComparing<String>({ e -> e.name }, String.CASE_INSENSITIVE_ORDER).thenComparing<String>({ e -> e.name })
        )
        if (NativeCore.READY) {
            val listing = FileTree.listing(dir)
            check(listing.read() && listing.ordered == ascii, "order route")
            check(listing.files.size == expected!!.size, "scan size")
        }
        val rows = read(dir, null)
        val refreshed = read(dir, rows)
        check(rows.size == expected!!.size && refreshed.size == rows.size, "size")
        check(rows === refreshed, "share unchanged snapshot")
        for (i in expected.indices) {
            val ref = expected.get(i)
            val row = rows.get(i)
            check(row.name == ref.name && row.file == ref.file, "name " + i)
            check(row.modified == ref.modified && row.bytes == ref.bytes && row.folder == ref.folder, "metadata")
            check(row.kind == (if (row.folder) 0 else FileTree.kindFallback(row.name)), "kind")
            check(row == refreshed.get(i), "reuse")
        }
    }

    class Fixture
    @Throws(Exception::class)
    constructor(parent: File) : AutoCloseable {
        val root: File
        val created: MutableList<File> = ArrayList<File>()
        init {
            root = Files.createTempDirectory(parent.toPath(), "directory-").toFile().getCanonicalFile()
        }

        @Throws(Exception::class)
        fun add(name: String, dir: Boolean): File {
            val file = File(root, name)
            if (!(if (dir) file.mkdir() else file.createNewFile())) throw AssertionError("test file")
            created.add(file)
            return file
        }

        @Throws(Exception::class)
        fun populate(count: Int) {
            val suffix = arrayOf<String>(".JpG", ".webP", ".APK", ".json", ".mp3", ".txt", ".mkv", ".bmp")
            for (i in 0 until count) {
                val base = (if (i % 3 == 0) "Запись " else if (i % 3 == 1) "_item " else "Movie ") + (i * 71 % 997)
                add(base + suffix[i % 8], i % 12 == 0)
            }
        }

        @Throws(Exception::class)
        public override fun close() {
            Collections.reverse(created)
            for (f in created) if (f.exists() && !f.delete()) throw AssertionError("fixture cleanup")
            if (!root.delete()) throw AssertionError("fixture directory")
        }
    }

    @Throws(Exception::class)
    fun verify(parent: File, brief: Boolean) {
        for (total in intArrayOf(0, 1, 13, 96, 4096, Integer.MAX_VALUE)) {
            for (pos in intArrayOf(-1, 0, 1, 13, 14, 27, total / 2, total - 1, total)) {
                for (span in intArrayOf(0, 1, 14, 23, 4096, Integer.MAX_VALUE)) {
                    val window = FileTree.window(total, pos, span)
                    if (pos < 0 || pos >= total || span < 1)
                        check(window == 0L, "invalid window")
                    else {
                        val group = (pos / span).toLong()
                        check(((window.ushr(32)) == Math.max(0, (group - 1) * span) && window.toInt().toLong() == Math.min(total.toLong(), (group + 2) * span)), "window")
                    }
                }
            }
        }
        Fixture(parent).use({ a ->
            Fixture(parent).use({ b ->
                val first = a.add("Aa.png", false)
                val last = a.add("BB.png", false)
                b.add("Aa.png", false)
                val pair = read(a.root, null)
                val other = read(b.root, pair)
                check(
                    other.size == 1 && other.get(0).file!!.getParentFile() == b.root,
                    "same name under a different parent"
                )
                check(last.delete(), "remove tail")
                val shorter = read(a.root, pair)
                check(
                    shorter !== pair && shorter.size == 1 && shorter.get(0) == pair.get(0),
                    "materialize shorter prefix"
                )
                check(first.delete() && first.mkdir(), "replace file with directory")
                val changed = read(a.root, shorter)
                check(
                    (
                        changed.size == 1 && changed.get(0).folder && changed.get(0) != shorter.get(0) &&
                            changed.get(0).kind == FileTree.OTHER
                        ),
                    "changed kind"
                )
                check(first.delete(), "remove replacement")
                check(read(a.root, changed).isEmpty(), "all rows removed")
            })
        })
        Fixture(parent).use({ f ->
            compare(f.root, true)
            f.populate(if (brief) 48 else 311)
            f.add(".ignored", false)
            f.add("Яблоко.PNG", false)
            f.add("Ёж.png", false)
            f.add("_film.jpg", false)
            val item = f.add("SerIes.APK", false)
            if (!File(f.root, "series.APK").exists()) f.add("series.APK", false)
            compare(f.root, true)
            val before = read(f.root, null)
            val extra = f.add("0new", false)
            RandomAccessFile(item, "rw").use({ write -> write.setLength(13) })
            val after = read(f.root, before)
            var same = 0
            for (row in after) {
                if (row.file == item) {
                    check(!before.contains(row) && row.bytes == 13L, "changed")
                    if (NativeCore.READY)
                        for (original in before)
                            if (original.file == item) {
                                check(original.name === row.name && original.file === row.file, "path reused on resize")
                                check(original.bytes == 0L, "old metadata untouched")
                            }
                } else if (row.file != extra && before.contains(row)) ++same
            }
            check(same == before.size - 1 && after.size == before.size + 1, "shifted rows")
            check(extra.delete(), "delete fixture")
            f.add("film 🎬 主題.MP4", false)
            f.add("Σίσυφος.Α", false)
            f.add("İstanbul.İco", false)
            f.add("кино [2025] 💿", true)
            compare(f.root, false)
            Thread.currentThread().interrupt()
            try {
                read(f.root, after)
                throw AssertionError("cancel ignored")
            } catch (ok: InterruptedException) {
                check(!Thread.interrupted(), "cancel consumed")
            }
        })
    }

    @Throws(Exception::class)
    @JvmStatic
    fun main(args: Array<String>) {
        check(NativeCore.READY == (args.size == 0 || args[0] != "fallback"), "mode")
        verify(File(if (args.size > 1) args[1] else System.getProperty("java.io.tmpdir")), args.size > 1)
        println("Directory checks=" + checks + " native=" + NativeCore.READY)
    }
}
