package com.subtitleedit.editor

import android.app.Activity
import com.subtitleedit.EditorCommand
import com.subtitleedit.EditorViewModel
import com.subtitleedit.R
import com.subtitleedit.adapter.SubtitleAdapter
import com.subtitleedit.adapter.TranslationPreviewItem
import com.subtitleedit.editor.ui.editorMergeGap
import com.subtitleedit.editor.ui.editorOffset
import com.subtitleedit.model.SubtitleEntry
import com.subtitleedit.util.CutPasteController
import com.subtitleedit.util.SettingsManager
import com.subtitleedit.util.SubtitleTextSplitOps

/** Row actions resolve the current selection and clipboard before submitting an edit. */
internal class EditorRowActions(
    private val activity: Activity,
    private val stateModel: EditorViewModel,
    private val subtitleAdapter: SubtitleAdapter,
    private val renderer: EditorListRenderer,
    private val edits: EditorEditCoordinator,
    private val confirmation: EditorConfirmationDialogController,
    private val textPreviewDialog: EditorTextPreviewDialog,
    private val playbackController: EditorPlaybackController,
    private val selectedSubtitleIds: () -> Set<Long>,
    private val requireSelectedEntries: (String) -> List<Pair<SubtitleEntry, Int>>?,
    private val finishWaveformEdits: () -> Unit,
    private val showShortToast: (String) -> Unit
) {
    private val cutPasteController = CutPasteController()
    private val listOperationsController = EditorListOperationsController()

    fun clearCut() = cutPasteController.clear()

    fun extendSubtitleToAdjacent(positions: Set<Int>, towardPrevious: Boolean) {
        if (renderer.deferLargeEdit(stateModel.subtitleEntries.size) {
                extendSubtitleToAdjacent(positions, towardPrevious)
            }) return
        if (!edits.ensureListMode()) return
        val change = edits.commitListEdit(
            EditorCommand.ExtendToAdjacent(positions, towardPrevious)
        )
        if (change == null) {
            showShortToast("没有可延伸的字幕")
            return
        }
        renderer.render(change)
        showShortToast(
            if (positions.size > 1) "已延伸 ${change.result.changedPositions.size} 行字幕"
            else if (towardPrevious) "已向前延伸至上一行" else "已向后延伸至下一行"
        )
    }

    fun mergeSubtitlePositions(positions: List<Int>) {
        if (renderer.deferLargeEdit(stateModel.subtitleEntries.size) { mergeSubtitlePositions(positions) }) return
        if (!edits.ensureListMode()) return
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
        val change = edits.commitListEdit(
            EditorCommand.Merge(sortedPositions), selectedSubtitleIds() - mergedEntryIds
        )
        if (change == null) {
            showShortToast("没有可合并的字幕")
            return
        }
        cutPasteController.clear()
        renderer.render(change)
        showShortToast("已合并 ${sortedPositions.size} 行字幕")
    }

    /**
     * 复制单个字幕（长按的字幕）
     */
    fun copySingle(position: Int) {
        if (stateModel.isSourceViewMode) return

        stateModel.clipboardTexts = listOperationsController.copySingle(
            stateModel.subtitleEntries, position, cutPasteController, cut = false
        ) ?: return
        showShortToast("已复制")
    }

    /**
     * 剪切单个字幕（长按的字幕）
     */
    fun cutSingle(position: Int) {
        if (stateModel.isSourceViewMode) return

        stateModel.clipboardTexts = listOperationsController.copySingle(
            stateModel.subtitleEntries, position, cutPasteController, cut = true
        ) ?: return
        showShortToast("已剪切")
    }

    /**
     * 剪切选中的字幕
     */
    fun cutSelected() {
        if (!edits.ensureListMode()) return

        val selectedEntries = requireSelectedEntries("请先选择要剪切的字幕") ?: return

        stateModel.clipboardTexts = listOperationsController.cut(
            stateModel.subtitleEntries, selectedEntries.map { it.second }, cutPasteController
        ).texts
        showShortToast("已剪切 ${stateModel.clipboardTexts.size} 项")
    }

    /** Delete the cut rows only after the target has been checked and anchored. */
    private fun performCutDelete(): Boolean {
        if (!cutPasteController.hasPendingCut()) return true

        val deletedIndices = listOperationsController.pendingDeletion(stateModel.subtitleEntries, cutPasteController)
        if (deletedIndices.isNotEmpty()) {
            val change = edits.commitListEdit(EditorCommand.Delete(deletedIndices)) ?: return false
            renderer.syncAfterDelete(deletedIndices, change)
        }
        cutPasteController.clear()
        return true
    }

    /**
     * 粘贴到指定位置（单行替换）
     */
    fun pasteToPosition(position: Int) {
        if (renderer.deferLargeEdit(stateModel.subtitleEntries.size) { pasteToPosition(position) }) return
        if (!edits.ensureListMode()) return

        if (!ensureClipboardNotEmpty()) return

        if (position >= 0 && position < stateModel.subtitleEntries.size) {
            val anchor = listOperationsController.anchor(
                stateModel.subtitleEntries, position, after = false, cuts = cutPasteController
            )
            if (!performCutDelete()) return
            val change = edits.commitListEdit(
                listOperationsController.pasteCommand(anchor, stateModel.subtitleEntries.size, stateModel.clipboardTexts)
            ) ?: return
            renderer.render(change)
            if (change.result.structureChanged) {
                showShortToast("已粘贴 ${stateModel.clipboardTexts.size} 项")
            } else {
                showShortToast("已粘贴")
            }
        }
    }

    /**
     * 删除单个字幕（长按的字幕）
     */
    fun deleteSingleSubtitle(position: Int) {
        if (!edits.ensureListMode()) return

        if (position !in stateModel.subtitleEntries.indices) return
        confirmation.showDelete("确定要删除此字幕吗？") {
            deleteSingleSubtitleConfirmed(position)
        }
    }

    private fun deleteSingleSubtitleConfirmed(position: Int) {
        if (renderer.deferLargeEdit(stateModel.subtitleEntries.size) { deleteSingleSubtitleConfirmed(position) }) return
        val change = edits.commitListEdit(EditorCommand.Delete(setOf(position))) ?: return
        renderer.syncAfterDelete(setOf(position), change)
        showShortToast("已删除")
    }

    /**
     * 插入字幕到指定位置
     */
    fun insertSubtitle(
        after: Boolean,
        refPosition: Int,
        pasteAfterInsert: Boolean = false
    ) {
        if (renderer.deferLargeEdit(stateModel.subtitleEntries.size) {
                insertSubtitle(after, refPosition, pasteAfterInsert)
            }) return
        if (!edits.ensureListMode()) return
        if (refPosition !in stateModel.subtitleEntries.indices) return
        if (pasteAfterInsert && !ensureClipboardNotEmpty()) return

        val anchor = listOperationsController.anchor(
            stateModel.subtitleEntries, refPosition, after, cutPasteController.takeIf { pasteAfterInsert }
        )
        if (pasteAfterInsert && !performCutDelete()) return
        val change = edits.commitListEdit(
            listOperationsController.insertCommand(
                stateModel.subtitleEntries, anchor, after, stateModel.clipboardTexts.takeIf { pasteAfterInsert },
                durationMs = SettingsManager.getInstance(activity).editorGeneral.insertDurationMs.toLong()
            )
        ) ?: return
        renderer.render(change)
        val message = if (pasteAfterInsert) {
            "已${if (after) "向后" else "向前"}粘贴 ${stateModel.clipboardTexts.size} 项"
        } else {
            "已插入新字幕"
        }
        showShortToast(message)
    }

    fun insertSubtitleFromTimestamp(startMs: Long, endMs: Long) {
        finishWaveformEdits()
        val command = listOperationsController.timestampInsert(stateModel.subtitleEntries, startMs, endMs) ?: return
        if (stateModel.currentFormat.isSourceOnly) {
            showShortToast("当前格式不支持打轴插入")
            return
        }

        val change = edits.commitListEdit(command, allowSourceMode = true) ?: return
        renderer.render(change)
        showShortToast("已插入新字幕")
    }

    /**
     * 显示针对选中字幕的时间偏移对话框
     */
    fun showOffsetDialogForSelection() {
        if (!edits.ensureListMode()) return
        activity.editorOffset("时间偏移 (只对勾选字幕)") { totalOffset ->
            applyOffsetToSelection(totalOffset)
        }
    }

    /**
     * 对选中的字幕应用时间偏移
     */
    private fun applyOffsetToSelection(offsetMs: Long) {
        if (renderer.deferLargeEdit(stateModel.subtitleEntries.size) { applyOffsetToSelection(offsetMs) }) return
        if (!edits.ensureListMode()) return

        val selectedEntries = requireSelectedEntries("没有选中的字幕") ?: return

        val change = edits.commitListEdit(EditorCommand.ApplyOffset(selectedEntries.map { it.second }.toSet(), offsetMs))
            ?: return
        renderer.render(change)
        showShortToast("已对选中项应用 ${offsetMs}ms 偏移")
    }

    /**
     * 复制选中的字幕（支持多行）
     */
    fun copySelected() {
        if (!edits.ensureListMode()) return

        val selectedEntries = requireSelectedEntries("请先选择要复制的字幕") ?: return

        stateModel.clipboardTexts = listOperationsController.copy(stateModel.subtitleEntries, selectedEntries.map { it.second })
        cutPasteController.clear()
        showShortToast("已复制 ${stateModel.clipboardTexts.size} 项")
    }

    /**
     * 粘贴到选中的位置
     */
    fun pasteToSelected() {
        if (renderer.deferLargeEdit(stateModel.subtitleEntries.size, ::pasteToSelected)) return
        if (!edits.ensureListMode()) return

        if (!ensureClipboardNotEmpty()) return

        val selectedEntries = requireSelectedEntries("请先选择要粘贴到的字幕") ?: return

        val selectedPositionsBeforeCut = selectedEntries.map { it.second }.sorted()
        if (stateModel.clipboardTexts.size < selectedPositionsBeforeCut.size) {
            showShortToast("剪贴板行数不足：剪贴板 ${stateModel.clipboardTexts.size} 行，当前选中 ${selectedPositionsBeforeCut.size} 行")
            return
        }
        val selectedPositions = listOperationsController.pasteTargets(
            selectedPositionsBeforeCut, cutPasteController
        ) ?: run {
            showShortToast("剪切来源不能同时作为粘贴目标")
            return
        }
        if (!performCutDelete()) return

        if (selectedPositions.isEmpty()) {
            showShortToast("没有可粘贴到的目标位置")
            return
        }

        val change = edits.commitListEdit(EditorCommand.PasteToSelection(selectedPositions, stateModel.clipboardTexts))
            ?: return
        renderer.render(change)
        showShortToast("已粘贴 ${stateModel.clipboardTexts.size} 项")
    }

    fun showOffsetDialog(longClickPos: Int = -1) {
        if (!edits.ensureListMode()) return
        activity.editorOffset("时间偏移") { totalOffset ->
            applyOffset(totalOffset, longClickPos)
        }
    }

    fun showMergeSubtitlesDialog() {
        if (!edits.ensureListMode()) return
        if (stateModel.subtitleEntries.size < 2) {
            showShortToast(activity.getString(R.string.merge_subtitles_requires_entries))
            return
        }

        activity.editorMergeGap(::mergeSubtitles)
    }

    private fun mergeSubtitles(maxGapMs: Long) {
        val groups = EditorMergeController.groups(stateModel.subtitleEntries, maxGapMs)
        val previewItems = EditorMergeController.preview(groups)
        if (previewItems.isEmpty()) {
            showShortToast(activity.getString(R.string.merge_subtitles_no_match))
            return
        }
        textPreviewDialog.show(
            title = "字幕桥接预览",
            editTitle = "编辑桥接后的文本",
            previewItems = previewItems,
            onApply = { appliedItems ->
                applyMergedPreview(groups, appliedItems)
            }
        )
    }

    fun applyMergedPreview(
        groups: List<EditorMergeController.Group>,
        appliedItems: List<TranslationPreviewItem>
    ) {
        if (appliedItems.isNotEmpty() && renderer.deferLargeEdit(stateModel.subtitleEntries.size) {
                applyMergedPreview(groups, appliedItems)
            }) return
        if (appliedItems.isEmpty()) {
            showShortToast("未应用字幕桥接结果")
            return
        }

        val current = stateModel.subtitleEntries
        if (groups.sumOf { it.entries.size } != current.size || groups.any { group ->
                group.entries.indices.any { current[group.startPosition + it].stableId != group.entries[it].stableId }
            }) {
            showShortToast("字幕已变化，请重新桥接")
            return
        }
        val result = EditorMergeController.apply(groups, appliedItems)
        val removedCount = stateModel.subtitleEntries.size - result.entries.size
        cutPasteController.clear()
        val change = edits.commitListEdit(
            EditorCommand.ReplaceEntries(result.entries), selectedSubtitleIds() - result.replacedIds
        ) ?: return
        renderer.render(change)
        showShortToast(activity.getString(R.string.merge_subtitles_result, removedCount))
    }

    private fun applyOffset(offsetMs: Long, longClickPos: Int = -1) {
        if (renderer.deferLargeEdit(stateModel.subtitleEntries.size) { applyOffset(offsetMs, longClickPos) }) return
        if (!edits.ensureListMode()) return

        val targets = listOperationsController.offsetTargets(
            stateModel.subtitleEntries.size, longClickPos, subtitleAdapter::getSelectedPositions
        )
        val change = edits.commitListEdit(EditorCommand.ApplyOffset(targets, offsetMs)) ?: return
        renderer.render(change)
        showShortToast("已应用 ${offsetMs}ms 偏移")
    }

    fun deleteSelectedSubtitles() {
        if (!edits.ensureListMode()) return

        val selectedEntries = requireSelectedEntries("请先选择要删除的字幕") ?: return

        confirmation.showDelete("确定要删除选中的字幕吗？") { deleteSelectedSubtitlesConfirmed(selectedEntries) }
    }

    private fun deleteSelectedSubtitlesConfirmed(selectedEntries: List<Pair<SubtitleEntry, Int>>) {
        if (renderer.deferLargeEdit(stateModel.subtitleEntries.size) { deleteSelectedSubtitlesConfirmed(selectedEntries) }) return
        val deletedIndices = selectedEntries.map { it.second }.toSet()
        val change = edits.commitListEdit(EditorCommand.Delete(deletedIndices)) ?: return
        renderer.syncAfterDelete(deletedIndices, change)
        showShortToast("已删除 ${selectedEntries.size} 条字幕")
    }

    /**
     * 取消所有选择的字幕
     */
    fun cancelSelection() {
        if (renderer.deferLargeEdit(stateModel.subtitleEntries.size, ::cancelSelection)) return
        if (!edits.ensureListMode()) return

        subtitleAdapter.clearSelection()
        edits.recordSelection()
    }

    fun selectAllSubtitles() {
        if (renderer.deferLargeEdit(stateModel.subtitleEntries.size, ::selectAllSubtitles)) return
        if (!edits.ensureListMode() || stateModel.subtitleEntries.isEmpty()) return

        if (subtitleAdapter.getSelectedCount() == stateModel.subtitleEntries.size) {
            subtitleAdapter.setAllSelection(false)
        } else {
            subtitleAdapter.setAllSelection(true)
        }
        edits.recordSelection()
    }

    fun selectRangeBetweenSelectedSubtitles() {
        if (renderer.deferLargeEdit(stateModel.subtitleEntries.size, ::selectRangeBetweenSelectedSubtitles)) return
        if (!edits.ensureListMode()) return

        val selectedPositions = subtitleAdapter.getSelectedPositions()
        if (selectedPositions.size < 2) {
            showShortToast("请先选择至少两行字幕")
            return
        }

        val rangeSet = listOperationsController.expandedSelection(selectedPositions) ?: return

        subtitleAdapter.setSelectionByIndices(rangeSet)
        edits.recordSelection()
    }

    fun ensureClipboardNotEmpty(): Boolean {
        if (stateModel.clipboardTexts.isNotEmpty()) return true
        showShortToast("剪贴板为空，请先复制")
        return false
    }

    fun splitSubtitleAtPlaybackHead() {
        if (renderer.deferLargeEdit(stateModel.subtitleEntries.size) { splitSubtitleAtPlaybackHead() }) return
        if (!edits.ensureListMode()) return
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
            activity,
            entry.text,
            (playhead - entry.startTime).toFloat() / duration.toFloat()
        )
        val splitEntryId = entry.stableId
        val change = edits.commitListEdit(
            EditorCommand.Split(position, playhead, split.left, split.right),
            selectedSubtitleIds() - splitEntryId
        ) ?: return
        renderer.render(change)
        showShortToast("已拆分字幕")
    }

}
