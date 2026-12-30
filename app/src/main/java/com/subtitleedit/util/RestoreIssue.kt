package com.subtitleedit.util

import androidx.annotation.StringRes
import com.subtitleedit.R

/** Keep identifiers, not persisted values, URIs or credentials, in user-visible reports. */
enum class RestoreSkipReason(@StringRes val message: Int) {
    UNKNOWN(R.string.restore_reason_unknown),
    BAD_ENTRY(R.string.restore_reason_bad_entry),
    UNSUPPORTED_TYPE(R.string.restore_reason_unsupported_type),
    TYPE(R.string.restore_reason_type),
    VALUE(R.string.restore_reason_value),
    CUSTOM_PROVIDERS(R.string.restore_reason_custom_providers),
    DIRECTORY(R.string.restore_reason_directory),
    MISSING(R.string.restore_reason_missing),
    PERMISSION(R.string.restore_reason_permission),
    FILE(R.string.restore_reason_file),
    URI(R.string.restore_reason_uri),
    NPU(R.string.restore_reason_npu),
    GEMMA_NPU(R.string.restore_reason_gemma_npu),
    COMPONENTS(R.string.restore_reason_components),
    GROUP(R.string.restore_reason_group),
    DEPENDENCY(R.string.restore_reason_dependency),
    FAVORITE(R.string.restore_reason_favorite),
    PROVIDER(R.string.restore_reason_provider),
    EMPTY_KEY(R.string.restore_reason_empty_key)
}

data class RestoreIssue(val item: String, val reason: RestoreSkipReason)

private val plainSettingId = Regex("[A-Za-z0-9_.-]{1,96}")

internal fun restoreItemId(key: String, ordinal: Int): String =
    key.takeIf { plainSettingId.matches(it) } ?: "第 ${ordinal + 1} 项"


/** Friendly names for common visible settings; keep the exact field ID for cross-version lookup. */
internal fun restoreFieldLabel(key: String, ordinal: Int): String {
    val id = restoreItemId(key, ordinal)
    if (id != key) return id
    val name = when (key) {
        "theme_mode" -> "主题模式"
        "default_encoding" -> "默认文本编码"
        "hardware_decoding_enabled" -> "硬件解码"
        "stt_whisper_threads" -> "Whisper 识别线程数"
        "ai_custom_providers" -> "自定义 AI 服务商列表"
        "sensevoice_npu_model_path" -> "SenseVoice NPU 模型"
        "sensevoice_npu_tokens_path" -> "SenseVoice NPU 词表"
        "funasr_nano_npu_enabled" -> "启用 FunASR NPU"
        "funasr_nano_npu_path" -> "FunASR NPU 缓存"
        "funasr_nano_model_path" -> "FunASR 模型目录"
        "haas_encoder_path" -> "HaaS 编码器"
        "haas_decoder_path" -> "HaaS 解码器"
        "qwen3_forced_aligner_path" -> "Qwen3 强制对齐模型"
        "vad_model_path" -> "语音活动检测模型"
        "vad_use_built_in_model" -> "使用内置语音活动检测模型"
        "quick_search" -> "快速搜索"
        else -> when {
            key.startsWith("qwen3_asr_tokenizer_path.") -> "Qwen3 ASR 分词器"
            key.startsWith("output_directory_") -> "输出目录"
            else -> return id
        }
    }
    return "$name · $id"
}
