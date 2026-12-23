package com.dmamontov.tvoshome

import java.io.EOFException
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.InputStream
import java.net.InetAddress
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/** One local sender and one separately approved file at a time. No install or open actions. */
class FileInbox
@Throws(IOException::class)
constructor(downloads: File, private val events: Events) {
    private val folder: File
    private var pending: Offer? = null
    private var closed: Boolean = false

    interface Events {
        fun ask(offer: Offer)
        fun progress(offer: Offer, received: Long, total: Long)
        fun finished(offer: Offer, saved: File?, status: Int)
    }

    class Offer(val name: String, val size: Long, val peer: InetAddress) {
        val decision: CountDownLatch = CountDownLatch(1)
        val ticket: String = "ok-" + UUID.randomUUID()
        var approved: Boolean = false
        var used: Boolean = false
        var deadline: Long = 0

        @Synchronized fun answer(yes: Boolean) {
            if (decision.getCount() == 0L) return
            approved = yes
            decision.countDown()
        }
    }

    class Failure(val status: Int) : IOException()

    init {
        folder = downloads.getAbsoluteFile()
        if ((
            folder != folder.getCanonicalFile() || (!folder.isDirectory() && !folder.mkdirs()) ||
                !folder.canWrite()
            )
        )
            throw IOException("Downloads unavailable")
        // A force-killed process cannot run finally. Only remove stale files created by this receiver.
        val old = folder.listFiles({ dir, name -> (name.startsWith(PREFIX) && name.matches(("\\.mitv-incoming-[0-9a-f-]{36}\\.part").toRegex())) })
        if (old != null)
            for (f in old)
                if (f.isFile() && f.lastModified() < System.currentTimeMillis() - 3600000L) f.delete()
    }

    @Throws(IOException::class)
    fun request(peer: InetAddress, name: String?, size: Long): String {
        val next = Offer(validName(name!!), size, peer)
        synchronized(this) {
            if (closed) throw Failure(410)
            if (pending != null) throw Failure(409)
            if (size < -1) throw Failure(400)
            checkSpace(size)
            pending = next
        }
        var status = 408
        try {
            events.ask(next)
            if (!next.decision.await(40, TimeUnit.SECONDS)) throw Failure(status)
            synchronized(this) {
                if (closed || pending != next) throw Failure(410)
                if (!next.approved) {
                    status = 403
                    throw Failure(status)
                }
                next.deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(45)
                status = 200
                return next.ticket
            }
        } catch (cancelled: InterruptedException) {
            Thread.currentThread().interrupt()
            throw Failure(410)
        } finally
        {
            if (status != 200) end(next, null, status)
        }
    }

    @Synchronized fun expire() {
        if ((
            pending != null && !pending!!.used && pending!!.deadline != 0L &&
                System.nanoTime() - pending!!.deadline >= 0
            )
        )
            end(pending, null, 408)
    }

    @Synchronized fun close() {
        closed = true
        if (pending != null) pending!!.answer(false)
        pending = null
    }

    @Synchronized private fun end(offer: Offer?, result: File?, status: Int) {
        if (pending != offer) return
        pending = null
        events.finished(offer!!, result, status)
    }

    @Throws(Failure::class)
    private fun checkSpace(bytes: Long) {
        val free = folder.getUsableSpace()
        if (free <= RESERVE || bytes > free - RESERVE) throw Failure(507)
    }

    @Synchronized
    @Throws(IOException::class)
    private fun commit(offer: Offer?, part: File): File {
        if (closed || pending != offer) throw Failure(410)
        val name = offer!!.name
        val dot = name.lastIndexOf('.')
        val stem = if (dot > 0) name.substring(0, dot) else name
        val suffix = if (dot > 0) name.substring(dot) else ""
        for (i in 0..999) {
            val target = File(folder, if (i == 0) name else stem + " (" + i + ")" + suffix)
            if (!FileTree.inside(folder, target) || !target.createNewFile()) continue
            if (part.renameTo(target)) return target
            target.delete() // Only our own empty reservation.
            throw IOException("Cannot finish upload")
        }
        throw Failure(409)
    }

    @Throws(IOException::class)
    fun save(peer: InetAddress, ticket: String, length: Long, request: ReceiveInput): File? {
        val offer: Offer?
        synchronized(this) {
            expire()
            offer = pending
            if ((
                closed || offer == null || offer.used || offer.deadline == 0L ||
                    offer.peer != peer || offer.ticket != ticket
                )
            )
                throw Failure(410)
            offer.used = true
        }
        val part = File(folder, PREFIX + UUID.randomUUID() + ".part")
        var result: File? = null
        var created = false
        var status = 500
        try {
            if (length < -1 || (offer!!.size >= 0 && length >= 0 && length != offer.size)) throw Failure(400)
            val total = if (length >= 0) length else offer.size
            checkSpace(total)
            if (!FileTree.inside(folder, part) || !part.createNewFile()) throw IOException()
            created = true
            var count: Long = 0
            var nextSpaceCheck: Long = 0
            var lastUpdate = System.nanoTime()
            events.progress(offer, 0, total)
            FileOutputStream(part).use({ out ->
                // The server rejects requests with neither size nor chunked framing.
                val input = request.body(length < 0)
                val block = request.transferBuffer(length < 0, total)
                while (length < 0 || count < length) {
                    val n = input.read(block, 0, if (length < 0) block.size else Math.min(block.size.toLong(), length - count).toInt())
                    if (n < 0) break
                    if (total >= 0 && n > total - count) throw Failure(400)
                    if (count >= nextSpaceCheck) {
                        checkSpace(if (total >= 0) total - count else n.toLong())
                        nextSpaceCheck = count + 1024 * 1024
                    }
                    out.write(block, 0, n)
                    count += n.toLong()
                    if (System.nanoTime() - lastUpdate > 200_000_000L) {
                        events.progress(offer, count, total)
                        lastUpdate = System.nanoTime()
                    }
                }
                if (total >= 0 && count != total) throw EOFException()
                out.getFD().sync()
            })
            result = commit(offer, part)
            status = 200
            return result
        } catch (e: Failure) {
            status = e.status
            throw e
        } catch (e: IOException) {
            status = if (folder.getUsableSpace() <= RESERVE) 507 else 400
            throw Failure(status)
        } finally
        {
            if (result == null && created) part.delete()
            end(offer, result, status)
        }
    }

    companion object {
        val RESERVE: Long = 64L * 1024 * 1024
        private const val PREFIX: String = ".mitv-incoming-"

        @Throws(Failure::class)
        fun validName(name: String): String {
            if (!FileTree.validName(name)) throw Failure(422)
            return name
        }
    }
}
