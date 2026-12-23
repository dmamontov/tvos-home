// Ported to Kotlin and modified by dmamontov for tvOS Home.
package com.dmamontov.tvoshome

import android.app.Activity
import android.app.AlertDialog
import android.content.Context
import android.content.DialogInterface
import android.content.Intent
import android.content.SharedPreferences
import android.content.pm.ApplicationInfo
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.provider.Settings
import android.text.Editable
import android.text.TextUtils
import android.text.TextWatcher
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.ArrayAdapter
import android.widget.Button
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ListView
import android.widget.TextView
import java.io.BufferedReader
import java.io.File
import java.io.FileOutputStream
import java.io.InputStream
import java.io.InputStreamReader
import java.nio.charset.StandardCharsets
import java.util.ArrayList
import java.util.Collections
import java.util.HashMap
import java.util.HashSet
import java.util.LinkedHashMap
import java.util.LinkedHashSet
import java.util.Locale
import java.util.regex.Pattern

/**
 * Native on-device implementation of CleanYourTV (Beta) inside tvOS Home.
 *
 * Uses the real TV profiles from cleanyourtv/examples bundled under
 * assets/cleanyourtv/index.txt and assets/cleanyourtv/examples/<slug>/debloat.txt,
 * with all safety guards from tools/disable.sh and tools/recovery.py.
 */
object CleanYourTv {

    private const val PREFS: String = "cleanyourtv"
    private const val KEY_MODEL_SLUG: String = "selected_model_slug"
    private const val KEY_MODEL_TITLE: String = "selected_model_title"
    private const val KEY_DISABLED_PKGS: String = "disabled_pkgs_csv"
    private const val KEY_DEBLOAT_DONE_MODEL: String = "debloat_done_model"
    private const val KEY_LAST_DEBLOAT_TS: String = "last_debloat_ts"
    private const val BACKUP_FILENAME: String = "cleanyourtv_disabled_backup.txt"

    /**
     * Exact safety regexes ported from cleanyourtv/tools/disable.sh (CORE_RE and CORE_OK).
     * Any package matching CORE_RE and NOT matching CORE_OK is blocked from being disabled.
     */
    private val CORE_RE: Pattern = Pattern.compile(
        (
            "^(android" +
                "|com\\.android\\.(systemui|settings|tv\\.settings|providers\\..*|inputmethod\\..*| server\\..*|permissioncontroller|packageinstaller| vending|defcontainer|shell|bluetooth|nfc|se|keychain|certinstaller|externalstorage|location\\.fused|networkstack.*|wifi.*|captiveportallogin|pacprocessor|proxyhandler|statementservice|companiondevicemanager|mms\\.service|mtp|ons|rkpdapp|sdksandbox|sharedstoragebackup|vpndialogs|wallpapercropper|htmlviewer)" +
                "|com\\.google\\.android\\.(gms|gsf|gsf\\.login|packageinstaller|permissioncontroller|ext\\.services|ext\\.shared|networkstack.*|captiveportallogin|webview|trichromelibrary|tv\\.frameworkpackagestubs|modulemetadata|ondevicepersonalization\\.services|federatedcompute|sdksandbox|adservices\\.api)" +
                ")$"
            )
    )

    private val CORE_OK: Pattern = Pattern.compile(
        "^com\\.android\\.(providers\\.tv|providers\\.calendar|providers\\.contacts|providers\\.userdictionary|dreams\\..*|printspooler|bips|stk|cellbroadcastreceiver|calllogbackup|managedprovisioning|StatementService)$"
    )

    /**
     * Extra hardware/TV input packages from cleanyourtv/tools/recovery.py and CLAUDE.md
     * that must never be disabled because they break HDMI/tuner inputs or our own home.
     */
    private val NEVER_DISABLE_EXACT: MutableSet<String> = HashSet<String>()

    private val APP_LABEL_CACHE: java.util.concurrent.ConcurrentHashMap<String, String> = java.util.concurrent.ConcurrentHashMap<String, String>()
    private val SAFE_DISABLE_CACHE: java.util.concurrent.ConcurrentHashMap<String, Boolean> = java.util.concurrent.ConcurrentHashMap<String, Boolean>()

    private val KNOWN_SYSTEM_HOME_APPS: Array<Array<String>> = arrayOf<Array<String>>(arrayOf<String>("com.google.android.apps.tv.launcherx", "Google TV Home (LauncherX)", "Stock Google TV Home screen & banner ads"), arrayOf<String>("com.google.android.tungsten.setupwraith", "Google TV Home Watchdog (setupwraith)", "Google TV home screen watchdog (disable together with LauncherX)"), arrayOf<String>("com.google.android.tvlauncher", "Android TV Home", "Stock Android TV Home screen"), arrayOf<String>("com.google.android.leanbacklauncher", "Android TV Home (Leanback)", "Stock Android TV Leanback home"), arrayOf<String>("org.droidtv.ui.home", "Philips TV Home UI (org.droidtv.ui.home)", "Philips OEM home screen"), arrayOf<String>("org.droidtv.home", "Philips Home (org.droidtv.home)", "Philips OEM Home screen"), arrayOf<String>("com.tpvision.home", "Philips / TPVision Home (com.tpvision.home)", "Philips OEM Home screen"), arrayOf<String>("com.tcl.cyberui", "TCL CyberUI Home (com.tcl.cyberui)", "TCL OEM Home screen"), arrayOf<String>("com.tcl.tv.launcher", "TCL TV Home (com.tcl.tv.launcher)", "TCL OEM TV home screen"), arrayOf<String>("com.tcl.launcher", "TCL Home (com.tcl.launcher)", "TCL OEM home screen"), arrayOf<String>("com.falcon.launcher", "TCL / Falcon Home", "TCL / iFFALCON OEM home screen"), arrayOf<String>("com.ffalcon.launcher", "FFALCON Home", "FFALCON OEM home screen"), arrayOf<String>("com.hisense.tv.launcher", "Hisense TV Home", "Hisense OEM TV Home screen"), arrayOf<String>("com.mi.tv.launcher", "Xiaomi PatchWall / Mi TV Home", "Xiaomi OEM TV Home screen"), arrayOf<String>("com.mitv.tvhome", "Mi TV Home", "Xiaomi OEM TV Home screen"), arrayOf<String>("com.sony.dtv.homemenu", "Sony Bravia Home Menu", "Sony OEM TV Home menu"), arrayOf<String>("com.skyworth.tvos.launcher", "Skyworth TV Home", "Skyworth OEM TV Home screen"), arrayOf<String>("com.coocaa.tv.launcher", "Coocaa TV Home", "Coocaa OEM TV Home screen"), arrayOf<String>("com.haier.tv.launcher", "Haier TV Home", "Haier OEM TV Home screen"), arrayOf<String>("com.homwee.launcher", "Haier / Homwee TV Home", "Haier OEM TV Home screen"), arrayOf<String>("com.zeasn.whaleos.launcher", "WhaleOS / Zeasn TV Home", "Zeasn OEM TV Home screen"), arrayOf<String>("com.sdmc.launcher", "SDMC TV Home", "SDMC OEM TV Home screen"), arrayOf<String>("com.amazon.tv.launcher", "Fire TV Home", "Amazon OEM TV Home screen"), arrayOf<String>("com.amazon.firehomestarter", "Fire TV Home Starter", "Amazon Fire OS Home button interceptor"))
    init {
        NEVER_DISABLE_EXACT.add("com.dmamontov.tvoshome")
        NEVER_DISABLE_EXACT.add("com.cltv.mal")
        NEVER_DISABLE_EXACT.add("com.mediatek.tis")
        NEVER_DISABLE_EXACT.add("com.mediatek.tv.service")
        NEVER_DISABLE_EXACT.add("com.mediatek.tv.agent")
        NEVER_DISABLE_EXACT.add("com.android.tv.settings")
        NEVER_DISABLE_EXACT.add("com.android.settings")
        NEVER_DISABLE_EXACT.add("com.android.systemui")
        NEVER_DISABLE_EXACT.add("com.android.vending")
        NEVER_DISABLE_EXACT.add("com.google.android.gms")
        NEVER_DISABLE_EXACT.add("com.google.android.gsf")
        NEVER_DISABLE_EXACT.add("com.google.android.webview")
        NEVER_DISABLE_EXACT.add("org.droidtv.playtv")
        NEVER_DISABLE_EXACT.add("org.droidtv.tunerservice")
        NEVER_DISABLE_EXACT.add("org.droidtv.channels")
        NEVER_DISABLE_EXACT.add("com.android.tv")
        NEVER_DISABLE_EXACT.add("com.google.android.tv")
        NEVER_DISABLE_EXACT.add("com.xiaomi.bluetooth")
        NEVER_DISABLE_EXACT.add("com.mi.bluetooth")
        NEVER_DISABLE_EXACT.add("com.xiaomi.mitv.bluetooth")
        NEVER_DISABLE_EXACT.add("com.mitv.bluetooth")
    }

    class ModelEntry(val slug: String, val title: String, val headerMeta: String, val packages: List<String>)

    class DebloatItem(val pkg: String, val appLabel: String?, val description: String, val optionalChoice: Boolean, var checked: Boolean)

    class ModelMatch(val entry: ModelEntry, val score: Int, val reason: String)

    private fun tr(c: Context, en: String, tr: String): String {
        return I18n.s(c, en, tr)
    }

    private fun prefs(c: Context): SharedPreferences {
        return c.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
    }

    private fun dialog(c: Context, title: String): AlertDialog.Builder {
        return TvDialog(c)
            .setTitle(title)
    }

    // ================================================================ Model Index & Parsing

    @Synchronized fun loadIndex(c: Context): List<ModelEntry>? {
        val cached = ModelIndex.cached
        if (cached != null) return cached
        val parser = ModelIndex()
        val list = ArrayList<ModelEntry>()
        try {
            c.getAssets().open("cleanyourtv/index.txt").use({ `is` ->
                BufferedReader(InputStreamReader(`is`, StandardCharsets.UTF_8)).use({ br ->
                    while (true) {
                        val line = br.readLine() ?: break
                        if (line.isEmpty()) continue
                        val item = parser.read(line)
                        if (item != null) list.add(item)
                    }
                })
            })
        } catch (unavailable: java.io.IOException) {
            return list // Don't retain a partial catalog on a transient read failure.
        }

        ModelIndex.cached = list
        return list
    }

    fun findModelBySlug(c: Context, slug: String?): ModelEntry? {
        if (slug == null || slug.isEmpty()) return null
        for (m in loadIndex(c)!!) {
            if (m.slug.equals(slug, ignoreCase = true)) return m
        }
        return null
    }

    fun getSelectedModelSlug(c: Context): String {
        val saved = prefs(c).getString(KEY_MODEL_SLUG, "").orEmpty()
        return findModelBySlug(c,saved)?.slug.orEmpty()
    }

    fun getSelectedModelSummary(c: Context): String {
        val slug = getSelectedModelSlug(c)
        if (slug.isEmpty()) {
            return tr(c, "Tap to detect / select…", "Algılamak / seçmek için dokunun…")
        }
        val entry = findModelBySlug(c, slug)
        if (entry != null) {
            return entry.title + " (" + entry.slug + ")"
        }
        val savedTitle = prefs(c).getString(KEY_MODEL_TITLE, slug)
        return savedTitle + " (" + slug + ")"
    }

    fun setSelectedModel(c: Context, entry: ModelEntry?) {
        if (entry == null) return
        prefs(c).edit()
            .putString(KEY_MODEL_SLUG, entry.slug)
            .putString(KEY_MODEL_TITLE, entry.title)
            .apply()
    }

    // ================================================================ Status & Saved Disabled Data

    fun getSavedDisabledPackages(c: Context): List<String> {
        val csv = prefs(c).getString(KEY_DISABLED_PKGS, "")
        val out = ArrayList<String>()
        if (csv != null && !csv.isEmpty()) {
            for (pkg in PackageLists.parse(csv, PackageLists.DISABLED)) if (pkg != null) out.add(pkg)
        }
        if (!out.isEmpty()) return out
        // Fallback to backup file in filesDir
        val f = File(c.getFilesDir(), BACKUP_FILENAME)
        if (f.exists()) {
            try {
                BufferedReader(java.io.FileReader(f)).use({ br ->
                    while (true) {
                        val line = br.readLine() ?: break
                        val pt = line.trim({ it <= ' ' })
                        if (!pt.isEmpty() && !pt.startsWith("#") && !out.contains(pt)) {
                            out.add(pt)
                        }
                    }
                })
            } catch (ignored: Throwable) {}
        }
        return out
    }

    private fun saveDisabledPackages(c: Context, modelSlug: String?, newlyDisabled: List<String>) {
        val merged = LinkedHashSet<String>(getSavedDisabledPackages(c))
        merged.addAll(newlyDisabled)
        val csv = CatalogOrder.save(merged)
        prefs(c).edit()
            .putString(KEY_DISABLED_PKGS, csv)
            .putString(KEY_DEBLOAT_DONE_MODEL, if (modelSlug != null) modelSlug else "")
            .putLong(KEY_LAST_DEBLOAT_TS, System.currentTimeMillis())
            .apply()

        // Also persist to a plain text backup file
        val f = File(c.getFilesDir(), BACKUP_FILENAME)
        try {
            FileOutputStream(f, false).use({ fos ->
                val sb = StringBuilder()
                sb.append("# CleanYourTV disabled packages backup\n")
                sb.append("# Model: ").append(modelSlug).append("\n")
                for (pkg in merged) {
                    sb.append(pkg).append("\n")
                }
                fos.write(sb.toString().toByteArray(StandardCharsets.UTF_8))
                fos.flush()
            })
        } catch (ignored: Throwable) {}
    }

    private fun clearSavedDisabledPackages(c: Context) {
        prefs(c).edit()
            .remove(KEY_DISABLED_PKGS)
            .remove(KEY_DEBLOAT_DONE_MODEL)
            .apply()
        val f = File(c.getFilesDir(), BACKUP_FILENAME)
        if (f.exists()) {
            f.delete()
        }
    }

    /**
     * Decides whether debloat is Done or Not done based on the selected TV model
     * and the actual disabled state of packages from that model on the TV.
     */
    fun isDebloatDone(c: Context): Boolean {
        val slug = getSelectedModelSlug(c)
        if (slug.isEmpty()) return false

        val entry = findModelBySlug(c, slug)
        if (entry == null || entry.packages.isEmpty()) return false

        val pm = c.getPackageManager()
        var installedFromProfile = 0
        var disabledFromProfile = 0
        for (pkg in entry.packages) {
            try {
                val ai = pm.getApplicationInfo(pkg, 0)
                if (ai != null) {
                    installedFromProfile++
                    if (!ai.enabled) disabledFromProfile++
                }
            } catch (ignored: Throwable) {}
        }
        return installedFromProfile > 0 && disabledFromProfile == installedFromProfile
    }

    fun getDebloatStatusSummary(c: Context): String {
        val slug = getSelectedModelSlug(c)
        if (slug.isEmpty()) {
            return tr(c, "Not done (Select TV model first)", "Yapılmadı (Önce TV modelini seçin)")
        }
        val entry = findModelBySlug(c, slug)
        val pm = c.getPackageManager()
        var disabledCount = 0
        var installedCount = 0
        if (entry != null) {
            for (pkg in entry.packages) {
                try {
                    val ai = pm.getApplicationInfo(pkg, 0)
                    if (ai != null) {
                        installedCount++
                        if (!ai.enabled) disabledCount++
                    }
                } catch (ignored: Throwable) {}
            }
        }
        val saved = getSavedDisabledPackages(c)
        if (isDebloatDone(c)) {
            val count = disabledCount
            return tr(c, "Done (" + count + " apps disabled)", "Tamamlandı (" + count + " uygulama devre dışı)")
        }
        if (disabledCount > 0) {
            return tr(
                c,
                "Not done (" + disabledCount + "/" + installedCount + " disabled)",
                "Yapılmadı (" + disabledCount + "/" + installedCount + " devre dışı)"
            )
        }
        return tr(c, "Not done", "Yapılmadı")
    }

    fun getSavedDisabledSummary(c: Context): String {
        val saved = getSavedDisabledPackages(c)
        if (saved.isEmpty()) {
            return tr(c, "None saved", "Kayıt yok")
        }
        return saved.size.toString() + " " + tr(c, "apps", "uygulama")
    }

    // ================================================================ Safety Guards

    /**
     * Returns true if {@code pkg} or {@code appLabel} is a critical system service (such as MiBluetooth)
     * that must NEVER be disabled under any circumstances, even in Manual Debloat.
     */
    fun isCriticalProtectedService(pkg: String?, appLabel: String?): Boolean {
        if (pkg != null) {
            val lowPkg = pkg.lowercase(Locale.US)
            if ((
                lowPkg == "com.xiaomi.bluetooth" ||
                    lowPkg == "com.mi.bluetooth" ||
                    lowPkg == "com.xiaomi.mitv.bluetooth" ||
                    lowPkg == "com.mitv.bluetooth" ||
                    lowPkg.contains("mibluetooth") ||
                    lowPkg.contains("xiaomi.bluetooth")
                )
            ) {
                return true
            }
        }
        if (appLabel != null) {
            val lowLabel = appLabel.lowercase(Locale.US).replace(" ", "")
            if (lowLabel.contains("mibluetooth")) {
                return true
            }
        }
        return false
    }

    /**
     * Checks whether a package is safe to disable according to cleanyourtv/tools/disable.sh
     * and recovery.py (never disables core system packages, TV input hardware services, or tvOS Home).
     */
    fun isSafeToDisable(c: Context, pkg: String?): Boolean {
        if (pkg == null || pkg.isEmpty()) return false
        if ("android" == pkg) return false
        val cached = SAFE_DISABLE_CACHE.get(pkg)
        if (cached != null) return cached
        if (NEVER_DISABLE_EXACT.contains(pkg) || isCriticalProtectedService(pkg, null)) {
            SAFE_DISABLE_CACHE.put(pkg, false)
            return false
        }
        if (CORE_RE.matcher(pkg).matches() && !CORE_OK.matcher(pkg).matches()) {
            SAFE_DISABLE_CACHE.put(pkg, false)
            return false
        }
        // Protect TV input hardware services (HDMI / tuner inputs)
        try {
            val pm = c.getPackageManager()
            if ((pm.checkPermission("android.permission.TV_INPUT_HARDWARE", pkg) == PackageManager.PERMISSION_GRANTED)) {
                SAFE_DISABLE_CACHE.put(pkg, false)
                return false
            }
        } catch (ignored: Throwable) {}

        SAFE_DISABLE_CACHE.put(pkg, true)
        return true
    }

    // ================================================================ Model Matching (Hardware + ADB Package Similarity)

    class HardwareMatchResult(val exactSingleMatch: ModelMatch?, val candidates: List<ModelMatch>, val deviceDescription: String)

    /**
     * Searches the CleanYourTV profiles for exact or similar TV model/brand/device/product matches.
     */
    fun findHardwareMatches(c: Context): HardwareMatchResult {
        val model = if (Build.MODEL != null) Build.MODEL.trim({ it <= ' ' }) else ""
        val brand = if (Build.BRAND != null) Build.BRAND.trim({ it <= ' ' }) else ""
        val manufacturer = if (Build.MANUFACTURER != null) Build.MANUFACTURER.trim({ it <= ' ' }) else ""
        val device = if (Build.DEVICE != null) Build.DEVICE.trim({ it <= ' ' }) else ""
        val product = if (Build.PRODUCT != null) Build.PRODUCT.trim({ it <= ' ' }) else ""

        val query = ModelIndex.query(brand, manufacturer, model, product, device)
        val models = loadIndex(c)
        val scores = IntArray(models!!.size)
        val flags = ByteArray(scores.size)
        for (i in scores.indices) {
            val result = query.rank(models.get(i))
            scores[i] = result.ushr(6)
            flags[i] = (result and 63).toByte()
        }
        val order = PackageProfiles.best(scores, true)
        val combined = ArrayList<ModelMatch>(order!!.size)
        for (index in order) {
            val entry = models.get(index)
            val result = flags[index].toInt()
            val reasons = ArrayList<String>()
            if ((result and 1) != 0) reasons.add(tr(c, "Exact model match", "Tam model eşleşmesi"))
            if ((result and 2) != 0) reasons.add(tr(c, "Exact model code match", "Tam model kodu eşleşmesi"))
            if ((result and 4) != 0) reasons.add(tr(c, "Model: " + model, "Model: " + model))
            if ((result and 8) != 0) reasons.add(tr(c, "Product: " + product, "Ürün kodu: " + product))
            if ((result and 16) != 0) reasons.add(tr(c, "Board/Device: " + device, "Anakart/Cihaz: " + device))
            if ((result and 32) != 0)
                reasons.add(
                    tr(
                        c,
                        "Brand/OEM: " + (if (brand.isEmpty()) manufacturer else brand),
                        "Marka/Üretici: " + (if (brand.isEmpty()) manufacturer else brand)
                    )
                )
            if (reasons.isEmpty()) reasons.add(tr(c, "Similar model name", "Benzer model adı"))

            combined.add(ModelMatch(entry, scores[index], TextUtils.join(" • ", reasons)))
        }

        val desc = (
            (if (brand.isEmpty()) manufacturer else brand) + " " + model +
                (if (device.isEmpty()) "" else " (" + device + (if (product.isEmpty()) "" else " / " + product) + ")")
            )

        val singleExact = if (combined.size == 1 && combined.get(0).score >= 100)
            combined.get(0)
        else
            null
        return HardwareMatchResult(singleExact, combined, desc.trim({ it <= ' ' }))
    }

    /**
     * Pulls the full package list from ADB (`pm list packages --user 0`, falling back to PackageManager)
     * and ranks all CleanYourTV models primarily by OEM/vendor-specific package overlap
     * (e.g. TCL `com.tcl.*`/`com.falcon.*`, Philips `org.droidtv.*`/`com.tpvision.*`, Sony `com.sony.*`,
     * Xiaomi `com.mitv.*`/`com.xiaomi.*`, Hisense `com.hisense.*`/`com.jamdeo.*`, Skyworth/Coocaa, Haier,
     * Vestel/Beko, CVTE, Zeasn, SDMC, Realtek, Amlogic, MediaTek) plus hardware/board/brand metadata.
     */
    fun findPackageSimilarityMatches(c: Context, installedPkgs: Set<String>): List<ModelMatch> {
        val hwText = (
            (
                (if (Build.BRAND != null) Build.BRAND else "") + " " +
                    (if (Build.MANUFACTURER != null) Build.MANUFACTURER else "") + " " +
                    (if (Build.MODEL != null) Build.MODEL else "") + " " +
                    (if (Build.DEVICE != null) Build.DEVICE else "") + " " +
                    (if (Build.PRODUCT != null) Build.PRODUCT else "")
                )
            ).lowercase(Locale.US)
        val deviceLow = if (Build.DEVICE != null) Build.DEVICE.trim({ it <= ' ' }).lowercase(Locale.US) else ""
        val productLow = if (Build.PRODUCT != null) Build.PRODUCT.trim({ it <= ' ' }).lowercase(Locale.US) else ""
        val modelLow = if (Build.MODEL != null) Build.MODEL.trim({ it <= ' ' }).lowercase(Locale.US) else ""

        val models = loadIndex(c)
        val ranked = PackageProfiles(models, installedPkgs, hwText, modelLow, deviceLow, productLow)
        val matches = ArrayList<ModelMatch>(ranked.order!!.size)
        for (index in ranked.order) {
            val entry = models!!.get(index)
            val pos = index * PackageProfiles.FIELDS
            val row = ranked.rows
            val score = row[pos + PackageProfiles.SCORE]
            val totalMatched = row[pos + PackageProfiles.MATCHED]
            val oemMatched = row[pos + PackageProfiles.OEM]
            val modelOemCount = row[pos + PackageProfiles.VENDORS]
            val common = row[pos + PackageProfiles.COMMON]
            val oemDetail: String
            if (oemMatched > 0) {
                val sampleOem = StringBuilder()
                for (i in 0 until Math.min(3, oemMatched)) {
                    if (i != 0) sampleOem.append(", ")
                    val pkg = entry.packages.get(row[pos + PackageProfiles.SAMPLE + i])
                    sampleOem.append(shortPkgName(pkg))
                }
                oemDetail = tr(
                    c,
                    oemMatched.toString() + "/" + modelOemCount + " OEM pkgs: " + sampleOem,
                    oemMatched.toString() + "/" + modelOemCount + " üretici paketi: " + sampleOem
                )
            } else if (common != 0) {
                val matchedFamilyName = ranked.firstFamily(common)
                oemDetail = tr(c, "OEM family: " + matchedFamilyName, "Üretici ailesi: " + matchedFamilyName)
            } else {
                oemDetail = tr(c, "Generic Android TV / Google TV profile", "Genel Android TV / Google TV profili")
            }

            val reason = tr(
                c,
                totalMatched.toString() + "/" + entry.packages.size + " apps (" + oemDetail + ")",
                totalMatched.toString() + "/" + entry.packages.size + " uygulama (" + oemDetail + ")"
            )
            matches.add(ModelMatch(entry, score, reason))
        }
        return matches
    }

    fun shortPkgName(pkg: String): String {
        var end = pkg.length
        while (end > 0 && pkg[end - 1] == '.') --end
        val dot = pkg.lastIndexOf('.', end - 1)
        return if (dot < 0) pkg else pkg.substring(pkg.lastIndexOf('.', dot - 1) + 1, end)
    }

    /**
     * Fetches the full installed package set from PackageManager (instant with QUERY_ALL_PACKAGES)
     * plus a single combined ADB `pm list packages` query.
     */
    fun fetchInstalledPackages(c: Context, outEnabled: MutableSet<String>?, outDisabled: MutableSet<String>?): Set<String> {
        val all = HashSet<String>()
        var gotAdbLists = false
        try {
            val combinedOut = LocalAdb.execShellOutput(
                c,
                "pm list packages -e --user current; echo '__CYT_DISABLED__'; pm list packages -d --user current"
            )
            if (combinedOut != null && !combinedOut.isEmpty()) {
                gotAdbLists = PackageLists.mergeReport(combinedOut, all, outEnabled, outDisabled)
            }
        } catch (ignored: Throwable) {}

        // Fallback for this Android user only. Exclude applications removed for this user.
        try {
            val pm = c.getPackageManager()
            val flags = PackageManager.MATCH_DISABLED_COMPONENTS
            val pis = pm.getInstalledPackages(flags)
            if (pis != null) {
                for (pi in pis) {
                    if (pi == null || pi.packageName == null) continue
                    val pkg = pi.packageName
                    all.add(pkg)
                    if (!gotAdbLists && pi.applicationInfo != null) {
                        val enabled = isPackageCurrentlyEnabled(pm, pkg, pi.applicationInfo)
                        if (enabled) {
                            if (outEnabled != null) outEnabled.add(pkg)
                        } else {
                            if (outDisabled != null) outDisabled.add(pkg)
                        }
                    }
                }
            }
        } catch (ignored: Throwable) {}

        return all
    }

    fun isPackageCurrentlyEnabled(pm: PackageManager, pkg: String, ai: ApplicationInfo?): Boolean {
        try {
            val state = pm.getApplicationEnabledSetting(pkg)
            if ((
                state == PackageManager.COMPONENT_ENABLED_STATE_DISABLED ||
                    state == PackageManager.COMPONENT_ENABLED_STATE_DISABLED_USER ||
                    state == PackageManager.COMPONENT_ENABLED_STATE_DISABLED_UNTIL_USED
                )
            ) {
                return false
            }
            if (state == PackageManager.COMPONENT_ENABLED_STATE_ENABLED) {
                return true
            }
        } catch (ignored: Throwable) {}

        return ai == null || ai.enabled
    }

    @JvmOverloads fun showChooseModelFlow(activity: Activity, onChanged: Runnable?, autoContinueToDebloat: Boolean = false) {
        val hw = findHardwareMatches(activity)

        // If the user has not chosen a model yet and there is an exact single TV model match, select it directly
        if (getSelectedModelSlug(activity).isEmpty() && hw.exactSingleMatch != null) {
            setSelectedModel(activity, hw.exactSingleMatch.entry)
            if (onChanged != null) onChanged.run()
            if (autoContinueToDebloat) {
                startDebloatFlow(activity, onChanged)
            } else {
                dialog(activity, tr(activity, "TV Model Matched", "TV Modeli Eşleşti"))
                    .setMessage(
                        tr(
                            activity,
                            (
                                "Exact TV model found and selected automatically:\n\n• " +
                                    hw.exactSingleMatch.entry.title + " (" + hw.exactSingleMatch.entry.slug + ")\n" +
                                    hw.exactSingleMatch.reason
                                ),
                            (
                                "Tam TV modeli bulundu ve otomatik olarak seçildi:\n\n• " +
                                    hw.exactSingleMatch.entry.title + " (" + hw.exactSingleMatch.entry.slug + ")\n" +
                                    hw.exactSingleMatch.reason
                                )
                        )
                    )
                    .setPositiveButton(tr(activity, "OK", "Tamam"), null)
                    .setNeutralButton(
                        tr(activity, "Change Model…", "Modeli Değiştir…"),
                        { d, w -> showCandidateMatchesDialog(activity, hw, onChanged, false) }
                    )
                    .show()
            }
            return
        }

        // If no hardware/brand matches exist at all, automatically scan via ADB package similarity!
        if (hw.candidates.isEmpty()) {
            runAdbPackageSimilarityScan(activity, hw.deviceDescription, onChanged, autoContinueToDebloat)
            return
        }

        // Multiple similar model / brand options exist -> open popup asking user which is closer to their TV model
        showCandidateMatchesDialog(activity, hw, onChanged, autoContinueToDebloat)
    }

    private class SpacedRowItem(val title: String, val subtitle: String?, val selected: Boolean)

    private fun dp(c: Context, dpVal: Float): Int {
        return Ui.px(c, dpVal)
    }

    private fun createSpacedAdapter(activity: Activity, rows: List<SpacedRowItem>): ArrayAdapter<SpacedRowItem> {
        return object : ArrayAdapter<SpacedRowItem>(activity, 0, rows) {
            public override fun getView(position: Int, convertView: View?, parent: ViewGroup): View {
                val box: LinearLayout
                val tvTitle: TextView
                val tvSub: TextView
                if (convertView is LinearLayout && convertView.getTag()?.javaClass == Array<TextView>::class.java) {
                    box = convertView as LinearLayout
                    val refs = box.getTag() as Array<TextView>
                    tvTitle = refs[0]
                    tvSub = refs[1]
                } else {
                    box = LinearLayout(activity)
                    box.setOrientation(LinearLayout.VERTICAL)
                    box.setGravity(Gravity.CENTER_VERTICAL)
                    val padH = dp(activity, 16f)
                    val padV = dp(activity, 11f)
                    box.setPadding(padH, padV, padH, padV)

                    val cardBg = GradientDrawable()
                    cardBg.setCornerRadius(dp(activity, 10f).toFloat())
                    cardBg.setColor(0x16FFFFFF)
                    box.setBackground(cardBg)

                    tvTitle = TextView(activity)
                    Ui.type(tvTitle, "semibold", 15.5f)
                    tvTitle.setIncludeFontPadding(false)
                    tvTitle.setTextColor(-0xb0b0a)
                    tvTitle.setSingleLine(true)
                    tvTitle.setEllipsize(TextUtils.TruncateAt.END)
                    box.addView(
                        tvTitle,
                        LinearLayout.LayoutParams(
                            ViewGroup.LayoutParams.MATCH_PARENT,
                            ViewGroup.LayoutParams.WRAP_CONTENT
                        )
                    )

                    tvSub = TextView(activity)
                    Ui.type(tvSub, "regular", 12.5f)
                    tvSub.setIncludeFontPadding(false)
                    tvSub.setTextColor(-0x55000001)
                    tvSub.setMaxLines(2)
                    tvSub.setEllipsize(TextUtils.TruncateAt.END)
                    val slp = LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.WRAP_CONTENT
                    )
                    slp.topMargin = dp(activity, 4f)
                    box.addView(tvSub, slp)

                    box.setTag(arrayOf<TextView>(tvTitle, tvSub))
                }

                val item = getItem(position)
                if (item != null) {
                    tvTitle.setText(if (item.selected) "✓  " + item.title else item.title)
                    tvTitle.setTextColor(if (item.selected) -0x951f75 else -0xb0b0a)
                    if (item.subtitle != null && !item.subtitle.isEmpty()) {
                        tvSub.setVisibility(View.VISIBLE)
                        tvSub.setText(item.subtitle)
                    } else {
                        tvSub.setVisibility(View.GONE)
                    }
                }
                return box
            }
        }
    }

    private fun styleDialogButtons(activity: Activity, dlg: AlertDialog?) {
        if (dlg == null) return
        val btnIds = intArrayOf(DialogInterface.BUTTON_POSITIVE, DialogInterface.BUTTON_NEUTRAL, DialogInterface.BUTTON_NEGATIVE)
        val marginH = dp(activity, 6f)
        val marginV = dp(activity, 5f)
        val padH = dp(activity, 14f)
        val padV = dp(activity, 8f)
        var parentBar: ViewGroup? = null
        for (id in btnIds) {
            val b = dlg.getButton(id)
            if (b == null) continue
            b.setPadding(padH, padV, padH, padV)
            val lp = b.getLayoutParams()
            if (lp is ViewGroup.MarginLayoutParams) {
                val mlp = lp as ViewGroup.MarginLayoutParams
                mlp.setMargins(marginH, marginV, marginH, marginV)
                b.setLayoutParams(mlp)
            }
            if (b.getParent() is ViewGroup) {
                parentBar = b.getParent() as ViewGroup
            }
        }
        if (parentBar != null) {
            parentBar.setPadding(dp(activity, 12f), dp(activity, 8f), dp(activity, 12f), dp(activity, 8f))
            parentBar.setClipToPadding(false)
            parentBar.setClipChildren(false)
        }
    }

    private fun applyDialogListSpacing(activity: Activity, dlg: AlertDialog?) {
        if (dlg == null) return
        val lv = dlg.getListView()
        if (lv != null) {
            lv.setDivider(ColorDrawable(Color.TRANSPARENT))
            lv.setDividerHeight(dp(activity, 9f))
            val padH = dp(activity, 14f)
            val padV = dp(activity, 8f)
            lv.setPadding(padH, padV, padH, padV)
            lv.setClipToPadding(false)
        }
        styleDialogButtons(activity, dlg)
    }

    private fun showCandidateMatchesDialog(
        activity: Activity,
        hw: HardwareMatchResult,
        onChanged: Runnable?,
        autoContinueToDebloat: Boolean
    ) {
        val candidates = hw.candidates
        val currentSlug = getSelectedModelSlug(activity)

        val rows = ArrayList<SpacedRowItem>()
        for (m in candidates) {
            val isCurrent = m.entry.slug.equals(currentSlug, ignoreCase = true)
            val sub = "[" + m.entry.slug + "]  •  " + m.reason
            rows.add(SpacedRowItem(m.entry.title, sub, isCurrent))
        }
        val idxScanApps = rows.size
        rows.add(
            SpacedRowItem(
                tr(activity, "🔍 Scan Installed System Apps via ADB", "🔍 ADB ile Yüklü Sistem Uygulamalarını Tara"),
                tr(
                    activity,
                    "Pull full app list from ADB and match models by system/OEM package names",
                    "ADB'den tam uygulama listesini çek ve sistem/üretici paket adlarına göre eşleştir"
                ),
                false
            )
        )
        val idxBrowseAll = rows.size
        rows.add(
            SpacedRowItem(
                tr(activity, "📋 Browse All TV Models", "📋 Tüm TV Modeline Göz At"),
                tr(
                    activity,
                    "View or filter the complete list of supported TV models",
                    "Desteklenen tüm TV modellerinin tam listesini görüntüle veya filtrele"
                ),
                false
            )
        )

        val title = tr(
            activity,
            "Choose Closest TV Model — " + hw.deviceDescription,
            "En Yakın TV Modelini Seçin — " + hw.deviceDescription
        )

        val adapter = createSpacedAdapter(activity, rows)
        val dlg = dialog(activity, title)
            .setAdapter(adapter, { d, which ->
                if (which == idxScanApps) {
                    runAdbPackageSimilarityScan(activity, hw.deviceDescription, onChanged, autoContinueToDebloat)
                } else if (which == idxBrowseAll) {
                    showBrowseAllModelsDialog(activity, "", onChanged, autoContinueToDebloat)
                } else if (which >= 0 && which < candidates.size) {
                    val picked = candidates.get(which).entry
                    setSelectedModel(activity, picked)
                    if (onChanged != null) onChanged.run()
                    if (autoContinueToDebloat) {
                        startDebloatFlow(activity, onChanged)
                    }
                }
            })
            .setPositiveButton(tr(activity, "🔍 Search…", "🔍 Model Ara…"), { d, w -> promptFilterQuery(activity, "", onChanged, autoContinueToDebloat) })
            .setNeutralButton(tr(activity, "Scan Apps (ADB)", "Uygulamaları Tara"), { d, w -> runAdbPackageSimilarityScan(activity, hw.deviceDescription, onChanged, autoContinueToDebloat) })
            .setNegativeButton(tr(activity, "Cancel", "İptal"), null)
            .create()
        dlg.show()
        applyDialogListSpacing(activity, dlg)
    }

    private fun runAdbPackageSimilarityScan(
        activity: Activity,
        deviceDesc: String,
        onChanged: Runnable?,
        autoContinueToDebloat: Boolean
    ) {
        val progress = dialog(activity, tr(activity, "Scanning TV System Apps…", "TV Sistem Uygulamaları Taranıyor…"))
            .setMessage(
                tr(
                    activity,
                    "Pulling full package list from ADB and comparing system/OEM package names across TV models…",
                    "ADB üzerinden tam uygulama listesi çekiliyor ve TV modelinin sistem/üretici paket adlarıyla karşılaştırılıyor…"
                )
            )
            .setCancelable(false)
            .create()
        progress.show()

        Thread({
            val installed = fetchInstalledPackages(activity, null, null)
            val pkgMatches = findPackageSimilarityMatches(activity, installed)
            activity.runOnUiThread({
                if (activity.isFinishing()) return@runOnUiThread
                try {
                    progress.dismiss()
                } catch (ignored: Throwable) {}

                showPackageSimilarityResultsDialog(activity, deviceDesc, installed.size, pkgMatches, onChanged, autoContinueToDebloat)
            })
        }, "cleanyourtv-pkg-scan").start()
    }

    private fun showPackageSimilarityResultsDialog(
        activity: Activity,
        deviceDesc: String,
        totalInstalled: Int,
        pkgMatches: List<ModelMatch>,
        onChanged: Runnable?,
        autoContinueToDebloat: Boolean
    ) {
        val currentSlug = getSelectedModelSlug(activity)
        val rows = ArrayList<SpacedRowItem>()
        for (m in pkgMatches) {
            val isCurrent = m.entry.slug.equals(currentSlug, ignoreCase = true)
            val sub = "[" + m.entry.slug + "]  •  " + m.reason
            rows.add(SpacedRowItem(m.entry.title, sub, isCurrent))
        }
        val idxBrowseAll = rows.size
        rows.add(
            SpacedRowItem(
                tr(activity, "📋 Browse All TV Models", "📋 Tüm TV Modeline Göz At"),
                tr(
                    activity,
                    "View or filter the complete list of supported TV models",
                    "Desteklenen tüm TV modellerinin tam listesini görüntüle veya filtrele"
                ),
                false
            )
        )

        val title = tr(
            activity,
            "Models with Similar System Apps (" + totalInstalled + " apps scanned)",
            "Benzer Sistem Uygulamalarına Sahip Modeller (" + totalInstalled + " uygulama tarandı)"
        )

        val adapter = createSpacedAdapter(activity, rows)
        val dlg = dialog(activity, title)
            .setAdapter(adapter, { d, which ->
                if (which == idxBrowseAll) {
                    showBrowseAllModelsDialog(activity, "", onChanged, autoContinueToDebloat)
                } else if (which >= 0 && which < pkgMatches.size) {
                    val picked = pkgMatches.get(which).entry
                    setSelectedModel(activity, picked)
                    if (onChanged != null) onChanged.run()
                    if (autoContinueToDebloat) {
                        startDebloatFlow(activity, onChanged)
                    }
                }
            })
            .setPositiveButton(tr(activity, "🔍 Search…", "🔍 Model Ara…"), { d, w -> promptFilterQuery(activity, "", onChanged, autoContinueToDebloat) })
            .setNeutralButton(tr(activity, "All Models", "Tüm Model"), { d, w -> showBrowseAllModelsDialog(activity, "", onChanged, autoContinueToDebloat) })
            .setNegativeButton(tr(activity, "Cancel", "İptal"), null)
            .create()
        dlg.show()
        applyDialogListSpacing(activity, dlg)
    }

    private fun showBrowseAllModelsDialog(
        activity: Activity,
        initialQuery: String?,
        onChanged: Runnable?,
        autoContinueToDebloat: Boolean
    ) {
        val all = loadIndex(activity)
        val currentSlug = getSelectedModelSlug(activity)

        val q = if (initialQuery == null) "" else initialQuery.trim({ it <= ' ' })
        val filtered = ModelIndex.models(all, q)
        val unit = tr(activity, "packages", "paket")
        val rows = object : java.util.AbstractList<SpacedRowItem>() {
            public override val size: Int get() {
                return filtered.size
            }
            public override fun get(i: Int): SpacedRowItem {
                val item = filtered.get(i)
                return SpacedRowItem(
                    item.title,
                    ModelIndex.caption(item, unit),
                    item.slug.equals(currentSlug, ignoreCase = true)
                )
            }
        }

        val title = if (q.isEmpty())
            tr(activity, "All TV Models (" + filtered.size + ")", "Tüm TV Modelleri (" + filtered.size + ")")
        else
            tr(
                activity,
                "Search: \"" + initialQuery + "\" (" + filtered.size + ")",
                "Arama: \"" + initialQuery + "\" (" + filtered.size + ")"
            )

        val adapter = createSpacedAdapter(activity, rows)
        val dlg = dialog(activity, title)
            .setAdapter(adapter, { d, which ->
                if (which >= 0 && which < filtered.size) {
                    val picked = filtered.get(which)
                    setSelectedModel(activity, picked)
                    if (onChanged != null) onChanged.run()
                    if (autoContinueToDebloat) {
                        startDebloatFlow(activity, onChanged)
                    }
                }
            })
            .setPositiveButton(tr(activity, "🔍 Search…", "🔍 Model Ara…"), { d, w -> promptFilterQuery(activity, initialQuery, onChanged, autoContinueToDebloat) })
            .setNeutralButton(tr(activity, "Scan Apps (ADB)", "Uygulamaları Tara"), { d, w -> runAdbPackageSimilarityScan(activity, Build.MODEL, onChanged, autoContinueToDebloat) })
            .setNegativeButton(tr(activity, "Cancel", "İptal"), null)
            .create()
        dlg.show()
        applyDialogListSpacing(activity, dlg)
    }

    private fun promptFilterQuery(
        activity: Activity,
        currentQuery: String?,
        onChanged: Runnable?,
        autoContinueToDebloat: Boolean
    ) {
        val input = EditText(activity)
        input.setSingleLine(true)
        input.setHint(
            tr(
                activity,
                "e.g. tcl, sony, hisense, xiaomi, philips, skyworth…",
                "örn. tcl, sony, hisense, xiaomi, philips, skyworth…"
            )
        )
        if (currentQuery != null && !currentQuery.isEmpty()) {
            input.setText(currentQuery)
            input.setSelection(currentQuery.length)
        }
        val pad = dp(activity, 16f)
        val box = FrameLayout(activity)
        box.setPadding(pad, pad / 2, pad, 0)
        box.addView(input)

        val dlg = dialog(activity, tr(activity, "Search TV Model or Brand", "TV Modeli veya Markası Ara"))
            .setView(box)
            .setPositiveButton(tr(activity, "Search", "Ara"), { d, w ->
                val nextQ = input.getText().toString().trim({ it <= ' ' })
                showBrowseAllModelsDialog(activity, nextQ, onChanged, autoContinueToDebloat)
            })
            .setNegativeButton(tr(activity, "Cancel", "İptal"), null)
            .create()
        dlg.show()
        Ui.setupDialogEditText(input, dlg)
        styleDialogButtons(activity, dlg)
        input.requestFocus()
    }

    // ================================================================ Parsing debloat.txt & Building Interactive Checklist

    /**
     * Parses `assets/cleanyourtv/examples/<slug>/debloat.txt` and builds the interactive
     * checklist of packages present on this TV, including both default bloat/telemetry packages
     * and optional user-choice packages (Assistant, YouTube Music, Play Games, TalkBack, Chromecast, Stock Home, etc.).
     */
    fun buildChecklistForModel(
        c: Context,
        slug: String,
        installedPkgs: Set<String>,
        skipSetupwraithAndHome: Boolean
    ): List<DebloatItem> {
        val activePkgComments = LinkedHashMap<String, String>()
        val optionalPkgComments = LinkedHashMap<String, String>()

        val assetPath = "cleanyourtv/examples/" + slug + "/debloat.txt"
        try {
            c.getAssets().open(assetPath).use({ `is` -> InputStreamReader(`is`, StandardCharsets.UTF_8).use({ reader -> PackageChecklist(activePkgComments, optionalPkgComments).read(reader) }) })
        } catch (ignored: Throwable) {}

        // Also add standard CleanYourTV prompt preference-dependent optional packages if installed on this TV
        val promptChoiceDefaults = LinkedHashMap<String, String>()
        promptChoiceDefaults.put(
            "com.google.android.katniss",
            tr(c, "Google Assistant / Voice Search (optional)", "Google Asistan / Sesli Arama (isteğe bağlı)")
        )
        promptChoiceDefaults.put(
            "com.google.android.youtube.tvmusic",
            tr(c, "YouTube Music (optional)", "YouTube Music (isteğe bağlı)")
        )
        promptChoiceDefaults.put(
            "com.google.android.play.games",
            tr(c, "Google Play Games (optional)", "Google Play Oyunlar (isteğe bağlı)")
        )
        promptChoiceDefaults.put(
            "com.google.android.marvin.talkback",
            tr(c, "Android Accessibility Suite / TalkBack (optional)", "Erişilebilirlik Paketi / TalkBack (isteğe bağlı)")
        )
        promptChoiceDefaults.put(
            "com.google.android.apps.mediashell",
            tr(
                c,
                "Chromecast built-in / Google Cast receiver (optional — keep if you Cast from phone)",
                "Chromecast built-in / Google Cast alıcısı (telefondan ekran yansıtıyorsanız koruyun)"
            )
        )
        promptChoiceDefaults.put(
            "com.google.android.tv.remote.service",
            tr(
                c,
                "Android TV Remote Service (optional — keep if you use Google TV phone remote)",
                "Android TV Uzaktan Kumanda Servisi (telefon kumandası kullanıyorsanız koruyun)"
            )
        )

        for (e in promptChoiceDefaults.entries) {
            if (!activePkgComments.containsKey(e.key) && !optionalPkgComments.containsKey(e.key)) {
                optionalPkgComments.put(e.key, e.value)
            }
        }

        val pm = c.getPackageManager()
        val primaryItems = ArrayList<DebloatItem>()
        val optionalItems = ArrayList<DebloatItem>()

        // 1. Add active packages from the selected model's debloat.txt that exist on this TV.
        //    Optional choice apps are never auto-selected and are placed at the bottom of the list.
        for (e in activePkgComments.entries) {
            val pkg = e.key
            if (!installedPkgs.contains(pkg)) continue
            if (!isSafeToDisable(c, pkg)) continue

            val isSetupOrHome = (
                "com.google.android.tungsten.setupwraith" == pkg ||
                    "com.google.android.apps.tv.launcherx" == pkg ||
                    "com.google.android.leanbacklauncher" == pkg
                )
            val skippedByWifiGuard = skipSetupwraithAndHome && isSetupOrHome
            val isOptional = isOptionalChoicePackage(pkg, e.value)

            val label = resolveAppLabel(pm, pkg)
            var desc: String? = e.value
            if (desc == null || desc.isEmpty()) {
                desc = defaultDescriptionForPackage(c, pkg)
            }
            if (isOptional || skippedByWifiGuard) {
                optionalItems.add(DebloatItem(pkg, label, desc, true, false))
            } else {
                primaryItems.add(DebloatItem(pkg, label, desc, false, false))
            }
        }

        // 2. Add optional commented-out / prompt-choice packages that exist on this TV
        //    (unchecked by default and placed at the bottom of the list)
        for (e in optionalPkgComments.entries) {
            val pkg = e.key
            if (activePkgComments.containsKey(pkg)) continue
            if (!installedPkgs.contains(pkg)) continue
            if (!isSafeToDisable(c, pkg)) continue

            val label = resolveAppLabel(pm, pkg)
            var desc: String? = e.value
            if (desc == null || desc.isEmpty()) {
                desc = defaultDescriptionForPackage(c, pkg)
            }
            optionalItems.add(DebloatItem(pkg, label, desc, true, false))
        }

        val items = ArrayList<DebloatItem>(primaryItems.size + optionalItems.size)
        items.addAll(primaryItems)
        items.addAll(optionalItems)
        return items
    }

    private fun isOptionalChoicePackage(pkg: String, comment: String?): Boolean {
        if (comment != null) {
            val low = comment.lowercase(Locale.US)
            if (low.contains("choice") || low.contains("optional")) return true
        }
        return (
            "com.google.android.katniss" == pkg ||
                "com.google.android.youtube.tvmusic" == pkg ||
                "com.google.android.youtube.tv" == pkg ||
                "com.google.android.play.games" == pkg ||
                "com.google.android.marvin.talkback" == pkg ||
                "com.google.android.apps.mediashell" == pkg ||
                "com.google.android.tv.remote.service" == pkg
            )
    }

    private fun resolveAppLabel(pm: PackageManager, pkg: String?): String? {
        if (pkg == null || pkg.isEmpty()) return ""
        val cached = APP_LABEL_CACHE.get(pkg)
        if (cached != null) return cached
        var resolved: String? = null
        try {
            val ai = pm.getApplicationInfo(
                pkg,
                PackageManager.MATCH_UNINSTALLED_PACKAGES or PackageManager.MATCH_DISABLED_COMPONENTS
            )
            if (ai != null) {
                val cs = ai.loadLabel(pm)
                if (cs != null && cs.length > 0) {
                    val s = cs.toString().trim({ it <= ' ' })
                    if (!s.isEmpty() && s != pkg) {
                        resolved = s
                    }
                }
            }
        } catch (ignored: Throwable) {}

        if (resolved == null || resolved.isEmpty()) {
            resolved = friendlyFallbackName(pkg)
        }
        APP_LABEL_CACHE.put(pkg, resolved!!)
        return resolved
    }

    fun resolvePackageLabel(c: Context, pkg: String?): String? {
        return resolveAppLabel(c.getPackageManager(), pkg)
    }

    /**
     * Core system/framework/settings/live-tv tuner packages that may declare a FallbackHome,
     * ResolverActivity, or TV input entry for CATEGORY_HOME, but are NOT actual home apps
     * and must NEVER be shown in tvOS Home list.
     */
    private fun isExcludedFromHomeList(pkg: String?, activityName: String?): Boolean {
        if (pkg == null || pkg.isEmpty()) return true
        val lowPkg = pkg.lowercase(Locale.US)
        if ((
            "android" == lowPkg ||
                lowPkg.startsWith("com.android.internal") ||
                lowPkg == "com.android.settings" ||
                lowPkg == "com.android.tv.settings" ||
                lowPkg == "com.android.systemui" ||
                lowPkg == "com.android.provision" ||
                lowPkg == "com.android.managedprovisioning" ||
                lowPkg == "com.android.shell" ||
                lowPkg == "com.android.nfc" ||
                lowPkg == "com.android.bluetooth" ||
                lowPkg == "com.android.vending" ||
                lowPkg == "com.android.tv" ||
                lowPkg == "com.google.android.tv" ||
                lowPkg == "com.google.android.gms" ||
                lowPkg == "com.google.android.gsf" ||
                lowPkg == "com.google.android.onetimeinitializer" ||
                lowPkg == "com.google.android.leanbacklauncher.recommendations" ||
                lowPkg == "com.google.android.tvrecommendations" ||
                lowPkg == "org.droidtv.playtv" ||
                lowPkg == "org.droidtv.channels" ||
                lowPkg == "org.droidtv.tunerservice" ||
                lowPkg == "org.droidtv.settings" ||
                lowPkg == "com.sony.dtv.tvx" ||
                lowPkg == "com.tcl.tv" ||
                lowPkg.startsWith("com.android.cts.")
            )
        ) {
            return true
        }
        if (activityName != null) {
            val lowAct = activityName.lowercase(Locale.US)
            if ((
                lowAct.contains("resolveractivity") ||
                    lowAct.contains("fallbackhome") ||
                    lowAct.contains("cryptkeeper") ||
                    lowAct.contains("provision") ||
                    lowAct.contains("playtv") ||
                    lowAct.contains("livetv") ||
                    lowAct.contains(" uninstaller")
                )
            ) {
                return true
            }
        }
        return false
    }

    /**
     * Searches installed packages on the current TV to find all stock/OEM system home apps
     * (Google TV Home, Android TV Home, TCL/Philips/Sony/Xiaomi/Hisense home apps, plus any
     * other installed system CATEGORY_HOME package).
     * For each returned DebloatItem, {@code checked} is true when the package is currently ENABLED.
     */
    fun getInstalledSystemHomeApps(c: Context, installedPkgs: Set<String>?, enabledPkgs: Set<String>?): List<DebloatItem> {
        val pm = c.getPackageManager()
        val savedDisabled = HashSet<String>(getSavedDisabledPackages(c))
        val found = LinkedHashMap<String, DebloatItem>()

        for (row in KNOWN_SYSTEM_HOME_APPS) {
            val pkg = row[0]
            val fallbackTitle = row[1]
            val desc = row[2]
            var isInstalled = (installedPkgs != null && installedPkgs.contains(pkg)) || savedDisabled.contains(pkg)
            var pmEnabled: Boolean? = null
            try {
                val ai = pm.getApplicationInfo(
                    pkg,
                    PackageManager.MATCH_UNINSTALLED_PACKAGES or PackageManager.MATCH_DISABLED_COMPONENTS
                )
                if (ai != null) {
                    isInstalled = true
                    pmEnabled = isPackageCurrentlyEnabled(pm, pkg, ai)
                }
            } catch (ignored: Throwable) {}

            if (!isInstalled) continue

            val isEnabled: Boolean
            if (enabledPkgs != null && !enabledPkgs.isEmpty()) {
                isEnabled = enabledPkgs.contains(pkg)
            } else if (pmEnabled != null) {
                isEnabled = pmEnabled && !savedDisabled.contains(pkg)
            } else {
                isEnabled = !savedDisabled.contains(pkg)
            }

            var label = resolveAppLabel(pm, pkg)
            if (label == pkg || label == friendlyFallbackName(pkg)) {
                label = fallbackTitle
            }
            found.put(pkg, DebloatItem(pkg, label, desc, false, isEnabled))
        }

        // Also scan all installed CATEGORY_HOME system packages dynamically (excluding core Android/Settings/Resolver)
        try {
            val homeIntent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME)
            val flags = PackageManager.MATCH_DISABLED_COMPONENTS or PackageManager.MATCH_UNINSTALLED_PACKAGES
            val ris = pm.queryIntentActivities(homeIntent, flags)
            if (ris != null) {
                for (ri in ris) {
                    if (ri == null || ri.activityInfo == null || ri.activityInfo.packageName == null) continue
                    val pkg = ri.activityInfo.packageName
                    val actName = ri.activityInfo.name
                    if (pkg == c.getPackageName()) continue
                    if (found.containsKey(pkg)) continue
                    if (isExcludedFromHomeList(pkg, actName)) continue
                    if (!isSafeToDisable(c, pkg)) continue
                    val ai = ri.activityInfo.applicationInfo
                    val isSystem = ai != null && ((ai.flags and (ApplicationInfo.FLAG_SYSTEM or ApplicationInfo.FLAG_UPDATED_SYSTEM_APP)) != 0)
                    if (!isSystem) continue
                    val isEnabled: Boolean
                    if (enabledPkgs != null && !enabledPkgs.isEmpty()) {
                        isEnabled = enabledPkgs.contains(pkg)
                    } else {
                        isEnabled = isPackageCurrentlyEnabled(pm, pkg, ai) && !savedDisabled.contains(pkg)
                    }
                    val label = resolveAppLabel(pm, pkg)
                    val desc = tr(c, "System home app detected on this TV", "Bu TV'de tespit edilen sistem ana ekran başlatıcısı")
                    found.put(pkg, DebloatItem(pkg, label, desc, false, isEnabled))
                }
            }
        } catch (ignored: Throwable) {}

        return ArrayList<DebloatItem>(found.values)
    }

    fun getSystemHomeAppsSummary(c: Context): String {
        val items = getInstalledSystemHomeApps(c, null, null)
        if (items.isEmpty()) {
            return tr(c, "None found", "Bulunamadı")
        }
        var active = 0
        for (it in items) {
            if (it.checked) active++
        }
        if (active == 0) {
            return tr(c, "All disabled (" + items.size + ")", "Tümü devre dışı (" + items.size + ")")
        }
        return tr(c, active.toString() + " active / " + items.size + " found ›", active.toString() + " etkin / " + items.size + " bulundu ›")
    }

    /**
     * Returns all system apps installed on the TV for the Manual Debloat menu.
     * In the returned list, {@code checked} is true when the package is currently ENABLED.
     */
    fun getAllSystemAppsForManualDebloat(c: Context, installedPkgs: Set<String>?, enabledPkgs: Set<String>?): List<DebloatItem> {
        val pm = c.getPackageManager()
        val savedDisabled = HashSet<String>(getSavedDisabledPackages(c))
        val map = LinkedHashMap<String, DebloatItem>()

        try {
            val flags = PackageManager.MATCH_DISABLED_COMPONENTS
            val pis = pm.getInstalledPackages(flags)
            if (pis != null) {
                for (pi in pis) {
                    if (pi == null || pi.packageName == null) continue
                    val pkg = pi.packageName
                    if (pkg == c.getPackageName() || "android" == pkg) continue
                    val ai = pi.applicationInfo
                    if (ai == null) continue
                    val isSystem = (ai.flags and (ApplicationInfo.FLAG_SYSTEM or ApplicationInfo.FLAG_UPDATED_SYSTEM_APP)) != 0
                    if (!isSystem) continue
                    val isEnabled = if ((enabledPkgs != null && !enabledPkgs.isEmpty()))
                        enabledPkgs.contains(pkg)
                    else
                        (isPackageCurrentlyEnabled(pm, pkg, ai) && !savedDisabled.contains(pkg))
                    val label = resolveAppLabel(pm, pkg)
                    val isCritical = isCriticalProtectedService(pkg, label)
                    val coreWarning = isCritical || !isSafeToDisable(c, pkg)
                    val desc = if (isCritical)
                        tr(c, "🛑 Critical system service — protected (cannot be disabled)", "🛑 Kritik sistem servisi — korumalı (devre dışı bırakılamaz)")
                    else
                        (
                        if (coreWarning)
                            tr(c, "⚠️ Core system package — disabling may affect system stability", "⚠️ Temel sistem paketi — devre dışı bırakmak sistemi etkileyebilir")
                        else
                            defaultDescriptionForPackage(c, pkg)
                        )
                    map.put(pkg, DebloatItem(pkg, label, desc, coreWarning, isEnabled))
                }
            }
        } catch (ignored: Throwable) {}

        if (installedPkgs != null) {
            for (pkg in installedPkgs) {
                if (pkg == null || pkg.isEmpty() || pkg == c.getPackageName() || "android" == pkg || map.containsKey(pkg)) continue
                try {
                    val ai = pm.getApplicationInfo(
                        pkg,
                        PackageManager.MATCH_UNINSTALLED_PACKAGES or PackageManager.MATCH_DISABLED_COMPONENTS
                    )
                    if (ai != null && (ai.flags and (ApplicationInfo.FLAG_SYSTEM or ApplicationInfo.FLAG_UPDATED_SYSTEM_APP)) == 0) {
                        continue
                    }
                } catch (ignored: Throwable) {}

                val isEnabled = if ((enabledPkgs != null && !enabledPkgs.isEmpty()))
                    enabledPkgs.contains(pkg)
                else
                    !savedDisabled.contains(pkg)
                val label = resolveAppLabel(pm, pkg)
                val isCritical = isCriticalProtectedService(pkg, label)
                val coreWarning = isCritical || !isSafeToDisable(c, pkg)
                val desc = if (isCritical)
                    tr(c, "🛑 Critical system service — protected (cannot be disabled)", "🛑 Kritik sistem servisi — korumalı (devre dışı bırakılamaz)")
                else
                    (
                    if (coreWarning)
                        tr(c, "⚠️ Core system package — disabling may affect system stability", "⚠️ Temel sistem paketi — devre dışı bırakmak sistemi etkileyebilir")
                    else
                        defaultDescriptionForPackage(c, pkg)
                    )
                map.put(pkg, DebloatItem(pkg, label, desc, coreWarning, isEnabled))
            }
        }

        val out = ArrayList<DebloatItem>(map.values)
        Collections.sort<DebloatItem>(out, { a, b ->
            val cmp = a.appLabel!!.compareTo(b.appLabel!!, ignoreCase = true)
            if (cmp != 0) cmp else a.pkg.compareTo(b.pkg, ignoreCase = true)
        })
        return out
    }

    /**
     * Enables or disables a single package via ADB (used by Manual Debloat and Disable System Home Apps).
     * When {@code allowAnySystemApp} is true (Manual Debloat), allows disabling any package except tvOS Home itself.
     */
    fun toggleSinglePackage(
        activity: Activity,
        pkg: String?,
        disable: Boolean,
        allowAnySystemApp: Boolean,
        onDone: Runnable?
    ) {
        if (pkg == null || pkg.isEmpty() || pkg == activity.getPackageName()) return
        val resolvedLabel = resolvePackageLabel(activity, pkg)
        if (disable && isCriticalProtectedService(pkg, resolvedLabel)) {
            dialog(activity, tr(activity, "🛑 Critical System Service", "🛑 Kritik Sistem Servisi"))
                .setMessage(
                    tr(
                        activity,
                        resolvedLabel + " (" + pkg + ") is a critical system service required for your TV remote and Bluetooth connectivity.\n\nIt cannot be disabled under any circumstances.",
                        resolvedLabel + " (" + pkg + ") TV kumandanız ve Bluetooth bağlantısı için gerekli kritik bir sistem servisidir.\n\nHiçbir koşulda devre dışı bırakılamaz."
                    )
                )
                .setPositiveButton(tr(activity, "OK", "Tamam"), null)
                .show()
            return
        }
        if (disable && !isSafeToDisable(activity, pkg)) {
            dialog(activity, tr(activity, "Protected Core Package", "Korunan Temel Paket"))
                .setMessage(
                    tr(
                        activity,
                        pkg + " is a protected core system package and cannot be disabled automatically.",
                        pkg + " korunan bir temel sistem paketidir."
                    )
                )
                .setPositiveButton(tr(activity, "OK", "Tamam"), null)
                .show()
            return
        }

        verifiedChange(activity,listOf(pkg),!disable,onDone)
    }

    fun showDisableSystemHomeAppsDialog(activity: Activity, onChanged: Runnable?) {
        if (activity is SettingsActivity) {
            (activity as SettingsActivity).openSystemHomeAppsSubMenu()
            return
        }
        val homeApps = getInstalledSystemHomeApps(activity, null, null)
        if (homeApps.isEmpty()) {
            dialog(activity, tr(activity, "System Home Apps", "Sistem Başlatıcıları"))
                .setMessage(
                    tr(
                        activity,
                        "No stock Android TV / Google TV home screen packages were detected on this TV.",
                        "Bu TV'de stok Android TV / Google TV başlatıcı paketi tespit edilmedi."
                    )
                )
                .setPositiveButton(tr(activity, "OK", "Tamam"), null)
                .show()
            return
        }
        val labels = arrayOfNulls<String>(homeApps.size)
        for (i in homeApps.indices) {
            val it = homeApps.get(i)
            val state = if (it.checked)
                tr(activity, " [Enabled — Tap to Disable]", " [Etkin — Devre Dışı Bırak]")
            else
                tr(activity, " [Disabled — Tap to Enable]", " [Devre Dışı — Etkinleştir]")
            labels[i] = it.appLabel + state + "\n" + it.pkg
        }
        dialog(activity, tr(activity, "Disable System Home Apps", "Sistem Başlatıcılarını Devre Dışı Bırak"))
            .setItems(labels, { d, which ->
                val picked = homeApps.get(which)
                toggleSinglePackage(activity, picked.pkg, picked.checked, false, onChanged)
            })
            .setPositiveButton(tr(activity, "Disable All Stock Home Apps", "Tüm Stok Başlatıcıları Devre Dışı Bırak"), { d, w ->
                val toDisable = ArrayList<String>()
                for (it in homeApps) {
                    if (it.checked) toDisable.add(it.pkg)
                }
                if (!toDisable.isEmpty()) {
                    executeDebloatPackages(activity, "System Home Apps", toDisable, onChanged!!)
                }
            })
            .setNegativeButton(tr(activity, "Close", "Kapat"), null)
            .show()
    }

    private fun friendlyFallbackName(pkg: String?): String? {
        when (pkg) {
            "com.google.android.apps.tv.launcherx" -> return "Google TV Home (LauncherX)"
            "com.google.android.tungsten.setupwraith" -> return "Google TV Setup (setupwraith)"
            "com.google.android.leanbacklauncher" -> return "Android TV Home (Leanback)"
            "com.google.android.leanbacklauncher.recommendations" -> return "Android TV Recommendations"
            "com.google.android.tvrecommendations" -> return "Android TV Home Recommendations"
            "com.google.android.katniss" -> return "Google Assistant"
            "com.google.android.youtube.tv" -> return "YouTube for Android TV"
            "com.google.android.youtube.tvmusic" -> return "YouTube Music"
            "com.google.android.videos" -> return "Google TV Movies & TV"
            "com.google.android.play.games" -> return "Google Play Games"
            "com.google.android.marvin.talkback" -> return "Android Accessibility Suite (TalkBack)"
            "com.google.android.backdrop" -> return "Ambient Mode / Backdrop"
            "com.google.android.feedback" -> return "Google Feedback"
            "com.google.android.tv.bugreportsender" -> return "Google TV Bug Report Sender"
            "com.google.android.partnersetup" -> return "Google Partner Setup"
            "com.android.providers.tv" -> return "Live Channels Provider"
            "com.android.dreams.basic" -> return "Basic Daydreams"
            "com.android.printspooler" -> return "Print Spooler"
            "com.android.bips" -> return "Built-in Print Service"
            "com.android.traceur" -> return "System Tracing"
            else -> return pkg
        }
    }

    private fun defaultDescriptionForPackage(c: Context, pkg: String?): String {
        when (pkg) {
            "com.google.android.apps.tv.launcherx" -> return tr(c, "Stock Google TV Home & banner ads", "Stok Google TV Ana Ekranı ve reklamlar")
            "com.google.android.tungsten.setupwraith" -> return tr(c, "Google TV setup wizard & home screen watchdog", "Google TV kurulum sihirbazı ve başlatıcı bekçisi")
            "com.google.android.leanbacklauncher", "com.google.android.leanbacklauncher.recommendations", "com.google.android.tvrecommendations" -> return tr(c, "Stock Android TV Home & sponsored rows", "Stok Android TV Ana Ekranı ve sponsorlu satırlar")
            "com.google.android.feedback", "com.google.android.tv.bugreportsender" -> return tr(c, "Google telemetry & diagnostics", "Google telemetri ve hata raporlama")
            "com.google.android.videos" -> return tr(c, "Google TV store / Movies & TV", "Google TV mağazası / Filmler ve TV")
            else -> return tr(c, "Bloatware / background service", "Gereksiz sistem uygulaması / arka plan servisi")
        }
    }

    // ================================================================ UI Flows: Start Debloat

    fun startDebloatFlow(activity: Activity, onChanged: Runnable?) {
        val slug = getSelectedModelSlug(activity)
        if (slug.isEmpty()) {
            // Prompt user to choose a TV model first, then automatically proceed to debloat
            showChooseModelFlow(activity, onChanged, true)
            return
        }

        val model = findModelBySlug(activity, slug)
        if (model == null) {
            showChooseModelFlow(activity, onChanged, true)
            return
        }

        val loading = dialog(activity, tr(activity, "Preparing CleanYourTV…", "CleanYourTV Hazırlanıyor…"))
            .setMessage(
                tr(
                    activity,
                    "Checking installed packages and Wi-Fi status over ADB for " + model.title + "…",
                    model.title + " için ADB üzerinden yüklü paketler ve Wi-Fi durumu kontrol ediliyor…"
                )
            )
            .setCancelable(false)
            .create()
        loading.show()

        Thread({
            val enabledPkgs = HashSet<String>()
            val disabledPkgs = HashSet<String>()
            val installedPkgs = fetchInstalledPackages(activity, enabledPkgs, disabledPkgs)

            // Check Google TV setupwraith Wi-Fi ownership (`dumpsys wifi | grep cname=`)
            val hasSetupwraith = installedPkgs.contains("com.google.android.tungsten.setupwraith")
            val isGoogleTv = hasSetupwraith || installedPkgs.contains("com.google.android.apps.tv.launcherx")
            var wifiOwnedBySetupwraith = false
            if (isGoogleTv) {
                try {
                    val wifiDump = LocalAdb.execShellOutput(activity, "dumpsys wifi | grep -o 'cname=[^ ]*'")
                    if (wifiDump != null && wifiDump.contains("com.google.android.tungsten.setupwraith")) {
                        wifiOwnedBySetupwraith = true
                    }
                } catch (ignored: Throwable) {}
            }

            val finalIsGoogleTv = isGoogleTv
            val finalWifiOwnedBySetupwraith = wifiOwnedBySetupwraith
            activity.runOnUiThread({
                if (activity.isFinishing()) return@runOnUiThread
                try {
                    loading.dismiss()
                } catch (ignored: Throwable) {}

                if (finalIsGoogleTv) {
                    showGoogleTvWifiWarningDialog(
                        activity,
                        model,
                        installedPkgs,
                        enabledPkgs,
                        finalWifiOwnedBySetupwraith,
                        onChanged
                    )
                } else {
                    showAppChecklistDialog(activity, model, installedPkgs, enabledPkgs, false, onChanged)
                }
            })
        }, "cleanyourtv-prepare").start()
    }

    /**
     * Google TV Wi-Fi setupwraith warning required by the CleanYourTV prompt:
     * On Google TV, a Wi-Fi network saved during initial setup belongs to com.google.android.tungsten.setupwraith.
     * Disabling setupwraith deletes that saved Wi-Fi network unless the user forgets & re-adds Wi-Fi in Settings first.
     */
    private fun showGoogleTvWifiWarningDialog(
        activity: Activity,
        model: ModelEntry?,
        installedPkgs: Set<String>,
        enabledPkgs: Set<String>,
        wifiOwnedBySetupwraith: Boolean,
        onChanged: Runnable?
    ) {
        val statusLine = if (wifiOwnedBySetupwraith)
            tr(
                activity,
                "⚠️ Detected: Your current Wi-Fi network IS owned by setupwraith (cname=com.google.android.tungsten.setupwraith).\n\n",
                "⚠️ Tespit edildi: Mevcut Wi-Fi ağınız setupwraith tarafından kaydedilmiş (cname=com.google.android.tungsten.setupwraith).\n\n"
            )
        else
            tr(
                activity,
                "ℹ️ Google TV Notice (setupwraith Wi-Fi check):\n\n",
                "ℹ️ Google TV Uyarısı (setupwraith Wi-Fi kontrolü):\n\n"
            )

        val msg = (
            statusLine + tr(
                activity,
                (
                    "On Google TV sets, Wi-Fi networks saved during initial setup belong to com.google.android.tungsten.setupwraith. " +
                        "Disabling setupwraith so the Google TV Home stays disabled will delete a Wi-Fi network owned by setupwraith.\n\n" +
                        "Before disabling setupwraith:\n" +
                        "1. Open Wi-Fi Settings → select your Wi-Fi network → Forget network.\n" +
                        "2. Re-connect to your Wi-Fi network (it will now belong to com.android.tv.settings).\n" +
                        "3. Return here and tap \"I Forgot & Re-added Wi-Fi — Continue\"."
                    ),
                (
                    "Google TV cihazlarda ilk kurulum sırasında kaydedilen Wi-Fi ağı com.google.android.tungsten.setupwraith paketine aittir. " +
                        "Stok Google TV başlatıcısının kapanması için setupwraith devre dışı bırakıldığında bu Wi-Fi ağı silinir.\n\n" +
                        "Devam etmeden önce:\n" +
                        "1. Wi-Fi Ayarları'nı açın → Wi-Fi ağınızı seçip Ağı Unut deyin.\n" +
                        "2. Wi-Fi ağınıza yeniden bağlanın (artık com.android.tv.settings adına kaydedilir).\n" +
                        "3. Buraya dönüp \"Wi-Fi'yi Unutup Yeniden Ekledim — Devam Et\"e basın."
                    )
            )
            )

        val options = arrayOf<String>(
            tr(
                activity,
                "✅ Re-added Wi-Fi (Continue)",
                "✅ Wi-Fi Yenilendi (Devam)"
            ),
            tr(
                activity,
                "📶 Wi-Fi Settings…",
                "📶 Wi-Fi Ayarları…"
            ),
            tr(
                activity,
                "🛡️ Skip setupwraith",
                "🛡️ setupwraith'i Atla"
            )
        )

        val dlg = dialog(activity, tr(activity, "Google TV Wi-Fi Warning", "Google TV Wi-Fi Uyarısı"))
            .setMessage(msg)
            .setPositiveButton(options[0], { d, w -> showAppChecklistDialog(activity, model, installedPkgs, enabledPkgs, false, onChanged) })
            .setNeutralButton(options[1], { d, w ->
                val wifi = Intent(Settings.ACTION_WIFI_SETTINGS)
                if (!Suggestions.start(activity, wifi)) {
                    Suggestions.start(activity, Intent(Settings.ACTION_SETTINGS))
                }
            })
            .setNegativeButton(options[2], { d, w -> showAppChecklistDialog(activity, model, installedPkgs, enabledPkgs, true, onChanged) })
            .create()
        dlg.show()
        styleDialogButtons(activity, dlg)
    }

    /**
     * Interactive multi-choice checklist dialog asking the user which apps to disable,
     * just like the CleanYourTV prompt, with spaced card rows and spaced bottom buttons.
     */
    private fun showAppChecklistDialog(
        activity: Activity,
        model: ModelEntry?,
        installedPkgs: Set<String>,
        enabledPkgs: Set<String>,
        skipSetupwraithAndHome: Boolean,
        onChanged: Runnable?
    ) {
        val items = buildChecklistForModel(
            activity,
            model!!.slug,
            installedPkgs,
            skipSetupwraithAndHome
        )

        // If the selected model had very few matching apps on this TV, also offer scanning by package names
        if (items.isEmpty()) {
            val emptyDlg = dialog(activity, tr(activity, "No Matching Apps Found", "Eşleşen Uygulama Bulunamadı"))
                .setMessage(
                    tr(
                        activity,
                        (
                            "None of the packages listed in " + model.title + " (" + model.slug + ") are installed on this TV.\n\n" +
                                "Would you like to scan your TV's installed apps over ADB to find the closest matching TV model?"
                            ),
                        (
                            model.title + " (" + model.slug + ") listesindeki paketlerin hiçbiri bu TV'de yüklü değil.\n\n" +
                                "En yakın TV modelini bulmak için ADB üzerinden yüklü uygulamaları taramak ister misiniz?"
                            )
                    )
                )
                .setPositiveButton(tr(activity, "Scan Installed Apps", "Yüklü Uygulamaları Tara"), { d, w -> runAdbPackageSimilarityScan(activity, Build.MODEL, onChanged, true) })
                .setNegativeButton(tr(activity, "Cancel", "İptal"), null)
                .create()
            emptyDlg.show()
            styleDialogButtons(activity, emptyDlg)
            return
        }

        val title = tr(
            activity,
            "Select Apps to Disable — " + model.title + " (" + items.size + " found)",
            "Devre Dışı Bırakılacak Uygulamaları Seçin — " + model.title + " (" + items.size + " bulundu)"
        )

        val adapter = object : ArrayAdapter<DebloatItem>(activity, 0, items) {
            public override fun getView(position: Int, convertView: View?, parent: ViewGroup): View {
                val rowBox: LinearLayout
                val tvTitle: TextView
                val tvSub: TextView
                val tvBadge: TextView
                if (convertView is LinearLayout && convertView.getTag()?.javaClass == Array<TextView>::class.java) {
                    rowBox = convertView as LinearLayout
                    val refs = rowBox.getTag() as Array<TextView>
                    tvTitle = refs[0]
                    tvSub = refs[1]
                    tvBadge = refs[2]
                } else {
                    rowBox = LinearLayout(activity)
                    rowBox.setOrientation(LinearLayout.HORIZONTAL)
                    rowBox.setGravity(Gravity.CENTER_VERTICAL)
                    val padH = dp(activity, 16f)
                    val padV = dp(activity, 11f)
                    rowBox.setPadding(padH, padV, padH, padV)

                    val cardBg = GradientDrawable()
                    cardBg.setCornerRadius(dp(activity, 10f).toFloat())
                    cardBg.setColor(0x16FFFFFF)
                    rowBox.setBackground(cardBg)

                    val texts = LinearLayout(activity)
                    texts.setOrientation(LinearLayout.VERTICAL)

                    tvTitle = TextView(activity)
                    Ui.type(tvTitle, "semibold", 15f)
                    tvTitle.setIncludeFontPadding(false)
                    tvTitle.setTextColor(-0xb0b0a)
                    tvTitle.setSingleLine(true)
                    tvTitle.setEllipsize(TextUtils.TruncateAt.END)
                    texts.addView(
                        tvTitle,
                        LinearLayout.LayoutParams(
                            ViewGroup.LayoutParams.MATCH_PARENT,
                            ViewGroup.LayoutParams.WRAP_CONTENT
                        )
                    )

                    tvSub = TextView(activity)
                    Ui.type(tvSub, "regular", 12f)
                    tvSub.setIncludeFontPadding(false)
                    tvSub.setTextColor(-0x55000001)
                    tvSub.setMaxLines(2)
                    tvSub.setEllipsize(TextUtils.TruncateAt.END)
                    val slp = LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.WRAP_CONTENT
                    )
                    slp.topMargin = dp(activity, 4f)
                    texts.addView(tvSub, slp)

                    rowBox.addView(texts, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))

                    tvBadge = TextView(activity)
                    Ui.type(tvBadge, "semibold", 16f)
                    tvBadge.setIncludeFontPadding(false)
                    tvBadge.setGravity(Gravity.CENTER)
                    val blp = LinearLayout.LayoutParams(
                        dp(activity, 32f),
                        dp(activity, 32f)
                    )
                    blp.leftMargin = dp(activity, 12f)
                    rowBox.addView(tvBadge, blp)

                    rowBox.setTag(arrayOf<TextView>(tvTitle, tvSub, tvBadge))
                }

                val it = getItem(position)
                if (it != null) {
                    val alreadyDisabled = !enabledPkgs.isEmpty() && !enabledPkgs.contains(it.pkg)
                    val stateTag = if (alreadyDisabled)
                        tr(activity, " [Already disabled]", " [Zaten devre dışı]")
                    else
                        (if (it.optionalChoice) tr(activity, " [Optional]", " [İsteğe bağlı]") else "")
                    tvTitle.setText(it.appLabel + stateTag)
                    tvTitle.setTextColor(if (it.checked) -0xb0b0a else -0x4c0b0b0a)
                    val sub = it.pkg + (if (it.description.isEmpty()) "" else "  •  " + it.description)
                    tvSub.setText(sub)

                    val badgeBg = GradientDrawable()
                    badgeBg.setCornerRadius(dp(activity, 8f).toFloat())
                    if (it.checked) {
                        badgeBg.setColor(-0xd15fbd)
                        tvBadge.setText("✓")
                        tvBadge.setTextColor(Color.WHITE)
                    } else {
                        badgeBg.setColor(0x22FFFFFF)
                        badgeBg.setStroke(Math.max(1, dp(activity, 1.5f)), 0x66FFFFFF)
                        tvBadge.setText("")
                    }
                    tvBadge.setBackground(badgeBg)
                }
                return rowBox
            }
        }

        val dlg = dialog(activity, title)
            .setAdapter(adapter, null)
            .setPositiveButton(tr(activity, "Disable Selected", "Seçilenleri Devre Dışı Bırak"), { d, w ->
                val toDisable = ArrayList<String>()
                for (it in items) {
                    if (it.checked) {
                        toDisable.add(it.pkg)
                    }
                }
                if (toDisable.isEmpty()) return@setPositiveButton
                executeDebloatBatch(activity, model, toDisable, onChanged)
            })
            .setNeutralButton(tr(activity, "Select All / None", "Tümünü Seç / Kaldır"), null)
            .setNegativeButton(tr(activity, "Cancel", "İptal"), null)
            .create()
        dlg.show()
        applyDialogListSpacing(activity, dlg)

        // Toggle individual item checkbox in-place without closing the dialog
        val lv = dlg.getListView()
        if (lv != null) {
            lv.setOnItemClickListener({ parent, view, position, id ->
                if (position >= 0 && position < items.size) {
                    val it = items.get(position)
                    it.checked = !it.checked
                    adapter.notifyDataSetChanged()
                }
            })
        }

        // Toggle Select All / None in-place without closing the dialog
        val neutralBtn = dlg.getButton(DialogInterface.BUTTON_NEUTRAL)
        if (neutralBtn != null) {
            neutralBtn.setOnClickListener({ v ->
                var anyUnchecked = false
                for (it in items) {
                    if (!it.checked) {
                        anyUnchecked = true
                        break
                    }
                }
                for (it in items) {
                    it.checked = anyUnchecked
                }
                adapter.notifyDataSetChanged()
            })
        }
    }

    fun executeDebloatPackages(
        activity: Activity,
        titleLabel: String?,
        packagesToDisable: List<String>,
        onChanged: Runnable
    ) {
        val slug = getSelectedModelSlug(activity)
        var entry = findModelBySlug(activity, slug)
        if (entry == null) {
            entry = ModelEntry(
                if (slug.isEmpty()) "custom" else slug,
                if (titleLabel != null && !titleLabel.isEmpty()) titleLabel else "TV",
                "",
                packagesToDisable
            )
        }
        executeDebloatBatch(activity, entry, packagesToDisable, onChanged)
    }

    fun enablePackagesList(
        activity: Activity,
        packagesToEnable: List<String>,
        clearRecordOnSuccess: Boolean,
        onChanged: Runnable
    ) {
        enablePackagesBatch(activity, packagesToEnable, clearRecordOnSuccess, onChanged)
    }

    /**
     * Use the same active-user validation and durable journal as guided setup.
     */
    private fun executeDebloatBatch(
        activity: Activity,
        model: ModelEntry?,
        packagesToDisable: List<String>,
        onChanged: Runnable?
    ) {
        verifiedChange(activity,packagesToDisable,false,onChanged)
    }

    private fun verifiedChange(a: Activity, packages: List<String>, enable: Boolean, done: Runnable?) {
        val ru=I18n.getLang(a)==I18n.LANG_RU
        val progress=dialog(a,if (ru) "Проверка изменений" else "Verifying changes")
            .setMessage("ADB").setCancelable(false).show()
        OptimizerAccess.worker.execute {
            val app=a.applicationContext
            var count=0
            var failed=false
            try {
                OptimizerDevice(app,true).use { target ->
                val plan=target.plan(packages,enable=enable,profile=getSelectedModelSlug(app))
                try {
                    if (plan.entries.isNotEmpty()) target.execute(plan)
                } finally {
                    val changed=plan.entries.filter { it.state==ChangeSet.State.APPLIED }.map { it.key }
                    count=changed.size
                    if (changed.isNotEmpty()) {
                        if (enable) {
                            val left=getSavedDisabledPackages(app)-changed.toSet()
                            clearSavedDisabledPackages(app)
                            if (left.isNotEmpty()) saveDisabledPackages(app,getSelectedModelSlug(app),left)
                        } else saveDisabledPackages(app,getSelectedModelSlug(app),changed)
                    }
                }
                }
            } catch (_:Exception) { failed=true }
            a.runOnUiThread {
                if (!a.isFinishing && !a.isDestroyed) {
                    progress.dismiss()
                    val info=if (ru) "Подтверждено $count из "+packages.size else "Verified $count of "+packages.size
                    val detail=if (failed) {
                        if (ru) "Проверьте доступ ADB и историю оптимизации." else "Check ADB access and optimization history."
                    } else if (ru) "Защищённые и уже настроенные пакеты пропущены." else "Protected and unchanged packages were skipped."
                    dialog(a,info).setMessage(detail).setPositiveButton("OK",null).show()
                    done?.run()
                }
            }
        }
    }

    fun showSavedDisabledAppsDialog(activity: Activity, onChanged: Runnable) {
        val saved = getSavedDisabledPackages(activity)
        if (saved.isEmpty()) {
            dialog(activity, tr(activity, "Disabled Apps Record", "Devre Dışı Bırakılan Uygulamalar Kaydı"))
                .setMessage(
                    tr(
                        activity,
                        ("No disabled app list has been saved by CleanYourTV yet.\n\n" + "When you run Start Debloat, every disabled package is recorded here so you can inspect or re-enable individual apps or restore all of them."),
                        ("CleanYourTV tarafından henüz kaydedilmiş devre dışı uygulama listesi yok.\n\n" + "Debloat Başlat'ı çalıştırdığınızda devre dışı bırakılan her paket buraya kaydedilir; böylece uygulamaları tek tek veya topluca geri yükleyebilirsiniz.")
                    )
                )
                .setPositiveButton(tr(activity, "OK", "Tamam"), null)
                .show()
            return
        }

        val pm = activity.getPackageManager()
        val rows = ArrayList<SpacedRowItem>(saved.size)
        for (i in saved.indices) {
            val pkg = saved.get(i)
            val label = resolveAppLabel(pm, pkg)
            var enabledNow = false
            try {
                val ai = pm.getApplicationInfo(pkg, 0)
                enabledNow = (ai != null && ai.enabled)
            } catch (ignored: Throwable) {}

            val st = if (enabledNow) tr(activity, " [Enabled]", " [Etkin]") else tr(activity, " [Disabled]", " [Devre dışı]")
            rows.add(SpacedRowItem(label!! + st, pkg, enabledNow))
        }

        val adapter = createSpacedAdapter(activity, rows)
        val dlg = dialog(
            activity,
            tr(
                activity,
                "Disabled Apps (" + saved.size + " — Tap an app to re-enable)",
                "Devre Dışı Uygulamalar (" + saved.size + " — Etkinleştirmek için dokunun)"
            )
        )
            .setAdapter(adapter, { d, which ->
                if (which >= 0 && which < saved.size) {
                    val pkg = saved.get(which)
                    enablePackagesBatch(activity, listOf<String>(pkg), false, onChanged)
                }
            })
            .setPositiveButton(tr(activity, "Restore All", "Tümünü Geri Yükle"), { d, w -> startRestoreFlow(activity, onChanged) })
            .setNegativeButton(tr(activity, "Close", "Kapat"), null)
            .create()
        dlg.show()
        applyDialogListSpacing(activity, dlg)
    }

    /**
     * Restore button flow:
     * Uses the saved disabled-app data if available; if not available, falls back to the
     * selected TV model's debloat.txt package list and enables those apps.
     */
    fun startRestoreFlow(activity: Activity, onChanged: Runnable) {
        val saved = getSavedDisabledPackages(activity)
        val slug = getSelectedModelSlug(activity)
        val model = findModelBySlug(activity, slug)

        if (!saved.isEmpty()) {
            val msg = tr(
                activity,
                (
                    "Found saved disabled-app data (" + saved.size + " packages).\n\n" +
                        "Re-enable all " + saved.size + " saved packages over ADB?"
                    ),
                (
                    "Kaydedilmiş devre dışı uygulama verisi bulundu (" + saved.size + " paket).\n\n" +
                        "Kaydedilen " + saved.size + " paketin tamamı ADB üzerinden yeniden etkinleştirilsin mi?"
                    )
            )

            val b = dialog(activity, tr(activity, "Restore Debloated Apps", "Uygulamaları Geri Yükle"))
                .setMessage(msg)
                .setPositiveButton(
                    tr(activity, "Restore Saved (" + saved.size + ")", "Kaydedilenleri Yükle (" + saved.size + ")"),
                    { d, w -> enablePackagesBatch(activity, saved, true, onChanged) }
                )
                .setNegativeButton(tr(activity, "Cancel", "İptal"), null)

            if (model != null && !model.packages.isEmpty()) {
                b.setNeutralButton(
                    tr(
                        activity,
                        "Restore Model List (" + model.packages.size + ")",
                        "Model Listesini Yükle (" + model.packages.size + ")"
                    ),
                    { d, w ->
                        val union = LinkedHashSet<String>(saved)
                        union.addAll(model.packages)
                        enablePackagesBatch(activity, ArrayList<String>(union), true, onChanged)
                    }
                )
            }
            val dlg = b.create()
            dlg.show()
            styleDialogButtons(activity, dlg)
            return
        }

        // No saved disabled-app data available -> use the selected TV model's debloat.txt list
        if (model == null) {
            val dlg = dialog(activity, tr(activity, "Select TV Model First", "Önce TV Modelini Seçin"))
                .setMessage(
                    tr(
                        activity,
                        ("No saved disabled-app backup was found, and no TV model is selected.\n\n" + "Please select your TV model first so Restore knows which packages to re-enable."),
                        ("Kaydedilmiş devre dışı uygulama yedeği bulunamadı ve henüz bir TV modeli seçilmedi.\n\n" + "Hangi paketlerin yeniden etkinleştirileceğini belirlemek için lütfen önce TV modelinizi seçin.")
                    )
                )
                .setPositiveButton(
                    tr(activity, "Choose TV Model…", "TV Modeli Seç…"),
                    { d, w -> showChooseModelFlow(activity, onChanged, false) }
                )
                .setNegativeButton(tr(activity, "Cancel", "İptal"), null)
                .create()
            dlg.show()
            styleDialogButtons(activity, dlg)
            return
        }

        val dlg = dialog(activity, tr(activity, "Restore by Selected TV Model", "Seçili TV Modeline Göre Geri Yükle"))
            .setMessage(
                tr(
                    activity,
                    (
                        "No saved disabled-app list was found.\n\n" +
                            "Restore will use your selected TV model (" + model.title + ") and re-enable its " +
                            model.packages.size + " packages over ADB."
                        ),
                    (
                        "Kaydedilmiş devre dışı uygulama listesi bulunamadı.\n\n" +
                            "Geri yükleme işlemi seçili TV modelinizi (" + model.title + ") kullanacak ve " +
                            model.packages.size + " paketi ADB üzerinden yeniden etkinleştirecek."
                        )
                )
            )
            .setPositiveButton(
                tr(
                    activity,
                    "Restore (" + model.packages.size + " pkgs)",
                    "Geri Yükle (" + model.packages.size + " paket)"
                ),
                { d, w -> enablePackagesBatch(activity, model.packages, true, onChanged) }
            )
            .setNegativeButton(tr(activity, "Cancel", "İptal"), null)
            .create()
        dlg.show()
        styleDialogButtons(activity, dlg)
    }

    private fun enablePackagesBatch(
        activity: Activity,
        packagesToEnable: List<String>?,
        clearRecordOnSuccess: Boolean,
        onChanged: Runnable?
    ) {
        if (packagesToEnable.isNullOrEmpty()) return
        // Old lists may include packages which were already disabled. Never bulk-enable by profile.
        if (clearRecordOnSuccess || packagesToEnable.size>1) {
            OptimizerFlow.openHistory(activity)
        } else verifiedChange(activity,packagesToEnable,true,onChanged)
    }

    fun isAdguardDnsActive(c: Context): Boolean {
        try {
            val mode = Settings.Global.getString(c.getContentResolver(), "private_dns_mode")
            val spec = Settings.Global.getString(c.getContentResolver(), "private_dns_specifier")
            return "hostname".equals(mode, ignoreCase = true) && "dns.adguard-dns.com".equals(spec, ignoreCase = true)
        } catch (ignored: Throwable) {
            return false
        }
    }

    fun toggleAdguardDns(activity: Activity, onChanged: Runnable?) {
        OptimizerFlow.openSettings(activity)
    }
}
