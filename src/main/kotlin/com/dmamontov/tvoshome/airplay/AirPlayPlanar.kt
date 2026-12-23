package com.dmamontov.tvoshome

import android.media.MediaFormat
import android.opengl.EGL14
import android.view.Surface
import io.github.jqssun.airplay.renderer.EglCore
import java.nio.ByteBuffer

/** Only accessed on the painting looper. A null buffer redraws a static desktop. */
internal class AirPlayPlanar(private val width: Int, private val height: Int) {
    private val objects = IntArray(10)
    private var egl: EglCore? = null
    private var window = EGL14.EGL_NO_SURFACE
    private var bound: Surface? = null
    private var generation = -1
    private var stride = 0
    private var slice = 0
    private var full = false
    private var sd = false
    private var sw = 0
    private var sh = 0

    fun format(f: MediaFormat) {
        fun value(key: String, fallback: Int = 0) =
            if (f.containsKey(key)) f.getInteger(key) else fallback
        check(value("color-format") == 19 && value("crop-left")==0 && value("crop-top")==0)
        stride = value("stride", value("width"))
        slice = value("slice-height", value("height"))
        full = value("color-range") == MediaFormat.COLOR_RANGE_FULL
        val standard = value("color-standard")
        sd = standard == MediaFormat.COLOR_STANDARD_BT601_PAL || standard == MediaFormat.COLOR_STANDARD_BT601_NTSC
    }

    fun draw(data: ByteBuffer?, offset: Int, surface: Surface?, revision: Int, zoom: Int) {
        if (data == null && objects[0] == 0) return
        val core = egl ?: EglCore().also { egl = it }
        if (surface !== bound || revision != generation || surface?.isValid != true) {
            check(core.makeCurrent())
            if (window != EGL14.EGL_NO_SURFACE) core.destroySurface(window)
            window = EGL14.EGL_NO_SURFACE
            bound = null
            if (surface?.isValid == true) {
                window = core.windowSurface(surface)
                check(window != EGL14.EGL_NO_SURFACE && core.makeCurrent(window))
                sw = core.query(window, EGL14.EGL_WIDTH)
                sh = core.query(window, EGL14.EGL_HEIGHT)
                android.util.Log.i("HomeAirPlay", "Viewport ${sw}x$sh frame=${width}x$height zoom=$zoom")
                bound = surface
                generation = revision
            } else {
                sw = 1
                sh = 1
            }
        }
        check(NativeCore.mirrorDraw(objects, data, offset, width, height, stride, slice,
            sw, sh, full, sd, zoom)) { "Invalid planar output " + stride + "x" + slice }
        if (bound != null) check(core.swap(window))
    }

    fun close() {
        if (window != EGL14.EGL_NO_SURFACE) egl?.destroySurface(window)
        egl?.close()
        egl = null
        bound = null
    }
}
