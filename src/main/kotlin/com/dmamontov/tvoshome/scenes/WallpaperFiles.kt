package com.dmamontov.tvoshome

import java.io.File
import java.nio.charset.StandardCharsets
import java.util.ArrayList
import java.util.Locale

/** Count without creating file entries. Decode whole lists only on explicit request. */
object WallpaperFiles {

    fun image(name: String, ico: Boolean): Boolean {
        val low = name.lowercase(Locale.US)
        return (
            low.endsWith(".jpg") || low.endsWith(".jpeg") || low.endsWith(".png") ||
                (ico && low.endsWith(".ico"))
            )
    }

    @JvmStatic private external fun count0(root: ByteArray, first: Boolean): Int

    fun count(dir: File?, first: Boolean): Int {
        if (dir == null || !dir.isDirectory()) return 0
        if (NativeCore.READY && dir.isAbsolute()) {
            val count = count0(dir.getPath().toByteArray(StandardCharsets.UTF_8), first)
            if (count >= 0) return count
        }
        return scanFallback(dir, first, null)
    }

    fun list(dir: File?): List<File> {
        if (dir == null || !dir.isDirectory()) return ArrayList<File>()
        return WallpaperDeck.open(dir)!!.asList()
    }

    fun scanFallback(dir: File?, first: Boolean, out: MutableList<File>?): Int {
        val files = dir!!.listFiles()
        if (files == null) return 0
        var count = 0
        for (f in files) {
            if (f == null || f.getName().startsWith(".")) continue
            if (f.isFile() && image(f.getName(), false)) {
                if (out != null) out.add(f)
                ++count
            } else if (f.isDirectory()) {
                val sub = f.listFiles()
                if (sub != null)
                    for (sf in sub) {
                        if (sf != null && !sf.getName().startsWith(".") && sf.isFile() && image(sf.getName(), false)) {
                            if (first) return 1
                            if (out != null) out.add(sf)
                            ++count
                        }
                    }
            }
            if ((first && count > 0) || count >= 500) break
        }
        return count
    }
}
