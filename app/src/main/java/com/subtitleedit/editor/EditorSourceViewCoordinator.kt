package com.subtitleedit.editor

import com.subtitleedit.EditorEditHistory
import com.subtitleedit.model.SubtitleEntry
import com.subtitleedit.util.SubtitleParser
import com.subtitleedit.util.subtitle.SrtSubtitleFormatHandler
import com.subtitleedit.util.subtitle.toSubtitleLines

/** Resolves full-cue deletions against the current rows without retaining a history snapshot. */
internal class EditorSourceViewCoordinator(
    private val format: () -> SubtitleParser.SubtitleFormat,
    private val peekUndo: () -> EditorEditHistory.Operation?,
    private val entries: () -> List<SubtitleEntry>,
    private val deleteRange: (start: Int, count: Int) -> Unit,
    private val setEntriesGeneration: () -> Unit,
    private val clearPendingEdits: () -> Unit
) {
    fun applyDeletionLocally(content: String): Boolean {
        val operation = peekUndo() as? EditorEditHistory.Operation.SourceChange ?: return false
        val edit = operation.edit
        if (edit.insertedText.isNotEmpty() || edit.deletedText.isBlank()) return false
        if (edit.startOffset !in 0..content.length) return false

        // Other formats can depend on neighbouring timestamps, offsets or metadata.
        // A partial line cannot establish a safe deletion.
        val format = format()
        if (format != SubtitleParser.SubtitleFormat.SRT) return false
        // A selection may include the last text line of the preceding cue or the number
        // of the following one. Parsing just that selection tolerates both and drops data.
        if (!content.atBlockBoundary(edit.startOffset)) return false
        if (edit.startOffset < content.length && !edit.deletedText.atBlockBoundary(edit.deletedText.length)) return false
        val parsed = SrtSubtitleFormatHandler.parse(edit.deletedText.toSubtitleLines())
        if (parsed.errorCount != 0 || parsed.usesFrameTiming || parsed.cues.any { it.numberLineIndex == null }) return false
        val deletedEntries = parsed.document.entries
        if (deletedEntries.isEmpty()) return false
        val currentEntries = entries()
        val range = EditorSourceDiffUtils.findMatchingEntryRange(currentEntries, deletedEntries, format) ?: return false
        deleteRange(range.first, range.second)
        setEntriesGeneration()
        clearPendingEdits()
        return true
    }

    private fun String.atBlockBoundary(offset: Int) = offset == 0 ||
        regionMatches(offset - 2, "\n\n", 0, 2) || regionMatches(offset - 2, "\r\r", 0, 2) ||
        regionMatches(offset - 4, "\r\n\r\n", 0, 4)
}
