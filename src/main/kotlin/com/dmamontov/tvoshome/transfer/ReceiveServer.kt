package com.dmamontov.tvoshome

import com.dmamontov.tvoshome.FileInbox.Failure
import java.io.ByteArrayOutputStream
import java.io.Closeable
import java.io.EOFException
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.net.Inet4Address
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.SocketTimeoutException
import java.net.URLDecoder
import java.nio.charset.StandardCharsets
import java.security.SecureRandom
import java.util.HashSet
import java.util.concurrent.TimeUnit

/** Short-lived, upload-only HTTP endpoint, independent of the presentation admin API. */
class ReceiveServer
@Throws(IOException::class)
constructor(
    private val local: InetAddress,
    private val prefix: Int,
    port: Int,
    downloads: File,
    events: FileInbox.Events,
    private val assets: Assets
) : Closeable {
    val pin: String = Integer.toString(100000 + SecureRandom().nextInt(900000))
    val address: String
    private val listener: ServerSocket
    private val clients: MutableSet<Socket> = HashSet<Socket>()
    private val inbox: FileInbox

    @Volatile private var closing: Boolean = false
    private var attemptsSince: Long = 0
    private var failures: Int = 0

    /** Only bundled assets, whose available() gives their exact remaining byte count. */
    fun interface Assets {
        @Throws(IOException::class)
        fun open(asset: String): InputStream
    }

    init {
        if ((
            !(local is Inet4Address) || (!local.isSiteLocalAddress() && !local.isLoopbackAddress()) ||
                prefix < 1 || prefix > 32
            )
        )
            throw IOException("No local IPv4")
        inbox = FileInbox(downloads, events)
        listener = ServerSocket()
        try {
            listener.setReuseAddress(true)
            listener.bind(InetSocketAddress(local, port), 4)
            listener.setSoTimeout(1000)
        } catch (e: IOException) {
            listener.close()
            throw e
        }

        address = "http://" + local.getHostAddress() + ":" + listener.getLocalPort()
    }

    /** Called on the owner's worker thread. At most four short-lived sockets, one active upload. */
    @Throws(IOException::class)
    fun serve() {
        while (!listener.isClosed()) {
            inbox.expire()
            val socket: Socket
            try {
                socket = listener.accept()
            } catch (idle: SocketTimeoutException) {
                continue
            }

            val accepted = synchronized(clients) {
                if (listener.isClosed() || clients.size >= 4 || !sameNetwork(local, prefix, socket.getInetAddress())) {
                    socket.close()
                    false
                } else clients.add(socket)
            }
            if (!accepted) continue
            Thread({
                try {
                    socket.use({ c ->
                        c.setSoTimeout(8000)
                        handle(c)
                    })
                } catch (ignored: IOException) {
                    // Sender disconnected. FileInbox removes incomplete data.
                } finally
                {
                    synchronized(clients) {
                        clients.remove(socket)
                    }
                }
            }, "files-request").start()
        }
    }

    public override fun close() {
        // Waking a pending offer can race the socket close on the request thread.
        closing = true
        inbox.close()
        try {
            listener.close()
        } catch (ignored: IOException) {}

        synchronized(clients) {
            for (socket in clients) try {
                socket.close()
            } catch (ignored: IOException) {}
        }
    }

    @Synchronized
    @Throws(Failure::class)
    private fun authenticate(code: String) {
        val now = System.nanoTime()
        if (failures == 0 || now - attemptsSince >= TimeUnit.MINUTES.toNanos(1)) {
            attemptsSince = now
            failures = 0
        }
        if (failures >= 8) throw Failure(429)
        if (pin != code) {
            failures++
            throw Failure(401)
        }
    }

    @Throws(IOException::class)
    private fun handle(client: Socket) {
        val `in` = ReceiveInput(client.getInputStream(), NativeCore.READY)
        val out = client.getOutputStream()
        try {
            val fields = `in`.header()
            if ((address != "http://" + fields[ReceiveInput.HOST] || (fields[ReceiveInput.ORIGIN] != null && address != fields[ReceiveInput.ORIGIN])))
                throw Failure(403)

            val path = fields[ReceiveInput.PATH]
            if ("GET" == fields[ReceiveInput.METHOD]) {
                if ("/" == path)
                    sendAsset(`in`, out, "receive.html", "text/html; charset=utf-8")
                else if ("/scene" == path)
                    sendAsset(`in`, out, "backgrounds/scene-night.jpg", "image/jpeg")
                else
                    throw Failure(404)
                return
            }
            if ("POST" != fields[ReceiveInput.METHOD]) throw Failure(405)
            val length = number(fields[ReceiveInput.LENGTH])
            val chunked = fields[ReceiveInput.TRANSFER] != null
            if (chunked && (length >= 0 || !"chunked".equals(fields[ReceiveInput.TRANSFER], ignoreCase = true)))
                throw Failure(400)
            val action = fields[ReceiveInput.ACTION]
            val token = fields[ReceiveInput.TOKEN]
            val item = fields[ReceiveInput.ITEM]
            if (action == null) throw Failure(404)
            if (fields[ReceiveInput.EXPECT] != null) {
                if (!"100-continue".equals(fields[ReceiveInput.EXPECT], ignoreCase = true)) throw Failure(417)
                out.write("HTTP/1.1 100 Continue\r\n\r\n".toByteArray(StandardCharsets.US_ASCII))
                out.flush()
            }
            val result: String
            if (action == "save" && item == null) {
                if (!chunked && length < 0) throw Failure(411)
                client.setSoTimeout(25000)
                val file = inbox.save(client.getInetAddress(), token!!, length, `in`)
                result = file!!.getName()
            } else {
                // Shortcuts can submit an empty JSON object, with or without a known length.
                if (length > 1024) throw Failure(400)
                if (chunked) {
                    val body = `in`.body(true)
                    val buffer = `in`.transferBuffer(true, 1025)
                    var total = 0
                    while (true) {
                        val n = body.read(buffer, 0, 1025 - total)
                        if (n < 0) break
                        total += n
                        if (total > 1024) throw Failure(400)
                    }
                } else {
                    for (i in 0 until length) if (`in`.read() < 0) throw Failure(400)
                }
                authenticate(token!!)
                if (action == "pair" && item == null)
                    result = "ready"
                else if (action == "offer" && item != null) {
                    val name = offerName(item, fields[ReceiveInput.EXT])
                    var size = number(fields[ReceiveInput.FILE_SIZE])
                    if (fields[ReceiveInput.EXT] != null) {
                        val bytes = fields[ReceiveInput.SIZE]
                        if (bytes != null && !bytes.isEmpty() && size < 0) size = number(bytes)
                    }
                    result = inbox.request(client.getInetAddress(), name, size)
                } else
                    throw Failure(404)
            }
            reply(out, 200, "text/plain; charset=utf-8", result.toByteArray(StandardCharsets.UTF_8))
        } catch (e: Failure) {
            if (closing) return
            val message: String
            when (e.status) {
                401 -> message = "Проверьте код на ТВ."
                403 -> message = "Приём отклонён."
                408, 410 -> message = "Время ожидания истекло."
                409 -> message = "Телевизор занят другой передачей."
                422 -> message = "Переименуйте файл и повторите отправку."
                429 -> message = "Повторите через минуту."
                507 -> message = "На ТВ недостаточно места."
                else -> message = "Не удалось передать файл."
            }
            reply(out, e.status, "text/plain; charset=utf-8", message.toByteArray(StandardCharsets.UTF_8))
        }
    }

    @Throws(IOException::class)
    private fun sendAsset(`in`: ReceiveInput, out: OutputStream, name: String, type: String) {
        assets.open(name).use({ asset ->
            val length = asset.available()
            responseHeader(out, 200, type, length)
            `in`.copyAsset(asset, out, length)
        })
    }

    /** Stream request bodies from clients which cannot supply Content-Length up front. */
    class Chunks(private val `in`: InputStream) : InputStream() {
        private var left: Long = 0
        private var done: Boolean = false

        @Throws(IOException::class)
        public override fun read(): Int {
            val b = ByteArray(1)
            return if (read(b, 0, 1) < 0) -1 else b[0].toInt() and 255
        }

        @Throws(IOException::class)
        public override fun read(b: ByteArray, off: Int, len: Int): Int {
            if (done) return -1
            if (left == 0L) {
                left = parseNumber(line(`in`), true)
                if (left == 0L) {
                    if (!line(`in`).isEmpty()) throw Failure(400)
                    done = true
                    return -1
                }
            }
            val n = `in`.read(b, off, Math.min(len.toLong(), left).toInt())
            if (n < 0) throw EOFException()
            left -= n.toLong()
            if (left == 0L && !line(`in`).isEmpty()) throw Failure(400)
            return n
        }
    }

    companion object {
        const val PORT: Int = 8765
        fun sameNetwork(local: InetAddress, prefix: Int, other: InetAddress): Boolean {
            if (!(other is Inet4Address) || !(local is Inet4Address) || prefix < 1 || prefix > 32)
                return false
            val a = local.getAddress()
            val b = other.getAddress()
            for (i in 0 until prefix)
                if (((a[i / 8].toInt() xor (b[i / 8]).toInt()) and (128 shr (i % 8))) != 0) return false
            return other.isSiteLocalAddress() || (other.isLoopbackAddress() && local.isLoopbackAddress())
        }

        @Throws(IOException::class)
        fun line(`in`: InputStream): String {
            val bytes = ByteArrayOutputStream()
            while (bytes.size() < 4096) {
                val ch = `in`.read()
                if (ch < 0) throw EOFException()
                if (ch == '\r'.toInt() && `in`.read() == '\n'.toInt()) return bytes.toString("US-ASCII")
                if (ch < 32 || ch > 126) throw Failure(400)
                bytes.write(ch)
            }
            throw Failure(400)
        }

        @Throws(Failure::class)
        private fun number(value: String?): Long {
            if (value == null) return -1
            return parseNumber(value, false)
        }

        @JvmStatic private external fun parseLength(value: String?, chunk: Boolean): Long

        @Throws(Failure::class)
        fun parseNumber(value: String?, chunk: Boolean): Long {
            var value = value
            if (NativeCore.READY) {
                val size = parseLength(value, chunk)
                if (size < 0) throw Failure(400)
                return size
            }
            if (chunk) value = value!!.split((";").toRegex(), 2).toTypedArray()[0]
            if (!value!!.matches((if (chunk) "[a-fA-F0-9]{1,15}" else "[0-9]{1,18}").toRegex())) throw Failure(400)
            return java.lang.Long.parseLong(value, if (chunk) 16 else 10)
        }

        @JvmStatic private external fun offerName0(item: String?, ext: String?): String?

        @Throws(IOException::class)
        fun offerName(item: String?, extension: String?): String? {
            if ((extension == null || extension.isEmpty()) && item!!.indexOf('%') < 0) return item
            if (NativeCore.READY) {
                val name = offerName0(item, extension)
                if (name != null) return name
            }
            var name = decode(item)
            if (extension != null && !extension.isEmpty()) {
                val ext = decode(extension)
                if (!FileTree.extension(name).equals(ext, ignoreCase = true)) name += "." + ext
            }
            return name
        }

        @Throws(IOException::class)
        private fun decode(text: String?): String {
            try {
                return URLDecoder.decode(text!!.replace("+", "%2B"), "UTF-8")
            } catch (e: IllegalArgumentException) {
                throw Failure(400)
            }
        }

        @Throws(IOException::class)
        private fun responseHeader(out: OutputStream, status: Int, type: String, length: Int) {
            val header = (
                "HTTP/1.1 " + status + (if (status == 200) " OK" else " Error") + "\r\n" +
                    "Connection: close\r\nContent-Type: " + type + "\r\nContent-Length: " + length +
                    "\r\nCache-Control: no-store\r\nReferrer-Policy: no-referrer\r\nX-Content-Type-Options: nosniff\r\n" +
                    "Content-Security-Policy: default-src 'none'; connect-src 'self'; img-src 'self'; " +
                    "script-src 'unsafe-inline'; style-src 'unsafe-inline'; frame-ancestors 'none'; base-uri 'none'\r\n\r\n"
                )
            out.write(header.toByteArray(StandardCharsets.US_ASCII))
        }

        @Throws(IOException::class)
        private fun reply(out: OutputStream, status: Int, type: String, data: ByteArray) {
            responseHeader(out, status, type, data.size)
            out.write(data)
            out.flush()
        }
    }
}
