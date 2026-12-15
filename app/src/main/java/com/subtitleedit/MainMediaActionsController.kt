package com.subtitleedit

import android.content.Intent
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.viewModelScope
import com.subtitleedit.feature.ui.MainActivityDialogUi
import com.subtitleedit.ui.settings.SettingsCacheItem
import com.subtitleedit.util.FileTypePolicy
import com.subtitleedit.util.FileUtils
import com.subtitleedit.util.MediaCacheCleaner
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

internal fun isAudioOrVideoFile(file: File): Boolean = file.isFile &&
    (FileUtils.isAudioFile(file) || FileTypePolicy.isVideo(file))

internal class MainMediaActionsController(private val host: MainActivity.FileTaskHost) {
    private val stateModel get() = host.model
    var mediaProcessingSelection by mutableStateOf<MediaProcessingSelection?>(null)

    fun dismissPending() {
        stateModel.pendingMediaCacheFiles = null
    }

    fun showSelectedMediaCacheDialog() {
        val mediaFiles = host.selectedFiles().filter(::isAudioOrVideoFile)
        if (mediaFiles.isEmpty()) return
        stateModel.pendingMediaCacheFiles = mediaFiles
        stateModel.viewModelScope.launch {
            val cacheStats = withContext(Dispatchers.IO) {
                MediaCacheCleaner.statsForMedia(mediaFiles, host.application.cacheDir)
            }
            val items = MediaCacheCleaner.Kind.values().map { kind ->
                val stats = cacheStats.getValue(kind)
                val labelRes = when (kind) {
                    MediaCacheCleaner.Kind.WAVEFORM -> R.string.settings_cache_waveform_label
                    MediaCacheCleaner.Kind.SPECTROGRAM -> R.string.settings_cache_spectrogram_label
                    MediaCacheCleaner.Kind.QUICK_TRANSCRIBE -> R.string.settings_cache_quick_transcribe_label
                }
                val emptyRes = when (kind) {
                    MediaCacheCleaner.Kind.WAVEFORM -> R.string.settings_cache_waveform_empty
                    MediaCacheCleaner.Kind.SPECTROGRAM -> R.string.settings_cache_spectrogram_empty
                    MediaCacheCleaner.Kind.QUICK_TRANSCRIBE -> R.string.settings_cache_quick_transcribe_empty
                }
                val label = host.application.getString(labelRes)
                SettingsCacheItem(
                    key = kind.key,
                    label = label,
                    sizeBytes = stats.sizeBytes,
                    emptyMessage = host.application.getString(emptyRes),
                    confirmationMessage = host.application.getString(
                        R.string.file_manager_cache_confirm,
                        mediaFiles.size,
                        label,
                        formatCacheSize(stats.sizeBytes)
                    ),
                    fileCount = stats.fileCount
                )
            }
            if (stateModel.pendingMediaCacheFiles === mediaFiles && !host.hasDialog()) {
                host.showDialog(MainActivityDialogUi.CacheSelection(items))
            }
        }
    }

    fun confirmSelectedMediaCacheClear(item: SettingsCacheItem) {
        if (item.fileCount <= 0) {
            host.dismissDialog()
            host.toast(item.emptyMessage)
        } else {
            host.showDialog(MainActivityDialogUi.CacheConfirmation(item))
        }
    }

    fun clearSelectedMediaCache(item: SettingsCacheItem) {
        val mediaFiles = stateModel.pendingMediaCacheFiles ?: host.selectedFiles().filter(::isAudioOrVideoFile)
        host.dismissDialog()
        val kind = MediaCacheCleaner.Kind.fromKey(item.key) ?: return
        stateModel.viewModelScope.launch {
            val result = withContext(Dispatchers.IO) {
                MediaCacheCleaner.clearForMedia(
                    mediaFiles = mediaFiles,
                    kinds = listOf(kind),
                    appCacheDir = host.application.cacheDir
                )
            }
            val kindLabel = item.label.removeSuffix("缓存")
            host.toast(host.application.getString(R.string.settings_cache_cleared, result.fileCount, kindLabel))
        }
    }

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

    private fun formatCacheSize(bytes: Long): String = when {
        bytes < 1024L -> "$bytes B"
        bytes < 1024L * 1024 -> "${"%.1f".format(java.util.Locale.getDefault(), bytes / 1024.0)} KB"
        else -> "${"%.2f".format(java.util.Locale.getDefault(), bytes / 1024.0 / 1024.0)} MB"
    }
}
