package com.dmamontov.tvoshome

import android.content.Context
import android.content.pm.PackageManager
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ColorFilter
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.drawable.Drawable
import android.text.format.Formatter
import android.widget.ImageView
import android.widget.TextView
import java.io.File

/** Shares the file manager's list, typography, remote focus and navigation. */
internal class StorageInspector(private val c: Context, val place: TvStorage.Place, val cleanup: Boolean) {
    private fun tr(en: String, tr: String) = I18n.s(c, en, tr)
    private fun size(n: Long) = Formatter.formatShortFileSize(c, n)
    val key = if (cleanup) "cleanup" else "analysis"
    val heading = if (cleanup) tr("Junk scan", "Gereksiz dosyaları bul") else tr("Storage analysis", "Depolama analizi")
    private val groups = arrayOf(
        tr("Video files", "Videolar"), tr("Pictures", "Resimler"), tr("Audio files", "Ses dosyaları"),
        tr("Installers", "Yükleyiciler"), tr("Archives", "Arşivler"), tr("Other files", "Diğer dosyalar"),
        tr("Largest folders", "En büyük klasörler"), tr("Largest files", "En büyük dosyalar"),
        tr("Installers · 30+ days", "Yükleyiciler · 30+ gün"), tr("Temporary files · 7+ days", "Geçici dosyalar · 7+ gün"),
        tr("Logs · 7+ days", "Günlükler · 7+ gün"), tr("Unrecognized app folders", "Bilinmeyen uygulama klasörleri"),
        tr("Identical files", "Aynı dosyalar"), tr("Installed apps · APK", "Yüklü uygulamalar · APK"),
        tr("App caches", "Uygulama önbellekleri"), tr("Speech engine data", "Konuşma motoru verileri"),
        tr("Disabled app updates", "Devre dışı uygulama güncellemeleri")
    )
    val report = StorageReport(place.root, cleanup)
    val appReview = if (cleanup && place.glyph == "memory") CleanupApps(c, report) else null
    private var applications = emptyList<InstalledApps.App>()
    private val ring = StorageRing(c)
    var group = -1
    var focus = 0
    var overviewFocus = 0
    var returnFolder: File? = null
    var dirty = false
    val title get() = if (group < 0) heading else groups[group]

    fun load() {
        val installed = if (!cleanup) null else try {
            c.packageManager.getInstalledApplications(PackageManager.MATCH_DISABLED_COMPONENTS or
                PackageManager.MATCH_UNINSTALLED_PACKAGES).mapTo(HashSet()) { it.packageName }
                .takeIf { "android" in it && c.packageName in it }
        } catch (_: RuntimeException) { null }
        report.read(installed)
        appReview?.load()
        // Only APKs on the data partition consume this volume. Firmware APKs
        // live on a separate partition and downloaded installers are files.
        val apps = ArrayList<InstalledApps.App>()
        if (!cleanup && place.glyph == "memory") {
            try {
                for (info in c.packageManager.getInstalledPackages(PackageManager.MATCH_DISABLED_COMPONENTS)) {
                    if (Thread.currentThread().isInterrupted) throw InterruptedException()
                    if (info.applicationInfo?.sourceDir?.startsWith("/data/app/") != true) continue
                    val app = InstalledApps.App(c, info)
                    if (app.apkBytes > 0) apps.add(app)
                }
            } catch (_: RuntimeException) {
                apps.clear()
            }
        }
        val sizes = LongArray(apps.size) { apps[it].apkBytes }
        applications = RecentOrder.byUsage(sizes).map { apps[it] }
        report.complete(sizes)
    }

    fun rows(): List<FilesActivity.Item> {
        if (group >= StorageReport.APP_CACHE) {
            val entries = appReview?.entries(group).orEmpty()
            if (entries.isNotEmpty()) return entries.map { FilesActivity.Item(it.app, size(it.size)) }
            group = -1
            focus = overviewFocus
        }
        if (group == StorageReport.APPS && applications.isNotEmpty())
            return applications.map { FilesActivity.Item(it, size(it.apkBytes)) }
        if (group >= 0 && report.rows[group].isEmpty()) group = -1
        if (group >= 0) return report.rows[group].map { hit ->
            val file = File(place.root, hit.relative)
            FilesActivity.Item(file, null, file.name, size(hit.size), "hit", true)
        }
        val result = ArrayList<FilesActivity.Item>()
        fun add(i: Int) {
            if (report.count(i) == 0L) return
            val summary = if (i == StorageReport.LARGEST || i == StorageReport.FOLDERS)
                report.count(i).toString() else size(report.bytes(i))
            result.add(FilesActivity.Item(null, null, groups[i], summary, "group$i", true))
        }
        if (cleanup) {
            for (i in StorageReport.OLD_APK..StorageReport.COPIES) add(i)
            if (appReview != null) for (i in StorageReport.APP_CACHE until StorageReport.GROUPS) {
                if (report.count(i) > 0) add(i)
                else {
                    val status = if (appReview.partial && i != StorageReport.UPDATES) "—" else tr("None", "Yok")
                    result.add(FilesActivity.Item(null, null, groups[i], status, "group$i", false))
                }
            }
        } else {
            add(StorageReport.FOLDERS)
            add(StorageReport.LARGEST)
            add(StorageReport.APPS)
            for (i in 0 until StorageReport.FOLDERS) add(i)
        }
        result.add(FilesActivity.Item(null, null, tr("Scan again", "Yeniden tara"), "", "rescan", false))
        return result
    }

    fun partialNote(): String = when {
        report.partial && report.limited -> tr("Partial scan · duplicate check limited", "Kısmi tarama · kopya kontrolü sınırlı")
        report.partial -> tr("Some folders were unavailable", "Bazı klasörler okunamadı")
        report.limited -> tr("Duplicate check limited", "Kopya kontrolü sınırlı")
        appReview?.partial == true -> tr("App sizes incomplete", "Uygulama boyutları eksik")
        else -> ""
    }

    fun appNote(k: Int) = when {
        appReview?.partial == true && k != StorageReport.UPDATES && report.count(k) == 0L ->
            tr("App sizes require usage access on Android 8 or newer.", "Android 8 ve üzeri için kullanım erişimi gerekir.")
        k == StorageReport.APP_CACHE -> tr("Caches from 1 MiB · Select an app", "1 MiB ve üzeri · Uygulama seçin")
        k == StorageReport.SPEECH_DATA -> tr("Google speech data from 16 MiB, excluding cache", "Önbellek hariç 16 MiB ve üzeri Google konuşma verileri")
        else -> tr("Disabled apps only · Store, search and home screens excluded", "Yalnızca devre dışı uygulamalar · Mağaza, arama ve ana ekranlar hariç")
    }

    fun show(art: ImageView, trail: TextView, hint: TextView, item: FilesActivity.Item) {
        if (art.drawable !== ring) {
            ring.bind(report)
            art.setImageDrawable(ring)
        }
        val k = if (group >= 0) group else index(item)
        ring.highlight(k)
        if (item.app != null) {
            trail.text = item.app.pkg
            hint.text = when (k) {
                StorageReport.APP_CACHE -> tr("OK · Clear cache in Android", "OK · Android'de önbelleği temizle")
                StorageReport.SPEECH_DATA, StorageReport.UPDATES -> tr("OK · Review consequences", "OK · Sonuçları incele")
                else -> tr("OK for app actions", "Uygulama işlemleri için OK")
            }
        } else if (group >= 0) {
            trail.text = item.file?.relativeTo(place.root)?.path
            val count = report.count(group)
            val kept = report.rows[group].size
            val suffix = if (count > kept) "   ·   $kept " + tr("of", "/") + " $count" else ""
            hint.text = tr("OK for details and location", "Ayrıntı ve konum için OK") + suffix
        } else {
            val note = partialNote()
            val free = size(report.free) + tr(" free", " boş")
            trail.text = place.name + "   ·   " + free + if (note.isEmpty()) "" else "   ·   $note"
            hint.text = when {
                k >= StorageReport.APP_CACHE -> appNote(k)
                cleanup && ring.empty -> tr("No candidates found", "Aday bulunamadı")
                k == StorageReport.APPS -> tr("APK size excludes app data and cache", "APK boyutuna veri ve önbellek dahil değil")
                k >= 0 && k != StorageReport.LARGEST && k != StorageReport.FOLDERS ->
                    tr("Items", "Öğe") + "  " + report.count(k) + "   ·   " +
                        if (cleanup) tr("Review before deleting", "Silmeden önce kontrol edin")
                        else tr("Visible files only", "Yalnızca görünür dosyalar")
                cleanup -> tr("Review before deleting", "Silmeden önce kontrol edin")
                else -> tr("Gray includes apps and system data", "Gri alan uygulamaları ve sistemi içerir")
            }
        }
    }

    companion object {
        fun index(item: FilesActivity.Item): Int =
            if (item.glyph.startsWith("group")) item.glyph.substring(5).toIntOrNull() ?: -1 else -1
        private val palette = intArrayOf(0xFF6FC8FF.toInt(), 0xFFFFBD62.toInt(), 0xFFFA809B.toInt(),
            0xFFB79BFF.toInt(), 0xFF72E3C5.toInt(), 0xFF99A8F9.toInt(), 0, 0,
            0xFFAD9CFF.toInt(), 0xFFFFBE64.toInt(), 0xFFFF8DA3.toInt(), 0xFF6BC9F4.toInt(), 0xFF69DDC6.toInt(),
            0xFF7DCCFF.toInt(), 0xFF819DFF.toInt(), 0xFFCEAAFF.toInt(), 0xFFFF9D71.toInt())
        fun color(index: Int) = palette.getOrNull(index) ?: 0
    }

    private class StorageRing(val context: Context) : Drawable() {
        private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
        private val font = Ui.font(context, "semibold")
        private val unit = Ui.unit(context)
        private val sweep = FloatArray(StorageReport.GROUPS)
        private var selection = -1
        private var used = 0f
        private var caption = ""
        private var value = ""
        var empty = false
            private set

        fun bind(r: StorageReport) {
            empty = r.displayed == 0L
            used = r.arcs[StorageReport.GROUPS]
            r.arcs.copyInto(sweep, endIndex = sweep.size)
            caption = if (r.cleanup) I18n.s(context, "To review", "İncelenecek")
                      else I18n.s(context, "In use", "Kullanılan") + " " + I18n.s(context, "of", "/") +
                          " " + Formatter.formatShortFileSize(context, r.total)
            value = Formatter.formatShortFileSize(context, r.displayed)
        }

        fun highlight(index: Int) {
            if (index == selection) return
            selection = index
            invalidateSelf()
        }

        override fun getIntrinsicWidth() = Math.round(226*unit)
        override fun getIntrinsicHeight() = intrinsicWidth
        override fun getOpacity() = PixelFormat.TRANSLUCENT
        override fun setAlpha(alpha: Int) {}
        override fun setColorFilter(filter: ColorFilter?) {}
        override fun draw(canvas: Canvas) {
            canvas.save()
            canvas.translate(bounds.exactCenterX(), bounds.exactCenterY())
            canvas.scale(unit, unit)
            paint.style = Paint.Style.STROKE
            paint.strokeWidth = 17f
            paint.color = 0x73FFFFFF
            canvas.drawCircle(0f, 0f, 93f, paint)
            fun slice(start: Float, span: Float, ink: Int, weight: Float) {
                paint.color = ink
                paint.strokeWidth = weight
                canvas.drawArc(-93f, -93f, 93f, 93f, start, span, false, paint)
            }
            slice(-90f, used, 0xFF687580.toInt(), 17f)
            var start = -90f
            for (i in sweep.indices) {
                val span = sweep[i]
                if (span > 0) {
                    val gap = if (span > 359.8f) 0f else minOf(1.6f, span*.15f)
                    slice(start+gap/2f, span-gap, color(i), if (selection == i) 22f else 17f)
                    start += span
                }
            }
            paint.style = Paint.Style.FILL
            paint.typeface = font
            paint.textAlign = Paint.Align.CENTER
            paint.color = Color.WHITE
            paint.textSize = 27f
            if (paint.measureText(value) > 145f) paint.textSize *= 145f / paint.measureText(value)
            canvas.drawText(value, 0f, 4f, paint)
            paint.textSize = 13f
            paint.color = 0xDAFFFFFF.toInt()
            canvas.drawText(caption, 0f, 27f, paint)
            canvas.restore()
        }
    }
}
