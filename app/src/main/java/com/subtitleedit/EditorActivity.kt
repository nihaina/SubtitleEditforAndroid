package com.subtitleedit

import android.app.AlertDialog
import android.content.ClipData
import android.content.Intent
import android.content.res.Configuration
import android.graphics.Color
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.Bundle
import android.util.Log
import android.view.Gravity
import android.view.Menu
import android.view.MenuItem
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import com.subtitleedit.filepicker.AppFilePickerContracts
import androidx.activity.viewModels
import androidx.activity.OnBackPressedCallback
import androidx.appcompat.app.AppCompatActivity
import androidx.coordinatorlayout.widget.CoordinatorLayout
import androidx.core.content.ContextCompat
import androidx.core.content.FileProvider
import androidx.core.view.doOnPreDraw
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import androidx.recyclerview.widget.SimpleItemAnimator
import com.subtitleedit.adapter.SubtitleAdapter
import com.subtitleedit.adapter.TranslationPreviewItem
import com.subtitleedit.databinding.ActivityEditorBinding
import com.subtitleedit.repository.MediaRepository
import com.subtitleedit.editor.EditorMediaType
import com.subtitleedit.editor.EditorMediaDocumentController
import com.subtitleedit.util.SubtitleFormatPolicy
import com.subtitleedit.util.SubtitleStableRange
import com.subtitleedit.util.SubtitleSerialization
import com.subtitleedit.util.SelectionRangePolicy
import com.subtitleedit.editor.EditorPlaybackController
import com.subtitleedit.editor.EditorSearchController
import com.subtitleedit.editor.EditorSourcePreviewController
import com.subtitleedit.editor.EditorSourceLineEditController
import com.subtitleedit.editor.EditorSourceTextEdit
import com.subtitleedit.editor.EditorSourceViewCoordinator
import com.subtitleedit.editor.EditorSourceWaveformSyncController
import com.subtitleedit.editor.EditorSubtitleDialogController
import com.subtitleedit.editor.EditorConfirmationDialogController
import com.subtitleedit.editor.EditorHistoryCoordinator
import com.subtitleedit.editor.EditorColorPickerDialog
import com.subtitleedit.editor.EditorAlignmentPickerDialog
import com.subtitleedit.editor.EditorCoordinatePickerView
import com.subtitleedit.editor.EditorFontPickerDialog
import com.subtitleedit.editor.EditorWebVttStyleDialog
import com.subtitleedit.editor.EditorFileSessionController
import com.subtitleedit.editor.EditorListOperationsController
import com.subtitleedit.editor.EditorSourceViewState
import com.subtitleedit.editor.EditorSaveSessionController
import com.subtitleedit.editor.EditorListPresentationController
import com.subtitleedit.editor.EditorSubtitlePreviewController
import com.subtitleedit.editor.EditorTextPreviewDialog
import com.subtitleedit.editor.EditorTextTranslationPreview
import com.subtitleedit.editor.EditorTranscribeController
import com.subtitleedit.editor.EditorTranslationController
import com.subtitleedit.editor.EditorTtsController
import com.subtitleedit.editor.EditorVideoFullscreenController
import com.subtitleedit.editor.EditorWaveformController
import com.subtitleedit.editor.EditorMenuController
import com.subtitleedit.editor.EditorLifecycleCoordinator
import com.subtitleedit.editor.EditorCoordinator
import com.subtitleedit.editor.EditorNavigationCoordinator
import com.subtitleedit.editor.EditorStateCoordinator
import com.subtitleedit.util.DraftManager
import com.subtitleedit.util.FileUtils
import com.subtitleedit.util.FileTypePolicy
import com.subtitleedit.util.CutPasteController
import com.subtitleedit.util.SettingsManager
import com.subtitleedit.util.SubtitleEntryOps
import com.subtitleedit.util.SubtitleTextSplitOps
import com.subtitleedit.util.SubtitleFormattingTagOps
import com.subtitleedit.util.SubtitleStyleOps
import com.subtitleedit.util.SubtitleFontOps
import com.subtitleedit.util.SubtitleAlignmentOps
import com.subtitleedit.util.SubtitleCoordinate
import com.subtitleedit.util.SubtitleCoordinateOps
import com.subtitleedit.util.SubtitleFontManager
import com.subtitleedit.model.SubtitleEntry
import com.subtitleedit.audio.Mp3FileIssues
import com.subtitleedit.util.SubtitleParser
import com.subtitleedit.util.subtitle.WebVttSubtitleFormatHandler
import com.subtitleedit.util.subtitle.WebVttBrowserPreview
import com.subtitleedit.util.SubtitleSourceSynchronizer
import com.subtitleedit.view.SourceEditorView
import com.subtitleedit.util.TimeUtils
import com.subtitleedit.util.subtitle.SubtitleDocument
import java.io.File
import java.io.FileOutputStream
import java.nio.charset.Charset
import java.nio.charset.StandardCharsets
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.repeatOnLifecycle

/**
 * 字幕编辑界面
 * 支持点击编辑、长按菜单、多选、复制粘贴功能
 * 支持草稿箱功能
 * 支持源视图模式（用于 TXT 文件）
 */
class EditorActivity : AppCompatActivity() {

    private lateinit var binding: ActivityEditorBinding
    private lateinit var subtitleAdapter: SubtitleAdapter
    private val stateModel: EditorViewModel by viewModels {
        EditorViewModelFactory(
            (application as SubtitleEditApplication).dependencies.subtitleRepository
        )
    }

    private var suppressSourceViewChanges = false
    private val sourceViewState = EditorSourceViewState()
    private var sourceViewHasPendingEdits: Boolean
        get() = sourceViewState.pendingEdits
        set(value) { sourceViewState.pendingEdits = value }
    /** A source-view operation is waiting for its background full parse. */
    private var sourceHistorySyncPending = false
    /** Monotonically increasing token for each full source synchronization request. */
    private var nextSourceSyncToken = 0L
    private var activeSourceSyncRequest: SourceSyncRequest? = null
    /** onStop records this; onStart resumes only when the previous job is no longer active. */
    private var sourceSyncNeedsResume = false
    /** A cross-mode source history operation is resolving the list rows in the background. */
    private var sourceListHistorySyncPending = false
    private var sourceViewTransitionJob: Job? = null
    private var sourceListParseJob: Job? = null
    /** Only the latest media selection may update playback and MP3 inspection state. */
    private var mediaLoadJob: Job? = null

    private data class SourceSyncRequest(
        val token: Long,
        val generation: Long
    )

    private enum class SourceSyncStatus {
        SUCCESS,
        FAILURE,
        CANCELLED,
        BACKGROUND,
        GENERATION_INVALID
    }
    /** URI copies are asynchronous too; stale copies must not write a later selection's state. */
    private var mediaOpenJob: Job? = null
    private var mediaOpenGeneration = 0L
    private var suppressHistoryRecording = false
    private val cutPasteController = CutPasteController()

    private lateinit var sourceWaveformSyncController: EditorSourceWaveformSyncController
    private lateinit var subtitleDialogController: EditorSubtitleDialogController
    private lateinit var confirmationDialogController: EditorConfirmationDialogController
    private lateinit var historyCoordinator: EditorHistoryCoordinator
    private lateinit var sourceViewCoordinator: EditorSourceViewCoordinator
    private lateinit var fileSessionController: EditorFileSessionController
    private lateinit var saveSessionController: EditorSaveSessionController
    private val mediaDocumentController = EditorMediaDocumentController()
    private val listOperationsController = EditorListOperationsController()
    private lateinit var listPresentationController: EditorListPresentationController
    private var pendingListIndexRefreshStart: Int? = null
    private var listRenderVersion = 0L
    private var listLoadingActive = false
    private var runningDeferredListEdit = false
    private lateinit var sourceLineEditController: EditorSourceLineEditController

    private lateinit var translationController: EditorTranslationController
    private lateinit var transcribeController: EditorTranscribeController
    private lateinit var textPreviewDialog: EditorTextPreviewDialog
    private lateinit var textTranslationPreview: EditorTextTranslationPreview
    private lateinit var ttsController: EditorTtsController
    private lateinit var searchController: EditorSearchController
    private lateinit var editorCoordinator: EditorCoordinator
    private lateinit var sourcePreviewController: EditorSourcePreviewController
    private lateinit var mediaRepository: MediaRepository
    private lateinit var playbackController: EditorPlaybackController
    private lateinit var videoFullscreenController: EditorVideoFullscreenController
    private lateinit var waveformController: EditorWaveformController
    private lateinit var subtitlePreviewController: EditorSubtitlePreviewController
    private var longClickPosition: Int = -1
    private var waveformMediaFile: File? = null
    private var pendingFontPositions: Set<Int>? = null
    private var pendingFontName: String = ""
    private var pendingFontParentDialog: AlertDialog? = null
    private var pendingStyleFontName: String = ""
    private var pendingStyleFontSelection: ((String) -> Unit)? = null

    // Transient video coordinate picking session. The subtitle document remains unchanged until
    // the user confirms the alignment dialog after returning from the picker.
    private var coordinatePickerView: EditorCoordinatePickerView? = null
    private var coordinatePickerBottomBar: LinearLayout? = null
    private var coordinatePickerWasPlaying = false
    private var coordinatePickerOverlayVisibility = View.VISIBLE
    private var coordinatePickerOverlayAlpha = 1f
    private var coordinatePreview: EditorCoordinatePreview? = null
    private var coordinatePickerInitialAlignment: Int? = null
    private var coordinatePickerInitialCoordinate: SubtitleCoordinate? = null
    private var coordinatePickerInitialCoordinateEnabled: Boolean = false
    private var coordinatePickerWasMixed = false
    private var coordinatePickerWasFullscreen = false
    private var coordinatePickerPending = false
    private var coordinatePickerGeneration = 0L

    private val fontFileLauncher = registerForActivityResult(
        AppFilePickerContracts.OpenDocument()
    ) { uri ->
        val positions = pendingFontPositions
        val name = pendingFontName
        val parentDialog = pendingFontParentDialog
        pendingFontPositions = null
        pendingFontName = ""
        pendingFontParentDialog = null
        if (uri != null) {
            val imported = SubtitleFontManager.importFile(this, uri)
            if (imported != null) {
                showSubtitleFontPicker(positions ?: emptySet(), name, parentDialog)
                scheduleSubtitlePreview()
            } else {
                showShortToast("请选择有效的字体文件（TTF、OTF 或 TTC）")
            }
        }
    }

    private val styleFontFileLauncher = registerForActivityResult(
        AppFilePickerContracts.OpenDocument()
    ) { uri ->
        val name = pendingStyleFontName
        val onSelected = pendingStyleFontSelection
        pendingStyleFontName = ""
        pendingStyleFontSelection = null
        if (uri != null) {
            val imported = SubtitleFontManager.importFile(this, uri)
            if (imported != null && onSelected != null) {
                // Reopen the shared font picker with the newly imported local font
                // selected. The style dialog remains underneath and keeps its state.
                showStyleFontPicker(imported.name, onSelected)
            } else if (imported == null) {
                showShortToast("请选择有效的字体文件（TTF、OTF 或 TTC）")
            }
        }
    }

    // 文件选择器
    private val openFileLauncher = registerForActivityResult(
        AppFilePickerContracts.OpenDocument()
    ) { uri ->
        uri?.let { openFileFromUri(it) }
    }
    
    // 保存文件选择器
    private val saveFileLauncher = registerForActivityResult(
        AppFilePickerContracts.CreateDocument("*/*")
    ) { uri ->
        if (uri == null) {
            stateModel.saveCoordinator.cancel()
        } else {
            saveFileToUriAsync(uri)
        }
    }
    
    // 草稿箱选择器
    private val draftLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { result ->
        if (result.resultCode == RESULT_OK) {
            val previewFilePath = result.data?.getStringExtra(
                DraftPreviewActivity.EXTRA_PREVIEW_FILE_PATH
            )
            if (!previewFilePath.isNullOrBlank()) {
                val previewFile = File(previewFilePath)
                val draftFileName = result.data?.getStringExtra(DraftsActivity.EXTRA_DRAFT_FILE_NAME)
                    ?: previewFile.name
                lifecycleScope.launch {
                    try {
                        val content = withContext(Dispatchers.IO) {
                            try {
                                previewFile.readText(Charsets.UTF_8)
                            } finally {
                                previewFile.delete()
                            }
                        }
                        loadDraftContent(content, draftFileName)
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (error: Exception) {
                        showShortToast("读取草稿失败：${error.message ?: "未知错误"}")
                    }
                }
                return@registerForActivityResult
            }

            // Keep accepting results from the older draft picker while it remains in use.
            val content = result.data?.getStringExtra(DraftsActivity.EXTRA_DRAFT_CONTENT) ?: ""
            val draftFileName = result.data?.getStringExtra(DraftsActivity.EXTRA_DRAFT_FILE_NAME) ?: ""
            if (content.isNotEmpty()) {
                loadDraftContent(content, draftFileName)
            }
        }
    }
    
    companion object {
        const val EXTRA_FILE_PATH = "extra_file_path"
        const val EXTRA_IS_AUDIO_FILE = "extra_is_audio_file"
        const val EXTRA_MEDIA_TYPE = "extra_media_type"
        const val EXTRA_SUBTITLE_FILE_PATH = "extra_subtitle_file_path"
        const val EXTRA_INSPECT_MP3 = "extra_inspect_mp3"
        private const val TAG = "EditorActivity"
        private const val BULK_NOTIFY_THRESHOLD = 200
        private const val LARGE_LIST_LOADING_THRESHOLD = 1_000
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityEditorBinding.inflate(layoutInflater)
        setContentView(binding.root)
        mediaRepository = (application as SubtitleEditApplication).dependencies.mediaRepository(cacheDir)
        
        if (!stateModel.initialized) {
            stateModel.filePath = intent.getStringExtra(EXTRA_FILE_PATH) ?: ""
            stateModel.mediaType = if (intent.hasExtra(EXTRA_MEDIA_TYPE)) {
                EditorMediaType.fromIntentValue(intent.getStringExtra(EXTRA_MEDIA_TYPE))
            } else if (intent.getBooleanExtra(EXTRA_IS_AUDIO_FILE, false)) {
                EditorMediaType.AUDIO
            } else {
                EditorMediaType.SUBTITLE_ONLY
            }
            stateModel.subtitleFilePath = intent.getStringExtra(EXTRA_SUBTITLE_FILE_PATH) ?: ""

            if (stateModel.filePath.isNotEmpty()) {
                if (stateModel.mediaType.hasPlayableMedia) {
                    stateModel.currentFile = File(stateModel.filePath)
                    if (stateModel.subtitleFilePath.isNotEmpty()) {
                        stateModel.subtitleFile = File(stateModel.subtitleFilePath)
                    }
                } else {
                    stateModel.currentFile = File(stateModel.filePath)
                }
            }
            stateModel.initialized = true
        }
        
        setupToolbar()
        setupRecyclerView()
        listPresentationController = EditorListPresentationController(
            adapter = { subtitleAdapter },
            entries = { stateModel.subtitleEntries },
            selectedIds = {
                if (::subtitleAdapter.isInitialized) {
                    subtitleAdapter.getSelectedEntries().mapTo(mutableSetOf()) { it.first.stableId }
                } else emptySet()
            },
            updateSelectedCount = ::updateSelectedCountDisplay
        )
        setupSourceView()
        textTranslationPreview = EditorTextTranslationPreview(
            this, binding.sourceViewContainer, binding.etSourceView, ::invalidateOptionsMenu, ::showShortToast
        )
        fileSessionController = EditorFileSessionController(this, stateModel.subtitleRepository)
        saveSessionController = EditorSaveSessionController(this, stateModel.subtitleRepository)
        setupHistoryCoordinator()
        sourceViewCoordinator = EditorSourceViewCoordinator(
            format = { stateModel.currentFormat },
            peekUndo = { stateModel.peekUndo() },
            entries = { stateModel.subtitleEntries },
            applyEntries = ::applySourceViewEntries,
            setEntriesGeneration = {
                stateModel.documentState.sourceViewEntriesGeneration =
                    stateModel.documentState.sourceViewEditGeneration
            },
            clearPendingEdits = { sourceViewHasPendingEdits = false }
        )
        setupSubtitleDialogController()
        confirmationDialogController = EditorConfirmationDialogController(this) { stateModel.hasUnsavedChanges }
        setupSearchController()
        setupPlaybackController()
        setupWaveformController()
        setupSubtitlePreviewController()
        setupAiControllers()
        setupMediaActions()
        setupVideoPanel()
        val requestedMp3Inspection = if (intent.hasExtra(EXTRA_INSPECT_MP3)) {
            intent.getBooleanExtra(EXTRA_INSPECT_MP3, false)
        } else {
            null
        }
        val lifecycleCoordinator = EditorLifecycleCoordinator(
            binding = binding,
            subtitleAdapter = subtitleAdapter,
            sourcePreview = sourcePreviewController,
            sourceWaveformSync = sourceWaveformSyncController,
            subtitlePreview = if (::subtitlePreviewController.isInitialized) subtitlePreviewController else null,
            playback = playbackController,
            waveform = waveformController,
            tts = ttsController,
            translation = translationController,
            transcribe = transcribeController,
            videoFullscreen = if (::videoFullscreenController.isInitialized) videoFullscreenController else null,
            mediaRelease = { mediaRepository.release() },
            isDocumentLoaded = { stateModel.documentLoaded },
            isSourceMode = { stateModel.isSourceViewMode },
            hasPendingSourceEdits = { sourceViewHasPendingEdits },
            hasPendingSourceHistorySync = {
                sourceHistorySyncPending || sourceSyncNeedsResume || sourceListHistorySyncPending
            },
            recordSourceSyncBackground = ::recordSourceSyncBackground,
            snapshotSource = { snapshotSourceViewContentIfNeeded() },
            scheduleSourcePreview = { scheduleSourceViewPreview() },
            scheduleSubtitlePreview = { scheduleSubtitlePreview() },
            cancelSourceParse = {
                // A list-mode source-history parse is the authoritative recovery for the
                // already-applied undo/redo operation. Let it finish while the Activity is in
                // the background; cancelling it would leave the list and preview on the old
                // rows with no source-view callback available to restart it.
                if (!sourceListHistorySyncPending) {
                    sourceListParseJob?.cancel()
                    sourceListParseJob = null
                }
            },
            savePlaybackState = { position, speed ->
                stateModel.playbackPositionMs = position
                stateModel.playbackSpeed = speed
            },
            saveSelectedIndices = { indices -> stateModel.selectedIndices = indices },
            saveSourceScroll = { offset -> stateModel.savedScrollPosition = offset },
            saveListScroll = { position, offset ->
                stateModel.savedFirstVisibleItemPosition = position
                stateModel.savedScrollPosition = offset
            }
        )
        val navigationCoordinator = EditorNavigationCoordinator(
            activity = this,
            subtitleAdapter = subtitleAdapter,
            isVideoFullscreen = { stateModel.isVideoFullscreen },
            exitVideoFullscreen = ::exitVideoFullscreen,
            cancelSelection = ::cancelSelection,
            documentState = stateModel.documentState,
            finishPendingEdits = ::finishWaveformEdits,
            saveAndFinish = { saveFile(SaveContinuation.FINISH) },
            finishWithoutSaving = ::finish
        )
        editorCoordinator = EditorCoordinator(
            menu = EditorMenuController(this, ::handleEditorMenuAction),
            lifecycle = lifecycleCoordinator,
            navigation = navigationCoordinator,
            state = EditorStateCoordinator(
                lifecycleOwner = this,
                state = stateModel.uiState,
                effects = stateModel.effects,
                onStateChanged = { state, previous ->
                    if (previous == null ||
                        previous.isSourceViewMode != state.isSourceViewMode ||
                        previous.selectedIndices != state.selectedIndices ||
                        previous.documentLoaded != state.documentLoaded
                    ) stateModel.onEvent(EditorEvent.RequestOptionsMenuRefresh)
                },
                invalidateMenu = ::invalidateOptionsMenu,
                showMessage = ::showShortToast
            )
        )
        editorCoordinator.bindNavigation()
        editorCoordinator.bindState()
        // Back from the transient coordinate editor means cancel the coordinate session first.
        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                if (coordinatePickerView != null) {
                    finishCoordinatePicker(confirm = false)
                } else if (coordinatePickerPending) {
                    cancelPendingCoordinatePicker()
                } else if (!textTranslationPreview.close()) {
                    isEnabled = false
                    onBackPressedDispatcher.onBackPressed()
                    isEnabled = true
                }
            }
        })
        
        if (stateModel.documentLoaded) {
            restoreDocumentState()
            if (stateModel.mediaType.hasPlayableMedia && stateModel.filePath.isNotEmpty()) {
                loadMediaFile(
                    stateModel.subtitleFilePath,
                    restoreDocument = true,
                    inspectMp3 = requestedMp3Inspection
                )
            }
        } else if (intent.action == Intent.ACTION_VIEW && intent.data != null) {
            openFileFromUri(requireNotNull(intent.data))
        } else if (stateModel.filePath.isNotEmpty()) {
            if (stateModel.mediaType.hasPlayableMedia) {
                loadMediaFile(
                    stateModel.subtitleFilePath,
                    inspectMp3 = requestedMp3Inspection
                )
            } else {
                loadFile()
            }
        }
    }

    private fun setupToolbar() {
        setSupportActionBar(binding.toolbar)
        supportActionBar?.setDisplayHomeAsUpEnabled(true)
        supportActionBar?.setDisplayShowHomeEnabled(true)
        supportActionBar?.title = "未命名"
        
        binding.toolbar.setNavigationOnClickListener {
            if (!textTranslationPreview.close()) editorCoordinator.onNavigateUp()
        }
        
        binding.toolbar.setOnMenuItemClickListener { menuItem ->
            handleMenuClick(menuItem)
        }
    }
    
    override fun onCreateOptionsMenu(menu: Menu): Boolean = true

    override fun onPrepareOptionsMenu(menu: Menu): Boolean = editorCoordinator.prepareMenu(
        menuView = menu,
        sourceMode = stateModel.isSourceViewMode,
        selectedCount = if (::subtitleAdapter.isInitialized) subtitleAdapter.getSelectedCount() else 0,
        undo = if (sourceHistorySyncPending || sourceListHistorySyncPending) null else if (stateModel.isSourceViewMode) {
            stateModel.peekUndoWithoutSelection()
        } else stateModel.peekUndo(),
        redo = if (sourceHistorySyncPending || sourceListHistorySyncPending) null else if (stateModel.isSourceViewMode) {
            stateModel.peekRedoWithoutSelection()
        } else stateModel.peekRedo(),
        sourceTransitioning = stateModel.isSourceViewTransitioning ||
            sourceViewTransitionJob?.isActive == true || sourceHistorySyncPending ||
            sourceListHistorySyncPending,
        showTextTranslation = canPreviewTextTranslation(),
        textTranslationActive = textTranslationPreview.active,
        textTranslationRunning = textTranslationPreview.running
    )

    private fun handleMenuClick(item: MenuItem): Boolean = editorCoordinator.handleMenu(item)

    private fun handleEditorMenuAction(action: EditorMenuController.Action) {
        val closedPreview = textTranslationPreview.close()
        if ((sourceHistorySyncPending || sourceListHistorySyncPending) &&
            action == EditorMenuController.Action.SEARCH
        ) {
            showShortToast("正在同步，请稍候")
            return
        }
        if (sourceListHistorySyncPending && action == EditorMenuController.Action.SAVE) {
            showShortToast("正在同步，请稍候")
            return
        }
        when (action) {
            EditorMenuController.Action.UNDO -> undoEdit()
            EditorMenuController.Action.REDO -> redoEdit()
            EditorMenuController.Action.NEW -> newFile()
            EditorMenuController.Action.OPEN -> openFile()
            EditorMenuController.Action.SAVE -> saveFile()
            EditorMenuController.Action.SAVE_AS -> saveFileAs()
            EditorMenuController.Action.ENCODING -> showEncodingDialog()
            EditorMenuController.Action.SOURCE_VIEW -> toggleSourceView()
            EditorMenuController.Action.MERGE -> showMergeSubtitlesDialog()
            EditorMenuController.Action.SEARCH -> searchController.show()
            EditorMenuController.Action.SELECT_ALL -> selectAllSubtitles()
            EditorMenuController.Action.SELECT_RANGE -> selectRangeBetweenSelectedSubtitles()
            EditorMenuController.Action.SAVE_DRAFT -> saveDraft()
            EditorMenuController.Action.DRAFTS -> openDrafts()
            EditorMenuController.Action.TEXT_TRANSLATION -> {
                if (!closedPreview && canPreviewTextTranslation()) {
                    if (binding.searchBar.visibility == View.VISIBLE) searchController.hide()
                    textTranslationPreview.start()
                }
            }
        }
    }

    private fun canPreviewTextTranslation(): Boolean = stateModel.isSourceViewMode &&
        stateModel.currentFormat == SubtitleParser.SubtitleFormat.TXT && !stateModel.isSourceViewTransitioning

    private fun setupRecyclerView() {
        subtitleAdapter = SubtitleAdapter(
            onItemClick = { _, _ -> },
            onItemLongClick = { _, position ->
                showContextMenu(position)
            },
            onTimeClick = { entry, position, isStartTime ->
                showTimeEditDialog(entry, position, isStartTime)
            },
            onTextClick = { entry, position ->
                showTextEditDialog(entry, position)
            },
            onJumpToTimeClick = { entry, _ ->
                jumpToSubtitleTime(entry)
            },
            onSetTimeClick = { entry, _ ->
                setSubtitleTimeToCurrentPosition(entry)
            },
            hasPlayableMedia = stateModel.mediaType.hasPlayableMedia,
            onFormatMetadataClick = { _, position ->
                if (stateModel.currentFormat == SubtitleParser.SubtitleFormat.VTT) {
                    showSubtitleAlignmentPicker(setOf(position))
                }
            },
            onSelectionChanged = {
                recordListSelectionChange()
                updateSelectedCountDisplay()
            }
        )
        
        binding.rvSubtitles.apply {
            layoutManager = LinearLayoutManager(this@EditorActivity)
            adapter = subtitleAdapter
            (itemAnimator as? SimpleItemAnimator)?.supportsChangeAnimations = false
            // 滑块大跨度定位时复用更多已绑定行，减少文本测量和 ViewHolder 重绑。
            setItemViewCacheSize(12)
        }
        lifecycleScope.launch {
            lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
                while (isActive) {
                    delay(400)
                    if (!stateModel.isSourceViewMode && binding.rvSubtitles.visibility == View.VISIBLE) {
                        subtitleAdapter.refreshVisibleTimeConflicts(
                            binding.rvSubtitles, stateModel.subtitleEntries
                        )
                    }
                }
            }
        }
    }
    
    private fun setupSourceView() {
        sourceLineEditController = EditorSourceLineEditController(
            lineCount = binding.etSourceView::getDocumentLineCount,
            lineText = binding.etSourceView::getDocumentLineText,
            currentFormat = { stateModel.currentFormat },
            entries = { stateModel.subtitleEntries }
        )
        sourcePreviewController = EditorSourcePreviewController(
            scope = lifecycleScope,
            isSourceViewMode = { stateModel.isSourceViewMode },
            suppressSourceViewChanges = { suppressSourceViewChanges },
            editGeneration = { stateModel.documentState.sourceViewEditGeneration },
            currentFormat = { stateModel.currentFormat },
            snapshotContent = ::snapshotSourceViewContentIfNeeded,
            onParsed = ::applySourcePreview
        )
        binding.etSourceView.addOnDocumentChangeListener { change ->
            textTranslationPreview.close()
            if (stateModel.isSourceViewMode && !suppressSourceViewChanges && !sourceHistorySyncPending) {
                // Keep the last displayed timing preview in history, then let
                // the user's source edit supersede any queued timing results.
                val interruptedDrag = stateModel.waveformSourceEditsPending
                if (interruptedDrag) {
                    sourceWaveformSyncController.finishVisibleAndCancel()
                    stateModel.discardWaveformSourceEdits()
                    waveformController.finishSubtitleDrag()
                }
                val beforeText = stateModel.sourceHistoryTextSnapshot
                val updatedText = binding.etSourceView.getDocumentText()
                val edit = EditorSourceTextEdit.fromRanges(
                    before = beforeText,
                    after = updatedText,
                    oldStart = change.startOffset,
                    oldEnd = change.oldEndOffset,
                    newStart = change.startOffset,
                    newEnd = change.newEndOffset,
                    lineNumber = change.startLine
                )
                recordSourceTextEdit(edit, beforeText)
                stateModel.sourceHistoryTextSnapshot = updatedText
                stateModel.setSourceDocumentContent(updatedText)
                // The current full snapshot was already built above. Reuse it for preview and
                // lifecycle operations instead of rebuilding the whole source document later.
                sourceViewHasPendingEdits = false
                stateModel.documentState.sourceViewEditGeneration++
                // SourceEditorView keeps one editable block per physical line. The history item
                // itself retains only this edit's range.
                updateFormatInfo()
                sourceLineEditController.invalidateLineIndex(change.startLine)
                if (!interruptedDrag && applyBlankSourceLineEdit(beforeText, updatedText, edit)) {
                    scheduleSubtitlePreview()
                    return@addOnDocumentChangeListener
                }
                if (interruptedDrag || sourceLineEditController.requiresFullParse(
                        before = beforeText,
                        after = updatedText,
                        format = stateModel.currentFormat,
                        startOffset = change.startOffset,
                        oldEndOffset = change.oldEndOffset,
                        newEndOffset = change.newEndOffset
                    )
                ) {
                    sourceViewHasPendingEdits = true
                    scheduleSourceViewPreview()
                    return@addOnDocumentChangeListener
                }
                val appliedLocally = applySimpleSourceLineChange(
                    change.startLine,
                    change.oldLineCount,
                    change.newLineCount
                )
                val appliedBlockLocally = !appliedLocally && applySourceBlockChange(
                    before = beforeText,
                    after = updatedText,
                    startLine = change.startLine,
                    oldLineCount = change.oldLineCount,
                    newLineCount = change.newLineCount,
                    oldStartOffset = change.startOffset,
                    newStartOffset = change.startOffset
                )
                if (appliedLocally || appliedBlockLocally) {
                    if (stateModel.mediaType == EditorMediaType.VIDEO) scheduleSubtitlePreview()
                } else {
                    // Keep the last valid row model while the edit is malformed or uses a cue
                    // construct that cannot be reconciled safely from one source block.
                    sourceViewHasPendingEdits = true
                    scheduleSourceViewPreview()
                }
            }
        }
    }
    
    private fun setupSubtitleDialogController() {
        subtitleDialogController = EditorSubtitleDialogController(
            context = this,
            ensureListMode = ::ensureListMode,
            currentFormat = { stateModel.currentFormat },
            entryAt = { position -> stateModel.subtitleEntries.getOrNull(position)?.copy() },
            commitEdit = ::commitSingleEdit,
            onUpdated = ::showShortToast,
            showMessage = ::showShortToast
        )
    }

    private fun setupHistoryCoordinator() {
        historyCoordinator = EditorHistoryCoordinator(
            stateModel = stateModel,
            documentState = stateModel.documentState,
            selectedIds = {
                if (::subtitleAdapter.isInitialized) {
                    subtitleAdapter.getSelectedEntries().mapTo(mutableSetOf()) { it.first.stableId }
                } else emptySet()
            },
            sourceMode = { stateModel.isSourceViewMode },
            applyOperation = ::applySourceHistoryOperation,
            invalidateMenu = ::invalidateOptionsMenu,
            renderListResult = ::applyListHistoryResult
        )
    }

    private fun setupSearchController() {
        searchController = EditorSearchController(
            context = this,
            binding = binding,
            subtitleAdapter = subtitleAdapter,
            isSourceViewMode = { stateModel.isSourceViewMode },
            ignoreSourceChanges = { suppressSourceViewChanges },
            entries = { stateModel.subtitleEntries },
            replaceSourceContent = { content ->
                replaceSourceViewContent(content)
            },
            applyEntryUpdates = { updates ->
                val change = commitListEdit(
                    EditorCommand.UpdateTexts(updates.map { it.index to it.newText })
                )
                change?.let { renderCommittedListEdit(it, includeNeighbors = false) }
                change?.result?.removedCount ?: 0
            },
            confirmReplaceAll = ::showReplaceAllConfirm,
            showMessage = ::showShortToast
        )
    }

    private fun setupPlaybackController() {
        playbackController = EditorPlaybackController(
            context = this,
            binding = binding,
            mediaType = stateModel.mediaType,
            subtitles = { stateModel.subtitleEntries },
            isSourceViewMode = { stateModel.isSourceViewMode },
            onPlayingSubtitleChanged = { index ->
                if (index == null) {
                    subtitleAdapter.clearPlayingHighlight()
                } else {
                    subtitleAdapter.highlightCurrentPlaying(index)
                }
            },
            onSubtitlePlaybackPassed = { index ->
                waveformController.selectSubtitleIndex(index)
            },
            onMediaReady = ::onMediaReady,
            showMessage = ::showShortToast
        )
        playbackController.bind()
    }

    private fun setupWaveformController() {
        sourceWaveformSyncController = EditorSourceWaveformSyncController(
            scope = lifecycleScope,
            sourceContent = { stateModel.sourceViewContent },
            editGeneration = { stateModel.documentState.sourceViewEditGeneration },
            isCurrent = stateModel::isCurrentWaveformDrag,
            applySource = stateModel::applyWaveformSource,
            onSourceUpdated = { updatedSource, sourceEdit ->
                applySourceWaveformUpdatedSource(updatedSource, sourceEdit)
            }
        )
        waveformController = EditorWaveformController(
            context = this,
            binding = binding,
            scope = lifecycleScope,
            hasPlayableMedia = stateModel.mediaType.hasPlayableMedia,
            appCacheDir = cacheDir,
            mediaRepository = mediaRepository,
            currentPlaybackPositionMs = { playbackController.currentPositionMs },
            onSubtitleDrag = ::handleWaveformDrag,
            onSelectedIndexChanged = { index ->
                if (index in stateModel.subtitleEntries.indices) {
                    (binding.rvSubtitles.layoutManager as? LinearLayoutManager)?.let { manager ->
                        manager.scrollToPositionWithOffset(index, 0)
                    }
                }
            },
            onTimestampInserted = ::insertSubtitleFromTimestamp,
            onCollapsed = {
                if (::videoFullscreenController.isInitialized) videoFullscreenController.resetMixedDisplay()
            },
            showMessage = ::showShortToast
        )
        waveformController.bind()
    }

    private fun handleWaveformDrag(event: EditorWaveformDragEvent): Boolean = when (event) {
        is EditorWaveformDragEvent.Begin -> {
            if (sourceHistorySyncPending || sourceListHistorySyncPending ||
                stateModel.isSourceViewTransitioning || sourceViewHasPendingEdits
            ) {
                showShortToast("正在同步，请稍候")
                false
            } else {
                if (stateModel.isSourceViewMode) cancelSourcePreview()
                stateModel.beginWaveformDrag(event.key, event.stableId, selectedSubtitleIds())
            }
        }
        is EditorWaveformDragEvent.Update -> {
            val drag = stateModel.waveformDrag(event.key)
            val change = stateModel.updateWaveformDrag(event.key, event.range)
            if (drag == null || change == null) false else {
                if (drag.sourceMode) sourceWaveformSyncController.preview(drag, drag.range)
                else notifyEntriesChanged(listOf(change.position), syncWaveform = false, markChanged = false, refreshDocument = false)
                true
            }
        }
        is EditorWaveformDragEvent.Finish -> {
            val ended = stateModel.finishWaveformDrag(event.key, selectedSubtitleIds())
            if (ended == null) false else {
                if (ended.drag.sourceMode) sourceWaveformSyncController.commit(ended.drag)
                else if (ended.change != null) {
                    notifyEntriesChanged(listOf(ended.change.position), syncWaveform = false, markChanged = false, refreshDocument = false)
                    invalidateOptionsMenu()
                }
                true
            }
        }
    }

    private fun selectedSubtitleIds(): Set<Long> =
        subtitleAdapter.getSelectedEntries().mapTo(mutableSetOf()) { it.first.stableId }

    private fun finishWaveformEdits() {
        if (::waveformController.isInitialized) waveformController.finishSubtitleDrag()
        if (::sourceWaveformSyncController.isInitialized) sourceWaveformSyncController.flushNow()
    }

    private fun setupSubtitlePreviewController() {
        subtitlePreviewController = EditorSubtitlePreviewController(
            cacheDir = cacheDir,
            scope = lifecycleScope,
            replaceTrack = playbackController::replaceVideoSubtitleTrack
        )
    }

    private fun setupVideoPanel() {
        val isVideo = stateModel.mediaType == EditorMediaType.VIDEO
        updateMediaTypeViews()
        if (stateModel.mediaType != EditorMediaType.VIDEO) return

        stateModel.videoViewportInlineIndex = binding.videoSection.indexOfChild(binding.videoViewportContainer)
            .coerceAtLeast(0)
        videoFullscreenController = EditorVideoFullscreenController(
            activity = this,
            binding = binding,
            isVideo = isVideo,
            isFullscreen = { stateModel.isVideoFullscreen },
            setFullscreen = { stateModel.isVideoFullscreen = it },
            isCollapsed = { stateModel.isVideoCollapsed },
            setCollapsed = { stateModel.isVideoCollapsed = it },
            isMixed = { stateModel.isVideoMixed },
            setMixed = { stateModel.isVideoMixed = it },
            expandWaveform = waveformController::expand,
            onControlsPinnedChanged = playbackController::setVideoControlsPinned,
            inlineViewportIndex = { stateModel.videoViewportInlineIndex },
            previousOrientation = { stateModel.previousRequestedOrientation },
            setPreviousOrientation = { stateModel.previousRequestedOrientation = it }
        )
        videoFullscreenController.bind {
            playbackController.showVideoControlsForInteraction()
        }
    }

    private fun updateMediaTypeViews() {
        val isVideo = stateModel.mediaType == EditorMediaType.VIDEO
        binding.videoSection.visibility = if (isVideo) View.VISIBLE else View.GONE
        binding.audioPlaybackControls.visibility = if (isVideo) View.GONE else View.VISIBLE
        binding.mediaPlayerContainer.visibility =
            if (stateModel.mediaType.hasPlayableMedia) View.VISIBLE else View.GONE
    }

    private fun switchMediaType(type: EditorMediaType) {
        if (stateModel.mediaType == type) {
            updateMediaTypeViews()
            return
        }
        if (type != EditorMediaType.VIDEO && ::videoFullscreenController.isInitialized) {
            videoFullscreenController.resetMixedDisplay()
        }
        stateModel.mediaType = type
        playbackController.setMediaType(type)
        waveformController.setMediaAvailable(type.hasPlayableMedia)
        subtitleAdapter.setHasPlayableMedia(type.hasPlayableMedia)
        updateMediaTypeViews()
        setupMediaActions()
        if (type == EditorMediaType.VIDEO && !::videoFullscreenController.isInitialized) {
            setupVideoPanel()
        }
    }

    private fun exitVideoFullscreen() {
        if (::videoFullscreenController.isInitialized) videoFullscreenController.exitIfActive()
    }

    private fun onMediaReady(durationMs: Long, audioStreamIndex: Int?) {
        val ffmpegAudioStreamIndex = audioStreamIndex?.takeIf { it >= 0 }
        stateModel.selectedAudioStreamIndex = ffmpegAudioStreamIndex
        if (stateModel.playbackSpeed != 1.0f) {
            playbackController.applyPlaybackSpeed(stateModel.playbackSpeed, showConfirmation = false)
        }
        if (stateModel.playbackPositionMs > 0L) {
            playbackController.seekTo(stateModel.playbackPositionMs)
        }

        val mediaFile = waveformMediaFile ?: return
        if (stateModel.mediaType == EditorMediaType.VIDEO && audioStreamIndex == null) {
            waveformController.showNoAudioTrack(durationMs, stateModel.subtitleEntries.toList())
        } else {
            waveformController.load(
                mediaFile,
                durationMs,
                stateModel.subtitleEntries.toList(),
                ffmpegAudioStreamIndex
            )
        }
        scheduleSubtitlePreview()
    }

    private fun scheduleSubtitlePreview() = scheduleSubtitlePreview(debounceMs = 300L)

    private fun scheduleSubtitlePreview(debounceMs: Long) {
        if (stateModel.mediaType != EditorMediaType.VIDEO || !::subtitlePreviewController.isInitialized) return
        val previewEntries = coordinatePickerView?.coordinate()?.let { coordinate ->
            coordinatePreview?.entries(stateModel.subtitleEntries, stateModel.currentFormat, stateModel.document.value, coordinate)
        }
        subtitlePreviewController.schedule(
            format = stateModel.currentFormat,
            entries = previewEntries ?: stateModel.subtitleEntries,
            sourceViewMode = stateModel.isSourceViewMode,
            sourceContent = if (stateModel.isSourceViewMode) stateModel.sourceViewContent else stateModel.originalFileContent,
            debounceMs = debounceMs,
            entriesHaveStableStructure = previewEntries != null
        )
    }

    /** Parse source edits that change document-wide cue semantics, with an input lock. */
    private fun scheduleSourceViewPreview() {
        if (!stateModel.isSourceViewMode || !::sourcePreviewController.isInitialized) return
        val request = SourceSyncRequest(
            token = ++nextSourceSyncToken,
            generation = stateModel.documentState.sourceViewEditGeneration
        )
        activeSourceSyncRequest = request
        sourceSyncNeedsResume = false
        sourceHistorySyncPending = true
        showListLoading()
        binding.etSourceView.setDocumentEnabled(false)
        sourcePreviewController.schedule { finishedGeneration, success ->
            val status = when {
                finishedGeneration != request.generation ||
                    stateModel.documentState.sourceViewEditGeneration != request.generation ->
                    SourceSyncStatus.GENERATION_INVALID
                success -> SourceSyncStatus.SUCCESS
                else -> SourceSyncStatus.FAILURE
            }
            finishSourceSync(request, status)
        }
        invalidateOptionsMenu()
    }

    /** Cancel a superseded parse through the same token state machine as other outcomes. */
    private fun cancelSourcePreview() {
        val request = activeSourceSyncRequest
        sourcePreviewController.cancel()
        if (request != null) finishSourceSync(request, SourceSyncStatus.CANCELLED)
    }

    /** Record a background transition without cancelling the full parse. */
    private fun recordSourceSyncBackground() {
        if (stateModel.isSourceViewMode && sourceHistorySyncPending) {
            sourceSyncNeedsResume = true
            finishSourceSync(activeSourceSyncRequest, SourceSyncStatus.BACKGROUND)
        }
    }

    /** Apply one state transition for every source-sync completion/lifecycle outcome. */
    private fun finishSourceSync(
        request: SourceSyncRequest?,
        status: SourceSyncStatus
    ) {
        if (request == null || activeSourceSyncRequest?.token != request.token) return
        when (status) {
            SourceSyncStatus.BACKGROUND -> {
                sourceSyncNeedsResume = true
                return
            }
            SourceSyncStatus.GENERATION_INVALID -> {
                activeSourceSyncRequest = null
                sourceSyncNeedsResume = true
                sourceHistorySyncPending = stateModel.isSourceViewMode
                return
            }
            SourceSyncStatus.CANCELLED -> {
                // Cancellation here is an intentional supersession (view transition, history
                // application, or a newer local source update). No replacement parse owns the
                // lock yet, so release the old request's UI state immediately.
                activeSourceSyncRequest = null
                sourceSyncNeedsResume = false
                sourceHistorySyncPending = false
                binding.etSourceView.setDocumentEnabled(true)
                hideSourceViewLoading()
                invalidateOptionsMenu()
                return
            }
            SourceSyncStatus.FAILURE -> {
                sourceViewHasPendingEdits = true
                showShortToast("字幕更新失败，保留上次有效结果")
            }
            SourceSyncStatus.SUCCESS -> Unit
        }
        activeSourceSyncRequest = null
        sourceSyncNeedsResume = false
        sourceHistorySyncPending = false
        binding.etSourceView.setDocumentEnabled(true)
        hideSourceViewLoading()
        invalidateOptionsMenu()
    }

    /** Release the shared loading mask when a source parse finishes or a view transition wins. */
    private fun hideSourceViewLoading() {
        binding.editorListLoadingOverlay.visibility = View.GONE
        listLoadingActive = false
    }

    /**
     * Keep the parsed row model in sync for a text-only edit inside one cue. The full parser is
     * still used for structural edits, but ordinary character edits can be applied from the
     * changed source block immediately and therefore do not make view switches or history wait.
     */
    private fun applySimpleSourceLineChange(
        startLine: Int,
        oldLineCount: Int,
        newLineCount: Int
    ): Boolean {
        if (stateModel.subtitleEntries.isEmpty()) return false
        val update = sourceLineEditController.resolve(startLine, oldLineCount, newLineCount)
            ?: return false
        val entryIndex = update.entryIndex
        val current = stateModel.subtitleEntries.getOrNull(entryIndex) ?: return false
        val updated = update.entry
        current.startTime = updated.startTime
        current.endTime = updated.endTime
        current.text = updated.text
        current.endTimeModified = updated.endTimeModified
        current.cueIdentifier = updated.cueIdentifier
        current.cueSettings = updated.cueSettings
        stateModel.documentState.sourceViewEntriesGeneration = stateModel.documentState.sourceViewEditGeneration
        sourceViewHasPendingEdits = false
        if (::subtitleAdapter.isInitialized && entryIndex in 0 until subtitleAdapter.itemCount) {
            subtitleAdapter.notifyItemChanged(entryIndex)
        }
        // Keep only the dependent waveform row in sync. Publishing the complete document here
        // would copy/broadcast every subtitle for each source-editor keystroke on large files.
        syncWaveformSubtitles(changedPositions = listOf(entryIndex))
        if (::playbackController.isInitialized) playbackController.invalidateHighlightCache()
        if (::searchController.isInitialized) searchController.onDocumentChanged()
        return true
    }

    private fun applyBlankSourceLineEdit(
        before: String,
        after: String,
        edit: EditorSourceTextEdit,
        undo: Boolean = false
    ): Boolean {
        val document = stateModel.documentState
        if (document.sourceViewEntriesGeneration != document.sourceViewEditGeneration - 1 ||
            !sourceLineEditController.preservesEntriesForBlankLineEdit(before, after, edit, undo)
        ) return false

        document.sourceViewEntriesGeneration = document.sourceViewEditGeneration
        sourceViewHasPendingEdits = false
        if (::searchController.isInitialized) searchController.onDocumentChanged()
        return true
    }

    /** Replace only the subtitle entries in the source block touched by an edit. */
    private fun applySourceBlockChange(
        before: String,
        after: String,
        startLine: Int,
        oldLineCount: Int,
        newLineCount: Int,
        oldStartOffset: Int? = null,
        newStartOffset: Int? = null
    ): Boolean {
        val update = sourceLineEditController.resolveBlock(
            before = before,
            after = after,
            startLine = startLine,
            oldLineCount = oldLineCount,
            newLineCount = newLineCount,
            oldStartOffset = oldStartOffset,
            newStartOffset = newStartOffset
        ) ?: return false
        val current = stateModel.subtitleEntries
        if (update.entryIndex !in 0..current.size ||
            update.entryIndex + update.oldEntryCount > current.size
        ) return false
        // The block reconciler has already assigned fresh IDs to split rows and retained IDs
        // for unaffected rows. Consume its range directly: constructing a whole target document
        // here would lose the block-local parse's allocation and notification benefits.
        applySourceEntryRange(update.entryIndex, update.oldEntryCount, update.entries)
        stateModel.documentState.sourceViewEntriesGeneration =
            stateModel.documentState.sourceViewEditGeneration
        sourceViewHasPendingEdits = false
        if (::playbackController.isInitialized) playbackController.invalidateHighlightCache()
        if (::searchController.isInitialized) searchController.onDocumentChanged()
        return true
    }

    /** Applies a known source block without matching or copying the untouched document. */
    private fun applySourceEntryRange(
        start: Int,
        removedCount: Int,
        replacements: List<SubtitleEntry>
    ) {
        val current = stateModel.subtitleEntries
        val sameOrder = removedCount == replacements.size && replacements.indices.all { offset ->
            current[start + offset].stableId == replacements[offset].stableId
        }
        val changedPositions = mutableListOf<Int>()
        // Only the replaced block needs an ID lookup. Prefix/suffix rows remain in the live list.
        val previousById = if (sameOrder) emptyMap() else
            current.subList(start, start + removedCount).associateBy { it.stableId }
        val inserted = replacements.mapIndexed { offset, parsed ->
            val position = start + offset
            val previous = if (sameOrder) current[position] else previousById[parsed.stableId]
            val next = replacements.getOrNull(offset + 1)
                ?: current.getOrNull(start + removedCount)
            val retainLrcBoundary = stateModel.currentFormat == SubtitleParser.SubtitleFormat.LRC &&
                previous?.endTimeModified == true && !parsed.endTimeModified && next != null &&
                parsed.endTime == next.startTime - 24L
            val updated = if (retainLrcBoundary) parsed.copy(endTime = next!!.startTime) else parsed
            if (previous != null) {
                if (sourceEntryFieldsDiffer(previous, updated) || previous.index != position + 1) {
                    EditorDocumentOperations.updateFields(previous, updated)
                    previous.index = position + 1
                    changedPositions += position
                }
                previous
            } else {
                changedPositions += position
                updated.copy(index = position + 1)
            }
        }
        if (!sameOrder) {
            current.subList(start, start + removedCount).clear()
            current.addAll(start, inserted)
            if (removedCount != inserted.size) {
                for (position in start + inserted.size until current.size) {
                    current[position].index = position + 1
                }
            }
            stateModel.lastIndexedEntryCount = current.size
            pendingListIndexRefreshStart = minOf(pendingListIndexRefreshStart ?: start, start)
            syncWaveformSubtitleRange(start, removedCount, inserted)
        } else if (changedPositions.isNotEmpty()) {
            refreshSourceEntryPositions(changedPositions)
        }
    }

    private fun sourceEntryFieldsDiffer(current: SubtitleEntry, updated: SubtitleEntry): Boolean =
        current.startTime != updated.startTime || current.endTime != updated.endTime ||
            current.text != updated.text || current.endTimeModified != updated.endTimeModified ||
            current.cueIdentifier != updated.cueIdentifier || current.cueSettings != updated.cueSettings

    private fun refreshSourceEntryPositions(changedPositions: List<Int>) {
        if (::subtitleAdapter.isInitialized && subtitleAdapter.itemCount == stateModel.subtitleEntries.size) {
            notifyEntriesChanged(
                changedPositions, includeNeighbors = true, syncWaveform = false,
                markChanged = false, refreshDocument = false
            )
        }
        syncWaveformSubtitles(preserveSelection = true, changedPositions = changedPositions)
    }

    private fun applySourcePreview(
        editGeneration: Long,
        sourceSnapshot: String,
        parsedDocument: SubtitleDocument
    ) {
        // 源视图编辑也必须更新波形字幕块。解析失败时保留上一次有效条目，
        // 避免用户输入时间轴中间态时字幕块瞬间全部消失。
        val canApplyEntries = parsedDocument.entries.isNotEmpty() ||
            sourceSnapshot.isBlank() ||
            !sourceContainsSubtitleMarker(sourceSnapshot)
        if (canApplyEntries) {
            if (stateModel.currentFormat == SubtitleParser.SubtitleFormat.VTT) {
                stateModel.documentState.documentHeader = parsedDocument.header
                stateModel.documentState.documentFooter = parsedDocument.footer
            }
            if (stateModel.currentFormat == SubtitleParser.SubtitleFormat.LRC) {
                stateModel.documentState.documentLrcVariant = parsedDocument.lrcVariant
            }
            applySourceViewEntries(normalizeSourceViewEntries(parsedDocument.entries))
            // Re-evaluate global cue features once this full parse is accepted.
            // Removing an offset/roll-up marker must let later edits stay local.
            sourceLineEditController.prepareDocument(sourceSnapshot, stateModel.currentFormat)
            stateModel.documentState.sourceViewEntriesGeneration = editGeneration
            sourceViewHasPendingEdits = false
        }

        if (stateModel.mediaType == EditorMediaType.VIDEO && ::subtitlePreviewController.isInitialized) {
            subtitlePreviewController.schedule(
                format = stateModel.currentFormat,
                entries = parsedDocument.entries,
                sourceViewMode = true,
                sourceContent = sourceSnapshot,
                debounceMs = 0L
            )
        }
    }

    /**
     * LRC parsing intentionally gives cues without an explicit terminator a 24 ms
     * implicit gap before the next cue. When a user deletes an existing terminator
     * in source view, retain the former explicit boundary for the in-memory row so
     * switching to list view does not show a spurious 24 ms drift.
     */
    private fun normalizeSourceViewEntries(parsed: List<SubtitleEntry>): List<SubtitleEntry> {
        if (stateModel.currentFormat != SubtitleParser.SubtitleFormat.LRC) return parsed
        val previous = stateModel.subtitleEntries
        return parsed.mapIndexed { index, entry ->
            val old = previous.getOrNull(index)
            val next = parsed.getOrNull(index + 1)
            if (old?.endTimeModified == true &&
                !entry.endTimeModified &&
                next != null &&
                entry.endTime == next.startTime - 24L
            ) {
                entry.copy(endTime = next.startTime, endTimeModified = false)
            } else {
                entry
            }
        }
    }

    /** 将波形拖动后的时间字段回写源视图，避免每次 MOVE 都触发逐行重建。 */
    private fun applySourceWaveformUpdatedSource(
        updatedSource: String,
        sourceEdit: EditorSourceTextEdit? = null
    ) {
        sourceViewHasPendingEdits = false
        setSourceViewEditorText(
            updatedSource,
            preserveScroll = true,
            changeHint = sourceEdit?.let { sourceEditToDocumentChange(it) }
        )
        updateFormatInfo()
        invalidateOptionsMenu()
        scheduleSubtitlePreview()
    }
    private fun setupAiControllers() {
        textPreviewDialog = EditorTextPreviewDialog(this)
        translationController = EditorTranslationController(
            activity = this,
            scope = lifecycleScope,
            previewDialog = textPreviewDialog,
            applyTexts = { appliedItems -> applyPreviewTexts(appliedItems, "翻译") },
            saveDraft = ::saveTranslationDraft,
            showMessage = ::showShortToast,
            aiTranslationService = (application as SubtitleEditApplication).dependencies.aiTranslationService,
            subtitleFormatProvider = { stateModel.currentFormat }
        )
        transcribeController = EditorTranscribeController(
            activity = this,
            scope = lifecycleScope,
            cacheDir = cacheDir,
            previewDialog = textPreviewDialog,
            applyTexts = { appliedItems -> applyPreviewTexts(appliedItems, "转录") },
            showMessage = ::showShortToast,
            speechRecognitionService = (application as SubtitleEditApplication).dependencies.speechRecognitionService
        )
        ttsController = EditorTtsController(
            activity = this,
            rootView = binding.root,
            showMessage = ::showShortToast
        )
    }

    private fun updateSelectedCountDisplay() {
        val count = subtitleAdapter.getSelectedCount()
        if (count > 0) {
            val formatName = SubtitleFormatPolicy.displayName(stateModel.currentFormat)
            supportActionBar?.subtitle = "$formatName | ${stateModel.subtitleEntries.size} 条 | 选中：$count"
        } else {
            supportActionBar?.subtitle = stateModel.currentFormatInfo
        }
        binding.toolbar.navigationIcon = ContextCompat.getDrawable(
            this,
            if (count > 0) R.drawable.ic_close else R.drawable.ic_back
        )
        binding.toolbar.navigationContentDescription =
            if (count > 0) "取消选择" else "返回"
        invalidateOptionsMenu()
    }

    private fun setDocumentTitle(title: String) {
        stateModel.documentTitle = title
        supportActionBar?.title = title
    }

    private fun restoreDocumentState() {
        setDocumentTitle(stateModel.documentTitle)
        if (stateModel.isSourceViewMode) {
            binding.rvSubtitles.visibility = View.GONE
            binding.sourceViewContainer.visibility = View.VISIBLE
            val wasUnsaved = stateModel.hasUnsavedChanges
            configureSourceViewEditor(stateModel.sourceViewContent)
            stateModel.hasUnsavedChanges = wasUnsaved
            binding.etSourceView.post { binding.etSourceView.scrollToDocumentY(stateModel.savedScrollPosition) }
        } else {
            binding.sourceViewContainer.visibility = View.GONE
            binding.rvSubtitles.visibility = View.VISIBLE
            submitSubtitleList(
                refreshAll = true,
                selectedIndices = stateModel.selectedIndices,
                updateFormat = false,
                syncWaveform = false
            ) {
                val layoutManager = binding.rvSubtitles.layoutManager as LinearLayoutManager
                val position = stateModel.savedFirstVisibleItemPosition
                if (position in stateModel.subtitleEntries.indices) {
                    layoutManager.scrollToPositionWithOffset(position, stateModel.savedScrollPosition)
                }
            }
        }
        updateFormatInfo()
        syncWaveformSubtitles()
    }
    
    private fun loadFile() {
        if (stateModel.filePath.isEmpty() || stateModel.currentFile == null) {
            finishWithToast("文件路径无效")
            return
        }

        val file = stateModel.currentFile ?: run {
            finishWithToast("文件路径无效")
            return
        }

        if (!file.exists()) {
            finishWithToast("文件不存在")
            return
        }

        setDocumentTitle(file.name)
        // Automatic mode inspects the file bytes before decoding the document.
        val settingsManager = SettingsManager.getInstance(this)
        stateModel.currentCharset = settingsManager.getConfiguredEncoding()
            ?: FileUtils.detectEncoding(file)
        val charset = stateModel.currentCharset

        lifecycleScope.launch {
            val content = runCatching {
                withContext(Dispatchers.IO) {
                    fileSessionController.readFile(file, charset)
                }
            }.getOrElse {
                showShortToast("读取文件失败：${it.message}")
                return@launch
            }
            parseContent(content, file.name)
            stateModel.hasUnsavedChanges = false
            stateModel.isNewFile = false
        }
    }

    private enum class OpenedUriKind { SUBTITLE, AUDIO, VIDEO, UNSUPPORTED }

    private val subtitleOpenExtensions = FileUtils.SUBTITLE_EXTENSIONS + FileTypePolicy.textExtensions
    private val subtitleOpenMimeTypes = setOf(
        "text/vtt",
        "text/srt",
        "text/ass",
        "text/ssa",
        "application/x-subrip",
        "application/srt",
        "application/ttml+xml",
        "text/plain"
    )

    private fun classifyOpenedUri(uri: Uri, fileName: String): OpenedUriKind {
        val extension = fileName.substringAfterLast('.', "").lowercase()
        val mime = contentResolver.getType(uri)?.lowercase().orEmpty()
        return when {
            mime.startsWith("audio/") || extension in FileUtils.AUDIO_EXTENSIONS ->
                OpenedUriKind.AUDIO
            mime.startsWith("video/") || extension in FileTypePolicy.videoExtensions ->
                OpenedUriKind.VIDEO
            extension in subtitleOpenExtensions || mime in subtitleOpenMimeTypes ->
                OpenedUriKind.SUBTITLE
            else -> OpenedUriKind.UNSUPPORTED
        }
    }

    private fun isMp3MimeType(mimeType: String?): Boolean {
        val mime = mimeType?.substringBefore(';')?.trim()?.lowercase() ?: return false
        return mime in setOf("audio/mpeg", "audio/mp3", "audio/x-mpeg", "audio/x-mp3", "audio/mpeg3")
    }

    private suspend fun copyOpenedUriToCache(
        uri: Uri,
        fileName: String,
        ensureMp3Extension: Boolean = false
    ): File =
        withContext(Dispatchers.IO) {
            val mediaDir = File(cacheDir, "editor_open_media").apply { mkdirs() }
            val safeName = fileName.replace(Regex("[^A-Za-z0-9._-]"), "_")
                .ifBlank { "media" }
            val cacheName = if (ensureMp3Extension &&
                !safeName.substringAfterLast('.', "").equals("mp3", ignoreCase = true)
            ) {
                "${safeName.substringBeforeLast('.', safeName)}.mp3"
            } else {
                safeName
            }
            val target = File(mediaDir, "${System.currentTimeMillis()}_$cacheName")
            val input = contentResolver.openInputStream(uri)
                ?: throw IllegalStateException("无法读取文件")
            input.use { source ->
                FileOutputStream(target).use { output -> source.copyTo(output) }
            }
            target
        }

    private fun openFileFromUri(uri: Uri) {
        // Invalidate both the preparation and the URI-copy request. The copy runs in a separate
        // coroutine, so cancelling only mediaLoadJob still lets a slow earlier open write
        // currentFile after a newer file has been selected.
        mediaOpenJob?.cancel()
        mediaLoadJob?.cancel()
        mediaLoadJob = null
        val openGeneration = ++mediaOpenGeneration
        mediaOpenJob = lifecycleScope.launch {
            try {
                val fileName = withContext(Dispatchers.IO) { fileSessionController.fileName(uri) }
                if (!isActive || openGeneration != mediaOpenGeneration) return@launch
                val kind = classifyOpenedUri(uri, fileName)
                when (kind) {
                    OpenedUriKind.SUBTITLE -> {
                        val settingsManager = SettingsManager.getInstance(this@EditorActivity)
                        val configuredCharset = settingsManager.getConfiguredEncoding()
                        val detectedCharset = configuredCharset ?: withContext(Dispatchers.IO) {
                            FileUtils.detectEncoding(this@EditorActivity, uri)
                        }
                        stateModel.currentCharset = detectedCharset
                        val content = withContext(Dispatchers.IO) {
                            fileSessionController.readUri(uri, detectedCharset)
                        }
                        if (!isActive || openGeneration != mediaOpenGeneration) return@launch
                        val mediaTitle = stateModel.documentTitle.takeIf {
                            stateModel.mediaType.hasPlayableMedia
                        }
                        stateModel.openUriSubtitleDocument(uri.toString(), fileName)
                        setDocumentTitle(mediaTitle ?: stateModel.documentTitle)
                        takePersistableWritePermission(uri)
                        parseContent(content, fileName)
                        stateModel.hasUnsavedChanges = false
                        stateModel.documentLoaded = true
                        showShortToast("文件已打开：$fileName")
                    }

                    OpenedUriKind.AUDIO, OpenedUriKind.VIDEO -> {
                        val openedType = if (kind == OpenedUriKind.AUDIO) {
                            EditorMediaType.AUDIO
                        } else {
                            EditorMediaType.VIDEO
                        }
                        val isMp3Mime = isMp3MimeType(contentResolver.getType(uri))
                        val isMp3Name = fileName.substringAfterLast('.', "")
                            .equals("mp3", ignoreCase = true)
                        val mediaFile = copyOpenedUriToCache(
                            uri,
                            fileName,
                            ensureMp3Extension = isMp3Mime || isMp3Name
                        )
                        if (!isActive || openGeneration != mediaOpenGeneration) return@launch
                        // A subtitle-only document keeps its local file as the subtitle sidecar
                        // when media is added, so saving still updates the original subtitle.
                        if (!stateModel.mediaType.hasPlayableMedia && stateModel.documentUri == null) {
                            stateModel.currentFile?.let { subtitle ->
                                stateModel.subtitleFilePath = subtitle.absolutePath
                                stateModel.subtitleFile = subtitle
                            }
                        }
                        stateModel.filePath = mediaFile.absolutePath
                        stateModel.currentFile = mediaFile
                        switchMediaType(openedType)
                        // Keep the current subtitle document and entries while replacing/adding media.
                        loadMediaFile(
                            stateModel.subtitleFilePath,
                            restoreDocument = true,
                            inspectMp3 = isMp3Mime || isMp3Name
                        )
                        setDocumentTitle(fileName)
                        stateModel.documentLoaded = true
                        showShortToast("文件已打开：$fileName")
                    }

                    OpenedUriKind.UNSUPPORTED -> {
                        showShortToast("请选择字幕或音视频文件")
                        if (intent.action == Intent.ACTION_VIEW) finish()
                    }
                }
            } catch (error: CancellationException) {
                throw error
            } catch (e: Exception) {
                showShortToast("打开文件失败：${e.message ?: "未知错误"}")
            } finally {
                if (openGeneration == mediaOpenGeneration) mediaOpenJob = null
            }
        }
    }
    
    /**
     * 从 URI 获取文件名
     */
    private fun getFileNameFromUri(uri: Uri): String = fileSessionController.fileName(uri)
    
    private fun reloadFile() {
        val targetFile = if (stateModel.mediaType.hasPlayableMedia) stateModel.subtitleFile else stateModel.currentFile
        if (targetFile == null || !targetFile.exists()) {
            showShortToast("当前文件无法重新加载编码，请通过「打开」功能重新选择文件")
            return
        }

        val charset = stateModel.currentCharset
        lifecycleScope.launch {
            val content = runCatching {
                withContext(Dispatchers.IO) {
                    fileSessionController.readFile(targetFile, charset)
                }
            }.getOrElse {
                showShortToast("切换编码失败：${it.message}")
                return@launch
            }
            parseContent(content, targetFile.name)
            stateModel.hasUnsavedChanges = false
            showShortToast("已切换编码为：${FileUtils.SUPPORTED_ENCODINGS.find {
                !it.isAuto && it.charset == stateModel.currentCharset
            }?.displayName ?: stateModel.currentCharset.name()}")
        }
    }
    
    private fun parseContent(
        content: String,
        fileName: String? = null,
        preparedDocument: SubtitleDocument? = null,
        preparedSource: SourceEditorView.PreparedDocument? = null
    ) {
        textTranslationPreview.close()
        // A new subtitle document invalidates previews from the previous document before its
        // rows are installed. Otherwise an already-running build could replace the new video's
        // track after this parse completes.
        if (::subtitlePreviewController.isInitialized) subtitlePreviewController.cancelPending()
        if (preparedDocument == null) stateModel.loadSubtitleContent(content, fileName)
        else stateModel.loadPreparedSubtitleContent(content, preparedDocument)
        
        if (stateModel.currentFormat.isSourceOnly) {
            // Source-only documents still need a block model for waveform playback and for
            // keeping source rows aligned with the list view.  The source editor displays
            // the untouched full text, while these parsed entries provide the corresponding
            // subtitle blocks.
            enterSourceViewMode(preparedSource = preparedSource)
        } else {
            exitSourceViewMode()
        }
        
        updateFormatInfo()
        invalidateOptionsMenu()
        
        if (stateModel.subtitleEntries.isEmpty() && !stateModel.isSourceViewMode) {
            com.subtitleedit.util.OverwritingToast.makeText(this, "未找到字幕内容", Toast.LENGTH_SHORT).show()
        }
        
        // 同步字幕到波形视图（仅音频模式有效）
        syncWaveformSubtitles()
        scheduleSubtitlePreview()
        initializeEditHistoryBaseline(clearHistory = true)
    }
    
    /**
     * 进入源码视图。
     *
     * 大型字幕不使用淡入淡出：动画期间 RecyclerView、TextView 布局和 mpv 预览会短暂
     * 并存，正是日志中 native heap 峰值与 ANR 的高风险窗口。
     */
    private fun enterSourceViewMode(
        preparedSource: SourceEditorView.PreparedDocument? = null,
        onFinished: (() -> Unit)? = null
    ) {
        stateModel.isSourceViewMode = true
        sourceListParseJob?.cancel()
        sourceListParseJob = null
        sourceWaveformSyncController.cancel()
        sourceViewHasPendingEdits = false
        sourceHistorySyncPending = false
        activeSourceSyncRequest = null
        sourceSyncNeedsResume = false
        hideSourceViewLoading()
        binding.etSourceView.setDocumentEnabled(true)
        stateModel.documentState.sourceViewEditGeneration++
        stateModel.documentState.sourceViewEntriesGeneration = stateModel.documentState.sourceViewEditGeneration
        if (::searchController.isInitialized) searchController.clearSourceWorkForTransition()
        
        // 保存 RecyclerView 的滚动位置
        val layoutManager = binding.rvSubtitles.layoutManager as LinearLayoutManager
        stateModel.savedFirstVisibleItemPosition = layoutManager.findFirstVisibleItemPosition()
        val firstView = layoutManager.findViewByPosition(stateModel.savedFirstVisibleItemPosition)
        stateModel.savedScrollPosition = firstView?.top ?: 0
        stateModel.sourceViewEntryCount = stateModel.subtitleEntries.size

        binding.rvSubtitles.visibility = View.GONE
        binding.sourceViewContainer.visibility = View.GONE

        configureSourceViewEditor(stateModel.sourceViewContent, preparedSource)

        binding.rvSubtitles.animate().cancel()
        binding.sourceViewContainer.animate().cancel()
        binding.rvSubtitles.alpha = 1f
        binding.sourceViewContainer.alpha = 1f
        binding.sourceViewContainer.visibility = View.VISIBLE
        binding.etSourceView.post {
            if (stateModel.savedFirstVisibleItemPosition >= 0 &&
                stateModel.savedFirstVisibleItemPosition < stateModel.sourceViewEntryCount
            ) {
                val estimatedScroll = stateModel.savedFirstVisibleItemPosition * 80 - stateModel.savedScrollPosition
                binding.etSourceView.scrollToDocumentY(estimatedScroll.coerceAtLeast(0))
            }
            onFinished?.invoke()
        }
        
        updateSourceViewMenuTitle()
        invalidateOptionsMenu()
    }
    
    /** 退出源码视图。源行 RecyclerView 已由调用方先禁用，避免它与列表同时编辑。 */
    private fun exitSourceViewMode(
        sourceScrollPosition: Int? = null,
        onFinished: (() -> Unit)? = null
    ) {
        stateModel.isSourceViewMode = false
        sourceHistorySyncPending = false
        activeSourceSyncRequest = null
        sourceSyncNeedsResume = false
        hideSourceViewLoading()
        binding.etSourceView.setDocumentEnabled(true)
        if (::searchController.isInitialized) searchController.clearSourceWorkForTransition()
        
        // 保存 ScrollView 的滚动位置
        stateModel.savedScrollPosition = sourceScrollPosition ?: binding.etSourceView.getDocumentScrollOffset()
        
        submitSubtitleList(
            // Source-view waveform drags update the existing SubtitleEntry objects in place.
            // ListAdapter may therefore see the same object on both sides of DiffUtil and skip
            // rebinding the time fields. Force a row refresh when the list becomes visible so
            // the end-time change (including a cleared/adjacent end time) is shown immediately.
            refreshAll = true,
            updateFormat = false,
            syncWaveform = false,
            schedulePreview = false,
            afterSubmit = {
                binding.rvSubtitles.animate().cancel()
                binding.sourceViewContainer.animate().cancel()
                binding.sourceViewContainer.alpha = 1f
                binding.sourceViewContainer.visibility = View.GONE
                binding.rvSubtitles.alpha = 1f
                binding.rvSubtitles.visibility = View.VISIBLE
                binding.rvSubtitles.post {
                    val layoutManager = binding.rvSubtitles.layoutManager as LinearLayoutManager
                    if (stateModel.subtitleEntries.isNotEmpty()) {
                        val estimatedPosition = stateModel.savedScrollPosition / 80
                        layoutManager.scrollToPositionWithOffset(
                            estimatedPosition.coerceIn(0, stateModel.subtitleEntries.lastIndex),
                            0
                        )
                    }
                    onFinished?.invoke()
                }
            }
        )
        
        updateSourceViewMenuTitle()
        invalidateOptionsMenu()
    }
    
    /**
     * 切换源视图模式
     */
    private fun toggleSourceView() {
        if (sourceHistorySyncPending || sourceSyncNeedsResume || sourceListHistorySyncPending) {
            showShortToast("正在同步，请稍候")
            return
        }
        if (stateModel.isSourceViewTransitioning || sourceViewTransitionJob?.isActive == true) {
            showShortToast("正在切换视图，请稍候")
            return
        }
        if (stateModel.currentFormat.isSourceOnly) {
            showShortToast("${SubtitleFormatPolicy.displayName(stateModel.currentFormat)} 文件使用源码视图编辑")
            return
        }

        stateModel.isSourceViewTransitioning = true
        invalidateOptionsMenu()
        if (stateModel.isSourceViewMode) {
            // 源视图 → 列表视图：直接切换，解析源视图当前内容
            doExitSourceView()
        } else {
            // 列表视图 → 源视图：把列表修改定点同步到内存中的原始文本
            doEnterSourceView()
        }
    }

    /** 列表视图 → 源视图：只同步内存中的原始文本，不读写实际文件。 */
    private fun doEnterSourceView() {
        enterSourceViewFromMemory()
    }

    /** 将列表条目定点写回内存中的原始文本后进入源视图。 */
    private fun enterSourceViewFromMemory() {
        finishWaveformEdits()
        sourceViewTransitionJob?.cancel()
        showShortToast("正在切换到源视图…")
        sourceViewTransitionJob = lifecycleScope.launch {
            try {
                cancelSourcePreview()
                val sourceBase = stateModel.originalFileContent
                val freshContent = if (!stateModel.sourceViewNeedsListSync) {
                    sourceBase
                } else {
                    val listSnapshot = stateModel.subtitleEntries.toList()
                    withContext(Dispatchers.Default) {
                        SubtitleSourceSynchronizer.apply(
                            content = sourceBase,
                            format = stateModel.currentFormat,
                            oldEntries = stateModel.historyEntriesSnapshot.map { it.copy() },
                            newEntries = listSnapshot
                        )
                    }
                }

                stateModel.originalFileContent = freshContent
                stateModel.sourceViewContent = freshContent
                stateModel.sourceHistoryTextSnapshot = freshContent
                stateModel.sourceViewNeedsListSync = false
                sourceViewHasPendingEdits = false
                enterSourceViewMode {
                    sourceViewTransitionJob = null
                    stateModel.isSourceViewTransitioning = false
                    invalidateOptionsMenu()
                    // 用完整源码内容重新建立 mpv 字幕轨。
                    scheduleSubtitlePreview()
                    showShortToast("已切换到源视图")
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                sourceViewTransitionJob = null
                stateModel.isSourceViewTransitioning = false
                invalidateOptionsMenu()
                showShortToast("切换到源视图失败：${e.message}")
            }
        }
    }

    /**
     * 源视图 → 列表视图：解析源视图中当前编辑的内容
     */
    private fun doExitSourceView() {
        if (sourceViewTransitionJob?.isActive == true) return
        finishWaveformEdits()
        val sourceScrollPosition = binding.etSourceView.getDocumentScrollOffset()
        var editedContent = stateModel.sourceViewContent
        // 先禁用源行编辑，再在后台构建字幕条目列表，避免切换期间两套编辑状态并存。
        binding.etSourceView.setDocumentEnabled(false)
        showShortToast("正在切换到列表视图…")
        sourceViewTransitionJob = lifecycleScope.launch {
            try {
                sourceWaveformSyncController.flushAndJoin()
                editedContent = stateModel.sourceViewContent
                cancelSourcePreview()
                if (stateModel.documentState.sourceViewEntriesGeneration != stateModel.documentState.sourceViewEditGeneration) {
                    val appliedDeletion = sourceViewCoordinator.applyDeletionLocally(editedContent)
                    if (!appliedDeletion) {
                        // A failed/invalid full source sync may leave the row model behind the
                        // editor text. Deletion-only recovery is insufficient for replacements,
                        // timestamp edits, and malformed-then-repaired cues, so parse the current
                        // source before exposing list view.
                        val parsed = withContext(Dispatchers.Default) {
                            SubtitleParser.parseDocument(
                                editedContent,
                                format = stateModel.currentFormat
                            )
                        }
                        if (parsed.entries.isEmpty() && sourceContainsSubtitleMarker(editedContent)) {
                            error("字幕内容尚未完整")
                        }
                        if (stateModel.currentFormat == SubtitleParser.SubtitleFormat.VTT) {
                            stateModel.documentState.documentHeader = parsed.header
                            stateModel.documentState.documentFooter = parsed.footer
                        }
                        if (stateModel.currentFormat == SubtitleParser.SubtitleFormat.LRC) {
                            stateModel.documentState.documentLrcVariant = parsed.lrcVariant
                        }
                        applySourceViewEntries(normalizeSourceViewEntries(parsed.entries))
                        sourceLineEditController.prepareDocument(editedContent, stateModel.currentFormat)
                        stateModel.documentState.sourceViewEntriesGeneration =
                            stateModel.documentState.sourceViewEditGeneration
                        sourceViewHasPendingEdits = false
                    }
                }
                stateModel.originalFileContent = editedContent
                stateModel.sourceViewContent = editedContent
                stateModel.sourceHistoryTextSnapshot = editedContent
                stateModel.sourceViewNeedsListSync = false
                syncEditHistoryBaseline()
                exitSourceViewMode(sourceScrollPosition) {
                    binding.etSourceView.setDocumentEnabled(true)
                    sourceViewTransitionJob = null
                    stateModel.isSourceViewTransitioning = false
                    invalidateOptionsMenu()
                    updateFormatInfo()
                    // 等源码 Editable、解析临时对象和列表提交完成一个帧周期后，
                    // 再重建 mpv 字幕轨，避免切换瞬间额外复制所有条目。
                    sourcePreviewController.scheduleListPreview(::scheduleSubtitlePreview)
                    showShortToast("已切换到列表视图")
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                configureSourceViewEditor(editedContent)
                binding.etSourceView.setDocumentEnabled(true)
                sourceViewTransitionJob = null
                stateModel.isSourceViewTransitioning = false
                invalidateOptionsMenu()
                showShortToast("解析失败：${e.message}")
            }
        }
    }

    /** Source rows are kept incrementally synchronized while editing; no second full parse is needed. */
    private fun scheduleListSourceParse(content: String, generation: Long) {
        if (stateModel.isSourceViewMode || stateModel.sourceViewContent != content) return
        sourceListParseJob?.cancel()
        sourceListHistorySyncPending = true
        invalidateOptionsMenu()
        val format = stateModel.currentFormat
        sourceListParseJob = lifecycleScope.launch {
            try {
                val document = withContext(Dispatchers.Default) {
                    SubtitleParser.parseDocument(content, format = format)
                }
                if (!isActive || stateModel.isSourceViewMode ||
                    stateModel.sourceViewContent != content ||
                    generation != stateModel.documentState.sourceViewEditGeneration
                ) return@launch
                applyParsedListSourceDocument(document, content, generation)
            } catch (error: CancellationException) {
                throw error
            } catch (error: Throwable) {
                showShortToast("字幕同步失败：${error.message ?: "保留当前列表"}")
            } finally {
                if (sourceListParseJob === coroutineContext[Job]) {
                    sourceListParseJob = null
                    sourceListHistorySyncPending = false
                    invalidateOptionsMenu()
                }
            }
        }
    }

    private fun applyParsedListSourceDocument(
        document: SubtitleDocument,
        content: String,
        generation: Long
    ) {
        if (stateModel.isSourceViewMode || stateModel.sourceViewContent != content ||
            generation != stateModel.documentState.sourceViewEditGeneration
        ) return
        if (deferLargeListEdit(document.entries.size) {
                applyParsedListSourceDocument(document, content, generation)
            }) return
        if (stateModel.currentFormat == SubtitleParser.SubtitleFormat.VTT) {
            stateModel.documentState.documentHeader = document.header
            stateModel.documentState.documentFooter = document.footer
        }
        if (stateModel.currentFormat == SubtitleParser.SubtitleFormat.LRC) {
            stateModel.documentState.documentLrcVariant = document.lrcVariant
        }
        applySourceViewEntries(normalizeSourceViewEntries(document.entries))
        sourceLineEditController.prepareDocument(content, stateModel.currentFormat)
        stateModel.documentState.sourceViewEntriesGeneration = generation
        stateModel.sourceViewNeedsListSync = false
        syncEditHistoryBaseline()
        submitSubtitleList(
            refreshAll = false,
            syncWaveform = false,
            markChanged = false
        )
        scheduleSubtitlePreview(debounceMs = 0L)
    }

    private fun setSourceViewEditorText(
        content: String,
        preserveScroll: Boolean = false,
        changeHint: SourceEditorView.DocumentChange? = null
    ) {
        if (::sourceLineEditController.isInitialized) sourceLineEditController.invalidateLineIndex()
        suppressSourceViewChanges = true
        try {
            binding.etSourceView.setDocumentText(content, preserveScroll, changeHint)
        } finally {
            suppressSourceViewChanges = false
        }
    }

    private fun configureSourceViewEditor(
        content: String,
        preparedSource: SourceEditorView.PreparedDocument? = null
    ) {
        if (preparedSource == null) setSourceViewEditorText(content)
        else {
            if (::sourceLineEditController.isInitialized) sourceLineEditController.invalidateLineIndex()
            suppressSourceViewChanges = true
            try {
                binding.etSourceView.setPreparedDocumentText(preparedSource)
            } finally {
                suppressSourceViewChanges = false
            }
        }
        if (::sourceLineEditController.isInitialized) {
            sourceLineEditController.prepareDocument(content, stateModel.currentFormat)
        }
        stateModel.sourceHistoryTextSnapshot = content
        binding.etSourceView.setDocumentEnabled(true)
    }

    /** 搜索替换写回源码后，只重建差异涉及的字幕块。 */
    private fun replaceSourceViewContent(content: String) {
        val before = stateModel.sourceHistoryTextSnapshot
        val edit = EditorSourceTextEdit.between(before, content)
        recordSourceTextEdit(edit, before)
        setSourceViewEditorText(content)
        stateModel.originalFileContent = content
        stateModel.sourceViewContent = content
        stateModel.sourceHistoryTextSnapshot = content
        stateModel.sourceViewNeedsListSync = false
        stateModel.hasUnsavedChanges = true
        sourceViewHasPendingEdits = false
        stateModel.documentState.sourceViewEditGeneration++
        updateFormatInfo()
        val appliedLocally = applySourceHistoryEditLocally(
            edit = edit,
            undo = false,
            before = before,
            after = content
        )
        if (!appliedLocally) {
            sourceViewHasPendingEdits = true
            scheduleSourceViewPreview()
        }
    }

    private fun snapshotSourceViewContentIfNeeded(): String {
        if (!stateModel.isSourceViewMode || !sourceViewHasPendingEdits) return stateModel.sourceViewContent
        val visibleContent = binding.etSourceView.getDocumentText()
        val snapshot = visibleContent
        stateModel.originalFileContent = snapshot
        stateModel.sourceViewContent = snapshot
        stateModel.sourceHistoryTextSnapshot = snapshot
        sourceViewHasPendingEdits = false
        return snapshot
    }

    /**
     * 更新源视图菜单项标题
     */
    private fun updateSourceViewMenuTitle() {
        // 菜单项标题在 strings.xml 中定义，这里不需要动态更新
    }
    
    /**
     * 加载草稿内容（覆盖当前内容）
     */
    private fun loadDraftContent(content: String, draftFileName: String) {
        AlertDialog.Builder(this)
            .setTitle("加载草稿")
            .setMessage("确定要用草稿内容覆盖当前编辑内容吗？（只覆盖内容，不更改文件名）")
            .setPositiveButton("确定") { _, _ ->
                applyDraftContent(content, draftFileName)
            }
            .setNegativeButton("取消", null)
            .show()
    }

    private fun applyDraftContent(content: String, draftFileName: String) {
        // The modal keeps user edits behind the worker parse. Also reject a result if an
        // already pending source/list operation publishes a newer document while it runs.
        val currentDocument = stateModel.document.value
        val sourceGeneration = stateModel.documentState.sourceViewEditGeneration
        val filePath = stateModel.filePath
        val loading = AlertDialog.Builder(this)
            .setMessage("正在加载草稿…")
            .setView(android.widget.ProgressBar(this))
            .setCancelable(false)
            .show()
        lifecycleScope.launch {
            try {
                val (document, preparedSource) = withContext(Dispatchers.Default) {
                    val document = stateModel.subtitleRepository.load(content, draftFileName)
                    val source = if (document.format.isSourceOnly) {
                        SourceEditorView.prepareDocumentText(content)
                    } else null
                    document to source
                }
                if (stateModel.document.value !== currentDocument ||
                    stateModel.documentState.sourceViewEditGeneration != sourceGeneration ||
                    stateModel.filePath != filePath
                ) {
                    showShortToast("编辑内容已变化，请重新应用草稿")
                    return@launch
                }
                parseContent(content, draftFileName, document, preparedSource)
                stateModel.hasUnsavedChanges = true
                showShortToast("已加载草稿：$draftFileName")
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                showShortToast("加载草稿失败：${error.message ?: "未知错误"}")
            } finally {
                loading.dismiss()
            }
        }
    }

    /**
     * Opens the current VTT and video in a real browser WebVTT renderer. This mirrors Subtitle
     * Edit's browser preview: the edited VTT is embedded in the temporary page as a data URI,
     * while the video and page are exposed through FileProvider for Android browsers.
     */
    private fun showVttBrowserPreview() {
        if (stateModel.currentFormat != SubtitleParser.SubtitleFormat.VTT) return
        if (stateModel.mediaType != EditorMediaType.VIDEO) {
            showShortToast("浏览器预览需要打开视频")
            return
        }

        val videoFile = stateModel.currentFile?.takeIf { it.isFile } ?: run {
            showShortToast("请先打开视频文件")
            return
        }
        if (!WebVttBrowserPreview.isSupportedVideoFile(videoFile.name)) {
            showShortToast("当前视频格式不支持浏览器预览")
            return
        }
        val vttText = getCurrentEditableContent(requireNonEmptyList = true) ?: return
        val previewDirectory = File(cacheDir, "webvtt_browser_preview").apply { mkdirs() }
        val htmlFile = File(previewDirectory, "WebVttPreview_${System.currentTimeMillis()}.html")
        try {
            val videoUri = runCatching {
                FileProvider.getUriForFile(this, "$packageName.provider", videoFile)
            }.getOrNull()
            val videoUrl = videoUri?.toString() ?: WebVttBrowserPreview.fileUri(videoFile)
            htmlFile.writeText(
                WebVttBrowserPreview.generateHtml(vttText, videoUrl, videoFile.name),
                Charsets.UTF_8
            )
            val htmlUri = FileProvider.getUriForFile(this, "$packageName.provider", htmlFile)
            val flags = Intent.FLAG_GRANT_READ_URI_PERMISSION
            val browserIntent = Intent(Intent.ACTION_VIEW).apply {
                setDataAndType(htmlUri, "text/html")
                addFlags(flags)
                // Include the nested video URI in the grant payload. This is required on
                // Android 11+ when package visibility prevents queryIntentActivities() from
                // enumerating every browser before the intent is dispatched.
                clipData = ClipData.newUri(contentResolver, "WebVTT preview", htmlUri).apply {
                    videoUri?.let { addItem(ClipData.Item(it)) }
                }
            }
            // The video URI is nested in the HTML document, so grant it explicitly to the same
            // browser packages receiving the temporary HTML URI.
            packageManager.queryIntentActivities(browserIntent, 0).forEach { resolveInfo ->
                val packageName = resolveInfo.activityInfo?.packageName ?: return@forEach
                runCatching { grantUriPermission(packageName, htmlUri, flags) }
                videoUri?.let { uri -> runCatching { grantUriPermission(packageName, uri, flags) } }
            }
            startActivity(browserIntent)
            lifecycleScope.launch {
                delay(60_000L)
                runCatching { htmlFile.delete() }
            }
        } catch (error: Exception) {
            runCatching { htmlFile.delete() }
            showShortToast("无法打开浏览器预览：${error.message ?: "没有可用的浏览器"}")
        }
    }

    private fun canShowVttBrowserPreview(): Boolean =
        stateModel.currentFormat == SubtitleParser.SubtitleFormat.VTT &&
            stateModel.mediaType == EditorMediaType.VIDEO &&
            WebVttBrowserPreview.isSupportedVideoFile(stateModel.currentFile?.name)

    private fun vttTargetPositions(): Set<Int> {
        val selected = if (::subtitleAdapter.isInitialized) {
            subtitleAdapter.getSelectedPositions().toSet()
        } else emptySet()
        return selected.takeIf { it.isNotEmpty() }
            ?: longClickPosition.takeIf { it in stateModel.subtitleEntries.indices }?.let(::setOf)
            ?: emptySet()
    }

    /** Subtitle Edit's VTT style manager, scoped to CSS ::cue(.class) rules. */
    private fun showVttStyleDialog() {
        if (!ensureListMode() || stateModel.currentFormat != SubtitleParser.SubtitleFormat.VTT) return
        val rows = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(menuDp(8), menuDp(2), menuDp(8), menuDp(2))
        }
        val dialog = AlertDialog.Builder(this)
            .setTitle("VTT 样式")
            .setView(ScrollView(this).apply { addView(rows) })
            .setNegativeButton("关闭", null)
            .create()

        var refreshStyles: (() -> Unit)? = null
        fun showStyleEditor(existing: com.subtitleedit.util.subtitle.WebVttStyleDefinition? = null) {
            val usedNames = stateModel.vttStyles().map { it.name }
            var nextName = "new"
            var suffix = 2
            while (usedNames.any { it.equals(nextName, true) }) nextName = "new${suffix++}"
            var savedName = existing?.name
            EditorWebVttStyleDialog(this).show(
                existing = existing,
                initialName = existing?.name ?: nextName,
                onSave = { styleName, declarations ->
                    if (stateModel.vttStyles().any {
                            it.name.equals(styleName, true) && !it.name.equals(savedName, true)
                        }) {
                        showShortToast(getString(R.string.vtt_style_duplicate_name))
                        false
                    } else {
                        if (applyVttDocumentChanges(EditorVttEdit.SaveStyle(savedName, styleName, declarations)) == null) {
                            false
                        } else {
                            savedName = styleName
                            refreshStyles?.invoke()
                            true
                        }
                    }
                },
                onClosed = { refreshStyles?.invoke() },
                onChooseFont = { currentName, onSelected ->
                    showStyleFontPicker(currentName, onSelected)
                }
            )
        }

        fun rebuild() {
            rows.removeAllViews()
            val styles = stateModel.vttStyles()
            if (styles.isEmpty()) {
                rows.addView(TextView(this).apply {
                    text = "暂无样式"
                    setPadding(menuDp(12), menuDp(12), menuDp(12), menuDp(12))
                })
            }
            styles.forEach { style ->
                val row = LinearLayout(this).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                    setPadding(menuDp(8), menuDp(6), menuDp(4), menuDp(6))
                }
                row.addView(TextView(this).apply {
                    text = "${style.name}  (${style.usageCount})"
                    setTextSize(16f)
                }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
                row.addView(TextView(this).apply {
                    text = "应用"
                    setPadding(menuDp(10), menuDp(8), menuDp(10), menuDp(8))
                    setOnClickListener {
                        val positions = vttTargetPositions()
                        if (applyVttDocumentChanges(EditorVttEdit.ApplyStyle(positions, style.name)) != null) {
                            dialog.dismiss()
                        }
                    }
                })
                row.addView(TextView(this).apply {
                    text = "删除"
                    setPadding(menuDp(10), menuDp(8), menuDp(10), menuDp(8))
                    setOnClickListener {
                        if (applyVttDocumentChanges(EditorVttEdit.DeleteStyle(style.name)) != null) rebuild()
                    }
                })
                row.setOnClickListener { showStyleEditor(style) }
                rows.addView(row)
            }
            rows.addView(TextView(this).apply {
                text = "新建样式"
                setTextColor(ContextCompat.getColor(this@EditorActivity, R.color.primary))
                setPadding(menuDp(12), menuDp(12), menuDp(12), menuDp(12))
                setOnClickListener { showStyleEditor() }
            })
        }
        refreshStyles = ::rebuild
        rebuild()
        dialog.show()
    }

    /** Subtitle Edit's VTT voice list manages native <v Name> cue wrappers. */
    private fun showVttSpeakerListDialog() {
        if (!ensureListMode() || stateModel.currentFormat != SubtitleParser.SubtitleFormat.VTT) return
        val rows = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(menuDp(8), menuDp(2), menuDp(8), menuDp(2))
        }
        val dialog = AlertDialog.Builder(this)
            .setTitle("说话人列表")
            .setView(ScrollView(this).apply { addView(rows) })
            .setNegativeButton("关闭", null)
            .create()

        fun applyVoice(voice: String?) {
            if (applyVttDocumentChanges(EditorVttEdit.Voice(vttTargetPositions(), voice)) != null) {
                dialog.dismiss()
            }
        }
        fun addVoice() {
            val input = EditText(this).apply { hint = "说话人名称"; setSingleLine(true) }
            AlertDialog.Builder(this)
                .setTitle("新建说话人")
                .setView(input)
                .setPositiveButton("确定") { _, _ ->
                    input.text?.toString()?.trim()?.takeIf { it.isNotBlank() }?.let(::applyVoice)
                }
                .setNegativeButton("取消", null)
                .show()
        }
        rows.addView(TextView(this).apply {
            text = "移除说话人"
            setPadding(menuDp(12), menuDp(12), menuDp(12), menuDp(12))
            setOnClickListener { applyVoice(null) }
        })
        stateModel.vttVoices().forEach { voice ->
            rows.addView(TextView(this).apply {
                text = voice
                setPadding(menuDp(12), menuDp(12), menuDp(12), menuDp(12))
                setOnClickListener { applyVoice(voice) }
            })
        }
        rows.addView(TextView(this).apply {
            text = "新建说话人"
            setTextColor(ContextCompat.getColor(this@EditorActivity, R.color.primary))
            setPadding(menuDp(12), menuDp(12), menuDp(12), menuDp(12))
            setOnClickListener { addVoice() }
        })
        dialog.show()
    }

    private fun applyVttDocumentChanges(edit: EditorVttEdit): EditorCommandResult? {
        if (!prepareFormatEdit()) return null
        val result = stateModel.applyVttEdit(edit, selectedSubtitleIds())
        renderFormatChange(result)
        return result
    }

    private fun prepareFormatEdit(): Boolean {
        finishWaveformEdits()
        if (sourceHistorySyncPending || sourceListHistorySyncPending || stateModel.isSourceViewTransitioning || sourceViewHasPendingEdits) {
            showShortToast("正在同步，请稍候")
            return false
        }
        return ensureListMode()
    }

    private fun renderFormatChange(result: EditorCommandResult) {
        if (result.changedPositions.isNotEmpty()) {
            notifyEntriesChanged(
                result.changedPositions,
                markChanged = false,
                refreshDocument = false
            )
        }
        if (result.changedPositions.isNotEmpty() || result.documentMetadataChanged) {
            if (result.documentMetadataChanged) updateFormatInfo()
            invalidateOptionsMenu()
            if (result.changedPositions.isEmpty()) {
                if (::searchController.isInitialized) searchController.onDocumentChanged()
                scheduleSubtitlePreview()
            }
        }
    }

    private fun showStyleFontPicker(currentName: String, onSelected: (String) -> Unit) {
        var picker: AlertDialog? = null
        picker = EditorFontPickerDialog(this).show(
            initialName = currentName,
            localDir = SubtitleFontManager.fontDirectory(this),
            onChooseFile = {
                pendingStyleFontName = currentName
                pendingStyleFontSelection = onSelected
                picker?.dismiss()
                styleFontFileLauncher.launch(arrayOf("*/*"))
            },
            onConfirm = { choice -> onSelected(choice.name) }
        )
    }
    
    private fun showContextMenu(position: Int) {
        if (!ensureListMode()) return
        
        // 保存长按位置
        longClickPosition = position
        
        val selectedCount = subtitleAdapter.getSelectedCount()
        val hasSelection = selectedCount > 0
        val hasClipboard = stateModel.clipboardTexts.isNotEmpty()
        
        val regularActions = mutableListOf<Pair<String, () -> Unit>>()
        regularActions.add("时间偏移" to { showOffsetDialog(position) })
        if (hasClipboard) {
            regularActions.add("向前粘贴 (${stateModel.clipboardTexts.size}项)" to {
                insertSubtitle(after = false, refPosition = position, pasteAfterInsert = true)
            })
        }
        regularActions.add("向前插入" to { insertSubtitle(false, position) })
        if (hasClipboard) {
            regularActions.add("向后粘贴 (${stateModel.clipboardTexts.size}项)" to {
                insertSubtitle(after = true, refPosition = position, pasteAfterInsert = true)
            })
        }
        regularActions.add("向后插入" to { insertSubtitle(true, position) })
        regularActions.add("复制" to { copySingle(position) })
        regularActions.add("剪切 (粘贴后删除)" to { cutSingle(position) })
        regularActions.add(
            (if (hasClipboard) "粘贴 (${stateModel.clipboardTexts.size}项)[当前行]" else "粘贴") to {
                if (hasClipboard) pasteToPosition(position) else ensureClipboardNotEmpty()
            }
        )
        if (position > 0) {
            regularActions.add("与前行合并" to { mergeSubtitlePositions(listOf(position - 1, position)) })
        }
        if (position + 1 < stateModel.subtitleEntries.size) {
            regularActions.add("与后行合并" to { mergeSubtitlePositions(listOf(position, position + 1)) })
        }
        if (position > 0) {
            regularActions.add("向前延伸至上一行" to {
                extendSubtitleToAdjacent(setOf(position), towardPrevious = true)
            })
        }
        if (position + 1 < stateModel.subtitleEntries.size) {
            regularActions.add("向后延伸至下一行" to {
                extendSubtitleToAdjacent(setOf(position), towardPrevious = false)
            })
        }
        regularActions.add("删除" to { deleteSingleSubtitle(position) })

        // Subtitle Edit exposes VTT-specific tools at the top of the main operations menu.
        // Keep these actions format-scoped so SRT/LRC retain the existing menu order.
        val vttActions = if (stateModel.currentFormat == SubtitleParser.SubtitleFormat.VTT) {
            buildList {
                add("样式" to { showVttStyleDialog() })
                add("说话人列表" to { showVttSpeakerListDialog() })
                if (canShowVttBrowserPreview()) {
                    add("浏览器预览" to { showVttBrowserPreview() })
                }
            }
        } else {
            emptyList()
        }
        val leftActions = buildList {
            addAll(vttActions)
            if (hasSelection) {
                add("对勾选字幕操作\n(${selectedCount}项)" to {
                    showSelectionContextMenu(hasClipboard)
                })
            }
            addAll(regularActions)
        }
        showSplitContextMenu("字幕操作", leftActions, setOf(position))
    }

    private fun showSplitContextMenu(
        title: String,
        leftActions: List<Pair<String, () -> Unit>>,
        positions: Set<Int>
    ) {
        lateinit var dialog: AlertDialog
        val content = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            val horizontalPadding = menuDp(8)
            setPadding(horizontalPadding, menuDp(4), horizontalPadding, menuDp(4))
        }
        val leftColumn = menuColumn(leftActions) { dialog.dismiss() }
        val formattingButton = menuActionView(
            "删除格式化标签",
            { showFormattingTagMenu(positions, dialog) },
            trailingChevron = true
        ) {}
        val rightColumn = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            addView(formattingButton, LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ))
            listOf(
                "斜体" to SubtitleStyleOps.Style.ITALIC,
                "粗体" to SubtitleStyleOps.Style.BOLD
            ).forEach { (label, style) ->
                addView(
                    menuActionView(label, { toggleSubtitleStyle(positions, style) }, trailingChevron = false) {
                        dialog.dismiss()
                    },
                    LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.WRAP_CONTENT
                    )
                )
            }
            addView(
                menuActionView("颜色", { showSubtitleColorPicker(positions, dialog) }, trailingChevron = true) {},
                LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                )
            )
            addView(
                menuActionView("字体", { showSubtitleFontPicker(positions, "", dialog) }, trailingChevron = true) {},
                LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                )
            )
            addView(
                menuActionView("排列", { showSubtitleAlignmentPicker(positions, dialog) }, trailingChevron = true) {},
                LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                )
            )
        }
        val columnWidth = maxOf(measureMenuWidth(leftColumn), measureMenuWidth(rightColumn))
        val rightLabel = formattingButton.getChildAt(0) as TextView
        val rightDecorationWidth = columnWidth - rightLabel.measuredWidth
        content.addView(
            leftColumn,
            LinearLayout.LayoutParams(columnWidth, ViewGroup.LayoutParams.WRAP_CONTENT)
        )
        val divider = View(this).apply {
            setBackgroundColor(ContextCompat.getColor(this@EditorActivity, R.color.outline_variant))
        }
        val dividerParams = LinearLayout.LayoutParams(menuDp(1), ViewGroup.LayoutParams.MATCH_PARENT).apply {
            marginStart = menuDp(3)
            marginEnd = menuDp(3)
        }
        content.addView(divider, dividerParams)
        content.addView(
            rightColumn,
            LinearLayout.LayoutParams(columnWidth, ViewGroup.LayoutParams.WRAP_CONTENT)
        )
        val scrollContent = menuScrollContent(content)
        dialog = AlertDialog.Builder(this)
            .setTitle(title)
            .setView(scrollContent)
            .show()
        val columnSpacing = content.paddingLeft + content.paddingRight +
            dividerParams.width + dividerParams.marginStart + dividerParams.marginEnd
        sizeMenuDialog(dialog, scrollContent) { availableWidth ->
            val availableColumnWidth = ((availableWidth - columnSpacing) / 2).coerceAtLeast(1)
            val fittedColumnWidth = minOf(columnWidth, availableColumnWidth)
            if (fittedColumnWidth < columnWidth) {
                // Keep both columns the same width in narrow windows or with a large system font.
                val availableLabelWidth = (fittedColumnWidth - rightDecorationWidth - 2).coerceAtLeast(1)
                val labelWidth = rightLabel.paint.measureText(rightLabel.text.toString())
                if (labelWidth > availableLabelWidth) {
                    rightLabel.setTextSize(
                        android.util.TypedValue.COMPLEX_UNIT_PX,
                        rightLabel.textSize * availableLabelWidth / labelWidth
                    )
                }
                leftColumn.layoutParams = leftColumn.layoutParams.apply { width = fittedColumnWidth }
                rightColumn.layoutParams = rightColumn.layoutParams.apply { width = fittedColumnWidth }
            }
            2 * fittedColumnWidth + columnSpacing
        }
    }

    /** Displays the formatting submenu. */
    private fun showFormattingTagMenu(positions: Set<Int>, parentDialog: AlertDialog) {
        val actions = listOf(
            "移除所有格式" to { removeFormattingTagsAndClose(positions, SubtitleFormattingTagOps.Kind.ALL, parentDialog) },
            "移除斜体" to { removeFormattingTagsAndClose(positions, SubtitleFormattingTagOps.Kind.ITALIC, parentDialog) },
            "移除粗体" to { removeFormattingTagsAndClose(positions, SubtitleFormattingTagOps.Kind.BOLD, parentDialog) },
            "移除下划线" to { removeFormattingTagsAndClose(positions, SubtitleFormattingTagOps.Kind.UNDERLINE, parentDialog) },
            "移除字体名称" to { removeFormattingTagsAndClose(positions, SubtitleFormattingTagOps.Kind.FONT_NAME, parentDialog) },
            "移除对齐方式" to { removeFormattingTagsAndClose(positions, SubtitleFormattingTagOps.Kind.ALIGNMENT, parentDialog) },
            "移除颜色" to { removeFormattingTagsAndClose(positions, SubtitleFormattingTagOps.Kind.COLOR, parentDialog) }
        )
        lateinit var dialog: AlertDialog
        val content = menuColumn(actions) { dialog.dismiss() }
        content.setPadding(menuDp(8), menuDp(4), menuDp(8), menuDp(4))
        val preferredWidth = measureMenuWidth(content).coerceAtLeast(menuDp(200))
        val scrollContent = menuScrollContent(content)
        dialog = AlertDialog.Builder(this)
            .setView(scrollContent)
            .create()
        dialog.window?.decorView?.alpha = 0f
        dialog.setOnShowListener {
            sizeMenuDialog(dialog, scrollContent, maxWidthDp = 420) { preferredWidth }
            scrollContent.doOnPreDraw {
                // Reveal only after the final width is applied, so the centered dialog never flashes elsewhere.
                dialog.window?.decorView?.postOnAnimation {
                    dialog.window?.decorView?.alpha = 1f
                }
            }
        }
        dialog.show()
    }

    private fun removeFormattingTagsAndClose(
        positions: Set<Int>,
        kind: SubtitleFormattingTagOps.Kind,
        parentDialog: AlertDialog
    ) {
        parentDialog.dismiss()
        removeFormattingTags(positions, kind)
    }

    private fun removeFormattingTags(positions: Set<Int>, kind: SubtitleFormattingTagOps.Kind) {
        if (!ensureListMode()) return
        if (stateModel.currentFormat == SubtitleParser.SubtitleFormat.VTT &&
            (kind == SubtitleFormattingTagOps.Kind.ALIGNMENT || kind == SubtitleFormattingTagOps.Kind.ALL)
        ) {
            val result = applyVttDocumentChanges(EditorVttEdit.RemoveTags(positions, kind)) ?: return
            if (result.changedPositions.isEmpty() && !result.documentMetadataChanged) {
                showShortToast("没有可删除的格式化标签")
                return
            }
            showShortToast("已删除格式化标签")
            return
        }
        val updates = positions.sorted().mapNotNull { position ->
            val entry = stateModel.subtitleEntries.getOrNull(position) ?: return@mapNotNull null
            val updatedText = SubtitleFormattingTagOps.remove(entry.text, kind)
            (position to updatedText).takeIf { updatedText != entry.text }
        }
        if (updates.isEmpty()) {
            showShortToast("没有可删除的格式化标签")
            return
        }
        val change = commitListEdit(
            EditorCommand.UpdateTexts(updates, removeBlankEntries = false)
        ) ?: return
        renderCommittedListEdit(change)
        showShortToast("已删除格式化标签")
    }

    private fun toggleSubtitleStyle(positions: Set<Int>, style: SubtitleStyleOps.Style) {
        if (deferLargeListEdit(stateModel.subtitleEntries.size) {
                toggleSubtitleStyle(positions, style)
            }) return
        if (!ensureListMode()) return
        val targets = positions.sorted().mapNotNull { position ->
            stateModel.subtitleEntries.getOrNull(position)?.let { position to it.text }
        }
        val updatedTexts = SubtitleStyleOps.toggle(targets.map { it.second }, style)
        val updates = targets.zip(updatedTexts).mapNotNull { (target, updatedText) ->
            (target.first to updatedText).takeIf { updatedText != target.second }
        }
        if (updates.isEmpty()) return
        commitListEdit(EditorCommand.UpdateTexts(updates, removeBlankEntries = false))
            ?.let(::renderCommittedListEdit)
    }

    private fun showSubtitleColorPicker(positions: Set<Int>, parentDialog: AlertDialog) {
        val settings = SettingsManager.getInstance(this)
        EditorColorPickerDialog(this).show(settings.getSubtitleColor(), settings.getRecentSubtitleColors()) { color ->
            settings.rememberSubtitleColor(color)
            parentDialog.dismiss()
            applySubtitleColor(positions, color)
        }
    }

    private fun applySubtitleColor(positions: Set<Int>, color: Int) {
        if (deferLargeListEdit(stateModel.subtitleEntries.size) {
                applySubtitleColor(positions, color)
            }) return
        if (!prepareFormatEdit()) return
        renderFormatChange(stateModel.applySubtitleColor(positions, color, selectedSubtitleIds()))
    }

    private fun showSubtitleFontPicker(
        positions: Set<Int>,
        requestedName: String,
        parentDialog: AlertDialog? = null
    ) {
        if (!ensureListMode() || positions.isEmpty()) return
        val currentName = requestedName.ifBlank {
            positions.sorted().firstNotNullOfOrNull { position ->
                stateModel.subtitleEntries.getOrNull(position)?.text?.let(::fontNameFromText)
            }.orEmpty()
        }
        var picker: AlertDialog? = null
        picker = com.subtitleedit.editor.EditorFontPickerDialog(this).show(
            initialName = currentName,
            localDir = SubtitleFontManager.fontDirectory(this),
            onChooseFile = {
                pendingFontPositions = positions
                pendingFontName = currentName
                pendingFontParentDialog = parentDialog
                picker?.dismiss()
                fontFileLauncher.launch(arrayOf("*/*"))
            },
            onConfirm = { choice ->
                picker?.dismiss()
                applySubtitleFont(positions, choice.name)
                scheduleSubtitlePreview()
                parentDialog?.dismiss()
            }
        )
    }

    private fun applySubtitleFont(positions: Set<Int>, fontName: String) {
        if (deferLargeListEdit(stateModel.subtitleEntries.size) {
                applySubtitleFont(positions, fontName)
            }) return
        if (!ensureListMode() || fontName.isBlank()) return
        val targets = positions.sorted().mapNotNull { position ->
            stateModel.subtitleEntries.getOrNull(position)?.let { position to it.text }
        }
        val updatedTexts = targets.map { (_, text) ->
            SubtitleFontOps.setFontName(text, fontName, stateModel.currentFormat)
        }
        val updates = targets.zip(updatedTexts).mapNotNull { (target, updatedText) ->
            (target.first to updatedText).takeIf { updatedText != target.second }
        }
        if (updates.isEmpty()) return
        commitListEdit(EditorCommand.UpdateTexts(updates, removeBlankEntries = false))
            ?.let(::renderCommittedListEdit)
    }

    private fun showSubtitleAlignmentPicker(
        positions: Set<Int>,
        parentDialog: AlertDialog? = null,
        coordinateOverride: SubtitleCoordinate? = null,
        coordinateOverrideEnabled: Boolean = false,
        alignmentOverride: Int? = null
    ) {
        if (!ensureListMode() || positions.isEmpty()) return
        val initialAlignment = alignmentOverride ?: positions.sorted().firstNotNullOfOrNull { position ->
            stateModel.subtitleEntries.getOrNull(position)?.text?.let(::alignmentFromText)
        }
        val initialCoordinate = coordinateOverride ?: positions.sorted().firstNotNullOfOrNull { position ->
            stateModel.subtitleEntries.getOrNull(position)?.let {
                SubtitleCoordinateOps.fromExplicitEntry(it, stateModel.currentFormat)
            }
        }
        val firstVttEntry = positions.sorted().firstNotNullOfOrNull { position ->
            stateModel.subtitleEntries.getOrNull(position)
        }
        val vttCoordinateMode = if (stateModel.currentFormat == SubtitleParser.SubtitleFormat.VTT) {
            val settings = firstVttEntry?.cueSettings.orEmpty()
            val hasPlacement = Regex("(?:^|\\s)(?:position|line):", RegexOption.IGNORE_CASE)
                .containsMatchIn(settings)
            if (!hasPlacement) {
                false
            } else {
                val standard = SubtitleCoordinateOps.defaultForAlignment(initialAlignment ?: 2)
                val exact = SubtitleCoordinateOps.fromVttSettings(settings)
                initialAlignment == null || exact == null ||
                    exact.xPercent != standard.xPercent || exact.yPercent != standard.yPercent
            }
        } else {
            false
        }
        val inferredCoordinateEnabled = coordinateOverrideEnabled || (
            vttCoordinateMode && alignmentOverride == null
        )
        EditorAlignmentPickerDialog(this).show(
            initialAlignment = initialAlignment,
            initialCoordinate = initialCoordinate,
            initialCoordinateEnabled = inferredCoordinateEnabled,
            onSelected = { alignment, coordinate ->
                parentDialog?.dismiss()
                applySubtitleAlignmentAndCoordinate(positions, alignment, coordinate)
            },
            onCoordinatePick = { alignment, coordinate, coordinateEnabled ->
                parentDialog?.dismiss()
                beginCoordinatePicker(
                    positions,
                    alignment,
                    coordinate,
                    coordinateEnabled
                )
            }
        )
    }

    private fun applySubtitleAlignment(positions: Set<Int>, alignment: Int) {
        applySubtitleAlignmentAndCoordinate(positions, alignment, null)
    }

    private fun applySubtitleAlignmentAndCoordinate(
        positions: Set<Int>,
        alignment: Int?,
        coordinate: SubtitleCoordinate?
    ) {
        if (deferLargeListEdit(stateModel.subtitleEntries.size) {
                applySubtitleAlignmentAndCoordinate(positions, alignment, coordinate)
            }) return
        if (!ensureListMode()) return
        if (stateModel.currentFormat == SubtitleParser.SubtitleFormat.VTT) {
            applyVttDocumentChanges(EditorVttEdit.Placement(positions, alignment, coordinate))
            return
        }
        val targets = positions.sorted().mapNotNull { position ->
            stateModel.subtitleEntries.getOrNull(position)?.let { position to it.text }
        }
        val updates = targets.mapNotNull { (position, text) ->
            val alignedText = alignment?.let { value ->
                SubtitleAlignmentOps.set(text, value)
            } ?: text
            val updatedText = coordinate?.let { SubtitleCoordinateOps.set(alignedText, it) } ?: alignedText
            (position to updatedText).takeIf { updatedText != text }
        }
        if (updates.isEmpty()) return
        commitListEdit(EditorCommand.UpdateTexts(updates, removeBlankEntries = false))
            ?.let(::renderCommittedListEdit)
    }

    private fun alignmentFromText(text: String): Int? = Regex("\\\\an([1-9])")
        .find(text)
        ?.groupValues
        ?.getOrNull(1)
        ?.toIntOrNull()

    private fun beginCoordinatePicker(
        positions: Set<Int>,
        initialAlignment: Int?,
        initialCoordinate: SubtitleCoordinate,
        initialCoordinateEnabled: Boolean = false
    ) {
        if (stateModel.mediaType != EditorMediaType.VIDEO || !::playbackController.isInitialized) {
            showShortToast("坐标选择需要先打开视频")
            return
        }
        if (coordinatePickerView != null) return
        val firstAttempt = !coordinatePickerPending
        if (firstAttempt) {
            finishWaveformEdits()
            // Capture the mixed/fullscreen state before normalizing the video layout.
            // The normalizer clears isVideoMixed, so reading it afterwards would lose
            // the user's layout and the picker could never restore it.
            coordinatePickerPending = true
            coordinatePickerGeneration++
            coordinatePickerInitialAlignment = initialAlignment
            coordinatePickerInitialCoordinate = initialCoordinate
            coordinatePickerInitialCoordinateEnabled = initialCoordinateEnabled
            coordinatePreview = EditorCoordinatePreview(
                stateModel.subtitleEntries, stateModel.currentFormat, positions, stateModel.document.value
            )
            coordinatePickerWasMixed = stateModel.isVideoMixed
            coordinatePickerWasFullscreen = stateModel.isVideoFullscreen
            coordinatePickerWasPlaying = playbackController.isCurrentlyPlaying
            coordinatePickerOverlayVisibility = binding.videoControlsOverlay.visibility
            coordinatePickerOverlayAlpha = binding.videoControlsOverlay.alpha
            if (::videoFullscreenController.isInitialized) {
                // Mixed display moves mpvView into waveformVideoOverlay. Put it back in the
                // normal viewport before placing the picker on top of the video.
                videoFullscreenController.resetMixedDisplay()
                exitVideoFullscreen()
                if (coordinatePickerWasMixed) {
                    videoFullscreenController.expandInlineDisplay()
                }
            }
        }

        val viewport = binding.videoViewportContainer
        if (viewport.width <= 0 || viewport.height <= 0) {
            val generation = coordinatePickerGeneration
            viewport.post {
                if (coordinatePickerPending && coordinatePickerGeneration == generation) {
                    beginCoordinatePicker(
                        positions,
                        initialAlignment,
                        initialCoordinate,
                        initialCoordinateEnabled
                    )
                }
            }
            return
        }
        coordinatePickerPending = false

        playbackController.pauseForLifecycle()
        binding.videoControlsOverlay.animate().cancel()
        binding.videoControlsOverlay.alpha = 0f
        binding.videoControlsOverlay.visibility = View.GONE

        val picker = EditorCoordinatePickerView(
            context = this,
            initial = initialCoordinate,
            videoAspectRatio = videoDisplayAspectRatio()
        ) { coordinate ->
            updateCoordinatePickerPreview(coordinate)
        }
        coordinatePickerView = picker
        viewport.addView(
            picker,
            FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
        )
        coordinatePickerBottomBar = createCoordinatePickerBottomBar()
        (binding.editorRoot as? CoordinatorLayout)?.let { root ->
            val params = CoordinatorLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                menuDp(56)
            ).apply {
                gravity = Gravity.BOTTOM
            }
            root.addView(coordinatePickerBottomBar, params)
        }
        updateCoordinatePickerPreview(initialCoordinate)
    }

    /** Returns the display aspect ratio used by the video surface, if media metadata is usable. */
    private fun videoDisplayAspectRatio(): Float? {
        val mediaFile = stateModel.currentFile?.takeIf { it.isFile } ?: return null
        val retriever = MediaMetadataRetriever()
        return try {
            retriever.setDataSource(mediaFile.absolutePath)
            val width = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH)
                ?.toFloatOrNull()
            val height = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT)
                ?.toFloatOrNull()
            val rotation = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_ROTATION)
                ?.toIntOrNull() ?: 0
            if (width == null || height == null || width <= 0f || height <= 0f) {
                null
            } else if (rotation == 90 || rotation == 270) {
                height / width
            } else {
                width / height
            }
        } catch (_: Throwable) {
            null
        } finally {
            runCatching { retriever.release() }
        }
    }

    private fun createCoordinatePickerBottomBar(): LinearLayout = LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        setPadding(menuDp(16), menuDp(6), menuDp(16), menuDp(6))
        setBackgroundColor(Color.argb(230, 20, 20, 20))
        elevation = menuDp(4).toFloat()
        addView(TextView(this@EditorActivity).apply {
            text = "拖动绿色十字调整字幕位置"
            textSize = 14f
            setTextColor(Color.WHITE)
        }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        addView(android.widget.Button(this@EditorActivity).apply {
            text = "取消"
            setOnClickListener { finishCoordinatePicker(confirm = false) }
        }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, menuDp(48)))
        addView(android.widget.Button(this@EditorActivity).apply {
            text = "确定"
            setOnClickListener { finishCoordinatePicker(confirm = true) }
        }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, menuDp(48)))
    }

    private fun updateCoordinatePickerPreview(coordinate: SubtitleCoordinate) {
        if (coordinatePickerView == null) return
        val entries = coordinatePreview?.entries(
            stateModel.subtitleEntries, stateModel.currentFormat, stateModel.document.value, coordinate
        ) ?: return
        // Dragging can generate dozens of motion events. Keep the preview responsive while
        // avoiding an mpv subtitle-track replacement for every event.
        subtitlePreviewController.schedule(
            format = stateModel.currentFormat,
            entries = entries,
            sourceViewMode = stateModel.isSourceViewMode,
            sourceContent = if (stateModel.isSourceViewMode) stateModel.sourceViewContent else stateModel.originalFileContent,
            debounceMs = 70L,
            entriesHaveStableStructure = true
        )
    }

    private fun finishCoordinatePicker(confirm: Boolean) {
        val picker = coordinatePickerView ?: return
        val selectedCoordinate = picker.coordinate()
        val positions = coordinatePreview?.positions(
            stateModel.subtitleEntries, stateModel.currentFormat, stateModel.document.value
        ).orEmpty()
        val selectedAlignment = coordinatePickerInitialAlignment
        val coordinateWasEnabled = coordinatePickerInitialCoordinateEnabled

        coordinatePickerView = null
        coordinatePickerGeneration++
        coordinatePickerBottomBar?.let { bar ->
            (bar.parent as? ViewGroup)?.removeView(bar)
        }
        coordinatePickerBottomBar = null
        (picker.parent as? ViewGroup)?.removeView(picker)

        coordinatePreview = null
        scheduleSubtitlePreview()
        binding.videoControlsOverlay.animate().cancel()
        binding.videoControlsOverlay.alpha = coordinatePickerOverlayAlpha
        binding.videoControlsOverlay.visibility = coordinatePickerOverlayVisibility
        playbackController.resumeAfterTransientOverlay(coordinatePickerWasPlaying)
        if (coordinatePickerWasMixed && ::videoFullscreenController.isInitialized) {
            videoFullscreenController.setMixedDisplay(true)
        }

        coordinatePickerInitialAlignment = null
        val coordinateForDialog = if (confirm) selectedCoordinate else coordinatePickerInitialCoordinate
        // The picker only stages a value. Keep the checkbox state from the
        // alignment dialog so the final dialog confirmation remains the one
        // place that applies a coordinate to subtitles.
        val coordinateEnabled = coordinateWasEnabled
        coordinatePickerInitialCoordinate = null
        coordinatePickerInitialCoordinateEnabled = false
        coordinatePickerWasMixed = false
        val restoreFullscreen = coordinatePickerWasFullscreen
        coordinatePickerWasFullscreen = false
        if (restoreFullscreen && ::videoFullscreenController.isInitialized) {
            // Coordinate picking temporarily uses the inline editor viewport. Restore
            // the user's fullscreen state after the picker overlay is removed.
            videoFullscreenController.toggle()
        }
        // Return to the alignment dialog in both cases. Confirm fills the newly picked
        // coordinate; cancel keeps the value that was shown before entering the picker.
        if (positions.isEmpty()) return
        showSubtitleAlignmentPicker(
            positions,
            null,
            coordinateForDialog,
            coordinateOverrideEnabled = coordinateEnabled,
            alignmentOverride = selectedAlignment
        )
    }

    /** Cancels a picker that is waiting for the video viewport to obtain a size. */
    private fun cancelPendingCoordinatePicker() {
        if (!coordinatePickerPending || coordinatePickerView != null) return
        val positions = coordinatePreview?.positions(
            stateModel.subtitleEntries, stateModel.currentFormat, stateModel.document.value
        ).orEmpty()
        val initialCoordinate = coordinatePickerInitialCoordinate
        val initialAlignment = coordinatePickerInitialAlignment
        val initialCoordinateEnabled = coordinatePickerInitialCoordinateEnabled
        val restoreMixed = coordinatePickerWasMixed
        val restoreFullscreen = coordinatePickerWasFullscreen
        coordinatePickerPending = false
        coordinatePickerGeneration++
        coordinatePreview = null
        coordinatePickerInitialAlignment = null
        coordinatePickerInitialCoordinate = null
        coordinatePickerInitialCoordinateEnabled = false
        coordinatePickerWasMixed = false
        coordinatePickerWasFullscreen = false
        if (restoreMixed && ::videoFullscreenController.isInitialized) {
            videoFullscreenController.setMixedDisplay(true)
        }
        if (restoreFullscreen && ::videoFullscreenController.isInitialized) {
            videoFullscreenController.toggle()
        }
        if (positions.isEmpty()) return
        showSubtitleAlignmentPicker(
            positions,
            null,
            initialCoordinate,
            coordinateOverrideEnabled = initialCoordinateEnabled,
            alignmentOverride = initialAlignment
        )
    }

    private fun fontNameFromText(text: String): String? {
        val match = Regex(
            "<font\\b[^>]*\\b(?:face|font-family)\\s*=\\s*(['\"])(.*?)\\1",
            RegexOption.IGNORE_CASE
        ).find(text) ?: return null
        return match.groupValues[2].trim().takeIf { it.isNotEmpty() }
    }

    private fun menuColumn(
        actions: List<Pair<String, () -> Unit>>,
        dismiss: () -> Unit
    ): LinearLayout = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        actions.forEach { (label, action) ->
            addView(
                menuActionView(label, action, trailingChevron = false, dismiss = dismiss),
                LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                )
            )
        }
    }

    private fun menuScrollContent(content: View): ScrollView = ScrollView(this).apply {
        addView(
            content,
            ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            )
        )
    }

    private fun menuActionView(
        label: String,
        action: () -> Unit,
        trailingChevron: Boolean,
        dismiss: () -> Unit
    ): LinearLayout = LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        minimumHeight = menuDp(40)
        setPadding(menuDp(10), menuDp(3), menuDp(10), menuDp(3))
        isClickable = true
        isFocusable = true
        contentDescription = if (trailingChevron) "$label, 子菜单" else label
        addView(TextView(this@EditorActivity).apply {
            text = label
            textSize = 15f
            gravity = Gravity.CENTER_VERTICAL
            if (trailingChevron) setSingleLine(true)
        }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        if (trailingChevron) {
            addView(ImageView(this@EditorActivity).apply {
                setImageResource(R.drawable.ic_arrow_right)
                imageTintList = ContextCompat.getColorStateList(this@EditorActivity, R.color.on_surface_variant)
                scaleType = ImageView.ScaleType.CENTER_INSIDE
                importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
            }, LinearLayout.LayoutParams(
                menuDp(22),
                menuDp(22)
            ).apply { marginStart = menuDp(8) })
        }
        setOnClickListener {
            dismiss()
            action()
        }
        val selectableBackground = android.util.TypedValue()
        if (theme.resolveAttribute(android.R.attr.selectableItemBackground, selectableBackground, true)) {
            setBackgroundResource(selectableBackground.resourceId)
        }
    }

    private fun measureMenuWidth(menu: View): Int {
        menu.measure(
            View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED),
            View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED)
        )
        return menu.measuredWidth
    }

    private fun sizeMenuDialog(
        dialog: AlertDialog,
        content: View,
        maxWidthDp: Int = 640,
        preferredContentWidth: (availableWidth: Int) -> Int
    ) {
        val window = dialog.window ?: return
        val maximumWidth = minOf(resources.displayMetrics.widthPixels - menuDp(16), menuDp(maxWidthDp))
        window.setLayout(maximumWidth, ViewGroup.LayoutParams.WRAP_CONTENT)
        content.doOnPreDraw {
            // Include the actual themed dialog insets instead of guessing its padding.
            val horizontalInsets = (window.decorView.width - content.width).coerceAtLeast(0)
            val preferredWidth = preferredContentWidth(content.width) + horizontalInsets
            window.setLayout(minOf(preferredWidth, maximumWidth), ViewGroup.LayoutParams.WRAP_CONTENT)
        }
    }

    private fun menuDp(value: Int): Int =
        (value * resources.displayMetrics.density + 0.5f).toInt()
    
    /**
     * 显示针对选中项的操作菜单
     */
    private fun showSelectionContextMenu(hasClipboard: Boolean) {
        if (!ensureListMode()) return
        
        val selectedPositions = subtitleAdapter.getSelectedPositions().sorted()
        val canMergeSelected = selectedPositions.size > 1 &&
            selectedPositions.zipWithNext().all { (left, right) -> right == left + 1 }
        val actions = mutableListOf<Pair<String, () -> Unit>>()
        if (stateModel.currentFormat == SubtitleParser.SubtitleFormat.VTT) {
            actions += "样式" to { showVttStyleDialog() }
            actions += "说话人列表" to { showVttSpeakerListDialog() }
            if (canShowVttBrowserPreview()) {
                actions += "浏览器预览" to { showVttBrowserPreview() }
            }
        }
        actions.add("时间偏移" to { showOffsetDialogForSelection() })
        actions.add("AI 翻译" to { showAiTranslate() })
        actions.add("复制" to { copySelected() })
        actions.add("剪切 (粘贴后删除)" to { cutSelected() })
        actions.add((if (hasClipboard) "粘贴 (${stateModel.clipboardTexts.size}项)" else "粘贴") to {
            if (hasClipboard) pasteToSelected() else ensureClipboardNotEmpty()
        })
        if (canMergeSelected) {
            actions.add("合并所选行" to { mergeSubtitlePositions(selectedPositions) })
        }
        val canExtendSelectedToPrevious = selectedPositions.any { it > 0 }
        val canExtendSelectedToNext = selectedPositions.any {
            it + 1 < stateModel.subtitleEntries.size
        }
        if (canExtendSelectedToPrevious) {
            actions.add("向前延伸至上一行" to {
                extendSubtitleToAdjacent(selectedPositions.toSet(), towardPrevious = true)
            })
        }
        if (canExtendSelectedToNext) {
            actions.add("向后延伸至下一行" to {
                extendSubtitleToAdjacent(selectedPositions.toSet(), towardPrevious = false)
            })
        }
        actions.add("删除选中" to { deleteSelectedSubtitles() })

        showSplitContextMenu("对勾选字幕操作", actions, selectedPositions.toSet())
    }

    private fun extendSubtitleToAdjacent(positions: Set<Int>, towardPrevious: Boolean) {
        if (deferLargeListEdit(stateModel.subtitleEntries.size) {
                extendSubtitleToAdjacent(positions, towardPrevious)
            }) return
        if (!ensureListMode()) return
        val change = commitListEdit(
            EditorCommand.ExtendToAdjacent(positions, towardPrevious)
        )
        if (change == null) {
            showShortToast("没有可延伸的字幕")
            return
        }
        renderCommittedListEdit(change)
        showShortToast(
            if (positions.size > 1) "已延伸 ${change.result.changedPositions.size} 行字幕"
            else if (towardPrevious) "已向前延伸至上一行" else "已向后延伸至下一行"
        )
    }

    private fun mergeSubtitlePositions(positions: List<Int>) {
        if (deferLargeListEdit(stateModel.subtitleEntries.size) { mergeSubtitlePositions(positions) }) return
        if (!ensureListMode()) return
        val sortedPositions = positions.distinct().sorted()
        if (sortedPositions.size < 2 ||
            sortedPositions.zipWithNext().any { (left, right) -> right != left + 1 }
        ) {
            showShortToast("只能合并连续字幕")
            return
        }

        val mergedEntryIds = sortedPositions.mapNotNull { position ->
            stateModel.subtitleEntries.getOrNull(position)?.stableId
        }.toSet()
        val change = commitListEdit(
            EditorCommand.Merge(sortedPositions), selectedSubtitleIds() - mergedEntryIds
        )
        if (change == null) {
            showShortToast("没有可合并的字幕")
            return
        }
        cutPasteController.clear()
        renderCommittedListEdit(change)
        showShortToast("已合并 ${sortedPositions.size} 行字幕")
    }
    
    /**
     * 复制单个字幕（长按的字幕）
     */
    private fun copySingle(position: Int) {
        if (stateModel.isSourceViewMode) return
        
        if (position >= 0 && position < stateModel.subtitleEntries.size) {
            stateModel.clipboardTexts = listOf(stateModel.subtitleEntries[position].text)
            cutPasteController.clear()
            com.subtitleedit.util.OverwritingToast.makeText(this, "已复制", Toast.LENGTH_SHORT).show()
        }
    }
    
    /**
     * 剪切单个字幕（长按的字幕）
     */
    private fun cutSingle(position: Int) {
        if (stateModel.isSourceViewMode) return
        
        if (position >= 0 && position < stateModel.subtitleEntries.size) {
            // 先保存到剪贴板
            stateModel.clipboardTexts = listOf(stateModel.subtitleEntries[position].text)
            cutPasteController.markSingleCut(position)
            com.subtitleedit.util.OverwritingToast.makeText(this, "已剪切", Toast.LENGTH_SHORT).show()
        }
    }
    
    /**
     * 剪切选中的字幕
     */
    private fun cutSelected() {
        if (!ensureListMode()) return
        
        val selectedEntries = requireSelectedEntries("请先选择要剪切的字幕") ?: return
        
        stateModel.clipboardTexts = listOperationsController.copy(stateModel.subtitleEntries, selectedEntries.map { it.second })
        cutPasteController.markMultiCut(selectedEntries.map { it.second })
        com.subtitleedit.util.OverwritingToast.makeText(this, "已剪切 ${stateModel.clipboardTexts.size} 项", Toast.LENGTH_SHORT).show()
    }
    
    /**
     * 执行剪切删除操作（在粘贴后调用）
     */
    private fun performCutDelete(): Boolean {
        if (!cutPasteController.hasPendingCut()) return true

        val deletedIndices = cutPasteController.snapshotDeletedIndices().filterTo(mutableSetOf()) {
            it in stateModel.subtitleEntries.indices
        }
        if (deletedIndices.isNotEmpty()) {
            val change = commitListEdit(EditorCommand.Delete(deletedIndices)) ?: return false
            syncAfterDelete(deletedIndices, change)
        }
        cutPasteController.clear()
        return true
    }
    
    /**
     * 粘贴到指定位置（单行替换）
     */
    private fun pasteToPosition(position: Int) {
        if (deferLargeListEdit(stateModel.subtitleEntries.size) { pasteToPosition(position) }) return
        if (!ensureListMode()) return
        
        if (!ensureClipboardNotEmpty()) return

        if (position >= 0 && position < stateModel.subtitleEntries.size) {
            val targetSnapshot = SubtitleEntryOps.deepCopy(stateModel.subtitleEntries[position])
            var targetPosition = position
            // 如果是剪切模式，先删除原字幕
            if (cutPasteController.hasPendingCut()) {
                targetPosition = cutPasteController.adjustPastePositionAfterCut(position)
                if (!performCutDelete()) return
            }

            targetPosition = if (stateModel.subtitleEntries.isEmpty()) 0
                else targetPosition.coerceIn(0, stateModel.subtitleEntries.lastIndex)
            val change = commitListEdit(
                EditorCommand.PasteAt(targetPosition, stateModel.clipboardTexts, fallbackEntry = targetSnapshot)
            ) ?: return
            renderCommittedListEdit(change)
            if (change.result.structureChanged) {
                com.subtitleedit.util.OverwritingToast.makeText(this, "已粘贴 ${stateModel.clipboardTexts.size} 项", Toast.LENGTH_SHORT).show()
            } else {
                com.subtitleedit.util.OverwritingToast.makeText(this, "已粘贴", Toast.LENGTH_SHORT).show()
            }
        }
    }
    
    /**
     * 删除单个字幕（长按的字幕）
     */
    private fun deleteSingleSubtitle(position: Int) {
        if (!ensureListMode()) return
        
        if (position >= 0 && position < stateModel.subtitleEntries.size) {
                showDeleteConfirm("确定要删除此字幕吗？") {
                    if (deferLargeListEdit(stateModel.subtitleEntries.size) {
                            deleteSingleSubtitleConfirmed(position)
                        }) return@showDeleteConfirm
                    deleteSingleSubtitleConfirmed(position)
            }
        }
    }

    private fun deleteSingleSubtitleConfirmed(position: Int) {
        val change = commitListEdit(EditorCommand.Delete(setOf(position))) ?: return
        syncAfterDelete(setOf(position), change)
        com.subtitleedit.util.OverwritingToast.makeText(this, "已删除", Toast.LENGTH_SHORT).show()
    }
    
    /**
     * 插入字幕到指定位置
     */
    private fun insertSubtitle(
        after: Boolean,
        refPosition: Int,
        pasteAfterInsert: Boolean = false
    ) {
        if (deferLargeListEdit(stateModel.subtitleEntries.size) {
                insertSubtitle(after, refPosition, pasteAfterInsert)
            }) return
        if (!ensureListMode()) return
        if (refPosition !in stateModel.subtitleEntries.indices) return
        if (pasteAfterInsert && !ensureClipboardNotEmpty()) return

        // 剪切粘贴会删除来源行，先保留参考行时间并修正插入位置。
        val refEntry = SubtitleEntryOps.deepCopy(stateModel.subtitleEntries[refPosition])
        var insertPosition = if (after) refPosition + 1 else refPosition
        if (pasteAfterInsert && cutPasteController.hasPendingCut()) {
            insertPosition = cutPasteController.adjustPastePositionAfterCut(insertPosition)
            if (!performCutDelete()) return
        }
        insertPosition = insertPosition.coerceIn(0, stateModel.subtitleEntries.size)

        val durationPerEntryMs = if (pasteAfterInsert) SubtitleEntryOps.DEFAULT_INSERT_DURATION_MS
            else SubtitleEntryOps.DEFAULT_NEW_SUBTITLE_DURATION_MS
        val insertedEntries = listOperationsController.createInserted(
            after, refEntry, stateModel.subtitleEntries.getOrNull(insertPosition - 1),
            stateModel.subtitleEntries.getOrNull(insertPosition),
            if (pasteAfterInsert) stateModel.clipboardTexts else listOf("新字幕"), insertPosition,
            durationPerEntryMs
        )
        val change = commitListEdit(EditorCommand.Insert(insertPosition, insertedEntries)) ?: return
        renderCommittedListEdit(change)
        val message = if (pasteAfterInsert) {
            "已${if (after) "向后" else "向前"}粘贴 ${stateModel.clipboardTexts.size} 项"
        } else {
            "已插入新字幕"
        }
        com.subtitleedit.util.OverwritingToast.makeText(this, message, Toast.LENGTH_SHORT).show()
    }

    private fun insertSubtitleFromTimestamp(startMs: Long, endMs: Long) {
        finishWaveformEdits()
        val realStart = minOf(startMs, endMs)
        val realEnd = maxOf(startMs, endMs)
        if (realEnd - realStart < 100) return
        if (stateModel.currentFormat.isSourceOnly) {
            showShortToast("当前格式不支持打轴插入")
            return
        }

        val newEntry = SubtitleEntry().apply {
            this.startTime = realStart
            this.endTime = realEnd
            this.text = "新字幕"
        }
        val insertPos = stateModel.subtitleEntries.indexOfFirst { it.startTime > realStart }
            .let { if (it == -1) stateModel.subtitleEntries.size else it }

        val change = commitListEdit(EditorCommand.Insert(insertPos, listOf(newEntry)), allowSourceMode = true)
            ?: return
        renderCommittedListEdit(change)
        com.subtitleedit.util.OverwritingToast.makeText(this, "已插入新字幕", Toast.LENGTH_SHORT).show()
    }

    /**
     * 显示针对选中字幕的时间偏移对话框
     */
    private fun showOffsetDialogForSelection() {
        if (!ensureListMode()) return
        showOffsetInputDialog("时间偏移 (只对勾选字幕)") { totalOffset ->
            applyOffsetToSelection(totalOffset)
        }
    }
    
    /**
     * 对选中的字幕应用时间偏移
     */
    private fun applyOffsetToSelection(offsetMs: Long) {
        if (deferLargeListEdit(stateModel.subtitleEntries.size) { applyOffsetToSelection(offsetMs) }) return
        if (!ensureListMode()) return
        
        val selectedEntries = requireSelectedEntries("没有选中的字幕") ?: return
        
        val change = commitListEdit(EditorCommand.ApplyOffset(selectedEntries.map { it.second }.toSet(), offsetMs))
            ?: return
        renderCommittedListEdit(change)
        showShortToast("已对选中项应用 ${offsetMs}ms 偏移")
    }
    
    private fun showTimeEditDialog(entry: SubtitleEntry, position: Int, isStartTime: Boolean) {
        subtitleDialogController.showTime(position, isStartTime)
    }

    private fun showTextEditDialog(entry: SubtitleEntry, position: Int) {
        subtitleDialogController.showText(position)
    }

    private fun showWebVttCueDialog(position: Int) {
        subtitleDialogController.showWebVttCue(position)
    }
    /**
     * 复制选中的字幕（支持多行）
     */
    private fun copySelected() {
        if (!ensureListMode()) return
        
        val selectedEntries = requireSelectedEntries("请先选择要复制的字幕") ?: return
        
        stateModel.clipboardTexts = listOperationsController.copy(stateModel.subtitleEntries, selectedEntries.map { it.second })
        cutPasteController.clear()
        com.subtitleedit.util.OverwritingToast.makeText(this, "已复制 ${stateModel.clipboardTexts.size} 项", Toast.LENGTH_SHORT).show()
    }
    
    /**
     * 粘贴到选中的位置
     */
    private fun pasteToSelected() {
        if (deferLargeListEdit(stateModel.subtitleEntries.size, ::pasteToSelected)) return
        if (!ensureListMode()) return
        
        if (!ensureClipboardNotEmpty()) return
        
        val selectedEntries = requireSelectedEntries("请先选择要粘贴到的字幕") ?: return

        val selectedPositionsBeforeCut = selectedEntries.map { it.second }.sorted()
        if (stateModel.clipboardTexts.size < selectedPositionsBeforeCut.size) {
            showShortToast("剪贴板行数不足：剪贴板 ${stateModel.clipboardTexts.size} 行，当前选中 ${selectedPositionsBeforeCut.size} 行")
            return
        }
        var selectedPositions = selectedPositionsBeforeCut

        // 如果是剪切模式，先删除原字幕，并同步调整目标选中位置
        if (cutPasteController.hasPendingCut()) {
            val deletedIndices = cutPasteController.snapshotDeletedIndices()
            if (selectedPositionsBeforeCut.any { it in deletedIndices }) {
                showShortToast("剪切来源不能同时作为粘贴目标")
                return
            }
            val sortedDeleted = deletedIndices.sorted()
            var deletedBefore = 0
            selectedPositions = selectedPositionsBeforeCut.map { pos ->
                while (deletedBefore < sortedDeleted.size && sortedDeleted[deletedBefore] < pos) {
                    deletedBefore++
                }
                pos - deletedBefore
            }.filter { it >= 0 }
            if (!performCutDelete()) return
        }

        if (selectedPositions.isEmpty()) {
            showShortToast("没有可粘贴到的目标位置")
            return
        }

        val change = commitListEdit(EditorCommand.PasteToSelection(selectedPositions, stateModel.clipboardTexts))
            ?: return
        renderCommittedListEdit(change)
        com.subtitleedit.util.OverwritingToast.makeText(this, "已粘贴 ${stateModel.clipboardTexts.size} 项", Toast.LENGTH_SHORT).show()
    }
    
    private fun markAsChanged() {
        stateModel.hasUnsavedChanges = true
    }

    private fun currentHistoryListState(): EditorEditHistory.ListState =
        EditorEditHistory.ListState(
            entries = stateModel.subtitleEntries.map { it.copy() },
            selectedIds = if (::subtitleAdapter.isInitialized) {
                val currentIds = stateModel.subtitleEntries.mapTo(mutableSetOf()) { it.stableId }
                subtitleAdapter.getSelectedEntries()
                    .mapTo(mutableSetOf()) { it.first.stableId }
                    .filterTo(mutableSetOf()) { it in currentIds }
            } else {
                emptySet()
            }
        )

    private fun initializeEditHistoryBaseline(clearHistory: Boolean) {
        historyCoordinator.initialize(clearHistory)
    }

    private fun syncEditHistoryBaseline() {
        historyCoordinator.sync()
    }

    private fun recordListStateChange(selectedIdsOverride: Set<Long>? = null) {
        if (suppressHistoryRecording) return
        historyCoordinator.recordList(selectedIdsOverride)
    }

    private fun recordSourceTextChange(
        beforeText: String,
        afterText: String
    ) {
        if (suppressHistoryRecording) return
        recordSourceTextEdit(EditorSourceTextEdit.between(beforeText, afterText), beforeText)
    }

    private fun recordSourceTextEdit(edit: EditorSourceTextEdit, beforeText: String) {
        if (suppressHistoryRecording) return
        historyCoordinator.recordSource(edit, beforeText)
    }

    private fun recordListSelectionChange() {
        if (suppressHistoryRecording || stateModel.isSourceViewMode) return
        recordListStateChange()
    }

    private fun undoEdit() {
        finishWaveformEdits()
        if (sourceHistorySyncPending || sourceListHistorySyncPending) {
            showShortToast("正在同步，请稍候")
            return
        }
        if (deferLargeListEdit(stateModel.subtitleEntries.size, ::undoEdit)) return
        suppressHistoryRecording = true
        val applied = try {
            historyCoordinator.undo()
        } catch (error: Exception) {
            showShortToast("撤回失败：${error.message ?: "文档已变化"}")
            false
        } finally {
            suppressHistoryRecording = false
        }
        if (!applied) {
            invalidateOptionsMenu()
            return
        }
        invalidateOptionsMenu()
    }

    private fun redoEdit() {
        finishWaveformEdits()
        if (sourceHistorySyncPending || sourceListHistorySyncPending) {
            showShortToast("正在同步，请稍候")
            return
        }
        if (deferLargeListEdit(stateModel.subtitleEntries.size, ::redoEdit)) return
        suppressHistoryRecording = true
        val applied = try {
            historyCoordinator.redo()
        } catch (error: Exception) {
            showShortToast("恢复失败：${error.message ?: "文档已变化"}")
            false
        } finally {
            suppressHistoryRecording = false
        }
        if (!applied) {
            invalidateOptionsMenu()
            return
        }
        invalidateOptionsMenu()
    }

    private fun applySourceHistoryOperation(
        operation: EditorEditHistory.Operation,
        undo: Boolean
    ) {
        val source = operation as? EditorEditHistory.Operation.SourceChange ?: return
        val targetText = source.edit.applyTo(stateModel.sourceViewContent, undo)
        applySourceHistoryText(targetText, sourceEdit = source.edit, undo = undo)
    }

    private fun applyListHistoryResult(
        result: EditorHistoryCommandResult,
        operation: EditorEditHistory.Operation.ListChange,
        undo: Boolean
    ) {
        val updatedSource = result.sourceText ?: stateModel.sourceViewContent
        if (operation.isSelectionOnly()) {
            listPresentationController.bindSelection(result.selectedIds)
            return
        }
        // The model owns source, dirty state, baseline and incremental publication.
        // Keep both editor views on the same committed rows without installing copies.
        if (stateModel.isSourceViewMode) {
            sourceWaveformSyncController.cancel()
            cancelSourcePreview()
            stateModel.documentState.sourceViewEditGeneration++
            sourceViewHasPendingEdits = false
            setSourceViewEditorText(
                updatedSource, preserveScroll = true,
                changeHint = operation.sourceEdit?.let { sourceEditToDocumentChange(it, undo) }
            )
            syncHistoryWaveform(result)
            stateModel.documentState.sourceViewEntriesGeneration =
                stateModel.documentState.sourceViewEditGeneration
            updateFormatInfo()
            if (::playbackController.isInitialized) playbackController.invalidateHighlightCache()
            if (::searchController.isInitialized) searchController.onDocumentChanged()
            // History already installed the target entries locally. Refresh the video track
            // with those entries; waiting for a source parse here leaves the old subtitle track
            // visible even though the editor has been reverted.
            scheduleSubtitlePreview(debounceMs = 0L)
            return
        }

        if (subtitleAdapter.itemCount != result.entries.size || result.structureChanged) {
            val first = result.ranges.minOfOrNull { it.start } ?: 0
            pendingListIndexRefreshStart = minOf(pendingListIndexRefreshStart ?: first, first)
            submitSubtitleList(
                refreshAll = false,
                selectedStableIds = result.selectedIds,
                syncWaveform = false,
                markChanged = false,
                refreshDocument = false,
                schedulePreview = false
            ) {
                listPresentationController.notifyPositions(result.updatedPositions, allowFullRefresh = false)
                listPresentationController.notifyTimeConflicts(result.timeConflictPositions)
            }
        } else {
            listPresentationController.notifyPositions(result.updatedPositions, allowFullRefresh = false)
            listPresentationController.bindSelection(result.selectedIds)
            if (result.documentMetadataChanged) updateFormatInfo()
            if (::playbackController.isInitialized) playbackController.invalidateHighlightCache()
            if (::searchController.isInitialized) searchController.onDocumentChanged()
        }
        syncHistoryWaveform(result)
        scheduleSubtitlePreview(debounceMs = 0L)
    }

    private fun syncHistoryWaveform(result: EditorHistoryCommandResult) {
        result.ranges.forEach { range ->
            syncWaveformSubtitleRange(range.start, range.removedCount, range.inserted)
        }
        if (result.updatedPositions.isNotEmpty()) {
            syncWaveformSubtitles(preserveSelection = true, changedPositions = result.updatedPositions)
        }
        if (result.structureChanged && result.ranges.isEmpty()) {
            syncWaveformSubtitles(preserveSelection = true)
        }
    }

    private fun applySourceHistoryText(
        targetText: String,
        cachedEntries: List<SubtitleEntry>? = null,
        sourceEdit: EditorSourceTextEdit? = null,
        undo: Boolean = false
    ) {
        val previousText = stateModel.sourceViewContent
        val selectedIds = selectedSubtitleIds()
        val previousCount = stateModel.subtitleEntries.size
        stateModel.originalFileContent = targetText
        stateModel.sourceViewContent = targetText
        stateModel.sourceHistoryTextSnapshot = targetText
        stateModel.hasUnsavedChanges = true
        sourceEdit?.let { stateModel.documentState.updateVttMetadataForSourceEdit(targetText, it.lineNumber) }
        if (stateModel.isSourceViewMode) {
            sourceWaveformSyncController.cancel()
            cancelSourcePreview()
            stateModel.documentState.sourceViewEditGeneration++
            sourceViewHasPendingEdits = false
            setSourceViewEditorText(
                targetText,
                preserveScroll = true,
                changeHint = sourceEdit?.let { sourceEditToDocumentChange(it, undo) }
            )
            var appliedLocally = false
            if (cachedEntries != null) {
                sourceHistorySyncPending = false
                applySourceViewEntries(cachedEntries)
                stateModel.documentState.sourceViewEntriesGeneration = stateModel.documentState.sourceViewEditGeneration
                appliedLocally = true
            } else if (sourceEdit != null && applySourceHistoryEditLocally(
                edit = sourceEdit,
                undo = undo,
                before = previousText,
                after = targetText
            )) {
                sourceHistorySyncPending = false
                appliedLocally = true
            } else {
                // Complex undo/redo patches (for example a merged VTT cue or a timestamp-map
                // edit) cannot be reconciled from one block safely. Serialize one fallback parse
                // and keep editing/history controls disabled until its result is installed.
                scheduleSourceViewPreview()
            }
            if (appliedLocally) scheduleSubtitlePreview(debounceMs = 0L)
            updateFormatInfo()
            return
        }

        // A source-text history operation can be undone after the user has switched to list
        // view. The list rows are still the pre-undo model at this point, so reconcile them before
        // scheduling the video preview. Simple edits use the same block-local path as source mode;
        // complex edits fall back to the serialized document parse below.
        stateModel.documentState.sourceViewEditGeneration++
        if (cachedEntries == null && sourceEdit != null && applySourceHistoryEditLocally(
                edit = sourceEdit,
                undo = undo,
                before = previousText,
                after = targetText
            )
        ) {
            stateModel.documentState.sourceViewEntriesGeneration =
                stateModel.documentState.sourceViewEditGeneration
            stateModel.sourceViewNeedsListSync = false
            submitSubtitleList(
                refreshAll = false,
                selectedStableIds = selectedIds,
                syncWaveform = false,
                markChanged = false
            )
            scheduleSubtitlePreview(debounceMs = 0L)
            return
        }

        if (cachedEntries == null) {
            scheduleListSourceParse(targetText, stateModel.documentState.sourceViewEditGeneration)
            return
        }
        applySourceViewEntries(cachedEntries)
        stateModel.documentState.sourceViewEntriesGeneration =
            stateModel.documentState.sourceViewEditGeneration
        stateModel.sourceViewNeedsListSync = false
        if (previousCount != stateModel.subtitleEntries.size || subtitleAdapter.itemCount != stateModel.subtitleEntries.size) {
            submitSubtitleList(
                refreshAll = false,
                selectedStableIds = selectedIds,
                syncWaveform = false,
                markChanged = false
            )
        } else {
            subtitleAdapter.setSelectionByStableIds(selectedIds)
            updateSelectedCountDisplay()
        }
        scheduleSubtitlePreview()
    }

    /** Apply a text-only undo/redo immediately when it stays inside one subtitle block. */
    private fun applySourceHistoryEditLocally(
        edit: EditorSourceTextEdit,
        undo: Boolean,
        before: String,
        after: String
    ): Boolean {
        if (applyBlankSourceLineEdit(before, after, edit, undo)) return true
        val oldFragment = if (undo) edit.insertedText else edit.deletedText
        val newFragment = if (undo) edit.deletedText else edit.insertedText
        if (sourceLineEditController.requiresFullParse(
                before = before,
                after = after,
                format = stateModel.currentFormat,
                startOffset = edit.startOffset,
                oldEndOffset = edit.startOffset + oldFragment.length,
                newEndOffset = edit.startOffset + newFragment.length
            )
        ) return false
        val oldLineCount = sourceEditLineCount(oldFragment)
        val newLineCount = sourceEditLineCount(newFragment)
        return applySimpleSourceLineChange(edit.lineNumber, oldLineCount, newLineCount) ||
            applySourceBlockChange(
                before = before,
                after = after,
                startLine = edit.lineNumber,
                oldLineCount = oldLineCount,
                newLineCount = newLineCount,
                oldStartOffset = edit.startOffset,
                newStartOffset = edit.startOffset
            )
    }

    private fun sourceEditLineCount(text: String): Int {
        var breaks = 0
        var index = 0
        while (index < text.length) {
            when (text[index]) {
                '\r' -> {
                    breaks++
                    if (index + 1 < text.length && text[index + 1] == '\n') index++
                }
                '\n', '\u2028', '\u2029', '\u0085' -> breaks++
            }
            index++
        }
        return breaks + 1
    }

    private fun sourceEditToDocumentChange(
        edit: EditorSourceTextEdit,
        undo: Boolean = false
    ): SourceEditorView.DocumentChange {
        val deleted = if (undo) edit.insertedText else edit.deletedText
        val inserted = if (undo) edit.deletedText else edit.insertedText
        return SourceEditorView.DocumentChange(
            startLine = edit.lineNumber,
            oldLineCount = sourceEditLineCount(deleted),
            newLineCount = sourceEditLineCount(inserted),
            startOffset = edit.startOffset,
            oldEndOffset = edit.startOffset + deleted.length,
            newEndOffset = edit.startOffset + inserted.length
        )
    }

    private fun commitSingleEdit(edit: EditorEntryEdit): Boolean {
        finishWaveformEdits()
        if (sourceHistorySyncPending || sourceListHistorySyncPending) {
            showShortToast("正在同步，请稍候")
            return false
        }
        val selection = selectedSubtitleIds()
        val change = stateModel.commitSingleEdit(edit, selection) ?: return false
        // Source, history, dirty state and the document snapshot have already
        // committed. This consumer only refreshes existing view/cache paths.
        notifyEntriesChanged(
            listOf(change.position), markChanged = false, refreshDocument = false
        )
        invalidateOptionsMenu()
        return true
    }

    private fun commitListEdit(
        command: EditorCommand,
        selectedAfter: Set<Long>? = null,
        allowSourceMode: Boolean = false
    ): EditorListChange? {
        finishWaveformEdits()
        if (sourceHistorySyncPending || sourceListHistorySyncPending ||
            stateModel.isSourceViewTransitioning || sourceViewHasPendingEdits
        ) {
            showShortToast("正在同步，请稍候")
            return null
        }
        val selection = selectedSubtitleIds()
        val beforeSource = stateModel.sourceViewContent
        val change = stateModel.commitListEdit(command, selection, selectedAfter ?: selection, allowSourceMode)
            ?: return null
        if (stateModel.isSourceViewMode) {
            applySourceWaveformUpdatedSource(
                stateModel.sourceViewContent,
                EditorSourceTextEdit.between(beforeSource, stateModel.sourceViewContent)
            )
        }
        invalidateOptionsMenu()
        return change
    }

    /** The model already committed source, history, dirty state and its snapshot. */
    private fun renderCommittedListEdit(
        change: EditorListChange,
        includeNeighbors: Boolean = true
    ) {
        if (change.result.structureChanged) {
            val first = change.ranges.minOfOrNull { it.start } ?: 0
            pendingListIndexRefreshStart = minOf(pendingListIndexRefreshStart ?: first, first)
            submitSubtitleList(
                refreshAll = false, selectedStableIds = change.selectedIds,
                refreshDocument = false, syncWaveform = false,
                afterSubmit = {
                    listPresentationController.notifyPositions(change.updatedPositions, includeNeighbors, allowFullRefresh = false)
                    listPresentationController.notifyTimeConflicts(change.timeConflictPositions)
                }
            )
            change.ranges.forEach { range -> syncWaveformSubtitleRange(range.start, range.removedCount, range.inserted) }
            if (change.updatedPositions.isNotEmpty()) syncWaveformSubtitles(changedPositions = change.updatedPositions)
            if (change.ranges.isEmpty()) syncWaveformSubtitles(preserveSelection = true)
        } else {
            notifyEntriesChanged(
                change.result.changedPositions, includeNeighbors = includeNeighbors,
                markChanged = false, refreshDocument = false
            )
        }
    }

    private fun notifyEntriesChanged(
        positions: Iterable<Int>,
        includeNeighbors: Boolean = true,
        syncWaveform: Boolean = true,
        markChanged: Boolean = true,
        refreshDocument: Boolean = true
    ) {
        val positionList = positions.toList()
        val renderVersion = if (positionList.size > BULK_NOTIFY_THRESHOLD &&
            stateModel.subtitleEntries.size >= LARGE_LIST_LOADING_THRESHOLD
        ) {
            showListLoading()
            ++listRenderVersion
        } else null
        if (refreshDocument) stateModel.refreshDocument()
        listPresentationController.notifyPositions(positionList, includeNeighbors)
        if (syncWaveform) syncWaveformSubtitles(changedPositions = positionList)
        if (markChanged) {
            if (!stateModel.isSourceViewMode) stateModel.sourceViewNeedsListSync = true
            recordListStateChange()
            markAsChanged()
        }
        if (::playbackController.isInitialized) playbackController.invalidateHighlightCache()
        if (::searchController.isInitialized) searchController.onDocumentChanged(positionList)
        scheduleSubtitlePreview()
        renderVersion?.let(::hideListLoadingAfterRender)
    }

    private fun syncWaveformSubtitles(
        preserveSelection: Boolean = false,
        changedPositions: Iterable<Int>? = null
    ) {
        if (changedPositions != null) {
            val changes = changedPositions.distinct().mapNotNull { index ->
                stateModel.subtitleEntries.getOrNull(index)?.let { index to it }
            }.toMap()
            if (waveformController.updateSubtitleEntries(changes, stateModel.subtitleEntries.size)) return
        }
        if (preserveSelection) {
            waveformController.setSubtitlesPreserveSelection(stateModel.subtitleEntries.toList())
        } else {
            waveformController.setSubtitles(stateModel.subtitleEntries.toList())
        }
    }

    private fun syncWaveformSubtitleRange(
        startIndex: Int,
        removedCount: Int,
        inserted: List<SubtitleEntry>
    ) {
        if (!waveformController.replaceSubtitleRange(startIndex, removedCount, inserted)) {
            syncWaveformSubtitles()
        }
    }

    private fun showListLoading() {
        listLoadingActive = true
        binding.editorListLoadingOverlay.visibility = View.VISIBLE
    }

    private fun hideListLoadingAfterRender(version: Long) {
        if (!listLoadingActive || version != listRenderVersion) return
        val renderView = if (binding.rvSubtitles.visibility == View.VISIBLE) {
            binding.rvSubtitles
        } else {
            binding.editorListLoadingOverlay
        }
        renderView.doOnPreDraw {
            if (version == listRenderVersion) {
                binding.editorListLoadingOverlay.visibility = View.GONE
                listLoadingActive = false
            }
        }
        renderView.invalidate()
    }

    /** Let the loading overlay draw before a large synchronous model update starts. */
    private fun deferLargeListEdit(entryCount: Int, action: () -> Unit): Boolean {
        if (entryCount < LARGE_LIST_LOADING_THRESHOLD || runningDeferredListEdit || listLoadingActive) {
            return false
        }
        showListLoading()
        binding.editorListLoadingOverlay.doOnPreDraw {
            binding.editorListLoadingOverlay.post {
                if (isFinishing || isDestroyed) return@post
                val initialVersion = listRenderVersion
                runningDeferredListEdit = true
                try {
                    action()
                } catch (error: Exception) {
                    showShortToast("字幕更新失败：${error.message ?: "请稍后重试"}")
                } finally {
                    runningDeferredListEdit = false
                    if (initialVersion == listRenderVersion) {
                        hideListLoadingAfterRender(initialVersion)
                    }
                }
            }
        }
        return true
    }

    private fun submitSubtitleList(
        refreshAll: Boolean = false,
        selectedIndices: Set<Int>? = null,
        selectedStableIds: Set<Long>? = null,
        clearSelection: Boolean = false,
        updateFormat: Boolean = true,
        syncWaveform: Boolean = true,
        markChanged: Boolean = false,
        schedulePreview: Boolean = true,
        refreshDocument: Boolean = true,
        afterSubmit: (() -> Unit)? = null
    ) {
        val renderVersion = ++listRenderVersion
        if (maxOf(stateModel.subtitleEntries.size, subtitleAdapter.itemCount) >= LARGE_LIST_LOADING_THRESHOLD) {
            showListLoading()
        }
        if (refreshDocument) {
            renumberEntries(force = refreshAll)
            stateModel.refreshDocument()
        }
        val targetSelectedIds = listPresentationController.targetSelection(
            selectedIndices, selectedStableIds, clearSelection
        )
        if (markChanged) recordListStateChange(targetSelectedIds)
        subtitleAdapter.submitList(stateModel.subtitleEntries.toList()) {
            // ListAdapter replaces row objects asynchronously. Rebind selection by stable ID
            // after the new list is installed so selected rows survive source parsing and undo.
            listPresentationController.bindSelection(targetSelectedIds, clearSelection)
            if (refreshAll) {
                subtitleAdapter.refreshAllItems()
                pendingListIndexRefreshStart = null
            } else {
                pendingListIndexRefreshStart?.let { refreshStart ->
                    pendingListIndexRefreshStart = null
                    val start = refreshStart.coerceIn(0, subtitleAdapter.itemCount)
                    val count = subtitleAdapter.itemCount - start
                    if (count > 0) {
                        subtitleAdapter.notifyItemRangeChanged(start, count, SubtitleAdapter.PAYLOAD_INDEX)
                    }
                }
            }
            afterSubmit?.invoke()
            hideListLoadingAfterRender(renderVersion)
        }
        if (updateFormat) updateFormatInfo()
        if (syncWaveform) syncWaveformSubtitles()
        if (markChanged) markAsChanged()
        if (::playbackController.isInitialized) playbackController.invalidateHighlightCache()
        if (::searchController.isInitialized) searchController.onDocumentChanged()
        if (schedulePreview) scheduleSubtitlePreview()
    }
    
    private fun newFile() {
        runAfterUnsavedChangesConfirmed(
            message = "当前文件有未保存的更改，确定要新建吗？",
            action = ::doNewFile
        )
    }
    
    private fun doNewFile() {
        stateModel.startNewSubtitleDocument()
        clearSubtitleEntries()
        // 添加默认字幕行：3秒时长，文本"请输入文本"
        EditorDocumentOperations.addAt(stateModel.subtitleEntries, stateModel.subtitleEntries.size, SubtitleEntry(
            index = 1,
            startTime = 0L,
            endTime = 3000L,
            text = "请输入文本"
        ))
        // The initial row is already a document. Establish its raw-source baseline
        // before any history is recorded, including an edit undone before saving.
        val initialSource = SubtitleParser.toSRT(stateModel.subtitleEntries)
        stateModel.sourceViewContent = initialSource
        stateModel.originalFileContent = initialSource
        stateModel.sourceViewNeedsListSync = false
        stateModel.currentCharset = StandardCharsets.UTF_8
        stateModel.currentFormat = SubtitleParser.SubtitleFormat.SRT
        stateModel.isSourceViewMode = false
        binding.rvSubtitles.visibility = android.view.View.VISIBLE
        binding.sourceViewContainer.visibility = android.view.View.GONE
        submitSubtitleList(refreshAll = true, clearSelection = true, syncWaveform = true)
        setDocumentTitle(stateModel.documentTitle)
        stateModel.currentFormatInfo = "格式：SRT | 条目数：${stateModel.subtitleEntries.size}"
        supportActionBar?.subtitle = stateModel.currentFormatInfo
        stateModel.hasUnsavedChanges = false
        initializeEditHistoryBaseline(clearHistory = true)
        stateModel.documentLoaded = true
        com.subtitleedit.util.OverwritingToast.makeText(this, "已新建文件", Toast.LENGTH_SHORT).show()
    }
    
    private fun openFile() {
        runAfterUnsavedChangesConfirmed(
            message = "当前文件有未保存的更改，确定要打开新文件吗？",
            action = ::doOpenFile
        )
    }
    
    private fun doOpenFile() {
        openFileLauncher.launch(arrayOf("text/*", "*/*"))
    }
    
    private fun saveFile(continuation: SaveContinuation = SaveContinuation.NONE) {
        if (sourceListHistorySyncPending) {
            showShortToast("正在同步，请稍候")
            return
        }
        stateModel.saveCoordinator.begin(continuation)
        stateModel.documentUri?.let { uriString ->
            saveFileToUriAsync(Uri.parse(uriString))
            return
        }

        val targetFile = if (stateModel.mediaType.hasPlayableMedia) {
            stateModel.subtitleFile
        } else {
            stateModel.currentFile
        }
        
        if (stateModel.isNewFile || targetFile == null) {
            launchSaveFilePicker()
            return
        }

        val content = getCurrentEditableContent()
        if (content == null) {
            executeSaveContinuation(stateModel.saveCoordinator.complete(false))
            return
        }
        val charset = stateModel.currentCharset
        lifecycleScope.launch {
            val result = saveSessionController.saveFile(targetFile, content, charset)
            val saved = result.success
            if (!saved) showShortToast("保存失败：${result.error?.message}")
            if (saved) {
                stateModel.markDocumentSaved()
                showShortToast("保存成功")
            }
            executeSaveContinuation(stateModel.saveCoordinator.complete(saved))
        }
    }
    
    private fun saveFileAs() {
        if (sourceListHistorySyncPending) {
            showShortToast("正在同步，请稍候")
            return
        }
        stateModel.saveCoordinator.begin(SaveContinuation.NONE)
        launchSaveFilePicker()
    }

    private fun launchSaveFilePicker() {
        val formatExtension = getFormatExtension(stateModel.currentFormat)
        saveFileLauncher.launch("subtitle.$formatExtension")
    }
    
    private fun saveFileToUriAsync(uri: Uri) {
        val content = getCurrentEditableContent()
        if (content == null) {
            executeSaveContinuation(stateModel.saveCoordinator.complete(false))
            return
        }
        val charset = stateModel.currentCharset
        lifecycleScope.launch {
            val result = saveSessionController.saveUri(uri, content, charset)
            val saved = result.success
            if (!saved) showShortToast("保存失败：${result.error?.message}")
            if (saved) {
                stateModel.markDocumentSaved()
                val fileName = withContext(Dispatchers.IO) {
                    getFileNameFromUri(uri)
                }
                stateModel.saveUriSubtitleDocument(uri.toString(), fileName)
                takePersistableWritePermission(uri)
                setDocumentTitle(stateModel.documentTitle)
                showShortToast("保存成功")
            }
            executeSaveContinuation(stateModel.saveCoordinator.complete(saved))
        }
    }

    private fun takePersistableWritePermission(uri: Uri) {
        runCatching {
            com.subtitleedit.util.PickedUriAccess.retainPermission(this,
                uri,
                Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
            )
        }
    }

    private fun executeSaveContinuation(continuation: SaveContinuation) {
        when (continuation) {
            SaveContinuation.NONE -> Unit
            SaveContinuation.FINISH -> finish()
        }
    }
    
    private fun showEncodingDialog() {
        val encodings = FileUtils.SUPPORTED_ENCODINGS.filterNot { it.isAuto }
        val currentIndex = encodings.indexOfFirst { it.charset == stateModel.currentCharset }
        
        AlertDialog.Builder(this)
            .setTitle("选择编码")
            .setSingleChoiceItems(encodings.map { it.displayName }.toTypedArray(), currentIndex) { dialog, which ->
                val newCharset = encodings[which].charset
                if (newCharset != stateModel.currentCharset) {
                    dialog.dismiss()
                    AlertDialog.Builder(this)
                        .setTitle("切换编码")
                        .setMessage("请选择使用指定编码重新加载文件，或以该编码保存当前内容。")
                        .setPositiveButton("重载") { _, _ ->
                            stateModel.currentCharset = newCharset
                            reloadFile()
                        }
                        .setNegativeButton("保存") { _, _ ->
                            stateModel.currentCharset = newCharset
                            saveFile()
                        }
                        .setNeutralButton("取消", null)
                        .show()
                } else {
                    dialog.dismiss()
                }
            }
            .setNegativeButton("取消", null)
            .show()
    }
    
    /**
     * 保存草稿
     */
    private fun saveDraft() {
        val content = getCurrentEditableContent(requireNonEmptyList = true) ?: return
        saveDraftContent(content) { savedFileName ->
            com.subtitleedit.util.OverwritingToast.makeText(this, "草稿已保存：$savedFileName", Toast.LENGTH_LONG).show()
        }
    }

    private fun saveDraftContent(content: String, onSaved: (String) -> Unit) {
        val folderName = stateModel.currentFile?.name ?: "未命名"
        val subtitleFile = if (stateModel.mediaType.hasPlayableMedia) {
            stateModel.subtitleFile ?: stateModel.currentFile
        } else stateModel.currentFile
        val subtitleName = "${subtitleFile?.nameWithoutExtension ?: "未命名"}.${getFormatExtension(stateModel.currentFormat)}"
        lifecycleScope.launch {
            try {
                val savedFileName = withContext(Dispatchers.IO) {
                    DraftManager.saveDraft(this@EditorActivity, folderName, subtitleName, content)
                }
                onSaved(savedFileName)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                showShortToast("保存草稿失败：${error.message ?: "未知错误"}")
            }
        }
    }
    
    /**
     * 打开草稿箱
     */
    private fun openDrafts() {
        val intent = Intent(this, DraftsActivity::class.java)
        intent.putExtra(DraftsActivity.EXTRA_FROM_EDITOR, true)
        draftLauncher.launch(intent)
    }
    
    private fun showOffsetDialog(longClickPos: Int = -1) {
        if (!ensureListMode()) return
        showOffsetInputDialog("时间偏移") { totalOffset ->
            applyOffset(totalOffset, longClickPos)
        }
    }

    private fun showMergeSubtitlesDialog() {
        if (!ensureListMode()) return
        if (stateModel.subtitleEntries.size < 2) {
            showShortToast(getString(R.string.merge_subtitles_requires_entries))
            return
        }

        val layout = createDialogInputContainer()
        val (gapRow, gapInput) = createLabeledNumberInputRow(
            hint = getString(R.string.merge_subtitles_gap_hint),
            label = getString(R.string.merge_subtitles_gap_unit),
            defaultValue = "",
            allowSigned = false
        )
        layout.addView(gapRow)

        val dialog = AlertDialog.Builder(this)
            .setTitle(R.string.menu_merge_subtitles)
            .setView(layout)
            .setPositiveButton(R.string.confirm, null)
            .setNegativeButton(R.string.cancel, null)
            .create()
        dialog.setOnShowListener {
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                val maxGapMs = gapInput.text.toString().trim().toLongOrNull()
                if (maxGapMs == null || maxGapMs < 0L) {
                    gapInput.error = getString(R.string.merge_subtitles_invalid_gap)
                    return@setOnClickListener
                }
                mergeSubtitles(maxGapMs)
                dialog.dismiss()
            }
        }
        dialog.show()
        gapInput.requestFocus()
    }

    private fun mergeSubtitles(maxGapMs: Long) {
        val groups = buildMergeGroups(stateModel.subtitleEntries, maxGapMs)
        val mergeGroups = groups.filter { it.entries.size > 1 }
        if (mergeGroups.isEmpty()) {
            showShortToast(getString(R.string.merge_subtitles_no_match))
            return
        }

        val previewItems = mergeGroups.map { group ->
            TranslationPreviewItem(
                entryPosition = group.startPosition,
                originalText = group.entries.joinToString("\n") { it.text },
                translatedText = group.mergedEntry.text
            )
        }
        textPreviewDialog.show(
            title = "字幕合并预览",
            editTitle = "编辑合并文本",
            previewItems = previewItems,
            onApply = { appliedItems ->
                applyMergedPreview(groups, appliedItems)
            }
        )
    }

    private data class MergeGroup(
        val startPosition: Int,
        val entries: List<SubtitleEntry>,
        val mergedEntry: SubtitleEntry
    )

    /** 按实际合并规则保留每个连续分组，供预览和应用阶段共享。 */
    private fun buildMergeGroups(
        entries: List<SubtitleEntry>,
        maxGapMs: Long
    ): List<MergeGroup> {
        if (entries.isEmpty()) return emptyList()

        val groups = mutableListOf<MergeGroup>()
        var startPosition = 0
        var currentEntries = mutableListOf(entries.first())
        var previousEntry = entries.first()

        entries.drop(1).forEachIndexed { offset, entry ->
            val position = offset + 1
            val shouldMerge = entry.startTime <= previousEntry.endTime ||
                entry.startTime - previousEntry.endTime <= maxGapMs
            if (shouldMerge) {
                currentEntries += entry
            } else {
                groups += createMergeGroup(startPosition, currentEntries)
                startPosition = position
                currentEntries = mutableListOf(entry)
            }
            previousEntry = entry
        }
        groups += createMergeGroup(startPosition, currentEntries)
        return groups
    }

    private fun createMergeGroup(
        startPosition: Int,
        entries: List<SubtitleEntry>
    ): MergeGroup {
        val mergedEntry = entries.first().copyWithNewStableId()
        entries.drop(1).forEach { entry ->
            mergedEntry.startTime = minOf(mergedEntry.startTime, entry.startTime)
            mergedEntry.endTime = maxOf(mergedEntry.endTime, entry.endTime)
            mergedEntry.text = "${mergedEntry.text}；${entry.text}"
            mergedEntry.endTimeModified = mergedEntry.endTimeModified || entry.endTimeModified
        }
        return MergeGroup(startPosition, entries.toList(), mergedEntry)
    }

    private fun applyMergedPreview(
        groups: List<MergeGroup>,
        appliedItems: List<TranslationPreviewItem>
    ) {
        if (appliedItems.isNotEmpty() && deferLargeListEdit(stateModel.subtitleEntries.size) {
                applyMergedPreview(groups, appliedItems)
            }) return
        if (appliedItems.isEmpty()) {
            showShortToast("未应用任何字幕合并")
            return
        }

        val appliedByStart = appliedItems.associateBy { it.entryPosition }
        val mergedEntries = groups.flatMap { group ->
            val appliedItem = appliedByStart[group.startPosition]
            if (group.entries.size > 1 && appliedItem != null) {
                listOf(group.mergedEntry.copy(text = appliedItem.translatedText))
            } else {
                group.entries.map { it.copy() }
            }
        }
        val removedCount = stateModel.subtitleEntries.size - mergedEntries.size

        cutPasteController.clear()
        val mergedEntryIds = groups
            .filter { it.entries.size > 1 && it.startPosition in appliedByStart }
            .flatMap { group -> group.entries }
            .mapTo(mutableSetOf()) { it.stableId }
        val change = commitListEdit(
            EditorCommand.ReplaceEntries(mergedEntries), selectedSubtitleIds() - mergedEntryIds
        ) ?: return
        renderCommittedListEdit(change)
        showShortToast(getString(R.string.merge_subtitles_result, removedCount))
    }

    private fun showOffsetInputDialog(
        title: String,
        onConfirm: (offsetMs: Long) -> Unit
    ) {
        val layout = createDialogInputContainer()
        val (msRow, etMs) = createLabeledNumberInputRow("毫秒", "毫秒", "0", allowSigned = true)
        val (secRow, etSec) = createLabeledNumberInputRow("秒", "秒", "0", allowSigned = true)
        val (minRow, etMin) = createLabeledNumberInputRow("分", "分", "0", allowSigned = true)
        val (hourRow, etHour) = createLabeledNumberInputRow("小时", "小时", "0", allowSigned = true)

        layout.addView(msRow)
        layout.addView(secRow)
        layout.addView(minRow)
        layout.addView(hourRow)

        AlertDialog.Builder(this)
            .setTitle(title)
            .setMessage("输入偏移量，正数延迟，负数提前")
            .setView(layout)
            .setPositiveButton("确定") { _, _ ->
                val ms = etMs.text.toString().toLongOrNull() ?: 0L
                val sec = etSec.text.toString().toLongOrNull() ?: 0L
                val min = etMin.text.toString().toLongOrNull() ?: 0L
                val hour = etHour.text.toString().toLongOrNull() ?: 0L
                onConfirm(ms + sec * 1000 + min * 60000 + hour * 3600000)
            }
            .setNegativeButton("取消", null)
            .show()
    }

    private fun createDialogInputContainer(): LinearLayout {
        return LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(50, 40, 50, 10)
        }
    }

    private fun createLabeledNumberInputRow(
        hint: String,
        label: String,
        defaultValue: String,
        allowSigned: Boolean,
        labelPaddingStart: Int = 20
    ): Pair<LinearLayout, EditText> {
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
        }
        val input = EditText(this).apply {
            this.hint = hint
            inputType = if (allowSigned) {
                EditorInfo.TYPE_CLASS_NUMBER or EditorInfo.TYPE_NUMBER_FLAG_SIGNED
            } else {
                EditorInfo.TYPE_CLASS_NUMBER
            }
            setText(defaultValue)
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        }
        val text = TextView(this).apply {
            this.text = label
            setPadding(labelPaddingStart, 0, 0, 0)
        }
        row.addView(input)
        row.addView(text)
        return row to input
    }
    
    private fun applyOffset(offsetMs: Long, longClickPos: Int = -1) {
        if (deferLargeListEdit(stateModel.subtitleEntries.size) { applyOffset(offsetMs, longClickPos) }) return
        if (!ensureListMode()) return

        when {
            // 有长按位置，对长按的那一行应用偏移（无论是否有选中状态）
            longClickPos >= 0 && longClickPos < stateModel.subtitleEntries.size -> {
                val change = commitListEdit(EditorCommand.ApplyOffset(setOf(longClickPos), offsetMs)) ?: return
                renderCommittedListEdit(change)
            }
            // 没有长按位置但有选中的字幕，对选中的字幕应用偏移
            subtitleAdapter.getSelectedCount() > 0 -> {
                val selectedEntries = subtitleAdapter.getSelectedEntries()
                val change = commitListEdit(EditorCommand.ApplyOffset(selectedEntries.map { it.second }.toSet(), offsetMs))
                    ?: return
                renderCommittedListEdit(change)
            }
            // 都没有，对所有字幕应用偏移
            else -> {
                val change = commitListEdit(EditorCommand.ApplyOffset(stateModel.subtitleEntries.indices.toSet(), offsetMs))
                    ?: return
                renderCommittedListEdit(change)
            }
        }
        showShortToast("已应用 ${offsetMs}ms 偏移")
    }
    
    private fun deleteSelectedSubtitles() {
        if (!ensureListMode()) return
        
        val selectedEntries = requireSelectedEntries("请先选择要删除的字幕") ?: return
        
        showDeleteConfirm("确定要删除选中的字幕吗？") {
                if (deferLargeListEdit(stateModel.subtitleEntries.size) {
                        deleteSelectedSubtitlesConfirmed(selectedEntries)
                    }) return@showDeleteConfirm
                deleteSelectedSubtitlesConfirmed(selectedEntries)
        }
    }

    private fun deleteSelectedSubtitlesConfirmed(selectedEntries: List<Pair<SubtitleEntry, Int>>) {
        val deletedIndices = selectedEntries.map { it.second }.toSet()
        val change = commitListEdit(EditorCommand.Delete(deletedIndices)) ?: return
        syncAfterDelete(deletedIndices, change)
        com.subtitleedit.util.OverwritingToast.makeText(this, "已删除 ${selectedEntries.size} 条字幕", Toast.LENGTH_SHORT).show()
    }

    /**
     * 删除字幕后同步状态（保持未删除项的选中状态）
     * @param deletedIndices 被删除的索引集合（删除前的索引）
     */
    private fun syncAfterDelete(
        deletedIndices: Set<Int>,
        change: EditorListChange
    ) {
        submitSubtitleList(
            refreshAll = false,
            selectedStableIds = change.selectedIds,
            syncWaveform = false,
            refreshDocument = false,
            afterSubmit = {
                val firstDeleted = deletedIndices.minOrNull()
                    ?.coerceAtMost(stateModel.subtitleEntries.size)
                    ?: stateModel.subtitleEntries.size
                val remainingCount = stateModel.subtitleEntries.size - firstDeleted
                if (remainingCount > 0) {
                    subtitleAdapter.notifyItemRangeChanged(firstDeleted, remainingCount, SubtitleAdapter.PAYLOAD_INDEX)
                }
                listPresentationController.notifyTimeConflicts(change.timeConflictPositions)
            }
        )
        if (!waveformController.removeSubtitleIndices(deletedIndices)) {
            syncWaveformSubtitles(preserveSelection = true)
        }
    }

    /**
     * 取消所有选择的字幕
     */
    private fun cancelSelection() {
        if (deferLargeListEdit(stateModel.subtitleEntries.size, ::cancelSelection)) return
        if (!ensureListMode()) return
        
        subtitleAdapter.clearSelection()
        recordListStateChange()
        updateSelectedCountDisplay()
    }

    private fun selectAllSubtitles() {
        if (deferLargeListEdit(stateModel.subtitleEntries.size, ::selectAllSubtitles)) return
        if (!ensureListMode() || stateModel.subtitleEntries.isEmpty()) return

        if (subtitleAdapter.getSelectedCount() == stateModel.subtitleEntries.size) {
            subtitleAdapter.setAllSelection(false)
        } else {
            subtitleAdapter.setAllSelection(true)
        }
        recordListStateChange()
        updateSelectedCountDisplay()
    }

    private fun selectRangeBetweenSelectedSubtitles() {
        if (deferLargeListEdit(stateModel.subtitleEntries.size, ::selectRangeBetweenSelectedSubtitles)) return
        if (!ensureListMode()) return

        val selectedPositions = subtitleAdapter.getSelectedPositions().sorted()
        if (selectedPositions.size < 2) {
            showShortToast("请先选择至少两行字幕")
            return
        }

        val range = SelectionRangePolicy.contiguousRange(selectedPositions) ?: return
        val rangeSet = range.toSet()
        if (rangeSet.all { it in selectedPositions }) return

        subtitleAdapter.setSelectionByIndices(rangeSet)
        recordListStateChange()
        updateSelectedCountDisplay()
    }
    
    /**
     * 显示 AI 翻译对话框
     */
    private fun showAiTranslate() {
        if (!ensureListMode()) return
        val selectedEntries = requireSelectedEntries("请先选择要翻译的字幕") ?: return
        translationController.start(selectedEntries)
    }

    /** 对当前选中的字幕行按各自时间范围执行离线语音转录。 */
    private fun showQuickTranscribe() {
        if (!ensureListMode()) return
        val audioFile = stateModel.currentFile?.takeIf { stateModel.mediaType.hasPlayableMedia } ?: run {
            showShortToast("仅在打开音频或视频文件时可快速转录")
            return
        }
        val selectedEntries = requireSelectedEntries("请先选择要转录的字幕") ?: return
        val audioCacheKey = waveformController.getAudioCacheKey(audioFile) ?: run {
            showShortToast("媒体缓存索引尚未准备完成")
            return
        }
        transcribeController.start(
            selectedEntries = selectedEntries,
            timelineEntries = stateModel.subtitleEntries.toList(),
            audioFile = audioFile,
            audioCacheKey = audioCacheKey,
            audioStreamIndex = stateModel.selectedAudioStreamIndex
        )
    }

    /** 把预览对话框中勾选应用的文本写回字幕列表。 */
    private fun applyPreviewTexts(appliedItems: List<TranslationPreviewItem>, actionName: String) {
        if (deferLargeListEdit(stateModel.subtitleEntries.size) {
                applyPreviewTexts(appliedItems, actionName)
            }) return
        if (appliedItems.isNotEmpty()) {
            val change = commitListEdit(EditorCommand.UpdateTexts(
                appliedItems.map { it.entryPosition to it.translatedText }, removeBlankEntries = false
            )) ?: return
            renderCommittedListEdit(change, includeNeighbors = false)
        }
        showShortToast("已应用 ${appliedItems.size} 条$actionName")
    }

    private fun saveTranslationDraft(previewItems: List<TranslationPreviewItem>) {
        val draftEntries = stateModel.subtitleEntries.map { it.copy() }.toMutableList()
        previewItems.filter { it.apply }.forEach { item ->
            draftEntries.getOrNull(item.entryPosition)?.text = item.translatedText
        }
        val draftContent = serializeEntriesForFormat(stateModel.currentFormat, draftEntries)
        saveDraftContent(draftContent) { savedFileName ->
            showShortToast("翻译草稿已保存：$savedFileName")
        }
    }
    
    private fun renumberEntries(force: Boolean = false) {
        val currentCount = stateModel.subtitleEntries.size
        if (!force && currentCount == stateModel.lastIndexedEntryCount) return
        EditorDocumentOperations.renumber(stateModel.subtitleEntries)
        stateModel.lastIndexedEntryCount = currentCount
    }

    /** Full-parse fallback; source block edits bypass this document-wide matching path. */
    private fun applySourceViewEntries(
        updatedEntries: List<SubtitleEntry>,
        preserveProvidedStableIds: Boolean = false
    ) {
        if (stateModel.subtitleEntries.size != updatedEntries.size) {
            val previousEntries = stateModel.subtitleEntries
            val previousIds = previousEntries.mapTo(mutableSetOf()) { it.stableId }
            val associatedEntries = if (
                preserveProvidedStableIds || updatedEntries.any { it.stableId in previousIds }
            ) {
                updatedEntries
            } else {
                SubtitleEntryOps.retainStableIds(previousEntries, updatedEntries)
            }
            val prefix = SubtitleStableRange.commonPrefix(previousEntries, associatedEntries)
            val suffix = SubtitleStableRange.commonSuffix(previousEntries, associatedEntries, prefix)
            val removedCount = previousEntries.size - prefix - suffix
            val changedOutsideRange = mutableListOf<Int>()
            for (position in 0 until prefix) {
                val current = previousEntries[position]
                val updated = associatedEntries[position]
                if (sourceEntryFieldsDiffer(current, updated) || current.index != position + 1) {
                    EditorDocumentOperations.updateFields(current, updated)
                    current.index = position + 1
                    changedOutsideRange += position
                }
            }
            // A fallback full parse may change fields outside the structural span too. Keep
            // those surviving objects, but do not duplicate them merely to install the span.
            for (offset in 0 until suffix) {
                val oldPosition = previousEntries.size - suffix + offset
                val newPosition = associatedEntries.size - suffix + offset
                val current = previousEntries[oldPosition]
                val updated = associatedEntries[newPosition]
                if (sourceEntryFieldsDiffer(current, updated)) {
                    EditorDocumentOperations.updateFields(current, updated)
                    current.index = newPosition + 1
                    changedOutsideRange += newPosition
                }
            }
            applySourceEntryRange(
                prefix, removedCount, associatedEntries.subList(prefix, associatedEntries.size - suffix)
            )
            if (changedOutsideRange.isNotEmpty()) refreshSourceEntryPositions(changedOutsideRange)
            return
        }

        val changedPositions = updatedEntries.indices.filter { position ->
            val current = stateModel.subtitleEntries[position]
            val updated = updatedEntries[position]
            current.index != position + 1 || sourceEntryFieldsDiffer(current, updated)
        }
        changedPositions.forEach { position ->
            val target = stateModel.subtitleEntries[position]
            val source = updatedEntries[position]
            EditorDocumentOperations.updateFields(target, source)
            target.index = position + 1
        }
        stateModel.lastIndexedEntryCount = stateModel.subtitleEntries.size
        if (changedPositions.isNotEmpty()) refreshSourceEntryPositions(changedPositions)
    }

    /**
     * Distinguish an empty-but-valid source document from a temporarily malformed cue.  Once
     * the last timing marker has actually been removed, the old waveform blocks must be
     * cleared; while a marker is still present we keep them until parsing succeeds.
     */
    private fun sourceContainsSubtitleMarker(content: String): Boolean {
        return SubtitleFormatPolicy.containsSubtitleMarker(content, stateModel.currentFormat)
    }

    private fun clearSubtitleEntries() {
        EditorDocumentOperations.clear(stateModel.subtitleEntries)
        renumberEntries(force = true)
    }
    
    private fun updateFormatInfo() {
        val formatName = SubtitleFormatPolicy.displayName(stateModel.currentFormat)
        val countInfo = if (stateModel.isSourceViewMode) {
            val lines = if (::binding.isInitialized) {
                binding.etSourceView.getDocumentLineCount()
            } else if (stateModel.sourceViewContent.isEmpty()) {
                0
            } else {
                stateModel.sourceViewContent.count { it == '\n' } + 1
            }
            "行数：$lines"
        } else {
            "条目数：${stateModel.subtitleEntries.size}"
        }
        stateModel.currentFormatInfo = "格式：$formatName | $countInfo"
        supportActionBar?.subtitle = stateModel.currentFormatInfo
    }

    private fun getFormatExtension(format: SubtitleParser.SubtitleFormat): String =
        SubtitleFormatPolicy.extension(format)

    private fun serializeEntriesForFormat(format: SubtitleParser.SubtitleFormat): String {
        return serializeEntriesForFormat(format, stateModel.subtitleEntries)
    }

    private fun serializeEntriesForFormat(
        format: SubtitleParser.SubtitleFormat,
        entries: List<SubtitleEntry>
    ): String {
        if (format == SubtitleParser.SubtitleFormat.ASS ||
            format == SubtitleParser.SubtitleFormat.SSA
        ) return stateModel.sourceViewContent

        return SubtitleSerialization.serialize(
            stateModel.subtitleDocument.copy(
                header = stateModel.documentHeader,
                footer = stateModel.documentFooter
            ),
            format,
            entries,
            stateModel.sourceViewContent
        )
    }

    private fun getCurrentEditableContent(requireNonEmptyList: Boolean = false): String? {
        finishWaveformEdits()
        val sourceContent = if (stateModel.isSourceViewMode) snapshotSourceViewContentIfNeeded() else null
        val content = stateModel.buildSaveContent(sourceContent, requireNonEmptyList)
        if (content == null) {
            showShortToast("没有内容可保存")
            return null
        }
        return content
    }

    private fun ensureListMode(): Boolean {
        if (!stateModel.isSourceViewMode) return true
        showShortToast("源视图模式下不支持此操作")
        return false
    }

    private fun ensureMediaMode(): Boolean {
        if (stateModel.mediaType.hasPlayableMedia) return true
        showShortToast("此功能仅在打开音频或视频文件时可用")
        return false
    }

    private fun ensureClipboardNotEmpty(): Boolean {
        if (stateModel.clipboardTexts.isNotEmpty()) return true
        showShortToast("剪贴板为空，请先复制")
        return false
    }

    private fun requireSelectedEntries(emptyMessage: String): List<Pair<SubtitleEntry, Int>>? {
        val selectedEntries = subtitleAdapter.getSelectedEntries()
        if (selectedEntries.isEmpty()) {
            showShortToast(emptyMessage)
            return null
        }
        return selectedEntries
    }

    private fun showConfirmDialog(
        title: String,
        message: String,
        positiveText: String = "确定",
        negativeText: String = "取消",
        onConfirm: () -> Unit
    ) {
        confirmationDialogController.show(title, message, positiveText, negativeText, onConfirm)
    }

    private fun showUnsavedChangesConfirm(message: String, onConfirm: () -> Unit) {
        showConfirmDialog(
            title = "提示",
            message = message,
            onConfirm = onConfirm
        )
    }

    private fun runAfterUnsavedChangesConfirmed(
        message: String,
        action: () -> Unit
    ) {
        finishWaveformEdits()
        confirmationDialogController.runAfterUnsavedChangesConfirmed(message, action)
    }

    private fun showReplaceAllConfirm(count: Int, onConfirm: () -> Unit) {
        confirmationDialogController.showReplaceAll(count, onConfirm)
    }

    private fun showDeleteConfirm(message: String, onConfirm: () -> Unit) {
        confirmationDialogController.showDelete(message, onConfirm)
    }

    private fun getCurrentSubtitleFile(): File? {
        return if (stateModel.mediaType.hasPlayableMedia) stateModel.subtitleFile else stateModel.currentFile
    }

    private fun finishWithToast(message: String) {
        showShortToast(message)
        finish()
    }

    private fun showShortToast(message: String) {
        com.subtitleedit.util.OverwritingToast.makeText(this, message, Toast.LENGTH_SHORT).show()
    }
    
    override fun onStop() {
        editorCoordinator.onStop()
        super.onStop()
    }

    override fun onStart() {
        super.onStart()
        editorCoordinator.onStart()
    }

    override fun onDestroy() {
        textTranslationPreview.close()
        pendingFontParentDialog = null
        pendingStyleFontName = ""
        pendingStyleFontSelection = null
        sourceViewTransitionJob?.cancel()
        mediaOpenGeneration++
        mediaOpenJob?.cancel()
        mediaLoadJob?.cancel()
        editorCoordinator.onDestroy()
        super.onDestroy()
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        editorCoordinator.onWindowFocusChanged(hasFocus)
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        editorCoordinator.onConfigurationChanged()
    }

    // ==================== 媒体播放器相关方法 ====================
    
    private fun setupMediaActions() {
        binding.btnQuickTranscribe.setOnClickListener {
            showQuickTranscribe()
        }
        binding.btnQuickTranscribe.setOnLongClickListener {
            AsrSettingsNavigation.open(this)
            true
        }

        binding.btnQuickTts.setOnClickListener {
            showQuickTts()
        }
        binding.btnQuickTts.setOnLongClickListener {
            startActivity(Intent(this, TtsSettingsActivity::class.java))
            true
        }

        binding.btnQuickSplit.setOnClickListener {
            splitSubtitleAtPlaybackHead()
        }
    }

    private fun splitSubtitleAtPlaybackHead() {
        if (deferLargeListEdit(stateModel.subtitleEntries.size) { splitSubtitleAtPlaybackHead() }) return
        if (!ensureListMode()) return
        val playhead = playbackController.currentPositionMs
        val position = stateModel.subtitleEntries.indexOfFirst { entry ->
            playhead > entry.startTime && playhead < entry.endTime
        }
        if (position < 0) {
            showShortToast("播放头不在字幕范围内")
            return
        }
        val entry = stateModel.subtitleEntries[position]
        val duration = entry.endTime - entry.startTime
        if (duration <= 1L) return
        val split = SubtitleTextSplitOps.split(
            this,
            entry.text,
            (playhead - entry.startTime).toFloat() / duration.toFloat()
        )
        val splitEntryId = entry.stableId
        val change = commitListEdit(
            EditorCommand.Split(position, playhead, split.left, split.right),
            selectedSubtitleIds() - splitEntryId
        ) ?: return
        renderCommittedListEdit(change)
        showShortToast("已拆分字幕")
    }

    /** 使用设置中选定的系统 TTS 引擎，按字幕顺序朗读当前勾选项。 */
    private fun showQuickTts() {
        if (!ensureListMode()) return
        val selectedEntries = requireSelectedEntries("请先选择要朗读的字幕") ?: return
        val texts = selectedEntries.map { it.first.text.trim() }.filter { it.isNotEmpty() }
        if (texts.isEmpty()) {
            showShortToast("选中的字幕没有可朗读文本")
            return
        }
        ttsController.speak(texts)
    }

    private fun loadMediaFile(
        subtitleFilePath: String?,
        restoreDocument: Boolean = false,
        inspectMp3: Boolean? = null
    ) {
        // Media preparation changes the player generation. Drop any preview that belongs to the
        // previous media before a new prepare() can accept its subtitle track.
        if (::subtitlePreviewController.isInitialized) subtitlePreviewController.cancelPending()
        // Opening another file while a previous conversion/probe is still running must not let
        // the old result replace the new media or consume the only visible warning dialog.
        mediaLoadJob?.cancel()
        mediaLoadJob = null

        if (stateModel.filePath.isEmpty() || stateModel.currentFile == null) {
            showShortToast("媒体文件路径无效")
            finish()
            return
        }

        val originalFile = stateModel.currentFile ?: return
        if (!originalFile.exists()) {
            showShortToast("媒体文件不存在")
            finish()
            return
        }

        setDocumentTitle(originalFile.name)

        if (stateModel.mediaType == EditorMediaType.VIDEO) {
            doLoadMediaFile(
                playbackFile = originalFile,
                analysisFile = originalFile,
                subtitleFilePath = subtitleFilePath,
                restoreDocument = restoreDocument
            )
            return
        }

        val isMp3Open = inspectMp3 ?: originalFile.extension.equals("mp3", ignoreCase = true)
        val checkingDialog = android.app.AlertDialog.Builder(this)
            .setMessage(
                when {
                    isMp3Open -> "正在检测 MP3 文件规范..."
                    else -> "正在准备音频文件..."
                }
            )
            .setCancelable(false)
            .create()
        checkingDialog.show()

        mediaLoadJob = lifecycleScope.launch {
            try {
                val mp3Issues = if (isMp3Open) {
                    mediaRepository.inspectMp3(originalFile)
                } else {
                    null
                }
                val preparedAudio = try {
                    mediaRepository.prepareAudio(
                        originalFile,
                        forceMp3Preparation = isMp3Open
                    )
                } catch (error: CancellationException) {
                    throw error
                } catch (error: Exception) {
                    prepareMediaDocument(subtitleFilePath, restoreDocument)
                    stateModel.documentLoaded = true
                    showShortToast(error.message ?: "加载音频失败")
                    return@launch
                }

                // A newer open request may have superseded this one while preparation was in IO.
                if (!isActive) return@launch

                doLoadMediaFile(
                    playbackFile = preparedAudio.playbackFile,
                    analysisFile = originalFile,
                    subtitleFilePath = subtitleFilePath,
                    restoreDocument = restoreDocument
                )
                val issues = mp3Issues ?: Mp3FileIssues()
                Log.d(
                    TAG,
                    "MP3 规范提示：hasIssues=${issues.hasIssues}, " +
                        "finishing=$isFinishing, destroyed=$isDestroyed"
                )
                if (issues.hasIssues && !isFinishing && !isDestroyed) {
                    val details = buildList {
                        issues.nonZeroStartTimeSeconds?.let { startTime ->
                            add(getString(R.string.mp3_file_issue_start_time, startTime))
                        }
                        if (issues.dataRateBelowNominalBitrate) {
                            add(getString(R.string.mp3_file_issue_low_data_rate))
                        }
                        if (issues.dataRateAboveNominalBitrate) {
                            add(getString(R.string.mp3_file_issue_high_data_rate))
                        }
                        if (issues.inspectionIncomplete) {
                            add(getString(R.string.mp3_file_issue_inspection_incomplete))
                        }
                    }.joinToString("\n") { "• $it" }
                    AlertDialog.Builder(this@EditorActivity)
                        .setTitle(R.string.mp3_file_warning_title)
                        .setMessage(getString(R.string.mp3_file_warning_message, details))
                        .setPositiveButton(android.R.string.ok, null)
                        .show()
                }
            } finally {
                // Cancellation can happen while the system file picker is open. The dialog must
                // not remain attached to the old request and block the next file selection.
                checkingDialog.dismiss()
            }
        }
    }

    private fun doLoadMediaFile(
        playbackFile: File,
        analysisFile: File,
        subtitleFilePath: String?,
        restoreDocument: Boolean
    ) {
        waveformMediaFile = analysisFile
        prepareMediaDocument(subtitleFilePath, restoreDocument)
        stateModel.documentLoaded = true
        playbackController.prepare(playbackFile)
    }

    private fun prepareMediaDocument(
        subtitleFilePath: String?,
        restoreDocument: Boolean
    ) {
        if (restoreDocument) {
            syncWaveformSubtitles()
            return
        }
        when (val preparation = mediaDocumentController.subtitlePreparation(stateModel.subtitleFilePath, false)) {
            is EditorMediaDocumentController.Preparation.Companion -> loadSubtitleFile(preparation.file)
            EditorMediaDocumentController.Preparation.Empty -> {
                prepareEmptyMediaDocument()
                if (!stateModel.subtitleFilePath.isNullOrBlank()) showShortToast("未找到同名字幕文件")
            }
        }
    }

    private fun prepareEmptyMediaDocument() {
        clearSubtitleEntries()
        stateModel.currentFormat = SubtitleParser.SubtitleFormat.SRT
        stateModel.isSourceViewMode = false
        stateModel.sourceViewContent = ""
        stateModel.originalFileContent = ""
        stateModel.sourceViewNeedsListSync = false
        binding.sourceViewContainer.visibility = View.GONE
        binding.rvSubtitles.visibility = View.VISIBLE
        submitSubtitleList(refreshAll = true, syncWaveform = false)
        initializeEditHistoryBaseline(clearHistory = true)
    }

    /**
     * 加载字幕文件
     */
    private fun loadSubtitleFile(subtitleFile: File) {
        val settingsManager = SettingsManager.getInstance(this)
        stateModel.currentCharset = settingsManager.getConfiguredEncoding()
            ?: FileUtils.detectEncoding(subtitleFile)
        val charset = stateModel.currentCharset

        lifecycleScope.launch {
            val content = runCatching {
                withContext(Dispatchers.IO) {
                    stateModel.subtitleRepository.readFile(subtitleFile, charset)
                }
            }.getOrElse {
                com.subtitleedit.util.OverwritingToast.makeText(
                    this@EditorActivity,
                    "读取字幕文件失败：${it.message}",
                    Toast.LENGTH_SHORT
                ).show()
                return@launch
            }
            parseContent(content, subtitleFile.name)
            stateModel.hasUnsavedChanges = false
            stateModel.isNewFile = false
        }
    }
    
    // ==================== 字幕时间控制按钮方法 ====================
    
    /**
     * 跳转到字幕的开始时间
     */
    private fun jumpToSubtitleTime(entry: SubtitleEntry) {
        if (!ensureMediaMode()) return
        
        playbackController.seekTo(entry.startTime)
        showShortToast("已跳转到 ${TimeUtils.formatForDisplay(entry.startTime)}")
    }
    
    
    
    /**
     * 将字幕的开始时间设置为当前音频进度
     */
    private fun setSubtitleTimeToCurrentPosition(entry: SubtitleEntry) {
        if (!ensureMediaMode()) return
        
        val newStartTime = playbackController.currentPositionMs
        if (!commitSingleEdit(EditorEntryEdit.Time(entry.stableId, startTime = newStartTime))) return
        
        if (newStartTime >= entry.endTime) {
            com.subtitleedit.util.OverwritingToast.makeText(this, "开始时间已设置，但大于结束时间，请调整结束时间", Toast.LENGTH_LONG).show()
        } else {
            showShortToast("已将开始时间设置为 ${TimeUtils.formatForDisplay(newStartTime)}")
        }
    }
    
}
