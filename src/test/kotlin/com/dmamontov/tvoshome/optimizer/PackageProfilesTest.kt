package com.dmamontov.tvoshome

import java.io.*
import java.nio.charset.StandardCharsets
import java.util.*
import java.util.zip.ZipFile

/** Only the public model catalog inside the APK and synthetic package lists. */
object PackageProfilesTest {
    private var checks: Int = 0
    private fun check(ok: Boolean, what: String) {
        if (!ok) throw AssertionError(what + " #" + checks)
        ++checks
    }

    private fun lists() {
        for (s in arrayOf<String>("", ", , , ,,", "app,app, a ,a,,a,,b", "a\u0000,\r\n, 🙂, b", "\tpackage:   A \r\npackage:空\n__CYT_DISABLED__\npackage:B\n__CYT_DISABLED__\n", "ignored\r\npackage:\r\n__CYT_DISABLED__\npackage: 😁\r", String(CharArray(65536)))) {
            for (mode in 0..2)
                check(Arrays.equals(PackageLists.parse(s, mode), PackageLists.parseFallback(s, mode)), "packages")
        }
        val all = HashSet<String>()
        val enabled = HashSet<String>()
        val disabled = HashSet<String>()
        check(
            PackageLists.mergeReport(
                "package:a\npackage:b \r\n__CYT_DISABLED__\npackage:b\npackage:c",
                all,
                enabled,
                disabled
            ),
            "report"
        )
        check(
            (
                enabled == setOf<String>("a") && disabled.size == 2 && disabled.contains("b") &&
                    disabled.contains("c") && all.size == 3
                ),
            "sections"
        )
        check(!PackageLists.mergeReport("__CYT_DISABLED__\ninvalid", all, null, null), "no package")
        for (pkg in arrayOf<String>("a", "a.", "one.two", "a.b.c", "a.b.c.", "..", "...a.", "a..b", "a...")) {
            val parts = pkg.split(("\\.").toRegex()).dropLastWhile({ it.isEmpty() }).toTypedArray()
            val n = parts.size
            check(CleanYourTv.shortPkgName(pkg) == (if (n < 2) pkg else parts[n - 2] + "." + parts[n - 1]), "short")
        }
    }

    private fun codes(names: List<String>) {
        if (!NativeCore.READY) return
        val out = ByteArray(256)
        val batch = arrayOfNulls<String>(256)
        var i = 0
        while (i < names.size) {
            val n = Math.min(256, names.size - i)
            for (j in 0 until n) batch[j] = names.get(i + j)
            check(PackageProfiles.types0(batch, n, out), "native types")
            for (j in 0 until n) {
                val pkg = batch[j]
                val expected = PackageProfiles.typeFallback(pkg)
                check(
                    (
                        expected == out[j].toInt() || (
                            out[j].toInt() == -1 && pkg != null &&
                                (pkg.length > 256 || !pkg.matches(("[\\x01-\\x7f]*").toRegex()))
                            )
                        ),
                    "package " + pkg
                )
            }
            i += 256
        }
    }

    private fun ranks(r: Random, iterations: Int) {
        for (pass in 0 until iterations) {
            val scores = IntArray(if (pass == 0) 1025 else r.nextInt(400))
            for (i in scores.indices)
                scores[i] = if (pass % 3 == 0) 100 else if (pass % 3 == 1) r.nextInt(120) else r.nextInt(500) - 400
            if (scores.size > 10) scores[10] = Integer.MIN_VALUE
            for (mode in 0..1)
                check(
                    Arrays.equals(
                        PackageProfiles.best(scores, mode == 1),
                        PackageProfiles.bestFallback(scores, mode == 1)
                    ),
                    "stable score"
                )
        }
        check(
            Arrays.equals(
                PackageProfiles.best(intArrayOf(-1, 35, 34, 100, 99, 35), true),
                intArrayOf(3, 4, 1, 5)
            ),
            "cutoff"
        )
    }

    private fun query(random: Random, rounds: Int) {
        val words = arrayOf<String>("tv", "smart", "android", "google", "4k", "uhd", "fhd", "hd", "led", "qled", "oled", "pro", "max", "plus", "stick", "box", "edition", "series", "mi", "sony", "x", "mssp1", "xiaomi", "sony", "b780", "ä", "中", "телевизор", "32")
        for (i in 0 until rounds) {
            val input = StringBuilder()
            for (j in 0 until i % 32)
                input.append(words[random.nextInt(words.size)]).append(" .-+/"[random.nextInt(5)])
            val name = input.toString()
            val brands = "sony sony android " + name
            val full = "sony " + name
            val ref = ModelIndex.prepareFallback(full, name, brands)
            if (NativeCore.READY)
                check(Arrays.equals(ModelIndex.prepare0(full, name, brands), ref), "tokenization")
            val q = ModelIndex.query("Sony", "Sony Android " + name, name, "Mi", "Tv")
            check(
                (
                    q.full == ref[0] && q.model == ref[1] && q.brands == ref[2] &&
                        q.tokens == ref[3]
                    ),
                "query"
            )
        }
    }

    private fun row(e: CleanYourTv.ModelEntry, r: Random) {
        if (!NativeCore.READY) return
        val text = (e.slug + " " + e.title + " " + e.headerMeta).lowercase(Locale.US)
        for (hw in 0..1)
            check(PackageProfiles.aliases0(text, hw != 0) == PackageProfiles.aliasesFallback(text, hw != 0), "aliases")
        val codes = ByteArray(e.packages.size)
        for (j in codes.indices)
            codes[j] = (PackageProfiles.typeFallback(e.packages.get(j)) or (if (r.nextBoolean()) 32 else 0)).toByte()
        val actual = IntArray(11)
        val ref = IntArray(11)
        val tv = r.nextInt(1 shl 17)
        PackageProfiles.rowFallback(codes, codes.size, tv, text, e.slug, "mssp1", "sony", ref, 2)
        val done = PackageProfiles.row0(
            codes, codes.size, tv, e.slug, e.title, e.headerMeta,
            e.slug, "mssp1", "sony", actual, 2
        )
        var ascii = text.length <= 1536
        for (i in 0 until text.length) if (text[i].toInt() > 127) ascii = false
        check(done == ascii, "case folding " + e.slug)
        check(!done || Arrays.equals(actual, ref), "details " + e.slug)
    }

    @Throws(Exception::class)
    @JvmStatic
    fun main(args: Array<String>) {
        val quick = args.size > 2
        check(NativeCore.READY == (args.size < 2 || args[1] != "fallback"), "mode")
        lists()
        val r = Random(119)
        query(r, if (quick) 6 else 540)
        ranks(r, if (quick) 8 else 700)
        val parser = ModelIndex()
        val entries = ArrayList<CleanYourTv.ModelEntry>()
        val names = LinkedHashSet<String>()
        ZipFile(args[0]).use({ apk ->
            BufferedReader(
                InputStreamReader(
                    apk.getInputStream(apk.getEntry("assets/cleanyourtv/index.txt")),
                    StandardCharsets.UTF_8
                )
            ).use({ lines ->
                val s: String
                while (true) {
                    val s = lines.readLine() ?: break
                    if (s.isEmpty()) continue
                    val item = parser.read(s)
                    entries.add(item!!)
                    names.addAll(item.packages)
                    if (!quick || entries.size % 15 == 0) row(item, r)
                }
            })
        })
        check(entries.size > 300 && names.size > 1500, "catalog")
        codes(ArrayList<String>(names))
        codes(
            Arrays.asList<String>(
                null, "", "com.google.sony.bravia.", "ORG.droidtv.тест", "com.NETFLIX.main",
                "com.xiaomi.video", "com. Cabot.abc", "com.falcon.device", "com.tcl", "com.beko.a", "com.apple.atve",
                "x.hisense.y", "com.mstar.tv", "com.whaleos.test", "com.sdmc.a", String(CharArray(257))
            )
        )
        val installed = LinkedHashSet<String>(
            Arrays.asList<String>(
                "com.android.dreams.basic",
                "com.mitv.video",
                "com.sony.tv",
                "com.xiaomi.mitv",
                "com.google.android.youtube.tv"
            )
        )
        for (pass in 0 until (if (quick) 2 else 6)) {
            val t = PackageProfiles(entries, installed, "xiaomi mitv mssp1", "mitv", "mssp1", "src")
            val scores = IntArray(entries.size)
            for (i in scores.indices) scores[i] = t.rows[i * 8]
            check(Arrays.equals(t.order, PackageProfiles.bestFallback(scores, false)), "winners")
            check(t.order!!.size in 1..25, "top 25")
            installed.addAll(names)
        }
        if (NativeCore.READY) {
            check(!PackageProfiles.types0(arrayOfNulls<String>(2), 3, ByteArray(3)), "bounds")
            check(!PackageProfiles.row0(byteArrayOf(31), 1, 1, "", "", "", "", "", "", IntArray(8), 0), "unknown vendor")
            check(!PackageProfiles.row0(ByteArray(0), 0, 0, "", "", "", "", "", "", IntArray(8), 1), "short output")
            check(PackageLists.parse0("x", 4) == null, "unknown mode")
        }
        println("PackageProfiles passed " + checks + " native=" + NativeCore.READY)
    }
}
