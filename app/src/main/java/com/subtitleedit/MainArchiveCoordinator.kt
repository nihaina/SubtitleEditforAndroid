package com.subtitleedit

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.viewModelScope
import com.subtitleedit.feature.ui.ArchiveCreateSubmission
import com.subtitleedit.feature.ui.ArchiveCreationDialogUi
import com.subtitleedit.feature.ui.ArchiveFormatOptionUi
import com.subtitleedit.feature.ui.ArchiveSplitOptionUi
import com.subtitleedit.feature.ui.MainActivityDialogUi
import com.subtitleedit.repository.ArchiveRepository
import com.subtitleedit.util.ArchiveActionUiPolicy
import com.subtitleedit.util.ArchiveActionUiPolicy.ArchiveAction
import com.subtitleedit.util.ArchiveErrorPolicy
import com.subtitleedit.util.ArchiveManager
import com.subtitleedit.util.ArchiveNamePolicy
import com.subtitleedit.util.ArchivePasswordVault
import com.subtitleedit.util.ArchivePreviewCache
import com.subtitleedit.util.FileUtils
import java.io.File
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** 组织创建、预览、测试与解压流程；压缩包的读写仍由现有 runner 和 repository 完成。 */
internal class MainArchiveCoordinator(
    private val host: MainActivity.FileTaskHost,
    private val archiveRepository: ArchiveRepository,
) {
    private val stateModel get() = host.model
    private val archivePasswordDialogController = ArchivePasswordDialogController(host::activity, host::toast)
    private val archiveActionDialogController = ArchiveActionDialogController(host::activity)
    private val archiveCompressionController = ArchiveCompressionController(
        scope = stateModel.viewModelScope,
        repository = archiveRepository,
        progressController = host.progress,
        onExitSelection = host::exitSelection,
        onRefreshDirectory = host::loadDirectory,
        onToast = host::toast,
        onError = ::showOperationError,
        onDeleteFailures = { output, count ->
            host.showDialog(MainActivityDialogUi.Message(
                title = "压缩已完成",
                message = "${output.name} 已创建，但有 $count 个源文件无法删除。"
            ))
        }
    )
    private val archiveExtractionRunner = ArchiveExtractionRunner(
        scope = stateModel.viewModelScope, repository = archiveRepository, progressController = host.progress
    )
    private val archiveTestRunner = ArchiveTestRunner(
        scope = stateModel.viewModelScope, repository = archiveRepository, progressController = host.progress
    )

    var archiveCreationDialog by mutableStateOf<ArchiveCreationDialogUi?>(null)
        private set
    private var pendingArchiveDraft: PendingArchiveDraft? = null
    private data class PendingArchiveDraft(val sources: List<File>, val outputDirectory: File)

    fun showCreateArchiveDialog() {
        val sources = host.selectedFiles()
        val outputDirectory = stateModel.documentState.currentDirectory ?: return
        if (sources.isEmpty()) return

        val formats = listOf(
            ArchiveManager.CreateFormat.ZIP,
            ArchiveManager.CreateFormat.SEVEN_Z,
            ArchiveManager.CreateFormat.TAR
        )
        val splitOptions = listOf(
            ArchiveSplitOptionUi("不分卷", null),
            ArchiveSplitOptionUi("10 MB", 10L * 1024 * 1024),
            ArchiveSplitOptionUi("50 MB", 50L * 1024 * 1024),
            ArchiveSplitOptionUi("100 MB", 100L * 1024 * 1024),
            ArchiveSplitOptionUi("500 MB", 500L * 1024 * 1024)
        )
        pendingArchiveDraft = PendingArchiveDraft(sources, outputDirectory)
        archiveCreationDialog = ArchiveCreationDialogUi(
            initialName = ArchiveNamePolicy.defaultName(sources),
            formats = formats.map { format ->
                ArchiveFormatOptionUi(
                    format = format,
                    compressionMethods = archiveRepository.compressionMethods(format),
                    encryptionMethods = archiveRepository.encryptionMethods(format)
                )
            },
            splitOptions = splitOptions
        )
    }

    fun dismissCreateArchiveDialog() {
        archiveCreationDialog = null
        pendingArchiveDraft = null
    }

    fun submitArchiveCreation(submission: ArchiveCreateSubmission): String? {
        val draft = pendingArchiveDraft ?: return "压缩文件信息已失效"
        val baseName = ArchiveNamePolicy.stripExtension(submission.name.trim())
        if (!ArchiveNamePolicy.isValidName(baseName)) return "请输入有效名称"
        val extension = archiveRepository.outputExtension(submission.format, submission.method)
        val output = File(draft.outputDirectory, "$baseName.$extension")
        if (output.exists()) return "同名压缩包已存在"

        pendingArchiveDraft = null
        archiveCreationDialog = null
        archiveCompressionController.create(
            sources = draft.sources,
            output = output,
            format = submission.format,
            method = submission.method,
            password = submission.password,
            encryptionMethod = submission.encryptionMethod,
            splitSizeBytes = submission.splitSizeBytes,
            deleteSources = submission.deleteSources
        )
        return null
    }

    fun loadArchivePasswords(): List<String>? = runCatching {
        ArchivePasswordVault(host.application).getPasswords()
    }.onFailure {
        host.toast("无法读取密码本")
    }.getOrNull()

    fun saveArchivePassword(password: String) {
        if (password.isEmpty()) {
            host.toast("请先输入密码")
            return
        }
        runCatching { ArchivePasswordVault(host.application).savePassword(password) }
            .onSuccess { host.toast("密码已保存") }
            .onFailure { host.toast("密码保存失败") }
    }

    fun clearArchivePasswordBook() {
        runCatching { ArchivePasswordVault(host.application).clear() }
            .onSuccess { host.toast("密码本已清空") }
            .onFailure { host.toast("密码本清空失败") }
    }


    fun showArchiveActions(archive: File) = archiveActionDialogController.showActions(
        archive = archive,
        onAction = { action -> runArchiveAction(archive, action) },
        onExtractToDestination = { startExtractDestinationSelection(archive) }
    )

    private fun runArchiveAction(
        archive: File,
        action: ArchiveAction,
        password: String? = null
    ) {
        if (host.activity() == null) return
        if (action == ArchiveAction.EXTRACT_CURRENT) {
            prepareArchiveExtraction(
                archive = archive,
                destination = archive.parentFile ?: error("找不到目标目录"),
                password = password,
                onCompleted = { archive.parentFile?.let(host::loadDirectory) }
            )
            return
        }
        if (action == ArchiveAction.TEST) {
            archiveTestRunner.run(
                archive = archive,
                password = password,
                onCompleted = { tested ->
                    host.showDialog(MainActivityDialogUi.Message(
                        title = "解压测试通过",
                        message = "压缩包完整可读。\n\n条目：${tested.entryCount}\n解压大小：${FileUtils.formatFileSize(tested.totalBytes)}"
                    ))
                },
                onCancelled = { host.toast("已取消压缩包测试") },
                onFailure = { error -> handleActionError(archive, action, password != null, error) }
            )
            return
        }
        val progress = host.progress.show(
            ArchiveActionUiPolicy.progressTitle(action), archive.name, blocking = true
        )
        stateModel.viewModelScope.launch {
            val passwordChars = password?.toCharArray()
            val result = try {
                withContext(Dispatchers.IO) {
                    runCatching {
                        val entries = archiveRepository.listEntries(archive, passwordChars)
                        ArchivePreviewCache.write(host.application, entries)
                    }
                }
            } finally {
                passwordChars?.fill('\u0000')
                progress.dialog.dismiss()
            }
            result.onSuccess { preview ->
                host.activity()?.let { current ->
                    current.startActivity(ArchivePreviewActivity.createIntent(current, archive.name, preview))
                }
            }.onFailure { error ->
                if (error is CancellationException) throw error
                handleActionError(archive, action, password != null, error)
            }
        }
    }

    private fun handleActionError(archive: File, action: ArchiveAction, hasPassword: Boolean, error: Throwable) {
        if (ArchiveErrorPolicy.needsPassword(archive, error, hasPassword)) {
            showArchivePasswordDialog(archive, { entered -> runArchiveAction(archive, action, entered) })
        } else {
            showOperationError("操作失败", error)
        }
    }

    private fun startExtractDestinationSelection(archive: File) {
        stateModel.documentState.selectedPaths.clear()
        stateModel.documentState.pendingArchiveFile = archive
        stateModel.documentState.pendingFileOperation = FileOperation.EXTRACT
        host.refresh()
    }

    fun extractArchive(archive: File, destination: File) {
        prepareArchiveExtraction(
            archive = archive,
            destination = destination,
            onCompleted = {
                host.exitSelection()
                host.loadDirectory(destination)
            },
            onCancelled = host::exitSelection
        )
    }

    private fun prepareArchiveExtraction(
        archive: File,
        destination: File,
        password: String? = null,
        onCompleted: () -> Unit,
        onCancelled: () -> Unit = {}
    ) {
        if (host.activity() == null) {
            onCancelled()
            return
        }
        archiveExtractionRunner.run(
            archive = archive,
            destination = destination,
            password = password,
            conflictPolicy = ArchiveManager.ConflictPolicy.FAIL,
            conflictPolicies = emptyMap(),
            onCompleted = {
                showExtractionCompleted(it)
                onCompleted()
            },
            onCancelled = onCancelled,
            onConflict = host.conflicts::awaitResolution,
            onFailure = { error ->
                when {
                    ArchiveErrorPolicy.isCancelled(error) -> onCancelled()
                    ArchiveErrorPolicy.needsPassword(archive, error, password != null) ->
                        showArchivePasswordDialog(archive, { entered ->
                            prepareArchiveExtraction(archive, destination, entered, onCompleted, onCancelled)
                        }, onCancelled)
                    else -> {
                        onCancelled()
                        showOperationError("解压失败", error)
                    }
                }
            }
        )
    }

    private fun showExtractionCompleted(result: ArchiveManager.ExtractResult) {
        if (host.activity() == null) return
        val message = if (result.skippedCount > 0) {
            "解压完成：${result.entryCount} 项，跳过 ${result.skippedCount} 项"
        } else {
            "解压完成：${result.entryCount} 项"
        }
        host.toast(message)
    }

    private fun showArchivePasswordDialog(
        archive: File,
        onPassword: (String) -> Unit,
        onCancelled: () -> Unit = {}
    ) {
        if (host.activity() == null) {
            onCancelled()
            return
        }
        archivePasswordDialogController.showPasswordDialog(archive, onPassword, onCancelled)
    }

    private fun showOperationError(title: String, error: Throwable) {
        if (host.activity() != null) host.progress.showError(title, error)
    }
}
