package com.subtitleedit.player

import android.content.Context
import android.content.SharedPreferences
import android.graphics.Color
import com.subtitleedit.R
import com.subtitleedit.translation.TranslationEngine
import com.subtitleedit.translation.GemmaCaptionEngine
import com.subtitleedit.translation.PageTranslationEngine
import com.subtitleedit.translation.PageTranslationLanguage
import com.subtitleedit.translation.PageTranslationOptions
import com.subtitleedit.util.AsrLanguageCatalog
import com.subtitleedit.util.AsrLanguageOption
import com.subtitleedit.util.RestoreSkipReason
import com.subtitleedit.util.SettingsManager
import com.subtitleedit.util.realtime.CaptionTranslationRequest
import com.subtitleedit.util.restoreSettingsSnapshot

internal fun Context.realtimeLanguageName(language: PageTranslationLanguage): String = when (language) {
    PageTranslationLanguage.CHINESE -> getString(R.string.realtime_subtitle_target_simplified)
    PageTranslationLanguage.TRADITIONAL_CHINESE -> getString(R.string.realtime_subtitle_target_traditional)
    else -> language.toLocale().getDisplayLanguage(resources.configuration.locales[0])
}

internal val realtimeEngines = TranslationEngine.entries

internal data class RealtimeTranslationOptions(
    val enabled: Boolean = false,
    val engine: TranslationEngine = PageTranslationEngine.GOOGLE,
    val followDefault: Boolean = true,
    val target: PageTranslationLanguage = PageTranslationLanguage.CHINESE,
    val bilingual: Boolean = true,
) {
    val notice get() = if (engine is GemmaCaptionEngine) R.string.realtime_subtitle_local_notice
        else R.string.realtime_subtitle_translation_notice

    fun withEngine(selection: TranslationEngine?, defaults: PageTranslationOptions): RealtimeTranslationOptions {
        val selected = selection ?: defaults.engine
        return copy(
            engine = selected,
            followDefault = selection == null,
            target = target.takeIf { it in selected.languages }
                ?: defaults.target.takeIf { it in selected.languages } ?: PageTranslationLanguage.CHINESE,
        )
    }
}

internal data class RealtimeSubtitleOptions(
    val fontSize: Int = DEFAULT_FONT_SIZE,
    val opacity: Int = DEFAULT_OPACITY,
    val language: AsrLanguageOption = AsrLanguageCatalog.automatic,
    val includeTimes: Boolean = false,
    val translation: RealtimeTranslationOptions = RealtimeTranslationOptions(),
    // These fields belong to the current save dialog and its retries only.
    val includeTranslations: Boolean? = null,
    val saveFileName: String = "",
) {
    fun translationOptions(): CaptionTranslationRequest? {
        if (!translation.enabled) return null
        val source = when (language.id) {
            "auto" -> null
            "yue" -> PageTranslationLanguage("yue")
            else -> PageTranslationLanguage.fromTag(language.id)
        }
        return CaptionTranslationRequest(source, translation.target, translation.engine)
    }

    fun languageLabel(context: Context): String {
        val automatic = context.getString(R.string.realtime_subtitle_auto)
        if (!translation.enabled) return if (language == AsrLanguageCatalog.automatic) automatic else language.label
        val source = if (language == AsrLanguageCatalog.automatic) automatic else language.label.take(1)
        val target = when (translation.target) {
            PageTranslationLanguage.CHINESE -> "简中"
            PageTranslationLanguage.TRADITIONAL_CHINESE -> "繁中"
            else -> context.realtimeLanguageName(translation.target).removeSuffix("语").take(3)
        }
        return "$source→$target"
    }

    val backgroundColor get() = Color.argb((255 * opacity + 50) / 100, 0, 0, 0)

    companion object {
        const val DEFAULT_FONT_SIZE = 16
        const val DEFAULT_OPACITY = 85
        val fontSizes = listOf(13, DEFAULT_FONT_SIZE, 19, 22, 25)
    }
}

internal data class RealtimeWindowPlacement(
    val centerX: Float = 0.5f,
    val centerY: Float = 0.64f,
    val widthDp: Int = 0, // Use the available width until the user resizes it.
    val heightDp: Int = 228,
)

/** Live captions have their own appearance and position, independent of playback. */
internal class RealtimeSubtitlePreferences(
    private val prefs: SharedPreferences,
    private val defaults: () -> PageTranslationOptions = { PageTranslationOptions() },
) {
    constructor(context: Context) : this(
        context.getSharedPreferences("realtime_subtitle", Context.MODE_PRIVATE),
        { SettingsManager.getInstance(context).getPageTranslationOptions() },
    )

    var translation: RealtimeTranslationOptions
        get() {
            val quick = defaults()
            val selection = prefs.getString("translation_engine", null)?.let { id ->
                realtimeEngines.find { it.id == id }
            }
            return RealtimeTranslationOptions(
                enabled = prefs.getBoolean("translate", false),
                target = PageTranslationLanguage.fromTag(prefs.getString("translation_target", null)) ?: quick.target,
                bilingual = prefs.getBoolean("bilingual", true),
            ).withEngine(selection, quick)
        }
        set(value) = prefs.edit()
            .putBoolean("translate", value.enabled)
            .putString("translation_engine", value.engine.id.takeUnless { value.followDefault })
            .putString("translation_target", value.target.tag)
            .putBoolean("bilingual", value.bilingual)
            .apply()

    // Ignore the retired model_type and per-model keys. "language" belongs to SenseVoice.
    var options: RealtimeSubtitleOptions
        get() {
            val languageId = prefs.getString("language", null)
            return RealtimeSubtitleOptions(
                fontSize = prefs.getInt("font_size", RealtimeSubtitleOptions.DEFAULT_FONT_SIZE)
                    .takeIf { it in RealtimeSubtitleOptions.fontSizes } ?: RealtimeSubtitleOptions.DEFAULT_FONT_SIZE,
                opacity = prefs.getInt("opacity", RealtimeSubtitleOptions.DEFAULT_OPACITY).coerceIn(0, 100),
                language = AsrLanguageCatalog.senseVoiceOptions.firstOrNull { it.id == languageId }
                    ?: AsrLanguageCatalog.automatic,
                includeTimes = prefs.getBoolean("include_times", false),
                translation = translation,
            )
        }
        set(value) {
            prefs.edit()
                .putInt("font_size", value.fontSize)
                .putInt("opacity", value.opacity)
                .putString("language", value.language.id)
                .putBoolean("include_times", value.includeTimes)
                .apply()
            if (value.translation != translation) translation = value.translation
        }

    var placement: RealtimeWindowPlacement
        get() {
            val defaults = RealtimeWindowPlacement()
            return RealtimeWindowPlacement(
                prefs.getFloat("center_x", defaults.centerX).coerceIn(0f, 1f),
                prefs.getFloat("center_y", defaults.centerY).coerceIn(0f, 1f),
                prefs.getInt("width_dp", defaults.widthDp),
                prefs.getInt("height_dp", defaults.heightDp),
            )
        }
        set(value) = prefs.edit()
            .putFloat("center_x", value.centerX)
            .putFloat("center_y", value.centerY)
            .putInt("width_dp", value.widthDp)
            .putInt("height_dp", value.heightDp)
            .apply()

    fun exportSettingsSnapshot(): Map<String, Any> {
        val current = options
        val window = placement
        return linkedMapOf(
            "language" to current.language.id,
            "font_size" to current.fontSize,
            "opacity" to current.opacity,
            "include_times" to current.includeTimes,
            "translate" to current.translation.enabled,
            "bilingual" to current.translation.bilingual,
            // An unset engine or target follows quick translation, even when its defaults change later.
            "translation_engine" to prefs.getString("translation_engine", null).orEmpty(),
            "translation_target" to prefs.getString("translation_target", null).orEmpty(),
            "center_x" to window.centerX,
            "center_y" to window.centerY,
            "width_dp" to window.widthDp,
            "height_dp" to window.heightDp,
        )
    }

    fun restoreSettingsSnapshot(values: Map<String, Any>, onSkip: (String, RestoreSkipReason) -> Unit) {
        val followDefault = setOf("translation_engine", "translation_target").filterTo(mutableSetOf()) { values[it] == "" }
        prefs.restoreSettingsSnapshot(values - followDefault, exportSettingsSnapshot(), followDefault, onSkip) { key, value ->
            when (key) {
                "language" -> AsrLanguageCatalog.senseVoiceOptions.any { it.id == value }
                "font_size" -> value is Int && value in RealtimeSubtitleOptions.fontSizes
                "opacity" -> value is Int && value in 0..100
                "translation_engine" -> realtimeEngines.any { it.id == value }
                "translation_target" -> value is String && PageTranslationLanguage.fromTag(value) != null
                "center_x", "center_y" -> value is Float && value in 0f..1f
                "width_dp" -> value is Int && value >= 0
                "height_dp" -> value is Int && value > 0
                else -> true
            }
        }
    }
}
