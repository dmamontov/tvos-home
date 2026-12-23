package com.dmamontov.tvoshome

import java.util.Arrays
import java.util.Locale

/** One workspace per open panel. Only the winning rows acquire Android views. */
class LocalSearch {
    private var original: Array<String?> = EMPTY
    private var names: Array<String?> = original
    private var keywords: Array<String?> = original
    private var items: Array<Any?> = emptyArray()
    private var scores: ByteArray = NO_SCORES
    private val winners: IntArray = IntArray(LIMIT)
    var size: Int = 0
        private set
    private var packedSize: Int = -1
    private var packedRows: Int = 0
    private var packed: CharArray? = null
    private var queryKinds: CharArray? = null

    fun reset(capacity: Int) {
        if (capacity == 0) {
            keywords = EMPTY
            names = keywords
            original = names
            items = emptyArray()
            scores = NO_SCORES
            queryKinds = null
            packed = queryKinds
            packedSize = -1
        } else if (capacity > items.size) {
            packedSize = -1
            val n = Math.max(capacity, 32)
            original = arrayOfNulls<String>(n)
            names = arrayOfNulls<String>(n)
            keywords = arrayOfNulls<String>(n)
            items = arrayOfNulls<Any>(n)
            scores = ByteArray(n)
        } else {
            Arrays.fill(items, 0, size, null)
            if (capacity < size) {
                Arrays.fill(original, capacity, size, null)
                Arrays.fill(names, capacity, size, null)
                Arrays.fill(keywords, capacity, size, null)
            }
        }
        size = 0
    }

    fun add(name: String?, terms: String?, item: Any) {
        if (original[size] !== name) {
            packedSize = -1
            original[size] = name
            names[size] = name!!.lowercase(Locale.ROOT)
        }
        if (keywords[size] !== terms) packedSize = -1
        keywords[size] = terms
        items[size++] = item
    }

    fun result(index: Int): Any {
        return items[winners[index]]!!
    }

    // Pack each catalog revision once. A new query does not need two JNI
    // string lookups per candidate, and no native handles outlive a call.
    private fun prepare(): Boolean {
        if (size == 0 || size > 2048) return false
        if (packedSize >= 0 && packedRows == size) return true
        var total = 2 * size
        for (i in 0 until size) {
            val name = names[i]!!.length
            val key = if (keywords[i] == null) 0 else keywords[i]!!.length
            if (name > 512 || key > 512) return false
            // Reuse the not-yet-scored output for the per-row trailer sizes.
            scores[i] = (if (extended(names[i]!!)) (name + 7) / 8 else 0).toByte()
            total += scores[i].toInt()
            total += name + key
        }
        if (total > MAX_CHARS) return false
        if (packed == null || packed!!.size < total) packed = CharArray(total)
        var pos = 0
        for (i in 0 until size) {
            val label = names[i]
            val terms = keywords[i]
            val name = label!!.length
            val key = if (terms == null) 0 else terms.length
            packed!![pos++] = (if (scores[i].toInt() == 0) name else name or 0x8000).toChar()
            packed!![pos++] = key.toChar()
            label.toCharArray(packed!!, pos, 0, name)
            pos += name
            if (key != 0) terms!!.toCharArray(packed!!, pos, 0, key)
            pos += key
            if (scores[i].toInt() != 0) {
                classify(label, packed!!, pos)
                pos += scores[i].toInt()
            }
        }
        packedSize = pos
        packedRows = size
        return true
    }

    fun find(input: String, actionsStart: Int): Int {
        val q = input.lowercase(Locale.ROOT).trim({ it <= ' ' })
        if (q.isEmpty()) return 0
        var n = -1
        if (NativeCore.READY && q.length <= 256 && prepare()) {
            var kinds: CharArray? = null
            if (extended(q)) {
                if (queryKinds == null) queryKinds = CharArray(32)
                classify(q, queryKinds!!, 0)
                kinds = queryKinds
            }
            n = NativeCore.search(packed!!, packedSize, size, q, kinds, actionsStart, winners, scores)
        }
        if (n >= 0) return n
        // Merge any unsupported rows before applying the stable limit.
        for (i in 0 until size) {
            if (n == -2 && scores[i].toInt() != -2) continue
            val rank = Search.scoreFallback(names[i]!!, keywords[i], q)
            scores[i] = (if (rank < 0 || i < actionsStart) rank else rank + 1).toByte()
        }
        var count = 0
        for (rank in 0..4)
            for (i in 0 until size)
                if (scores[i].toInt() == rank) {
                    winners[count++] = i
                    if (count == LIMIT) return count
                }
        return count
    }

    companion object {
        const val LIMIT: Int = 14
        private val EMPTY: Array<String?> = arrayOfNulls<String>(0)
        private val NO_SCORES: ByteArray = ByteArray(0)
        private const val MAX_CHARS: Int = 65536
        private fun extended(s: String): Boolean {
            for (i in 0 until s.length) {
                val c = s[i]
                if (c.code > 127 && (c < 'а' || c > 'я') && c != 'ё') return true
            }
            return false
        }

        // Search.norm tests individual UTF-16 units. The word regex uses full
        // code points, including supplementary letters and non-decimal numbers.
        private fun classify(s: String, out: CharArray, offset: Int) {
            Arrays.fill(out, offset, offset + (s.length + 7) / 8, 0.toChar())
            var i = 0
            while (i < s.length) {
                val cp = s.codePointAt(i)
                val type = Character.getType(cp)
                val digitOrLetter = Character.isLetterOrDigit(cp)
                var bits = if ((
                    digitOrLetter || type == Character.LETTER_NUMBER.toInt() ||
                        type == Character.OTHER_NUMBER.toInt()
                    )
                )
                    2
                else
                    0
                if (digitOrLetter && cp <= Char.MAX_VALUE.code) bits = bits or 1
                val end = i + Character.charCount(cp)
                while (i < end) {
                    out[offset + i / 8] = (out[offset + i / 8].code or (bits shl (2 * (i % 8)))).toChar()
                    ++i
                }
            }
        }
    }
}
