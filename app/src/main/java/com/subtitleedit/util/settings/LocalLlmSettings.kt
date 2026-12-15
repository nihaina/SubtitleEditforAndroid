package com.subtitleedit.util.settings

import android.content.Context
import android.content.SharedPreferences
import android.net.Uri
import com.subtitleedit.util.SettingsManager.Companion.LLM_MODEL_CUSTOM
import com.subtitleedit.util.SettingsManager.Companion.LLM_MODEL_FAMILIES
import com.subtitleedit.util.SettingsManager.Companion.LLM_MODEL_GEMMA4
import com.subtitleedit.util.SettingsManager.Companion.LLM_MODEL_INDEX_TRANSLATE
import com.subtitleedit.util.SettingsSnapshotFields
import com.subtitleedit.util.UriDisplayName

private const val KEY_LLM_MODEL_PATH_INDEX_TRANSLATE = "llm_model_path_index_translate"
private const val KEY_LLM_MODEL_PATH_GEMMA4 = "llm_model_path_gemma4"
private const val KEY_LLM_MODEL_PATH_CUSTOM = "llm_model_path_custom"
private const val KEY_LLM_MODEL_FAMILY = "llm_model_family"
private const val KEY_LLM_REPACK_ENABLED = "llm_repack_enabled"
internal const val KEY_LLM_CONTEXT_SIZE = "llm_context_size"
internal const val KEY_LLM_THINKING_BUDGET = "llm_thinking_budget"
private const val KEY_LLM_TEMPERATURE = "llm_temperature"
private const val KEY_LLM_TOP_P = "llm_top_p"
private const val KEY_LLM_REPETITION_PENALTY = "llm_repetition_penalty"

internal class LocalLlmSettings(private val prefs: SharedPreferences, private val appContext: Context) {
    fun getLlmModelPath(): String = getLlmModelPath(getLlmModelFamily())

    /** Returns the selected path for a specific local LLM family. */
    fun getLlmModelPath(family: String): String {
        val key = llmModelPathKey(family) ?: return ""
        return prefs.getString(key, "") ?: ""
    }

    /** Returns the selected local LLM family. */
    fun getLlmModelFamily(): String {
        val stored = prefs.getString(KEY_LLM_MODEL_FAMILY, null)
            ?.takeIf(LLM_MODEL_FAMILIES::contains)
        if (stored != null) return stored

        return LLM_MODEL_INDEX_TRANSLATE
    }

    fun setLlmModelFamily(family: String) {
        val normalized = family.trim().lowercase()
        require(normalized in LLM_MODEL_FAMILIES) { "不支持的 LLM 模型类型" }
        prefs.edit().putString(KEY_LLM_MODEL_FAMILY, normalized).apply()
    }

    /** Infers a model family from a persisted file/content URI, when the name is recognizable. */
    fun inferLlmModelFamily(path: String): String? {
        val normalized = path.lowercase()
        return when {
            normalized.contains("gemma-4") || normalized.contains("gemma4") -> LLM_MODEL_GEMMA4
            normalized.contains("index-translate") || normalized.contains("index_translate") ->
                LLM_MODEL_INDEX_TRANSLATE
            else -> null
        }
    }

    /** User-visible name of the currently selected local LLM model. */
    fun getLlmModelDisplayName(): String {
        val path = getLlmModelPath().takeIf(String::isNotBlank) ?: return ""
        return UriDisplayName.of(appContext, Uri.parse(path))
    }

    fun setLlmModelPath(path: String) = setLlmModelPath(getLlmModelFamily(), path)

    fun setLlmModelPath(family: String, path: String) {
        val key = llmModelPathKey(family) ?: return
        prefs.edit().putString(key, path).apply()
    }

    fun clearLlmModelPath() = clearLlmModelPath(getLlmModelFamily())

    fun clearLlmModelPath(family: String) {
        llmModelPathKey(family)?.let { key -> prefs.edit().remove(key).apply() }
    }

    private fun llmModelPathKey(family: String): String? = when (family) {
        LLM_MODEL_INDEX_TRANSLATE -> KEY_LLM_MODEL_PATH_INDEX_TRANSLATE
        LLM_MODEL_GEMMA4 -> KEY_LLM_MODEL_PATH_GEMMA4
        LLM_MODEL_CUSTOM -> KEY_LLM_MODEL_PATH_CUSTOM
        else -> null
    }

    fun isLlmRepackEnabled(): Boolean = prefs.getBoolean(KEY_LLM_REPACK_ENABLED, true)

    fun setLlmRepackEnabled(enabled: Boolean) {
        prefs.edit().putBoolean(KEY_LLM_REPACK_ENABLED, enabled).apply()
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

    fun modelPathGroups(): List<List<String>> = buildList {
        LLM_MODEL_FAMILIES.forEach { add(listOfNotNull(llmModelPathKey(it))) }
    }

    fun registerFields(fields: SettingsSnapshotFields) = with(fields) {
        field(KEY_LLM_MODEL_FAMILY, ::getLlmModelFamily) { it in LLM_MODEL_FAMILIES }
        field(KEY_LLM_REPACK_ENABLED, ::isLlmRepackEnabled)
        field(KEY_LLM_CONTEXT_SIZE, ::getLlmContextSize) { it in 1024..32768 }
        field(KEY_LLM_THINKING_BUDGET, ::getLlmThinkingBudget) { it in 64..32768 }
        field(KEY_LLM_TEMPERATURE, ::getLlmTemperature) { it in 0f..2f }
        field(KEY_LLM_TOP_P, ::getLlmTopP) { it in 0f..1f }
        field(KEY_LLM_REPETITION_PENALTY, ::getLlmRepetitionPenalty) { it in 1f..2f }
    }
}
