package com.subtitleedit

import android.app.Application
import android.content.Intent
import com.subtitleedit.util.PickedUriAccess
import android.net.Uri
import android.os.SystemClock
import android.provider.OpenableColumns
import androidx.annotation.StringRes
import androidx.documentfile.provider.DocumentFile
import androidx.lifecycle.viewModelScope
import com.subtitleedit.chat.ChatBackend
import com.subtitleedit.chat.ChatHistoryStore
import com.subtitleedit.feature.ui.AutoTranslateFileUi
import com.subtitleedit.feature.ui.AutoTranslateUiState
import com.subtitleedit.localllm.LocalLlmEngine
import com.subtitleedit.model.SubtitleEntry
import com.subtitleedit.repository.AiTranslationService
import com.subtitleedit.util.AiApiKeys
import com.subtitleedit.util.AiProviderConfig
import com.subtitleedit.util.AiTranslationConversation
import com.subtitleedit.util.AiRequestFailedException
import com.subtitleedit.util.DirectoryDisplayPath
import com.subtitleedit.util.FileUtils
import com.subtitleedit.util.SettingsManager
import com.subtitleedit.util.SourceOutputDirectory
import com.subtitleedit.util.SubtitleOutputWriter
import com.subtitleedit.util.SubtitleParser
import com.subtitleedit.util.SubtitleFormatConverter
import com.subtitleedit.util.SubtitlePunctuationPredictor
import com.subtitleedit.util.SubtitleTextSplitOps
import com.subtitleedit.util.SubtitleTranslationResumePolicy
import com.subtitleedit.util.TxtTranslationSession
import com.subtitleedit.util.TxtPunctuationSession
import com.subtitleedit.util.InvalidTxtAiResponseException
import com.subtitleedit.util.requestTxtAiWithTagRetries
import com.subtitleedit.util.restoreTxtLineLayout
import com.subtitleedit.util.subtitle.SubtitleDocument
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.yield
import java.io.File
import java.util.UUID
import java.util.concurrent.atomic.AtomicReference

internal sealed interface AutoTranslateEvent {
    data object OpenSettings : AutoTranslateEvent
    data object Exit : AutoTranslateEvent
}

/** Owns the multi-file translation queue so work survives Activity recreation. */
internal class AutoTranslateViewModel @JvmOverloads constructor(
    application: Application,
    observeQueue: Boolean = true
) :
    AppViewModel<AutoTranslateUiState, AutoTranslateEvent>(application, AutoTranslateUiState()) {
    companion object {
        private const val OUTPUT_DIRECTORY_KEY = "auto_translate"
        private const val MAX_CONSECUTIVE_ERRORS = 5
        private const val STREAM_UI_UPDATE_INTERVAL_MS = 200L
        private const val QUEUE_UI_UPDATE_INTERVAL_MS = 250L
        private const val STREAM_PREVIEW_MAX_CHARS = 180
    }

    private val settingsManager = SettingsManager.getInstance(application)
    private val aiTranslationService: AiTranslationService get() = dependencies.aiTranslationService
    private val files = mutableListOf<AutoTranslateFile>()
    private val queueController get() = dependencies.autoTranslateQueue
    private val queueCommands = Mutex()
    // Keep picker batches ordered without blocking pause or removal on document queries.
    private val fileImports = Mutex()
    private var queueRunning = false
    private var preparingWork = 0
    private var outputDirectoryUri: Uri? = null
    private var outputDirectoryLabel: String = ""
    private var pendingConfig: TranslationConfig? = null
    private var pendingRemovalKey: String? = null
    private var persistedQueueRefreshJob: Job? = null
    private var lastDisplayedSnapshot: AutoTranslateQueueSnapshot? = null
    private var initialized = false

    private data class TranslationConfig(
        val provider: String, val model: String, val targetLanguage: String,
        val customPrompt: String, val baseUrl: String, val reasoningLevel: AiProviderConfig.ReasoningLevel,
        val thinkingEnabled: Boolean
    )
    private enum class FileStatus { WAITING, RUNNING, PAUSED, COMPLETED, STOPPED }
    private enum class ProcessingStage(@StringRes val displayNameRes: Int, @StringRes val progressLabelRes: Int? = null) {
        READING(R.string.auto_translate_stage_reading),
        PUNCTUATION_PREDICTION(R.string.auto_translate_stage_punctuation, R.string.auto_translate_stage_punctuation_short),
        TRANSLATION(R.string.auto_translate_stage_translation, R.string.auto_translate_stage_translation_short),
        SAVING(R.string.auto_translate_stage_saving)
    }
    private class AutoTranslateFile(
        val uri: Uri,
        val fileName: String,
        val fileSize: Long,
        val sessionId: String = UUID.randomUUID().toString(),
        val assignedKeys: AutoTranslateFileKeys? = null
    ) {
        val keys get() = checkNotNull(assignedKeys)
        var execution: AutoTranslateQueueController.Execution? = null
        var queuedForRun = false
        var localParallelSessionKey: String? = null
        val fileSizeLabel by lazy { FileUtils.formatFileSize(fileSize) }
        var displayedRow: AutoTranslateFileUi? = null
        var status = FileStatus.WAITING
        var processingStage = ProcessingStage.READING
        var totalLines = 0
        var processedLines = 0
        var progressStage: ProcessingStage? = null
        var message = ""
        var document: SubtitleDocument? = null
        var serializedDocument: SubtitleDocument? = null
        var serializedContent: String? = null
        var translationSourceEntries: List<SubtitleEntry>? = null
        var originalText: String? = null
        var textTranslationSession: TxtTranslationSession? = null
        var textPunctuationSession: TxtPunctuationSession? = null
        var punctuationPredictionCompleted = false
        var punctuationSession: SubtitlePunctuationPredictor.Session? = null
        @Volatile var cancellationRequested = false
        @Volatile var pauseRequested = false
        @Volatile var activeConversation: AiTranslationConversation? = null
        var punctuationConversation: AiTranslationConversation? = null
        var punctuationResumeConversationPending = false
        var translationConversation: AiTranslationConversation? = null
        var translationConfig: TranslationConfig? = null
        var translationBatchSize: Int? = null
        var translationResumeHistoryPending = false
        var punctuationEnabledForRun = false
        var translationEnabledForRun = false
        var translationResumeStart: Int? = null
        var textTranslationCompletedTexts = mutableListOf<String>()
        var textPunctuationCompletedTexts = mutableListOf<String>()
        var punctuationCompletedTexts = mutableListOf<String>()
        var punctuationHistoryMessages: List<ChatBackend.ChatMessage> = emptyList()
        var translationHistoryMessages: List<ChatBackend.ChatMessage> = emptyList()
        val translatedTexts = mutableListOf<String>()
        var overwriteOutput = false
        @Volatile var lastLiveProgressAt = 0L
        var lastStreamPublishedAt = 0L
        var lastStreamPreview = ""
    }

    init {
        setState {
            copy(
                saveToSourceDirectory = settingsManager.isSaveToSourceDirectoryEnabled(OUTPUT_DIRECTORY_KEY),
                concurrentFiles = settingsManager.getAiSubtitleConcurrentFiles()
            )
        }
        outputDirectoryLabel = defaultTranslateOutputDirectory().absolutePath
        restoreOutputDirectory()
        if (observeQueue) {
            val snapshot = queueController.snapshot()
            setState {
                copy(
                    punctuationPredictionEnabled = snapshot.punctuationPredictionEnabled,
                    translationEnabled = snapshot.translationEnabled
                )
            }
            applyPersistedQueueSnapshot(snapshot)
            if (queueRunning) startPersistedQueueRefresh()
        }
    }

    val currentOutputDirectoryUri: Uri? get() = outputDirectoryUri
    val isRunning: Boolean get() = queueRunning || preparingWork > 0

    fun initialize(initialUris: List<Uri>) {
        if (initialized) return
        initialized = true
        addFiles(initialUris)
    }

    private fun restoreFile(persisted: AutoTranslateFileSnapshot, keys: AutoTranslateFileKeys): AutoTranslateFile {
        val file = AutoTranslateFile(
            uri = Uri.parse(persisted.uri),
            fileName = persisted.fileName,
            fileSize = persisted.fileSize,
            sessionId = persisted.sessionId,
            assignedKeys = keys
        )
        file.applyProgress(persisted)
        file.document = persisted.documentContent?.let { content ->
            runCatching {
                val format = SubtitleParser.detectFormat(content, file.fileName)
                SubtitleParser.parseDocument(content, file.fileName, format)
            }.getOrNull()
        }
        file.serializedDocument = file.document
        file.serializedContent = persisted.documentContent.takeIf { file.document != null }
        file.translationSourceEntries = file.document?.entries
        file.originalText = persisted.originalText
        file.punctuationPredictionCompleted = persisted.punctuationPredictionCompleted
        file.translatedTexts += persisted.translatedTexts
        file.translationResumeStart = persisted.translationResumeStart
        file.translationBatchSize = persisted.translationBatchSize
        file.translationConfig = persisted.translationConfig?.toRuntimeConfig()
        file.punctuationEnabledForRun = persisted.punctuationEnabled
        file.translationEnabledForRun = persisted.translationEnabled
        file.overwriteOutput = persisted.overwriteOutput
        file.punctuationCompletedTexts += persisted.punctuationCompletedTexts
        file.textPunctuationCompletedTexts += persisted.textPunctuationPredictions
        file.textTranslationCompletedTexts += persisted.textTranslations
        file.punctuationResumeConversationPending = persisted.punctuationResumeHistory
        file.translationResumeHistoryPending = persisted.translationResumeHistory
        return file
    }

    private fun PersistedTranslationConfig.toRuntimeConfig(): TranslationConfig = TranslationConfig(
        provider = provider,
        model = model,
        targetLanguage = targetLanguage,
        customPrompt = customPrompt,
        baseUrl = baseUrl,
        reasoningLevel = runCatching { AiProviderConfig.ReasoningLevel.valueOf(reasoningLevel) }
            .getOrDefault(AiProviderConfig.defaultReasoningLevel(settingsManager.getAiProviderConfig(provider).templateId)),
        thinkingEnabled = thinkingEnabled
    )

    fun addFiles(uris: List<Uri>) {
        if (uris.isEmpty()) return
        viewModelScope.launch {
            try {
                fileImports.withLock {
                    setState { copy(canStartQueue = false) }
                    // Completed rows can still be visible after the worker removed them from disk.
                    val seen = files.mapTo(hashSetOf()) { it.uri }
                    withContext(Dispatchers.IO) {
                        val candidates = uris.mapNotNull { uri ->
                            ensureActive()
                            if (seen.add(uri)) readQueueFile(uri) else null
                        }
                        ensureActive()
                        queueController.addAll(candidates)
                    }
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                toast(error.message ?: string(R.string.auto_translate_processing_failed))
            } finally {
                val latest = queueController.snapshot()
                if (latest === lastDisplayedSnapshot) publish() else applyPersistedQueueSnapshot(latest)
                if (queueRunning) startPersistedQueueRefresh()
            }
        }
    }

    private fun readQueueFile(uri: Uri): AutoTranslateFileSnapshot? {
        val fileName = getFileNameFromUri(uri) ?: string(R.string.unknown_file)
        if (!SubtitleFormatConverter.isSupportedSourceFileName(fileName)) {
            toast(R.string.auto_translate_unsupported_file, fileName)
            return null
        }
        runCatching { PickedUriAccess.retainPermission(app, uri, Intent.FLAG_GRANT_READ_URI_PERMISSION) }
        return AutoTranslateFile(uri, fileName, getFileSizeFromUri(uri)).toSnapshot()
    }

    fun setPunctuationPrediction(enabled: Boolean) {
        queueController.setOptions(punctuationEnabled = enabled)
        setState { copy(punctuationPredictionEnabled = enabled) }
        refreshModelState()
    }

    fun setTranslation(enabled: Boolean) {
        queueController.setOptions(translationEnabled = enabled)
        setState { copy(translationEnabled = enabled) }
        refreshModelState()
    }

    private fun needsLocalModel(): Boolean =
        (currentState.translationEnabled && settingsManager.isLocalAiProvider(settingsManager.getAiTranslationProvider())) ||
            (currentState.punctuationPredictionEnabled && settingsManager.isLocalAiProvider(settingsManager.getAiPunctuationProvider()))

    fun refreshModelState() {
        val missing = settingsManager.getLlmModelPath().isBlank() && needsLocalModel()
        setState { copy(localModelMissing = missing) }
    }

    fun selectOutputDirectory(uri: Uri) {
        runCatching { PickedUriAccess.retainPermission(app, uri, Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION) }
        outputDirectoryUri = uri
        outputDirectoryLabel = DirectoryDisplayPath.fromUri(app, uri)
        settingsManager.setPersistedOutputDirectory(OUTPUT_DIRECTORY_KEY, uri.toString())
        publish()
    }

    fun setSaveToSourceDirectory(enabled: Boolean) {
        settingsManager.setSaveToSourceDirectoryEnabled(OUTPUT_DIRECTORY_KEY, enabled)
        setState { copy(saveToSourceDirectory = enabled) }
    }

    fun setConcurrentFiles(count: Int) {
        settingsManager.setAiSubtitleConcurrentFiles(count)
        setState { copy(concurrentFiles = count) }
    }

    fun openSettings() = sendEvent(AutoTranslateEvent.OpenSettings)

    internal suspend fun runPersistedQueueForWork(legacyTarget: String? = null) = withContext(Dispatchers.IO) {
        val output = outputDirectoryUri ?: Uri.fromFile(getTranslateOutputDirectory())
        val concurrentFiles = settingsManager.getAiSubtitleConcurrentFiles()
        queueController.runPendingFiles(concurrentFiles, legacyTarget) { sessionId ->
            runQueuedFile(sessionId, output, concurrentFiles != 1)
        }
    }

    private suspend fun runQueuedFile(sessionId: String, output: Uri, parallel: Boolean) {
        val activeFile = AtomicReference<AutoTranslateFile?>()
        queueController.runFile(sessionId, requirePrepared = true, onStop = { reason ->
            activeFile.get()?.let { file ->
                file.pauseRequested = reason == AutoTranslateQueueController.StopReason.PAUSED
                file.cancellationRequested = reason == AutoTranslateQueueController.StopReason.REMOVED
                file.activeConversation?.cancel()
            }
        }) { execution ->
            // Reserve in list order before the first suspension. File reads may finish out of order.
            val initial = execution.initial
            AutoTranslateFileKeys(
                initial,
                initial.translationConfig?.provider ?: settingsManager.getAiTranslationProvider(),
                initial.punctuationProvider ?: settingsManager.getAiPunctuationProvider(),
                settingsManager::getAiApiKeys
            ).use { keys ->
                yield()
                val file = restoreFile(initial, keys)
                file.execution = execution
                activeFile.set(file)
                runAssignedFile(file, output, parallel)
            }
        }
    }

    private suspend fun runAssignedFile(file: AutoTranslateFile, output: Uri, parallel: Boolean) {
        val keys = file.keys
        val useLocalModel = (file.punctuationEnabledForRun && settingsManager.isLocalAiProvider(keys.punctuationProvider)) ||
            (file.translationEnabledForRun && settingsManager.isLocalAiProvider(keys.translationProvider))
        if (parallel && useLocalModel) file.localParallelSessionKey = UUID.randomUUID().toString()
        if (file.punctuationResumeConversationPending || file.translationResumeHistoryPending) {
            val store = ChatHistoryStore(app)
            if (file.punctuationResumeConversationPending) {
                file.punctuationHistoryMessages = store.load("punctuation_" + file.sessionId)?.messages.orEmpty()
            }
            if (file.translationResumeHistoryPending) {
                file.translationHistoryMessages = store.load(file.sessionId)?.messages.orEmpty()
            }
        }
        val config = file.translationConfig ?: if (file.translationEnabledForRun) {
            readTranslationConfig(keys.translationProvider, keys.translation)
        } else null
        file.translationConfig = config
        file.translationBatchSize = file.translationBatchSize ?: config?.provider?.let(settingsManager::getAiSubtitlesPerRequest)
        file.status = FileStatus.RUNNING
        persistQueueSnapshot(file)
        try {
            processFile(file, config, output, file.overwriteOutput)
        } finally {
            file.localParallelSessionKey?.let(LocalLlmEngine::releaseSession)
        }
    }

    private fun startPersistedQueueRefresh() {
        if (persistedQueueRefreshJob?.isActive == true) return
        persistedQueueRefreshJob = viewModelScope.launch {
            do {
                applyPersistedQueueSnapshot(queueController.snapshot())
                if (!queueRunning) break
                delay(QUEUE_UI_UPDATE_INTERVAL_MS)
            } while (isActive)
        }
    }

    private fun applyPersistedQueueSnapshot(snapshot: AutoTranslateQueueSnapshot) {
        if (snapshot === lastDisplayedSnapshot) return
        lastDisplayedSnapshot = snapshot
        val persistedFiles = snapshot.files.associateBy { it.sessionId }
        val displayedIds = files.mapTo(mutableSetOf()) { it.sessionId }
        for (file in files) {
            val persisted = persistedFiles[file.sessionId]
            if (persisted != null) {
                file.applyProgress(persisted)
            } else if (file.status != FileStatus.COMPLETED) {
                // Keep completed rows on this page after their durable entries are removed.
                file.status = FileStatus.COMPLETED
                file.processingStage = ProcessingStage.SAVING
                file.processedLines = file.totalLines
                file.message = string(R.string.task_all_done)
                file.displayedRow = null
            }
        }
        for (persisted in snapshot.files) {
            if (persisted.sessionId in displayedIds || persisted.status == FileStatus.COMPLETED.name) continue
            files += AutoTranslateFile(
                Uri.parse(persisted.uri), persisted.fileName, persisted.fileSize, persisted.sessionId
            ).apply { applyProgress(persisted) }
        }
        queueRunning = snapshot.workRunning
        publish()
    }

    private fun AutoTranslateFile.applyProgress(snapshot: AutoTranslateFileSnapshot) {
        if (status.name == snapshot.status && processingStage.name == snapshot.processingStage &&
            progressStage?.name == snapshot.progressStage && totalLines == snapshot.totalLines &&
            processedLines == snapshot.processedLines && message == snapshot.message &&
            queuedForRun == snapshot.queuedForRun) return

        status = FileStatus.entries.firstOrNull { it.name == snapshot.status } ?: FileStatus.WAITING
        processingStage = ProcessingStage.entries.firstOrNull { it.name == snapshot.processingStage } ?: ProcessingStage.READING
        progressStage = ProcessingStage.entries.firstOrNull { it.name == snapshot.progressStage }
        totalLines = snapshot.totalLines
        processedLines = snapshot.processedLines
        message = snapshot.message
        queuedForRun = snapshot.queuedForRun
        displayedRow = null
    }

    fun startQueuedFiles() {
        if (!currentState.canStartQueue) return
        if (files.isEmpty()) return toast(R.string.auto_translate_no_files)
        val runnable = files.filter { it.status == FileStatus.WAITING }
        if (runnable.isEmpty()) return
        if (needsLocalModel()) {
            val modelPath = settingsManager.getLlmModelPath()
            if (modelPath.isBlank()) return toast(R.string.ai_local_model_required)
            val repackEnabled = settingsManager.isLlmRepackEnabled()
            viewModelScope.launch(Dispatchers.IO) {
                val loaded = LocalLlmEngine.isModelLoaded(app, modelPath, repackEnabled)
                withContext(Dispatchers.Main) {
                    if (!loaded) {
                        toast(R.string.ai_local_model_not_loaded)
                    } else {
                        startQueuedFilesValidated()
                    }
                }
            }
            return
        }
        startQueuedFilesValidated()
    }

    private fun startQueuedFilesValidated() {
        if (!currentState.canStartQueue || currentState.showOutputConflict) return
        val runnable = files.filter { it.status == FileStatus.WAITING }
        if (runnable.isEmpty()) return
        val config = if (currentState.translationEnabled) readTranslationConfig() else null
        if (!validateSelectedFeatures(config)) return
        val outputUri = outputDirectoryUri ?: Uri.fromFile(defaultTranslateOutputDirectory())
        val hasConflict = runCatching {
            runnable.any { file ->
                SubtitleOutputWriter.exists(
                    app, outputDirectoryFor(file.uri, outputUri),
                    file.fileName.substringBeforeLast("."), outputExtension(file)
                )
            }
        }.getOrElse { error ->
            toast(R.string.save_to_source_folder_failed, error.message.orEmpty())
            return
        }
        if (hasConflict) {
            pendingConfig = config
            setState { copy(showOutputConflict = true) }
        } else beginQueuedFiles(config, false)
    }

    fun resolveOutputConflict(overwrite: Boolean) {
        if (!currentState.showOutputConflict) return
        val config = pendingConfig
        dismissOutputConflict()
        beginQueuedFiles(config, overwrite)
    }

    fun dismissOutputConflict() {
        pendingConfig = null
        setState { copy(showOutputConflict = false) }
    }

    private fun beginQueuedFiles(config: TranslationConfig?, overwrite: Boolean) {
        val waiting = files.filter { it.status == FileStatus.WAITING }
        if (waiting.isEmpty()) return
        prepareAndEnqueue(waiting.mapTo(mutableSetOf()) { it.sessionId }, runConfiguration(config, overwrite))
    }

    private fun prepareAndEnqueue(sessionIds: Set<String>, configuration: AutoTranslateRunConfiguration) {
        preparingWork++
        publish()
        viewModelScope.launch {
            try {
                queueCommands.withLock {
                    withContext(Dispatchers.IO + NonCancellable) {
                        if (queueController.prepare(sessionIds, configuration)) {
                            try {
                                dependencies.taskWorkScheduler.enqueueAiSubtitleProcessing()
                            } catch (error: Exception) {
                                queueController.clearPending(sessionIds)
                                throw error
                            }
                        }
                    }
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                toast(error.message ?: string(R.string.auto_translate_processing_failed))
            } finally {
                preparingWork--
                applyPersistedQueueSnapshot(queueController.snapshot())
                if (queueRunning) startPersistedQueueRefresh() else publish()
            }
        }
    }

    fun handleFileClick(key: String) {
        val file = files.firstOrNull { it.sessionId == key } ?: return
        when (file.status) {
            FileStatus.RUNNING -> {
                if (file.processingStage == ProcessingStage.SAVING) return
                viewModelScope.launch {
                    queueCommands.withLock { withContext(Dispatchers.IO) { queueController.pause(key) } }
                    applyPersistedQueueSnapshot(queueController.snapshot())
                }
            }
            FileStatus.PAUSED, FileStatus.STOPPED -> {
                if (file.queuedForRun) return
                val config = if (currentState.translationEnabled) readTranslationConfig() else null
                if (file.status != FileStatus.PAUSED && !validateSelectedFeatures(config)) return
                val overwrite = queueController.snapshot().files.firstOrNull { it.sessionId == key }?.overwriteOutput == true
                prepareAndEnqueue(setOf(key), runConfiguration(config, overwrite))
            }
            else -> Unit
        }
    }

    private suspend fun processFile(
        file: AutoTranslateFile,
        initialConfig: TranslationConfig?,
        outputUri: Uri,
        overwriteOutput: Boolean
    ) {
        try {
            var document = file.document ?: loadDocument(file).also { file.document = it }
            val entries = document.entries
            if (file.progressStage == null) file.totalLines = entries.size
            persistQueueSnapshot(file)
            if (file.pauseRequested) throw CancellationException("字幕处理已暂停")
            if (entries.isEmpty()) throw IllegalArgumentException(string(R.string.auto_translate_empty_subtitles))
            if (isFeatureEnabled(file, Feature.PUNCTUATION_PREDICTION) && !file.punctuationPredictionCompleted) {
                document = applyPunctuationPrediction(file, document)
                file.document = document
                file.punctuationPredictionCompleted = true
            }
            if (isFeatureEnabled(file, Feature.TRANSLATION)) {
                val config = initialConfig ?: throw IllegalArgumentException(string(R.string.ai_processing_configuration_required))
                document = translateDocument(file, document, config)
                file.document = document
            }
            if (file.pauseRequested) {
                if (file.translationEnabledForRun && document.format != SubtitleParser.SubtitleFormat.TXT) {
                    pauseTranslation(file, file.translatedTexts.size, emptyList())
                }
                throw CancellationException("字幕处理已暂停")
            }
            updateProcessingStage(file, ProcessingStage.SAVING)
            val outputText = file.textTranslationSession?.translatedText
                ?: file.textPunctuationSession?.predictedText
                ?: SubtitleParser.serialize(document)
            currentCoroutineContext().ensureActive()
            val execution = checkNotNull(file.execution)
            queueController.writeOutputAndComplete(execution) {
                SubtitleOutputWriter.writeText(app, outputDirectoryFor(file.uri, outputUri), file.fileName.substringBeforeLast("."), outputExtension(file), outputText, overwrite = overwriteOutput)
            }
            file.status = FileStatus.COMPLETED
        } catch (error: CancellationException) {
            // Preserve resume state for notification/system cancellation too,
            // before finally releases the active conversations.
            file.pauseRequested = file.execution?.stopReason != AutoTranslateQueueController.StopReason.REMOVED
            if (file.pauseRequested) {
                if (file.processingStage == ProcessingStage.PUNCTUATION_PREDICTION) {
                    file.punctuationResumeConversationPending = file.punctuationConversation != null
                }
                if (file.processingStage == ProcessingStage.TRANSLATION &&
                    file.document?.format != SubtitleParser.SubtitleFormat.TXT &&
                    file.translationResumeStart == null
                ) {
                    checkpointTranslationForResume(file)
                }
                file.status = FileStatus.PAUSED
                file.message = string(R.string.auto_translate_status_paused)
            } else {
                file.status = FileStatus.STOPPED
                file.message = string(R.string.task_cancelled)
            }
            throw error
        } catch (error: Exception) {
            file.status = FileStatus.STOPPED
            file.message = error.message ?: string(R.string.auto_translate_processing_failed)
        } finally {
            if (file.status != FileStatus.PAUSED) {
                file.activeConversation = null
                file.punctuationConversation = null
                file.punctuationResumeConversationPending = false
                file.translationConversation = null
                file.translationResumeStart = null
            }
            if (file.status != FileStatus.COMPLETED) {
                withContext(NonCancellable) { persistQueueSnapshot(file) }
            }
        }
    }

    private enum class Feature { PUNCTUATION_PREDICTION, TRANSLATION }
    private fun isFeatureEnabled(file: AutoTranslateFile, feature: Feature) = when (feature) {
        Feature.PUNCTUATION_PREDICTION -> file.punctuationEnabledForRun
        Feature.TRANSLATION -> file.translationEnabledForRun
    }

    private suspend fun applyPunctuationPrediction(file: AutoTranslateFile, document: SubtitleDocument): SubtitleDocument {
        if (document.format == SubtitleParser.SubtitleFormat.TXT) {
            return predictTxtPunctuation(file, document)
        }
        val provider = file.keys.punctuationProvider
        val preparedEntries = SubtitlePunctuationPredictor.prepareEntries(document.entries)
        val entriesPerBatch = settingsManager.getAiSubtitlesPerRequest(provider)
        val session = file.punctuationSession ?: SubtitlePunctuationPredictor.Session(
            preparedEntries,
            entriesPerBatch = entriesPerBatch,
            completedTexts = file.punctuationCompletedTexts
        ).also { file.punctuationSession = it }
        updateProcessingStage(file, ProcessingStage.PUNCTUATION_PREDICTION, session.processedCount, session.totalCount)
        if (session.totalCount == 0) return document
        val apiKeys = file.keys.punctuation
        val model = settingsManager.getAiPunctuationModel(provider)
        val baseUrl = settingsManager.getAiBaseUrl(provider)
        if (file.punctuationConversation == null && settingsManager.isLocalAiProvider(provider)) {
            if (settingsManager.getLlmModelPath().isBlank()) {
                throw IllegalArgumentException(string(R.string.ai_local_model_required))
            }
        } else if (file.punctuationConversation == null && (apiKeys.values.isEmpty() || model.isBlank() || baseUrl.isBlank())) {
            throw IllegalArgumentException(string(R.string.ai_processing_configuration_required))
        }
        val conversation = file.punctuationConversation ?: aiTranslationService.createConversation(app, provider, apiKeys, model, "", settingsManager.getAiPunctuationCustomPrompt(), baseUrl, document.format, settingsManager.getAiPunctuationReasoningLevel(provider), "punctuation_${file.sessionId}", string(R.string.auto_translate_punctuation_history_title, file.fileName), settingsManager.isAiLocalPunctuationThinkingEnabled(), file.punctuationHistoryMessages, file.localParallelSessionKey).also { file.punctuationConversation = it }
        file.activeConversation = conversation
        var preserveConversation = file.punctuationResumeConversationPending
        val punctuated = session.run(
            onProgress = { done, total ->
                file.processedLines = done
                file.totalLines = total
                file.punctuationCompletedTexts = session.completedTextsSnapshot().toMutableList()
                persistQueueSnapshot(file)
            },
            onStreamProgress = { done, total ->
                file.processedLines = done
                file.totalLines = total
                publishLiveProgress(file)
            },
            requestStreamingPredictionWithRetry = { text, isRetry, onStream, shouldStop ->
                currentCoroutineContext().ensureActive()
                if (file.cancellationRequested || file.pauseRequested) {
                    throw CancellationException(string(R.string.auto_translate_punctuation_cancelled))
                }
                resetAiStream(file)
                conversation.predictPunctuation(
                    text = text,
                    clearConversation = settingsManager.isLocalAiProvider(provider) && !isRetry && !preserveConversation,
                    recordInterruptedTurn = { shouldStop() || file.pauseRequested },
                    streamCallback = { content ->
                        publishAiStream(file, content)
                        onStream(content)
                        if (shouldStop() || file.pauseRequested) conversation.cancel()
                    },
                    isPaused = { file.pauseRequested },
                    isCancelled = { file.cancellationRequested || file.pauseRequested || shouldStop() }
                ).getOrElse { throw it }
                    .also {
                        preserveConversation = false
                        file.punctuationResumeConversationPending = false
                        file.message = ""
                        publishLiveProgress(file)
                    }
            },
            requestPredictionWithRetry = { text, isRetry ->
                currentCoroutineContext().ensureActive()
                if (file.cancellationRequested || file.pauseRequested) {
                    throw CancellationException(string(R.string.auto_translate_punctuation_cancelled))
                }
                resetAiStream(file)
                conversation.predictPunctuation(
                    text = text,
                    clearConversation = settingsManager.isLocalAiProvider(provider) && !isRetry && !preserveConversation,
                    isPaused = { file.pauseRequested },
                    isCancelled = { file.cancellationRequested || file.pauseRequested }
                ).getOrElse { throw it }.also {
                    preserveConversation = false
                    file.punctuationResumeConversationPending = false
                }
            }
        )
        file.punctuationCompletedTexts = file.punctuationSession?.completedTextsSnapshot()?.toMutableList() ?: mutableListOf()
        persistQueueSnapshot(file)
        return document.copy(entries = punctuated)
    }

    private suspend fun predictTxtPunctuation(
        file: AutoTranslateFile,
        document: SubtitleDocument
    ): SubtitleDocument {
        val source = file.originalText ?: document.entries.joinToString("\n") { it.text }
        val session = file.textPunctuationSession ?: TxtPunctuationSession(
            source,
            { text, offset -> SubtitleTextSplitOps.wordStartAt(app, text, offset) },
            file.textPunctuationCompletedTexts
        ).also { file.textPunctuationSession = it }
        val provider = file.keys.punctuationProvider
        updateProcessingStage(
            file,
            ProcessingStage.PUNCTUATION_PREDICTION,
            session.completedCount,
            session.totalCount
        )
        if (session.totalCount == 0) return document
        val apiKeys = file.keys.punctuation
        val model = settingsManager.getAiPunctuationModel(provider)
        val baseUrl = settingsManager.getAiBaseUrl(provider)
        if (file.punctuationConversation == null && settingsManager.isLocalAiProvider(provider)) {
            if (settingsManager.getLlmModelPath().isBlank()) {
                throw IllegalArgumentException(string(R.string.ai_local_model_required))
            }
        } else if (file.punctuationConversation == null && (apiKeys.values.isEmpty() || model.isBlank() || baseUrl.isBlank())) {
            throw IllegalArgumentException(string(R.string.ai_processing_configuration_required))
        }
        val conversation = file.punctuationConversation ?: aiTranslationService.createConversation(
            app,
            provider,
            apiKeys,
            model,
            "",
            settingsManager.getAiPunctuationCustomPrompt(),
            baseUrl,
            document.format,
            settingsManager.getAiPunctuationReasoningLevel(provider),
            "punctuation_${file.sessionId}",
            string(R.string.auto_translate_punctuation_history_title, file.fileName),
            settingsManager.isAiLocalPunctuationThinkingEnabled(),
            file.punctuationHistoryMessages,
            file.localParallelSessionKey
        ).also { file.punctuationConversation = it }
        file.activeConversation = conversation
        var preserveConversation = file.punctuationResumeConversationPending
        var consecutiveErrors = 0
        while (session.completedCount < session.totalCount) {
            currentCoroutineContext().ensureActive()
            if (file.cancellationRequested || file.pauseRequested) {
                throw CancellationException(string(R.string.auto_translate_punctuation_cancelled))
            }
            resetAiStream(file)
            try {
                val predicted = requestTxtAiWithTagRetries(
                    request = {
                        conversation.predictPunctuation(
                            text = session.nextText,
                            clearConversation = settingsManager.isLocalAiProvider(provider) && !preserveConversation,
                            streamCallback = { publishAiStream(file, it) },
                            isPaused = { file.pauseRequested },
                            isCancelled = { file.cancellationRequested || file.pauseRequested }
                        ).getOrElse { throw it }
                    },
                    onRetry = { retries, error ->
                        file.message = error.message ?: string(R.string.auto_translate_processing_failed)
                        publishLiveProgress(file)
                        delay((retries * 500L).coerceAtMost(3_000L))
                    }
                )
                currentCoroutineContext().ensureActive()
                session.appendPrediction(predicted)
                preserveConversation = false
                file.punctuationResumeConversationPending = false
                file.processedLines = session.completedCount
                file.message = ""
                consecutiveErrors = 0
                file.textPunctuationCompletedTexts = session.completedPredictionsSnapshot().toMutableList()
                persistQueueSnapshot(file)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                if (file.pauseRequested) throw CancellationException("字幕处理已暂停")
                if (error is InvalidTxtAiResponseException || error is AiRequestFailedException) throw error
                consecutiveErrors++
                if (consecutiveErrors >= MAX_CONSECUTIVE_ERRORS) throw error
                file.message = error.message ?: string(R.string.auto_translate_processing_failed)
                publishLiveProgress(file)
                delay((consecutiveErrors * 500L).coerceAtMost(3_000L))
            }
        }
        file.textPunctuationCompletedTexts = session.completedPredictionsSnapshot().toMutableList()
        persistQueueSnapshot(file)
        return document.copy(entries = listOf(document.entries.first().copy(text = session.predictedText)))
    }

    private suspend fun translateDocument(file: AutoTranslateFile, document: SubtitleDocument, config: TranslationConfig): SubtitleDocument {
        if (document.format == SubtitleParser.SubtitleFormat.TXT) {
            return translateTextDocument(file, document, config)
        }
        val entries = file.translationSourceEntries ?: document.entries.also { file.translationSourceEntries = it }
        val resumeStart = file.translationResumeStart
        val resumingConversation = file.translationConversation != null || file.translationResumeHistoryPending
        var requestStart = resumeStart ?: file.translatedTexts.size
        file.translationResumeStart = null
        updateProcessingStage(file, ProcessingStage.TRANSLATION, requestStart, entries.size)
        val translator = file.translationConversation ?: aiTranslationService.createConversation(
            app,
            config.provider,
            file.keys.translation,
            config.model,
            config.targetLanguage,
            config.customPrompt,
            config.baseUrl,
            document.format,
            config.reasoningLevel,
            file.sessionId,
            string(R.string.auto_translate_translation_history_title, file.fileName, config.targetLanguage),
            config.thinkingEnabled,
            file.translationHistoryMessages,
            file.localParallelSessionKey
        ).also { file.translationConversation = it }
        file.activeConversation = translator
        var consecutiveErrors = 0
        try {
            var preserveConversation = resumingConversation
            while (requestStart < entries.size) {
                currentCoroutineContext().ensureActive()
                if (file.pauseRequested) {
                    pauseTranslation(file, requestStart, emptyList())
                }
                resetAiStream(file)
                val resultStart = requestStart
                val result = translator.translateSubtitles(
                    subtitles = entries.drop(requestStart),
                    startPosition = requestStart + 1,
                    progressCallback = { current, _ ->
                        file.processedLines = requestStart + current
                        publishLiveProgress(file)
                    },
                    completedTranslationsCallback = { completedTranslations ->
                        replaceTranslatedTail(file, resultStart, completedTranslations)
                        file.processedLines = resultStart + completedTranslations.size
                        persistQueueSnapshot(file)
                    },
                    streamCallback = { content -> publishAiStream(file, content) },
                    streamProgressCallback = { current, _ ->
                        file.processedLines = requestStart + current
                        publishLiveProgress(file)
                    },
                    retryOnNoOutput = true,
                    onNoOutputRetry = { retries -> updateNoOutputRetryStatus(file, retries) },
                    preserveConversationOnFirstBatch = preserveConversation,
                    maxSubtitlesPerBatch = file.translationBatchSize,
                    isPaused = { file.pauseRequested },
                    isCancelled = { file.cancellationRequested }
                )
                preserveConversation = false
                file.translationResumeHistoryPending = false
                file.message = ""
                if (result.translations.isNotEmpty()) {
                    replaceTranslatedTail(file, requestStart, result.translations)
                    requestStart = file.translatedTexts.size
                }
                file.processedLines = requestStart
                persistQueueSnapshot(file)
                if (file.pauseRequested) pauseTranslation(file, resultStart, result.translations)
                if (result.isComplete && result.translations.isNotEmpty()) {
                    consecutiveErrors = 0
                    continue
                }
                if (result.error != null) {
                    if (result.error is AiRequestFailedException) throw result.error
                    consecutiveErrors++
                    file.message = result.error.message ?: string(R.string.auto_translate_translation_failed)
                    if (consecutiveErrors >= MAX_CONSECUTIVE_ERRORS) throw result.error
                    publishLiveProgress(file)
                    delay((consecutiveErrors * 500L).coerceAtMost(3_000L))
                } else if (result.translations.isEmpty()) {
                    consecutiveErrors++
                    if (consecutiveErrors >= MAX_CONSECUTIVE_ERRORS) {
                        throw IllegalStateException(string(R.string.auto_translate_no_translation_result))
                    }
                }
            }
        } catch (cancelled: AiTranslationConversation.TranslationCancelledException) {
            pauseTranslation(file, requestStart, cancelled.translations)
        }
        return document.copy(entries = entries.mapIndexed { index, entry -> entry.copy(text = file.translatedTexts[index]) })
    }

    private fun replaceTranslatedTail(file: AutoTranslateFile, start: Int, translations: List<String>) {
        if (start < file.translatedTexts.size) {
            file.translatedTexts.subList(start, file.translatedTexts.size).clear()
        }
        file.translatedTexts += translations
    }

    private fun pauseTranslation(file: AutoTranslateFile, start: Int, translations: List<String>): Nothing {
        replaceTranslatedTail(file, start, translations)
        checkpointTranslationForResume(file)
        throw CancellationException("翻译已暂停")
    }

    private fun checkpointTranslationForResume(file: AutoTranslateFile) {
        val resumeIndex = SubtitleTranslationResumePolicy.resumeIndex(file.translatedTexts.size)
        file.translatedTexts.subList(resumeIndex, file.translatedTexts.size).clear()
        file.translationResumeStart = resumeIndex
        file.processedLines = resumeIndex
    }

    private suspend fun translateTextDocument(file: AutoTranslateFile, document: SubtitleDocument, config: TranslationConfig): SubtitleDocument {
        val session = file.textTranslationSession ?: TxtTranslationSession(
            if (file.punctuationPredictionCompleted) {
                file.textPunctuationSession?.predictedText
                    ?: file.originalText?.let { source ->
                        restoreTxtLineLayout(source, document.entries.associate { it.index to it.text })
                    }
                    ?: document.entries.joinToString("\n") { it.text }
            } else {
                file.originalText ?: document.entries.joinToString("\n") { it.text }
            },
            { text, offset -> SubtitleTextSplitOps.wordStartAt(app, text, offset) },
            file.textTranslationCompletedTexts
        ).also { file.textTranslationSession = it }
        updateProcessingStage(file, ProcessingStage.TRANSLATION, session.completedCount, session.totalCount)
        val resumingTranslationConversation = file.translationConversation != null || file.translationResumeHistoryPending
        val translator = file.translationConversation ?: aiTranslationService.createConversation(
            app,
            config.provider,
            file.keys.translation,
            config.model,
            config.targetLanguage,
            config.customPrompt,
            config.baseUrl,
            document.format,
            config.reasoningLevel,
            file.sessionId,
            string(R.string.auto_translate_translation_history_title, file.fileName, config.targetLanguage),
            config.thinkingEnabled,
            file.translationHistoryMessages,
            file.localParallelSessionKey
        ).also { file.translationConversation = it }
        file.activeConversation = translator
        var consecutiveErrors = 0
        var preserveConversation = resumingTranslationConversation
        while (session.completedCount < session.totalCount) {
            currentCoroutineContext().ensureActive()
            if (file.cancellationRequested || file.pauseRequested) throw CancellationException(string(R.string.task_cancelled))
            resetAiStream(file)
            try {
                val translated = requestTxtAiWithTagRetries(
                    request = {
                        translator.translateText(
                            text = session.nextText,
                            streamCallback = { publishAiStream(file, it) },
                            retryOnNoOutput = true,
                            onNoOutputRetry = { retries -> updateNoOutputRetryStatus(file, retries) },
                            preserveConversation = preserveConversation,
                            isPaused = { file.pauseRequested },
                            isCancelled = { file.cancellationRequested }
                        ).getOrElse { throw it }
                    },
                    onRetry = { retries, error ->
                        file.message = error.message ?: string(R.string.auto_translate_translation_failed)
                        publishLiveProgress(file)
                        delay((retries * 500L).coerceAtMost(3_000L))
                    }
                )
                currentCoroutineContext().ensureActive()
                session.appendTranslation(translated)
                preserveConversation = false
                file.translationResumeHistoryPending = false
                file.processedLines = session.completedCount
                file.message = ""
                consecutiveErrors = 0
                file.textTranslationCompletedTexts = session.completedTranslationsSnapshot().toMutableList()
                persistQueueSnapshot(file)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                if (file.pauseRequested) throw CancellationException("字幕处理已暂停")
                if (error is InvalidTxtAiResponseException || error is AiRequestFailedException) throw error
                consecutiveErrors++
                if (consecutiveErrors >= MAX_CONSECUTIVE_ERRORS) throw error
                file.message = error.message ?: string(R.string.auto_translate_translation_failed)
                publishLiveProgress(file)
                delay((consecutiveErrors * 500L).coerceAtMost(3_000L))
            }
        }
        return document.copy(entries = listOf(document.entries.first().copy(text = session.translatedText)))
    }

    private suspend fun loadDocument(file: AutoTranslateFile): SubtitleDocument {
        val content = FileUtils.readUri(app, file.uri, settingsManager.getConfiguredEncoding())
            .ifEmpty { throw IllegalArgumentException(string(R.string.auto_translate_read_failed)) }
        val format = SubtitleParser.detectFormat(content, file.fileName)
        if (format == SubtitleParser.SubtitleFormat.TXT) file.originalText = content
        return SubtitleParser.parseDocument(content, file.fileName, format)
    }

    private fun validateSelectedFeatures(config: TranslationConfig?): Boolean {
        val punctuation = currentState.punctuationPredictionEnabled; val translation = currentState.translationEnabled
        if (!punctuation && !translation) { toast(R.string.auto_translate_select_feature); return false }
        if (currentState.localModelMissing) {
            toast(R.string.ai_local_model_required)
            return false
        }
        if ((punctuation && !isPunctuationAiConfigured()) || (translation && config == null)) { toast(R.string.ai_processing_configuration_required, duration = android.widget.Toast.LENGTH_LONG); return false }
        return true
    }
    private fun readTranslationConfig(
        provider: String = settingsManager.getAiTranslationProvider(),
        apiKeys: AiApiKeys = settingsManager.getAiApiKeys(provider)
    ): TranslationConfig? {
        val model = settingsManager.getAiModel(provider); val target = settingsManager.getAiTargetLanguage(); val base = settingsManager.getAiBaseUrl(provider)
        if (settingsManager.isLocalAiProvider(provider)) {
            if (settingsManager.getLlmModelPath().isBlank() || target.isBlank()) return null
        } else if (apiKeys.values.isEmpty() || model.isBlank() || target.isBlank() || base.isBlank()) {
            return null
        }
        return TranslationConfig(provider, model, target, settingsManager.getAiCustomPrompt(), base, settingsManager.getAiReasoningLevel(provider), settingsManager.isAiLocalTranslationThinkingEnabled())
    }
    private fun isPunctuationAiConfigured(): Boolean {
        val provider = settingsManager.getAiPunctuationProvider()
        return if (settingsManager.isLocalAiProvider(provider)) {
            settingsManager.getLlmModelPath().isNotBlank()
        } else {
            settingsManager.getAiApiKeys(provider).values.isNotEmpty() && settingsManager.getAiPunctuationModel(provider).isNotBlank() && settingsManager.getAiBaseUrl(provider).isNotBlank()
        }
    }

    private fun publishAiStream(file: AutoTranslateFile, content: String) {
        val now = SystemClock.uptimeMillis()
        if (now - file.lastStreamPublishedAt < STREAM_UI_UPDATE_INTERVAL_MS) return
        val tail = content.takeLast(STREAM_PREVIEW_MAX_CHARS + 1)
        val normalized = tail.replace("\r\n", "\n").replace('\r', '\n').trim()
        if (normalized.isBlank()) return
        val preview = if (content.length > STREAM_PREVIEW_MAX_CHARS) "…${normalized.takeLast(STREAM_PREVIEW_MAX_CHARS)}"
        else normalized
        if (preview == file.lastStreamPreview) return
        file.lastStreamPublishedAt = now
        file.lastStreamPreview = preview
        file.message = "AI 输出：$preview"
        publishLiveProgress(file)
    }

    private fun resetAiStream(file: AutoTranslateFile) {
        file.lastStreamPublishedAt = 0L
        file.lastStreamPreview = ""
        file.message = ""
    }

    private fun updateNoOutputRetryStatus(file: AutoTranslateFile, retries: Int) {
        file.lastStreamPublishedAt = 0L
        file.lastStreamPreview = ""
        file.message = if (retries == 0) string(R.string.ai_api_key_switched)
        else string(R.string.auto_translate_translation_no_output_retry, retries)
        publishLiveProgress(file)
    }

    private fun publishLiveProgress(file: AutoTranslateFile) {
        val execution = file.execution ?: return
        val now = SystemClock.uptimeMillis()
        if (now - file.lastLiveProgressAt < STREAM_UI_UPDATE_INTERVAL_MS) return
        file.lastLiveProgressAt = now
        queueController.liveProgress(execution, file.processedLines, file.totalLines, file.message)
    }

    private fun updateProcessingStage(file: AutoTranslateFile, stage: ProcessingStage, processedLines: Int = 0, totalLines: Int = 0) {
        file.processingStage = stage
        file.message = ""
        if (stage.progressLabelRes != null) {
            file.progressStage = stage
            file.processedLines = processedLines
            file.totalLines = totalLines
        }
        persistQueueSnapshot(file)
    }

    private fun persistQueueSnapshot(file: AutoTranslateFile) {
        queueController.progress(checkNotNull(file.execution), file.toSnapshot())
    }

    private fun AutoTranslateFile.documentContent(): String? {
        if (serializedDocument !== document) {
            serializedContent = document?.let(SubtitleParser::serialize)
            serializedDocument = document
        }
        return serializedContent
    }

    private fun TranslationConfig.toPersisted() = PersistedTranslationConfig(
        provider, model, targetLanguage, customPrompt, baseUrl, reasoningLevel.name, thinkingEnabled
    )

    private fun runConfiguration(config: TranslationConfig?, overwrite: Boolean) = AutoTranslateRunConfiguration(
        translation = config?.toPersisted(),
        batchSize = config?.provider?.let(settingsManager::getAiSubtitlesPerRequest),
        punctuationProvider = settingsManager.getAiPunctuationProvider(),
        punctuationEnabled = currentState.punctuationPredictionEnabled,
        translationEnabled = currentState.translationEnabled,
        overwriteOutput = overwrite
    )

    private fun AutoTranslateFile.toSnapshot() = AutoTranslateFileSnapshot(
        uri = uri.toString(), fileName = fileName, fileSize = fileSize, sessionId = sessionId,
        status = if (status == FileStatus.RUNNING && pauseRequested) FileStatus.PAUSED.name else status.name,
        processingStage = processingStage.name, totalLines = totalLines, processedLines = processedLines,
        progressStage = progressStage?.name,
        documentContent = documentContent(),
        originalText = originalText,
        punctuationPredictionCompleted = punctuationPredictionCompleted,
        translatedTexts = translatedTexts.toList(),
        translationResumeStart = if (status == FileStatus.RUNNING && processingStage == ProcessingStage.TRANSLATION &&
            document?.format != SubtitleParser.SubtitleFormat.TXT) {
            SubtitleTranslationResumePolicy.resumeIndex(translatedTexts.size)
        } else translationResumeStart,
        translationBatchSize = translationBatchSize,
        translationConfig = translationConfig?.toPersisted(),
        apiKeyIndices = assignedKeys?.indices.orEmpty(),
        punctuationProvider = assignedKeys?.punctuationProvider,
        punctuationEnabled = punctuationEnabledForRun,
        translationEnabled = translationEnabledForRun,
        overwriteOutput = overwriteOutput,
        punctuationCompletedTexts = punctuationSession?.completedTextsSnapshot() ?: punctuationCompletedTexts.toList(),
        textPunctuationPredictions = textPunctuationSession?.completedPredictionsSnapshot() ?: textPunctuationCompletedTexts.toList(),
        textTranslations = textTranslationSession?.completedTranslationsSnapshot() ?: textTranslationCompletedTexts.toList(),
        punctuationResumeHistory = punctuationResumeConversationPending || punctuationConversation != null,
        translationResumeHistory = translationResumeHistoryPending || translationConversation != null,
        message = message
    )

    fun requestRemove(key: String) {
        val file = files.firstOrNull { it.sessionId == key } ?: return
        if (file.status == FileStatus.RUNNING || file.status == FileStatus.PAUSED) {
            pendingRemovalKey = key
            setState { copy(removeFileName = file.fileName) }
        } else {
            removeFile(file)
        }
    }
    fun confirmRemove() { val file = files.firstOrNull { it.sessionId == pendingRemovalKey }; pendingRemovalKey = null; setState { copy(removeFileName = null) }; file?.let(::removeFile) }
    fun dismissRemove() { pendingRemovalKey = null; setState { copy(removeFileName = null) } }
    private fun removeFile(file: AutoTranslateFile) {
        viewModelScope.launch {
            queueCommands.withLock { withContext(Dispatchers.IO) { queueController.remove(file.sessionId) } }
            files.remove(file)
            applyPersistedQueueSnapshot(queueController.snapshot())
            publish()
        }
    }

    fun requestBack(): Boolean {
        if (!isRunning) return true
        setState { copy(showExitConfirmation = true) }
        return false
    }
    fun dismissExit() = setState { copy(showExitConfirmation = false) }
    fun stopAndExit() {
        setState { copy(showExitConfirmation = false) }
        viewModelScope.launch {
            queueCommands.withLock {
                withContext(Dispatchers.IO) {
                    queueController.pauseAll()
                    dependencies.taskWorkScheduler.cancelAiSubtitleProcessing()
                }
            }
            sendEvent(AutoTranslateEvent.Exit)
        }
    }

    private fun restoreOutputDirectory() {
        val uri = settingsManager.getPersistedOutputDirectory(OUTPUT_DIRECTORY_KEY)?.let(Uri::parse) ?: return
        outputDirectoryUri = uri; outputDirectoryLabel = DirectoryDisplayPath.fromUri(app, uri)
    }
    private fun publish() {
        val items = files.map { file -> file.displayedRow ?: displayRow(file).also { file.displayedRow = it } }
        val summary = if (!queueRunning) "" else buildString {
            val active = files.count { it.status == FileStatus.RUNNING }; val done = files.count { it.status == FileStatus.COMPLETED }
            append(string(R.string.auto_translate_progress_summary, active, done, files.size))
            for (stage in ProcessingStage.entries.filter { it.progressLabelRes != null }) {
                val group = files.filter { it.progressStage == stage }
                if (group.isNotEmpty()) append(string(R.string.auto_translate_stage_progress, string(stage.progressLabelRes!!), group.sumOf { it.processedLines }, group.sumOf { it.totalLines }))
            }
        }
        val hasWaitingFiles = files.any { it.status == FileStatus.WAITING }
        val hasPausedFiles = files.any { it.status == FileStatus.PAUSED }
        setState {
            copy(
                files = items,
                outputDirectory = outputDirectoryLabel,
                queueRunning = isRunning,
                hasWaitingFiles = hasWaitingFiles,
                canStartQueue = !isRunning && !fileImports.isLocked && !hasPausedFiles,
                progressSummary = summary
            )
        }
    }

    private fun displayRow(file: AutoTranslateFile): AutoTranslateFileUi {
        val status = if (file.queuedForRun) R.string.auto_translate_status_waiting else when (file.status) {
            FileStatus.WAITING -> R.string.auto_translate_status_waiting
            FileStatus.RUNNING -> file.processingStage.displayNameRes
            FileStatus.PAUSED -> R.string.auto_translate_status_paused
            FileStatus.COMPLETED -> R.string.auto_translate_status_completed
            FileStatus.STOPPED -> R.string.auto_translate_status_stopped
        }
        val running = file.status == FileStatus.RUNNING && !file.queuedForRun
        return AutoTranslateFileUi(
            key = file.sessionId,
            fileName = file.fileName,
            fileSizeLabel = file.fileSizeLabel,
            status = string(status),
            statusMessage = file.message,
            totalLines = file.totalLines,
            processedLines = file.processedLines,
            progressLabel = file.progressStage?.progressLabelRes?.let(::string),
            showStageProgress = running && file.processingStage == file.progressStage,
            canRetry = !file.queuedForRun && (file.status == FileStatus.STOPPED || file.status == FileStatus.PAUSED),
            canPause = running && file.processingStage != ProcessingStage.SAVING
        )
    }

    private fun outputExtension(file: AutoTranslateFile): String = when (file.document?.format) { SubtitleParser.SubtitleFormat.SRT -> "srt"; SubtitleParser.SubtitleFormat.LRC -> "lrc"; SubtitleParser.SubtitleFormat.VTT -> "vtt"; SubtitleParser.SubtitleFormat.TXT -> "txt"; SubtitleParser.SubtitleFormat.ASS -> "ass"; SubtitleParser.SubtitleFormat.SSA -> "ssa"; else -> file.fileName.substringAfterLast('.', "srt").lowercase() }
    private fun outputDirectoryFor(sourceUri: Uri, fallback: Uri): Uri =
        if (settingsManager.isSaveToSourceDirectoryEnabled(OUTPUT_DIRECTORY_KEY)) {
            SourceOutputDirectory.resolve(app, sourceUri)
        } else fallback
    private fun defaultTranslateOutputDirectory() = File(com.subtitleedit.util.ModelDirectoryManager.softwareDirectory(), "Translate")
    private fun getTranslateOutputDirectory() = defaultTranslateOutputDirectory().apply { if (!exists()) mkdirs() }
    private fun getFileNameFromUri(uri: Uri): String? = PickedUriAccess.file(uri)?.name
        ?: runCatching { app.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { cursor -> if (cursor.moveToFirst() && !cursor.isNull(0)) cursor.getString(0) else null } }.getOrNull()
        ?: DocumentFile.fromSingleUri(app, uri)?.name
    private fun getFileSizeFromUri(uri: Uri): Long = PickedUriAccess.file(uri)?.length()
        ?: runCatching { app.contentResolver.query(uri, arrayOf(OpenableColumns.SIZE), null, null, null)?.use { cursor -> if (cursor.moveToFirst() && !cursor.isNull(0)) cursor.getLong(0) else 0L } ?: 0L }.getOrDefault(0L)

}
