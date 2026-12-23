package com.dmamontov.tvoshome

import io.nayuki.qrcodegen.QrCode
import java.util.Random

/** Compare the QR matrix, including ECC boost, mask choice and remainder bits. */
object QrLinkTest {
    private var links: Int = 0

    private fun compare(url: String) {
        val data = QrRaster.modules(url)
        if (!NativeCore.READY) {
            if (data != null) throw AssertionError("fallback")
            return
        }
        val qr = QrCode.encodeText(url, QrCode.Ecc.MEDIUM)
        if (data == null || data.size != qr.size * qr.size)
            throw AssertionError("side for length " + url.length)
        for (y in 0 until qr.size)
            for (x in 0 until qr.size)
                if (data[y * qr.size + x].toInt() != (if (qr.getModule(x, y)) 1 else 0))
                    throw AssertionError("length " + url.length + ", mask " + qr.mask + ", cell " + x + "/" + y)
        links++
    }

    @JvmStatic fun main(args: Array<String>) {
        if (NativeCore.READY != (args.size == 0 || "fallback" != args[0]))
            throw AssertionError("library")
        for (other in arrayOf<String?>(null, "", "https:/", "1234", "HTTP://EXAMPLE.ORG", "https://example.com/\n", "http://" + "a".repeat(2325), "https://\uD800", "http://" + "я".repeat(1163))) {
            if (QrRaster.modules(other) != null) throw AssertionError("expected general generator")
        }
        compare("http://192.0.2.1:8765#123456")
        compare("https://example.org/link?token=abc%2Fdef")
        val random = Random(413)
        for (n in 7..106) {
            for (i in 0..3) {
                val s = StringBuilder(if (n > 7 && i % 2 == 1) "https://" else "http://")
                while (s.length < n) s.append(if (i == 0) '0' else (32 + random.nextInt(95)).toChar())
                compare(s.toString())
            }
        }
        compare("http://тест.рф/передача?имя=телевизор")
        compare("https://example.org/🖥️/显示器/Привет")
        compare("http://" + "я".repeat(1162))
        // Exercise both sides of each version boundary, including the 16-bit
        // byte count at version 10 and the different alignment step at 32.
        val capacities = intArrayOf(
            106, 122, 152, 180, 213, 251, 287, 331, 362, 412, 450, 504, 560, 624,
            666, 711, 779, 857, 911, 997, 1059, 1125, 1190, 1264, 1370, 1452, 1538,
            1628, 1722, 1809, 1911, 1989, 2099, 2213, 2331
        )
        for (capacity in capacities) {
            val link = StringBuilder("https://")
            while (link.length < capacity) link.append((32 + random.nextInt(95)).toChar())
            compare(link.toString())
            if (capacity < capacities.last()) compare(link.append('X').toString())
        }
        println("QR links compared=" + links + " native=" + NativeCore.READY)
    }
}
