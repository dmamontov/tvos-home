package com.dmamontov.tvoshome

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.graphics.*
import android.graphics.drawable.BitmapDrawable
import android.os.Build

/** Removable shortcuts are a projection after the saved apps, never part of their order. */
internal class UsbTiles(private val host: MainActivity) : BroadcastReceiver() {
    private var epoch = 0
    private var listening = false
    private var pending: List<TvStorage.Place>? = null
    var entries: List<MainActivity.AppEntry> = emptyList()
        private set

    fun start() {
        if (listening) return
        val media = IntentFilter().apply {
            addDataScheme("file")
            addAction(Intent.ACTION_MEDIA_MOUNTED)
            addAction(Intent.ACTION_MEDIA_EJECT)
            addAction(Intent.ACTION_MEDIA_UNMOUNTED)
            addAction(Intent.ACTION_MEDIA_REMOVED)
            addAction(Intent.ACTION_MEDIA_BAD_REMOVAL)
        }
        if (Build.VERSION.SDK_INT >= 33) host.registerReceiver(this, media, Context.RECEIVER_NOT_EXPORTED)
        else host.registerReceiver(this, media)
        listening = true
        scan.run()
    }

    fun stop() {
        ++epoch
        if (listening) host.unregisterReceiver(this)
        listening = false
        host.handler.removeCallbacks(scan)
        host.handler.removeCallbacks(apply)
        pending = null
    }

    override fun onReceive(context: Context, intent: Intent) {
        if (!listening) return
        ++epoch
        pending = null
        host.handler.removeCallbacks(scan)
        host.handler.postDelayed(scan, 220L)
    }

    private val scan = Runnable {
        val id = ++epoch
        if (!listening || host.io.isShutdown) return@Runnable
        host.io.execute {
            val volumes = try { TvStorage.mounted(host.applicationContext, shortcuts = true).sortedBy { it.root.path } }
                catch (_: RuntimeException) { return@execute }
            host.handler.post {
                if (id == epoch && listening && !unchanged(volumes)) {
                    pending = volumes
                    apply.run()
                }
            }
        }
    }

    private fun unchanged(volumes: List<TvStorage.Place>): Boolean =
        entries.size == volumes.size && entries.indices.all { i ->
            entries[i].usbRoot == volumes[i].root && entries[i].label == volumes[i].name
        }

    fun afterInteraction() {
        if (pending == null) return
        host.handler.removeCallbacks(apply)
        host.handler.post(apply)
    }

    private val apply = Runnable {
        val volumes = pending ?: return@Runnable
        val scene = host.sceneHome.takeIf { host.activeLook == Scenes.LOOK_SCENES }
        if (!host.resumed || host.menuLayer != null || host.pickerLayer != null || host.search != null ||
            host.moveIndex >= 0 || (scene?.moveDockIdx ?: -1) >= 0 || host.currentFocus?.isPressed == true) return@Runnable
        pending = null
        val old = host.currentFocus as? MainActivity.AppTile
        val focusKey = old?.entry?.key
        val oldIndex = scene?.focusedDockIdx ?: host.focusedIndex
        val art = if (volumes.isEmpty()) null else banner()
        entries = volumes.map { drive ->
            MainActivity.AppEntry().apply {
                usbRoot = drive.root
                key = "usb:" + drive.root.path
                label = drive.name
                defaultLabel = label
                generated = true
                system = true
                color = 0xff186ca2.toInt()
                banner = BitmapDrawable(host.resources, art!!)
                launch = FilesActivity.usbIntent(host, drive.root.path)
            }
        }
        if (scene != null) scene.rebuildDock() else if (!host.folderMode) host.buildGrid()
        if (old != null && !old.isAttachedToWindow) {
            val list = scene?.dockEntries ?: host.shown
            val index = list.indexOfFirst { it.key == focusKey }
            val next = if (index >= 0) index else minOf(oldIndex, list.lastIndex)
            if (next >= 0) {
                if (scene != null) scene.focusDock(next) else host.focusIndex(next)
            }
        }
    }

    private fun banner(): Bitmap {
        val image = Bitmap.createBitmap(360, 216, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(image)
        val paint = Paint(Paint.DITHER_FLAG or Paint.ANTI_ALIAS_FLAG)
        paint.shader = LinearGradient(60f, 0f, 257f, 216f, intArrayOf(0xff63dcdf.toInt(),
            0xff228ec1.toInt(), 0xff164882.toInt()), null, Shader.TileMode.CLAMP)
        canvas.drawPaint(paint)
        Glyphs.get("usb", 124, Color.WHITE)?.let { canvas.drawBitmap(it, 118f, 46f, null) }
        return image
    }
}
