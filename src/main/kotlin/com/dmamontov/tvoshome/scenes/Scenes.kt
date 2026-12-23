// Ported to Kotlin and modified by dmamontov for tvOS Home.
package com.dmamontov.tvoshome

import android.animation.ValueAnimator
import android.content.Context
import android.content.SharedPreferences
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.BitmapShader
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ColorMatrix
import android.graphics.ColorMatrixColorFilter
import android.graphics.LinearGradient
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.PorterDuff
import android.graphics.PorterDuffXfermode
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Shader
import android.os.Handler
import android.os.Looper
import android.text.TextPaint
import android.view.View
import java.io.InputStream
import java.lang.ref.WeakReference
import java.util.ArrayList
import java.util.Arrays

/**
 * Couch-TV multi-layer background scenes with giant refractive glass clock,
 * foreground depth cutouts (mountains, volcano, fog hills, rainforest canopy),
 * waterline reflection, date/weather header, and Look & Scenes settings state.
 */
object Scenes {
    // On Android 7 bitmap pixels share the Java heap. Keep the full Home frame,
    // but skip the optional series of tinted copies on small heaps.
    internal val compactBitmaps = android.os.Build.VERSION.SDK_INT < 26 &&
        Runtime.getRuntime().maxMemory() <= 96L * 1024 * 1024


    const val LOOK_SCENES: String = "scenes"
    const val LOOK_CLASSIC: String = "classic"
    const val CUSTOM_ID: String = "custom"
    const val MAX_CUSTOM_SCENES: Int = 5
    val CUSTOM_IDS: Array<String> = arrayOf<String>("custom", "custom_2", "custom_3", "custom_4", "custom_5")
    const val FOLDER_SHUFFLE_ID: String = "folder_shuffle"
    const val LOCK_CUSTOM_ID: String = "lock_custom"
    const val LOCK_FOLDER_SHUFFLE_ID: String = "lock_folder_shuffle"
    const val CLOCK_POS_LEFT: String = "left"
    const val CLOCK_POS_CENTER: String = "center"
    const val CLOCK_POS_RIGHT: String = "right"
    val CLOCK_POSITIONS: Array<String> = arrayOf<String>(CLOCK_POS_LEFT, CLOCK_POS_CENTER, CLOCK_POS_RIGHT)

    const val CLOCK_STYLE_DUO: String = "duo"
    const val CLOCK_STYLE_ROUNDED: String = "rounded"
    const val CLOCK_STYLE_TALL: String = "tall"
    val CLOCK_STYLES: Array<String> = arrayOf<String>(CLOCK_STYLE_DUO, CLOCK_STYLE_ROUNDED, CLOCK_STYLE_TALL)

    val STAY_OPTIONS: IntArray = intArrayOf(10, 15, 20, 30, 45, 60, 120)
    val LOCK_IDLE_OPTIONS: IntArray = intArrayOf(0, 2, 5, 10, 15, 30, 60)

    val ALL: Array<Spec> = arrayOf<Spec>(
        Spec(
            "night", "Night", "Gece",
            "backgrounds/scene-night.jpg", "backgrounds/scene-night-glass.jpg", "backgrounds/scene-night-fg.webp",
            false, false, false,
            62f, 178f, 0f,
            42f, 0f, false
        ),
        Spec(
            "golden", "Golden hour", "Altın saat",
            "backgrounds/scene-golden.jpg", "backgrounds/scene-golden-glass.jpg", "backgrounds/scene-golden-fg.webp",
            false, false, false,
            76f, 195f, 0f,
            53f, 0f, false
        ),
        Spec(
            "water", "Waterline", "Su çizgisi",
            "backgrounds/scene-water.jpg", "backgrounds/scene-water-glass.jpg", null,
            true, false, false,
            134f, 210f, 0f,
            108f, 0f, false
        ),
        Spec(
            "fog", "Fog", "Sis",
            "backgrounds/scene-fog.jpg", "backgrounds/scene-fog-glass.jpg", "backgrounds/scene-fog-fg.webp",
            false, true, true,
            86f, 235f, 48f,
            58f, 52f, true
        ),
        Spec(
            "dawn", "Rainforest dawn", "Yağmur ormanı şafağı",
            "backgrounds/scene-dawn.jpg", "backgrounds/scene-dawn-glass.jpg", "backgrounds/scene-dawn-fg.webp",
            false, false, false,
            115f, 200f, 0f,
            88f, 0f, false
        )
    )

    val CUSTOM_SPEC: Spec = Spec(
        CUSTOM_ID, "Custom", "Özel", null, null, null,
        false, false, false,
        68f, 190f, 48f,
        45f, 52f, false
    )

    val CUSTOM_SPECS: Array<Spec> = arrayOf<Spec>(CUSTOM_SPEC, Spec("custom_2", "Custom 2", "Özel 2", null, null, null, false, false, false, 68f, 190f, 48f, 45f, 52f, false), Spec("custom_3", "Custom 3", "Özel 3", null, null, null, false, false, false, 68f, 190f, 48f, 45f, 52f, false), Spec("custom_4", "Custom 4", "Özel 4", null, null, null, false, false, false, 68f, 190f, 48f, 45f, 52f, false), Spec("custom_5", "Custom 5", "Özel 5", null, null, null, false, false, false, 68f, 190f, 48f, 45f, 52f, false))

    val FOLDER_SHUFFLE_SPEC: Spec = Spec(
        FOLDER_SHUFFLE_ID, "Folder Shuffle", "Klasör Karıştırma", null, null, null,
        false, false, false,
        68f, 190f, 48f,
        45f, 52f, false
    )

    val LOCK_CUSTOM_SPEC: Spec = Spec(
        LOCK_CUSTOM_ID, "Custom Lock Image", "Özel Kilit Görseli", null, null, null,
        false, false, false,
        68f, 190f, 48f,
        45f, 52f, false
    )

    val LOCK_FOLDER_SHUFFLE_SPEC: Spec = Spec(
        LOCK_FOLDER_SHUFFLE_ID, "Folder Shuffle", "Klasör Karıştırma", null, null, null,
        false, false, false,
        68f, 190f, 48f,
        45f, 52f, false
    )

    val CLASSIC_GRADIENTS: Array<Array<String>> = arrayOf<Array<String>>(arrayOf<String>("grad:aurora", "Aurora", "Kuzey Işığı"), arrayOf<String>("grad:midnight", "Midnight", "Gece Yarısı"), arrayOf<String>("grad:ocean", "Ocean", "Okyanus"), arrayOf<String>("grad:sunset", "Sunset", "Gün Batımı"), arrayOf<String>("grad:graphite", "Graphite", "Grafit"))

    val CLASSIC_PHOTOS: Array<Array<String>> = arrayOf<Array<String>>(arrayOf<String>("tessellated-pavement.jpg", "Tessellated Pavement", "Mozaik Kıyı"), arrayOf<String>("grose-valley.jpg", "Grose Valley", "Grose Vadisi"), arrayOf<String>("albury-storm.jpg", "Albury Storm", "Albury Fırtınası"), arrayOf<String>("aresquiers-beach.jpg", "Aresquiers Beach", "Aresquiers Plajı"), arrayOf<String>("vang-vieng-sunset.jpg", "Vang Vieng Sunset", "Vang Vieng Gün Batımı"))

    // ─── Lock Screen Settings (Wallpapers, Clock Position, Idle Timer) ──────

    val allLockSceneCandidates: List<String>
        get() {
            val all = ArrayList<String>()
            for (s in ALL) all.add(s.id)
            for (row in CLASSIC_PHOTOS) all.add("photo:" + row[0])
            for (row in CLASSIC_GRADIENTS) all.add(row[0])
            for (cid in CUSTOM_IDS) all.add(cid)
            all.add(LOCK_CUSTOM_ID)
            all.add(LOCK_FOLDER_SHUFFLE_ID)
            return all
        }

    class Spec(
        val id: String,
        val nameEn: String,
        val nameTr: String,
        val bgAsset: String?,
        val glassAsset: String?,
        val fgAsset: String?, // null for water (uses waterline reflection instead)
        val waterSplit: Boolean,
        val leftAlign: Boolean,
        val darkClock: Boolean,
        val clockTopU: Float,
        val clockSizeU: Float,
        val clockLeftU: Float,
        val dateTopU: Float,
        val dateLeftU: Float,
        val darkDate: Boolean
    ) {

        fun title(c: Context): String {
            return I18n.s(c, nameEn, nameTr)
        }
    }

    fun customId(slot: Int): String {
        val s = Math.max(1, Math.min(MAX_CUSTOM_SCENES, slot))
        return CUSTOM_IDS[s - 1]
    }

    fun customSlotFromId(id: String?): Int {
        if (id == null) return 0
        for (i in CUSTOM_IDS.indices) {
            if (CUSTOM_IDS[i] == id) return i + 1
        }
        return 0
    }

    fun isCustomId(id: String?): Boolean {
        if (id == null) return false
        val base = baseSceneId(id)
        return (
            customSlotFromId(base) > 0 ||
                FOLDER_SHUFFLE_ID == base ||
                LOCK_CUSTOM_ID == base ||
                LOCK_FOLDER_SHUFFLE_ID == base ||
                base!!.startsWith("photo:") ||
                base.startsWith("grad:")
            )
    }

    fun baseSceneId(id: String?): String? {
        if (id == null) return ""
        val hash = id.indexOf('#')
        return if (hash >= 0) id.substring(0, hash) else id
    }

    fun byId(rawId: String?): Spec {
        val id = baseSceneId(rawId)
        val cSlot = customSlotFromId(id)
        if (cSlot > 0) return CUSTOM_SPECS[cSlot - 1]
        if (FOLDER_SHUFFLE_ID == id) return FOLDER_SHUFFLE_SPEC
        if (LOCK_CUSTOM_ID == id) return LOCK_CUSTOM_SPEC
        if (LOCK_FOLDER_SHUFFLE_ID == id) return LOCK_FOLDER_SHUFFLE_SPEC
        if (id!!.startsWith("photo:")) {
            val file = id.substring("photo:".length)
            for (row in CLASSIC_PHOTOS) {
                if (row[0] == file) {
                    return Spec(
                        id, row[1], row[2], "backgrounds/" + file, null, null,
                        false, false, false, 68f, 190f, 48f, 45f, 52f, false
                    )
                }
            }
        }
        if (id.startsWith("grad:")) {
            for (row in CLASSIC_GRADIENTS) {
                if (row[0] == id) {
                    return Spec(
                        id, row[1], row[2], null, null, null,
                        false, false, false, 68f, 190f, 48f, 45f, 52f, false
                    )
                }
            }
        }
        for (s in ALL) {
            if (s.id == id) return s
        }
        return ALL[0]
    }

    fun createGradientBitmap(gradId: String?, w: Int, h: Int): Bitmap {
        val cols: IntArray
        if ("grad:midnight" == gradId) {
            cols = intArrayOf(-0xf8f7f1, -0xf1ecda, -0xf9f8f5)
        } else if ("grad:ocean" == gradId) {
            cols = intArrayOf(-0xfae7dc, -0xf4cab3, -0xf8e4d5)
        } else if ("grad:sunset" == gradId) {
            cols = intArrayOf(-0xdcf1dc, -0xc1e7d8, -0xeaf1e2)
        } else if ("grad:graphite" == gradId) {
            cols = intArrayOf(-0xebeae7, -0xdddbd5, -0xf2f1ef)
        } else {
            cols = intArrayOf(-0xf1e9d7, -0xe1eacb, -0xf4e3d8)
        }
        val bmp = Bitmap.createBitmap(Math.max(64, w), Math.max(64, h), Bitmap.Config.ARGB_8888)
        val cv = Canvas(bmp)
        val p = Paint(Paint.ANTI_ALIAS_FLAG)
        p.setShader(LinearGradient(0f, 0f, w.toFloat(), h.toFloat(), cols, floatArrayOf(0f, 0.52f, 1f), Shader.TileMode.CLAMP))
        cv.drawRect(0f, 0f, w.toFloat(), h.toFloat(), p)
        return bmp
    }

    private fun prefs(c: Context?): SharedPreferences {
        return c!!.getSharedPreferences("settings", Context.MODE_PRIVATE)
    }

    fun getLook(c: Context): String {
        return prefs(c).getString("look_mode", LOOK_SCENES) ?: LOOK_SCENES
    }

    fun isScenesLook(c: Context): Boolean {
        return LOOK_SCENES == getLook(c)
    }

    fun setLook(c: Context, look: String) {
        prefs(c).edit().putString("look_mode", if (LOOK_CLASSIC == look) LOOK_CLASSIC else LOOK_SCENES).apply()
    }

    fun getDockScalePercent(c: Context?): Int {
        if (c == null) return 100
        val pct = prefs(c).getInt("dock_scale_pct", 100)
        return Math.max(50, Math.min(150, pct))
    }

    fun setDockScalePercent(c: Context?, pct: Int) {
        if (c == null) return
        val clamped = Math.max(50, Math.min(150, pct))
        prefs(c).edit().putInt("dock_scale_pct", clamped).putInt("dock_columns", 0).apply()
    }

    // Zero means manual scaling. Preserve custom percentages from older builds.
    fun getDockColumns(c: Context): Int {
        val count = prefs(c).getInt("dock_columns", -1)
        if (count == 0 || (count >= TvGrid.MIN_DOCK_COLUMNS && count <= TvGrid.MAX_DOCK_COLUMNS)) {
            return count
        }
        return if (getDockScalePercent(c) == 100) TvGrid.HOME_COLUMNS else 0
    }

    fun setDockColumns(c: Context, count: Int) {
        if (count < TvGrid.MIN_DOCK_COLUMNS || count > TvGrid.MAX_DOCK_COLUMNS) return
        prefs(c).edit().putInt("dock_columns", count).apply()
    }

    fun dockGrid(c: Context, width: Int, unit: Float): TvGrid? {
        val columns = getDockColumns(c)
        return if (columns == 0)
            TvGrid.apps(width, unit, getDockScalePercent(c) / 100f)
        else
            TvGrid.forColumns(width, unit, columns)
    }

    private object Catalog {
        val REQUIRED: Int = ALL.size + CUSTOM_IDS.size + 1
        val KEYS: Array<String> = keys()
        val PACKED: String? = CatalogOrder.pack(KEYS)

        private fun keys(): Array<String> {
            val ids = ArrayList<String>()
            for (scene in ALL) ids.add(scene.id)
            java.util.Collections.addAll<String>(ids, *CUSTOM_IDS)
            ids.add(FOLDER_SHUFFLE_ID)
            ids.add(LOCK_CUSTOM_ID)
            ids.add(LOCK_FOLDER_SHUFFLE_ID)
            for (photo in CLASSIC_PHOTOS) ids.add("photo:" + photo[0])
            for (gradient in CLASSIC_GRADIENTS) ids.add(gradient[0])
            return ids.toArray<String>(arrayOfNulls<String>(0))
        }

        fun resolve(raw: String?, defaults: Int): MutableList<String> {
            val indices = CatalogOrder.scenes(KEYS, PACKED, raw!!, null, defaults)
            val out = ArrayList<String>(if (indices == null) 10 else indices.size)
            if (indices != null) {
                for (i in indices) out.add(KEYS[i])
            } else {
                // Preserve lock candidates from external sources and older versions.
                for (part in raw.split((",").toRegex()).dropLastWhile({ it.isEmpty() }).toTypedArray()) {
                    val id = part.trim({ it <= ' ' })
                    if (!id.isEmpty() && !out.contains(id)) out.add(id)
                }
            }
            return out
        }
    }

    private fun savedSceneOrder(c: Context): String {
        return prefs(c).getString("scene_order", "night,golden,water,fog,dawn,custom,custom_2,custom_3,custom_4,custom_5,folder_shuffle") ?: "night,golden,water,fog,dawn,custom,custom_2,custom_3,custom_4,custom_5,folder_shuffle"
    }

    fun getSceneOrder(c: Context): List<String> {
        return Catalog.resolve(savedSceneOrder(c), Catalog.REQUIRED)
    }

    fun setSceneOrder(c: Context, order: List<String>) {
        prefs(c).edit().putString("scene_order", CatalogOrder.save(order)).apply()
    }

    fun moveScene(c: Context, id: String, delta: Int): Boolean {
        val order = CatalogOrder.moveScene(
            Catalog.KEYS,
            Catalog.PACKED,
            savedSceneOrder(c),
            Catalog.REQUIRED,
            id,
            CUSTOM_ID,
            delta
        )
        if (order == null) return false
        prefs(c).edit().putString("scene_order", order).apply()
        return true
    }

    fun getEnabledSceneIds(c: Context): List<String> {
        val raw = prefs(c).getString("scene_enabled", "night,golden,water,fog,dawn")
        val indices = CatalogOrder.scenes(Catalog.KEYS, Catalog.PACKED, savedSceneOrder(c), raw, Catalog.REQUIRED)
        val enabled = ArrayList<String>(Math.max(1, indices!!.size))
        for (index in indices) {
            val p = Catalog.KEYS[index]
            val cSlot = customSlotFromId(p)
            if (cSlot > 0 && !CustomMedia.hasCustomSceneWallpaper(c, cSlot)) {
                continue
            }
            if (FOLDER_SHUFFLE_ID == p && !CustomMedia.hasWallpaperShuffleFolder(c, CustomMedia.SCOPE_SCENE)) {
                continue
            }
            enabled.add(p)
        }
        if (enabled.isEmpty()) enabled.add("night")
        return enabled
    }

    fun isSceneEnabled(c: Context, id: String): Boolean {
        val cSlot = customSlotFromId(id)
        if (cSlot > 0 && !CustomMedia.hasCustomSceneWallpaper(c, cSlot)) return false
        if (FOLDER_SHUFFLE_ID == id && !CustomMedia.hasWallpaperShuffleFolder(c, CustomMedia.SCOPE_SCENE)) return false
        return getEnabledSceneIds(c).contains(id)
    }

    fun isAnyCustomSceneEnabled(c: Context): Boolean {
        val enabled = getEnabledSceneIds(c)
        for (cid in CUSTOM_IDS) {
            if (enabled.contains(cid)) return true
        }
        return enabled.contains(FOLDER_SHUFFLE_ID)
    }

    private fun changeSelection(c: Context, lock: Boolean, id: String, action: Int): Boolean {
        val enabled = if (lock) getEnabledLockSceneIds(c) else getEnabledSceneIds(c)
        val value = CatalogOrder.edit(enabled, action, id, null, 0)
        if (value == null) return false
        val edit = prefs(c).edit()
        if (action == CatalogOrder.ENABLE) edit.putString(if (lock) "prefer_lock_scene_id" else "prefer_scene_id", id)
        edit.putString(if (lock) "lock_scene_enabled" else "scene_enabled", value).apply()
        return true
    }

    fun enableFolderShuffleScene(c: Context, enable: Boolean) {
        changeSelection(c, false, FOLDER_SHUFFLE_ID, if (enable) CatalogOrder.ENABLE else CatalogOrder.DISABLE)
    }

    fun enableCustomScene(c: Context, enable: Boolean) {
        enableCustomScene(c, 1, enable)
    }

    fun enableCustomScene(c: Context, slot: Int, enable: Boolean) {
        changeSelection(c, false, customId(slot), if (enable) CatalogOrder.ENABLE else CatalogOrder.DISABLE)
    }

    fun getCustomClockPos(c: Context): String {
        val pos = prefs(c).getString("custom_clock_pos", CLOCK_POS_CENTER)
        if (CLOCK_POS_LEFT == pos || CLOCK_POS_RIGHT == pos) return pos
        return CLOCK_POS_CENTER
    }

    fun setCustomClockPos(c: Context, pos: String) {
        prefs(c).edit().putString("custom_clock_pos", pos).apply()
    }

    fun cycleCustomClockPos(c: Context): String {
        val cur = getCustomClockPos(c)
        var next = CLOCK_POS_LEFT
        for (i in CLOCK_POSITIONS.indices) {
            if (CLOCK_POSITIONS[i] == cur) {
                next = CLOCK_POSITIONS[(i + 1) % CLOCK_POSITIONS.size]
                break
            }
        }
        setCustomClockPos(c, next)
        return next
    }

    fun customClockPosLabel(c: Context): String {
        val pos = getCustomClockPos(c)
        if (CLOCK_POS_LEFT == pos) return I18n.s(c, "Left", "Sol")
        if (CLOCK_POS_RIGHT == pos) return I18n.s(c, "Right", "Sağ")
        return I18n.s(c, "Center", "Orta")
    }

    /** Returns false if trying to disable the last remaining active scene. */
    fun toggleScene(c: Context, id: String): Boolean {
        return changeSelection(c, false, id, CatalogOrder.TOGGLE)
    }

    fun getEnabledLockSceneIds(c: Context): List<String> {
        val defaultLock = "night,golden,water,fog,dawn,photo:tessellated-pavement.jpg,photo:grose-valley.jpg,photo:albury-storm.jpg,photo:aresquiers-beach.jpg,photo:vang-vieng-sunset.jpg"
        val raw = prefs(c).getString("lock_scene_enabled", defaultLock)
        val enabled = Catalog.resolve(raw, -1)
        var kept = 0
        for (i in enabled.indices) {
            val p = enabled.get(i)
            val cSlot = customSlotFromId(p)
            if (cSlot > 0 && !CustomMedia.hasCustomSceneWallpaper(c, cSlot)) continue
            if (LOCK_CUSTOM_ID == p && !CustomMedia.hasCustomLockWallpaper(c)) continue
            if ((LOCK_FOLDER_SHUFFLE_ID == p && !CustomMedia.hasWallpaperShuffleFolder(c, CustomMedia.SCOPE_LOCK)))
                continue
            enabled.set(kept++, p)
        }
        while (enabled.size > kept) enabled.removeAt(enabled.size - 1)
        if (enabled.isEmpty()) enabled.add("night")
        return enabled
    }

    fun isLockSceneEnabled(c: Context, id: String): Boolean {
        val cSlot = customSlotFromId(id)
        if (cSlot > 0 && !CustomMedia.hasCustomSceneWallpaper(c, cSlot)) return false
        if (LOCK_CUSTOM_ID == id && !CustomMedia.hasCustomLockWallpaper(c)) return false
        if ((LOCK_FOLDER_SHUFFLE_ID == id && !CustomMedia.hasWallpaperShuffleFolder(c, CustomMedia.SCOPE_LOCK)))
            return false
        return getEnabledLockSceneIds(c).contains(id)
    }

    fun toggleLockScene(c: Context, id: String): Boolean {
        return changeSelection(c, true, id, CatalogOrder.TOGGLE)
    }

    fun enableLockScene(c: Context, id: String, enable: Boolean) {
        changeSelection(c, true, id, if (enable) CatalogOrder.ENABLE else CatalogOrder.DISABLE)
    }

    fun getLockClockPos(c: Context): String {
        val pos = prefs(c).getString("lock_clock_pos", CLOCK_POS_CENTER)
        if (CLOCK_POS_LEFT == pos || CLOCK_POS_RIGHT == pos) return pos
        return CLOCK_POS_CENTER
    }

    fun setLockClockPos(c: Context, pos: String) {
        prefs(c).edit().putString("lock_clock_pos", pos).apply()
    }

    fun cycleLockClockPos(c: Context): String {
        val cur = getLockClockPos(c)
        var next = CLOCK_POS_LEFT
        for (i in CLOCK_POSITIONS.indices) {
            if (CLOCK_POSITIONS[i] == cur) {
                next = CLOCK_POSITIONS[(i + 1) % CLOCK_POSITIONS.size]
                break
            }
        }
        setLockClockPos(c, next)
        return next
    }

    fun lockClockPosLabel(c: Context): String {
        val pos = getLockClockPos(c)
        if (CLOCK_POS_LEFT == pos) return I18n.s(c, "Left", "Sol")
        if (CLOCK_POS_RIGHT == pos) return I18n.s(c, "Right", "Sağ")
        return I18n.s(c, "Center", "Orta")
    }

    fun getLockIdleMinutes(c: Context): Int {
        return Math.max(0, prefs(c).getInt("lock_idle_minutes", 0))
    }

    fun setLockIdleMinutes(c: Context, minutes: Int) {
        prefs(c).edit().putInt("lock_idle_minutes", Math.max(0, minutes)).apply()
    }

    fun cycleLockIdleMinutes(c: Context): Int {
        val cur = getLockIdleMinutes(c)
        var next = LOCK_IDLE_OPTIONS[0]
        for (i in LOCK_IDLE_OPTIONS.indices) {
            if (LOCK_IDLE_OPTIONS[i] == cur) {
                next = LOCK_IDLE_OPTIONS[(i + 1) % LOCK_IDLE_OPTIONS.size]
                break
            }
        }
        setLockIdleMinutes(c, next)
        return next
    }

    fun lockIdleLabel(c: Context): String {
        val m = getLockIdleMinutes(c)
        if (m <= 0) return I18n.s(c, "Off", "Kapalı")
        return m.toString() + " " + I18n.s(c, "min", "dk")
    }

    fun getStaySeconds(c: Context): Int {
        val p = prefs(c)
        if (!p.getBoolean("scene_seconds_default_60", false)) {
            val ed = p.edit().putBoolean("scene_seconds_default_60", true)
            if (!p.contains("scene_seconds") || p.getInt("scene_seconds", 20) == 20) {
                ed.putInt("scene_seconds", 60)
            }
            ed.apply()
        }
        val s = p.getInt("scene_seconds", 60)
        return if (s >= 5) s else 60
    }

    fun cycleStaySeconds(c: Context): Int {
        val cur = getStaySeconds(c)
        var next = STAY_OPTIONS[0]
        for (i in STAY_OPTIONS.indices) {
            if (STAY_OPTIONS[i] == cur) {
                next = STAY_OPTIONS[(i + 1) % STAY_OPTIONS.size]
                break
            }
        }
        prefs(c).edit().putInt("scene_seconds", next).apply()
        return next
    }

    /** Optional app name under the focused card. */
    fun isDockNamesShown(c: Context): Boolean {
        return prefs(c).getBoolean("dock_names", false)
    }

    // Only the library shows names until the user explicitly chooses a preference.
    fun isGridNamesShown(c: Context): Boolean {
        return prefs(c).getBoolean("dock_names", true)
    }

    fun setDockNamesShown(c: Context, shown: Boolean) {
        prefs(c).edit().putBoolean("dock_names", shown).apply()
    }

    fun largeHomeClock(c: Context): Boolean {
        return prefs(c).getBoolean("large_home_clock", false)
    }

    fun setLargeHomeClock(c: Context, show: Boolean) {
        prefs(c).edit().putBoolean("large_home_clock", show).apply()
    }

    fun appIndicators(c: Context): Boolean = prefs(c).getBoolean("home_app_indicators", true)

    fun setAppIndicators(c: Context, enabled: Boolean) {
        prefs(c).edit().putBoolean("home_app_indicators", enabled).apply()
    }

    fun hdmiIndicators(c: Context): Boolean = prefs(c).getBoolean("home_hdmi_indicators", true)

    fun setHdmiIndicators(c: Context, enabled: Boolean) {
        prefs(c).edit().putBoolean("home_hdmi_indicators", enabled).apply()
    }

    fun smoothWake(c: Context): Boolean = prefs(c).getBoolean("smooth_wake", true)

    fun setSmoothWake(c: Context, enabled: Boolean) {
        prefs(c).edit().putBoolean("smooth_wake", enabled).apply()
    }

    fun isClock24h(c: Context): Boolean {
        return prefs(c).getBoolean("clock_24h", false)
    }

    fun setClock24h(c: Context, is24h: Boolean) {
        prefs(c).edit().putBoolean("clock_24h", is24h).apply()
    }

    fun getClockStyle(c: Context): String {
        return prefs(c).getString("clock_style", CLOCK_STYLE_DUO) ?: CLOCK_STYLE_DUO
    }

    fun setClockStyle(c: Context, style: String) {
        prefs(c).edit().putString("clock_style", style).apply()
    }

    fun cycleClockStyle(c: Context): String {
        val cur = getClockStyle(c)
        var next = CLOCK_STYLES[0]
        for (i in CLOCK_STYLES.indices) {
            if (CLOCK_STYLES[i] == cur) {
                next = CLOCK_STYLES[(i + 1) % CLOCK_STYLES.size]
                break
            }
        }
        setClockStyle(c, next)
        return next
    }

    fun clockStyleLabel(c: Context): String {
        val st = getClockStyle(c)
        if (CLOCK_STYLE_ROUNDED == st) return I18n.s(c, "iPhone Rounded", "iPhone Yuvarlak")
        if (CLOCK_STYLE_TALL == st) return I18n.s(c, "Tall Glass", "Uzun Cam")
        return I18n.s(c, "iPhone Duo", "iPhone Duo")
    }

    @Throws(java.io.IOException::class)
    private fun openAssetStream(c: Context, assetPath: String?): InputStream {
        try {
            return c.getAssets().open(assetPath!!)
        } catch (e: java.io.IOException) {
            return c.getAssets().open(assetPath!!.replace('/', '\\'))
        }
    }

    fun loadAssetBitmap(c: Context, assetPath: String?, reqW: Int, reqH: Int): Bitmap? {
        return loadAssetBitmap(c, assetPath, reqW, reqH, false)
    }

    fun loadAssetBitmap(c: Context, assetPath: String?, reqW: Int, reqH: Int, mutable: Boolean): Bitmap? {
        if (assetPath == null) return null
        try {
            openAssetStream(c, assetPath).use({ isBounds ->
                val opts = BitmapFactory.Options()
                opts.inJustDecodeBounds = true
                BitmapFactory.decodeStream(isBounds, null, opts)
                opts.inSampleSize = DisplayRules.sample(opts.outWidth, opts.outHeight, reqW, reqH)
                opts.inJustDecodeBounds = false
                opts.inMutable = mutable
                opts.inPreferredConfig = Bitmap.Config.ARGB_8888
                openAssetStream(c, assetPath).use({ `is` -> return BitmapFactory.decodeStream(`is`, null, opts) })
            })
        } catch (e: Exception) {
            return null
        }
    }

    /**
     * Multi-layer Scene View that renders the active scene (and crossfades to the next scene),
     * including background, shade gradients, refractive glass clock, waterline reflection,
     * foreground mountain/tree cutouts, and the date + weather line.
     */
    class SceneView(c: Context) : View(c) {

        private val handler: Handler = Handler(Looper.getMainLooper())
        private var current: LoadedScene? = null
        private val owner: WeakReference<SceneView> = WeakReference<SceneView>(this)

        @Volatile private var rotation: FrameJob? = null

        @Volatile private var clockRefresh: FrameJob? = null
        private var previousFrame: Bitmap? = null
        private val fadePaint: Paint = Paint(Paint.FILTER_BITMAP_FLAG)
        private var activeIds: List<String> = ArrayList<String>()
        private var activeIdx: Int = 0
        private var currentId: String? = "night"
        private var fadeState: Int = SceneGeometry.FADE_DONE
        private var fadeAnim: ValueAnimator? = null
        private var pendingFadeDraw: Boolean = false
        private var incomingGlass: Bitmap? = null
        private var glassStep: Int = 0
        private var listener: OnSceneChangedListener? = null

        private var weatherTemp: String? = null
        private var weatherDesc: String? = null
        private var weatherCode: Int = -1
        var isLockScreenMode: Boolean = false
            set(lockMode) {
                if (this.isLockScreenMode != lockMode) {
                    field = lockMode
                    this.cachedFrameKey = null
                    syncSettings()
                }
            }

        private var cachedFrameBmp: Bitmap? = null
        private var cachedFrameKey: SceneClock? = null
        private var lastClock: SceneClock? = null
        private var transitionFrames: Array<Bitmap?>? = null
        private var transitionSource: Int = 0

        @Volatile private var transitionJob: TransitionJob? = null

        private val rotateTick: Runnable = object : Runnable {
            public override fun run() {
                advanceScene()
            }
        }

        private val clockTick: Runnable = object : Runnable {
            public override fun run() {
                if (!isLockScreenMode && !largeHomeClock(getContext())) return
                refreshClockFrame()
                val now = System.currentTimeMillis()
                val delay = 15000L - (now % 15000L)
                handler.postDelayed(this, Math.max(1000L, delay))
            }
        }
        fun interface OnSceneChangedListener {
            /** A null glass texture means only the clock or forecast printed on the frame changed. */
            fun onSceneChanged(glass: Bitmap?, progress: Float)
        }

        private fun usesTransitions(): Boolean {
            return android.os.Build.VERSION.SDK_INT <= 28 && !compactBitmaps && !isLockScreenMode
        }

        // A rotation or clock redraw already owns its full-size frame on the
        // worker. Only startup and synchronous resizing need to sample it here.
        private fun prepareTransition(frame: Bitmap?) {
            if (!usesTransitions() || frame == null || frame.getGenerationId() == transitionSource) return
            prepareTransition(frame, SceneFades.thumbnail(frame))
        }

        private fun prepareTransition(frame: Bitmap?, small: Bitmap?) {
            if (small == null) return
            val id = frame!!.getGenerationId()
            if (transitionSource == id || !usesTransitions()) {
                small.recycle()
                return
            }
            trimTransitions()
            transitionSource = id
            transitionJob = TransitionJob(this, small, !frame.hasAlpha())
            SCENE_WORKER.execute(transitionJob)
        }

        // A trimmed and then reopened grid may refer to the same bitmap ID.
        // Job identity distinguishes the two batches even in that case.
        private class TransitionJob(view: SceneView, val small: Bitmap, val opaque: Boolean) : Runnable, java.util.function.BooleanSupplier {
            val owner: WeakReference<SceneView>
            val ui: Handler

            override fun getAsBoolean(): Boolean {
                val view = owner.get()
                return view != null && view.transitionJob == this
            }

            init {
                owner = view.owner
                ui = view.handler
            }

            public override fun run() {
                val levels = SceneFades.photos(small, opaque, this)
                if (levels == null) return
                if ((
                    !getAsBoolean() || !ui.post({
                        val view = owner.get()
                        if (view == null || view.transitionJob != this)
                            SceneFades.discard(levels)
                        else {
                            view.transitionJob = null
                            view.transitionFrames = levels
                        }
                    })
                    )
                )
                    SceneFades.discard(levels)
            }
        }

        fun fadeFrame(index: Int): Bitmap? {
            val source = homeFrame()
            if (transitionFrames == null || source == null || source.getGenerationId() != transitionSource)
                return null
            return transitionFrames!![index]
        }

        // Only the UI thread reads the frame, and only during this draw.
        // The scene owns it and may replace it when a new wallpaper arrives.
        fun homeFrame(): Bitmap? {
            return if (previousFrame != null && (fadeState.ushr(8)) < 4) previousFrame else cachedFrameBmp
        }

        private fun frameKey(withClock: Boolean): SceneClock? {
            if (!withClock) return SceneClock.WALLPAPER
            lastClock = SceneClock.read(
                getContext(),
                lastClock,
                isLockScreenMode,
                weatherTemp,
                weatherDesc,
                weatherCode
            )
            return lastClock
        }

        // The clock changes only once a minute. Keep displaying the old frame while the
        // worker draws its replacement and starts the texture upload.
        private fun refreshClockFrame() {
            val scene = current
            if (scene == null || !scene.withClock || scene.bg == null || cachedFrameBmp == null || !isShown()) return
            val key = frameKey(true)
            if (key == cachedFrameKey) return
            val w = getWidth()
            val h = getHeight()
            if (w <= 0 || h <= 0 || (scene.cutout != null && !scene.cutout!!.fits(w, h))) return
            val old = clockRefresh
            if (old != null && old.key == key && old.source == scene && old.w == w && old.h == h) return
            cancelClockRefresh()
            clockRefresh = FrameJob(this, key, w, h, scene, -1)
            SCENE_WORKER.execute(clockRefresh)
        }

        // Only the owner thread changes the job slots. Removing a queued job
        // never releases the current scene, which a renderer may still read.
        private fun cancelClockRefresh() {
            val old = clockRefresh
            clockRefresh = null
            if (old != null) SCENE_WORKER.remove(old)
        }

        private fun cancelFrameJobs() {
            cancelClockRefresh()
            val old = rotation
            rotation = null
            if (old != null) SCENE_WORKER.remove(old)
        }

        // Serialize disposal with any clock rendering that still reads this scene.
        private fun releaseCurrent() {
            cancelClockRefresh()
            if (current != null) SCENE_WORKER.execute(Runnable({ current!!.recycle() }))
            current = null
        }

        class ClockMask(fg: Bitmap?, viewW: Int, viewH: Int, clip: Rect?) {
            val bitmap: Bitmap
            val temporary: Boolean
            val region: Rect?

            init {
                var cropped: Bitmap? = null
                // Only 1:1 sampling can crop the mask without changing Android's
                // filtering at the edge. Use the actual bounds of the saved layer.
                if ((
                    clip != null && viewW == fg!!.getWidth() && viewH == fg.getHeight() &&
                        NativePixels.canMask(fg) && clip.intersect(0, 0, viewW, viewH)
                    )
                ) {
                    val part = Bitmap.createBitmap(clip.width(), clip.height(), Bitmap.Config.ALPHA_8)
                    if (NativePixels.mask(fg, part, clip.left, clip.top)) {
                        cropped = part
                    } else part.recycle()
                }
                if (cropped != null) {
                    bitmap = cropped
                    region = clip
                    temporary = true
                } else {
                    region = null
                    bitmap = newMask(fg!!, viewW, viewH)
                    temporary = NativePixels.mask(fg, bitmap, 0, 0)
                    if (!temporary) fillMaskFallback(fg, bitmap)
                }
            }

            fun draw(canvas: Canvas, paint: Paint, fullSource: Rect, fullDest: RectF) {
                if (region != null)
                    canvas.drawBitmap(bitmap, null, region, paint)
                else
                    canvas.drawBitmap(bitmap, fullSource, fullDest, paint)
                if (temporary && !canvas.isHardwareAccelerated()) bitmap.recycle()
            }
        }

        class LoadedScene(val spec: Spec, val withClock: Boolean) {
            var customTs: Long = 0
            var ownsBg: Boolean = true
            var sourceReleased: Boolean = false
            var bg: Bitmap? = null
            var fg: Bitmap? = null
            var fgMask: ClockMask? = null
            var cutout: SceneCutout? = null
            private var prepared: Boolean = false
            var glassBaked: Bitmap? = null
            var glassWetBaked: Bitmap? = null

            // A background renderer and a synchronous refresh can both see a
            // scene. Decide once, before either one starts reading its pixels.
            @Synchronized fun prepareCutout(w: Int, h: Int, shade: Paint, filter: Paint): Bitmap? {
                if (prepared) return null
                prepared = true
                if (fg == null || !withClock || !ownsBg) return null
                cutout = SceneCutout.bake(bg, fg, w, h, shade, filter)
                if (cutout == null) return null
                val free = fg
                fg = null
                return free
            }

            @Synchronized fun clockMask(w: Int, h: Int, canvas: Canvas): ClockMask? {
                // Keep the slower Kotlin mask across ticks. The fast path only
                // needs a temporary surface during software composition.
                if ((fgMask == null || ((fgMask!!.bitmap.getConfig() == Bitmap.Config.ALPHA_8 && (w != fg!!.getWidth() || h != fg!!.getHeight()))))) {
                    val mask = ClockMask(fg, w, h, canvas.getClipBounds())
                    if (mask.temporary) return mask
                    fgMask = mask
                }
                return fgMask
            }

            // Without a clock the shaded frame is final. The separate glass
            // texture and grid frames no longer need the original photograph.
            // Keep shuffled sources so a resize never advances the folder.
            private fun staticPhoto(): Boolean {
                return (
                    !withClock && bg != null && FOLDER_SHUFFLE_ID != spec.id &&
                        LOCK_FOLDER_SHUFFLE_ID != spec.id
                    )
            }

            // Transfer exclusive ownership to the frame. The scene must never
            // recycle this bitmap while the UI or a crossfade still uses it.
            fun takeFrame(width: Int, height: Int): Bitmap? {
                if ((
                    !staticPhoto() || !ownsBg || !bg!!.isMutable() || bg!!.hasAlpha() ||
                        bg!!.getConfig() != Bitmap.Config.ARGB_8888 ||
                        bg!!.getWidth() != width || bg!!.getHeight() != height
                    )
                )
                    return null
                val frame = bg
                bg = null
                sourceReleased = true
                return frame
            }

            fun releaseStaticSource() {
                if (!staticPhoto()) return
                if (ownsBg) bg!!.recycle()
                bg = null
                sourceReleased = true
            }

            fun recycle() {
                if (ownsBg && bg != null && !bg!!.isRecycled()) bg!!.recycle()
                if (fg != null && !fg!!.isRecycled()) fg!!.recycle()
                if (fgMask != null) fgMask!!.bitmap.recycle()
                if (glassBaked != null && !glassBaked!!.isRecycled()) glassBaked!!.recycle()
                if (glassWetBaked != null && !glassWetBaked!!.isRecycled()) glassWetBaked!!.recycle()
                bg = null
                fg = null
                fgMask = null
                cutout = null
                glassBaked = null
                glassWetBaked = null
            }
        }

        fun setOnSceneChangedListener(l: OnSceneChangedListener?) {
            this.listener = l
        }

        fun setWeather(temp: String?, desc: String?, code: Int) {
            val changed = (
                this.weatherTemp != temp ||
                    this.weatherDesc != desc ||
                    this.weatherCode != code
                )
            this.weatherTemp = temp
            this.weatherDesc = desc
            this.weatherCode = code
            if (changed && (isLockScreenMode || largeHomeClock(getContext()))) {
                cachedFrameKey = null
                if (listener != null) listener!!.onSceneChanged(null, 1f)
                invalidate()
            }
        }

        fun syncSettings() {
            cancelRotation()
            val c = getContext()
            val enabled = if (isLockScreenMode) getEnabledLockSceneIds(c) else getEnabledSceneIds(c)
            activeIds = enabled
            val preferKey = if (isLockScreenMode) "prefer_lock_scene_id" else "prefer_scene_id"
            val prefer = prefs(c).getString(preferKey, null)
            if (prefer != null) {
                prefs(c).edit().remove(preferKey).apply()
                if (activeIds.contains(prefer)) {
                    currentId = prefer
                }
            }
            val curBase = baseSceneId(currentId)
            if (!activeIds.contains(curBase)) {
                currentId = activeIds.get(0)
                activeIdx = 0
            } else {
                activeIdx = activeIds.indexOf(curBase)
            }
            val slot = customSlotFromId(currentId)
            val stamp = if (slot > 0)
                CustomMedia.getCustomSceneTimestamp(c, slot)
            else if (LOCK_CUSTOM_ID == currentId) CustomMedia.getCustomLockTimestamp(c) else 0
            val withClock = isLockScreenMode || largeHomeClock(c)
            if ((
                current == null || current!!.withClock != withClock ||
                    current!!.spec.id != currentId || current!!.customTs != stamp ||
                    (!current!!.sourceReleased && (current!!.bg == null || current!!.bg!!.isRecycled()))
                )
            ) {
                releaseCurrent()
                current = loadScene(c, currentId, withClock)
                cachedFrameKey = null
                if (listener != null && current!!.bg != null) {
                    listener!!.onSceneChanged(Ui.glassBackdrop(current!!.bg, 192, 108), 1f)
                }
            }
            scheduleNextRotation()
            invalidate()
        }

        fun releaseCache() {
            stop()
            releaseCurrent()
            if (cachedFrameBmp != null) cachedFrameBmp!!.recycle()
            cachedFrameBmp = null
            cachedFrameKey = null
            lastClock = cachedFrameKey
            trimTransitions()
        }

        fun trimTransitions() {
            val old = transitionJob
            transitionJob = null
            if (old != null && SCENE_WORKER.remove(old)) old.small.recycle()
            transitionSource = 0
            transitionFrames = null
        }

        fun dumpMemory(prefix: String, out: java.io.PrintWriter) {
            var samples = 0
            if (transitionFrames != null) {
                for (level in transitionFrames!!) samples += allocation(level)
            }
            val s = current
            out.println(
                (
                    prefix + "Scene bytes frame=" + allocation(cachedFrameBmp) +
                        " previous=" + allocation(previousFrame) + " transitions=" + samples +
                        " background=" + (if (s == null) 0 else allocation(s.bg)) +
                        " foreground=" + (if (s == null) 0 else allocation(s.fg)) +
                        " cutout=" + (if (s == null || s.cutout == null) 0 else s.cutout!!.bytes())
                    )
            )
        }

        fun start() {
            handler.removeCallbacks(clockTick)
            if (isLockScreenMode || largeHomeClock(getContext())) handler.post(clockTick)
            if (transitionFrames == null) prepareTransition(cachedFrameBmp)
            scheduleNextRotation()
        }

        fun stop() {
            handler.removeCallbacks(clockTick)
            cancelRotation()
        }

        private fun cancelRotation() {
            cancelFrameJobs()
            handler.removeCallbacks(rotateTick)
            if (fadeAnim != null) fadeAnim!!.cancel()
            fadeAnim = null
            previousFrame = null
            fadeState = SceneGeometry.FADE_DONE
            publishGlass()
        }

        // A hidden View can still schedule a full window draw on Android 9.
        // On reveal re-record its display list with the current two frames.
        fun setGridCovered(covered: Boolean) {
            setAlpha(if (covered) 0f else 1f)
            if (!covered && pendingFadeDraw) {
                pendingFadeDraw = false
                invalidate()
            }
        }

        private fun updateFade(animator: ValueAnimator) {
            val tick = SceneGeometry.fade(animator.getAnimatedFraction(), fadeState, getAlpha() == 0f)
            val state = tick and SceneGeometry.REDRAW.inv()
            if (state == fadeState) return
            fadeState = state
            publishGlass()
            if (state == SceneGeometry.FADE_DONE) previousFrame = null
            pendingFadeDraw = (tick and SceneGeometry.REDRAW) == 0
            if (!pendingFadeDraw) invalidate()
        }

        // Button material follows the very same fade as the wallpaper. Eight
        // small samples suffice, even if a device skips animation frames.
        private fun publishGlass() {
            if (incomingGlass == null) return
            val step = fadeState.ushr(8)
            if (step != glassStep && listener != null) listener!!.onSceneChanged(incomingGlass, step / 8f)
            glassStep = step
            if (step == 8) incomingGlass = null
        }

        protected override fun onDetachedFromWindow() {
            stop()
            super.onDetachedFromWindow()
        }

        private fun canRotate(): Boolean {
            if (activeIds.size > 1) return true
            for (id in activeIds) {
                val b = baseSceneId(id)
                if (FOLDER_SHUFFLE_ID == b || LOCK_FOLDER_SHUFFLE_ID == b) return true
            }
            return false
        }

        private fun scheduleNextRotation() {
            handler.removeCallbacks(rotateTick)
            if (canRotate()) {
                handler.postDelayed(rotateTick, getStaySeconds(getContext()) * 1000L)
            }
        }

        private fun advanceScene() {
            if (!canRotate()) return
            val w = getWidth()
            val h = getHeight()
            if (w <= 0 || h <= 0) {
                scheduleNextRotation()
                return
            }
            cancelFrameJobs()
            val next = (activeIdx + 1) % activeIds.size
            val withClock = isLockScreenMode || largeHomeClock(getContext().getApplicationContext())
            rotation = FrameJob(this, frameKey(withClock), w, h, null, next)
            SCENE_WORKER.execute(rotation)
        }

        // Clock updates borrow the current scene. Rotations load their own
        // scene, including its original unshaded glass sample. A slow folder
        // read must not retain the window or its last full-screen frames.
        private class FrameJob(view: SceneView, val key: SceneClock?, val w: Int, val h: Int, val source: LoadedScene?, val index: Int) : Runnable {
            val owner: WeakReference<SceneView>
            val ui: Handler
            val app: Context
            val sample: Boolean
            val id: String?
            var incoming: LoadedScene? = null
            var ready: Bitmap? = null
            var small: Bitmap? = null
            var glass: Bitmap? = null

            init {
                owner = view.owner
                ui = view.handler
                app = view.getContext().getApplicationContext()
                id = if (index < 0) null else view.activeIds.get(index)
                sample = view.usesTransitions()
            }

            private fun current(): Boolean {
                val view = owner.get()
                return view != null && (if (source == null) view.rotation else view.clockRefresh) == this
            }

            public override fun run() {
                if (!current()) return
                var posted = false
                try {
                    var scene = source
                    if (scene == null) {
                        incoming = loadScene(app, id, key != SceneClock.WALLPAPER)
                        if (!current()) return
                        scene = incoming
                        glass = Ui.glassBackdrop(scene!!.bg, 192, 108)
                    }
                    if (!current()) return
                    if (scene.bg != null) ready = FrameRenderer(app, key).render(scene, w, h)
                    if (incoming != null) incoming!!.releaseStaticSource()
                    if (!current()) return
                    if (sample && ready != null) small = SceneFades.thumbnail(ready!!)
                    if (current()) posted = ui.post(Runnable({ this.deliver() }))
                } finally
                {
                    if (!posted) discard()
                }
            }

            private fun discard() {
                if (incoming != null) incoming!!.recycle()
                if (small != null) small!!.recycle()
                if (ready != null) ready!!.recycle()
                if (glass != null) glass!!.recycle()
            }

            private fun deliver() {
                val view = owner.get()
                if (view == null || !current()) {
                    discard()
                    return
                }
                if (source != null) {
                    view.clockRefresh = null
                    if ((
                        ready == null || source != view.current || key != view.frameKey(true) ||
                            w != view.getWidth() || h != view.getHeight()
                        )
                    ) {
                        discard()
                        return
                    }
                    view.cachedFrameBmp = ready
                    view.cachedFrameKey = key
                    view.prepareTransition(ready, small)
                    if (view.listener != null) view.listener!!.onSceneChanged(null, 1f)
                    view.invalidate()
                } else {
                    view.rotation = null
                    if (ready == null)
                        discard()
                    else
                        view.acceptRotation(this)
                    view.scheduleNextRotation()
                }
            }
        }

        private fun acceptRotation(job: FrameJob) {
            releaseCurrent()
            current = job.incoming
            currentId = job.id
            activeIdx = job.index
            previousFrame = cachedFrameBmp
            cachedFrameBmp = job.ready
            cachedFrameKey = job.key
            prepareTransition(job.ready, job.small)
            incomingGlass = job.glass
            glassStep = 0
            if (previousFrame != null && isShown()) {
                fadeState = 0
                if (fadeAnim == null) {
                    fadeAnim = ValueAnimator.ofFloat(0f, 1f)
                    fadeAnim!!.setDuration(1600L)
                    fadeAnim!!.addUpdateListener(android.animation.ValueAnimator.AnimatorUpdateListener({ this.updateFade(it) }))
                }
                fadeAnim!!.start()
            } else {
                previousFrame = null
                fadeState = SceneGeometry.FADE_DONE
                publishGlass()
                invalidate()
            }
        }

        protected override fun onDraw(canvas: Canvas) {
            val w = getWidth()
            val h = getHeight()
            if (w <= 0 || h <= 0) return

            if (previousFrame != null && fadeState != SceneGeometry.FADE_DONE) {
                canvas.drawBitmap(previousFrame!!, 0f, 0f, null)
                val alpha = fadeState and 255
                if (alpha > 0) {
                    fadePaint.setAlpha(alpha)
                    canvas.drawBitmap(cachedFrameBmp!!, 0f, 0f, fadePaint)
                }
                return
            }
            drawCurrentFrame(canvas)
        }

        fun drawCurrentFrame(canvas: Canvas) {
            val w = getWidth()
            val h = getHeight()
            if (w <= 0 || h <= 0 || current == null) return
            val key = frameKey(current!!.withClock)
            if ((
                key != cachedFrameKey || cachedFrameBmp == null ||
                    cachedFrameBmp!!.getWidth() != w || cachedFrameBmp!!.getHeight() != h
                )
            ) {
                // A size change needs the unshaded source again. Never rescale
                // an already shaded frame or bake the gradient twice.
                if (current!!.sourceReleased || (current!!.cutout != null && !current!!.cutout!!.fits(w, h))) {
                    val withClock = current!!.withClock
                    releaseCurrent()
                    current = loadScene(getContext(), currentId, withClock)
                }
                if (current!!.bg == null) return
                val renderer = FrameRenderer(getContext(), key)
                if (cachedFrameBmp == null || cachedFrameBmp!!.getWidth() != w || cachedFrameBmp!!.getHeight() != h) {
                    cachedFrameBmp = renderer.render(current, w, h)
                } else {
                    val spare = renderer.prepareLayers(current, w, h)
                    if (spare != null) spare.recycle()
                    cachedFrameBmp!!.eraseColor(Color.TRANSPARENT)
                    cachedFrameBmp!!.setHasAlpha(current!!.bg!!.hasAlpha())
                    renderer.drawScene(Canvas(cachedFrameBmp!!), current, w, h)
                }
                current!!.releaseStaticSource()
                cachedFrameKey = key
                prepareTransition(cachedFrameBmp)
            }
            canvas.drawBitmap(cachedFrameBmp!!, 0f, 0f, null)
        }

        companion object {
            private val SCENE_WORKER: java.util.concurrent.ThreadPoolExecutor = ThumbnailJobs.graphics()

            private fun allocation(b: Bitmap?): Int {
                return if (b == null || b.isRecycled()) 0 else b.getAllocationByteCount()
            }

            @JvmStatic private fun loadScene(c: Context, id: String?, withClock: Boolean): LoadedScene {
                val ls: LoadedScene
                val base = baseSceneId(id)
                val cSlot = customSlotFromId(base)
                if (cSlot > 0) {
                    val ts = CustomMedia.getCustomSceneTimestamp(c, cSlot)
                    ls = LoadedScene(CUSTOM_SPECS[cSlot - 1], withClock)
                    ls.customTs = ts
                    ls.ownsBg = false
                    ls.bg = CustomMedia.getCustomSceneWallpaper(c, cSlot, 1920, 1080)
                    if (ls.bg == null) {
                        ls.ownsBg = true
                        ls.bg = loadAssetBitmap(c, ALL[0].bgAsset, 1920, 1080)
                    }
                    if (withClock) bakeLoadedGlassFromBg(ls, false)
                    return ls
                }
                if (LOCK_CUSTOM_ID == base) {
                    val ts = CustomMedia.getCustomLockTimestamp(c)
                    ls = LoadedScene(LOCK_CUSTOM_SPEC, withClock)
                    ls.customTs = ts
                    ls.ownsBg = false
                    ls.bg = CustomMedia.getCustomLockWallpaper(c, 1920, 1080)
                    if (ls.bg == null) {
                        ls.ownsBg = true
                        ls.bg = loadAssetBitmap(c, ALL[0].bgAsset, 1920, 1080)
                    }
                    if (withClock) bakeLoadedGlassFromBg(ls, false)
                    return ls
                }
                if (FOLDER_SHUFFLE_ID == base || LOCK_FOLDER_SHUFFLE_ID == base) {
                    val scope = if (LOCK_FOLDER_SHUFFLE_ID == base)
                        CustomMedia.SCOPE_LOCK
                    else
                        CustomMedia.SCOPE_SCENE
                    val spec = if (LOCK_FOLDER_SHUFFLE_ID == base) LOCK_FOLDER_SHUFFLE_SPEC else FOLDER_SHUFFLE_SPEC
                    ls = LoadedScene(spec, withClock)
                    ls.customTs = System.currentTimeMillis()
                    ls.ownsBg = true
                    ls.bg = CustomMedia.getNextShuffledFolderBitmap(c, scope, 1920, 1080, true)
                    if (ls.bg == null) {
                        ls.bg = loadAssetBitmap(c, ALL[0].bgAsset, 1920, 1080)
                    }
                    if (withClock) bakeLoadedGlassFromBg(ls, false)
                    return ls
                }
                val spec = byId(base)
                ls = LoadedScene(spec, withClock)
                if (base!!.startsWith("grad:")) {
                    ls.bg = createGradientBitmap(base, 1920, 1080)
                } else {
                    ls.bg = loadAssetBitmap(
                        c,
                        spec.bgAsset,
                        1920,
                        1080,
                        !withClock || (spec.fgAsset != null && NativeCore.READY)
                    )
                }
                // Foreground, occlusion mask and glass textures are exclusively
                // used by the clock. The dock and panel sample the background.
                if (!withClock) return ls
                if (spec.fgAsset != null) {
                    ls.fg = loadAssetBitmap(c, spec.fgAsset, 1920, 1080, NativeCore.READY)
                }
                if (spec.glassAsset != null) {
                    val rawGlass = loadAssetBitmap(c, spec.glassAsset, 480, 270)
                    if (rawGlass != null) {
                        ls.glassBaked = bakeGlassTexture(rawGlass, spec.darkClock, false)
                        if (spec.waterSplit) {
                            ls.glassWetBaked = bakeGlassTexture(rawGlass, false, true)
                        }
                        rawGlass.recycle()
                    }
                } else {
                    bakeLoadedGlassFromBg(ls, spec.darkClock)
                }
                return ls
            }

            private fun bakeLoadedGlassFromBg(ls: LoadedScene, darkClock: Boolean) {
                if (ls.bg != null) {
                    val rawGlass = Bitmap.createScaledBitmap(ls.bg!!, 480, 270, true)
                    ls.glassBaked = bakeGlassTexture(rawGlass, darkClock, false)
                    if (rawGlass != ls.bg) rawGlass.recycle()
                }
            }

            /**
             * Binary silhouette of the foreground cutout: opaque wherever the cutout covers the
             * screen. The clock is masked with it, so it ends along the cutout edge instead of
             * being sliced by a straight line with digit tips left over below it.
             */
            private fun newMask(fg: Bitmap, viewW: Int, viewH: Int): Bitmap {
                val w = fg.getWidth()
                val h = fg.getHeight()
                // Mi TV filters an alpha-only bitmap differently at fractional
                // scale. Keep the original sampling path for all resizes/crops.
                return Bitmap.createBitmap(
                    w,
                    h,
                    if (w == viewW && h == viewH)
                        Bitmap.Config.ALPHA_8
                    else
                        Bitmap.Config.ARGB_8888
                )
            }

            fun fillMaskFallback(fg: Bitmap, mask: Bitmap) {
                val w = fg.getWidth()
                val h = fg.getHeight()
                if (mask.getConfig() != Bitmap.Config.ALPHA_8) {
                    val strip = IntArray(w * Math.min(32, h))
                    var y = 0
                    while (y < h) {
                        val rows = Math.min(32, h - y)
                        fg.getPixels(strip, 0, w, 0, y, w, rows)
                        for (i in 0 until w * rows)
                            strip[i] = if ((strip[i].ushr(24)) >= 8) -0x1000000 else 0
                        mask.setPixels(strip, 0, w, 0, y, w, rows)
                        y += 32
                    }
                    return
                }
                // DST_OUT reads only opacity. Use raw bytes because setPixels
                // does not reliably write ALPHA_8 on older Android versions.
                val alpha = ByteArray(mask.getByteCount())
                val row = IntArray(w)
                var y = 0
                var offset = 0
                while (y < h) {
                    fg.getPixels(row, 0, w, 0, y, w, 1)
                    for (x in 0 until w)
                        if ((row[x].ushr(24)) >= 8) alpha[offset + x] = 255.toByte()
                    y++
                    offset += mask.getRowBytes()
                }
                mask.copyPixelsFromBuffer(java.nio.ByteBuffer.wrap(alpha))
            }

            private fun bakeGlassTexture(src: Bitmap?, darkClock: Boolean, wetBlur: Boolean): Bitmap {
                val w = 480
                val h = 270
                val base = Ui.blur(src, w, h, if (wetBlur) 4 else 2, 2)
                val out = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
                val cv = Canvas(out)

                val cm = ColorMatrix()
                if (darkClock) {
                    // Fog scene: a dark clock on a light wallpaper. Brightness(0.24) saturate(0.9)
                    // keeps the digits deep enough to read against a pale sky.
                    cm.setSaturation(0.9f)
                    val scale = ColorMatrix(floatArrayOf(0.24f, 0f, 0f, 0f, 0f, 0f, 0.24f, 0f, 0f, 0f, 0f, 0f, 0.24f, 0f, 0f, 0f, 0f, 0f, 1f, 0f))
                    cm.postConcat(scale)
                } else {
                    // Standard glass clock: brightness(1.08) saturate(1.25)
                    cm.setSaturation(1.25f)
                    val scale = ColorMatrix(floatArrayOf(1.08f, 0f, 0f, 0f, 10f, 0f, 1.08f, 0f, 0f, 8f, 0f, 0f, 1.08f, 0f, 10f, 0f, 0f, 0f, 1f, 0f))
                    cm.postConcat(scale)
                }
                val p = Paint(Paint.FILTER_BITMAP_FLAG)
                p.setColorFilter(ColorMatrixColorFilter(cm))
                cv.drawBitmap(base!!, 0f, 0f, p)
                if (base != src) base.recycle()

                // Specular diagonal glass sheen (160deg)
                val sheen = Paint(Paint.ANTI_ALIAS_FLAG)
                val colors = if (darkClock)
                    intArrayOf(Color.argb(65, 255, 255, 255), Color.argb(28, 255, 255, 255), Color.argb(10, 255, 255, 255), Color.argb(25, 255, 255, 255))
                else
                    intArrayOf(Color.argb(68, 255, 255, 255), Color.argb(28, 255, 255, 255), Color.argb(10, 255, 255, 255), Color.argb(26, 255, 255, 255))
                sheen.setShader(
                    LinearGradient(
                        0f,
                        0f,
                        w * 0.45f,
                        h.toFloat(),
                        colors,
                        floatArrayOf(0f, 0.35f, 0.65f, 1f),
                        Shader.TileMode.CLAMP
                    )
                )
                cv.drawRect(0f, 0f, w.toFloat(), h.toFloat(), sheen)
                return out
            }
        }
    }

    /** Per-frame drawing state. A background rotation must never mutate the visible scene's paints. */
    class FrameRenderer(private val ctx: Context, private val clock: SceneClock?) {
        private val bmpPaint: Paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
        private val shadePaint: Paint = Paint(Paint.ANTI_ALIAS_FLAG)
        private var clockFillPaint: TextPaint? = null
        private var clockWetPaint: TextPaint? = null
        private var clockFrostPaint: TextPaint? = null
        private var clockStrokePaint: TextPaint? = null
        private var clockShadowPaint: TextPaint? = null
        private var datePaint: TextPaint? = null
        private var greetPaint: TextPaint? = null
        private val srcRect: Rect = Rect()
        private val dstRect: RectF = RectF()

        private var duoClockPath: android.graphics.Path? = null
        private var duoSubPath: android.graphics.Path? = null
        private var duoCharPath: android.graphics.Path? = null
        private var inkPath: android.graphics.Path? = null
        private var inkBounds: RectF? = null
        private var duoScaleMatrix: Matrix? = null
        private var measure: android.graphics.PathMeasure? = null
        private var contours: Array<android.graphics.Path?>? = null
        private var merged: android.graphics.Path? = null

        init {
            bmpPaint.setDither(true)
        }

        private fun prepareClock(duo: Boolean, rounded: Boolean, water: Boolean, u: Float, clockPx: Float) {
            // All layers use the very same glyphs. Set the variable font once,
            // then copy the configured paint before attaching a texture.
            clockFillPaint = TextPaint(Paint.ANTI_ALIAS_FLAG)
            clockFillPaint!!.setTypeface(Ui.font(ctx, if (duo) "clock_duo" else if (rounded) "clock_rounded" else "clock"))
            if (android.os.Build.VERSION.SDK_INT >= 26 && duo)
                clockFillPaint!!.setFontVariationSettings("'wght' 220, 'wdth' 75")
            if (duo) clockFillPaint!!.setPathEffect(android.graphics.CornerPathEffect(3.8f * u))
            clockFillPaint!!.setTextSize(clockPx)
            clockFillPaint!!.setLetterSpacing(if (duo) .01f else if (rounded) -.01f else -.02f)
            clockShadowPaint = TextPaint(clockFillPaint)
            if (water) clockWetPaint = TextPaint(clockFillPaint)
            if (duo) {
                clockFrostPaint = TextPaint(clockFillPaint)
                duoClockPath = android.graphics.Path()
                duoSubPath = android.graphics.Path()
                duoCharPath = android.graphics.Path()
                duoScaleMatrix = Matrix()
            } else {
                clockStrokePaint = TextPaint(clockFillPaint)
                clockStrokePaint!!.setStyle(Paint.Style.STROKE)
                clockStrokePaint!!.setStrokeCap(Paint.Cap.ROUND)
                clockStrokePaint!!.setStrokeJoin(Paint.Join.ROUND)
            }
            datePaint = TextPaint(Paint.ANTI_ALIAS_FLAG)
            greetPaint = TextPaint(Paint.ANTI_ALIAS_FLAG)
            datePaint!!.setTypeface(Ui.font(ctx, "semibold"))
            greetPaint!!.setTypeface(datePaint!!.getTypeface())
            inkPath = android.graphics.Path()
            inkBounds = RectF()
        }

        fun render(scene: SceneView.LoadedScene?, w: Int, h: Int): Bitmap? {
            // An unscaled foreground has never been shown by itself. Its
            // private pixels are completely overwritten by the opaque base.
            var frame = prepareLayers(scene, w, h)
            val photo = scene!!.takeFrame(w, h)
            if (photo != null) {
                drawLayers(Canvas(photo), scene, w, h)
                photo.prepareToDraw()
                return photo
            }
            if (frame == null) frame = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
            drawScene(Canvas(frame), scene, w, h)
            // A full-bleed photograph covers the frame, so the compositor can
            // skip blending every background pixel on each focus animation.
            if (!scene.bg!!.hasAlpha()) frame.setHasAlpha(false)
            frame.prepareToDraw()
            return frame
        }

        fun prepareLayers(ls: SceneView.LoadedScene?, w: Int, h: Int): Bitmap? {
            if (ls!!.cutout == null) setShade(shadePaint, ls.spec, h)
            return if (ls.withClock) ls.prepareCutout(w, h, shadePaint, bmpPaint) else null
        }

        fun drawScene(canvas: Canvas, ls: SceneView.LoadedScene?, w: Int, h: Int) {
            drawCenterCrop(canvas, ls!!.bg, w, h)
            drawLayers(canvas, ls, w, h)
        }

        private fun drawLayers(canvas: Canvas, ls: SceneView.LoadedScene?, w: Int, h: Int) {
            val sp = ls!!.spec
            if (ls.cutout == null) canvas.drawRect(0f, 0f, w.toFloat(), h.toFloat(), shadePaint)

            if (!ls.withClock) return
            val u = Math.min(w / 960f, h / 540f)
            val isDuo = CLOCK_STYLE_DUO == clock!!.style
            val isRounded = CLOCK_STYLE_ROUNDED == clock.style
            val clockPx = (if (isRounded) sp.clockSizeU * .78f else if (isDuo) sp.clockSizeU * .84f else sp.clockSizeU) * u
            val scaleY = if (isDuo || isRounded) 1.24f else 1f
            prepareClock(isDuo, isRounded, sp.waterSplit, u, clockPx)
            val digitBounds = Rect()
            val shaderMatrix = Matrix()
            val timeStr = clock.time

            // Compute exact 3-line vertical layout with 1 extra line spacing above Greeting
            // and shifted down slightly so the bottom of the clock sits slightly behind the mountain ridge:
            // Line 1: Greeting ("Good morning, Name")
            // Line 2: Date & Weather
            // Line 3: Clock
            val greetPx = 13f * u
            val datePx = 15f * u
            val useUserClockPos = clock.lock || isCustomId(sp.id)
            val activeClockPos = clock.position
            val isCustomRight = !clock.lock && isCustomId(sp.id) && CLOCK_POS_RIGHT == activeClockPos
            val greeting = clock.greeting
            greetPaint!!.setTextSize(greetPx)
            greetPaint!!.setLetterSpacing(-0.01f)
            if (sp.darkDate) {
                greetPaint!!.setColor(Color.argb(185, 22, 32, 29))
                greetPaint!!.clearShadowLayer()
            } else {
                greetPaint!!.setColor(Color.argb(215, 240, 242, 248))
                greetPaint!!.setShadowLayer(7f * u, 0f, 1.5f * u, Color.argb(135, 0, 0, 0))
            }
            val greetW = greetPaint!!.measureText(greeting)
            val fullHeader = clock.header
            datePaint!!.setTextSize(datePx)
            datePaint!!.setLetterSpacing(-0.012f)
            if (sp.darkDate) {
                datePaint!!.setColor(Color.argb(225, 22, 32, 29))
                datePaint!!.clearShadowLayer()
            } else {
                datePaint!!.setColor(Color.argb(246, 248, 248, 252))
                datePaint!!.setShadowLayer(8f * u, 0f, 1.5f * u, Color.argb(145, 0, 0, 0))
            }
            val dateW = datePaint!!.measureText(fullHeader)
            val alignment = if (!useUserClockPos)
                (if (sp.leftAlign) SceneGeometry.PRESET else SceneGeometry.CENTER)
            else if (CLOCK_POS_LEFT == activeClockPos)
                SceneGeometry.LEFT
            else if (CLOCK_POS_RIGHT == activeClockPos) SceneGeometry.RIGHT else SceneGeometry.CENTER
            val kind = if (isDuo) SceneGeometry.DUO else if (isRounded) SceneGeometry.ROUNDED else SceneGeometry.TALL
            clockFillPaint!!.getTextBounds("0847", 0, 4, digitBounds)
            val layout = FloatArray(SceneGeometry.CLOCK_FIELDS)
            SceneGeometry.clock(
                layout, w, u, alignment, isCustomRight, sp.dateTopU, sp.clockTopU,
                sp.dateLeftU, sp.clockLeftU, clockPx, digitBounds.top, clockFillPaint!!.measureText("0"),
                timeStr.length, kind, greetW, dateW
            )
            val dateBaselineY = layout[0]
            val greetBaselineY = layout[1]
            val clockVisualTopY = layout[3]
            val baselineY = layout[4]
            val textW = layout[5]
            val clockX = layout[6]

            if (ls.glassBaked != null) {
                val glass = BitmapShader(ls.glassBaked!!, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP)
                shaderMatrix.reset()
                shaderMatrix.setScale(w.toFloat() / ls.glassBaked!!.getWidth(), h.toFloat() / ls.glassBaked!!.getHeight())
                glass.setLocalMatrix(shaderMatrix)
                clockFillPaint!!.setShader(glass)
            }

            // Both halves of a water reflection share the same digit paths.
            val colon = if (isDuo || isRounded) timeStr.indexOf(':') else -1
            val hours = if (colon < 0) timeStr else timeStr.substring(0, colon)
            val minutes = if (colon < 0) null else timeStr.substring(colon + 1)
            if (isDuo) {
                appendDuoTextPath(
                    clockFillPaint,
                    hours,
                    0f,
                    clockX,
                    baselineY,
                    scaleY,
                    duoClockPath,
                    layout[SceneGeometry.ADVANCE]
                )
                appendDuoTextPath(
                    clockFillPaint,
                    minutes,
                    layout[SceneGeometry.MINUTES_X],
                    clockX,
                    baselineY,
                    scaleY,
                    duoClockPath,
                    layout[SceneGeometry.ADVANCE]
                )
                duoClockPath!!.addCircle(
                    layout[SceneGeometry.COLON_X],
                    layout[SceneGeometry.DOT_TOP],
                    layout[SceneGeometry.DOT_RADIUS],
                    android.graphics.Path.Direction.CW
                )
                duoClockPath!!.addCircle(
                    layout[SceneGeometry.COLON_X],
                    layout[SceneGeometry.DOT_BOTTOM],
                    layout[SceneGeometry.DOT_RADIUS],
                    android.graphics.Path.Direction.CW
                )
            } else {
                clockStrokePaint!!.setStrokeWidth(layout[9])
                clockStrokePaint!!.setColor(
                    if (sp.darkClock)
                        Color.argb(210, 255, 255, 255)
                    else
                        Color.argb(232, 255, 255, 255)
                )
            }
            clockShadowPaint!!.setColor(Color.argb(42, 0, 0, 0))

            if (sp.waterSplit) {
                val waterY = h * 0.55f
                // Above waterline: sharp glass clock
                canvas.save()
                canvas.clipRect(0f, 0f, w.toFloat(), waterY)
                drawStylizedClock(canvas, hours, minutes, layout, scaleY, u, false, sp.darkClock)
                canvas.restore()

                // Below waterline: blurred wet reflection clock
                canvas.save()
                canvas.clipRect(0f, waterY, w.toFloat(), h.toFloat())
                if (ls.glassWetBaked != null) {
                    val wet = BitmapShader(ls.glassWetBaked!!, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP)
                    shaderMatrix.reset()
                    shaderMatrix.setScale(w.toFloat() / ls.glassWetBaked!!.getWidth(), h.toFloat() / ls.glassWetBaked!!.getHeight())
                    wet.setLocalMatrix(shaderMatrix)
                    clockWetPaint!!.setShader(wet)
                }
                drawStylizedClock(canvas, hours, minutes, layout, scaleY, u, true, sp.darkClock)
                canvas.restore()
            } else {
                // The clock sits behind the foreground cutout. Masking it with the cutout
                // silhouette keeps every digit from being sliced: no tip peeks out below the
                // ridge and no dimmer second copy of the clock is left in the semi-transparent
                // fringe where the cutout meets the sky.
                val occluded = ls.fg != null || ls.cutout != null
                if (occluded) {
                    canvas.saveLayer(
                        clockX - 24f * u,
                        clockVisualTopY - 24f * u,
                        clockX + textW + 24f * u,
                        baselineY + 24f * u,
                        null
                    )
                }
                drawStylizedClock(canvas, hours, minutes, layout, scaleY, u, false, sp.darkClock)
                if (occluded) {
                    val fgMaskPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
                    fgMaskPaint.setXfermode(PorterDuffXfermode(PorterDuff.Mode.DST_OUT))
                    if (ls.cutout != null) {
                        ls.cutout!!.mask(canvas, fgMaskPaint)
                    } else {
                        val mask = ls.clockMask(w, h, canvas)
                        setCrop(ls.fg, w, h)
                        mask!!.draw(canvas, fgMaskPaint, srcRect, dstRect)
                    }
                    canvas.restore()
                }
            }

            // 4. Foreground cutout (mountain ridge / volcano / fog hills / rainforest canopy)
            if (ls.cutout != null) {
                ls.cutout!!.fringe(canvas, bmpPaint)
            } else if (ls.fg != null) {
                drawCenterCrop(canvas, ls.fg, w, h)
            }

            // 5. Line 1 (Greeting with person name) + Line 2 (Date & Weather) above the clock
            canvas.drawText(greeting, layout[7], greetBaselineY, greetPaint!!)
            canvas.drawText(fullHeader, layout[8], dateBaselineY, datePaint!!)
        }

        /**
         * Shifts a glyph so its ink sits in the middle of its slot. A narrow "1" then leaves
         * the same space around it as a wide "0", so the row of digits and the colon stay
         * optically centred instead of leaning to one side.
         */
        private fun inkCentredOffset(paint: TextPaint?, s: String?, i: Int, adv: Float): Float {
            inkPath!!.reset()
            paint!!.getTextPath(s, i, i + 1, 0f, 0f, inkPath)
            inkPath!!.computeBounds(inkBounds!!, true)
            val ink = inkBounds!!.width()
            if (ink <= 0f || ink >= adv) return 0f
            return (adv - ink) * 0.5f - inkBounds!!.left
        }

        // Scratch paths belong to this render only. Keep contour order stable
        // because Skia applies the union and hole operations in that order.
        private fun mergeContours(ch: Char) {
            if (measure == null) {
                measure = android.graphics.PathMeasure()
                contours = arrayOfNulls<android.graphics.Path>(3)
            }
            measure!!.setPath(duoCharPath, false)
            var count = 0
            var smallest = -1
            var smallestArea = java.lang.Float.MAX_VALUE
            do {
                if (count == contours!!.size) contours = Arrays.copyOf<android.graphics.Path>(contours, count * 2)
                var part: android.graphics.Path? = contours!![count]
                if (part == null) {
                    part = android.graphics.Path()
                    contours!![count] = part
                } else
                    part.rewind()
                if (!measure!!.getSegment(0f, measure!!.getLength(), part, true)) continue
                part.close()
                if (ch == '6' || ch == '9') {
                    part.computeBounds(inkBounds!!, true)
                    val area = inkBounds!!.width() * inkBounds!!.height()
                    if (area > 0f && area < smallestArea) {
                        smallestArea = area
                        smallest = count
                    }
                }
                count++
            }
            while (measure!!.nextContour())
            measure!!.setPath(null, false)
            if (count < 2) return
            if (merged == null) merged = android.graphics.Path()
            val first = if (smallest == 0) 1 else 0
            merged!!.set(contours!![first]!!)
            for (i in first + 1 until count) {
                if (i != smallest) merged!!.op(contours!![i]!!, android.graphics.Path.Op.UNION)
            }
            if (smallest >= 0) merged!!.op(contours!![smallest]!!, android.graphics.Path.Op.DIFFERENCE)
            duoCharPath!!.set(merged!!)
        }

        /**
         * Builds the condensed Duo path for one group of characters.
         *
         * <p>{@code preX} is the position of the group inside the not yet condensed grid,
         * so it is scaled together with the glyphs. Only {@code destX} (the left edge of
         * the whole clock) is added afterwards. Everything that belongs to the clock -
         * hours, colon and minutes - therefore lives on one and the same condensed grid.
         */
        private fun appendDuoTextPath(
            paint: TextPaint?,
            str: String?,
            preX: Float,
            destX: Float,
            baselineY: Float,
            scaleY: Float,
            outPath: android.graphics.Path?,
            adv: Float
        ) {
            duoSubPath!!.reset()
            val len = str!!.length
            for (i in 0 until len) {
                val advX = preX + adv * i + inkCentredOffset(paint, str, i, adv)
                val ch = str[i]
                duoCharPath!!.reset()
                paint!!.getTextPath(str, i, i + 1, advX, baselineY, duoCharPath)
                if (ch != '0' && ch != '8') {
                    try {
                        mergeContours(ch)
                    } catch (ignored: Exception) {}
                }
                duoSubPath!!.addPath(duoCharPath!!)
            }
            duoScaleMatrix!!.reset()
            duoScaleMatrix!!.setScale(DUO_SCALE_X, scaleY, 0f, baselineY)
            duoScaleMatrix!!.postTranslate(destX, 0f)
            duoSubPath!!.transform(duoScaleMatrix!!)
            outPath!!.addPath(duoSubPath!!)
        }

        /** Draws a string with the same advance for every character, so its width is fixed. */
        private fun drawFixed(canvas: Canvas, paint: TextPaint?, s: String?, x: Float, y: Float, adv: Float) {
            for (i in 0 until s!!.length) {
                canvas.drawText(s, i, i + 1, x + i * adv + inkCentredOffset(paint, s, i, adv), y, paint!!)
            }
        }

        /**
         * Renders the clock in iPhone Duo (frosted translucent glass slab + crisp specular rim matching duo.png),
         * iPhone Rounded, or Tall Glass style, with solid circular frosted-glass colon dots.
         */
        private fun drawStylizedClock(
            canvas: Canvas,
            hours: String,
            minutes: String?,
            layout: FloatArray,
            scaleY: Float,
            u: Float,
            wet: Boolean,
            darkClock: Boolean
        ) {
            val fillP = if (wet) clockWetPaint else clockFillPaint
            val startX = layout[6]
            val baselineY = layout[4]
            val adv = layout[SceneGeometry.ADVANCE]
            if (duoClockPath != null) {
                if (!wet) {
                    clockShadowPaint!!.setAlpha(38)
                    canvas.save()
                    canvas.translate(0f, 3f * u)
                    canvas.drawPath(duoClockPath!!, clockShadowPaint!!)
                    canvas.restore()
                }

                // 1. Refractive blurred background glass fill inside the numerals & colon dots
                fillP!!.setAlpha(if (wet) 155 else 215)
                canvas.drawPath(duoClockPath!!, fillP)

                // 2. Flat translucent white veil over the refractive glass: one even material with
                //    no milky ramp. A dark clock gets no white veil - it would wash the digits out.
                if (!darkClock) {
                    clockFrostPaint!!.setColor(Color.argb(if (wet) 80 else 110, 255, 255, 255))
                    canvas.drawPath(duoClockPath!!, clockFrostPaint!!)
                }
                return
            }

            canvas.save()
            if (scaleY != 1f) {
                canvas.scale(1f, scaleY, startX, baselineY)
            }

            if (minutes == null) {
                // Tall Glass mode
                if (!wet) {
                    drawFixed(canvas, clockShadowPaint, hours, startX, baselineY + 4f * u, adv)
                }
                fillP!!.setAlpha(if (wet) 158 else 255)
                drawFixed(canvas, fillP, hours, startX, baselineY, adv)
                clockStrokePaint!!.setAlpha(if (wet) 55 else 115)
                drawFixed(canvas, clockStrokePaint, hours, startX, baselineY, adv)
                canvas.restore()
                return
            }

            val minsX = layout[SceneGeometry.MINUTES_X]
            val colonCx = layout[SceneGeometry.COLON_X]
            val dotR = layout[SceneGeometry.DOT_RADIUS]
            val dotY1 = layout[SceneGeometry.DOT_TOP]
            val dotY2 = layout[SceneGeometry.DOT_BOTTOM]

            // iPhone Rounded Lock Screen Clock
            if (!wet) {
                clockShadowPaint!!.setAlpha(46)
                drawFixed(canvas, clockShadowPaint, hours, startX, baselineY + 3.5f * u, adv)
                drawFixed(canvas, clockShadowPaint, minutes, minsX, baselineY + 3.5f * u, adv)
            }
            fillP!!.setAlpha(if (wet) 158 else 255)
            drawFixed(canvas, fillP, hours, startX, baselineY, adv)
            drawFixed(canvas, fillP, minutes, minsX, baselineY, adv)
            canvas.drawCircle(colonCx, dotY1, dotR, fillP)
            canvas.drawCircle(colonCx, dotY2, dotR, fillP)

            clockStrokePaint!!.setStrokeWidth(Math.max(1.3f, 0.9f * u))
            clockStrokePaint!!.setAlpha(if (wet) 60 else 135)
            drawFixed(canvas, clockStrokePaint, hours, startX, baselineY, adv)
            drawFixed(canvas, clockStrokePaint, minutes, minsX, baselineY, adv)
            canvas.drawCircle(colonCx, dotY1, dotR, clockStrokePaint!!)
            canvas.drawCircle(colonCx, dotY2, dotR, clockStrokePaint!!)

            canvas.restore()
        }

        private fun drawCenterCrop(canvas: Canvas, bmp: Bitmap?, viewW: Int, viewH: Int) {
            if (bmp == null) return
            setCrop(bmp, viewW, viewH)
            bmpPaint.setAlpha(255)
            canvas.drawBitmap(bmp, srcRect, dstRect, bmpPaint)
        }

        private fun setCrop(bmp: Bitmap?, viewW: Int, viewH: Int) {
            val bw = bmp!!.getWidth()
            val bh = bmp.getHeight()
            if (bw <= 65535 && bh <= 65535) {
                val r = SceneGeometry.crop(bw, bh, viewW, viewH)
                srcRect.set((r.ushr(48)).toInt(), (r.ushr(32)).toInt() and 65535, (r.ushr(16)).toInt() and 65535, r.toInt() and 65535)
                dstRect.set(0f, 0f, viewW.toFloat(), viewH.toFloat())
                return
            }
            val scale = Math.max(viewW.toFloat() / bw, viewH.toFloat() / bh)
            val sw = viewW / scale
            val sh = viewH / scale
            val sx = Math.max(0, Math.round((bw - sw) * 0.5f))
            val sy = Math.max(0, Math.round((bh - sh) * 0.5f))
            srcRect.set(sx, sy, Math.min(bw, Math.round(sx + sw)), Math.min(bh, Math.round(sy + sh)))
            dstRect.set(0f, 0f, viewW.toFloat(), viewH.toFloat())
        }

        companion object {

            fun setShade(shadePaint: Paint, sp: Spec, h: Int) {
                if ("water" == sp.id) {
                    shadePaint.setShader(
                        LinearGradient(
                            0f,
                            0f,
                            0f,
                            h.toFloat(),
                            intArrayOf(Color.argb(56, 14, 22, 40), Color.argb(15, 14, 22, 40), Color.argb(128, 0, 0, 0)),
                            floatArrayOf(0f, 0.45f, 1f),
                            Shader.TileMode.CLAMP
                        )
                    )
                } else if ("dawn" == sp.id) {
                    shadePaint.setShader(
                        LinearGradient(
                            0f,
                            0f,
                            0f,
                            h.toFloat(),
                            intArrayOf(Color.argb(66, 30, 18, 12), Color.argb(20, 30, 18, 12), Color.argb(128, 0, 0, 0)),
                            floatArrayOf(0f, 0.42f, 1f),
                            Shader.TileMode.CLAMP
                        )
                    )
                } else {
                    shadePaint.setShader(
                        LinearGradient(
                            0f,
                            0f,
                            0f,
                            h.toFloat(),
                            intArrayOf(Color.TRANSPARENT, Color.TRANSPARENT, Color.argb(128, 0, 0, 0)),
                            floatArrayOf(0f, 0.60f, 1f),
                            Shader.TileMode.CLAMP
                        )
                    )
                }
            }

            private const val DUO_SCALE_X: Float = 0.86f
        }
    }
}
