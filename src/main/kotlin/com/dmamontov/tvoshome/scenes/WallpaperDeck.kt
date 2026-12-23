package com.dmamontov.tvoshome

import java.io.File
import java.nio.charset.StandardCharsets
import java.util.ArrayList
import java.util.Random
import java.util.concurrent.ThreadLocalRandom

/** One per wallpaper scope. IDs are offsets into immutable names, so a
 * completed decode can identify the file even after the next shuffle. */
class WallpaperDeck {
    val root: File
    private val names: ByteArray?
    private val order: IntArray
    private val fallback: List<File>?
    private var index: Int = 0
    private var last: Int = -1
    private var started: Boolean = false

    // Called from JNI after a complete directory scan.
    private constructor(root: File, names: ByteArray, order: IntArray) {
        this.root = root
        this.names = names
        this.order = order
        fallback = null
    }

    private constructor(root: File, files: List<File>) {
        this.root = root
        names = null
        fallback = files
        order = IntArray(files.size)
        for (i in order.indices) order[i] = i
    }

    val size: Int get() {
        return order.size
    }
    fun packedBytes(): Int {
        return if (names == null) -1 else names.size + 4 * order.size
    }

    fun file(id: Int): File {
        if (names == null) return fallback!!.get(id)
        val parent = (names[id].toInt() and 255) or ((names[id + 1].toInt() and 255) shl 8) or ((names[id + 2].toInt() and 255) shl 16)
        val dir = if (parent == 0) root else File(root, nameAt(parent - 1))
        return File(dir, nameAt(id + 3))
    }

    private fun nameAt(offset: Int): String {
        return String(names!!, offset + 1, names[offset].toInt() and 255, StandardCharsets.UTF_8)
    }

    fun asList(): List<File> {
        val list = ArrayList<File>(order.size)
        for (id in order) list.add(file(id))
        return list
    }

    @JvmOverloads fun next(advance: Boolean, seeds: Random = ThreadLocalRandom.current()): Int {
        if (order.size == 0) return -1
        if (!started) {
            shuffle(order, seeds.nextLong(), -1)
            started = true
        }
        if (advance && ++index == order.size) {
            shuffle(order, seeds.nextLong(), last)
            index = 0
        }
        return order[index]
    }

    fun shown(id: Int) {
        last = id
    }

    companion object {

        @JvmStatic private external fun collect(root: File, path: ByteArray): WallpaperDeck?

        @JvmStatic external fun shuffle0(order: IntArray?, seed: Long, last: Int): Boolean

        fun open(root: File): WallpaperDeck? {
            if (NativeCore.READY && root.isAbsolute()) {
                val deck = collect(root, root.getPath().toByteArray(StandardCharsets.UTF_8))
                if (deck != null) return deck
            }
            val files = ArrayList<File>()
            WallpaperFiles.scanFallback(root, false, files)
            return WallpaperDeck(root, files)
        }

        fun shuffle(values: IntArray, seed: Long, last: Int) {
            if (values.size <= 1) return
            if (NativeCore.READY && shuffle0(values, seed, last)) return
            val random = Random(seed)
            for (i in values.size downTo 2) {
                val j = random.nextInt(i)
                val temp = values[i - 1]
                values[i - 1] = values[j]
                values[j] = temp
            }
            if (values[0] == last) {
                values[0] = values[values.size - 1]
                values[values.size - 1] = last
            }
        }
    }
}
