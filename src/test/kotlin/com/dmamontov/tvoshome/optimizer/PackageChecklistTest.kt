package com.dmamontov.tvoshome

import java.io.*
import java.nio.charset.StandardCharsets
import java.util.*
import java.util.regex.Pattern
import java.util.zip.ZipEntry
import java.util.zip.ZipFile

/** Read-only comparison of the packaged checklists, without Android package actions. */
object PackageChecklistTest {
    var checks: Int = 0
    var files: Int = 0
    var active: Int = 0
    var optional: Int = 0
    class Lists {
        val required: MutableMap<String, String> = LinkedHashMap<String, String>()
        val choice: MutableMap<String, String> = LinkedHashMap<String, String>()
    }

    @Throws(Exception::class)
    fun load(reader: Reader, reference: Boolean): Lists {
        val lists = Lists()
        val parser = PackageChecklist(lists.required, lists.choice)
        if (reference)
            parser.readFallback(BufferedReader(reader))
        else
            parser.read(reader)
        return lists
    }

    private fun check(ok: Boolean, label: String) {
        if (!ok) throw AssertionError(label + " " + checks)
        ++checks
    }

    @Throws(Exception::class)
    private fun compare(before: Reader, after: Reader, label: String): Lists {
        val a = load(before, true)
        val b = load(after, false)
        check(ArrayList<Map.Entry<String, String>>(a.required.entries) == ArrayList<Map.Entry<String, String>>(b.required.entries), label + " active")
        check(ArrayList<Map.Entry<String, String>>(a.choice.entries) == ArrayList<Map.Entry<String, String>>(b.choice.entries), label + " optional")
        return b
    }

    @Throws(IOException::class)
    fun bytes(zip: ZipFile, entry: ZipEntry): ByteArray {
        zip.getInputStream(entry).use({ input ->
            val out = ByteArrayOutputStream()
            val buffer = ByteArray(4096)
            while (true) {
                val n = input.read(buffer)
                if (n <= 0) break
                out.write(buffer, 0, n)
            }
            return out.toByteArray()
        })
    }

    fun reader(bytes: ByteArray): Reader {
        return InputStreamReader(ByteArrayInputStream(bytes), StandardCharsets.UTF_8)
    }

    @Throws(Exception::class)
    private fun compareBlocks(input: String, step: Int) {
        val small = object : StringReader(input) {
            @Throws(IOException::class)
            public override fun read(dest: CharArray, pos: Int, count: Int): Int {
                return super.read(dest, pos, Math.min(step, count))
            }
        }
        compare(StringReader(input), small, "block=" + step)
    }

    fun repeat(value: String, n: Int): String {
        val out = StringBuilder(value.length * n)
        for (i in 0 until n) out.append(value)
        return out.toString()
    }

    fun packages(brief: Boolean) {
        val old = Pattern.compile("[a-zA-Z][a-zA-Z0-9_]*(?:\\.[a-zA-Z][a-zA-Z0-9_]*)+")
        val random = Random(146)
        val chars = "abcDEF.0129_\r\n#_- /.a.имя"
        for (i in 0 until (if (brief) 500 else 8000)) {
            val p = StringBuilder(if (i % 2 == 0) "org.test" else "")
            for (j in random.nextInt(18) downTo 1) p.append(chars[random.nextInt(chars.length)])
            val name = p.toString()
            check(AppStartup.validPackage(name) == old.matcher(name).matches(), "background syntax")
        }
        for (name in arrayOf<String>("a.b", "a.2", "a._", "ab.cd", "a.b.", "a.b\n", "a.b\r", "a.b\u2028", "a.b\u0000", "a." + repeat("x", 510), "a." + repeat("x", 511), ".org.test", "com.Я", "a..b", "a.b_c.d1")) {
            check(AppStartup.validPackage(name) == old.matcher(name).matches(), "policy name")
        }
        check(!AppStartup.validPackage(null), "missing package")
        if (NativeCore.READY) {
            check(NativeCore.checklistRows(CharArray(2), 0, 3, true, IntArray(321)) < 0, "input size")
            check(NativeCore.checklistRows(CharArray(2), 0, 2, true, IntArray(320)) < 0, "short output")
            check(NativeCore.checklistRows(CharArray(2), 1, 0, true, IntArray(321)) < 0, "positions")
            check(NativeCore.checklistRows(CharArray(2049), 0, 2049, true, IntArray(321)) < 0, "block size")
        }
    }

    @Throws(Exception::class)
    @JvmStatic
    fun main(args: Array<String>) {
        val brief = Arrays.asList<String>(*args).contains("device")
        check(NativeCore.READY != Arrays.asList<String>(*args).contains("fallback"), "mode")
        packages(brief)
        val varied = (
            "# Экран 📺 # 1\r\n aa.bb \r# ccc.9_ # commented\n# Android xyz\rxx.yz\n" +
                "# System test \n# Disabled pkg.name\n# Already x\n# while x\n# Restore: xx\n" +
                "# a pm enable b\n aaa.b_ \n aaaaa.56\n#  \r\n#\naa.bb # updated # text\n# xy.zz\n" +
                " \u0000 \r\n# bad.pkg.\r# .aa.bb\n aa..ab\nz_.9.2\n#end\na.aa\nx.yzz"
            )
        for (step in intArrayOf(1, 2, 3, 10, 37, 64, 511, 2047, 2048)) compareBlocks(varied, step)
        val many = "# side\n" + repeat("a.bbbb\n# aa.bb\n", 175) + "# header\r\nlast.item"
        for (step in intArrayOf(9, 64, 127, 2048)) compareBlocks(many, step)
        for (n in intArrayOf(2046, 2047, 2048, 2049, 5100))
            compareBlocks("# begin\n#" + repeat("x", n) + "\r\naaa.bbb\n# a.bbb\nlast.item", 2048)

        if (args.size > 0 && args[0] != "fallback")
            ZipFile(args[0]).use({ zip ->
                val all = zip.entries()
                while (all.hasMoreElements()) {
                    val file = all.nextElement()
                    val path = file.getName()
                    if (!path.startsWith("assets/cleanyourtv/examples/") || !path.endsWith("/debloat.txt")) continue
                    if ((
                        brief && !path.endsWith("/philips-50pus8517/debloat.txt") &&
                            !path.endsWith("/grundig-kunyang/debloat.txt")
                        )
                    )
                        continue
                    val content = bytes(zip, file)
                    val result = compare(reader(content), reader(content), path)
                    ++files
                    active += result.required.size
                    optional += result.choice.size
                }
                val expected = if (brief) 2 else zip.getInputStream(zip.getEntry("assets/cleanyourtv/index.txt")).bufferedReader().use { it.readLines().size }
                check(files == expected && files > 0, "missing assets")
            })
        println(
            (
                "Checklist files=" + files + " active=" + active + " optional=" + optional +
                    " checks=" + checks + " native=" + NativeCore.READY
                )
        )
    }
}
