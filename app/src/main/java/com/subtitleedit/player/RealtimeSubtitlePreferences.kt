package com.subtitleedit.player

import android.content.SharedPreferences
import android.graphics.Color
import com.subtitleedit.util.AsrLanguageCatalog
import com.subtitleedit.util.AsrLanguageOption

internal data class RealtimeSubtitleOptions(
    val fontSize: Int = DEFAULT_FONT_SIZE,
    val opacity: Int = DEFAULT_OPACITY,
    val language: AsrLanguageOption = AsrLanguageCatalog.automatic,
    val includeTimes: Boolean = false,
) {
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
internal class RealtimeSubtitlePreferences(private val prefs: SharedPreferences) {
    var options: RealtimeSubtitleOptions
        get() = RealtimeSubtitleOptions(
            fontSize = prefs.getInt("font_size", RealtimeSubtitleOptions.DEFAULT_FONT_SIZE)
                .takeIf { it in RealtimeSubtitleOptions.fontSizes } ?: RealtimeSubtitleOptions.DEFAULT_FONT_SIZE,
            opacity = prefs.getInt("opacity", RealtimeSubtitleOptions.DEFAULT_OPACITY).coerceIn(0, 100),
            language = AsrLanguageCatalog.senseVoiceOptions.firstOrNull {
                it.id == prefs.getString("language", null)
            } ?: AsrLanguageCatalog.automatic,
            includeTimes = prefs.getBoolean("include_times", false),
        )
        set(value) = prefs.edit()
            .putInt("font_size", value.fontSize)
            .putInt("opacity", value.opacity)
            .putString("language", value.language.id)
            .putBoolean("include_times", value.includeTimes)
            .apply()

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
