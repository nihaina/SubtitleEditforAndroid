package com.subtitleedit

import androidx.lifecycle.viewModelScope
import com.subtitleedit.feature.ui.BatchRenameDialogUi
import com.subtitleedit.feature.ui.MainActivityDialogUi
import com.subtitleedit.util.BatchRename
import com.subtitleedit.util.BatchRenameConflictResolver
import com.subtitleedit.util.SettingsManager
import java.io.File
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

internal class MainRenameController(private val host: MainActivity.FileTaskHost) {
    private val stateModel get() = host.model
    private val settings get() = SettingsManager.getInstance(host.application)
    private var pendingRenameFile: File? = null

    fun dismissPending() {
        pendingRenameFile = null
    }

    fun renameSelectedFile(displayedFiles: List<File>) {
        val files = host.selectedFiles()
        if (files.isEmpty()) return
        if (files.size == 1) {
            showRenameDialog(files.first())
        } else {
            // Number in the same order as the visible list, including search results.
            val selectedPaths = files.map { it.absolutePath }.toSet()
            val ordered = displayedFiles.filter { it.absolutePath in selectedPaths }
            val orderedPaths = ordered.mapTo(hashSetOf()) { it.absolutePath }
            val remaining = files.filterNot { it.absolutePath in orderedPaths }
            stateModel.batchRenameDialog = BatchRenameDialogUi(
                sources = ordered + remaining,
                history = settings.getBatchRenameHistory()
            )
        }
    }

    fun dismissBatchRename() {
        if (stateModel.batchRenameDialog?.running != true) stateModel.batchRenameDialog = null
    }

    fun changeBatchRenameOrder(sources: List<File>) {
        val dialog = stateModel.batchRenameDialog ?: return
        if (dialog.running || sources.size != dialog.sources.size ||
            sources.map { it.absolutePath }.toSet() != dialog.sources.map { it.absolutePath }.toSet()
        ) return
        stateModel.batchRenameDialog = dialog.copy(sources = sources, error = null)
    }

    fun deleteBatchRenameHistory(id: String) {
        val dialog = stateModel.batchRenameDialog ?: return
        if (dialog.running) return
        settings.removeBatchRenameHistory(id)
        stateModel.batchRenameDialog = dialog.copy(history = settings.getBatchRenameHistory())
    }

    fun confirmBatchRename(options: BatchRename.Options) {
        val dialog = stateModel.batchRenameDialog ?: return
        if (dialog.running) return
        stateModel.batchRenameDialog = dialog.copy(running = true, error = null)
        host.stopWatching()
        stateModel.viewModelScope.launch {
            val result = runCatching {
                withContext(Dispatchers.IO) {
                    val plan = resolveRenameConflicts(BatchRename.preview(dialog.sources, options))
                    ensureActive()
                    // Conflict prompts remain cancellable; finish or roll back once file changes start.
                    withContext(NonCancellable) { BatchRename.execute(plan) }
                }
            }
            result.fold(
                onSuccess = { count ->
                    val historySaved = runCatching {
                        settings.recordBatchRenameHistory(options)
                    }.isSuccess
                    stateModel.batchRenameDialog = null
                    stateModel.documentState.selectedPaths.clear()
                    host.refresh()
                    host.toast(host.application.getString(
                        if (historySaved) R.string.batch_rename_success else R.string.batch_rename_history_save_failed,
                        count
                    ))
                },
                onFailure = { error ->
                    stateModel.batchRenameDialog = dialog.copy(
                        error = if (error is CancellationException) null else {
                            host.application.getString(R.string.batch_rename_failed, error.message ?: host.application.getString(R.string.error))
                        }
                    )
                }
            )
            if (stateModel.documentState.selectedTopLevelItem == R.id.nav_directory) {
                stateModel.documentState.currentDirectory?.let(host::loadDirectory)
            }
        }
    }

    private suspend fun resolveRenameConflicts(
        entries: List<BatchRename.Entry>,
        strictNames: Boolean = true
    ): BatchRenameConflictResolver.Plan =
        BatchRenameConflictResolver.resolve(entries, strictNames) { conflict ->
            host.conflicts.awaitResolution(conflict)
        }

    fun showRenameDialog(file: File, initialName: String = file.name) {
        pendingRenameFile = file
        host.showDialog(MainActivityDialogUi.Rename(initialName))
    }

    fun confirmRename(rawName: String) {
        val file = pendingRenameFile ?: return
        host.dismissDialog()
        val newName = rawName.trim()
        when {
            newName.isEmpty() || newName == "." || newName == ".." || newName.contains('/') || newName.contains('\\') ->
                host.toast("文件名无效")
            newName == file.name -> Unit
            else -> {
                val target = File(file.parentFile, newName)
                stateModel.viewModelScope.launch {
                    val result = runCatching {
                        withContext(Dispatchers.IO) {
                            val plan = resolveRenameConflicts(listOf(BatchRename.Entry(file, target)), strictNames = false)
                            ensureActive()
                            withContext(NonCancellable) { BatchRename.execute(plan) }
                        }
                    }
                    result.fold(
                        onSuccess = { count ->
                            if (count > 0) {
                                if (stateModel.imagePreviewFile == file) host.closePreview()
                                host.exitSelection()
                                stateModel.documentState.currentDirectory?.let { host.loadDirectory(it) }
                                host.toast("已重命名")
                            }
                        },
                        onFailure = { error ->
                            if (error is CancellationException) {
                                if (file.exists()) host.reopenRename(file, newName)
                            } else {
                                host.toast(host.application.getString(R.string.batch_rename_failed, error.message ?: host.application.getString(R.string.error)))
                            }
                        }
                    )
                }
            }
        }
    }
}
