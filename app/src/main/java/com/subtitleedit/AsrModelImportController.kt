package com.subtitleedit

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import com.subtitleedit.util.PickedUriAccess
import android.net.Uri
import android.os.Build
import android.widget.Toast
import androidx.core.content.ContextCompat
import androidx.documentfile.provider.DocumentFile
import androidx.lifecycle.SavedStateHandle
import com.subtitleedit.feature.ui.AsrModelImportAction
import com.subtitleedit.feature.ui.AsrModelImportUiState
import com.subtitleedit.feature.ui.ForcedAlignerImportStatus
import com.subtitleedit.repository.ModelRepository
import com.subtitleedit.task.TaskStatus
import com.subtitleedit.usecase.DownloadAsrModelUseCase
import com.subtitleedit.util.InternalModelExport
import com.subtitleedit.util.FunAsrNanoModel
import com.subtitleedit.util.FunAsrNpu
import com.subtitleedit.util.FunAsrNpuImporter
import com.subtitleedit.util.ModelDownloader
import com.subtitleedit.util.ModelDirectoryManager
import com.subtitleedit.util.QnnRuntimeAvailability
import com.subtitleedit.util.Qwen3ForcedAlignerModelFiles
import com.subtitleedit.util.Qwen3ForcedAlignerPathResolver
import com.subtitleedit.util.Qwen3ForcedAlignerReleaseDownloader
import com.subtitleedit.util.SenseVoiceNpuModelImporter
import com.subtitleedit.util.AsrModelDownloadInstaller
import com.subtitleedit.util.asr.AsrReleases
import com.subtitleedit.util.AsrModelChoice
import com.subtitleedit.util.SettingsManager
import com.subtitleedit.util.UriDisplayName
import com.subtitleedit.work.ModelDownloadWorker
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.takeWhile
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.util.Locale
import java.util.UUID

/**
 * ASR model import section of the model management page. Owned by
 * ModelManagementViewModel so its state, dialogs and running imports survive
 * Activity recreation; pickers/permissions/navigation go through [host] events.
 */
internal class AsrModelImportController(
    private val host: ModelImportHost,
    private val savedState: SavedStateHandle,
    private val onModelsChanged: () -> Unit = {}
) : ModelImportDialogState(host) {

    private val _uiState = MutableStateFlow(AsrModelImportUiState())
    val state: StateFlow<AsrModelImportUiState> = _uiState.asStateFlow()
    private var uiState: AsrModelImportUiState
        get() = _uiState.value
        set(value) { _uiState.value = value }

    private val context: Context get() = host.app
    private val settingsManager: SettingsManager = SettingsManager.getInstance(host.app)
    private val modelRepository: ModelRepository
        get() = (host.app as SubtitleEditApplication).dependencies.modelRepository

    private var encoderPath: String = ""
    private var decoderPath: String = ""
    private var joinerPath: String = ""
    private var tokensPath: String = ""
    private var vadModelPath: String = ""
    // Keep the import target across pickers and recreation without changing recognition preferences.
    private var importModel = savedState.get<AsrModelChoice>(KEY_IMPORT_MODEL)
        ?: AsrModelChoice.current(settingsManager)
        set(value) {
            field = value
            savedState[KEY_IMPORT_MODEL] = value
        }
    private val modelType get() = importModel.type
    private val qwenVariant get() = requireNotNull(importModel.variant)
    private var accessWarningShown = false
    private var modelDownloadJob: Job? = null

    /** Kept in SavedStateHandle so an active download is re-attached after process death. */
    private var modelDownloadWorkId: UUID?
        get() = savedState.get<String>(KEY_WORK_ID)?.let { runCatching { UUID.fromString(it) }.getOrNull() }
        set(value) { savedState[KEY_WORK_ID] = value?.toString() }
    private var pendingNotificationAction: (() -> Unit)? = null
    private val notificationPermissionPreferences by lazy {
        context.getSharedPreferences("task_notifications", Context.MODE_PRIVATE)
    }
    private var pendingStorageAction: (() -> Unit)? = null

    private data class ForcedAlignerUi(
        val complete: Boolean,
        val status: ForcedAlignerImportStatus,
        val graphName: String? = null,
        val dataName: String? = null
    )

    init {
        savedState[KEY_IMPORT_MODEL] = importModel
        observeAsrModelDownload()
        loadSavedSettings()
    }

    fun onDocumentPicked(target: ModelPickTarget, uri: Uri) {
        when (target) {
            ModelPickTarget.ASR_ARCHIVE -> importArchive(uri)
            ModelPickTarget.ASR_FUNASR_NPU -> importFunAsrNpu(uri)
            ModelPickTarget.ASR_VAD -> handleSelectedVad(uri)
            else -> Unit
        }
    }

    private fun importFunAsrNpu(uri: Uri) {
        if (!isFunAsrNpu() || modelDownloadJob?.isActive == true || !ensureFunAsrNpu()) return
        val token = showProgressDialog(host.text(R.string.model_mgmt_funasr_import_title)) {
            modelDownloadJob?.cancel()
        }
        setAsrModelActionsEnabled(false)
        modelDownloadJob = host.scope.launch {
            try {
                val file = FunAsrNpuImporter(context).importFile(uri) {
                    updateProgressDialog(token, it)
                }
                settingsManager.setFunAsrNpuPath(Uri.fromFile(file).toString())
                loadModelPaths()
                updateAsrModelUi()
                onModelsChanged()
                host.showToast(R.string.model_mgmt_asr_model_downloaded)
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                host.showToast(R.string.model_mgmt_funasr_import_failed, error.message.toString(), duration = Toast.LENGTH_LONG)
            } finally {
                dismissProgressDialog(token)
                modelDownloadJob = null
                setAsrModelActionsEnabled(true)
            }
        }
    }

    fun onFunAsrNanoFolderPicked(uri: Uri) {
        if (modelDownloadJob?.isActive == true) return
        val progressToken = showProgressDialog(host.text(R.string.model_mgmt_funasr_import_title)) {
            modelDownloadJob?.cancel(CancellationException("用户取消 Fun-ASR-Nano 模型导入"))
        }
        setAsrModelActionsEnabled(false)
        modelDownloadJob = host.scope.launch {
            try {
                val selected = PickedUriAccess.file(uri)
                if (selected != null) {
                    check(FunAsrNanoModel.validateDirectory(selected)) { "模型目录不完整或校验失败" }
                    currentCoroutineContext().ensureActive()
                    withContext(NonCancellable) {
                        settingsManager.setFunAsrNanoModelPath(Uri.fromFile(selected).toString())
                    }
                } else {
                    FunAsrNanoModel.importDocumentTree(
                        context = context,
                        uri = uri,
                        root = modelRepository.modelsDirectory(),
                        publish = { settingsManager.setFunAsrNanoModelPath(Uri.fromFile(it).toString()) },
                        onProgress = { updateProgressDialog(progressToken, it) },
                    )
                }
                loadModelPaths()
                updateAsrModelUi()
                onModelsChanged()
                host.showToast(R.string.model_mgmt_asr_model_downloaded, duration = Toast.LENGTH_LONG)
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                host.showToast(R.string.model_mgmt_funasr_import_failed, error.message.toString(), duration = Toast.LENGTH_LONG)
            } finally {
                dismissProgressDialog(progressToken)
                modelDownloadJob = null
                setAsrModelActionsEnabled(true)
            }
        }
    }

    fun onForcedAlignerPicked(uris: List<Uri>) = importQwen3ForcedAligner(uris)

    /** Result of the storage permission flow requested by this controller. */
    fun onStorageAccessResult() = continuePendingModelDownload()

    /** The storage permission settings screen could not be opened. */
    fun onStorageAccessUnavailable() {
        pendingStorageAction = null
        host.showToast(R.string.model_mgmt_storage_settings_unavailable, duration = Toast.LENGTH_LONG)
    }

    fun onNotificationPermissionResult(granted: Boolean) {
        val action = pendingNotificationAction ?: return
        pendingNotificationAction = null
        if (!granted) host.showToast(R.string.model_mgmt_notification_denied, duration = Toast.LENGTH_LONG)
        action()
    }

    private fun launchPicker(target: ModelPickTarget) = host.sendEvent(ModelManagementEvent.PickDocument(target))

    fun onAction(action: AsrModelImportAction) {
        when (action) {
            AsrModelImportAction.SelectModelType -> showAsrModelPicker()
            AsrModelImportAction.SelectFunAsrBase -> runWithModelStorageAccess {
                host.sendEvent(ModelManagementEvent.PickFunAsrNanoDirectory)
            }
            AsrModelImportAction.SelectEncoder -> {
                if (isFunAsrNpu()) {
                    if (ensureFunAsrNpu()) runWithModelStorageAccess { launchPicker(ModelPickTarget.ASR_FUNASR_NPU) }
                    return
                }
                if (modelType == SettingsManager.ASR_MODEL_FUNASR_NANO) {
                    runWithModelStorageAccess { host.sendEvent(ModelManagementEvent.PickFunAsrNanoDirectory) }
                    return
                }
                if (isSenseVoiceNpu() && !ensureQnnRuntimeAvailable()) return
                if (isSenseVoiceNpu() && restoreAvailableModelPathsIfMissing(includeQwen = false)) {
                    loadModelPaths()
                    updateAsrModelUi()
                    host.showToast(R.string.model_mgmt_asr_npu_found)
                    return
                }
                runWithModelStorageAccess { launchPicker(ModelPickTarget.ASR_ARCHIVE) }
            }
            AsrModelImportAction.DownloadModel -> showAsrDownloadOptions()
            AsrModelImportAction.ResetModel -> confirmResetCurrentAsrModel()
            AsrModelImportAction.ConfigureRuntime -> host.sendEvent(ModelManagementEvent.OpenRuntimeSettings)
            AsrModelImportAction.ConfigureModel -> host.sendEvent(ModelManagementEvent.OpenAsrSettings(importModel))
            AsrModelImportAction.SelectForcedAligner -> {
                if (modelDownloadJob?.isActive == true) return
                runWithModelStorageAccess {
                    host.sendEvent(ModelManagementEvent.PickForcedAligner)
                }
            }
            AsrModelImportAction.DownloadForcedAligner -> runWithModelStorageAccess {
                confirmQwen3ForcedAlignerDownload()
            }
            AsrModelImportAction.ResetForcedAligner -> confirmResetQwen3ForcedAligner()
            AsrModelImportAction.ConfigureVad -> host.sendEvent(
                ModelManagementEvent.OpenScreen(VadModelSettingsActivity::class.java)
            )
            AsrModelImportAction.SelectVad -> launchPicker(ModelPickTarget.ASR_VAD)
            AsrModelImportAction.SelectAsrCpu -> selectAsrProvider(false)
            AsrModelImportAction.SelectAsrNpu -> selectAsrProvider(true)
            AsrModelImportAction.SelectParakeetTdt -> selectImportModel(AsrModelChoice.PARAKEET_TDT)
            AsrModelImportAction.SelectParakeetCtc -> selectImportModel(AsrModelChoice.PARAKEET_CTC)
            AsrModelImportAction.SelectQwenSmall -> selectImportModel(AsrModelChoice.QWEN_SMALL)
            AsrModelImportAction.SelectQwenLarge -> selectImportModel(AsrModelChoice.QWEN_LARGE)
            AsrModelImportAction.ShowGuide -> showModelGuide()
        }
    }

    fun onBuiltInVadChanged(checked: Boolean) {
        settingsManager.setVadUseBuiltInModel(checked)
        updateVadModelUi()
    }

    private fun downloadLocation(directoryName: String) =
        "${ModelDirectoryManager.modelsDirectory().path}/$directoryName"

    private fun optionLabel(displayName: String, sizeLabel: String) =
        host.text(R.string.model_mgmt_option_with_size, displayName, sizeLabel)

    private fun showAsrDownloadOptions() {
        if (modelDownloadJob?.isActive == true) {
            host.showToast(R.string.model_mgmt_asr_downloading)
            return
        }
        if (isSenseVoiceNpu() && !ensureQnnRuntimeAvailable()) return
        when (modelType) {
            SettingsManager.ASR_MODEL_SENSEVOICE -> showSenseVoiceDownloadOptions()
            SettingsManager.ASR_MODEL_HAAS ->
                confirmAsrArchiveDownload(modelRepository.haasModel, DownloadAsrModelUseCase.KIND_HAAS)
            SettingsManager.ASR_MODEL_PARAKEET_TDT ->
                confirmAsrArchiveDownload(modelRepository.parakeetTdtModel, DownloadAsrModelUseCase.KIND_PARAKEET)
            SettingsManager.ASR_MODEL_PARAKEET_CTC_JA ->
                confirmAsrArchiveDownload(modelRepository.parakeetCtcJaModel, DownloadAsrModelUseCase.KIND_PARAKEET)
            SettingsManager.ASR_MODEL_QWEN3_ASR ->
                confirmQwen3AsrDownload(modelRepository.qwen3AsrModels.first { it.id == qwenVariant })
            SettingsManager.ASR_MODEL_FUNASR_NANO -> confirmFunAsrNanoDownload()
            else -> error("不支持的语音识别模型：$modelType")
        }
    }

    private fun showSenseVoiceDownloadOptions() {
        if (importModel.provider == SettingsManager.SENSEVOICE_PROVIDER_NPU) {
            if (!ensureQnnRuntimeAvailable()) return
            val options = modelRepository.senseVoiceNpuModels
            showOptionsDialog(
                title = host.text(R.string.model_mgmt_asr_select_npu_model),
                options = options.map { optionLabel(it.displayName, it.sizeLabel) }
            ) { confirmSenseVoiceDownload(options[it]) }
        } else {
            confirmSenseVoiceDownload(modelRepository.senseVoiceCpuModel)
        }
    }

    private fun confirmFunAsrNanoDownload() {
        if (isFunAsrNpu()) {
            if (!ensureFunAsrNpu()) return
            val option = FunAsrNpu.INT8
            showMessageDialog(
                title = "Fun-ASR-Nano NPU ${option.displayName}",
                message = host.text(R.string.model_mgmt_funasr_npu_download),
                confirmLabel = host.text(R.string.model_mgmt_download_and_import),
                dismissLabel = host.text(R.string.cancel),
                onConfirm = {
                    runWithModelStorageAccess {
                        startAsrModelDownload(DownloadAsrModelUseCase.KIND_FUNASR_NANO, option.id)
                    }
                }
            )
            return
        }
        showMessageDialog(
            title = host.text(R.string.model_mgmt_funasr_download_title),
            message = host.text(R.string.model_mgmt_funasr_download_message, downloadLocation(FunAsrNanoModel.DIRECTORY_NAME)),
            confirmLabel = host.text(R.string.model_mgmt_download_and_import),
            dismissLabel = host.text(R.string.cancel),
            onConfirm = {
                runWithModelStorageAccess {
                    startAsrModelDownload(DownloadAsrModelUseCase.KIND_FUNASR_NANO, FunAsrNanoModel.OPTION_ID)
                }
            }
        )
    }

    private fun confirmSenseVoiceDownload(option: ModelDownloader.SenseVoiceModelOption) {
        val isNpu = option.architecture == ModelDownloader.SenseVoiceArchitecture.QNN
        val compatibility = if (isNpu) host.text(R.string.model_mgmt_asr_npu_download_note) else ""
        showMessageDialog(
            title = host.text(R.string.model_mgmt_asr_sensevoice_download_title, option.displayName),
            message = host.text(
                R.string.model_mgmt_asr_download_message,
                downloadLocation(option.directoryName),
                option.sizeLabel,
                compatibility
            ),
            confirmLabel = host.text(R.string.model_mgmt_download_and_import),
            dismissLabel = host.text(R.string.cancel),
            onConfirm = {
                runWithModelStorageAccess { startSenseVoiceDownload(option) }
            }
        )
    }

    private fun confirmAsrArchiveDownload(option: ModelDownloader.ParakeetModelOption, kind: String) {
        showMessageDialog(
            title = host.text(R.string.model_mgmt_download_import_title, option.displayName),
            message = host.text(
                R.string.model_mgmt_asr_parakeet_download_message,
                option.description,
                downloadLocation(option.directoryName),
                option.sizeLabel
            ),
            confirmLabel = host.text(R.string.model_mgmt_download_and_import),
            dismissLabel = host.text(R.string.cancel),
            onConfirm = {
                runWithModelStorageAccess { startAsrModelDownload(kind, option.modelType) }
            }
        )
    }

    private fun confirmQwen3AsrDownload(option: ModelDownloader.Qwen3AsrModelOption) {
        showMessageDialog(
            title = host.text(R.string.model_mgmt_asr_qwen_download_title, option.displayName),
            message = host.text(
                R.string.model_mgmt_asr_qwen_download_message,
                downloadLocation(option.directoryName),
                option.sizeLabel
            ),
            confirmLabel = host.text(R.string.model_mgmt_download_and_import),
            dismissLabel = host.text(R.string.cancel),
            onConfirm = {
                runWithModelStorageAccess { startQwen3AsrDownload(option) }
            }
        )
    }

    private fun confirmQwen3ForcedAlignerDownload() {
        if (modelDownloadJob?.isActive == true) return
        val configured = hasConfiguredQwen3ForcedAligner()
        if (hasSharedQwenTokenizer()) {
            if (configured) {
                host.showToast(R.string.model_mgmt_asr_aligner_already_imported)
                return
            }
            if (adoptAvailableQwenForcedAligner()) {
                host.showToast(R.string.model_mgmt_asr_aligner_found)
                return
            }
        }
        val reuseModel = configured || (hasModelStorageAccess() &&
            Qwen3ForcedAlignerModelFiles.findCompleteGraph(qwen3ForcedAlignerDirectory()) != null)
        showMessageDialog(
            title = host.text(R.string.model_mgmt_asr_aligner_download_title),
            message = if (reuseModel) host.text(R.string.model_mgmt_asr_aligner_tokenizer_download_message)
            else host.text(
                R.string.model_mgmt_asr_aligner_download_message, Qwen3ForcedAlignerModelFiles.DIRECTORY_NAME,
            ),
            confirmLabel = host.text(R.string.model_mgmt_download_and_import),
            dismissLabel = host.text(R.string.cancel),
            onConfirm = {
                runWithModelStorageAccess { startQwen3ForcedAlignerDownload() }
            }
        )
    }

    private fun startQwen3ForcedAlignerDownload() {
        if (hasSharedQwenTokenizer() && (hasConfiguredQwen3ForcedAligner() || adoptAvailableQwenForcedAligner())) {
            return
        }
        startAsrModelDownload(ModelDownloadWorker.KIND_QWEN3_FORCED_ALIGNER)
    }

    private fun confirmResetQwen3ForcedAligner() {
        showMessageDialog(
            title = host.text(R.string.model_mgmt_asr_aligner_reset_title),
            message = host.text(R.string.model_mgmt_asr_aligner_reset_message),
            confirmLabel = host.text(R.string.model_mgmt_reset),
            dismissLabel = host.text(R.string.cancel),
            onConfirm = {
                settingsManager.clearQwen3ForcedAlignerPath()
                updateAsrModelUi()
            }
        )
    }

    private fun startSenseVoiceDownload(option: ModelDownloader.SenseVoiceModelOption) {
        val isNpu = option.architecture == ModelDownloader.SenseVoiceArchitecture.QNN
        if (isNpu && !ensureQnnRuntimeAvailable()) return
        if (isNpu && "arm64-v8a" !in Build.SUPPORTED_ABIS) {
            host.showToast(R.string.model_mgmt_asr_npu_arm64_only, duration = Toast.LENGTH_LONG)
            return
        }
        startAsrModelDownload(DownloadAsrModelUseCase.KIND_SENSEVOICE, option.id)
    }

    private fun startQwen3AsrDownload(option: ModelDownloader.Qwen3AsrModelOption) {
        startAsrModelDownload(DownloadAsrModelUseCase.KIND_QWEN3_ASR, option.id)
    }

    private fun startAsrModelDownload(kind: String, optionId: String? = null) {
        if (modelDownloadJob?.isActive == true || pendingNotificationAction != null) return
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) !=
            PackageManager.PERMISSION_GRANTED &&
            !notificationPermissionPreferences.getBoolean("requested", false)
        ) {
            pendingNotificationAction = { observeAsrModelDownload(kind, optionId) }
            host.sendEvent(ModelManagementEvent.RequestNotificationPermission)
            return
        }
        observeAsrModelDownload(kind, optionId)
    }

    private fun observeAsrModelDownload(
        kind: String? = null,
        optionId: String? = null,
        retryWorkId: UUID? = null
    ) {
        if (modelDownloadJob?.isActive == true) return
        setAsrModelActionsEnabled(false)
        modelDownloadJob = host.scope.launch {
            var progressToken: Long? = null
            try {
                val scheduler = (host.app as SubtitleEditApplication).dependencies.taskWorkScheduler
                val workId = if (retryWorkId != null) {
                    scheduler.retryModelDownload(retryWorkId)
                } else if (kind == ModelDownloadWorker.KIND_QWEN3_FORCED_ALIGNER) {
                    scheduler.enqueueQwen3ForcedAlignerDownload()
                } else if (kind != null) {
                    scheduler.enqueueAsrModelDownload(kind, requireNotNull(optionId))
                } else {
                    scheduler.findActiveAsrModelDownload(modelDownloadWorkId) ?: return@launch
                }
                modelDownloadWorkId = workId
                progressToken = showProgressDialog(host.text(R.string.model_mgmt_asr_download_progress_title)) {
                    host.scope.launch {
                        try {
                            scheduler.cancel(workId)
                        } catch (error: CancellationException) {
                            throw error
                        } catch (error: Exception) {
                            host.showToast(
                                R.string.model_mgmt_cancel_download_failed,
                                error.message.toString(),
                                duration = Toast.LENGTH_LONG
                            )
                        }
                    }
                }
                scheduler.observeTask(workId).takeWhile { taskState ->
                    if (taskState == null) {
                        modelDownloadWorkId = null
                        throw IllegalStateException(host.text(R.string.model_mgmt_task_missing))
                    }
                    taskState.progress.message.takeIf(String::isNotBlank)?.let { message ->
                        updateProgressDialog(
                            requireNotNull(progressToken),
                            ModelDownloader.Progress(message, taskState.progress.current, taskState.progress.total)
                        )
                    }
                    when (taskState.status) {
                        TaskStatus.SUCCEEDED -> {
                            modelDownloadWorkId = null
                            loadSavedSettings()
                            onModelsChanged()
                            val successMessage = if (taskState.type == ModelDownloadWorker.KIND_QWEN3_FORCED_ALIGNER) {
                                R.string.model_mgmt_asr_aligner_downloaded
                            } else R.string.model_mgmt_asr_model_downloaded
                            host.showToast(successMessage, duration = Toast.LENGTH_LONG)
                            false
                        }
                        TaskStatus.FAILED -> {
                            showModelDownloadFailure(
                                workId,
                                taskState.errorMessage ?: host.text(R.string.model_mgmt_task_failed)
                            )
                            false
                        }
                        TaskStatus.CANCELLED -> {
                            modelDownloadWorkId = null
                            false
                        }
                        else -> true
                    }
                }.collect { }
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                host.showToast(
                    R.string.model_mgmt_task_failed_with_reason,
                    error.message.toString(),
                    duration = Toast.LENGTH_LONG
                )
            } finally {
                progressToken?.let(::dismissProgressDialog)
                modelDownloadJob = null
                setAsrModelActionsEnabled(true)
            }
        }
    }

    private fun showModelDownloadFailure(workId: UUID, error: String) {
        showMessageDialog(
            title = host.text(R.string.model_mgmt_asr_download_failed_title),
            message = host.text(R.string.model_mgmt_download_retry_hint, error),
            confirmLabel = host.text(R.string.model_mgmt_retry),
            dismissLabel = host.text(R.string.model_mgmt_close),
            onConfirm = {
                runWithModelStorageAccess { observeAsrModelDownload(retryWorkId = workId) }
            },
            onDismiss = { modelDownloadWorkId = null }
        )
    }

    private fun confirmResetCurrentAsrModel() {
        val modelName = currentModelDisplayName()
        showMessageDialog(
            title = host.text(R.string.model_mgmt_reset_selection_title),
            message = host.text(R.string.model_mgmt_asr_reset_message, modelName),
            confirmLabel = host.text(R.string.model_mgmt_reset),
            dismissLabel = host.text(R.string.cancel),
            onConfirm = ::resetCurrentAsrModel
        )
    }

    private fun resetCurrentAsrModel() {
        when (modelType) {
            SettingsManager.ASR_MODEL_SENSEVOICE -> settingsManager.clearSenseVoiceModelPaths(importModel.provider)
            SettingsManager.ASR_MODEL_HAAS -> settingsManager.clearHaasModelPaths()
            SettingsManager.ASR_MODEL_PARAKEET_TDT -> settingsManager.clearParakeetTdtModelPaths()
            SettingsManager.ASR_MODEL_PARAKEET_CTC_JA -> settingsManager.clearParakeetCtcModelPaths()
            SettingsManager.ASR_MODEL_QWEN3_ASR -> settingsManager.clearQwen3AsrModelPaths(qwenVariant)
            SettingsManager.ASR_MODEL_FUNASR_NANO -> if (isFunAsrNpu()) {
                settingsManager.setFunAsrNpuPath("")
            } else settingsManager.clearFunAsrNanoModelPath()
            else -> error("不支持的语音识别模型：$modelType")
        }
        loadModelPaths()
        updateAsrModelUi()
        host.showToast(R.string.model_mgmt_asr_reset_done)
    }

    private fun setAsrModelActionsEnabled(enabled: Boolean) {
        uiState = uiState.copy(actionsEnabled = enabled)
    }

    private fun runWithModelStorageAccess(action: () -> Unit) {
        if (hasModelStorageAccess()) {
            action()
            return
        }
        pendingStorageAction = action
        host.requestStorageAccess(StorageAccessRequester.ASR_IMPORT)
    }

    private fun hasModelStorageAccess(): Boolean = hasModelStorageAccess(context)

    private fun continuePendingModelDownload() {
        val action = pendingStorageAction ?: return
        pendingStorageAction = null
        if (hasModelStorageAccess()) {
            action()
        } else {
            host.showToast(R.string.model_mgmt_storage_required_for_download, duration = Toast.LENGTH_LONG)
        }
    }

    private fun loadSavedSettings() {
        // 加载模型路径
        restoreAvailableModelPathsIfMissing()
        loadModelPaths()
        updateAsrModelUi()
        vadModelPath = settingsManager.getVadModelPath()
        discardInaccessibleVadModel()
        updateVadModelUi()
    }

    private fun importArchive(uri: Uri) {
        if (modelDownloadJob?.isActive == true) return
        val choice = importModel
        val token = showProgressDialog(host.text(R.string.model_import_archive_progress)) {
            modelDownloadJob?.cancel()
        }
        setAsrModelActionsEnabled(false)
        modelDownloadJob = host.scope.launch {
            try {
                withContext(Dispatchers.IO) {
                    AsrModelDownloadInstaller(context, modelRepository).importArchive(
                        choice, UriDisplayName.of(context, uri),
                        input = {
                            PickedUriAccess.file(uri)?.inputStream()
                                ?: checkNotNull(context.contentResolver.openInputStream(uri)) { "无法打开模型包" }
                        },
                    ) { updateProgressDialog(token, it) }
                }
                loadModelPaths()
                updateAsrModelUi()
                onModelsChanged()
                host.showToast(R.string.model_mgmt_asr_model_downloaded, duration = Toast.LENGTH_LONG)
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                showSelectFileFailed(error)
            } finally {
                dismissProgressDialog(token)
                modelDownloadJob = null
                setAsrModelActionsEnabled(true)
            }
        }
    }

    private fun showSelectFileFailed(e: Exception) =
        host.showToast(R.string.model_mgmt_select_file_failed, e.message.toString(), duration = Toast.LENGTH_LONG)

    private fun importQwen3ForcedAligner(uris: List<Uri>) {
        if (modelDownloadJob?.isActive == true) return
        if (uris.size != 2 || uris.distinct().size != 2) {
            host.showToast(R.string.qwen_aligner_select_pair, duration = Toast.LENGTH_LONG)
            return
        }
        setAsrModelActionsEnabled(false)
        modelDownloadJob = host.scope.launch {
            try {
                val graph = withContext(Dispatchers.IO) {
                    val files = uris.map { uri ->
                        val document = PickedUriAccess.document(context, uri)
                            ?: error(host.text(R.string.model_mgmt_asr_aligner_read_info_failed))
                        val name = document.name
                            ?: error(host.text(R.string.model_mgmt_asr_aligner_read_name_failed))
                        val file = Qwen3ForcedAlignerPathResolver.resolve(context, uri)
                            ?: error(host.text(R.string.model_mgmt_asr_aligner_local_path_failed, name))
                        check(file.name == name) { host.text(R.string.model_mgmt_asr_aligner_path_mismatch, name) }
                        name to file
                    }
                    val graphName = Qwen3ForcedAlignerModelFiles.graphName(files.map { it.first })
                    val selectedGraph = files.single { it.first == graphName }.second
                    check(files.all { it.second.canonicalFile.parentFile == selectedGraph.canonicalFile.parentFile }) {
                        host.text(R.string.model_mgmt_asr_aligner_same_folder)
                    }
                    check(Qwen3ForcedAlignerModelFiles.isConfigured(selectedGraph, context.filesDir) &&
                        Qwen3ForcedAlignerReleaseDownloader.verified(selectedGraph)) {
                        host.text(R.string.model_mgmt_asr_aligner_files_missing)
                    }
                    selectedGraph
                }
                settingsManager.setQwen3ForcedAlignerPath(Uri.fromFile(graph).toString())
                updateAsrModelUi()
                onModelsChanged()
                host.showToast(R.string.model_mgmt_asr_aligner_selected)
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                host.showToast(
                    R.string.model_mgmt_asr_aligner_import_failed,
                    error.message.toString(),
                    duration = Toast.LENGTH_LONG
                )
            } finally {
                modelDownloadJob = null
                setAsrModelActionsEnabled(true)
                updateAsrModelUi()
            }
        }
    }

    private fun handleSelectedVad(uri: Uri) {
        try {
            PickedUriAccess.retainPermission(context,
                uri,
                Intent.FLAG_GRANT_READ_URI_PERMISSION
            )

            val fileName = getFileNameFromUri(uri)

            if (!fileName.contains("vad", ignoreCase = true) ||
                !fileName.endsWith(".onnx", ignoreCase = true)) {
                host.showToast(R.string.model_mgmt_asr_pick_vad, duration = Toast.LENGTH_LONG)
                return
            }

            vadModelPath = uri.toString()
            settingsManager.setVadModelPath(vadModelPath)
            settingsManager.setVadUseBuiltInModel(false)
            updateVadModelUi()
            host.showToast(R.string.model_mgmt_asr_vad_selected)

        } catch (e: Exception) {
            showSelectFileFailed(e)
        }
    }

    private fun updateVadModelUi() {
        val useBuiltInModel = settingsManager.isVadUseBuiltInModel()
        uiState = uiState.copy(
            vadModelFileName = if (useBuiltInModel || vadModelPath.isBlank()) null
            else getFileNameFromUri(Uri.parse(vadModelPath)),
            useBuiltInVad = useBuiltInModel
        )
    }

    private fun getFileNameFromUri(uri: Uri): String =
        UriDisplayName.of(context, uri, uri.lastPathSegment ?: host.text(R.string.model_mgmt_unknown_file))

    private fun showModelGuide() {
        val message = when (modelType) {
            SettingsManager.ASR_MODEL_SENSEVOICE ->
                if (importModel.provider == SettingsManager.SENSEVOICE_PROVIDER_NPU) {
                    host.text(R.string.model_mgmt_asr_guide_sensevoice_npu)
                } else {
                    host.text(R.string.model_mgmt_asr_guide_sensevoice_cpu)
                }
            SettingsManager.ASR_MODEL_HAAS -> host.text(R.string.model_mgmt_asr_guide_haas)
            SettingsManager.ASR_MODEL_PARAKEET_TDT -> host.text(R.string.model_mgmt_asr_guide_parakeet_tdt)
            SettingsManager.ASR_MODEL_PARAKEET_CTC_JA -> host.text(R.string.model_mgmt_asr_guide_parakeet_ctc)
            SettingsManager.ASR_MODEL_QWEN3_ASR -> host.text(R.string.model_mgmt_asr_guide_qwen3)
            SettingsManager.ASR_MODEL_FUNASR_NANO -> host.text(
                if (isFunAsrNpu()) R.string.model_mgmt_funasr_npu_guide else R.string.model_mgmt_funasr_guide
            )
            else -> error("不支持的语音识别模型：$modelType")
        }

        val isQwenGuide = modelType == SettingsManager.ASR_MODEL_QWEN3_ASR
        val guideMessage = if (isQwenGuide) {
            val url = Qwen3ForcedAlignerReleaseDownloader.PROJECT_URL
            host.text(R.string.model_mgmt_asr_guide_aligner_project, message, url)
        } else message
        showMessageDialog(
            title = host.text(R.string.model_mgmt_asr_guide_title),
            message = guideMessage,
            confirmLabel = host.text(R.string.model_mgmt_ok),
            auxiliaryLabel = host.text(R.string.model_mgmt_asr_guide_open_github),
            onAuxiliary = {
                val url = when (importModel) {
                    AsrModelChoice.SENSEVOICE -> AsrReleases.SENSE
                    AsrModelChoice.SENSEVOICE_NPU -> AsrReleases.SENSE_NPU
                    AsrModelChoice.FUNASR_NPU -> FunAsrNpu.RELEASE_URL
                    AsrModelChoice.FUNASR -> FunAsrNanoModel.RELEASE_URL
                    else -> AsrReleases.CPU
                }
                host.sendEvent(ModelManagementEvent.OpenUrl(url))
            }
        )
    }

    private fun showAsrModelPicker() {
        val options = listOf(
            SettingsManager.ASR_MODEL_SENSEVOICE to host.text(R.string.model_mgmt_asr_type_sensevoice_recommended),
            SettingsManager.ASR_MODEL_FUNASR_NANO to host.text(R.string.model_mgmt_asr_type_funasr_nano_recommended),
            SettingsManager.ASR_MODEL_QWEN3_ASR to "Qwen3-ASR",
            SettingsManager.ASR_MODEL_HAAS to host.text(R.string.model_mgmt_asr_haas),
            SettingsManager.ASR_MODEL_PARAKEET_TDT to "Parakeet",
        )
        val selectedFamily = if (modelType == SettingsManager.ASR_MODEL_PARAKEET_CTC_JA) {
            SettingsManager.ASR_MODEL_PARAKEET_TDT
        } else modelType
        showOptionsDialog(
            host.text(R.string.model_mgmt_asr_select_type_title),
            options.map { it.second },
            selectedIndex = options.indexOfFirst { it.first == selectedFamily }.takeIf { it >= 0 }
                ?: options.lastIndex
        ) { which ->
            val selectedType = options[which].first
            if (selectedType != selectedFamily) {
                selectImportModel(AsrModelChoice.current(settingsManager, selectedType))
            }
        }
    }

    private fun selectImportModel(choice: AsrModelChoice) {
        if (choice == importModel) return
        importModel = choice
        restoreAvailableModelPathsIfMissing()
        loadModelPaths()
        updateAsrModelUi()
    }

    private fun isFunAsrNpu() = importModel == AsrModelChoice.FUNASR_NPU

    private fun ensureFunAsrNpu(): Boolean {
        if (!ensureQnnRuntimeAvailable()) return false
        if (FunAsrNpu.supportedDevice()) return true
        host.showToast(R.string.model_mgmt_funasr_npu_device, duration = Toast.LENGTH_LONG)
        return false
    }

    private fun selectAsrProvider(npu: Boolean) {
        if (modelType == SettingsManager.ASR_MODEL_FUNASR_NANO) {
            if (npu && !ensureFunAsrNpu()) return
            selectImportModel(if (npu) AsrModelChoice.FUNASR_NPU else AsrModelChoice.FUNASR)
        } else {
            if (npu && !ensureQnnRuntimeAvailable()) return
            selectImportModel(if (npu) AsrModelChoice.SENSEVOICE_NPU else AsrModelChoice.SENSEVOICE)
        }
    }

    private fun loadModelPaths() {
        val paths = importModel.paths(settingsManager)
        encoderPath = paths.encoder
        decoderPath = paths.decoder
        joinerPath = paths.joiner
        tokensPath = paths.tokens
        discardInaccessibleAsrModels()
    }

    private fun discardInaccessibleAsrModels() {
        var discarded = false
        if (encoderPath.isNotBlank() && !canReadSavedUri(encoderPath)) {
            encoderPath = ""
            when (modelType) {
                SettingsManager.ASR_MODEL_SENSEVOICE -> settingsManager.setSenseVoiceModelPath("", importModel.provider)
                SettingsManager.ASR_MODEL_HAAS -> settingsManager.setHaasEncoderPath("")
                SettingsManager.ASR_MODEL_PARAKEET_TDT -> settingsManager.setParakeetTdtEncoderPath("")
                SettingsManager.ASR_MODEL_PARAKEET_CTC_JA -> settingsManager.setParakeetCtcModelPath("")
                SettingsManager.ASR_MODEL_QWEN3_ASR -> settingsManager.setQwen3AsrEncoderPath("", qwenVariant)
                SettingsManager.ASR_MODEL_FUNASR_NANO -> settingsManager.clearFunAsrNanoModelPath()
                else -> error("不支持的语音识别模型：$modelType")
            }
            discarded = true
        }
        if (decoderPath.isNotBlank() && !canReadSavedUri(decoderPath)) {
            decoderPath = ""
            when (modelType) {
                SettingsManager.ASR_MODEL_HAAS -> settingsManager.setHaasDecoderPath("")
                SettingsManager.ASR_MODEL_PARAKEET_TDT -> settingsManager.setParakeetTdtDecoderPath("")
                SettingsManager.ASR_MODEL_QWEN3_ASR -> settingsManager.setQwen3AsrDecoderPath("", qwenVariant)
                else -> error("不支持的语音识别模型：$modelType")
            }
            discarded = true
        }
        if (joinerPath.isNotBlank() && !canReadSavedUri(joinerPath)) {
            joinerPath = ""
            when (modelType) {
                SettingsManager.ASR_MODEL_QWEN3_ASR -> settingsManager.setQwen3AsrConvFrontendPath("", qwenVariant)
                SettingsManager.ASR_MODEL_HAAS -> settingsManager.setHaasJoinerPath("")
                else -> settingsManager.setParakeetTdtJoinerPath("")
            }
            discarded = true
        }
        if (tokensPath.isNotBlank() && !canReadSavedUri(tokensPath)) {
            tokensPath = ""
            when (modelType) {
                SettingsManager.ASR_MODEL_SENSEVOICE -> settingsManager.setSenseVoiceTokensPath("", importModel.provider)
                SettingsManager.ASR_MODEL_HAAS -> settingsManager.setHaasTokensPath("")
                SettingsManager.ASR_MODEL_PARAKEET_TDT -> settingsManager.setParakeetTdtTokensPath("")
                SettingsManager.ASR_MODEL_PARAKEET_CTC_JA -> settingsManager.setParakeetCtcTokensPath("")
                SettingsManager.ASR_MODEL_QWEN3_ASR -> settingsManager.setQwen3AsrTokenizerPath("", qwenVariant)
                else -> error("不支持的语音识别模型：$modelType")
            }
            discarded = true
        }
        if (discarded) showAccessExpiredMessage()
    }

    private fun discardInaccessibleVadModel() {
        if (vadModelPath.isBlank() || canReadSavedUri(vadModelPath)) return
        vadModelPath = ""
        settingsManager.setVadModelPath("")
        settingsManager.setVadUseBuiltInModel(true)
        showAccessExpiredMessage()
    }

    private fun canReadSavedUri(uriString: String): Boolean = runCatching {
        val uri = Uri.parse(uriString)
        when (uri.scheme?.lowercase(Locale.ROOT)) {
            null, "" -> {
                val file = File(uriString)
                file.isFile || (isQwen3Asr() && uriString == tokensPath && file.isDirectory) ||
                    (modelType == SettingsManager.ASR_MODEL_FUNASR_NANO && uriString == encoderPath && FunAsrNanoModel.isComplete(file))
            }
            "file" -> {
                val file = uri.path?.let(::File) ?: return false
                file.isFile || (isQwen3Asr() && uriString == tokensPath && file.isDirectory) ||
                    (modelType == SettingsManager.ASR_MODEL_FUNASR_NANO && uriString == encoderPath && FunAsrNanoModel.isComplete(file))
            }
            "content" -> {
                val isQwenTokenizer = isQwen3Asr() && uriString == tokensPath
                val document = if (isQwenTokenizer) {
                    DocumentFile.fromTreeUri(context, uri)
                        ?: DocumentFile.fromSingleUri(context, uri)
                } else {
                    DocumentFile.fromSingleUri(context, uri)
                }
                (isQwenTokenizer && document?.isDirectory == true) ||
                    document?.isFile == true ||
                    context.contentResolver.openFileDescriptor(uri, "r")
                        ?.use { true }
                        ?: context.contentResolver.openInputStream(uri)?.use { true }
                        ?: false
            }
            else -> false
        }
    }.getOrDefault(false)

    private fun showAccessExpiredMessage() {
        if (accessWarningShown) return
        accessWarningShown = true
        host.showToast(R.string.model_mgmt_access_expired, duration = Toast.LENGTH_LONG)
    }

    private fun updateAsrModelUi() {
        val senseVoice = modelType == SettingsManager.ASR_MODEL_SENSEVOICE
        val senseVoiceNpu = senseVoice &&
            importModel.provider == SettingsManager.SENSEVOICE_PROVIDER_NPU
        val haas = modelType == SettingsManager.ASR_MODEL_HAAS
        val parakeetTdt = modelType == SettingsManager.ASR_MODEL_PARAKEET_TDT
        val parakeetCtc = modelType == SettingsManager.ASR_MODEL_PARAKEET_CTC_JA
        val parakeet = parakeetTdt || parakeetCtc
        val qwen3Asr = isQwen3Asr()
        val funAsrNano = modelType == SettingsManager.ASR_MODEL_FUNASR_NANO
        val funAsrNpu = isFunAsrNpu()
        val selectedNpu = if (funAsrNpu) localFile(settingsManager.getFunAsrNpuPath())?.let {
            FunAsrNpu.fromFile(context, it)
        } else null
        val hasSelectedTokenizer = tokensPath.isNotBlank() &&
            (!qwen3Asr || tokensPath == settingsManager.getSelectedQwen3AsrTokenizerPath(qwenVariant))
        val hasSelectedModel = if (funAsrNpu) selectedNpu != null && encoderPath.isNotBlank()
            else encoderPath.isNotBlank() || decoderPath.isNotBlank() || joinerPath.isNotBlank() || hasSelectedTokenizer
        val alignerUi = if (qwen3Asr) {
            val alignerPath = settingsManager.getQwen3ForcedAlignerPath()
            val alignerFile = localFile(alignerPath)
            val complete = Qwen3ForcedAlignerModelFiles.isConfigured(alignerFile, context.filesDir)
            val downloadedGraph = if (hasModelStorageAccess()) {
                Qwen3ForcedAlignerModelFiles.findCompleteGraph(qwen3ForcedAlignerDirectory())
            } else null
            when {
                complete -> ForcedAlignerUi(
                    complete = true,
                    status = ForcedAlignerImportStatus.CONFIGURED,
                    graphName = alignerFile!!.name,
                    dataName = Qwen3ForcedAlignerModelFiles.dataFile(alignerFile).name
                )
                downloadedGraph != null -> ForcedAlignerUi(
                    complete = false,
                    status = ForcedAlignerImportStatus.LOCAL_MODEL_AVAILABLE
                )
                alignerPath.isNotBlank() -> ForcedAlignerUi(
                    complete = false,
                    status = ForcedAlignerImportStatus.INCOMPLETE
                )
                else -> ForcedAlignerUi(
                    complete = false,
                    status = ForcedAlignerImportStatus.NOT_CONFIGURED
                )
            }
        } else {
            ForcedAlignerUi(
                complete = uiState.forcedAlignerComplete,
                status = uiState.forcedAlignerStatus,
                graphName = uiState.forcedAlignerGraphName,
                dataName = uiState.forcedAlignerDataName
            )
        }
        val modelTitleRes = when {
            haas -> R.string.model_import_haas_model
            parakeet -> R.string.model_import_parakeet_model
            qwen3Asr -> R.string.model_import_qwen3_model
            funAsrNano -> R.string.model_import_funasr_model
            senseVoice -> R.string.model_import_sensevoice_model
            else -> error("不支持的语音识别模型：$modelType")
        }
        val encoderLabelRes = when {
            funAsrNpu -> R.string.model_import_funasr_npu
            funAsrNano -> R.string.model_import_funasr_directory
            else -> R.string.model_import_archive_label
        }
        val encoderButtonLabelRes = when {
            funAsrNpu -> R.string.model_import_select_model
            funAsrNano -> R.string.model_import_funasr_select_directory
            else -> R.string.model_import_archive_select
        }
        val qnnRuntimeAvailable = QnnRuntimeAvailability.isAvailable(context)
        uiState = uiState.copy(
            modelTitleRes = modelTitleRes,
            encoderLabelRes = encoderLabelRes,
            funAsrBase = if (funAsrNpu) localFile(encoderPath)?.name.orEmpty() else null,
            encoderValue = when {
                funAsrNpu -> selectedNpu?.displayName.orEmpty()
                encoderPath.isBlank() -> ""
                funAsrNano -> localFile(encoderPath)?.name.orEmpty()
                senseVoiceNpu -> "SenseVoice NPU INT8"
                else -> localFile(encoderPath)?.parentFile?.name.orEmpty()
            },
            encoderDurationSeconds = if (isSenseVoiceNpu() && encoderPath.isNotBlank()) {
                settingsManager.getSenseVoiceNpuDurationSeconds()
            } else null,
            encoderButtonLabelRes = encoderButtonLabelRes,
            showForcedAligner = qwen3Asr,
            forcedAlignerComplete = alignerUi.complete,
            forcedAlignerTokenizerReady = qwen3Asr && hasSharedQwenTokenizer(),
            forcedAlignerStatus = alignerUi.status,
            forcedAlignerGraphName = alignerUi.graphName,
            forcedAlignerDataName = alignerUi.dataName,
            showModelDownload = !hasSelectedModel,
            showModelReset = hasSelectedModel,
            showAsrProvider = senseVoice || funAsrNano,
            useAsrNpu = senseVoiceNpu || funAsrNpu,
            npuAvailable = qnnRuntimeAvailable && (!funAsrNano || FunAsrNpu.supportedDevice()),
            qwenLargeSelected = importModel == AsrModelChoice.QWEN_LARGE,
            showParakeetVariant = parakeet,
            parakeetCtcSelected = parakeetCtc
        )
    }

    private fun localFile(path: String): File? {
        if (path.isBlank()) return null
        val uri = Uri.parse(path)
        return if (uri.scheme.isNullOrEmpty() || uri.scheme == "file") {
            File(uri.path ?: path)
        } else {
            null
        }
    }

    private fun restoreAvailableModelPathsIfMissing(
        includeQwen: Boolean = true,
        includeNpu: Boolean = true
    ): Boolean {
        val modelsRoot = modelRepository.modelsDirectory()
        var restored = false
        if (modelType == SettingsManager.ASR_MODEL_FUNASR_NANO) {
            val selected = localFile(settingsManager.getFunAsrNanoModelPath())
            val managed = File(modelsRoot, FunAsrNanoModel.DIRECTORY_NAME)
            if (selected != null && !FunAsrNanoModel.isComplete(selected) && FunAsrNanoModel.isComplete(managed)) {
                settingsManager.setFunAsrNanoModelPath(Uri.fromFile(managed).toString())
                restored = true
            }
        }
        if (includeQwen) {
            refreshForcedAlignerStatus()
        }
        if (includeNpu && modelType == SettingsManager.ASR_MODEL_SENSEVOICE &&
            importModel.provider == SettingsManager.SENSEVOICE_PROVIDER_NPU
        ) {
            val currentBinary = localFile(settingsManager.getSenseVoiceModelPath(importModel.provider))
            val currentTokens = localFile(settingsManager.getSenseVoiceTokensPath(importModel.provider))
            if (currentBinary?.isFile != true || currentBinary.length() == 0L ||
                currentTokens?.isFile != true || currentTokens.length() == 0L
            ) {
                val selectedDuration = settingsManager.getSenseVoiceNpuDurationSeconds()
                val kinds = InternalModelExport.senseVoiceKinds.sortedBy { it.durationSeconds != selectedDuration }
                val importer = SenseVoiceNpuModelImporter(context, context.contentResolver)
                val internalModel = kinds.firstNotNullOfOrNull { kind ->
                    importer.findInstalledModel(kind.durationSeconds)?.let { it.durationSeconds to (it.contextBinary to it.tokens) }
                }
                val exportedModel = if (internalModel == null) kinds.firstNotNullOfOrNull { kind ->
                    InternalModelExport.completeSenseVoiceFiles(InternalModelExport.directory(modelsRoot, kind))
                        ?.takeIf { SenseVoiceNpuModelImporter.matchesDevice(it.first, kind.durationSeconds) }
                        ?.let { kind.durationSeconds to it }
                } else null
                (internalModel ?: exportedModel)?.let { (seconds, files) ->
                    settingsManager.setSenseVoiceNpuDurationSeconds(seconds)
                    settingsManager.setSenseVoiceModelPath(Uri.fromFile(files.first).toString(), importModel.provider)
                    settingsManager.setSenseVoiceTokensPath(Uri.fromFile(files.second).toString(), importModel.provider)
                    restored = true
                }
            }
        }
        return restored
    }

    private fun adoptAvailableQwenForcedAligner(): Boolean {
        val graph = (if (hasModelStorageAccess()) {
            Qwen3ForcedAlignerModelFiles.findCompleteGraph(qwen3ForcedAlignerDirectory())
        } else null) ?: return false
        val path = Uri.fromFile(graph).toString()
        if (settingsManager.getQwen3ForcedAlignerPath() != path) {
            settingsManager.setQwen3ForcedAlignerPath(path)
        }
        updateAsrModelUi()
        return true
    }

    private fun qwen3ForcedAlignerDirectory(): File =
        File(modelRepository.modelsDirectory(), Qwen3ForcedAlignerModelFiles.DIRECTORY_NAME)

    private fun hasSharedQwenTokenizer(): Boolean =
        Qwen3ForcedAlignerModelFiles.hasSharedTokenizer(modelRepository.modelsDirectory())

    fun refreshForcedAlignerStatus() {
        val selected = Qwen3ForcedAlignerModelFiles.configuredGraph(
            localFile(settingsManager.getQwen3ForcedAlignerPath()), context.filesDir
        )
        val detectedPath = selected?.let { Uri.fromFile(it).toString() }.orEmpty()
        if (settingsManager.getQwen3ForcedAlignerPath() != detectedPath) {
            settingsManager.setQwen3ForcedAlignerPath(detectedPath)
        }
        if (isQwen3Asr()) updateAsrModelUi()
    }

    private fun hasConfiguredQwen3ForcedAligner(): Boolean =
        Qwen3ForcedAlignerModelFiles.isConfigured(
            localFile(settingsManager.getQwen3ForcedAlignerPath()), context.filesDir
        )

    private fun isSenseVoiceNpu(): Boolean = importModel == AsrModelChoice.SENSEVOICE_NPU

    private fun isQwen3Asr(): Boolean = modelType == SettingsManager.ASR_MODEL_QWEN3_ASR

    private fun ensureQnnRuntimeAvailable(): Boolean {
        if (QnnRuntimeAvailability.isAvailable(context)) return true
        showMessageDialog(
            title = host.text(R.string.model_mgmt_asr_qnn_required_title),
            message = host.text(R.string.model_mgmt_asr_qnn_required_message),
            confirmLabel = host.text(R.string.model_mgmt_asr_open_download_page),
            dismissLabel = host.text(R.string.cancel),
            onConfirm = ::openQnnEditionReleases
        )
        return false
    }

    private fun openQnnEditionReleases() {
        host.sendEvent(
            ModelManagementEvent.OpenUrl(
                QnnRuntimeAvailability.QNN_EDITION_RELEASES_URL,
                failureMessage = host.text(R.string.model_mgmt_open_download_page_failed)
            )
        )
    }

    private fun currentModelDisplayName(): String = when (modelType) {
        SettingsManager.ASR_MODEL_SENSEVOICE -> "SenseVoice"
        SettingsManager.ASR_MODEL_HAAS -> modelRepository.haasModel.displayName
        SettingsManager.ASR_MODEL_PARAKEET_TDT -> "Parakeet TDT 0.6B v3"
        SettingsManager.ASR_MODEL_PARAKEET_CTC_JA -> host.text(R.string.model_mgmt_asr_name_parakeet_ctc_ja)
        SettingsManager.ASR_MODEL_QWEN3_ASR -> "Qwen3-ASR"
        SettingsManager.ASR_MODEL_FUNASR_NANO -> "Fun-ASR-Nano"
        else -> error("不支持的语音识别模型：$modelType")
    }

    fun refresh() {
        loadSavedSettings()
    }

    /** Called from ViewModel.onCleared(): the page is finishing for real. */
    fun dispose() {
        modelDownloadJob?.cancel()
        setDialog(null)
        pendingStorageAction = null
        pendingNotificationAction = null
    }

    private companion object {
        const val KEY_IMPORT_MODEL = "asr-import-model"
        const val KEY_WORK_ID = "asr-model-download-work-id"
    }
}
