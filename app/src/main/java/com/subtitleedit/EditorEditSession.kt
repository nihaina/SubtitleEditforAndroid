package com.subtitleedit

import com.subtitleedit.editor.EditorHistoryDescriptionFormatter
import com.subtitleedit.editor.EditorSourceTextEdit
import com.subtitleedit.model.SubtitleEntry
import com.subtitleedit.usecase.ApplySubtitleEditUseCase
import com.subtitleedit.usecase.SyncSourceDocumentUseCase
import com.subtitleedit.util.SubtitleParser
import com.subtitleedit.util.SubtitleSourceSynchronizer

/** Single-row edits address the row captured by the UI, even if its position changes. */
internal sealed interface EditorEntryEdit {
    val stableId: Long
    fun command(position: Int): EditorCommand

    data class Text(override val stableId: Long, val text: String) : EditorEntryEdit {
        override fun command(position: Int) = EditorCommand.UpdateText(position, text)
    }

    data class Time(
        override val stableId: Long,
        val startTime: Long? = null,
        val endTime: Long? = null
    ) : EditorEntryEdit {
        override fun command(position: Int) = EditorCommand.UpdateTime(position, startTime, endTime)
    }

    data class Cue(override val stableId: Long, val identifier: String, val settings: String) : EditorEntryEdit {
        override fun command(position: Int) = EditorCommand.UpdateCue(position, identifier, settings)
    }
}

/** A committed change; the host only renders it and never finishes a partial edit. */
internal data class EditorEntryChange(val position: Int, val stableId: Long)

/** Commits a row, raw source, dirty state and history through one synchronous boundary. */
internal class EditorEditSession(
    private val state: EditorDocumentState,
    private val history: EditorEditHistory,
    private val synchronizeSource: SyncSourceDocumentUseCase = SyncSourceDocumentUseCase()
) {
    private val applyEdit = ApplySubtitleEditUseCase()
    private var srtIndex = SubtitleSourceSynchronizer.SrtIndex()

    fun installIndex(prepared: SubtitleSourceSynchronizer.SrtIndex?) {
        srtIndex = prepared ?: SubtitleSourceSynchronizer.SrtIndex()
    }

    fun commit(edit: EditorEntryEdit, selectedIds: Set<Long>): EditorEntryChange? {
        val position = state.subtitleEntries.indexOfFirst { it.stableId == edit.stableId }
        if (position < 0) return null
        val current = state.subtitleEntries[position]
        // Prepare all fallible formatting/source work before touching the live row.
        val prepared = EditorDocumentState().apply {
            currentFormat = state.currentFormat
            subtitleEntries = mutableListOf(current.copy())
        }
        applyEdit(prepared, edit.command(0))
        val updated = prepared.subtitleEntries.single()
        if (updated == current) return null

        val entries = state.subtitleEntries
        val beforeSource = state.originalFileContent
        val patch = if (state.currentFormat == SubtitleParser.SubtitleFormat.SRT) {
            srtIndex.patch(beforeSource, entries.size, position, current, updated)
        } else null
        val afterSource = patch?.content ?: run {
            val afterEntries = object : AbstractList<SubtitleEntry>() {
                override val size get() = entries.size
                override fun get(index: Int) = if (index == position) updated else entries[index]
            }
            synchronizeSource(beforeSource, state.currentFormat, entries, afterEntries)
        }
        val editRange = if (patch != null) {
            val local = EditorSourceTextEdit.between(patch.originalBlock, patch.updatedBlock)
            local.copy(startOffset = patch.offset + local.startOffset, lineNumber = patch.line + local.lineNumber)
        } else EditorSourceTextEdit.between(beforeSource, afterSource)

        // A row dialog always changes one stable ID. Reuse its exact before/after images and
        // the parsed source range for undo instead of repeatedly diffing two entire tables.
        val priorSelection = if (state.historyBaselineInitialized) state.historySelectionSnapshot else selectedIds
        val selected = selectedIds - priorSelection
        val deselected = priorSelection - selectedIds
        val difference = EditorEditHistory.ListDifference(
            emptyList(), emptyList(), listOf(current to updated), selected.toList(), deselected.toList(), false
        )
        val operation = EditorEditHistory.Operation.ListChange(
            updated = listOf(EditorEditHistory.Operation.ListChange.EntryUpdate(position, position, current.copy(), updated)),
            selected = selected, deselected = deselected,
            sourceEdit = editRange.takeUnless { it.isNoOp },
            description = EditorHistoryDescriptionFormatter.describeListStateChange(difference)
        )
        val baseline = state.historyEntriesSnapshot.takeIf { rows ->
            state.historyBaselineInitialized && rows.size == entries.size &&
                rows.indices.all { rows[it] !== entries[it] && rows[it] == entries[it] }
        }?.toMutableList() ?: entries.mapTo(ArrayList(entries.size)) { it.copy() }
        baseline[position] = updated.copy()
        history.record(operation)
        state.historyEntriesSnapshot = baseline
        state.historySelectionSnapshot = selectedIds.toSet()
        EditorDocumentOperations.updateFields(current, updated)
        state.originalFileContent = afterSource
        state.sourceViewContent = afterSource
        state.sourceViewNeedsListSync = false
        state.sourceHistoryTextSnapshot = afterSource
        state.historyBaselineInitialized = true
        state.hasUnsavedChanges = true
        return EditorEntryChange(position, current.stableId)
    }
}
