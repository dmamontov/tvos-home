// Ported to Kotlin and modified by dmamontov for tvOS Home.
package com.dmamontov.tvoshome

import android.content.Context
import android.content.SharedPreferences
import java.text.SimpleDateFormat
import java.util.Arrays
import java.util.Date
import java.util.HashSet
import java.util.Locale

/**
 * Multi-language localization support for tvOS Home:
 * English (en), Turkish (tr), Swedish (sv), Hindi/Indian (hi), Spanish (es), French (fr),
 * German (de), Italian (it), Russian (ru), Portuguese (pt), Arabic (ar),
 * Japanese (ja), and Chinese (zh).
 */
object I18n {
    const val LANG_EN: String = "en"
    const val LANG_TR: String = "tr"
    const val LANG_SV: String = "sv"
    const val LANG_HI: String = "hi"
    const val LANG_ES: String = "es"
    const val LANG_FR: String = "fr"
    const val LANG_DE: String = "de"
    const val LANG_IT: String = "it"
    const val LANG_RU: String = "ru"
    const val LANG_PT: String = "pt"
    const val LANG_AR: String = "ar"
    const val LANG_JA: String = "ja"
    const val LANG_ZH: String = "zh"
    const val LANG_KO: String = "ko"
    val LANGUAGES: Array<Array<String>> = arrayOf<Array<String>>(arrayOf<String>(LANG_EN, "English", "Use tvOS Home in English"), arrayOf<String>(LANG_TR, "Türkçe", "tvOS Home'ı Türkçe kullanın"), arrayOf<String>(LANG_SV, "Svenska", "Använd tvOS Home på svenska"), arrayOf<String>(LANG_HI, "हिन्दी (Indian)", "tvOS Home का उपयोग हिन्दी में करें"), arrayOf<String>(LANG_ES, "Español", "Usar tvOS Home en español"), arrayOf<String>(LANG_FR, "Français", "Utiliser tvOS Home en français"), arrayOf<String>(LANG_DE, "Deutsch", "tvOS Home auf Deutsch verwenden"), arrayOf<String>(LANG_IT, "Italiano", "Usa tvOS Home in italiano"), arrayOf<String>(LANG_RU, "Русский", "Использовать tvOS Home на русском"), arrayOf<String>(LANG_PT, "Português", "Usar o tvOS Home em português"), arrayOf<String>(LANG_AR, "العربية", "استخدم tvOS Home باللغة العربية"), arrayOf<String>(LANG_JA, "日本語", "tvOS Home を日本語で使用する"), arrayOf<String>(LANG_ZH, "中文", "使用中文版 tvOS Home"), arrayOf<String>(LANG_KO, "한국어", "tvOS Home를 한국어로 사용"))

    private val SUPPORTED: Set<String> = HashSet<String>(
        Arrays.asList<String>(
            LANG_EN, LANG_TR, LANG_SV, LANG_HI, LANG_ES, LANG_FR, LANG_DE,
            LANG_IT, LANG_RU, LANG_PT, LANG_AR, LANG_JA, LANG_ZH, LANG_KO
        )
    )

    @Volatile private var cachedLang: String? = null

    @Volatile private var dictionary: Translations? = null

    fun dictionaryStats(): String {
        val current = dictionary
        return if (current == null) "inactive" else current.stats()
    }

    private fun translations(context: Context?, language: String): Translations {
        var current = dictionary
        if (current != null && current.language == language) return current
        synchronized(I18n) {
            current = dictionary
            if (current != null && current!!.language == language) return current!!
            val loaded = Translations.open(context, language)
            // A worker might finish a lookup for the previous language after a switch.
            if (language == cachedLang) dictionary = loaded
            return loaded
        }
    }

    fun detectSystemLang(c: Context?): String {
        var raw: String? = null
        try {
            if (c != null && c.getResources() != null && c.getResources().getConfiguration() != null) {
                val locales = c.getResources().getConfiguration().getLocales()
                if (locales != null && !locales.isEmpty()) {
                    raw = locales.get(0).getLanguage()
                }
            }
        } catch (ignored: Throwable) {}

        if (raw == null || raw.isEmpty()) {
            raw = Locale.getDefault().getLanguage()
        }
        if (raw == null || raw.isEmpty()) {
            return LANG_EN
        }
        var code = raw.trim({ it <= ' ' }).lowercase(Locale.US)
        val sep = Math.max(code.indexOf('-'), code.indexOf('_'))
        if (sep > 0) {
            code = code.substring(0, sep)
        }
        return if (SUPPORTED.contains(code)) code else LANG_EN
    }

    @Synchronized fun resetCache() {
        dictionary = null
        cachedLang = null
    }

    fun getLang(c: Context?): String {
        val lang = cachedLang
        return if (lang != null) lang else if (c == null) LANG_EN else loadLang(c)
    }

    @Synchronized private fun loadLang(c: Context): String {
        cachedLang?.let { return it }
        val p = c.getSharedPreferences("settings", Context.MODE_PRIVATE)
        var saved: String? = p.getString("lang", null)
        if (saved == null || !SUPPORTED.contains(saved)) {
            saved = detectSystemLang(c)
            p.edit().putString("lang", saved).apply()
            if (!p.contains("clock_24h")) {
                Scenes.setClock24h(c, isDefault24hForLang(saved))
            }
        }
        cachedLang = saved
        return saved
    }

    fun isDefault24hForLang(lang: String?): Boolean {
        if (lang == null) return false
        when (lang) {
            LANG_EN, LANG_HI, LANG_AR -> return false
            else -> return true
        }
    }

    @Synchronized fun setLang(c: Context, lang: String?) {
        val valid = if ((lang != null && SUPPORTED.contains(lang))) lang else LANG_EN
        if (valid != cachedLang) dictionary = null
        cachedLang = valid
        c.getSharedPreferences("settings", Context.MODE_PRIVATE)
            .edit().putString("lang", valid).apply()
        Scenes.setClock24h(c, isDefault24hForLang(valid))
    }

    fun isTr(c: Context): Boolean {
        return LANG_TR == getLang(c)
    }

    fun locale(c: Context): Locale {
        when (getLang(c)) {
            LANG_TR -> return Locale.forLanguageTag("tr-TR")
            LANG_SV -> return Locale.forLanguageTag("sv-SE")
            LANG_HI -> return Locale.forLanguageTag("hi-IN")
            LANG_ES -> return Locale.forLanguageTag("es-ES")
            LANG_FR -> return Locale.forLanguageTag("fr-FR")
            LANG_DE -> return Locale.forLanguageTag("de-DE")
            LANG_IT -> return Locale.forLanguageTag("it-IT")
            LANG_RU -> return Locale.forLanguageTag("ru-RU")
            LANG_PT -> return Locale.forLanguageTag("pt-PT")
            LANG_AR -> return Locale.forLanguageTag("ar-SA")
            LANG_JA -> return Locale.forLanguageTag("ja-JP")
            LANG_ZH -> return Locale.forLanguageTag("zh-CN")
            LANG_KO -> return Locale.forLanguageTag("ko-KR")
            else -> return Locale.US
        }
    }

    /** Returns localized string based on active language. */
    fun s(c: Context?, en: String?, tr: String?): String {
        if (en == null) return ""
        val lang = getLang(c)
        if (LANG_EN == lang) return en
        if (LANG_TR == lang) return if (tr != null) tr else en
        return translateOther(c, lang, en)
    }

    /** Translates a key using the active language dictionary. */
    fun t(c: Context?, enKey: String?): String {
        if (enKey == null) return ""
        val lang = getLang(c)
        if (LANG_EN == lang) return enKey
        if (LANG_TR == lang) {
            val v = translations(c, lang).get(enKey)
            return if (v != null) v else enKey
        }
        return translateOther(c, lang, enKey)
    }

    private fun translateOther(c: Context?, lang: String, en: String): String {
        val map = translations(c, lang)
        val direct = map.get(en)
        if (direct != null) return direct
        // Dynamic pattern translations
        if (en.endsWith("% used · Recent Apps")) {
            val num = en.substring(0, en.length - "% used · Recent Apps".length)
            return num + "% · " + map.getOrDefault("Recent Apps", "Recent Apps")
        }
        if (en.endsWith("% used · Clean")) {
            val num = en.substring(0, en.length - "% used · Clean".length)
            return num + "% · " + map.getOrDefault("Clean", "Clean")
        }
        if (en.endsWith(" min left")) {
            val num = en.substring(0, en.length - " min left".length)
            return num + " min"
        }
        if (en.startsWith("Move ")) {
            val rest = en.substring("Move ".length)
            if (rest != "left in dock" && rest != "right in dock") {
                return map.getOrDefault("Move", "Move") + " " + rest
            }
        }
        if (en.startsWith("Switch to ")) {
            val rest = en.substring("Switch to ".length)
            return map.getOrDefault("Switch", "Switch") + ": " + rest
        }
        if (en.startsWith("Done (") && en.endsWith(" apps disabled)")) {
            val num = en.substring("Done (".length, en.length - " apps disabled)".length)
            return map.getOrDefault("Done", "Done") + " (" + num + " " + map.getOrDefault("apps", "apps") + ")"
        }
        if (en.startsWith("Not done (") && en.endsWith(" disabled)")) {
            val ratio = en.substring("Not done (".length, en.length - " disabled)".length)
            return map.getOrDefault("Not done", "Not done") + " (" + ratio + ")"
        }
        return en
    }

    /** Formats the date line above the scene clock according to the active language. */
    fun formatSceneDate(c: Context, date: Date): String {
        val lang = getLang(c)
        val loc = locale(c)
        when (lang) {
            LANG_TR -> return SimpleDateFormat("d MMMM EEEE", loc).format(date)
            LANG_JA, LANG_ZH -> return SimpleDateFormat("M月d日 EEEE", loc).format(date)
            LANG_KO -> return SimpleDateFormat("M월 d일 EEEE", loc).format(date)
            LANG_DE -> return SimpleDateFormat("EEEE, d. MMMM", loc).format(date)
            LANG_SV, LANG_ES, LANG_FR, LANG_IT, LANG_PT, LANG_RU, LANG_HI, LANG_AR -> return SimpleDateFormat("EEEE d MMMM", loc).format(date)
            else -> return SimpleDateFormat("EEEE d MMMM", Locale.UK).format(date)
        }
    }

    /** Translates default profile names ("Person 1", "Default", "Kids") while preserving custom names. */
    fun profileName(c: Context, name: String?): String? {
        if (name == null) return ""
        if (isTr(c)) {
            if (name == "Default") return "Varsayılan"
            if (name.startsWith("Person ")) return "Kişi " + name.substring("Person ".length)
            if (name.startsWith("Profile ")) return "Profile " + name.substring("Profile ".length)
            if (name == "Kids") return "Çocuklar"
        } else if (LANG_RU == getLang(c)) {
            if (name == "Default") return "По умолчанию"
            if (name.startsWith("Person ")) return "Человек " + name.substring("Person ".length)
            if (name.startsWith("Profile ")) return "Профиль " + name.substring("Profile ".length)
            if (name == "Kids") return "Дети"
        } else {
            if (name == "Varsayılan") return "Default"
            if (name.startsWith("Kişi ")) return "Person " + name.substring("Kişi ".length)
            if (name.startsWith("Profil ")) return "Profile " + name.substring("Profil ".length)
        }
        return name
    }
}
