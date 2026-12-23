package com.dmamontov.tvoshome

import java.util.Arrays
import java.util.HashSet
import java.util.Locale

/** Rank candidates for the model picker without opening package details or changing apps. */
class PackageProfiles(
    models: List<CleanYourTv.ModelEntry>?,
    installed: Set<String>,
    hardware: String,
    model: String,
    device: String,
    product: String
) {

    // Only the TV's families need platform HashSet iteration order: it decides
    // which family is named in the UI when several different vendors match.
    private val tvNames: MutableSet<String> = HashSet<String>()
    val rows: IntArray
    val order: IntArray?

    // Direct-mapped, query-local cache. No package names or actions survive a
    // search. Collisions merely result in a fresh classification.
    private class Types {
        private val keys: Array<String?> = arrayOfNulls<String>(2048)
        private val values: ByteArray = ByteArray(keys.size)
        private val pending: Array<String?> = arrayOfNulls<String>(BATCH)
        private val results: ByteArray = ByteArray(BATCH)
        private val positions: IntArray = IntArray(BATCH)

        private fun slot(name: String?): Int {
            val h = name!!.hashCode()
            return (h xor (h.ushr(16))) and (keys.size - 1)
        }

        fun store(name: String?, type: Byte) {
            if (name == null) return
            val index = slot(name)
            keys[index] = name
            values[index] = type
        }

        private fun flush(size: Int, codes: ByteArray) {
            types(pending, size, results)
            for (i in 0 until size) {
                codes[positions[i]] = results[i]
                store(pending[i], results[i])
            }
        }

        fun fill(packages: List<String>, codes: ByteArray) {
            var count = 0
            for (i in packages.indices) {
                val pkg = packages.get(i)
                if (pkg == null) {
                    codes[i] = GENERIC.toByte()
                    continue
                }
                val index = slot(pkg)
                if (pkg == keys[index]) {
                    codes[i] = values[index]
                } else {
                    pending[count] = pkg
                    positions[count++] = i
                    if (count == BATCH) {
                        flush(count, codes)
                        count = 0
                    }
                }
            }
            if (count > 0) flush(count, codes)
        }
    }

    private fun installed(cache: Types, names: Array<String?>, codes: ByteArray, n: Int) {
        types(names, n, codes)
        for (i in 0 until n) {
            cache.store(names[i], codes[i])
            val code = codes[i].toInt()
            if (code > 0 && code < GENERIC) tvNames.add(NAMES[code])
        }
    }

    fun firstFamily(common: Int): String {
        for (family in tvNames)
            for (i in 1 until NAMES.size)
                if ((common and bit(i)) != 0 && NAMES[i] == family) return family.uppercase(Locale.US)
        return ""
    }

    init {
        val cache = Types()
        val names = arrayOfNulls<String>(BATCH)
        var codes = ByteArray(BATCH)
        var used = 0
        for (name in installed) {
            names[used++] = name
            if (used == BATCH) {
                installed(cache, names, codes, used)
                used = 0
            }
        }
        if (used > 0) installed(cache, names, codes, used)
        var aliases = if (NativeCore.READY) aliases0(hardware, true) else -1
        if (aliases < 0) aliases = aliasesFallback(hardware, true)
        var tv = 0
        for (i in 1 until NAMES.size) {
            if ((aliases and bit(i)) != 0) tvNames.add(NAMES[i])
            if (tvNames.contains(NAMES[i])) tv = tv or bit(i)
        }

        rows = IntArray(models!!.size * FIELDS)
        val scores = IntArray(models.size)
        for (i in models.indices) {
            val entry = models.get(i)
            val offset = i * FIELDS
            val n = entry.packages.size
            var first = 0
            while (first < n && !installed.contains(entry.packages.get(first))) ++first
            if (first == n) {
                rows[offset] = Integer.MIN_VALUE
                scores[i] = rows[offset]
                continue
            }
            if (codes.size < n) codes = ByteArray(n)
            cache.fill(entry.packages, codes)
            codes[first] = (codes[first].toInt() or (INSTALLED.toByte()).toInt()).toByte()
            for (j in first + 1 until n)
                if (installed.contains(entry.packages.get(j))) codes[j] = (codes[j].toInt() or (INSTALLED.toByte()).toInt()).toByte()
            if ((
                !NativeCore.READY || !row0(
                    codes, n, tv, entry.slug, entry.title, entry.headerMeta,
                    model, device, product, rows, offset
                )
                )
            ) {
                val text = (entry.slug + " " + entry.title + " " + entry.headerMeta).lowercase(Locale.US)
                rowFallback(codes, n, tv, text, model, device, product, rows, offset)
            }
            scores[i] = rows[offset]
        }
        order = best(scores, false)
    }

    companion object {
        const val BATCH: Int = 256
        const val INSTALLED: Int = 32
        const val GENERIC: Int = 64
        const val FIELDS: Int = 8
        const val SCORE: Int = 0
        const val MATCHED: Int = 1
        const val OEM: Int = 2
        const val VENDORS: Int = 3
        const val COMMON: Int = 4
        const val SAMPLE: Int = 5
        private val NAMES: Array<String> = arrayOf<String>("", "tcl", "philips", "sony", "xiaomi", "hisense", "skyworth", "haier", "changhong", "vestel", "cvte", "zeasn", "sdmc", "scbc", "amazon", "realtek", "amlogic", "mediatek")
        private val STREAMING: Array<String> = arrayOf<String>("com.netflix.", "com.amazon.amazonvideo", "com.amazon.avod", "com.disney.", "com.spotify.", "com.apple.atve", "tv.pluto.", "com.tubitv", "com.wbd.", "com.hbo.", "com.peacock", "com.fubo", "com.hulu.", "in.startv.", "com.tencent.", "com.iqiyi.", "com.facebook.", "com.rakuten.", "com.plexapp.", "com.deezer.", "com.dazn", "com.crunchyroll.", "air.com.vudu.", "com.cbs.", "com.espn.", "com.mlb.", "org.videolan.", "org.smarttube.", "com.teamst.vanced", "com.kodi.", "org.xbmc.")

        @JvmStatic external fun types0(names: Array<out String?>, n: Int, codes: ByteArray): Boolean

        @JvmStatic external fun aliases0(text: String, hardware: Boolean): Int

        @JvmStatic external fun row0(
            codes: ByteArray,
            n: Int,
            mask: Int,
            slug: String,
            title: String,
            meta: String,
            model: String,
            device: String,
            product: String,
            rows: IntArray,
            offset: Int
        ): Boolean

        @JvmStatic external fun best0(scores: IntArray, hardware: Boolean): IntArray?

        private fun bit(id: Int): Int {
            return if (id == 0) 0 else 1 shl (id - 1)
        }

        fun typeFallback(pkg: String?): Int {
            if (pkg == null || pkg.isEmpty()) return GENERIC
            val low = pkg.lowercase(Locale.US)
            return family(low) or (if (generic(low)) GENERIC else 0)
        }

        /**
         * Returns true if {@code pkg} is a generic Android / Google system package or common third-party
         * streaming app that appears across many TV brands (and therefore is NOT an OEM-identifying package).
         */
        private fun generic(low: String): Boolean {
            if ((
                low.startsWith("com.android.") ||
                    low.startsWith("com.google.") ||
                    low.startsWith("android.") ||
                    low.startsWith("fusion.android.") ||
                    low == "android"
                )
            ) {
                return true
            }
            for (pref in STREAMING) {
                if (low.startsWith(pref)) return true
            }
            return false
        }

        /**
         * Maps a package name to its OEM/vendor family (e.g. "tcl", "philips", "sony", "xiaomi",
         * "hisense", "skyworth", "haier", "changhong", "vestel", "cvte", "zeasn", "sdmc", "realtek", "amlogic", "mediatek").
         */
        private fun family(low: String): Int {
            if ((
                low.startsWith("com.tcl.") || low.startsWith("cn.tcl.") || low.startsWith("com.falcon.") ||
                    low.startsWith("com.ffalcon.") || low.startsWith("com.tcltv.") || low.contains(".tcl.")
                )
            ) {
                return 1
            }
            if ((
                low.startsWith("org.droidtv.") || low.startsWith("com.tpvision.") || low.startsWith("com.philips.") ||
                    low.contains(".droidtv.") || low.contains(".tpvision.")
                )
            ) {
                return 2
            }
            if (low.startsWith("com.sony.") || low.contains(".bravia.") || low.contains(".sonydtv.")) {
                return 3
            }
            if ((
                low.startsWith("com.xiaomi.") || low.startsWith("com.mitv.") || low.startsWith("com.miui.") ||
                    low.startsWith("com.mi.tv.") || low.startsWith("com.duokan.")
                )
            ) {
                return 4
            }
            if (low.startsWith("com.hisense.") || low.startsWith("com.jamdeo.") || low.contains(".hisense.")) {
                return 5
            }
            if ((
                low.startsWith("com.skyworth.") || low.startsWith("com.coocaa.") || low.startsWith("com.tianci.") ||
                    low.startsWith("com.sdt.")
                )
            ) {
                return 6
            }
            if (low.startsWith("com.haier.") || low.startsWith("com.haierubic.") || low.startsWith("com.homwee.")) {
                return 7
            }
            if (low.startsWith("com.changhong.") || low.startsWith("com.gdch.") || low.startsWith("cn.changhong.")) {
                return 8
            }
            if ((
                low.startsWith("com.vestel.") || low.startsWith("com. Cabot.") || low.startsWith("com.beko.") ||
                    low.startsWith("com.arcelik.")
                )
            ) {
                return 9
            }
            if (low.startsWith("com.cvte.") || low.startsWith("cn.cvte.") || low.startsWith("com.cultraview.")) {
                return 10
            }
            if (low.startsWith("com.zeasn.") || low.startsWith("cn.zeasn.") || low.startsWith("com.whaleos.")) {
                return 11
            }
            if (low.startsWith("com.sdmc.") || low.startsWith("com.nes.") || low.startsWith("com.sei.")) {
                return 12
            }
            if ((
                low.startsWith("com.apps.") || low.startsWith("com.mk.tv.") || low.startsWith("com.oceanwing.") ||
                    low.startsWith("com.zhixin.")
                )
            ) {
                return 13
            }
            if (low.startsWith("com.amazon.tv.") || low.startsWith("com.amazon.fireos") || low.startsWith("com.amazon.device.")) {
                return 14
            }
            if (low.startsWith("com.realtek.") || low.startsWith("com.rtk.")) {
                return 15
            }
            if (low.startsWith("com.droidlogic.") || low.startsWith("com.amlogic.") || low.startsWith("com.meson.")) {
                return 16
            }
            if (low.startsWith("com.mediatek.") || low.startsWith("com.mstar.") || low.startsWith("com.mtk.")) {
                return 17
            }
            return 0
        }

        fun aliasesFallback(text: String, hardware: Boolean): Int {
            var mask = 0
            if ((
                text.contains("tcl") || text.contains("ffalcon") || text.contains("thomson") ||
                    !hardware && text.contains("ifalcon")
                )
            )
                mask = mask or bit(1)
            if (text.contains("philips") || text.contains("droidtv") || text.contains(if (hardware) "tpv" else "tpvision"))
                mask = mask or bit(2)
            if (text.contains("sony") || text.contains("bravia")) mask = mask or bit(3)
            if ((
                text.contains("xiaomi") || text.contains("mitv") || text.contains("redmi") ||
                    (if (hardware) text.contains("mibox") else text.contains("mi-tv") || text.contains("mi-box"))
                )
            )
                mask = mask or bit(4)
            if (text.contains("hisense") || text.contains("toshiba") || text.contains("jamdeo")) mask = mask or bit(5)
            if (text.contains("skyworth") || text.contains("coocaa") || text.contains("strong") || text.contains("metz"))
                mask = mask or bit(6)
            if (text.contains("haier") || text.contains("homwee")) mask = mask or bit(7)
            if (text.contains("changhong") || text.contains("chiq")) mask = mask or bit(8)
            if ((
                text.contains("vestel") || text.contains("beko") || text.contains("grundig") || text.contains("arcelik") ||
                    !hardware && (text.contains("jvc") || text.contains("hitachi") || text.contains("telefunken"))
                )
            )
                mask = mask or bit(9)
            if (!hardware && (text.contains("sharp") || text.contains("onn") || text.contains("walmart"))) mask = mask or bit(12)
            return mask
        }

        fun best(scores: IntArray, hardware: Boolean): IntArray? {
            if (NativeCore.READY) {
                val order = best0(scores, hardware)
                if (order != null) return order
            }
            return bestFallback(scores, hardware)
        }

        fun bestFallback(scores: IntArray, hardware: Boolean): IntArray {
            val order = arrayOfNulls<Int>(scores.size)
            var n = 0
            var exact = 0
            for (i in scores.indices) {
                if (scores[i] == Integer.MIN_VALUE || hardware && scores[i] < 35) continue
                if (hardware && scores[i] >= 100) ++exact
                order[n++] = i
            }
            Arrays.sort<Int>(order, 0, n, { a, b -> Integer.compare(scores[b], scores[a]) })
            val result = IntArray(Math.min(n, Math.max(25, exact)))
            for (i in result.indices) result[i] = order[i]!!
            return result
        }

        fun rowFallback(
            codes: ByteArray,
            n: Int,
            tv: Int,
            text: String,
            model: String,
            device: String,
            product: String,
            rows: IntArray,
            offset: Int
        ) {
            var matched = 0
            var oem = 0
            var vendors = 0
            var families = aliasesFallback(text, false)
            Arrays.fill(rows, offset + SAMPLE, offset + FIELDS, -1)
            for (i in 0 until n) {
                families = families or bit(codes[i].toInt() and 31)
                val generic = (codes[i].toInt() and GENERIC) != 0
                if (!generic) ++vendors
                if ((codes[i].toInt() and INSTALLED) == 0) continue
                ++matched
                if (!generic) {
                    if (oem < 3) rows[offset + SAMPLE + oem] = i
                    ++oem
                }
            }
            val common = families and tv
            var hits = 0
            if (model.length >= 3 && text.contains(model)) hits = hits or 1
            if (device.length >= 3 && text.contains(device)) hits = hits or 2
            if (product.length >= 3 && text.contains(product)) hits = hits or 4
            val conflicting = tv != 0 && families != 0 && common == 0 && oem == 0
            rows[offset + SCORE] = if (matched == 0 || conflicting)
                Integer.MIN_VALUE
            else
                ModelIndex.scoreFallback(matched, n, oem, vendors, common != 0, hits)
            rows[offset + MATCHED] = matched
            rows[offset + OEM] = oem
            rows[offset + VENDORS] = vendors
            rows[offset + COMMON] = common
        }

        private fun types(names: Array<String?>, n: Int, codes: ByteArray) {
            val done = NativeCore.READY && types0(names, n, codes)
            for (i in 0 until n)
                if (!done || codes[i].toInt() == -1) codes[i] = typeFallback(names[i]).toByte()
        }
    }
}
