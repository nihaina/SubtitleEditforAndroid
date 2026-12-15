package com.subtitleedit

import androidx.lifecycle.viewModelScope
import com.subtitleedit.feature.ui.MainActivityDialogUi
import com.subtitleedit.library.MediaLibraryRepository
import com.subtitleedit.player.PlayerLibraryWriter
import com.subtitleedit.util.FileDeletionManager
import com.subtitleedit.util.MediaCacheCleaner
import com.subtitleedit.util.walkDirectoryEntries
import java.io.File
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

internal class MainFileDeletionController(private val host: MainActivity.FileTaskHost) {
    private val stateModel get() = host.model
    private var pendingDeleteFiles: List<File>? = null
    private var pendingMediaDeleteSuccess: (() -> Unit)? = null

    fun dismissPending() {
        pendingDeleteFiles = null
        pendingMediaDeleteSuccess = null
    }

    fun confirmDeleteMediaFiles(paths: List<String>, onSuccess: () -> Unit) {
        confirmDeleteFiles(paths.distinct().map(::File).filter(::isAudioOrVideoFile), onSuccess)
    }

    fun confirmDeleteFiles(files: List<File>, onSuccess: (() -> Unit)? = null) {
        if (files.isEmpty()) return
        pendingDeleteFiles = files
        pendingMediaDeleteSuccess = onSuccess
        host.showDialog(MainActivityDialogUi.DeleteConfirmation(files.size))
    }

    fun deleteConfirmedSelection() {
        val files = pendingDeleteFiles ?: return
        val mediaSuccess = pendingMediaDeleteSuccess
        host.dismissDialog()
        val player = host.player
        val suspendedPlayer = player != null && !player.outputSuspended.value &&
            files.any { it.path == player.state.value.currentTrack?.path }
        if (suspendedPlayer) player.suspendOutput()
        val progress = host.progress.show(
            title = "正在删除",
            message = "正在准备删除...",
            showCancel = true
        )
        val cancelledByUser = AtomicBoolean(false)
        val deletionJob = stateModel.viewModelScope.launch {
            try {
                val result = withContext(Dispatchers.IO) {
                    val worker = kotlin.coroutines.coroutineContext
                    val cacheSnapshots = linkedMapOf<File, MediaCacheCleaner.CacheSnapshot>()
                    try {
                        files.forEach { file ->
                            worker.ensureActive()
                            val mediaFiles = when {
                                isAudioOrVideoFile(file) -> sequenceOf(file)
                                file.isDirectory -> file.walkDirectoryEntries(requireComplete = true)
                                    .onEach { worker.ensureActive() }
                                    .filter(::isAudioOrVideoFile)
                                else -> emptySequence()
                            }
                            mediaFiles.forEach { mediaFile ->
                                worker.ensureActive()
                                cacheSnapshots[mediaFile] = MediaCacheCleaner.snapshotForMedia(
                                    mediaFiles = listOf(mediaFile),
                                    kinds = MediaCacheCleaner.Kind.values().asList(),
                                    appCacheDir = host.application.cacheDir
                                )
                            }
                        }
                        FileDeletionManager.delete(files) { message, completed, total ->
                            if (!cancelledByUser.get()) host.progress.updateFileDeletion(progress, message, completed, total)
                        }
                    } finally {
                        // Preserve caches for surviving media in a partially deleted directory.
                        cacheSnapshots.forEach { (source, snapshot) ->
                            if (!source.exists()) MediaCacheCleaner.clear(snapshot)
                        }
                    }
                }
                if (result.allDeleted) {
                    mediaSuccess?.invoke()
                    host.toast("已删除")
                } else {
                    host.toast("删除失败")
                }
            } catch (error: CancellationException) {
                if (!cancelledByUser.get()) throw error
                host.toast("已取消删除")
            } catch (error: Throwable) {
                host.toast("删除失败：${error.message ?: "未知错误"}")
            } finally {
                progress.dialog.dismiss()
                val removed = files.filterNot { it.exists() }.mapTo(hashSetOf()) { it.absolutePath }
                if (stateModel.imagePreviewFile?.absolutePath?.let(removed::contains) == true) host.closePreview()
                stateModel.mediaSelection.removePaths(removed)
                host.player?.removeQueueTracks(removed)
                if (suspendedPlayer) player.resumeOutput()
                if (removed.isNotEmpty()) PlayerLibraryWriter.submit {
                    MediaLibraryRepository.getInstance(host.application).updateObservedPaths(removed)
                }
                host.exitSelection()
                stateModel.documentState.currentDirectory?.let(host::loadDirectory)
            }
        }
        progress.setCancelAction {
            progress.showCancelling()
            cancelledByUser.set(true)
            deletionJob.cancel(CancellationException("用户取消删除"))
        }
    }
}
