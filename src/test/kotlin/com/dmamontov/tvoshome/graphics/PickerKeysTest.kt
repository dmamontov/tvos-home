package com.dmamontov.tvoshome

import java.io.*
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.util.*

/** Differential tests on synthetic mappings and a fresh, private directory only. */
object PickerKeysTest {
    private var count: Int = 0
    private fun check(ok: Boolean) {
        if (!ok) throw AssertionError("picker/key check " + count)
        ++count
    }

    private fun keys(quick: Boolean) {
        val prefs = LinkedHashMap<String, Any>()
        prefs.put("key_16_1", "")
        prefs.put("key_8", "legacy")
        prefs.put("key_16", "hidden")
        prefs.put("key_21_2", "double")
        prefs.put("key_154_3", "triple")
        prefs.put("volume_hold_fix", true)
        val order = "154, 8 ,,8,102,"
        check(RemoteKeys.read(prefs, order) == Arrays.asList<Int>(154, 8, 21))
        prefs.put("key_16_3", "three")
        check(RemoteKeys.read(prefs, "") == Arrays.asList<Int>(8, 16, 21, 154))
        prefs.put("key_0008_2", "extra")
        prefs.put("key_-2", "legacy")
        prefs.put("key_2147483647_2", "max")
        for (saved in arrayOf<String>("", "०८,-2", "invalid,2147483647,2147483648", "+8,00016,16", "-2,8"))
            check(RemoteKeys.read(prefs, saved) == RemoteKeys.readFallback(prefs, saved))
        prefs.clear()
        for (i in 0..512) prefs.put("key_" + i, "action")
        check(RemoteKeys.read(prefs, "511,0") == RemoteKeys.readFallback(prefs, "511,0"))
        if (NativeCore.READY) {
            val exact = arrayOf<String?>("key_17", "key_6_3", "key_9_1", null, "key_17_1")
            check(Arrays.equals(RemoteKeys.order0(exact, 3, 4, "17,9,6,9"), intArrayOf(9, 6)))
            check(RemoteKeys.order0(exact, 4, 3, "") == null)
            check(RemoteKeys.order0(exact, 3, 4, "2147483648") == null)
            val cap = arrayOfNulls<String>(512)
            for (i in cap.indices) cap[i] = "key_" + i + "_1"
            check(RemoteKeys.order0(cap, 512, 512, "511,1")!!.size == 512)
        }
        val random = Random(118)
        for (i in 0 until (if (quick) 80 else 3500)) {
            prefs.clear()
            val saved = StringBuilder()
            for (j in 0..49) {
                val code = random.nextInt(20)
                val tap = random.nextInt(4)
                prefs.put("key_" + code + (if (tap == 0) "" else "_" + tap), if (random.nextBoolean()) "action" else "")
                saved.append(random.nextInt(27)).append(if (j % 2 == 0) " ," else ",")
            }
            val text = saved.toString()
            val expected = RemoteKeys.readFallback(prefs, text).toMutableList()
            check(RemoteKeys.read(prefs, text) == expected)
            val currentOrder = RemoteKeys.codes(prefs, text)
            val changed = random.nextInt(26)
            val add = random.nextBoolean()
            if (add && !expected.contains(changed)) expected.add(changed)
            if (!add) expected.remove(Integer.valueOf(changed))
            val joined = StringJoiner(",")
            for (key in expected) joined.add(Integer.toString(key))
            check(RemoteKeys.edited(currentOrder!!, changed, add) == joined.toString())
        }
    }

    private fun targets() {
        val huge = String(CharArray(1050)).replace('\u0000', '0')
        for (value in arrayOf<String>("", " +1\t", "-0", "00001", "-2147483648", "2147483647", "2147483648", "-2147483649", " 00100 ", "１２", "७", "1.0", "- 6", "−5", "-", "+", "\u0000 8 ", huge + "42", "ABC", "0x11")) {
            val key = "keycode:" + value
            var wanted: Int? = null
            var actual: Int? = null
            try {
                wanted = Integer.parseInt(value.trim({ it <= ' ' }))
            } catch (ignored: NumberFormatException) {}

            try {
                actual = RemoteKeys.targetCode(key, 8)
            } catch (ignored: NumberFormatException) {}

            check(wanted == actual)
        }
        for (a in arrayOf<String?>(null, "", "Пульт", huge))
            for (b in arrayOf<String?>(null, "🔈"))
                for (c in arrayOf<String?>(null, "TV", huge)) {
                    val summary = StringJoiner("  ·  ")
                    if (a != null) summary.add("1x: " + a)
                    if (b != null) summary.add("2x: " + b)
                    if (c != null) summary.add("3x: " + c)
                    check(RemoteKeys.summary(a, b, c) == summary.toString())
                }
        for (n in intArrayOf(0, 1, 512, 513)) {
            val keys = IntArray(n)
            val original = StringJoiner(",")
            for (i in 0 until n) { keys[i] = i
                original.add(i.toString()) }
            check(RemoteKeys.edited(keys, Integer.MIN_VALUE, false) == original.toString())
            check(RemoteKeys.edited(keys, Integer.MIN_VALUE, true) == original.add("-2147483648").toString())
        }
    }

    private fun compare(root: File, mode: Int) {
        val dirs = ArrayList<File>()
        val files = ArrayList<File>()
        for (f in Objects.requireNonNull<Array<File>>(root.listFiles())) {
            if (f.getName().startsWith(".")) continue
            if (f.isDirectory())
                dirs.add(f)
            else if ((
                mode != 1 && f.isFile() && (
                    if (mode == 4)
                        f.getName().lowercase(Locale.US).endsWith(".json")
                    else
                        WallpaperFiles.image(f.getName(), mode == 3)
                    )
                )
            )
                files.add(f)
        }
        dirs.sortWith({ a, b -> a.getName().compareTo(b.getName(), ignoreCase = true) })
        files.sortWith({ a, b -> a.getName().compareTo(b.getName(), ignoreCase = true) })
        val picker = MediaPicker.read(root, mode)
        check(dirs.size == picker.folders.size && files.size == picker.files.size)
        for (i in dirs.indices) check(dirs.get(i).getName() == picker.folders.get(i))
        for (i in files.indices) {
            check(files.get(i).getName() == picker.files.get(i).name)
            check(Math.max(1L, files.get(i).length() / 1024) == picker.files.get(i).kb)
        }
        choices(picker, mode, dirs, files)
    }

    private fun choices(picker: MediaPicker, mode: Int, dirs: List<File>, files: List<File>) {
        val backup = mode == MediaPicker.BACKUPS
        val albums = mode == MediaPicker.FOLDERS
        val rows = MediaPicker.Choices()
        val events = ArrayList<String>()
        rows.labels.add("↑")
        rows.actions.add({ events.add("up") })
        check(rows.size == 1 && rows.get(0) == "↑")
        val badges = if (albums || backup) IntArray(dirs.size) else null
        if (badges != null) {
            var i = 1
            while (i < badges.size) {
                badges[i] = if (backup) 1 else i + 1
                i += 2
            }
        }
        rows.entries(
            picker,
            mode,
            badges,
            if (backup) "settings.json" else if (albums) "фото" else null,
            { name -> events.add("dir/" + name) },
            if (albums) null else { name -> events.add("file/" + name) }
        )
        check(rows.size == 1 + dirs.size + files.size)
        rows.choose(-1)
        rows.choose(rows.size)
        check(events.isEmpty())
        rows.choose(0)
        check(events == listOf<String>("up"))
        for (i in dirs.indices) {
            val row = 1 + i + (if (backup) files.size else 0)
            val name = dirs.get(i).getName()
            val badge = if ((i % 2 == 0))
                ""
            else if (backup)
                "  (settings.json)"
            else if (albums) "  (" + (i + 1) + " фото)" else ""
            check(rows.get(row) == "📁  " + name + badge)
            rows.choose(row)
            check(events.get(events.size - 1) == "dir/" + name)
        }
        for (i in files.indices) {
            val row = 1 + i + (if (backup) 0 else dirs.size)
            val f = files.get(i)
            check(
                rows.get(row) == (
                    (if (backup) "📄  " else "🖼️  ") + f.getName() +
                        "  (" + Math.max(1L, f.length() / 1024) + " KB)"
                    )
            )
            rows.choose(row)
            check(events.get(events.size - 1) == "file/" + f.getName())
        }
        check(events.size == rows.size)
    }

    @Throws(IOException::class)
    private fun picker(parent: File, quick: Boolean) {
        val root = Files.createTempDirectory(parent.toPath(), "picker-").toFile()
        val created = ArrayList<File>()
        try {
            for (mode in 1..4) compare(root, mode)
            for (dir in arrayOf<String>("Z", "Обои", "папка.jpg", ".hidden", "A")) {
                val f = File(root, dir)
                check(f.mkdir())
                created.add(f)
            }
            for (name in arrayOf<String>("📺 фон.JPG", "темно.Jpeg", "day.pNG", "x.iCo", "a.txt", "b", "1.JPGx", ".hidden.jpg", "x.json.png", "Я.JsOn", "☀.ico", "a.webp", "Z.JpG", "текст 1.png", "AB.JSON")) {
                val f = File(root, name)
                check(f.createNewFile())
                created.add(f)
                if (name == "day.pNG")
                    RandomAccessFile(f, "rw").use({ test -> test.setLength(5088) })
            }
            val path = root.getAbsolutePath().toByteArray(StandardCharsets.UTF_8)
            for (mode in 1..4) {
                if (NativeCore.READY) check(MediaPicker.scan0(path, MediaPicker(), mode))
                compare(root, mode)
            }
            if (NativeCore.READY) {
                check(!MediaPicker.scan0(path, MediaPicker(), 0))
                check(!MediaPicker.scan0(byteArrayOf('/'.toByte(), 0, 'a'.toByte()), MediaPicker(), 2))
            }
            if (!quick) {
                val link = File(root, "alias.jpg")
                Files.createSymbolicLink(link.toPath(), created.get(5).toPath())
                created.add(link)
                if (NativeCore.READY) check(!MediaPicker.scan0(path, MediaPicker(), 2))
                compare(root, 2)
            }
        } finally
        {
            Collections.reverse(created)
            for (f in created) check(f.delete())
            check(root.delete())
        }
    }

    @Throws(IOException::class)
    @JvmStatic
    fun main(args: Array<String>) {
        val quick = args.size > 1
        check(NativeCore.READY == (args.size == 0 || args[0] == "native"))
        keys(quick)
        targets()
        val large = String(CharArray(1100)).replace('\u0000', 'я')
        check(MediaPicker.label(large, false, true, java.lang.Long.MAX_VALUE, null) == "📄  " + large + "  (" + java.lang.Long.MAX_VALUE + " KB)")
        check(MediaPicker.label("📺", true, false, 73, large) == "📁  📺  (73 " + large + ")")
        picker(File(if (quick) args[1] else System.getProperty("java.io.tmpdir")), quick)
        println("PickerKeys passed " + count + " native=" + NativeCore.READY)
    }
}
