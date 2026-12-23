package com.dmamontov.tvoshome

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.charset.StandardCharsets
import java.util.Arrays
import java.util.Random

/** Replay synthetic getevent packets only. No connection or AudioManager. */
object VolumeKeysTest {
    private var checks: Int = 0
    private const val UP: String = "/dev/input/event1: EV_KEY KEY_VOLUMEUP "
    private const val DOWN: String = "EV_KEY KEY_VOLUMEDOWN "
    private val SEQUENCE: String = (
        UP + "DOWN \r\n" + DOWN + "DOWN\nEV_KEY 0072 00000002\n" +
            "EV_KEY 0073 00000000\r" + DOWN + "UP\n"
        )
    private val EXPECTED: String = "15" + "726"

    private val WRITE: Int = 0x45545257
    private val ACK: Int = 0x59414b4f
    private val CLOSE: Int = 0x45534c43

    @Volatile private var sum: Int = 0
    val counter: LocalAdb.VolumeKeyListener = LocalAdb.VolumeKeyListener { dir, down, repeat -> sum += dir + (if (down) 2 else 0) + (if (repeat) 4 else 0) }

    class Sink : LocalAdb.VolumeKeyListener {
        val events: StringBuilder = StringBuilder()
        public override fun onVolumeKey(dir: Int, down: Boolean, repeat: Boolean) {
            events.append((if (dir < 0) 4 else 0) or (if (repeat) 3 else if (down) 1 else 2))
        }
    }

    private fun check(ok: Boolean) {
        if (!ok) throw AssertionError("volume check " + checks)
        ++checks
    }

    private fun repeat(s: String, n: Int): String {
        val b = StringBuilder()
        for (i in 0 until n) b.append(s)
        return b.toString()
    }

    private fun bytes(s: String): ByteArray {
        return s.toByteArray(StandardCharsets.UTF_8)
    }

    private fun parts(text: String, expected: String, stride: Int) {
        val data = bytes(text)
        var split = 0
        while (split <= data.size) {
            val parser = VolumeKeys(NativeCore.READY)
            val sink = Sink()
            parser.accept(data, split, sink)
            parser.accept(Arrays.copyOfRange(data, split, data.size), data.size - split, sink)
            check(expected.contentEquals(sink.events))
            split += stride
        }
    }

    @Throws(Exception::class)
    private fun send(buffer: ByteArrayOutputStream, command: Int, id: Int, peer: Int, s: String) {
        val payload = bytes(s)
        var checksum = 0
        for (b in payload) checksum += b.toInt() and 255
        buffer.write(
            ByteBuffer.allocate(24).order(ByteOrder.LITTLE_ENDIAN)
                .putInt(command).putInt(id).putInt(peer).putInt(payload.size).putInt(checksum).putInt(command.inv()).array()
        )
        buffer.write(payload)
    }

    @Throws(Exception::class)
    private fun stream() {
        val packets = ByteArrayOutputStream()
        val replies = ByteArrayOutputStream()
        send(packets, ACK, 3, 77, "")
        val chunks = arrayOf<String>(UP, "DOW", "N\n", repeat("other\n", 120), SEQUENCE, "", repeat("-", 4100) + "\n", DOWN + "UP\n")
        for (i in chunks.indices) {
            send(packets, WRITE, i + 3, 77, chunks[i])
            send(replies, ACK, 77, i + 3, "")
        }
        send(packets, CLOSE, 3, 77, "")
        send(replies, CLOSE, 77, 3, "")
        val `in` = DataInputStream(ByteArrayInputStream(packets.toByteArray()))
        val actual = ByteArrayOutputStream()
        val stream = LocalAdb.VolumeStream()
        val sink = Sink()
        for (i in 0..chunks.size) check(stream.read(`in`, actual, 77, sink))
        check(!stream.read(`in`, actual, 77, sink))
        check(`in`.read() == -1 && Arrays.equals(replies.toByteArray(), actual.toByteArray()))
        check(("1" + EXPECTED + "6").contentEquals(sink.events))
    }

    private fun differential(n: Int) {
        val pieces = arrayOf<String>(UP, DOWN, " 0072 ", " 0073 ", "00000002 ", "REPEAT\r", "UP \t\n", "DOWN\r", "00000001", "00000000", "\r", "\n", "\u0000", "EV_SYN", "SYN_REPORT", "✦", "日", "я", "KEY_", "VOLUME", "DOWN", "UP", SEQUENCE, "ignored\n", repeat(" ", 505), repeat(" 0072 UP\n", 21))
        val r = Random(84351)
        val original = VolumeKeys(false)
        val current = VolumeKeys(true)
        val before = Sink()
        val after = Sink()
        for (i in 0 until n) {
            val b = bytes(pieces[r.nextInt(pieces.size)] + pieces[r.nextInt(pieces.size)])
            val pivot = r.nextInt(b.size + 1)
            for (p in arrayOf<ByteArray>(Arrays.copyOf(b, pivot), Arrays.copyOfRange(b, pivot, b.size))) {
                original.accept(p, p.size, before)
                current.accept(p, p.size, after)
                check(before.events.toString().contentEquals(after.events))
                before.events.setLength(0)
                after.events.setLength(0)
            }
        }
    }

    private fun limits() {
        val p = ByteArray(512)
        val data = bytes(UP)
        check(VolumeKeys.events0(null, 0, p, 0) < 0 && VolumeKeys.events0(data, data.size + 1, p, 0) < 0)
        check(VolumeKeys.events0(data, -1, p, 0) < 0 && VolumeKeys.events0(data, 0, p, 513) < 0)
        check(VolumeKeys.events0(data, 0, ByteArray(511), 0) < 0)
        check(VolumeKeys.events0(data, data.size, p, 0) == data.size.toLong())
        val copy = p.clone()
        for (invalid in arrayOf<String>("DOWN\nя", repeat(" 0073 UP\n", 18), repeat("A", 4097))) {
            val raw = bytes(invalid)
            check(VolumeKeys.events0(raw, raw.size, p, data.size) < 0 && Arrays.equals(p, copy))
        }
        val end = bytes("DOWN\n")
        check(VolumeKeys.events0(end, end.size, p, data.size) == 1024L && Arrays.equals(ByteArray(512), p))
        val many = bytes(repeat(" 0073 UP\n", 17))
        check(VolumeKeys.events0(many, many.size, p, 0) > 0)
    }

    fun replay(parser: VolumeKeys, trace: ByteArray, n: Int) {
        for (k in 0 until n) parser.accept(trace, trace.size, counter)
    }

    fun trace(): ByteArray {
        return bytes(SEQUENCE + "EV_SYN SYN_REPORT 00000000\n")
    }

    private fun measure() {
        val trace = trace()
        val ns = Array<LongArray>(2, { LongArray(9) })
        val parsers = arrayOf<VolumeKeys>(VolumeKeys(false), VolumeKeys(true))
        for (r in -4..8) {
            for (k in 0..1) {
                val i = (r + k + 4) % 2
                sum = 0
                val start = System.nanoTime()
                replay(parsers[i], trace, 100)
                val elapsed = System.nanoTime() - start
                check(sum == 900)
                if (r >= 0) ns[i][r] = elapsed / 100
            }
        }
        Arrays.sort(ns[0])
        Arrays.sort(ns[1])
        println("Volume events=5 before_ns=" + ns[0][4] + " after_ns=" + ns[1][4])
    }

    @Throws(Exception::class)
    @JvmStatic
    fun main(args: Array<String>) {
        val brief = args.size > 1
        check(NativeCore.READY == (args.size == 0 || "fallback" != args[0]))
        parts(SEQUENCE, EXPECTED, 1)
        parts("🔈 " + UP + "REPEAT\n" + DOWN + "UP\n" + "ignored\n", "36", 1)
        parts(UP + "DOWN\n" + repeat(" 0072 00000002\r", 24) + " 0073 UP\n", "1" + repeat("7", 24) + "2", 3)
        parts(repeat("x", 512) + UP + "DOWN\r" + UP + "UP\n" + DOWN, "2", 1)
        parts(" 0072  0073 00000001 \n" + UP + "BAD\n", "1", 1)
        stream()
        if (NativeCore.READY) {
            limits()
            differential(if (brief) 512 else 15000)
            if (brief) measure()
        }
        println("Volume keys checks=" + checks + " native=" + NativeCore.READY)
    }
}
