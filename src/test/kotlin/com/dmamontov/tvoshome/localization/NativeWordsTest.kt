package com.dmamontov.tvoshome

import java.io.DataInputStream
import java.lang.reflect.Field
import java.nio.ByteBuffer
import java.util.HashSet
import java.util.Objects
import java.util.zip.ZipEntry
import java.util.zip.ZipFile

/** Check every language from the built APK without a network connection or a profile. */
object NativeWordsTest {
    @Throws(Exception::class)
    @JvmStatic
    fun main(args: Array<String>) {
        if (!NativeCore.READY) throw AssertionError("JNI required")
        val language = I18n::class.java.getDeclaredField("cachedLang")
        val current = I18n::class.java.getDeclaredField("dictionary")
        language.setAccessible(true)
        current.setAccessible(true)
        val keys = HashSet<String?>()
        for (row in I18n.LANGUAGES)
            if ("en" != row[0]) keys.addAll(Translations(row[0]).source().keys)
        for (key in arrayOf<String?>("39% used · Recent Apps", "59% used · Clean", "7 min left", "Move Test", "Move left in dock", "Switch to Test", "Done (3 apps disabled)", "Not done (2/5 disabled)", "No translation for this", null))
            keys.add(key)
        var checks = 0
        var entries = 0
        try {
            ZipFile(args[0]).use({ apk ->
                for (row in I18n.LANGUAGES) {
                    val lang = row[0]
                    var ref: Translations? = null
                    var actual: Translations? = null
                    if ("en" != lang) {
                        val entry = apk.getEntry("assets/words/" + lang + ".bin")
                        if (entry == null || entry.getMethod() != ZipEntry.STORED) throw AssertionError(lang)
                        val raw = ByteArray(entry.getSize().toInt())
                        DataInputStream(apk.getInputStream(entry)).use({ `in` -> `in`.readFully(raw) })
                        val data = ByteBuffer.allocateDirect(raw.size)
                        data.put(raw)
                        data.rewind()
                        val n = NativeCore.wordCount(data)
                        ref = Translations(lang)
                        if (n != ref.source().size) throw AssertionError("length " + lang)
                        entries += n
                        actual = Translations(lang, data.asReadOnlyBuffer(), n)
                        for (word in ref.source().entries) {
                            val found = actual.get(word.key)
                            if (word.value != found || actual.get(word.key) !== found)
                                throw AssertionError(lang + "/" + word.key)
                        }
                        val key = ref.source().keys.iterator().next()
                        if ((
                            NativeCore.wordIndex(data, "not a key", key.hashCode()) != -1 ||
                                NativeCore.wordValue(data, n) != null || NativeCore.wordValue(data, -1) != null
                            )
                        )
                            throw AssertionError("index collision")
                        val cut = data.duplicate()
                        cut.limit(raw.size - 1)
                        if (NativeCore.wordCount(cut.slice()) != 0) throw AssertionError("truncated")
                    }
                    language.set(null, lang)
                    for (key in keys) {
                        current.set(null, ref)
                        val a = I18n.t(null, key)
                        val b = I18n.s(null, key, "TR")
                        current.set(null, actual)
                        if (a != I18n.t(null, key) || b != I18n.s(null, key, "TR"))
                            throw AssertionError(lang + "/" + key)
                        checks += 2
                    }
                }
            })
        } finally
        {
            I18n.resetCache()
        }
        println(
            (
                "Native translations languages=" + I18n.LANGUAGES.size +
                    " entries=" + entries + " checks=" + checks
                )
        )
    }
}
