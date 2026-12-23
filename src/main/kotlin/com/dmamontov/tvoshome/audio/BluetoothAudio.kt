package com.dmamontov.tvoshome

import android.bluetooth.BluetoothA2dp
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothClass
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothProfile
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.location.LocationManager
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.os.Looper
import android.os.ParcelUuid
import com.dmamontov.tvoshome.AudioDevices.Action
import com.dmamontov.tvoshome.AudioDevices.Kind
import com.dmamontov.tvoshome.AudioDevices.Row
import com.dmamontov.tvoshome.AudioDevices.Status
import java.util.Collections
import java.util.LinkedHashMap
import java.util.UUID

/** One transient Classic Bluetooth session per visible audio page. All Bluetooth
 * binder calls and broadcasts run on the same worker. No device list on disk. */
class BluetoothAudio(context: Context, private var listener: Listener?) {
    private val app: Context
    private val main: Handler = Handler(Looper.getMainLooper())
    private val thread: HandlerThread = HandlerThread("Audio devices")
    private lateinit var worker: Handler

    @Volatile private var closed: Boolean = false

    private var adapter: BluetoothAdapter? = null
    private var profile: BluetoothProfile? = null
    private var profileReady: Boolean = false
    private var registered: Boolean = false
    private var requestedProfile: Boolean = false
    private var startedScan: Boolean = false
    private var pairingDialog: Boolean = false
    private var mode: Mode = Mode.LOADING

    private val nearby: MutableMap<BluetoothDevice, Found> = LinkedHashMap<BluetoothDevice, Found>()
    private val batch: AudioDevices.Batch = AudioDevices.Batch()
    private var lastRows: List<Row> = emptyList<Row>()
    private var lastMode: Mode? = null
    private var lastDialog: Boolean = false
    private var target: BluetoothDevice? = null
    private var failed: BluetoothDevice? = null
    private var connect: Boolean = false
    private var sent: Action? = null
    private var failure: Status? = null

    private val scanTimeout: Runnable = Runnable {
        guarded({
            stopScan()
            publish()
        })
    }

    private val receiver: BroadcastReceiver = object : BroadcastReceiver() {
        public override fun onReceive(c: Context, intent: Intent) {
            guarded({ onEvent(intent) })
        }
    }

    private val service: BluetoothProfile.ServiceListener = object : BluetoothProfile.ServiceListener {
        public override fun onServiceConnected(type: Int, proxy: BluetoothProfile) {
            if ((
                closed || !worker.post({
                    if (closed || !requestedProfile) {
                        release(proxy)
                        return@post
                    }
                    if (profile !== proxy) release(profile)
                    profile = proxy
                    profileReady = true
                    guarded({
                        advance()
                        publish()
                    })
                })
                )
            )
                release(proxy)
        }

        public override fun onServiceDisconnected(type: Int) {
            if (!closed)
                worker.post({
                    guarded({
                        // Keep the handle so closeProfileProxy can still unbind it.
                        profileReady = false
                        publish()
                    })
                })
        }
    }

    private val timeout: Runnable = Runnable {
        guarded({
            if (target == null) return@guarded
            if (sent == Action.FORGET) {
                advance()
                if (target != null) finish(Status.FORGET_FAILED)
                publish()
                return@guarded
            }
            val actual = state(target)
            if (actual == (if (connect) BluetoothProfile.STATE_CONNECTED else BluetoothProfile.STATE_DISCONNECTED))
                finish(null)
            else if (target!!.getBondState() != BluetoothDevice.BOND_BONDED)
                finish(Status.PAIR_FAILED)
            else
                finish(if (connect) Status.CONNECT_FAILED else Status.DISCONNECT_FAILED)
            publish()
        })
    }
    enum class Mode {
        LOADING, ABSENT, ACCESS, OFF, STARTING, SCANNING, IDLE, LOCATION, FAILED, BUSY
    }

    fun interface Listener {
        fun display(mode: Mode, devices: List<Row>, systemPairing: Boolean)
    }
    private class Found {
        var deviceClass: BluetoothClass? = null
        var name: String? = null
    }

    init {
        app = context.getApplicationContext()
        thread.start()
        worker = Handler(thread.getLooper())
    }

    fun search() {
        worker.post({ guarded(Runnable({ this.start() })) })
    }

    fun stopSearch() {
        worker.post({
            guarded({
                if (mode != Mode.SCANNING) return@guarded
                stopScan()
                publish()
            })
        })
    }

    fun choose(address: String, wantConnected: Boolean) {
        worker.post({
            guarded({
                if (target != null || adapter == null || !AudioAccessActivity.canConnect(app)) return@guarded
                val device = adapter!!.getRemoteDevice(address)
                val found = nearby.get(device)
                if (found == null && device.getBondState() != BluetoothDevice.BOND_BONDED) return@guarded
                if ((
                    (
                        kind(
                            device,
                            if (found != null && found.deviceClass != null)
                                found.deviceClass
                            else
                                device.getBluetoothClass()
                        ) == null
                        ) && state(device) != BluetoothProfile.STATE_CONNECTED
                    )
                )
                    return@guarded
                stopScan()
                failed = null
                target = device
                connect = wantConnected
                worker.postDelayed(timeout, 30000)
                advance()
                publish()
            })
        })
    }

    // Invoked only by the separate confirmation button, never by a normal tap.
    fun forget(address: String) {
        worker.post({
            guarded({
                if ((
                    target != null || adapter == null || !adapter!!.isEnabled() ||
                        !AudioAccessActivity.canConnect(app)
                    )
                )
                    return@guarded
                val device = adapter!!.getRemoteDevice(address)
                val current = state(device)
                if ((
                    device.getBondState() != BluetoothDevice.BOND_BONDED ||
                        !adapter!!.getBondedDevices().contains(device) ||
                        current == BluetoothProfile.STATE_CONNECTING ||
                        current == BluetoothProfile.STATE_DISCONNECTING ||
                        ((kind(device, device.getBluetoothClass()) == null && current != BluetoothProfile.STATE_CONNECTED))
                    )
                ) {
                    publish()
                    return@guarded
                }
                stopScan()
                failed = null
                target = device
                sent = Action.FORGET
                try {
                    // System API on Android 9. No manual disconnect before the OS accepts it.
                    if (java.lang.Boolean.TRUE == BluetoothDevice::class.java.getMethod("removeBond").invoke(device)) {
                        worker.postDelayed(timeout, 15000)
                        advance()
                    } else
                        finish(Status.FORGET_FAILED)
                } catch (unavailable: ReflectiveOperationException) {
                    finish(Status.FORGET_UNAVAILABLE)
                } catch (unavailable: SecurityException) {
                    finish(Status.FORGET_UNAVAILABLE)
                }

                publish()
            })
        })
    }

    fun close() {
        if (closed) return
        closed = true
        listener = null
        main.removeCallbacksAndMessages(null)
        worker.post({
            if (registered) {
                try {
                    app.unregisterReceiver(receiver)
                } catch (ignored: RuntimeException) {}
            }
            finish(null)
            stopScan()
            release(profile)
            profile = null
            requestedProfile = false
            profileReady = requestedProfile
            lastRows = emptyList<Row>()
            nearby.clear()
            thread.quitSafely()
        })
    }

    private fun guarded(work: Runnable) {
        if (closed) return
        try {
            work.run()
        } catch (unavailable: RuntimeException) {
            stopScan()
            finish(null)
            mode = if (AudioAccessActivity.canConnect(app) && AudioAccessActivity.canScan(app))
                Mode.FAILED
            else
                Mode.ACCESS
            deliver(emptyList<Row>())
        }
    }

    private fun start() {
        if (target != null || mode == Mode.SCANNING) return
        val manager = app.getSystemService<BluetoothManager>(BluetoothManager::class.java)
        adapter = if (manager == null) null else manager.getAdapter()
        if (adapter == null) {
            mode = Mode.ABSENT
        } else if (!AudioAccessActivity.canConnect(app)) {
            mode = Mode.ACCESS
        } else {
            listen()
            val state = adapter!!.getState()
            if (state != BluetoothAdapter.STATE_ON) {
                mode = if (state == BluetoothAdapter.STATE_TURNING_ON) Mode.STARTING else Mode.OFF
            } else {
                if (!requestedProfile)
                    requestedProfile = adapter!!.getProfileProxy(app, service, BluetoothProfile.A2DP)
                if (!AudioAccessActivity.canScan(app)) {
                    mode = Mode.ACCESS
                } else {
                    val joining = adapter!!.isDiscovering()
                    startedScan = !joining && adapter!!.startDiscovery()
                    if (startedScan || joining) {
                        nearby.clear()
                        mode = Mode.SCANNING
                        worker.postDelayed(scanTimeout, 22000)
                    } else
                        mode = Mode.FAILED
                }
            }
        }
        publish()
    }

    private fun stopScan() {
        worker.removeCallbacks(scanTimeout)
        // Don't cancel discovery initiated by another app.
        if (startedScan) {
            startedScan = false
            try {
                adapter!!.cancelDiscovery()
            } catch (ignored: RuntimeException) {}
        }
        if (mode == Mode.SCANNING) mode = Mode.IDLE
    }

    private fun listen() {
        if (registered) return
        val f = IntentFilter()
        f.addAction(BluetoothAdapter.ACTION_STATE_CHANGED)
        f.addAction(BluetoothAdapter.ACTION_DISCOVERY_FINISHED)
        f.addAction(BluetoothDevice.ACTION_FOUND)
        f.addAction(BluetoothDevice.ACTION_NAME_CHANGED)
        f.addAction(BluetoothDevice.ACTION_UUID)
        f.addAction(BluetoothDevice.ACTION_BOND_STATE_CHANGED)
        f.addAction(BluetoothDevice.ACTION_PAIRING_REQUEST)
        f.addAction(BluetoothA2dp.ACTION_CONNECTION_STATE_CHANGED)
        // Bluetooth broadcasts come from the system Bluetooth process, not our UID.
        if (Build.VERSION.SDK_INT >= 33)
            app.registerReceiver(receiver, f, null, worker, Context.RECEIVER_EXPORTED)
        else
            app.registerReceiver(receiver, f, null, worker)
        registered = true
    }

    private fun onEvent(intent: Intent) {
        val action = intent.getAction()
        val device = intent.getParcelableExtra<BluetoothDevice>(BluetoothDevice.EXTRA_DEVICE)
        if (BluetoothAdapter.ACTION_STATE_CHANGED == action) {
            if (!adapter!!.isEnabled()) {
                stopScan()
                finish(null)
                nearby.clear()
                release(profile)
                profile = null
                profileReady = false
                requestedProfile = false
            }
            start()
            return
        }
        if (BluetoothAdapter.ACTION_DISCOVERY_FINISHED == action) {
            if (mode != Mode.SCANNING || adapter!!.isDiscovering()) return
            startedScan = false
            stopScan()
        } else if (device == null)
            return
        else if (BluetoothDevice.ACTION_FOUND == action) {
            if (mode != Mode.SCANNING) return
            var cls: BluetoothClass? = intent.getParcelableExtra<BluetoothClass>(BluetoothDevice.EXTRA_CLASS)
            if (cls == null) cls = device.getBluetoothClass()
            if (kind(device, cls) == null) return
            var found: Found? = nearby.get(device)
            if (found == null) {
                found = Found()
                nearby[device] = found
            }
            found.deviceClass = cls
            val name = intent.getStringExtra(BluetoothDevice.EXTRA_NAME)
            if (name != null) found.name = name
        } else if (BluetoothDevice.ACTION_PAIRING_REQUEST == action) {
            if (device != target || sent != Action.PAIR) return
            pairingDialog = true
        } else if (BluetoothDevice.ACTION_NAME_CHANGED == action) {
            if (!nearby.containsKey(device)) return
        } else if (device == target && sent == Action.FORGET) {
            advance()
        } else if (device == target) {
            if ((BluetoothDevice.ACTION_BOND_STATE_CHANGED == action && device.getBondState() == BluetoothDevice.BOND_NONE)) {
                finish(Status.PAIR_FAILED)
            } else if ((
                BluetoothDevice.ACTION_UUID == action ||
                    BluetoothDevice.ACTION_BOND_STATE_CHANGED == action ||
                    BluetoothA2dp.ACTION_CONNECTION_STATE_CHANGED == action
                )
            ) {
                if (device.getBondState() == BluetoothDevice.BOND_BONDED) pairingDialog = false
                if ((
                    BluetoothA2dp.ACTION_CONNECTION_STATE_CHANGED == action &&
                        sent == Action.CONNECT &&
                        intent.getIntExtra(BluetoothProfile.EXTRA_STATE, -1) == BluetoothProfile.STATE_DISCONNECTED &&
                        state(device) == BluetoothProfile.STATE_DISCONNECTED
                    )
                )
                    finish(Status.CONNECT_FAILED)
                else
                    advance()
            }
        }
        publish()
    }

    private fun release(proxy: BluetoothProfile?) {
        if (proxy != null) {
            try {
                adapter!!.closeProfileProxy(BluetoothProfile.A2DP, proxy)
            } catch (ignored: RuntimeException) {}
        }
    }

    private fun state(device: BluetoothDevice?): Int {
        return if (!profileReady) -1 else profile!!.getConnectionState(device)
    }

    private fun finish(error: Status?) {
        worker.removeCallbacks(timeout)
        failed = if (error == null) null else target
        failure = error
        target = null
        sent = null
        pairingDialog = false
    }

    private fun advance() {
        if (target == null || closed) return
        val bond = target!!.getBondState()
        if (sent == Action.FORGET && adapter!!.getBondedDevices().contains(target)) return
        val next = AudioDevices.next(
            connect,
            bond == BluetoothDevice.BOND_BONDED,
            bond == BluetoothDevice.BOND_BONDING,
            state(target),
            sent
        )
        when (next) {
            AudioDevices.Action.FORGET -> return
            AudioDevices.Action.WAIT -> if (sent != Action.FORGET && !requestedProfile && bond == BluetoothDevice.BOND_BONDED)
                finish(Status.RESTRICTED)
            AudioDevices.Action.DONE -> {
                if (sent == Action.FORGET) {
                    nearby.remove(target)
                }
                finish(null)
            }
            AudioDevices.Action.FAILED -> finish(Status.PAIR_FAILED)
            AudioDevices.Action.PAIR -> {
                sent = next
                if (!target!!.createBond()) finish(Status.PAIR_FAILED)
            }
            AudioDevices.Action.CONNECT, AudioDevices.Action.DISCONNECT -> {
                sent = next
                worker.removeCallbacks(timeout)
                try {
                    // Android 9 exposes these A2DP methods on its light greylist.
                    // Never remove the bond or simulate a connection if a ROM refuses.
                    val method = if (connect) "connect" else "disconnect"
                    val accepted = java.lang.Boolean.TRUE == BluetoothA2dp::class.java
                        .getMethod(method, BluetoothDevice::class.java).invoke(profile, target)
                    // A newly paired headset may already be auto-connecting.
                    worker.postDelayed(timeout, (if (accepted) 14000 else 3000).toLong())
                } catch (blocked: ReflectiveOperationException) {
                    finish(Status.RESTRICTED)
                } catch (blocked: SecurityException) {
                    finish(Status.RESTRICTED)
                }
            }
        }
    }

    private fun collect(device: BluetoothDevice, bonded: Boolean, inOutputs: Boolean) {
        val found = nearby.get(device)
        val cls = device.getBluetoothClass()
        var kind = kind(device, if (cls != null || found == null) cls else found.deviceClass)
        // A2DP may report the old output briefly after Android drops the bond.
        val output = inOutputs && (bonded || device.getBondState() == BluetoothDevice.BOND_BONDED)
        if (!output && (kind == null || (!bonded && found == null))) return
        if (kind == null) kind = Kind.SPEAKER
        val paired = output || bonded
        val state = if (output)
            BluetoothProfile.STATE_CONNECTED
        else if (paired) state(device) else BluetoothProfile.STATE_DISCONNECTED
        val id = device.getAddress()
        var name: String? = device.getName()
        if ((name == null || name.isEmpty()) && found != null) name = found.name
        if (name == null || name.equals(id, ignoreCase = true)) name = ""
        batch.add(
            id, DisplayRules.singleLine(name, DisplayRules.TEXT), kind, paired, state,
            device == target, sent == Action.FORGET, connect, if (device == failed) failure else null
        )
    }

    private fun publish() {
        if (closed) return
        if (adapter == null || !AudioAccessActivity.canConnect(app) || !adapter!!.isEnabled()) {
            deliver(emptyList<Row>())
            return
        }
        val bonded = adapter!!.getBondedDevices()
        val outputs = if (profileReady) profile!!.getConnectedDevices() else emptyList<BluetoothDevice>()
        // Keep the insertion order of the former union without copying the
        // three sources into a fresh linked set on every discovery event.
        try {
            for (d in bonded) collect(d, true, outputs.contains(d))
            for (i in outputs.indices) {
                val d = outputs.get(i)
                if (!bonded.contains(d) && outputs.indexOf(d) == i) collect(d, false, true)
            }
            for (d in nearby.keys) {
                if (!bonded.contains(d) && !outputs.contains(d)) collect(d, false, false)
            }
            val rows = batch.rows(lastRows)
            if (batch.recovered) failed = null
            deliver(rows)
        } finally
        {
            batch.clear()
        }
    }

    private fun deliver(rows: List<Row>?) {
        var result = if (target != null) Mode.BUSY else mode
        if (result == Mode.IDLE && nearby.isEmpty() && Build.VERSION.SDK_INT >= 28 && Build.VERSION.SDK_INT < 31) {
            val location = app.getSystemService<LocationManager>(LocationManager::class.java)
            if (location != null && !location.isLocationEnabled()) result = Mode.LOCATION
        }
        val snapshot = result
        val dialog = pairingDialog
        if (closed || (lastRows === rows && lastMode == result && lastDialog == dialog)) return
        lastRows = rows!!
        lastMode = result
        lastDialog = dialog
        main.post({ if (listener != null) listener!!.display(snapshot, rows!!, dialog) })
    }

    companion object {

        private val SINK: UUID = UUID.fromString("0000110b-0000-1000-8000-00805f9b34fb")
        private val SOURCE: UUID = UUID.fromString("0000110a-0000-1000-8000-00805f9b34fb")

        private fun kind(device: BluetoothDevice?, cls: BluetoothClass?): Kind? {
            var sink = false
            var source = false
            val services = device!!.getUuids()
            if (services != null) {
                for (service in services) {
                    sink = sink or (SINK == service.getUuid())
                    source = source or (SOURCE == service.getUuid())
                }
            }
            return AudioDevices.kind(
                if (cls == null) -1 else cls.getDeviceClass(),
                sink,
                source,
                cls != null && cls.hasService(BluetoothClass.Service.RENDER)
            )
        }
    }
}
