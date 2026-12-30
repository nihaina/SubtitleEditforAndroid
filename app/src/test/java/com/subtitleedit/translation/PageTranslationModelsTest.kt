package com.subtitleedit.translation

import com.subtitleedit.translation.PageTranslationLanguage.Companion.CHINESE
import com.subtitleedit.translation.PageTranslationLanguage.Companion.ENGLISH
import com.subtitleedit.translation.PageTranslationLanguage.Companion.JAPANESE
import com.subtitleedit.translation.PageTranslationLanguage.Companion.TRADITIONAL_CHINESE
import java.util.Locale
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

internal val FRENCH = PageTranslationLanguage("fr")

class PageTranslationModelsTest {
    @Test fun quickAndRealtimeChoicesRoundTripWithoutChangingOnlineCacheKeys() {
        assertEquals(4, TranslationEngine.entries.distinctBy { it.id }.size)
        for (engine in TranslationEngine.entries) {
            assertEquals(engine, TranslationEngine.fromId(engine.id))
            assertTrue(PageTranslationOptions(ENGLISH, CHINESE, engine).plan(Locale.ENGLISH).canTranslate(ENGLISH))
        }
        val keys = TranslationEngine.entries.map { PageTranslationOptions(engine = it).cacheKey(ENGLISH) }
        assertEquals(4, keys.distinct().size)
        assertTrue("online-v1\ngoogle\nen\nzh-Hans" in keys)
    }

    @Test fun bothProvidersTranslateDirectlyAndSkipEqualLanguages() {
        for (engine in PageTranslationEngine.entries) {
            val plan = PageTranslationOptions(target = CHINESE, engine = engine).plan(Locale.CANADA_FRENCH)
            assertEquals(FRENCH, plan.systemLanguage)
            assertTrue(plan.canTranslate(JAPANESE))
            assertTrue(!plan.canTranslate(CHINESE))
            assertTrue(engine.languages.all { PageTranslationLanguage.fromTag(it.tag) == it })
            assertTrue(engine.languages.all {
                (if (engine == PageTranslationEngine.GOOGLE) it.googleCode() else it.baiduCode()).isNotBlank()
            })
        }
        val explicit = PageTranslationOptions(ENGLISH, JAPANESE).plan(Locale.FRANCE)
        assertNull(explicit.systemLanguage)
        assertTrue(explicit.canTranslate(ENGLISH))
        assertTrue(!explicit.canTranslate(FRENCH))
    }

    @Test fun changingProviderNormalizesOnlyUnsupportedLanguages() {
        val options = PageTranslationOptions(FRENCH, PageTranslationLanguage("he"))
        assertEquals(options, options.normalized())
        val baidu = options.copy(engine = PageTranslationEngine.BAIDU).normalized()
        assertEquals(PageTranslationOptions(FRENCH, CHINESE, PageTranslationEngine.BAIDU), baidu)
        assertEquals("fra", baidu.source?.baiduCode())
        assertEquals("no", PageTranslationLanguage.fromTag("no")?.googleCode())
        assertEquals(PageTranslationLanguage("he"), languageFromIdentification("iw", null))
        assertNull(languageFromIdentification("zh-Latn", CHINESE))
        assertNull(languageFromIdentification("ja-Latn", JAPANESE))
    }

    @Test fun languageTagsPreserveChineseScriptsAndMapProviderCodes() {
        assertEquals(CHINESE, PageTranslationLanguage.fromTag("zh"))
        assertEquals(TRADITIONAL_CHINESE, PageTranslationLanguage.fromTag("zh-hant"))
        assertEquals(FRENCH, PageTranslationLanguage.fromTag("fr-CA"))
        assertEquals("zh-CN", CHINESE.googleCode())
        assertEquals("cht", TRADITIONAL_CHINESE.baiduCode())
        assertEquals("jp", JAPANESE.baiduCode())
        assertNull(PageTranslationLanguage.fromTag("und"))
        assertNull(PageTranslationLanguage.fromTag("ja-Latn"))
    }

    @Test fun engineDefaultsToGoogleAndUnknownIdsFallBackToGoogle() {
        assertEquals(PageTranslationEngine.GOOGLE, PageTranslationOptions().engine)
        assertEquals(PageTranslationEngine.GOOGLE, TranslationEngine.fromId(null))
        assertEquals(PageTranslationEngine.GOOGLE, TranslationEngine.fromId("unknown"))
        assertEquals(PageTranslationEngine.BAIDU, TranslationEngine.fromId("baidu"))
    }

    @Test fun mapsIdentifiedTagsToSupportedLanguages() {
        assertEquals(FRENCH, languageFromIdentification("fr-CA", ENGLISH))
        assertEquals(PageTranslationLanguage("ko"), languageFromIdentification("ko", ENGLISH))
        assertEquals(TRADITIONAL_CHINESE, languageFromIdentification("zh-Hant", CHINESE))
        assertEquals(CHINESE, languageFromIdentification("zh-Hans", TRADITIONAL_CHINESE))
        assertEquals(TRADITIONAL_CHINESE, languageFromIdentification("zh", TRADITIONAL_CHINESE))
        assertEquals(CHINESE, languageFromIdentification("zh", FRENCH))
    }

    @Test fun skipsAmbiguousShortNamesButKeepsShortNonLatinTitles() {
        assertNull(filenameLanguageSample("02_🎶"))
        assertNull(filenameLanguageSample("AB 04"))
        assertNull(filenameLanguageSample("雨"))
        assertEquals("夜雨", filenameLanguageSample("夜雨"))
        assertEquals("La pluie du soir", filenameLanguageSample("La_pluie_du_soir"))
    }
}
