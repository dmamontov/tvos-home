package com.dmamontov.tvoshome

import android.content.Context
import java.io.File
import java.io.IOException

/** Settings and :airplay have separate SharedPreferences caches. Publish a complete
 * byte by rename so either process can read the last choice on the next launch. */
internal object AirPlayMode {
    private fun file(c: Context) = File(c.noBackupFilesDir, "airplay-video-mode")

    fun read(c: Context): Int {
        val value = try {
            file(c).inputStream().use { it.read() }
        } catch (_: IOException) {
            // Older builds stored the mode next to the receiver identity. Leave that file alone.
            c.getSharedPreferences("receiver", Context.MODE_PRIVATE).getInt("videoMode", AirPlayInput.AUTO)
        }
        return if (value in AirPlayInput.INTERACTIVE..AirPlayInput.SMOOTH) value else AirPlayInput.AUTO
    }

    fun save(c: Context, mode: Int): Boolean {
        require(mode in AirPlayInput.INTERACTIVE..AirPlayInput.SMOOTH)
        return try {
            val tmp = File.createTempFile("airplay-mode-", ".tmp", c.noBackupFilesDir)
            try {
                tmp.outputStream().use { it.write(mode) }
                tmp.renameTo(file(c))
            } finally {
                tmp.delete()
            }
        } catch (_: IOException) {
            false
        }
    }

    fun label(c: Context, mode: Int) = when (mode) {
        AirPlayInput.INTERACTIVE -> I18n.s(c, "Low latency", "Düşük gecikme")
        AirPlayInput.SMOOTH -> I18n.s(c, "Smooth video", "Akıcı video")
        else -> I18n.s(c, "Auto", "Otomatik")
    }
}
