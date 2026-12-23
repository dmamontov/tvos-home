package com.dmamontov.tvoshome

import android.os.Binder
import android.os.IBinder
import android.os.ParcelFileDescriptor
import java.io.IOException
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors

/** Owned by one watcher. Never keep a pipe open between polls. */
class VolumeDump : AutoCloseable {
    val reader: VolumeReader = VolumeReader()
    private var writer: ExecutorService? = null
    private var checked: Int = 0
    private var synchronous: Int = 0

    fun usesWorker(keys: Boolean): Boolean {
        return (synchronous and (if (keys) 2 else 1)) != 0
    }

    fun read(service: IBinder?, keys: Boolean): Int {
        if (service == null) return -1
        val bit = if (keys) 2 else 1
        val first = (checked and bit) == 0
        if (!usesWorker(keys) && !(service is Binder)) {
            try {
                val result = query(service, keys, true)
                checked = checked or bit
                // A vendor service may silently ignore one-way dump requests.
                if (!first || result >= (if (keys) 0 else 1)) return result
            } catch (unavailable: Exception) {
                // Keep the original synchronous protocol for this service.
            } catch (unavailable: LinkageError) {}
        }
        synchronous = synchronous or bit
        try {
            return query(service, keys, false)
        } catch (unavailable: Exception) {
            return -1
        } catch (unavailable: LinkageError) {
            return -1
        }
    }

    @Throws(Exception::class)
    private fun query(service: IBinder?, keys: Boolean, async: Boolean): Int {
        val pipe = ParcelFileDescriptor.createPipe()
        val out = pipe[1]
        var handedOff = false
        try {
            pipe[0].use({ `in` ->
                if (async) {
                    // Remote Binder duplicates the descriptor during the transaction.
                    // Close the local writer before reading so EOF can reach the reader.
                    service!!.dumpAsync(out.getFileDescriptor(), NO_ARGS)
                    out.close()
                    handedOff = true
                } else {
                    if (writer == null)
                        writer = Executors.newSingleThreadExecutor({ r ->
                            val t = Thread(r, "volume-dump-writer")
                            t.setDaemon(true)
                            t
                        })
                    writer!!.execute({
                        try {
                            out.use({ fd -> service!!.dump(fd.getFileDescriptor(), NO_ARGS) })
                        } catch (ignored: Exception) {} catch (ignored: LinkageError) {}
                    })
                    handedOff = true
                }
                return reader.readPipe(`in`, keys)
            })
        } finally
        {
            if (!handedOff) try {
                out.close()
            } catch (ignored: IOException) {}
        }
    }

    public override fun close() {
        // A queued synchronous call still owns its writing descriptor.
        if (writer != null) writer!!.shutdown()
    }

    companion object {
        private val NO_ARGS: Array<String?> = arrayOfNulls<String>(0)
    }
}
