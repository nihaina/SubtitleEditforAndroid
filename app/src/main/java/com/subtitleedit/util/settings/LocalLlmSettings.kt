package com.subtitleedit.util.settings

import android.content.Context
import android.content.SharedPreferences
import android.net.Uri
import com.subtitleedit.util.SettingsSnapshotFields
import com.subtitleedit.util.UriDisplayName

private const val KEY_LLM_MODEL_PATH = "llm_model_path_litertlm_gemma4"
private const val KEY_LLM_MODEL_LABEL = "llm_model_label_litertlm"
private const val KEY_LLM_PREFER_GPU = "llm_prefer_gpu"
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

    fun isLlmGpuPreferred(): Boolean = prefs.getBoolean(KEY_LLM_PREFER_GPU, true)

    fun setLlmGpuPreferred(enabled: Boolean) {
        prefs.edit().putBoolean(KEY_LLM_PREFER_GPU, enabled).apply()
    }

    fun getLlmContextSize(): Int = prefs.getInt(KEY_LLM_CONTEXT_SIZE, 2048)
        .coerceIn(1024, 32768)

    fun setLlmContextSize(size: Int) {
        prefs.edit().putInt(KEY_LLM_CONTEXT_SIZE, size.coerceIn(1024, 32768)).apply()
    }

    fun getLlmThinkingBudget(): Int {
        val contextSize = getLlmContextSize()
        return prefs.getInt(KEY_LLM_THINKING_BUDGET, contextSize / 4)
            .coerceIn(64, contextSize)
    }

    fun setLlmThinkingBudget(tokens: Int) {
        prefs.edit().putInt(
            KEY_LLM_THINKING_BUDGET,
            tokens.coerceIn(64, getLlmContextSize())
        ).apply()
    }

    fun getLlmTemperature(): Float = prefs.getFloat(KEY_LLM_TEMPERATURE, 0.8f)
        .coerceIn(0f, 2f)

    fun setLlmTemperature(value: Float) {
        prefs.edit().putFloat(KEY_LLM_TEMPERATURE, value.coerceIn(0f, 2f)).apply()
    }

    fun getLlmTopP(): Float = prefs.getFloat(KEY_LLM_TOP_P, 0.95f)
        .coerceIn(0f, 1f)

    fun setLlmTopP(value: Float) {
        prefs.edit().putFloat(KEY_LLM_TOP_P, value.coerceIn(0f, 1f)).apply()
    }

    fun getLlmRepetitionPenalty(): Float = prefs.getFloat(KEY_LLM_REPETITION_PENALTY, 1.0f)
        .coerceIn(1f, 2f)

    fun setLlmRepetitionPenalty(value: Float) {
        prefs.edit().putFloat(KEY_LLM_REPETITION_PENALTY, value.coerceIn(1f, 2f)).apply()
    }

    fun modelPathGroups() = listOf(listOf(KEY_LLM_MODEL_PATH))

    fun registerFields(fields: SettingsSnapshotFields) = with(fields) {
        field(KEY_LLM_PREFER_GPU, ::isLlmGpuPreferred)
        field(KEY_LLM_CONTEXT_SIZE, ::getLlmContextSize) { it in 1024..32768 }
        field(KEY_LLM_THINKING_BUDGET, ::getLlmThinkingBudget) { it in 64..32768 }
        field(KEY_LLM_TEMPERATURE, ::getLlmTemperature) { it in 0f..2f }
        field(KEY_LLM_TOP_P, ::getLlmTopP) { it in 0f..1f }
        field(KEY_LLM_REPETITION_PENALTY, ::getLlmRepetitionPenalty) { it in 1f..2f }
    }
}
