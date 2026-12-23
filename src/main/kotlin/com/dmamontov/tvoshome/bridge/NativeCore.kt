package com.dmamontov.tvoshome

import java.nio.ByteBuffer

/** Native methods stay static on this class so Android and the host runner use the same JNI symbols. */
object NativeCore {
    @JvmField val READY = try {
        System.loadLibrary("home_pixels")
        true
    } catch (_: UnsatisfiedLinkError) {
        false
    } catch (_: SecurityException) {
        false
    }

    // Layout and navigation. A complete panel or deck crosses JNI in one call.
    @JvmStatic external fun move(cells: IntArray, count: Int, current: Int, key: Int, minimum: Int): Int

    @JvmStatic external fun audioOrder(data: IntArray?, count: Int): Int

    @JvmStatic external fun dockRow(
        out: IntArray,
        cols: Int,
        width: Int,
        tile: Int,
        px: Int,
        py: Int,
        unit: Float
    ): Boolean

    @JvmStatic external fun dockPosition(
        out: IntArray,
        expanded: Boolean,
        unit: Float,
        viewport: Int,
        tray: Int,
        top: Int,
        bottom: Int,
        height: Int,
        scroll: Int,
        label: Int,
        padding: Int,
        translation: Float,
        duration: Int
    ): Boolean

    @JvmStatic external fun dock(
        result: FloatArray,
        w: Int,
        h: Int,
        sw: Int,
        sh: Int,
        mw: Int,
        mh: Int,
        left: Int,
        top: Int,
        right: Int,
        bottom: Int
    ): Boolean

    @JvmStatic external fun panel(result: IntArray, unit: Float, mask: Int, empty: Boolean): Boolean

    @JvmStatic external fun appMenu(flags: Int): IntArray?

    @JvmStatic external fun blurArgb(pixels: IntArray, width: Int, height: Int, radius: Int, passes: Int): Boolean

    @JvmStatic external fun menuBounds(
        position: IntArray,
        aw: Float,
        ah: Float,
        width: Int,
        measured: Int,
        gap: Int,
        edge: Int,
        sw: Int,
        sh: Int,
        compact: Boolean
    ): Boolean

    @JvmStatic external fun tabs(
        result: IntArray,
        unit: Float,
        memory: Boolean,
        bluetooth: Boolean,
        profiles: Int,
        monitor: Boolean
    ): Boolean

    @JvmStatic external fun switcher(result: IntArray, screenW: Int, screenH: Int, unit: Float): Boolean

    @JvmStatic external fun profileFrame(data: FloatArray, count: Int, progress: Float): Boolean

    @JvmStatic external fun markBounds(w: Int, h: Int, iw: Int, ih: Int, symbol: Boolean): Long

    @JvmStatic external fun playhead(pos: Long, duration: Long, delta: Long, speed: Float, width: Int): Long

    @JvmStatic external fun picker(
        result: IntArray,
        unit: Float,
        screenHeight: Int,
        rows: Int,
        columns: Int
    ): Boolean

    @JvmStatic external fun lean(
        result: FloatArray,
        dx: Int,
        dy: Int,
        scale: Float,
        rx: Float,
        ry: Float
    ): Boolean

    @JvmStatic external fun scaledSize(iw: Int, ih: Int, w: Int, h: Int, cover: Boolean): Long
    @JvmStatic external fun mirrorDraw(state: IntArray, data: ByteBuffer?, offset: Int, iw: Int, ih: Int,
        stride: Int, slice: Int, sw: Int, sh: Int, full: Boolean, sd: Boolean, zoom: Int): Boolean

    @JvmStatic external fun mirrorFill(iw: Int, ih: Int, w: Int, h: Int, kind: Int, choice: Int): Boolean

    @JvmStatic external fun bannerTransform(out: FloatArray, iw: Int, ih: Int, w: Int, h: Int): Boolean

    @JvmStatic external fun deck(
        result: FloatArray,
        count: Int,
        focus: Int,
        screen: Int,
        width: Int,
        close: Boolean,
        unit: Float,
        button: Int,
        viewport: Int,
        left: Int
    ): Int

    @JvmStatic external fun focus(time: Float, shortLift: Boolean): Float

    @JvmStatic external fun slide(fullMs: Int, remaining: Float, travel: Int): Int

    @JvmStatic external fun tint(mix: Float, levels: Int): Int

    @JvmStatic external fun sample(w: Int, h: Int, cover: Boolean): Int

    // Text uses UTF-16 indices. Unhandled input goes back to the platform's Unicode rules.
    @JvmStatic external fun search(
        catalog: CharArray,
        length: Int,
        count: Int,
        query: String?,
        kinds: CharArray?,
        actionsStart: Int,
        winners: IntArray,
        partial: ByteArray
    ): Int

    @JvmStatic external fun match(name: String?, keywords: String?, query: String?): Int

    @JvmStatic external fun serviceIndex(labels: String?, count: Int, service: String?): Int

    @JvmStatic external fun titleMatches(
        ids: CharArray,
        length: Int,
        primary: Int,
        extra: Int,
        positions: IntArray
    ): Boolean

    @JvmStatic external fun recent(saved: String?, pkg: String?, add: Boolean, limit: Int): String?

    @JvmStatic external fun videoLink(text: String?): Int

    @JvmStatic external fun videoResult(chunk: ByteArray, end: Int): Int

    @JvmStatic external fun programSlot(
        rows: LongArray,
        size: Int,
        source: Int,
        pos: Long,
        duration: Long,
        metric: Long,
        id: Long
    ): Int

    @JvmStatic external fun episodeLabel(season: String?, episode: String?, title: String?): String?

    @JvmStatic external fun presentation(stepUs: Long, now: Long, ready: Long, target: Long,
                                         ptsUs: Long, newestUs: Long): Long
    @JvmStatic external fun armAirPlayMirror(port: Int): Int
    @JvmStatic external fun airPlayDelayUs(state: LongArray, ptsUs: Long, nowUs: Long, mode: Int, audioMs: Int): Long

    @JvmStatic external fun weatherCode(code: Int): Int

    @JvmStatic external fun weatherSymbol(symbol: String?): Int

    @JvmStatic external fun temperatureColor(temperature: Int, fahrenheit: Boolean): Int

    @JvmStatic external fun apparent(temp: Double, humidity: Double, wind: Double): Double

    @JvmStatic external fun audioKind(deviceClass: Int, sink: Boolean, source: Boolean, renders: Boolean): Int

    @JvmStatic external fun audioAction(
        connect: Boolean,
        paired: Boolean,
        bonding: Boolean,
        state: Int,
        sent: Int
    ): Int

    @JvmStatic external fun backgroundMode(response: String?): Int

    @JvmStatic external fun backgroundPackage(name: String?): Boolean

    @JvmStatic external fun checklistRows(
        chars: CharArray,
        start: Int,
        end: Int,
        eof: Boolean,
        output: IntArray
    ): Int

    @JvmStatic external fun fileName(name: String?): Int

    @JvmStatic external fun iconDirectory(table: ByteArray, fileLength: Int): Long

    @JvmStatic external fun dibSize(data: ByteArray, start: Int, size: Int): Long

    @JvmStatic fun iconEntry(data: ByteArray?): Long =
        if (data == null) 0L else iconDirectory(data, data.size)

    @JvmStatic external fun wordCount(table: ByteBuffer): Int

    @JvmStatic external fun wordIndex(table: ByteBuffer, key: String?, hash: Int): Int

    @JvmStatic external fun wordValue(table: ByteBuffer, index: Int): String?
}
