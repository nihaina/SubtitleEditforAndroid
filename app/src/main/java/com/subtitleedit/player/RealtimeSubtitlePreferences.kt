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
import com.subtitleedit.util.AsrModelChoice
import com.subtitleedit.util.SettingsManager
import com.subtitleedit.util.realtime.CaptionTranslationRequest
import com.subtitleedit.util.realtime.realtimeModels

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
    val model: AsrModelChoice = AsrModelChoice.SENSEVOICE,
    // Only the save dialog has this choice. Never carry it into another recording.
    val includeTranslations: Boolean? = null,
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

    var model: AsrModelChoice
        get() {
            val type = prefs.getString("model_type", null)
            return realtimeModels.firstOrNull { it.type == type } ?: AsrModelChoice.SENSEVOICE
        }
        set(value) {
            require(value in realtimeModels)
            prefs.edit().putString("model_type", value.type).apply()
        }

    // Preserve the original SenseVoice preference, including a Korean selection.
    private fun languageKey(model: AsrModelChoice) =
        if (model == AsrModelChoice.SENSEVOICE) "language" else "language_${model.type}"

    fun optionsFor(model: AsrModelChoice): RealtimeSubtitleOptions {
        val languageId = prefs.getString(languageKey(model), null)
        return RealtimeSubtitleOptions(
            model = model,
            fontSize = prefs.getInt("font_size", RealtimeSubtitleOptions.DEFAULT_FONT_SIZE)
                .takeIf { it in RealtimeSubtitleOptions.fontSizes } ?: RealtimeSubtitleOptions.DEFAULT_FONT_SIZE,
            opacity = prefs.getInt("opacity", RealtimeSubtitleOptions.DEFAULT_OPACITY).coerceIn(0, 100),
            language = AsrLanguageCatalog.optionsFor(model.type).firstOrNull { it.id == languageId }
                ?: AsrLanguageCatalog.automatic,
            includeTimes = prefs.getBoolean("include_times", false),
            translation = translation,
        )
    }

    var options: RealtimeSubtitleOptions
        get() = optionsFor(model)
        set(value) {
            prefs.edit()
                .putInt("font_size", value.fontSize)
                .putInt("opacity", value.opacity)
                .putString(languageKey(value.model), value.language.id)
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
}
