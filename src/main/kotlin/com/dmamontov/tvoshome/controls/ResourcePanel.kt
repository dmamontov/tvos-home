package com.dmamontov.tvoshome

import android.app.ActivityManager
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.net.TrafficStats
import android.os.Debug
import android.os.Environment
import android.os.Handler
import android.os.Looper
import android.os.StatFs
import android.text.TextPaint
import android.text.TextUtils
import android.text.format.Formatter
import android.view.View
import android.widget.FrameLayout

/** One reader per open panel. A single background job produces a complete frame. */
internal class ResourceReader(private val app: Context) {
    private val state = LongArray(14)
    private val memory = ActivityManager.MemoryInfo()
    private val am = app.getSystemService(ActivityManager::class.java)
    private val names = arrayOfNulls<String>(3)
    private val percent = IntArray(3)
    private var buffer: ByteArray? = null
    private var canDump = LocalAdb.hasDumpPermission(app)
    private var system = -1
    private var counter = 0
    private var pss = -1L
    private var processes = emptyList<Pair<String, String>>()

    class Frame(val cpu: Int, val local: Boolean, val temp: Int, val ram: Int, val disk: Int,
                val ramText: String, val diskText: String, val privateSize: String, val network: String,
                val tasks: List<Pair<String, String>>, val uptime: String)

    companion object {
        @JvmStatic external fun sample(state: LongArray, rx: Long, tx: Long, available: Long,
            ram: Long, freeDisk: Long, disk: Long)
        @JvmStatic external fun tasks(dump: ByteArray, size: Int, names: Array<String?>, percent: IntArray): Int
    }

    private fun size(bytes: Long) = if (bytes < 0) "—" else Formatter.formatShortFileSize(app, bytes)
    private fun used(free: Long, total: Long) =
        if (total > 0 && free in 0..total) size(total - free) + " / " + size(total) else "—"

    private fun refreshTasks() {
        system = -1
        if (canDump) {
            // One fixed, read-only service. No shell, elevated permissions or ADB connection.
            try {
                val data = buffer ?: ByteArray(65536).also { buffer = it }
                val p = ProcessBuilder("/system/bin/dumpsys", "-t", "1", "cpuinfo").redirectErrorStream(true).start()
                try {
                    val length = p.inputStream.use { stream ->
                        var offset = 0
                        while (offset < data.size && !Thread.currentThread().isInterrupted) {
                            val n = stream.read(data, offset, data.size - offset)
                            if (n <= 0) break
                            offset += n
                        }
                        offset
                    }
                    system = tasks(data, length, names, percent)
                    if (system >= 0) {
                        processes = names.indices.mapNotNull { i ->
                            names[i]?.let { it to (percent[i].toString() + "%") }
                        }
                        if (processes.isNotEmpty()) return
                    } else canDump = false
                } finally {
                    p.destroy()
                }
            } catch (_: Exception) {
                canDump = false
            }
        }
        processes = try {
            am?.runningAppProcesses.orEmpty().take(3).map {
                (if (it.processName == app.packageName) "tvOS Home" else it.processName) to "PID ${it.pid}"
            }
        } catch (_: RuntimeException) { emptyList() }
    }

    fun read(): Frame {
        val disk = try { StatFs(Environment.getDataDirectory().path) } catch (_: RuntimeException) { null }
        val total = disk?.totalBytes ?: 0L
        val free = disk?.availableBytes ?: 0L
        try { am?.getMemoryInfo(memory) } catch (_: RuntimeException) { memory.totalMem = 0 }
        sample(state, TrafficStats.getTotalRxBytes(), TrafficStats.getTotalTxBytes(),
            memory.availMem, memory.totalMem, free, total)
        if (counter++ % 3 == 0) {
            pss = try { Debug.getPss() * 1024L } catch (_: RuntimeException) { -1 }
            refreshTasks()
        }
        val global = if (state[6] >= 0) state[6].toInt() else system
        val suffix = I18n.s(app, "/s", "/sn")
        fun rate(n: Long) = if (n < 0) "—" else size(n) + suffix
        return Frame(if (global >= 0) global else state[7].toInt(), global < 0, state[10].toInt(),
            state[11].toInt(), state[12].toInt(), used(memory.availMem, memory.totalMem), used(free, total),
            size(pss), "↓ " + rate(state[8]) + "     ↑ " + rate(state[9]), processes,
            android.text.format.DateUtils.formatElapsedTime(android.os.SystemClock.elapsedRealtime()/1000))
    }
}

/** The glass stays still. Only the lightweight plot and labels are redrawn. */
internal class ResourcePanel(c: Context, glass: MainActivity.LiquidGlass.Backdrop) : View(c) {
    private val u = Ui.unit(c)
    private fun dp(n: Int) = Math.round(n * u)
    private fun tr(en: String, tr: String) = I18n.s(context, en, tr)
    private val heading = tr("Resource monitor", "Kaynak izleyici")
    val panel = ControlPanelOverlay.pickerShell(c, u, heading, dp(TvGrid.PANEL_HEADER + 310))
    private val main = Handler(Looper.getMainLooper())
    private val worker = ThumbnailJobs.serial()
    private val reader = ResourceReader(c.applicationContext)
    private var frame: ResourceReader.Frame? = null
    private val trace = FloatArray(39)
    private var length = 0
    private val line = Path()
    private val pen = TextPaint(Paint.ANTI_ALIAS_FLAG)
    private val medium = Ui.font(c, "medium")
    private val bold = Ui.font(c, "semibold")
    private val dim = 0xBFFFFFFF.toInt()
    private val mint = 0xFF65E6CA.toInt()
    private val blue = 0xFF83C6FF.toInt()
    private val gold = 0xFFFFCB77.toInt()
    private val appCpu = tr("tvOS Home CPU", "tvOS Home CPU")
    private val memory = tr("RAM used", "Kullanılan RAM")
    private val disk = tr("Storage used", "Kullanılan alan")
    private val own = tr("tvOS Home · PSS", "tvOS Home · PSS")
    private val active = tr("Active processes", "Etkin işlemler")
    private val uptime = tr("TV uptime", "TV çalışma süresi")
    private val waiting = tr("Loading…", "Yükleniyor…")
    private val tick = Runnable {
        if (!worker.isShutdown) worker.execute {
            val sample = try { reader.read() } catch (_: RuntimeException) { null }
            main.post { if (!worker.isShutdown) publish(sample) }
        }
    }

    init {
        val screen = Ui.screen(c)
        isFocusable = true
        isClickable = true
        contentDescription = heading
        val surface = MainActivity.LiquidGlass(25f*u, 0x32FFFFFF, glass, screen.x, screen.y, u).panelMaterial()
        surface.rimStrength = .60f
        surface.lens = 3f*u
        background = surface
        panel.addCell(this, FrameLayout.LayoutParams(dp(TvGrid.PANEL_WIDTH), dp(310)).apply {
            topMargin = dp(TvGrid.PANEL_HEADER)
        })
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        main.post(tick)
    }

    fun close() {
        main.removeCallbacks(tick)
        worker.shutdownNow()
    }

    override fun onDetachedFromWindow() {
        close()
        super.onDetachedFromWindow()
    }

    private fun publish(next: ResourceReader.Frame?) {
        if (next != null) {
            if (frame?.local != next.local) length = 0
            frame = next
            if (next.cpu >= 0) {
                if (length == trace.size) {
                    System.arraycopy(trace, 1, trace, 0, length - 1)
                    length--
                }
                trace[length++] = next.cpu.toFloat()
            }
        }
        invalidate()
        main.postDelayed(tick, 1500)
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        canvas.save()
        canvas.scale(u, u)
        fun text(s: String, x: Float, y: Float, size: Float, color: Int, right: Boolean = false, max: Float = 188f) {
            pen.style = Paint.Style.FILL
            pen.textAlign = if (right) Paint.Align.RIGHT else Paint.Align.LEFT
            pen.color = color
            pen.textSize = size
            pen.typeface = if (size >= 12f) bold else medium
            val label = if (pen.measureText(s) > max) TextUtils.ellipsize(s, pen, max, TextUtils.TruncateAt.MIDDLE).toString() else s
            canvas.drawText(label, x, y, pen)
        }
        fun bar(label: String, description: String, y: Float, fraction: Int, tint: Int) {
            text(label, 15f, y, 10.5f, Color.WHITE, max = 82f)
            text(description, 201f, y, 10f, dim, true, 102f)
            pen.color = 0x30FFFFFF
            canvas.drawRoundRect(15f, y+7, 201f, y+12, 2.5f, 2.5f, pen)
            if (fraction > 0) {
                pen.color = tint
                canvas.drawRoundRect(15f, y+7, 15f+fraction*1.86f, y+12, 2.5f, 2.5f, pen)
            }
        }
        text(heading, 15f, 24f, 14f, Color.WHITE)
        val f = frame
        if (f == null) {
            text(waiting, 15f, 52f, 12f, dim)
        } else {
            text(if (f.local) appCpu else "CPU", 15f, 47f, 11f, dim, max = 106f)
            val temp = if (f.temp > 0) "   ${f.temp}°" else ""
            text((if (f.cpu >= 0) "${f.cpu}%" else "—") + temp, 201f, 47f, 13f, mint, true, 78f)
            pen.color = 0x24FFFFFF
            pen.strokeWidth = .6f
            for (y in 56..86 step 15) canvas.drawLine(15f, y.toFloat(), 201f, y.toFloat(), pen)
            pen.color = mint
            pen.strokeWidth = 2f
            pen.style = Paint.Style.STROKE
            pen.strokeJoin = Paint.Join.ROUND
            pen.strokeCap = Paint.Cap.ROUND
            line.rewind()
            for (i in 0 until length) {
                val x = 201f - (length-i-1)*186f/(trace.size-1)
                val y = 86f - trace[i]*.30f
                if (i == 0) line.moveTo(x,y) else line.lineTo(x,y)
                if (i == length-1) canvas.drawCircle(x,y,1f,pen)
            }
            canvas.drawPath(line, pen)
            bar(memory, f.ramText, 106f, f.ram, blue)
            bar(disk, f.diskText, 139f, f.disk, gold)
            text(own, 15f, 174f, 11f, dim)
            text(f.privateSize, 201f, 174f, 11f, Color.WHITE, true)
            text(f.network, 15f, 195f, 11f, mint)
            pen.color = 0x36FFFFFF
            canvas.drawLine(15f, 207f, 201f, 207f, pen)
            text(active, 15f, 227f, 12f, Color.WHITE)
            if (f.tasks.isEmpty()) text("—", 15f, 250f, 11f, dim)
            f.tasks.forEachIndexed { index, task ->
                text(task.first, 15f, 249f+index*20, 10.5f, dim, max = 128f)
                text(task.second, 201f, 249f+index*20, 10.5f, Color.WHITE, true, 54f)
            }
            if (f.tasks.size < 3) {
                text(uptime, 15f, 289f, 10.5f, dim, max = 110f)
                text(f.uptime, 201f, 289f, 10.5f, Color.WHITE, true, 72f)
            }
        }
        canvas.restore()
    }
}
