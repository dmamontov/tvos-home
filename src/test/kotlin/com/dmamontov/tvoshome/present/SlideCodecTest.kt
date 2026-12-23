package com.dmamontov.tvoshome.present

import com.dmamontov.tvoshome.NativeCore
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.nio.charset.StandardCharsets
import java.util.ArrayList
import java.util.Arrays
import java.util.Collections

object SlideCodecTest {
    private var checks: Int = 0

    private fun check(ok: Boolean) {
        if (!ok) throw AssertionError("slide " + checks)
        ++checks
    }

    private fun one(i: Int): Model.Slide {
        val s = Model.Slide("id\"" + i + "/Пример 🎬")
        s.type = if (i % 3 == 0) "image" else if (i % 3 == 1) "video" else "webpage"
        s.fitMode = if (i % 4 == 0) "cover" else if (i % 4 == 1) "fill" else "contain"
        s.durationSec = i - 2
        s.mediaId = if ("webpage" == s.type) null else "abc" + i
        s.url = if (s.mediaId == null) "https://example.invalid/?a=🎬&b=" + i else null
        s.muted = (i and 1) != 0
        s.loop = (i and 2) != 0
        s.webpageAutoScroll = (i and 4) != 0
        s.enabled = (i and 8) != 0
        s.webpageScrollPauseSec = i * 5
        s.webpageScrollSpeedPxPerSec = i * 11
        s.order = 5 - i % 11
        return s
    }

    @Throws(Exception::class)
    private fun sameJson(actual: ByteArray, expected: JSONObject) {
        val text = String(actual, StandardCharsets.UTF_8)
        if ("Dalvik" == System.getProperty("java.vm.name")) check(text == expected.toString())
        // The desktop org.json implementation uses a different map order.
        compare(JSONObject(text), expected)
    }

    @Throws(Exception::class)
    private fun compare(a: Any, b: Any) {
        if (b is JSONObject) {
            val x = a as JSONObject
            val y = b as JSONObject
            check(x.length() == y.length())
            val keys = y.keys()
            while (keys.hasNext()) {
                val name = keys.next() as String
                compare(x.get(name), y.get(name))
            }
        } else if (b is JSONArray) {
            val x = a as JSONArray
            val y = b as JSONArray
            check(x.length() == y.length())
            for (i in 0 until x.length()) compare(x.get(i), y.get(i))
        } else if (b is Number) {
            check(a is Number && a.toString() == b.toString())
        } else
            check(b == a)
    }

    @Throws(Exception::class)
    private fun browser() {
        val status = Model.Status()
        for (state in arrayOf<String?>("idle", "playing", "paused", null, "error")) {
            status.state = state
            sameJson(PresentationWire.playback(status)!!, JSONObject().put("playback", status.toJson()))
            status.available = false
            status.playlistId = "a/\"б"
            status.playlistName = "Кино 🎥"
            status.slideId = "x"
            status.slideType = Model.WEBPAGE
            status.slideCount = 17
            status.slideIndex = 12
            status.mediaName = "\n\r\b\\"
            status.url = "https://example.invalid/фильм"
            status.error = "нет\nответа"
        }
        val p = Model.Playlist()
        p.name = "Default"
        p.id = "test"
        p.createdAt = java.lang.Long.MIN_VALUE
        p.updatedAt = java.lang.Long.MAX_VALUE
        for (n in 0..65) {
            if (n > 0) p.slides = p.slides + one(n)
            if (n != 0 && n != 1 && n != 7 && n != 32 && n != 33 && n != 65) continue
            p.active = n % 2 != 0
            sameJson(PresentationWire.playlist(p, false)!!, JSONObject().put("playlist", p.toJson()))
            sameJson(
                PresentationWire.playlist(p, true)!!,
                JSONObject().put("playlists", JSONArray().put(p.toJson()))
            )
            val active = ArrayList<Model.Slide>()
            for (s in Model.sortedByOrder(p.slides)) if (s.enabled) active.add(s)
            check(Model.playable(p.slides) == active)
        }
        for (n in intArrayOf(0, 1, 31, 32, 33, 64, 65, 98)) {
            val list = PresentationWire.MediaList()
            val reference = JSONArray()
            for (i in 0 until n) {
                val m = Model.Media()
                m.id = "id" + i
                m.fileName = "🎞/" + i
                m.displayName = if (i == 34) String(CharArray(8400)).replace('\u0000', 'Ж') else "a\n\"b" + i
                m.mimeType = if (i == 0) null else "image/png"
                m.sizeBytes = java.lang.Long.MAX_VALUE - i
                m.createdAt = java.lang.Long.MIN_VALUE + i
                reference.put(m.toJson())
                list.add(m.id!!, m.fileName!!, m.displayName!!, m.mimeType, m.sizeBytes, m.createdAt)
            }
            val length = list.finish()
            val out = ByteArrayOutputStream()
            list.writeTo(out)
            check(out.size().toLong() == length)
            sameJson(out.toByteArray(), JSONObject().put("media", reference))
        }
        if (NativeCore.READY) {
            check(PresentationWire.playback0(true, 1, 2, arrayOfNulls<String>(8)) != null)
            check(PresentationWire.playback0(false, 0, 0, arrayOfNulls<String>(7)) == null)
            check(PresentationWire.media0(LongArray(2), arrayOfNulls<String>(4), 1, false) != null)
            check(PresentationWire.media0(LongArray(2), arrayOfNulls<String>(3), 1, false) == null)
            check(PresentationWire.media0(LongArray(66), arrayOfNulls<String>(132), 33, false) == null)
            check(PresentationWire.playlist0(IntArray(0), arrayOfNulls<String>(0), "x", "y", 1, 2, true, false) != null)
        }
    }

    @Throws(Exception::class)
    private fun validation() {
        val items = ArrayList<Model.Slide>()
        for (i in 0..64) {
            val s = one(i)
            s.id = if (i % 4 < 2) "Aa" else "BB"
            s.mediaId = if (i % 2 == 0) " \r\n" else "m"
            s.url = if (i % 2 == 0) "https://a" else "file:x"
            s.durationSec = intArrayOf(0, 1, 86400, 86401)[i % 4]
            s.webpageScrollSpeedPxPerSec = intArrayOf(4, 5, 1000, 1001)[i % 4]
            s.webpageScrollPauseSec = intArrayOf(-1, 0, 300, 301)[i % 4]
            items.add(s)
            if (NativeCore.READY) check((SlideCodec.issues(items) != null) == (i < 64))
            check(Model.validate("", items) == Model.validate("", items, null))
        }
        val edit = Model.PlaylistEdit(
            JSONObject(
                (
                    "{\"slides\":[" +
                        "{\"id\":\"x\",\"type\":\"video\",\"mediaId\":\"m\",\"order\":-10}," +
                        "{\"id\":\"x\",\"type\":\"webpage\",\"url\":\"bad\",\"durationSec\":0}]}"
                    )
            )
        )
        check(edit.slides.get(0).order == 0 && edit.slides.get(1).order == 1)
        check(
            edit.errors == Arrays.asList<String>(
                "Slide 2 has a duplicate id",
                "Slide 2 duration must be between 1 second and 24 hours",
                "Slide 2 webpage URL must start with http:// or https://"
            )
        )
    }

    private fun uploads() {
        for (input in arrayOf<String?>(null, "", "  ", " Пример 🎬.MP4 ", "dir/foo\\x.3Gpp", "with tabs\t.a-b c", "a...jpg", "test.jpeg   ", "x.png", ".gif", "a.WEBP", "clip.M4V", "clip.WebM", "clip.mkv", "clip.MOV", "clip.avi", "clip.m_p4", "x.123456789012", "x.1234567890123", String(CharArray(4100)).replace('\u0000', 's'))) {
            for (mime in arrayOf<String?>(null, "  ", "image/vnd.test")) {
                val file = Model.Media()
                file.id = "abc-123"
                PresentationWire.name(file, input, mime)
                val original = Repo.sanitizeDisplayName(input)
                check(original == file.displayName)
                check(Repo.storedFileName(file.id, original) == file.fileName)
                check((if (mime == null || mime.trim({ it <= ' ' }).isEmpty()) Repo.guessMime(original) else mime) == file.mimeType)
            }
        }
        if (!NativeCore.READY) return
        for (disp in arrayOf<String>("Content-Disposition: form-data; name=\"file\"; filename=\"Ф🎞.jpg\"", "content-DISPOSITION: a;name=\"x\";filename=\"\"", "Content-Disposition: a;name=\"x\"; name=\"preferred\";filename=\"unclosed", "Content-Disposition: form-data")) {
            val raw = "\r\nContent-Disposition: a; name=\"old\"\r\n" + disp + "\r\nContent-Type: image/png"
            val spans = PresentationWire.fields0(raw)
            check(spans != -1L)
            check(AdminServer.Multipart.param(disp, "name") == PresentationWire.field(raw, (spans.ushr(32)).toInt()))
            check(AdminServer.Multipart.param(disp, "filename") == PresentationWire.field(raw, spans.toInt()))
        }
        check(PresentationWire.fields0("Content-Type: video/mp4") == 0L)
        check(PresentationWire.fields0(String(CharArray(65535))) == -1L)
    }

    private fun scroll() {
        val scroll = PageScroll()
        check(scroll.script(40) === scroll.script(40))
        check(scroll.script(1000) === scroll.script(1100))
        val normal = "{\"y\":5.5,\"max\":100,\"viewport\":20,\"moved\":true,\"done\":false}"
        val stalled = normal.replace("true", "false")
        for (pause in intArrayOf(-1, 0, 3, 300, 301)) {
            val state = doubleArrayOf(4.25, 0.0, 0.0)
            scroll.reset(5)
            for (i in 0..12) {
                val reply = if (i == 0) normal else stalled
                val expected = PageScroll.stepFallback(state, reply, 5, 10, pause)
                check(scroll.step(reply, 5, 10, pause) == expected)
                check(
                    (
                        expected == (
                            if (i == 0)
                                PageScroll.pauseMs(pause)
                            else if (i == 12) PageScroll.pauseMs(pause).inv() else 80
                            )
                        )
                )
            }
            for (reply in arrayOf<String?>(null, "", "bad", "{}", normal.replace("5.5", "1e3"), normal.replace("100", "1"), normal.replace("false", "true"))) {
                check((scroll.step(reply, 5, Integer.MAX_VALUE, pause) == PageScroll.stepFallback(state, reply, 5, Integer.MAX_VALUE, pause)))
            }
        }
        if (NativeCore.READY) {
            val state = doubleArrayOf(1.0, 0.0, 0.0)
            check(PageScroll.step0(state, normal, 10, 2) == 2000L)
            check(Arrays.equals(state, doubleArrayOf(22.5, 5.5, 0.0)))
            check(PageScroll.step0(state, normal + "x", 10, 2) == java.lang.Long.MIN_VALUE)
            check(Arrays.equals(state, doubleArrayOf(22.5, 5.5, 0.0)))
            check(PageScroll.step0(DoubleArray(2), normal, 10, 2) == java.lang.Long.MIN_VALUE)
        }
    }

    @Throws(Exception::class)
    @JvmStatic
    fun main(args: Array<String>) {
        check(NativeCore.READY == (args.size == 0 || "fallback" != args[0]))
        browser()
        validation()
        scroll()
        uploads()
        val input = ArrayList<Model.Slide>()
        for (i in 0..65) {
            if (i != 0) input.add(one(i))
            val sorted = Model.sortedByOrder(input)
            val encoded = Model.slidesToJson(input)
            val reference = Model.slidesFallback(sorted)
            if (System.getProperty("java.vm.name", "") == "Dalvik") check(encoded == reference)
            check(Model.slidesFallback(Model.readFallback(encoded)) == reference)
            check(Model.slidesFallback(Model.slidesFromJson(Model.slidesFallback(input))!!) == reference)
            check(Model.orderedView(sorted) === sorted)
            check(Model.orderedView(input) == sorted)
            if (NativeCore.READY) {
                if (i <= 16) check(SlideCodec.write(sorted) != null)
                if (i > 32) check(SlideCodec.write(sorted) == null)
                check((SlideCodec.read(encoded!!) != null) == (i <= 64))
            }
        }
        val legacy = "[{\"type\":\" IMAGE \",\"id\":\"stored-id\",\"fitMode\":\"FILL\"}]"
        check(SlideCodec.read(legacy) == null)
        val s = Model.slidesFromJson(legacy)!!.get(0)
        check("stored-id" == s.id && s.durationSec == 10 && s.fitMode == "fill")
        check(!Model.slidesFromJson("[{\"type\":\"video\"}]")!!.get(0).id.isEmpty())
        val complete = Model.slidesToJson(listOf<Model.Slide>(one(2)))
        check(SlideCodec.read(complete + "junk") == null)
        check(SlideCodec.read(complete!!.substring(0, complete.length - 1) + ",{}]") == null)
        check(SlideCodec.read(complete.replace("\"mediaId\":null", "\"mediaId\":\" \"")) == null)
        println("Playlist codec checks=" + checks + " native=" + NativeCore.READY)
    }
}
