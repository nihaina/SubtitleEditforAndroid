package com.subtitleedit

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.widget.Toast
import androidx.core.content.ContextCompat
import androidx.lifecycle.SavedStateHandle
import com.subtitleedit.feature.ui.LlmModelImportAction
import com.subtitleedit.feature.ui.LlmModelImportUiState
import com.subtitleedit.localllm.GemmaModelSelection
import com.subtitleedit.localllm.GemmaNpuModels
import com.subtitleedit.task.TaskStatus
import com.subtitleedit.util.ModelDownloader
import com.subtitleedit.util.PickedUriAccess
import com.subtitleedit.util.QnnRuntimeAvailability
import com.subtitleedit.util.SettingsManager
import com.subtitleedit.util.UriDisplayName
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.takeWhile
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.UUID

/** LLM file selection and download UI; inference is handled by the chat/translation backend. */
internal class LlmModelImportController(
    private val host: ModelImportHost,
    private val savedState: SavedStateHandle,
    private val onModelsChanged: () -> Unit = {}
) : ModelImportDialogState(host) {
    private val _state = MutableStateFlow(LlmModelImportUiState())
    val state: StateFlow<LlmModelImportUiState> = _state.asStateFlow()

    private val context: Context get() = host.app
    private val settings = SettingsManager.getInstance(host.app)
    private val deviceSoc = GemmaNpuModels.deviceSoc()
    private var downloadJob: Job? = null
    private var pendingStorageOption: String?
        get() = savedState[KEY_PENDING_STORAGE_OPTION]
        set(value) { savedState[KEY_PENDING_STORAGE_OPTION] = value }
    private var pendingNotificationOption: String?
        get() = savedState[KEY_PENDING_NOTIFICATION_OPTION]
        set(value) { savedState[KEY_PENDING_NOTIFICATION_OPTION] = value }
    private val notificationPermissionPreferences by lazy {
        context.getSharedPreferences("task_notifications", Context.MODE_PRIVATE)
    }
    private var workId: UUID?
        get() = savedState.get<String>(KEY_WORK_ID)?.let { runCatching { UUID.fromString(it) }.getOrNull() }
        set(value) { savedState[KEY_WORK_ID] = value?.toString() }
    private var workOptionId: String?
        get() = savedState[KEY_WORK_OPTION]
        set(value) { savedState[KEY_WORK_OPTION] = value }

    init {
        refresh()
        observeLlmModelDownload(enqueue = false)
    }

    fun refresh() {
        val path = settings.getLlmModelPath()
        _state.value = _state.value.copy(
            modelValue = settings.getLlmModelDisplayName(),
            useNpu = settings.isLlmNpuEnabled(),
            deviceSoc = deviceSoc,
            npuAvailable = GemmaNpuModels.available,
            hasModel = path.isNotBlank()
        )
    }

    private fun selectProvider(npu: Boolean) {
        if (!_state.value.actionsEnabled || npu == settings.isLlmNpuEnabled()) return
        if (npu && BuildConfig.FLAVOR != "qnn") {
            showMessageDialog(
                title = host.text(R.string.model_mgmt_asr_qnn_required_title),
                message = host.text(R.string.model_mgmt_asr_qnn_required_message),
                confirmLabel = host.text(R.string.model_mgmt_asr_open_download_page),
                dismissLabel = host.text(R.string.cancel),
                onConfirm = {
                    host.sendEvent(ModelManagementEvent.OpenUrl(
                        QnnRuntimeAvailability.QNN_EDITION_RELEASES_URL,
                        failureMessage = host.text(R.string.model_mgmt_open_download_page_failed)
                    ))
                },
            )
            return
        }
        if (npu && !GemmaNpuModels.available) {
            host.showToast(R.string.model_mgmt_llm_npu_device, deviceSoc ?: Build.MODEL, duration = Toast.LENGTH_LONG)
            return
        }
        _state.value = _state.value.copy(actionsEnabled = false)
        host.scope.launch {
            try {
                GemmaModelSelection.switchProvider(context, npu)
                refresh()
            } finally {
                _state.value = _state.value.copy(actionsEnabled = true)
            }
        }
    }

    fun onDocumentPicked(target: ModelPickTarget, uri: Uri) {
        if (target != ModelPickTarget.LLM_MODEL || !_state.value.actionsEnabled) return
        val npu = _state.value.useNpu
        _state.value = _state.value.copy(actionsEnabled = false)
        host.scope.launch {
            val job = coroutineContext[Job]
            val progress = if (npu) {
                val message = host.text(R.string.model_mgmt_llm_npu_verifying)
                showProgressDialog(message) { job?.cancel() }.also {
                    updateProgressDialog(it, ModelDownloader.Progress(message))
                }
            } else null
            try {
                val optionId = withContext(Dispatchers.IO) {
                    val name = displayName(uri)
                    require(name.endsWith(".litertlm", true)) { host.text(R.string.model_mgmt_llm_pick_litertlm) }
                    val size = context.contentResolver.openFileDescriptor(uri, "r")?.use { descriptor ->
                        check(descriptor.statSize != 0L) { host.text(R.string.model_mgmt_llm_model_empty) }
                        descriptor.statSize
                    } ?: error(host.text(R.string.model_mgmt_llm_model_unreadable))
                    val entry = if (npu) {
                        val expected = GemmaNpuModels.bySize(size, deviceSoc)
                        require(size < 0 || expected != null) { host.text(R.string.model_mgmt_llm_npu_invalid) }
                        if (expected != null) GemmaNpuModels.requireCompatible(expected, deviceSoc)
                        val digest = context.contentResolver.openInputStream(uri)?.use { input ->
                            var reported = 0L
                            GemmaNpuModels.digest(input) { bytes ->
                                ensureActive()
                                if (bytes - reported >= 32L * 1024 * 1024) {
                                    updateProgressDialog(requireNotNull(progress), ModelDownloader.Progress(
                                        host.text(R.string.model_mgmt_llm_npu_verifying), bytes, size
                                    ))
                                    reported = bytes
                                }
                            }
                        }
                        val verified = requireNotNull(GemmaNpuModels.byDigest(digest, deviceSoc)) {
                            host.text(R.string.model_mgmt_llm_npu_invalid)
                        }
                        GemmaNpuModels.requireCompatible(verified, deviceSoc)
                        verified
                    } else {
                        require(GemmaNpuModels.bySize(size, deviceSoc) == null && !GemmaNpuModels.hasFileName(name)) {
                            host.text(R.string.model_mgmt_llm_npu_switch_first)
                        }
                        null
                    }
                    PickedUriAccess.retainPermission(context, uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
                    entry?.option?.id
                }
                GemmaModelSelection.select(context, uri, npu, optionId)
                refresh()
                onModelsChanged()
                host.showToast(R.string.model_mgmt_llm_model_selected)
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                host.showToast(
                    R.string.model_mgmt_select_file_failed,
                    error.message ?: host.text(R.string.model_mgmt_llm_model_unreadable),
                    duration = Toast.LENGTH_LONG
                )
            } finally {
                progress?.let(::dismissProgressDialog)
                _state.value = _state.value.copy(actionsEnabled = true)
            }
        }
    }

    fun onAction(action: LlmModelImportAction) {
        when (action) {
            LlmModelImportAction.SelectCpu -> selectProvider(false)
            LlmModelImportAction.SelectNpu -> selectProvider(true)
            LlmModelImportAction.SelectModel -> host.sendEvent(
                ModelManagementEvent.PickDocument(ModelPickTarget.LLM_MODEL)
            )
            LlmModelImportAction.SelectDocument -> host.sendEvent(ModelManagementEvent.PickLlmDocument)
            LlmModelImportAction.DownloadModel -> showDownloadOptions()
            LlmModelImportAction.ResetModel -> confirmResetModel()
            LlmModelImportAction.Configure -> host.sendEvent(ModelManagementEvent.OpenLlmSettings)
            LlmModelImportAction.ShowGuide -> showModelGuide()
        }
    }

    private fun showModelGuide() {
        showMessageDialog(
            title = host.text(R.string.model_mgmt_llm_help_title),
            message = host.text(
                if (_state.value.useNpu) R.string.model_mgmt_llm_npu_help else R.string.model_mgmt_llm_help_gemma4
            ),
            confirmLabel = host.text(R.string.model_mgmt_ok)
        )
    }

    fun onStorageAccessResult() {
        val optionId = pendingStorageOption ?: return
        pendingStorageOption = null
        if (hasModelStorageAccess(context)) startModelDownload(optionId)
        else host.showToast(R.string.model_mgmt_storage_required_for_download, duration = Toast.LENGTH_LONG)
    }

    fun onStorageAccessUnavailable() {
        pendingStorageOption = null
        host.showToast(R.string.model_mgmt_storage_settings_unavailable, duration = Toast.LENGTH_LONG)
    }

    fun onNotificationPermissionResult(granted: Boolean) {
        val optionId = pendingNotificationOption ?: return
        pendingNotificationOption = null
        if (!granted) host.showToast(R.string.model_mgmt_notification_denied, duration = Toast.LENGTH_LONG)
        observeLlmModelDownload(optionId = optionId, enqueue = true)
    }

    private fun showDownloadOptions() {
        if (downloadJob?.isActive == true) return
        if (_state.value.useNpu) {
            val models = GemmaNpuModels.orderedFor(deviceSoc)
            val groups = buildMap {
                models.forEachIndexed { index, entry ->
                    if (entry.soc != models.getOrNull(index - 1)?.soc) {
                        put(index, if (entry.soc == deviceSoc) {
                            host.text(R.string.model_mgmt_llm_npu_this_device, entry.chipLabel)
                        } else entry.chipLabel)
                    }
                }
            }
            showOptionsDialog(
                title = host.text(R.string.model_mgmt_llm_npu_title),
                options = models.map { it.modelLabel },
                groupTitles = groups,
                details = models.map { it.option.sizeLabel },
            ) { index -> models.getOrNull(index)?.let { confirmDownload(it.option) } }
            return
        }
        val options = ModelDownloader.LLM_MODELS
        if (options.isEmpty()) return
        val labels = options.map { option ->
            host.text(R.string.model_mgmt_option_with_size, option.displayName, option.sizeLabel)
        }
        showOptionsDialog(host.text(R.string.model_mgmt_llm_download_title), labels) { index ->
            options.getOrNull(index)?.let(::confirmDownload)
        }
    }

    private fun confirmDownload(option: ModelDownloader.LlmModelOption) {
        val entry = GemmaNpuModels.byId(option.id)
        if (entry != null && entry.soc != deviceSoc) {
            host.showToast(
                R.string.model_mgmt_llm_npu_mismatch, deviceSoc ?: Build.MODEL, entry.soc, duration = Toast.LENGTH_LONG
            )
            return
        }
        val directory = "${ModelDownloader.modelsDirectory().path}/${ModelDownloader.LLM_DIRECTORY_NAME}"
        showMessageDialog(
            title = host.text(R.string.model_mgmt_llm_download_title),
            message = host.text(
                R.string.model_mgmt_llm_download_message,
                option.displayName,
                directory,
                option.sizeLabel
            ) + when {
                entry == null -> ""
                entry.experimental -> host.text(R.string.model_mgmt_llm_npu_experimental)
                else -> host.text(R.string.model_mgmt_llm_npu_download_note)
            },
            confirmLabel = host.text(R.string.model_mgmt_download_and_import),
            dismissLabel = host.text(R.string.cancel),
            onConfirm = { startModelDownload(option.id) }
        )
    }

    private fun startModelDownload(optionId: String) {
        if (downloadJob?.isActive == true) return
        if (!hasModelStorageAccess(context)) {
            pendingStorageOption = optionId
            host.requestStorageAccess(StorageAccessRequester.LLM_IMPORT)
            return
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) !=
            PackageManager.PERMISSION_GRANTED &&
            !notificationPermissionPreferences.getBoolean("requested", false)
        ) {
            pendingNotificationOption = optionId
            host.sendEvent(ModelManagementEvent.RequestNotificationPermission)
            return
        }
        observeLlmModelDownload(optionId = optionId, enqueue = true)
    }

    private fun observeLlmModelDownload(
        optionId: String? = workOptionId,
        enqueue: Boolean,
        retryWorkId: UUID? = null
    ) {
        if (downloadJob?.isActive == true) return
        if (!enqueue && optionId.isNullOrBlank()) return
        _state.value = _state.value.copy(actionsEnabled = false)
        downloadJob = host.scope.launch {
            var progressToken: Long? = null
            try {
                val scheduler = (host.app as SubtitleEditApplication).dependencies.taskWorkScheduler
                val resolvedOption = optionId ?: workOptionId
                    ?: error(host.text(R.string.model_mgmt_task_missing))
                workOptionId = resolvedOption
                val taskId = when {
                    retryWorkId != null -> scheduler.retryModelDownload(retryWorkId)
                    enqueue -> scheduler.enqueueLlmModelDownload(resolvedOption)
                    else -> scheduler.findActiveLlmModelDownload(resolvedOption, workId) ?: return@launch
                }
                workId = taskId
                progressToken = showProgressDialog(host.text(R.string.model_mgmt_llm_download_title)) {
                    host.scope.launch {
                        try {
                            scheduler.cancel(taskId)
                        } catch (error: CancellationException) {
                            throw error
                        } catch (error: Exception) {
                            host.showToast(
                                R.string.model_mgmt_cancel_download_failed,
                                error.message ?: host.text(R.string.model_mgmt_task_failed),
                                duration = Toast.LENGTH_LONG
                            )
                        }
                    }
                }
                scheduler.observeTask(taskId).takeWhile { taskState ->
                    if (taskState == null) {
                        workId = null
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
                            workId = null
                            workOptionId = null
                            refresh()
                            onModelsChanged()
                            host.showToast(R.string.model_mgmt_llm_downloaded, duration = Toast.LENGTH_LONG)
                            false
                        }
                        TaskStatus.FAILED -> {
                            showDownloadFailure(taskId, resolvedOption, taskState.errorMessage)
                            false
                        }
                        TaskStatus.CANCELLED -> {
                            workId = null
                            workOptionId = null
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
                    error.message ?: host.text(R.string.model_mgmt_task_failed),
                    duration = Toast.LENGTH_LONG
                )
            } finally {
                progressToken?.let(::dismissProgressDialog)
                downloadJob = null
                _state.value = _state.value.copy(actionsEnabled = true)
            }
        }
    }

    private fun showDownloadFailure(workId: UUID, optionId: String, error: String?) {
        showMessageDialog(
            title = host.text(R.string.model_mgmt_llm_download_failed),
            message = host.text(
                R.string.model_mgmt_download_retry_hint,
                error ?: host.text(R.string.model_mgmt_task_failed)
            ),
            confirmLabel = host.text(R.string.model_mgmt_retry),
            dismissLabel = host.text(R.string.model_mgmt_close),
            onConfirm = { startRetry(workId, optionId) },
            onDismiss = {
                this.workId = null
                workOptionId = null
            }
        )
    }

    /** Called from ViewModel.onCleared(): stop observers that capture the Activity host. */
    fun dispose() {
        downloadJob?.cancel()
        downloadJob = null
        setDialog(null)
        pendingStorageOption = null
        pendingNotificationOption = null
    }

    private fun startRetry(workId: UUID, optionId: String) {
        if (!hasModelStorageAccess(context)) {
            pendingStorageOption = optionId
            host.requestStorageAccess(StorageAccessRequester.LLM_IMPORT)
            return
        }
        observeLlmModelDownload(optionId = optionId, enqueue = false, retryWorkId = workId)
    }

    private fun confirmResetModel() {
        showMessageDialog(
            title = host.text(R.string.model_mgmt_reset_selection_title),
            message = host.text(R.string.model_mgmt_llm_reset_message),
            confirmLabel = host.text(R.string.model_mgmt_reset),
            dismissLabel = host.text(R.string.cancel),
            onConfirm = {
                host.scope.launch {
                    GemmaModelSelection.select(context, null)
                    refresh()
                    host.showToast(R.string.model_mgmt_llm_reset_done)
                }
            }
        )
    }

    private fun displayName(uri: Uri): String = UriDisplayName.of(
        context,
        uri,
        uri.lastPathSegment?.substringAfterLast('/') ?: host.text(R.string.model_mgmt_unknown_file)
    )

    private companion object {
        const val KEY_WORK_ID = "llm_model_download_work_id"
        const val KEY_WORK_OPTION = "llm_model_download_option"
        const val KEY_PENDING_STORAGE_OPTION = "llm_model_pending_storage_option"
        const val KEY_PENDING_NOTIFICATION_OPTION = "llm_model_pending_notification_option"
    }
}
