package com.subtitleedit

import android.content.Intent
import android.content.res.Configuration
import android.os.Bundle
import android.util.Log
import android.view.View
import android.widget.Toast
import androidx.activity.OnBackPressedCallback
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.appcompat.app.AppCompatActivity
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Density
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.SimpleItemAnimator
import com.subtitleedit.adapter.SubtitleAdapter
import com.subtitleedit.audio.Mp3FileIssues
import com.subtitleedit.editor.EditorAlignmentPickerDialog
import com.subtitleedit.editor.EditorColorPickerDialog
import com.subtitleedit.editor.EditorConfirmationDialogController
import com.subtitleedit.editor.EditorCoordinatePickerController
import com.subtitleedit.editor.EditorCoordinator
import com.subtitleedit.editor.EditorDocumentController
import com.subtitleedit.editor.EditorDocumentViews
import com.subtitleedit.editor.EditorEditCoordinator
import com.subtitleedit.editor.EditorFontPickerDialog
import com.subtitleedit.editor.EditorFormattingController
import com.subtitleedit.editor.EditorHistoryCoordinator
import com.subtitleedit.editor.EditorLifecycleCoordinator
import com.subtitleedit.editor.EditorListRenderer
import com.subtitleedit.editor.EditorMediaDocumentController
import com.subtitleedit.editor.EditorMediaType
import com.subtitleedit.editor.EditorMediaViews
import com.subtitleedit.editor.EditorMenuController
import com.subtitleedit.editor.EditorNavigationCoordinator
import com.subtitleedit.editor.EditorPlaybackController
import com.subtitleedit.editor.EditorRowActions
import com.subtitleedit.editor.EditorSearchController
import com.subtitleedit.editor.EditorSourceSession
import com.subtitleedit.editor.EditorSourceWaveformSyncController
import com.subtitleedit.editor.EditorStateCoordinator
import com.subtitleedit.editor.EditorSubtitleDialogController
import com.subtitleedit.editor.EditorSubtitlePreviewController
import com.subtitleedit.editor.EditorTextPreviewDialog
import com.subtitleedit.editor.EditorTextTranslationPreview
import com.subtitleedit.editor.EditorTranscribeController
import com.subtitleedit.editor.EditorTranslationController
import com.subtitleedit.editor.EditorTtsController
import com.subtitleedit.editor.EditorVideoFullscreenController
import com.subtitleedit.editor.EditorWaveformController
import com.subtitleedit.editor.EditorWebVttController
import com.subtitleedit.editor.ui.EditorMediaActions
import com.subtitleedit.editor.ui.EditorScreen
import com.subtitleedit.editor.ui.editorActionMenu
import com.subtitleedit.editor.ui.dismissDocumentDialogs
import com.subtitleedit.editor.ui.editorMediaNotice
import com.subtitleedit.editor.ui.editorProgress
import com.subtitleedit.filepicker.AppFilePickerContracts
import com.subtitleedit.model.SubtitleEntry
import com.subtitleedit.repository.MediaRepository
import com.subtitleedit.repository.PreparedAudioFile
import com.subtitleedit.ui.theme.SubtitleEditComposeTheme
import com.subtitleedit.translation.QuickTranslationDeployment
import com.subtitleedit.util.SettingsManager
import com.subtitleedit.util.settings.EditorAppearanceSettings
import com.subtitleedit.util.settings.WaveformCollision
import com.subtitleedit.util.SubtitleCoordinate
import com.subtitleedit.util.SubtitleFontManager
import com.subtitleedit.util.SubtitleFormatPolicy
import com.subtitleedit.util.SubtitleParser
import com.subtitleedit.util.TimeUtils
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.nio.charset.StandardCharsets

/**
 * 字幕编辑界面
 * 支持点击编辑、长按菜单、多选、复制粘贴功能
 * 支持草稿箱功能
 * 支持源视图模式（用于 TXT 文件）
 */
class EditorActivity : AppCompatActivity() {

    private lateinit var documentViews: EditorDocumentViews
    private lateinit var mediaViews: EditorMediaViews
    private var appearance by mutableStateOf(EditorAppearanceSettings())
    private val editorMenu = EditorMenuController(::handleEditorMenuAction)
    private lateinit var subtitleAdapter: SubtitleAdapter
    private val stateModel: EditorViewModel by viewModels {
        EditorViewModelFactory(
            (application as SubtitleEditApplication).dependencies.subtitleRepository
        )
    }

    /** Only the latest media selection may update playback and MP3 inspection state. */
    private var mediaLoadJob: Job? = null

    internal lateinit var edits: EditorEditCoordinator
        private set
    internal lateinit var rows: EditorRowActions
        private set

    private lateinit var sourceWaveformSyncController: EditorSourceWaveformSyncController
    private lateinit var subtitleDialogController: EditorSubtitleDialogController
    private lateinit var confirmationDialogController: EditorConfirmationDialogController
    private lateinit var historyCoordinator: EditorHistoryCoordinator
    internal lateinit var documents: EditorDocumentController
        private set
    private val mediaDocumentController = EditorMediaDocumentController()
    internal lateinit var renderer: EditorListRenderer
        private set
    internal lateinit var source: EditorSourceSession
        private set

    private lateinit var translationController: EditorTranslationController
    private lateinit var transcribeController: EditorTranscribeController
    private lateinit var textPreviewDialog: EditorTextPreviewDialog
    private lateinit var textTranslationPreview: EditorTextTranslationPreview
    private lateinit var ttsController: EditorTtsController
    private lateinit var searchController: EditorSearchController
    private lateinit var editorCoordinator: EditorCoordinator
    private lateinit var mediaRepository: MediaRepository
    private lateinit var playbackController: EditorPlaybackController
    private lateinit var videoFullscreenController: EditorVideoFullscreenController
    private lateinit var waveformController: EditorWaveformController
    private lateinit var subtitlePreviewController: EditorSubtitlePreviewController
    private var longClickPosition: Int = -1
    private var waveformMediaFile: File? = null
    private var waveformPlaybackWav: File? = null
    private var pendingFontPositions: Set<Int>? = null
    private var pendingFontParentDialog: ComposeDialogHandle? = null
    private var pendingStyleFontSelection: ((String) -> Unit)? = null

    private val webVtt by lazy {
        EditorWebVttController(
            this, stateModel, edits::ensureListMode, { getCurrentEditableContent(requireNonEmptyList = true) },
            ::vttTargetPositions, edits::applyVttDocumentChanges, ::showStyleFontPicker, ::showShortToast
        )
    }
    private lateinit var coordinatePicker: EditorCoordinatePickerController

    private val fontFileLauncher = registerForActivityResult(
        AppFilePickerContracts.OpenDocument()
    ) { uri ->
        val positions = pendingFontPositions
        val parentDialog = pendingFontParentDialog
        pendingFontPositions = null
        pendingFontParentDialog = null
        if (uri != null && positions != null) {
            val imported = SubtitleFontManager.importFile(this, uri)
            if (imported != null) {
                showSubtitleFontPicker(positions, imported.name, parentDialog)
                scheduleSubtitlePreview()
            } else {
                showShortToast("请选择有效的字体文件（TTF、OTF 或 TTC）")
            }
        }
    }

    private val styleFontFileLauncher = registerForActivityResult(
        AppFilePickerContracts.OpenDocument()
    ) { uri ->
        val onSelected = pendingStyleFontSelection
        pendingStyleFontSelection = null
        if (uri != null && onSelected != null) {
            val imported = SubtitleFontManager.importFile(this, uri)
            if (imported != null) {
                // Reopen the shared font picker with the newly imported local font
                // selected. The style dialog remains underneath and keeps its state.
                showStyleFontPicker(imported.name, onSelected)
            } else {
                showShortToast("请选择有效的字体文件（TTF、OTF 或 TTC）")
            }
        }
    }

    // 文件选择器
    private val openFileLauncher = registerForActivityResult(
        AppFilePickerContracts.OpenDocument()
    ) { uri ->
        uri?.let { documents.openUri(it) }
    }

    // 保存文件选择器
    private val saveFileLauncher = registerForActivityResult(
        AppFilePickerContracts.CreateDocument("*/*")
    ) { uri ->
        documents.onDestination(uri)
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
                        documents.loadDraftContent(content, draftFileName)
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
                documents.loadDraftContent(content, draftFileName)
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
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        documentViews = EditorDocumentViews(this)
        mediaViews = EditorMediaViews(this)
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

        setupRecyclerView()
        refreshAppearance()
        textTranslationPreview = EditorTextTranslationPreview(
            this, documentViews.sourceContainer, documentViews.source, ::refreshMenu, ::showShortToast
        )
        setupHistoryCoordinator()
        setupSearchController()
        setupPlaybackController()
        setupWaveformController()
        setupSubtitlePreviewController()
        renderer = EditorListRenderer(
            this, stateModel, documentViews, subtitleAdapter, playbackController, waveformController,
            searchController, ::selectedSubtitleIds, ::refreshMenu, ::updateFormatInfo,
            ::scheduleSubtitlePreview, ::showShortToast
        )
        source = EditorSourceSession(
            lifecycleScope, stateModel, documentViews, renderer, playbackController, searchController,
            waveformController, sourceWaveformSyncController, subtitlePreviewController, textTranslationPreview,
            historyCoordinator, ::selectedSubtitleIds, ::updateFormatInfo, ::refreshMenu, ::finishWaveformEdits,
            ::scheduleSubtitlePreview, ::showShortToast, subtitleAdapter
        )
        source.bind()
        documents = EditorDocumentController(
            activity = this,
            stateModel = stateModel,
            install = ::installDocument,
            attachMedia = ::attachMedia,
            cancelMediaLoad = {
                mediaLoadJob?.cancel()
                mediaLoadJob = null
            },
            setTitle = ::setDocumentTitle,
            pickDestination = { saveFileLauncher.launch(it) },
            editableContent = ::getCurrentEditableContent,
            canSave = { !source.sourceListHistorySyncPending },
            showMessage = ::showShortToast
        )
        confirmationDialogController = EditorConfirmationDialogController(this, documents) { stateModel.hasUnsavedChanges }
        edits = EditorEditCoordinator(
            stateModel, source, renderer, historyCoordinator, searchController, ::selectedSubtitleIds,
            ::finishWaveformEdits, ::refreshMenu, ::updateFormatInfo, ::scheduleSubtitlePreview, ::showShortToast
        )
        setupSubtitleDialogController()
        setupAiControllers()
        rows = EditorRowActions(
            this, stateModel, subtitleAdapter, renderer, edits, confirmationDialogController,
            textPreviewDialog, playbackController, ::selectedSubtitleIds, ::requireSelectedEntries,
            ::finishWaveformEdits, ::showShortToast
        )
        setupVideoPanel()
        coordinatePicker = EditorCoordinatePickerController(
            mediaViews.viewport, stateModel, playbackController, subtitlePreviewController,
            fullscreen = { videoFullscreenController },
            finishWaveformEdits = ::finishWaveformEdits,
            scheduleSubtitlePreview = ::scheduleSubtitlePreview,
            showShortToast = ::showShortToast,
            returnToAlignment = { positions, coordinate, enabled, alignment ->
                showSubtitleAlignmentPicker(positions, null, coordinate, enabled, alignment)
            }
        )
        val requestedMp3Inspection = if (intent.hasExtra(EXTRA_INSPECT_MP3)) {
            intent.getBooleanExtra(EXTRA_INSPECT_MP3, false)
        } else {
            null
        }
        val lifecycleCoordinator = EditorLifecycleCoordinator(
            document = documentViews,
            subtitleAdapter = subtitleAdapter,
            source = source,
            sourceWaveformSync = sourceWaveformSyncController,
            subtitlePreview = if (::subtitlePreviewController.isInitialized) subtitlePreviewController else null,
            playback = playbackController,
            waveform = waveformController,
            tts = ttsController,
            translation = translationController,
            transcribe = transcribeController,
            videoFullscreen = videoFullscreenController,
            mediaRelease = { mediaRepository.release() },
            isSourceMode = { stateModel.isSourceViewMode },
            savePlaybackState = { position, speed ->
                stateModel.playbackPositionMs = position
                stateModel.playbackSpeed = speed
            },
            saveSelectedIndices = { indices -> stateModel.selectedIndices = indices },
            saveScroll = { position, offset ->
                stateModel.savedFirstVisibleItemPosition = position
                stateModel.savedScrollPosition = offset
            }
        )
        val navigationCoordinator = EditorNavigationCoordinator(
            activity = this,
            subtitleAdapter = subtitleAdapter,
            isVideoFullscreen = { stateModel.isVideoFullscreen },
            exitVideoFullscreen = ::exitVideoFullscreen,
            cancelSelection = rows::cancelSelection,
            documentState = stateModel.documentState,
            finishPendingEdits = ::finishWaveformEdits,
            saveAndFinish = { documents.saveFile(SaveContinuation.FINISH) },
            finishWithoutSaving = ::finish
        )
        editorCoordinator = EditorCoordinator(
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
                invalidateMenu = ::refreshMenu,
                showMessage = ::showShortToast
            )
        )
        refreshMenu()
        val mediaActions = EditorMediaActions(
            transcribe = ::showQuickTranscribe,
            transcribeSettings = { AsrSettingsNavigation.open(this) },
            speak = ::showQuickTts,
            speechSettings = { startActivity(Intent(this, TtsSettingsActivity::class.java)) },
            split = rows::splitSubtitleAtPlaybackHead
        )
        setContent {
            SubtitleEditComposeTheme {
                val baseDensity = LocalDensity.current
                CompositionLocalProvider(
                    LocalDensity provides Density(
                        baseDensity.density,
                        baseDensity.fontScale * appearance.interfaceFontSizeSp.toFloat() /
                            EditorAppearanceSettings.DEFAULT_INTERFACE_FONT_SIZE
                    )
                ) {
                    EditorScreen(
                        model = stateModel,
                        appearance = appearance,
                        menu = editorMenu,
                        search = searchController,
                        document = documentViews,
                        surfaces = mediaViews,
                        playback = playbackController,
                        waveform = waveformController,
                        video = videoFullscreenController,
                        coordinatePicker = coordinatePicker,
                        actions = mediaActions,
                        loading = renderer.loading,
                        navigateUp = {
                            if (!textTranslationPreview.close()) editorCoordinator.onNavigateUp()
                        }
                    )
                }
            }
        }
        editorCoordinator.bindNavigation()
        editorCoordinator.bindState()
        // Back from the transient coordinate editor means cancel the coordinate session first.
        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                if (coordinatePicker.cancelIfActive()) return
                if (!textTranslationPreview.close()) {
                    isEnabled = false
                    onBackPressedDispatcher.onBackPressed()
                    isEnabled = true
                }
            }
        })

        if (stateModel.documentLoaded) {
            restoreDocumentState()
            stateModel.savedSearch?.let(searchController::restore)
            if (stateModel.mediaType.hasPlayableMedia && stateModel.filePath.isNotEmpty()) {
                loadMediaFile(
                    stateModel.subtitleFilePath,
                    restoreDocument = true,
                    inspectMp3 = requestedMp3Inspection
                )
            }
        } else if (intent.action == Intent.ACTION_VIEW && intent.data != null) {
            documents.openUri(requireNotNull(intent.data))
        } else if (stateModel.filePath.isNotEmpty()) {
            if (stateModel.mediaType.hasPlayableMedia) {
                loadMediaFile(
                    stateModel.subtitleFilePath,
                    inspectMp3 = requestedMp3Inspection
                )
            } else {
                documents.loadFile(stateModel.currentFile)
            }
        }
    }

    private fun refreshMenu() {
        if (!::textTranslationPreview.isInitialized || !::source.isInitialized) return
        val sourceMode = stateModel.isSourceViewMode
        val count = if (sourceMode) 0 else subtitleAdapter.getSelectedCount()
        val syncing = source.syncing
        val info = if (count > 0) {
            val format = SubtitleFormatPolicy.displayName(stateModel.currentFormat)
            "$format | ${stateModel.subtitleEntries.size} 条 | 选中：$count"
        } else stateModel.currentFormatInfo
        editorMenu.prepare(
            title = stateModel.documentTitle,
            subtitle = info,
            sourceMode = sourceMode,
            selectedCount = count,
            undo = if (syncing) null else if (sourceMode) stateModel.peekUndoWithoutSelection() else stateModel.peekUndo(),
            redo = if (syncing) null else if (sourceMode) stateModel.peekRedoWithoutSelection() else stateModel.peekRedo(),
            sourceTransitioning = source.switching || syncing,
            showTextTranslation = canPreviewTextTranslation(),
            textTranslationActive = textTranslationPreview.active,
            textTranslationRunning = textTranslationPreview.running
        )
    }

    private fun handleEditorMenuAction(action: EditorMenuController.Action) {
        val closedPreview = textTranslationPreview.close()
        if (source.syncing && action == EditorMenuController.Action.SEARCH) {
            showShortToast("正在同步，请稍候")
            return
        }
        if (source.sourceListHistorySyncPending && action == EditorMenuController.Action.SAVE) {
            showShortToast("正在同步，请稍候")
            return
        }
        when (action) {
            EditorMenuController.Action.UNDO -> edits.undo()
            EditorMenuController.Action.REDO -> edits.redo()
            EditorMenuController.Action.NEW -> newFile()
            EditorMenuController.Action.OPEN -> openFile()
            EditorMenuController.Action.SAVE -> documents.saveFile()
            EditorMenuController.Action.SAVE_AS -> documents.saveFile(saveAs = true)
            EditorMenuController.Action.ENCODING -> documents.showEncodingDialog()
            EditorMenuController.Action.EXIT -> editorCoordinator.onNavigateUp()
            EditorMenuController.Action.SOURCE_VIEW -> source.toggleSourceView()
            EditorMenuController.Action.MERGE -> rows.showMergeSubtitlesDialog()
            EditorMenuController.Action.SEARCH -> searchController.show()
            EditorMenuController.Action.SELECT_ALL -> rows.selectAllSubtitles()
            EditorMenuController.Action.SELECT_RANGE -> rows.selectRangeBetweenSelectedSubtitles()
            EditorMenuController.Action.SAVE_DRAFT -> documents.saveDraft()
            EditorMenuController.Action.DRAFTS -> openDrafts()
            EditorMenuController.Action.TEXT_TRANSLATION -> {
                if (!closedPreview && canPreviewTextTranslation()) {
                    if (searchController.state.visible) searchController.hide()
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
            onTimeClick = { _, position, start -> subtitleDialogController.showTime(position, start) },
            onTextClick = { _, position -> subtitleDialogController.showText(position) },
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
            onSelectionChanged = { edits.recordSelection() }
        )

        documentViews.list.apply {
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
                    if (!stateModel.isSourceViewMode && documentViews.list.visibility == View.VISIBLE) {
                        subtitleAdapter.refreshVisibleTimeConflicts(
                            documentViews.list, stateModel.subtitleEntries
                        )
                    }
                }
            }
        }
    }

    private fun setupSubtitleDialogController() {
        subtitleDialogController = EditorSubtitleDialogController(
            context = this,
            ensureListMode = edits::ensureListMode,
            currentFormat = { stateModel.currentFormat },
            entryAt = { position -> stateModel.subtitleEntries.getOrNull(position)?.copy() },
            commitEdit = edits::commitSingleEdit,
            onUpdated = ::showShortToast,
            showMessage = ::showShortToast
        )
    }

    private fun setupHistoryCoordinator() {
        historyCoordinator = EditorHistoryCoordinator(
            stateModel = stateModel,
            documentState = stateModel.documentState,
            selectedIds = ::selectedSubtitleIds,
            sourceMode = { stateModel.isSourceViewMode },
            applyOperation = { operation, undo -> source.applySourceHistoryOperation(operation, undo) },
            invalidateMenu = ::refreshMenu,
            renderListResult = { result, operation, undo -> source.applyListHistoryResult(result, operation, undo) }
        )
    }

    private fun setupSearchController() {
        searchController = EditorSearchController(
            context = this,
            document = documentViews,
            subtitleAdapter = subtitleAdapter,
            isSourceViewMode = { stateModel.isSourceViewMode },
            ignoreSourceChanges = { source.suppressSourceViewChanges },
            entries = { stateModel.subtitleEntries },
            replaceSourceContent = { content ->
                source.replaceSourceViewContent(content)
            },
            applyEntryUpdates = { updates ->
                val change = edits.commitListEdit(
                    EditorCommand.UpdateTexts(updates.map { it.index to it.newText })
                )
                change?.let { renderer.render(it, includeNeighbors = false) }
                change?.result?.removedCount ?: 0
            },
            confirmReplaceAll = { count, apply -> confirmationDialogController.showReplaceAll(count, apply) },
            showMessage = ::showShortToast
        )
    }

    private fun setupPlaybackController() {
        playbackController = EditorPlaybackController(
            context = this,
            surfaces = mediaViews,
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
                source.applySourceWaveformUpdatedSource(updatedSource, sourceEdit)
            }
        )
        waveformController = EditorWaveformController(
            context = this,
            timeline = mediaViews.timeline,
            scope = lifecycleScope,
            hasPlayableMedia = stateModel.mediaType.hasPlayableMedia,
            appCacheDir = cacheDir,
            mediaRepository = mediaRepository,
            currentPlaybackPositionMs = { playbackController.currentPositionMs },
            onSubtitleDrag = ::handleWaveformDrag,
            onSelectedIndexChanged = { index -> source.scrollToWaveformEntry(index) },
            onSelectedIndicesChanged = { indices -> subtitleAdapter.selectedWaveformPositions = indices },
            onTimestampInserted = { start, end -> rows.insertSubtitleFromTimestamp(start, end) },
            onCollapsed = {
                videoFullscreenController.resetMixedDisplay()
            },
            showMessage = ::showShortToast
        )
        waveformController.bind()
    }

    private fun handleWaveformDrag(event: EditorWaveformDragEvent): Boolean = when (event) {
        is EditorWaveformDragEvent.Begin -> {
            if (source.syncing ||
                stateModel.isSourceViewTransitioning || source.sourceViewHasPendingEdits
            ) {
                showShortToast("正在同步，请稍候")
                false
            } else {
                if (stateModel.isSourceViewMode) source.cancelSourcePreview()
                stateModel.beginWaveformDrag(event.key, event.stableId, selectedSubtitleIds(),
                    trimNeighbors = event.moving && mediaViews.timeline.options.collision == WaveformCollision.TRIM)
            }
        }
        is EditorWaveformDragEvent.Update -> {
            val drag = stateModel.waveformDrag(event.key)
            val change = stateModel.updateWaveformDrag(event.key, event.range, event.desiredMoveStart)
            if (drag == null || change == null) false else {
                if (drag.sourceMode) sourceWaveformSyncController.preview(drag, drag.range)
                else renderer.notifyEntriesChanged(drag.affectedPositions, syncWaveform = false)
                true
            }
        }
        is EditorWaveformDragEvent.Finish -> {
            val ended = stateModel.finishWaveformDrag(event.key, selectedSubtitleIds())
            if (ended == null) false else {
                if (ended.drag.sourceMode) sourceWaveformSyncController.commit(ended.drag)
                else if (ended.change != null) {
                    renderer.notifyEntriesChanged(ended.drag.affectedPositions, syncWaveform = false)
                    refreshMenu()
                }
                true
            }
        }
    }

    private fun selectedSubtitleIds(): Set<Long> =
        subtitleAdapter.selectedStableIds()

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
        videoFullscreenController = EditorVideoFullscreenController(
            this, stateModel, mediaViews, waveformController::expand, playbackController
        )
        videoFullscreenController.bind()
    }

    private fun switchMediaType(type: EditorMediaType) {
        if (stateModel.mediaType == type) return
        if (type != EditorMediaType.VIDEO) {
            videoFullscreenController.exitIfActive()
            videoFullscreenController.resetMixedDisplay()
            videoFullscreenController.showMenu(false)
        }
        stateModel.mediaType = type
        playbackController.switchMediaType(type)
        waveformController.setMediaAvailable(type.hasPlayableMedia)
        subtitleAdapter.setHasPlayableMedia(type.hasPlayableMedia)
        videoFullscreenController.bind()
    }

    private fun exitVideoFullscreen() = videoFullscreenController.exitIfActive()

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
                ffmpegAudioStreamIndex,
                waveformPlaybackWav
            )
        }
        scheduleSubtitlePreview()
    }

    private fun scheduleSubtitlePreview() = scheduleSubtitlePreview(debounceMs = 300L)

    private fun scheduleSubtitlePreview(debounceMs: Long) {
        if (stateModel.mediaType != EditorMediaType.VIDEO) return
        val previewEntries = if (::coordinatePicker.isInitialized) coordinatePicker.previewEntries() else null
        subtitlePreviewController.schedule(
            format = stateModel.currentFormat,
            entries = previewEntries ?: stateModel.subtitleEntries,
            sourceViewMode = stateModel.isSourceViewMode,
            sourceContent = if (stateModel.isSourceViewMode) stateModel.sourceViewContent else stateModel.originalFileContent,
            debounceMs = debounceMs,
            entriesHaveStableStructure = previewEntries != null
        )
    }

    private fun setupAiControllers() {
        textPreviewDialog = EditorTextPreviewDialog(this)
        translationController = EditorTranslationController(
            activity = this,
            scope = lifecycleScope,
            previewDialog = textPreviewDialog,
            applyTexts = { appliedItems -> edits.applyPreviewTexts(appliedItems, "翻译") },
            saveDraft = documents::saveTranslationDraft,
            showMessage = ::showShortToast,
            aiTranslationService = (application as SubtitleEditApplication).dependencies.aiTranslationService,
            subtitleFormatProvider = { stateModel.currentFormat }
        )
        transcribeController = EditorTranscribeController(
            activity = this,
            scope = lifecycleScope,
            cacheDir = cacheDir,
            previewDialog = textPreviewDialog,
            applyTexts = { appliedItems -> edits.applyPreviewTexts(appliedItems, "转录") },
            showMessage = ::showShortToast,
            speechRecognitionService = (application as SubtitleEditApplication).dependencies.speechRecognitionService
        )
        ttsController = EditorTtsController(
            activity = this,
            rootView = window.decorView,
            showMessage = ::showShortToast
        )
    }

    private fun setDocumentTitle(title: String) {
        stateModel.documentTitle = title
        refreshMenu()
    }

    private fun restoreDocumentState() {
        setDocumentTitle(stateModel.documentTitle)
        if (stateModel.isSourceViewMode) {
            documentViews.showSource(true)
            val wasUnsaved = stateModel.hasUnsavedChanges
            source.configureSourceViewEditor(stateModel.sourceViewContent)
            stateModel.hasUnsavedChanges = wasUnsaved
            (documentViews.source.layoutManager as LinearLayoutManager).scrollToPositionWithOffset(
                stateModel.savedFirstVisibleItemPosition.coerceAtLeast(0), stateModel.savedScrollPosition
            )
        } else {
            documentViews.showSource(false)
            renderer.submit(
                refreshAll = true,
                selectedIndices = stateModel.selectedIndices,
                updateFormat = false,
                syncWaveform = false
            ) {
                val layoutManager = documentViews.list.layoutManager as LinearLayoutManager
                val position = stateModel.savedFirstVisibleItemPosition
                if (position in stateModel.subtitleEntries.indices) {
                    layoutManager.scrollToPositionWithOffset(position, stateModel.savedScrollPosition)
                }
            }
        }
        updateFormatInfo()
        renderer.syncWaveformSubtitles()
    }

    private fun attachMedia(file: File, type: EditorMediaType, inspectMp3: Boolean? = null) {
        stateModel.filePath = file.absolutePath
        stateModel.currentFile = file
        stateModel.documentState.mediaDisplayName = file.name
        switchMediaType(type)
        loadMediaFile(stateModel.subtitleFilePath, restoreDocument = true, inspectMp3 = inspectMp3)
    }

    private fun clearDocumentDialogs() {
        dismissDocumentDialogs()
        pendingFontPositions = null
        pendingFontParentDialog = null
        pendingStyleFontSelection = null
        if (::coordinatePicker.isInitialized) coordinatePicker.close()
    }

    private fun resetDocumentSession() {
        clearDocumentDialogs()
        textTranslationPreview.close()
        documents.documentReplaced()
        rows.clearCut()
        subtitleAdapter.clearSelection()
        stateModel.selectedIndices = emptySet()
        renderer.cancelDeferredEdits()
        source.resetDocument()
    }

    internal fun installDocument(content: String, prepared: EditorDocumentController.Prepared) {
        resetDocumentSession()
        // A new subtitle document invalidates previews from the previous document before its
        // rows are installed. Otherwise an already-running build could replace the new video's
        // track after this parse completes.
        subtitlePreviewController.cancelPending()
        stateModel.documentState.showBlankLyrics = prepared.showBlankLyrics
        stateModel.loadPreparedSubtitleContent(content, prepared.document, prepared.index)

        if (stateModel.currentFormat.isSourceOnly) {
            // Source-only documents still need a block model for waveform playback and for
            // keeping source rows aligned with the list view.  The source editor displays
            // the untouched full text, while these parsed entries provide the corresponding
            // subtitle blocks.
            source.enterSourceViewMode(preparedSource = prepared.source)
        } else {
            renderer.prepareDocumentReplacement()
            source.exitSourceViewMode()
        }

        updateFormatInfo()
        refreshMenu()

        if (stateModel.subtitleEntries.isEmpty() && !stateModel.isSourceViewMode) {
            com.subtitleedit.util.OverwritingToast.makeText(this, "未找到字幕内容", Toast.LENGTH_SHORT).show()
        }

        // 同步字幕到波形视图（仅音频模式有效）
        renderer.syncWaveformSubtitles()
        scheduleSubtitlePreview()
        initializeEditHistoryBaseline(clearHistory = true)
    }

    private fun vttTargetPositions(): Set<Int> {
        val selected = if (::subtitleAdapter.isInitialized) {
            subtitleAdapter.getSelectedPositions().toSet()
        } else emptySet()
        return selected.takeIf { it.isNotEmpty() }
            ?: longClickPosition.takeIf { it in stateModel.subtitleEntries.indices }?.let(::setOf)
            ?: emptySet()
    }

    private fun showStyleFontPicker(currentName: String, onSelected: (String) -> Unit) {
        EditorFontPickerDialog(this).show(
            initialName = currentName,
            localDir = SubtitleFontManager.fontDirectory(this),
            onChooseFile = {
                pendingStyleFontSelection = onSelected
                styleFontFileLauncher.launch(arrayOf("*/*"))
            },
            onConfirm = { choice -> onSelected(choice.name) }
        )
    }

    private fun showContextMenu(position: Int) {
        if (!edits.ensureListMode()) return

        // 保存长按位置
        longClickPosition = position

        val selectedCount = subtitleAdapter.getSelectedCount()
        val hasSelection = selectedCount > 0
        val hasClipboard = stateModel.clipboardTexts.isNotEmpty()

        val regularActions = mutableListOf<Pair<String, () -> Unit>>()
        regularActions.add("时间偏移" to { rows.showOffsetDialog(position) })
        if (hasClipboard) {
            regularActions.add("向前粘贴 (${stateModel.clipboardTexts.size}项)" to {
                rows.insertSubtitle(after = false, refPosition = position, pasteAfterInsert = true)
            })
        }
        regularActions.add("向前插入" to { rows.insertSubtitle(false, position) })
        if (hasClipboard) {
            regularActions.add("向后粘贴 (${stateModel.clipboardTexts.size}项)" to {
                rows.insertSubtitle(after = true, refPosition = position, pasteAfterInsert = true)
            })
        }
        regularActions.add("向后插入" to { rows.insertSubtitle(true, position) })
        regularActions.add("复制" to { rows.copySingle(position) })
        regularActions.add("剪切 (粘贴后删除)" to { rows.cutSingle(position) })
        regularActions.add(
            (if (hasClipboard) "粘贴 (${stateModel.clipboardTexts.size}项)[当前行]" else "粘贴") to {
                if (hasClipboard) rows.pasteToPosition(position) else rows.ensureClipboardNotEmpty()
            }
        )
        if (position > 0) {
            regularActions.add("与前行合并" to { rows.mergeSubtitlePositions(listOf(position - 1, position)) })
        }
        if (position + 1 < stateModel.subtitleEntries.size) {
            regularActions.add("与后行合并" to { rows.mergeSubtitlePositions(listOf(position, position + 1)) })
        }
        if (position > 0) {
            regularActions.add("向前延伸至上一行" to {
                rows.extendSubtitleToAdjacent(setOf(position), towardPrevious = true)
            })
        }
        if (position + 1 < stateModel.subtitleEntries.size) {
            regularActions.add("向后延伸至下一行" to {
                rows.extendSubtitleToAdjacent(setOf(position), towardPrevious = false)
            })
        }
        regularActions.add("删除" to { rows.deleteSingleSubtitle(position) })

        // Subtitle Edit exposes VTT-specific tools at the top of the main operations menu.
        // Keep these actions format-scoped so SRT/LRC retain the existing menu order.
        val vttActions = if (stateModel.currentFormat == SubtitleParser.SubtitleFormat.VTT) {
            buildList {
                add("样式" to { webVtt.showVttStyleDialog() })
                add("说话人列表" to { webVtt.showVttSpeakerListDialog() })
                add("WebVTT Cue 属性" to { subtitleDialogController.showWebVttCue(position) })
                if (webVtt.canShowVttBrowserPreview()) {
                    add("浏览器预览" to { webVtt.showVttBrowserPreview() })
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
        title: String, leftActions: List<Pair<String, () -> Unit>>, positions: Set<Int>
    ) = editorActionMenu(
        title, leftActions,
        remove = { edits.removeFormattingTags(positions, it) },
        toggle = { edits.toggleSubtitleStyle(positions, it) },
        color = { showSubtitleColorPicker(positions, it) },
        font = { showSubtitleFontPicker(positions, "", it) },
        alignment = { showSubtitleAlignmentPicker(positions, it) }
    )

    private fun showSubtitleColorPicker(positions: Set<Int>, parentDialog: ComposeDialogHandle) {
        val settings = SettingsManager.getInstance(this)
        EditorColorPickerDialog(this).show(settings.getSubtitleColor(), settings.getRecentSubtitleColors()) { color ->
            settings.rememberSubtitleColor(color)
            parentDialog.dismiss()
            edits.applySubtitleColor(positions, color)
        }
    }

    private fun showSubtitleFontPicker(
        positions: Set<Int>,
        requestedName: String,
        parentDialog: ComposeDialogHandle? = null
    ) {
        if (!edits.ensureListMode() || positions.isEmpty()) return
        val currentName = requestedName.ifBlank {
            positions.sorted().firstNotNullOfOrNull { position ->
                stateModel.subtitleEntries.getOrNull(position)?.text?.let(EditorFormattingController::fontNameFromText)
            }.orEmpty()
        }
        EditorFontPickerDialog(this).show(
            initialName = currentName,
            localDir = SubtitleFontManager.fontDirectory(this),
            onChooseFile = {
                pendingFontPositions = positions
                pendingFontParentDialog = parentDialog
                fontFileLauncher.launch(arrayOf("*/*"))
            },
            onConfirm = { choice ->
                edits.applySubtitleFont(positions, choice.name)
                scheduleSubtitlePreview()
                parentDialog?.dismiss()
            }
        )
    }

    private fun showSubtitleAlignmentPicker(
        positions: Set<Int>,
        parentDialog: ComposeDialogHandle? = null,
        coordinateOverride: SubtitleCoordinate? = null,
        coordinateOverrideEnabled: Boolean = false,
        alignmentOverride: Int? = null
    ) {
        if (!edits.ensureListMode() || positions.isEmpty()) return
        val (initialAlignment, initialCoordinate, inferredCoordinateEnabled) =
            EditorFormattingController.initialPlacement(
                stateModel.subtitleEntries, positions, stateModel.currentFormat,
                alignmentOverride, coordinateOverride, coordinateOverrideEnabled
            )
        EditorAlignmentPickerDialog(this).show(
            initialAlignment = initialAlignment,
            initialCoordinate = initialCoordinate,
            initialCoordinateEnabled = inferredCoordinateEnabled,
            onSelected = { alignment, coordinate ->
                parentDialog?.dismiss()
                edits.applySubtitleAlignmentAndCoordinate(positions, alignment, coordinate)
            },
            onCoordinatePick = { alignment, coordinate, coordinateEnabled ->
                parentDialog?.dismiss()
                coordinatePicker.begin(
                    positions,
                    alignment,
                    coordinate,
                    coordinateEnabled
                )
            }
        )
    }

    private fun showSelectionContextMenu(hasClipboard: Boolean) {
        if (!edits.ensureListMode()) return

        val selectedPositions = subtitleAdapter.getSelectedPositions().sorted()
        val canMergeSelected = selectedPositions.size > 1 &&
            selectedPositions.zipWithNext().all { (left, right) -> right == left + 1 }
        val actions = mutableListOf<Pair<String, () -> Unit>>()
        if (stateModel.currentFormat == SubtitleParser.SubtitleFormat.VTT) {
            actions += "样式" to { webVtt.showVttStyleDialog() }
            actions += "说话人列表" to { webVtt.showVttSpeakerListDialog() }
            if (webVtt.canShowVttBrowserPreview()) {
                actions += "浏览器预览" to { webVtt.showVttBrowserPreview() }
            }
        }
        actions.add("时间偏移" to { rows.showOffsetDialogForSelection() })
        actions.add("AI 翻译" to { showAiTranslate() })
        actions.add("复制" to { rows.copySelected() })
        actions.add("剪切 (粘贴后删除)" to { rows.cutSelected() })
        actions.add((if (hasClipboard) "粘贴 (${stateModel.clipboardTexts.size}项)" else "粘贴") to {
            if (hasClipboard) rows.pasteToSelected() else rows.ensureClipboardNotEmpty()
        })
        if (canMergeSelected) {
            actions.add("合并所选行" to { rows.mergeSubtitlePositions(selectedPositions) })
        }
        val canExtendSelectedToPrevious = selectedPositions.any { it > 0 }
        val canExtendSelectedToNext = selectedPositions.any {
            it + 1 < stateModel.subtitleEntries.size
        }
        if (canExtendSelectedToPrevious) {
            actions.add("向前延伸至上一行" to {
                rows.extendSubtitleToAdjacent(selectedPositions.toSet(), towardPrevious = true)
            })
        }
        if (canExtendSelectedToNext) {
            actions.add("向后延伸至下一行" to {
                rows.extendSubtitleToAdjacent(selectedPositions.toSet(), towardPrevious = false)
            })
        }
        actions.add("删除选中" to { rows.deleteSelectedSubtitles() })

        showSplitContextMenu("对勾选字幕操作", actions, selectedPositions.toSet())
    }

    private fun initializeEditHistoryBaseline(clearHistory: Boolean) {
        historyCoordinator.initialize(clearHistory)
    }

    private fun newFile() {
        runAfterUnsavedChangesConfirmed(
            message = "当前文件有未保存的更改，确定要新建吗？",
            action = ::doNewFile
        )
    }

    private fun doNewFile() {
        documents.cancelOpen()
        resetDocumentSession()
        stateModel.startNewSubtitleDocument()
        clearSubtitleEntries()
        EditorDocumentOperations.addAt(stateModel.subtitleEntries, stateModel.subtitleEntries.size, SubtitleEntry(
            index = 1,
            startTime = 0L,
            endTime = SettingsManager.getInstance(this).editorGeneral.newDurationMs.toLong(),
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
        documentViews.showSource(false)
        renderer.submit(refreshAll = true, clearSelection = true, syncWaveform = true)
        setDocumentTitle(stateModel.documentTitle)
        stateModel.currentFormatInfo = "格式：SRT | 条目数：${stateModel.subtitleEntries.size}"
        refreshMenu()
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

    /**
     * 打开草稿箱
     */
    private fun openDrafts() {
        val intent = Intent(this, DraftsActivity::class.java)
        intent.putExtra(DraftsActivity.EXTRA_FROM_EDITOR, true)
        draftLauncher.launch(intent)
    }

    /**
     * 显示 AI 翻译对话框
     */
    private fun showAiTranslate() {
        if (!edits.ensureListMode()) return
        val selectedEntries = requireSelectedEntries("请先选择要翻译的字幕") ?: return
        translationController.start(selectedEntries.map { (row, position) -> row.copy() to position })
    }

    /** 对当前选中的字幕行按各自时间范围执行离线语音转录。 */
    private fun showQuickTranscribe() {
        if (!edits.ensureListMode()) return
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
            selectedEntries = selectedEntries.map { (row, position) -> row.copy() to position },
            timelineEntries = stateModel.subtitleEntries.toList(),
            audioFile = audioFile,
            audioCacheKey = audioCacheKey,
            audioStreamIndex = stateModel.selectedAudioStreamIndex
        )
    }

    private fun clearSubtitleEntries() {
        EditorDocumentOperations.clear(stateModel.subtitleEntries)
        renderer.renumberEntries(force = true)
    }

    private fun updateFormatInfo() {
        val formatName = SubtitleFormatPolicy.displayName(stateModel.currentFormat)
        val countInfo = if (stateModel.isSourceViewMode) {
            val lines = if (::documentViews.isInitialized) {
                documentViews.source.getDocumentLineCount()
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
        refreshMenu()
    }

    private fun getCurrentEditableContent(requireNonEmptyList: Boolean = false): String? {
        finishWaveformEdits()
        val sourceContent = if (stateModel.isSourceViewMode) source.snapshotSourceViewContentIfNeeded() else null
        val content = stateModel.buildSaveContent(sourceContent, requireNonEmptyList)
        if (content == null) {
            showShortToast("没有内容可保存")
            return null
        }
        return content
    }

    private fun ensureMediaMode(): Boolean {
        if (stateModel.mediaType.hasPlayableMedia) return true
        showShortToast("此功能仅在打开音频或视频文件时可用")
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

    private fun runAfterUnsavedChangesConfirmed(
        message: String,
        action: () -> Unit
    ) {
        finishWaveformEdits()
        confirmationDialogController.runAfterUnsavedChangesConfirmed(message, action)
    }

    private fun showShortToast(message: String) {
        com.subtitleedit.util.OverwritingToast.makeText(this, message, Toast.LENGTH_SHORT).show()
    }

    override fun onStop() {
        stateModel.savedSearch = searchController.snapshot()
        editorCoordinator.onStop()
        documents.onStop()
        super.onStop()
    }

    private fun refreshAppearance() {
        appearance = SettingsManager.getInstance(this).editorAppearance
        subtitleAdapter.compactList = appearance.compactList
        subtitleAdapter.subtitleLines = appearance.subtitleLines
        subtitleAdapter.listTimeFontSizeSp = appearance.listTimeFontSizeSp
        subtitleAdapter.listSubtitleFontSizeSp = appearance.listSubtitleFontSizeSp
        subtitleAdapter.subtitleIndexRight = appearance.subtitleIndexRight
        subtitleAdapter.listShowTimestamps = appearance.listShowTimestamps
        subtitleAdapter.listShowIndex = appearance.listShowIndex
        subtitleAdapter.listShowJump = appearance.listShowJump
        subtitleAdapter.listShowSetTime = appearance.listShowSetTime
        subtitleAdapter.selectedShowTimestamps = appearance.selectedShowTimestamps
        subtitleAdapter.selectedShowIndex = appearance.selectedShowIndex
        subtitleAdapter.selectedShowJump = appearance.selectedShowJump
        subtitleAdapter.selectedShowSetTime = appearance.selectedShowSetTime
        subtitleAdapter.actionButtonsHorizontal = appearance.actionButtonsHorizontal
        if (::documentViews.isInitialized) documentViews.source.setTextSizeSp(appearance.sourceFontSizeSp)
    }

    override fun onStart() {
        super.onStart()
        QuickTranslationDeployment.shared.release()
        refreshAppearance()
        editorCoordinator.onStart()
        waveformController.refreshSettings()
        documents.onStart()
    }

    override fun onDestroy() {
        clearDocumentDialogs()
        textTranslationPreview.close()
        documents.cancelOpen()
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

    /** 使用设置中选定的系统 TTS 引擎，按字幕顺序朗读当前勾选项。 */
    private fun showQuickTts() {
        if (!edits.ensureListMode()) return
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
        subtitlePreviewController.cancelPending()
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

        setDocumentTitle(stateModel.documentState.mediaName ?: originalFile.name)

        if (stateModel.mediaType == EditorMediaType.VIDEO) {
            doLoadMediaFile(
                analysisFile = originalFile,
                subtitleFilePath = subtitleFilePath,
                restoreDocument = restoreDocument
            )
            return
        }

        val isMp3Open = inspectMp3 ?: originalFile.extension.equals("mp3", ignoreCase = true)
        val checkingDialog = editorProgress(
            if (isMp3Open) "正在检测 MP3 文件规范..." else "正在准备音频文件..."
        )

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
                    analysisFile = originalFile,
                    subtitleFilePath = subtitleFilePath,
                    restoreDocument = restoreDocument,
                    preparedAudio = preparedAudio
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
                    editorMediaNotice(
                        getString(R.string.mp3_file_warning_title),
                        getString(R.string.mp3_file_warning_message, details)
                    )
                }
            } finally {
                // Cancellation can happen while the system file picker is open. The dialog must
                // not remain attached to the old request and block the next file selection.
                checkingDialog.dismiss()
            }
        }
    }

    private fun doLoadMediaFile(
        analysisFile: File,
        subtitleFilePath: String?,
        restoreDocument: Boolean,
        preparedAudio: PreparedAudioFile? = null
    ) {
        waveformMediaFile = analysisFile
        waveformPlaybackWav = preparedAudio?.takeIf { it.wasFixed }?.playbackFile
        prepareMediaDocument(subtitleFilePath, restoreDocument)
        stateModel.documentLoaded = true
        playbackController.prepare(preparedAudio?.playbackFile ?: analysisFile)
    }

    private fun prepareMediaDocument(
        subtitleFilePath: String?,
        restoreDocument: Boolean
    ) {
        if (restoreDocument) {
            renderer.syncWaveformSubtitles()
            return
        }
        when (val preparation = mediaDocumentController.subtitlePreparation(stateModel.subtitleFilePath, false)) {
            is EditorMediaDocumentController.Preparation.Companion -> documents.loadFile(preparation.file, companion = true)
            EditorMediaDocumentController.Preparation.Empty -> {
                prepareEmptyMediaDocument()
                if (!stateModel.subtitleFilePath.isNullOrBlank()) showShortToast("未找到同名字幕文件")
            }
        }
    }

    private fun prepareEmptyMediaDocument() {
        resetDocumentSession()
        clearSubtitleEntries()
        stateModel.currentFormat = SubtitleParser.SubtitleFormat.SRT
        stateModel.isSourceViewMode = false
        stateModel.sourceViewContent = ""
        stateModel.originalFileContent = ""
        stateModel.sourceViewNeedsListSync = false
        documentViews.showSource(false)
        renderer.submit(refreshAll = true, syncWaveform = false)
        initializeEditHistoryBaseline(clearHistory = true)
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
        if (!edits.commitSingleEdit(EditorEntryEdit.Time(entry.stableId, startTime = newStartTime))) return

        if (newStartTime >= entry.endTime) {
            com.subtitleedit.util.OverwritingToast.makeText(this, "开始时间已设置，但大于结束时间，请调整结束时间", Toast.LENGTH_LONG).show()
        } else {
            showShortToast("已将开始时间设置为 ${TimeUtils.formatForDisplay(newStartTime)}")
        }
    }

}
