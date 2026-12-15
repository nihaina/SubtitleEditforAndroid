package com.subtitleedit.util.settings

import android.content.SharedPreferences
import com.subtitleedit.util.AsrPunctuationOptions
import com.subtitleedit.util.SettingsManager.Companion.ASR_MODEL_FUNASR_NANO
import com.subtitleedit.util.SettingsManager.Companion.ASR_MODEL_HAAS
import com.subtitleedit.util.SettingsManager.Companion.ASR_MODEL_PARAKEET_CTC_JA
import com.subtitleedit.util.SettingsManager.Companion.ASR_MODEL_PARAKEET_TDT
import com.subtitleedit.util.SettingsManager.Companion.ASR_MODEL_QWEN3_ASR
import com.subtitleedit.util.SettingsManager.Companion.ASR_MODEL_SENSEVOICE
import com.subtitleedit.util.SettingsManager.Companion.ASR_MODEL_TYPES
import com.subtitleedit.util.SettingsManager.Companion.ASR_MODEL_WHISPER
import com.subtitleedit.util.SettingsManager.Companion.FIXED_SEGMENT_SECONDS_RANGE
import com.subtitleedit.util.SettingsSnapshotFields
import org.json.JSONArray

private const val KEY_QWEN3_ASR_SENSEVOICE_TIMELINE_ENABLED = "qwen3_asr_sensevoice_timeline_enabled"
private const val KEY_FUNASR_NANO_SENSEVOICE_TIMELINE_ENABLED = "funasr_nano_sensevoice_timeline_enabled"
private const val KEY_STT_FIXED_SEGMENT_SECONDS = "stt_fixed_segment_seconds"
private const val KEY_STT_VAD_DYNAMIC_PADDING_ENABLED = "stt_vad_dynamic_padding_enabled"
private const val KEY_STT_TOKEN_TIMESTAMP_ENABLED =
    "stt_token_timestamp_enabled"
private const val KEY_STT_TOKEN_TIMESTAMP_MERGE_ENABLED =
    "stt_token_timestamp_merge_enabled"
private const val KEY_STT_TOKEN_TIMESTAMP_MERGE_GAP_MS =
    "stt_token_timestamp_merge_gap_ms"
private const val KEY_ASR_TIMELINE_PREFIX = "asr_timeline_"

internal class SpeechTimelineSettings(private val prefs: SharedPreferences) {
    private fun timelineModel(type: String): String? = when (type) {
        ASR_MODEL_SENSEVOICE -> ASR_MODEL_SENSEVOICE
        ASR_MODEL_HAAS -> ASR_MODEL_HAAS
        ASR_MODEL_PARAKEET_TDT, ASR_MODEL_PARAKEET_CTC_JA -> "parakeet"
        ASR_MODEL_QWEN3_ASR -> ASR_MODEL_QWEN3_ASR
        ASR_MODEL_FUNASR_NANO -> ASR_MODEL_FUNASR_NANO
        else -> null
    }

    private fun timelineKey(name: String, type: String): String? =
        timelineModel(type)?.let { "$KEY_ASR_TIMELINE_PREFIX${it}_$name" }

    fun isAsrVadTimestampEnabled(type: String): Boolean {
        val key = timelineKey("vad_enabled", type) ?: return true
        val default = when (type) {
            ASR_MODEL_SENSEVOICE, ASR_MODEL_QWEN3_ASR, ASR_MODEL_FUNASR_NANO -> false
            else -> true
        }
        return prefs.getBoolean(key, default)
    }

    fun setAsrVadTimestampEnabled(type: String, enabled: Boolean) {
        timelineKey("vad_enabled", type)?.let { prefs.edit().putBoolean(it, enabled).apply() }
    }

    fun getSpeechFixedSegmentSeconds(type: String): Int {
        val key = timelineKey("fixed_segment_seconds", type)
        val fallback = when {
            type == ASR_MODEL_HAAS || type == ASR_MODEL_PARAKEET_TDT || type == ASR_MODEL_PARAKEET_CTC_JA -> 5
            type == ASR_MODEL_SENSEVOICE || type == ASR_MODEL_QWEN3_ASR || type == ASR_MODEL_FUNASR_NANO -> 7
            type == ASR_MODEL_WHISPER ->
                prefs.getInt(KEY_STT_FIXED_SEGMENT_SECONDS, 30)
            else -> 30
        }
        return (key?.let { prefs.getInt(it, fallback) } ?: fallback)
            .coerceIn(getSpeechFixedSegmentSecondsRange(type))
    }

    private fun getSpeechFixedSegmentSecondsRange(type: String): IntRange =
        if (type == ASR_MODEL_WHISPER) 5..120 else FIXED_SEGMENT_SECONDS_RANGE

    fun setSpeechFixedSegmentSeconds(seconds: Int, type: String) {
        val key = timelineKey("fixed_segment_seconds", type)
            ?: if (type == ASR_MODEL_WHISPER) KEY_STT_FIXED_SEGMENT_SECONDS else null
        key?.let {
            prefs.edit().putInt(it, seconds.coerceIn(getSpeechFixedSegmentSecondsRange(type))).apply()
        }
    }

    fun isSpeechFixedVadSegmentationEnabled(type: String): Boolean {
        val key = timelineKey("fixed_vad_segmentation", type) ?: return false
        return prefs.getBoolean(key, true)
    }

    fun setSpeechFixedVadSegmentationEnabled(type: String, enabled: Boolean) {
        timelineKey("fixed_vad_segmentation", type)?.let {
            prefs.edit().putBoolean(it, enabled).apply()
        }
    }

    fun isSpeechVadDynamicPaddingEnabled(type: String): Boolean {
        val key = speechVadDynamicPaddingKey(type)
            ?: return prefs.getBoolean(KEY_STT_VAD_DYNAMIC_PADDING_ENABLED, true)
        return prefs.getBoolean(
            key,
            prefs.getBoolean(KEY_STT_VAD_DYNAMIC_PADDING_ENABLED, true)
        )
    }

    fun setSpeechVadDynamicPaddingEnabled(
        enabled: Boolean,
        type: String
    ) {
        val key = speechVadDynamicPaddingKey(type) ?: return
        prefs.edit().putBoolean(key, enabled).apply()
    }

    private fun speechVadDynamicPaddingKey(type: String): String? = when (type) {
        ASR_MODEL_WHISPER -> "${KEY_ASR_TIMELINE_PREFIX}${ASR_MODEL_WHISPER}_dynamic_padding_enabled"
        else -> timelineKey("dynamic_padding_enabled", type)
    }

    fun isSpeechTokenTimestampEnabled(type: String): Boolean {
        if (isAsrVadTimestampEnabled(type)) return false
        if (isSenseVoiceTimelineEnabled(type)) return false
        return tokenTimestampPreference(type)
    }

    // VAD and SenseVoice temporarily mask the underlying choices. Back up the choices themselves.
    private fun tokenTimestampPreference(type: String): Boolean {
        val key = timelineKey("token_enabled", type) ?: return false
        val fallback = when (type) {
            ASR_MODEL_SENSEVOICE -> prefs.getBoolean(KEY_STT_TOKEN_TIMESTAMP_ENABLED, true)
            ASR_MODEL_HAAS, ASR_MODEL_QWEN3_ASR, ASR_MODEL_FUNASR_NANO -> true
            else -> false
        }
        return prefs.getBoolean(key, fallback)
    }

    fun setSpeechTokenTimestampEnabled(enabled: Boolean, type: String) {
        val key = timelineKey("token_enabled", type) ?: return
        val editor = prefs.edit().putBoolean(key, enabled)
        if (enabled) {
            senseVoiceTimelineKey(type)?.let { editor.putBoolean(it, false) }
        }
        editor.apply()
    }

    private fun senseVoiceTimelineKey(type: String): String? = when (type) {
        ASR_MODEL_QWEN3_ASR -> KEY_QWEN3_ASR_SENSEVOICE_TIMELINE_ENABLED
        ASR_MODEL_FUNASR_NANO -> KEY_FUNASR_NANO_SENSEVOICE_TIMELINE_ENABLED
        else -> null
    }

    fun isSenseVoiceTimelineEnabled(type: String): Boolean =
        !isAsrVadTimestampEnabled(type) && senseVoiceTimelinePreference(type)

    private fun senseVoiceTimelinePreference(type: String): Boolean {
        val key = senseVoiceTimelineKey(type) ?: return false
        return prefs.getBoolean(key, type == ASR_MODEL_QWEN3_ASR)
    }

    fun setSenseVoiceTimelineEnabled(type: String, enabled: Boolean) {
        val key = senseVoiceTimelineKey(type) ?: return
        val editor = prefs.edit().putBoolean(key, enabled)
        if (enabled) {
            timelineKey("token_enabled", type)?.let { editor.putBoolean(it, false) }
        }
        editor.apply()
    }

    fun isQwen3AsrSenseVoiceTimelineEnabled(): Boolean = isSenseVoiceTimelineEnabled(ASR_MODEL_QWEN3_ASR)

    fun setQwen3AsrSenseVoiceTimelineEnabled(enabled: Boolean) =
        setSenseVoiceTimelineEnabled(ASR_MODEL_QWEN3_ASR, enabled)

    fun isSpeechTokenTimestampMergeEnabled(type: String): Boolean {
        val key = timelineKey("token_merge_enabled", type) ?: return false
        val fallback = if (type == ASR_MODEL_SENSEVOICE) {
            prefs.getBoolean(KEY_STT_TOKEN_TIMESTAMP_MERGE_ENABLED, true)
        } else true
        return prefs.getBoolean(key, fallback)
    }

    fun setSpeechTokenTimestampMergeEnabled(enabled: Boolean, type: String) {
        timelineKey("token_merge_enabled", type)?.let { prefs.edit().putBoolean(it, enabled).apply() }
    }

    fun getSpeechTokenTimestampMergeGapMs(type: String): Int {
        val key = timelineKey("token_merge_gap_ms", type) ?: return 500
        val fallback = if (type == ASR_MODEL_SENSEVOICE) {
            prefs.getInt(KEY_STT_TOKEN_TIMESTAMP_MERGE_GAP_MS, 500)
        } else 500
        return prefs.getInt(key, fallback).coerceIn(0, 5000)
    }

    fun setSpeechTokenTimestampMergeGapMs(gapMs: Int, type: String) {
        timelineKey("token_merge_gap_ms", type)?.let {
            prefs.edit().putInt(it, gapMs.coerceIn(0, 5000)).apply()
        }
    }

    fun isSpeechTokenTimestampSmartMergeEnabled(type: String): Boolean =
        timelineKey("token_smart_merge_enabled", type)?.let { prefs.getBoolean(it, true) } ?: true

    fun setSpeechTokenTimestampSmartMergeEnabled(enabled: Boolean, type: String) {
        timelineKey("token_smart_merge_enabled", type)?.let { prefs.edit().putBoolean(it, enabled).apply() }
    }

    fun isSpeechTokenTimestampLongSegmentFilterEnabled(type: String): Boolean =
        timelineKey("token_merge_length_filter_enabled", type)?.let { prefs.getBoolean(it, true) } ?: true

    fun setSpeechTokenTimestampLongSegmentFilterEnabled(enabled: Boolean, type: String) {
        timelineKey("token_merge_length_filter_enabled", type)?.let { prefs.edit().putBoolean(it, enabled).apply() }
    }

    fun isSpeechTokenTimestampPunctuationSplitEnabled(type: String): Boolean =
        timelineKey("token_merge_punctuation_split_enabled", type)?.let { prefs.getBoolean(it, true) } ?: true

    fun setSpeechTokenTimestampPunctuationSplitEnabled(enabled: Boolean, type: String) {
        timelineKey("token_merge_punctuation_split_enabled", type)?.let { prefs.edit().putBoolean(it, enabled).apply() }
    }

    fun getSpeechTokenTimestampSplitPunctuation(type: String): List<String> {
        val key = timelineKey("token_merge_split_punctuation", type) ?: return AsrPunctuationOptions.defaults.toList()
        val stored = prefs.getString(key, null) ?: return AsrPunctuationOptions.defaults.toList()
        return runCatching {
            val selected = JSONArray(stored).let { array ->
                buildSet {
                    for (index in 0 until array.length()) add(array.getString(index))
                }
            }
            AsrPunctuationOptions.choices.filter { it in selected }
        }.getOrDefault(AsrPunctuationOptions.defaults.toList())
    }

    fun setSpeechTokenTimestampSplitPunctuation(punctuation: Collection<String>, type: String) {
        val key = timelineKey("token_merge_split_punctuation", type) ?: return
        val selected = punctuation.toSet()
        val stored = JSONArray().apply {
            AsrPunctuationOptions.choices.filter { it in selected }.forEach(::put)
        }
        prefs.edit().putString(key, stored.toString()).apply()
    }

    fun getSpeechTokenTimestampMergeMaxCharacters(type: String): Int =
        timelineKey("token_merge_max_characters", type)?.let { prefs.getInt(it, 25).coerceIn(15, 50) } ?: 25

    fun setSpeechTokenTimestampMergeMaxCharacters(count: Int, type: String) {
        timelineKey("token_merge_max_characters", type)?.let {
            prefs.edit().putInt(it, count.coerceIn(15, 50)).apply()
        }
    }

    fun speechTokenTimestampMergeSummary(type: String): String = buildString {
        if (isSpeechTokenTimestampSmartMergeEnabled(type)) {
            append("智能合并 0–${getSpeechTokenTimestampMergeGapMs(type)}ms，每轮增加 1ms")
            if (isSpeechTokenTimestampLongSegmentFilterEnabled(type)) {
                append("，目标 ${getSpeechTokenTimestampMergeMaxCharacters(type)} 字")
            }
            if (isSpeechTokenTimestampPunctuationSplitEnabled(type)) {
                append("，按标点切分")
            }
        } else {
            append("最大间隔 ${getSpeechTokenTimestampMergeGapMs(type)}ms")
        }
    }

    fun registerFields(fields: SettingsSnapshotFields) = with(fields) {
        ASR_MODEL_TYPES.distinctBy(::timelineModel).forEach { type ->
            val fixedKey = timelineKey("fixed_segment_seconds", type) ?: KEY_STT_FIXED_SEGMENT_SECONDS
            field(fixedKey, { getSpeechFixedSegmentSeconds(type) }) { it in getSpeechFixedSegmentSecondsRange(type) }
            speechVadDynamicPaddingKey(type)?.let { field(it, { isSpeechVadDynamicPaddingEnabled(type) }) }
            senseVoiceTimelineKey(type)?.let { field(it, { senseVoiceTimelinePreference(type) }) }
            val model = timelineModel(type) ?: return@forEach
            val prefix = "$KEY_ASR_TIMELINE_PREFIX${model}_"
            field(prefix + "vad_enabled", { isAsrVadTimestampEnabled(type) })
            field(prefix + "fixed_vad_segmentation", { isSpeechFixedVadSegmentationEnabled(type) })
            field(prefix + "token_enabled", { tokenTimestampPreference(type) })
            field(prefix + "token_merge_enabled", { isSpeechTokenTimestampMergeEnabled(type) })
            field(prefix + "token_merge_gap_ms", { getSpeechTokenTimestampMergeGapMs(type) }) { it in 0..5000 }
            field(prefix + "token_smart_merge_enabled", { isSpeechTokenTimestampSmartMergeEnabled(type) })
            field(prefix + "token_merge_length_filter_enabled", { isSpeechTokenTimestampLongSegmentFilterEnabled(type) })
            field(prefix + "token_merge_max_characters", { getSpeechTokenTimestampMergeMaxCharacters(type) }) { it in 15..50 }
            field(prefix + "token_merge_punctuation_split_enabled", { isSpeechTokenTimestampPunctuationSplitEnabled(type) })
            field(prefix + "token_merge_split_punctuation", { JSONArray(getSpeechTokenTimestampSplitPunctuation(type)).toString() }) {
                runCatching {
                    val marks = JSONArray(it)
                    (0 until marks.length()).all { index -> marks.opt(index) in AsrPunctuationOptions.choices }
                }.getOrDefault(false)
            }
        }
        // Keep older version 1 snapshots that predate per-model timeline keys readable.
        field(KEY_STT_VAD_DYNAMIC_PADDING_ENABLED, { prefs.getBoolean(KEY_STT_VAD_DYNAMIC_PADDING_ENABLED, true) })
        field(KEY_STT_TOKEN_TIMESTAMP_ENABLED, { prefs.getBoolean(KEY_STT_TOKEN_TIMESTAMP_ENABLED, true) })
        field(KEY_STT_TOKEN_TIMESTAMP_MERGE_ENABLED, { prefs.getBoolean(KEY_STT_TOKEN_TIMESTAMP_MERGE_ENABLED, true) })
        field(KEY_STT_TOKEN_TIMESTAMP_MERGE_GAP_MS, { prefs.getInt(KEY_STT_TOKEN_TIMESTAMP_MERGE_GAP_MS, 500) }) { it in 0..5000 }
    }
}
