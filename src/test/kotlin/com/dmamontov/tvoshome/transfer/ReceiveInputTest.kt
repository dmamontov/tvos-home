package com.dmamontov.tvoshome

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.nio.charset.StandardCharsets
import java.util.Arrays
import java.util.Random

/** Exercise the receiver entirely in memory, without a port, files or a real PIN. */
object ReceiveInputTest {
    private var checks: Int = 0
    private var brief: Boolean = false
    private const val REQUEST: String = "POST /offer/test/file%20name.jpg HTTP/1.1\r\n"
    private val FIELDS: String = (
        "hOSt:  127.0.0.1:8765  \r\nUser-Agent: test\r\n" +
            "Origin: http://127.0.0.1:8765\r\nContent-Type: application/octet-stream\r\n" +
            "Expect: 100-Continue\r\nTransfer-Encoding: Chunked\r\nX-File-Size: 153600\r\n"
        )
    private val EXPECTED: Array<String?> = arrayOf<String?>("POST", null, "127.0.0.1:8765", "http://127.0.0.1:8765", null, "Chunked", "100-Continue", "153600", "offer", "test", "file%20name.jpg", null, null)

    private fun check(ok: Boolean, label: String) {
        if (!ok) throw AssertionError(label + " at " + checks)
        ++checks
    }

    private fun ascii(s: String): ByteArray {
        return s.toByteArray(StandardCharsets.US_ASCII)
    }

    private fun pad(n: Int): String {
        val chars = CharArray(n)
        Arrays.fill(chars, 'x')
        return String(chars)
    }

    private fun source(data: ByteArray, step: Int, useNative: Boolean): ReceiveInput {
        val `in` = object : ByteArrayInputStream(data) {
            @Synchronized public override fun read(b: ByteArray, off: Int, len: Int): Int {
                return super.read(b, off, Math.min(step, len))
            }

            @Synchronized public override fun available(): Int {
                return 0
            }
        }
        return ReceiveInput(`in`, useNative)
    }

    private fun fields(raw: String, step: Int, useNative: Boolean): Array<String?>? {
        try {
            return source(ascii(raw), step, useNative).header()
        } catch (malformed: IOException) {
            return null
        }
    }

    private fun header(raw: String, valid: Boolean) {
        val expected = fields(raw, 4096, false)
        check((expected != null) == valid, "reference header")
        for (step in intArrayOf(1, 31, 16384)) {
            val result = fields(raw, step, NativeCore.READY)
            check(Arrays.equals(expected, result), "header split " + step)
        }
    }

    @Throws(Exception::class)
    private fun headers() {
        val full = REQUEST + FIELDS + "\r\n"
        var step = 1
        while (step <= full.length + 1) {
            val `in` = source(ascii(full + "abc\r\n"), step, NativeCore.READY)
            check(Arrays.equals(`in`.header(), EXPECTED), "fields")
            check(
                (
                    `in`.read() == 'a'.toInt() && `in`.read() == 'b'.toInt() && `in`.read() == 'c'.toInt() && `in`.read() == 13 && `in`.read() == 10 &&
                        `in`.read() == -1
                    ),
                "prefetched body"
            )
            step += if (brief) 7 else 1
        }
        header("GET / HTTP/1.1\r\n\r\n", true)
        header("GET / HTTP/1.1   \r\nOrigin:  \r\n\r\n", true)
        header("GET  HTTP/1.1\r\n\r\n", true)
        header(REQUEST + "Host: h\r\nContent-Length: 100\r\n\r\n", true)
        for (path in arrayOf<String>("/", "//", "/save/x", "/save/x/", "/save/", "/pair/x", "/offer/x/", "/offer/x/a/", "offer/x/a", "/offer/x/one%2Ftwo+1?ext=zip&bytes=3", "/offer/x/?ext=&bytes=", "/offer/x/a?ext=mov", "/offer/x/?ext=?ext=q&bytes=20&bytes=30", "/offer/x/b&bytes=23")) {
            header("POST " + path + " HTTP/1.1\r\nHost:h\r\n\r\n", true)
        }
        for (bad in arrayOf<String>("GET / HTTP/2.0", "POST / HTTP/1.1 extra", "GET /", "", "GET   / HTTP/1.0")) {
            header(bad + "\r\n\r\n", false)
        }
        for (bad in arrayOf<String>("bad", "X:X\r\nx:Y", ": test", "Host:a\r\nHOST:b", "X:\t1", "Origin:a\r\norigiN:b", "X: \u007f", "Expect: A\rE", "Missing\na:1", "X:" + pad(4094))) {
            header(REQUEST + bad + "\r\n\r\n", false)
        }
        val many = StringBuilder(REQUEST)
        for (i in 0..63) many.append("K").append(i).append(":0\r\n")
        header(many.toString() + "\r\n", true)
        header(many.toString() + "Y:y\r\n\r\n", false)
        val big = StringBuilder(REQUEST)
        for (i in 0..3) big.append(i).append(':').append(pad(4092)).append("\r\n")
        header(big.toString() + "\r\n", true)
        header(big.toString() + "x:\r\n\r\n", false)
        header(REQUEST + "H:" + pad(4093) + "\r\n\r\n", true)
        val r = Random(92)
        for (i in 0 until (if (brief) 80 else 900)) {
            val sample = full.toCharArray()
            sample[r.nextInt(sample.size)] = r.nextInt(128).toChar()
            val text = String(sample)
            check(Arrays.equals(fields(text, 77, false), fields(text, 1 + r.nextInt(127), NativeCore.READY)), "mutation")
        }
    }

    @Throws(IOException::class)
    fun wire(payload: ByteArray, amount: Int, header: Boolean): ByteArray {
        val out = ByteArrayOutputStream()
        if (header) out.write(ascii(REQUEST + FIELDS + "\r\n"))
        var pos = 0
        while (pos < payload.size) {
            val n = Math.min(payload.size - pos, amount)
            out.write(ascii(Integer.toHexString(n) + (if (pos % 3 == 0) ";example=test" else "") + "\r\n"))
            out.write(payload, pos, n)
            out.write(ascii("\r\n"))
            pos += amount
        }
        out.write(ascii("0;end\r\n\r\n"))
        return out.toByteArray()
    }

    private fun body(raw: ByteArray, step: Int, capacity: Int, useNative: Boolean): ByteArray? {
        try {
            val `in` = source(raw, step, useNative).body(true)
            val out = ByteArrayOutputStream()
            val dest = ByteArray(capacity + 2)
            dest[capacity + 1] = 55
            dest[0] = dest[capacity + 1]
            while (true) {
                val n = `in`.read(dest, 1, capacity)
                if (n < 0) break
                if (n == 0 || n > capacity || dest[0].toInt() != 55 || dest[capacity + 1].toInt() != 55)
                    throw AssertionError("output bounds")
                out.write(dest, 1, n)
            }
            if (`in`.read() != -1) throw AssertionError("end")
            return out.toByteArray()
        } catch (malformed: IOException) {
            return null
        }
    }

    @Throws(Exception::class)
    private fun chunks() {
        val r = Random(8234)
        val payload = ByteArray(if (brief) 517 else 3099)
        r.nextBytes(payload)
        for (block in intArrayOf(1, 2, 14, 255, 512, 3000, 65536)) {
            val raw = wire(payload, block, false)
            for (step in intArrayOf(1, 2, 3, 17, 512, 100000)) {
                for (capacity in intArrayOf(1, 15, 1025, 65536)) {
                    if (brief && step < 15 && capacity == 65536) continue
                    check(Arrays.equals(payload, body(raw, step, capacity, NativeCore.READY)), "fragment")
                }
            }
            if (block == 512) {
                val single = source(raw, 3, NativeCore.READY).body(true)
                for (b in payload) check((b.toInt() and 255) == single.read(), "byte")
                check(single.read() == -1, "byte end")
            }
        }
        val big = ByteArray(200013)
        r.nextBytes(big)
        val joined = wire(big, 99991, true)
        val req = source(joined, 8191, NativeCore.READY)
        check(Arrays.equals(req.header(), EXPECTED), "joined header")
        val buffer = ByteArray(90000)
        val decoded = req.body(true)
        val saved = ByteArrayOutputStream()
        while (true) {
            val n = decoded.read(buffer)
            if (n == -1) break
            saved.write(buffer, 0, n)
        }
        check(Arrays.equals(big, saved.toByteArray()), "large binary")
        for (sample in arrayOf<String>("", "0", "\r\n\r\n", "g\r\n", "0\r\n", "1\r\na", "0\r\nx:a\r\n\r\n", "00;ext\r\n\r\n", "1\r\nX\r\n0\r\n\r\n", "a\r\n1234567890\r\n0\r\n\r\n", "0;" + pad(4093) + "\r\n\r\n", "0;" + pad(4094) + "\r\n\r\n", "0;\u0000\r\n\r\n", "0000000000000001\r\nX\r\n0\r\n\r\n", "000000000000001\r\nX\r\n0\r\n\r\n", "1\r\nX\r\n0\n\r\n", "11\r\nxx", "1\r\nABC\r\n0\r\n\r\n", ";a\r\n\r\n")) {
            val raw = ascii(sample)
            val expected = body(raw, 127, 128, false)
            for (split in intArrayOf(1, 7, 4096))
                check(Arrays.equals(expected, body(raw, split, 39, NativeCore.READY)), "limits")
        }
        val frame = ascii("3;foo\r\nabc\r\n2\r\nde\r\n0\r\n\r\n")
        for (i in frame.indices)
            check(body(Arrays.copyOf(frame, i), 17, 31, NativeCore.READY) == null, "truncated " + i)
        for (i in 0 until (if (brief) 128 else 2000)) {
            val copy = frame.clone()
            copy[r.nextInt(copy.size)] = r.nextInt(256).toByte()
            check(Arrays.equals(body(copy, 13, 32, false), body(copy, 1 + r.nextInt(64), 27, NativeCore.READY)), "body mutation")
        }
    }

    @Throws(Exception::class)
    private fun names() {
        for (item in arrayOf<Array<out String?>>(arrayOf<String>("%D0%A2%D0%92%20+%2B%20%F0%9F%93%BA", "mp4", "ТВ ++ 📺.mp4"), arrayOf<String>("A+B.jp%47", "J%50G", "A+B.jpG"), arrayOf<String?>("no+change", null, "no+change"), arrayOf<String>("a.b.c", "DE", "a.b.c.DE"), arrayOf<String>("a.%E2%84%AA", "k", "a.K"), arrayOf<String>("name%20here", "", "name here"), arrayOf<String?>("percent%2520", null, "percent%20"), arrayOf<String>("dir%2Ffile", "apk", "dir/file.apk"), arrayOf<String>("%2Ehidden", "zip", ".hidden.zip"), arrayOf<String>("bad%00name", "txt", "bad\u0000name.txt"), arrayOf<String?>(pad(238).replace("x", "%78"), null, pad(238)), arrayOf<String>(pad(239).replace("x", "%78"), "zip", pad(239) + ".zip")))
            check(item[2] == ReceiveServer.offerName(item[0], item[1]), "decoded offer")
        for (bad in arrayOf<String>("%", "a%0", "file%GG", "a%20%")) {
            try {
                ReceiveServer.offerName(bad, "txt")
                throw AssertionError("bad escape")
            } catch (e: FileInbox.Failure) {
                check(e.status == 400, "malformed offer")
            }
        }
    }

    @Throws(Exception::class)
    private fun transfers() {
        val r = Random(771)
        for (length in intArrayOf(0, 1, 1024, 1025, 16383, 16384, 16385, 65536, 65537, 150123)) {
            if (brief && length > 16385) continue
            val payload = ByteArray(length)
            r.nextBytes(payload)
            for (chunked in booleanArrayOf(false, true)) {
                val header = ascii(
                    (
                        "POST /save/test HTTP/1.1\r\nHost: localhost\r\n" +
                            (if (chunked) "Transfer-Encoding: chunked" else "Content-Length: " + length) + "\r\n\r\n"
                        )
                )
                val bytes = ByteArrayOutputStream()
                bytes.write(header)
                bytes.write(if (chunked) wire(payload, 1200, false) else payload)
                val raw = bytes.toByteArray()
                for (step in intArrayOf(header.size, header.size + 1, 16384, 100000)) {
                    val request = source(raw, step, NativeCore.READY)
                    check(request.header()[ReceiveInput.ACTION] == "save", "save action")
                    val input = request.body(chunked)
                    val block = request.transferBuffer(chunked, (if (chunked && step == 16384) -1 else length).toLong())
                    var count = 0
                    while (chunked || count < length) {
                        var limit = if (count < 20) 3 else block.size
                        if (!chunked) limit = Math.min(limit, length - count)
                        val n = input.read(block, 0, limit)
                        if (n < 0) break
                        check(n > 0 && n <= limit && count + n <= length, "read limit")
                        for (i in 0 until n)
                            if (block[i] != payload[count + i]) throw AssertionError("prefetched byte " + (count + i))
                        count += n
                    }
                    check(count == length, "transfer length")
                }
            }
        }
    }

    private fun bounds() {
        val data = ascii(REQUEST + FIELDS + "\r\n")
        check(ReceiveInput.header0(data, data.size + 1, IntArray(13)) < 0, "length")
        check(ReceiveInput.header0(data, data.size, IntArray(12)) < 0, "slots")
        val invalid = IntArray(13)
        invalid[0] = -1
        check(ReceiveInput.header0(data, data.size, invalid) < 0, "cursor")
        check(ReceiveInput.decode0(data, Integer.MAX_VALUE, 1, LongArray(3)) < 0, "offset")
        check(ReceiveInput.decode0(data, 0, -1, LongArray(3)) < 0, "count")
        check(ReceiveInput.decode0(data, 0, 1, LongArray(2)) < 0, "state")
        for (state in arrayOf<LongArray>(longArrayOf(3, 0, 0), longArrayOf(-1, 0, 0), longArrayOf(8, -1, 1), longArrayOf(0, 0, 4096), longArrayOf(2, java.lang.Long.MAX_VALUE, 0)))
            check(ReceiveInput.decode0(data, 0, 1, state) < 0, "bad state")
    }

    @Throws(Exception::class)
    fun sample(size: Int, chunk: Int): ByteArray {
        val data = ByteArray(size)
        Random(318).nextBytes(data)
        return wire(data, chunk, true)
    }

    @Throws(Exception::class)
    fun receive(raw: ByteArray, block: ByteArray, useNative: Boolean): Int {
        val request = ReceiveInput(ByteArrayInputStream(raw), useNative)
        if (!Arrays.equals(request.header(), EXPECTED)) throw AssertionError()
        val body = request.body(true)
        var total = 0
        while (true) {
            val n = body.read(block)
            if (n == -1) break
            total += n
        }
        return total
    }

    @Throws(Exception::class)
    private fun timings() {
        val data = sample(153600, 1200)
        val block = ByteArray(65536)
        val ns = Array<LongArray>(2, { LongArray(11) })
        for (run in -5..10) {
            for (j in 0..1) {
                val mode = (run + j + 5) % 2
                val start = System.nanoTime()
                val bytes = receive(data, block, mode == 1)
                val elapsed = System.nanoTime() - start
                check(bytes == 153600, "timed size")
                if (run >= 0) ns[mode][run] = elapsed
            }
        }
        Arrays.sort(ns[0])
        Arrays.sort(ns[1])
        println("Receive bytes=153600 chunks=128 before_ns=" + ns[0][5] + " after_ns=" + ns[1][5])
    }

    @Throws(Exception::class)
    @JvmStatic
    fun main(args: Array<String>) {
        brief = args.size > 1
        check(NativeCore.READY == (args.size == 0 || "fallback" != args[0]), "library")
        headers()
        chunks()
        names()
        transfers()
        if (NativeCore.READY) {
            bounds()
            if (brief) timings()
        }
        println("Receive input checks=" + checks + " native=" + NativeCore.READY)
    }
}
