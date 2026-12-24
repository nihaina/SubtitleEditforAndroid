package com.subtitleedit.usecase

import com.subtitleedit.repository.DefaultSubtitleRepository
import com.subtitleedit.repository.SubtitleRepository
import com.subtitleedit.util.SubtitleSourceSynchronizer
import com.subtitleedit.util.subtitle.SubtitleDocument

internal class LoadSubtitleDocumentUseCase(
    private val repository: SubtitleRepository = DefaultSubtitleRepository()
) {
    operator fun invoke(content: String, fileName: String? = null): SubtitleDocument =
        repository.loadForEditing(content, fileName)

    data class Opened(val content: String, val document: SubtitleDocument)

    fun open(content: String, fileName: String, removeBlanks: Boolean): Opened {
        val document = repository.loadForEditing(content, fileName, showBlankLyrics = !removeBlanks)
        if (!removeBlanks || document.format.isSourceOnly || document.entries.none { it.text.isBlank() }) {
            return Opened(content, document)
        }
        val kept = document.entries.filterNot { it.text.isBlank() }.mapIndexed { i, row -> row.copy(index = i + 1) }
        // Build the source baseline and SRT index from the same rows as the list.
        val cleaned = SubtitleSourceSynchronizer.apply(content, document.format, document.entries, kept)
        return Opened(cleaned, document.copy(entries = kept))
    }
}
