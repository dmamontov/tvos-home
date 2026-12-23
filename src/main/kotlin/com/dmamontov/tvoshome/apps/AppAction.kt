package com.dmamontov.tvoshome

import java.util.Locale

/** tvOS Home never clears app data or accepts Android confirmations. */
enum class AppAction {
    OPEN, CACHE, STOP, STARTUP, INFO, UNINSTALL;

    private val bit get() = 1 shl ordinal

    // Recompute permissions when an action is selected. The package may have changed.
    fun available(self: Boolean, system: Boolean, enabled: Boolean, pkg: String?): Boolean =
        FileMenu.apps(self, system, enabled, pkg) and bit != 0

    fun matches(value: CharSequence?): Boolean {
        val label = value?.toString()?.trim { it <= ' ' }?.lowercase(Locale.ROOT) ?: return false
        return when (this) {
            CACHE -> when (label) {
                "очистить кеш", "очистить кэш", "удалить кеш", "удалить кэш",
                "clear cache", "önbelleği temizle" -> true
                else -> false
            }
            STOP -> when (label) {
                "остановить", "принудительно остановить", "force stop", "zorla durdur" -> true
                else -> false
            }
            else -> false
        }
    }

    companion object {
        @JvmStatic
        fun primary(self: Boolean, enabled: Boolean, launchable: Boolean): AppAction =
            if (!self && enabled && launchable) OPEN else INFO

        @JvmStatic
        fun allowed(self: Boolean, system: Boolean, enabled: Boolean, pkg: String?): Int {
            var mask = CACHE.bit or INFO.bit
            if (!self && !system && enabled) mask = mask or STOP.bit
            if (!self && enabled && (!system || pkg == FileMenu.YOUTUBE)) mask = mask or STARTUP.bit
            if (!self && !system) mask = mask or UNINSTALL.bit
            return mask
        }

        @JvmStatic
        fun menu(self: Boolean, system: Boolean, enabled: Boolean, pkg: String?): List<AppAction> {
            val mask = FileMenu.apps(self, system, enabled, pkg)
            return object : AbstractList<AppAction>() {
                override val size get() = mask.countOneBits()
                override fun get(index: Int) = entries[FileMenu.at(mask, index).countTrailingZeroBits()]
            }
        }
    }
}
