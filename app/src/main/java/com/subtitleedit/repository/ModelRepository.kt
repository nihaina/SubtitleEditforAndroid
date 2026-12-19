package com.subtitleedit.repository

import com.subtitleedit.util.ModelDownloader
import com.subtitleedit.util.FunAsrNanoModel
import com.subtitleedit.util.FunAsrNpu
import java.io.File

internal interface ModelRepository {
    fun modelsDirectory(): File

    val senseVoiceCpuModel: ModelDownloader.SenseVoiceModelOption
    val senseVoiceNpuModels: List<ModelDownloader.SenseVoiceModelOption>
    val whisperModels: List<ModelDownloader.WhisperModelOption>
    val haasModel: ModelDownloader.ParakeetModelOption
    val parakeetTdtModel: ModelDownloader.ParakeetModelOption
    val parakeetCtcJaModel: ModelDownloader.ParakeetModelOption
    val parakeetModels: List<ModelDownloader.ParakeetModelOption>
    val qwen3AsrModels: List<ModelDownloader.Qwen3AsrModelOption>
    val separationDirectoryName: String

    suspend fun downloadSenseVoice(
        option: ModelDownloader.SenseVoiceModelOption,
        onProgress: (ModelDownloader.Progress) -> Unit
    ): ModelDownloader.SenseVoiceFiles

    suspend fun downloadWhisper(
        option: ModelDownloader.WhisperModelOption,
        onProgress: (ModelDownloader.Progress) -> Unit
    ): ModelDownloader.WhisperFiles

    suspend fun downloadParakeet(
        option: ModelDownloader.ParakeetModelOption,
        onProgress: (ModelDownloader.Progress) -> Unit
    ): ModelDownloader.ParakeetFiles

    suspend fun downloadQwen3Asr(
        option: ModelDownloader.Qwen3AsrModelOption,
        onProgress: (ModelDownloader.Progress) -> Unit
    ): ModelDownloader.Qwen3AsrFiles

    suspend fun downloadFunAsrNano(onProgress: (ModelDownloader.Progress) -> Unit): File =
        FunAsrNanoModel.downloadAndInstall(modelsDirectory(), onProgress)

    suspend fun downloadFunAsrNpu(option: FunAsrNpu, onProgress: (ModelDownloader.Progress) -> Unit): File =
        option.install(modelsDirectory(), onProgress)

    suspend fun downloadDemixGeneralModel(
        onProgress: (ModelDownloader.Progress) -> Unit
    ): File
}
