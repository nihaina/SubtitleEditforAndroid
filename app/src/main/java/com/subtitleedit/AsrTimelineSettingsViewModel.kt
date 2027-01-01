package com.subtitleedit

import android.app.Application
import android.widget.Toast
import com.subtitleedit.ui.settings.AsrTimelineSettingsState
import com.subtitleedit.util.AsrModelChoice
import com.subtitleedit.util.SettingsManager
import com.subtitleedit.util.TokenTimestampGenerator
import java.util.Locale
import kotlin.math.roundToInt

/** Shared timeline settings for SenseVoice, Haas and Parakeet. */
internal class AsrTimelineSettingsViewModel(
    application: Application,
    private val model: AsrModelChoice
) : AppViewModel<AsrTimelineSettingsState, Nothing>(application, AsrTimelineSettingsState()) {
    private val modelType = model.type
    private val settingsManager = SettingsManager.getInstance(application)

    init {
        setState { loadSettings() }
    }

    private fun loadSettings(): AsrTimelineSettingsState {
        val tokenTimestampModelAvailable = hasUsableTokenTimestampModel()
        val fixedSegmentSeconds = settingsManager.getSpeechFixedSegmentSeconds(modelType)
        val mergeGapMs = settingsManager.getSpeechTokenTimestampMergeGapMs(modelType)
        return AsrTimelineSettingsState(
            useVadTimestamp = settingsManager.isAsrVadTimestampEnabled(modelType),
            dynamicPaddingEnabled = settingsManager.isSpeechVadDynamicPaddingEnabled(modelType),
            fixedSegmentSeconds = fixedSegmentSeconds,
            fixedSegmentSecondsText = String.format(Locale.US, "%d", fixedSegmentSeconds),
            fixedVadSegmentation = settingsManager.isSpeechFixedVadSegmentationEnabled(modelType),
            tokenTimestampModelAvailable = tokenTimestampModelAvailable,
            tokenTimestampEnabled = tokenTimestampModelAvailable &&
                settingsManager.isSpeechTokenTimestampEnabled(modelType),
            tokenTimestampMerge = settingsManager.isSpeechTokenTimestampMergeEnabled(modelType),
            smartMerge = settingsManager.isSpeechTokenTimestampSmartMergeEnabled(modelType),
            filterLongMerge = settingsManager.isSpeechTokenTimestampLongSegmentFilterEnabled(modelType),
            punctuationSplit = settingsManager.isSpeechTokenTimestampPunctuationSplitEnabled(modelType),
            splitPunctuation = settingsManager.getSpeechTokenTimestampSplitPunctuation(modelType),
            mergeMaxCharacters = settingsManager.getSpeechTokenTimestampMergeMaxCharacters(modelType),
            mergeGapMs = mergeGapMs,
            mergeGapText = String.format(Locale.US, "%.0f", mergeGapMs.toFloat()),
            japaneseHybrid = settingsManager.isParakeetJapaneseHybridEnabled(),
            parallelRecognitionEnabled = modelType == SettingsManager.ASR_MODEL_SENSEVOICE &&
                settingsManager.isSenseVoiceParallelRecognitionEnabled(),
        )
    }

    fun setUseVadTimestamp(enabled: Boolean) {
        settingsManager.setAsrVadTimestampEnabled(modelType, enabled)
        setState {
            copy(
                useVadTimestamp = enabled,
                tokenTimestampEnabled = if (!enabled) {
                    tokenTimestampModelAvailable && settingsManager.isSpeechTokenTimestampEnabled(modelType)
                } else {
                    tokenTimestampEnabled
                }
            )
        }
    }

    fun setDynamicPaddingEnabled(enabled: Boolean) {
        settingsManager.setSpeechVadDynamicPaddingEnabled(enabled, modelType)
        setState { copy(dynamicPaddingEnabled = enabled) }
    }

    fun setFixedSegmentSeconds(value: Float) {
        val seconds = value.roundToInt().coerceIn(SettingsManager.FIXED_SEGMENT_SECONDS_RANGE)
        setState {
            copy(
                fixedSegmentSeconds = seconds,
                fixedSegmentSecondsText = String.format(Locale.US, "%d", seconds)
            )
        }
        settingsManager.setSpeechFixedSegmentSeconds(seconds, modelType)
    }

    fun setFixedSegmentSecondsText(text: String) {
        val seconds = text.toIntOrNull()?.coerceIn(SettingsManager.FIXED_SEGMENT_SECONDS_RANGE)
        setState {
            copy(
                fixedSegmentSecondsText = text,
                fixedSegmentSeconds = seconds ?: fixedSegmentSeconds,
            )
        }
        if (seconds != null) settingsManager.setSpeechFixedSegmentSeconds(seconds, modelType)
    }

    fun setFixedVadSegmentation(enabled: Boolean) {
        setState { copy(fixedVadSegmentation = enabled) }
        settingsManager.setSpeechFixedVadSegmentationEnabled(modelType, enabled)
    }

    fun setJapaneseHybrid(enabled: Boolean) {
        settingsManager.setParakeetJapaneseHybridEnabled(enabled)
        setState { copy(japaneseHybrid = enabled) }
    }

    fun setParallelRecognitionEnabled(enabled: Boolean) {
        settingsManager.setSenseVoiceParallelRecognitionEnabled(enabled)
        setState { copy(parallelRecognitionEnabled = enabled) }
    }

    fun setTokenTimestampEnabled(enabled: Boolean) {
        if (enabled && !hasUsableTokenTimestampModel()) {
            toast(R.string.activity_speech_to_subtitle_settings_text_47, duration = Toast.LENGTH_LONG)
            return
        }
        setState { copy(tokenTimestampEnabled = enabled) }
        settingsManager.setSpeechTokenTimestampEnabled(enabled, modelType)
    }

    fun setTokenTimestampMerge(enabled: Boolean) {
        setState { copy(tokenTimestampMerge = enabled) }
        settingsManager.setSpeechTokenTimestampMergeEnabled(enabled, modelType)
    }

    fun setSmartMerge(enabled: Boolean) {
        setState { copy(smartMerge = enabled) }
        settingsManager.setSpeechTokenTimestampSmartMergeEnabled(enabled, modelType)
    }

    fun setFilterLongMerge(enabled: Boolean) {
        setState { copy(filterLongMerge = enabled) }
        settingsManager.setSpeechTokenTimestampLongSegmentFilterEnabled(enabled, modelType)
    }

    fun setPunctuationSplit(enabled: Boolean) {
        setState { copy(punctuationSplit = enabled) }
        settingsManager.setSpeechTokenTimestampPunctuationSplitEnabled(enabled, modelType)
    }

    fun setSplitPunctuation(punctuation: List<String>) {
        settingsManager.setSpeechTokenTimestampSplitPunctuation(punctuation, modelType)
        setState { copy(splitPunctuation = settingsManager.getSpeechTokenTimestampSplitPunctuation(modelType)) }
    }

    fun setMergeMaxCharacters(value: Float) {
        val count = value.roundToInt().coerceIn(15, 50)
        setState { copy(mergeMaxCharacters = count) }
        settingsManager.setSpeechTokenTimestampMergeMaxCharacters(count, modelType)
    }

    fun setMergeGap(value: Float) {
        val gapMs = snap(value, 50f, 0f, 5000f).roundToInt()
        setState {
            copy(
                mergeGapMs = gapMs,
                mergeGapText = String.format(Locale.US, "%.0f", gapMs.toFloat())
            )
        }
        settingsManager.setSpeechTokenTimestampMergeGapMs(gapMs, modelType)
    }

    fun setMergeGapText(text: String) {
        setState { copy(mergeGapText = text) }
        if (text.isBlank() || text.endsWith(".")) return
        val value = text.toFloatOrNull() ?: return
        setMergeGap(value)
    }

    private fun hasUsableTokenTimestampModel(): Boolean {
        return TokenTimestampGenerator.isConfigured(app, model)
    }

    private fun snap(value: Float, step: Float, min: Float, max: Float): Float {
        val clamped = value.coerceIn(min, max)
        return (Math.round((clamped - min) / step) * step + min).coerceIn(min, max)
    }
}
