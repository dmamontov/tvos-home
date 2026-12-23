package com.dmamontov.tvoshome.present

import com.dmamontov.tvoshome.NativeCore
import org.json.JSONObject

/** Confined to the presentation's main thread. Keep the pause threshold,
 * previous offset and number of stalled frames across WebView replies. */
class PageScroll {
    private val state: DoubleArray = DoubleArray(3)
    private var lastSpeed: Int = 0
    private var script: String? = null

    fun reset(height: Int) {
        state[0] = Math.max(1, height) * PAUSE_EVERY
        state[2] = 0.0
        state[1] = state[2]
    }

    fun script(speed: Int): String? {
        val clamped = Math.max(5, Math.min(1000, speed))
        if (script != null && clamped == lastSpeed) return script
        val px = Math.max(1.0, clamped * TICK_MS / 1000.0)
        lastSpeed = clamped
        script = (
            "(function(){var root=document.scrollingElement||document.documentElement||document.body;" +
                "var body=document.body||root;" +
                "var height=Math.max(root.scrollHeight||0,body.scrollHeight||0,root.offsetHeight||0,body.offsetHeight||0,root.clientHeight||0);" +
                "var viewport=window.innerHeight||root.clientHeight||0;var max=Math.max(0,height-viewport);" +
                "var before=window.pageYOffset||root.scrollTop||document.documentElement.scrollTop||0;" +
                "var next=Math.min(max,before+" + px + ");window.scrollTo(0,next);root.scrollTop=next;" +
                "document.documentElement.scrollTop=next;" +
                "var after=window.pageYOffset||root.scrollTop||document.documentElement.scrollTop||0;" +
                "return {y:after,max:max,viewport:viewport,moved:after>before+0.5,done:max<=1||after>=max-1};})();"
            )
        return script
    }

    fun step(text: String?, height: Int, duration: Int, pause: Int): Long {
        if (NativeCore.READY) {
            val result = step0(state, text, duration, pause)
            if (result != java.lang.Long.MIN_VALUE) return result
        }
        return stepFallback(state, text, height, duration, pause)
    }

    companion object {
        const val TICK_MS: Long = 80
        private const val PAUSE_EVERY: Double = .85
        fun pauseMs(seconds: Int): Long {
            return Math.max(0, Math.min(300, seconds)) * 1000L
        }

        // The complement of a delay advances to the next slide (including ~0).
        @JvmStatic external fun step0(state: DoubleArray, text: String?, duration: Int, pause: Int): Long

        fun stepFallback(state: DoubleArray, text: String?, height: Int, duration: Int, pause: Int): Long {
            var m: JSONObject? = null
            try {
                m = JSONObject(if (text == null) "" else text)
            } catch (ignored: Exception) {}

            val y = if (m == null) 0.0 else m.optDouble("y", 0.0)
            val max = if (m == null) 0.0 else m.optDouble("max", 0.0)
            val viewport = Math.max(1.0, if (m == null) height.toDouble() else m.optDouble("viewport", height.toDouble()))
            val forward = y > state[1] + .5
            val moved = if (m == null) forward else m.optBoolean("moved", forward)
            val done = if (m == null) max <= 1 else m.optBoolean("done", max <= 1)
            state[2] = if (moved || forward) 0.0 else state[2] + 1
            state[1] = y
            if (max <= 1) return (Math.max(1, duration) * 1000L).inv()
            if (done || state[2] >= 12) return pauseMs(pause).inv()
            if (y >= state[0]) {
                state[0] = y + viewport * PAUSE_EVERY
                return pauseMs(pause)
            }
            return TICK_MS
        }
    }
}
