package com.subtitleedit.util.settings

import android.content.Context
import android.content.SharedPreferences
import android.net.Uri
import com.subtitleedit.localllm.GemmaDefaults
import com.subtitleedit.util.SettingsSnapshotFields
import com.subtitleedit.util.UriDisplayName

private const val KEY_LLM_MODEL_PATH = "llm_model_path_litertlm_gemma4"
private const val KEY_LLM_MODEL_LABEL = "llm_model_label_litertlm"
private const val KEY_LLM_PREFER_GPU = "llm_prefer_gpu"
private const val KEY_LLM_ADAPTIVE_MTP = "llm_adaptive_mtp"
private const val KEY_LLM_AUTO_COMPACT = "llm_auto_context_compact"
private const val KEY_LLM_TOP_K = "llm_top_k"
internal const val KEY_LLM_CONTEXT_SIZE = "llm_context_size"
internal const val KEY_LLM_THINKING_BUDGET = "llm_thinking_budget"
private const val KEY_LLM_TEMPERATURE = "llm_temperature"
private const val KEY_LLM_TOP_P = "llm_top_p"
private const val KEY_LLM_REPETITION_PENALTY = "llm_repetition_penalty"

internal class LocalLlmSettings(private val prefs: SharedPreferences, private val appContext: Context) {
    fun getLlmModelPath(): String = prefs.getString(KEY_LLM_MODEL_PATH, "").orEmpty()

    fun getLlmModelDisplayName(): String {
        val path = getLlmModelPath().takeIf(String::isNotBlank) ?: return ""
        // Provider queries can involve network IO. Selection resolves the display name once on IO.
        val cached = prefs.getString(KEY_LLM_MODEL_LABEL, null)
        if (cached != null && cached.startsWith("$path\n")) return cached.substringAfter('\n')
        return Uri.parse(path).lastPathSegment?.substringAfterLast('/').orEmpty().ifBlank { "Gemma 4" }
    }

    fun setLlmModelPath(path: String) {
        val label = if (path.isBlank()) null else UriDisplayName.of(appContext, Uri.parse(path))
        prefs.edit().putString(KEY_LLM_MODEL_PATH, path)
            .putString(KEY_LLM_MODEL_LABEL, label?.let { "$path\n$it" }).apply()
    }

    fun clearLlmModelPath() {
        prefs.edit().remove(KEY_LLM_MODEL_PATH).remove(KEY_LLM_MODEL_LABEL).apply()
    }

    fun isLlmGpuPreferred(): Boolean = prefs.getBoolean(KEY_LLM_PREFER_GPU, GemmaDefaults.PREFER_GPU)

    fun setLlmGpuPreferred(enabled: Boolean) {
        prefs.edit().putBoolean(KEY_LLM_PREFER_GPU, enabled).apply()
    }

    fun isLlmMtpEnabled(): Boolean = prefs.getBoolean(KEY_LLM_ADAPTIVE_MTP, GemmaDefaults.ADAPTIVE_MTP)

    fun setLlmMtpEnabled(enabled: Boolean) {
        prefs.edit().putBoolean(KEY_LLM_ADAPTIVE_MTP, enabled).apply()
    }

    fun isLlmAutoCompactEnabled(): Boolean = prefs.getBoolean(KEY_LLM_AUTO_COMPACT, GemmaDefaults.AUTO_COMPACT)

    fun setLlmAutoCompactEnabled(enabled: Boolean) {
        prefs.edit().putBoolean(KEY_LLM_AUTO_COMPACT, enabled).apply()
    }

    fun getLlmContextSize(): Int = prefs.getInt(KEY_LLM_CONTEXT_SIZE, GemmaDefaults.CONTEXT_SIZE)
        .coerceIn(GemmaDefaults.MIN_CONTEXT, GemmaDefaults.MAX_CONTEXT)

    fun setLlmContextSize(size: Int) {
        prefs.edit().putInt(KEY_LLM_CONTEXT_SIZE, size.coerceIn(GemmaDefaults.MIN_CONTEXT, GemmaDefaults.MAX_CONTEXT)).apply()
    }

    fun getLlmThinkingBudget(): Int {
        val contextSize = getLlmContextSize()
        return prefs.getInt(KEY_LLM_THINKING_BUDGET, contextSize / 4)
            .coerceIn(GemmaDefaults.MIN_BUDGET, contextSize)
    }

    fun setLlmThinkingBudget(tokens: Int) {
        prefs.edit().putInt(
            KEY_LLM_THINKING_BUDGET,
            tokens.coerceIn(GemmaDefaults.MIN_BUDGET, getLlmContextSize())
        ).apply()
    }

    fun getLlmTemperature(): Float = prefs.getFloat(KEY_LLM_TEMPERATURE, GemmaDefaults.TEMPERATURE)
        .coerceIn(0f, 2f)

    fun setLlmTemperature(value: Float) {
        prefs.edit().putFloat(KEY_LLM_TEMPERATURE, value.coerceIn(0f, 2f)).apply()
    }

    fun getLlmTopK(): Int = prefs.getInt(KEY_LLM_TOP_K, GemmaDefaults.TOP_K)
        .coerceIn(GemmaDefaults.MIN_TOP_K, GemmaDefaults.MAX_TOP_K)

    fun setLlmTopK(value: Int) {
        prefs.edit().putInt(KEY_LLM_TOP_K, value.coerceIn(GemmaDefaults.MIN_TOP_K, GemmaDefaults.MAX_TOP_K)).apply()
    }

    fun getLlmTopP(): Float = prefs.getFloat(KEY_LLM_TOP_P, GemmaDefaults.TOP_P)
        .coerceIn(0f, 1f)

    fun setLlmTopP(value: Float) {
        prefs.edit().putFloat(KEY_LLM_TOP_P, value.coerceIn(0f, 1f)).apply()
    }

    fun getLlmRepetitionPenalty(): Float = prefs.getFloat(KEY_LLM_REPETITION_PENALTY, GemmaDefaults.REPETITION_PENALTY)
        .coerceIn(1f, 2f)

    fun setLlmRepetitionPenalty(value: Float) {
        prefs.edit().putFloat(KEY_LLM_REPETITION_PENALTY, value.coerceIn(1f, 2f)).apply()
    }

    fun resetGenerationSettings() {
        prefs.edit()
            .remove(KEY_LLM_PREFER_GPU)
            .remove(KEY_LLM_ADAPTIVE_MTP)
            .remove(KEY_LLM_AUTO_COMPACT)
            .remove(KEY_LLM_CONTEXT_SIZE)
            .remove(KEY_LLM_THINKING_BUDGET)
            .remove(KEY_LLM_TEMPERATURE)
            .remove(KEY_LLM_TOP_K)
            .remove(KEY_LLM_TOP_P)
            .remove(KEY_LLM_REPETITION_PENALTY)
            .apply()
    }

    fun modelPathGroups() = listOf(listOf(KEY_LLM_MODEL_PATH))

    fun registerFields(fields: SettingsSnapshotFields) = with(fields) {
        field(KEY_LLM_PREFER_GPU, ::isLlmGpuPreferred)
        field(KEY_LLM_ADAPTIVE_MTP, ::isLlmMtpEnabled)
        field(KEY_LLM_AUTO_COMPACT, ::isLlmAutoCompactEnabled)
        field(KEY_LLM_CONTEXT_SIZE, ::getLlmContextSize) { it in GemmaDefaults.MIN_CONTEXT..GemmaDefaults.MAX_CONTEXT }
        field(KEY_LLM_THINKING_BUDGET, ::getLlmThinkingBudget) { it in GemmaDefaults.MIN_BUDGET..GemmaDefaults.MAX_CONTEXT }
        field(KEY_LLM_TOP_K, ::getLlmTopK) { it in GemmaDefaults.MIN_TOP_K..GemmaDefaults.MAX_TOP_K }
        field(KEY_LLM_TEMPERATURE, ::getLlmTemperature) { it in 0f..2f }
        field(KEY_LLM_TOP_P, ::getLlmTopP) { it in 0f..1f }
        field(KEY_LLM_REPETITION_PENALTY, ::getLlmRepetitionPenalty) { it in 1f..2f }
    }
}
