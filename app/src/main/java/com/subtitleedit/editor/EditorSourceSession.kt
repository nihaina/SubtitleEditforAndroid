package com.subtitleedit.editor

import android.view.View
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.OrientationHelper
import com.subtitleedit.EditorEditHistory
import com.subtitleedit.EditorHistoryCommandResult
import com.subtitleedit.EditorViewModel
import com.subtitleedit.adapter.SubtitleAdapter
import com.subtitleedit.util.SubtitleFormatPolicy
import com.subtitleedit.util.SubtitleParser
import com.subtitleedit.util.SubtitleSourceSynchronizer
import com.subtitleedit.util.subtitle.SubtitleDocument
import com.subtitleedit.view.SourceEditorView
import kotlinx.coroutines.*

/** Owns source-mode transitions, ordered parsing, history replay and the input lock. */
internal class EditorSourceSession(
    private val lifecycleScope: CoroutineScope,
    private val stateModel: EditorViewModel,
    private val documentViews: EditorDocumentViews,
    private val renderer: EditorListRenderer,
    private val playbackController: EditorPlaybackController,
    private val searchController: EditorSearchController,
    private val waveformController: EditorWaveformController,
    private val sourceWaveformSyncController: EditorSourceWaveformSyncController,
    private val subtitlePreviewController: EditorSubtitlePreviewController,
    private val textTranslationPreview: EditorTextTranslationPreview,
    private val history: EditorHistoryCoordinator,
    private val selectedSubtitleIds: () -> Set<Long>,
    private val updateFormatInfo: () -> Unit,
    private val refreshMenu: () -> Unit,
    private val finishWaveformEdits: () -> Unit,
    private val schedulePreviewAfter: (Long) -> Unit,
    private val showShortToast: (String) -> Unit,
    subtitleAdapter: SubtitleAdapter
) {
    var suppressSourceViewChanges = false
        private set
    var sourceViewHasPendingEdits = false
        private set
    /** A source-view operation is waiting for its background full parse. */
    var sourceHistorySyncPending = false
        private set
    /** Monotonically increasing token for each full source synchronization request. */
    private var nextSourceSyncToken = 0L
    private var activeSourceSyncRequest: SourceSyncRequest? = null
    private var stopped = false
    /** A cross-mode source history operation is resolving the list rows in the background. */
    var sourceListHistorySyncPending = false
        private set
    private var sourceViewTransitionJob: Job? = null
    private var sourceListParseJob: Job? = null

    val syncing get() = sourceHistorySyncPending || sourceListHistorySyncPending
    val switching get() = sourceViewTransitionJob?.isActive == true || stateModel.isSourceViewTransitioning

    private data class SourceSyncRequest(
        val token: Long,
        val generation: Long
    )

    private enum class SourceSyncStatus {
        SUCCESS,
        FAILURE,
        CANCELLED,
        GENERATION_INVALID
    }

    private val rows = EditorSourceRows(
        stateModel, documentViews.source, renderer, subtitleAdapter, playbackController, searchController
    ) { sourceViewHasPendingEdits = false }

    private val sourceViewCoordinator = EditorSourceViewCoordinator(
        format = { stateModel.currentFormat },
        peekUndo = { stateModel.peekUndo() },
        entries = { stateModel.subtitleEntries },
        deleteRange = rows::deleteSourceRange,
        setEntriesGeneration = {
            stateModel.documentState.sourceViewEntriesGeneration =
                stateModel.documentState.sourceViewEditGeneration
        },
        clearPendingEdits = { sourceViewHasPendingEdits = false }
    )
    private val sourcePreviewController = EditorSourcePreviewController(
        scope = lifecycleScope,
        isSourceViewMode = { stateModel.isSourceViewMode },
        suppressSourceViewChanges = { suppressSourceViewChanges },
        editGeneration = { stateModel.documentState.sourceViewEditGeneration },
        currentFormat = { stateModel.currentFormat },
        snapshotContent = ::snapshotSourceViewContentIfNeeded,
        parseDocument = ::parseSource,
        onParsed = ::applySourcePreview
    )

    private fun parseSource(content: String, format: SubtitleParser.SubtitleFormat) =
        SubtitleParser.parseEditorDocument(content, format = format,
            showBlankLyrics = stateModel.documentState.showBlankLyrics)

    private fun scheduleSubtitlePreview(debounceMs: Long = 300L) = schedulePreviewAfter(debounceMs)

    fun onStop() {
        // A history parse in list mode owns the latest source, even in the background.
        stopped = true
        if (stateModel.isSourceViewMode && sourceViewHasPendingEdits) snapshotSourceViewContentIfNeeded()
    }

    fun onStart() {
        stopped = false
        if (!stateModel.documentLoaded) return
        val document = stateModel.documentState
        val rowsBehind = document.sourceViewEntriesGeneration != document.sourceViewEditGeneration
        when {
            stateModel.isSourceViewMode && (sourceViewHasPendingEdits || syncing || rowsBehind) -> {
                if (!sourcePreviewController.isActive) scheduleSourceViewPreview()
            }
            !stateModel.isSourceViewMode && rowsBehind && !syncing -> {
                scheduleListSourceParse(stateModel.sourceViewContent, document.sourceViewEditGeneration)
            }
            !syncing -> scheduleSubtitlePreview()
        }
    }

    fun close() {
        sourceViewTransitionJob?.cancel()
        sourceListParseJob?.cancel()
        sourcePreviewController.cancel()
        stateModel.isSourceViewTransitioning = false
    }

    /** Invalidate any worker and any already-posted viewport callbacks before installing another file. */
    private var documentGeneration = 0L
    fun resetDocument() {
        documentGeneration++
        close()
        sourceViewTransitionJob = null
        sourceListParseJob = null
        sourceListHistorySyncPending = false
        sourceHistorySyncPending = false
        sourceViewHasPendingEdits = false
        activeSourceSyncRequest = null
        sourceWaveformSyncController.cancel()
        stateModel.documentState.sourceViewEditGeneration++
        stateModel.documentState.sourceViewEntriesGeneration = stateModel.documentState.sourceViewEditGeneration
        documentViews.source.setDocumentEnabled(true)
        renderer.hideLoading()
    }

    fun bind() {
        documentViews.source.addOnDocumentChangeListener { change ->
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
                val updatedText = documentViews.source.getDocumentText()
                val edit = EditorSourceTextEdit.fromRanges(
                    before = beforeText,
                    after = updatedText,
                    oldStart = change.startOffset,
                    oldEnd = change.oldEndOffset,
                    newStart = change.startOffset,
                    newEnd = change.newEndOffset,
                    lineNumber = change.startLine
                )
                history.recordSource(edit, beforeText)
                stateModel.sourceHistoryTextSnapshot = updatedText
                stateModel.setSourceDocumentContent(updatedText)
                // The current full snapshot was already built above. Reuse it for preview and
                // lifecycle operations instead of rebuilding the whole source document later.
                sourceViewHasPendingEdits = false
                stateModel.documentState.sourceViewEditGeneration++
                // SourceEditorView keeps one editable block per physical line. The history item
                // itself retains only this edit's range.
                updateFormatInfo()
                rows.lines.invalidateLineIndex(change.startLine)
                if (!interruptedDrag && rows.applyBlankSourceLineEdit(beforeText, updatedText, edit)) {
                    scheduleSubtitlePreview()
                    return@addOnDocumentChangeListener
                }
                if (interruptedDrag || rows.lines.requiresFullParse(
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
                val appliedLocally = rows.applySimpleSourceLineChange(
                    change.startLine,
                    change.oldLineCount,
                    change.newLineCount
                )
                val appliedBlockLocally = !appliedLocally && rows.applySourceBlockChange(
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

    /** Parse source edits that change document-wide cue semantics, with an input lock. */
    private fun scheduleSourceViewPreview() {
        if (!stateModel.isSourceViewMode) return
        val request = SourceSyncRequest(
            token = ++nextSourceSyncToken,
            generation = stateModel.documentState.sourceViewEditGeneration
        )
        activeSourceSyncRequest = request
        sourceHistorySyncPending = true
        renderer.showListLoading()
        documentViews.source.setDocumentEnabled(false)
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
        refreshMenu()
    }

    /** Cancel a superseded parse through the same token state machine as other outcomes. */
    fun cancelSourcePreview() {
        val request = activeSourceSyncRequest
        sourcePreviewController.cancel()
        if (request != null) finishSourceSync(request, SourceSyncStatus.CANCELLED)
    }

    /** Apply one state transition for every source-sync completion/lifecycle outcome. */
    private fun finishSourceSync(
        request: SourceSyncRequest?,
        status: SourceSyncStatus
    ) {
        if (request == null || activeSourceSyncRequest?.token != request.token) return
        when (status) {
            SourceSyncStatus.GENERATION_INVALID -> {
                // A newer local edit may already have installed its rows. Otherwise schedule
                // the latest buffer now, or let onStart resume it if the editor is stopped.
                val document = stateModel.documentState
                if (stateModel.isSourceViewMode &&
                    document.sourceViewEntriesGeneration != document.sourceViewEditGeneration
                ) {
                    activeSourceSyncRequest = null
                    if (!stopped) scheduleSourceViewPreview()
                    return
                }
            }
            SourceSyncStatus.CANCELLED -> Unit
            SourceSyncStatus.FAILURE -> {
                sourceViewHasPendingEdits = true
                showShortToast("字幕更新失败，保留上次有效结果")
            }
            SourceSyncStatus.SUCCESS -> Unit
        }
        activeSourceSyncRequest = null
        sourceHistorySyncPending = false
        documentViews.source.setDocumentEnabled(true)
        hideSourceViewLoading()
        refreshMenu()
    }

    /** Release the shared loading mask when a source parse finishes or a view transition wins. */
    private fun hideSourceViewLoading() {
        renderer.hideLoading()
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
            !rows.sourceContainsSubtitleMarker(sourceSnapshot)
        if (canApplyEntries) {
            if (stateModel.currentFormat == SubtitleParser.SubtitleFormat.VTT) {
                stateModel.documentState.documentHeader = parsedDocument.header
                stateModel.documentState.documentFooter = parsedDocument.footer
            }
            if (stateModel.currentFormat == SubtitleParser.SubtitleFormat.LRC) {
                stateModel.documentState.documentLrcVariant = parsedDocument.lrcVariant
            }
            rows.applySourceViewEntries(parsedDocument.entries)
            // Re-evaluate global cue features once this full parse is accepted.
            // Removing an offset/roll-up marker must let later edits stay local.
            rows.lines.prepareDocument(sourceSnapshot, stateModel.currentFormat)
            stateModel.documentState.sourceViewEntriesGeneration = editGeneration
            sourceViewHasPendingEdits = false
        }

        if (stateModel.mediaType == EditorMediaType.VIDEO) {
            subtitlePreviewController.schedule(
                format = stateModel.currentFormat,
                entries = parsedDocument.entries,
                sourceViewMode = true,
                sourceContent = sourceSnapshot,
                debounceMs = 0L
            )
        }
    }

    /** 将波形拖动后的时间字段回写源视图，避免每次 MOVE 都触发逐行重建。 */
    fun applySourceWaveformUpdatedSource(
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
        refreshMenu()
        scheduleSubtitlePreview()
    }

    /**
     * 进入源码视图。
     *
     * 大型字幕不使用淡入淡出：动画期间 RecyclerView、TextView 布局和 mpv 预览会短暂
     * 并存，正是日志中 native heap 峰值与 ANR 的高风险窗口。
     */
    fun enterSourceViewMode(
        preparedSource: SourceEditorView.PreparedDocument? = null,
        preparedPrefix: IntArray? = null,
        preparedNavigation: IntArray? = null,
        onFinished: (() -> Unit)? = null
    ) {
        stateModel.isSourceViewMode = true
        sourceListParseJob?.cancel()
        sourceListParseJob = null
        sourceListHistorySyncPending = false
        sourceWaveformSyncController.cancel()
        sourceViewHasPendingEdits = false
        sourceHistorySyncPending = false
        activeSourceSyncRequest = null
        hideSourceViewLoading()
        documentViews.source.setDocumentEnabled(true)
        stateModel.documentState.sourceViewEditGeneration++
        stateModel.documentState.sourceViewEntriesGeneration = stateModel.documentState.sourceViewEditGeneration
        searchController.clearSourceWorkForTransition()

        // Match LinearLayoutManager's offset origin, including card margins and list padding.
        val list = documentViews.list
        list.stopScroll()
        val manager = list.layoutManager as LinearLayoutManager
        val entry = if (stateModel.currentFormat.isSourceOnly) -1 else manager.findFirstVisibleItemPosition()
        val offset = if (entry < 0) 0 else manager.findViewByPosition(entry)?.let { row ->
            val axis = OrientationHelper.createVerticalHelper(manager)
            // A partially clipped card may be taller than the whole source cue. Keep its
            // first line on screen, using the source editor's unclipped top padding.
            (axis.getDecoratedStart(row) - axis.startAfterPadding).coerceAtLeast(-documentViews.source.paddingTop)
        } ?: 0
        stateModel.sourceViewEntryCount = stateModel.subtitleEntries.size

        documentViews.list.visibility = View.GONE
        documentViews.sourceContainer.visibility = View.GONE

        configureSourceViewEditor(stateModel.sourceViewContent, preparedSource, preparedPrefix, preparedNavigation)

        documentViews.showSource(true)
        searchController.onEditorModeChanged()
        val line = if (entry in stateModel.subtitleEntries.indices) rows.lines.sourceLineForEntry(entry) else 0
        stateModel.savedFirstVisibleItemPosition = line
        stateModel.savedScrollPosition = offset
        documentViews.source.scrollToSubtitleLine(line, offset)
        val generation = documentGeneration
        documentViews.source.post {
            if (generation != documentGeneration || !stateModel.isSourceViewMode) return@post
            onFinished?.invoke()
        }

        refreshMenu()
    }

    fun scrollToWaveformEntry(position: Int) {
        if (position !in stateModel.subtitleEntries.indices) return
        if (!stateModel.isSourceViewMode) {
            (documentViews.list.layoutManager as? LinearLayoutManager)?.scrollToPositionWithOffset(position, 0)
            return
        }
        // Reindexing the selected block during a source edit must not move the user's caret.
        val document = stateModel.documentState
        if (syncing || sourceViewHasPendingEdits ||
            document.sourceViewEntriesGeneration != document.sourceViewEditGeneration) return
        documentViews.source.scrollToSubtitleLine(rows.lines.sourceLineForEntry(position), 0)
    }

    /** 退出源码视图。源行 RecyclerView 已由调用方先禁用，避免它与列表同时编辑。 */
    fun exitSourceViewMode(
        firstVisibleEntry: Int = 0,
        onFinished: (() -> Unit)? = null
    ) {
        stateModel.isSourceViewMode = false
        sourceHistorySyncPending = false
        activeSourceSyncRequest = null
        hideSourceViewLoading()
        documentViews.source.setDocumentEnabled(true)
        searchController.clearSourceWorkForTransition()

        stateModel.savedFirstVisibleItemPosition = firstVisibleEntry
        stateModel.savedScrollPosition = 0

        val generation = documentGeneration
        renderer.submit(
            // Source-view waveform drags update the existing SubtitleEntry objects in place.
            // ListAdapter may therefore see the same object on both sides of DiffUtil and skip
            // rebinding the time fields. Force a row refresh when the list becomes visible so
            // the end-time change (including a cleared/adjacent end time) is shown immediately.
            refreshAll = true,
            updateFormat = false,
            syncWaveform = false,
            schedulePreview = false,
            afterSubmit = {
                if (generation != documentGeneration || stateModel.isSourceViewMode) return@submit
                documentViews.showSource(false)
                documentViews.list.post {
                    if (generation != documentGeneration || stateModel.isSourceViewMode) return@post
                    val layoutManager = documentViews.list.layoutManager as LinearLayoutManager
                    if (stateModel.subtitleEntries.isNotEmpty()) {
                        layoutManager.scrollToPositionWithOffset(
                            firstVisibleEntry.coerceIn(0, stateModel.subtitleEntries.lastIndex),
                            0
                        )
                    }
                    onFinished?.invoke()
                }
            }
        )

        refreshMenu()
    }

    /**
     * 切换源视图模式
     */
    fun toggleSourceView() {
        if (syncing) {
            showShortToast("正在同步，请稍候")
            return
        }
        if (switching) {
            showShortToast("正在切换视图，请稍候")
            return
        }
        if (stateModel.currentFormat.isSourceOnly) {
            showShortToast("${SubtitleFormatPolicy.displayName(stateModel.currentFormat)} 文件使用源码视图编辑")
            return
        }

        stateModel.isSourceViewTransitioning = true
        refreshMenu()
        if (stateModel.isSourceViewMode) {
            // 源视图 → 列表视图：直接切换，解析源视图当前内容
            doExitSourceView()
        } else {
            // 列表视图 → 源视图：把列表修改定点同步到内存中的原始文本
            enterSourceViewFromMemory()
        }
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

                val prepared = if (stateModel.subtitleEntries.size >= 1_000 || freshContent.length >= 100_000) {
                    renderer.showListLoading()
                    val format = stateModel.currentFormat
                    val entryCount = stateModel.subtitleEntries.size
                    val showBlank = stateModel.documentState.showBlankLyrics
                    withContext(Dispatchers.Default) {
                        val source = SourceEditorView.prepareDocumentText(freshContent)
                        ensureActive()
                        val textAt = { i: Int -> source.lines[i].text }
                        val prefix = EditorSourceLineEditController.prepareCuePrefix(format, source.lines.size, textAt, showBlank)
                        val navigation = EditorSourceLineEditController.prepareNavigation(
                            format, source.lines.size, textAt, showBlank, entryCount, prefix
                        )
                        Triple(source, prefix, navigation)
                    }
                } else null

                stateModel.originalFileContent = freshContent
                stateModel.sourceViewContent = freshContent
                stateModel.sourceHistoryTextSnapshot = freshContent
                stateModel.sourceViewNeedsListSync = false
                sourceViewHasPendingEdits = false
                enterSourceViewMode(prepared?.first, prepared?.second, prepared?.third) {
                    sourceViewTransitionJob = null
                    stateModel.isSourceViewTransitioning = false
                    updateFormatInfo()
                    // 用完整源码内容重新建立 mpv 字幕轨。
                    scheduleSubtitlePreview()
                    showShortToast("已切换到源视图")
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                hideSourceViewLoading()
                sourceViewTransitionJob = null
                stateModel.isSourceViewTransitioning = false
                refreshMenu()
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
        val firstLine = (documentViews.source.layoutManager as LinearLayoutManager).findFirstVisibleItemPosition()
        val firstVisibleEntry = rows.lines.entryForSourceLine(firstLine)
        var editedContent = stateModel.sourceViewContent
        // 先禁用源行编辑，再在后台构建字幕条目列表，避免切换期间两套编辑状态并存。
        documentViews.source.setDocumentEnabled(false)
        showShortToast("正在切换到列表视图…")
        sourceViewTransitionJob = lifecycleScope.launch {
            try {
                sourceWaveformSyncController.flushAndJoin()
                editedContent = stateModel.sourceViewContent
                cancelSourcePreview()
                if (stateModel.documentState.sourceViewEntriesGeneration != stateModel.documentState.sourceViewEditGeneration) {
                    val document = stateModel.documentState
                    val appliedDeletion = document.sourceViewEntriesGeneration == document.sourceViewEditGeneration - 1 &&
                        sourceViewCoordinator.applyDeletionLocally(editedContent)
                    if (!appliedDeletion) {
                        // A failed/invalid full source sync may leave the row model behind the
                        // editor text. Deletion-only recovery is insufficient for replacements,
                        // timestamp edits, and malformed-then-repaired cues, so parse the current
                        // source before exposing list view.
                        val parsed = withContext(Dispatchers.Default) {
                            parseSource(editedContent, stateModel.currentFormat)
                        }
                        if (parsed.entries.isEmpty() && rows.sourceContainsSubtitleMarker(editedContent)) {
                            error("字幕内容尚未完整")
                        }
                        if (stateModel.currentFormat == SubtitleParser.SubtitleFormat.VTT) {
                            stateModel.documentState.documentHeader = parsed.header
                            stateModel.documentState.documentFooter = parsed.footer
                        }
                        if (stateModel.currentFormat == SubtitleParser.SubtitleFormat.LRC) {
                            stateModel.documentState.documentLrcVariant = parsed.lrcVariant
                        }
                        rows.applySourceViewEntries(parsed.entries)
                        rows.lines.prepareDocument(editedContent, stateModel.currentFormat)
                        stateModel.documentState.sourceViewEntriesGeneration =
                            stateModel.documentState.sourceViewEditGeneration
                        sourceViewHasPendingEdits = false
                    }
                }
                stateModel.originalFileContent = editedContent
                stateModel.sourceViewContent = editedContent
                stateModel.sourceHistoryTextSnapshot = editedContent
                stateModel.sourceViewNeedsListSync = false
                history.sync()
                exitSourceViewMode(firstVisibleEntry) {
                    documentViews.source.setDocumentEnabled(true)
                    sourceViewTransitionJob = null
                    stateModel.isSourceViewTransitioning = false
                    refreshMenu()
                    updateFormatInfo()
                    // 等源码 Editable、解析临时对象和列表提交完成一个帧周期后，
                    // 再重建 mpv 字幕轨，避免切换瞬间额外复制所有条目。
                    sourcePreviewController.scheduleListPreview { scheduleSubtitlePreview() }
                    showShortToast("已切换到列表视图")
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                configureSourceViewEditor(editedContent)
                documentViews.source.setDocumentEnabled(true)
                sourceViewTransitionJob = null
                stateModel.isSourceViewTransitioning = false
                refreshMenu()
                showShortToast("解析失败：${e.message}")
            }
        }
    }

    /** Reconcile a cross-mode history edit that could not be resolved from one block. */
    private fun scheduleListSourceParse(content: String, generation: Long) {
        if (stateModel.isSourceViewMode || stateModel.sourceViewContent != content) return
        sourceListParseJob?.cancel()
        sourceListHistorySyncPending = true
        refreshMenu()
        val format = stateModel.currentFormat
        sourceListParseJob = lifecycleScope.launch {
            try {
                val document = withContext(Dispatchers.Default) {
                    parseSource(content, format)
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
                    refreshMenu()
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
        if (renderer.deferLargeEdit(document.entries.size) {
                applyParsedListSourceDocument(document, content, generation)
            }) return
        if (stateModel.currentFormat == SubtitleParser.SubtitleFormat.VTT) {
            stateModel.documentState.documentHeader = document.header
            stateModel.documentState.documentFooter = document.footer
        }
        if (stateModel.currentFormat == SubtitleParser.SubtitleFormat.LRC) {
            stateModel.documentState.documentLrcVariant = document.lrcVariant
        }
        rows.applySourceViewEntries(document.entries)
        rows.lines.prepareDocument(content, stateModel.currentFormat)
        stateModel.documentState.sourceViewEntriesGeneration = generation
        stateModel.sourceViewNeedsListSync = false
        history.sync()
        renderer.submit(
            refreshAll = false,
            syncWaveform = false
        )
        scheduleSubtitlePreview(debounceMs = 0L)
    }

    private fun setSourceViewEditorText(
        content: String,
        preserveScroll: Boolean = false,
        changeHint: SourceEditorView.DocumentChange? = null
    ) {
        rows.lines.invalidateLineIndex(changeHint?.startLine ?: 0)
        suppressSourceViewChanges = true
        try {
            documentViews.source.setDocumentText(content, preserveScroll, changeHint)
        } finally {
            suppressSourceViewChanges = false
        }
    }

    fun configureSourceViewEditor(
        content: String,
        preparedSource: SourceEditorView.PreparedDocument? = null,
        preparedPrefix: IntArray? = null,
        preparedNavigation: IntArray? = null
    ) {
        if (preparedSource == null) setSourceViewEditorText(content)
        else {
            rows.lines.invalidateLineIndex()
            suppressSourceViewChanges = true
            try {
                documentViews.source.setPreparedDocumentText(preparedSource)
            } finally {
                suppressSourceViewChanges = false
            }
        }
        rows.lines.prepareDocument(content, stateModel.currentFormat, preparedPrefix, preparedNavigation)
        stateModel.sourceHistoryTextSnapshot = content
        documentViews.source.setDocumentEnabled(true)
    }

    /** 搜索替换写回源码后，只重建差异涉及的字幕块。 */
    fun replaceSourceViewContent(content: String) {
        val before = stateModel.sourceHistoryTextSnapshot
        val edit = EditorSourceTextEdit.between(before, content)
        history.recordSource(edit, before)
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

    fun snapshotSourceViewContentIfNeeded(): String {
        if (!stateModel.isSourceViewMode || !sourceViewHasPendingEdits) return stateModel.sourceViewContent
        val snapshot = documentViews.source.getDocumentText()
        stateModel.originalFileContent = snapshot
        stateModel.sourceViewContent = snapshot
        stateModel.sourceHistoryTextSnapshot = snapshot
        sourceViewHasPendingEdits = false
        return snapshot
    }


    fun applySourceHistoryOperation(
        operation: EditorEditHistory.Operation,
        undo: Boolean
    ) {
        val source = operation as? EditorEditHistory.Operation.SourceChange ?: return
        val targetText = source.edit.applyTo(stateModel.sourceViewContent, undo)
        applySourceHistoryText(targetText, sourceEdit = source.edit, undo = undo)
    }

    fun applyListHistoryResult(
        result: EditorHistoryCommandResult,
        operation: EditorEditHistory.Operation.ListChange,
        undo: Boolean
    ) {
        val updatedSource = result.sourceText ?: stateModel.sourceViewContent
        if (operation.isSelectionOnly()) {
            renderer.bindSelection(result.selectedIds)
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
            renderer.syncHistoryWaveform(result)
            stateModel.documentState.sourceViewEntriesGeneration =
                stateModel.documentState.sourceViewEditGeneration
            updateFormatInfo()
            playbackController.invalidateHighlightCache()
            searchController.onDocumentChanged()
            // History already installed the target entries locally. Refresh the video track
            // with those entries; waiting for a source parse here leaves the old subtitle track
            // visible even though the editor has been reverted.
            scheduleSubtitlePreview(debounceMs = 0L)
            return
        }

        renderer.renderHistory(result)
    }

    private fun applySourceHistoryText(targetText: String, sourceEdit: EditorSourceTextEdit, undo: Boolean) {
        val previousText = stateModel.sourceViewContent
        stateModel.originalFileContent = targetText
        stateModel.sourceViewContent = targetText
        stateModel.sourceHistoryTextSnapshot = targetText
        stateModel.hasUnsavedChanges = true
        val doc = stateModel.documentState
        doc.updateVttMetadataForSourceEdit(targetText, sourceEdit.lineNumber)
        doc.sourceViewEditGeneration++
        if (stateModel.isSourceViewMode) {
            sourceWaveformSyncController.cancel()
            cancelSourcePreview()
            sourceViewHasPendingEdits = false
            setSourceViewEditorText(
                targetText, preserveScroll = true,
                changeHint = sourceEditToDocumentChange(sourceEdit, undo)
            )
            if (applySourceHistoryEditLocally(sourceEdit, undo, previousText, targetText)) {
                sourceHistorySyncPending = false
                scheduleSubtitlePreview(0L)
            } else {
                scheduleSourceViewPreview()
            }
            updateFormatInfo()
            return
        }

        // In list mode the hidden source view still contains the previous text. Resolve
        // against the target buffer or schedule a parse before refreshing the media track.
        val selectedIds = selectedSubtitleIds()
        if (applySourceHistoryEditLocally(sourceEdit, undo, previousText, targetText)) {
            doc.sourceViewEntriesGeneration = doc.sourceViewEditGeneration
            stateModel.sourceViewNeedsListSync = false
            renderer.submit(selectedStableIds = selectedIds, syncWaveform = false)
            scheduleSubtitlePreview(0L)
        } else {
            scheduleListSourceParse(targetText, doc.sourceViewEditGeneration)
        }
    }

    private fun applySourceHistoryEditLocally(
        edit: EditorSourceTextEdit, undo: Boolean, before: String, after: String
    ): Boolean {
        if (rows.applyBlankSourceLineEdit(before, after, edit, undo)) return true
        val change = sourceEditToDocumentChange(edit, undo)
        if (!stateModel.isSourceViewMode) rows.lines.invalidateLineIndex(change.startLine)
        if (rows.lines.requiresFullParse(before, after, stateModel.currentFormat,
                change.startOffset, change.oldEndOffset, change.newEndOffset)
        ) return false
        return (stateModel.isSourceViewMode && rows.applySimpleSourceLineChange(
            change.startLine, change.oldLineCount, change.newLineCount
        )) || rows.applySourceBlockChange(
            before, after, change.startLine, change.oldLineCount, change.newLineCount,
            edit.startOffset, edit.startOffset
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
}
