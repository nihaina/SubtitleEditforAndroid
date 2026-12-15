package com.subtitleedit

import androidx.appcompat.app.AppCompatActivity
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.mutableStateOf
import com.subtitleedit.ui.components.AppDialog
import com.subtitleedit.util.ArchiveManager
import com.subtitleedit.util.ArchiveProgressPolicy
import com.subtitleedit.util.FileUtils

/** Owns archive, compression, and copy progress dialog presentation. */
internal class ArchiveProgressDialogController(
    private val retained: MutableList<ProgressUi>? = null,
    private val activityProvider: () -> AppCompatActivity?
) {
    class ProgressUi internal constructor(
        val state: MutableState<ArchiveProgressDialogState>,
        private val blocking: Boolean
    ) {
        lateinit var dialog: ComposeDialogHandle
            internal set

        private var cancelAction: (() -> Unit)? = null

        @Composable
        fun Content() {
            val current = state.value
            if (blocking) {
                ArchiveBlockingProgressDialog(current.title, current.message)
            } else {
                ArchiveProgressDialog(current, onCancel = ::requestCancel)
            }
        }

        fun setCancelAction(action: () -> Unit) {
            cancelAction = action
        }

        fun requestCancel() {
            if (state.value.cancelEnabled) cancelAction?.invoke()
        }

        fun setCancelEnabled(enabled: Boolean) {
            state.value = state.value.copy(cancelEnabled = enabled)
        }

        fun setMessage(message: String) {
            state.value = state.value.copy(message = message)
        }

        fun showCancelling(message: String = "正在取消...") {
            state.value = state.value.copy(
                message = message,
                indeterminate = true,
                progress = null,
                percentLabel = null,
                leadingLabel = null,
                processedLabel = null,
                cancelEnabled = false
            )
        }
    }

    fun show(
        title: String,
        message: String,
        showCancel: Boolean = false,
        blocking: Boolean = false
    ): ProgressUi {
        val state = mutableStateOf(
            ArchiveProgressDialogState(
                title = title,
                message = message,
                showCancel = showCancel
            )
        )
        val progress = ProgressUi(state, blocking)
        if (retained != null) {
            // The current MainActivity composes these dialogs. Never keep its View in a job.
            progress.dialog = ComposeDialogHandle().apply {
                addOnDismissListener { retained.remove(progress) }
            }
            retained.add(progress)
        } else {
            val activity = activityProvider()
                ?: error("Archive progress UI is not attached to an Activity")
            progress.dialog = ComposeDialogHost.show(activity) { progress.Content() }
        }
        return progress
    }

    /** Runs a UI update against the currently attached Activity. */
    fun runOnUiThread(action: () -> Unit) {
        activityProvider()?.runOnUiThread(action)
    }

    fun updateArchive(
        progress: ProgressUi,
        phase: ArchiveManager.ProgressPhase,
        completed: Long,
        total: Long
    ) {
        runOnUiThread {
            if (!progress.dialog.isShowing || !progress.state.value.cancelEnabled) return@runOnUiThread
            val message = if (phase == ArchiveManager.ProgressPhase.EXTRACTING) {
                progress.state.value.currentFilePath?.let { "正在解压 $it" }
                    ?: ArchiveProgressPolicy.phaseLabel(phase)
            } else {
                ArchiveProgressPolicy.phaseLabel(phase)
            }
            if (total > 0L) {
                val ratio = completed.coerceIn(0L, total).toDouble() / total.toDouble()
                val percent = (ratio * 100.0).toInt().coerceIn(0, 100)
                val label = if (phase == ArchiveManager.ProgressPhase.SCANNING) {
                    "$percent% · 已检查 $completed / $total 项"
                } else {
                    "$percent% · 已处理 ${FileUtils.formatFileSize(completed)} / ${FileUtils.formatFileSize(total)}"
                }
                progress.state.value = progress.state.value.copy(
                    message = message,
                    indeterminate = false,
                    progress = ratio.toFloat(),
                    percentLabel = label
                )
            } else {
                val label = if (phase != ArchiveManager.ProgressPhase.SCANNING) {
                    if (completed > 0L) "已处理 ${FileUtils.formatFileSize(completed)}" else "正在读取..."
                } else {
                    null
                }
                progress.state.value = progress.state.value.copy(
                    message = message,
                    indeterminate = true,
                    progress = null,
                    percentLabel = label
                )
            }
        }
    }

    fun updateExtractionFile(progress: ProgressUi, path: String) {
        runOnUiThread {
            if (!progress.dialog.isShowing || !progress.state.value.cancelEnabled) return@runOnUiThread
            progress.state.value = progress.state.value.copy(
                currentFilePath = path,
                message = "正在解压 $path"
            )
        }
    }

    fun updateCompression(
        progress: ProgressUi,
        compressionProgress: ArchiveManager.CompressionProgress
    ) {
        runOnUiThread {
            if (!progress.dialog.isShowing) return@runOnUiThread
            val percent = compressionProgress.percent
            val oldState = progress.state.value
            progress.state.value = oldState.copy(
                leadingLabel = "已生成 ${FileUtils.formatFileSize(compressionProgress.generatedBytes)}",
                processedLabel = if (compressionProgress.sourceBytes > 0L) {
                    "已处理 ${FileUtils.formatFileSize(compressionProgress.processedBytes)} / " +
                        FileUtils.formatFileSize(compressionProgress.sourceBytes)
                } else {
                    null
                },
                message = compressionProgress.currentFileName ?: oldState.message,
                indeterminate = percent == null,
                progress = percent?.coerceIn(0, 100)?.div(100f),
                percentLabel = percent?.let { "$it%" }
            )
        }
    }

    fun updateFileCopy(progress: ProgressUi, message: String, completed: Long, total: Long) {
        runOnUiThread {
            if (!progress.dialog.isShowing || !progress.state.value.cancelEnabled) return@runOnUiThread
            if (total > 0L) {
                val ratio = completed.coerceIn(0L, total).toDouble() / total.toDouble()
                progress.state.value = progress.state.value.copy(
                    message = message,
                    indeterminate = false,
                    progress = ratio.toFloat(),
                    percentLabel = "${FileUtils.formatFileSize(completed)} / ${FileUtils.formatFileSize(total)}"
                )
            } else {
                progress.state.value = progress.state.value.copy(
                    message = message,
                    indeterminate = true,
                    progress = null,
                    percentLabel = null
                )
            }
        }
    }

    fun updateFileDeletion(progress: ProgressUi, message: String, completed: Long, total: Long) {
        runOnUiThread {
            if (!progress.dialog.isShowing || !progress.state.value.cancelEnabled) return@runOnUiThread
            if (total > 0L) {
                val ratio = completed.coerceIn(0L, total).toDouble() / total.toDouble()
                val percent = (ratio * 100.0).toInt().coerceIn(0, 100)
                progress.state.value = progress.state.value.copy(
                    message = message,
                    indeterminate = false,
                    progress = ratio.toFloat(),
                    percentLabel = "$percent% · 进度：$completed / $total"
                )
            } else {
                progress.state.value = progress.state.value.copy(
                    message = message,
                    indeterminate = true,
                    progress = null,
                    percentLabel = null
                )
            }
        }
    }

    fun showError(title: String, error: Throwable) {
        val message = error.message ?: "未知错误"
        val activity = activityProvider() ?: return
        ComposeDialogHost.show(activity) { dialog ->
            AppDialog(
                onDismissRequest = dialog::dismiss,
                title = { Text(title) },
                text = { Text(message) },
                confirmButton = {
                    TextButton(onClick = dialog::dismiss) {
                        Text("确定")
                    }
                }
            )
        }
    }
}

internal data class ArchiveProgressDialogState(
    val title: String,
    val message: String,
    val currentFilePath: String? = null,
    val indeterminate: Boolean = true,
    val progress: Float? = null,
    val percentLabel: String? = null,
    val leadingLabel: String? = null,
    val processedLabel: String? = null,
    val showCancel: Boolean = false,
    val cancelEnabled: Boolean = true
)
