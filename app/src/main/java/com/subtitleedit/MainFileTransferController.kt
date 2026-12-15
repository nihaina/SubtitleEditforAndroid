package com.subtitleedit

import androidx.lifecycle.viewModelScope
import com.subtitleedit.util.FileTransferManager
import java.io.File
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

internal class MainFileTransferController(private val host: MainActivity.FileTaskHost) {
    private val stateModel get() = host.model

    fun execute(operation: FileOperation, sources: List<File>, destination: File) {
        if (operation == FileOperation.MOVE) {
            // 移动使用文件系统的重命名操作，启动后立即退出选择模式。
            host.exitSelection()
            stateModel.viewModelScope.launch {
                val result = withContext(Dispatchers.IO) {
                    runCatching {
                        FileTransferManager.validateMove(sources, destination)
                        sources.forEach { source -> FileTransferManager.move(source, destination) }
                    }
                }
                result.onSuccess {
                    host.toast("已移动")
                    host.loadDirectory(destination)
                }.onFailure { error ->
                    host.toast("移动失败：${error.message ?: "未知错误"}")
                    host.loadDirectory(destination)
                }
            }
            return
        }

        if (stateModel.fileCopyJob != null) return
        val progress = host.progress.show(
            title = "正在复制",
            message = "正在准备复制...",
            showCancel = true
        )
        val cancelledByUser = AtomicBoolean(false)
        val copyJob = stateModel.viewModelScope.launch(start = CoroutineStart.LAZY) {
            try {
                withContext(Dispatchers.IO) {
                    FileTransferManager.copy(
                        sources = sources,
                        destination = destination,
                        onConflict = { conflict ->
                            try {
                                host.conflicts.awaitResolution(conflict)
                            } catch (error: CancellationException) {
                                cancelledByUser.set(true)
                                throw error
                            }
                        },
                        onProgress = { message, completed, total ->
                            host.progress.updateFileCopy(progress, message, completed, total)
                        }
                    )
                }
                host.exitSelection()
                host.loadDirectory(destination)
                host.toast("已复制")
            } catch (error: CancellationException) {
                if (!cancelledByUser.get()) throw error
                host.exitSelection()
                host.loadDirectory(destination)
                host.toast("已取消复制")
            } catch (error: Throwable) {
                host.toast("复制失败：${error.message ?: "未知错误"}")
            } finally {
                progress.dialog.dismiss()
                stateModel.fileCopyJob = null
            }
        }
        stateModel.fileCopyJob = copyJob
        progress.setCancelAction {
            progress.setCancelEnabled(false)
            progress.showCancelling()
            cancelledByUser.set(true)
            copyJob.cancel(CancellationException("用户取消复制"))
        }
        copyJob.start()
    }
}
