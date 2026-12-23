package com.dmamontov.tvoshome

import android.app.ActivityManager.RunningAppProcessInfo
import android.media.session.PlaybackState

/** JNI owns the hot paths. Fallbacks keep the non-NDK build usable. */
internal object HomePlan {
    const val JOIN = 0
    const val EXTRACT = 1
    const val DISSOLVE = 2

    // Higher values take precedence when more than one session or app is present.
    const val OFF = 0
    const val RESIDENT = 1
    const val WORKING = 2
    const val PAUSED = 3
    const val PLAYING = 4
    const val DISCONNECTED = 5

    const val APPS = 1
    const val HDMI = 2
    const val REFRESH_APPS = 4
    const val REFRESH_HDMI = 8

    @JvmStatic private external fun signals0(previous: Int, apps: Boolean, hdmi: Boolean): Int
    fun signals(previous: Int, apps: Boolean, hdmi: Boolean): Int {
        if (NativeCore.READY) return signals0(previous, apps, hdmi)
        var next = (if (apps) APPS else 0) or (if (hdmi) HDMI else 0)
        if (apps != (previous and APPS != 0)) next = next or REFRESH_APPS
        if (hdmi != (previous and HDMI != 0)) next = next or REFRESH_HDMI
        return next
    }

    @JvmStatic private external fun hdmi0(state: Int): Int
    fun hdmi(state: Int): Int = if (NativeCore.READY) hdmi0(state) else when (state) {
        android.media.tv.TvInputManager.INPUT_STATE_CONNECTED -> PLAYING
        android.media.tv.TvInputManager.INPUT_STATE_CONNECTED_STANDBY -> PAUSED
        android.media.tv.TvInputManager.INPUT_STATE_DISCONNECTED -> DISCONNECTED
        else -> OFF
    }

    @JvmStatic private external fun indicator0(importance: Int, playback: Int): Int
    @JvmStatic private external fun layout0(op: Int, size: Int, anchor: Int, item: Int, children: Int): IntArray?
    @JvmStatic private external fun next0(i: Int, n: Int, key: Int): Int
    @JvmStatic private external fun running0(list: String, names: Array<String?>): BooleanArray?
    @JvmStatic private external fun extract0(bytes: ByteArray, length: Int, user: Int): Int
    @JvmStatic private external fun frame0(dest: FloatArray, t: Float, x: Float, y: Float,
        w: Float, h: Float, width: Float, height: Float)

    fun layout(op: Int, size: Int, anchor: Int, item: Int, children: Int): IntArray? {
        if (NativeCore.READY && size <= 512 && children <= 512)
            return layout0(op, size, anchor, item, children)
        if (size !in 1..65536 || anchor !in 0 until size || children !in 0..512 || children == 1) return null
        if (op == JOIN) {
            if (item !in 0 until size || item == anchor || children == 512) return null
        } else if (op !in EXTRACT..DISSOLVE || children < 2 || op == EXTRACT && item !in 0 until children) return null
        val out = IntArray(size + children)
        var p = 0
        for (i in 0 until size) when {
            i != anchor -> if (op != JOIN || i != item) out[p++] = i
            op == JOIN -> out[p++] = -1
            op == EXTRACT -> {
                out[p++] = if (children == 2) item - 3 else -1
                out[p++] = -2 - item
            }
            else -> for (j in 0 until children) out[p++] = -2 - j
        }
        return out.copyOf(p)
    }

    fun next(i: Int, n: Int, key: Int): Int = if (NativeCore.READY) next0(i, n, key) else when {
        i !in 0 until n || n > 512 -> i
        key == 21 && i > 0 -> i - 1
        key == 22 && i + 1 < n -> i + 1
        key == 19 && i >= 4 -> i - 4
        key == 20 && (i / 4 + 1) * 4 < n -> minOf(i + 4, n - 1)
        else -> i
    }

    fun indicator(importance: Int, playback: Int = -1): Int {
        if (NativeCore.READY) return indicator0(importance, playback)
        return when (playback) {
            PlaybackState.STATE_PLAYING, PlaybackState.STATE_FAST_FORWARDING, PlaybackState.STATE_REWINDING -> PLAYING
            PlaybackState.STATE_PAUSED -> PAUSED
            PlaybackState.STATE_BUFFERING, PlaybackState.STATE_CONNECTING, PlaybackState.STATE_SKIPPING_TO_PREVIOUS,
            PlaybackState.STATE_SKIPPING_TO_NEXT, PlaybackState.STATE_SKIPPING_TO_QUEUE_ITEM -> WORKING
            else -> when {
                importance in 1 until RunningAppProcessInfo.IMPORTANCE_CACHED -> WORKING
                playback >= 0 || importance in RunningAppProcessInfo.IMPORTANCE_CACHED until
                    RunningAppProcessInfo.IMPORTANCE_GONE -> RESIDENT
                else -> OFF
            }
        }
    }

    fun processes(bytes: ByteArray, length: Int, user: Int): String? {
        if (length !in 1..minOf(bytes.size, 65536) || user < 0) return null
        if (NativeCore.READY) {
            val n = extract0(bytes, length, user)
            return if (n > 0) String(bytes, 0, n, Charsets.US_ASCII) else null
        }
        val row = Regex("""(?:^| )[1-9][0-9]*:([^ /]+)/u$user[as]""")
        return String(bytes, 0, length, Charsets.US_ASCII).lineSequence()
            .filter { it.trimStart().startsWith("Proc #") }
            .mapNotNull { row.find(it)?.groupValues?.get(1) }.joinToString("\n").ifEmpty { null }
    }

    fun processNames(rows: String, legacy: Boolean): String? {
        val lines=rows.trim().lineSequence()
        val header=lines.first().trim()
        if (!legacy) return rows.takeIf { header=="NAME" || header=="CMD" }
        if (!header.startsWith("USER") || !header.contains("PID") || !header.endsWith("NAME")) return null
        return lines.drop(1).map { it.trim().substringAfterLast(' ').substringAfterLast('\t') }
            .filter { it.isNotEmpty() }.joinToString("\n").ifEmpty { null }
    }

    fun running(list: String, names: Array<String?>): BooleanArray {
        if (NativeCore.READY) running0(list, names)?.let { return it }
        val active = list.lineSequence().map { it.trim().substringBefore(':') }.toHashSet()
        return BooleanArray(names.size) { !names[it].isNullOrEmpty() && active.contains(names[it]) }
    }

    fun frame(out: FloatArray, t: Float, x: Float, y: Float, w: Float, h: Float, width: Float, height: Float) {
        if (out.size < 6) return
        if (NativeCore.READY) return frame0(out, t, x, y, w, h, width, height)
        val f = if (t.isNaN()) 0f else t.coerceIn(0f, 1f)
        val r = 1f - f
        val v = r*r*r
        out[0] = x * (1f-v)
        out[1] = y * (1f-v)
        out[2] = w + (width-w) * v
        out[3] = h + (height-h) * v
        out[4] = if (f < .5f) .8f + .4f*f else 2f*r
        out[5] = (1f-v) * h
    }
}
