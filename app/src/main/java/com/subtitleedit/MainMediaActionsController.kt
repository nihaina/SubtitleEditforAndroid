package com.subtitleedit

import android.content.Intent
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.subtitleedit.util.FileTypePolicy
import com.subtitleedit.util.FileUtils
import java.io.File

internal fun isAudioOrVideoFile(file: File): Boolean = file.isFile &&
    (FileUtils.isAudioFile(file) || FileTypePolicy.isVideo(file))

internal class MainMediaActionsController(private val host: MainActivity.FileTaskHost) {
    private val stateModel get() = host.model
    var mediaProcessingSelection by mutableStateOf<MediaProcessingSelection?>(null)

    fun editSelectedMediaTags() {
        val files = host.selectedFiles()
        if (files.size != stateModel.documentState.selectedPaths.size) return
        val selection = MediaTagFileSelectionPolicy.fromFiles(files, ::isAudioOrVideoFile) ?: return
        host.activity()?.startActivity(Intent(host.application, MediaTagEditorActivity::class.java).apply {
            putStringArrayListExtra(MediaTagEditorActivity.EXTRA_FILE_PATHS, ArrayList(selection.mediaFiles.map { it.absolutePath }))
            selection.coverFile?.let { putExtra(MediaTagEditorActivity.EXTRA_COVER_PATH, it.absolutePath) }
        })
    }

    fun processSelectedMedia() {
        val files = host.selectedFiles()
        if (files.size != stateModel.documentState.selectedPaths.size) return
        mediaProcessingSelection = MediaProcessingSelectionPolicy.fromFiles(files, ::isAudioOrVideoFile)
    }

    fun openSelectedMediaProcessingPage(page: MediaProcessingPage) {
        val pending = mediaProcessingSelection ?: return
        // Recheck the snapshot in case a selected file disappeared while the chooser was open.
        val selection = MediaProcessingSelectionPolicy.fromFiles(pending.files, ::isAudioOrVideoFile)
        mediaProcessingSelection = null
        if (selection == null || !selection.supports(page)) return
        val media = if (page == MediaProcessingPage.CONVERT) {
            requireNotNull(selection.conversion).mediaFiles
        } else requireNotNull(selection.muxFiles)
        val subtitles = if (page == MediaProcessingPage.CONVERT) selection.conversion?.subtitleFiles.orEmpty() else emptyList()
        host.activity()?.startActivity(Intent(host.application, MediaConvertActivity::class.java).apply {
            putExtra(MediaConvertActivity.EXTRA_PAGE, page.name)
            putStringArrayListExtra(MediaConvertActivity.EXTRA_FILE_PATHS,
                ArrayList(media.map { it.absolutePath }))
            putStringArrayListExtra(MediaConvertActivity.EXTRA_SUBTITLE_PATHS,
                ArrayList(subtitles.map { it.absolutePath }))
        })
    }
}
