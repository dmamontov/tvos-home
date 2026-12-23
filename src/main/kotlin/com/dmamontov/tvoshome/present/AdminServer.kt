// Ported to Kotlin and modified by dmamontov for tvOS Home.
package com.dmamontov.tvoshome.present

import android.content.Context
import android.util.Log
import com.dmamontov.tvoshome.NativeCore
import com.dmamontov.tvoshome.UploadFile
import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.io.RandomAccessFile
import java.net.ServerSocket
import java.net.Socket
import java.net.SocketException
import java.net.URLDecoder
import java.nio.charset.StandardCharsets
import java.util.HashMap
import java.util.Locale
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit

/**
 * The presentation server on port 8080 replaces NanoHTTPD in pb-marketer-tv.
 *
 *   GET  /api/info                     (no auth)  name, port, URLs, pairing required
 *   POST /api/pair {pin}               (no auth)  -> {token}
 *   GET  /api/media                    list        POST /api/media  multipart upload (field "file")
 *   DELETE /api/media/{id}                         GET  /api/media/{id}/file  (thumbnails/previews)
 *   GET/PUT /api/playlist (+ /api/playlists, /api/playlists/{id}[/activate] aliases)
 *   GET  /api/playback/status          POST /api/playback/control {command}
 *
 * Authorised calls carry "Authorization: Bearer &lt;token&gt;" (or ?token= for media file URLs).
 */
class AdminServer(c: Context, private val repo: Repo?, private val pairing: Pairing?, private val gateway: Gateway) {

    private val context: Context
    private val pool: ThreadPoolExecutor = ThreadPoolExecutor(
        6,
        6,
        30,
        TimeUnit.SECONDS,
        LinkedBlockingQueue<Runnable>()
    )

    @Volatile private var socket: ServerSocket? = null
    private var acceptor: Thread? = null

    interface Gateway {
        fun reload()

        fun control(command: String): Boolean

        fun status(): Model.Status
    }

    init {
        this.context = c.getApplicationContext()
        // Presenter keeps the server for reuse. Idle workers need not live as long as Home.
        pool.allowCoreThreadTimeOut(true)
    }

    @Synchronized
    @Throws(IOException::class)
    fun start() {
        if (socket != null && !socket!!.isClosed()) return
        val s = ServerSocket()
        s.setReuseAddress(true)
        s.bind(java.net.InetSocketAddress(PORT))
        socket = s
        acceptor = Thread({
            while (!s.isClosed()) {
                try {
                    val client = s.accept()
                    pool.execute({ handle(client) })
                } catch (e: IOException) {
                    if (!s.isClosed()) Log.w(TAG, "accept: " + e)
                }
            }
        }, "present-http")
        acceptor!!.start()
    }

    @Synchronized fun stop() {
        try {
            if (socket != null) socket!!.close()
        } catch (ignored: IOException) {}

        socket = null
    }

    fun running(): Boolean {
        val s = socket
        return s != null && !s.isClosed()
    }

    // ------------------------------------------------------------------ request handling

    class Req {
        var method: String? = null
        var path: String? = null
        val headers: MutableMap<String, String> = HashMap<String, String>()
        val query: MutableMap<String, String> = HashMap<String, String>()
        var body: InputStream? = null
        var contentLength: Long = 0
    }

    private fun handle(client: Socket) {
        try {
            client.use({ c ->
                c.setSoTimeout(60000)
                val `in` = BufferedInputStream(c.getInputStream(), 4096)
                val out = c.getOutputStream()
                val r = parse(`in`)
                if (r == null) return
                try {
                    route(r, out)
                } catch (e: Exception) {
                    Log.w(TAG, r.method + " " + r.path + ": " + e)
                    json(out, 500, JSONObject().put("error", if (e.message == null) "Unexpected server error" else e.message))
                }
            })
        } catch (ignored: SocketException) {} catch (e: Exception) {
            Log.w(TAG, "connection: " + e)
        }
    }

    @Throws(Exception::class)
    private fun route(r: Req?, out: OutputStream) {
        val p = r!!.path
        if ("OPTIONS" == r.method) {
            send(out, 200, "text/plain; charset=utf-8", ByteArray(0))
            return
        }
        // Web app
        if (p == "/" || p == "/index.html") {
            asset(out, "index.html", "text/html; charset=utf-8")
            return
        }
        if (p == "/app.css") {
            asset(out, "app.css", "text/css; charset=utf-8")
            return
        }
        if (p == "/app.js") {
            asset(out, "app.js", "application/javascript; charset=utf-8")
            return
        }
        if (p == "/logo.png") {
            asset(out, "logo.png", "image/png")
            return
        }
        if (p == "/icon.svg") {
            asset(out, "icon.svg", "image/svg+xml")
            return
        }
        if (p == "/api/info") {
            json(out, 200, info())
            return
        }
        if (p == "/api/pair" && "POST" == r.method) {
            val token = pairing!!.pair(body(r).optString("pin"))
            if (token == null)
                json(out, 403, JSONObject().put("error", "That PIN doesn\u2019t match the one on the TV."))
            else
                json(out, 200, JSONObject().put("token", token))
            return
        }
        if (!p!!.startsWith("/api/")) {
            asset(out, "index.html", "text/html; charset=utf-8")
            return
        }

        val auth = r.headers["authorization"] ?: ""
        val token = if (auth.startsWith("Bearer")) auth.substring(6).trim({ it <= ' ' }) else r.query.get("token")
        if (!pairing!!.valid(token)) {
            drain(r)
            json(out, 401, JSONObject().put("error", "Pair with the TV PIN first"))
            return
        }
        val seg = p.replace(("^/+|/+$").toRegex(), "").split(("/").toRegex()).dropLastWhile({ it.isEmpty() }).toTypedArray()

        if (p == "/api/media" && "GET" == r.method) {
            val media = repo!!.listMedia()
            sendHeader(out, 200, JSON_TYPE, media.finish())
            media.writeTo(out)
            out.flush()
        } else if (p == "/api/media" && "POST" == r.method) {
            upload(r, out)
        } else if (seg.size == 4 && seg[1] == "media" && seg[3] == "file" && "GET" == r.method) {
            mediaFile(r, out, seg[2])
        } else if (seg.size == 3 && seg[1] == "media" && "DELETE" == r.method) {
            if (!repo!!.deleteMedia(seg[2]))
                json(out, 404, JSONObject().put("error", "Media item not found"))
            else {
                gateway.reload()
                json(out, 200, JSONObject().put("deleted", true))
            }
        } else if ((p == "/api/playlist" || p == "/api/playlists") && "GET" == r.method) {
            send(out, 200, JSON_TYPE, PresentationWire.playlist(repo!!.playlist(), p == "/api/playlists"))
        } else if (seg.size == 3 && seg[1] == "playlists" && "GET" == r.method) {
            send(out, 200, JSON_TYPE, PresentationWire.playlist(repo!!.playlist(), false))
        } else if ((
            (p == "/api/playlist" && "PUT" == r.method) ||
                (p == "/api/playlists" && "POST" == r.method) ||
                (seg.size == 3 && seg[1] == "playlists" && "PUT" == r.method)
            )
        ) {
            savePlaylist(r, out, if ("POST" == r.method) 201 else 200)
        } else if (seg.size == 3 && seg[1] == "playlists" && "DELETE" == r.method) {
            json(out, 400, JSONObject().put("error", "Default playlist cannot be deleted"))
        } else if (seg.size == 4 && seg[1] == "playlists" && seg[3] == "activate" && "POST" == r.method) {
            gateway.reload()
            send(out, 200, JSON_TYPE, PresentationWire.playlist(repo!!.playlist(), false))
        } else if (p == "/api/playback/status" && "GET" == r.method) {
            send(out, 200, JSON_TYPE, PresentationWire.playback(gateway.status()))
        } else if (p == "/api/playback/control" && "POST" == r.method) {
            val cmd = body(r).optString("command").lowercase(Locale.US)
            if (!cmd.matches(("play|pause|next|previous|restart|showconnectioninfo|connectinfo|connection").toRegex())) {
                json(out, 400, JSONObject().put("error", "Unsupported playback command"))
            } else if (!gateway.control(cmd)) {
                json(out, 409, JSONObject().put("error", "Presentation isn\u2019t on screen. Start it from the TV or turn on \u201cStart on boot\u201d."))
            } else {
                json(out, 200, JSONObject().put("accepted", true))
            }
        } else {
            drain(r)
            json(out, 404, JSONObject().put("error", "Endpoint not found"))
        }
    }

    @Throws(Exception::class)
    private fun info(): JSONObject {
        var version = ""
        try {
            version = context.getPackageManager().getPackageInfo(context.getPackageName(), 0).versionName
        } catch (ignored: Exception) {}

        return JSONObject()
            .put("name", "tvOS Presentation")
            .put("device", android.os.Build.MODEL)
            .put("port", PORT)
            .put("urls", JSONArray(Net.urls(PORT)))
            .put("versionName", version)
            .put("pairingRequired", true)
    }

    @Throws(Exception::class)
    private fun savePlaylist(r: Req?, out: OutputStream, okStatus: Int) {
        val edit = Model.PlaylistEdit(body(r))
        if (!edit.errors.isEmpty()) {
            json(out, 400, JSONObject().put("errors", JSONArray(edit.errors)))
            return
        }
        val p = repo!!.savePlaylist(edit)
        gateway.reload()
        send(out, okStatus, JSON_TYPE, PresentationWire.playlist(p, false))
    }

    // ------------------------------------------------------------------ uploads

    /**
     * Streams the request body to a temp file, then extracts the file part (multipart/form-data,
     * field "file") or treats the whole body as the file (raw upload with X-File-Name).
     */
    @Throws(Exception::class)
    private fun upload(r: Req?, out: OutputStream) {
        val dir = File(context.getCacheDir(), "uploads")
        dir.mkdirs()
        val raw = File.createTempFile("body", ".part", dir)
        var payload: File? = raw
        try {
            FileOutputStream(raw).use({ fo -> copy(r!!.body, fo, r.contentLength) })
            val type = r!!.headers["content-type"] ?: ""
            var name = header(r, "x-file-name")
            var mime = header(r, "x-file-type")
            val b = type.indexOf("boundary=")
            if (type.startsWith("multipart/form-data") && b > 0) {
                val boundary = type.substring(b + 9).replace("\"", "").trim({ it <= ' ' })
                val mp = Multipart.extract(raw, boundary, dir)
                if (mp.file == null) {
                    json(out, 400, JSONObject().put("error", "Upload form field named file is required"))
                    return
                }
                payload = mp.file
                if (mp.fileName != null && !mp.fileName!!.isEmpty()) name = mp.fileName
                if (mp.fields.containsKey("originalName")) name = mp.fields.get("originalName")
                if (mp.fields.containsKey("mimeType")) mime = mp.fields.get("mimeType")
            }
            val m = repo!!.saveUpload(payload, if (name == null) "upload" else name, mime)
            json(out, 201, JSONObject().put("media", m.toJson()))
        } finally
        {
            if (payload !== raw) payload!!.delete()
            raw.delete()
        }
    }

    /** Minimal multipart parser over a file on disk (memory stays flat for large videos). */
    class Multipart {
        var file: File? = null
        var fileName: String? = null
        val fields: MutableMap<String, String> = HashMap<String, String>()

        companion object {

            @Throws(IOException::class)
            fun extract(body: File, boundary: String, dir: File): Multipart {
                val m = Multipart()
                val delim = ("--" + boundary).toByteArray(StandardCharsets.ISO_8859_1)
                val headersEnd = "\r\n\r\n".toByteArray(StandardCharsets.ISO_8859_1)
                val nextPart = ("\r\n--" + boundary).toByteArray(StandardCharsets.ISO_8859_1)
                try {
                    RandomAccessFile(body, "r").use({ f ->
                        UploadFile(f).use({ parts ->
                            var pos = parts.find(delim, 0)
                            while (pos >= 0) {
                                val headStart = pos + delim.size
                                f.seek(headStart)
                                val a = f.read()
                                val b2 = f.read()
                                if (a == '-'.toInt() && b2 == '-'.toInt()) break // closing delimiter
                                val hEnd = parts.find(headersEnd, headStart)
                                if (hEnd < 0) break
                                val hb = ByteArray((hEnd - headStart).toInt())
                                f.seek(headStart)
                                f.readFully(hb)
                                val headers = String(hb, StandardCharsets.UTF_8)
                                val dataStart = hEnd + 4
                                val next = parts.find(nextPart, dataStart)
                                if (next < 0) break
                                val fieldName: String?
                                val fn: String?
                                val spans = if (NativeCore.READY) PresentationWire.fields0(headers) else -1
                                if (spans != -1L) {
                                    fieldName = PresentationWire.field(headers, (spans.ushr(32)).toInt())
                                    fn = PresentationWire.field(headers, spans.toInt())
                                } else {
                                    var disp = ""
                                    for (hl in headers.split(("\r\n").toRegex()).dropLastWhile({ it.isEmpty() }).toTypedArray()) {
                                        if (hl.lowercase(Locale.US).startsWith("content-disposition")) disp = hl
                                    }
                                    fieldName = param(disp, "name")
                                    fn = param(disp, "filename")
                                }
                                if (fn != null && m.file == null) { // first file part (the UI sends it as "file")
                                    m.file = File.createTempFile("file", ".bin", dir)
                                    FileOutputStream(m.file).use({ o -> parts.copy(o, dataStart, next) })
                                    m.fileName = fn
                                } else if (fieldName != null && next - dataStart < 64 * 1024) {
                                    val vb = ByteArray((next - dataStart).toInt())
                                    f.seek(dataStart)
                                    f.readFully(vb)
                                    m.fields.put(fieldName, String(vb, StandardCharsets.UTF_8))
                                }
                                pos = next + 2
                            }
                        })
                    })
                } catch (error: IOException) {
                    if (m.file != null) m.file!!.delete()
                    throw error
                } catch (error: RuntimeException) {
                    if (m.file != null) m.file!!.delete()
                    throw error
                }

                return m
            }

            fun param(disp: String, key: String): String? {
                val k = key + "=\""
                var i = disp.indexOf("; " + k)
                if (i < 0) i = disp.indexOf(";" + k)
                if (i < 0) return null
                val s = disp.indexOf('"', i) + 1
                val e = disp.indexOf('"', s)
                return if (e > s) disp.substring(s, e) else ""
            }
        }
    }

    // ------------------------------------------------------------------ media files

    @Throws(IOException::class)
    private fun mediaFile(r: Req?, out: OutputStream, id: String) {
        val m = repo!!.getMedia(id)
        val f = if (m == null) null else repo.file(m)
        if (f == null || !f.exists()) {
            send(out, 404, "text/plain; charset=utf-8", "Not found".toByteArray(StandardCharsets.UTF_8))
            return
        }
        val len = f.length()
        val head = (
            "HTTP/1.1 200 OK\r\nContent-Type: " + m!!.mimeType + "\r\nContent-Length: " + len +
                "\r\nCache-Control: private, max-age=3600\r\nAccess-Control-Allow-Origin: *\r\nConnection: close\r\n\r\n"
            )
        out.write(head.toByteArray(StandardCharsets.ISO_8859_1))
        FileInputStream(f).use({ `in` -> copy(`in`, out, len) })
        out.flush()
    }

    // ------------------------------------------------------------------ io helpers

    @Throws(IOException::class)
    private fun asset(out: OutputStream, name: String, type: String) {
        context.getAssets().open("present/" + name).use({ `in` ->
            val hint = Math.max(1024, Math.min(256 * 1024, `in`.available()))
            val b = ByteArrayOutputStream(hint)
            copy(`in`, b, java.lang.Long.MAX_VALUE, Math.min(16384, hint))
            sendHeader(out, 200, type, b.size().toLong())
            b.writeTo(out)
            out.flush()
        })
    }

    companion object {
        const val PORT: Int = 8080
        private const val TAG: String = "tvOSPresent"
        private const val JSON_TYPE: String = "application/json; charset=utf-8"

        @Throws(IOException::class)
        private fun parse(`in`: InputStream): Req? {
            val lineBytes = ByteArrayOutputStream(256)
            val line = readLine(`in`, lineBytes)
            if (line == null || line.isEmpty()) return null
            val parts = line.split((" ").toRegex()).dropLastWhile({ it.isEmpty() }).toTypedArray()
            if (parts.size < 2) return null
            val r = Req()
            r.method = parts[0].uppercase(Locale.US)
            val target = parts[1]
            val q = target.indexOf('?')
            r.path = decode(if (q < 0) target else target.substring(0, q))
            if (q >= 0) {
                for (kv in target.substring(q + 1).split(("&").toRegex()).dropLastWhile({ it.isEmpty() }).toTypedArray()) {
                    val e = kv.indexOf('=')
                    if (e > 0) r.query.put(decode(kv.substring(0, e))!!, decode(kv.substring(e + 1))!!)
                }
            }
            while (true) {
                val h = readLine(`in`, lineBytes) ?: break
                if (h.isEmpty()) break
                val colon = h.indexOf(':')
                if (colon > 0) r.headers.put(h.substring(0, colon).trim({ it <= ' ' }).lowercase(Locale.US), h.substring(colon + 1).trim({ it <= ' ' }))
            }
            try {
                r.contentLength = java.lang.Long.parseLong(r.headers["content-length"] ?: "0")
            } catch (e: NumberFormatException) {
                r.contentLength = 0
            }

            r.body = `in`
            return r
        }

        @Throws(IOException::class)
        private fun readLine(`in`: InputStream, b: ByteArrayOutputStream): String? {
            b.reset()
            var ch: Int
            while (true) {
                ch = `in`.read()
                if (ch == -1) break
                if (ch == '\n'.toInt()) break
                if (ch != '\r'.toInt()) b.write(ch)
                if (b.size() > 16 * 1024) throw IOException("header too long")
            }
            if (ch == -1 && b.size() == 0) return null
            return b.toString("ISO-8859-1")
        }

        private fun header(r: Req?, key: String): String? {
            val v = r!!.headers.get(key)
            return if (v == null || v.isEmpty()) null else decode(v)
        }

        @Throws(Exception::class)
        private fun body(r: Req?): JSONObject {
            if (r!!.contentLength <= 0) return JSONObject()
            val s: String
            if (r.contentLength <= 1 shl 20) {
                val bytes = ByteArray(r.contentLength.toInt())
                var offset = 0
                while (offset < bytes.size) {
                    val n = r.body!!.read(bytes, offset, bytes.size - offset)
                    if (n < 0) break
                    offset += n
                }
                s = String(bytes, 0, offset, StandardCharsets.UTF_8).trim({ it <= ' ' })
            } else {
                val b = ByteArrayOutputStream(1 shl 20)
                copy(r.body, b, r.contentLength)
                s = b.toString("UTF-8").trim({ it <= ' ' })
            }
            return if (s.isEmpty()) JSONObject() else JSONObject(s)
        }

        @Throws(IOException::class)
        private fun drain(r: Req?) {
            if (r!!.contentLength > 0)
                copy(
                    r.body,
                    object : OutputStream() {
                        public override fun write(b: Int) {}
                        public override fun write(b: ByteArray, o: Int, l: Int) {}
                    },
                    r.contentLength
                )
        }

        @Throws(IOException::class)
        private fun copy(`in`: InputStream?, out: OutputStream, limit: Long, block: Int = 64 * 1024) {
            if (limit <= 0) return
            val buf = ByteArray(Math.min(block.toLong(), limit).toInt())
            var left = limit
            while (left > 0) {
                val n = `in`!!.read(buf, 0, Math.min(buf.size.toLong(), left).toInt())
                if (n < 0) break
                out.write(buf, 0, n)
                left -= n.toLong()
            }
        }

        @Throws(IOException::class)
        private fun json(out: OutputStream, status: Int, j: JSONObject) {
            send(out, status, JSON_TYPE, j.toString().toByteArray(StandardCharsets.UTF_8))
        }

        @Throws(IOException::class)
        private fun send(out: OutputStream, status: Int, type: String, body: ByteArray?) {
            sendHeader(out, status, type, body!!.size.toLong())
            out.write(body)
            out.flush()
        }

        @Throws(IOException::class)
        private fun sendHeader(out: OutputStream, status: Int, type: String, size: Long) {
            val head = (
                "HTTP/1.1 " + status + " " + reason(status) + "\r\n" +
                    "Content-Type: " + type + "\r\n" +
                    "Content-Length: " + size + "\r\n" +
                    "Access-Control-Allow-Origin: *\r\n" +
                    "Access-Control-Allow-Headers: Authorization, Content-Type, X-File-Name, X-File-Type\r\n" +
                    "Access-Control-Allow-Methods: GET, POST, PUT, DELETE, OPTIONS\r\n" +
                    "Cache-Control: no-store\r\n" +
                    "Connection: close\r\n\r\n"
                )
            out.write(head.toByteArray(StandardCharsets.ISO_8859_1))
        }

        private fun reason(s: Int): String {
            when (s) {
                200 -> return "OK"
                201 -> return "Created"
                400 -> return "Bad Request"
                401 -> return "Unauthorized"
                403 -> return "Forbidden"
                404 -> return "Not Found"
                409 -> return "Conflict"
                else -> return "Internal Server Error"
            }
        }

        private fun decode(s: String?): String? {
            try {
                return URLDecoder.decode(s, "UTF-8")
            } catch (e: Exception) {
                return s
            }
        }
    }
}
