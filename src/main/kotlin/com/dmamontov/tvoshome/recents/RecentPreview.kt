package com.dmamontov.tvoshome

import android.content.ComponentName
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.Shader
import android.media.MediaDescription
import android.media.MediaMetadata
import android.media.session.MediaController
import android.media.session.MediaSessionManager
import android.media.session.PlaybackState
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.text.TextPaint
import android.text.TextUtils
import android.util.ArrayMap
import android.view.View
import java.io.InputStream
import java.lang.ref.WeakReference
import java.util.concurrent.ExecutorService
import java.util.concurrent.Future

/** Short-lived, user-authorized previews with live player metadata and a cover fallback. */
class RecentPreview(context: Context, private val pkg: String?, private val mark: RecentMark) : View(context) {
    private val captureToken: Any = Any()
    private var poster: Bitmap? = null
    private var posterJob: Future<*>? = null
    private var posterRequest: Int = 0
    private val posterBounds: Rect = Rect()
    private var outline: android.graphics.Path? = null

    private var player: MediaController? = null
    private var sessionIndex: Int = 0
    private var pending: Future<*>? = null
    private var generation: Int = 0
    private var callback: MediaController.Callback? = null
    private var playback: PlaybackState? = null
    private var cover: Bitmap? = null
    private var duration: Long = 0
    private val image: Paint = Paint(Paint.FILTER_BITMAP_FLAG)

    // Unplayed apps only draw a mark and a poster. Allocate the gradient
    // and label paints when a player actually supplies visible metadata.
    private var scrim: Paint? = null
    private var heading: TextPaint? = null
    private var detail: TextPaint? = null
    private var src: Rect? = null
    private var dst: Rect? = null
    private var labelsDirty: Boolean = false
    private var scrimHeight: Int = 0
    private var title: String = ""
    private var subtitle: String = ""
    private var line1: String = ""
    private var line2: String = ""
    private val tick: Runnable = Runnable({ this.invalidate() })

    private var playerSize: Long = 0
    private var playerRect: Long = 0

    fun hasPoster(): Boolean {
        return poster != null
    }

    fun nearStack(near: Boolean) {
        RecentCapture.nearby(pkg!!, captureToken, near)
    }

    // Only the extra card beyond the visible stack is prepared off-thread.
    // A fast second press can promote it synchronously without waiting on I/O.
    fun preloadPoster(badge: Bitmap?) {
        if (posterJob != null || poster != null) return
        val ref = WeakReference<RecentPreview>(this)
        val request = ++posterRequest
        posterJob = ART.submit({
            val result = RecentAppsOverlay.renderPreview(badge)
            UI.post({
                val card = ref.get()
                if (card == null || request != card.posterRequest || !card.isAttachedToWindow()) {
                    result.recycle()
                    return@post
                }
                card.posterJob = null
                card.setPoster(result)
            })
        })
    }

    fun setPoster(bitmap: Bitmap?) {
        if (posterJob != null) {
            ++posterRequest
            posterJob!!.cancel(false)
            posterJob = null
        }
        if (poster == bitmap) return
        poster = bitmap
        invalidate()
    }
    class Deck : View.OnAttachStateChangeListener {
        private val cards: ArrayMap<String, RecentPreview> = ArrayMap<String, RecentPreview>()
        private var manager: MediaSessionManager? = null
        private val changed: MediaSessionManager.OnActiveSessionsChangedListener = MediaSessionManager.OnActiveSessionsChangedListener({ this.sync(it) })

        fun refresh() {
            for (i in 0 until cards.size) cards.valueAt(i).invalidate()
        }

        fun refresh(pkg: String) {
            val card = cards.get(pkg)
            if (card != null) card.invalidate()
        }

        fun add(pkg: String?, card: RecentPreview) {
            cards.put(pkg, card)
            card.addOnAttachStateChangeListener(this)
        }

        public override fun onViewAttachedToWindow(root: View) {
            if (root is RecentPreview) return
            val c = root.getContext()
            if (cards.isEmpty() || !MediaWatchService.granted(c)) return
            manager = c.getSystemService<MediaSessionManager>(MediaSessionManager::class.java)
            if (manager == null) return
            val listener = MediaWatchService.listenerComponent(c)
            try {
                manager!!.addOnActiveSessionsChangedListener(changed, listener)
                sync(manager!!.getActiveSessions(listener))
            } catch (unavailable: RuntimeException) {
                // Access may have been revoked while the deck was opening.
                stop()
            }
        }

        private fun sync(list: List<MediaController>?) {
            if (manager == null) return
            // A player handoff may list multiple controllers for one package.
            // Resolve each package once and keep the first (highest priority).
            for (i in 0 until cards.size) cards.valueAt(i).sessionIndex = -1
            if (list != null)
                for (i in list.indices) {
                    val candidate = list.get(i)
                    if (candidate == null) continue
                    val card = cards.get(candidate.getPackageName())
                    if (card != null && card.sessionIndex < 0) card.sessionIndex = i
                }
            for (i in 0 until cards.size) {
                val card = cards.valueAt(i)
                card.bind(if (card.sessionIndex < 0) null else list!!.get(card.sessionIndex))
            }
        }

        private fun stop() {
            if (manager != null) {
                try {
                    manager!!.removeOnActiveSessionsChangedListener(changed)
                } catch (ignored: RuntimeException) {}

                manager = null
            }
            for (i in 0 until cards.size) cards.valueAt(i).bind(null)
        }

        public override fun onViewDetachedFromWindow(root: View) {
            if (root is RecentPreview) {
                val pkg = (root as RecentPreview).pkg
                if (cards.get(pkg) == root) cards.remove(pkg)
            } else
                stop()
        }
    }

    private fun bind(next: MediaController?) {
        if ((
            player == next || (
                (
                    player != null && next != null &&
                        player!!.getSessionToken() == next.getSessionToken()
                    )
                )
            )
        )
            return
        if (player != null) {
            try {
                player!!.unregisterCallback(callback!!)
            } catch (ignored: RuntimeException) {}
        }
        player = next
        playback = null
        callback = null
        removeCallbacks(tick)
        metadata(null)
        if (next == null) return
        callback = object : MediaController.Callback() {
            public override fun onMetadataChanged(data: MediaMetadata?) {
                if (this == callback) metadata(data)
            }
            public override fun onPlaybackStateChanged(state: PlaybackState?) {
                if (this == callback) {
                    playback = state
                    invalidate()
                }
            }
            public override fun onSessionDestroyed() {
                if (this == callback) bind(null)
            }
        }
        try {
            next.registerCallback(callback!!, UI)
            playback = next.getPlaybackState()
            metadata(next.getMetadata())
        } catch (gone: RuntimeException) {
            bind(null)
        }
    }

    protected override fun onDetachedFromWindow() {
        nearStack(false)
        setPoster(null)
        bind(null)
        super.onDetachedFromWindow()
    }

    private fun metadata(data: MediaMetadata?) {
        generation++
        if (pending != null) {
            pending!!.cancel(true)
            pending = null
        }
        val description = if (data == null) null else data.getDescription()
        title = if (description == null) "" else line(description.getTitle())!!
        subtitle = if (description == null) "" else line(description.getSubtitle())!!
        if (subtitle == title) subtitle = ""
        duration = if (data == null) 0 else data.getLong(MediaMetadata.METADATA_KEY_DURATION)
        val embedded = selectCover(data, description)
        if (player != null && data != null && embedded < TvGrid.MAX_PREVIEW_WIDTH) {
            // Some players publish a thumbnail and a separate full-sized
            // local cover. Never open a web URL or another app's provider.
            val art = localArtwork(data, description)
            if (art != null) {
                val app = getContext().getApplicationContext()
                val owner = player!!.getPackageName()
                val card = WeakReference<RecentPreview>(this)
                val request = generation
                pending = ART.submit({
                    val result = decode(app, owner, art, embedded)
                    if (result == null) return@submit
                    // Only a bitmap decoded by this job can be discarded here.
                    // Artwork owned by a media session or drawn by a view is shared.
                    if ((
                        Thread.currentThread().isInterrupted() || !UI.post({
                            val target = card.get()
                            if (target == null || target.generation != request || !target.isAttachedToWindow()) {
                                result.recycle()
                                return@post
                            }
                            target.pending = null
                            if (target.consider(result))
                                target.invalidate()
                            else
                                result.recycle()
                        })
                        )
                    )
                        result.recycle()
                })
            }
        }
        setContentDescription(if (title.isEmpty()) null else title)
        labelsDirty = true
        invalidate()
    }

    private fun selectCover(data: MediaMetadata?, description: MediaDescription?): Int {
        if (data == null) {
            cover = null
            return 0
        }
        val art = data.getBitmap(MediaMetadata.METADATA_KEY_ART)
        val album = data.getBitmap(MediaMetadata.METADATA_KEY_ALBUM_ART)
        val icon = if (description == null) null else description.getIconBitmap()
        val choice = DisplayRules.coverChoice(
            dimensions(art),
            dimensions(if (album == art) null else album),
            dimensions(if (icon == art || icon == album) null else icon)
        )
        when ((choice.ushr(32)).toInt()) {
            1 -> cover = art
            2 -> cover = album
            3 -> cover = icon
            else -> cover = null
        }
        return choice.toInt()
    }

    private fun consider(bitmap: Bitmap?): Boolean {
        if (quality(bitmap) <= quality(cover)) return false
        cover = bitmap
        return true
    }

    protected override fun onSizeChanged(w: Int, h: Int, oldW: Int, oldH: Int) {
        super.onSizeChanged(w, h, oldW, oldH)
        val pad = Math.round(w * PAD.toFloat() / WIDTH)
        posterBounds.set(-pad, -pad, w + pad, h + pad)
        outline = null
        mark.layout(getContext(), w, h)
        labelsDirty = true
    }

    private fun clip(canvas: Canvas, w: Int, h: Int) {
        if (outline == null) {
            outline = android.graphics.Path()
            val radius = w * RADIUS.toFloat() / WIDTH
            outline!!.addRoundRect(0f, 0f, w.toFloat(), h.toFloat(), radius, radius, android.graphics.Path.Direction.CW)
            dst = Rect(0, 0, w, h)
        }
        canvas.clipPath(outline!!)
    }

    private fun prepareLabels(w: Int, h: Int) {
        if (heading == null) {
            heading = TextPaint(Paint.ANTI_ALIAS_FLAG or Paint.SUBPIXEL_TEXT_FLAG)
            detail = TextPaint(Paint.ANTI_ALIAS_FLAG or Paint.SUBPIXEL_TEXT_FLAG)
            heading!!.setTypeface(Ui.font(getContext(), "display"))
            heading!!.setColor(Color.WHITE)
            detail!!.setTypeface(Ui.font(getContext(), "medium"))
            detail!!.setColor(-0x21000001)
            scrim = Paint(Paint.DITHER_FLAG)
        }
        if (scrimHeight != h && h > 0) {
            scrimHeight = h
            scrim!!.setShader(LinearGradient(0f, h * 0.44f, 0f, h.toFloat(), 0x00000000, -0x10fcfbf9, Shader.TileMode.CLAMP))
        }
        labelsDirty = false
        heading!!.setTextSize(w * 0.038f)
        detail!!.setTextSize(w * 0.023f)
        // Leave the trailing edge free for the overlapping neighbouring card.
        line1 = TextUtils.ellipsize(title, heading, w * 0.74f, TextUtils.TruncateAt.END).toString()
        line2 = TextUtils.ellipsize(subtitle, detail, w * 0.74f, TextUtils.TruncateAt.END).toString()
    }

    protected override fun onDraw(c: Canvas) {
        removeCallbacks(tick)
        val w = getWidth()
        val h = getHeight()
        val live = (
            playback != null && (
                (
                    playback!!.getState() == PlaybackState.STATE_PLAYING ||
                        playback!!.getState() == PlaybackState.STATE_PAUSED ||
                        playback!!.getState() == PlaybackState.STATE_BUFFERING
                    )
                )
            )
        image.setColor(Color.WHITE)
        if (poster != null) c.drawBitmap(poster!!, null, posterBounds, image)
        // Resolve on each draw. No view or poster cache pins an expired frame.
        val frame = if (poster == null) null else RecentCapture.image(pkg!!)
        val artwork = if (frame == null && live && cover != null && !cover!!.isRecycled()) cover else null
        // Keep the native player labels and progress over the captured screen.
        // When capture is unavailable, avoid enlarging a tiny notification icon.
        if (frame != null) {
            val clip = c.save()
            clip(c, w, h)
            dst!!.set(0, 0, w, h)
            c.drawBitmap(frame, null, dst!!, image)
            c.restoreToCount(clip)
        } else if (artwork == null) mark.draw(c)
        if (!live || (title.isEmpty() && cover == null)) return
        val save = c.save()
        clip(c, w, h)
        if (labelsDirty || heading == null) prepareLabels(w, h)
        drawPlayer(c, w, h, artwork)
        c.restoreToCount(save)
    }

    private fun drawPlayer(c: Canvas, w: Int, h: Int, artwork: Bitmap?) {
        if (artwork != null) {
            val bw = artwork.getWidth()
            val bh = artwork.getHeight()
            val size = (w.toLong() shl 48) or (h.toLong() shl 32) or (bw.toLong() shl 16) or bh.toLong()
            if (playerSize != size) {
                playerRect = DisplayRules.player(w, h, bw, bh)
                playerSize = size
            }
            val x = (playerRect and 65535).toInt()
            val y = (playerRect.ushr(16)).toShort().toInt()
            if ((playerRect and DisplayRules.THUMBNAIL) != 0L) {
                dst!!.set(0, 0, w, h)
                c.drawBitmap(Ui.systemField()!!, null, dst!!, image)
                val height = (playerRect.ushr(32)).toInt() and 65535
                dst!!.set(w / 2 - x, y, w / 2 + x, y + height)
                c.drawBitmap(artwork, null, dst!!, image)
            } else {
                if (src == null) src = Rect()
                src!!.set(x, y, bw - x, bh - y)
                dst!!.set(0, 0, w, h)
                c.drawColor(-0xefeceb)
                c.drawBitmap(artwork, src, dst!!, image)
            }
        }
        c.drawRect(0f, h * 0.44f, w.toFloat(), h.toFloat(), scrim!!)
        val x = w * 0.055f
        c.drawText(line1, x, h * (if (line2.isEmpty()) 0.84f else 0.78f), heading!!)
        if (!line2.isEmpty()) c.drawText(line2, x, h * 0.85f, detail!!)
        val pos = playback!!.getPosition()
        if (pos < 0 || duration <= 0) return
        val updated = playback!!.getLastPositionUpdateTime()
        val speed = if (playback!!.getState() == PlaybackState.STATE_PLAYING && updated > 0)
            playback!!.getPlaybackSpeed()
        else
            0f
        val elapsed = if (speed == 0f) 0 else SystemClock.elapsedRealtime() - updated
        val progress = SwitcherLayout.progress(pos, duration, elapsed, speed, w)
        if ((progress and SwitcherLayout.TICK) != 0L && isShown()) postDelayed(tick, 1000)
        val width = w * 0.745f
        val y = h * 0.91f
        val r = Math.max(1f, w * 0.0023f)
        image.setColor(0x59FFFFFF)
        c.drawRoundRect(x, y, x + width, y + r * 2, r, r, image)
        image.setColor(Color.WHITE)
        c.drawRoundRect(x, y, java.lang.Float.intBitsToFloat(progress.toInt()), y + r * 2, r, r, image)
    }

    companion object {
        // Only the idle background and shadow use the small texture. Keep the
        // foreground at display resolution without a full-screen bitmap per card.
        const val WIDTH: Int = 512
        const val HEIGHT: Int = 288
        const val PAD: Int = 24
        const val RADIUS: Int = 11
        private val ART: ExecutorService = ThumbnailJobs.serial()
        private val UI: Handler = Handler(Looper.getMainLooper())

        private fun dimensions(b: Bitmap?): Long {
            if (b == null || b.isRecycled()) return 0
            return (b.getWidth().toLong() shl 32) or b.getHeight().toLong()
        }

        private fun quality(b: Bitmap?): Int {
            return if (b == null || b.isRecycled()) 0 else DisplayRules.coverWidth(b.getWidth(), b.getHeight())
        }

        private val ART_URIS: Array<String> = arrayOf<String>(MediaMetadata.METADATA_KEY_ART_URI, MediaMetadata.METADATA_KEY_ALBUM_ART_URI, MediaMetadata.METADATA_KEY_DISPLAY_ICON_URI)

        private fun localArtwork(data: MediaMetadata?, description: MediaDescription?): Uri? {
            for (key in ART_URIS) {
                val value = data!!.getString(key)
                if (value != null && (value.startsWith("content://") || value.startsWith("android.resource://")))
                    return Uri.parse(value)
            }
            return if (description == null) null else description.getIconUri()
        }

        private fun decode(app: Context, owner: String, uri: Uri?, embedded: Int): Bitmap? {
            try {
                val authority = uri!!.getAuthority()
                if (authority == null || authority.indexOf('@') >= 0) return null
                if ("content" == uri.getScheme()) {
                    val provider = app.getPackageManager().resolveContentProvider(authority, 0)
                    if (provider == null || owner != provider.packageName) return null
                } else if ("android.resource" != uri.getScheme() || owner != authority) return null
                val opts = BitmapFactory.Options()
                opts.inJustDecodeBounds = true
                app.getContentResolver().openInputStream(uri).use({ source ->
                    if (source == null) return null
                    val `in` = ImageInput.provider(source, true)
                    `in`.beginBounds()
                    BitmapFactory.decodeStream(`in`, null, opts)
                    val w = opts.outWidth
                    val h = opts.outHeight
                    if (Thread.currentThread().isInterrupted()) return null
                    val replay = `in`.rewindForPixels()
                    // A reopened provider may return a different image.
                    opts.inSampleSize = TvGrid.coverSample(w, h, if (replay) embedded else 0)
                    if (opts.inSampleSize == 0) return null
                    opts.inJustDecodeBounds = false
                    if (replay) return BitmapFactory.decodeStream(`in`, null, opts)
                })
                // A header beyond 64 KiB keeps the old reopen path instead of
                // retaining arbitrary amounts of a player's encoded artwork.
                if (Thread.currentThread().isInterrupted()) return null
                app.getContentResolver().openInputStream(uri).use({ `in` -> return if (`in` == null) null else BitmapFactory.decodeStream(`in`, null, opts) })
            } catch (unavailable: java.io.IOException) {
                return null
            } catch (unavailable: RuntimeException) {
                return null
            }
        }

        private fun line(s: CharSequence?): String? {
            return if (s == null) "" else DisplayRules.singleLine(s.toString(), DisplayRules.TEXT)
        }
    }
}
