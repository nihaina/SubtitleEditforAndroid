package com.subtitleedit.di

import android.app.Application
import android.net.Uri
import com.subtitleedit.AutoTranslateQueueController
import com.subtitleedit.localllm.GemmaModelSelection
import com.subtitleedit.localllm.GemmaNpuModels
import com.subtitleedit.AutoTranslateQueueStore
import com.subtitleedit.nativebridge.DefaultNativeMediaEngine
import com.subtitleedit.nativebridge.NativeMediaEngine
import com.subtitleedit.demix.VocalSeparationEngine
import com.subtitleedit.demix.VocalSeparationRunner
import com.subtitleedit.repository.AiTranslationService
import com.subtitleedit.repository.ArchiveRepository
import com.subtitleedit.repository.DefaultAiTranslationService
import com.subtitleedit.repository.DefaultArchiveRepository
import com.subtitleedit.repository.DefaultMediaRepository
import com.subtitleedit.repository.DefaultModelRepository
import com.subtitleedit.repository.DefaultSpeechRecognitionService
import com.subtitleedit.repository.DefaultSubtitleRepository
import com.subtitleedit.repository.MediaRepository
import com.subtitleedit.repository.ModelRepository
import com.subtitleedit.repository.SpeechRecognitionService
import com.subtitleedit.repository.SubtitleRepository
import com.subtitleedit.task.TaskStateStore
import com.subtitleedit.usecase.DownloadGeneralModelUseCase
import com.subtitleedit.usecase.DownloadAsrModelUseCase
import com.subtitleedit.util.AsrModelDownloadInstaller
import com.subtitleedit.util.FunAsrNpuImporter
import com.subtitleedit.util.ModelDownloader
import com.subtitleedit.util.PickedUriAccess
import com.subtitleedit.util.Qwen3ForcedAlignerOnnx
import com.subtitleedit.util.Qwen3ForcedAlignerModelFiles
import com.subtitleedit.util.Qwen3ForcedAlignerReleaseDownloader
import com.subtitleedit.util.SettingsManager
import com.subtitleedit.util.SenseVoiceNpuModelImporter
import com.subtitleedit.work.ModelDownloadWorker
import com.subtitleedit.work.TaskWorkScheduler
import com.subtitleedit.work.canImportModelLocally
import java.io.File

internal class AppDependencies(application: Application) {
    private val appContext = application.applicationContext

    val nativeMediaEngine: NativeMediaEngine by lazy { DefaultNativeMediaEngine(appContext.cacheDir) }

    fun vocalSeparationRunner(
        modelPath: String,
        modelDisplayName: String,
        modelSize: Long?,
        threadCount: Int,
        chunkParallelEnabled: Boolean,
        graphOptimizationEnabled: Boolean,
        cpuArenaEnabled: Boolean,
        log: (String) -> Unit
    ): VocalSeparationRunner = VocalSeparationEngine(
        modelPath = modelPath,
        modelDisplayName = modelDisplayName,
        modelSize = modelSize,
        threadCount = threadCount,
        chunkParallelEnabled = chunkParallelEnabled,
        graphOptimizationEnabled = graphOptimizationEnabled,
        cpuArenaEnabled = cpuArenaEnabled,
        log = log
    )

    val subtitleRepository: SubtitleRepository by lazy { DefaultSubtitleRepository() }
    private fun selectedFunAsrDirectory(): File? {
        val path = SettingsManager.getInstance(appContext).getFunAsrNanoModelPath()
        if (path.isBlank()) return null
        return com.subtitleedit.util.PickedUriAccess.file(android.net.Uri.parse(path))
    }

    val modelRepository: ModelRepository by lazy { DefaultModelRepository() }
    val archiveRepository: ArchiveRepository by lazy { DefaultArchiveRepository() }
    val aiTranslationService: AiTranslationService by lazy { DefaultAiTranslationService() }
    val speechRecognitionService: SpeechRecognitionService by lazy {
        DefaultSpeechRecognitionService()
    }
    val taskStateStore: TaskStateStore by lazy { TaskStateStore() }
    val autoTranslateQueue: AutoTranslateQueueController by lazy {
        val store = AutoTranslateQueueStore(appContext)
        AutoTranslateQueueController(store::load, store::save)
    }
    val downloadAsrModel: DownloadAsrModelUseCase by lazy {
        val installer = AsrModelDownloadInstaller(appContext, modelRepository)
        DownloadAsrModelUseCase(
            modelRepository, installer::prepareSenseVoice,
            selectedFunAsrDirectory = { selectedFunAsrDirectory() },
            prepareFunAsrNpu = installer::prepareFunAsrNpu,
            selectModel = installer::selectModel,
        )
    }
    val downloadGeneralModel: DownloadGeneralModelUseCase by lazy {
        DownloadGeneralModelUseCase(modelRepository) { file ->
            SettingsManager.getInstance(appContext)
                .selectDownloadedDemixModel(Uri.fromFile(file).toString())
        }
    }

    suspend fun downloadLlmModel(
        optionId: String,
        onProgress: (ModelDownloader.Progress) -> Unit
    ): File = ModelDownloader.downloadLlmModel(optionId, onProgress).also { file ->
        // A background download may finish after the user switched providers.
        val npu = GemmaNpuModels.byId(optionId)
        GemmaModelSelection.select(appContext, Uri.fromFile(file), npu = npu != null, optionId = npu?.option?.id)
    }

    suspend fun downloadQwen3ForcedAligner(onProgress: (ModelDownloader.Progress) -> Unit): File {
        val settings = SettingsManager.getInstance(appContext)
        return Qwen3ForcedAlignerReleaseDownloader.downloadAndInstall(
            modelDirectory = File(modelRepository.modelsDirectory(), Qwen3ForcedAlignerModelFiles.DIRECTORY_NAME),
            selectedGraph = configuredForcedAlignerGraph(settings),
            validate = { graph -> Qwen3ForcedAlignerOnnx(graph).use { } },
            publish = { graph -> settings.setQwen3ForcedAlignerPath(Uri.fromFile(graph).toString()) },
            onProgress = onProgress,
        )
    }
    val taskWorkScheduler: TaskWorkScheduler by lazy {
        TaskWorkScheduler(appContext, taskStateStore) { kind, optionId ->
            val selectedGraph = if (kind == ModelDownloadWorker.KIND_QWEN3_FORCED_ALIGNER) {
                configuredForcedAlignerGraph(SettingsManager.getInstance(appContext))
            } else null
            canImportModelLocally(
                modelRepository.modelsDirectory(), kind, optionId, selectedForcedAligner = selectedGraph,
                selectedFunAsr = if (kind == DownloadAsrModelUseCase.KIND_FUNASR_NANO) selectedFunAsrDirectory() else null,
                hasLocalFunAsrNpu = { FunAsrNpuImporter(appContext).canImportLocally() },
            ) { duration ->
                val importer = SenseVoiceNpuModelImporter(appContext, appContext.contentResolver)
                importer.findInstalledModel(duration) != null ||
                    importer.findExportedModel(modelRepository.modelsDirectory(), duration) != null
            }
        }
    }

    private fun configuredForcedAlignerGraph(settings: SettingsManager): File? =
        Qwen3ForcedAlignerModelFiles.configuredGraph(
            PickedUriAccess.file(Uri.parse(settings.getQwen3ForcedAlignerPath())), appContext.filesDir,
        )

    fun mediaRepository(cacheDir: File): MediaRepository = DefaultMediaRepository(
        cacheDir = cacheDir,
        nativeMediaEngine = nativeMediaEngine
    )
}
