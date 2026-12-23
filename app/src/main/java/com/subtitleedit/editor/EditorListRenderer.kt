package com.subtitleedit.editor

import android.app.Activity
import android.view.View
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.core.view.doOnPreDraw
import com.subtitleedit.EditorDocumentOperations
import com.subtitleedit.EditorHistoryCommandResult
import com.subtitleedit.EditorListChange
import com.subtitleedit.EditorViewModel
import com.subtitleedit.adapter.SubtitleAdapter
import com.subtitleedit.model.SubtitleEntry

/** Renders committed edits, source ranges and history without writing another undo record. */
internal class EditorListRenderer(
    private val activity: Activity,
    private val stateModel: EditorViewModel,
    private val documentViews: EditorDocumentViews,
    private val subtitleAdapter: SubtitleAdapter,
    private val playbackController: EditorPlaybackController,
    private val waveformController: EditorWaveformController,
    private val searchController: EditorSearchController,
    selectedIds: () -> Set<Long>,
    refreshMenu: () -> Unit,
    private val updateFormatInfo: () -> Unit,
    private val schedulePreviewAfter: (Long) -> Unit,
    private val showShortToast: (String) -> Unit
) {
    private val listPresentationController = EditorListPresentationController(
        { subtitleAdapter }, { stateModel.subtitleEntries }, selectedIds, refreshMenu
    )
    private var pendingListIndexRefreshStart: Int? = null
    private var listRenderVersion = 0L
    private var runningDeferredListEdit = false
    private var documentGeneration = 0L

    fun cancelDeferredEdits() {
        documentGeneration++
        listRenderVersion++
        pendingListIndexRefreshStart = null
    }

    var loading by mutableStateOf(false)
        private set

    fun prepareDocumentReplacement() =
        listPresentationController.prepareDocumentReplacement(LARGE_LIST_LOADING_THRESHOLD)

    fun invalidateNumbersFrom(start: Int) {
        pendingListIndexRefreshStart = minOf(pendingListIndexRefreshStart ?: start, start)
    }

    fun bindSelection(ids: Set<Long>) = listPresentationController.bindSelection(ids)

    fun hideLoading() {
        loading = false
    }

    /** The model already committed source, history, dirty state and its snapshot. */
    fun render(
        change: EditorListChange,
        includeNeighbors: Boolean = true
    ) {
        if (change.result.structureChanged) {
            val first = change.ranges.minOfOrNull { it.start } ?: 0
            invalidateNumbersFrom(first)
            submit(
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
            )
        }
    }

    fun notifyEntriesChanged(
        positions: Iterable<Int>,
        includeNeighbors: Boolean = true,
        syncWaveform: Boolean = true,
    ) {
        val positionList = positions.toList()
        val renderVersion = if (positionList.size > BULK_NOTIFY_THRESHOLD &&
            stateModel.subtitleEntries.size >= LARGE_LIST_LOADING_THRESHOLD
        ) {
            showListLoading()
            ++listRenderVersion
        } else null
        listPresentationController.notifyPositions(positionList, includeNeighbors)
        if (syncWaveform) syncWaveformSubtitles(changedPositions = positionList)
        playbackController.invalidateHighlightCache()
        searchController.onDocumentChanged(positionList)
        schedulePreviewAfter(300L)
        renderVersion?.let(::hideListLoadingAfterRender)
    }

    fun syncWaveformSubtitles(
        preserveSelection: Boolean = false,
        changedPositions: Iterable<Int>? = null
    ) {
        if (!stateModel.mediaType.hasPlayableMedia) return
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

    fun syncWaveformSubtitleRange(
        startIndex: Int,
        removedCount: Int,
        inserted: List<SubtitleEntry>
    ) {
        if (!waveformController.replaceSubtitleRange(startIndex, removedCount, inserted)) {
            syncWaveformSubtitles()
        }
    }

    fun showListLoading() {
        loading = true
    }

    private fun hideListLoadingAfterRender(version: Long) {
        if (!loading || version != listRenderVersion) return
        val renderView = if (documentViews.list.visibility == View.VISIBLE) {
            documentViews.list
        } else {
            activity.window.decorView
        }
        renderView.doOnPreDraw {
            if (version == listRenderVersion) {
                loading = false
            }
        }
        renderView.invalidate()
    }

    /** Let the loading overlay draw before a large synchronous model update starts. */
    fun deferLargeEdit(entryCount: Int, action: () -> Unit): Boolean {
        if (entryCount < LARGE_LIST_LOADING_THRESHOLD || runningDeferredListEdit || loading) {
            return false
        }
        val generation = documentGeneration
        showListLoading()
        activity.window.decorView.doOnPreDraw {
            activity.window.decorView.post {
                if (generation != documentGeneration || activity.isFinishing || activity.isDestroyed) return@post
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

    fun submit(
        refreshAll: Boolean = false,
        selectedIndices: Set<Int>? = null,
        selectedStableIds: Set<Long>? = null,
        clearSelection: Boolean = false,
        updateFormat: Boolean = true,
        syncWaveform: Boolean = true,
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
        playbackController.invalidateHighlightCache()
        searchController.onDocumentChanged()
        if (schedulePreview) schedulePreviewAfter(300L)
    }

    /**
     * 删除字幕后同步状态（保持未删除项的选中状态）
     * @param deletedIndices 被删除的索引集合（删除前的索引）
     */
    fun syncAfterDelete(
        deletedIndices: Set<Int>,
        change: EditorListChange
    ) {
        submit(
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

    fun renumberEntries(force: Boolean = false) {
        val currentCount = stateModel.subtitleEntries.size
        if (!force && currentCount == stateModel.lastIndexedEntryCount) return
        EditorDocumentOperations.renumber(stateModel.subtitleEntries)
        stateModel.lastIndexedEntryCount = currentCount
    }

    fun renderHistory(result: EditorHistoryCommandResult) {
        if (subtitleAdapter.itemCount != result.entries.size || result.structureChanged) {
            val first = result.ranges.minOfOrNull { it.start } ?: 0
            invalidateNumbersFrom(first)
            submit(
                refreshAll = false,
                selectedStableIds = result.selectedIds,
                syncWaveform = false,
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
            playbackController.invalidateHighlightCache()
            searchController.onDocumentChanged(result.updatedPositions.toList())
        }
        syncHistoryWaveform(result)
        schedulePreviewAfter(0L)
    }

    fun syncHistoryWaveform(result: EditorHistoryCommandResult) {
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

    private companion object {
        const val BULK_NOTIFY_THRESHOLD = 200
        const val LARGE_LIST_LOADING_THRESHOLD = 1_000
    }
}
