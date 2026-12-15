package com.subtitleedit

import android.Manifest
import android.content.ClipData
import android.content.Intent
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.media.AudioManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.provider.Settings
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.OnBackPressedCallback
import androidx.activity.compose.setContent
import androidx.activity.viewModels
import androidx.core.content.ContextCompat
import androidx.core.content.FileProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.collectAsState
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import android.view.WindowManager
import android.view.KeyEvent
import com.subtitleedit.player.MainPlayerController
import com.subtitleedit.player.PlayerMediaNotifications
import com.subtitleedit.player.MainPlayerHost
import com.subtitleedit.player.LocalPlayerLauncher
import com.subtitleedit.player.PlayerPlayMode
import com.subtitleedit.player.PlayerQueueSource
import com.subtitleedit.player.PlayerQueueSourceKind
import com.subtitleedit.player.PlayerTrack
import com.subtitleedit.player.PlayerViewModel
import com.subtitleedit.player.putPlayerQueueSource
import com.subtitleedit.player.hidePlayerSystemBars
import com.subtitleedit.player.updatePlayerCutoutMode
import androidx.lifecycle.lifecycleScope
import com.subtitleedit.editor.EditorMediaType
import com.subtitleedit.feature.ui.MainCreateItemError
import com.subtitleedit.feature.ui.MainCreateItemField
import com.subtitleedit.feature.ui.MainCreateItemKind
import com.subtitleedit.feature.ui.MainActivityDialogUi
import com.subtitleedit.feature.ui.MainActivityScreen
import com.subtitleedit.feature.ui.MainActivityScreenState
import com.subtitleedit.feature.ui.MainDirectoryScrollRequest
import com.subtitleedit.feature.ui.MainDirectoryRevealRequest
import com.subtitleedit.feature.ui.MediaProcessingChooserDialog
import com.subtitleedit.repository.ArchiveRepository
import com.subtitleedit.ui.theme.SubtitleEditComposeTheme
import com.subtitleedit.model.FileBrowserOrder
import com.subtitleedit.model.BrowserFileMetadata
import com.subtitleedit.library.MediaLibraryFileObserver
import com.subtitleedit.model.FileSortDirection
import com.subtitleedit.model.FileSortField
import com.subtitleedit.model.FileBrowserViewMode
import com.subtitleedit.util.FileUtils
import com.subtitleedit.util.FileBrowserNavigation
import com.subtitleedit.util.AndroidDirectoryPolicy
import com.subtitleedit.util.FilePathPolicy
import com.subtitleedit.util.SelectionRangePolicy
import com.subtitleedit.util.MainBackNavigationPolicy
import com.subtitleedit.util.MainNavigationPolicy
import com.subtitleedit.util.MainLifecycleCoordinator
import com.subtitleedit.util.FileTypePolicy
import com.subtitleedit.util.FileSelectionPolicy
import com.subtitleedit.util.FileOperationUiPolicy
import com.subtitleedit.util.DirectoryWatcher
import com.subtitleedit.util.directoryReadOrNull
import com.subtitleedit.util.DirectoryChanges
import com.subtitleedit.util.BrowserDirectorySnapshot
import com.subtitleedit.util.DirectorySnapshotLoader
import com.subtitleedit.util.DirectoryDisplayOptions
import com.subtitleedit.util.DirectoryDisplayPreparer
import com.subtitleedit.util.PreparedDirectoryDisplay
import com.subtitleedit.util.SharedFileCache
import com.subtitleedit.util.DirectorySearchController
import com.subtitleedit.util.SettingsManager
import com.subtitleedit.util.UpdateChecker
import com.subtitleedit.ui.MediaCategoryRevealRequest
import java.io.File
import java.lang.ref.WeakReference
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.collect
import androidx.lifecycle.Lifecycle

/**
 * 主界面 - 文件浏览器
 */
class MainActivity : AppComposeActivity() {

    private val archiveRepository: ArchiveRepository
        get() = (application as SubtitleEditApplication).dependencies.archiveRepository

    private companion object {
        // Long file tasks outlive configuration changes; UI callbacks resolve
        // the Activity that is currently attached instead of retaining the old one.
        var activeInstance: WeakReference<MainActivity>? = null
        const val BACK_EXIT_CONFIRM_WINDOW_MS = 2_000L
    }

    /** 非 inner 类。后台任务只保留应用和本次导航的模型，回调时才查询当前界面。 */
    internal class FileTaskHost(val model: MainViewModel, val application: android.app.Application) {
        fun activity(): MainActivity? = activeInstance?.get()?.takeIf {
            !it.isDestroyed && !it.isFinishing && it.stateModel === model
        }

        val conflicts = ArchiveConflictDialogController(::activity)
        val progress = ArchiveProgressDialogController(model.fileProgress, ::activity)
        val player get() = activity()?.playerModel

        fun toast(message: String) { activity()?.showShortToast(message) }
        fun showDialog(dialog: MainActivityDialogUi) { activity()?.mainDialog = dialog }
        fun dismissDialog() { activity()?.dismissMainDialog() }
        fun hasDialog() = activity()?.mainDialog != null
        fun selectedFiles() = FileSelectionPolicy.existingFiles(model.documentState.selectedPaths)
        fun stopWatching() { activity()?.directoryWatcher?.stop() }
        fun refresh() { activity()?.publishScreenState() }
        fun loadDirectory(directory: File) { activity()?.loadDirectory(directory) }
        fun exitSelection() { activity()?.exitSelectionMode() }
        fun closePreview() { activity()?.closeImagePreview() }

        fun reopenRename(file: File, name: String) {
            activity()?.renames?.showRenameDialog(file, name)
        }
    }

    private lateinit var filePropertiesDialogController: FilePropertiesDialogController
    private lateinit var topLevelNavigationCoordinator: MainTopLevelNavigationCoordinator
    private lateinit var mediaOpenController: MediaOpenController
    private lateinit var transfers: MainFileTransferController
    private lateinit var renames: MainRenameController
    private lateinit var deletions: MainFileDeletionController
    private lateinit var mediaActions: MainMediaActionsController
    private lateinit var archives: MainArchiveCoordinator
    private val stateModel: MainViewModel by viewModels()
    private lateinit var playerController: MainPlayerController
    private val playerModel: PlayerViewModel?
        get() = if (::playerController.isInitialized) playerController.connectedPlayer else null
    private var playerImmersive = false
    private var playerKeepScreenOn = false
    private var categoryRevealRequest by mutableStateOf<MediaCategoryRevealRequest?>(null)
    private var mainVolumeControlStream: Int? = null
    private var mainCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_DEFAULT

    private var visibleFiles = emptyList<File>()
    private var directorySnapshot: BrowserDirectorySnapshot? = null
    private var pendingDirectorySnapshot: BrowserDirectorySnapshot? = null
    private var displayedMetadata: Map<String, BrowserFileMetadata> = emptyMap()
    private var displayedFiles = emptyList<File>()
    private var directoryEmptyStateVisible = false
    private var directoryEmptyStateMessage = R.string.no_files
    private var showAllFileTypes = false
    private var showHiddenFiles = false
    private var showFullFileNames = false
    private var directoryLoading = false
    private val directoryNavigationPending: Boolean
        get() = directoryLoading && directorySnapshot?.directory?.absolutePath !=
            stateModel.documentState.currentDirectory?.absolutePath
    private var searchInProgress = false
    private var relativePathRoot: File? = null
    private var customToolbarTitle: String? = null
    private var customToolbarBack: (() -> Unit)? = null
    private var customToolbarHasBack = false
    private var topLevelPageRefreshVersion by mutableIntStateOf(0)
    private var topLevelPageSelectionVersion by mutableIntStateOf(0)
    private var searchExpanded = false
    private var directoryScrollPosition: (() -> DirectoryScrollPosition)? = null
    private var directoryScrollRequest: MainDirectoryScrollRequest? = null
    private var directoryRevealRequest: MainDirectoryRevealRequest? = null
    private var nextDirectoryScrollGeneration = 0L
    private var screenState by mutableStateOf(MainActivityScreenState())
    private val subtitleConversion by lazy {
        MainSubtitleConversionController(this, lifecycleScope, ::showShortToast) {
            exitSelectionMode()
            stateModel.documentState.currentDirectory?.let(::loadDirectory)
        }
    }
    private var mainDialog by mutableStateOf<MainActivityDialogUi?>(null)
    private val directoryWatcher = DirectoryWatcher(
        onRefresh = ::refreshWatchedDirectory,
        onWatchGap = { path ->
            if (::directorySnapshotLoader.isInitialized) directorySnapshotLoader.invalidate(path)
        }
    )
    private lateinit var directorySnapshotLoader: DirectorySnapshotLoader
    private lateinit var directoryDisplayPreparer: DirectoryDisplayPreparer
    private lateinit var directorySearchController: DirectorySearchController
    private lateinit var backNavigationCallback: OnBackPressedCallback
    private var lastBackExitPromptAt = 0L
    private lateinit var lifecycleCoordinator: MainLifecycleCoordinator

    // 权限请求
    private val permissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { permissions ->
        val allGranted = permissions.all { it.value }
        if (allGranted) {
            loadInitialDirectory()
        } else {
            showPermissionDeniedDialog()
        }
    }
    
    // 管理外部存储权限请求
    private val manageStorageLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R &&
            Environment.isExternalStorageManager()
        ) {
            loadInitialDirectory()
        } else {
            showPermissionDeniedDialog()
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        val settingsManager = com.subtitleedit.util.SettingsManager.getInstance(this)
        super.onCreate(savedInstanceState)
        mainVolumeControlStream = volumeControlStream
        if (com.subtitleedit.player.PlayerPreferences.getInstance(this).playerModeEnabled) {
            volumeControlStream = AudioManager.STREAM_MUSIC
        }
        if (Build.VERSION.SDK_INT >= 28) mainCutoutMode = window.attributes.layoutInDisplayCutoutMode
        playerController = MainPlayerController(this)
        playerController.restoreState(savedInstanceState)
        openPlayerFromNotification(intent)
        activeInstance = WeakReference(this)
        directorySnapshotLoader = DirectorySnapshotLoader(
            lifecycleScope, stateModel.directoryCache, ::applyDirectorySnapshot
        )
        directoryDisplayPreparer = DirectoryDisplayPreparer(lifecycleScope, ::applyDirectoryDisplay)
        showFullFileNames = settingsManager.isShowFullFileNamesEnabled()
        screenState = MainActivityScreenState(
            selectedTopLevelItem = MainNavigationPolicy.pageForMode(
                stateModel.documentState.selectedTopLevelItem,
                com.subtitleedit.player.PlayerPreferences.getInstance(this).playerModeEnabled
            ),
            playerModeEnabled = com.subtitleedit.player.PlayerPreferences.getInstance(this).playerModeEnabled,
            showFullFileNames = showFullFileNames
        )
        searchExpanded = stateModel.documentState.isFileSearchActive &&
            stateModel.documentState.searchQuery.isNotEmpty()
        filePropertiesDialogController = FilePropertiesDialogController(this, ::showShortToast)
        mediaOpenController = MediaOpenController(this, ::openMediaWithSubtitle)
        val host = FileTaskHost(stateModel, application)
        transfers = MainFileTransferController(host)
        renames = MainRenameController(host)
        deletions = MainFileDeletionController(host)
        mediaActions = MainMediaActionsController(host)
        archives = MainArchiveCoordinator(host, archiveRepository)
        directorySearchController = DirectorySearchController(
            scope = lifecycleScope,
            canEnterDirectory = { file -> !AndroidDirectoryPolicy.isRestricted(file) },
            onPartialResult = { files ->
                showSearchDirectoryFiles(files, searching = true)
            },
            onCompleted = { files ->
                showSearchDirectoryFiles(files, searching = false)
            },
            onFinished = {
                searchInProgress = false
                publishScreenState()
            },
            createMetadataReader = ::createSearchMetadataReader
        )
        showAllFileTypes = settingsManager.isShowAllFileTypesEnabled()
        showHiddenFiles = settingsManager.isShowHiddenFilesEnabled()
        if (stateModel.documentState.sortField == null) {
            stateModel.documentState.sortField = settingsManager.getFileSortField()
        }
        if (stateModel.documentState.sortDirection == null) {
            stateModel.documentState.sortDirection = settingsManager.getFileSortDirection()
        }
        if (stateModel.documentState.viewMode == null) {
            stateModel.documentState.viewMode = settingsManager.getFileViewMode()
        }
        
        topLevelNavigationCoordinator = MainTopLevelNavigationCoordinator(
            activity = this,
            state = stateModel.documentState,
            saveDirectoryScroll = ::saveCurrentDirectoryScrollPosition,
            loadDirectory = { directory, restore -> loadDirectory(directory, restore) },
            cancelDirectorySearch = {
                directorySearchController.cancel()
                directoryDisplayPreparer.cancel()
            },
            stopDirectoryWatcher = { directoryWatcher.stop() },
            clearDirectorySelection = {
                stateModel.documentState.pendingDirectoryHistory = emptyList()
                stateModel.documentState.selectedPaths.clear()
                stateModel.documentState.pendingFileOperation = null
                stateModel.documentState.pendingArchiveFile = null
                stateModel.documentState.searchQuery = ""
                stateModel.documentState.isFileSearchActive = false
                searchExpanded = false
            },
            onPageChanged = { selectedPage ->
                stateModel.documentState.selectedTopLevelItem = selectedPage
                // The XML toolbar removed the directory SearchView whenever a
                // top-level page was selected. Keep the query in state so it
                // can be restored on return, but hide the expanded field while
                // the directory page is not visible.
                if (selectedPage != R.id.nav_directory) {
                    searchExpanded = false
                } else if (selectedPage == R.id.nav_directory &&
                    stateModel.documentState.isFileSearchActive &&
                    stateModel.documentState.searchQuery.isNotEmpty()
                ) {
                    searchExpanded = true
                }
                publishScreenState()
            },
            onToolbarChanged = { title, showBack, onBack ->
                customToolbarTitle = title
                customToolbarHasBack = showBack
                customToolbarBack = onBack
                publishScreenState()
            }
        )
        setContent {
            SubtitleEditComposeTheme {
                val player = if (screenState.playerModeEnabled) playerModel else null
                CompositionLocalProvider(
                    com.subtitleedit.ui.LocalMediaSelection provides if (player != null) stateModel.mediaSelection else null
                ) {
                if (player != null) {
                    if (player.showBackgroundPlaybackGuide.collectAsState().value) {
                        com.subtitleedit.player.PlayerBackgroundPlaybackGuide(player::dismissBackgroundPlaybackGuide)
                    }
                    com.subtitleedit.ui.MediaSelectionActionHost(
                        controller = stateModel.mediaSelection,
                        onAddToQueue = { paths -> player.appendQueueTracks(paths.map { path ->
                            val file = File(path)
                            PlayerTrack(path, file.name, FileTypePolicy.isVideo(file))
                        }) },
                        onRemoveFromQueue = { paths -> player.removeFromCurrentQueue(paths.toSet()) },
                        onPlayNext = { paths -> player.enqueueNextTracks(paths.map { path ->
                            val file = File(path)
                            PlayerTrack(path, file.name, FileTypePolicy.isVideo(file))
                        }) },
                        onEditTags = playerController::openTagEditor,
                        onLocate = ::locateMediaFile,
                        onDeleteFiles = deletions::confirmDeleteMediaFiles,
                        immersive = player.expanded.collectAsState().value,
                        onNavigateToCategory = ::revealPlayerTrackInCategory
                    )
                }
                MainPlayerHost(player, playerController::openTagEditor, playerController::openSubtitlePicker,
                    onImmersiveChanged = ::updatePlayerWindow,
                    onNavigateToCategory = ::revealPlayerTrackInCategory,
                    onLocate = ::locateMediaFile) { miniPlayerSlot ->
                CompositionLocalProvider(
                    LocalPlayerLauncher provides if (player != null) ::openPlayerQueue else null,
                    com.subtitleedit.player.LocalPlayerQueueModel provides player
                ) {
                MainActivityScreen(
                        state = screenState,
                        onOpenPageTranslation = { startActivity(Intent(this, PageTranslationSettingsActivity::class.java)) },
                        topLevelPageRefreshVersion = topLevelPageRefreshVersion,
                        topLevelPageSelectionVersion = topLevelPageSelectionVersion,
                        onDirectoryScrollPosition = { directoryScrollPosition = it },
                        onTopLevelPageSelected = ::showTopLevelPage,
                        onOpenDirectoryFromFavorites = ::openDirectoryFromFavorites,
                        onUpdateTopLevelToolbar = ::updateTopLevelToolbar,
                        onSearchRequested = ::openFileSearch,
                        onSearchChanged = ::changeFileSearch,
                        onCreateItem = ::createBrowserItem,
                        onSortFieldChanged = ::changeFileSortField,
                        onSortDirectionChanged = ::changeFileSortDirection,
                        onViewModeChanged = ::changeFileViewMode,
                        onTogglePlayerMode = ::togglePlayerMode,
                        onOnlineClicked = ::showOnlinePlaceholder,
                        onOpenFileManagementSettings = {
                            startActivity(Intent(this@MainActivity, FileManagementSettingsActivity::class.java))
                        },
                        onSelectAll = ::selectAllVisibleFiles,
                        onSelectRange = ::selectRangeBetweenSelectedFiles,
                        onToolbarBack = ::onToolbarBack,
                        onDirectoryBreadcrumbClick = ::navigateToDirectoryBreadcrumb,
                        onFileClick = ::onFileClicked,
                        onFileLongClick = ::enterSelectionMode,
                        imagePreviewFile = stateModel.imagePreviewFile,
                        onImagePreviewPageChanged = { file ->
                            if (stateModel.imagePreviewFile != null) stateModel.imagePreviewFile = file
                        },
                        onCloseImagePreview = ::closeImagePreview,
                        onShareImagePreview = ::shareImagePreview,
                        onDeleteImagePreview = { file -> deletions.confirmDeleteFiles(listOf(file).filter(File::isFile)) },
                        onShowImagePreviewInfo = { file -> filePropertiesDialogController.show(listOf(file)) },
                        onCopy = { startDestinationSelection(FileOperation.COPY) },
                        onMove = { startDestinationSelection(FileOperation.MOVE) },
                        onRename = { renames.renameSelectedFile(displayedFiles) },
                        onDelete = { deletions.confirmDeleteFiles(selectedFiles()) },
                        onConvertSelection = ::showSubtitleFormatConvertDialog,
                        onCompressSelection = archives::showCreateArchiveDialog,
                        onEditTagsSelection = mediaActions::editSelectedMediaTags,
                        onProcessMediaSelection = mediaActions::processSelectedMedia,
                        onClearCacheSelection = mediaActions::showSelectedMediaCacheDialog,
                        onShowSelectionProperties = ::showSelectedProperties,
                        onConfirmDestination = ::completeDestinationOperation,
                        onCancelDestination = ::cancelDestinationSelection,
                        subtitleConversion = subtitleConversion.subtitleConversionDialog,
                        subtitleConversionResult = subtitleConversion.subtitleConversionResult,
                        archiveCreation = archives.archiveCreationDialog,
                        onDismissSubtitleConversion = subtitleConversion::dismissSubtitleConversion,
                        onConvertSubtitle = subtitleConversion::convertSelectedSubtitles,
                        onDismissConversionResult = subtitleConversion::dismissResult,
                        onDismissArchiveCreation = archives::dismissCreateArchiveDialog,
                        onCreateArchive = archives::submitArchiveCreation,
                        onLoadArchivePasswords = archives::loadArchivePasswords,
                        onSaveArchivePassword = archives::saveArchivePassword,
                        onClearArchivePasswordBook = archives::clearArchivePasswordBook,
                        mainDialog = mainDialog,
                        onDismissMainDialog = ::dismissMainDialog,
                        onPermissionDialogConfirm = ::confirmPermissionDialog,
                        onRenameConfirm = renames::confirmRename,
                        batchRename = stateModel.batchRenameDialog,
                        onDismissBatchRename = renames::dismissBatchRename,
                        onBatchRenameConfirm = renames::confirmBatchRename,
                        onBatchRenameOrderChanged = renames::changeBatchRenameOrder,
                        onDeleteBatchRenameHistory = renames::deleteBatchRenameHistory,
                        onDeleteConfirm = deletions::deleteConfirmedSelection,
                        onCacheItemSelected = mediaActions::confirmSelectedMediaCacheClear,
                        onCacheClearConfirm = mediaActions::clearSelectedMediaCache,
                        miniPlayerSlot = miniPlayerSlot,
                        categoryRevealRequest = categoryRevealRequest,
                        onDirectoryRevealFinished = { token ->
                            if (directoryRevealRequest?.token == token) {
                                directoryRevealRequest = null
                                publishScreenState()
                            }
                        }
                )
                mediaActions.mediaProcessingSelection?.let { selection ->
                    MediaProcessingChooserDialog(
                        canConvert = selection.supports(MediaProcessingPage.CONVERT),
                        canMux = selection.supports(MediaProcessingPage.MUX),
                        onDismiss = { mediaActions.mediaProcessingSelection = null },
                        onSelect = mediaActions::openSelectedMediaProcessingPage
                    )
                }
                stateModel.fileProgress.forEach { it.Content() }
                }
                }
                }
            }
        }
        setupBackNavigation()
        topLevelNavigationCoordinator.bind()
        lifecycleCoordinator = MainLifecycleCoordinator(
            activity = this,
            lifecycleOwner = this,
            scope = lifecycleScope,
            directoryWatcher = directoryWatcher,
            shouldShowDirectory = { stateModel.documentState.selectedTopLevelItem == R.id.nav_directory },
            refreshDirectory = { stateModel.documentState.currentDirectory?.let(::loadDirectory) },
            saveDirectoryScroll = ::saveCurrentDirectoryScrollPosition,
            readFileFilters = {
                SettingsManager.getInstance(this).isShowAllFileTypesEnabled() to
                    SettingsManager.getInstance(this).isShowHiddenFilesEnabled()
            },
            applyFileFilters = { showAll, showHidden ->
                showAllFileTypes = showAll
                showHiddenFiles = showHidden
            },
            shouldCheckUpdates = {
                SettingsManager.getInstance(this).shouldCheckUpdatesOnStartup()
            },
            showUpdate = ::showPendingUpdate
        )
        checkPermissions()
        observeSharedLibraryCache()
        intent.getStringExtra(EXTRA_REVEAL_MEDIA_PATH)?.let {
            intent.removeExtra(EXTRA_REVEAL_MEDIA_PATH)
            locateMediaFile(it)
        }
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        if (directorySnapshot == null && ::directorySnapshotLoader.isInitialized) {
            stateModel.documentState.currentDirectory?.let(directorySnapshotLoader::deliverIfReady)
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        openPlayerFromNotification(intent)
        intent.getStringExtra(EXTRA_REVEAL_MEDIA_PATH)?.let {
            intent.removeExtra(EXTRA_REVEAL_MEDIA_PATH)
            locateMediaFile(it)
        }
    }

    private fun openPlayerFromNotification(intent: Intent?) {
        if (intent?.getBooleanExtra(PlayerMediaNotifications.EXTRA_OPEN_PLAYER, false) != true) return
        intent.removeExtra(PlayerMediaNotifications.EXTRA_OPEN_PLAYER)
        if (com.subtitleedit.player.PlayerPreferences.getInstance(this).playerModeEnabled) {
            playerController.connect().takeIf { it.state.value.currentTrack != null }?.expand()
        }
    }

    private fun setupBackNavigation() {
        backNavigationCallback = object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                handleBackNavigation()
            }
        }
        onBackPressedDispatcher.addCallback(this, backNavigationCallback)
    }

    override fun onResume() {
        super.onResume()
        backNavigationCallback.isEnabled = true
        applyPlayerWindow()
        showFullFileNames = SettingsManager.getInstance(this).isShowFullFileNamesEnabled()
        lifecycleCoordinator.onResume()
        refreshPlayerModeNavigation()
        topLevelPageRefreshVersion++
    }

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        if (playerModel?.handleHardwareVolumeKey(event) == true) return true
        return super.dispatchKeyEvent(event)
    }

    override fun onPause() {
        lifecycleCoordinator.onPause()
        super.onPause()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        playerController.saveState(outState)
        super.onSaveInstanceState(outState)
    }

    @Deprecated("Deprecated in Android")
    override fun startActivityForResult(intent: Intent, requestCode: Int, options: Bundle?) {
        val target = intent.component?.className
        val ownsMpv = target == EditorActivity::class.java.name || target == com.subtitleedit.player.PlayerActivity::class.java.name
        if (ownsMpv) playerModel?.suspendOutput()
        try {
            super.startActivityForResult(intent, requestCode, options)
        } catch (error: RuntimeException) {
            if (ownsMpv) playerController.cancelPlaybackActivityLaunch()
            throw error
        }
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) applyPlayerWindow()
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        applyPlayerWindow()
    }

    private fun updatePlayerWindow(immersive: Boolean, keepScreenOn: Boolean) {
        if (playerImmersive == immersive && playerKeepScreenOn == keepScreenOn) return
        playerImmersive = immersive
        playerKeepScreenOn = keepScreenOn
        applyPlayerWindow()
    }

    private fun applyPlayerWindow() {
        if (playerImmersive) {
            window.updatePlayerCutoutMode(resources.configuration.orientation ==
                Configuration.ORIENTATION_LANDSCAPE, mainCutoutMode)
            window.hidePlayerSystemBars()
        } else {
            window.updatePlayerCutoutMode(false, mainCutoutMode)
            WindowInsetsControllerCompat(window, window.decorView).show(WindowInsetsCompat.Type.systemBars())
        }
        if (playerKeepScreenOn) window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        else window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
    }

    private fun showPendingUpdate(update: UpdateChecker.UpdateInfo) {
        if (isFinishing || isDestroyed) return
        UpdateChecker.showUpdateDialog(this, update)
    }

    override fun onDestroy() {
        if (::lifecycleCoordinator.isInitialized) lifecycleCoordinator.onDestroy()
        if (activeInstance?.get() === this) activeInstance = null
        super.onDestroy()
    }
    
    private fun revealPlayerTrackInCategory(request: MediaCategoryRevealRequest) {
        if (!com.subtitleedit.player.PlayerPreferences.getInstance(this).playerModeEnabled) return
        categoryRevealRequest = request
        playerModel?.collapse()
        showTopLevelPage(R.id.nav_tools)
    }

    private fun showTopLevelPage(itemId: Int) {
        val target = MainNavigationPolicy.pageForMode(
            itemId, com.subtitleedit.player.PlayerPreferences.getInstance(this).playerModeEnabled
        )
        if (target == stateModel.documentState.selectedTopLevelItem) return
        closeImagePreview()
        topLevelPageSelectionVersion++
        topLevelNavigationCoordinator.showPage(target)
    }

    private fun locateMediaFile(path: String) {
        val file = File(path).absoluteFile
        val parent = file.parentFile ?: return
        if (!file.isFile || !parent.isDirectory) {
            showShortToast(getString(R.string.media_lib_file_missing))
            return
        }
        closeImagePreview()
        playerModel?.collapse()
        showTopLevelPage(R.id.nav_directory)
        clearFileSearch(refreshDirectory = false)
        directoryRevealRequest = MainDirectoryRevealRequest(file.path, ++nextDirectoryScrollGeneration)
        val position = DirectoryScrollPosition(file.path, 0, 0,
            stateModel.documentState.viewMode ?: FileBrowserViewMode.DETAILED)
        stateModel.documentState.directoryScrollPositions[directoryPath(parent)] = position
        if (loadDirectory(parent, restoreScrollPosition = true)) {
            stateModel.documentState.pendingDirectoryHistory = emptyList()
        }
    }

    private fun publishScreenState() {
        val document = stateModel.documentState
        val isSelectionActive = document.selectedPaths.isNotEmpty() || document.pendingFileOperation != null
        val selectionTitle = FileOperationUiPolicy.selectionTitle(
            document.pendingFileOperation,
            document.selectedPaths.size
        )
        val selectedFiles = selectedFiles()
        val canConvertSelected = selectedFiles.isNotEmpty() && selectedFiles.all {
            it.isFile && FileUtils.isSubtitleFile(it)
        }
        val canClearCacheSelected = selectedFiles.isNotEmpty() && selectedFiles.all {
            it.isFile && (FileUtils.isAudioFile(it) || FileTypePolicy.isVideo(it))
        }
        val canEditTagsSelected = selectedFiles.size == document.selectedPaths.size &&
            MediaTagFileSelectionPolicy.fromFiles(selectedFiles, ::isAudioOrVideoFile) != null
        val canProcessMediaSelected = selectedFiles.size == document.selectedPaths.size &&
            MediaProcessingSelectionPolicy.fromFiles(selectedFiles, ::isAudioOrVideoFile) != null
        screenState = MainActivityScreenState(
            selectedTopLevelItem = document.selectedTopLevelItem,
            // Selection actions and title belong to the directory content. The
            // legacy top-level pages could be shown while a directory selection
            // remained stored, but their toolbar continued to show the page title.
            toolbarTitle = if (document.selectedTopLevelItem == R.id.nav_directory && isSelectionActive) {
                selectionTitle
            } else {
                customToolbarTitle.orEmpty()
            },
            toolbarHasBack = customToolbarHasBack,
            isDirectoryLoading = directoryLoading,
            isDirectoryNavigationPending = directoryNavigationPending,
            isSearchInProgress = searchInProgress,
            showDirectoryEmptyState = directoryEmptyStateVisible,
            directoryEmptyStateMessage = directoryEmptyStateMessage,
            // Keep the displayed path and rows from the same snapshot until navigation is ready.
            currentDirectory = directorySnapshot?.directory ?: document.currentDirectory,
            canonicalDirectoryPath = directorySnapshot?.canonicalPath,
            files = displayedFiles,
            fileMetadata = displayedMetadata,
            playerModeEnabled = com.subtitleedit.player.PlayerPreferences.getInstance(this).playerModeEnabled,
            scrollRequest = directoryScrollRequest,
            directoryRevealRequest = directoryRevealRequest,
            relativePathRoot = relativePathRoot,
            selectedPaths = document.selectedPaths.toSet(),
            pendingOperation = document.pendingFileOperation,
            isSearchExpanded = searchExpanded && !isSelectionActive,
            searchQuery = document.searchQuery,
            sortField = document.sortField ?: FileSortField.NAME,
            sortDirection = document.sortDirection ?: FileSortDirection.ASCENDING,
            viewMode = document.viewMode ?: FileBrowserViewMode.DETAILED,
            showFullFileNames = showFullFileNames,
            canConvertSelected = canConvertSelected,
            canCompressSelected = !isFileSearchQueryActive(),
            canEditTagsSelected = canEditTagsSelected,
            canProcessMediaSelected = canProcessMediaSelected,
            canClearCacheSelected = canClearCacheSelected
        )
    }

    private fun openFileSearch() {
        if (stateModel.documentState.selectedPaths.isNotEmpty() ||
            stateModel.documentState.pendingFileOperation != null
        ) return
        stateModel.documentState.isFileSearchActive = true
        searchExpanded = true
        publishScreenState()
    }

    private fun changeFileSearch(query: String) {
        if (stateModel.documentState.selectedPaths.isNotEmpty() ||
            stateModel.documentState.pendingFileOperation != null
        ) return
        if (query == stateModel.documentState.searchQuery) return
        stateModel.documentState.isFileSearchActive = true
        stateModel.documentState.searchQuery = query
        displayDirectoryFiles()
    }

    private fun closeFileSearch() {
        if (stateModel.documentState.selectedPaths.isNotEmpty() ||
            stateModel.documentState.pendingFileOperation != null
        ) return
        searchExpanded = false
        clearFileSearch(refreshDirectory = true)
        publishScreenState()
    }

    private fun onToolbarBack() {
        when {
            stateModel.documentState.selectedPaths.isNotEmpty() ||
                stateModel.documentState.pendingFileOperation != null -> exitSelectionMode()
            searchExpanded -> closeFileSearch()
            customToolbarHasBack -> customToolbarBack?.invoke()
        }
    }

    fun updateTopLevelToolbar(title: String, showBack: Boolean = false, onBack: (() -> Unit)? = null) {
        topLevelNavigationCoordinator.updateToolbar(title, showBack, onBack)
    }

    fun openDirectoryFromFavorites(directory: File) {
        topLevelNavigationCoordinator.openDirectoryFromFavorites(directory)
    }

    private fun createBrowserItem(
        kind: MainCreateItemKind,
        nameInput: String,
        extensionInput: String
    ): MainCreateItemError? {
        if (directoryNavigationPending) return MainCreateItemError(MainCreateItemField.NAME, "目录正在加载，请稍候")
        FileBrowserOrder.validateName(nameInput)?.let {
            return MainCreateItemError(MainCreateItemField.NAME, it)
        }
        if (kind == MainCreateItemKind.FILE) {
            FileBrowserOrder.validateExtension(extensionInput)?.let {
                return MainCreateItemError(MainCreateItemField.EXTENSION, it)
            }
        }
        val directory = stateModel.documentState.currentDirectory
            ?: return MainCreateItemError(MainCreateItemField.NAME, "当前目录不可用")
        val name = if (kind == MainCreateItemKind.FOLDER) nameInput.trim()
        else FileBrowserOrder.composeFileName(nameInput, extensionInput)
        val target = File(directory, name)
        if (target.exists()) return MainCreateItemError(MainCreateItemField.NAME, "同名项目已存在")
        val created = runCatching {
            if (kind == MainCreateItemKind.FOLDER) target.mkdir() else target.createNewFile()
        }.getOrDefault(false)
        if (!created) {
            return MainCreateItemError(MainCreateItemField.NAME, "创建失败，请检查目录写入权限")
        }
        loadDirectory(directory)
        return null
    }

    private fun changeFileSortField(field: FileSortField) {
        stateModel.documentState.sortField = field
        SettingsManager.getInstance(this).setFileSortField(field)
        displayDirectoryFiles()
    }

    private fun changeFileSortDirection(direction: FileSortDirection) {
        stateModel.documentState.sortDirection = direction
        SettingsManager.getInstance(this).setFileSortDirection(direction)
        displayDirectoryFiles()
    }

    private fun changeFileViewMode(mode: FileBrowserViewMode) {
        if (stateModel.documentState.viewMode == mode) return
        val directory = directorySnapshot?.directory ?: stateModel.documentState.currentDirectory
        val position = directoryScrollPosition?.invoke()
        if (directory != null && displayedFiles.isNotEmpty() && position != null) {
            directoryScrollRequest = MainDirectoryScrollRequest(++nextDirectoryScrollGeneration, directoryPath(directory), position.copy(offset = 0))
        }
        stateModel.documentState.viewMode = mode
        SettingsManager.getInstance(this).setFileViewMode(mode)
        publishScreenState()
    }
    
    private fun checkPermissions() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            // Android 11+ 需要 MANAGE_EXTERNAL_STORAGE
            if (Environment.isExternalStorageManager()) {
                loadInitialDirectory()
            } else {
                requestManageStoragePermission()
            }
        } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            // Android 6-10 需要 READ_EXTERNAL_STORAGE
            val readPermission = Manifest.permission.READ_EXTERNAL_STORAGE
            if (ContextCompat.checkSelfPermission(this, readPermission) 
                == PackageManager.PERMISSION_GRANTED) {
                loadInitialDirectory()
            } else {
                permissionLauncher.launch(
                    arrayOf(
                        readPermission,
                        Manifest.permission.WRITE_EXTERNAL_STORAGE
                    )
                )
            }
        } else {
            // Android 5.x 不需要运行时权限
            loadInitialDirectory()
        }
    }
    
    private fun requestManageStoragePermission() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            try {
                val intent = Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION)
                intent.data = Uri.parse("package:$packageName")
                manageStorageLauncher.launch(intent)
            } catch (e: Exception) {
                val intent = Intent(Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION)
                manageStorageLauncher.launch(intent)
            }
        }
    }
    
    private fun showPermissionDeniedDialog() {
        mainDialog = MainActivityDialogUi.PermissionDenied
    }

    private fun dismissMainDialog() {
        mainDialog = null
        renames.dismissPending()
        deletions.dismissPending()
        mediaActions.dismissPending()
    }

    private fun confirmPermissionDialog() {
        dismissMainDialog()
        checkPermissions()
    }
    
    private fun getDefaultDirectory(): File {
        return Environment.getExternalStorageDirectory()
    }

    private fun loadInitialDirectory() {
        val restored = stateModel.documentState.currentDirectory
        if (restored != null) {
            if (restored.isReadableDirectory() && loadDirectory(restored, restoreScrollPosition = true)) return
            stateModel.documentState.clearDirectoryNavigation()
        }
        loadDirectory(getDefaultDirectory())
    }
    
    private fun File.isReadableDirectory() = directoryReadOrNull { isDirectory && canRead() } == true

    private fun loadDirectory(directory: File, restoreScrollPosition: Boolean = false): Boolean {
        if (activeInstance?.get() !== this) return false
        if (!directory.isReadableDirectory()) {
            com.subtitleedit.util.OverwritingToast.makeText(this, "无法访问目录：${directory.name}", Toast.LENGTH_SHORT).show()
            return false
        }
        
        val document = stateModel.documentState
        if (document.currentDirectory != directory) document.pendingDirectoryHistory = null
        document.currentDirectory = directory
        if (directoryRevealRequest?.path?.let { File(it).parentFile?.absolutePath != directory.absolutePath } == true) {
            directoryRevealRequest = null
        }
        directoryDisplayPreparer.cancel()
        pendingDirectorySnapshot = null
        directorySearchController.cancel()
        searchInProgress = false
        directoryLoading = true
        publishScreenState()
        if (stateModel.documentState.selectedTopLevelItem == R.id.nav_directory) directoryWatcher.watch(directory)
        if (directorySnapshot == null && stateModel.documentState.selectedTopLevelItem == R.id.nav_directory) {
            val options = directoryDisplayOptions()
            directorySnapshotLoader.load(directory, restoreScrollPosition) { snapshot ->
                directoryDisplayPreparer.prefetch(snapshot, options)
            }
        } else {
            directorySnapshotLoader.load(directory, restoreScrollPosition)
        }
        return true
    }

    private fun applyDirectorySnapshot(snapshot: BrowserDirectorySnapshot, restoreScrollPosition: Boolean) {
        val document = stateModel.documentState
        if (document.currentDirectory?.absolutePath != snapshot.directory.absolutePath) return
        if (!snapshot.listingSucceeded) {
            directoryDisplayPreparer.cancel()
            pendingDirectorySnapshot = null
            document.pendingDirectoryHistory = null
            directoryRevealRequest = null
            directoryLoading = false
            val previous = directorySnapshot?.directory
            val fallback = previous ?: getDefaultDirectory()
            document.currentDirectory = fallback
            if (previous == null) document.clearDirectoryNavigation()
            if (document.selectedTopLevelItem == R.id.nav_directory) {
                showShortToast(getString(R.string.android_directory_access_denied))
                // Reattach the previous watch and catch up on changes during the failed jump.
                if (snapshot.directory != fallback && loadDirectory(fallback, restoreScrollPosition = true)) return
            }
            publishScreenState()
            return
        }
        pendingDirectorySnapshot = snapshot
        if (stateModel.documentState.selectedTopLevelItem != R.id.nav_directory) return
        displayDirectoryFiles(restoreScrollPosition)
    }

    private fun directoryDisplayOptions(): DirectoryDisplayOptions {
        val document = stateModel.documentState
        return DirectoryDisplayOptions(
            if (document.isFileSearchActive) document.searchQuery.trim() else "",
            showHiddenFiles, showAllFileTypes,
            document.sortField ?: FileSortField.NAME,
            document.sortDirection ?: FileSortDirection.ASCENDING,
            revealPath = directoryRevealRequest?.path
        )
    }

    private fun displayDirectoryFiles(restoreScrollPosition: Boolean = false) {
        directorySearchController.cancel()
        searchInProgress = false
        if (stateModel.documentState.selectedTopLevelItem != R.id.nav_directory) return

        val directory = stateModel.documentState.currentDirectory ?: run {
            publishScreenState()
            return
        }
        val snapshot = (pendingDirectorySnapshot ?: directorySnapshot)
            ?.takeIf { it.directory.absolutePath == directory.absolutePath }
        // Sorting or clearing search during a jump must not publish an empty target list.
        if (snapshot == null && directoryLoading) return
        directoryDisplayPreparer.prepare(
            snapshot ?: BrowserDirectorySnapshot(directory, emptyList()),
            directoryDisplayOptions(),
            restoreScrollPosition
        )
        publishScreenState()
    }

    private fun applyDirectoryDisplay(prepared: PreparedDirectoryDisplay, restoreScrollPosition: Boolean) {
        val snapshot = prepared.snapshot
        val directory = snapshot.directory
        if (stateModel.documentState.currentDirectory?.absolutePath != directory.absolutePath) return
        if (stateModel.documentState.selectedTopLevelItem != R.id.nav_directory) return
        // Publish the path and prepared rows together, after the worker has finished.
        val document = stateModel.documentState
        document.pendingDirectoryHistory?.let { history ->
            document.directoryHistory.clear()
            document.directoryHistory.addAll(history)
            document.pendingDirectoryHistory = null
        }
        directorySnapshot = snapshot
        if (pendingDirectorySnapshot === snapshot) pendingDirectorySnapshot = null
        directoryLoading = false
        directoryWatcher.watch(directory, prepared.childDirectories)
        val query = prepared.options.query
        if (query.isEmpty()) {
            showDirectoryFiles(
                prepared.files,
                metadata = prepared.metadata,
                showParent = true,
                relativePathRoot = null,
                searching = false,
                restoreScrollPosition = restoreScrollPosition
            )
            return
        }

        searchInProgress = true
        showDirectoryFiles(
            prepared.files,
            metadata = prepared.metadata,
            showParent = false,
            relativePathRoot = directory,
            searching = true,
            restoreScrollPosition = restoreScrollPosition
        )

        directorySearchController.search(
            root = directory,
            query = query,
            includeHidden = prepared.options.showHiddenFiles,
            sortField = prepared.options.sortField,
            sortDirection = prepared.options.sortDirection,
            isCurrent = {
                stateModel.documentState.currentDirectory?.absolutePath == directory.absolutePath &&
                    stateModel.documentState.searchQuery.trim() == query
            }
        )
    }

    private fun showDirectoryFiles(
        displayed: List<File>,
        metadata: Map<String, BrowserFileMetadata>,
        showParent: Boolean,
        relativePathRoot: File?,
        searching: Boolean,
        restoreScrollPosition: Boolean = false
    ) {
        visibleFiles = displayed

        val directory = stateModel.documentState.currentDirectory
        val parent = directorySnapshot?.takeIf { it.directory.absolutePath == directory?.absolutePath }?.parent.takeIf { showParent }
        this.relativePathRoot = relativePathRoot
        displayedFiles = if (parent == null) displayed else listOf(parent.file) + displayed
        displayedMetadata = if (parent == null) metadata else metadata + (parent.path to parent)
        directoryEmptyStateVisible = displayedFiles.isEmpty()
        directoryEmptyStateMessage = if (searching) R.string.file_searching else R.string.no_files
        val directoryPath = stateModel.documentState.currentDirectory?.let(::directoryPath)
        val savedScrollPosition = if (restoreScrollPosition && directoryPath != null) {
            stateModel.documentState.directoryScrollPositions[directoryPath]
        } else {
            null
        }
        directoryScrollRequest = if (restoreScrollPosition && directoryPath != null) {
            MainDirectoryScrollRequest(++nextDirectoryScrollGeneration, directoryPath, savedScrollPosition)
        } else {
            null
        }
        searchInProgress = searching
        updateSelectionUi()
    }

    private fun directoryPath(directory: File): String =
        directorySnapshot?.takeIf { it.directory.absolutePath == directory.absolutePath }?.canonicalPath
            ?: FilePathPolicy.canonicalOrAbsolute(directory)

    private fun saveCurrentDirectoryScrollPosition() {
        val directory = directorySnapshot?.directory ?: stateModel.documentState.currentDirectory ?: return
        val position = directoryScrollPosition?.invoke() ?: return
        stateModel.documentState.directoryScrollPositions[directoryPath(directory)] = position
    }

    private fun createSearchMetadataReader(): (File) -> BrowserFileMetadata? {
        val directEntries = directorySnapshot?.takeIf {
            it.directory.absolutePath == stateModel.documentState.currentDirectory?.absolutePath
        }?.entries.orEmpty().associateBy { it.path }
        return { file ->
            directEntries[file.absolutePath] ?: if (file.parentFile?.absolutePath in
                MediaLibraryFileObserver.observedDirectories.value) SharedFileCache.attributes.get(file)
            else SharedFileCache.attributes.refresh(file)
        }
    }

    private fun showSearchDirectoryFiles(entries: List<BrowserFileMetadata>, searching: Boolean) {
        val root = stateModel.documentState.currentDirectory ?: return
        showDirectoryFiles(entries.map { it.file }, entries.associateBy { it.path },
            showParent = false, relativePathRoot = root, searching = searching)
    }

    private fun refreshWatchedDirectory(changes: DirectoryChanges) {
        if (stateModel.documentState.selectedTopLevelItem != R.id.nav_directory ||
            stateModel.documentState.currentDirectory?.absolutePath != changes.directoryPath) return
        directorySnapshotLoader.update(changes)
    }

    private fun observeSharedLibraryCache() {
        lifecycleScope.launch {
            var previousPath: String? = null
            var previousVersion = -1L
            MediaLibraryFileObserver.directoryUpdates.revision.collect {
                val directory = stateModel.documentState.currentDirectory ?: return@collect
                val path = directory.absolutePath
                val version = MediaLibraryFileObserver.directoryUpdates.versionOf(path)
                if ((previousPath != path || previousVersion != version) &&
                    version > 0L &&
                    stateModel.documentState.selectedTopLevelItem == R.id.nav_directory &&
                    lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) {
                    directorySnapshotLoader.load(directory)
                    previousPath = path
                    previousVersion = version
                }
            }
        }
    }
    
    private fun onFileClicked(file: File) {
        if (directoryNavigationPending) return
        if (com.subtitleedit.player.PlayerPreferences.getInstance(this).playerModeEnabled &&
            stateModel.mediaSelection.active && file.isFile) {
            if (isAudioOrVideoFile(file)) stateModel.mediaSelection.toggle(file.absolutePath)
            return
        }
        // 处理父目录导航
        if (file.name == "..") {
            // 普通文件选择期间暂时锁定顶部父目录项，避免点击文件夹选择后
            // 意外离开当前目录。复制/移动等目标目录选择仍允许返回上级。
            if (stateModel.documentState.selectedPaths.isNotEmpty() && stateModel.documentState.pendingFileOperation == null) return
            if (stateModel.documentState.pendingFileOperation != null) navigateDestinationUp() else goUpLevel()
            return
        }

        val isDirectory = displayedMetadata[file.absolutePath]?.isDirectory
            ?: (directoryReadOrNull { file.isDirectory } == true)
        if (stateModel.documentState.pendingFileOperation != null) {
            if (isDirectory) {
                navigateDestinationInto(file)
            } else {
                showShortToast("请选择目标文件夹")
            }
            return
        }

        if (stateModel.documentState.selectedPaths.isNotEmpty()) {
            // 选中状态下点击文件或文件夹都只切换选中状态；目录导航通过
            // 退出选择模式后进行，避免选择文件夹时触发列表刷新和跳转。
            toggleSelection(file)
            return
        }
        
        if (isDirectory) {
            // 进入子目录
            navigateIntoDirectory(file)
        } else if (archiveRepository.isRecognizedArchive(file)) {
            if (archiveRepository.isSupportedArchive(file)) {
                archives.showArchiveActions(file)
            } else {
                showShortToast("当前库暂不支持 ${file.extension.uppercase()} 格式")
            }
        } else if (FileUtils.isSubtitleFile(file) || FileTypePolicy.isText(file)) {
            // 打开字幕或文本文件进行编辑
            openFileForEdit(file)
        } else if (com.subtitleedit.player.PlayerPreferences.getInstance(this).playerModeEnabled &&
            (FileUtils.isAudioFile(file) || FileTypePolicy.isVideo(file))
        ) {
            openPlayer(file)
        } else if (FileUtils.isAudioFile(file)) {
            openMediaFileForEdit(file, EditorMediaType.AUDIO)
        } else if (FileTypePolicy.isVideo(file)) {
            openMediaFileForEdit(file, EditorMediaType.VIDEO)
        } else if (FileTypePolicy.isImage(file)) {
            stateModel.imagePreviewFile = file
        } else {
            com.subtitleedit.util.OverwritingToast.makeText(this, "不支持的文件格式", Toast.LENGTH_SHORT).show()
        }
    }

    private fun closeImagePreview() {
        stateModel.imagePreviewFile = null
    }

    private fun shareImagePreview(file: File) {
        try {
            check(file.isFile)
            val uri = FileProvider.getUriForFile(this, "$packageName.provider", file)
            val send = Intent(Intent.ACTION_SEND).apply {
                type = contentResolver.getType(uri)?.takeIf { it.startsWith("image/") } ?: "image/*"
                putExtra(Intent.EXTRA_STREAM, uri)
                clipData = ClipData.newUri(contentResolver, file.name, uri)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            startActivity(Intent.createChooser(send, getString(R.string.media_selection_share)))
        } catch (_: RuntimeException) {
            showShortToast(getString(R.string.directory_image_preview_share_failed))
        }
    }

    private fun navigateToDirectoryBreadcrumb(directory: File): Boolean {
        val current = stateModel.documentState.currentDirectory ?: return false
        if (stateModel.documentState.selectedPaths.isNotEmpty() &&
            stateModel.documentState.pendingFileOperation == null
        ) return false
        if (!directory.isAbsolute || directoryReadOrNull { directory.isDirectory } != true) {
            showShortToast(getString(R.string.directory_not_found))
            return false
        }
        val target = File(directoryPath(directory))
        if (directoryPath(current) == directoryPath(target)) {
            if (searchExpanded || isFileSearchQueryActive()) clearFileSearch(refreshDirectory = true)
            return true
        }

        saveCurrentDirectoryScrollPosition()
        if (loadDirectory(target, restoreScrollPosition = true)) {
            // Back should continue to the target's parent, not a skipped descendant.
            stateModel.documentState.pendingDirectoryHistory = emptyList()
            clearFileSearch(refreshDirectory = false)
            return true
        }
        return false
    }

    private fun navigateIntoDirectory(directory: File) {
        val previousDirectory = stateModel.documentState.currentDirectory ?: return
        saveCurrentDirectoryScrollPosition()
        val wasSearching = isFileSearchQueryActive()
        val historyEntries = if (wasSearching) {
            FileBrowserNavigation.historyForSearchResult(previousDirectory, directory)
        } else {
            listOf(previousDirectory)
        }
        if (wasSearching) {
            clearFileSearch(refreshDirectory = false)
        }

        if (loadDirectory(directory, restoreScrollPosition = true)) {
            stateModel.documentState.pendingDirectoryHistory = stateModel.documentState.directoryHistory + historyEntries
        }
    }

    private fun isFileSearchQueryActive(): Boolean =
        stateModel.documentState.isFileSearchActive && stateModel.documentState.searchQuery.isNotBlank()

    private fun clearFileSearch(refreshDirectory: Boolean) {
        stateModel.documentState.isFileSearchActive = false
        stateModel.documentState.searchQuery = ""
        searchExpanded = false
        searchInProgress = false
        directorySearchController.cancel()
        if (refreshDirectory) displayDirectoryFiles()
        else publishScreenState()
    }

    private fun enterSelectionMode(file: File) {
        if (directoryNavigationPending) return
        if (com.subtitleedit.player.PlayerPreferences.getInstance(this).playerModeEnabled &&
            stateModel.mediaSelection.active) {
            if (isAudioOrVideoFile(file)) stateModel.mediaSelection.select(file.absolutePath)
            return
        }
        if (file.name == ".." || stateModel.documentState.pendingFileOperation != null) return
        if (file.absolutePath in stateModel.documentState.selectedPaths) {
            toggleSelection(file)
            return
        }
        stateModel.documentState.pendingFileOperation = null
        stateModel.documentState.selectedPaths.add(file.absolutePath)
        updateSelectionUi()
    }

    private fun toggleSelection(file: File) {
        if (!stateModel.documentState.selectedPaths.add(file.absolutePath)) stateModel.documentState.selectedPaths.remove(file.absolutePath)
        if (stateModel.documentState.selectedPaths.isEmpty()) exitSelectionMode() else updateSelectionUi()
    }

    private fun selectAllVisibleFiles() {
        if (com.subtitleedit.player.PlayerPreferences.getInstance(this).playerModeEnabled &&
            stateModel.mediaSelection.active) {
            stateModel.mediaSelection.updateVisiblePaths(visibleFiles.filter(::isAudioOrVideoFile).map { it.absolutePath })
            stateModel.mediaSelection.selectVisible(com.subtitleedit.ui.MediaLibrarySelectionAction.SELECT_ALL)
            return
        }
        if (visibleFiles.isNotEmpty() && visibleFiles.all { it.absolutePath in stateModel.documentState.selectedPaths }) {
            exitSelectionMode()
            return
        }
        stateModel.documentState.selectedPaths.addAll(visibleFiles.map { it.absolutePath })
        updateSelectionUi()
    }

    private fun selectRangeBetweenSelectedFiles() {
        if (com.subtitleedit.player.PlayerPreferences.getInstance(this).playerModeEnabled &&
            stateModel.mediaSelection.active) {
            stateModel.mediaSelection.selectVisible(com.subtitleedit.ui.MediaLibrarySelectionAction.SELECT_RANGE)
            return
        }
        val selectedIndices = visibleFiles.mapIndexedNotNull { index, file ->
            index.takeIf { file.absolutePath in stateModel.documentState.selectedPaths }
        }
        if (selectedIndices.size < 2) {
            showShortToast("请先在当前目录选择两个文件")
            return
        }

        val range = SelectionRangePolicy.contiguousRange(selectedIndices) ?: return
        stateModel.documentState.selectedPaths.addAll(visibleFiles.subList(range.first, range.last + 1).map { it.absolutePath })
        updateSelectionUi()
    }

    private fun selectedFiles(): List<File> = FileSelectionPolicy.existingFiles(stateModel.documentState.selectedPaths)

    private fun updateSelectionUi() = publishScreenState()

    private fun exitSelectionMode() {
        if (activeInstance?.get() !== this) return
        stateModel.documentState.selectedPaths.clear()
        stateModel.documentState.pendingFileOperation = null
        stateModel.documentState.pendingArchiveFile = null
        updateSelectionUi()
    }

    private fun startDestinationSelection(operation: FileOperation) {
        if (selectedFiles().isEmpty()) {
            exitSelectionMode()
            return
        }
        closeImagePreview()
        stateModel.documentState.pendingFileOperation = operation
        updateSelectionUi()
    }

    private fun completeDestinationOperation() {
        if (directoryNavigationPending) return
        val operation = stateModel.documentState.pendingFileOperation ?: return
        val destination = stateModel.documentState.currentDirectory ?: return
        if (operation == FileOperation.EXTRACT) {
            val archive = stateModel.documentState.pendingArchiveFile ?: run {
                cancelDestinationSelection()
                return
            }
            archives.extractArchive(archive, destination)
            return
        }
        val sources = selectedFiles()
        if (sources.isEmpty()) {
            exitSelectionMode()
            return
        }

        transfers.execute(operation, sources, destination)
    }

    private fun cancelDestinationSelection() {
        stateModel.documentState.pendingFileOperation = null
        stateModel.documentState.pendingArchiveFile = null
        updateSelectionUi()
    }

    private fun showSubtitleFormatConvertDialog() {
        subtitleConversion.show(selectedFiles(), stateModel.documentState.selectedPaths.size)
    }

    private fun showSelectedProperties() {
        filePropertiesDialogController.show(selectedFiles())
    }

    private fun showShortToast(message: String) {
        if (activeInstance?.get() !== this) return
        com.subtitleedit.util.OverwritingToast.makeText(this, message, Toast.LENGTH_SHORT).show()
    }
    
    private fun togglePlayerMode() {
        val preferences = com.subtitleedit.player.PlayerPreferences.getInstance(this)
        preferences.playerModeEnabled = !preferences.playerModeEnabled
        if (!preferences.playerModeEnabled) stateModel.mediaSelection.cancel()
        refreshPlayerModeNavigation()
        showShortToast(getString(
            if (preferences.playerModeEnabled) R.string.player_mode_enabled else R.string.player_mode_disabled
        ))
    }

    private fun refreshPlayerModeNavigation() {
        val enabled = com.subtitleedit.player.PlayerPreferences.getInstance(this).playerModeEnabled
        volumeControlStream = if (enabled) AudioManager.STREAM_MUSIC else mainVolumeControlStream ?: volumeControlStream
        if (enabled) playerController.connect()
        else playerModel?.takeIf { it.state.value.currentTrack != null }?.closeSession()
        val current = stateModel.documentState.selectedTopLevelItem
        val target = MainNavigationPolicy.pageForMode(
            current, enabled
        )
        if (target != current) showTopLevelPage(target) else publishScreenState()
    }

    private fun showOnlinePlaceholder() {
        showShortToast(getString(R.string.player_online_soon))
    }

    /** 音声模式：以当前目录的音视频为播放队列，从被点击的文件开始播放。 */
    private fun openPlayer(file: File) {
        val queue = screenState.files.filter(::isAudioOrVideoFile)
        if (queue.isEmpty()) return
        val startIndex = queue.indexOfFirst { it.absolutePath == file.absolutePath }.coerceAtLeast(0)
        openPlayerQueue(queue.map { it.absolutePath }, startIndex, null,
            file.absoluteFile.parent?.let { PlayerQueueSource(PlayerQueueSourceKind.DIRECTORY, it) })
    }

    private fun openPlayerQueue(paths: List<String>, startIndex: Int, mode: PlayerPlayMode?,
        queueSource: PlayerQueueSource?) {
        if (!com.subtitleedit.player.PlayerPreferences.getInstance(this).playerModeEnabled) {
            startActivity(Intent(this, com.subtitleedit.player.PlayerActivity::class.java).apply {
                putStringArrayListExtra(com.subtitleedit.player.PlayerActivity.EXTRA_PLAYLIST, ArrayList(paths))
                putExtra(com.subtitleedit.player.PlayerActivity.EXTRA_START_INDEX, startIndex)
                mode?.let { putExtra(com.subtitleedit.player.PlayerActivity.EXTRA_PLAY_MODE, it.name) }
                putPlayerQueueSource(queueSource)
            })
            return
        }
        val tracks = paths.map { path ->
            val file = File(path)
            PlayerTrack(path, file.name, FileTypePolicy.isVideo(file))
        }
        playerController.connect().openQueue(tracks, startIndex, mode, queueSource)
    }

    private fun openMediaFileForEdit(
        mediaFile: File,
        mediaType: EditorMediaType
    ) = mediaOpenController.open(mediaFile, mediaType)

    /**
     * 当存在多个同名字幕文件时，弹出选择对话框
     */
    private fun openMediaWithSubtitle(
        mediaFile: File,
        mediaType: EditorMediaType,
        subtitleFile: File?
    ) {
        val intent = Intent(this, EditorActivity::class.java)
        intent.putExtra(EditorActivity.EXTRA_FILE_PATH, mediaFile.absolutePath)
        intent.putExtra(EditorActivity.EXTRA_MEDIA_TYPE, mediaType.name)
        intent.putExtra(EditorActivity.EXTRA_IS_AUDIO_FILE, mediaType == EditorMediaType.AUDIO)
        intent.putExtra(
            EditorActivity.EXTRA_INSPECT_MP3,
            mediaType == EditorMediaType.AUDIO && mediaFile.extension.equals("mp3", ignoreCase = true)
        )
        if (subtitleFile != null) {
            intent.putExtra(EditorActivity.EXTRA_SUBTITLE_FILE_PATH, subtitleFile.absolutePath)
        }
        startActivity(intent)
    }

    private fun navigateDestinationInto(directory: File) {
        val current = stateModel.documentState.currentDirectory ?: return
        saveCurrentDirectoryScrollPosition()
        if (loadDirectory(directory, restoreScrollPosition = true)) {
            stateModel.documentState.pendingDirectoryHistory = stateModel.documentState.directoryHistory + current
        }
    }

    private fun navigateDestinationUp(): Boolean {
        val current = stateModel.documentState.currentDirectory ?: return false
        val storageRoot = getDefaultDirectory()
        val currentPath = runCatching { current.canonicalPath }.getOrElse { current.absolutePath }
        val rootPath = runCatching { storageRoot.canonicalPath }.getOrElse { storageRoot.absolutePath }
        if (currentPath == rootPath) return false

        val target = current.parentFile ?: return false
        if (!target.isReadableDirectory()) return false
        saveCurrentDirectoryScrollPosition()
        if (loadDirectory(target, restoreScrollPosition = true)) {
            val historyTarget = stateModel.documentState.directoryHistory.lastOrNull()
            val historyPath = historyTarget?.let { history ->
                runCatching { history.canonicalPath }.getOrElse { history.absolutePath }
            }
            stateModel.documentState.pendingDirectoryHistory =
                if (historyPath == FilePathPolicy.canonicalOrAbsolute(target)) {
                    stateModel.documentState.directoryHistory.dropLast(1)
                } else emptyList()
            return true
        }
        return false
    }
    
    private fun goUpLevel() {
        if (stateModel.documentState.directoryHistory.isNotEmpty()) {
            saveCurrentDirectoryScrollPosition()
            val history = stateModel.documentState.directoryHistory
            if (loadDirectory(history.last(), restoreScrollPosition = true)) {
                stateModel.documentState.pendingDirectoryHistory = history.dropLast(1)
            }
        } else if (hasNavigableParentDirectory()) {
            stateModel.documentState.currentDirectory?.parentFile?.let { parent ->
                saveCurrentDirectoryScrollPosition()
                loadDirectory(parent, restoreScrollPosition = true)
            }
        }
    }

    private fun hasNavigableParentDirectory(): Boolean {
        val current = stateModel.documentState.currentDirectory ?: return false
        val storageRoot = getDefaultDirectory()
        val currentPath = runCatching { current.canonicalPath }.getOrElse { current.absolutePath }
        val rootPath = runCatching { storageRoot.canonicalPath }.getOrElse { storageRoot.absolutePath }
        if (currentPath == rootPath) return false
        val parent = current.parentFile ?: return false
        return parent.isReadableDirectory()
    }
    
    private fun openFileForEdit(file: File) {
        val intent = Intent(this, EditorActivity::class.java)
        intent.putExtra(EditorActivity.EXTRA_FILE_PATH, file.absolutePath)
        startActivity(intent)
    }
    
    private fun handleBackNavigation() {
        if (stateModel.imagePreviewFile != null) {
            if (stateModel.documentState.selectedPaths.isNotEmpty()) {
                exitSelectionMode()
            } else {
                closeImagePreview()
            }
            return
        }
        if (stateModel.mediaSelection.active) {
            stateModel.mediaSelection.cancel()
            return
        }
        if (stateModel.documentState.selectedTopLevelItem == R.id.nav_directory && directoryNavigationPending) {
            // History still belongs to the displayed folder until the pending jump succeeds.
            directorySnapshot?.let {
                loadDirectory(it.directory, restoreScrollPosition = true)
                return
            }
        }
        if (stateModel.documentState.selectedTopLevelItem == R.id.nav_directory &&
            stateModel.documentState.selectedPaths.isEmpty() &&
            stateModel.documentState.pendingFileOperation == null && searchExpanded
        ) {
            closeFileSearch()
            return
        }
        when (MainBackNavigationPolicy.decide(
            isDirectorySelected = stateModel.documentState.selectedTopLevelItem == R.id.nav_directory,
            hasPendingFileOperation = stateModel.documentState.pendingFileOperation != null,
            hasSelection = stateModel.documentState.selectedPaths.isNotEmpty(),
            hasDirectoryHistory = stateModel.documentState.directoryHistory.isNotEmpty(),
            hasParentDirectory = hasNavigableParentDirectory()
        )) {
            MainBackNavigationPolicy.Decision.DELEGATE_TO_TOP_LEVEL -> {
                // Top-level pages are hosted by Compose. Nested pages publish
                // their back action through the shared toolbar state.
                if (customToolbarHasBack) {
                    lastBackExitPromptAt = 0L
                    customToolbarBack?.invoke()
                } else if (MainNavigationPolicy.isAuxiliaryPage(
                    stateModel.documentState.selectedTopLevelItem,
                    com.subtitleedit.player.PlayerPreferences.getInstance(this).playerModeEnabled
                )) {
                    lastBackExitPromptAt = 0L
                    showTopLevelPage(R.id.nav_directory)
                } else {
                    finishFromBackNavigation()
                }
            }
            MainBackNavigationPolicy.Decision.NAVIGATE_DESTINATION -> {
                lastBackExitPromptAt = 0L
                if (!navigateDestinationUp()) cancelDestinationSelection()
            }
            MainBackNavigationPolicy.Decision.EXIT_SELECTION -> {
                lastBackExitPromptAt = 0L
                exitSelectionMode()
            }
            MainBackNavigationPolicy.Decision.GO_UP_LEVEL -> {
                lastBackExitPromptAt = 0L
                goUpLevel()
            }
            MainBackNavigationPolicy.Decision.FINISH -> finishFromBackNavigation()
        }
    }

    private fun finishFromBackNavigation() {
        val now = System.currentTimeMillis()
        if (now - lastBackExitPromptAt <= BACK_EXIT_CONFIRM_WINDOW_MS) {
            lastBackExitPromptAt = 0L
            playerModel?.pauseForAppExit()
            backNavigationCallback.isEnabled = false
            onBackPressedDispatcher.onBackPressed()
        } else {
            lastBackExitPromptAt = now
            showShortToast("再按一次返回键退出")
        }
    }

}
