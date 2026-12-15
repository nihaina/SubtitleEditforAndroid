package com.subtitleedit.util.settings

import android.content.SharedPreferences
import com.subtitleedit.util.SettingsManager.Companion.SECONDARY_VAD_MODE_NONE
import com.subtitleedit.util.SettingsManager.Companion.SECONDARY_VAD_MODE_UNCOVERED
import com.subtitleedit.util.SettingsManager.Companion.SECONDARY_VAD_MODE_WITHIN_SEGMENTS
import com.subtitleedit.util.SettingsSnapshotFields

internal const val KEY_VAD_MODEL_PATH = "vad_model_path"
internal const val KEY_VAD_USE_BUILT_IN_MODEL = "vad_use_built_in_model"
private const val KEY_VAD_THRESHOLD = "vad_threshold"
private const val KEY_VAD_MIN_SILENCE_DURATION = "vad_min_silence_duration"
private const val KEY_VAD_MIN_SPEECH_DURATION = "vad_min_speech_duration"
private const val KEY_VAD_MAX_SPEECH_DURATION = "vad_max_speech_duration"
private const val KEY_STT_VAD_MERGE_ENABLED = "stt_vad_merge_enabled"
private const val KEY_STT_VAD_MERGE_GAP_MS = "stt_vad_merge_gap_ms"
private const val KEY_STT_SECONDARY_VAD_MODE = "stt_secondary_vad_mode"
private const val KEY_STT_SECONDARY_VAD_THRESHOLD = "stt_secondary_vad_threshold"
private const val KEY_STT_SECONDARY_VAD_MIN_SILENCE_DURATION =
    "stt_secondary_vad_min_silence_duration"
private const val KEY_STT_SECONDARY_VAD_MIN_SPEECH_DURATION =
    "stt_secondary_vad_min_speech_duration"
private const val KEY_STT_SECONDARY_VAD_MAX_SPEECH_DURATION =
    "stt_secondary_vad_max_speech_duration"
private const val KEY_STT_SECONDARY_VAD_MERGE_ENABLED =
    "stt_secondary_vad_merge_enabled"
private const val KEY_STT_SECONDARY_VAD_MERGE_GAP_MS =
    "stt_secondary_vad_merge_gap_ms"

internal class VadSettings(private val prefs: SharedPreferences) {
    /**
     * 获取 VAD 模型文件路径
     */
    fun getVadModelPath(): String {
        return prefs.getString(KEY_VAD_MODEL_PATH, "") ?: ""
    }

    /**
     * 设置 VAD 模型文件路径
     */
    fun setVadModelPath(path: String) {
        prefs.edit().putString(KEY_VAD_MODEL_PATH, path).apply()
    }

    /**
     * 是否使用内置 VAD 模型
     */
    fun isVadUseBuiltInModel(): Boolean {
        return if (prefs.contains(KEY_VAD_USE_BUILT_IN_MODEL)) {
            prefs.getBoolean(KEY_VAD_USE_BUILT_IN_MODEL, true)
        } else {
            getVadModelPath().isBlank()
        }
    }

    /**
     * 设置是否使用内置 VAD 模型
     */
    fun setVadUseBuiltInModel(useBuiltIn: Boolean) {
        prefs.edit().putBoolean(KEY_VAD_USE_BUILT_IN_MODEL, useBuiltIn).apply()
    }

    /**
     * 获取 VAD 阈值
     */
    fun getVadThreshold(): Float {
        return normalizeVadThreshold(prefs.getFloat(KEY_VAD_THRESHOLD, 0.3f))
    }

    /**
     * 设置 VAD 阈值
     */
    fun setVadThreshold(threshold: Float) {
        prefs.edit().putFloat(KEY_VAD_THRESHOLD, normalizeVadThreshold(threshold)).apply()
    }

    /**
     * 获取 VAD 最小静音时长
     */
    fun getVadMinSilenceDuration(): Float {
        return normalizeVadValue(
            prefs.getFloat(KEY_VAD_MIN_SILENCE_DURATION, 0.3f),
            step = 0.01f,
            min = 0.01f,
            max = 2.0f
        )
    }

    /**
     * 设置 VAD 最小静音时长
     */
    fun setVadMinSilenceDuration(duration: Float) {
        val normalized = normalizeVadValue(duration, step = 0.01f, min = 0.01f, max = 2.0f)
        prefs.edit().putFloat(KEY_VAD_MIN_SILENCE_DURATION, normalized).apply()
    }

    /**
     * 获取 VAD 最小语音时长
     */
    fun getVadMinSpeechDuration(): Float {
        return normalizeVadValue(
            prefs.getFloat(KEY_VAD_MIN_SPEECH_DURATION, 0.25f),
            step = 0.01f,
            min = 0.01f,
            max = 1.0f
        )
    }

    /**
     * 设置 VAD 最小语音时长
     */
    fun setVadMinSpeechDuration(duration: Float) {
        val normalized = normalizeVadValue(duration, step = 0.01f, min = 0.01f, max = 1.0f)
        prefs.edit().putFloat(KEY_VAD_MIN_SPEECH_DURATION, normalized).apply()
    }

    /**
     * 获取 VAD 最大语音时长
     */
    fun getVadMaxSpeechDuration(): Float {
        return normalizeVadValue(
            prefs.getFloat(KEY_VAD_MAX_SPEECH_DURATION, 10.0f),
            step = 1.0f,
            min = 1.0f,
            max = 60.0f
        )
    }

    /**
     * 设置 VAD 最大语音时长
     */
    fun setVadMaxSpeechDuration(duration: Float) {
        val normalized = normalizeVadValue(duration, step = 1.0f, min = 1.0f, max = 60.0f)
        prefs.edit().putFloat(KEY_VAD_MAX_SPEECH_DURATION, normalized).apply()
    }

    fun isSpeechVadMergeEnabled(): Boolean {
        return prefs.getBoolean(KEY_STT_VAD_MERGE_ENABLED, false)
    }

    fun setSpeechVadMergeEnabled(enabled: Boolean) {
        prefs.edit().putBoolean(KEY_STT_VAD_MERGE_ENABLED, enabled).apply()
    }

    fun getSpeechVadMergeGapMs(): Int {
        return prefs.getInt(KEY_STT_VAD_MERGE_GAP_MS, 200).coerceIn(0, 5000)
    }

    fun setSpeechVadMergeGapMs(gapMs: Int) {
        prefs.edit().putInt(KEY_STT_VAD_MERGE_GAP_MS, gapMs.coerceIn(0, 5000)).apply()
    }

    fun getSpeechSecondaryVadMode(): String {
        return prefs.getString(KEY_STT_SECONDARY_VAD_MODE, SECONDARY_VAD_MODE_NONE)
            ?.takeIf {
                it == SECONDARY_VAD_MODE_NONE ||
                    it == SECONDARY_VAD_MODE_UNCOVERED ||
                    it == SECONDARY_VAD_MODE_WITHIN_SEGMENTS
            }
            ?: SECONDARY_VAD_MODE_NONE
    }

    fun setSpeechSecondaryVadMode(mode: String) {
        val normalized = mode.takeIf {
            it == SECONDARY_VAD_MODE_NONE ||
                it == SECONDARY_VAD_MODE_UNCOVERED ||
                it == SECONDARY_VAD_MODE_WITHIN_SEGMENTS
        } ?: SECONDARY_VAD_MODE_NONE
        prefs.edit().putString(KEY_STT_SECONDARY_VAD_MODE, normalized).apply()
    }

    fun getSpeechSecondaryVadThreshold(): Float {
        return normalizeSecondaryVadThreshold(
            prefs.getFloat(KEY_STT_SECONDARY_VAD_THRESHOLD, 0.2f)
        )
    }

    fun setSpeechSecondaryVadThreshold(threshold: Float) {
        prefs.edit()
            .putFloat(KEY_STT_SECONDARY_VAD_THRESHOLD, normalizeSecondaryVadThreshold(threshold))
            .apply()
    }

    fun getSpeechSecondaryVadMinSilenceDuration(): Float {
        return prefs.getFloat(KEY_STT_SECONDARY_VAD_MIN_SILENCE_DURATION, 0.1f)
            .coerceIn(0.01f, 2.0f)
    }

    fun setSpeechSecondaryVadMinSilenceDuration(duration: Float) {
        prefs.edit()
            .putFloat(KEY_STT_SECONDARY_VAD_MIN_SILENCE_DURATION, duration.coerceIn(0.01f, 2.0f))
            .apply()
    }

    fun getSpeechSecondaryVadMinSpeechDuration(): Float {
        return prefs.getFloat(KEY_STT_SECONDARY_VAD_MIN_SPEECH_DURATION, 0.1f)
            .coerceIn(0.01f, 1.0f)
    }

    fun setSpeechSecondaryVadMinSpeechDuration(duration: Float) {
        prefs.edit()
            .putFloat(KEY_STT_SECONDARY_VAD_MIN_SPEECH_DURATION, duration.coerceIn(0.01f, 1.0f))
            .apply()
    }

    fun getSpeechSecondaryVadMaxSpeechDuration(): Float {
        return prefs.getFloat(KEY_STT_SECONDARY_VAD_MAX_SPEECH_DURATION, 5.0f)
            .coerceIn(1.0f, 60.0f)
    }

    fun setSpeechSecondaryVadMaxSpeechDuration(duration: Float) {
        prefs.edit()
            .putFloat(KEY_STT_SECONDARY_VAD_MAX_SPEECH_DURATION, duration.coerceIn(1.0f, 60.0f))
            .apply()
    }

    fun isSpeechSecondaryVadMergeEnabled(): Boolean {
        return prefs.getBoolean(KEY_STT_SECONDARY_VAD_MERGE_ENABLED, false)
    }

    fun setSpeechSecondaryVadMergeEnabled(enabled: Boolean) {
        prefs.edit().putBoolean(KEY_STT_SECONDARY_VAD_MERGE_ENABLED, enabled).apply()
    }

    fun getSpeechSecondaryVadMergeGapMs(): Int {
        return prefs.getInt(KEY_STT_SECONDARY_VAD_MERGE_GAP_MS, 200).coerceIn(0, 5000)
    }

    fun setSpeechSecondaryVadMergeGapMs(gapMs: Int) {
        prefs.edit().putInt(KEY_STT_SECONDARY_VAD_MERGE_GAP_MS, gapMs.coerceIn(0, 5000)).apply()
    }

    private fun normalizeVadThreshold(threshold: Float): Float {
        return normalizeVadValue(threshold, step = 0.01f, min = 0.01f, max = 0.9f)
    }

    private fun normalizeSecondaryVadThreshold(threshold: Float): Float {
        val clamped = threshold.coerceIn(0.01f, 0.9f)
        return Math.round(clamped * 100f) / 100f
    }

    private fun normalizeVadValue(value: Float, step: Float, min: Float, max: Float): Float {
        val clamped = value.coerceIn(min, max)
        return (Math.round((clamped - min) / step) * step + min).coerceIn(min, max)
    }

    fun registerFields(fields: SettingsSnapshotFields) = with(fields) {
        field(KEY_VAD_USE_BUILT_IN_MODEL, ::isVadUseBuiltInModel)
        field(KEY_VAD_THRESHOLD, ::getVadThreshold) { it in 0.01f..0.9f }
        field(KEY_VAD_MIN_SILENCE_DURATION, ::getVadMinSilenceDuration) { it in 0.01f..2f }
        field(KEY_VAD_MIN_SPEECH_DURATION, ::getVadMinSpeechDuration) { it in 0.01f..1f }
        field(KEY_VAD_MAX_SPEECH_DURATION, ::getVadMaxSpeechDuration) { it in 1f..60f }
        field(KEY_STT_VAD_MERGE_ENABLED, ::isSpeechVadMergeEnabled)
        field(KEY_STT_VAD_MERGE_GAP_MS, ::getSpeechVadMergeGapMs) { it in 0..5000 }
        field(KEY_STT_SECONDARY_VAD_MODE, ::getSpeechSecondaryVadMode) {
            it in setOf(SECONDARY_VAD_MODE_NONE, SECONDARY_VAD_MODE_UNCOVERED, SECONDARY_VAD_MODE_WITHIN_SEGMENTS)
        }
        field(KEY_STT_SECONDARY_VAD_THRESHOLD, ::getSpeechSecondaryVadThreshold) { it in 0.01f..0.9f }
        field(KEY_STT_SECONDARY_VAD_MIN_SILENCE_DURATION, ::getSpeechSecondaryVadMinSilenceDuration) { it in 0.01f..2f }
        field(KEY_STT_SECONDARY_VAD_MIN_SPEECH_DURATION, ::getSpeechSecondaryVadMinSpeechDuration) { it in 0.01f..1f }
        field(KEY_STT_SECONDARY_VAD_MAX_SPEECH_DURATION, ::getSpeechSecondaryVadMaxSpeechDuration) { it in 1f..60f }
        field(KEY_STT_SECONDARY_VAD_MERGE_ENABLED, ::isSpeechSecondaryVadMergeEnabled)
        field(KEY_STT_SECONDARY_VAD_MERGE_GAP_MS, ::getSpeechSecondaryVadMergeGapMs) { it in 0..5000 }
    }
}
