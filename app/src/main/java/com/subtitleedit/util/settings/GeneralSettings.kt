package com.subtitleedit.util.settings

import android.content.SharedPreferences
import com.subtitleedit.translation.PageTranslationEngine
import com.subtitleedit.translation.PageTranslationLanguage
import com.subtitleedit.translation.PageTranslationOptions
import com.subtitleedit.util.SettingsManager.Companion.AUTO_ENCODING
import com.subtitleedit.util.SettingsManager.Companion.THEME_DARK
import com.subtitleedit.util.SettingsManager.Companion.THEME_LIGHT
import com.subtitleedit.util.SettingsManager.Companion.THEME_SYSTEM
import com.subtitleedit.util.SettingsManager.Companion.TTS_LANGUAGE_AUTO
import com.subtitleedit.util.SettingsManager.Companion.TTS_LANGUAGE_CHINESE
import com.subtitleedit.util.SettingsManager.Companion.TTS_LANGUAGE_ENGLISH
import com.subtitleedit.util.SettingsManager.Companion.TTS_LANGUAGE_JAPANESE
import com.subtitleedit.util.SettingsManager.Companion.TTS_LANGUAGE_SYSTEM
import com.subtitleedit.util.SettingsSnapshotFields
import java.nio.charset.Charset
import java.nio.charset.StandardCharsets

private const val KEY_DEFAULT_ENCODING = "default_encoding"
private const val KEY_CHECK_UPDATES_ON_STARTUP = "check_updates_on_startup"
private const val KEY_THEME_MODE = "theme_mode"
private const val KEY_TTS_ENGINE = "tts_engine"
private const val KEY_TTS_LANGUAGE = "tts_language"
internal const val KEY_PAGE_TRANSLATION_SOURCE = "page_translation_source"
private const val KEY_PAGE_TRANSLATION_TARGET = "page_translation_target"
private const val KEY_PAGE_TRANSLATION_ENGINE = "page_translation_engine"

internal class GeneralSettings(private val prefs: SharedPreferences) {
    /**
     * 获取默认编码
     */
    fun getDefaultEncoding(): Charset {
        val encodingName = prefs.getString(KEY_DEFAULT_ENCODING, AUTO_ENCODING)
        if (encodingName.equals(AUTO_ENCODING, ignoreCase = true)) {
            // Keep this getter non-null for existing callers that use UTF-8 as a fallback
            // outside the editor's file-open path. Automatic reads check the flag below.
            return StandardCharsets.UTF_8
        }
        return try {
            Charset.forName(encodingName ?: StandardCharsets.UTF_8.name())
        } catch (e: Exception) {
            StandardCharsets.UTF_8
        }
    }

    /**
     * 设置默认编码
     */
    fun setDefaultEncoding(charset: Charset) {
        prefs.edit().putString(KEY_DEFAULT_ENCODING, charset.name()).apply()
    }

    fun isDefaultEncodingAutomatic(): Boolean =
        prefs.getString(KEY_DEFAULT_ENCODING, AUTO_ENCODING)
            .equals(AUTO_ENCODING, ignoreCase = true)

    fun setDefaultEncodingAutomatic() {
        prefs.edit().putString(KEY_DEFAULT_ENCODING, AUTO_ENCODING).apply()
    }

    /** Returns the configured charset, or null when automatic detection is enabled. */
    fun getDefaultEncodingOrNull(): Charset? =
        if (isDefaultEncodingAutomatic()) null else getDefaultEncoding()

    /** Alias used by file-open flows to make the automatic/null contract explicit. */
    fun getConfiguredEncoding(): Charset? = getDefaultEncodingOrNull()

    fun getThemeMode(): String {
        return prefs.getString(KEY_THEME_MODE, THEME_SYSTEM) ?: THEME_SYSTEM
    }

    fun setThemeMode(mode: String) {
        prefs.edit().putString(KEY_THEME_MODE, mode).apply()
    }

    fun shouldCheckUpdatesOnStartup(): Boolean {
        return prefs.getBoolean(KEY_CHECK_UPDATES_ON_STARTUP, true)
    }

    fun setCheckUpdatesOnStartup(enabled: Boolean) {
        prefs.edit().putBoolean(KEY_CHECK_UPDATES_ON_STARTUP, enabled).apply()
    }

    /** 空字符串表示跟随系统默认 TTS 引擎。 */
    fun getTtsEngine(): String = prefs.getString(KEY_TTS_ENGINE, "") ?: ""

    fun setTtsEngine(packageName: String) {
        prefs.edit().putString(KEY_TTS_ENGINE, packageName).apply()
    }

    fun getTtsLanguage(): String = prefs.getString(KEY_TTS_LANGUAGE, TTS_LANGUAGE_AUTO)
        ?.takeIf {
            it == TTS_LANGUAGE_SYSTEM || it == TTS_LANGUAGE_CHINESE ||
                it == TTS_LANGUAGE_JAPANESE || it == TTS_LANGUAGE_ENGLISH ||
                it == TTS_LANGUAGE_AUTO
        }
        ?: TTS_LANGUAGE_AUTO

    fun setTtsLanguage(language: String) {
        prefs.edit().putString(KEY_TTS_LANGUAGE, language).apply()
    }

    internal fun getPageTranslationOptions(): PageTranslationOptions = PageTranslationOptions(
        engine = PageTranslationEngine.fromId(prefs.getString(KEY_PAGE_TRANSLATION_ENGINE, null)),
        source = PageTranslationLanguage.fromTag(prefs.getString(KEY_PAGE_TRANSLATION_SOURCE, null)),
        target = PageTranslationLanguage.fromTag(prefs.getString(KEY_PAGE_TRANSLATION_TARGET, null))
            ?: PageTranslationLanguage.CHINESE,
    ).normalized()

    internal fun setPageTranslationOptions(options: PageTranslationOptions) {
        prefs.edit()
            .putString(KEY_PAGE_TRANSLATION_ENGINE, options.engine.id)
            .putString(KEY_PAGE_TRANSLATION_SOURCE, options.source?.tag)
            .putString(KEY_PAGE_TRANSLATION_TARGET, options.target.tag)
            .apply()
    }

    fun registerFields(fields: SettingsSnapshotFields) = with(fields) {
        field(KEY_DEFAULT_ENCODING, { getDefaultEncodingOrNull()?.name() ?: AUTO_ENCODING }) {
            it == AUTO_ENCODING || runCatching { Charset.isSupported(it) }.getOrDefault(false)
        }
        field(KEY_THEME_MODE, ::getThemeMode) { it in setOf(THEME_LIGHT, THEME_DARK, THEME_SYSTEM) }
        field(KEY_CHECK_UPDATES_ON_STARTUP, ::shouldCheckUpdatesOnStartup)
    }

    fun registerLanguageFields(fields: SettingsSnapshotFields) = with(fields) {
        field(KEY_PAGE_TRANSLATION_ENGINE, { getPageTranslationOptions().engine.id }) {
            PageTranslationEngine.entries.any { engine -> engine.id == it }
        }
        field(KEY_TTS_ENGINE, ::getTtsEngine)
        field(KEY_TTS_LANGUAGE, ::getTtsLanguage) {
            it in setOf(TTS_LANGUAGE_AUTO, TTS_LANGUAGE_SYSTEM, TTS_LANGUAGE_CHINESE, TTS_LANGUAGE_JAPANESE, TTS_LANGUAGE_ENGLISH)
        }
        field(KEY_PAGE_TRANSLATION_SOURCE, { getPageTranslationOptions().source?.tag.orEmpty() }) {
            it.isEmpty() || PageTranslationLanguage.fromTag(it) != null
        }
        field(KEY_PAGE_TRANSLATION_TARGET, { getPageTranslationOptions().target.tag }) {
            PageTranslationLanguage.fromTag(it) != null
        }
    }
}
