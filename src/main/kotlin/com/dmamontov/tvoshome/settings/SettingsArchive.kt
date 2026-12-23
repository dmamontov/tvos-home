package com.dmamontov.tvoshome

import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.io.Writer
import java.util.Arrays
import java.util.LinkedHashMap
import java.util.LinkedHashSet

/** The on-disk v1 format is shared with older home releases. No Android
 * file or preference handles are passed to the native codec. */
class SettingsArchive {

    private val groups: MutableMap<String, Map<String, Any>> = LinkedHashMap<String, Map<String, Any>>()
    private var current: MutableMap<String, Any>? = null
    private var members: MutableSet<String>? = null

    fun interface Source {
        fun get(name: String?): Map<String, *>?
    }
    fun interface Target {
        fun replace(name: String, values: Map<String, Any>)
    }
    private external fun read0(text: String?): Boolean

    // One fixed pair of buffers per export. Never retain previous groups,
    // even while switching between native and Kotlin output.
    private class Batch(val out: Writer) {
        val rows: LongArray = LongArray(2 * 32)
        val labels: Array<String?> = arrayOfNulls<String>(96)
        var count: Int = 0
        var used: Int = 0
        var hasGroups: Boolean = false
        var open: Boolean = false
        var comma: Boolean = false

        @Throws(Exception::class)
        fun add(group: String?, key: String?, value: Any?) {
            if (key == null || value == null) return
            val tag: Int
            var number: Long = 0
            var text: String? = null
            var set: Set<*>? = null
            if (value is Boolean) {
                tag = BOOL
                number = if (value == true) 1L else 0L
            } else if (value is Int) {
                tag = INT
                number = (value as Int?)!!.toLong()
            } else if (value is Long) {
                tag = LONG
                number = (value as Long?)!!
            } else if (value is Float) {
                tag = FLOAT
                text = JSONObject.numberToString((value as Float).toDouble())
            } else if (value is String) {
                tag = STRING
                text = value as String?
            } else if (value is Set<*>) {
                tag = SET
                set = value as Set<*>?
            } else
                return

            if (!open) {
                if (hasGroups) out.write(','.code)
                out.write("\n    ")
                out.write(JSONObject.quote(group))
                out.write(": {")
                hasGroups = true
                open = hasGroups
            }
            val extra = if (set != null) set.size else if (text != null) 1 else 0
            if (count == rows.size / 2 || extra >= labels.size - used) flush()
            if (extra >= labels.size) {
                // A large set can be written without flattening it into a second array.
                prefix(key, SET)
                out.write('['.code)
                var members = 0
                for (item in set!!) if (item != null) member(members++, item.toString())
                finishSet(members)
                out.write("\n      }")
                return
            }
            labels[used++] = key
            if (text != null) labels[used++] = text
            if (set != null) {
                for (item in set)
                    if (item != null) {
                        labels[used++] = item.toString()
                        ++number
                    }
            }
            rows[2 * count] = tag.toLong()
            rows[2 * count + 1] = number
            ++count
        }

        @Throws(IOException::class)
        fun prefix(key: String?, tag: Int) {
            if (comma) out.write(','.code)
            comma = true
            out.write("\n      ")
            out.write(JSONObject.quote(key))
            out.write(": {\n        \"t\": \"")
            out.write(TYPES[tag])
            out.write("\",\n        \"v\": ")
        }

        @Throws(IOException::class)
        fun member(i: Int, item: String) {
            if (i != 0) out.write(','.code)
            out.write("\n          ")
            out.write(JSONObject.quote(item))
        }

        @Throws(IOException::class)
        fun finishSet(size: Int) {
            if (size > 0) out.write("\n        ")
            out.write(']'.code)
        }

        @Throws(IOException::class)
        fun flush() {
            if (count == 0) return
            val result = if (NativeCore.READY) write0(rows, count, labels, used) else null
            if (result != null) {
                if (comma) out.write(','.code)
                out.write(result)
                comma = true
            } else {
                var cursor = 0
                for (i in 0 until count) {
                    val tag = rows[2 * i].toInt()
                    val n = rows[2 * i + 1]
                    prefix(labels[cursor++], tag)
                    when (tag) {
                        BOOL -> out.write(if (n == 0L) "false" else "true")
                        FLOAT -> out.write(labels[cursor++])
                        STRING -> out.write(JSONObject.quote(labels[cursor++]))
                        SET -> {
                            out.write('['.code)
                            for (j in 0 until n.toInt()) member(j, labels[cursor++]!!)
                            finishSet(n.toInt())
                        }
                        else -> out.write(java.lang.Long.toString(n))
                    }
                    out.write("\n      }")
                }
            }
            Arrays.fill(labels, 0, used, null)
            used = 0
            count = used
        }

        @Throws(IOException::class)
        fun endGroup() {
            if (!open) return
            flush()
            out.write("\n    }")
            comma = false
            open = comma
        }
    }

    // Called synchronously from read0. Only a complete parse may reach Target.
    private fun accept(tag: Int, key: String, n: Long, text: String): Boolean {
        val value: Any
        when (tag) {
            GROUP -> {
                current = LinkedHashMap<String, Any>()
                return groups.put(key, current!!) == null
            }
            BOOL -> value = n != 0L
            INT -> value = n.toInt()
            LONG -> value = n
            FLOAT -> {
                // Android JSON reads a literal -0 as the integer zero.
                val number = if ("-0" == text) 0.0 else java.lang.Double.parseDouble(text)
                if (java.lang.Double.isInfinite(number)) return false
                value = number.toFloat()
            }
            STRING -> value = text
            SET -> {
                val set = LinkedHashSet<String>()
                members = set
                value = set
            }
            MEMBER -> {
                members!!.add(text)
                return true
            }
            else -> return false
        }
        return current!!.put(key, value) == null
    }

    companion object {
        private const val GROUP: Int = 0
        private const val BOOL: Int = 1
        private const val INT: Int = 2
        private const val LONG: Int = 3
        private const val FLOAT: Int = 4
        private const val STRING: Int = 5
        private const val SET: Int = 6
        private const val MEMBER: Int = 7
        private val TYPES: Array<String> = arrayOf<String>("", "bool", "int", "long", "float", "string", "set")

        @JvmStatic external fun write0(rows: LongArray, count: Int, labels: Array<out String?>, used: Int): String?

        @Throws(Exception::class)
        fun write(out: Writer, timestamp: Long, names: Iterable<String>, source: Source) {
            out.write("{\n  \"format\": \"tvos-home-backup\",\n  \"version\": 1,\n  \"timestamp\": ")
            out.write(java.lang.Long.toString(timestamp))
            out.write(",\n  \"prefs\": {")
            val batch = Batch(out)
            for (name in names) {
                if (name == null || name.isEmpty()) continue
                val all = source.get(name)
                if (all == null || all.isEmpty()) continue
                for (e in all.entries) batch.add(name, e.key, e.value)
                batch.endGroup()
            }
            if (batch.hasGroups) out.write("\n  ")
            out.write("}\n}")
        }

        fun decode(text: String?): Map<String, Map<String, Any>>? {
            if (!NativeCore.READY || text == null || text.length > 1024 * 1024) return null
            val archive = SettingsArchive()
            return if (archive.read0(text)) archive.groups else null
        }

        // Only migrate the old voice command in remote mappings. Preserve user labels and paths.
        private fun Target.restoreGroup(name: String, values: Map<String, Any>) {
            val restored = if (name == "button_mapper") values.mapValues { (key, value) ->
                if (key.startsWith("key_") && value == "launcher_voice_search")
                    ButtonMapper.TARGET_VOICE_SEARCH else value
            } else values
            replace(name, restored)
        }

        @Throws(Exception::class)
        fun restore(text: String, target: Target): Int {
            val data = decode(text)
            if (data == null) return restoreFallback(text, target)
            for (section in data.entries)
                target.restoreGroup(section.key, section.value)
            return data.size
        }

        // Preserve org.json defaults and conversions for legacy and edited files.
        @Throws(Exception::class)
        fun restoreFallback(text: String, target: Target): Int {
            val prefs = JSONObject(text).optJSONObject("prefs")
            if (prefs == null) return -1
            val names = prefs.keys()
            var restored = 0
            while (names.hasNext()) {
                val name = names.next()
                val entries = prefs.optJSONObject(name)
                if (entries == null) continue
                val values = LinkedHashMap<String, Any>()
                val keys = entries.keys()
                while (keys.hasNext()) {
                    val key = keys.next()
                    val item = entries.optJSONObject(key)
                    if (item == null) continue
                    when (item.optString("t", "")) {
                        "bool" -> values.put(key, item.optBoolean("v", false))
                        "int" -> values.put(key, item.optInt("v", 0))
                        "long" -> values.put(key, item.optLong("v", 0L))
                        "float" -> values.put(key, item.optDouble("v", 0.0).toFloat())
                        "string" -> values.put(key, item.optString("v", ""))
                        "set" -> {
                            val array = item.optJSONArray("v")
                            val set = LinkedHashSet<String>()
                            if (array != null) for (i in 0 until array.length()) set.add(array.optString(i, ""))
                            values.put(key, set)
                        }
                    }
                }
                target.restoreGroup(name, values)
                ++restored
            }
            return restored
        }
    }
}
