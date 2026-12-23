package com.dmamontov.tvoshome

import android.Manifest
import android.app.Activity
import android.app.AlertDialog
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.ConnectivityManager
import android.net.LinkAddress
import android.net.LinkProperties
import android.net.Network
import android.net.NetworkCapabilities
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.os.Handler
import android.os.Looper
import android.text.format.Formatter
import android.view.KeyEvent
import android.view.View
import android.view.WindowManager
import java.io.File
import java.io.IOException
import java.net.Inet4Address

/** The local listener lives only while this page is visible. */
class ReceiveActivity : Activity() {
    private val ui: Handler = Handler(Looper.getMainLooper())
    private lateinit var landing: ReceiveLanding
    private var prompt: AlertDialog? = null
    private var active: Session? = null
    private var visible: Boolean = false
    private var requested: Boolean = false
    private var lastFile: File? = null
    private val timeout: Runnable = Runnable({ this.finish() })

    private fun tr(en: String, tr: String): String {
        return I18n.s(this, en, tr)
    }

    protected override fun onCreate(saved: Bundle?) {
        super.onCreate(saved)
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        getWindow().getDecorView().setSystemUiVisibility(
            (
                View.SYSTEM_UI_FLAG_FULLSCREEN
                    or View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY or View.SYSTEM_UI_FLAG_HIDE_NAVIGATION
                )
        )
        landing = ReceiveLanding(this)
        landing.action.setOnClickListener({ v ->
            if (lastFile != null) setResult(Activity.RESULT_OK, Intent().putExtra("received", lastFile!!.getName()))
            finish()
        })
        setContentView(landing)
        landing.action.requestFocus()
    }

    protected override fun onStart() {
        super.onStart()
        landing.loadLandscape()
        visible = true
        startReceiver()
    }

    private fun startReceiver() {
        if (!visible || active != null || isFinishing()) return
        if ((Build.VERSION.SDK_INT < 30 && (checkSelfPermission(Manifest.permission.WRITE_EXTERNAL_STORAGE) != PackageManager.PERMISSION_GRANTED))) {
            if (requested)
                error(tr("Allow storage access", "Depolama erişimine izin ver"))
            else {
                requested = true
                requestPermissions(arrayOf<String>(Manifest.permission.WRITE_EXTERNAL_STORAGE), 3)
            }
            return
        }
        active = Session(this)
        Thread(active, "files-receiver").start()
    }

    public override fun onRequestPermissionsResult(code: Int, permissions: Array<String>, results: IntArray) {
        super.onRequestPermissionsResult(code, permissions, results)
        if (code == 3) startReceiver()
    }

    private fun renew() {
        ui.removeCallbacks(timeout)
        ui.postDelayed(timeout, 600000)
    }

    private fun stopReceiver() {
        val session = active
        active = null
        if (session != null) session.close()
        ui.removeCallbacksAndMessages(null)
        getWindow().clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        if (prompt != null) prompt!!.dismiss()
        prompt = null
        lastFile = null
        landing.reset()
    }

    protected override fun onStop() {
        visible = false
        stopReceiver()
        landing.releaseLandscape()
        super.onStop()
    }

    public override fun finish() {
        // Stop accepting data when Back or Cancel is pressed, before the exit animation.
        if (active != null) stopReceiver()
        super.finish()
    }

    public override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        MainActivity.navSound(this, event)
        if (event.getKeyCode() == KeyEvent.KEYCODE_DPAD_LEFT || event.getKeyCode() == KeyEvent.KEYCODE_ESCAPE) {
            if (event.getAction() == KeyEvent.ACTION_UP) finish()
            return true
        }
        return super.dispatchKeyEvent(event)
    }

    private fun error(message: String) {
        stopReceiver()
        landing.error(message)
    }

    private fun ready(server: ReceiveServer) {
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        renew()
        landing.ready(server.address, server.pin)
    }

    private fun ask(offer: FileInbox.Offer) {
        renew()
        val size = if (offer.size < 0) "" else "  ·  " + Formatter.formatFileSize(this, offer.size)
        val message = (
            offer.name + size + "\n" + offer.peer.getHostAddress() + "  →  " +
                tr("Downloads", "İndirilenler")
            )
        prompt = TvDialog(this)
            .setTitle(tr("Receive file?", "Dosya alınsın mı?"))
            .setMessage(message)
            .setNegativeButton(tr("Decline", "Reddet"), { d, which -> offer.answer(false) })
            .setPositiveButton(tr("Accept", "Kabul et"), { d, which -> offer.answer(true) })
            .setOnCancelListener({ d -> offer.answer(false) }).create()
        prompt!!.show()
        prompt!!.getButton(AlertDialog.BUTTON_NEGATIVE).requestFocus()
    }

    private fun finished(offer: FileInbox.Offer, saved: File?, result: Int) {
        if (prompt != null) prompt!!.dismiss()
        prompt = null
        renew()
        if (saved != null) lastFile = saved
        landing.finished(if (saved != null) saved.getName() else offer.name, saved != null, result, lastFile != null)
    }

    // The socket threads may still be unwinding after Back, including a disk
    // sync. Only the UI thread reads the owner and drops it before closing.
    private class Session(private var owner: ReceiveActivity?) : Runnable, FileInbox.Events {
        private val app: Context
        private val ui: Handler

        @Volatile private var server: ReceiveServer? = null

        @Volatile private var closed: Boolean = false
        private var current: FileInbox.Offer? = null

        // One active upload. A later offer cannot start sending before its
        // separate confirmation on this same UI queue.
        private val refresh: Runnable = Runnable({ this.showProgress() })
        private var queued: FileInbox.Offer? = null
        private var received: Long = 0
        private var expected: Long = 0

        init {
            app = owner!!.getApplicationContext()
            ui = owner!!.ui
        }

        fun close() {
            owner = null
            current = null
            closed = true
            val running = server
            if (running != null) running.close()
        }

        private fun interface Update {
            fun apply(screen: ReceiveActivity?)
        }

        private fun screen(): ReceiveActivity? {
            return if (owner != null && owner!!.active == this && !owner!!.isFinishing()) owner else null
        }

        private fun display(update: Update) {
            if (closed) return
            ui.post({
                val target = screen()
                if (target != null) update.apply(target)
            })
        }

        public override fun run() {
            try {
                val link = network(app)
                if (closed) return
                if (link == null) {
                    display({ a -> a!!.error(a.tr("Connect the TV to Wi-Fi or Ethernet.", "TV’yi Wi-Fi veya Ethernet’e bağlayın.")) })
                    return
                }
                val dir = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS)
                ReceiveServer(
                    link.getAddress(),
                    link.getPrefixLength(),
                    ReceiveServer.PORT,
                    dir,
                    this,
                    ReceiveServer.Assets({ app.getAssets().open(it) })
                ).use({ receiver ->
                    server = receiver
                    if (closed) return
                    display({ a -> a!!.ready(receiver) })
                    receiver.serve()
                })
            } catch (unavailable: IOException) {
                display({ a ->
                    a!!.error(
                        a.tr(
                            "Cannot receive files. Check storage and the network.",
                            "Dosya alınamıyor. Depolamayı ve ağı kontrol edin."
                        )
                    )
                })
            } catch (unavailable: RuntimeException) {
                display({ a -> a!!.error(a.tr("Cannot receive files. Check storage and the network.", "Dosya alınamıyor. Depolamayı ve ağı kontrol edin.")) })
            } finally
            {
                server = null
            }
        }

        public override fun ask(offer: FileInbox.Offer) {
            display({ a ->
                current = offer
                a!!.ask(offer)
            })
        }

        @Synchronized public override fun progress(offer: FileInbox.Offer, count: Long, total: Long) {
            if (closed) return
            received = count
            expected = total
            if (queued == null) {
                queued = offer
                ui.post(refresh)
            }
        }

        private fun showProgress() {
            val offer: FileInbox.Offer?
            val count: Long
            val total: Long
            synchronized(this) {
                offer = queued
                queued = null
                count = received
                total = expected
            }
            val target = screen()
            if (target == null || offer != current || offer == null) return
            target.renew()
            target.landing!!.transferring(offer.name, count, total)
            target.lastFile = null
        }

        public override fun finished(offer: FileInbox.Offer, saved: File?, result: Int) {
            display({ a ->
                if (current != offer) return@display
                current = null
                a!!.finished(offer, saved, result)
            })
        }
    }

    companion object {

        private fun network(app: Context): LinkAddress? {
            val cm = app.getSystemService<ConnectivityManager>(ConnectivityManager::class.java)
            val current = cm.getActiveNetwork()
            if (current == null) return null
            val caps = cm.getNetworkCapabilities(current)
            val link = cm.getLinkProperties(current)
            if ((
                caps == null || link == null || caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN) ||
                    !((caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) || caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET)))
                )
            )
                return null
            for (addr in link.getLinkAddresses()) {
                if (addr.getAddress() is Inet4Address && addr.getAddress().isSiteLocalAddress()) return addr
            }
            return null
        }
    }
}
