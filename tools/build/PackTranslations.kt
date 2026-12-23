package com.dmamontov.tvoshome

import java.io.File
import java.io.OutputStream

/** Feed the native lookup table from the same fallback, including the final overrides. */
object PackTranslations {
    private fun OutputStream.integer(v: Int) {
        write(v)
        write(v ushr 8)
        write(v ushr 16)
        write(v ushr 24)
    }

    private fun OutputStream.string(s: String) {
        require(s.length <= 4096) { "Translation exceeds lookup limit" }
        integer(s.length)
        for (c in s) {
            write(c.code)
            write(c.code ushr 8)
        }
    }

    @JvmStatic
    fun main(args: Array<String>) {
        var total = 0
        for ((lang) in I18n.LANGUAGES) {
            if (lang == I18n.LANG_EN) continue
            val words = Translations(lang).source()
            val keys = words.keys.sortedWith(compareBy<String> { it.hashCode() }.thenBy { it })
            File(args[0], "$lang.bin").outputStream().buffered().use { out ->
                out.integer(0x31575654) // TVW1, little-endian
                out.integer(keys.size)
                var offset = 8 + keys.size * 8
                for (key in keys) {
                    out.integer(key.hashCode())
                    out.integer(offset)
                    offset += 8 + (key.length + words.getValue(key).length) * 2
                }
                for (key in keys) {
                    out.string(key)
                    out.string(words.getValue(key))
                }
            }
            total += keys.size
        }
        println("Compiled $total translations")
    }
}
