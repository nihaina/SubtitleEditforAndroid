package com.subtitleedit.util.settings

import android.content.Context
import android.content.SharedPreferences
import android.net.Uri
import com.subtitleedit.localllm.GemmaDefaults
import com.subtitleedit.localllm.GemmaNpuModels
import com.subtitleedit.util.SettingsSnapshotFields
import com.subtitleedit.util.UriDisplayName

private const val KEY_LLM_MODEL_PATH = "llm_model_path_litertlm_gemma4"
private const val KEY_LLM_MODEL_LABEL = "llm_model_label_litertlm"
internal const val KEY_LLM_NPU_PATH = "llm_model_path_litertlm_gemma4_npu"
internal const val KEY_LLM_NPU_OPTION = "llm_gemma4_npu_option"
private const val KEY_LLM_NPU_LABEL = "llm_model_label_litertlm_npu"
internal const val KEY_LLM_NPU_ENABLED = "llm_gemma4_npu_enabled"
private const val KEY_LLM_PREFER_GPU = "llm_prefer_gpu"
private const val KEY_LLM_ADAPTIVE_MTP = "llm_adaptive_mtp"
private const val KEY_LLM_AUTO_COMPACT = "llm_auto_context_compact"
private const val KEY_LLM_TOP_K = "llm_top_k"
internal const val KEY_LLM_CONTEXT_SIZE = "llm_context_size"
internal const val KEY_LLM_THINKING_BUDGET = "llm_thinking_budget"
private const val KEY_LLM_TEMPERATURE = "llm_temperature"
private const val KEY_LLM_TOP_P = "llm_top_p"
private const val KEY_LLM_REPETITION_PENALTY = "llm_repetition_penalty"

internal class LocalLlmSettings(
    private val prefs: SharedPreferences,
    private val appContext: Context,
    private val npuAvailable: Boolean = GemmaNpuModels.available,
) {
    // Installing the standard edition over QNN must leave the general model usable.
    fun isLlmNpuEnabled() = npuAvailable && prefs.getBoolean(KEY_LLM_NPU_ENABLED, false)

    fun setLlmNpuEnabled(enabled: Boolean) {
        prefs.edit().putBoolean(KEY_LLM_NPU_ENABLED, enabled).apply()
    }

    private fun pathKey(npu: Boolean) = if (npu) KEY_LLM_NPU_PATH else KEY_LLM_MODEL_PATH
    private fun labelKey(npu: Boolean) = if (npu) KEY_LLM_NPU_LABEL else KEY_LLM_MODEL_LABEL

    fun getLlmModelPath(npu: Boolean = isLlmNpuEnabled()): String = prefs.getString(pathKey(npu), "").orEmpty()

    fun getLlmModelDisplayName(): String {
        val path = getLlmModelPath().takeIf(String::isNotBlank) ?: return ""
        // Provider queries can involve network IO. Selection resolves the display name once on IO.
        val cached = prefs.getString(labelKey(isLlmNpuEnabled()), null)
        if (cached != null && cached.startsWith("$path\n")) return cached.substringAfter('\n')
        return Uri.parse(path).lastPathSegment?.substringAfterLast('/').orEmpty().ifBlank { "Gemma 4" }
    }

    fun setLlmModelPath(path: String, npu: Boolean = isLlmNpuEnabled(), optionId: String? = null) {
        val label = if (path.isBlank()) null else UriDisplayName.of(appContext, Uri.parse(path))
        val editor = prefs.edit().putString(pathKey(npu), path)
            .putString(labelKey(npu), label?.let { "$path\n$it" })
        if (npu) editor.putString(KEY_LLM_NPU_OPTION, optionId)
        editor.apply()
    }

    fun clearLlmModelPath(npu: Boolean = isLlmNpuEnabled()) {
        val editor = prefs.edit().remove(pathKey(npu)).remove(labelKey(npu))
        if (npu) editor.remove(KEY_LLM_NPU_OPTION)
        editor.apply()
    }

    private fun gpuPreference() = prefs.getBoolean(KEY_LLM_PREFER_GPU, GemmaDefaults.PREFER_GPU)
    private fun mtpPreference() = prefs.getBoolean(KEY_LLM_ADAPTIVE_MTP, GemmaDefaults.ADAPTIVE_MTP)

    fun isLlmGpuPreferred(): Boolean = !isLlmNpuEnabled() && gpuPreference()

    fun setLlmGpuPreferred(enabled: Boolean) {
        prefs.edit().putBoolean(KEY_LLM_PREFER_GPU, enabled).apply()
    }

    fun isLlmMtpEnabled(): Boolean = !isLlmNpuEnabled() && mtpPreference()

    fun setLlmMtpEnabled(enabled: Boolean) {
        prefs.edit().putBoolean(KEY_LLM_ADAPTIVE_MTP, enabled).apply()
    }

    fun isLlmAutoCompactEnabled(): Boolean = prefs.getBoolean(KEY_LLM_AUTO_COMPACT, GemmaDefaults.AUTO_COMPACT)

    fun setLlmAutoCompactEnabled(enabled: Boolean) {
        prefs.edit().putBoolean(KEY_LLM_AUTO_COMPACT, enabled).apply()
    }

    fun getLlmMaxContextSize(): Int = if (isLlmNpuEnabled()) {
        GemmaNpuModels.byId(prefs.getString(KEY_LLM_NPU_OPTION, null))?.maxTokens ?: 4096
    } else GemmaDefaults.MAX_CONTEXT

    private fun contextPreference(): Int = prefs.getInt(KEY_LLM_CONTEXT_SIZE, GemmaDefaults.CONTEXT_SIZE)
        .coerceIn(GemmaDefaults.MIN_CONTEXT, GemmaDefaults.MAX_CONTEXT)

    fun getLlmContextSize(): Int = contextPreference().coerceAtMost(getLlmMaxContextSize())

    fun setLlmContextSize(size: Int) {
        prefs.edit().putInt(KEY_LLM_CONTEXT_SIZE, size.coerceIn(GemmaDefaults.MIN_CONTEXT, getLlmMaxContextSize())).apply()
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
        val editor = prefs.edit()
        if (!isLlmNpuEnabled()) editor.remove(KEY_LLM_PREFER_GPU).remove(KEY_LLM_ADAPTIVE_MTP)
        editor
            .remove(KEY_LLM_AUTO_COMPACT)
            .remove(KEY_LLM_CONTEXT_SIZE)
            .remove(KEY_LLM_THINKING_BUDGET)
            .remove(KEY_LLM_TEMPERATURE)
            .remove(KEY_LLM_TOP_K)
            .remove(KEY_LLM_TOP_P)
            .remove(KEY_LLM_REPETITION_PENALTY)
            .apply()
    }

    fun modelPathGroups() = listOf(listOf(KEY_LLM_MODEL_PATH), listOf(KEY_LLM_NPU_PATH))

    fun registerFields(fields: SettingsSnapshotFields) = with(fields) {
        field(KEY_LLM_NPU_ENABLED, ::isLlmNpuEnabled)
        field(KEY_LLM_NPU_OPTION, { prefs.getString(KEY_LLM_NPU_OPTION, null) }) { GemmaNpuModels.byId(it) != null }
        field(KEY_LLM_PREFER_GPU, ::gpuPreference)
        field(KEY_LLM_ADAPTIVE_MTP, ::mtpPreference)
        field(KEY_LLM_AUTO_COMPACT, ::isLlmAutoCompactEnabled)
        field(KEY_LLM_CONTEXT_SIZE, ::contextPreference) { it in GemmaDefaults.MIN_CONTEXT..GemmaDefaults.MAX_CONTEXT }
        field(KEY_LLM_THINKING_BUDGET, {
            val size = contextPreference()
            prefs.getInt(KEY_LLM_THINKING_BUDGET, size / 4).coerceIn(GemmaDefaults.MIN_BUDGET, size)
        }) { it in GemmaDefaults.MIN_BUDGET..GemmaDefaults.MAX_CONTEXT }
        field(KEY_LLM_TOP_K, ::getLlmTopK) { it in GemmaDefaults.MIN_TOP_K..GemmaDefaults.MAX_TOP_K }
        field(KEY_LLM_TEMPERATURE, ::getLlmTemperature) { it in 0f..2f }
        field(KEY_LLM_TOP_P, ::getLlmTopP) { it in 0f..1f }
        field(KEY_LLM_REPETITION_PENALTY, ::getLlmRepetitionPenalty) { it in 1f..2f }
    }
}
