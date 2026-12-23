package com.dmamontov.tvoshome

import android.content.Context
import android.content.SharedPreferences
import android.media.AudioManager
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.net.wifi.WifiManager
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.view.Surface
import io.github.jqssun.airplay.bridge.LogListener
import io.github.jqssun.airplay.bridge.NativeBridge
import io.github.jqssun.airplay.bridge.RaopCallbackHandler
import io.github.jqssun.airplay.renderer.AudioRenderer
import java.io.File
import java.security.SecureRandom
import java.util.ArrayList
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.atomic.AtomicInteger

/** A single foreground display session. All JNI ownership changes run in order, even on quick reopen. */
class AirPlaySession(private var host: AirPlayActivity?) : RaopCallbackHandler, LogListener {
    private var ownsWorker: Boolean = false
    private val app: Context
    private val main: Handler = Handler(Looper.getMainLooper())
    private val audio: AudioRenderer = AudioRenderer()
    private var lastAudioCheckNs = 0L
    private var lastAudioLogNs = 0L
    private var controlPort = 0
    private val video: AirPlayVideo
    @Volatile private var displayKind = 0
    private val connections: AtomicInteger = AtomicInteger()
    private val streamGeneration: AtomicInteger = AtomicInteger()
    private val recovery = AirPlayRecovery()
    private val ads: MutableList<NsdManager.RegistrationListener> = ArrayList<NsdManager.RegistrationListener>()
    private val nsd: NsdManager
    private var multicast: WifiManager.MulticastLock? = null
    private var handle: Long = 0
    private var started: Boolean = false

    @Volatile private var closed: Boolean = false

    @Volatile private var volume: Float = 0.toFloat()

    init {
        app = host!!.getApplicationContext()
        nsd = app.getSystemService<NsdManager>(NsdManager::class.java)
        video = AirPlayVideo(app, Runnable({ this.firstOutput() }))
    }

    private fun firstOutput() {
        post({ a -> if (video.hasOutput()) a.playing() })
        val generation = streamGeneration.get()
        ENGINE.execute {
            if (!closed && NativeCore.READY && streamGeneration.get() == generation && video.hasOutput()) {
                val streams = NativeCore.armAirPlayMirror(controlPort)
                Log.i(TAG, "Mirror keepalive streams=$streams")
            }
        }
    }

    internal fun videoMode(mode: Int) {
        video.mode = mode
    }

    internal fun framing(value: Int) = video.framing(value)
    internal fun resized(surface: Surface) = video.resized(surface)

    fun open() {
        ENGINE.execute({
            if (closed || ownsWorker) return@execute
            if (++engineUsers == 1) ENGINE.allowCoreThreadTimeOut(false)
            ownsWorker = true
            try {
                start()
            } catch (failure: RuntimeException) {
                Log.e(TAG, "Cannot start display", failure)
                post(java.util.function.Consumer<AirPlayActivity>({ it.failed() }))
            } catch (failure: LinkageError) {
                Log.e(TAG, "Cannot start display", failure)
                post(java.util.function.Consumer<AirPlayActivity>({ it.failed() }))
            }
        })
    }

    fun attach(surface: Surface) {
        video.setSurface(surface)
        val generation = streamGeneration.get()
        ENGINE.execute({ if (!closed && connections.get() > 0 && streamGeneration.get() == generation) video.prepare(surface) })
    }
    fun detach(surface: Surface) {
        video.clearSurface(surface)
    }

    private fun post(action: java.util.function.Consumer<AirPlayActivity>) {
        if (!closed)
            main.post({ if (!closed && host != null) action.accept(host!!) })
    }

    private fun deviceId(): ByteArray {
        val p = app.getSharedPreferences("receiver", Context.MODE_PRIVATE)
        var value = p.getLong("id", 0)
        if (value == 0L) {
            value = (SecureRandom().nextLong() and 0xFCFFFFFFFFFFL) or 0x020000000000L
            p.edit().putLong("id", value).apply()
        }
        val bytes = ByteArray(6)
        var i = 5
        while (i >= 0) {
            bytes[i] = value.toByte()
            i--
            value = value ushr 8
        }
        return bytes
    }

    private fun audioProperty(key: String): Int {
        try {
            return Integer.parseInt(app.getSystemService<AudioManager>(AudioManager::class.java).getProperty(key))
        } catch (ignored: NumberFormatException) {
            return 0
        }
    }

    private fun start() {
        val wifi = app.getSystemService<WifiManager>(WifiManager::class.java)
        if (wifi != null) {
            multicast = wifi.createMulticastLock("tvhome:airplay")
            multicast!!.acquire()
        }
        val api = NativeBridge
        api.nativeSetDefaultStreamValues(
            audioProperty(AudioManager.PROPERTY_OUTPUT_SAMPLE_RATE),
            audioProperty(AudioManager.PROPERTY_OUTPUT_FRAMES_PER_BUFFER)
        )
        val key = File(app.noBackupFilesDir, IDENTITY)
        // New senders must enter the TV code. A second sender cannot displace the current one.
        handle = api.nativeInit(this, deviceId(), NAME, key.getPath(), false, true)
        if (handle == 0L) throw IllegalStateException("Media engine unavailable")
        audio.attachEngine(handle)
        val hevc = video.selectDecoders(WIDTH, HEIGHT, FPS, true)
        video.setResolution(WIDTH, HEIGHT)
        api.nativeSetH265Enabled(handle, hevc)
        api.nativeSetCodecs(handle, false, true)
        api.nativeSetHlsEnabled(handle, false)
        api.nativeSetLang(handle, app.getResources().getConfiguration().getLocales().toLanguageTags().replace(',', ':'))
        api.nativeSetFeature(handle, NativeBridge.FT_MIRROR, true)
        api.nativeSetFeature(handle, NativeBridge.FT_AUDIO, true)
        api.nativeSetPlist(handle, "maxFPS", FPS)
        api.nativeSetPlist(handle, "overscanned", 0)
        api.nativeSetDisplaySize(handle, WIDTH, HEIGHT, FPS)
        if (closed) return
        val port = api.nativeStart(handle, 7000)
        if (port <= 0) throw IllegalStateException("Cannot open AirPlay port")
        controlPort = port
        started = true
        advertise("_raop._tcp", api.nativeGetRaopServiceName(handle)!!, port, api.nativeGetRaopTxtRecords(handle))
        advertise("_airplay._tcp", api.nativeGetServerName(handle)!!, port, api.nativeGetAirplayTxtRecords(handle))
    }

    private fun advertise(type: String, name: String, port: Int, txt: Map<String, String>?) {
        if (closed) return
        val record = NsdServiceInfo()
        record.setServiceType(type)
        record.setServiceName(name)
        record.setPort(port)
        if (txt != null) txt.forEach(java.util.function.BiConsumer<String, String>({ key, value -> record.setAttribute(key, value) }))
        val listener = object : NsdManager.RegistrationListener {
            public override fun onServiceRegistered(info: NsdServiceInfo) {
                if (closed)
                    withdraw(this)
                else if ("_airplay._tcp" == type) post({ a -> a.ready(info.getServiceName()) })
            }
            public override fun onRegistrationFailed(info: NsdServiceInfo, error: Int) {
                Log.w(TAG, "Discovery registration failed " + error)
                post(java.util.function.Consumer<AirPlayActivity>({ it.failed() }))
            }
            public override fun onServiceUnregistered(info: NsdServiceInfo) {}
            public override fun onUnregistrationFailed(info: NsdServiceInfo, error: Int) {
                Log.w(TAG, "Discovery cleanup " + error)
            }
        }
        nsd.registerService(record, NsdManager.PROTOCOL_DNS_SD, listener)
        ads.add(listener)
    }

    private fun withdraw(listener: NsdManager.RegistrationListener) {
        try {
            nsd.unregisterService(listener)
        } catch (ignored: IllegalArgumentException) {}
    }

    fun close() {
        if (closed) return
        closed = true
        host = null
        main.removeCallbacksAndMessages(null)
        ENGINE.execute({
            try {
                stopEngine()
            } finally
            {
                try {
                    video.release()
                } finally
                {
                    if (ownsWorker && --engineUsers == 0) ENGINE.allowCoreThreadTimeOut(true)
                    ownsWorker = false
                }
            }
            Log.i(TAG, "Display stopped")
        })
    }

    private fun stopEngine() {
        try {
            for (listener in ads) withdraw(listener)
            ads.clear()
            logAudioStats()
            audio.detachEngine()
            if (handle != 0L) {
                if (started) NativeBridge.nativeStop(handle)
                NativeBridge.nativeDestroy(handle)
                handle = 0
            }
        } finally
        {
            if (multicast != null && multicast!!.isHeld()) multicast!!.release()
        }
    }

    // The JNI log sink binds this callback even without a logs screen. Keep session details private.
    public override fun onLog(message: String) {}
    public override fun onDisplayPin(pin: String) {
        recovery.resumed()
        post({ a -> a.pair(pin) })
    }
    public override fun onConnectionInit() {
        if (connections.incrementAndGet() == 1) Log.i(TAG, "Sender connected")
    }
    public override fun onConnectionDestroy() {
        if (closed || connections.updateAndGet({ n -> Math.max(0, n - 1) }) != 0) return
        Log.i(TAG, "Sender disconnected")
        displayKind = 0
        recovery.disconnected()
        streamGeneration.incrementAndGet()
        stopAudio()
        audio.setClientGain(1f)
        volume = 0f
        video.stopSession()
        post({ a -> if (connections.get() == 0) a.disconnected() })
    }

    public override fun onMirrorRunning(running: Boolean) {
        if (closed) return
        if (running) {
            recovery.resumed()
            prepareDisplay()
        } else {
            val ticket = recovery.stopped(video.hasOutput())
            val generation = streamGeneration.incrementAndGet()
            video.stopSession()
            post({ a -> if (generation == streamGeneration.get() && !video.hasOutput()) a.disconnected() })
            if (ticket != null) main.postDelayed({
                if (!closed && recovery.claim(ticket, connections.get() > 0) && !video.hasOutput()) {
                    host?.restartIdleMirror(this)
                }
            }, AirPlayRecovery.GRACE_MS)
        }
    }

    private fun prepareDisplay() {
        val generation = streamGeneration.get()
        post({ a -> if (generation == streamGeneration.get() && connections.get() > 0) a.prepareVideo() })
    }

    fun onDisplayKind(kind: Int) {
        displayKind = kind
    }

    public override fun onVideoSize(sourceW: Float, sourceH: Float, width: Float, height: Float) {
        if (closed || !(width >= 1 && height >= 1 && width <= 4096 && height <= 4096)) return
        val kind = displayKind
        Log.i(TAG, "Geometry source=${sourceW}x$sourceH stream=${width}x$height kind=$kind")
        val generation = streamGeneration.get()
        video.setResolution(width.toInt(), height.toInt())
        post({ a -> if (generation == streamGeneration.get()) a.videoSize(width.toInt(), height.toInt(), kind) })
    }

    public override fun onVideoData(data: ByteArray, ntpTimeNs: Long, hevc: Boolean) {
        if (closed) return
        recovery.resumed()
        // Sample the native audio tuner at most four times a second. Its
        // estimate is a bound on extra buffering, not a speaker timestamp.
        val now = System.nanoTime()
        if (now - lastAudioCheckNs >= 250_000_000L) {
            lastAudioCheckNs = now
            val stats = if (audio.codecLabel.isEmpty()) null else audio.audioDebug()
            video.audioCushionMs = stats?.takeIf { it.backlogMs > 0 }?.tunedCushionMs ?: 0
            if (stats != null && now - lastAudioLogNs >= 5_000_000_000L) {
                lastAudioLogNs = now
                logAudioStats(stats)
            }
        }
        video.feedFrame(data, ntpTimeNs, hevc)
    }

    public override fun onAudioFormat(ct: Int, spf: Int, screen: Boolean) {
        if (closed) return
        recovery.audio(screen)
        // The sender can announce screen audio before video. Overlap SurfaceView
        // creation and AVC warmup with opening the audio device, leaving the PIN up.
        val generation = streamGeneration.get()
        if (screen) prepareDisplay()
        audio.start()
        audio.setFormat(ct, spf)
        post({ a -> if (generation == streamGeneration.get() && !video.hasOutput()) a.audioReady(screen) })
    }

    public override fun onClientVolume(db: Float) {
        if (closed || !java.lang.Float.isFinite(db)) return
        volume = Math.min(0f, Math.max(-144f, db))
        audio.setClientGain(if (volume <= -144) 0f else Math.pow(10.0, (volume / 20).toDouble()).toFloat())
    }
    public override fun onClientVolumeQuery(): Float {
        return volume
    }
    public override fun onAudioTeardown() {
        if (!closed) stopAudio()
    }

    private fun stopAudio() {
        logAudioStats()
        audio.stop()
        video.audioCushionMs = 0
    }

    private fun logAudioStats(stats: io.github.jqssun.airplay.viewmodel.AudioDebug? = audio.audioDebug()) {
        if (stats == null) return
        Log.i(TAG, "Audio backlogMs=${stats.backlogMs} cushionMs=${stats.tunedCushionMs}" +
            " underruns=${stats.underruns} xruns=${stats.xrun} drops=${stats.drops}" +
            " decodeMeanUs=${stats.decodeMeanUs} decodeErrors=${stats.decodeErrors}")
    }
    public override fun onConnectionReset(reason: Int) {}

    // Screen mirroring carries its own audio. No URL player, download service or remote control.
    public override fun onVideoPlay(url: String, start: Float) {}
    public override fun onVideoScrub(position: Float) {}
    public override fun onVideoRate(rate: Float) {}
    public override fun onVideoStop() {}
    public override fun onVideoSessionPoll() {}
    public override fun onMetadata(data: ByteArray) {}
    public override fun onCoverArt(data: ByteArray) {}
    public override fun onProgress(start: Long, current: Long, end: Long) {}
    public override fun onDacpId(id: String, token: String) {}

    companion object {
        const val NAME: String = "Mi TV"
        private const val IDENTITY = "display.pem"
        internal fun pairedClients(context: Context) = File(context.noBackupFilesDir, "$IDENTITY.peers")

        // Enqueue only after close(), so the last registration callback cannot
        // race deletion. The following open() uses the same serial worker.
        internal fun forgetClients(context: Context, done: (Boolean) -> Unit) {
            val file = pairedClients(context)
            ENGINE.execute {
                val ok = try {
                    !file.exists() || file.delete()
                } catch (_: SecurityException) {
                    false
                }
                Handler(Looper.getMainLooper()).post { done(ok) }
            }
        }
        private const val TAG: String = "HomeAirPlay"
        private val ENGINE: ThreadPoolExecutor = ThumbnailJobs.serial()

        // Engine-thread state only. Keep the same worker from init through destroy,
        // even when two receiver windows briefly overlap during a restart.
        private var engineUsers: Int = 0

        // Queue behind nativeStop, nativeDestroy and video.release, including
        // a failed start or retry whose Activity has already dropped its session.
        internal fun afterShutdown(action: Runnable) {
            ENGINE.execute { if (engineUsers == 0) action.run() }
        }

        private const val WIDTH: Int = 1920
        private const val HEIGHT: Int = 1080
        private const val FPS: Int = 60
    }
}
