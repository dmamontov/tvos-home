package com.dmamontov.tvoshome

import java.io.ByteArrayInputStream
import java.nio.charset.StandardCharsets
import java.util.ArrayList
import java.util.Arrays
import java.util.Locale

object SearchRemoteTest {
    private var checks: Int = 0

    private val DEVICE: Boolean = "Dalvik" == System.getProperty("java.vm.name")
    private val SPLIT: java.util.regex.Pattern = java.util.regex.Pattern.compile("[^\\p{L}\\p{N}]+")
    private fun check(ok: Boolean) {
        if (!ok) throw AssertionError("search/remote " + checks)
        ++checks
    }

    private fun norm(s: String): String {
        val low = s.lowercase(Locale.ROOT)
        val out = StringBuilder()
        for (i in 0 until low.length)
            if (Character.isLetterOrDigit(low[i])) out.append(low[i])
        return out.toString()
    }

    private fun original(name: String, keywords: String?, query: String): Int {
        val n = name.lowercase(Locale.ROOT)
        if (n.startsWith(query) || norm(n).startsWith(norm(query))) return 0
        for (w in SPLIT.split(n)) if (!w.isEmpty() && w.startsWith(query)) return 1
        if (norm(n).contains(norm(query)) && norm(query).length >= 2) return 2
        if (keywords != null) for (k in keywords.split((" ").toRegex()).dropLastWhile({ it.isEmpty() }).toTypedArray()) if (k.startsWith(query)) return 3
        return -1
    }

    private fun search() {
        val index = LocalSearch()
        val titles = arrayOf<String>("Movie 2", "TV Live", "Телевизор", "Ёжик", "Sony LIV", "HDMI 2", "HBO", "UHD Films", "Онлайн-ТВ", "A.B.C.", "Music", "123", "Плеер", "Son filmi", "app XYZ", "Авто 24")
        val extra = arrayOf<String>("Test 🎬", "Привет!", "東京", "Çocuk", "ıİ", "音楽", "한글", "एप्लिकेशन")
        for (count in intArrayOf(67, 7, 104, 2, 0, 31, 2101, 12)) {
            if (DEVICE && count != 67 && count != 104 && count != 7) continue
            index.reset(count)
            val names = arrayOfNulls<String>(count)
            val terms = arrayOfNulls<String>(count)
            val actions = count * 4 / 5
            for (i in 0 until count) {
                names[i] = if (count == 104 && i % 3 == 0) extra[i % extra.size] else titles[i % titles.size]
                terms[i] = if (i >= actions) "settings музыка app" else if (i % 3 == 0) "hdmi tv вход" else null
                index.add(names[i], terms[i], i)
            }
            for (q in arrayOf<String>("", " ", "app", "вход", " TV", "tv li", "Ё", "оН", "tv", "a.", "123", "li", "Music", "m", "а", "🎬", "ТВ", "東京", ".", "Í", "so", "b", "C")) {
                if (count > 2048 && q != "а") continue
                if (DEVICE && !Arrays.asList<String>(" TV", "tv li", "Ё", "а", "東京", ".", "123").contains(q)) continue
                val query = q.lowercase(Locale.ROOT).trim({ it <= ' ' })
                val expected = ArrayList<Int>()
                val scores = IntArray(count)
                run({
                    var i = 0
                    while (i < count && !query.isEmpty()) {
                        val score = original(names[i]!!, terms[i], query)
                        if (score < 0) {
                            ++i
                            continue
                        }
                        scores[i] = score + (if (i >= actions) 1 else 0)
                        expected.add(i)
                        ++i
                    }
                })
                expected.sortWith({ x, y -> Integer.compare(scores[x], scores[y]) })
                val n = index.find(q, actions)
                check(n == Math.min(14, expected.size))
                for (i in 0 until n) check(expected.get(i) == index.result(i))
            }
        }
        val big = CharArray(550)
        Arrays.fill(big, 'q')
        index.reset(1)
        index.add(String(big), null, 1)
        check(index.find(String(big, 0, 300), 1) == 1)
        index.reset(0)
        check(index.size == 0)
        for (name in arrayOf<String>("Music", "Radio", "Music")) {
            index.reset(1)
            index.add(name, null, name)
            check(index.find("music", 1) == (if (name == "Music") 1 else 0))
        }
    }

    private fun unicode() {
        val words = arrayOf<String>("x Ⅷa", "ℂtv", "Ⅷa", "界abc", "P 東京", "мир! İstanbul", "x²a", "abc📺tv", "a\u0301bc", "x 𐐨a", "x𐐨a", "Привет мир", "δ TV", "x 𝟠a", "𐐨abc", "a😀b", "ёжик", "E Çocuk", "मेरा टीवी", "映画ニュース", "x²a³b", "ϐab", "a\u0000b", "x ⁕abcd", "تلفزيون اليوم", "q\ud800a")
        val terms = "東京 вход ⅷa hdmi дитя"
        val index = LocalSearch()
        var row = 0
        while (row < words.size) {
            val s = words[row]
            check(norm(s) == Search.norm(s))
            index.reset(6)
            // Interleave fixed matches of every rank to check ordering even for one character.
            for (input in arrayOf<String>("東京", "abc", "ab", "a", "𐐨a", "Ⅷa", "²a", "i", "Ço", "tv", "ट", "мир", "ёж", "📺", "主", "a\u0301", "b", "الي", "𝟠a", "x")) {
                if (DEVICE && input.length < 2) continue
                val q = input.lowercase(Locale.ROOT)
                val labels = arrayOf<String>(s, q, "p " + q, "bb" + q, "other", s)
                index.reset(labels.size)
                val expected = ArrayList<Int>()
                val rank = IntArray(labels.size)
                for (j in labels.indices) {
                    val term = if (j == 4) q else terms
                    index.add(labels[j], term, j)
                    rank[j] = original(labels[j], term, q)
                    if (rank[j] >= 0) {
                        if (j == 5) rank[j]++
                        expected.add(j)
                    }
                }
                expected.sortWith({ x, y -> Integer.compare(rank[x], rank[y]) })
                val count = index.find(input, 5)
                check(count == expected.size)
                for (i in 0 until count) check(index.result(i) == expected.get(i))
            }
            row += if (DEVICE) 3 else 1
        }
        if (NativeCore.READY) {
            val table = charArrayOf(0x8003.toChar(), 0.toChar(), 'x', ' ', '東', 0x33.toChar())
            val winners = IntArray(14)
            val partial = ByteArray(1)
            check(NativeCore.search(table, 6, 1, "東", charArrayOf(3.toChar()), 1, winners, partial) == 1)
            check(NativeCore.search(table, 6, 1, "東", CharArray(0), 1, winners, partial) == -1)
            check(NativeCore.search(table, 5, 1, "東", charArrayOf(3.toChar()), 1, winners, partial) == -1)
        }
        index.reset(0)
        check(index.size == 0)
    }

    private fun windows() {
        // One or both header units, a label, its terms or the Unicode
        // categories straddle the end of the 2048-unit JNI window.
        val name = CharArray(512)
        val terms = CharArray(512)
        Arrays.fill(name, 'x')
        Arrays.fill(terms, 'y')
        val full = String(name)
        val keywords = String(terms)
        name[511] = '東'
        val mixed = String(name)
        val local = LocalSearch()
        for (cut in intArrayOf(0, 1, 2, 3, 510, 511, 512, 513, 514, 900, 1025, 1026, 1089)) {
            val size = 2048 - cut - 4
            val first = Math.min(1024, size)
            val second = size - first
            val label = Math.min(512, second)
            local.reset(5)
            local.add(full, keywords.substring(0, first - 512), 0)
            local.add(full.substring(0, label), keywords.substring(0, second - label), 1)
            local.add(mixed, keywords, 2)
            local.add("東", null, 3)
            local.add("tv guide", "hdmi", 4)
            check(local.find("東", 4) == 1 && local.result(0) == 3)
            check(local.find("x東", 4) == 1 && local.result(0) == 2)
            check(local.find("hdmi", 4) == 1 && local.result(0) == 4)
        }
    }

    private fun input(data: String, block: Int): ByteArrayInputStream {
        return object : ByteArrayInputStream(data.toByteArray(StandardCharsets.UTF_8)) {
            public override fun read(out: ByteArray, offset: Int, len: Int): Int {
                return super.read(out, offset, Math.min(block, len))
            }
        }
    }

    @Throws(Exception::class)
    private fun reader() {
        val start = "Audio event log: volume changes"
        val line = " adjustSuggestedStreamVolume dir:ADJUST_RAISE from android/WindowManager"
        val a = "Тест 🎬" + line
        val b = "ТВ 2" + line
        val longText = CharArray(9055)
        Arrays.fill(longText, 'x')
        val r = VolumeReader()
        val ascii = start + "\n1" + line + "\n2" + line + "\n"
        r.read(input(ascii, 4096), false)
        val older = r.previous
        val newer = r.last
        check(r.read(input("KeyDowns: 0 keys", 5), true) == 0)
        r.read(input(ascii, 3), false)
        check(older == r.previous && newer == r.last)
        if (NativeCore.READY) check(older === r.previous && newer === r.last)
        r.read(input(start + "\n2" + line + "\n3" + line, 4096), false)
        check(newer == r.previous && ("3" + line) == r.last)
        if (NativeCore.READY) check(newer === r.previous)
        for (sep in arrayOf<String>("\r", "\n", "\r\n")) {
            val data = arrayOf(a, start, "first" + line, a, "other", b, "Events log: end", a).joinToString(sep)
            val keys = arrayOf("test", " KeyDowns: 0 keys currently down", "Input Dispatcher State:", "KeyDowns: 1 ").joinToString(sep)
            for (block in 1..128) {
                if (DEVICE && block > 4 && block % 31 != 0) continue
                r.read(input(data, block), false)
                check(a == r.previous && b == r.last)
                check(r.read(input(keys, block), true) == 0)
                check(r.read(input("no keys", block), true) == -1)
                check(r.read(input("KeyDowns: 1", block), true) == 1)
                r.read(input(start + sep + b, block), false)
                check(r.previous == null && b == r.last)
                r.read(input(a, block), false)
                check(r.previous == null && r.last == null)
            }
            val huge = String(longText)
            r.read(input(start + sep + a + sep + huge + b, 1024), false)
            check(a == r.previous && (huge + b) == r.last)
            check(r.read(input(huge + "KeyDowns: 15", 2048), true) == 1)
            check(r.read(input("KeyDowns: 0 " + sep + huge, 127), true) == 0)
        }
    }

    private fun reference(standard: Boolean, held: Boolean, single: Boolean, dir: Int, kd: Int): Int {
        if (standard) {
            if (dir != 0 && (kd == 1 || (kd == -1 && !held && single))) return VolumeReader.DOWN
            return if (held) VolumeReader.UP else VolumeReader.IGNORE
        }
        if (dir == 0 || kd == 0) {
            if (held) return VolumeReader.UP
            return if (dir != 0) VolumeReader.PULSE_220 else VolumeReader.IGNORE
        }
        if (kd == 1) return if (held) VolumeReader.HOLD else VolumeReader.DOWN
        if (held) return VolumeReader.UP
        return if (single) VolumeReader.DOWN else VolumeReader.PULSE_250
    }

    private fun keys() {
        for (bits in 0..7) {
            val standard = (bits and 1) != 0
            val held = (bits and 2) != 0
            val single = (bits and 4) != 0
            for (dir in -1..1)
                for (kd in -1..1)
                    check(VolumeReader.event(standard, held, single, dir, kd) == reference(standard, held, single, dir, kd))
            val max = if (bits == 0) 0 else 32 - Integer.numberOfLeadingZeros(bits)
            for (count in 1..3) {
                var target = count
                while (target > 0 && (bits and (1 shl (target - 1))) == 0) target--
                check(RemoteTaps.tap(bits, count, true) == target)
                check(RemoteTaps.tap(bits, count, false) == (if (count >= max) target else -count))
                val back = if (bits != 0 && target == 0) RemoteTaps.NORMAL_BACK else target
                check(RemoteTaps.back(bits, count, true, false) == back)
                check(RemoteTaps.back(bits, count, false, false) == if (count < max) -count else back)
                check(RemoteTaps.back(bits, count, false, true) == if (bits == 0) 0 else RemoteTaps.HELD_BACK)
            }
        }
        check(RemoteTaps.back(8, 1, true, false) == 0)
        check(RemoteTaps.back(1, 4, false, true) == 0)
        check(RemoteTaps.mappingKey(231, false) == 219)
        check(RemoteTaps.mappingKey(231, true) == 231)
        for (source in 1..3) {
            check(RemoteTaps.assistantTap(source, 0, 0))
            check(!RemoteTaps.assistantTap(source, source, 40))
            check(RemoteTaps.assistantTap(source, source, 120))
            val other = source % 3 + 1
            check(!RemoteTaps.assistantTap(source, other, 295))
            check(RemoteTaps.assistantTap(source, other, 300))
        }
        check(!RemoteTaps.assistantTap(0, 1, 350))
        for (focus in -1..4) for (age in listOf(-1L, 0L, 239L, 240L, 3199L, 3200L))
            for (attempts in -1..3) for (quiet in listOf(-1L, 0L, 499L, 500L))
                for (busy in listOf(true, false)) for (returned in listOf(true, false)) {
                    val step = RemoteTaps.assistStep(focus, age, attempts, returned, quiet, busy)
                    val valid = focus in 0..2 && age in 0L..3199L && attempts in 0..2 && quiet in 0L..age
                    check((step < 0) == !valid)
                    val canClose = attempts == 0 || (attempts == 1 && returned)
                    check((step == RemoteTaps.ASSIST_DISMISS) == (valid && focus == 2 && canClose && (busy || age >= 240L)))
                    check((step == RemoteTaps.ASSIST_READY) == (valid && attempts > 0 && focus == 1 && quiet >= 500L && !busy))
                }
        // A returning panel resets the quiet period. Never send Back twice to the same visible window.
        check(RemoteTaps.assistStep(2, 90, 0, false, 0, false) == RemoteTaps.ASSIST_WAIT)
        check(RemoteTaps.assistStep(2, 150, 0, false, 0, true) == RemoteTaps.ASSIST_DISMISS)
        check(RemoteTaps.assistStep(2, 230, 1, false, 0, true) == RemoteTaps.ASSIST_WAIT)
        check(RemoteTaps.assistStep(1, 340, 1, true, 0, true) == RemoteTaps.ASSIST_WAIT)
        check(RemoteTaps.assistStep(2, 490, 1, true, 0, true) == RemoteTaps.ASSIST_DISMISS)
        check(RemoteTaps.assistStep(1, 1030, 2, true, 450, false) == RemoteTaps.ASSIST_WAIT)
        check(RemoteTaps.assistStep(1, 1080, 2, true, 500, false) == RemoteTaps.ASSIST_READY)
        for (key in intArrayOf(219, 84, 4, 3, 0, 24, 999)) check(RemoteTaps.mappingKey(key, false) == key)
    }

    private fun catalog() {
        check(CatalogRank.caption("Матрица (1999)", "1999") == "Матрица · 1999")
        check(CatalogRank.caption("Матрица · 1999", "1999") == "Матрица · 1999")
        check(CatalogRank.caption("1984", "1984") == "1984")
        check(CatalogRank.caption("Матрица", "") == "Матрица")
        fun item(name: String, year: String = "", image: Boolean = true) =
            AppCatalogs.Hit(name, year, if (image) "https://example.org/art" else "", "", null, null, null)
        val first = item("Матрица", "1999", false)
        val cover = item("Матрица", "1999")
        val other = item("Матрица", "2021")
        val sequel = item("Матрица. Перезагрузка")
        val extra = item("Создание фильма Матрица")
        check(CatalogRank.select(listOf(extra, sequel, first, other, cover), "матрица") ==
            listOf(other, cover, sequel, extra))
        check(CatalogRank.select(emptyList(), "test").isEmpty())
        val random = java.util.Random(186)
        repeat(300) {
            val input = List(random.nextInt(13)) {
                item(listOf("A", "AB", "B", "C")[random.nextInt(4)], random.nextInt(3).toString(), random.nextBoolean())
            }
            val expected = input.sortedWith(compareBy<AppCatalogs.Hit>(
                { if (it.title == "A") 0 else if (it.title == "AB") 1 else 2 },
                { it.poster.isEmpty() })).distinctBy { it.title to it.year }.take(6)
            check(CatalogRank.select(input, "a") == expected)
        }
    }

    private fun timing() {
        val sequence = VolumeSequence()
        val cancel = VolumeSequence.CANCEL
        val step = VolumeSequence.STEP
        check(sequence.change(1, 1, true, false, 5000) == (cancel or 320))
        check(sequence.change(1, 1, true, true, 5050) == 0)
        check(sequence.change(4, 0, false, false, 9500) == (step or 85))
        check(sequence.change(4, 0, false, false, 9501) == 0 && sequence.direction() == 0)
        check(sequence.change(2, -1, true, false, 10000) == (cancel or 280))
        check(sequence.change(2, -1, false, false, 10109) == cancel)
        sequence.stepped(10170)
        check(sequence.change(2, -1, true, false, 10239) == (cancel or 85))
        check(sequence.change(2, -1, true, true, 10240) == (cancel or step or 85))
        sequence.active(13500)
        check(sequence.change(4, 0, false, false, 18000) == (step or 85))
        sequence.cancel()
        check(sequence.change(4, 0, false, false, 18001) == 0)
        check(sequence.change(3, 1, true, false, 18200) == (cancel or step or 85))
        check(sequence.change(3, 1, true, false, 18250) == 0)
        check(sequence.change(3, 1, false, false, 18300) == cancel)
        val poll = VolumePoll()
        check(poll.next(false, 1, 1, false, 100, false) == VolumePoll.PRESS)
        check(poll.next(false, 0, 0, false, 145, true) == VolumePoll.NONE && poll.held())
        check(poll.next(false, 0, -1, false, 190, true) == VolumePoll.NONE && poll.held())
        check(poll.next(false, 0, 0, false, 235, true) == VolumePoll.RELEASE && !poll.held())
        check(poll.next(false, -1, 0, false, 270, false) == VolumePoll.NONE)
        check(poll.next(false, -1, 0, false, 490, false) == VolumePoll.NONE)
        check(poll.next(false, -1, 0, false, 709, false) == VolumePoll.BOOST)
        check(poll.next(false, -1, -1, false, 959, false) == VolumePoll.NONE)
        check(poll.next(false, -1, -1, false, 1208, false) == VolumePoll.BOOST)
        if (!NativeCore.READY) return
        check(VolumeSequence.transition(LongArray(6), 1, 1, true, false, 1) == -1)
        check(VolumePoll.update(LongArray(3), true, 1, 1, true, 1, false) == -1)
        val random = java.util.Random(123)
        val state = longArrayOf(0, 0, 0, 0, 0, 999, 0)
        val expected = state.clone()
        val watch = LongArray(4)
        val javaWatch = watch.clone()
        var now: Long = 0
        for (i in 0 until (if (DEVICE) 2200 else 50000)) {
            val dir = random.nextInt(3) - 1
            val src = 1 + random.nextInt(4)
            val key = random.nextInt(3) - 1
            val down = random.nextBoolean()
            val repeat = random.nextBoolean()
            val mode = random.nextBoolean()
            now += random.nextInt(if (i % 12 == 0) 5000 else 215).toLong()
            val command = VolumeSequence.transition(state, src, dir, down, repeat, now)
            check(command == VolumeSequence.changeFallback(expected, src, dir, down, repeat, now))
            check(Arrays.equals(state, expected))
            if ((command and step) != 0) {
                expected[6] = now
                state[6] = expected[6]
            }
            val action = VolumePoll.update(watch, mode, dir, key, down, now, repeat)
            check(action == VolumePoll.nextFallback(javaWatch, mode, dir, key, down, now, repeat))
            check(Arrays.equals(watch, javaWatch))
        }
    }

    @Throws(Exception::class)
    @JvmStatic
    fun main(args: Array<String>) {
        check(NativeCore.READY == (args.size == 0))
        println("Testing catalog native=" + NativeCore.READY)
        search()
        catalog()
        unicode()
        windows()
        println("Testing volume reader after " + checks)
        reader()
        keys()
        timing()
        println("Search and remote checks=" + checks + " native=" + NativeCore.READY)
    }
}
