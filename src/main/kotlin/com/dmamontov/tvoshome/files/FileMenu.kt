package com.dmamontov.tvoshome

/** Each bit identifies both a label and an action. Bit order is display order. */
object FileMenu {
    const val COPY = 1
    const val MOVE = 2
    const val RENAME = 4
    const val DELETE = 8
    const val PASTE = 16
    const val MOVE_HERE = 32
    const val CANCEL = 64
    const val CREATE = 128

    // YouTube is a regular TV app shipped on the system partition.
    internal const val YOUTUBE = "com.google.android.youtube.tv"

    @JvmStatic private external fun choices0(installed: Boolean, flags: Int): Int

    @JvmStatic
    fun files(item: Boolean, folder: Boolean, downloads: Boolean, picked: Boolean, moving: Boolean): Int {
        if (NativeCore.READY) {
            val flags = (if (item) 1 else 0) or (if (folder) 2 else 0) or
                (if (downloads) 4 else 0) or (if (picked) 8 else 0) or (if (moving) 16 else 0)
            return choices0(false, flags)
        }
        if (picked) return (if (moving) MOVE_HERE else PASTE) or CANCEL or CREATE
        if (!item) return CREATE
        return (if (folder) 0 else COPY or MOVE) or (if (downloads) 0 else RENAME or DELETE) or CREATE
    }

    @JvmStatic
    fun apps(self: Boolean, system: Boolean, enabled: Boolean, pkg: String?): Int {
        if (!NativeCore.READY) return AppAction.allowed(self, system, enabled, pkg)
        val flags = (if (self) 1 else 0) or (if (system) 2 else 0) or
            (if (enabled) 4 else 0) or (if (pkg == YOUTUBE) 8 else 0)
        return choices0(true, flags)
    }

    @JvmStatic
    fun at(mask: Int, index: Int): Int {
        if (index !in 0 until mask.countOneBits()) throw IndexOutOfBoundsException()
        var rest = mask
        repeat(index) { rest = rest and (rest - 1) }
        return rest.takeLowestOneBit()
    }
}
