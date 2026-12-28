package com.subtitleedit.util

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AsrLanguageCatalogTest {

    @Test
    fun exposesUpstreamLanguageSetsPerModel() {
        assertEquals(101, AsrLanguageCatalog.optionsFor(SettingsManager.ASR_MODEL_WHISPER).size)
        assertEquals(101, SettingsManager.TRANSCRIPTION_LANGUAGE_OPTIONS.size)
        assertEquals(101, SettingsManager.TRANSCRIPTION_LANGUAGE_IDS.size)
        assertEquals(31, AsrLanguageCatalog.optionsFor(SettingsManager.ASR_MODEL_QWEN3_ASR).size)
        assertEquals(
            listOf("auto", "zh", "en", "ja", "yue"),
            AsrLanguageCatalog.optionsFor(SettingsManager.ASR_MODEL_FUNASR_NANO).map(AsrLanguageOption::id),
        )
        assertEquals(
            listOf("auto", "zh", "en", "ja", "ko", "yue"),
            AsrLanguageCatalog.optionsFor(SettingsManager.ASR_MODEL_SENSEVOICE).map(AsrLanguageOption::id),
        )
        assertEquals(
            listOf("auto"),
            AsrLanguageCatalog.optionsFor(SettingsManager.ASR_MODEL_PARAKEET_TDT).map(AsrLanguageOption::id),
        )
        assertEquals(
            listOf("ja"),
            AsrLanguageCatalog.optionsFor(SettingsManager.ASR_MODEL_PARAKEET_CTC_JA).map(AsrLanguageOption::id),
        )
        assertEquals(
            listOf("ja"),
            AsrLanguageCatalog.optionsFor(SettingsManager.ASR_MODEL_HAAS).map(AsrLanguageOption::id),
        )
    }

    @Test
    fun mapsLanguagesForWhisperQwenAndSenseVoice() {
        assertEquals("haw", AsrLanguageCatalog.whisperCodeForLabel("夏威夷语"))
        assertEquals("tl", AsrLanguageCatalog.whisperCodeForLabel("菲律宾语"))
        assertEquals("Cantonese", Qwen3AsrLanguageMapper.toModelLanguage("粤语"))
        assertEquals("Arabic", Qwen3AsrLanguageMapper.toModelLanguage("阿拉伯语"))
        assertNull(Qwen3AsrLanguageMapper.toModelLanguage("自动检测"))
        assertEquals("yue", AsrLanguageCatalog.senseVoiceCode("粤语"))
    }

    @Test
    fun fallsBackToAutomaticSenseVoiceForUnsupportedLanguages() {
        assertEquals("自动检测", AsrLanguageCatalog.senseVoiceLabel("阿拉伯语"))
        assertEquals("auto", AsrLanguageCatalog.senseVoiceCode("阿拉伯语"))
        assertEquals(
            "自动检测",
            AsrLanguageCatalog.normalizeLabel(SettingsManager.ASR_MODEL_SENSEVOICE, "阿拉伯语"),
        )
        assertTrue(AsrLanguageCatalog.isKnownId("haw"))
        assertFalse(AsrLanguageCatalog.isKnownId("unsupported"))
    }

    @Test
    fun normalizesLegacyFunAsrLanguagesToAutomatic() {
        assertEquals(
            "自动检测",
            AsrLanguageCatalog.normalizeLabel(SettingsManager.ASR_MODEL_FUNASR_NANO, "印度尼西亚语"),
        )
        assertEquals(
            "自动检测",
            AsrLanguageCatalog.normalizeLabel(SettingsManager.ASR_MODEL_FUNASR_NANO, "阿拉伯语"),
        )
        assertEquals(
            "粤语",
            AsrLanguageCatalog.normalizeLabel(SettingsManager.ASR_MODEL_FUNASR_NANO, "粤语"),
        )
    }
}
