package com.subtitleedit.util

internal object Qwen3AsrTextNormalizer {
    private val languagePromptPrefix = Regex("""^language\s+[^<]*<asr_text>\s*""", RegexOption.IGNORE_CASE)
    private val asrTextMarker = Regex("\\s*<asr_text>\\s*", RegexOption.IGNORE_CASE)

    fun normalize(text: String): String {
        val withoutLanguagePrompt = languagePromptPrefix.replaceFirst(text.trim(), "")
        return asrTextMarker.replace(withoutLanguagePrompt, " ").trim()
    }
}

internal object Qwen3AsrLanguageMapper {
    fun toModelLanguage(language: String): String? = AsrLanguageCatalog.qwenLanguageForLabel(language)

    fun forForcedAlignment(selectedLanguage: String, detectedLanguage: String): String =
        when (selectedLanguage.trim().lowercase()) {
            "", "auto", "自动检测" -> detectedLanguage.trim().ifEmpty { selectedLanguage }
            else -> selectedLanguage
        }
}
