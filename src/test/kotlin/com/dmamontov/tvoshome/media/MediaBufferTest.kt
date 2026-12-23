package com.dmamontov.tvoshome

import java.io.*
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.util.*

object MediaBufferTest {
    private var count: Int = 0
    fun check(ok: Boolean) {
        if (!ok) throw AssertionError("buffer #" + count)
        ++count
    }

    @Throws(Exception::class)
    private fun pickerIcons() {
        val raw = ByteArray(180000)
        val b = java.nio.ByteBuffer.wrap(raw).order(java.nio.ByteOrder.LITTLE_ENDIAN)
        b.putShort(2, 1.toShort()).putShort(4, 2.toShort())
        b.put(6, 16.toByte()).put(7, 16.toByte()).putInt(14, 44).putInt(18, 38)
        b.put(22, 64.toByte()).put(23, 64.toByte()).putInt(30, 4096).putInt(34, 10000)
        b.putInt(38, 40).putInt(42, 1).putInt(46, 2).putShort(52, 32.toShort())
        if (NativeCore.READY) {
            check(NativeCore.dibSize(raw, 38, 44) == ((1L shl 32) or 1))
            check(NativeCore.dibSize(raw, 38, 43) == 0L)
            check(NativeCore.dibSize(raw, 38, Integer.MAX_VALUE) == 0L)
        }
        for (len in intArrayOf(22, 81, 82, 4102, 12000, 14095, 14096, raw.size)) {
            val pipe = object : ByteArrayInputStream(raw, 0, len) {
                public override fun read(dst: ByteArray, off: Int, size: Int): Int {
                    return super.read(dst, off, Math.min(size, 109))
                }
            }
            ImageInput(pipe).use({ `in` ->
                check(`in`.isIcon)
                val icon = PickedIcon()
                val entry = icon.read(`in`)
                check(entry == (if (len >= 14096) ((10000L shl 32) or 4096) else if (len >= 82) ((38L shl 32) or 44) else 0))
                check(icon.size == Math.min(len, 14096))
                icon.finish(`in`)
                check(icon.size == len && Arrays.equals(Arrays.copyOf(raw, len), Arrays.copyOf(icon.data, len)))
            })
        }
    }

    @Throws(Exception::class)
    private fun imageHeader() {
        val random = Random(373)
        for (reopen in booleanArrayOf(false, true)) {
            for (length in intArrayOf(0, 5, 8192, 16384, 16385, 65536, 65537, 175903)) {
                val bytes = ByteArray(length)
                random.nextBytes(bytes)
                for (probe in intArrayOf(0, 17, 16384, 16385, 48123, 65536, 65537, length)) {
                    val size = Math.min(probe, length)
                    val pipe = object : ByteArrayInputStream(bytes) {
                        public override fun markSupported(): Boolean {
                            return false
                        }
                        public override fun reset() {
                            throw AssertionError("provider reset")
                        }
                        public override fun read(out: ByteArray, start: Int, count: Int): Int {
                            return super.read(out, start, Math.min(count, 719))
                        }
                    }
                    ImageInput.provider(pipe, reopen).use({ `in` ->
                        `in`.beginBounds()
                        val prefix = size / 2
                        check(`in`.skip(prefix.toLong()) == prefix.toLong())
                        var p = prefix
                        val buffer = ByteArray(33000)
                        while (p < size) {
                            val n = `in`.read(buffer, 3, Math.min(size - p, 16000))
                            check(n > 0 && buffer[3] == bytes[p] && buffer[2 + n] == bytes[p + n - 1])
                            p += n
                        }
                        if (size == length) check(`in`.read() == -1)
                        val replay = !reopen || size <= 65536
                        check(`in`.rewindForPixels() == replay)
                        if (!replay) return@use
                        check(`in`.available() == length)
                        p = 0
                        if (length > 0) check(`in`.read() == (bytes[p++].toInt() and 255))
                        val copy = ByteArrayOutputStream()
                        if (p > 0) copy.write(bytes, 0, p)
                        while (true) {
                            val n = `in`.read(buffer, 1, 32768)
                            if (n < 0) break
                            check(n > 0)
                            copy.write(buffer, 1, n)
                        }
                        check(`in`.available() == 0 && `in`.skip(13) == 0L)
                        check(Arrays.equals(bytes, copy.toByteArray()))
                    })
                }
            }
        }
    }

    @Throws(Exception::class)
    private fun blocks() {
        val r = Random(113)
        for (n in intArrayOf(1, 16, 4096, 8191, 8192, 8193, 16383, 16384, 16385, 65536, 73418, 147911)) {
            val data = ByteArray(n)
            r.nextBytes(data)
            val out = PreviewBytes(n + 1)
            out.write(data[0].toInt())
            run({
                var p = 1
                while (p < n) {
                    val span = Math.min(n - p, 1 + r.nextInt(34000))
                    out.write(data, p, span)
                    p += span
                }
            })
            check(out.finish()!!.length == n)
            val a = out.open()
            val b = out.open()
            check(b.skip((n / 2).toLong()) == (n / 2).toLong())
            b.mark(1)
            check(b.read() == (data[n / 2].toInt() and 255))
            b.reset()
            check(b.read() == (data[n / 2].toInt() and 255))
            check(a.available() == n)
            val result = ByteArray(n)
            var p = 0
            while (p < n) {
                val size = Math.min(n - p, 4183)
                check(a.read(result, p, size) == size)
                p += size
            }
            check(Arrays.equals(data, result))
            check(a.read() == -1 && a.read(result, 0, 0) == 0 && a.read(result, 0, 1) == -1)
            val rejected = PreviewBytes(n)
            rejected.write(data)
            rejected.write(3)
            check(rejected.finish() == null)
            val `in` = object : ByteArrayInputStream(data) {
                public override fun read(out: ByteArray, p: Int, length: Int): Int {
                    return super.read(out, p, Math.min(length, 519))
                }
            }
            check(CacheFiles.readResponse(`in`) == String(data, StandardCharsets.UTF_8))
        }
        check(CacheFiles.readResponse(ByteArrayInputStream(ByteArray(0))).isEmpty())
        check(PreviewBytes(512).finish() == null)
        val closed = booleanArrayOf(false)
        try {
            CacheFiles.readResponse(object : InputStream() {
                @Throws(IOException::class)
                public override fun read(): Int {
                    throw IOException()
                }
                public override fun close() {
                    closed[0] = true
                }
            })
            throw AssertionError("read error suppressed")
        } catch (expected: IOException) {
            check(closed[0])
        }
    }

    private fun rotation(root: File, files: List<File>) {
        for (startWithPreview in booleanArrayOf(false, true)) {
            val deck = WallpaperDeck.open(root)
            check(deck!!.size == files.size)
            check(deck.asList() == files)
            if (files.isEmpty()) {
                check(deck.next(true) == -1 && deck.next(false) == -1)
                continue
            }
            val expectedSeeds = Random(124)
            val actualSeeds = Random(124)
            val expected = ArrayList<File>(files)
            Collections.shuffle(expected, Random(expectedSeeds.nextLong()))
            var index = 0
            var shown: File? = null
            if (startWithPreview)
                check(deck.file(deck.next(false, actualSeeds)) == expected.get(0))
            for (i in 0 until files.size * 4 + 3) {
                if (++index == files.size) {
                    Collections.shuffle(expected, Random(expectedSeeds.nextLong()))
                    if (files.size > 1 && expected.get(0) == shown)
                        Collections.swap(expected, 0, expected.size - 1)
                    index = 0
                }
                val id = deck.next(true, actualSeeds)
                check(deck.file(id) == expected.get(index))
                check(id == deck.next(false, actualSeeds))
                if (i % 7 != 2) {
                    shown = expected.get(index)
                    deck.shown(id)
                }
            }
        }
    }

    private fun shuffle() {
        for (length in intArrayOf(0, 1, 2, 3, 4, 5, 7, 16, 127, 499, 500, 503, 2048)) {
            for (seed in longArrayOf(0, -1, java.lang.Long.MIN_VALUE, java.lang.Long.MAX_VALUE, 123456789L)) {
                val actual = IntArray(length)
                val expected = ArrayList<Int>()
                for (i in 0 until length) { actual[i] = 100 + i * 17
                    expected.add(actual[i]) }
                Collections.shuffle(expected, Random(seed))
                val last = if (length > 0) expected.get(0) else -1
                if (length > 1) Collections.swap(expected, 0, length - 1)
                WallpaperDeck.shuffle(actual, seed, last)
                for (i in 0 until length) check(expected.get(i) == actual[i])
            }
        }
        if (NativeCore.READY) {
            check(!WallpaperDeck.shuffle0(null, 0, -1))
            check(!WallpaperDeck.shuffle0(IntArray(65537), 0, -1))
        }
    }

    private fun thumbnails() {
        val worker = ArrayDeque<Runnable>()
        val ui = ArrayDeque<Runnable>()
        val jobs = ThumbnailJobs(java.util.concurrent.Executor({ worker.add(it) }), java.util.concurrent.Executor({ ui.add(it) }))
        val published = ArrayList<String>()
        jobs.submit<MutableList<String>, Any>(
            published,
            { throw AssertionError("obsolete decode") },
            { view, result -> throw AssertionError("obsolete result") }
        )
        jobs.advance()
        worker.remove().run()
        check(ui.isEmpty())
        jobs.submit<MutableList<String>, String>(published, { "before" }, java.util.function.BiConsumer<MutableList<String>, String>({ obj, p -> obj.add(p) }))
        worker.remove().run()
        jobs.advance()
        ui.remove().run()
        check(published.isEmpty())
        jobs.submit<MutableList<String>, String>(published, {
            jobs.advance()
            "during"
        }, java.util.function.BiConsumer<MutableList<String>, String>({ obj, p -> obj.add(p) }))
        worker.remove().run()
        check(ui.isEmpty())
        jobs.submit<MutableList<String>, String>(published, { "current" }, java.util.function.BiConsumer<MutableList<String>, String>({ obj, p -> obj.add(p) }))
        worker.remove().run()
        ui.remove().run()
        check(published == listOf<String>("current"))
        val executor = ThumbnailJobs.decoders()
        check(executor.getMaximumPoolSize() == 2 && executor.allowsCoreThreadTimeOut())
        executor.shutdown()
        val graphics = ThumbnailJobs.graphics()
        check(graphics.getMaximumPoolSize() == 1 && graphics.allowsCoreThreadTimeOut())
        check(graphics.getKeepAliveTime(java.util.concurrent.TimeUnit.SECONDS) == 90L)
        graphics.shutdown()
    }

    @Throws(Exception::class)
    private fun gallery(parent: File) {
        val root = Files.createTempDirectory(parent.toPath(), "walls-").toFile()
        val created = ArrayList<File>()
        try {
            rotation(root, emptyList<File>())
            for (path in arrayOf<String>("A.JPG", ".hidden.jpg", "cat.PnG", "pic.webp", "день", "день/1.jpeg", "день/more", "день/more/2.png", "день/.x.jpg", "день/пейзаж 🎬.JPEG", "test.ico", "a", "a.JPGx")) {
                val f = File(root, path)
                if (path == "день" || path.endsWith("more"))
                    check(f.mkdir())
                else
                    check(f.createNewFile())
                created.add(f)
                if (created.size == 1) rotation(root, created)
            }
            val reference = ArrayList<File>()
            check(WallpaperFiles.scanFallback(root, false, reference) == 4)
            check(WallpaperFiles.count(root, false) == 4)
            check(WallpaperFiles.count(root, true) == 1)
            check(WallpaperFiles.list(root) == reference)
            check((WallpaperDeck.open(root)!!.packedBytes() > 0) == NativeCore.READY)
            rotation(root, reference)
            check(WallpaperFiles.list(null).isEmpty())
            if ("Dalvik" != System.getProperty("java.vm.name")) {
                val link = File(root, "alias.jpg")
                Files.createSymbolicLink(link.toPath(), created.get(0).toPath())
                created.add(link)
                check(WallpaperFiles.count(root, false) == 5)
                check(WallpaperDeck.open(root)!!.packedBytes() == -1)
                check(link.delete())
                created.remove(link)
                for (i in 0..500) {
                    val f = File(root, "день/" + i + ".jpg")
                    check(f.createNewFile())
                    created.add(f)
                }
                reference.clear()
                check(WallpaperFiles.scanFallback(root, false, reference) == WallpaperFiles.count(root, false))
                check(WallpaperFiles.list(root) == reference)
                rotation(root, reference)
                val bytes = WallpaperDeck.open(root)!!.packedBytes()
                if (NativeCore.READY) check(bytes > 0 && bytes < 24 * reference.size)
                println("Wallpaper entries=" + reference.size + " packedBytes=" + bytes)
            }
        } finally
        {
            Collections.reverse(created)
            for (f in created) check(f.delete())
            check(root.delete())
        }
    }

    @Throws(Exception::class)
    @JvmStatic
    fun main(args: Array<String>) {
        check(NativeCore.READY == (args.size == 0 || args[0] != "fallback"))
        blocks()
        imageHeader()
        pickerIcons()
        shuffle()
        thumbnails()
        gallery(File(if (args.size < 2) System.getProperty("java.io.tmpdir") else args[1]))
        println("Buffers and wallpapers checks=" + count + " native=" + NativeCore.READY)
    }
}
