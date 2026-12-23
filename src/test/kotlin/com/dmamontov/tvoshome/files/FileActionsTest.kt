package com.dmamontov.tvoshome

import com.dmamontov.tvoshome.FileActions.Problem.*
import java.io.File
import java.io.IOException
import java.io.InterruptedIOException
import java.io.UncheckedIOException
import java.nio.file.Files
import java.nio.file.Path
import java.util.Arrays
import java.util.Comparator
import java.util.Random
import java.util.stream.Stream

/** Only temporary local directories. Neither Android permissions nor ADB are needed. */
object FileActionsTest {
    private fun interface Operation {
        @Throws(IOException::class)
        fun run()
    }

    private fun check(ok: Boolean, message: String) {
        if (!ok) throw AssertionError(message)
    }

    @Throws(IOException::class)
    private fun fails(problem: FileActions.Problem, operation: Operation) {
        try {
            operation.run()
        } catch (expected: FileActions.Failure) {
            check(expected.problem == problem, "unexpected failure " + expected.problem)
            return
        }

        throw AssertionError("expected " + problem)
    }

    private fun entry(file: File): FileTree.Entry {
        return FileTree.Entry(file)
    }

    @Throws(IOException::class)
    private fun delete(root: File, item: FileTree.Entry) {
        FileActions.Deletion(root, item).delete({ p -> })
    }

    @Throws(IOException::class)
    private fun folderTests(root: File, outside: File) {
        val folder = Files.createDirectory(root.toPath().resolve("Сериал"))
        val nested = Files.createDirectories(folder.resolve("Сезон 1/Эпизоды"))
        Files.createDirectory(folder.resolve("Пустая"))
        Files.createDirectory(folder.resolve(".cache"))
        Files.write(folder.resolve(".cache/.hidden"), ByteArray(7))
        Files.write(folder.resolve(".nomedia"), ByteArray(0))
        val video = Files.write(nested.resolve("01.mp4"), ByteArray(11))
        val selected = entry(folder.toFile())
        val preview = FileActions.Deletion(root, selected)
        check(
            preview.files == 3 && preview.folders == 4 && preview.bytes == 18L && preview.includesHidden,
            "preview counts all descendants, excludes the selected folder"
        )
        check(Files.exists(video), "preview is read-only")
        Files.write(video, ByteArray(12))
        fails(CHANGED, { preview.delete({ p -> }) })
        check(Files.exists(folder.resolve(".nomedia")) && Files.exists(video), "changed file cancels entire plan")

        val beforeAddition = FileActions.Deletion(root, selected)
        val stamp = Files.getLastModifiedTime(nested)
        Files.createFile(nested.resolve("02.mp4"))
        Files.setLastModifiedTime(nested, stamp)
        fails(CHANGED, { beforeAddition.delete({ p -> }) })
        check(Files.exists(video) && Files.exists(folder.resolve(".cache/.hidden")), "changed listing cancels before deletion")

        val link = Files.createSymbolicLink(nested.resolve("outside"), outside.toPath())
        fails(CHANGED, { delete(root, selected) })
        check(Files.exists(video) && outside.exists() && Files.isSymbolicLink(link), "nested link refused before deletion")
        Files.delete(link)
        val approved = FileActions.Deletion(root, selected)
        val percent = intArrayOf(0)
        approved.delete({ p ->
            check(p > percent[0] && p <= 100, "monotonic deletion progress")
            percent[0] = p
        })
        check(percent[0] == 100 && !Files.exists(folder) && outside.exists(), "delete complete subtree only")

        Files.createDirectory(folder)
        Files.createFile(folder.resolve("first"))
        val late = folder.resolve("arrived-after-confirmation")
        val racing = FileActions.Deletion(root, entry(folder.toFile()))
        fails(PARTIAL_DELETE, {
            racing.delete({ p ->
                try {
                    Files.createFile(late)
                } catch (e: IOException) {
                    throw UncheckedIOException(e)
                }
            })
        })
        check(Files.exists(late), "late file was never approved")
        val cancelled = FileActions.Deletion(root, entry(folder.toFile()))
        try {
            Thread.currentThread().interrupt()
            cancelled.delete({ p -> })
            throw AssertionError("cancelled deletion started")
        } catch (expected: InterruptedIOException) {
            check(Files.exists(late), "cancelled before first delete")
        } finally
        {
            Thread.interrupted()
        }
        delete(root, entry(folder.toFile()))
        println("Folder deletion OK: preview, nested and hidden items, cancellation, changes, partial failure, links")
    }

    @Throws(IOException::class)
    private fun test(temp: Path) {
        val tv = Files.createDirectory(temp.resolve("tv")).toFile()
        val usb = Files.createDirectory(temp.resolve("usb")).toFile()
        val downloads = FileActions.createFolder(tv, tv, "Загрузки")
        val destination = FileActions.createFolder(tv, tv, "Архив")
        val data = ByteArray(200000)
        Random(42).nextBytes(data)
        val original = Files.write(downloads.toPath().resolve("Файл 1.apk"), data).toFile()
        val other = File(downloads, "Файл 2.apk").apply { writeText("keep") }
        for (name in arrayOf<String>("", ".", "..", "../escape", "x/other", "bad\\name", ".hidden", "evil\u202Etxt", "a."))
            fails(INVALID_NAME, { FileActions.rename(tv, entry(original), name) })
        fails(EXISTS, { FileActions.rename(tv, entry(original), other.getName()) })
        fails(EXISTS, { FileActions.createFolder(tv, tv, "Архив") })
        check(other.toPath().toFile().readText().equals("keep"), "no overwrite")
        fails(CHANGED, { delete(tv, entry(tv)) })
        fails(CHANGED, { delete(tv, entry(usb)) })
        fails(CHANGED, { FileActions.createFolder(tv, usb, "outside") })
        folderTests(tv, usb)
        val link = Files.createSymbolicLink(tv.toPath().resolve("usb-link"), usb.toPath()).toFile()
        fails(CHANGED, { FileActions.createFolder(tv, link, "outside") })
        fails(CHANGED, { delete(tv, entry(link)) })

        val renamed = FileActions.rename(tv, entry(original), "Видео.mp4")
        check(!original.exists() && renamed.length() == 200000L, "file rename")
        val moved = FileActions.transfer(
            downloads,
            entry(renamed),
            tv,
            destination,
            true,
            { p -> throw AssertionError("moved within same storage by copying") }
        )
        check(!renamed.exists() && moved.length() == 200000L, "move from shortcut")
        try {
            FileActions.transfer(tv, entry(moved), usb, usb, true, { p -> Thread.currentThread().interrupt() })
            throw AssertionError("cancellation ignored")
        } catch (expected: InterruptedIOException) {
            Thread.interrupted()
        }

        check(moved.length() == 200000L && usb.list().size == 0, "cancel move and clean temporary file")

        val occupied = usb.toPath().resolve(moved.getName())
        fails(EXISTS, {
            FileActions.transfer(tv, entry(moved), usb, usb, true, { p ->
                if (Files.exists(occupied)) return@transfer
                try {
                    occupied.toFile().writeText("created during transfer")
                } catch (error: IOException) {
                    throw UncheckedIOException(error)
                }
            })
        })
        check(
            (
                moved.exists() && occupied.toFile().readText().equals("created during transfer") &&
                    usb.list().size == 1
                ),
            "late collision preserves both files"
        )
        Files.delete(occupied)
        val copied = FileActions.transfer(tv, entry(moved), usb, usb, false, { p -> })
        check(Arrays.equals(data, Files.readAllBytes(copied.toPath())) && moved.exists(), "copy")
        fails(EXISTS, { FileActions.transfer(tv, entry(moved), usb, usb, true, { p -> }) })
        check(moved.exists() && copied.exists(), "collision keeps both")
        delete(usb, entry(copied))
        val transferred = FileActions.transfer(tv, entry(moved), usb, usb, true, { p -> })
        check(Arrays.equals(data, Files.readAllBytes(transferred.toPath())) && !moved.exists(), "move between volumes")
        val stale = entry(transferred)
        transferred.writeText("changed")
        fails(CHANGED, { delete(usb, stale) })
        check(transferred.toPath().toFile().readText().equals("changed"), "stale confirmation")
        delete(usb, entry(transferred))
        check(usb.list().size == 0, "delete file")
        val renamedDir = FileActions.rename(tv, entry(destination), "Пустая")
        delete(tv, entry(renamedDir))
        check(!renamedDir.exists(), "delete empty folder")
        println("File actions OK: delete, rename, mkdir, copy, move, collisions, cancellation, stale selection, roots, links")
    }

    @Throws(IOException::class)
    @JvmStatic
    fun main(args: Array<String>) {
        val temp = Files.createTempDirectory("tv-files-test-").toRealPath()
        try {
            test(temp)
        } finally
        {
            Files.walk(temp).use({ paths ->
                for (path in Iterable<Path>({ paths.sorted(Comparator.reverseOrder<Path>()).iterator() }) as Iterable<Path>)
                    Files.deleteIfExists(path)
            })
        }
    }
}
