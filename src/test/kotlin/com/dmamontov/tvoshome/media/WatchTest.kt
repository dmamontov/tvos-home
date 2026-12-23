package com.dmamontov.tvoshome

import java.util.Arrays
import java.util.Random

object WatchTest {
    private var checks: Int = 0
    private fun check(ok: Boolean) {
        if (!ok) throw AssertionError("watch check " + checks)
        checks++
    }

    private fun row(key: String, pkg: String, ts: Long): String {
        return (
            "{\"key\":\"" + key + "\",\"pkg\":\"" + pkg + "\",\"title\":\"Привет 🎬\"," +
                "\"sub\":\"\",\"art\":\"\\/\",\"link\":\"}\",\"dur\":1000,\"pos\":-1,\"ts\":" + ts + "}"
            )
    }

    private fun index() {
        val a = row("A\\/\\u0431\\\"\\\\\\t", "com.hbo.hbonow", 200)
        val b = row("a", "com.wbd.stream", 199)
        val c = row("a", "other", 123)
        val raw = "[" + a + "," + b + "," + c + "]"
        val entries = WatchRules.index(raw, "A/б\"\\\t", "com.wbd.stream", 200)
        check(entries!!.size == 9)
        check(entries[2] == 1 && entries[5] == 2 && entries[8] == 6)
        check(raw.substring(entries[3], entries[4]) == b)
        check(raw.substring(entries[6], entries[7]) == c)
        check(WatchRules.index("[]", "", null, 0)!!.size == 0)
        for (i in 0 until raw.length)
            check(WatchRules.index(raw.substring(0, i), "a", null, 0) == null)
        for (s in arrayOf<String>("null", "123", "{\"key\":\"x\"}", a.replace("key", "art"), a.replace("key", "foo"), a.replace("1000", "1.5"), a.replace("1000", "00000"), a.replace("1000", "9223372036854775808"), a.replace("\\t", "\\x"), a.replace("\\t", "\\uxxxx"), a.replace("Привет", "\n"), a + ","))
            check(WatchRules.index("[" + s + "]", "a", null, 1) == null)
        val rows = arrayOfNulls<String>(21)
        Arrays.fill(rows, a)
        check(WatchRules.index("[" + rows.joinToString(",") + "]", null, null, 0) == null)
        check(WatchRules.index("[" + Arrays.copyOf<String>(rows, 20).joinToString(",") + "]", null, null, 0)!!.size == 60)
    }

    @JvmStatic fun main(args: Array<String>) {
        check(NativeCore.READY == (args.size == 0))
        if (NativeCore.READY) index()
        for (word in arrayOf<String>("continue", "Watch Next", "RESUME", "recent", "history", "up next", "favorite", "devam", "son ", "favori", "시청"))
            check(WatchRules.priority("🎬 " + word))
        for (word in arrayOf<String>("", "son", "favor", "watch", "시", "посмотреть"))
            check(!WatchRules.priority(word))
        val playback = LongArray(2)
        for (previous in longArrayOf(-1, 0, 5000, 5001, 20000))
            for (state in 0..11)
                for (pos in longArrayOf(-1, 0, 1000, 1001, 9000)) {
                    val restore = previous > 5000 && (pos <= 1000 || state == 1 || state == 0 || state == 7)
                    check(!WatchRules.session(playback, previous, 90000, pos, 0, state, 0, 1f))
                    check(playback[0] == (if (restore) previous else pos) && playback[1] == 90000L)
                }
        for (pos in longArrayOf(96999, 97000, 97001)) {
            check(WatchRules.session(playback, -1, 12, pos, 100000, 2, 3000, 2f) == (pos > 97000))
            check(playback[0] == pos && playback[1] == 100000L)
        }
        for (pos in longArrayOf(-1, 0, 5000, java.lang.Long.MIN_VALUE, java.lang.Long.MAX_VALUE))
            for (elapsed in longArrayOf(0, 1, 12001, -12001, java.lang.Long.MAX_VALUE, java.lang.Long.MIN_VALUE))
                for (rate in floatArrayOf(0f, .875f, -1f, 1f, 1.5f, 5f, java.lang.Float.MAX_VALUE, java.lang.Float.POSITIVE_INFINITY, java.lang.Float.NEGATIVE_INFINITY, java.lang.Float.NaN)) {
                    val expected = pos + (elapsed * rate).toLong()
                    check(WatchRules.session(playback, 0, -1, pos, 8000, 3, elapsed, rate) == (expected > 7760))
                    check(playback[0] == expected && playback[1] == 8000L)
                }
        if (NativeCore.READY) {
            check(WatchRules.session0(LongArray(1), -1, 0, 1, 0, 3, 10, 1f) == -1)
            check(WatchRules.session0(playback, 0, 1000, 800, 0, 3, 171, 1f) == 1)
            check(playback[0] == 971L && playback[1] == 1000L)
        }
        val random = Random(111)
        val cases = longArrayOf(-1, 0, 1, 59999, 60000, 120000, java.lang.Long.MAX_VALUE, java.lang.Long.MIN_VALUE)
        for (i in 0..8191) {
            val p = if (i < 64) cases[i / 8] else random.nextLong().ushr(2)
            val d = if (i < 64) cases[i % 8] else random.nextLong().ushr(1)
            for (mode in 0..1) {
                val actual = WatchRules.progress(p, d, mode == 0)
                val visible = d > 0 && p >= mode
                check(java.lang.Float.intBitsToFloat(actual.toInt()) == (if (visible) Math.min(1f, p / d.toFloat()) else -1f))
                check((actual shr 32).toInt() == (if (visible) Math.max(1L, (d - p) / 60000).toInt() else -1))
            }
        }
        println("Watch checks=" + checks + " native=" + NativeCore.READY)
    }
}
