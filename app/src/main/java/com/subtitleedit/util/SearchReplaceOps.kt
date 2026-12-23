package com.subtitleedit.util

import com.subtitleedit.model.SubtitleEntry
import java.util.regex.Matcher

object SearchReplaceOps {
    data class TextUpdate(
        val index: Int,
        val newText: String
    )

    data class ReplacementPlan(val updates: List<TextUpdate>, val matchCount: Int)

    data class ReplaceAllInTextResult(
        val newContent: String,
        val matchCount: Int
    )

    data class ApplyEntryUpdatesResult(
        val updatedCount: Int,
        val removedCount: Int
    )

    fun replaceTextIfChanged(
        originalText: String,
        query: String,
        replacement: String,
        matchCase: Boolean = false,
        wholeWord: Boolean = false
    ): String? {
        val regex = SearchTextMatcher.literalRegex(query, matchCase, wholeWord) ?: return null
        if (!regex.containsMatchIn(originalText)) return null
        // escapeReplacement：替换内容中的 $ 和 \ 必须按字面处理，否则会被当作正则组引用导致异常
        val updated = originalText.replace(
            regex,
            Regex.escapeReplacement(replacement)
        )
        return if (updated != originalText) updated else null
    }

    fun replaceFirstTextIfChanged(
        originalText: String,
        query: String,
        replacement: String,
        matchCase: Boolean = false,
        wholeWord: Boolean = false
    ): String? {
        val match = SearchTextMatcher.literalRegex(query, matchCase, wholeWord)
            ?.find(originalText) ?: return null
        return originalText.replaceRange(match.range, replacement)
            .takeIf { it != originalText }
    }

    fun countMatches(
        content: String,
        query: String,
        matchCase: Boolean = false,
        wholeWord: Boolean = false
    ): Int = SearchTextMatcher.literalRegex(query, matchCase, wholeWord)
        ?.findAll(content)
        ?.count()
        ?: 0

    fun collectTextUpdates(
        texts: List<String>,
        query: String,
        replacement: String,
        matchCase: Boolean = false,
        wholeWord: Boolean = false
    ): List<TextUpdate> = prepareTextUpdates(texts.asSequence(), query, replacement, matchCase, wholeWord).updates

    /** Reuse one matcher across all rows, scoped to this replacement request. */
    internal fun prepareTextUpdates(
        texts: Sequence<String>,
        query: String,
        replacement: String,
        matchCase: Boolean,
        wholeWord: Boolean
    ): ReplacementPlan {
        val regex = SearchTextMatcher.literalRegex(query, matchCase, wholeWord)
            ?: return ReplacementPlan(emptyList(), 0)
        val matcher = regex.toPattern().matcher("")
        val updates = mutableListOf<TextUpdate>()
        var matchCount = 0
        texts.forEachIndexed { index, text ->
            val result = replaceMatches(text, matcher.reset(text), replacement) ?: return@forEachIndexed
            matchCount += result.matchCount
            if (result.newContent != text) updates.add(TextUpdate(index, result.newContent))
        }
        return ReplacementPlan(updates, matchCount)
    }

    // Append the replacement as plain text so backslashes and dollar signs stay literal.
    // Unlike searching, replacing consumes a complete match before looking for the next one.
    private fun replaceMatches(text: String, matcher: Matcher, replacement: String): ReplaceAllInTextResult? {
        if (!matcher.find()) return null
        var count = 0
        var from = 0
        val updated = buildString(text.length) {
            do {
                append(text, from, matcher.start())
                append(replacement)
                from = matcher.end()
                count++
            } while (matcher.find())
            append(text, from, text.length)
        }
        return ReplaceAllInTextResult(updated, count)
    }

    fun applyEntryUpdates(
        entries: MutableList<SubtitleEntry>,
        updates: List<TextUpdate>
    ): ApplyEntryUpdatesResult {
        val validUpdates = linkedMapOf<Int, String>()
        updates.forEach { update ->
            if (update.index in entries.indices) validUpdates[update.index] = update.newText
        }

        validUpdates.forEach { (index, newText) ->
            if (newText.isNotBlank()) entries[index].text = newText
        }

        val removedIndices = validUpdates
            .filterValues { it.isBlank() }
            .keys
            .sortedDescending()
        removedIndices.forEach(entries::removeAt)
        if (removedIndices.isNotEmpty()) {
            entries.forEachIndexed { index, entry -> entry.index = index + 1 }
        }

        return ApplyEntryUpdatesResult(
            updatedCount = validUpdates.size - removedIndices.size,
            removedCount = removedIndices.size
        )
    }

    fun replaceInContentAt(
        content: String,
        start: Int,
        queryLength: Int,
        replacement: String
    ): String? {
        if (queryLength <= 0) return null
        if (start < 0 || start >= content.length) return null
        val end = start + queryLength
        if (end > content.length) return null
        return content.replaceRange(start, end, replacement)
    }

    fun replaceAllInContent(
        content: String,
        query: String,
        replacement: String,
        matchCase: Boolean = false,
        wholeWord: Boolean = false
    ): ReplaceAllInTextResult {
        val regex = SearchTextMatcher.literalRegex(query, matchCase, wholeWord)
            ?: return ReplaceAllInTextResult(content, 0)
        return replaceMatches(content, regex.toPattern().matcher(content), replacement)
            ?: ReplaceAllInTextResult(content, 0)
    }
}
