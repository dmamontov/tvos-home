package com.dmamontov.tvoshome

import java.util.ArrayList
import java.util.Arrays
import java.util.Collections
import java.util.Locale

/** Pure model catalog operations. No package access, permissions or device actions. */
class ModelIndex {
    private val pool: Array<String?>? = if (NativeCore.READY) arrayOfNulls<String>(4096) else null
    private val header: Array<String?>? = if (NativeCore.READY) arrayOfNulls<String>(3) else null

    fun read(line: String): CleanYourTv.ModelEntry? {
        if (pool != null) {
            // Only the package array belongs to this entry. Reuse the header
            // slots for the next row, keeping the three immutable strings.
            val names = parse(line, pool, header)
            if (names != null)
                return CleanYourTv.ModelEntry(
                    header!![0]!!,
                    if (header[1]!!.isEmpty()) header[0]!! else header[1]!!,
                    header[2]!!,
                    Arrays.asList<String>(*names)
                )
        }
        return readFallback(line)
    }

    private fun interface Fields<T> {
        fun put(item: T, dest: Array<String?>, offset: Int)
    }

    class Query constructor(
        val full: String,
        val model: String,
        name: String,
        val product: String,
        val device: String,
        val brands: String,
        val tokens: String
    ) {
        val quoted: String
        val parens: String
        private var brandWords: List<String>? = null
        private var modelWords: List<String>? = null

        companion object {
            fun join(words: List<String>): String {
                val out = StringBuilder()
                for (word in words) {
                    if (out.length > 0) out.append(' ')
                    out.append(word)
                }
                return out.toString()
            }
        }

        constructor(
            full: String,
            model: String,
            name: String,
            product: String,
            device: String,
            brands: List<String>,
            tokens: List<String>
        ) : this(full, model, name, product, device, join(brands), join(tokens)) {
            brandWords = brands
            modelWords = tokens
        }

        init {
            this.quoted = if (name.length < 3) "" else "model=\"" + name + "\""
            this.parens = "(" + name + ")"
        }

        // The low six bits select localized reasons. The high bits carry the exact score.
        fun rank(item: CleanYourTv.ModelEntry): Int {
            if (NativeCore.READY) {
                val result = hardware(
                    item.slug, item.title, item.headerMeta, full, model, quoted, parens,
                    product, device, brands, tokens
                )
                if (result >= 0) return result
            }
            return rankFallback(
                item.slug.lowercase(Locale.US),
                item.title.lowercase(Locale.US),
                item.headerMeta.lowercase(Locale.US)
            )
        }

        fun rankFallback(slug: String, title: String, meta: String): Int {
            var points = 0
            var reasons = 0
            if (!full.isEmpty() && slug == full) {
                points += 120
                reasons = reasons or 1
            } else if (model.length >= 4 && (slug == model || slug.endsWith("-" + model))) {
                points += 105
                reasons = reasons or 2
            }
            if (!quoted.isEmpty() && (meta.contains(quoted) || title.contains(parens))) {
                points += 90
                reasons = reasons or 4
            }
            if (product.length >= 3 && meta.contains(product)) {
                points += 80
                reasons = reasons or 8
            }
            if ((
                device.length >= 3 && (
                    (
                        meta.contains("device " + device) ||
                            meta.contains("device: " + device) || slug.contains("-" + device)
                        )
                    )
                )
            ) {
                points += 65
                reasons = reasons or 16
            }
            if (brandWords == null) brandWords = java.util.Arrays.asList<String>(*brands.split((" ").toRegex()).dropLastWhile({ it.isEmpty() }).toTypedArray())
            if (modelWords == null) modelWords = java.util.Arrays.asList<String>(*tokens.split((" ").toRegex()).dropLastWhile({ it.isEmpty() }).toTypedArray())
            for (word in brandWords!!) {
                if ((
                    word.length >= 3 && (
                        (
                            slug.startsWith(word + "-") || title.startsWith(word + " ") ||
                                meta.contains(word)
                            )
                        )
                    )
                ) {
                    points += 35
                    reasons = reasons or 32
                    break
                }
            }
            for (word in modelWords!!) {
                if (word.length >= 3 && (slug.contains(word) || title.contains(word) || meta.contains(word)))
                    points += 25
            }
            return (points shl 6) or reasons
        }
    }

    companion object {
        // Trim can drop the catalog without invalidating a list held by an open dialog.
        @Volatile var cached: List<CleanYourTv.ModelEntry>? = null

        @JvmStatic private external fun parse(line: String, pool: Array<String?>?, header: Array<out String?>?): Array<String>?

        fun readFallback(line: String): CleanYourTv.ModelEntry? {
            val parts = line.split(("\t").toRegex()).toTypedArray()
            if (parts.size < 4) return null
            val slug = parts[0].trim({ it <= ' ' })
            val title = parts[1].trim({ it <= ' ' })
            val raw = parts[3].split((",").toRegex()).dropLastWhile({ it.isEmpty() }).toTypedArray()
            val names = ArrayList<String>(raw.size)
            for (p in raw) {
                val name = p.trim({ it <= ' ' })
                if (!name.isEmpty()) names.add(name)
            }
            return CleanYourTv.ModelEntry(slug, if (title.isEmpty()) slug else title, parts[2].trim({ it <= ' ' }), names)
        }

        @JvmStatic private external fun filter0(fields: Array<String?>, count: Int, columns: Int, query: String): Long

        @JvmStatic private external fun caption0(slug: String, count: Int, unit: String): String?

        fun caption(item: CleanYourTv.ModelEntry, unit: String): String? {
            val count = item.packages.size
            if (NativeCore.READY) {
                val line = caption0(item.slug, count, unit)
                if (line != null) return line
            }
            return "[" + item.slug + "]  •  " + count + " " + unit
        }

        fun models(all: List<CleanYourTv.ModelEntry>?, query: String?): List<CleanYourTv.ModelEntry> {
            return filtered<CleanYourTv.ModelEntry>(all!!, query, 3, { item, fields, at ->
                fields[at] = item.slug
                fields[at + 1] = item.title
                fields[at + 2] = item.headerMeta
            })
        }

        fun apps(all: List<CleanYourTv.DebloatItem>, query: String): List<CleanYourTv.DebloatItem> {
            return filtered<CleanYourTv.DebloatItem>(all, query, 2, { item, fields, at ->
                fields[at] = item.appLabel
                fields[at + 1] = item.pkg
            })
        }

        // Only read the original objects. The settings screen uses their identity
        // to apply a choice to the exact model or package it displayed.
        private fun <T> filtered(all: List<T>, input: String?, columns: Int, source: Fields<T>): List<T> {
            if (input == null || all.isEmpty()) return all
            val q = input.trim({ it <= ' ' }).lowercase(Locale.US)
            if (q.isEmpty()) return all
            val out = ArrayList<T>()
            val fields = arrayOfNulls<String>(Math.min(32, all.size) * columns)
            var start = 0
            while (start < all.size) {
                val count = Math.min(32, all.size - start)
                for (i in 0 until count) source.put(all.get(start + i), fields, i * columns)
                val result = if (NativeCore.READY && q.length <= 256)
                    filter0(fields, count, columns, q)
                else
                    -0x100000000L
                var matches = result.toInt()
                val retry = (result.ushr(32)).toInt()
                for (i in 0 until count) {
                    if ((retry and (1 shl i)) != 0) {
                        for (j in 0 until columns) {
                            if (fields[i * columns + j]!!.lowercase(Locale.US).contains(q)) {
                                matches = matches or (1 shl i)
                                break
                            }
                        }
                    }
                    if ((matches and (1 shl i)) != 0) out.add(all.get(start + i))
                }
                start += 32
            }
            return out
        }

        private fun tokenize(s: String?): List<String> {
            if (s == null || s.isEmpty()) return emptyList<String>()
            val norm = s.replace(("[^a-z0-9]+").toRegex(), " ").trim({ it <= ' ' })
            if (norm.isEmpty()) return emptyList<String>()
            val out = ArrayList<String>()
            for (p in norm.split(("\\s+").toRegex()).dropLastWhile({ it.isEmpty() }).toTypedArray()) {
                if (p.length >= 2 && !isStopWord(p)) {
                    out.add(p)
                }
            }
            return out
        }

        private fun isStopWord(w: String): Boolean {
            return (
                "tv" == w || "smart" == w || "android" == w ||
                    "google" == w || "4k" == w || "uhd" == w ||
                    "fhd" == w || "hd" == w || "led" == w ||
                    "qled" == w || "oled" == w || "pro" == w ||
                    "max" == w || "plus" == w || "stick" == w ||
                    "box" == w || "edition" == w || "series" == w
                )
        }

        @JvmStatic external fun prepare0(full: String, model: String, brands: String): Array<String>?

        fun prepareFallback(full: String, model: String, brands: String): Array<String> {
            val unique = ArrayList<String>()
            for (word in tokenize(brands)) if (!unique.contains(word)) unique.add(word)
            return arrayOf<String>(full.replace(("[^a-z0-9]+").toRegex(), "-").replace(("^-|-$").toRegex(), ""), model.replace(("[^a-z0-9]+").toRegex(), "-").replace(("^-|-$").toRegex(), ""), Query.join(unique), Query.join(tokenize(model)))
        }

        fun query(brand: String, manufacturer: String, model: String, product: String, device: String): Query {
            val name = model.lowercase(Locale.US)
            val full = (brand + " " + model).lowercase(Locale.US)
            val brands = (brand + " " + manufacturer).lowercase(Locale.US)
            var parts: Array<String>? = if (NativeCore.READY) prepare0(full, name, brands) else null
            if (parts == null) parts = prepareFallback(full, name, brands)
            return Query(
                parts[0],
                parts[1],
                name,
                product.lowercase(Locale.US),
                device.lowercase(Locale.US),
                parts[2],
                parts[3]
            )
        }

        @JvmStatic private external fun hardware(
            slug: String,
            title: String,
            meta: String,
            full: String,
            model: String,
            quoted: String,
            parens: String,
            product: String,
            device: String,
            brands: String,
            tokens: String
        ): Int

        @JvmStatic private external fun similarity(matched: Int, total: Int, oem: Int, model: Int, family: Boolean, hits: Int): Int

        fun score(matched: Int, total: Int, oem: Int, model: Int, family: Boolean, hits: Int): Int {
            if (NativeCore.READY) {
                val score = similarity(matched, total, oem, model, family, hits)
                if (score != Integer.MIN_VALUE) return score
            }
            return scoreFallback(matched, total, oem, model, family, hits)
        }

        fun scoreFallback(matched: Int, total: Int, oem: Int, model: Int, family: Boolean, hits: Int): Int {
            val coverage = if (model == 0) 0 else oem * 100 / model
            return (
                (
                    (
                        oem * 85 + coverage * 2 + (if (family) 140 else 0) + matched * 100 / Math.max(1, total) / 2 +
                            Math.min(matched, 12) * 2
                        ) - (model - oem) * 12
                    ) +
                    (if ((hits and 1) != 0) 180 else 0) + (if ((hits and 2) != 0) 110 else 0) + (if ((hits and 4) != 0) 90 else 0)
                )
        }
    }
}
