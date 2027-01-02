package com.subtitleedit.util

import android.content.Context
import android.net.Uri
import com.subtitleedit.util.asr.AsrBundle
import com.subtitleedit.util.asr.AsrReleases
import com.subtitleedit.util.asr.LocalAsrFiles
import java.io.File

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
    PARAKEET_CTC(SettingsManager.ASR_MODEL_PARAKEET_CTC_JA, ModelDownloader.PARAKEET_CTC_JA_MODEL.displayName);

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
                    getQwen3AsrConvFrontendPath(size), getSelectedQwen3AsrTokenizerPath(size)
                )
            }
            HAAS -> AsrModelPaths(getHaasEncoderPath(), getHaasDecoderPath(), getHaasJoinerPath(), getHaasTokensPath())
            PARAKEET_TDT -> AsrModelPaths(
                getParakeetTdtEncoderPath(), getParakeetTdtDecoderPath(), getParakeetTdtJoinerPath(), getParakeetTdtTokensPath()
            )
            PARAKEET_CTC -> AsrModelPaths(
                getParakeetCtcModelPath(), getParakeetCtcDecoderPath(), getParakeetCtcJoinerPath(), getParakeetCtcTokensPath()
            )
        }
    }

    internal val cpuBundle: AsrBundle
        get() = when (this) {
            SENSEVOICE -> AsrReleases.sv
            PARAKEET_CTC -> AsrReleases.ja
            PARAKEET_TDT -> AsrReleases.v3
            HAAS -> AsrReleases.haas
            QWEN_SMALL -> AsrReleases.q06
            QWEN_LARGE -> AsrReleases.q17
            else -> error("此模型不使用独立 ONNX 文件")
        }

    internal fun isImported(
        context: Context,
        paths: AsrModelPaths,
        senseVoiceSeconds: Int? = null,
    ): Boolean {
        if (paths.encoder.isBlank()) return false
        return when (this) {
            FUNASR, FUNASR_NPU -> {
                val directory = PickedUriAccess.file(Uri.parse(paths.encoder)) ?: return false
                if (!FunAsrLocalGraphs.usable(directory)) return false
                if (this == FUNASR) return true
                val binary = SettingsManager.getInstance(context).getFunAsrNpuPath()
                binary.isNotBlank() && PickedUriAccess.file(Uri.parse(binary))?.let {
                    FunAsrNpu.fromFile(context, it)
                } != null
            }
            SENSEVOICE_NPU -> {
                val seconds = senseVoiceSeconds ?: SettingsManager.getInstance(context).getSenseVoiceNpuDurationSeconds()
                val model = PickedUriAccess.file(Uri.parse(paths.encoder)) ?: return false
                val tokens = PickedUriAccess.file(Uri.parse(paths.tokens)) ?: return false
                val pair = InternalModelExport.completeSenseVoiceFiles(model.parentFile ?: return false)
                pair == (model to tokens) && SenseVoiceNpuModelImporter.matchesDevice(model, seconds)
            }
            else -> runCatching { paths.resolve(this) }.isSuccess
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
) {
    private fun file(path: String) = path.takeIf(String::isNotBlank)?.let { PickedUriAccess.file(Uri.parse(it)) }

    fun localFiles() = LocalAsrFiles(file(encoder), file(decoder), file(joiner), file(tokens))

    fun resolve(choice: AsrModelChoice): LocalAsrFiles {
        val files = localFiles()
        if (choice == AsrModelChoice.PARAKEET_CTC) {
            require((decoder.isBlank() || files.decoder != null) && (joiner.isBlank() || files.joiner != null)) {
                "无法读取日语模型配套的 Decoder 或 Joiner"
            }
        }
        val root = directoryFor(choice.cpuBundle)
        if (root != null) {
            // Previously installed Japanese bundles only stored the encoder and vocabulary.
            return if (choice == AsrModelChoice.PARAKEET_CTC) {
                files.copy(decoder = File(root, "decoder.int8.onnx"), joiner = File(root, "joiner.int8.onnx"))
            } else files
        }
        return files.requireComplete(choice)
    }

    fun directoryFor(bundle: AsrBundle): File? {
        val model = PickedUriAccess.file(Uri.parse(encoder)) ?: return null
        val root = model.parentFile ?: return null
        if (root.name != bundle.name) return null
        fun matches(path: String, name: String) = PickedUriAccess.file(Uri.parse(path)) == File(root, name)
        val qwen = bundle == AsrReleases.q06 || bundle == AsrReleases.q17
        if (model.name != (if (bundle == AsrReleases.sv) "model.int8.onnx" else "encoder.int8.onnx") ||
            !matches(tokens, if (qwen) "tokenizer" else "tokens.txt")) return null
        if (bundle != AsrReleases.sv && (bundle != AsrReleases.ja || decoder.isNotBlank() || joiner.isNotBlank()) &&
            (!matches(decoder, "decoder.int8.onnx") || !matches(joiner, if (qwen) "conv_frontend.onnx" else "joiner.int8.onnx"))
        ) return null
        return root.takeIf(bundle::complete)
    }
}
