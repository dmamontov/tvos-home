package com.dmamontov.tvoshome

import java.io.File
import java.nio.file.Files
import java.nio.file.Path

object FileTreeTest {
    private fun check(value: Boolean, label: String) {
        if (!value) throw AssertionError(label)
    }

    @Throws(Exception::class)
    @JvmStatic
    fun main(args: Array<String>) {
        val dir = Files.createTempDirectory("home-file-browser-").toRealPath()
        dir.toFile().deleteOnExit()
        val root = Files.createDirectory(dir.resolve("usb")).toFile()
        root.deleteOnExit()
        val sibling = Files.createDirectory(dir.resolve("usb-other")).toFile()
        sibling.deleteOnExit()
        val folder = Files.createDirectory(root.toPath().resolve("Папка")).toFile()
        folder.deleteOnExit()
        for (name in arrayOf<String>("Z.mp4", "A.JPEG", ".hidden", "image #1.heic", "app.APK"))
            Files.createFile(root.toPath().resolve(name)).toFile().deleteOnExit()
        val link = Files.createSymbolicLink(root.toPath().resolve("outside"), sibling.toPath()).toFile()
        link.deleteOnExit()
        check(!FileTree.inside(root, sibling) && !FileTree.inside(root, link), "containment and symlinks")
        check(!FileTree.inside(root, File(root, "../usb-other")), "no parent paths")
        val entries = FileTree.read(root, root)
        check(entries!!.size == 5 && entries.get(0).folder && entries.get(0).file == folder, "folder first")
        check(entries.get(1).name == "A.JPEG" && entries.get(4).name == "Z.mp4", "alphabetical order")
        check(FileTree.read(root, folder)!!.isEmpty(), "empty subdirectory")
        check(FileTree.image("A.JPEG") && FileTree.image("x.heic") && !FileTree.image("x.jpg.apk"), "photo types")
        check(FileTree.extension("setup.APK") == "apk", "package type")
        check(FileTree.sample(1920, 1080) == 1, "native HD")
        for (w in intArrayOf(4000, 8000, 32000)) {
            val n = FileTree.sample(w, w)
            check((w / n) * (w / n) <= 2400000 && Integer.bitCount(n) == 1, "bounded decode")
        }
        println("Files: directories, filtering, external paths, types and photo sizes OK")
    }
}
