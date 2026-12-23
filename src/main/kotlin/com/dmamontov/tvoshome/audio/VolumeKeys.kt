package com.dmamontov.tvoshome

import java.nio.charset.StandardCharsets

/** Parser for the existing volume hold fix. Owned by one connection. */
class VolumeKeys(nativeParser: Boolean) {
    private val pending: ByteArray?
    private var used: Int = 0
    private var line: StringBuilder? = null

    init {
        pending = if (nativeParser) ByteArray(512) else null
    }

    fun accept(data: ByteArray, length: Int, listener: LocalAdb.VolumeKeyListener) {
        if (pending != null && line == null) {
            val result = events0(data, length, pending, used)
            if (result >= 0) {
                used = result.toInt() and 1023
                var events = result.ushr(10)
                while (events != 0L) {
                    val code = events.toInt() and 7
                    listener.onVolumeKey(if ((code and 4) == 0) 1 else -1, (code and 3) != 2, (code and 3) == 3)
                    events = events ushr 3
                }
                return
            }
        }
        // The native call publishes neither a partial batch nor a changed
        // prefix when decoding needs Android. Finish this line in Kotlin.
        if (line == null) {
            line = StringBuilder()
            if (used > 0) {
                line!!.append(String(pending!!, 0, used, StandardCharsets.US_ASCII))
                used = 0
            }
        }
        val chunk = String(data, 0, length, StandardCharsets.UTF_8)
        for (i in 0 until chunk.length) {
            val ch = chunk[i]
            if (ch == '\n' || ch == '\r') {
                if (line!!.length > 0) {
                    dispatch(line!!.toString(), listener)
                    line!!.setLength(0)
                }
            } else if (line!!.length < 512) line!!.append(ch)
        }
        if (pending != null && line!!.length == 0) line = null
    }

    companion object {

        @JvmStatic external fun events0(block: ByteArray?, length: Int, pending: ByteArray?, used: Int): Long

        private fun dispatch(line: String, listener: LocalAdb.VolumeKeyListener) {
            val dir: Int
            if (line.contains("KEY_VOLUMEUP") || line.contains(" 0073 "))
                dir = 1
            else if (line.contains("KEY_VOLUMEDOWN") || line.contains(" 0072 "))
                dir = -1
            else
                return
            val trimmed = line.trim({ it <= ' ' })
            if (trimmed.endsWith("DOWN") || trimmed.endsWith("00000001"))
                listener.onVolumeKey(dir, true, false)
            else if (trimmed.endsWith("REPEAT") || trimmed.endsWith("00000002"))
                listener.onVolumeKey(dir, true, true)
            else if (trimmed.endsWith("UP") || trimmed.endsWith("00000000"))
                listener.onVolumeKey(dir, false, false)
        }
    }
}
