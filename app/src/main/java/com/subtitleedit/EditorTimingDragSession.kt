package com.subtitleedit

import com.subtitleedit.editor.EditorSourceTextEdit
import com.subtitleedit.model.SubtitleEntry
import com.subtitleedit.util.SubtitleParser
import com.subtitleedit.util.SubtitleEntryOps
import com.subtitleedit.util.SubtitleSourceSynchronizer

internal data class EditorTimingRange(val startTime: Long, val endTime: Long, val endTimeModified: Boolean) {
    fun applyTo(entry: SubtitleEntry) {
        entry.startTime = startTime
        entry.endTime = endTime
        entry.endTimeModified = endTimeModified
    }

    companion object {
        fun of(entry: SubtitleEntry) = EditorTimingRange(entry.startTime, entry.endTime, entry.endTimeModified)
    }
}

internal sealed interface EditorWaveformDragEvent {
    data class Begin(val key: Long, val stableId: Long, val moving: Boolean = false) : EditorWaveformDragEvent
    data class Update(
        val key: Long, val range: EditorTimingRange, val desiredMoveStart: Long? = null
    ) : EditorWaveformDragEvent
    data class Finish(val key: Long) : EditorWaveformDragEvent
}

/** Time order may differ from list order. Keep the same neighbors throughout a gesture. */
internal class EditorMoveNeighbors(entries: List<SubtitleEntry>, position: Int) {
    private val original = entries[position]
    private val previous: Int?
    private val next: Int?
    private val minimumStart: Long?
    private val maximumEnd: Long?

    init {
        var left: Int? = null
        var right: Int? = null
        var minStart = 0L
        var maxEnd = Long.MAX_VALUE
        entries.forEachIndexed { index, entry ->
            if (index == position) return@forEachIndexed
            if (entry.startTime < original.startTime || entry.startTime == original.startTime && index < position) {
                if (left == null || entry.endTime > entries[left].endTime) {
                    left?.let { minStart = maxOf(minStart, entries[it].endTime) }
                    left = index
                } else minStart = maxOf(minStart, entry.endTime)
            } else {
                if (right == null || entry.startTime < entries[right].startTime) {
                    right?.let { maxEnd = minOf(maxEnd, entries[it].startTime) }
                    right = index
                } else maxEnd = minOf(maxEnd, entry.startTime)
            }
        }
        previous = left
        next = right
        // Never consume a neighbor completely, even when the pointer jumps past it.
        minimumStart = left?.let { maxOf(minStart, minOf(entries[it].endTime, entries[it].startTime + 100L)) }
        maximumEnd = right?.let { minOf(maxEnd, maxOf(entries[it].startTime, entries[it].endTime - 100L)) }
    }

    fun clamp(desired: Long): EditorTimingRange {
        if (desired == original.startTime) return EditorTimingRange.of(original)
        val moved = SubtitleEntryOps.clampMoveToNeighbors(
            original.startTime, original.endTime, desired, minimumStart, maximumEnd
        )
        return EditorTimingRange(moved.startTime, moved.endTime, original.endTimeModified)
    }

    fun positions() = listOfNotNull(previous, next)

    fun adjusted(index: Int, before: SubtitleEntry, range: EditorTimingRange): EditorTimingRange {
        if (range.startTime == original.startTime && range.endTime == original.endTime) return EditorTimingRange.of(before)
        return when {
            index == previous && before.endTime > range.startTime ->
                EditorTimingRange(before.startTime, range.startTime, true)
            index == next && before.startTime < range.endTime ->
                EditorTimingRange(range.endTime, before.endTime, before.endTimeModified)
            else -> EditorTimingRange.of(before)
        }
    }
}

internal class EditorTimingDrag internal constructor(
    val key: Long,
    val position: Int,
    val original: SubtitleEntry,
    val sourceMode: Boolean,
    val format: SubtitleParser.SubtitleFormat,
    val beforeEntries: List<SubtitleEntry>,
    internal val documentEntries: List<SubtitleEntry>,
    internal val beforeSource: String,
    internal val selectedBefore: Set<Long>,
    internal val neighbors: EditorMoveNeighbors? = null
) {
    val affectedPositions = listOf(position) + neighbors?.positions().orEmpty()
    var range = EditorTimingRange.of(original)
        internal set
    internal var valid = true
}

internal data class EditorTimingDragEnd(val drag: EditorTimingDrag, val change: EditorEntryChange?)

/** One timing gesture owns its baseline; MOVE never records history or rebuilds source. */
internal class EditorTimingDragSession(
    private val state: EditorDocumentState,
    private val recordList: (EditorEditHistory.ListState, EditorEditHistory.ListState, String, String) -> Unit,
    private val recordSource: (EditorSourceTextEdit, String) -> Unit
) {
    private var active: EditorTimingDrag? = null
    private val sourceDrags = linkedMapOf<Long, EditorTimingDrag>()

    val dragging get() = active != null
    val hasPendingSource: Boolean get() = sourceDrags.isNotEmpty()

    fun begin(key: Long, stableId: Long, sourceMode: Boolean, selectedIds: Set<Long>, trimNeighbors: Boolean = false): Boolean {
        if (active != null) return false
        val position = state.subtitleEntries.indexOfFirst { it.stableId == stableId }
        if (position < 0) return false
        val baseline = if (!sourceMode && state.historyBaselineInitialized &&
            state.historyEntriesSnapshot.size == state.subtitleEntries.size &&
            state.subtitleEntries.indices.all {
                state.historyEntriesSnapshot[it] == state.subtitleEntries[it] &&
                    state.historyEntriesSnapshot[it] !== state.subtitleEntries[it]
            }
        ) state.historyEntriesSnapshot else state.subtitleEntries.map { it.copy() }.toMutableList()
        val drag = EditorTimingDrag(
            key, position, state.subtitleEntries[position].copy(), sourceMode,
            state.currentFormat, baseline, state.subtitleEntries, state.originalFileContent,
            if (state.historyBaselineInitialized && !sourceMode) state.historySelectionSnapshot.toSet() else selectedIds.toSet(),
            if (trimNeighbors) EditorMoveNeighbors(baseline, position) else null
        )
        active = drag
        if (sourceMode) sourceDrags[key] = drag
        return true
    }

    fun current(key: Long): EditorTimingDrag? = active?.takeIf { it.key == key && isCurrent(it) }

    fun isCurrent(drag: EditorTimingDrag): Boolean = drag.valid &&
        drag.documentEntries === state.subtitleEntries && drag.format == state.currentFormat &&
        state.subtitleEntries.getOrNull(drag.position)?.stableId == drag.original.stableId

    fun update(key: Long, requested: EditorTimingRange, desiredMoveStart: Long? = null): EditorEntryChange? {
        val drag = current(key) ?: return null
        val range = if (desiredMoveStart != null) drag.neighbors?.clamp(desiredMoveStart) ?: requested else requested
        // Returning to the initial range is a no-op, including a resize handle
        // whose clamp prevented any end-time change.
        val normalized = if (range.startTime == drag.original.startTime && range.endTime == drag.original.endTime) {
            EditorTimingRange.of(drag.original)
        } else range
        drag.range = normalized
        normalized.applyTo(state.subtitleEntries[drag.position])
        drag.neighbors?.let { neighbors ->
            neighbors.positions().forEach { position ->
                neighbors.adjusted(position, drag.beforeEntries[position], normalized)
                    .applyTo(state.subtitleEntries[position])
            }
        }
        return EditorEntryChange(drag.position, drag.original.stableId)
    }

    fun finish(key: Long, selectedIds: Set<Long>): EditorTimingDragEnd? {
        val drag = active?.takeIf { it.key == key } ?: return null
        active = null
        if (!isCurrent(drag)) {
            discard(drag)
            return null
        }
        val changed = drag.range != EditorTimingRange.of(drag.original)
        if (drag.sourceMode) {
            if (changed) state.hasUnsavedChanges = true
            // Even a net no-op must restore source text shown by earlier previews.
            return EditorTimingDragEnd(drag, null)
        }
        if (!changed) return EditorTimingDragEnd(drag, null)
        val after = state.subtitleEntries
        val source = sourceFor(drag, drag.range, drag.beforeSource)
        recordList(
            EditorEditHistory.ListState(drag.beforeEntries, drag.selectedBefore),
            EditorEditHistory.ListState(after, selectedIds.toSet()), drag.beforeSource, source
        )
        installSource(source)
        state.historyBaselineInitialized = true
        state.hasUnsavedChanges = true
        return EditorTimingDragEnd(drag, EditorEntryChange(drag.position, drag.original.stableId))
    }

    fun applySource(drag: EditorTimingDrag, baselineSource: String, source: String, final: Boolean): Boolean {
        if (!isCurrent(drag) || sourceDrags[drag.key] !== drag) return false
        if (final) {
            val edit = EditorSourceTextEdit.between(baselineSource, source)
            if (!edit.isNoOp) {
                recordSource(edit, baselineSource)
                state.hasUnsavedChanges = true
            }
            sourceDrags.remove(drag.key)
        }
        installSource(source)
        state.sourceViewEditGeneration++
        state.sourceViewEntriesGeneration = state.sourceViewEditGeneration
        return true
    }

    fun discard(drag: EditorTimingDrag) {
        drag.valid = false
        sourceDrags.remove(drag.key)
        if (active === drag) active = null
    }

    fun discardSourceDrags(): Boolean {
        val pending = sourceDrags.isNotEmpty()
        sourceDrags.values.toList().forEach(::discard)
        active?.takeIf { it.sourceMode }?.let(::discard)
        return pending
    }

    fun discardAll() {
        active?.let(::discard)
        discardSourceDrags()
    }

    private fun installSource(source: String) {
        state.originalFileContent = source
        state.sourceViewContent = source
        state.sourceHistoryTextSnapshot = source
        state.sourceViewNeedsListSync = false
    }

    companion object {
        /** Background work reads only the gesture's owned baseline and immutable range. */
        fun sourceFor(drag: EditorTimingDrag, range: EditorTimingRange, source: String): String {
            val updates = drag.affectedPositions.associateWith { index ->
                val before = drag.beforeEntries[index]
                val timing = if (index == drag.position) range else requireNotNull(drag.neighbors).adjusted(index, before, range)
                before.copy().also(timing::applyTo)
            }
            val after = object : AbstractList<SubtitleEntry>() {
                override val size: Int get() = drag.beforeEntries.size
                override fun get(index: Int) = updates[index] ?: drag.beforeEntries[index]
            }
            return SubtitleSourceSynchronizer.apply(source, drag.format, drag.beforeEntries, after)
        }
    }
}
