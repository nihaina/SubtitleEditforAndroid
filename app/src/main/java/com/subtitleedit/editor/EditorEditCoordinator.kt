package com.subtitleedit.editor

import com.subtitleedit.EditorCommand
import com.subtitleedit.EditorCommandResult
import com.subtitleedit.EditorEntryEdit
import com.subtitleedit.EditorListChange
import com.subtitleedit.EditorViewModel
import com.subtitleedit.EditorVttEdit
import com.subtitleedit.adapter.TranslationPreviewItem
import com.subtitleedit.util.SubtitleCoordinate
import com.subtitleedit.util.SubtitleFormattingTagOps
import com.subtitleedit.util.SubtitleParser
import com.subtitleedit.util.SubtitleStyleOps

/** The single UI entry point for edits. ViewModel sessions commit, then the renderer consumes their deltas. */
internal class EditorEditCoordinator(
    private val stateModel: EditorViewModel,
    private val source: EditorSourceSession,
    private val renderer: EditorListRenderer,
    private val history: EditorHistoryCoordinator,
    private val searchController: EditorSearchController,
    private val selectedSubtitleIds: () -> Set<Long>,
    private val finishWaveformEdits: () -> Unit,
    private val refreshMenu: () -> Unit,
    private val updateFormatInfo: () -> Unit,
    private val scheduleSubtitlePreview: () -> Unit,
    private val showShortToast: (String) -> Unit
) {
    private var replayingHistory = false

    fun ensureListMode(): Boolean {
        if (!stateModel.isSourceViewMode) return true
        showShortToast("源视图模式下不支持此操作")
        return false
    }

    fun recordSelection() {
        if (replayingHistory || stateModel.isSourceViewMode) return
        stateModel.recordSelection(selectedSubtitleIds())
        refreshMenu()
    }

    fun undo() = moveHistory(undo = true)
    fun redo() = moveHistory(undo = false)

    private fun moveHistory(undo: Boolean) {
        finishWaveformEdits()
        if (source.syncing || source.switching) {
            showShortToast("正在同步，请稍候")
            return
        }
        if (renderer.deferLargeEdit(stateModel.subtitleEntries.size) { moveHistory(undo) }) return
        replayingHistory = true
        try {
            if (undo) history.undo() else history.redo()
        } catch (error: Exception) {
            val action = if (undo) "撤回" else "恢复"
            showShortToast(action + "失败：" + (error.message ?: "文档已变化"))
        } finally {
            replayingHistory = false
            refreshMenu()
        }
    }

    fun commitSingleEdit(edit: EditorEntryEdit): Boolean {
        finishWaveformEdits()
        if (source.syncing || source.switching) {
            showShortToast("正在同步，请稍候")
            return false
        }
        val selection = selectedSubtitleIds()
        val change = stateModel.commitSingleEdit(edit, selection) ?: return false
        // Source, history, dirty state and the document snapshot have already
        // committed. This consumer only refreshes existing view/cache paths.
        renderer.notifyEntriesChanged(listOf(change.position))
        refreshMenu()
        return true
    }

    fun commitListEdit(
        command: EditorCommand,
        selectedAfter: Set<Long>? = null,
        allowSourceMode: Boolean = false
    ): EditorListChange? {
        finishWaveformEdits()
        if (!readyForEdit()) return null
        val selection = selectedSubtitleIds()
        val beforeSource = stateModel.sourceViewContent
        val change = stateModel.commitListEdit(command, selection, selectedAfter ?: selection, allowSourceMode)
            ?: return null
        if (stateModel.isSourceViewMode) {
            source.applySourceWaveformUpdatedSource(
                stateModel.sourceViewContent,
                EditorSourceTextEdit.between(beforeSource, stateModel.sourceViewContent)
            )
        }
        refreshMenu()
        return change
    }

    fun applyVttDocumentChanges(edit: EditorVttEdit): EditorCommandResult? {
        if (!prepareFormatEdit()) return null
        val result = stateModel.applyVttEdit(edit, selectedSubtitleIds())
        renderFormatChange(result)
        return result
    }

    private fun prepareFormatEdit(): Boolean {
        finishWaveformEdits()
        return readyForEdit() && ensureListMode()
    }

    private fun readyForEdit(): Boolean {
        if (source.syncing || source.switching || source.sourceViewHasPendingEdits) {
            showShortToast("正在同步，请稍候")
            return false
        }
        return true
    }

    private fun renderFormatChange(result: EditorCommandResult) {
        if (result.changedPositions.isNotEmpty()) renderer.notifyEntriesChanged(result.changedPositions)
        if (result.changedPositions.isNotEmpty() || result.documentMetadataChanged) {
            if (result.documentMetadataChanged) updateFormatInfo()
            refreshMenu()
            if (result.changedPositions.isEmpty()) {
                searchController.onDocumentChanged()
                scheduleSubtitlePreview()
            }
        }
    }

    fun removeFormattingTags(positions: Set<Int>, kind: SubtitleFormattingTagOps.Kind) {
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
        val updates = EditorFormattingController.removeTags(stateModel.subtitleEntries, positions, kind)
        if (updates.isEmpty()) {
            showShortToast("没有可删除的格式化标签")
            return
        }
        val change = commitListEdit(
            EditorCommand.UpdateTexts(updates, removeBlankEntries = false)
        ) ?: return
        renderer.render(change)
        showShortToast("已删除格式化标签")
    }

    fun toggleSubtitleStyle(positions: Set<Int>, style: SubtitleStyleOps.Style) {
        if (renderer.deferLargeEdit(stateModel.subtitleEntries.size) {
                toggleSubtitleStyle(positions, style)
            }) return
        if (!ensureListMode()) return
        val updates = EditorFormattingController.toggle(stateModel.subtitleEntries, positions, style)
        if (updates.isEmpty()) return
        commitListEdit(EditorCommand.UpdateTexts(updates, removeBlankEntries = false))
            ?.let(renderer::render)
    }

    fun applySubtitleColor(positions: Set<Int>, color: Int) {
        if (renderer.deferLargeEdit(stateModel.subtitleEntries.size) {
                applySubtitleColor(positions, color)
            }) return
        if (!prepareFormatEdit()) return
        renderFormatChange(stateModel.applySubtitleColor(positions, color, selectedSubtitleIds()))
    }

    fun applySubtitleFont(positions: Set<Int>, fontName: String) {
        if (renderer.deferLargeEdit(stateModel.subtitleEntries.size) {
                applySubtitleFont(positions, fontName)
            }) return
        if (!ensureListMode() || fontName.isBlank()) return
        val updates = EditorFormattingController.font(
            stateModel.subtitleEntries, positions, fontName, stateModel.currentFormat
        )
        if (updates.isEmpty()) return
        commitListEdit(EditorCommand.UpdateTexts(updates, removeBlankEntries = false))
            ?.let(renderer::render)
    }

    fun applySubtitleAlignmentAndCoordinate(
        positions: Set<Int>,
        alignment: Int?,
        coordinate: SubtitleCoordinate?
    ) {
        if (renderer.deferLargeEdit(stateModel.subtitleEntries.size) {
                applySubtitleAlignmentAndCoordinate(positions, alignment, coordinate)
            }) return
        if (!ensureListMode()) return
        if (stateModel.currentFormat == SubtitleParser.SubtitleFormat.VTT) {
            applyVttDocumentChanges(EditorVttEdit.Placement(positions, alignment, coordinate))
            return
        }
        val updates = EditorFormattingController.placement(
            stateModel.subtitleEntries, positions, alignment, coordinate
        )
        if (updates.isEmpty()) return
        commitListEdit(EditorCommand.UpdateTexts(updates, removeBlankEntries = false))
            ?.let(renderer::render)
    }

    /** 把预览对话框中勾选应用的文本写回字幕列表。 */
    fun applyPreviewTexts(appliedItems: List<TranslationPreviewItem>, actionName: String) {
        if (renderer.deferLargeEdit(stateModel.subtitleEntries.size) {
                applyPreviewTexts(appliedItems, actionName)
            }) return
        if (appliedItems.isNotEmpty()) {
            if (!appliedItems.all { it.matchesSource(stateModel.subtitleEntries) }) {
                showShortToast("字幕已变化，请重新$actionName")
                return
            }
            val change = commitListEdit(EditorCommand.UpdateTexts(
                appliedItems.map { it.entryPosition to it.translatedText }, removeBlankEntries = false
            )) ?: return
            renderer.render(change, includeNeighbors = false)
        }
        showShortToast("已应用 ${appliedItems.size} 条$actionName")
    }

}
