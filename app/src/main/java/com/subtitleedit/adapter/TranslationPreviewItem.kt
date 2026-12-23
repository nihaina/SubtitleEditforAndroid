package com.subtitleedit.adapter

import com.subtitleedit.model.SubtitleEntry

internal data class TranslationPreviewItem(
    val entryPosition: Int,
    val originalText: String,
    val translatedText: String,
    val apply: Boolean = true,
    val suspectedProblem: Boolean = false,
    val sourceId: Long? = null
) {
    /** Translation and speech tasks return asynchronously. A reused position is not a match. */
    fun matchesSource(rows: List<SubtitleEntry>): Boolean {
        val row = rows.getOrNull(entryPosition) ?: return false
        return row.stableId == sourceId && row.text == originalText
    }
}
