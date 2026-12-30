package com.subtitleedit.translation

import com.subtitleedit.R
import java.util.Locale

/** Quick previews and live captions share choices. HTTP clients only accept online engines. */
internal sealed interface TranslationEngine {
    val id: String
    val label: Int
    val languages: List<PageTranslationLanguage>

    companion object {
        val entries: List<TranslationEngine> get() = PageTranslationEngine.entries + GemmaCaptionEngine.entries
        fun fromId(id: String?): TranslationEngine = entries.firstOrNull { it.id == id } ?: PageTranslationEngine.GOOGLE
    }
}

internal enum class GemmaCaptionEngine(
    override val id: String, override val label: Int,
) : TranslationEngine {
    CPU("gemma4-e2b-cpu", R.string.realtime_subtitle_gemma_cpu),
    NPU("gemma4-e2b-npu", R.string.realtime_subtitle_gemma_npu);

    override val languages get() = PageTranslationLanguage.googleLanguages
}

internal enum class PageTranslationEngine(override val id: String) : TranslationEngine {
    GOOGLE("google"),
    BAIDU("baidu");

    override val label: Int get() = when (this) {
        GOOGLE -> R.string.page_translation_engine_google_name
        BAIDU -> R.string.page_translation_engine_baidu
    }

    override val languages: List<PageTranslationLanguage>
        get() = when (this) {
            GOOGLE -> PageTranslationLanguage.googleLanguages
            BAIDU -> PageTranslationLanguage.baiduLanguages
        }

    companion object {
        fun fromId(id: String?): PageTranslationEngine = entries.firstOrNull { it.id == id } ?: GOOGLE
    }
}

@JvmInline
internal value class PageTranslationLanguage(val tag: String) {
    fun toLocale(): Locale = Locale.forLanguageTag(tag)

    fun googleCode(): String = when (tag) {
        "zh-Hans" -> "zh-CN"
        "zh-Hant" -> "zh-TW"
        "nb" -> "no"
        else -> tag
    }

    fun baiduCode(): String = if (tag == "yue") tag else baiduCodes.getValue(tag)

    companion object {
        val CHINESE = PageTranslationLanguage("zh-Hans")
        val TRADITIONAL_CHINESE = PageTranslationLanguage("zh-Hant")
        val JAPANESE = PageTranslationLanguage("ja")
        val ENGLISH = PageTranslationLanguage("en")

        // Keep previously saved language tags, including Hebrew and Norwegian Bokmål.
        val googleLanguages = listOf(
            "af", "ar", "az", "bg", "bn", "bs", "ca", "cs", "da", "de", "el", "en", "es", "et", "eu",
            "fa", "fi", "fr", "gl", "gu", "he", "hi", "hr", "hu", "id", "is", "it", "ja", "kn", "ko",
            "lt", "lv", "ml", "mr", "ms", "nb", "nl", "pl", "pt", "ro", "ru", "sk", "sl", "sq", "sr",
            "sv", "ta", "te", "th", "tr", "uk", "ur", "vi", "zh-Hans", "zh-Hant",
        ).map(::PageTranslationLanguage)

        private val baiduCodes = mapOf(
            "zh-Hans" to "zh", "zh-Hant" to "cht", "en" to "en", "ja" to "jp", "ko" to "kor",
            "fr" to "fra", "es" to "spa", "th" to "th", "ar" to "ara", "ru" to "ru", "pt" to "pt",
            "de" to "de", "it" to "it", "el" to "el", "nl" to "nl", "pl" to "pl", "bg" to "bul",
            "et" to "est", "da" to "dan", "fi" to "fin", "cs" to "cs", "ro" to "rom", "sl" to "slo",
            "sv" to "swe", "hu" to "hu", "vi" to "vie",
        )
        val baiduLanguages = baiduCodes.keys.map(::PageTranslationLanguage)

        fun fromTag(tag: String?): PageTranslationLanguage? {
            val locale = tag?.let(Locale::forLanguageTag) ?: return null
            val base = locale.toLanguageTag().substringBefore('-')
            if (base == "zh") return when (locale.script) {
                "Hant" -> TRADITIONAL_CHINESE
                "Hans" -> CHINESE
                "" -> if (locale.country in setOf("TW", "HK", "MO")) TRADITIONAL_CHINESE else CHINESE
                else -> null
            }
            if (locale.script == "Latn" && base in setOf("ja", "ko")) return null
            val language = if (base == "no") "nb" else base
            return googleLanguages.firstOrNull { it.tag == language }
        }
    }
}

internal data class PageTranslationOptions(
    val source: PageTranslationLanguage? = null,
    val target: PageTranslationLanguage = PageTranslationLanguage.CHINESE,
    val engine: PageTranslationEngine = PageTranslationEngine.GOOGLE,
) {
    fun normalized(): PageTranslationOptions = copy(
        source = source?.takeIf { it in engine.languages },
        target = target.takeIf { it in engine.languages } ?: PageTranslationLanguage.CHINESE,
    )

    fun cacheKey(source: PageTranslationLanguage): String = "online-v1\n${engine.id}\n${source.tag}\n${target.tag}"

    fun plan(locale: Locale) = PageTranslationPlan(
        normalized(),
        if (source == null) PageTranslationLanguage.fromTag(locale.toLanguageTag()) else null,
    )
}

internal data class PageTranslationPlan(
    val options: PageTranslationOptions,
    val systemLanguage: PageTranslationLanguage?,
) {
    fun canTranslate(source: PageTranslationLanguage): Boolean =
        source != options.target && (options.source == null || source == options.source) &&
            source in options.engine.languages
}
