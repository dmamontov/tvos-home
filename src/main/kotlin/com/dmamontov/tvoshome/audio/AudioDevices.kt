package com.dmamontov.tvoshome

import android.bluetooth.BluetoothClass.Device
import android.bluetooth.BluetoothProfile
import java.util.ArrayList
import java.util.Arrays
import java.util.Collections

/** Audio receivers only. A microphone, remote, phone or generic AV source isn't a TV output. */
object AudioDevices {

    private val ACTIONS: Array<Action> = Action.values()

    // The caller supplies one paired flag per visible row after the header.
    const val MINE: Int = 0
    const val OTHER: Int = 1
    const val SEARCH: Int = 2
    const val HINT: Int = 3
    const val ROWS: Int = 4
    enum class Kind {
        HEADPHONES, SPEAKER
    }
    enum class Status {
        AVAILABLE, PAIRED, SAVED, PAIRING, CONNECTING, CONNECTED, DISCONNECTING,
        PAIR_FAILED, CONNECT_FAILED, DISCONNECT_FAILED, RESTRICTED,
        FORGETTING, FORGET_FAILED, FORGET_UNAVAILABLE
    }
    enum class Action {
        PAIR, CONNECT, DISCONNECT, FORGET, WAIT, DONE, FAILED
    }

    // Keep the full Bluetooth name in the picker and accessibility label.
    fun shortName(name: String): String? {
        return DisplayRules.singleLine(name, DisplayRules.AUDIO_NAME)
    }

    fun kind(deviceClass: Int, sink: Boolean, source: Boolean, renders: Boolean): Kind? {
        if (NativeCore.READY) {
            val kind = NativeCore.audioKind(deviceClass, sink, source, renders)
            return if (kind == 0) Kind.HEADPHONES else if (kind == 1) Kind.SPEAKER else null
        }
        return kindFallback(deviceClass, sink, source, renders)
    }

    fun kindFallback(deviceClass: Int, sink: Boolean, source: Boolean, renders: Boolean): Kind? {
        if (source && !sink) return null
        when (deviceClass) {
            Device.AUDIO_VIDEO_HEADPHONES, Device.AUDIO_VIDEO_WEARABLE_HEADSET, Device.AUDIO_VIDEO_HANDSFREE -> return Kind.HEADPHONES
            Device.AUDIO_VIDEO_LOUDSPEAKER, Device.AUDIO_VIDEO_PORTABLE_AUDIO, Device.AUDIO_VIDEO_CAR_AUDIO, Device.AUDIO_VIDEO_HIFI_AUDIO -> return Kind.SPEAKER
            Device.AUDIO_VIDEO_UNCATEGORIZED -> return if (sink || renders) Kind.SPEAKER else null
            -1, // No Class of Device in this discovery result.
            0, 0x1f00 // Uncategorized
            -> return if (sink) Kind.SPEAKER else null
            else -> return null
        }
    }

    class Row(val id: String, val name: String, val kind: Kind, val paired: Boolean, val connected: Boolean, val status: Status) {

        fun group(): Int {
            return if (connected) 0 else if (paired) 1 else 2
        }

        fun canForget(): Boolean {
            return (
                paired && status != Status.CONNECTING && status != Status.DISCONNECTING &&
                    status != Status.PAIRING && status != Status.FORGETTING
                )
        }
    }

    /** Per discovery worker. Nothing passed to the UI references the scratch arrays. */
    class Batch {
        private var data: IntArray = IntArray(8)
        private var text: Array<String?> = arrayOfNulls<String>(8)
        private var count: Int = 0
        var recovered: Boolean = false

        fun add(
            id: String,
            name: String?,
            kind: Kind,
            paired: Boolean,
            state: Int,
            target: Boolean,
            removing: Boolean,
            connect: Boolean,
            failure: Status?
        ) {
            if (2 * count == data.size) {
                data = Arrays.copyOf(data, data.size * 2)
                text = Arrays.copyOf<String>(text, text.size * 2)
            }
            // 0..3 are BluetoothProfile states, 4 means the proxy is not ready.
            var value = if (state < 0) 4 else if (state > 3) 5 else state
            if (paired) value = value or BONDED
            if (kind == Kind.HEADPHONES) value = value or HEADSET
            if (target) value = value or TARGET
            if (removing) value = value or REMOVING
            if (connect) value = value or CONNECT
            if (failure != null) value = value or ((failure.ordinal + 1) shl 8)
            text[2 * count] = id
            text[2 * count + 1] = name
            data[count++] = value
        }

        fun clear() {
            Arrays.fill(text, 0, count * 2, null)
            count = 0
            recovered = false
        }

        private fun status(flags: Int): Status {
            val state = flags and 7
            val paired = (flags and BONDED) != 0
            val connect = (flags and CONNECT) != 0
            if ((flags and TARGET) != 0) {
                if ((flags and REMOVING) != 0) return Status.FORGETTING
                if (!paired) return Status.PAIRING
                return if (connect) Status.CONNECTING else Status.DISCONNECTING
            }
            if (state == BluetoothProfile.STATE_CONNECTING) return Status.CONNECTING
            if (state == BluetoothProfile.STATE_DISCONNECTING) return Status.DISCONNECTING
            val error = (flags.ushr(8)) - 1
            if (error >= 0) {
                val failure = STATUSES[error]
                if (failure == Status.FORGET_FAILED || failure == Status.FORGET_UNAVAILABLE) {
                    if (paired) return failure
                } else if ((state == BluetoothProfile.STATE_CONNECTED) != connect) return failure
                recovered = true
            }
            if (state == BluetoothProfile.STATE_CONNECTED) return Status.CONNECTED
            if (paired && state == 4) return Status.PAIRED
            return if (paired) Status.SAVED else Status.AVAILABLE
        }

        private fun orderFallback() {
            var next = count
            for (group in 0..2) {
                for (i in 0 until count) {
                    val f = data[i]
                    val g = if ((f and 7) == BluetoothProfile.STATE_CONNECTED) 0 else if ((f and BONDED) != 0) 1 else 2
                    if (g == group) data[next++] = (i shl 8) or status(f).ordinal
                }
            }
        }

        fun rows(previous: List<Row>): List<Row>? {
            recovered = false
            if (count == 0) return emptyList<Row>()
            val result = if (NativeCore.READY) NativeCore.audioOrder(data, count) else -1
            if (result < 0)
                orderFallback()
            else
                recovered = result != 0
            // Wait until the first difference to copy the unchanged prefix.
            var out: ArrayList<Row>? = if (count == previous.size) null else ArrayList<Row>(count)
            for (i in 0 until count) {
                val item = data[count + i]
                val index = item.ushr(8)
                val flags = data[index]
                val status = STATUSES[item and 255]
                val kind = if ((flags and HEADSET) != 0) Kind.HEADPHONES else Kind.SPEAKER
                val paired = (flags and BONDED) != 0
                val connected = (flags and 7) == BluetoothProfile.STATE_CONNECTED
                val id = text[2 * index]
                val name = text[2 * index + 1]
                var row: Row? = if (i < previous.size) previous.get(i) else null
                if ((
                    row == null || row.status != status || row.kind != kind || row.paired != paired ||
                        row.connected != connected || row.id != id || row.name != name
                    )
                ) {
                    if (out == null) {
                        out = ArrayList<Row>(count)
                        for (j in 0 until i) out.add(previous.get(j))
                    }
                    row = Row(id!!, name!!, kind, paired, connected, status)
                }
                if (out != null) out.add(row)
            }
            return if (out == null) previous else out
        }

        companion object {
            private val STATUSES: Array<Status> = Status.values()
            private const val BONDED: Int = 8
            private const val HEADSET: Int = 16
            private const val TARGET: Int = 32
            private const val REMOVING: Int = 64
            private const val CONNECT: Int = 128
        }
    }

    /** A tap specifies a destination, not a toggle. A headset may connect itself
     * between bonding and the profile callback, or while a remote click is queued. */
    fun next(connect: Boolean, paired: Boolean, bonding: Boolean, state: Int, sent: Action?): Action {
        if (NativeCore.READY) {
            val index = NativeCore.audioAction(connect, paired, bonding, state, if (sent == null) -1 else sent.ordinal)
            return ACTIONS[index]
        }
        return nextFallback(connect, paired, bonding, state, sent)
    }

    fun nextFallback(connect: Boolean, paired: Boolean, bonding: Boolean, state: Int, sent: Action?): Action {
        // A2DP can disconnect well before Android actually drops the bond.
        if (sent == Action.FORGET) return if (paired || bonding) Action.WAIT else Action.DONE
        if (state == BluetoothProfile.STATE_CONNECTED) {
            if (connect) return Action.DONE
            return if (sent == Action.DISCONNECT) Action.WAIT else Action.DISCONNECT
        }
        if (state == BluetoothProfile.STATE_CONNECTING || state == BluetoothProfile.STATE_DISCONNECTING)
            return Action.WAIT
        if (!connect) return if (state == BluetoothProfile.STATE_DISCONNECTED) Action.DONE else Action.WAIT
        if (bonding) return Action.WAIT
        if (!paired) {
            if (sent == Action.PAIR) return Action.WAIT
            return if (sent == null) Action.PAIR else Action.FAILED
        }
        if (state < 0 || sent == Action.CONNECT) return Action.WAIT
        return Action.CONNECT
    }

    @JvmStatic external fun capacity0(span: Int, gaps: Int, tile: Int, space: Int): Int

    @JvmStatic external fun positions0(output: IntArray, count: Int, section: Int, step: Int): Boolean
    fun positions(output: IntArray, count: Int, section: Int, step: Int) {
        if (NativeCore.READY && positions0(output, count, section, step)) return
        output[OTHER] = -1
        output[MINE] = output[OTHER]
        var y = 0
        for (i in 0 until count) {
            val heading = if (output[ROWS + i] != 0) MINE else OTHER
            if (output[heading] < 0) {
                output[heading] = y
                y += section
            }
            output[ROWS + i] = y
            y += step
        }
        if (output[OTHER] < 0) {
            output[OTHER] = y
            y += section
        }
        output[SEARCH] = y
        output[HINT] = y + step
    }

    fun capacity(grid: TvGrid, spaceForTiles: Int): Int {
        if (grid.columns <= 1 || grid.width <= grid.tile) return 1
        if (NativeCore.READY) {
            val count = capacity0(grid.width - grid.tile, grid.columns - 1, grid.tile, spaceForTiles)
            if (count > 0) return count
        }
        var count = 1
        // One extra tile is reserved for discovery. Use the same pixel rounding as the panel.
        while (grid.start(count + 1) + grid.tile <= spaceForTiles) count++
        return count
    }

    @JvmStatic private external fun first0(first: Int, focused: Int, count: Int, capacity: Int): Int

    /** Keep the focused row visible as discovery, pairing and sort order change. */
    fun firstVisible(first: Int, focused: Int, count: Int, capacity: Int): Int {
        if (NativeCore.READY) {
            val index = first0(first, focused, count, capacity)
            if (index >= 0) return index
        }
        val end = Math.max(0, count - capacity)
        if (focused >= count) return end
        return Math.max(0, Math.min(end, Math.max(focused - capacity + 1, Math.min(first, focused))))
    }
}
