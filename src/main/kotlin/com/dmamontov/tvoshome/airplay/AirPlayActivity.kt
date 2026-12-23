package com.dmamontov.tvoshome

import android.app.Activity
import android.app.AlertDialog
import android.app.ActivityManager
import android.app.Application
import android.graphics.Color
import android.graphics.Point
import android.os.Bundle
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.Process
import android.view.Gravity
import android.view.KeyEvent
import android.view.SurfaceHolder
import android.view.SurfaceView
import android.view.View
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.TextView

/** Private, full-screen input. The system owns no second app icon or standalone receiver task. */
class AirPlayActivity : Activity(), SurfaceHolder.Callback {
    private var session: AirPlaySession? = null
    private lateinit var video: SurfaceView
    private lateinit var landing: ReceiverLanding
    private lateinit var modeOverlay: TextView
    private var mode = AirPlayInput.AUTO
    private var frameW = 0
    private var frameH = 0
    private var displayKind = 0
    private var framing = 0
    private var filled = false
    private val hideMode = Runnable { modeOverlay.visibility = View.GONE }
    private var name: String? = AirPlaySession.NAME
    private var ru: Boolean = false
    private var active: Boolean = false
    private var available: Boolean = false
    private var retry: Boolean = false
    private var pairing: Boolean = false
    private var forgetDialog: AlertDialog? = null
    private val timeout: Runnable = Runnable { if (!available && !active) failed() }
    private val hideCode: Runnable = Runnable {
        if (pairing) {
            endPairing()
            disconnected()
        }
    }

    protected override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        lifetime.opened()
        ru = I18n.LANG_RU == I18n.getLang(this)
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        getWindow().getDecorView().setSystemUiVisibility(
            (
                View.SYSTEM_UI_FLAG_FULLSCREEN
                    or View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY or View.SYSTEM_UI_FLAG_HIDE_NAVIGATION
                )
        )
        val root = FrameLayout(this)
        root.setBackgroundColor(Color.BLACK)
        video = SurfaceView(this)
        video.setSecure(true)
        video.setVisibility(View.GONE)
        video.getHolder().addCallback(this)
        root.addView(video, FrameLayout.LayoutParams(-1, -1, Gravity.CENTER))
        landing = ReceiverLanding(this, "airplay", "AirPlay")
        root.addView(landing, FrameLayout.LayoutParams(-1, -1))
        mode = AirPlayMode.read(this)
        modeOverlay = landing.label("semibold", 15f, Color.WHITE)
        modeOverlay.gravity = Gravity.CENTER
        val inset = landing.px(20f)
        modeOverlay.setPadding(inset, 0, inset, 0)
        modeOverlay.background = Ui.surface(landing.px(22f).toFloat(), Ui.unit(this),
            0xe62c3543.toInt(), 0xe6141a23.toInt())
        modeOverlay.visibility = View.GONE
        root.addView(modeOverlay, FrameLayout.LayoutParams(-2, landing.px(44f),
            Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL).apply { bottomMargin = landing.px(40f) })
        landing.action.setOnClickListener({ v ->
            if (retry)
                start()
            else
                finish()
        })
        landing.action.setOnLongClickListener {
            if (canForget()) confirmForget()
            true
        }
        setContentView(root)
        landing.action.requestFocus()
        start()
    }

    private fun text(en: String, russian: String): String {
        return if (ru) russian else en
    }

    private fun showMode(message:String = "‹   " + AirPlayMode.label(this, mode) +
        text("   ›     ↑  Framing","   ›     ↑  Масштаб")) {
        modeOverlay.text = message
        modeOverlay.visibility = View.VISIBLE
        modeOverlay.removeCallbacks(hideMode)
        modeOverlay.postDelayed(hideMode, 2400)
    }

    private fun canForget() = !active && !pairing && !retry && available &&
        !isFinishing && !isDestroyed && landing.visibility == View.VISIBLE &&
        AirPlaySession.pairedClients(this).exists()

    private fun confirmForget() {
        if (forgetDialog != null) return
        val dialog = TvDialog(this)
            .setTitle(text("Forget all AirPlay devices?", "Забыть все устройства AirPlay?"))
            .setMessage(text("Next time you connect, enter the code from the TV again on each device.",
                "При следующем подключении на каждом устройстве нужно будет заново ввести код с телевизора."))
            .setNegativeButton(text("Cancel", "Отмена"), null)
            .setPositiveButton(text("Forget all", "Забыть все")) { _, _ ->
                if (canForget()) {
                    available = false
                    session?.close()
                    session = null
                    waiting()
                    AirPlaySession.forgetClients(applicationContext) { ok ->
                        if (!isFinishing && !isDestroyed && session == null) {
                            if (!ok) android.widget.Toast.makeText(this,
                                text("Could not forget devices", "Не удалось забыть устройства"),
                                android.widget.Toast.LENGTH_LONG).show()
                            start()
                        }
                    }
                }
            }
            .create()
        forgetDialog = dialog
        dialog.setOnDismissListener { forgetDialog = null }
        dialog.show()
        dialog.getButton(AlertDialog.BUTTON_NEGATIVE).apply {
            isFocusableInTouchMode = true
            requestFocus()
        }
    }

    private fun waiting() {
        if (active || pairing || retry) return
        landing.title.setLetterSpacing(-0.02f)
        landing.title.setText(name)
        landing.hint.setText(
            if (AirPlaySession.pairedClients(this).exists()) text(
                "Select this TV in Screen Mirroring.\nHold OK on Close to forget paired devices.",
                "Выберите этот ТВ в «Повторе экрана».\nУдерживайте ОК на «Закрыть», чтобы забыть устройства."
            ) else text(
                "Open Screen Mirroring on your Mac or iPhone\nand select this TV.",
                "На Mac или iPhone откройте «Повтор экрана»\nи выберите этот телевизор."
            )
        )
        landing.action.setText(text("Close", "Закрыть"))
        if (available)
            landing.badge(text("Ready to connect", "Готов к подключению"), ReceiverLanding.READY)
        else
            landing.badge(text("Starting…", "Запуск…"), ReceiverLanding.STARTING)
    }

    private fun start() {
        session?.close()
        available = false
        retry = available
        waiting()
        session = AirPlaySession(this)
        session!!.videoMode(mode)
        landing.removeCallbacks(timeout)
        landing.postDelayed(timeout, 15000)
        session!!.open()
    }

    internal fun restartIdleMirror(owner: AirPlaySession) {
        if (session !== owner || active || pairing || retry || isFinishing() || isDestroyed()) return
        android.util.Log.i("HomeAirPlay", "Restarting idle receiver after mirror stopped")
        start()
    }

    fun ready(advertised: String?) {
        available = true
        landing.removeCallbacks(timeout)
        if (advertised != null && !advertised.isEmpty()) name = advertised
        waiting()
    }

    fun failed() {
        if (active || isFinishing()) return
        endPairing()
        getWindow().clearFlags(SECURE)
        landing.removeCallbacks(timeout)
        session?.close()
        session = null
        retry = true
        landing.unavailable()
        landing.title.setText("AirPlay")
        landing.hint.setText(
            text(
                "Check the network and close other AirPlay receivers,\nthen try again.",
                "Проверьте сеть и закройте другие приёмники AirPlay.\nЗатем попробуйте ещё раз."
            )
        )
        landing.action.setText(text("Try again", "Повторить"))
    }

    fun pair(code: String?) {
        if (code == null || code.isEmpty() || active) return
        forgetDialog?.dismiss()
        landing.removeCallbacks(timeout)
        landing.removeCallbacks(hideCode)
        getWindow().addFlags(SECURE)
        pairing = true
        landing.setVisibility(View.VISIBLE)
        landing.badge(text("AirPlay code", "Код AirPlay"), ReceiverLanding.BUSY)
        landing.title.setLetterSpacing(ReceiverLanding.CODE_SPACING)
        landing.title.setText(code)
        landing.hint.setText(text("Enter this AirPlay code on your Mac or iPhone.", "Введите этот код AirPlay на Mac или iPhone."))
        landing.action.setText(text("Cancel", "Отменить"))
        landing.postDelayed(hideCode, 90000)
        android.util.Log.i("HomeAirPlay", "Pairing screen shown")
    }

    private fun endPairing() {
        if (!pairing) return
        landing.removeCallbacks(hideCode)
        pairing = false
        landing.title.setLetterSpacing(-0.02f)
        landing.title.setText(name)
    }

    fun prepareVideo() {
        video.setVisibility(View.VISIBLE)
    }

    fun videoSize(width: Int, height: Int, kind:Int) {
        if (pairing) audioReady(true)
        getWindow().addFlags(SECURE)
        frameW = width
        frameH = height
        displayKind = kind
        resize()
        video.setVisibility(View.VISIBLE)
    }

    private fun resize() {
        if (frameW <= 0 || frameH <= 0) return
        val screen = Ui.screen(this)
        val fill = NativeCore.READY && NativeCore.mirrorFill(frameW,frameH,screen.x,screen.y,displayKind,framing)
        val zoom = if (fill) 1 else 0
        val planar = session?.framing(zoom) == true
        filled = fill && planar
        val size = TvGrid.scaledSize(frameW, frameH, screen.x, screen.y, false)
        val lp = video.getLayoutParams() as FrameLayout.LayoutParams
        val w = if (planar) screen.x else (size.ushr(32)).toInt()
        val h = if (planar) screen.y else size.toInt()
        if (lp.width != w || lp.height != h) {
            lp.width = w
            lp.height = h
            video.setLayoutParams(lp)
        }
        android.util.Log.i("HomeAirPlay","Display ${w}x$h zoom=$zoom colour=vivid planar=$planar")
    }

    fun audioReady(screen: Boolean) {
        forgetDialog?.dismiss()
        endPairing()
        landing.title.setLetterSpacing(-0.02f)
        landing.title.setText(name)
        if (screen) {
            landing.badge(text("Connecting…", "Подключение…"), ReceiverLanding.BUSY)
            landing.hint.setText(text("Waiting for the display…", "Ожидание изображения…"))
        } else {
            active = true
            landing.badge(text("Connected", "Подключено"), ReceiverLanding.READY)
            landing.hint.setText(text("Playing audio via AirPlay", "Воспроизведение звука через AirPlay"))
        }
        landing.action.setText(text("Disconnect", "Отключить"))
    }

    fun playing() {
        resize()
        forgetDialog?.dismiss()
        getWindow().addFlags(SECURE)
        video.setVisibility(View.VISIBLE)
        active = true
        endPairing()
        landing.title.setText("")
        landing.setVisibility(View.GONE)
        landing.releaseLandscape()
        android.util.Log.i("HomeAirPlay", "First video frame ready")
    }

    fun disconnected() {
        // Pairing spans several short-lived connections. Keep the PIN until the stream
        // starts, a replacement code arrives, the user closes the input or the timer fires.
        if (pairing) return
        modeOverlay.removeCallbacks(hideMode)
        modeOverlay.visibility = View.GONE
        active = false
        framing = 0
        frameW = 0
        frameH = 0
        video.setVisibility(View.GONE)
        android.util.Log.i("HomeAirPlay", "Mirror surface hidden")
        waiting()
        landing.loadLandscape()
        landing.setVisibility(View.VISIBLE)
        landing.action.requestFocus()
        getWindow().clearFlags(SECURE)
    }

    public override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        // Some TV remotes report a repeat flagged LONG_PRESS before the
        // framework's View long-click timer fires.
        if (event.action == KeyEvent.ACTION_DOWN && event.isLongPress &&
            (event.keyCode == KeyEvent.KEYCODE_DPAD_CENTER || event.keyCode == KeyEvent.KEYCODE_ENTER) &&
            landing.action.isFocused && canForget()) {
            landing.action.cancelLongPress()
            landing.action.isPressed = false
            confirmForget()
            return true
        }
        if (event.getKeyCode() == KeyEvent.KEYCODE_BACK) {
            if (event.getAction() == KeyEvent.ACTION_UP && !event.isCanceled()) finish()
            return true
        }
        val showingVideo = active && landing.visibility == View.GONE
        if (!pairing && !retry && showingVideo && event.keyCode == KeyEvent.KEYCODE_DPAD_UP) {
            if (event.action == KeyEvent.ACTION_DOWN && event.repeatCount == 0) {
                val screen = Ui.screen(this)
                if (NativeCore.READY && NativeCore.mirrorFill(frameW,frameH,screen.x,screen.y,displayKind,1)) {
                    framing = if (filled) -1 else 1
                    resize()
                }
                showMode(if (filled) text("↑  Fill height", "↑  По высоте")
                    else text("↑  Entire frame", "↑  Кадр целиком"))
            }
            return true
        }
        if (NativeCore.READY && !pairing && !retry && showingVideo) {
            val step = when (event.keyCode) {
                KeyEvent.KEYCODE_DPAD_LEFT -> -1
                KeyEvent.KEYCODE_DPAD_RIGHT -> 1
                KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER -> 0
                else -> return super.dispatchKeyEvent(event)
            }
            if (event.action == KeyEvent.ACTION_DOWN && event.repeatCount == 0) {
                if (step != 0) {
                    mode = (mode + step + 3) % 3
                    session?.videoMode(mode)
                    if (!AirPlayMode.save(this, mode)) android.widget.Toast.makeText(this,
                        text("Could not save video mode", "Не удалось сохранить режим видео"),
                        android.widget.Toast.LENGTH_SHORT).show()
                }
                showMode()
            }
            return true
        }
        return super.dispatchKeyEvent(event)
    }

    public override fun surfaceCreated(holder: SurfaceHolder) {
        session?.attach(holder.getSurface())
    }
    public override fun surfaceChanged(holder: SurfaceHolder, format: Int, w: Int, h: Int) {
        session?.resized(holder.surface)
    }
    public override fun surfaceDestroyed(holder: SurfaceHolder) {
        session?.detach(holder.getSurface())
    }

    protected override fun onStop() {
        forgetDialog?.dismiss()
        modeOverlay.removeCallbacks(hideMode)
        landing.removeCallbacks(timeout)
        endPairing()
        landing.title.setText("")
        landing.releaseLandscape()
        session?.close()
        session = null
        if (!isFinishing()) finish()
        super.onStop()
    }

    protected override fun onDestroy() {
        // An Activity finished during creation can skip onStop.
        session?.close()
        session = null
        val ticket = lifetime.destroyed(isFinishing && !isChangingConfigurations)
        super.onDestroy()
        if (ticket != null) retire(application, ticket)
    }

    companion object {
        private val SECURE: Int = WindowManager.LayoutParams.FLAG_SECURE
        private val lifetime = AirPlayLifetime()

        private fun retire(app: Application, ticket: Any) {
            val main = Handler(Looper.getMainLooper())
            AirPlaySession.afterShutdown {
                main.postDelayed({
                    // Never exit Home. On older releases missing process information
                    // simply leaves reclamation to Android.
                    val name = if (Build.VERSION.SDK_INT >= 28) Application.getProcessName()
                    else app.getSystemService(ActivityManager::class.java).runningAppProcesses
                        ?.firstOrNull { it.pid == Process.myPid() }?.processName
                    if (lifetime.claim(ticket, app.packageName, name)) {
                        kotlin.system.exitProcess(0)
                    }
                }, AirPlayLifetime.IDLE_MS)
            }
        }
    }
}
