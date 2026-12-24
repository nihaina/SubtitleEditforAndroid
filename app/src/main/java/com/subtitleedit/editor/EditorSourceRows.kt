package com.subtitleedit.editor

import com.subtitleedit.EditorDocumentOperations
import com.subtitleedit.EditorViewModel
import com.subtitleedit.adapter.SubtitleAdapter
import com.subtitleedit.model.SubtitleEntry
import com.subtitleedit.util.SubtitleEntryOps
import com.subtitleedit.util.SubtitleFormatPolicy
import com.subtitleedit.util.SubtitleStableRange
import com.subtitleedit.view.SourceEditorView

/** Reconciles local source-line/block edits with the live rows and waveform. */
internal class EditorSourceRows(
    private val stateModel: EditorViewModel,
    source: SourceEditorView,
    private val renderer: EditorListRenderer,
    private val subtitleAdapter: SubtitleAdapter,
    private val playbackController: EditorPlaybackController,
    private val searchController: EditorSearchController,
    private val onSynchronized: () -> Unit
) {
    val lines = EditorSourceLineEditController(
        lineCount = source::getDocumentLineCount,
        lineText = source::getDocumentLineText,
        currentFormat = { stateModel.currentFormat },
        entries = { stateModel.subtitleEntries },
        showBlankLyrics = { stateModel.documentState.showBlankLyrics }
    )

    /**
     * Keep the parsed row model in sync for a text-only edit inside one cue. The full parser is
     * still used for structural edits, but ordinary character edits can be applied from the
     * changed source block immediately and therefore do not make view switches or history wait.
     */
    fun applySimpleSourceLineChange(
        startLine: Int,
        oldLineCount: Int,
        newLineCount: Int
    ): Boolean {
        if (stateModel.subtitleEntries.isEmpty()) return false
        val update = lines.resolve(startLine, oldLineCount, newLineCount)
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
        onSynchronized()
        if (entryIndex in 0 until subtitleAdapter.itemCount) {
            subtitleAdapter.notifyItemChanged(entryIndex)
        }
        // Keep only the dependent waveform row in sync. Publishing the complete document here
        // would copy/broadcast every subtitle for each source-editor keystroke on large files.
        renderer.syncWaveformSubtitles(changedPositions = listOf(entryIndex))
        playbackController.invalidateHighlightCache()
        searchController.onDocumentChanged()
        return true
    }

    fun applyBlankSourceLineEdit(
        before: String,
        after: String,
        edit: EditorSourceTextEdit,
        undo: Boolean = false
    ): Boolean {
        val document = stateModel.documentState
        if (document.sourceViewEntriesGeneration != document.sourceViewEditGeneration - 1 ||
            !lines.preservesEntriesForBlankLineEdit(before, after, edit, undo)
        ) return false

        document.sourceViewEntriesGeneration = document.sourceViewEditGeneration
        onSynchronized()
        searchController.onDocumentChanged()
        return true
    }

    /** Replace only the subtitle entries in the source block touched by an edit. */
    fun applySourceBlockChange(
        before: String,
        after: String,
        startLine: Int,
        oldLineCount: Int,
        newLineCount: Int,
        oldStartOffset: Int? = null,
        newStartOffset: Int? = null
    ): Boolean {
        val update = lines.resolveBlock(
            before = before,
            after = after,
            startLine = startLine,
            oldLineCount = oldLineCount,
            newLineCount = newLineCount,
            oldStartOffset = oldStartOffset,
            newStartOffset = newStartOffset,
            liveSource = stateModel.isSourceViewMode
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
        onSynchronized()
        playbackController.invalidateHighlightCache()
        searchController.onDocumentChanged()
        return true
    }

    fun deleteSourceRange(start: Int, count: Int) {
        applySourceEntryRange(start, count, emptyList())
        playbackController.invalidateHighlightCache()
        searchController.onDocumentChanged()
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
        val previousById = if (sameOrder || replacements.isEmpty()) emptyMap() else
            current.subList(start, start + removedCount).associateBy { it.stableId }
        val inserted = replacements.mapIndexed { offset, parsed ->
            val position = start + offset
            val previous = if (sameOrder) current[position] else previousById[parsed.stableId]
            if (previous != null) {
                if (sourceEntryFieldsDiffer(previous, parsed) || previous.index != position + 1) {
                    EditorDocumentOperations.updateFields(previous, parsed)
                    previous.index = position + 1
                    changedPositions += position
                }
                previous
            } else {
                changedPositions += position
                parsed.copy(index = position + 1)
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
            renderer.invalidateNumbersFrom(start)
            renderer.syncWaveformSubtitleRange(start, removedCount, inserted)
        } else if (changedPositions.isNotEmpty()) {
            refreshSourceEntryPositions(changedPositions)
        }
    }

    private fun sourceEntryFieldsDiffer(current: SubtitleEntry, updated: SubtitleEntry): Boolean =
        current.startTime != updated.startTime || current.endTime != updated.endTime ||
            current.text != updated.text || current.endTimeModified != updated.endTimeModified ||
            current.cueIdentifier != updated.cueIdentifier || current.cueSettings != updated.cueSettings

    private fun refreshSourceEntryPositions(changedPositions: List<Int>) {
        if (subtitleAdapter.itemCount == stateModel.subtitleEntries.size) {
            renderer.notifyEntriesChanged(
                changedPositions, includeNeighbors = true, syncWaveform = false
            )
        }
        renderer.syncWaveformSubtitles(preserveSelection = true, changedPositions = changedPositions)
    }

    /** Full-parse fallback; source block edits bypass this document-wide matching path. */
    fun applySourceViewEntries(
        updatedEntries: List<SubtitleEntry>,
    ) {
        if (stateModel.subtitleEntries.size != updatedEntries.size) {
            val previousEntries = stateModel.subtitleEntries
            val previousIds = previousEntries.mapTo(mutableSetOf()) { it.stableId }
            val associatedEntries = if (
                updatedEntries.any { it.stableId in previousIds }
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
    fun sourceContainsSubtitleMarker(content: String): Boolean {
        return SubtitleFormatPolicy.containsSubtitleMarker(content, stateModel.currentFormat)
    }
}
