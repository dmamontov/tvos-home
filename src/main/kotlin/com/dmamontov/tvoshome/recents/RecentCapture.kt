package com.dmamontov.tvoshome

import android.app.Activity
import android.app.KeyguardManager
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.PixelFormat
import android.graphics.Rect
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.Image
import android.media.ImageReader
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.PowerManager
import android.os.SystemClock
import android.view.KeyEvent
import android.widget.Toast
import java.nio.ByteBuffer
import java.util.concurrent.ThreadPoolExecutor

/** One explicitly approved screen-projection session. No surface is attached
 * between departure keys. No video encoder, audio input, file or network I/O. */
class RecentCapture : Service() {
    private var width: Int = 0
    private var height: Int = 0
    private val frames: RecentFrames<Picture> = RecentFrames<Picture>(java.util.function.Consumer<Picture>({ this.discard(it) }))
    private val main: Handler = Handler(Looper.getMainLooper())

    // Never clear the whole worker queue. An acquired Image has to be closed
    // by its copy task even when the projection has since been revoked.
    private val worker: ThreadPoolExecutor = ThumbnailJobs.serial()
    private val codec: ThreadPoolExecutor = ThumbnailJobs.serial()
    private var projection: MediaProjection? = null
    private var display: VirtualDisplay? = null
    private var pending: Shot? = null
    private var delayed: Shot? = null
    private var registered: Boolean = false
    private var requested: Int = 0
    private var received: Int = 0
    private var kept: Int = 0

    // A quick return to Recents still gets the original frames. After idle,
    // prefer LZ4, then exact RGB for opaque photo-heavy frames.
    private val compactHot: Runnable = Runnable { frames.forEachHot(java.util.function.BiConsumer<String, Picture>({ pkg, p -> this.packHot(pkg, p) })) }

    private val expire: Runnable = Runnable {
        scheduleExpiry()
        RecentAppsOverlay.framesChanged()
    }

    private val screen: BroadcastReceiver = object : BroadcastReceiver() {
        public override fun onReceive(c: Context, intent: Intent) {
            if (pending != null) pending!!.release(false)
            clearFrames()
        }
    }

    private val callback: MediaProjection.Callback = object : MediaProjection.Callback() {
        public override fun onStop() {
            finishSession()
        }
    }

    // Only the main looper owns this record. A codec job receives a private
    // reference to its input, never a view or a projection surface.
    class Picture(var pixels: Bitmap?) {
        var png: PreviewBytes? = null
        var fast: NativePixels.Packed? = null
        var owner: Any? = null
        var encoding: Runnable? = null
        var restoring: Runnable? = null
        var triedFast: Boolean = false
        var triedPng: Boolean = false
        var repackOnHide: Boolean = false

        fun dropIfHidden() {
            if (owner == null && (png != null || fast != null)) pixels = null
            // Keeping RGB beside a decoded, visible frame would cost 1.75
            // times its original size. Preserve only the visible bitmap.
            val packed = fast
            if (owner != null && pixels != null && packed != null && packed.size > packed.rawSize() / 2) {
                fast = null
                triedFast = false
                repackOnHide = true
            }
        }

        fun storeFast(result: NativePixels.Packed?) {
            fast = result
            dropIfHidden()
        }

        fun storePng(result: PreviewBytes?) {
            if (result == null || result.length >= (if (fast != null) fast!!.size else pixels!!.getAllocationByteCount()))
                return
            png = result
            fast = null
            dropIfHidden()
        }
    }

    // A worker can already be reading the input. Only unqueue work that has
    // not begun. An in-flight restore may still serve an immediate reopening.
    private fun cancelRestore(p: Picture?) {
        val job = p!!.restoring
        if (job != null && (worker.remove(job) || codec.remove(job))) p.restoring = null
    }

    private fun discard(p: Picture) {
        p.owner = null
        cancelRestore(p)
        if (p.encoding != null) codec.remove(p.encoding)
        p.encoding = null
        // Jobs capture their own input. The UI may still draw the last frame.
        p.pixels = null
        p.fast = null
        p.png = null
    }

    private fun restore(pkg: String, p: Picture?) {
        if (p!!.pixels != null || p.restoring != null || (p.fast == null && p.png == null)) return
        val bytes = p.png
        val fast = p.fast
        // Fast reads must not queue behind an older frame's PNG encoder.
        p.restoring = Runnable {
            var decoded: Bitmap?
            try {
                decoded = if (fast != null) fast.restore() else bytes!!.decode()
            } catch (unavailable: RuntimeException) {
                decoded = null
            } catch (unavailable: OutOfMemoryError) {
                decoded = null
            }

            val result = decoded
            main.post({
                p.restoring = null
                if (result == null) return@post
                if (active != this || p.owner == null || frames.get(pkg, SystemClock.elapsedRealtime()) != p) {
                    result.recycle()
                    return@post
                }
                p.pixels = result
                p.dropIfHidden()
                RecentAppsOverlay.frameReady(pkg)
            })
        }
        (if (fast != null) worker else codec).execute(p.restoring)
    }

    private fun packHot(pkg: String, p: Picture) {
        if (p.triedFast || p.encoding != null || p.pixels == null || p.png != null) return
        p.triedFast = true
        val source = p.pixels
        p.encoding = Runnable {
            var packed: NativePixels.Packed?
            try {
                packed = NativePixels.pack(source, preview = true)
            } catch (unavailable: RuntimeException) {
                packed = null
            } catch (unavailable: OutOfMemoryError) {
                packed = null
            }

            val result = packed
            main.post({
                p.encoding = null
                if (active != this || frames.get(pkg, SystemClock.elapsedRealtime()) != p) return@post
                p.storeFast(result)
                // A newer capture may have displaced this one during compression.
                frames.forEachCold(java.util.function.BiConsumer<String, Picture>({ pkg, p -> this.compact(pkg, p) }))
            })
        }
        codec.execute(p.encoding)
    }

    private fun compact(pkg: String, p: Picture) {
        if (p.encoding != null || p.triedPng || p.png != null) return
        p.triedPng = true
        val source = p.pixels
        val fast = p.fast
        p.encoding = Runnable {
            var temporary: Bitmap? = null
            var packed: PreviewBytes?
            try {
                if (source == null) temporary = fast!!.restore()
                val pixels = if (source == null) temporary else source
                packed = pack(pixels, if (fast != null) fast.size else pixels!!.getAllocationByteCount())
            } catch (unavailable: RuntimeException) {
                packed = null
            } catch (unavailable: OutOfMemoryError) {
                packed = null
            } finally
            {
                if (temporary != null) temporary.recycle()
            }
            val result = packed
            main.post({
                p.encoding = null
                if (active != this || frames.get(pkg, SystemClock.elapsedRealtime()) != p) return@post
                p.storePng(result)
            })
        }
        codec.execute(p.encoding)
    }

    private fun scheduleExpiry() {
        main.removeCallbacks(expire)
        val delay = frames.expire(SystemClock.elapsedRealtime())
        if (delay > 0) main.postDelayed(expire, delay)
    }

    private fun request(back: Boolean, open: Runnable?): Boolean {
        val service = PowerService.instance
        val home = MainActivity.activeInstance
        if ((
            display == null || service == null || (home != null && home.resumed) ||
                RecentAppsOverlay.isShowing || ControlPanelOverlay.isShowing ||
                ControlPanelOverlay.isScreenOffShowing
            )
        )
            return false
        try {
            if ((!getSystemService<PowerManager>(PowerManager::class.java).isInteractive() || getSystemService<KeyguardManager>(KeyguardManager::class.java).isKeyguardLocked()))
                return false
            val pkg = service.previewSource()
            if (pkg == null) return false
            if (pending != null) {
                if (pending!!.pkg != pkg || open == null || pending!!.open != null) return false
                pending!!.open = open
                pending!!.back = false
                return true
            }
            val shot = Shot(pkg, back, open)
            requested++
            pending = shot
            shot.reader.setOnImageAvailableListener(shot, main)
            display!!.setSurface(shot.reader.getSurface())
            main.postDelayed(shot, 180L)
            return true
        } catch (unavailable: RuntimeException) {
            if (pending != null) pending!!.release(false)
            return false
        }
    }

    // Back may have dismissed a dialog inside the app. Keep at most one
    // unpublished frame while waiting to see whether Home actually resumed.
    private fun discardDelayed() {
        if (delayed == null) return
        main.removeCallbacks(delayed!!.afterBack)
        delayed!!.held!!.recycle()
        delayed!!.held = null
        delayed = null
    }

    private inner class Shot(val pkg: String, var back: Boolean, var open: Runnable?) : ImageReader.OnImageAvailableListener, Runnable {
        val request: Long
        val reader: ImageReader
        var held: Bitmap? = null
        val afterBack: Runnable = Runnable {
            if (delayed != this) return@Runnable
            delayed = null
            val ready = held
            held = null
            publish(ready)
        }

        init {
            discardDelayed()
            request = frames.begin(pkg)
            // Acquire just the first frame, before Home can cover the departing app.
            reader = ImageReader.newInstance(width, height, PixelFormat.RGBA_8888, 1)
        }

        public override fun run() {
            if (pending != this) return
            release(false)
            resumeOverlay()
        }

        fun release(reading: Boolean) {
            pending = null
            main.removeCallbacks(this)
            reader.setOnImageAvailableListener(null, null)
            try {
                display!!.setSurface(null)
            } catch (ignored: RuntimeException) {}

            if (!reading) reader.close()
        }

        fun resumeOverlay() {
            val action = open
            open = null
            if (action != null) action.run()
        }

        public override fun onImageAvailable(source: ImageReader) {
            if (pending != this) return
            var frame: Image?
            try {
                val service = PowerService.instance
                // Do not assign tvOS Home, a dialog or the next app to a
                // departing task if a switch won the race against the frame.
                frame = if (service != null && pkg == service.previewSource())
                    source.acquireNextImage()
                else
                    null
            } catch (lost: RuntimeException) {
                frame = null
            }

            if (frame == null) {
                run()
                return
            }
            received++
            release(true)
            val acquired = frame
            worker.execute({
                var bitmap: Bitmap? = null
                try {
                    acquired.use({ input -> bitmap = copyFrame(input) })
                } catch (ignored: RuntimeException) {
                    // A revoked grant or a bad frame leaves the normal artwork.
                } catch (ignored: OutOfMemoryError) {} finally
                {
                    source.close()
                }
                if (bitmap == null) return@execute
                val ready = bitmap
                main.post({
                    if (active != this@RecentCapture || !frames.awaiting(request)) {
                        ready!!.recycle()
                    } else if (back) {
                        held = ready
                        delayed = this
                        main.postDelayed(afterBack, 900L)
                    } else
                        publish(ready)
                })
            })
            resumeOverlay()
        }

        fun publish(bitmap: Bitmap?) {
            val home = MainActivity.activeInstance
            if ((
                active != this@RecentCapture || (back && (home == null || !home.resumed)) ||
                    !frames.publish(request, Picture(bitmap), SystemClock.elapsedRealtime())
                )
            ) {
                bitmap!!.recycle()
                return
            }
            kept++
            frames.forEachCold(java.util.function.BiConsumer<String, Picture>({ pkg, p -> this@RecentCapture.compact(pkg, p) }))
            main.removeCallbacks(compactHot)
            main.postDelayed(compactHot, 3500L)
            scheduleExpiry()
            RecentAppsOverlay.framesChanged()
        }
    }

    public override fun onStartCommand(intent: Intent?, flags: Int, id: Int): Int {
        if (intent == null || STOP == intent.getAction()) {
            if (intent != null && active == this) PreviewPermissionActivity.remember(this, false)
            finishSession()
            return Service.START_NOT_STICKY
        }
        if (active == this) return Service.START_NOT_STICKY
        if (PowerService.instance == null || !PreviewPermissionActivity.matches(this, intent)) {
            stopSelf(id)
            return Service.START_NOT_STICKY
        }
        try {
            val grant = intent.getParcelableExtra<Intent>(GRANT)
            startForeground(NOTIFICATION, notification())
            val manager = getSystemService<MediaProjectionManager>(MediaProjectionManager::class.java)
            projection = manager.getMediaProjection(Activity.RESULT_OK, grant!!)
            projection!!.registerCallback(callback, main)
            val dpi = Math.max(1, getResources().getDisplayMetrics().densityDpi)
            val screenSize = Ui.screen(this)
            width = TvGrid.captureWidth(screenSize.x, screenSize.y)
            height = width * 9 / 16
            display = projection!!.createVirtualDisplay(
                "Recent previews",
                width,
                height,
                dpi,
                DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR,
                null,
                null,
                main
            )
            if (display == null) throw IllegalStateException("No display")
            val filter = IntentFilter(Intent.ACTION_SCREEN_OFF)
            if (Build.VERSION.SDK_INT >= 33)
                registerReceiver(screen, filter, Context.RECEIVER_NOT_EXPORTED)
            else
                registerReceiver(screen, filter)
            registered = true
            active = this
            RecentAppsOverlay.framesChanged()
        } catch (unavailable: RuntimeException) {
            Toast.makeText(
                this,
                I18n.s(this, "Screen previews unavailable", "Ekran önizlemesi kullanılamıyor"),
                Toast.LENGTH_SHORT
            ).show()
            finishSession()
        }

        return Service.START_NOT_STICKY
    }

    private fun notification(): Notification {
        val title = I18n.s(this, "App previews", "Uygulama önizlemeleri")
        val stop = I18n.s(this, "Stop and clear previews", "Önizlemeleri durdur ve temizle")
        val builder: Notification.Builder
        if (Build.VERSION.SDK_INT >= 26) {
            getSystemService<NotificationManager>(NotificationManager::class.java).createNotificationChannel(
                NotificationChannel(CHANNEL, title, NotificationManager.IMPORTANCE_LOW)
            )
            builder = Notification.Builder(this, CHANNEL)
        } else
            builder = Notification.Builder(this)
        val end = PendingIntent.getService(
            this,
            0,
            Intent(this, RecentCapture::class.java).setAction(STOP),
            PendingIntent.FLAG_IMMUTABLE
        )
        return builder.setSmallIcon(android.R.drawable.ic_menu_gallery).setContentTitle(title)
            .setContentText(stop).setContentIntent(end).setOngoing(true).setOnlyAlertOnce(true)
            .addAction(android.R.drawable.ic_menu_close_clear_cancel, stop, end).build()
    }

    public override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        if ((
            level == android.content.ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW || level == android.content.ComponentCallbacks2.TRIM_MEMORY_RUNNING_CRITICAL ||
                level >= android.content.ComponentCallbacks2.TRIM_MEMORY_BACKGROUND
            )
        )
            clearFrames()
    }

    private fun finishSession() {
        release()
        stopForeground(true)
        stopSelf()
    }

    private fun release() {
        if (active == this) active = null
        if (pending != null) pending!!.release(false)
        discardDelayed()
        main.removeCallbacksAndMessages(null)
        if (registered) {
            unregisterReceiver(screen)
            registered = false
        }
        if (display != null) {
            display!!.release()
            display = null
        }
        if (projection != null) {
            projection!!.unregisterCallback(callback)
            projection!!.stop()
            projection = null
        }
        frames.clear()
        RecentAppsOverlay.framesChanged()
    }

    public override fun onDestroy() {
        release()
        worker.shutdown()
        codec.shutdownNow()
        super.onDestroy()
    }

    // Shell diagnostics expose counts only, never package names or images.
    protected override fun dump(fd: java.io.FileDescriptor, out: java.io.PrintWriter, args: Array<String>) {
        out.println(
            (
                "Recent previews requested=" + requested + " received=" + received +
                    " accepted=" + kept + " cached=" + frames.size + " surface=" + (pending != null) +
                    " size=" + width + "x" + height + " deferred=" + (delayed != null)
                )
        )
    }

    public override fun onBind(intent: Intent): IBinder? {
        return null
    }

    companion object {
        const val GRANT: String = "preview_grant"
        private const val CHANNEL: String = "recent_previews"
        private const val STOP: String = "stop_previews"
        private const val NOTIFICATION: Int = 738
        private var active: RecentCapture? = null

        fun enabled(): Boolean {
            return active != null
        }

        fun image(pkg: String): Bitmap? {
            return active?.frames?.get(pkg, SystemClock.elapsedRealtime())?.pixels
        }

        // Recents calls this before the card reaches the visible stack and after
        // its exit. Neither drawing nor the departure-key path runs a PNG codec.
        fun nearby(pkg: String, token: Any, near: Boolean) {
            val s = active
            if (s == null) return
            val p = s.frames.get(pkg, SystemClock.elapsedRealtime())
            if (p == null) return
            if (!near) {
                if (p.owner !== token) return // an overlapping deck reopened this card
                p.owner = null
                s.cancelRestore(p)
                p.dropIfHidden()
                if (p.repackOnHide) {
                    p.repackOnHide = false
                    s.packHot(pkg, p)
                }
                return
            }
            p.owner = token
            s.restore(pkg, p)
        }

        // Start both recent decodes before resolving packages and building the
        // switcher. The owner token is assigned during that same main-loop turn.
        fun prepareDeck() {
            val s = active
            if (s != null)
                s.frames.forEachHot({ pkg, p -> if (p.fast != null) s.restore(pkg, p) })
        }

        fun openingPreview(): Boolean {
            return active?.frames?.anyHot { p -> p.owner != null && p.fast != null && p.restoring != null } == true
        }

        fun pack(source: Bitmap?, limit: Int): PreviewBytes? {
            val buffer = PreviewBytes(limit)
            return if (source!!.compress(Bitmap.CompressFormat.PNG, 100, buffer)) buffer.finish() else null
        }

        fun stopSession() {
            active?.finishSession()
        }

        fun forget(pkg: String?) {
            val capture = active ?: return
            if (pkg == null) return
            if (capture.delayed?.pkg == pkg) capture.discardDelayed()
            capture.frames.remove(pkg)
            capture.scheduleExpiry()
        }

        fun clearFrames() {
            val s = active
            if (s == null) return
            s.discardDelayed()
            s.frames.clear()
            s.main.removeCallbacks(s.compactHot)
            s.main.removeCallbacks(s.expire)
            RecentAppsOverlay.framesChanged()
        }

        fun onDepartureKey(key: Int) {
            val capture = active ?: return
            if ((
                key == KeyEvent.KEYCODE_HOME || key == KeyEvent.KEYCODE_APP_SWITCH ||
                    key == KeyEvent.KEYCODE_BACK || key == KeyEvent.KEYCODE_ESCAPE
                )
            ) {
                capture.request(key == KeyEvent.KEYCODE_BACK || key == KeyEvent.KEYCODE_ESCAPE, null)
            }
        }

        /** Only a mapped shortcut over an app needs to hold off covering it.
         * The release of Home or Back is never intercepted or delayed here. */
        fun beforeOverlay(open: Runnable) {
            if (active?.request(false, open) != true) open.run()
        }

        private fun copyFrame(image: Image?): Bitmap? {
            val width = image!!.getWidth()
            val height = image.getHeight()
            if (width <= 0 || width > TvGrid.MAX_PREVIEW_WIDTH || height != width * 9 / 16) return null
            val plane = image.getPlanes()[0]
            val stride = plane.getRowStride()
            if (plane.getPixelStride() != 4 || stride < width * 4) return null
            val data = plane.getBuffer()
            if (data.remaining() < stride.toLong() * (height - 1) + width * 4) return null
            if (!visibleFrame(data, width, height, stride)) return null
            return copyRgba(data, width, height, stride)
        }

        fun visibleFrame(data: ByteBuffer, width: Int, height: Int, stride: Int): Boolean {
            val visible = NativePixels.visible(data, stride, width, height)
            if (visible >= 0) return visible != 0
            return visibleFallback(data, width, height, stride)
        }

        fun visibleFallback(data: ByteBuffer, width: Int, height: Int, stride: Int): Boolean {
            val start = data.position()
            // Android masks secure video. Reject black/empty returns, including
            // letterboxed frames with only a thin bar of player controls.
            var lit = 0
            var min = 255
            var max = 0
            val step = Math.max(1, height / 24)
            var y = height / 8
            while (y < height * 7 / 8) {
                var x = width / 8
                while (x < width * 7 / 8) {
                    val i = start + y * stride + x * 4
                    val v = Math.max(data.get(i).toInt() and 255, Math.max(data.get(i + 1).toInt() and 255, data.get(i + 2).toInt() and 255))
                    if (v > 22) lit++
                    min = Math.min(min, v)
                    max = Math.max(max, v)
                    x += step
                }
                y += step
            }
            return lit >= 30 && max - min >= 12
        }

        // The plane can be padded between rows, with no padding after the last.
        // Copy directly or in strips. Never modify the projection's read-only buffer.
        fun copyRgba(data: ByteBuffer, width: Int, height: Int, stride: Int): Bitmap {
            val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
            bitmap.setHasAlpha(false)
            val pitch = width * 4
            if (NativePixels.copy(data, stride, bitmap)) return bitmap
            val src = data.duplicate()
            // Android 9 may release an offset pointer for a heap-backed buffer in
            // Bitmap.copyPixelsFromBuffer. Stage those rows in the same bounded
            // direct buffer used for padded planes. Keep direct camera buffers fast.
            if ((stride == pitch && ((src.isDirect() || (src.hasArray() && src.arrayOffset() == 0 && src.position() == 0))))) {
                bitmap.copyPixelsFromBuffer(src)
                return bitmap
            }
            val start = src.position()
            val rows = Math.min(16, height)
            val packed = ByteBuffer.allocateDirect(pitch * rows)
            val strip = Bitmap.createBitmap(width, rows, Bitmap.Config.ARGB_8888)
            strip.setHasAlpha(false)
            try {
                val canvas = Canvas(bitmap)
                val from = Rect()
                val to = Rect()
                var y = 0
                while (y < height) {
                    val count = Math.min(rows, height - y)
                    packed.clear()
                    for (i in 0 until count) {
                        val pos = start + (y + i) * stride
                        src.limit(pos + pitch)
                        src.position(pos)
                        packed.put(src)
                    }
                    // The final partial strip has unused rows below the source rect.
                    packed.rewind()
                    strip.copyPixelsFromBuffer(packed)
                    from.set(0, 0, width, count)
                    to.set(0, y, width, y + count)
                    canvas.drawBitmap(strip, from, to, null)
                    y += rows
                }
            } finally
            {
                strip.recycle()
            }
            return bitmap
        }
    }
}
