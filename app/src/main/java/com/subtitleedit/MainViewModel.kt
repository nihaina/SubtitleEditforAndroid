package com.subtitleedit

import androidx.lifecycle.ViewModel
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.subtitleedit.feature.ui.BatchRenameDialogUi
import com.subtitleedit.model.FileSortDirection
import com.subtitleedit.model.FileSortField
import com.subtitleedit.model.FileBrowserViewMode
import com.subtitleedit.util.SharedFileCache
import java.io.File
import kotlinx.coroutines.Job

internal enum class FileOperation { COPY, MOVE, EXTRACT }

internal data class DirectoryScrollPosition(
    val firstVisiblePath: String?,
    val firstVisibleIndex: Int,
    val offset: Int,
    val viewMode: FileBrowserViewMode? = null
)

internal class MainViewModel : ViewModel() {
    val documentState = MainDocumentState()
    val mediaSelection = com.subtitleedit.ui.MediaSelectionController()
    val directoryCache = SharedFileCache.directories
    var fileCopyJob: Job? = null
    val fileProgress = mutableStateListOf<ArchiveProgressDialogController.ProgressUi>()
    var pendingMediaCacheFiles: List<File>? = null
    var batchRenameDialog by mutableStateOf<BatchRenameDialogUi?>(null)
    var imagePreviewFile by mutableStateOf<File?>(null)

    /** Compatibility accessors for existing tests and integrations; new code uses documentState. */
    var currentDirectory: File?
        get() = documentState.currentDirectory
        set(value) { documentState.currentDirectory = value }
    val directoryHistory get() = documentState.directoryHistory
    val directoryScrollPositions get() = documentState.directoryScrollPositions
    val selectedPaths get() = documentState.selectedPaths
    var pendingFileOperation: FileOperation?
        get() = documentState.pendingFileOperation
        set(value) { documentState.pendingFileOperation = value }
    var pendingArchiveFile: File?
        get() = documentState.pendingArchiveFile
        set(value) { documentState.pendingArchiveFile = value }
    var searchQuery: String
        get() = documentState.searchQuery
        set(value) { documentState.searchQuery = value }
    var isFileSearchActive: Boolean
        get() = documentState.isFileSearchActive
        set(value) { documentState.isFileSearchActive = value }
    var selectedTopLevelItem: Int
        get() = documentState.selectedTopLevelItem
        set(value) { documentState.selectedTopLevelItem = value }
    var sortField: FileSortField?
        get() = documentState.sortField
        set(value) { documentState.sortField = value }
    var sortDirection: FileSortDirection?
        get() = documentState.sortDirection
        set(value) { documentState.sortDirection = value }
}
