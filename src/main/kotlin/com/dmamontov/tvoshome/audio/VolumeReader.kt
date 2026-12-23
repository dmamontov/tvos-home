package com.dmamontov.tvoshome

import android.os.ParcelFileDescriptor
import java.io.BufferedReader
import java.io.ByteArrayInputStream
import java.io.IOException
import java.io.InputStream
import java.io.InputStreamReader
import java.io.SequenceInputStream
import java.nio.charset.StandardCharsets

/** One reader per volume watcher. The caller owns and closes each pipe. */
class VolumeReader {
    private val response: Array<Any?> = arrayOfNulls<Any>(3)
    private var bytes: ByteArray? = null
    private val state: IntArray = IntArray(5)
    var previous: String? = null
    var last: String? = null

    @Throws(IOException::class)
    fun readPipe(pipe: ParcelFileDescriptor, keys: Boolean): Int {
        if (!NativeCore.READY) {
            ParcelFileDescriptor.AutoCloseInputStream(pipe).use({ stream -> return read(stream, keys) })
        }
        val older = previous
        val newer = last
        val section = pipe0(pipe.getFd(), keys, older, newer, response)
        if (!keys) {
            previous = response[0] as String?
            last = response[1] as String?
            response[1] = null
            response[0] = response[1]
        }
        if (section == -2) throw IOException("Volume pipe read failed")
        val prefix = response[2] as ByteArray?
        if (prefix == null) return section
        response[2] = null
        state[0] = section
        ParcelFileDescriptor.AutoCloseInputStream(pipe).use({ stream -> return readBlocks(SequenceInputStream(ByteArrayInputStream(prefix), stream), keys, older, newer) })
    }

    @Throws(IOException::class)
    fun read(stream: InputStream, keys: Boolean): Int {
        val older = previous
        val newer = last
        if (!keys) {
            last = null
            previous = last
        }
        state[0] = if (keys) -1 else 0
        if (!NativeCore.READY) return readLines(stream, keys)
        return readBlocks(stream, keys, older, newer)
    }

    @Throws(IOException::class)
    private fun readBlocks(stream: InputStream, keys: Boolean, older: String?, newer: String?): Int {
        val block = bytes ?: ByteArray(8192).also { bytes = it }
        var used = 0
        while (true) {
            val n = stream.read(block, used, block.size - used)
            if (n > 0) used += n
            if (used == 0 && n < 0) break
            val consumed = scan0(block, used, n < 0, keys, state, older, newer)
            if (!keys && state[3] >= 0 && consumed != -2) {
                previous = if (state[1] < 0) last else text(1, older, newer)
                last = text(3, older, newer)
            }
            if (consumed == -1 || n < 0) break
            if (consumed == -2 || (consumed == 0 && used == block.size)) {
                // Preserve the entire unusually long line and the section state.
                return readLines(SequenceInputStream(ByteArrayInputStream(block, 0, used), stream), keys)
            }
            used -= consumed
            if (used > 0 && consumed > 0) System.arraycopy(block, consumed, block, 0, used)
        }
        return state[0]
    }

    private fun text(i: Int, older: String?, newer: String?): String? {
        // Native code uses negative end offsets for exact matches from the last poll.
        if (state[i + 1] == -1) return older
        if (state[i + 1] == -2) return newer
        return String(bytes!!, state[i], state[i + 1] - state[i], StandardCharsets.UTF_8)
    }

    @Throws(IOException::class)
    private fun readLines(stream: InputStream, keys: Boolean): Int {
        val br = BufferedReader(InputStreamReader(stream, StandardCharsets.UTF_8), if (keys) 4096 else 8192)
        while (true) {
            val line = br.readLine() ?: break
            if (keys) {
                if (line.contains("KeyDowns:")) {
                    if (!line.contains("KeyDowns: 0 ")) return 1
                    state[0] = 0
                } else if (line.startsWith("Input Dispatcher State:")) break
            } else if (state[0] == 0) {
                if (line.contains("volume changes")) state[0] = 1
            } else if (line.contains("from android/WindowManager") && line.contains("adjustSuggestedStreamVolume")) {
                previous = last
                last = line
            } else if (line.startsWith("Events log:") || line.startsWith("Audio event log:")) break
        }
        return state[0]
    }

    companion object {
        const val IGNORE: Int = 0
        const val DOWN: Int = 1
        const val UP: Int = 2
        const val HOLD: Int = 3
        const val PULSE_220: Int = 4
        const val PULSE_250: Int = 5

        @JvmStatic external fun pipe0(fd: Int, keys: Boolean, older: String?, newer: String?, response: Array<Any?>?): Int

        fun event(standard: Boolean, held: Boolean, single: Boolean, direction: Int, physical: Int): Int {
            if (NativeCore.READY) return event0(standard, held, single, direction, physical)
            return eventFallback(standard, held, single, direction, physical)
        }

        fun eventFallback(standard: Boolean, held: Boolean, single: Boolean, direction: Int, physical: Int): Int {
            if (direction == 0) return if (held) UP else IGNORE
            if (physical == 1) return if (standard || !held) DOWN else HOLD
            if (physical == -1 && !held && single) return DOWN
            if (held) return UP
            if (standard) return IGNORE
            return if (physical == 0) PULSE_220 else PULSE_250
        }

        @JvmStatic private external fun scan0(
            block: ByteArray?,
            n: Int,
            eof: Boolean,
            keys: Boolean,
            state: IntArray,
            previous: String?,
            last: String?
        ): Int

        @JvmStatic private external fun event0(standard: Boolean, held: Boolean, single: Boolean, direction: Int, physical: Int): Int
    }
}
