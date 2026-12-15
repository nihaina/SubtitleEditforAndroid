package com.subtitleedit.editor

import com.subtitleedit.adapter.SubtitleAdapter
import com.subtitleedit.model.SubtitleEntry

/** Keeps RecyclerView payload and selection bookkeeping out of the Activity. */
internal class EditorListPresentationController(
    private val adapter: () -> SubtitleAdapter,
    private val entries: () -> List<SubtitleEntry>,
    private val selectedIds: () -> Set<Long>,
    private val updateSelectedCount: () -> Unit
) {
    private companion object {
        const val BULK_NOTIFY_THRESHOLD = 200
    }

    /**
     * A freshly parsed file normally has only newly allocated IDs. DiffUtil would search for
     * moves between two unrelated lists. Reset and submit in the same UI turn in that case.
     * This is only called when opening a document, never for edits or source/list transitions.
     */
    fun prepareDocumentReplacement(largeListThreshold: Int) {
        val list = adapter()
        val previous = list.currentList
        val incoming = entries()
        if (previous.size < largeListThreshold || incoming.size < largeListThreshold) return
        val lastAllocated = previous.maxOf { it.stableId }
        if (incoming.all { it.stableId > lastAllocated }) list.submitList(null)
    }

    fun targetSelection(
        selectedIndices: Set<Int>?,
        selectedStableIds: Set<Long>?,
        clearSelection: Boolean
    ): Set<Long> {
        if (selectedStableIds == null) {
            if (selectedIndices != null) return selectedIndices.mapNotNullTo(mutableSetOf()) { entries().getOrNull(it)?.stableId }
            if (clearSelection) return emptySet()
        }
        val requested = selectedStableIds ?: selectedIds()
        if (requested.isEmpty()) return emptySet()
        return entries().mapNotNullTo(mutableSetOf()) { entry -> entry.stableId.takeIf { it in requested } }
    }

    fun notifyPositions(positions: Iterable<Int>, includeNeighbors: Boolean = true, allowFullRefresh: Boolean = true) {
        val list = positions.toList()
        if (allowFullRefresh && list.size > BULK_NOTIFY_THRESHOLD) {
            adapter().refreshAllItems()
        } else if (includeNeighbors) {
            val changed = list.filterTo(mutableSetOf()) { it in entries().indices }
            val neighbors = buildSet {
                changed.forEach { position ->
                    if (position - 1 in entries().indices && position - 1 !in changed) add(position - 1)
                    if (position + 1 in entries().indices && position + 1 !in changed) add(position + 1)
                }
            }
            changed.sorted().forEach { adapter().notifyItemChanged(it) }
            neighbors.sorted().forEach {
                adapter().notifyItemChanged(it, SubtitleAdapter.PAYLOAD_TIME_CONFLICT)
            }
        } else {
            list.filter { it in entries().indices }.distinct().sorted()
                .forEach { adapter().notifyItemChanged(it) }
        }
    }

    fun bindSelection(ids: Set<Long>, clear: Boolean = false) {
        if (clear) adapter().clearSelection()
        adapter().setSelectionByStableIds(ids)
        updateSelectedCount()
    }

    fun notifyTimeConflicts(positions: Set<Int>) {
        val currentAdapter = adapter()
        positions.forEach { position ->
            if (position in 0 until currentAdapter.itemCount) {
                currentAdapter.notifyItemChanged(position, SubtitleAdapter.PAYLOAD_TIME_CONFLICT)
            }
        }
    }
}
