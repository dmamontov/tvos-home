// Ported to Kotlin and modified by dmamontov for tvOS Home.
package com.dmamontov.tvoshome

import android.app.Activity
import android.app.AlertDialog
import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Outline
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.Settings
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.ViewOutlineProvider
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.InputStream
import java.lang.ref.WeakReference
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.ArrayList
import java.util.Arrays
import java.util.HashMap
import java.util.LinkedHashMap
import java.util.Locale
import java.util.function.Consumer

/**
 * Handles custom app icons (.jpg, .jpeg, .png, .ico), custom wallpapers for Night Scenes & Classic mode,
 * ICO decoding, and a remote-friendly TV file selector dialog.
 */
object CustomMedia {
    const val REQ_SYSTEM_FILE_PICKER: Int = 9401
    private const val PREF_NAME: String = "custom_media"
    private val ICON_CACHE: android.util.LruCache<String, Icon> = object : android.util.LruCache<String, Icon>(4 * 1024 * 1024) {
        // Charge the original size even after background compaction.
        protected override fun sizeOf(key: String, icon: Icon): Int {
            return icon.bytes
        }
    }
    private var iconRevision: Long = 0
    private var iconTrim: Long = 0

    private val sceneWalls: Array<Wallpaper?> = arrayOfNulls<Wallpaper>(6)
    private val classicWall: Wallpaper = Wallpaper("custom_classic_wallpaper.jpg", "classic_wall_ts")
    private val lockWall: Wallpaper = Wallpaper("custom_wallpapers/lock_wallpaper.jpg", "lock_wall_ts")

    const val SCOPE_SCENE: String = "scene"
    const val SCOPE_CLASSIC: String = "classic"
    const val SCOPE_LOCK: String = "lock"
    private val folderDeckMap: MutableMap<String, WallpaperDeck> = HashMap<String, WallpaperDeck>()

    private val wallpaperBounds: FloatArray = FloatArray(4)

    private // Check USB drives in /storage and /mnt/media_rw
    val storageRoots: Map<String, File>
        get() {
            val roots = LinkedHashMap<String, File>()
            var ext: File? = Environment.getExternalStorageDirectory()
            if (ext == null || !ext.exists()) {
                ext = File("/storage/emulated/0")
            }
            if (!ext.exists()) {
                ext = File("/sdcard")
            }
            if (ext.exists()) {
                val dl = File(ext, "Download")
                if (dl.exists() && dl.isDirectory()) roots.put("📥  Download (" + dl.getAbsolutePath() + ")", dl)
                val pics = File(ext, "Pictures")
                if (pics.exists() && pics.isDirectory()) roots.put("🖼️  Pictures (" + pics.getAbsolutePath() + ")", pics)
                val dcim = File(ext, "DCIM")
                if (dcim.exists() && dcim.isDirectory()) roots.put("📷  DCIM (" + dcim.getAbsolutePath() + ")", dcim)
                roots.put("💾  Internal Storage (" + ext.getAbsolutePath() + ")", ext)
            }
            val mountParents = arrayOf<String>("/storage", "/mnt/media_rw", "/mnt/usb", "/mnt/usb_storage")
            for (mp in mountParents) {
                val parent = File(mp)
                val children = parent.listFiles()
                if (children == null) continue
                for (ch in children) {
                    val n = ch.getName()
                    if ("emulated" == n || "self" == n || "enc_emulated" == n) continue
                    if (ch.isDirectory() && ch.canRead()) {
                        roots.put("🔌  USB / Storage (" + ch.getAbsolutePath() + ")", ch)
                    }
                }
            }
            return roots
        }

    // ---------------------------------------------------------------- Settings Backup & Restore (Download/tvos-home-settings.json)

    const val SETTINGS_BACKUP_FILENAME: String = "tvos-home-settings.json"
    private val KNOWN_PREF_NAMES: Array<String> = arrayOf<String>("settings", "setup", "profiles", "home", "home_default", "app_custom_names", "button_mapper", "control_panel", "weather", "suggestions", "inputs", "clicks", "media_watch", "cleanyourtv", "cleanyourtv_prefs", "local_adb", "present", "custom_media", "screensaver")

    // Home only uses the 360x216 banner. Keep one lossless source for
    // Recents, even when the same icon is also in the lookup cache.
    class Icon(bitmap: Bitmap?) {
        val pixels: DockLayer
        val bytes: Int

        @Volatile private var live: WeakReference<Bitmap>? = null

        init {
            pixels = DockLayer(bitmap)
            bytes = bitmap!!.getAllocationByteCount()
            live = WeakReference<Bitmap>(bitmap)
        }

        fun valid(): Boolean {
            val b = live!!.get()
            return b == null || !b.isRecycled() || pixels.packedBytes() != 0
        }

        @Synchronized fun bitmap(): Bitmap? {
            var b: Bitmap? = live!!.get()
            if (b == null || b.isRecycled()) {
                b = pixels.bitmap()
                if (b!!.isRecycled()) return null
                live = WeakReference<Bitmap>(b)
            }
            return b
        }

        fun banner(color: Int): Bitmap? {
            val b = live!!.get()
            if (b != null && !b.isRecycled()) return buildClassicBannerFromCustomIcon(b, color)
            if (pixels.packedBytes() == 0) return null
            // A restored source here never enters a display list or the
            // shared weak reference. Only the rendered banner leaves this call.
            val temporary = pixels.bitmap()
            try {
                return buildClassicBannerFromCustomIcon(temporary, color)
            } finally
            {
                temporary!!.recycle()
            }
        }
    }

    // A scene, the lock screen and Classic Home can each own their current
    // wallpaper. Do not pin seven full-size photos after the view moves on.
    private class Wallpaper(val path: String, val key: String) {
        private var ref: WeakReference<Bitmap>? = null
        private var timestamp: Long = 0
        private var revision: Int = 0

        fun file(c: Context?): File {
            return File(c!!.getFilesDir(), path)
        }
        fun time(c: Context?): Long {
            return prefs(c).getLong(key, 0L)
        }

        @Synchronized fun get(ts: Long): Bitmap? {
            val b = if (ref != null && timestamp == ts) ref!!.get() else null
            return if (b != null && !b.isRecycled()) b else null
        }

        fun load(c: Context?, w: Int, h: Int): Bitmap? {
            while (true) {
                val ts: Long
                val before: Int
                synchronized(this) {
                    ts = time(c)
                    val cached = get(ts)
                    if (cached != null) return cached
                    before = revision
                }
                val decoded = decodeBitmapFromFile(file(c), w, h)
                synchronized(this) {
                    // A concurrent picker or loader may have published a newer photo.
                    val now = time(c)
                    val current = get(now)
                    if (current != null || revision != before || ts != now) {
                        if (decoded != null) decoded.recycle()
                        if (current != null) return current
                        return@synchronized
                    }
                    if (decoded != null) {
                        timestamp = ts
                        ref = WeakReference<Bitmap>(decoded)
                    }
                    return decoded
                }
            }
        }

        fun save(c: Context?, bitmap: Bitmap?): Boolean {
            if (c == null || bitmap == null || bitmap.isRecycled()) return false
            val write = WallpaperWrite(c, this)
            return write.prepare(bitmap, false) && write.commit()
        }

        @Synchronized fun publish(c: Context, write: WallpaperWrite): Boolean {
            var now = System.currentTimeMillis()
            val before = time(c)
            if (now <= before && before != java.lang.Long.MAX_VALUE) now = before + 1
            val next = WeakReference<Bitmap>(write.image)
            val changes = prefs(c).edit().putLong(key, now)
            if (!write.part!!.renameTo(file(c))) return false
            ++revision
            timestamp = now
            ref = next
            write.part = null
            write.image = null
            changes.apply()
            return true
        }
    }
    init {
        for (i in 1 until sceneWalls.size) {
            val suffix = if (i == 1) "" else "_" + i
            sceneWalls[i] = Wallpaper("custom_scene_wallpaper" + suffix + ".jpg", "scene_wall_ts" + suffix)
        }
    }

    private fun sceneWall(slot: Int): Wallpaper {
        return sceneWalls[Math.max(1, Math.min(5, slot))]!!
    }

    private fun wallpaper(scope: String, slot: Int): Wallpaper {
        return if (SCOPE_SCENE == scope) sceneWall(slot) else if (SCOPE_LOCK == scope) lockWall else classicWall
    }

    // Only a private picker decode can be transferred to the wallpaper.
    // Public setters retain the caller's ownership even at the target size.
    fun wallpaperImage(raw: Bitmap?, owned: Boolean): Bitmap? {
        if ((
            owned && raw!!.getWidth() == 1920 && raw.getHeight() == 1080 &&
                !raw.hasAlpha() && NativePixels.srgb(raw)
            )
        )
            return raw
        return scaleCenterCropOrFit(raw, 1920, 1080, true)
    }

    private class WallpaperWrite(c: Context, private val target: Wallpaper) {
        private val app: Context
        var image: Bitmap? = null
        var part: File? = null

        init {
            app = c.getApplicationContext()
        }

        fun prepare(raw: Bitmap?, owned: Boolean): Boolean {
            try {
                image = wallpaperImage(raw, owned)
                if (owned && image != raw) raw!!.recycle()
                part = encodeImage(target.file(app), image, Bitmap.CompressFormat.JPEG, 92)
                return true
            } catch (unavailable: IOException) {
                discard()
                return false
            } catch (unavailable: RuntimeException) {
                discard()
                return false
            } catch (unavailable: OutOfMemoryError) {
                discard()
                return false
            }
        }

        fun commit(): Boolean {
            if (part == null) return false
            try {
                return target.publish(app, this)
            } catch (unavailable: RuntimeException) {
                return false
            } catch (unavailable: OutOfMemoryError) {
                return false
            } finally
            {
                discard()
            }
        }

        fun discard() {
            if (part != null) part!!.delete()
            if (image != null) image!!.recycle()
            part = null
            image = null
        }
    }

    fun trimIcons() {
        synchronized(ICON_CACHE) {
            ++iconTrim
            ICON_CACHE.evictAll()
        }
    }

    fun interface ImagePickedCallback {
        fun onImagePicked(bitmap: Bitmap?)
    }

    fun interface FolderPickedCallback {
        fun onFolderPicked(folder: File?, imageCount: Int)
    }

    private fun prefs(c: Context?): SharedPreferences {
        return c!!.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)
    }

    // ---------------------------------------------------------------- Custom App Icons

    private fun safeKey(key: String?, pkg: String?): String? {
        val raw = if ((pkg != null && !pkg.isEmpty())) pkg else (if (key != null) key else "unknown")
        return ContentRules.iconKey(raw)
    }

    private fun iconDir(c: Context?): File {
        return File(c!!.getFilesDir(), "custom_icons")
    }

    fun hasCustomAppIcon(c: Context?, key: String?, pkg: String?): Boolean {
        return c != null && File(iconDir(c), safeKey(key, pkg) + ".png").length() > 0
    }

    // One directory read per catalog, including the common case of zero
    // custom icons. A missing listing never hides an individually readable file.
    class Icons(c: Context) {
        private val dir: File
        private val names: Array<String?>?

        init {
            dir = iconDir(c)
            var found: Array<String?>? = dir.list()
            if (found == null && !dir.exists()) found = arrayOfNulls<String>(0)
            names = found
            if (names != null) Arrays.sort(names)
        }

        fun find(key: String?, pkg: String?): Icon? {
            if (names != null && names.size == 0) return null
            val sk = safeKey(key, pkg)
            val filename = sk + ".png"
            if (names != null && Arrays.binarySearch(names, filename) < 0) return null
            return readIcon(dir, sk!!, filename)
        }
    }

    fun getCustomAppIcon(c: Context?, key: String?, pkg: String?): Bitmap? {
        if (c == null) return null
        val sk = safeKey(key, pkg)
        val icon = readIcon(iconDir(c), sk!!, sk + ".png")
        return if (icon == null) null else icon.bitmap()
    }

    private fun readIcon(dir: File, key: String, filename: String): Icon? {
        val file = File(dir, filename)
        val trim: Long
        synchronized(ICON_CACHE) {
            trim = iconTrim
        }
        while (true) {
            val revision: Long
            synchronized(ICON_CACHE) {
                val cached = ICON_CACHE.get(key)
                if (cached != null && cached.valid()) return cached
                if (cached != null) ICON_CACHE.remove(key)
                revision = iconRevision
            }
            if (file.length() <= 0) return null
            val decoded: Bitmap?
            try {
                decoded = BitmapFactory.decodeFile(file.getAbsolutePath())
                if (decoded == null) return null
            } catch (unavailable: RuntimeException) {
                return null
            } catch (unavailable: OutOfMemoryError) {
                return null
            }

            synchronized(ICON_CACHE) {
                val cached = ICON_CACHE.get(key)
                if (cached != null && cached.valid()) {
                    decoded.recycle()
                    return cached
                }
                if (revision != iconRevision) {
                    decoded.recycle()
                    return@synchronized
                }
                val value = Icon(decoded)
                if (trim == iconTrim) ICON_CACHE.put(key, value)
                return value
            }
        }
    }

    // Encode beside the destination. Failed compression or a full volume
    // must leave the user's previous artwork and its cache entry untouched.
    @Throws(IOException::class)
    fun encodeImage(target: File, bitmap: Bitmap?, format: Bitmap.CompressFormat, quality: Int): File {
        val dir = target.parentFile ?: throw IOException("Missing artwork directory")
        if (!dir.isDirectory() && !dir.mkdirs() && !dir.isDirectory())
            throw IOException("Cannot create artwork directory")
        val part = File.createTempFile("media-", ".part", dir)
        var complete = false
        try {
            FileOutputStream(part).use({ out -> if (!bitmap!!.compress(format, quality, out)) throw IOException("Image encoding failed") })
            complete = true
            return part
        } finally
        {
            if (!complete) part.delete()
        }
    }

    fun setCustomAppIcon(c: Context?, key: String?, pkg: String?, raw: Bitmap?): Boolean {
        if (c == null || raw == null || raw.isRecycled()) return false
        val sk = safeKey(key, pkg)
        val target = File(iconDir(c), sk + ".png")
        var part: File? = null
        try {
            val scaled = if (raw.getWidth() == 512 && raw.getHeight() == 512 && (raw.getPixel(0, 0).ushr(24)) == 255)
                raw
            else
                prepareFullBleedAppIcon(raw, 512, 512)
            val icon = Icon(scaled)
            part = encodeImage(target, scaled, Bitmap.CompressFormat.PNG, 100)
            synchronized(ICON_CACHE) {
                if (!part!!.renameTo(target)) return false
                part = null
                ++iconRevision
                ICON_CACHE.put(sk, icon)
            }
            return true
        } catch (unavailable: IOException) {
            return false
        } catch (unavailable: RuntimeException) {
            return false
        } catch (unavailable: OutOfMemoryError) {
            return false
        } finally
        {
            if (part != null) part!!.delete()
        }
    }

    /**
     * Renders an edited app icon with the user's chosen background color, zoom, and X/Y pan offsets.
     */
    fun renderEditedAppIcon(
        trimmed: Bitmap,
        targetW: Int,
        targetH: Int,
        bgColor: Int,
        baseFillScale: Float,
        zoom: Float,
        offsetX: Float,
        offsetY: Float
    ): Bitmap {
        val sw = Math.max(1, trimmed.getWidth())
        val sh = Math.max(1, trimmed.getHeight())
        val out = Bitmap.createBitmap(targetW, targetH, Bitmap.Config.ARGB_8888)
        val cv = Canvas(out)
        val p = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)

        cv.drawColor(bgColor or -0x1000000)

        val scale = baseFillScale * zoom
        val dw = sw * scale
        val dh = sh * scale
        val dx = (targetW - dw) * 0.5f + (offsetX * targetW)
        val dy = (targetH - dh) * 0.5f + (offsetY * targetH)
        cv.drawBitmap(trimmed, null, RectF(dx, dy, dx + dw, dy + dh), p)
        return out
    }

    // Only the preview is mutable and reused. Export always paints the
    // original artwork into a separate buffer at its full destination size.
    class IconPreview(private val source: Bitmap?, private val palette: IntArray) {
        val edit: IconEdit
        val image: Bitmap = Bitmap.createBitmap(256, 256, Bitmap.Config.ARGB_8888)
        private val preview: Canvas = Canvas(image)
        private val paint: Paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
        private val rect: RectF = RectF()

        init {
            edit = IconEdit(
                source!!.getWidth(),
                source.getHeight(),
                NativePixels.roundedCorner(source),
                palette.size
            )
        }

        fun update(action: Int): Boolean {
            if (!edit.move(action, image.getWidth(), image.getHeight())) return false
            draw(preview)
            return true
        }

        fun export(): Bitmap {
            val out = Bitmap.createBitmap(512, 512, Bitmap.Config.ARGB_8888)
            edit.move(IconEdit.DRAW, out.getWidth(), out.getHeight())
            draw(Canvas(out))
            return out
        }

        private fun draw(canvas: Canvas) {
            val f = edit.frame
            rect.set(f[4], f[5], f[6], f[7])
            canvas.drawColor(palette[edit.color()] or -0x1000000)
            canvas.drawBitmap(source!!, null, rect, paint)
        }
    }

    /** Do not enable a new tile until the user actually saves the edited picture. */
    fun editIcon(activity: Activity, key: String?, pkg: String?, label: String?, color: Int, changed: () -> Unit) {
        val custom = hasCustomAppIcon(activity, key, pkg)
        val reset = if (custom) I18n.s(activity, "Reset to default icon", "Varsayılan simgeye sıfırla") else null
        val onReset = if (custom) Runnable {
            clearCustomAppIcon(activity, key, pkg)
            if (!hasCustomAppIcon(activity, key, pkg)) {
                Toast.makeText(activity, I18n.s(activity, "App icon reset to default", "Uygulama simgesi varsayılana sıfırlandı"), Toast.LENGTH_SHORT).show()
                changed()
            }
        } else null
        showImageFilePicker(activity, I18n.s(activity, "Change app icon", "Uygulama simgesini değiştir") + " — " + label,
            true, 512, 512, reset, onReset) { bitmap ->
            showAppIconEditor(activity, label, bitmap, color) { edited ->
                val saved = setCustomAppIcon(activity, key, pkg, edited)
                val message = if (saved) I18n.s(activity, "App icon updated", "Uygulama simgesi güncellendi")
                              else I18n.s(activity, "Couldn't save icon", "Simge kaydedilemedi")
                Toast.makeText(activity, message, Toast.LENGTH_SHORT).show()
                if (saved) changed()
            }
        }
    }

    /**
     * Interactive App Icon Editor shown after picking an image file:
     * - Live rounded-square preview icon updated on every change
     * - Background color picker (Auto + 13 colors)
     * - Zoom In / Zoom Out / Reset buttons
     * - Move Left / Right / Up / Down buttons
     * - Apply button to save and update the selected app icon
     */
    fun showAppIconEditor(
        activity: Activity?,
        appLabel: String?,
        rawBmp: Bitmap?,
        appFallbackColor: Int,
        onApply: ImagePickedCallback?
    ) {
        if (activity == null || rawBmp == null || rawBmp.isRecycled()) return

        val trimmed = trimTransparentPadding(rawBmp)
        val sampledEdge = sampleDominantEdgeColor(trimmed)
        val autoColor = if (sampledEdge != 0)
            sampledEdge
        else
            (if (appFallbackColor != 0) (-0x1000000 or appFallbackColor) else -0xebeae7)

        val bgColors = intArrayOf(
            autoColor, -0xebeae7, // Dark
            -0x1000000, // Black
            -0x1, // White
            -0xc5c5c4, // Gray
            -0xc4d0, // Red
            -0x6b00, // Orange
            -0x3400, // Yellow
            -0xcb38a7, // Green
            -0xff3842, // Teal
            -0xff8501, // Blue
            -0xa7a92a, // Indigo
            -0x50ad22, // Purple
            -0xd2ab // Pink
        )
        val bgNames = arrayOf<String>(I18n.s(activity, "Auto", "Otomatik"), I18n.s(activity, "Dark", "Koyu"), I18n.s(activity, "Black", "Siyah"), I18n.s(activity, "White", "Beyaz"), I18n.s(activity, "Gray", "Gri"), I18n.s(activity, "Red", "Kırmızı"), I18n.s(activity, "Orange", "Turuncu"), I18n.s(activity, "Yellow", "Sarı"), I18n.s(activity, "Green", "Yeşil"), I18n.s(activity, "Teal", "Turkuaz"), I18n.s(activity, "Blue", "Mavi"), I18n.s(activity, "Indigo", "Çivit"), I18n.s(activity, "Purple", "Mor"), I18n.s(activity, "Pink", "Pembe"))

        val preview = IconPreview(trimmed, bgColors)

        val screenW = activity.getResources().getDisplayMetrics().widthPixels
        val screenH = activity.getResources().getDisplayMetrics().heightPixels
        val u = Math.min(screenW / 960f, screenH / 540f)

        val root = LinearLayout(activity)
        root.setOrientation(LinearLayout.VERTICAL)
        val padH = Math.round(22 * u)
        val padV = Math.round(18 * u)
        root.setPadding(padH, padV, padH, padV)
        val cardBg = Ui.surface(24 * u, u, -0x3cfccc2, -0x3e8e6df)
        root.setBackground(cardBg)

        // Title
        val titleView = TextView(activity)
        titleView.setText((I18n.s(activity, "App Icon Editor", "Uygulama Simgesi Düzenleyici") + (if (appLabel != null && !appLabel.isEmpty()) " — " + appLabel else "")))
        titleView.setTextColor(Color.WHITE)
        titleView.setTypeface(Ui.font(activity, "semibold"))
        Ui.textSize(titleView, 20f)
        val tlp = LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT
        )
        tlp.bottomMargin = Math.round(14 * u)
        root.addView(titleView, tlp)

        // 2-Column Body: Left = Live Preview Icon, Right = Controls
        val body = LinearLayout(activity)
        body.setOrientation(LinearLayout.HORIZONTAL)
        body.setGravity(Gravity.CENTER_VERTICAL)

        // Left Column: Preview Box
        val leftCol = LinearLayout(activity)
        leftCol.setOrientation(LinearLayout.VERTICAL)
        leftCol.setGravity(Gravity.CENTER_HORIZONTAL)
        val leftLp = LinearLayout.LayoutParams(
            Math.round(154 * u),
            ViewGroup.LayoutParams.WRAP_CONTENT
        )
        leftLp.rightMargin = Math.round(20 * u)

        val prevSize = Math.round(112 * u)
        val prevRad = 24f * u
        val previewFrame = FrameLayout(activity)
        val framePad = Math.round(4 * u)
        previewFrame.setPadding(framePad, framePad, framePad, framePad)
        val frameBg = GradientDrawable()
        frameBg.setCornerRadius(prevRad + framePad)
        frameBg.setColor(0x18FFFFFF)
        frameBg.setStroke(Math.max(1, Math.round(1.5f * u)), 0x44FFFFFF)
        previewFrame.setBackground(frameBg)

        val previewIv = ImageView(activity)
        previewIv.setScaleType(ImageView.ScaleType.FIT_XY)
        previewIv.setOutlineProvider(object : ViewOutlineProvider() {
            public override fun getOutline(v: View, o: Outline) {
                o.setRoundRect(0, 0, v.getWidth(), v.getHeight(), prevRad)
            }
        })
        previewIv.setClipToOutline(true)
        previewFrame.addView(previewIv, FrameLayout.LayoutParams(prevSize, prevSize))
        leftCol.addView(
            previewFrame,
            LinearLayout.LayoutParams(
                prevSize + framePad * 2,
                prevSize + framePad * 2
            )
        )

        val previewCap = TextView(activity)
        previewCap.setText(I18n.s(activity, "Preview", "Önizleme"))
        previewCap.setTextColor(-0x33000001)
        previewCap.setTypeface(Ui.font(activity, "medium"))
        Ui.textSize(previewCap, 11.5f)
        previewCap.setGravity(Gravity.CENTER)
        val capLp = LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT,
            ViewGroup.LayoutParams.WRAP_CONTENT
        )
        capLp.topMargin = Math.round(8 * u)
        leftCol.addView(previewCap, capLp)

        val statusText = TextView(activity)
        statusText.setTextColor(-0x66000001)
        statusText.setTypeface(Ui.font(activity, "regular"))
        Ui.textSize(statusText, 10.5f)
        statusText.setGravity(Gravity.CENTER)
        val stLp = LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT,
            ViewGroup.LayoutParams.WRAP_CONTENT
        )
        stLp.topMargin = Math.round(2 * u)
        leftCol.addView(statusText, stLp)

        body.addView(leftCol, leftLp)

        // Right Column: Controls
        val rightCol = LinearLayout(activity)
        rightCol.setOrientation(LinearLayout.VERTICAL)
        val rightLp = LinearLayout.LayoutParams(
            0,
            ViewGroup.LayoutParams.WRAP_CONTENT,
            1f
        )

        // Swatch dot & Color label in Background Color row
        val colorDot = View(activity)
        val dotBg = GradientDrawable()
        dotBg.setShape(GradientDrawable.OVAL)
        dotBg.setStroke(Math.max(1, Math.round(1.2f * u)), -0x77000001)
        colorDot.setBackground(dotBg)
        val colorValueTv = TextView(activity)
        colorValueTv.setTextColor(Color.WHITE)
        colorValueTv.setTypeface(Ui.font(activity, "semibold"))
        Ui.textSize(colorValueTv, 12.5f)

        val updatePreview = java.util.function.IntConsumer { action ->
            val edit = preview.edit
            val previousColor = edit.color()
            if (!preview.update(action)) return@IntConsumer
            if (action == IconEdit.DRAW)
                previewIv.setImageBitmap(preview.image)
            else
                previewIv.invalidate()
            if (action == IconEdit.DRAW || previousColor != edit.color()) {
                dotBg.setColor(bgColors[edit.color()] or -0x1000000)
                colorValueTv.setText(bgNames[edit.color()])
            }
            if (action != IconEdit.PREVIOUS && action != IconEdit.NEXT) statusText.setText(edit.status())
        }

        // 1. Background Color Row
        val bgRow = createEditorControlRow(
            activity,
            rightCol,
            u,
            I18n.s(activity, "Background color", "Arka plan rengi")
        )
        val prevColorBtn = createEditorButton(activity, u, "◀", { updatePreview.accept(IconEdit.PREVIOUS) })
        val colorBadge = LinearLayout(activity)
        colorBadge.setOrientation(LinearLayout.HORIZONTAL)
        colorBadge.setGravity(Gravity.CENTER_VERTICAL)
        colorBadge.setPadding(Math.round(10 * u), Math.round(5 * u), Math.round(10 * u), Math.round(5 * u))
        val dotSz = Math.round(14 * u)
        val dlp = LinearLayout.LayoutParams(dotSz, dotSz)
        dlp.rightMargin = Math.round(7 * u)
        colorBadge.addView(colorDot, dlp)
        colorBadge.addView(colorValueTv)
        val nextColorBtn = createEditorButton(activity, u, "▶", { updatePreview.accept(IconEdit.NEXT) })
        bgRow.addView(prevColorBtn)
        bgRow.addView(colorBadge)
        bgRow.addView(nextColorBtn)

        // 2. Zoom Row
        val zoomRow = createEditorControlRow(
            activity,
            rightCol,
            u,
            I18n.s(activity, "Zoom", "Yakınlaştırma")
        )
        val zoomOutBtn = createEditorButton(
            activity,
            u,
            "－ " + I18n.s(activity, "Zoom out", "Uzaklaştır"),
            { updatePreview.accept(IconEdit.ZOOM_OUT) }
        )
        val zoomInBtn = createEditorButton(
            activity,
            u,
            "＋ " + I18n.s(activity, "Zoom in", "Yakınlaştır"),
            { updatePreview.accept(IconEdit.ZOOM_IN) }
        )
        val resetBtn = createEditorButton(
            activity,
            u,
            "↺ " + I18n.s(activity, "Reset", "Sıfırla"),
            { updatePreview.accept(IconEdit.RESET) }
        )
        zoomRow.addView(zoomOutBtn)
        zoomRow.addView(zoomInBtn)
        zoomRow.addView(resetBtn)

        // 3. Move (Left / Right / Up / Down) Row
        val moveRow = createEditorControlRow(
            activity,
            rightCol,
            u,
            I18n.s(activity, "Move icon", "Simgeyi taşı")
        )
        val moveLeftBtn = createEditorButton(
            activity,
            u,
            "← " + I18n.s(activity, "Left", "Sol"),
            { updatePreview.accept(IconEdit.LEFT) }
        )
        val moveRightBtn = createEditorButton(
            activity,
            u,
            "→ " + I18n.s(activity, "Right", "Sağ"),
            { updatePreview.accept(IconEdit.RIGHT) }
        )
        val moveUpBtn = createEditorButton(
            activity,
            u,
            "↑ " + I18n.s(activity, "Up", "Yukarı"),
            { updatePreview.accept(IconEdit.UP) }
        )
        val moveDownBtn = createEditorButton(
            activity,
            u,
            "↓ " + I18n.s(activity, "Down", "Aşağı"),
            { updatePreview.accept(IconEdit.DOWN) }
        )
        moveRow.addView(moveLeftBtn)
        moveRow.addView(moveRightBtn)
        moveRow.addView(moveUpBtn)
        moveRow.addView(moveDownBtn)

        body.addView(rightCol, rightLp)
        root.addView(
            body,
            LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            )
        )

        // Bottom Action Buttons: Cancel & Apply
        val actionRow = LinearLayout(activity)
        actionRow.setOrientation(LinearLayout.HORIZONTAL)
        actionRow.setGravity(Gravity.END or Gravity.CENTER_VERTICAL)
        val actLp = LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT
        )
        actLp.topMargin = Math.round(16 * u)

        val dlg = TvDialog(activity)
            .setView(root)
            .create()

        val cancelBtn = createEditorButton(
            activity,
            u,
            I18n.s(activity, "Cancel", "İptal"),
            Runnable({ dlg.dismiss() })
        )
        val applyBtn = createEditorButton(
            activity,
            u,
            "✓  " + I18n.s(activity, "Apply", "Uygula"),
            {
                val finalBmp = preview.export()
                dlg.dismiss()
                if (onApply != null) {
                    onApply.onImagePicked(finalBmp)
                }
            }
        )
        actionRow.addView(cancelBtn)
        actionRow.addView(applyBtn)
        root.addView(actionRow, actLp)

        updatePreview.accept(IconEdit.DRAW)
        dlg.show()
        if (dlg.getWindow() != null) {
            dlg.getWindow()!!.setBackgroundDrawableResource(android.R.color.transparent)
            dlg.getWindow()!!.setLayout(Math.round(580 * u), ViewGroup.LayoutParams.WRAP_CONTENT)
        }
        applyBtn.requestFocus()
    }

    private fun createEditorControlRow(activity: Activity?, parent: LinearLayout, u: Float, label: String): LinearLayout {
        val container = LinearLayout(activity)
        container.setOrientation(LinearLayout.VERTICAL)
        val clp = LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT
        )
        clp.bottomMargin = Math.round(10 * u)

        val lbl = TextView(activity)
        lbl.setText(label)
        lbl.setTextColor(-0x66000001)
        lbl.setTypeface(Ui.font(activity!!, "medium"))
        Ui.textSize(lbl, 11f)
        val llp = LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT,
            ViewGroup.LayoutParams.WRAP_CONTENT
        )
        llp.bottomMargin = Math.round(4 * u)
        container.addView(lbl, llp)

        val buttons = LinearLayout(activity)
        buttons.setOrientation(LinearLayout.HORIZONTAL)
        buttons.setGravity(Gravity.CENTER_VERTICAL)
        container.addView(
            buttons,
            LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            )
        )
        parent.addView(container, clp)
        return buttons
    }

    private fun createEditorButton(activity: Activity?, u: Float, text: String, onClick: Runnable): TextView {
        val btn = TextView(activity)
        btn.setText(text)
        btn.setTextColor(-0x140b0b0a)
        btn.setTypeface(Ui.font(activity!!, "semibold"))
        Ui.textSize(btn, 12f)
        btn.setGravity(Gravity.CENTER)
        btn.setFocusable(true)
        btn.setClickable(true)
        val ph = Math.round(11 * u)
        val pv = Math.round(6 * u)
        btn.setPadding(ph, pv, ph, pv)

        val bg = GradientDrawable()
        bg.setCornerRadius(16 * u)
        bg.setColor(0x22FFFFFF)
        bg.setStroke(Math.max(1, Math.round(1f * u)), 0x28FFFFFF)
        btn.setBackground(bg)

        btn.setOnFocusChangeListener({ v, has ->
            bg.setColor(if (has) Ui.FOCUS else 0x22FFFFFF)
            btn.setTextColor(if (has) Ui.INK else Ui.FOCUS)
            v.animate().scaleX(if (has) 1.05f else 1f).scaleY(if (has) 1.05f else 1f).setDuration(140).start()
        })
        btn.setOnClickListener({ v -> onClick.run() })

        val lp = LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT,
            ViewGroup.LayoutParams.WRAP_CONTENT
        )
        lp.rightMargin = Math.round(6 * u)
        btn.setLayoutParams(lp)
        return btn
    }

    /**
     * Trims transparent padding/drop-shadow margins around PNG/ICO app icons and scales the icon
     * to completely fill the target dimensions so custom PNG icons match the full app icon size.
     */
    fun prepareFullBleedAppIcon(raw: Bitmap?, targetW: Int, targetH: Int): Bitmap? {
        if (raw == null || raw.isRecycled()) return raw
        val trimmed = trimTransparentPadding(raw)
        return filledIcon(
            trimmed,
            targetW,
            targetH,
            sampleDominantEdgeColor(trimmed),
            NativePixels.roundedCorner(trimmed)
        )
    }

    private fun filledIcon(icon: Bitmap?, w: Int, h: Int, background: Int, rounded: Boolean): Bitmap {
        val placement = IconEdit(icon!!.getWidth(), icon.getHeight(), rounded, 1)
        placement.move(IconEdit.DRAW, w, h)
        val f = placement.frame
        val out = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(out)
        if (background != 0) canvas.drawColor(background)
        canvas.drawBitmap(
            icon,
            null,
            RectF(f[4], f[5], f[6], f[7]),
            Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
        )
        return out
    }

    /**
     * Crops away transparent outer padding (and soft drop-shadow fringes on PNG icons)
     * so the actual icon artwork fills the bounding box edge-to-edge.
     */
    fun trimTransparentPadding(src: Bitmap?): Bitmap? {
        if (src == null || src.isRecycled()) return src
        val w = src.getWidth()
        val h = src.getHeight()
        if (w <= 4 || h <= 4) return src
        try {
            val box = iconBounds(src, w, h)
            if (box == null) return src
            val bw = box[2] - box[0]
            val bh = box[3] - box[1]
            if (bw <= 0 || bh <= 0 || (bw == w && bh == h)) return src
            return Bitmap.createBitmap(src, box[0], box[1], bw, bh)
        } catch (t: Throwable) {
            return src
        }
    }

    fun iconBounds(src: Bitmap?, w: Int, h: Int): IntArray? {
        val box = IntArray(4)
        val found = NativePixels.bounds(src, false, box)
        if (found >= 0) return if (found == 0) null else box
        return iconBoundsFallback(src, w, h)
    }

    fun iconBoundsFallback(src: Bitmap?, w: Int, h: Int): IntArray? {
        val pixels = IntArray(w * Math.min(32, h))
        val box = findAlphaBounds(src, pixels, w, h, 200)
        return if (box != null) box else findAlphaBounds(src, pixels, w, h, 32)
    }

    private fun findAlphaBounds(src: Bitmap?, pixels: IntArray, w: Int, h: Int, minAlpha: Int): IntArray? {
        var minX = w
        var minY = h
        var maxX = -1
        var maxY = -1
        val rows = pixels.size / w
        for (y in 0 until h) {
            val rowOff = (y % rows) * w
            if (rowOff == 0) src!!.getPixels(pixels, 0, w, 0, y, w, Math.min(rows, h - y))
            for (x in 0 until w) {
                val a = (pixels[rowOff + x].ushr(24)) and 0xFF
                if (a >= minAlpha) {
                    if (x < minX) minX = x
                    if (x > maxX) maxX = x
                    if (y < minY) minY = y
                    if (y > maxY) maxY = y
                }
            }
        }
        if (maxX < minX || maxY < minY) return null
        return intArrayOf(minX, minY, maxX + 1, maxY + 1)
    }

    fun sampleDominantEdgeColor(bmp: Bitmap?): Int {
        val w = bmp!!.getWidth()
        val h = bmp.getHeight()
        if (w <= 0 || h <= 0) return 0
        val insetX = Math.max(1, Math.round(w * 0.08f))
        val insetY = Math.max(1, Math.round(h * 0.08f))
        if (insetX >= w || insetY >= h) return 0
        val color = NativePixels.edge(bmp, insetX, insetY)
        return if (color != 1) color else edgeFallback(bmp, insetX, insetY)
    }

    fun edgeFallback(bmp: Bitmap?, insetX: Int, insetY: Int): Int {
        val w = bmp!!.getWidth()
        val h = bmp.getHeight()
        var rSum: Long = 0
        var gSum: Long = 0
        var bSum: Long = 0
        var count: Long = 0
        val stepX = Math.max(1, w / 16)
        val stepY = Math.max(1, h / 16)
        var x = insetX
        while (x < w - insetX) {
            val pTop = bmp.getPixel(x, insetY)
            if (((pTop.ushr(24)) and 0xFF) >= 200) {
                rSum += ((pTop shr 16) and 0xFF).toLong()
                gSum += ((pTop shr 8) and 0xFF).toLong()
                bSum += (pTop and 0xFF).toLong()
                count++
            }
            val pBot = bmp.getPixel(x, h - 1 - insetY)
            if (((pBot.ushr(24)) and 0xFF) >= 200) {
                rSum += ((pBot shr 16) and 0xFF).toLong()
                gSum += ((pBot shr 8) and 0xFF).toLong()
                bSum += (pBot and 0xFF).toLong()
                count++
            }
            x += stepX
        }
        var y = insetY
        while (y < h - insetY) {
            val pLeft = bmp.getPixel(insetX, y)
            if (((pLeft.ushr(24)) and 0xFF) >= 200) {
                rSum += ((pLeft shr 16) and 0xFF).toLong()
                gSum += ((pLeft shr 8) and 0xFF).toLong()
                bSum += (pLeft and 0xFF).toLong()
                count++
            }
            val pRight = bmp.getPixel(w - 1 - insetX, y)
            if (((pRight.ushr(24)) and 0xFF) >= 200) {
                rSum += ((pRight shr 16) and 0xFF).toLong()
                gSum += ((pRight shr 8) and 0xFF).toLong()
                bSum += (pRight and 0xFF).toLong()
                count++
            }
            y += stepY
        }
        if (count == 0L) return 0
        return (
            -0x1000000
                or ((rSum / count).toInt() shl 16)
                or ((gSum / count).toInt() shl 8)
                or (bSum / count).toInt()
            )
    }

    fun clearCustomAppIcon(c: Context?, key: String?, pkg: String?) {
        if (c == null) return
        val sk = safeKey(key, pkg)
        val file = File(iconDir(c), sk + ".png")
        synchronized(ICON_CACHE) {
            if (!file.delete() && file.exists()) return
            ++iconRevision
            ICON_CACHE.remove(sk)
        }
    }

    /** Creates a 360x216 banner Bitmap for Classic mode from a custom app icon bitmap. */
    fun buildClassicBannerFromCustomIcon(rawIcon: Bitmap?, fallbackColor: Int): Bitmap {
        val icon = trimTransparentPadding(rawIcon)
        val edge = sampleDominantEdgeColor(icon)
        return filledIcon(icon, 360, 216, if (edge != 0) edge else if (fallbackColor != 0) fallbackColor else -0xe3e3e2, false)
    }

    @JvmOverloads fun hasCustomSceneWallpaper(c: Context?, slot: Int = 1): Boolean {
        return c != null && sceneWall(slot).file(c).length() > 0
    }

    @JvmOverloads fun getCustomSceneTimestamp(c: Context, slot: Int = 1): Long {
        return sceneWall(slot).time(c)
    }

    fun setCustomSceneWallpaper(c: Context, raw: Bitmap): Boolean {
        return setCustomSceneWallpaper(c, 1, raw)
    }

    fun setCustomSceneWallpaper(c: Context, slot: Int, raw: Bitmap): Boolean {
        return sceneWall(slot).save(c, raw)
    }

    fun getCustomSceneWallpaper(c: Context, reqW: Int, reqH: Int): Bitmap? {
        return getCustomSceneWallpaper(c, 1, reqW, reqH)
    }

    fun getCustomSceneWallpaper(c: Context?, slot: Int, reqW: Int, reqH: Int): Bitmap? {
        return if (c == null) null else sceneWall(slot).load(c, Math.max(1280, reqW), Math.max(720, reqH))
    }

    // Thumbnails have separate ownership, so binding a settings row can
    // neither recycle the live wallpaper nor promote a preview to Home.
    fun wallpaperThumb(c: Context, scope: String, slot: Int, width: Int, height: Int): Bitmap? {
        return loadCrop(wallpaper(scope, slot).file(c), width, height)
    }

    private fun loadCrop(file: File, width: Int, height: Int): Bitmap? {
        val raw = decodeBitmapFromFile(file, width, height)
        if (raw == null || (raw.getWidth() == width && raw.getHeight() == height && raw.isMutable())) return raw
        val out = scaleCenterCropOrFit(raw, width, height, true)
        if (out != raw) raw.recycle()
        return out
    }

    fun hasCustomClassicWallpaper(c: Context?): Boolean {
        return c != null && classicWall.file(c).length() > 0
    }

    fun setCustomClassicWallpaper(c: Context, raw: Bitmap): Boolean {
        return classicWall.save(c, raw)
    }

    fun getCustomClassicWallpaper(c: Context?): Bitmap? {
        return if (c == null) null else classicWall.load(c, 1280, 720)
    }

    // tvOS Home shades this bitmap in place. A fresh decode belongs to it
    // alone. The picker may still be showing the unshaded in-memory original.
    fun classicForShading(c: Context): Bitmap? {
        val ts = classicWall.time(c)
        val shared = classicWall.get(ts)
        return if (shared != null)
            shared.copy(Bitmap.Config.ARGB_8888, true)
        else
            decodeBitmapFromFile(classicWall.file(c), 1280, 720)
    }

    // ---------------------------------------------------------------- Lock Screen Custom Wallpaper & Folder Shuffle

    fun hasCustomLockWallpaper(c: Context?): Boolean {
        return c != null && lockWall.file(c).length() > 0
    }

    fun setCustomLockWallpaper(c: Context, raw: Bitmap): Boolean {
        return lockWall.save(c, raw)
    }

    fun getCustomLockTimestamp(c: Context?): Long {
        if (c == null) return 0L
        return lockWall.time(c)
    }

    fun getCustomLockWallpaper(c: Context, reqW: Int, reqH: Int): Bitmap? {
        return getCustomLockWallpaper(c)
    }

    fun getCustomLockWallpaper(c: Context?): Bitmap? {
        return if (c == null) null else lockWall.load(c, 1280, 720)
    }

    fun setWallpaperShuffleFolder(c: Context?, scope: String?, folderPath: String?) {
        if (c == null || scope == null) return
        val clean = if (folderPath == null) "" else folderPath.trim({ it <= ' ' })
        prefs(c).edit()
            .putString("shuffle_folder_" + scope, clean)
            .putLong("shuffle_folder_ts_" + scope, System.currentTimeMillis())
            .apply()
        synchronized(folderDeckMap) {
            folderDeckMap.remove(scope)
        }
    }

    fun getWallpaperShuffleFolder(c: Context?, scope: String?): String? {
        if (c == null || scope == null) return ""
        val p = prefs(c).getString("shuffle_folder_" + scope, "")
        return if (p != null) p else ""
    }

    fun hasWallpaperShuffleFolder(c: Context, scope: String): Boolean {
        val path = getWallpaperShuffleFolder(c, scope)
        if (path!!.isEmpty()) return false
        return WallpaperFiles.count(File(path), true) > 0
    }

    fun countImagesInFolder(dir: File?): Int {
        return WallpaperFiles.count(dir, false)
    }

    fun listFolderImages(dir: File): List<File> {
        return WallpaperFiles.list(dir)
    }

    fun getWallpaperShuffleFolderSummary(c: Context, scope: String): String {
        val path = getWallpaperShuffleFolder(c, scope)
        if (path!!.isEmpty()) {
            return I18n.s(c, "Not selected", "Seçilmedi")
        }
        val dir = File(path)
        val count = countImagesInFolder(dir)
        if (count <= 0) {
            return dir.getName()
        }
        return dir.getName() + " (" + count + " " + I18n.s(c, "images", "görsel") + ")"
    }

    fun getNextShuffledFolderBitmap(c: Context?, scope: String?, reqW: Int, reqH: Int, advance: Boolean): Bitmap? {
        if (c == null || scope == null) return null
        val path = getWallpaperShuffleFolder(c, scope)
        if (path!!.isEmpty()) return null
        val dir = File(path)
        var deck: WallpaperDeck?
        val id: Int
        synchronized(folderDeckMap) {
            deck = folderDeckMap.get(scope)
            if (deck == null || dir != deck!!.root) {
                if (!dir.isDirectory()) return null
                deck = WallpaperDeck.open(dir)
                if (deck!!.size == 0) return null
                folderDeckMap.put(scope, deck!!)
            }
            id = deck!!.next(advance)
        }
        val targetFile = deck!!.file(id)
        if (!targetFile.exists()) return null
        // Only the file and deck position are shared. A preview never
        // advances the deck or returns a bitmap owned by the renderer.
        if (!advance) return loadCrop(targetFile, reqW, reqH)
        val cropped = loadCrop(targetFile, Math.max(1280, reqW), Math.max(720, reqH))
        if (cropped != null) {
            synchronized(folderDeckMap) {
                if (folderDeckMap.get(scope) == deck) deck!!.shown(id)
            }
        }
        return cropped
    }

    fun scaleCenterCropOrFit(src: Bitmap?, targetW: Int, targetH: Int, centerCrop: Boolean): Bitmap? {
        val sw = src!!.getWidth()
        val sh = src.getHeight()
        if (sw <= 0 || sh <= 0) return src
        if (!centerCrop && sw <= targetW && sh <= targetH) return src.copy(Bitmap.Config.ARGB_8888, false)
        val bounds: RectF
        synchronized(wallpaperBounds) {
            SceneGeometry.wallpaper(wallpaperBounds, sw, sh, targetW, targetH, centerCrop)
            bounds = RectF(wallpaperBounds[0], wallpaperBounds[1], wallpaperBounds[2], wallpaperBounds[3])
        }
        if (!centerCrop)
            return Bitmap.createScaledBitmap(
                src,
                Math.max(1, Math.round(bounds.right)),
                Math.max(1, Math.round(bounds.bottom)),
                true
            )
        val out = Bitmap.createBitmap(targetW, targetH, Bitmap.Config.ARGB_8888)
        val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
        Canvas(out).drawBitmap(src, null, bounds, paint)
        return out
    }

    // ---------------------------------------------------------------- Image & .ICO Decoding

    fun decodeImageOrIco(file: File?, maxW: Int, maxH: Int): Bitmap? {
        if (file == null || !file.exists() || !file.isFile()) return null
        val ico = file.getName().lowercase(Locale.US).endsWith(".ico")
        if (ico) {
            val bitmap = readIconFile(file)
            if (bitmap != null) return bitmap
        }
        val bitmap = decodeBitmapFromFile(file, maxW, maxH)
        return if (bitmap != null || ico) bitmap else readIconFile(file)
    }

    private fun readIconFile(file: File?): Bitmap? {
        try {
            java.io.RandomAccessFile(file, "r").use({ `in` ->
                val size = `in`.length()
                if (size < 22 || size > 16 * 1024 * 1024) return null
                val table = ByteArray(Math.min(size, (6 + 256 * 16).toLong()).toInt())
                `in`.readFully(table)
                val entry = if (NativeCore.READY)
                    NativeCore.iconDirectory(table, size.toInt())
                else
                    iconEntryFallback(table, ByteBuffer.wrap(table).order(ByteOrder.LITTLE_ENDIAN), size.toInt())
                if (entry == 0L) return null
                val start = (entry.ushr(32)).toInt()
                val length = entry.toInt()
                if (start < 0 || length < 1 || start > size - length) return null
                if (start + length <= table.size) return iconPayload(table, start, length)
                // Keep only the winning image, even when dozens of sizes share one file.
                val payload = ByteArray(length)
                `in`.seek(start.toLong())
                `in`.readFully(payload)
                return iconPayload(payload, 0, length)
            })
        } catch (unavailable: Exception) {
            return null
        } catch (unavailable: OutOfMemoryError) {
            return null
        }
    }

    fun decodeImageOrIcoFromUri(c: Context?, uri: Uri?, maxW: Int, maxH: Int): Bitmap? {
        if (c == null || uri == null) return null
        try {
            val source = c.getContentResolver().openInputStream(uri)
            if (source == null) return null
            ImageInput(source).use({ `in` -> return decodePickedImage(`in`, maxW, maxH) })
        } catch (t: Throwable) {
            return null
        }
    }

    @Throws(Exception::class)
    private fun decodePickedImage(`in`: ImageInput, maxW: Int, maxH: Int): Bitmap? {
        // Only ICO needs random access to the encoded directory entries.
        var icon: PickedIcon? = null
        if (`in`.isIcon) {
            icon = PickedIcon()
            val entry = icon.read(`in`)
            if (entry != 0L) {
                val ico = iconPayload(icon.data, (entry.ushr(32)).toInt(), entry.toInt())
                if (ico != null) return ico
            }
            icon.finish(`in`)
        }
        val bounds = BitmapFactory.Options()
        bounds.inJustDecodeBounds = true
        if (icon == null) {
            `in`.beginBounds()
            BitmapFactory.decodeStream(`in`, null, bounds)
            if (!`in`.rewindForPixels()) return null
        } else {
            BitmapFactory.decodeByteArray(icon.data, 0, icon.size, bounds)
        }
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
        bounds.inJustDecodeBounds = false
        bounds.inSampleSize = DisplayRules.sample(bounds.outWidth, bounds.outHeight, maxW, Math.max(1, maxH))
        bounds.inPreferredConfig = Bitmap.Config.ARGB_8888
        return if (icon == null)
            BitmapFactory.decodeStream(`in`, null, bounds)
        else
            BitmapFactory.decodeByteArray(icon.data, 0, icon.size, bounds)
    }

    private fun decodeBitmapFromFile(f: File?, maxW: Int, maxH: Int): Bitmap? {
        try {
            val bounds = BitmapFactory.Options()
            bounds.inJustDecodeBounds = true
            BitmapFactory.decodeFile(f!!.getAbsolutePath(), bounds)
            if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
            bounds.inJustDecodeBounds = false
            bounds.inSampleSize = DisplayRules.sample(bounds.outWidth, bounds.outHeight, maxW, Math.max(1, maxH))
            bounds.inPreferredConfig = Bitmap.Config.ARGB_8888
            bounds.inMutable = true
            return BitmapFactory.decodeFile(f.getAbsolutePath(), bounds)
        } catch (t: Throwable) {
            return null
        }
    }

    /**
     * Windows .ICO decoder: picks the highest-resolution directory entry and decodes
     * either embedded PNG data or BMP DIB (32-bit BGRA, 24-bit BGR, 8-bit / 4-bit / 1-bit paletted).
     */
    fun decodeIcoBytes(data: ByteArray?): Bitmap? {
        if (data == null || data.size < 22) return null
        val entry = if (NativeCore.READY)
            NativeCore.iconEntry(data)
        else
            iconEntryFallback(data, ByteBuffer.wrap(data).order(ByteOrder.LITTLE_ENDIAN))
        return if (entry == 0L) null else iconPayload(data, (entry.ushr(32)).toInt(), entry.toInt())
    }

    private fun iconPayload(data: ByteArray?, bestOffset: Int, bestSize: Int): Bitmap? {
        // 1. Check if payload is a PNG (89 50 4E 47) or standard image BitmapFactory can decode
        val direct = BitmapFactory.decodeByteArray(data, bestOffset, bestSize)
        if (direct != null) return direct

        // 2. Parse BMP BITMAPINFOHEADER inside ICO
        if (bestSize < 40) return null
        if (NativeCore.READY) {
            // Validate the palette and scanlines before allocating the destination.
            val size = NativeCore.dibSize(data!!, bestOffset, bestSize)
            if (size != 0L) {
                val result = NativePixels.icon(data, bestOffset, bestSize, (size.ushr(32)).toInt(), size.toInt())
                if (result != null) return result
            }
        }
        val buf = ByteBuffer.wrap(data).order(ByteOrder.LITTLE_ENDIAN)
        val hdrSize = buf.getInt(bestOffset)
        if (hdrSize < 40 || hdrSize > bestSize) return null
        val width = buf.getInt(bestOffset + 4)
        val heightTotal = buf.getInt(bestOffset + 8)
        val height = Math.abs(heightTotal) / 2 // ICO height is doubled (XOR + AND masks)
        if (height <= 0 || width <= 0 || width > 2048 || height > 2048) return null
        val bpp = buf.getShort(bestOffset + 14).toInt() and 0xFFFF
        val compression = buf.getInt(bestOffset + 16)
        val colorsUsed = buf.getInt(bestOffset + 32)
        if (compression != 0) return null

        if (bpp != 1 && bpp != 4 && bpp != 8 && bpp != 24 && bpp != 32) return null
        return decodeDibFallback(data, bestOffset, bestSize, hdrSize, width, height, heightTotal, bpp, colorsUsed)
    }

    @JvmOverloads fun iconEntryFallback(data: ByteArray?, buf: ByteBuffer, length: Int = data!!.size): Long {
        return PickedIcon.iconEntryFallback(data, buf, length)
    }

    fun decodeDibFallback(
        data: ByteArray?,
        bestOffset: Int,
        bestSize: Int,
        hdrSize: Int,
        width: Int,
        height: Int,
        heightTotal: Int,
        bpp: Int,
        colorsUsed: Int
    ): Bitmap? {
        var paletteEntries = 0
        if (bpp <= 8) {
            paletteEntries = if (colorsUsed > 0) colorsUsed else (1 shl bpp)
        }
        val paletteOffset = bestOffset + hdrSize
        if (paletteEntries > (bestSize - hdrSize) / 4) return null
        val pixelOffset = paletteOffset + paletteEntries * 4

        var palette: IntArray? = null
        if (paletteEntries > 0) {
            palette = IntArray(Math.min(1 shl bpp, paletteEntries))
            for (i in palette.indices) {
                val b = data!![paletteOffset + i * 4].toInt() and 0xFF
                val g = data[paletteOffset + i * 4 + 1].toInt() and 0xFF
                val r = data[paletteOffset + i * 4 + 2].toInt() and 0xFF
                palette[i] = -0x1000000 or (r shl 16) or (g shl 8) or b
            }
        }

        val rowStride = ((width * bpp + 31) / 32) * 4
        val xorBytes = rowStride * height
        val andRowStride = ((width + 31) / 32) * 4
        val end = bestOffset + bestSize
        if (xorBytes > end - pixelOffset) return null
        val andOffset = pixelOffset + xorBytes

        val pixels = IntArray(width * height)
        var hasAnyAlpha = false

        for (y in 0 until height) {
            val srcY = if (heightTotal > 0) (height - 1 - y) else y
            val rowPos = pixelOffset + srcY * rowStride
            for (x in 0 until width) {
                var argb = -0x1000000
                if (bpp == 32) {
                    val p = rowPos + x * 4
                    val b = data!![p].toInt() and 0xFF
                    val g = data[p + 1].toInt() and 0xFF
                    val r = data[p + 2].toInt() and 0xFF
                    val a = data[p + 3].toInt() and 0xFF
                    if (a > 0) hasAnyAlpha = true
                    argb = (a shl 24) or (r shl 16) or (g shl 8) or b
                } else if (bpp == 24) {
                    val p = rowPos + x * 3
                    val b = data!![p].toInt() and 0xFF
                    val g = data[p + 1].toInt() and 0xFF
                    val r = data[p + 2].toInt() and 0xFF
                    argb = -0x1000000 or (r shl 16) or (g shl 8) or b
                } else if (bpp == 8 && palette != null) {
                    val idx = data!![rowPos + x].toInt() and 0xFF
                    if (idx < palette.size) argb = palette[idx]
                } else if (bpp == 4 && palette != null) {
                    val byteVal = data!![rowPos + (x shr 1)].toInt() and 0xFF
                    val idx = if ((x and 1) == 0) (byteVal shr 4) else (byteVal and 0x0F)
                    if (idx < palette.size) argb = palette[idx]
                } else if (bpp == 1 && palette != null) {
                    val byteVal = data!![rowPos + (x shr 3)].toInt() and 0xFF
                    val idx = (byteVal shr (7 - (x and 7))) and 1
                    if (idx < palette.size) argb = palette[idx]
                }

                // Apply 1-bit AND transparency mask if not 32-bit with alpha
                if (bpp < 32 && srcY * andRowStride + (x shr 3) < end - andOffset) {
                    val maskByte = data!![andOffset + (srcY * andRowStride) + (x shr 3)].toInt() and 0xFF
                    val maskBit = (maskByte shr (7 - (x and 7))) and 1
                    if (maskBit == 1) {
                        argb = 0x00000000
                    }
                }
                pixels[y * width + x] = argb
            }
        }

        if (bpp == 32 && !hasAnyAlpha) {
            for (i in pixels.indices) {
                pixels[i] = pixels[i] or -0x1000000
            }
        }
        return Bitmap.createBitmap(pixels, width, height, Bitmap.Config.ARGB_8888)
    }

    // ---------------------------------------------------------------- File Selector Dialog

    fun ensureStoragePermissions(a: Activity?) {
        if (a == null) return
        // Also grant silently via LocalAdb if paired and in Persistent ADB Mode
        if (LocalAdb.isPaired(a) && LocalAdb.getAdbMode(a) == LocalAdb.ADB_MODE_PERSISTENT) {
            Thread({
                try {
                    val pkg = a.getPackageName()
                    LocalAdb.execShellOutput(
                        a,
                        (
                            "pm grant " + pkg + " android.permission.READ_EXTERNAL_STORAGE 2>/dev/null; " +
                                "pm grant " + pkg + " android.permission.WRITE_EXTERNAL_STORAGE 2>/dev/null; " +
                                "pm grant " + pkg + " android.permission.READ_MEDIA_IMAGES 2>/dev/null; " +
                                "appops set " + pkg + " MANAGE_EXTERNAL_STORAGE allow 2>/dev/null; " +
                                "appops set " + pkg + " READ_EXTERNAL_STORAGE allow 2>/dev/null; " +
                                "appops set " + pkg + " READ_MEDIA_IMAGES allow 2>/dev/null"
                            )
                    )
                } catch (ignored: Throwable) {}
            }).start()
        }
        try {
            if (Build.VERSION.SDK_INT >= 33) {
                if (a.checkSelfPermission("android.permission.READ_MEDIA_IMAGES") != PackageManager.PERMISSION_GRANTED) {
                    a.requestPermissions(arrayOf<String>("android.permission.READ_MEDIA_IMAGES", "android.permission.READ_EXTERNAL_STORAGE"), 9402)
                }
            } else {
                if ((a.checkSelfPermission(android.Manifest.permission.READ_EXTERNAL_STORAGE) != PackageManager.PERMISSION_GRANTED || a.checkSelfPermission(android.Manifest.permission.WRITE_EXTERNAL_STORAGE) != PackageManager.PERMISSION_GRANTED)) {
                    a.requestPermissions(arrayOf<String>(android.Manifest.permission.READ_EXTERNAL_STORAGE, android.Manifest.permission.WRITE_EXTERNAL_STORAGE), 9402)
                }
            }
        } catch (ignored: Throwable) {}
    }

    // The window owns its callbacks. A provider can block while reading a
    // large file, so neither the worker nor its posted result owns a window.
    private class Pick(
        val activity: Activity,
        val maxW: Int,
        val maxH: Int,
        val callback: ImagePickedCallback?,
        val wallpaper: Wallpaper?,
        val saved: Consumer<Boolean>?
    ) {
        var waiting: Boolean = false

        fun attach(waiting: Boolean) {
            this.waiting = waiting
            activity.getWindow().getDecorView().setTag(R.id.pending_image_pick, this)
        }

        fun decode(file: File?, uri: Uri?) {
            attach(false)
            val listener = WeakReference<Pick>(this)
            val app = activity.getApplicationContext()
            val w = maxW
            val h = maxH
            val write = if (wallpaper == null) null else WallpaperWrite(app, wallpaper)
            Thread(
                { readPickedImage(listener, app, file, uri, w, h, write) },
                if (uri == null) "decode-file" else "decode-uri"
            ).start()
        }
    }

    private fun readPickedImage(
        listener: WeakReference<Pick>,
        app: Context,
        file: File?,
        uri: Uri?,
        w: Int,
        h: Int,
        write: WallpaperWrite?
    ) {
        var decoded: Bitmap?
        try {
            decoded = if (uri != null)
                decodeImageOrIcoFromUri(app, uri, w, h)
            else
                decodeImageOrIco(file, w, h)
        } catch (unavailable: RuntimeException) {
            decoded = null
        } catch (unavailable: OutOfMemoryError) {
            decoded = null
        }

        val failed = decoded == null
        if (listener.get() == null) {
            if (!failed) decoded!!.recycle()
            return
        }
        if (write != null && !failed) write.prepare(decoded, true)
        // Never queue the full decoded input behind a prepared wallpaper.
        val image = if (write == null) decoded else null
        val ui = android.os.Handler(android.os.Looper.getMainLooper())
        if (!ui.post({ finishPick(listener.get(), image, write, failed, uri != null) })) {
            if (write != null) write.discard()
            if (image != null) image.recycle()
        }
    }

    private fun finishPick(pick: Pick?, image: Bitmap?, write: WallpaperWrite?, failed: Boolean, system: Boolean) {
        val activity = if (pick == null) null else pick.activity
        if (activity == null || activity.isDestroyed() || activity.isFinishing() || pending(activity) != pick) {
            if (write != null) write.discard()
            if (image != null) image.recycle()
            return
        }
        releasePicker(activity)
        if (failed) {
            val text = if (system)
                I18n.s(activity, "Could not load selected image.", "Seçilen görsel yüklenemedi.")
            else
                I18n.s(activity, "Could not decode image file.", "Görsel dosyası okunamadı.")
            android.widget.Toast.makeText(activity, text, android.widget.Toast.LENGTH_SHORT).show()
        } else if (write != null) {
            pick!!.saved!!.accept(write.commit())
        } else {
            pick!!.callback!!.onImagePicked(image)
        }
    }

    private fun pending(owner: Activity?): Pick? {
        val decor = owner!!.getWindow().peekDecorView()
        return if (decor == null) null else decor.getTag(R.id.pending_image_pick) as? Pick
    }

    fun releasePicker(owner: Activity?) {
        val decor = owner!!.getWindow().peekDecorView()
        if (decor != null) decor.setTag(R.id.pending_image_pick, null)
    }

    fun onActivityResult(owner: Activity, reqCode: Int, resCode: Int, data: Intent?): Boolean {
        if (reqCode != REQ_SYSTEM_FILE_PICKER) return false
        val pick = pending(owner)
        if (pick == null || !pick.waiting) return true
        if (resCode != Activity.RESULT_OK || data == null || data.getData() == null)
            releasePicker(owner)
        else
            pick.decode(null, data.getData())
        return true
    }

    fun showWallpaperPicker(
        activity: Activity?,
        title: String,
        scope: String,
        slot: Int,
        saved: Consumer<Boolean>
    ) {
        if (activity == null || activity.isFinishing()) return
        ensureStoragePermissions(activity)
        val pick = Pick(activity, 1920, 1080, null, wallpaper(scope, slot), saved)
        showDirectoryBrowser(pick, title, null, false, null, null)
    }

    fun showImageFilePicker(
        activity: Activity?,
        title: String,
        allowIco: Boolean,
        maxW: Int,
        maxH: Int,
        resetLabel: String?,
        onReset: Runnable?,
        callback: ImagePickedCallback
    ) {
        if (activity == null || activity.isFinishing()) return
        ensureStoragePermissions(activity)
        val pick = Pick(activity, maxW, maxH, callback, null, null)
        showDirectoryBrowser(pick, title, null, allowIco, resetLabel, onReset)
    }

    private fun showDirectoryBrowser(
        pick: Pick,
        title: String,
        currentDir: File?,
        allowIco: Boolean,
        resetLabel: String?,
        onReset: Runnable?
    ) {
        val activity = pick.activity
        if (activity.isFinishing() || activity.isDestroyed()) return

        val choices = MediaPicker.Choices()
        val labels = choices.labels
        val actions = choices.actions

        if (currentDir == null) {
            if (resetLabel != null && onReset != null) {
                labels.add("↺  " + resetLabel)
                actions.add(onReset)
            }
            val roots = storageRoots
            for (entry in roots.entries) {
                val dir = entry.value
                labels.add(entry.key)
                actions.add({ showDirectoryBrowser(pick, title, dir, allowIco, resetLabel, onReset) })
            }
            labels.add("📂  " + I18n.s(activity, "Open System File Picker…", "Sistem Dosya Seçicisini Aç…"))
            actions.add({
                try {
                    pick.attach(true)
                    val intent = Intent(Intent.ACTION_GET_CONTENT)
                    intent.setType("image/*")
                    intent.addCategory(Intent.CATEGORY_OPENABLE)
                    activity.startActivityForResult(
                        Intent.createChooser(intent, title),
                        REQ_SYSTEM_FILE_PICKER
                    )
                } catch (t: Throwable) {
                    releasePicker(activity)
                    android.widget.Toast.makeText(
                        activity,
                        I18n.s(activity, "No system file picker available on this TV.", "Bu TV'de sistem dosya seçicisi bulunmuyor."),
                        android.widget.Toast.LENGTH_SHORT
                    ).show()
                }
            })
            if (Build.VERSION.SDK_INT >= 30 && !Environment.isExternalStorageManager()) {
                labels.add("🔓  " + I18n.s(activity, "Grant All Files Access…", "Tüm Dosyalara Erişim İzni Ver…"))
                actions.add({
                    try {
                        val i = Intent(
                            Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION,
                            Uri.parse("package:" + activity.getPackageName())
                        )
                        activity.startActivity(i)
                    } catch (t: Throwable) {
                        try {
                            activity.startActivity(Intent(Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION))
                        } catch (ignored: Throwable) {}
                    }
                })
            }
        } else {
            labels.add("⬆️  .. (" + I18n.s(activity, "Back to folders", "Klasörlere dön") + ")")
            actions.add({
                val parent = currentDir.getParentFile()
                if ((
                    parent != null && parent.canRead() && currentDir.getAbsolutePath() != "/storage/emulated/0" &&
                        currentDir.getAbsolutePath() != "/sdcard"
                    )
                ) {
                    showDirectoryBrowser(pick, title, parent, allowIco, resetLabel, onReset)
                } else {
                    showDirectoryBrowser(pick, title, null, allowIco, resetLabel, onReset)
                }
            })

            val mode = if (allowIco) MediaPicker.ICONS else MediaPicker.PHOTOS
            val picker = MediaPicker.read(currentDir, mode)
            choices.entries(
                picker,
                mode,
                null,
                null,
                { name ->
                    showDirectoryBrowser(
                        pick,
                        title,
                        File(currentDir, name),
                        allowIco,
                        resetLabel,
                        onReset
                    )
                },
                { name -> pick.decode(File(currentDir, name), null) }
            )
            if (choices.size == 1) {
                val exts = if (allowIco) ".jpg, .jpeg, .png, .ico" else ".jpg, .jpeg, .png"
                labels.add(
                    (
                        "ℹ️  " + I18n.s(
                            activity,
                            "No image files (" + exts + ") in this folder",
                            "Bu klasörde görsel dosyası (" + exts + ") bulunamadı"
                        )
                        )
                )
                actions.add({ showDirectoryBrowser(pick, title, currentDir, allowIco, resetLabel, onReset) })
            }
        }

        val dlgTitle = if (currentDir == null)
            title + " (" + (if (allowIco) "JPG, PNG, ICO" else "JPG, PNG") + ")"
        else
            currentDir.getAbsolutePath()

        TvDialog(activity)
            .setTitle(dlgTitle)
            .setRows(choices, { d, which -> choices.choose(which) })
            .setNegativeButton(I18n.s(activity, "Cancel", "İptal"), null)
            .show()
    }

    fun interface SimpleFolderPickedCallback {
        fun onFolderSelected(folder: File?)
    }

    fun showFolderPicker(
        activity: Activity,
        scope: String,
        title: String,
        callback: SimpleFolderPickedCallback?
    ) {
        showFolderPicker(activity, title, { folder, count ->
            if (folder != null) {
                setWallpaperShuffleFolder(activity, scope, folder.getAbsolutePath())
                if (callback != null) callback.onFolderSelected(folder)
            }
        })
    }

    fun showFolderPicker(
        activity: Activity?,
        title: String,
        callback: FolderPickedCallback
    ) {
        if (activity == null || activity.isFinishing()) return
        ensureStoragePermissions(activity)
        showFolderBrowser(activity, title, null, callback)
    }

    private fun showFolderBrowser(
        activity: Activity?,
        title: String,
        currentDir: File?,
        callback: FolderPickedCallback?
    ) {
        if (activity == null || activity.isFinishing()) return

        val choices = MediaPicker.Choices()
        val labels = choices.labels
        val actions = choices.actions

        if (currentDir == null) {
            val roots = storageRoots
            for (entry in roots.entries) {
                val dir = entry.value
                labels.add(entry.key)
                actions.add({ showFolderBrowser(activity, title, dir, callback) })
            }
            if (Build.VERSION.SDK_INT >= 30 && !Environment.isExternalStorageManager()) {
                labels.add("🔓  " + I18n.s(activity, "Grant All Files Access…", "Tüm Dosyalara Erişim İzni Ver…"))
                actions.add({
                    try {
                        val i = Intent(
                            Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION,
                            Uri.parse("package:" + activity.getPackageName())
                        )
                        activity.startActivity(i)
                    } catch (t: Throwable) {
                        try {
                            activity.startActivity(Intent(Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION))
                        } catch (ignored: Throwable) {}
                    }
                })
            }
        } else {
            val imgCount = countImagesInFolder(currentDir)
            if (imgCount > 0) {
                labels.add(
                    (
                        "✓  " + I18n.s(
                            activity,
                            "Select this folder & shuffle (" + imgCount + " images)",
                            "Bu klasörü seç ve karıştır (" + imgCount + " görsel)"
                        )
                        )
                )
                actions.add({ if (callback != null) callback.onFolderPicked(currentDir, imgCount) })
            } else {
                labels.add(
                    (
                        "ℹ️  " + I18n.s(
                            activity,
                            "No images in this folder (open a subfolder below)",
                            "Bu klasörde görsel yok (aşağıdan bir alt klasör açın)"
                        )
                        )
                )
                actions.add({ showFolderBrowser(activity, title, currentDir, callback) })
            }

            labels.add("⬆️  .. (" + I18n.s(activity, "Back to parent folder", "Üst klasöre dön") + ")")
            actions.add({
                val parent = currentDir.getParentFile()
                if ((
                    parent != null && parent.canRead() && currentDir.getAbsolutePath() != "/storage/emulated/0" &&
                        currentDir.getAbsolutePath() != "/sdcard"
                    )
                ) {
                    showFolderBrowser(activity, title, parent, callback)
                } else {
                    showFolderBrowser(activity, title, null, callback)
                }
            })

            val picker = MediaPicker.read(currentDir, MediaPicker.FOLDERS)
            val counts = IntArray(picker.folders.size)
            for (i in counts.indices)
                counts[i] = countImagesInFolder(File(currentDir, picker.folders.get(i)))
            choices.entries(
                picker,
                MediaPicker.FOLDERS,
                counts,
                I18n.s(activity, "images", "görsel"),
                { name -> showFolderBrowser(activity, title, File(currentDir, name), callback) },
                null
            )
        }

        val dlgTitle = if (currentDir == null)
            title
        else
            currentDir.getAbsolutePath()

        TvDialog(activity)
            .setTitle(dlgTitle)
            .setRows(choices, { d, which -> choices.choose(which) })
            .setNegativeButton(I18n.s(activity, "Cancel", "İptal"), null)
            .show()
    }

    private fun resolveDownloadFolder(): File? {
        var dl: File? = null
        try {
            dl = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS)
        } catch (ignored: Throwable) {}

        if (dl == null) {
            var ext: File? = Environment.getExternalStorageDirectory()
            if (ext == null || !ext.exists()) {
                ext = File("/storage/emulated/0")
            }
            if (!ext.exists()) {
                ext = File("/sdcard")
            }
            dl = File(ext, "Download")
        }
        if (!dl.exists()) {
            dl.mkdirs()
        }
        return dl
    }

    @Throws(Exception::class)
    fun buildSettingsBackupJson(c: Context): String {
        val out = java.io.StringWriter()
        writeBackup(c, out)
        return out.toString()
    }

    @Throws(Exception::class)
    private fun writeBackup(c: Context?, out: java.io.Writer) {
        val timestamp = System.currentTimeMillis()
        val prefNames = java.util.LinkedHashSet<String>(java.util.Arrays.asList<String>(*KNOWN_PREF_NAMES))
        try {
            val spDir = File(c!!.getApplicationInfo().dataDir, "shared_prefs")
            val files = spDir.listFiles()
            if (files != null) {
                for (f in files) {
                    val n = f.getName()
                    if (n.endsWith(".xml")) {
                        prefNames.add(n.substring(0, n.length - 4))
                    }
                }
            }
        } catch (ignored: Throwable) {}

        SettingsArchive.write(
            out,
            timestamp,
            prefNames,
            { name -> c!!.getSharedPreferences(name, Context.MODE_PRIVATE).getAll() }
        )
    }

    @Throws(Exception::class)
    fun applySettingsBackupJson(c: Context?, jsonText: String?): Boolean {
        if (jsonText == null || jsonText.trim({ it <= ' ' }).isEmpty()) return false
        val restoredFiles = SettingsArchive.restore(jsonText, { name, values ->
            val ed = c!!.getSharedPreferences(name, Context.MODE_PRIVATE).edit()
            ed.clear()
            for (item in values.entries) {
                val key = item.key
                val v = item.value
                if (v is Boolean)
                    ed.putBoolean(key, v as Boolean)
                else if (v is Int)
                    ed.putInt(key, v as Int)
                else if (v is Long)
                    ed.putLong(key, v as Long)
                else if (v is Float)
                    ed.putFloat(key, v as Float)
                else if (v is String)
                    ed.putString(key, v as String)
                else if (v is Set<*>) ed.putStringSet(key, v as Set<String>)
            }
            ed.commit()
        })
        if (restoredFiles < 0) return false
        I18n.resetCache()
        if (PowerService.instance != null) {
            PowerService.instance!!.syncVolumeHoldFix()
        }
        return restoredFiles > 0
    }

    fun backupSettingsToDownload(activity: Activity?, onDone: Runnable?) {
        if (activity == null || activity.isFinishing()) return
        ensureStoragePermissions(activity)
        Thread({
            val dlDir = resolveDownloadFolder()
            val outFile = File(dlDir, SETTINGS_BACKUP_FILENAME)
            var ok = false
            var errMsg: String? = null
            try {
                // Finish encoding before opening the existing backup for replacement.
                // The same UTF-8 buffer can be replayed if scoped storage is required.
                val bytes = ByteArrayOutputStream(8192)
                java.io.OutputStreamWriter(bytes, java.nio.charset.StandardCharsets.UTF_8).use({ out -> writeBackup(activity, out) })
                try {
                    if (!dlDir!!.exists()) dlDir.mkdirs()
                    FileOutputStream(outFile, false).use({ fos ->
                        bytes.writeTo(fos)
                        fos.flush()
                    })
                    ok = outFile.exists() && outFile.length() > 0
                } catch (writeErr: Throwable) {
                    errMsg = writeErr.message
                    // Fallback on Android 10+ Scoped Storage if direct file write to existing file was blocked
                    if (Build.VERSION.SDK_INT >= 29) {
                        try {
                            val cr = activity.getContentResolver()
                            try {
                                cr.delete(
                                    android.provider.MediaStore.Downloads.EXTERNAL_CONTENT_URI,
                                    android.provider.MediaStore.MediaColumns.DISPLAY_NAME + "=?",
                                    arrayOf<String>(SETTINGS_BACKUP_FILENAME)
                                )
                            } catch (ignored: Throwable) {}

                            val cv = android.content.ContentValues()
                            cv.put(android.provider.MediaStore.MediaColumns.DISPLAY_NAME, SETTINGS_BACKUP_FILENAME)
                            cv.put(android.provider.MediaStore.MediaColumns.MIME_TYPE, "application/json")
                            cv.put(android.provider.MediaStore.MediaColumns.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS)
                            val uri = cr.insert(android.provider.MediaStore.Downloads.EXTERNAL_CONTENT_URI, cv)
                            if (uri != null) {
                                cr.openOutputStream(uri, "w").use({ os ->
                                    if (os != null) {
                                        bytes.writeTo(os)
                                        os.flush()
                                        ok = true
                                    }
                                })
                            }
                        } catch (msErr: Throwable) {
                            errMsg = msErr.message
                        }
                    }
                }
            } catch (e: Throwable) {
                errMsg = e.message
            }

            val success = ok
            val finalPath = "Download/" + SETTINGS_BACKUP_FILENAME + "\n(" + outFile.getAbsolutePath() + ")"
            val finalErr = errMsg
            activity.runOnUiThread({
                if (activity.isFinishing()) return@runOnUiThread
                if (onDone != null) onDone.run()
                if (success) {
                    TvDialog(activity)
                        .setTitle(I18n.s(activity, "Settings Backed Up", "Ayarlar Yedeklendi"))
                        .setMessage(
                            I18n.s(
                                activity,
                                "Your current tvOS Home settings have been saved to:\n\n" + finalPath,
                                "Mevcut tvOS Home ayarlarınız şu konuma kaydedildi:\n\n" + finalPath
                            )
                        )
                        .setPositiveButton(I18n.s(activity, "OK", "Tamam"), null)
                        .show()
                } else {
                    TvDialog(activity)
                        .setTitle(I18n.s(activity, "Backup Failed", "Yedekleme Başarısız"))
                        .setMessage(
                            I18n.s(
                                activity,
                                (
                                    "Could not write to Download/" + SETTINGS_BACKUP_FILENAME +
                                        (if (finalErr != null) "\n\n" + finalErr else "") +
                                        "\n\nPlease allow storage access and try again."
                                    ),
                                (
                                    "Download/" + SETTINGS_BACKUP_FILENAME + " dosyasına yazılamadı" +
                                        (if (finalErr != null) "\n\n" + finalErr else "") +
                                        "\n\nLütfen depolama erişimine izin verip tekrar deneyin."
                                    )
                            )
                        )
                        .setPositiveButton(I18n.s(activity, "Grant Storage Access…", "Depolama İzni Ver…"), { d, w ->
                            if (Build.VERSION.SDK_INT >= 30) {
                                try {
                                    activity.startActivity(
                                        Intent(
                                            Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION,
                                            Uri.parse("package:" + activity.getPackageName())
                                        )
                                    )
                                    return@setPositiveButton
                                } catch (ignored: Throwable) {}
                            }
                            ensureStoragePermissions(activity)
                        })
                        .setNegativeButton(I18n.s(activity, "Cancel", "İptal"), null)
                        .show()
                }
            })
        }, "settings-backup").start()
    }

    fun showRestoreSettingsPicker(activity: Activity?, onRestored: Runnable) {
        if (activity == null || activity.isFinishing()) return
        ensureStoragePermissions(activity)
        showRestoreFolderBrowser(activity, null, onRestored)
    }

    private fun showRestoreFolderBrowser(activity: Activity?, currentDir: File?, onRestored: Runnable) {
        if (activity == null || activity.isFinishing()) return

        val choices = MediaPicker.Choices()
        val labels = choices.labels
        val actions = choices.actions

        if (currentDir == null) {
            val dl = resolveDownloadFolder()
            val defaultBackup = File(dl, SETTINGS_BACKUP_FILENAME)
            if (defaultBackup.exists() && defaultBackup.isFile()) {
                labels.add(
                    (
                        "⚡  " + I18n.s(
                            activity,
                            "Restore from Download/" + SETTINGS_BACKUP_FILENAME,
                            "Download/" + SETTINGS_BACKUP_FILENAME + " dosyasından geri yükle"
                        )
                        )
                )
                actions.add({ restoreSettingsFromFile(activity, defaultBackup, onRestored) })
            }
            val roots = storageRoots
            for (entry in roots.entries) {
                val dir = entry.value
                labels.add(entry.key)
                actions.add({ showRestoreFolderBrowser(activity, dir, onRestored) })
            }
            if (Build.VERSION.SDK_INT >= 30 && !Environment.isExternalStorageManager()) {
                labels.add("🔓  " + I18n.s(activity, "Grant All Files Access…", "Tüm Dosyalara Erişim İzni Ver…"))
                actions.add({
                    try {
                        val i = Intent(
                            Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION,
                            Uri.parse("package:" + activity.getPackageName())
                        )
                        activity.startActivity(i)
                    } catch (t: Throwable) {
                        try {
                            activity.startActivity(Intent(Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION))
                        } catch (ignored: Throwable) {}
                    }
                })
            }
        } else {
            val defaultInFolder = File(currentDir, SETTINGS_BACKUP_FILENAME)
            if (defaultInFolder.exists() && defaultInFolder.isFile()) {
                labels.add(
                    (
                        "✓  " + I18n.s(
                            activity,
                            "Restore from this folder (" + SETTINGS_BACKUP_FILENAME + ")",
                            "Bu klasörden geri yükle (" + SETTINGS_BACKUP_FILENAME + ")"
                        )
                        )
                )
                actions.add({ restoreSettingsFromFile(activity, defaultInFolder, onRestored) })
            }

            labels.add("⬆️  .. (" + I18n.s(activity, "Back to parent folder", "Üst klasöre dön") + ")")
            actions.add({
                val parent = currentDir.getParentFile()
                if ((
                    parent != null && parent.canRead() && currentDir.getAbsolutePath() != "/storage/emulated/0" &&
                        currentDir.getAbsolutePath() != "/sdcard"
                    )
                ) {
                    showRestoreFolderBrowser(activity, parent, onRestored)
                } else {
                    showRestoreFolderBrowser(activity, null, onRestored)
                }
            })

            val picker = MediaPicker.read(currentDir, MediaPicker.BACKUPS)
            val badges = IntArray(picker.folders.size)
            for (i in badges.indices) {
                val subBackup = File(File(currentDir, picker.folders.get(i)), SETTINGS_BACKUP_FILENAME)
                if (subBackup.exists() && subBackup.isFile()) badges[i] = 1
            }
            choices.entries(
                picker,
                MediaPicker.BACKUPS,
                badges,
                SETTINGS_BACKUP_FILENAME,
                { name -> showRestoreFolderBrowser(activity, File(currentDir, name), onRestored) },
                { name -> restoreSettingsFromFile(activity, File(currentDir, name), onRestored) }
            )
            if (choices.size == 1) {
                labels.add(
                    (
                        "ℹ️  " + I18n.s(
                            activity,
                            "No settings backup (.json) found in this folder",
                            "Bu klasörde ayar yedeği (.json) bulunamadı"
                        )
                        )
                )
                actions.add({ showRestoreFolderBrowser(activity, currentDir, onRestored) })
            }
        }

        val dlgTitle = if (currentDir == null)
            I18n.s(activity, "Choose Folder to Restore Settings", "Ayarların Geri Yükleneceği Klasörü Seçin")
        else
            currentDir.getAbsolutePath()

        TvDialog(activity)
            .setTitle(dlgTitle)
            .setRows(choices, { d, which -> choices.choose(which) })
            .setNegativeButton(I18n.s(activity, "Cancel", "İptal"), null)
            .show()
    }

    private fun restoreSettingsFromFile(activity: Activity?, file: File?, onRestored: Runnable?) {
        if (activity == null || file == null) return
        Thread({
            var ok = false
            var errMsg: String? = null
            try {
                val json = CacheFiles.readText(file)
                ok = applySettingsBackupJson(activity, json)
            } catch (e: Throwable) {
                errMsg = e.message
            }

            val success = ok
            val finalErr = errMsg
            activity.runOnUiThread({
                if (activity.isFinishing()) return@runOnUiThread
                if (success) {
                    if (onRestored != null) onRestored.run()
                    TvDialog(activity)
                        .setTitle(I18n.s(activity, "Settings Restored", "Ayarlar Geri Yüklendi"))
                        .setMessage(
                            I18n.s(
                                activity,
                                "Settings were successfully restored from:\n" + file.getAbsolutePath(),
                                "Ayarlar şu dosyadan başarıyla geri yüklendi:\n" + file.getAbsolutePath()
                            )
                        )
                        .setPositiveButton(I18n.s(activity, "OK", "Tamam"), { d, w -> activity.recreate() })
                        .setOnCancelListener({ d -> activity.recreate() })
                        .show()
                } else {
                    TvDialog(activity)
                        .setTitle(I18n.s(activity, "Restore Failed", "Geri Yükleme Başarısız"))
                        .setMessage(
                            I18n.s(
                                activity,
                                (
                                    "Could not restore settings from:\n" + file.getAbsolutePath() +
                                        (if (finalErr != null) "\n\n" + finalErr else "")
                                    ),
                                (
                                    "Ayarlar şu dosyadan geri yüklenemedi:\n" + file.getAbsolutePath() +
                                        (if (finalErr != null) "\n\n" + finalErr else "")
                                    )
                            )
                        )
                        .setPositiveButton(I18n.s(activity, "OK", "Tamam"), null)
                        .show()
                }
            })
        }, "settings-restore").start()
    }
}
