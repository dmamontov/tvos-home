package com.dmamontov.tvoshome

import java.util.ArrayList
import java.util.LinkedHashSet

/** Compute mapped buttons from one consistent preferences snapshot. */
object RemoteKeys {

    // A key-down, repeated events, key-up and the tap timeout use the same
    // four preference names. Never cache the targets or a Context.
    @Volatile private var recent: Names? = null

    fun names(code: Int): Names {
        var cached = recent
        if (cached == null || cached.code != code) {
            cached = Names(code)
            recent = cached
        }
        return cached
    }

    class Names constructor(val code: Int) {
        val legacy: String
        val single: String
        val twice: String
        val triple: String

        init {
            legacy = "key_" + code
            single = legacy + "_1"
            twice = legacy + "_2"
            triple = legacy + "_3"
        }

        fun key(taps: Int): String {
            when (taps) {
                1 -> return single
                2 -> return twice
                3 -> return triple
                else -> return legacy + "_" + taps
            }
        }
    }

    @JvmStatic external fun order0(names: Array<String?>, used: Int, emptyStart: Int, order: String): IntArray?

    @JvmStatic private external fun edit0(codes: IntArray?, code: Int, edit: Int): String?

    @JvmStatic private external fun summary0(one: String?, two: String?, three: String?): String?

    @JvmStatic private external fun targetCode0(target: String, offset: Int): Long

    fun targetCode(target: String, offset: Int): Int {
        if (NativeCore.READY) {
            val code = targetCode0(target, offset)
            if (code != java.lang.Long.MIN_VALUE) return code.toInt()
        }
        return Integer.parseInt(target.substring(offset).trim({ it <= ' ' }))
    }

    // Null denotes an unassigned tap. An app may actually have an empty label.
    fun summary(one: String?, two: String?, three: String?): String? {
        if (NativeCore.READY) {
            val text = summary0(one, two, three)
            if (text != null) return text
        }
        val out = StringBuilder()
        if (one != null) out.append("1x: ").append(one)
        if (two != null) {
            if (out.length > 0) out.append("  ·  ")
            out.append("2x: ").append(two)
        }
        if (three != null) {
            if (out.length > 0) out.append("  ·  ")
            out.append("3x: ").append(three)
        }
        return out.toString()
    }

    fun write0(codes: IntArray?): String? {
        return edit0(codes, 0, 0)
    }

    fun edited(order: IntArray, code: Int, mapped: Boolean): String? {
        if (NativeCore.READY) {
            val result = edit0(order, code, if (mapped) 1 else -1)
            if (result != null) return result
        }
        val text = StringBuilder()
        var append = mapped
        for (item in order) {
            if (item == code) {
                if (!mapped) continue
                append = false
            }
            if (text.length > 0) text.append(',')
            text.append(item)
        }
        if (append) {
            if (text.length > 0) text.append(',')
            text.append(code)
        }
        return text.toString()
    }

    fun encode(order: List<Int>): String? {
        if (order.isEmpty()) return ""
        if (NativeCore.READY && order.size <= 512) {
            val codes = IntArray(order.size)
            for (i in codes.indices) codes[i] = order.get(i)
            val result = write0(codes)
            if (result != null) return result
        }
        val text = StringBuilder()
        for (code in order) {
            if (text.length > 0) text.append(',')
            text.append(code)
        }
        return text.toString()
    }

    fun read(prefs: Map<String, *>, order: String): List<Int> {
        val codes = codes(prefs, order)
        val keys = ArrayList<Int>(codes!!.size)
        for (code in codes) keys.add(code)
        return keys
    }

    fun codes(prefs: Map<String, *>, order: String): IntArray? {
        if (NativeCore.READY && prefs.size <= 512) {
            val names = arrayOfNulls<String>(prefs.size)
            var used = 0
            var empty = names.size
            for (entry in prefs.entries) {
                val name = entry.key
                if (!name.startsWith("key_") || !(entry.value is String)) continue
                if (!(entry.value as String).isEmpty())
                    names[used++] = name
                else if (name.endsWith("_1")) names[--empty] = name
            }
            if (used == 0) return IntArray(0)
            val codes = order0(names, used, empty, order)
            if (codes != null) return codes
        }
        val keys = readFallback(prefs, order)
        val result = IntArray(keys.size)
        for (i in result.indices) result[i] = keys.get(i)
        return result
    }

    private fun mapped(prefs: Map<String, *>, code: Int): Boolean {
        val key = "key_" + code
        val single = prefs.get(key + "_1")
        return (
            present(if (single != null) single else prefs.get(key)) ||
                present(prefs.get(key + "_2")) || present(prefs.get(key + "_3"))
            )
    }

    private fun present(value: Any?): Boolean {
        return value is String && !(value as String).isEmpty()
    }

    fun readFallback(prefs: Map<String, *>, order: String): List<Int> {
        val keys = LinkedHashSet<Int>()
        if (!order.isEmpty())
            for (part in order.split((",").toRegex()).dropLastWhile({ it.isEmpty() }).toTypedArray()) {
                try {
                    val code = Integer.parseInt(part.trim({ it <= ' ' }))
                    if (mapped(prefs, code)) keys.add(code)
                } catch (ignored: NumberFormatException) {}
            }
        for (entry in prefs.entries) {
            val name = entry.key
            if (!name.startsWith("key_") || !present(entry.value)) continue
            val end = name.indexOf('_', 4)
            try {
                val code = Integer.parseInt(name.substring(4, if (end > 4) end else name.length))
                if (mapped(prefs, code)) keys.add(code)
            } catch (ignored: NumberFormatException) {}
        }
        return ArrayList<Int>(keys)
    }
}
