package com.subtitleedit.editor

import com.subtitleedit.EditorCommand
import com.subtitleedit.model.SubtitleEntry
import com.subtitleedit.util.CutPasteController
import com.subtitleedit.util.SelectionRangePolicy
import com.subtitleedit.util.SubtitleEntryOps

/** Computes clipboard targets and commands. Only the edit session mutates the document. */
internal class EditorListOperationsController {
    data class CutSelection(val texts: List<String>, val positions: List<Int>)

    fun copy(entries: List<SubtitleEntry>, positions: List<Int>): List<String> =
        positions.distinct().sorted().mapNotNull { entries.getOrNull(it)?.text }

    fun cut(entries: List<SubtitleEntry>, positions: List<Int>, cuts: CutPasteController): CutSelection {
        val valid = positions.distinct().sorted()
        val texts = valid.mapNotNull { entries.getOrNull(it)?.text }
        cuts.markMultiCut(valid)
        return CutSelection(texts, valid)
    }

    fun copySingle(
        entries: List<SubtitleEntry>,
        position: Int,
        cuts: CutPasteController,
        cut: Boolean
    ): List<String>? {
        val entry = entries.getOrNull(position) ?: return null
        if (cut) cuts.markSingleCut(position) else cuts.clear()
        return listOf(entry.text)
    }

    fun pendingDeletion(entries: List<SubtitleEntry>, cuts: CutPasteController): Set<Int> =
        cuts.snapshotDeletedIndices().filterTo(mutableSetOf()) { it in entries.indices }

    // 删除剪切来源之前保留参考行时间，删除之后再按新列表计算相邻行。
    data class Anchor(val entry: SubtitleEntry, val position: Int)

    fun anchor(
        entries: List<SubtitleEntry>,
        reference: Int,
        after: Boolean,
        cuts: CutPasteController?
    ): Anchor {
        val position = if (after) reference + 1 else reference
        return Anchor(
            SubtitleEntryOps.deepCopy(entries[reference]),
            cuts?.adjustPastePositionAfterCut(position) ?: position
        )
    }

    fun pasteCommand(anchor: Anchor, count: Int, texts: List<String>) =
        EditorCommand.PasteAt(anchor.position.coerceIn(0, maxOf(0, count - 1)), texts, anchor.entry)

    fun insertCommand(
        entries: List<SubtitleEntry>,
        anchor: Anchor,
        after: Boolean,
        clipboard: List<String>?,
        durationMs: Long = SubtitleEntryOps.DEFAULT_NEW_SUBTITLE_DURATION_MS
    ): EditorCommand.Insert {
        val position = anchor.position.coerceIn(0, entries.size)
        val duration = if (clipboard == null) durationMs
            else SubtitleEntryOps.DEFAULT_INSERT_DURATION_MS
        val inserted = createInserted(
            after, anchor.entry, entries.getOrNull(position - 1), entries.getOrNull(position),
            clipboard ?: listOf("新字幕"), position, duration
        )
        return EditorCommand.Insert(position, inserted)
    }

    fun timestampInsert(entries: List<SubtitleEntry>, start: Long, end: Long): EditorCommand.Insert? {
        val realStart = minOf(start, end)
        val realEnd = maxOf(start, end)
        if (realEnd - realStart < 100) return null
        val entry = SubtitleEntry(startTime = realStart, endTime = realEnd, text = "新字幕")
        val position = entries.indexOfFirst { it.startTime > realStart }.let { if (it == -1) entries.size else it }
        return EditorCommand.Insert(position, listOf(entry))
    }

    /** 目标按文档顺序传入。与剪切来源重叠时拒绝整次操作，保留剪贴板和待删除行。 */
    fun pasteTargets(sortedPositions: List<Int>, cuts: CutPasteController): List<Int>? {
        if (!cuts.hasPendingCut()) return sortedPositions
        val deleted = cuts.snapshotDeletedIndices()
        if (sortedPositions.any { it in deleted }) return null
        val sortedDeleted = deleted.sorted()
        var deletedBefore = 0
        return sortedPositions.map { position ->
            while (deletedBefore < sortedDeleted.size && sortedDeleted[deletedBefore] < position) {
                deletedBefore++
            }
            position - deletedBefore
        }.filter { it >= 0 }
    }

    fun offsetTargets(count: Int, longClickPosition: Int, selected: () -> Set<Int>): Set<Int> {
        if (longClickPosition in 0 until count) return setOf(longClickPosition)
        return selected().ifEmpty { (0 until count).toSet() }
    }

    fun expandedSelection(selected: Set<Int>): Set<Int>? {
        val range = SelectionRangePolicy.contiguousRange(selected) ?: return null
        if (range.last - range.first + 1 == selected.size) return null
        return range.toSet()
    }

    private fun createInserted(
        after: Boolean,
        reference: SubtitleEntry,
        previous: SubtitleEntry?,
        next: SubtitleEntry?,
        texts: List<String>,
        insertPosition: Int,
        durationPerEntryMs: Long
    ): List<SubtitleEntry> = SubtitleEntryOps.createInsertedEntries(
        after, reference, previous, next, texts, durationPerEntryMs
    ).onEachIndexed { index, entry -> entry.index = insertPosition + index + 1 }
}
