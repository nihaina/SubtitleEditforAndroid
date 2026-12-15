package com.subtitleedit.editor

import com.subtitleedit.adapter.TranslationPreviewItem
import com.subtitleedit.model.SubtitleEntry

/** 预览与提交使用同一组边界。只为用户接受的分组生成新的字幕身份。 */
internal object EditorMergeController {
    data class Group(val startPosition: Int, val entries: List<SubtitleEntry>)
    data class Result(val entries: List<SubtitleEntry>, val replacedIds: Set<Long>)

    fun groups(entries: List<SubtitleEntry>, maxGapMs: Long): List<Group> {
        if (entries.isEmpty()) return emptyList()
        val groups = mutableListOf<Group>()
        var start = 0
        for (position in 1 until entries.size) {
            val previous = entries[position - 1]
            val next = entries[position]
            if (next.startTime > previous.endTime && next.startTime - previous.endTime > maxGapMs) {
                groups += Group(start, entries.subList(start, position).toList())
                start = position
            }
        }
        groups += Group(start, entries.subList(start, entries.size).toList())
        return groups
    }

    fun preview(groups: List<Group>): List<TranslationPreviewItem> = groups.mapNotNull { group ->
        if (group.entries.size < 2) return@mapNotNull null
        TranslationPreviewItem(
            entryPosition = group.startPosition,
            originalText = group.entries.joinToString("\n") { it.text },
            translatedText = group.entries.joinToString("；") { it.text },
        )
    }

    fun apply(groups: List<Group>, appliedItems: List<TranslationPreviewItem>): Result {
        val applied = appliedItems.associateBy { it.entryPosition }
        val replaced = mutableSetOf<Long>()
        val result = buildList {
            for (group in groups) {
                val item = applied[group.startPosition]
                if (item == null || group.entries.size == 1) {
                    group.entries.forEach { add(it.copy()) }
                    continue
                }
                val entry = group.entries.first().copyWithNewStableId()
                for (part in group.entries) {
                    replaced += part.stableId
                    entry.startTime = minOf(entry.startTime, part.startTime)
                    entry.endTime = maxOf(entry.endTime, part.endTime)
                    entry.endTimeModified = entry.endTimeModified || part.endTimeModified
                }
                entry.text = item.translatedText
                add(entry)
            }
        }
        return Result(result, replaced)
    }
}
