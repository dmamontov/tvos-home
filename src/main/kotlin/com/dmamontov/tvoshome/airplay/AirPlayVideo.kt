package com.dmamontov.tvoshome

import android.content.Context
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaFormat
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.os.Process
import android.util.Log
import android.view.Surface
import io.github.jqssun.airplay.renderer.DecoderSelector
import io.github.jqssun.airplay.renderer.VideoPipeline
import java.io.IOException
import java.nio.ByteBuffer
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.TimeUnit

/**
 * Full-screen mirroring. Codec selection and the GL fallback use the jqssun receiver.
 * A dedicated feeder queues compressed input. MediaCodec callbacks deliver output even when
 * the desktop stops changing and no further packets arrive.
 */
class AirPlayVideo(context: Context, private val firstOutput: Runnable) {
    @Volatile internal var mode = AirPlayInput.AUTO
    @Volatile internal var audioCushionMs = 0
    private val selector: DecoderSelector
    private val surfaceLock = java.lang.Object()
    private var display: Surface? = null
    private var surfaceGeneration: Int = 0
    private var pipeline: VideoPipeline? = null
    private val nino = OptimizerAccess.nino()
    @Volatile private var planarAllowed = nino && NativeCore.READY
    @Volatile private var zoom = 0

    fun framing(value: Int): Boolean {
        if (zoom != value) {
            zoom = value
            decoder?.redraw()
        }
        // Before the first decoded frame, reserve the full physical surface.
        // The planar shader alone applies fit/zoom. Resizing the SurfaceView too
        // would leave a stale EGL viewport on some MStar drivers.
        val current = decoder
        return if (current == null) planarAllowed else current.planar != null
    }

    fun resized(surface: Surface) = synchronized(surfaceLock) {
        if (display === surface) {
            if (decoder?.planar != null) surfaceGeneration++
            pipeline?.setDisplaySurface(surface)
            decoder?.redraw()
        }
    }

    @Volatile private var decoder: Decoder? = null
    private var avc: MediaCodecInfo? = null
    private var hevc: MediaCodecInfo? = null
    private var width: Int = 0
    private var height: Int = 0
    private var fps: Int = 0
    private var closed: Boolean = false
    private var prepared: Boolean = false

    init {
        selector = DecoderSelector(context)
    }

    @Synchronized fun selectDecoders(w: Int, h: Int, rate: Int, allowHevc: Boolean): Boolean {
        fps = rate
        avc = selector.avc()
        hevc = if (allowHevc) selector.hevc(avc, w, h, rate, false) else null
        return hevc != null
    }

    @Synchronized fun setResolution(w: Int, h: Int) {
        if (w == width && h == height) return
        stopSession()
        width = w
        height = h
    }

    // The main thread never waits for a busy decoder or GL swap.
    fun setSurface(surface: Surface?) {
        synchronized(surfaceLock) {
            display = surface
            surfaceGeneration++
            if (pipeline != null) pipeline!!.setDisplaySurface(surface)
            decoder?.redraw()
            surfaceLock.notifyAll()
        }
    }

    fun clearSurface(surface: Surface) {
        synchronized(surfaceLock) {
            if (display === surface) setSurface(null)
        }
    }

    // On AVC-only TVs the codec is known before the first keyframe. Run this
    // on the engine thread once the mirror has a real display, never on Home.
    @Synchronized fun prepare(surface: Surface) {
        if (closed || prepared || nino || decoder != null || avc == null || hevc != null || width <= 0 || height <= 0) return
        synchronized(surfaceLock) {
            if (display !== surface || !surface.isValid()) return
        }
        prepared = true
        try {
            decoder = open(false)
        } catch (e: IOException) {
            Log.w(TAG, "Waiting for stream configuration", e)
        } catch (e: RuntimeException) {
            Log.w(TAG, "Waiting for stream configuration", e)
        }
    }

    fun hasOutput(): Boolean {
        val current = decoder
        return current != null && current.presented > 0 && !current.failed
    }

    @Synchronized fun feedFrame(data: ByteArray, ntpTimeNs: Long, h265: Boolean) {
        if (closed || width <= 0 || height <= 0 || data.size == 0) return
        val arrival = System.nanoTime()
        var current = decoder
        try {
            if (current == null || current.h265 != h265 || current.failed) {
                if (current != null) stopSession()
                if (!AirPlayFrames.canStart(data, h265)) return
                current = open(h265)
                decoder = current
            } else if (!current.accepted && !AirPlayFrames.canStart(data, h265)) return
            current.enqueue(data, ntpTimeNs / 1000, arrival)
        } catch (stopped: InterruptedException) {
            Thread.currentThread().interrupt()
            stopSession()
        } catch (error: IOException) {
            Log.w(TAG, "Video input failed", error)
            stopSession()
        } catch (error: RuntimeException) {
            Log.w(TAG, "Video input failed", error)
            stopSession()
        }
    }

    @Throws(IOException::class, InterruptedException::class)
    private fun open(h265: Boolean): Decoder {
        val hardware = if (h265) hevc else avc
        val mime = if (h265) DecoderSelector.HEVC else DecoderSelector.AVC
        if (hardware == null) throw IllegalStateException("Unsupported " + mime)
        val surface: Surface?
        synchronized(surfaceLock) {
            // The first SPS may race creation of the secure SurfaceView.
            if (display == null) surfaceLock.wait(65)
            surface = display
        }
        if (planarAllowed && !h265 && hardware.name == "OMX.MS.AVC.Decoder") {
            try {
                return configure(hardware, mime, null, false, false, true)
            } catch (e: Exception) {
                planarAllowed = false
                Log.w(TAG, "Planar colour unavailable, using SurfaceTexture", e)
            }
        }
        try {
            return openGl(hardware, mime, h265)
        } catch (e: Exception) {
            stopSession()
            if (e is InterruptedException || surface == null || !surface.isValid) throw e
            Log.w(TAG, "Colour renderer unavailable, using direct output", e)
            return configure(hardware, mime, surface, h265, true)
        }
    }

    private fun openGl(hardware: MediaCodecInfo, mime: String, h265: Boolean): Decoder {
        val gl = VideoPipeline()
        gl.setVideoSize(width, height)
        synchronized(surfaceLock) {
            pipeline = gl
            gl.setDisplaySurface(display)
        }
        gl.start()
        val input = gl.inputSurface
        if (input == null) throw IllegalStateException("Cannot create GL surface")
        try {
            return configure(hardware, mime, input, h265, false)
        } catch (rejected: IOException) {
            val software = selector.software(mime, width, height)
            if (software == null) throw rejected
            return configure(software, mime, input, h265, false)
        } catch (rejected: RuntimeException) {
            val software = selector.software(mime, width, height)
            if (software == null) throw rejected
            return configure(software, mime, input, h265, false)
        }
    }

    @Throws(IOException::class)
    private fun configure(info: MediaCodecInfo?, mime: String, surface: Surface?, h265: Boolean, direct: Boolean, planar: Boolean = false): Decoder {
        var attempt = 0
        while (true) {
            val format = MediaFormat.createVideoFormat(mime, width, height)
            format.setInteger(MediaFormat.KEY_FRAME_RATE, fps)
            format.setInteger(MediaFormat.KEY_MAX_INPUT_SIZE, Math.max(width * height * 3 / 4, 1024 * 1024))
            if (planar) format.setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatYUV420Flexible)
            if (selector.adaptive(info!!, mime)) {
                format.setInteger(MediaFormat.KEY_MAX_WIDTH, width)
                format.setInteger(MediaFormat.KEY_MAX_HEIGHT, height)
            }
            // The sender signals colour in the stream. A forced range can lift blacks
            // or crush shadows when the hardware treats the hint as an override.
            if (Build.VERSION.SDK_INT >= 29) format.setInteger(MediaFormat.KEY_ALLOW_FRAME_DROP, 1)
            val more = selector.lowLatencyOptions(format, info, mime, attempt)
            val candidate = Decoder(MediaCodec.createByCodecName(info.getName()), h265, direct, if (planar) AirPlayPlanar(width,height) else null)
            try {
                candidate.start(format, surface)
                return candidate
            } catch (error: RuntimeException) {
                candidate.close()
                if (!more) throw error
            }

            attempt++
        }
    }

    @Synchronized fun stopSession() {
        val old = decoder
        decoder = null
        prepared = false
        if (old != null) old.close()
        val gl: VideoPipeline?
        synchronized(surfaceLock) {
            gl = pipeline
            pipeline = null
        }
        if (gl != null) gl.release()
    }

    @Synchronized fun release() {
        closed = true
        stopSession()
        setSurface(null)
    }

    private inner class Decoder(val codec: MediaCodec, val h265: Boolean, val direct: Boolean, val planar: AirPlayPlanar?) : MediaCodec.Callback() {
        val output: HandlerThread = HandlerThread("AirPlay frames", Process.THREAD_PRIORITY_DISPLAY)
        val inputs: ArrayBlockingQueue<Int> = ArrayBlockingQueue<Int>(64)
        val timing: AirPlayFrames = AirPlayFrames()
        private val latency = AirPlayLatency()
        private val feeder = AirPlayInput(::submit, ::onFailure)
        @Volatile private var latestInputUs = Long.MIN_VALUE
        var accepted = false

        @Volatile var firstPacketNs: Long = 0

        @Volatile var failed: Boolean = false

        @Volatile var presented: Long = 0
        var submitted: Int = 0
        var target: Surface? = null
        var generation: Int = 0

        private val painter = if (planar != null) HandlerThread("AirPlay RGB", Process.THREAD_PRIORITY_DISPLAY) else null
        private lateinit var callbacks: Handler
        private val pendingLock = Any()
        private var pendingIndex = -1
        private var pendingOffset = 0
        @Volatile private var drawn = 0L

        // Buffer ownership passes to the painter until release. Keep only the latest
        // pending decoded picture. The last picture on a static desktop must survive.
        private val paint = Runnable {
            val index: Int
            val offset: Int
            synchronized(pendingLock) {
                index = pendingIndex
                offset = pendingOffset
                pendingIndex = -1
            }
            if (index >= 0 && !failed) {
                try {
                    try { draw(checkNotNull(codec.getOutputBuffer(index)), offset) }
                    finally { codec.releaseOutputBuffer(index, false) }
                    if (++drawn == 1L) firstOutput.run()
                } catch (e: RuntimeException) {
                    if (!failed) onFailure(e)
                }
            }
        }

        private fun schedule(index: Int, offset: Int) {
            val previous: Int
            synchronized(pendingLock) {
                previous = pendingIndex
                pendingIndex = index
                pendingOffset = offset
            }
            if (previous >= 0) codec.releaseOutputBuffer(previous, false)
            else callbacks.post(paint)
        }

        private fun draw(data: ByteBuffer?, offset: Int) {
            val view: Surface?
            val revision: Int
            synchronized(surfaceLock) {
                view = display
                revision = surfaceGeneration
            }
            planar?.draw(data, offset, view, revision, zoom)
        }

        fun redraw() {
            if (planar != null && !failed) callbacks.post {
                if (decoder === this && !failed) {
                    try { draw(null, 0) } catch (e: RuntimeException) { onFailure(e) }
                }
            }
        }

        fun start(format: MediaFormat, surface: Surface?) {
            output.start()
            painter?.start()
            callbacks = Handler(painter?.looper ?: output.looper)
            codec.setCallback(this, Handler(output.looper))
            target = surface
            synchronized(surfaceLock) {
                generation = surfaceGeneration
            }
            codec.configure(format, surface, null, 0)
            codec.start()
            feeder.start()
        }

        fun enqueue(data: ByteArray, ptsUs: Long, arrival: Long) {
            if (!feeder.enqueue(data, ptsUs, arrival, mode, audioCushionMs)) {
                throw IllegalStateException("Compressed video queue exhausted")
            }
            accepted = true
        }

        @Throws(InterruptedException::class)
        private fun submit(data: ByteArray, ptsUs: Long) {
            if (failed) return
            val current: Surface?
            val currentGeneration: Int
            synchronized(surfaceLock) {
                current = display
                currentGeneration = surfaceGeneration
            }
            if ((
                direct && current != null && current.isValid() &&
                    (current !== target || generation != currentGeneration)
                )
            ) {
                codec.setOutputSurface(current)
                target = current
                generation = currentGeneration
            }
            val begin = System.nanoTime()
            if (submitted == 0) firstPacketNs = begin
            val index = AirPlayFrames.inputSlot(submitted == 0, { presented }) {
                inputs.poll(it, TimeUnit.MILLISECONDS)
            }
            if (failed) throw IllegalStateException("Decoder unavailable")
            if (index == null) {
                latency.timeout()
                Log.w(TAG, "Decoder backpressure")
                return
            }
            val wait = System.nanoTime() - begin
            val input = codec.getInputBuffer(index)
            if (input == null) throw IllegalStateException("Missing input buffer")
            input.clear()
            input.put(data)
            latency.input(ptsUs, System.nanoTime(), wait)
            codec.queueInputBuffer(index, 0, data.size, ptsUs, 0)
            latestInputUs = ptsUs
            submitted++
        }

        public override fun onInputBufferAvailable(c: MediaCodec, index: Int) {
            if (!failed && !inputs.offer(index)) failed = true
        }

        public override fun onOutputBufferAvailable(c: MediaCodec, index: Int, info: MediaCodec.BufferInfo) {
            if (decoder != this || failed) return
            try {
                if ((info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG) != 0) {
                    c.releaseOutputBuffer(index, false)
                    return
                }
                val now = System.nanoTime()
                val ptsUs = info.presentationTimeUs
                val targetNs = timing.presentationNs(ptsUs, now, latestInputUs)
                if (planar != null) {
                    schedule(index, info.offset)
                } else c.releaseOutputBuffer(index, targetNs)
                latency.output(ptsUs, now, targetNs)
                if (++presented == 1L) {
                    Log.i(
                        TAG,
                        (
                            "First output after submission " + (now - firstPacketNs) / 1000000 + "ms, " +
                                (if (planar != null) "I420" else if (direct) "direct" else "GL")
                            )
                    )
                    if (planar == null) firstOutput.run()
                } else if (presented % 600L == 0L) {
                    Log.i(TAG, latency.summary() + " drawn=$drawn " + feeder.summary())
                }
            } catch (error: RuntimeException) {
                if (decoder == this) onFailure(error)
            }
        }

        public override fun onOutputFormatChanged(c: MediaCodec, format: MediaFormat) {
            if (failed) return
            if (planar != null) callbacks.post {
                try { planar.format(format) } catch (e: RuntimeException) { onFailure(e) }
            }
            fun number(key:String) = if (format.containsKey(key)) runCatching { format.getInteger(key) }.getOrNull() else null
            Log.i(TAG,"Output ${codec.name} " + listOf("width","height","crop-left","crop-top","crop-right","crop-bottom",
                "sar-width","sar-height","color-standard","color-range","color-transfer").mapNotNull { key ->
                number(key)?.let { "$key=$it" }
            }.joinToString(" "))
        }

        public override fun onError(c: MediaCodec, error: MediaCodec.CodecException) {
            onFailure(error)
        }

        private fun onFailure(error: Exception) {
            if (planar != null) planarAllowed = false
            failed = true
            // Wake submit() immediately if the codec failed before supplying a buffer.
            inputs.offer(-1)
            Log.w(TAG, "Decoder failed", error)
        }

        fun close() {
            failed = true
            feeder.close()
            // Finish the last direct buffer upload before MediaCodec can reclaim it.
            if (planar != null && ::callbacks.isInitialized) {
                callbacks.post { planar.close() }
                painter!!.quitSafely()
                painter.join()
            }
            try {
                codec.release()
            } catch (e: RuntimeException) {
                Log.w(TAG, "Decoder cleanup", e)
            } finally
            {
                output.quitSafely()
            }
            Log.i(TAG, "Decoder closed, queued=$submitted output=$presented " + latency.summary() + " drawn=$drawn " + feeder.summary())
        }
    }

    companion object {
        private const val TAG: String = "HomeAirPlay"
    }
}
