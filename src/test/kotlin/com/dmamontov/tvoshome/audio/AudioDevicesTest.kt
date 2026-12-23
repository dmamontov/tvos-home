package com.dmamontov.tvoshome

import android.bluetooth.BluetoothClass.Device
import android.bluetooth.BluetoothProfile
import com.dmamontov.tvoshome.AudioDevices.Action
import com.dmamontov.tvoshome.AudioDevices.Kind
import com.dmamontov.tvoshome.AudioDevices.Row
import com.dmamontov.tvoshome.AudioDevices.Status
import java.util.ArrayList
import java.util.Collections

/** Plain JVM. The Android SDK supplies compile-time constants only. */
object AudioDevicesTest {
    private fun check(ok: Boolean, label: String) {
        if (!ok) throw AssertionError(label)
    }

    private fun receivers() {
        val scan = AudioPanel.Tile("bluetooth", "Bluetooth", "Searching", null)
        check(scan.focused() == null && scan.get() == "Searching", "scan needs no alternate label")
        val speakerTile = AudioPanel.Tile("speaker", "Speaker", "Not connected", "OK · Connect")
        check(speakerTile.focused() == "OK · Connect" && speakerTile.get() == "Not connected", "paired speaker label")
        check("Станция Макс" == AudioDevices.shortName("Яндекс Станция Макс 5a66"), "short route label")
        check("JBL 1234" == AudioDevices.shortName("JBL 1234"), "preserve model numbers")
        for (device in intArrayOf(Device.AUDIO_VIDEO_HEADPHONES, Device.AUDIO_VIDEO_WEARABLE_HEADSET, Device.AUDIO_VIDEO_HANDSFREE))
            check(AudioDevices.kind(device, false, false, false) == Kind.HEADPHONES, "headphones")
        for (device in intArrayOf(Device.AUDIO_VIDEO_LOUDSPEAKER, Device.AUDIO_VIDEO_HIFI_AUDIO, Device.AUDIO_VIDEO_PORTABLE_AUDIO, Device.AUDIO_VIDEO_CAR_AUDIO))
            check(AudioDevices.kind(device, false, false, false) == Kind.SPEAKER, "speaker")
        for (device in intArrayOf(Device.AUDIO_VIDEO_MICROPHONE, Device.AUDIO_VIDEO_VIDEO_MONITOR, Device.PHONE_SMART, Device.COMPUTER_LAPTOP, Device.AUDIO_VIDEO_SET_TOP_BOX, Device.PERIPHERAL_KEYBOARD, 0x504, 0x508, 0x50c, Device.WEARABLE_WRIST_WATCH))
            check(AudioDevices.kind(device, false, false, true) == null, "unrelated device " + device)
        check(AudioDevices.kind(-1, false, false, false) == null, "unknown device")
        check(AudioDevices.kind(-1, true, false, false) == Kind.SPEAKER, "receiver UUID")
        check(AudioDevices.kind(Device.AUDIO_VIDEO_PORTABLE_AUDIO, false, true, true) == null, "source only")
        check(AudioDevices.kind(Device.AUDIO_VIDEO_HEADPHONES, true, true, false) == Kind.HEADPHONES, "dual role")
        val active = Row("a", "Sound", Kind.SPEAKER, true, true, Status.CONNECTED)
        val saved = Row("b", "Sound", Kind.HEADPHONES, true, false, Status.SAVED)
        val other = Row("c", "Sound", Kind.SPEAKER, false, false, Status.AVAILABLE)
        check(active.group() < saved.group() && saved.group() < other.group(), "connected, saved, nearby")
        check(active.canForget() && saved.canForget() && !other.canForget(), "only saved outputs")
        for (status in arrayOf<Status>(Status.CONNECTING, Status.PAIRING, Status.DISCONNECTING, Status.FORGETTING))
            check(!Row("b", "Sound", Kind.SPEAKER, true, false, status).canForget(), "busy " + status)
    }

    private fun actions() {
        val up = BluetoothProfile.STATE_CONNECTED
        val down = BluetoothProfile.STATE_DISCONNECTED
        check(AudioDevices.next(true, false, false, down, null) == Action.PAIR, "pair new")
        check(AudioDevices.next(true, false, false, down, Action.PAIR) == Action.WAIT, "bond request queued")
        check(AudioDevices.next(true, false, true, down, Action.PAIR) == Action.WAIT, "pair in progress")
        check(AudioDevices.next(true, true, false, -1, Action.PAIR) == Action.WAIT, "await profile")
        check(AudioDevices.next(true, true, false, down, Action.PAIR) == Action.CONNECT, "after pairing")
        check(AudioDevices.next(true, true, false, up, Action.PAIR) == Action.DONE, "already auto-connected")
        check(AudioDevices.next(true, true, false, down, null) == Action.CONNECT, "saved device")
        check(AudioDevices.next(true, true, false, down, Action.CONNECT) == Action.WAIT, "no duplicate connect")
        check(AudioDevices.next(true, true, false, BluetoothProfile.STATE_CONNECTING, null) == Action.WAIT, "in progress")
        check(AudioDevices.next(true, true, false, up, Action.CONNECT) == Action.DONE, "success")
        check(AudioDevices.next(false, true, false, up, null) == Action.DISCONNECT, "disconnect")
        check(AudioDevices.next(false, true, false, up, Action.DISCONNECT) == Action.WAIT, "no duplicate disconnect")
        check(AudioDevices.next(false, true, false, down, Action.DISCONNECT) == Action.DONE, "still paired")
        check(AudioDevices.next(false, true, false, down, null) == Action.DONE, "stale disconnect")
        check(AudioDevices.next(false, true, false, down, Action.FORGET) == Action.WAIT, "still bonded after disconnect")
        check(AudioDevices.next(true, true, false, up, Action.FORGET) == Action.WAIT, "do not connect during removal")
        check(AudioDevices.next(false, false, true, down, Action.FORGET) == Action.WAIT, "bond transitioning")
        check(AudioDevices.next(false, false, false, up, Action.FORGET) == Action.DONE, "stale A2DP connection")
        check(AudioDevices.next(false, false, false, -1, Action.FORGET) == Action.DONE, "no A2DP proxy")
    }

    private fun status() {
        val batch = AudioDevices.Batch()
        for (mask in 0..15)
            for (state in -1..4) {
                val paired = (mask and 1) != 0
                val target = (mask and 2) != 0
                val removing = (mask and 4) != 0
                val connect = (mask and 8) != 0
                for (error in arrayOf<Status?>(null, Status.RESTRICTED, Status.CONNECT_FAILED, Status.PAIR_FAILED, Status.DISCONNECT_FAILED, Status.FORGET_FAILED, Status.FORGET_UNAVAILABLE)) {
                    val up = state == BluetoothProfile.STATE_CONNECTED
                    var wanted: Status? = if (up)
                        Status.CONNECTED
                    else if (!paired)
                        Status.AVAILABLE
                    else if (state < 0) Status.PAIRED else Status.SAVED
                    var recovered = false
                    if (target)
                        wanted = if (removing)
                            Status.FORGETTING
                        else if (!paired)
                            Status.PAIRING
                        else if (connect) Status.CONNECTING else Status.DISCONNECTING
                    else if (state == BluetoothProfile.STATE_CONNECTING)
                        wanted = Status.CONNECTING
                    else if (state == BluetoothProfile.STATE_DISCONNECTING)
                        wanted = Status.DISCONNECTING
                    else if (error != null) {
                        recovered = if (error == Status.FORGET_FAILED || error == Status.FORGET_UNAVAILABLE)
                            !paired
                        else
                            up == connect
                        if (!recovered) wanted = error
                    }
                    batch.add("a", "Device", Kind.SPEAKER, paired, state, target, removing, connect, error)
                    val row = batch.rows(emptyList<Row>())!!.get(0)
                    check(
                        (
                            row.status == wanted && row.connected == up && row.paired == paired &&
                                batch.recovered == recovered
                            ),
                        "status, recovery " + state + "/" + mask + "/" + error
                    )
                    batch.clear()
                }
            }
    }

    private fun batches() {
        val batch = AudioDevices.Batch()
        for (n in intArrayOf(0, 1, 2, 4, 7, 35, 511, 512, 513)) {
            var previous = emptyList<Row>()
            for (run in 0..2) {
                val expected = ArrayList<Row>()
                for (i in 0 until n) {
                    val paired = i % 3 != 0
                    val up = i % 3 == 2
                    val kind = if (run == 2 && i == 0) Kind.HEADPHONES else Kind.SPEAKER
                    batch.add("x" + i, "Equal name", kind, paired, if (up) 2 else 0, false, false, true, null)
                    expected.add(
                        Row(
                            "x" + i,
                            "Equal name",
                            kind,
                            paired,
                            up,
                            if (up) Status.CONNECTED else if (paired) Status.SAVED else Status.AVAILABLE
                        )
                    )
                }
                expected.sortWith({ a, b -> a.group() - b.group() })
                val rows = batch.rows(previous)
                batch.clear()
                check(rows!!.size == n, "snapshot")
                if (run == 1) check(rows === previous, "no change")
                for (i in 0 until n) {
                    val row = rows.get(i)
                    val ref = expected.get(i)
                    check(
                        (
                            row.id == ref.id && row.kind == ref.kind && row.name == ref.name &&
                                row.status == ref.status
                            ),
                        "stable groups"
                    )
                    if (run == 2)
                        check(((row == previous.get(i)) == (row.id != "x0") && previous.get(i).kind == Kind.SPEAKER), "immutable rows")
                }
                previous = rows
            }
        }
        if (NativeCore.READY) {
            check(
                (
                    NativeCore.audioOrder(null, 1) < 0 && NativeCore.audioOrder(IntArray(1), 1) < 0 &&
                        NativeCore.audioOrder(IntArray(1026), 513) < 0
                    ),
                "batch bounds"
            )
            check(NativeCore.audioOrder(intArrayOf(Integer.MAX_VALUE, 0), 1) < 0, "unknown error")
        }
    }

    private fun scrolling() {
        for (height in intArrayOf(480, 540, 720, 768, 900, 1080, 1440, 2160)) {
            val unit = height / 540f
            val grid = TvGrid.controls(unit)
            val space = (
                height - 2 * Math.round(unit * TvGrid.PANEL_TOP) -
                    Math.round(unit * TvGrid.PANEL_HEADER) - 3 * Math.round(unit * 24)
                )
            val capacity = AudioDevices.capacity(grid, space)
            check(capacity == 5 && grid.start(capacity + 1) <= space, "fit rows, search and hint " + height)
            for (n in 0..30) {
                for (start in 0..30) {
                    for (focus in 0..n) {
                        val first = AudioDevices.firstVisible(start, focus, n, capacity)
                        check(first >= 0 && first <= Math.max(0, n - capacity), "scroll bounds")
                        check(first <= focus && (focus == n || focus < first + capacity), "focus")
                        if (focus == n) check(first == Math.max(0, n - capacity), "search button")
                    }
                }
            }
        }
    }

    @JvmStatic fun main(args: Array<String>) {
        receivers()
        actions()
        status()
        batches()
        scrolling()
        println("Audio filtering, pairing, connections, unpairing and focus passed")
    }
}
