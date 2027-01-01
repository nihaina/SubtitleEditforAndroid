package com.subtitleedit

import android.app.Application
import com.subtitleedit.ui.settings.AsrRuntimeSettingsState
import com.subtitleedit.util.SettingsManager
import kotlin.math.roundToInt

internal class AsrRuntimeSettingsViewModel(
    application: Application
) : AppViewModel<AsrRuntimeSettingsState, Nothing>(application, AsrRuntimeSettingsState()) {
    private val settings = SettingsManager.getInstance(application)

    init {
        setState {
            AsrRuntimeSettingsState(
                threads = settings.getSpeechAsrThreads(),
                hotwordsEnabled = settings.isSpeechHotwordsEnabled(),
                hotwords = settings.getSpeechHotwords(),
                hotwordsScore = settings.getSpeechHotwordsScore()
            )
        }
    }

    fun setThreads(value: Float) {
        val threads = value.roundToInt().coerceIn(1, 8)
        setState { copy(threads = threads) }
        settings.setSpeechAsrThreads(threads)
    }

    fun setHotwordsEnabled(enabled: Boolean) {
        setState { copy(hotwordsEnabled = enabled) }
        settings.setSpeechHotwordsEnabled(enabled)
    }

    /** Edits are kept in memory until [saveHotwords]. */
    fun setHotwords(hotwords: String) = setState { copy(hotwords = hotwords) }

    fun saveHotwords() = settings.setSpeechHotwords(currentState.hotwords)

    fun setHotwordsScore(score: Float) {
        setState { copy(hotwordsScore = score) }
        settings.setSpeechHotwordsScore(score)
    }
}
