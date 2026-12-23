package com.dmamontov.tvoshome

import android.graphics.Bitmap
import android.os.Build
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.lang.ref.WeakReference

/** Last successful history cover. The player owns the image, which can disappear at any time. */
class PlaybackArt {
    private var image: WeakReference<Bitmap>? = null
    private var generation: Int = 0
    private var target: File? = null
    private var size: Long = 0
    private var modified: Long = 0

    private fun matches(source: Bitmap, file: File): Boolean {
        val before = if (image == null) null else image!!.get()
        if ((
            before == null || before.isRecycled() || before.getGenerationId() != generation ||
                file != target || file.length() != size || file.lastModified() != modified
            )
        )
            return false
        if (before == source) return true
        // Binder can return a different wrapper for the same immutable cover.
        // Comparing hardware buffers can force a GPU readback.
        if ((
            source.isMutable() || before.isMutable() || source.getConfig() != before.getConfig() ||
                source.getWidth() != before.getWidth() || source.getHeight() != before.getHeight() ||
                source.hasAlpha() != before.hasAlpha() ||
                source.isPremultiplied() != before.isPremultiplied() ||
                source.getDensity() != before.getDensity()
            )
        )
            return false
        if ((Build.VERSION.SDK_INT >= 26 && ((source.getConfig() == Bitmap.Config.HARDWARE || source.getColorSpace() != before.getColorSpace()))))
            return false
        return before.sameAs(source)
    }

    // Called under the Store lock. Only skip an encode when the exact input
    // pixels and the private file from the last successful write are intact.
    @Throws(IOException::class)
    fun save(source: Bitmap, file: File): Boolean {
        if (matches(source, file)) return false
        image = null
        val id = source.getGenerationId()
        val scale = Math.min(1f, 960f / source.getWidth())
        val small = if (scale < 1f)
            Bitmap.createScaledBitmap(
                source,
                Math.round(source.getWidth() * scale),
                Math.max(1, Math.round(source.getHeight() * scale)),
                true
            )
        else
            source
        val success: Boolean
        try {
            FileOutputStream(file).use({ out -> success = small.compress(Bitmap.CompressFormat.JPEG, 88, out) })
        } finally
        {
            if (small != source) small.recycle()
        }
        if (success && source.getGenerationId() == id && file.length() > 0) {
            generation = id
            image = WeakReference<Bitmap>(source)
            target = file
            size = file.length()
            modified = file.lastModified()
        }
        return true
    }
}
