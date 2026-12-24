package com.subtitleedit

import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import com.subtitleedit.editor.EditorMediaType
import com.subtitleedit.util.FileUtils
import com.subtitleedit.util.SettingsManager
import java.io.File
import kotlin.coroutines.resume
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext

/** Keep the explicitly opened file and ask only about its companion. */
internal class MediaOpenController(
    private val activity: AppCompatActivity,
    private val openEditor: (File, EditorMediaType, File?) -> Unit
) {
    private var openJob: Job? = null

    fun open(file: File) {
        openJob?.cancel()
        openJob = activity.lifecycleScope.launch {
            val type = EditorMediaType.fromFile(file)
            val match = activity.chooseMatchingFile(file, type)
            if (!type.hasPlayableMedia && match != null) {
                openEditor(match, EditorMediaType.fromFile(match), file)
            } else {
                openEditor(file, type, match)
            }
        }
    }
}

internal suspend fun AppCompatActivity.chooseMatchingFile(file: File, type: EditorMediaType): File? {
    val includeVideo = !type.hasPlayableMedia && SettingsManager.getInstance(this).editorGeneral.autoOpenVideo
    val matches = withContext(Dispatchers.IO) {
        if (type.hasPlayableMedia) FileUtils.getPossibleSubtitleFiles(file)
        else FileUtils.getPossibleMediaFiles(file, includeVideo = includeVideo)
    }
    if (matches.size <= 1) return matches.firstOrNull()

    val fileNames = withContext(Dispatchers.IO) {
        matches.map { "${it.name}  (${FileUtils.formatFileSize(it.length())})" }
    }
    val sourceLabel = when (type) {
        EditorMediaType.AUDIO -> "音频"
        EditorMediaType.VIDEO -> "视频"
        EditorMediaType.SUBTITLE_ONLY -> "字幕"
    }
    return suspendCancellableCoroutine { continuation ->
        val handle = ComposeDialogHost.show(this) { dialog ->
            MatchingFilePickerDialog(
                sourceLabel = sourceLabel,
                sourceFileName = file.name,
                targetLabel = when {
                    type.hasPlayableMedia -> "字幕"
                    includeVideo -> "音视频"
                    else -> "音频"
                },
                fileNames = fileNames,
                onDismiss = { continuation.cancel() },
                onSelect = { which ->
                    dialog.dismiss()
                    if (continuation.isActive) continuation.resume(matches[which])
                }
            )
        }
        continuation.invokeOnCancellation { handle.dismiss() }
    }
}
