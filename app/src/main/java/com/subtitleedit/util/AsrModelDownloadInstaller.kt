package com.subtitleedit.util

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import com.subtitleedit.repository.ModelRepository
import com.subtitleedit.util.asr.SenseVoiceLocalSource
import java.io.InputStream
import com.subtitleedit.usecase.DownloadedAsrModel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

/** Registers downloaded files on the worker without changing the recognition selection. */
internal class AsrModelDownloadInstaller(
    private val context: Context,
    private val repository: ModelRepository
) {
    private val settings get() = SettingsManager.getInstance(context)
    private val npuImporter get() = SenseVoiceNpuModelImporter(context)

    suspend fun prepareFunAsrNpu(onProgress: (ModelDownloader.Progress) -> Unit) =
        FunAsrNpuImporter(context).install(onProgress)

    /** ZIPs are optional. They share the verified installer used for one-click downloads. */
    suspend fun importArchive(
        choice: AsrModelChoice,
        input: () -> InputStream,
        onProgress: (ModelDownloader.Progress) -> Unit,
    ) {
        suspend fun extract(name: String) = ModelDownloader.installAsr(name, onProgress, input)
        val downloaded = when (choice) {
            AsrModelChoice.SENSEVOICE, AsrModelChoice.SENSEVOICE_NPU -> {
                val option = if (!choice.npu) ModelDownloader.SENSEVOICE_CPU_MODEL else {
                    val seconds = SenseVoiceLocalSource.archiveDuration(input())
                    ModelDownloader.SENSEVOICE_NPU_MODELS.single { it.durationSeconds == seconds }
                }
                val source = ModelDownloader.senseFiles(extract(option.directoryName), option)
                if (choice.npu) compileSenseVoice(option, source, onProgress)
                else DownloadedAsrModel.SenseVoice(option, source)
            }
            AsrModelChoice.HAAS, AsrModelChoice.PARAKEET_CTC, AsrModelChoice.PARAKEET_TDT -> {
                val option = (ModelDownloader.PARAKEET_MODELS + ModelDownloader.HAAS_MODEL)
                    .single { it.modelType == choice.type }
                DownloadedAsrModel.Parakeet(option, ModelDownloader.nemoFiles(extract(option.directoryName)))
            }
            AsrModelChoice.QWEN_SMALL, AsrModelChoice.QWEN_LARGE -> {
                val option = ModelDownloader.QWEN3_ASR_MODELS.single { it.id == choice.variant }
                DownloadedAsrModel.Qwen3Asr(option, ModelDownloader.qwenFiles(extract(option.directoryName)))
            }
            else -> error("请选择完整的 Fun-ASR-Nano 模型目录")
        }
        currentCoroutineContext().ensureActive()
        selectModel(downloaded)
    }

    suspend fun prepareSenseVoice(
        option: ModelDownloader.SenseVoiceModelOption,
        onProgress: (ModelDownloader.Progress) -> Unit
    ): DownloadedAsrModel.SenseVoice {
        if (option.architecture != ModelDownloader.SenseVoiceArchitecture.QNN) {
            return DownloadedAsrModel.SenseVoice(option, repository.downloadSenseVoice(option, onProgress))
        }
        check("arm64-v8a" in Build.SUPPORTED_ABIS) { "SenseVoice NPU 仅支持 arm64-v8a 骁龙设备" }
        check(QnnRuntimeAvailability.isAvailable(context)) { "当前安装包不包含 QNN 运行库，请安装 arm64 QNN 版" }
        val duration = requireNotNull(option.durationSeconds) { "SenseVoice NPU 模型缺少时长信息" }
        val importer = npuImporter
        onProgress(ModelDownloader.Progress("正在检查已生成的 SenseVoice NPU BIN 模型"))
        val installed = importer.findInstalledModel(duration)?.takeIf { importer.verified(it) }
            ?: importer.findExportedModel(repository.modelsDirectory(), duration)?.takeIf { importer.verified(it) }
        if (installed != null) {
            return DownloadedAsrModel.SenseVoice(
                option, ModelDownloader.SenseVoiceFiles(installed.contextBinary, installed.tokens)
            )
        }
        val files = repository.downloadSenseVoice(option, onProgress)
        return compileSenseVoice(option, files, onProgress)
    }

    private suspend fun compileSenseVoice(
        option: ModelDownloader.SenseVoiceModelOption,
        files: ModelDownloader.SenseVoiceFiles,
        onProgress: (ModelDownloader.Progress) -> Unit,
    ): DownloadedAsrModel.SenseVoice {
        val duration = requireNotNull(option.durationSeconds)
        val importer = npuImporter
        val coroutineContext = currentCoroutineContext()
        coroutineContext.ensureActive()
        val imported = importer.importFromFiles(files.model, files.tokens, duration) { message ->
            coroutineContext.ensureActive()
            onProgress(ModelDownloader.Progress(message))
        }
        coroutineContext.ensureActive()
        return DownloadedAsrModel.SenseVoice(
            option,
            ModelDownloader.SenseVoiceFiles(imported.contextBinary, imported.tokens)
        )
    }

    fun selectModel(downloaded: DownloadedAsrModel) {
        when (downloaded) {
            is DownloadedAsrModel.SenseVoice -> selectSenseVoice(downloaded)
            is DownloadedAsrModel.Parakeet -> {
                val files = downloaded.files
                when (downloaded.option.modelType) {
                    SettingsManager.ASR_MODEL_HAAS -> {
                        settings.setHaasEncoderPath(Uri.fromFile(requireNotNull(files.encoder)).toString())
                        settings.setHaasDecoderPath(Uri.fromFile(requireNotNull(files.decoder)).toString())
                        settings.setHaasJoinerPath(Uri.fromFile(requireNotNull(files.joiner)).toString())
                        settings.setHaasTokensPath(Uri.fromFile(files.tokens).toString())
                    }
                    SettingsManager.ASR_MODEL_PARAKEET_TDT -> {
                        settings.setParakeetTdtEncoderPath(Uri.fromFile(requireNotNull(files.encoder)).toString())
                        settings.setParakeetTdtDecoderPath(Uri.fromFile(requireNotNull(files.decoder)).toString())
                        settings.setParakeetTdtJoinerPath(Uri.fromFile(requireNotNull(files.joiner)).toString())
                        settings.setParakeetTdtTokensPath(Uri.fromFile(files.tokens).toString())
                    }
                    SettingsManager.ASR_MODEL_PARAKEET_CTC_JA -> {
                        settings.setParakeetCtcModelPath(Uri.fromFile(requireNotNull(files.model)).toString())
                        settings.setParakeetCtcHeads(
                            files.decoder?.let { Uri.fromFile(it).toString() }.orEmpty(),
                            files.joiner?.let { Uri.fromFile(it).toString() }.orEmpty(),
                        )
                        settings.setParakeetCtcTokensPath(Uri.fromFile(files.tokens).toString())
                    }
                    else -> error("不支持的模型：${downloaded.option.modelType}")
                }
            }
            is DownloadedAsrModel.Qwen3Asr -> {
                val variant = downloaded.option.id
                settings.setQwen3AsrConvFrontendPath(Uri.fromFile(downloaded.files.convFrontend).toString(), variant)
                settings.setQwen3AsrEncoderPath(Uri.fromFile(downloaded.files.encoder).toString(), variant)
                settings.setQwen3AsrDecoderPath(Uri.fromFile(downloaded.files.decoder).toString(), variant)
                settings.setQwen3AsrTokenizerPath(Uri.fromFile(downloaded.files.tokenizer).toString(), variant)
            }
            is DownloadedAsrModel.FunAsrNano -> {
                downloaded.npu?.let { settings.setFunAsrNpuPath(Uri.fromFile(it).toString()) }
                settings.setFunAsrNanoModelPath(Uri.fromFile(downloaded.directory).toString())
            }
        }
    }

    private fun selectSenseVoice(downloaded: DownloadedAsrModel.SenseVoice) {
        val files = downloaded.files
        if (downloaded.option.architecture == ModelDownloader.SenseVoiceArchitecture.QNN) {
            val previousModel = settings.getSenseVoiceModelPath(SettingsManager.SENSEVOICE_PROVIDER_NPU)
            val previousTokens = settings.getSenseVoiceTokensPath(SettingsManager.SENSEVOICE_PROVIDER_NPU)
            settings.saveSenseVoiceNpuSelection(SenseVoiceNpuModelImporter.InstalledModel(
                requireNotNull(downloaded.option.durationSeconds), files.model, files.tokens
            ))
            releasePersistedReadPermission(previousModel)
            releasePersistedReadPermission(previousTokens)
        } else {
            settings.saveLocalAsrFiles(AsrModelChoice.SENSEVOICE, AsrModelPaths(
                Uri.fromFile(files.model).toString(), tokens = Uri.fromFile(files.tokens).toString()
            ))
        }
    }

    private fun releasePersistedReadPermission(path: String) {
        if (path.isBlank()) return
        val uri = Uri.parse(path)
        if (uri.scheme != "content") return
        runCatching {
            context.contentResolver.releasePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
    }
}
