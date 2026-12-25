package com.subtitleedit.util

import android.content.Context
import android.net.Uri

/** Each entry corresponds to a separately importable set of recognition files. */
enum class AsrModelChoice(
    val type: String,
    val label: String,
    val npu: Boolean = false,
    val variant: String? = null,
) {
    SENSEVOICE(SettingsManager.ASR_MODEL_SENSEVOICE, "SenseVoice CPU"),
    SENSEVOICE_NPU(SettingsManager.ASR_MODEL_SENSEVOICE, "SenseVoice NPU", npu = true),
    FUNASR(SettingsManager.ASR_MODEL_FUNASR_NANO, "Fun-ASR-Nano CPU"),
    FUNASR_NPU(SettingsManager.ASR_MODEL_FUNASR_NANO, "Fun-ASR-Nano NPU", npu = true),
    QWEN_SMALL(SettingsManager.ASR_MODEL_QWEN3_ASR, "Qwen3-ASR 0.6B", variant = ModelDownloader.QWEN3_ASR_0_6B_MODEL.id),
    QWEN_LARGE(SettingsManager.ASR_MODEL_QWEN3_ASR, "Qwen3-ASR 1.7B", variant = ModelDownloader.QWEN3_ASR_1_7B_MODEL.id),
    HAAS(SettingsManager.ASR_MODEL_HAAS, "Haas-ja"),
    PARAKEET_TDT(SettingsManager.ASR_MODEL_PARAKEET_TDT, ModelDownloader.PARAKEET_TDT_MODEL.displayName),
    PARAKEET_CTC(SettingsManager.ASR_MODEL_PARAKEET_CTC_JA, ModelDownloader.PARAKEET_CTC_JA_MODEL.displayName),
    WHISPER(SettingsManager.ASR_MODEL_WHISPER, "Whisper");

    internal val provider: String
        get() = if (npu) SettingsManager.SENSEVOICE_PROVIDER_NPU else SettingsManager.SENSEVOICE_PROVIDER_CPU

    internal fun select(settings: SettingsManager) {
        when (type) {
            SettingsManager.ASR_MODEL_SENSEVOICE -> settings.setSenseVoiceProvider(provider)
            SettingsManager.ASR_MODEL_FUNASR_NANO -> settings.setFunAsrNpuEnabled(npu)
            SettingsManager.ASR_MODEL_QWEN3_ASR -> settings.setQwen3AsrModelVariant(requireNotNull(variant))
        }
        settings.setAsrModelType(type)
    }

    internal fun paths(settings: SettingsManager): AsrModelPaths = with(settings) {
        when (this@AsrModelChoice) {
            SENSEVOICE, SENSEVOICE_NPU -> AsrModelPaths(
                getSenseVoiceModelPath(provider), tokens = getSenseVoiceTokensPath(provider)
            )
            FUNASR, FUNASR_NPU -> AsrModelPaths(getFunAsrNanoModelPath())
            QWEN_SMALL, QWEN_LARGE -> {
                val size = requireNotNull(variant)
                AsrModelPaths(
                    getQwen3AsrEncoderPath(size), getQwen3AsrDecoderPath(size),
                    getQwen3AsrConvFrontendPath(size), getQwen3AsrTokenizerPath(size)
                )
            }
            HAAS -> AsrModelPaths(getHaasEncoderPath(), getHaasDecoderPath(), getHaasJoinerPath(), getHaasTokensPath())
            PARAKEET_TDT -> AsrModelPaths(
                getParakeetTdtEncoderPath(), getParakeetTdtDecoderPath(), getParakeetTdtJoinerPath(), getParakeetTdtTokensPath()
            )
            PARAKEET_CTC -> AsrModelPaths(getParakeetCtcModelPath(), tokens = getParakeetCtcTokensPath())
            WHISPER -> AsrModelPaths(getWhisperEncoderPath(), getWhisperDecoderPath(), tokens = getWhisperTokensPath())
        }
    }

    internal fun isImported(context: Context, paths: AsrModelPaths): Boolean {
        if (paths.encoder.isBlank()) return false
        return when (this) {
            FUNASR, FUNASR_NPU -> {
                val directory = PickedUriAccess.file(Uri.parse(paths.encoder)) ?: return false
                if (!FunAsrNanoModel.isComplete(directory)) return false
                if (this == FUNASR) return true
                val binary = SettingsManager.getInstance(context).getFunAsrNpuPath()
                binary.isNotBlank() && PickedUriAccess.file(Uri.parse(binary))?.let {
                    FunAsrNpu.fromFile(context, it)
                } != null
            }
            SENSEVOICE, SENSEVOICE_NPU, PARAKEET_CTC -> paths.tokens.isNotBlank()
            WHISPER -> paths.tokens.isNotBlank() && paths.decoder.isNotBlank()
            else -> paths.tokens.isNotBlank() && paths.decoder.isNotBlank() && paths.joiner.isNotBlank()
        }
    }

    companion object {
        internal fun supported(context: Context): List<AsrModelChoice> {
            val npuAvailable = FunAsrNpu.supportedDevice() && QnnRuntimeAvailability.isAvailable(context)
            return entries.filter { !it.npu || npuAvailable }
        }

        internal fun current(settings: SettingsManager, type: String = settings.getAsrModelType()): AsrModelChoice =
            when (type) {
                SettingsManager.ASR_MODEL_SENSEVOICE ->
                    if (settings.getSenseVoiceProvider() == SettingsManager.SENSEVOICE_PROVIDER_NPU) SENSEVOICE_NPU else SENSEVOICE
                SettingsManager.ASR_MODEL_FUNASR_NANO -> if (settings.isFunAsrNpuEnabled()) FUNASR_NPU else FUNASR
                SettingsManager.ASR_MODEL_QWEN3_ASR -> if (settings.getQwen3AsrModelVariant() == QWEN_LARGE.variant) QWEN_LARGE else QWEN_SMALL
                else -> entries.firstOrNull { it.type == type } ?: SENSEVOICE
            }
    }
}

internal data class AsrModelPaths(
    val encoder: String,
    val decoder: String = "",
    val joiner: String = "",
    val tokens: String = "",
)
