// Ported to Kotlin and modified by dmamontov for tvOS Home.
package com.dmamontov.tvoshome

import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import com.dmamontov.tvoshome.present.Qr
import java.lang.ref.WeakReference
import java.util.ArrayList
import java.util.concurrent.ExecutorService

/**
 * Continue-watching popup for a streaming app's dock tile (Nuvio, Stremio; see WatchCloud),
 * drawn in the same style and spot as the Keep Watching shelf. One popup per app.
 *
 * - tvOS Home opened/resumed: if signed in to the app's account, continue-watching data refreshes
 *   in the background. If not signed in, nothing happens (no network, no prompt).
 * - Focus on the app's tile: shows the cached continue-watching row instantly. When not signed in,
 *   it shows a one-time QR login instead; once approved on the phone, the row loads right away.
 * - DPAD Up from the tile moves into the row; OK opens the title in the app; Down returns to the dock.
 * - While the popup is open, the Keep Watching shelf behind it fades out.
 * - Accounts with several profiles (Nuvio) get profile buttons next to the header (Up from a card
 *   reaches them). Moving onto a profile shows its row as soon as the highlight lands there.
 */
class WatchPopup(private val home: SceneHome, private val cloud: WatchCloud) {
    private val host: MainActivity
    private val overlay: FrameLayout
    private val work: Background

    /** contentId -> 16:9 thumbnail. */
    private val thumbs: WatchArt = WatchArt(4 * 1024 * 1024)

    private val panel: LinearLayout
    private val cards: MutableList<View> = ArrayList<View>()

    /** Glass box for the sign-in / status message, when shown instead of cards. */
    private var statusBox: View? = null

    /** Placeholder cards shown while a row loads. */
    private val ghosts: MutableList<View> = ArrayList<View>()

    /** How far the cards sit inside the popup's left edge (room for the focus lift). */
    private var rowInset: Int = 0

    /** Height of the plain header text; the shelf's "Keep watching" header is the same size. */
    private var headerTextH: Int = 0

    /** Profiles of the signed-in account; buttons show when there are 2 or more. */
    private var profiles: List<WatchCloud.Profile>? = null
    private val profileButtons: MutableList<View> = ArrayList<View>()
    private var profileBar: View? = null
    private var slider: Slider? = null

    /** Bumped by every load; a result from an older load (e.g. before a profile switch) is dropped. */
    @Volatile private var loadGen: Int = 0

    private var anchor: View? = null
    private var anchorPkg: String? = null

    /** Whether the popup is on screen (the Keep Watching shelf hides while any popup is). */
    var isShowing: Boolean = false
        private set

    private var items: List<WatchCloud.Item>? = null // null = never loaded
    private var loading: Boolean = false
    private var loadFailed: Boolean = false
    private var lastLoad: Long = 0

    private var qr: WatchCloud.QrLogin? = null
    private var qrBitmap: Bitmap? = null
    private var startingQr: Boolean = false
    private var qrFailed: Boolean = false

    @Volatile private var pollGeneration: Int = 0

    private val applyFocusedProfile: Runnable = Runnable({ this.applyFocusedProfile() })

    // ------------------------------------------------------------------ QR login

    private val pendingPoll: Runnable = Runnable({ this.poll() })

    init {
        this.host = home.host
        this.overlay = home.overlay
        work = Background(this, cloud)
        val signedIn = cloud.isSignedIn
        this.items = if (signedIn) cloud.loadCache(cloud.profile()) else null
        this.profiles = if (signedIn) cloud.loadProfilesCache() else ArrayList<WatchCloud.Profile>()

        // No panel background: like the shelf, the header floats over the wallpaper and the
        // cards themselves are liquid glass.
        panel = object : LinearLayout(host) {
            public override fun hasOverlappingRendering(): Boolean {
                return false
            }
        }
        panel.setOrientation(LinearLayout.VERTICAL)
        panel.setClipChildren(false)
        panel.setClipToPadding(false)
        panel.setVisibility(View.GONE)
        overlay.addView(
            panel,
            FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
                Gravity.TOP or Gravity.START
            )
        )
    }

    /** Whether this popup belongs to the dock tile of that package. */
    fun owns(pkg: String): Boolean {
        return cloud.ownsPackage(pkg)
    }

    // ------------------------------------------------------------------ lifecycle hooks

    /** tvOS Home opened or came back to the front. Signed out: do nothing at all. */
    fun onHomeResume() {
        val signedIn = cloud.isSignedIn
        val enabled = cloud.popupEnabled()
        if (!signedIn && (loading || items != null || !profiles!!.isEmpty())) {
            // Signed out in Settings while away: forget the old account's row and profiles,
            // and drop the result of any load still on its way.
            loadGen++
            loading = false
            loadFailed = false
            items = null
            profiles = ArrayList<WatchCloud.Profile>()
            thumbs.discard()
            releaseProfileBar()
            lastLoad = 0
        }
        if (!enabled) {
            if (isShowing) hideImmediate()
            return
        }
        if (signedIn && !loading && System.currentTimeMillis() - lastLoad > REFRESH_AFTER_MS) {
            load() // Renders the existing row once while fetching fresh data.
        } else if (isShowing) {
            if (!signedIn) ensureQrLogin() // polling was stopped on pause
            render()
        }
    }

    fun trimThumbnails() {
        thumbs.discard()
        if (!isShowing && panel.getVisibility() == View.GONE) {
            releaseHiddenViews()
            releaseProfileBar()
        }
    }

    fun release() {
        loadGen++
        host.handler.removeCallbacks(applyFocusedProfile)
        stopPolling()
        work.release()
        thumbs.discard()
        releaseProfileBar()
    }

    private fun releaseProfileBar() {
        if (slider != null) slider!!.stop()
        profileButtons.clear()
        profileBar = null
        slider = null
    }

    private fun releaseHiddenViews() {
        // A stale anchor also retains its entire row, including every lift
        // texture, after the dock is rebuilt. QR polling is independent.
        anchor = null
        panel.removeAllViews()
        cards.clear()
        work.images.advance()
        ghosts.clear()
        statusBox = null
    }

    fun onHomePause() {
        host.handler.removeCallbacks(applyFocusedProfile)
        stopPolling()
        // Stay on screen (no hide/show cycle on Home); just settle any running animation.
        panel.animate().cancel()
        if (isShowing) {
            panel.setAlpha(1f)
            panel.setTranslationY(0f)
        } else {
            panel.setVisibility(View.GONE)
            releaseHiddenViews()
        }
    }

    /** A focus return must never target a tile from a detached dock row. */
    fun rebindDock() {
        if (anchor == null || home.dockTiles.contains(anchor)) return
        anchor = null
        if (!isShowing) return
        if (!home.moreExpanded && home.moveDockIdx < 0 && anchorPkg != null) {
            val count = Math.min(home.currentDockCols, home.dockEntries.size)
            for (i in 0 until count) {
                if (anchorPkg != home.dockEntries.get(i).pkg) continue
                anchor = home.dockTiles.get(i)
                if (anchor!!.getId() == View.NO_ID) anchor!!.setId(View.generateViewId())
                wireFocus()
                position()
                return
            }
        }
        hideImmediate()
    }

    /** Called from the focus listener of this app's dock tile. */
    fun onTileFocus(tile: View, pkg: String?, has: Boolean) {
        if (has) {
            show(tile, pkg!!)
        } else {
            overlay.post(Runnable({ this.hideIfFocusLeft() }))
        }
    }

    /**
     * DPAD Up on the app's tile. The dock handles its own keys (so nextFocusUpId is never used);
     * it calls this first. Returns false when there's no row to move into.
     */
    fun focusRow(tile: View): Boolean {
        if (!isShowing || tile !== anchor) return false
        val target = if (!cards.isEmpty()) cards.get(0) else selectedProfileButton()
        if (target == null) return false
        target.requestFocus()
        return true
    }

    /** The wallpaper behind the glass changed. */
    fun invalidateGlass() {
        for (c in cards) c.invalidate()
        for (g in ghosts) g.invalidate()
        if (statusBox != null) statusBox!!.invalidate()
        if (profileBar != null) profileBar!!.invalidate()
    }

    // ------------------------------------------------------------------ show / hide

    private fun show(tile: View, pkg: String) {
        if (!cloud.popupEnabled()) {
            stopPolling()
            hide()
            return
        }
        anchor = tile
        anchorPkg = pkg
        if (tile.getId() == View.NO_ID) tile.setId(View.generateViewId())
        val wasVisible = isShowing
        isShowing = true

        val signedIn = cloud.isSignedIn
        if (signedIn && items == null && !loading) {
            load() // signed in, but nothing loaded yet (e.g. resume refresh failed)
        } else {
            if (!signedIn) ensureQrLogin()
            render()
        }
        if (!wasVisible) {
            // Coming from another app that already shows a continue-watching row: swap instantly.
            val instant = home.isShelfShowing || home.isOtherPopupShowing(this) || home.cwAnimSuppressed()
            home.updateShelfDim()
            panel.animate().cancel()
            if (instant) {
                panel.setAlpha(1f)
                panel.setTranslationY(0f)
                panel.setVisibility(View.VISIBLE)
            } else {
                if (panel.getVisibility() != View.VISIBLE) {
                    panel.setAlpha(0f)
                    panel.setTranslationY(dp(10f).toFloat())
                    panel.setVisibility(View.VISIBLE)
                }
                panel.animate()
                    .alpha(1f)
                    .translationY(0f)
                    .setDuration(180)
                    .setInterpolator(MainActivity.LIFT)
                    .withEndAction(null)
                    .start()
            }
        }
    }

    private fun hideIfFocusLeft() {
        val f = host.getCurrentFocus()
        if (f != null && (f === anchor || f === panel || cards.contains(f) || profileButtons.contains(f))) return
        hide()
    }

    private fun hide() {
        if (!isShowing) return
        // Another continue-watching row already took over: disappear without a fade.
        if (home.isShelfShowing || home.isOtherPopupShowing(this) || home.cwAnimSuppressed()) {
            hideImmediate()
            return
        }
        isShowing = false
        home.updateShelfDim()
        if (anchor != null) anchor!!.setNextFocusUpId(View.NO_ID)
        panel.animate().cancel()
        panel.animate()
            .alpha(0f)
            .translationY(dp(8f).toFloat())
            .setDuration(140)
            .withEndAction({
                if (!isShowing) {
                    panel.setVisibility(View.GONE)
                    panel.setTranslationY(0f)
                    releaseHiddenViews()
                }
            })
            .start()
        // QR polling keeps running until the code is approved or expires, so you can
        // scan, look away from the tile, and still come back signed in.
    }

    private fun hideImmediate() {
        isShowing = false
        panel.animate().cancel()
        panel.setAlpha(1f)
        panel.setTranslationY(0f)
        panel.setVisibility(View.GONE)
        home.updateShelfDim()
        if (anchor != null) anchor!!.setNextFocusUpId(View.NO_ID)
        releaseHiddenViews()
    }

    // ------------------------------------------------------------------ data

    // These jobs may outlive a recreated Home. The cloud client uses only
    // the application context. Never pass the panel, a view or the Activity's
    // handler into a network lambda. QR polling remains on its own serial queue.
    private class Background(panel: WatchPopup, val cloud: WatchCloud) {
        val owner: WeakReference<WatchPopup>
        val exec: ExecutorService = ThumbnailJobs.serial()
        val ui: android.os.Handler = android.os.Handler(android.os.Looper.getMainLooper())
        val images: ThumbnailJobs = ThumbnailJobs(exec, java.util.concurrent.Executor({ ui.post(it) }))

        init {
            owner = WeakReference<WatchPopup>(panel)
        }

        fun release() {
            owner.clear()
            images.advance()
            exec.shutdownNow()
            ui.removeCallbacksAndMessages(null)
        }

        private fun active(request: Int, login: Boolean): Boolean {
            val panel = owner.get()
            return panel != null && request == (if (login) panel.pollGeneration else panel.loadGen)
        }

        fun load(gen: Int, wanted: Int) {
            exec.execute({
                if (!active(gen, false)) return@execute
                var ps: List<WatchCloud.Profile>? = null
                var result: List<WatchCloud.Item>? = null
                var selected = wanted
                var signedOut = false
                var failed = false
                try {
                    try {
                        ps = cloud.profiles()
                    } catch (e: WatchCloud.NotSignedInException) {
                        throw e
                    } catch (e: Exception) {
                        android.util.Log.w("WatchPopup", "Couldn't load " + cloud.name() + " profiles", e)
                    }

                    if (!active(gen, false)) return@execute
                    if (ps != null && !ps.isEmpty() && find(ps, wanted) == null) selected = ps.get(0).index
                    result = cloud.continueWatching(selected, MAX_ITEMS)
                } catch (e: WatchCloud.NotSignedInException) {
                    signedOut = true
                } catch (e: Exception) {
                    failed = true
                }

                if (!active(gen, false)) return@execute
                val profiles = ps
                val items = result
                val profile = selected
                val out = signedOut
                val error = failed
                ui.post({
                    val panel = owner.get()
                    if (panel == null || gen != panel.loadGen) return@post
                    panel.loaded(wanted, profile, profiles, items, out, error)
                })
            })
        }

        fun login(request: Int, size: Int) {
            exec.execute({
                if (!active(request, true)) return@execute
                var result: WatchCloud.QrLogin? = null
                try {
                    result = cloud.startQrLogin("tvOS Home")
                } catch (ignored: Exception) {}

                if (!active(request, true)) return@execute
                val login = result
                val bitmap = if (login != null) Qr.bitmap(login.qrUrl, size) else null
                ui.post({
                    val panel = owner.get()
                    if (panel != null && request == panel.pollGeneration) panel.showLogin(login, bitmap)
                })
            })
        }

        fun poll(request: Int, login: WatchCloud.QrLogin?) {
            exec.execute({
                if (!active(request, true)) return@execute
                var approved = false
                var expired = false
                try {
                    approved = cloud.pollQrLogin(login!!)
                } catch (e: WatchCloud.QrExpiredException) {
                    expired = true
                } catch (ignored: Exception) {
                    // Network blip: try again on the next tick.
                }

                if (!active(request, true)) return@execute
                val ok = approved
                val exp = expired
                ui.post({
                    val panel = owner.get()
                    if (panel != null && request == panel.pollGeneration && login == panel.qr)
                        panel.polled(ok, exp)
                })
            })
        }

        fun thumbnail(cache: WatchArt, item: WatchCloud.Item, target: ImageView?) {
            val id = item.contentId
            val poster = item.poster
            val request = cache.generation()
            images.submit<ImageView, Bitmap>(target!!, {
                var b: Bitmap? = cache.get(id)
                if (b != null) return@submit b
                val base = item.baseId()
                if (base!!.startsWith("tt")) {
                    val url = "https://images.metahub.space/background/medium/" + base + "/img"
                    b = Suggestions.image(cloud.ctx, url, "w300", 240)
                }
                if (b == null && !exec.isShutdown() && poster != null && !poster.isEmpty())
                    b = Suggestions.image(cloud.ctx, poster, "w300", 240)
                if (b != null) cache.store(request, id!!, b)
                b!!
            }, java.util.function.BiConsumer<ImageView, Bitmap>({ obj, bm -> obj.setImageBitmap(bm) }))
        }
    }

    private fun load() {
        val gen = ++loadGen
        loading = true
        if (isShowing) render()
        work.load(gen, cloud.profile())
    }

    private fun loaded(
        wanted: Int,
        selected: Int,
        available: List<WatchCloud.Profile>?,
        result: List<WatchCloud.Item>?,
        signedOut: Boolean,
        failed: Boolean
    ) {
        loading = false
        if (available != null) profiles = available
        if (signedOut || !cloud.isSignedIn) {
            items = null
            profiles = ArrayList<WatchCloud.Profile>()
            thumbs.discard()
            releaseProfileBar()
            if (isShowing) ensureQrLogin()
        } else if (cloud.profile() != wanted) {
            // A different profile was selected while the provider was blocked.
            items = cloud.loadCache(cloud.profile())
            loadFailed = false
            load()
            return
        } else {
            // Persist a deleted profile's replacement only for a current reply.
            if (selected != wanted) cloud.setProfile(selected)
            loadFailed = failed
            if (!failed) {
                items = result
                lastLoad = System.currentTimeMillis()
            } else if (selected != wanted) {
                items = cloud.loadCache(selected)
            }
        }
        if (isShowing) render()
    }

    /** Shows the focused profile's row once focus has stopped on it; passing over one does nothing. */
    private fun applyFocusedProfile() {
        val f = host.getCurrentFocus()
        if (isShowing && profileButtons.contains(f)) selectProfile(f!!.getTag() as Int)
    }

    /** Show that profile's row (cached instantly, then refreshed). */
    private fun selectProfile(index: Int) {
        if (index == cloud.profile()) return
        cloud.setProfile(index)
        items = cloud.loadCache(index)
        loadFailed = false
        load()
    }

    private fun showProfiles(): Boolean {
        return cloud.isSignedIn && profiles != null && profiles!!.size > 1
    }

    private fun profileButton(index: Int): View? {
        for (b in profileButtons) if ((b.getTag() as Int) == index) return b
        return null
    }

    private fun selectedProfileButton(): View? {
        val b = profileButton(cloud.profile())
        return if (b != null) b else (if (profileButtons.isEmpty()) null else profileButtons.get(0))
    }

    private fun ensureQrLogin() {
        if (startingQr || (qr != null && !qr!!.expired())) return
        host.handler.removeCallbacks(pendingPoll)
        startingQr = true
        qrFailed = false
        work.login(++pollGeneration, dp(QR_DP))
    }

    private fun showLogin(login: WatchCloud.QrLogin?, bitmap: Bitmap?) {
        startingQr = false
        qr = login
        qrBitmap = bitmap
        qrFailed = login == null
        if (login != null) host.handler.postDelayed(pendingPoll, login.intervalMs)
        if (isShowing) render()
    }

    private fun poll() {
        if (qr != null && !startingQr) work.poll(pollGeneration, qr)
    }

    private fun polled(approved: Boolean, expired: Boolean) {
        if (approved || expired) {
            stopPolling()
            if (approved) {
                load()
                return
            }
            if (isShowing) ensureQrLogin()
        } else {
            host.handler.postDelayed(pendingPoll, qr!!.intervalMs)
            if (!cloud.isSignedIn) return // Same code, same instructions.
        }
        if (isShowing) render()
    }

    private fun stopPolling() {
        host.handler.removeCallbacks(pendingPoll)
        startingQr = false
        pollGeneration++
        qr = null
        qrBitmap = null
    }

    // ------------------------------------------------------------------ rendering

    private fun render() {
        // If the user is inside the popup when it redraws, keep focus on the same card or profile.
        val f = host.getCurrentFocus()
        val focusedSlot = cards.indexOf(f)
        val focusedProfile = if (profileButtons.contains(f)) f!!.getTag() as Int else -1
        val keepFocus = focusedSlot >= 0 || focusedProfile >= 0 || f === panel
        if (keepFocus && f !== panel) {
            // Park focus on the panel while its children are replaced; otherwise Android would
            // hand it to some other view (e.g. a dock tile) for a moment.
            panel.setFocusable(true)
            panel.requestFocus()
        }
        panel.removeAllViews()
        cards.clear()
        work.images.advance()
        // The profile bar is kept across redraws (see profileBarView) so its slide isn't cut short.
        statusBox = null
        ghosts.clear()
        rowInset = 0

        val cw = I18n.s(host, "Continue watching", "İzlemeye devam et")
        if (!cloud.isSignedIn) {
            // Turkish: both "Nuvio" and "Stremio" end in a back vowel, so "'ya" fits each.
            addHeader(I18n.s(host, "Sign in to " + cloud.name(), cloud.name() + "'ya giriş yap"), 0)
            renderLogin()
        } else if (items != null && !items!!.isEmpty()) {
            renderItems(cw)
        } else if (items == null && !loadFailed) {
            renderGhosts(cw) // this profile's row hasn't loaded yet
        } else {
            addHeader(cw, 0)
            val msg = if (items == null)
                I18n.s(host, "Couldn't reach " + cloud.name(), cloud.name() + "'ya ulaşılamadı")
            else
                I18n.s(host, "Nothing to continue yet", "Devam edecek bir şey yok")
            val box = glassBox()
            box.addView(label(msg, 11.5f, -0x470b0b0a, "regular"))
            // As tall as a show card, so the header and profile buttons stay put when moving
            // between a profile with shows and one without.
            box.setGravity(Gravity.CENTER_VERTICAL)
            box.setMinimumHeight(dp(SceneHome.SHELF_CARD_H_DP))
            addStatusBox(box)
        }

        wireFocus()
        if (slider != null) tintProfileNames() // the selected profile's name may have changed
        if (keepFocus) {
            var target: View? = if (focusedProfile >= 0) profileButton(focusedProfile) else null
            if (target == null && !cards.isEmpty()) {
                target = cards.get(Math.min(Math.max(0, focusedSlot), cards.size - 1))
            }
            if (target == null) target = selectedProfileButton()
            if (target == null) target = anchor
            if (target != null) target.requestFocus()
            panel.setFocusable(false)
        }
        position()
    }

    /**
     * Remote navigation: Up from a card goes to the selected profile button, Down from a profile
     * button goes to the first card (or the app's tile when the row is empty). Both rows stop
     * at their ends instead of jumping out to the dock.
     */
    private fun wireFocus() {
        val selected = selectedProfileButton()
        val belowProfiles = if (!cards.isEmpty())
            cards.get(0).getId()
        else if (anchor != null) anchor!!.getId() else View.NO_ID
        for (i in cards.indices) {
            val c = cards.get(i)
            if (i == 0) c.setNextFocusLeftId(c.getId())
            if (i == cards.size - 1) c.setNextFocusRightId(c.getId())
            if (anchor != null) c.setNextFocusDownId(anchor!!.getId())
            c.setNextFocusUpId(if (selected != null) selected.getId() else c.getId())
        }
        for (i in profileButtons.indices) {
            val b = profileButtons.get(i)
            if (i == 0) b.setNextFocusLeftId(b.getId())
            if (i == profileButtons.size - 1) b.setNextFocusRightId(b.getId())
            b.setNextFocusUpId(b.getId())
            b.setNextFocusDownId(belowProfiles)
        }
        if (anchor != null) {
            val up = if (!cards.isEmpty()) cards.get(0) else selected
            anchor!!.setNextFocusUpId(if (up != null) up.getId() else View.NO_ID)
        }
    }

    private fun renderLogin() {
        val box = glassBox()
        if (qr == null || qrBitmap == null) {
            box.addView(
                label(
                    if (qrFailed)
                        I18n.s(
                            host,
                            "Couldn't reach " + cloud.name() + ". Focus the tile again to retry.",
                            cloud.name() + "'ya ulaşılamadı. Tekrar denemek için simgeye yeniden gel."
                        )
                    else
                        I18n.s(host, "Preparing QR code…", "QR kodu hazırlanıyor…"),
                    11.5f,
                    -0x470b0b0a,
                    "regular"
                )
            )
            addStatusBox(box)
            return
        }
        box.setOrientation(LinearLayout.HORIZONTAL)
        box.setGravity(Gravity.CENTER_VERTICAL)

        val qrSize = dp(QR_DP)
        val code = ImageView(host)
        code.setImageBitmap(qrBitmap)
        val white = GradientDrawable()
        white.setCornerRadius(dp(8.5f).toFloat())
        white.setColor(Color.WHITE)
        code.setBackground(white)
        code.setPadding(dp(5f), dp(5f), dp(5f), dp(5f))
        box.addView(code, LinearLayout.LayoutParams(qrSize + dp(10f), qrSize + dp(10f)))

        val text = LinearLayout(host)
        text.setOrientation(LinearLayout.VERTICAL)
        text.addView(
            label(
                I18n.s(
                    host,
                    "Scan with your phone and approve.",
                    "Telefonunla tara ve onayla."
                ),
                11.5f,
                -0xb0b0a,
                "semibold"
            )
        )
        val how = label(
            (
                I18n.s(host, "Or open ", "Veya şu adrese git: ") +
                    qr!!.verificationUrl!!.replace("https://", "") +
                    I18n.s(host, " and enter:", " ve kodu gir:")
                ),
            9.2f,
            -0x470b0b0a,
            "regular"
        )
        how.setPadding(0, dp(2f), 0, 0)
        text.addView(how)
        val userCode = label(qr!!.userCode, 18f, -0xb0b0a, "semibold")
        userCode.setLetterSpacing(0.15f)
        userCode.setPadding(0, dp(4f), 0, dp(4f))
        text.addView(userCode)
        text.addView(label(I18n.s(host, "Waiting for approval…", "Onay bekleniyor…"), 9.2f, -0x730b0b0a, "regular"))
        val tlp = LinearLayout.LayoutParams(dp(200f), ViewGroup.LayoutParams.WRAP_CONTENT)
        tlp.leftMargin = dp(12f)
        box.addView(text, tlp)

        addStatusBox(box)
    }

    /** Placeholder cards in exactly the spot real cards will take, while the row loads. */
    private fun renderGhosts(header: String?) {
        val cardW = dp(SceneHome.SHELF_CARD_W_DP)
        val cardH = dp(SceneHome.SHELF_CARD_H_DP)
        val gap = dp(SceneHome.SHELF_CARD_GAP_DP)
        val pad = dp(SceneHome.SHELF_HEADER_GAP_DP) // same inset as the real card row
        rowInset = pad
        addHeader(header, pad)

        val row = LinearLayout(host)
        row.setOrientation(LinearLayout.HORIZONTAL)
        row.setClipChildren(false)
        row.setClipToPadding(false)
        row.setPadding(pad, pad, pad, pad)
        for (i in 0 until GHOST_CARDS) {
            val lp = LinearLayout.LayoutParams(cardW, cardH)
            if (i > 0) lp.leftMargin = gap
            val ghost = home.ghostWatchCard(i)
            row.addView(ghost, lp)
            ghosts.add(ghost)
        }
        panel.addView(
            row,
            LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            )
        )
    }

    private fun renderItems(header: String?) {
        // Same card size and spacing as the Keep Watching shelf.
        val cardW = dp(SceneHome.SHELF_CARD_W_DP)
        val cardH = dp(SceneHome.SHELF_CARD_H_DP)
        val gap = dp(SceneHome.SHELF_CARD_GAP_DP)
        // Room around the cards so the focus lift/scale isn't clipped by the scroller. Equal to
        // the shelf's header-to-cards gap, so header and cards land exactly where the shelf's do.
        val pad = dp(SceneHome.SHELF_HEADER_GAP_DP)
        rowInset = pad

        addHeader(header, pad)

        val row = LinearLayout(host)
        row.setOrientation(LinearLayout.HORIZONTAL)
        row.setClipChildren(false)
        row.setClipToPadding(false)
        // The scroller clips the row to the row's own bounds, so the room must be inside the row.
        row.setPadding(pad, pad, pad, pad)

        val pkg = if (anchorPkg != null) anchorPkg else cloud.defaultPackage()
        val appName = home.watchAppLabel(host.appLabel(pkg))
        val minutes = I18n.s(host, " min left", " dk kaldı")
        val next = I18n.s(host, "Up next", "Sıradaki")
        val resume = I18n.s(host, "Resume playback", "Oynatmaya devam et")
        for (i in items!!.indices) {
            val it = items!!.get(i)
            val title = if (it.title == null || it.title!!.isEmpty())
                (if (it.isSeries) I18n.s(host, "Series", "Dizi") else I18n.s(host, "Movie", "Film"))
            else
                it.title
            val subtitle = WatchShelf.cloudSubtitle(it, minutes, next, resume)
            val progress = Math.max(0.0, Math.min(1.0, it.fraction())).toFloat()
            val picture = thumbs.get(it.contentId)
            val card = home.watchCard(
                pkg, appName, title, subtitle, progress, picture,
                cardW, cardH, { v, has -> if (!has) overlay.post(Runnable({ this.hideIfFocusLeft() })) }
            )
            card.setId(View.generateViewId())
            card.setOnClickListener({ v -> open(it) })
            val lp = LinearLayout.LayoutParams(cardW, cardH)
            if (i > 0) lp.leftMargin = gap
            row.addView(card, lp)
            cards.add(card)

            val thumb = card.findViewWithTag<ImageView>(SceneHome.WATCH_THUMB)
            if (thumb != null && picture == null) work.thumbnail(thumbs, it, thumb)
        }
        // Three cards fit across the screen like the shelf; more scroll sideways as you move.
        val scroll = HorizontalScrollView(host)
        scroll.setHorizontalScrollBarEnabled(false)
        scroll.setOverScrollMode(View.OVER_SCROLL_NEVER)
        scroll.setFocusable(false)
        scroll.addView(
            row,
            FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            )
        )
        val n = items!!.size
        val contentW = n * cardW + (n - 1) * gap + 2 * pad
        val maxW = host.screenW - 2 * dp(SceneHome.SHELF_LEFT_DP) + 2 * pad
        panel.addView(
            scroll,
            LinearLayout.LayoutParams(
                Math.min(contentW, maxW),
                ViewGroup.LayoutParams.WRAP_CONTENT
            )
        )
    }

    private fun open(it: WatchCloud.Item) {
        val pkg = if (anchorPkg != null) anchorPkg else cloud.defaultPackage()
        val pm = host.getPackageManager()
        val i = Suggestions.view(cloud.deepLink(it), pkg)
        if (i.resolveActivity(pm) != null && Suggestions.start(host, i)) return
        var launch: Intent? = pm.getLeanbackLaunchIntentForPackage(pkg!!)
        if (launch == null) launch = pm.getLaunchIntentForPackage(pkg)
        if (launch != null) Suggestions.start(host, launch)
    }

    /**
     * Puts the popup where the Keep Watching shelf sits, so it reads as the shelf switching to
     * the app while its tile is focused. The popup's bottom lines up with the bottom of the
     * shelf's cards: cards land exactly on the shelf's row, and anything taller (the sign-in QR,
     * profile buttons) grows upward instead of covering the dock.
     */
    private fun position() {
        val any = View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED)
        panel.measure(any, any)
        val shelfCardsBottom = (
            home.shelfTop() + headerTextH +
                dp(SceneHome.SHELF_HEADER_GAP_DP) + dp(SceneHome.SHELF_CARD_H_DP)
            )
        val contentBottom = panel.getMeasuredHeight() - rowInset // the card row has rowInset below it
        // Placed with layout margins (not translation) so translationY stays free for the
        // show/hide slide animation and can never push the popup to the top of the screen.
        val left = dp(SceneHome.SHELF_LEFT_DP) - rowInset
        val top = shelfCardsBottom - contentBottom
        val raw = panel.getLayoutParams()
        if (raw is FrameLayout.LayoutParams) {
            val lp = raw as FrameLayout.LayoutParams
            if (lp.leftMargin != left || lp.topMargin != top) {
                lp.leftMargin = left
                lp.topMargin = top
                panel.setLayoutParams(lp)
            }
        }
        panel.setTranslationX(0f)
        // Liquid glass samples the wallpaper at its on-screen spot, which may have moved.
        panel.post(Runnable({ this.invalidateGlass() }))
    }

    // ------------------------------------------------------------------ small helpers

    /**
     * Header in the same look as the shelf's "Keep watching" header, followed by the account's
     * profile buttons when the account has more than one profile.
     */
    private fun addHeader(s: String?, indent: Int) {
        val row = LinearLayout(host)
        row.setOrientation(LinearLayout.HORIZONTAL)
        row.setGravity(Gravity.CENTER_VERTICAL)
        row.setClipChildren(false)
        row.setClipToPadding(false)

        val h = label(s, 11.5f, -0x380b0b0a, "semibold")
        h.setShadowLayer(dp(6f).toFloat(), 0f, dp(1f).toFloat(), -0x80000000)
        row.addView(h)
        if (showProfiles()) {
            val blp = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            )
            blp.leftMargin = dp(12f)
            row.addView(profileBarView(), blp)
        } else {
            releaseProfileBar()
        }

        val lp = LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT,
            ViewGroup.LayoutParams.WRAP_CONTENT
        )
        lp.leftMargin = indent
        lp.bottomMargin = if (indent > 0) 0 else dp(SceneHome.SHELF_HEADER_GAP_DP)
        panel.addView(row, lp)

        val any = View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED)
        row.measure(any, any)
        headerTextH = h.getMeasuredHeight() // same text style as the shelf's header
    }

    private fun profileLabel(p: WatchCloud.Profile): String {
        return if (p.name == null || p.name!!.isEmpty()) I18n.s(host, "Profile ", "Profil ") + p.index else p.name!!
    }

    private fun sameProfiles(): Boolean {
        if (profileButtons.size != profiles!!.size) return false
        for (i in profiles!!.indices) {
            val p = profiles!!.get(i)
            val button = profileButtons.get(i) as TextView
            if ((button.getTag() as Int != p.index || !android.text.TextUtils.equals(button.getText(), profileLabel(p))))
                return false
        }
        return true
    }

    /**
     * The profile bar for the current header. Reuses the existing bar when the profiles haven't
     * changed, so new data arriving mid-slide doesn't restart or snap the highlight.
     */
    private fun profileBarView(): View? {
        if (profileBar != null && sameProfiles()) {
            val old = profileBar!!.getParent() as? ViewGroup
            if (old != null) old.removeView(profileBar)
            return profileBar
        }
        if (slider != null) slider!!.stop()
        profileButtons.clear()
        return buildProfileBar()
    }

    /**
     * Segmented glass pill like the app's own profile switcher. One highlight slides behind
     * the names: solid white under the focused name, a soft highlight under the selected profile
     * when focus is elsewhere.
     */
    private fun buildProfileBar(): View {
        val bar = FrameLayout(host)
        bar.setClipChildren(false)
        bar.setClipToPadding(false)
        val pad = dp(3f)
        bar.setPadding(pad, pad, pad, pad)
        val glass = MainActivity.LiquidGlass(
            dp(16f).toFloat(),
            0x6614161C,
            host.glassSource,
            host.screenW,
            host.screenH,
            host.unit
        )
        glass.lens = dp(5f).toFloat()
        glass.rimStrength = 0.45f
        bar.setBackground(glass)

        // Slider and name row share the bar's padding box, so button bounds are slider coordinates.
        slider = Slider(host, dp(14f).toFloat(), profiles!!.size)
        bar.addView(
            slider,
            FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
        )
        val row = LinearLayout(host)
        row.setOrientation(LinearLayout.HORIZONTAL)
        row.setGravity(Gravity.CENTER_VERTICAL)
        bar.addView(
            row,
            FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            )
        )
        // First layout (and any re-layout): place the highlight without animating.
        row.addOnLayoutChangeListener({ v, l, t, r, b, ol, ot, or, ob -> moveHighlight(false) })

        for (i in profiles!!.indices) {
            val p = profiles!!.get(i)
            val b = TextView(host)
            Ui.textSize(b, 12f)
            b.setTypeface(Ui.font(host, "semibold"))
            b.setText(profileLabel(p))
            b.setSingleLine(true)
            b.setEllipsize(android.text.TextUtils.TruncateAt.END)
            b.setMaxWidth(dp(130f))
            b.setPadding(dp(11f), dp(4f), dp(11f), dp(4f))
            b.setTextColor(NAME_DIM)

            b.setId(View.generateViewId())
            b.setTag(p.index)
            b.setFocusable(true)
            b.setClickable(true)
            b.setOnFocusChangeListener({ v, has ->
                // Wait until focus has settled on its new view, then slide there.
                v.post({ moveHighlight(true) })
                if (has) {
                    // Switch to this profile once the highlight has landed (not while passing by).
                    host.handler.removeCallbacks(applyFocusedProfile)
                    host.handler.postDelayed(applyFocusedProfile, PROFILE_APPLY_DELAY_MS)
                } else {
                    overlay.post(Runnable({ this.hideIfFocusLeft() }))
                }
            })
            val index = p.index
            b.setOnClickListener({ v -> selectProfile(index) })

            val lp = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            )
            if (i > 0) lp.leftMargin = dp(2f)
            row.addView(b, lp)
            profileButtons.add(b)
        }
        profileBar = bar
        return bar
    }

    /** Slides the highlight to the focused name, or back to the selected profile when focus left. */
    private fun moveHighlight(animate: Boolean) {
        if (slider == null || profileButtons.isEmpty()) return
        val f = host.getCurrentFocus()
        val focused = profileButtons.contains(f)
        val target = if (focused) f else selectedProfileButton()
        if (target == null || target.getWidth() == 0) return // not laid out yet; layout calls back
        slider!!.moveTo(
            target.getLeft().toFloat(),
            target.getTop().toFloat(),
            target.getRight().toFloat(),
            target.getBottom().toFloat(),
            if (focused) 1f else 0f,
            animate
        )
    }

    /**
     * Name colours follow the highlight as it moves: a name turns dark exactly as much as the
     * white highlight covers it, so text never flips colour before the slider arrives.
     */
    private fun tintProfileNames() {
        val selected = cloud.profile()
        val frame = slider!!.motion.data
        for (i in profileButtons.indices) {
            val name = profileButtons.get(i) as TextView
            val base = if ((name.getTag() as Int) == selected) NAME_SELECTED else NAME_DIM
            val color = blend(frame[ProfileMotion.NAMES + i], base, NAME_ON_WHITE)
            if (name.getCurrentTextColor() != color) name.setTextColor(color)
        }
    }

    /** The highlight pill behind the profile names. */
    private inner class Slider(c: android.content.Context, private val radius: Float, count: Int) : View(c) {
        private val paint: Paint = Paint(Paint.ANTI_ALIAS_FLAG)
        private val box: android.graphics.RectF = android.graphics.RectF()
        val motion: ProfileMotion
        private var anim: android.animation.ValueAnimator? = null

        init {
            motion = ProfileMotion(count)
        }

        fun stop() {
            if (anim != null) anim!!.cancel()
        }

        fun moveTo(l: Float, t: Float, r: Float, b: Float, w: Float, animate: Boolean) {
            if (!motion.target(l, t, r, b, w)) return
            stop()
            if (!animate || motion.data[ProfileMotion.LEFT] < 0) {
                frame(-1f)
                return
            }
            if (anim == null) {
                anim = android.animation.ValueAnimator.ofFloat(0f, 1f)
                anim!!.setDuration(320)
                anim!!.setInterpolator(android.view.animation.LinearInterpolator())
                anim!!.addUpdateListener({ a -> frame(a.getAnimatedFraction()) })
            }
            anim!!.start()
        }

        private fun frame(progress: Float) {
            if (slider != this) return
            for (i in profileButtons.indices) {
                val v = profileButtons.get(i)
                motion.edges(i, v.getLeft(), v.getRight())
            }
            motion.frame(progress)
            invalidate()
            tintProfileNames()
        }

        /**
         * Takes no space of its own: the bar sizes itself to the names, then stretches this view
         * over the same box. (A plain View would grab all the width it is offered.)
         */
        protected override fun onMeasure(widthSpec: Int, heightSpec: Int) {
            setMeasuredDimension(
                if (View.MeasureSpec.getMode(widthSpec) == View.MeasureSpec.EXACTLY) View.MeasureSpec.getSize(widthSpec) else 0,
                if (View.MeasureSpec.getMode(heightSpec) == View.MeasureSpec.EXACTLY) View.MeasureSpec.getSize(heightSpec) else 0
            )
        }

        protected override fun onDraw(c: Canvas) {
            val f = motion.data
            if (f[ProfileMotion.LEFT] < 0) return
            paint.setColor(blend(f[ProfileMotion.WHITE], 0x40FFFFFF, -0xd000001))
            box.set(f[ProfileMotion.LEFT], f[ProfileMotion.TOP], f[ProfileMotion.RIGHT], f[ProfileMotion.BOTTOM])
            c.drawRoundRect(box, radius, radius, paint)
        }
    }

    /** A liquid-glass box matching the watch cards, for the sign-in and status messages. */
    private fun glassBox(): LinearLayout {
        val box = LinearLayout(host)
        box.setOrientation(LinearLayout.VERTICAL)
        box.setPadding(dp(12f), dp(10f), dp(14f), dp(10f))
        val r = dp(15f).toFloat()
        val glass = MainActivity.LiquidGlass(
            r,
            -0x7de9e6de,
            host.glassSource,
            host.screenW,
            host.screenH,
            host.unit
        )
        glass.lens = dp(6f).toFloat()
        glass.rimStrength = 0.42f
        box.setBackground(glass)
        box.setElevation(dp(5f).toFloat())
        return box
    }

    private fun addStatusBox(box: LinearLayout) {
        statusBox = box
        panel.addView(
            box,
            LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            )
        )
    }

    private fun label(s: String?, size: Float, color: Int, weight: String): TextView {
        val t = TextView(host)
        t.setText(s)
        Ui.textSize(t, size)
        t.setTypeface(Ui.font(host, weight))
        t.setTextColor(color)
        t.setMaxWidth(dp(320f))
        return t
    }

    private fun dp(v: Float): Int {
        return host.dp(v)
    }

    companion object {

        private const val MAX_ITEMS: Int = 5
        private val REFRESH_AFTER_MS: Long = 60_000L // don't re-pull on every quick resume

        /** QR size: small enough that the sign-in box stays between the clock and the dock. */
        private const val QR_DP: Float = 96f

        /** Placeholder cards while a row loads; three fill the row like the Keep Watching shelf. */
        private const val GHOST_CARDS: Int = 3

        /** How long focus must rest on a profile before its row loads (about the slide's length). */
        private const val PROFILE_APPLY_DELAY_MS: Long = 350
        private fun find(ps: List<WatchCloud.Profile>?, index: Int): WatchCloud.Profile? {
            for (p in ps!!) if (p.index == index) return p
            return null
        }

        private val NAME_DIM: Int = Ui.SECONDARY
        private val NAME_SELECTED: Int = Ui.FOCUS
        private val NAME_ON_WHITE: Int = Ui.INK
        private val ARGB: android.animation.ArgbEvaluator = android.animation.ArgbEvaluator()

        private fun blend(fraction: Float, from: Int, to: Int): Int {
            if (fraction == 0f) return from
            if (fraction == 1f) return to
            return ARGB.evaluate(fraction, from, to) as Int
        }
    }
}
