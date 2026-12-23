package com.dmamontov.tvoshome

import android.graphics.Bitmap
import java.util.concurrent.Executor

/** Full-resolution focus artwork. Only the selected tile and its four neighbours stay warm. */
class DockLifts(private val worker: Executor) {

    // Most recent first. Identity keys and five slots suffice. All changes
    // under the same lock as warm-up publication, never recycle published art.
    private val cache: Array<Lift?> = arrayOfNulls<Lift>(5)
    private var size: Int = 0

    @Volatile private var generation: Int = 0
    private var frame: DockFace? = null
    class Lift(var still: Bitmap, val face: Bitmap, val mark: Bitmap?)

    @Synchronized private fun find(still: Bitmap): Lift? {
        var i = 0
        while (i < size) {
            val hit = cache[i]
            if (hit!!.still != still) {
                ++i
                continue
            }
            while (i > 0) {
                cache[i] = cache[i - 1]
                --i
            }
            cache[0] = hit
            return hit
        }
        return null
    }

    private fun remember(lift: Lift) {
        if (size < cache.size) ++size
        for (i in size - 1 downTo 1) cache[i] = cache[i - 1]
        cache[0] = lift
    }

    @Synchronized fun retain(focus: Bitmap?, left: Bitmap?, right: Bitmap?, up: Bitmap?, down: Bitmap?) {
        var kept = 0
        for (i in 0 until size) {
            val key = cache[i]!!.still
            if (key == focus || key == left || key == right || key == up || key == down)
                cache[kept++] = cache[i]
        }
        while (size > kept) cache[--size] = null
    }

    // Borrow under the cache lock, paint outside it. The UI never waits for a
    // background render or mutates the worker's shaders. Retain at most one frame.
    fun face(source: Bitmap?, plate: DockLayer?, w: Int, h: Int): Bitmap {
        var local: DockFace?
        val request: Int
        synchronized(this) {
            request = generation
            local = frame
            frame = null
        }
        if (local == null || !local!!.fits(w, h)) local = DockFace(w, h)
        val result = if (plate != null) plate.face(local!!) else local!!.draw(source)
        synchronized(this) {
            if (request == generation && frame == null) frame = local
        }
        return result
    }

    // A still contains the logo. On focus that logo moves independently, so
    // reconstruct its exact background with the same shader used for the still.
    private fun render(still: Bitmap, plate: DockLayer?, sheen: Bitmap, symbol: TvArtwork.Symbol?): Lift {
        val face = if (plate == null)
            still
        else
            face(null, plate, still.getWidth(), still.getHeight())
        try {
            return Lift(
                still,
                MainActivity.AppTile.bakeLift(face, sheen),
                if (symbol == null) null else symbol.pixels.bitmap()
            )
        } finally
        {
            if (face != still) face.recycle()
        }
    }

    fun focused(still: Bitmap, plate: DockLayer?, sheen: Bitmap?, symbol: TvArtwork.Symbol?): Lift? {
        var lift = find(still)
        if (lift != null) return lift
        val rendered = render(still, plate, sheen!!, symbol)
        synchronized(this) {
            // A background render may have finished while the UI was drawing.
            lift = find(still)
            if (lift == null) {
                remember(rendered)
                return rendered
            }
        }
        rendered.face.recycle() // Never published to a view or cache.
        return lift
    }

    fun warm(still: Bitmap, plate: DockLayer?, sheen: Bitmap?, symbol: TvArtwork.Symbol?) {
        if (find(still) != null) return
        val request = generation
        worker.execute({
            if (request != generation || find(still) != null) return@execute
            val lift = render(still, plate, sheen!!, symbol)
            synchronized(this) {
                if (request != generation || find(still) != null) {
                    lift.face.recycle()
                    return@execute
                }
                remember(lift)
            }
            lift.face.prepareToDraw()
            if (android.os.Build.VERSION.SDK_INT <= 28 && lift.mark != null) lift.mark.prepareToDraw()
        })
    }

    @Synchronized fun warmMarkBytes(): Int {
        var bytes = 0
        for (i in 0 until size) {
            if (cache[i]!!.mark != null) bytes += cache[i]!!.mark!!.getAllocationByteCount()
        }
        return bytes
    }

    @Synchronized fun warmFaceBytes(): Int {
        var bytes = 0
        for (i in 0 until size) bytes += cache[i]!!.face.getAllocationByteCount()
        return bytes
    }

    @Synchronized fun cancelWarmup() {
        generation++
    }

    @Synchronized fun clear() {
        cancelWarmup()
        frame = null
        while (size > 0) cache[--size] = null
    }
}
