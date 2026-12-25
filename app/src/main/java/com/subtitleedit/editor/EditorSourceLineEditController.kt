package com.subtitleedit.editor

import com.subtitleedit.model.SubtitleEntry
import com.subtitleedit.util.SubtitleEntryOps
import com.subtitleedit.util.SubtitleParser
import com.subtitleedit.util.subtitle.LrcSubtitleFormatHandler
import com.subtitleedit.util.subtitle.SrtSubtitleFormatHandler
import com.subtitleedit.util.subtitle.WebVttSubtitleFormatHandler
import com.subtitleedit.util.subtitle.isCanonicalCueTimeline

/** Resolves a source-editor line change to one parsed subtitle row. */
internal class EditorSourceLineEditController(
    private val lineCount: () -> Int,
    private val lineText: (Int) -> String,
    private val currentFormat: () -> SubtitleParser.SubtitleFormat,
    private val entries: () -> List<SubtitleEntry>,
    private val showBlankLyrics: () -> Boolean = { false }
) {
    private fun parseBlock(content: String, format: SubtitleParser.SubtitleFormat) =
        SubtitleParser.parseEditorDocument(content, format = format, showBlankLyrics = showBlankLyrics())

    private fun cueCount(line: String, format: SubtitleParser.SubtitleFormat) =
        cueCount(line, format, showBlankLyrics())

    data class Update(val entryIndex: Int, val entry: SubtitleEntry)

    /** Parsed replacement for the smallest source block touched by one editor operation. */
    data class BlockUpdate(
        val entryIndex: Int,
        val oldEntryCount: Int,
        val entries: List<SubtitleEntry>
    )

    // Prefix counts are extended only as far as the edited block. Editing near
    // EOF reuses the unchanged prefix instead of recounting the whole document.
    private var cuePrefix = IntArray(1)
    private var indexedLines = 0
    private var navigationLines: IntArray? = null
    private val lrcTimeTagPattern = Regex("\\[-?\\d{1,4}[:.]\\d{1,2}(?:[.:]\\d{1,3})?]")
    private val lrcOffsetLinePattern = Regex("^\\s*\\[offset:\\s*[+-]?\\d+(?:\\.\\d+)?]\\s*$", RegexOption.IGNORE_CASE)
    private val lrcOffsetPrefixPattern = Regex("\\[offset\\s*:", RegexOption.IGNORE_CASE)
    private val vttWordTimestampPattern = Regex("<\\d+:\\d+:\\d+\\.\\d+>")
    private var documentFormat: SubtitleParser.SubtitleFormat? = null
    private var documentHasGlobalCueContext = false
    private var documentHasTimestampMap: Boolean? = null
    private class VttPrefixContext {
        var nextLine = 0
        var nextOffset = 0
        var mapLine: String? = null
        var insideMetadata = false
        var previousBlank = true
        var cueActive = false
    }
    private var vttPrefixContext = VttPrefixContext()
    internal var vttPrefixLinesRead = 0L
        private set

    fun invalidateLineIndex(fromLine: Int = 0) {
        navigationLines = null
        indexedLines = fromLine.coerceIn(0, indexedLines)
        if (fromLine < vttPrefixContext.nextLine) vttPrefixContext = VttPrefixContext()
    }

    /** Cache global cue features once when a source document is installed. */
    fun prepareDocument(
        content: String,
        format: SubtitleParser.SubtitleFormat,
        preparedPrefix: IntArray? = null,
        preparedNavigation: IntArray? = null
    ) {
        documentFormat = format
        documentHasGlobalCueContext = hasGlobalCueContext(content, format)
        documentHasTimestampMap = format == SubtitleParser.SubtitleFormat.VTT &&
            content.contains("X-TIMESTAMP-MAP", ignoreCase = true)
        vttPrefixContext = VttPrefixContext()
        vttPrefixLinesRead = 0L
        cuePrefix = preparedPrefix ?: IntArray(1)
        indexedLines = cuePrefix.lastIndex
        navigationLines = preparedNavigation
    }

    fun preservesEntriesForBlankLineEdit(
        before: String,
        after: String,
        edit: EditorSourceTextEdit,
        undo: Boolean = false
    ): Boolean {
        val removed = if (undo) edit.insertedText else edit.deletedText
        val inserted = if (undo) edit.deletedText else edit.insertedText
        if (!removed.isBlank() || !inserted.isBlank() ||
            !(removed.any { it == '\n' || it == '\r' } || inserted.any { it == '\n' || it == '\r' })
        ) return false

        val start = edit.startOffset
        return when (currentFormat()) {
            SubtitleParser.SubtitleFormat.SRT, SubtitleParser.SubtitleFormat.VTT -> {
                // Blank lines inside a timed cue can affect its text. Trailing blanks are ignored.
                before.isBlankFrom(lineStartAtOffset(before, start)) &&
                    after.isBlankFrom(lineStartAtOffset(after, start))
            }
            else -> {
                // TXT and LRC ignore blank rows. Source-only formats without a row parser
                // also keep the same row model when only blank lines change.
                val oldLines = linesInEditRange(before, start, start + removed.length)
                val newLines = linesInEditRange(after, start, start + inserted.length)
                oldLines.filter(String::isNotBlank).toList() == newLines.filter(String::isNotBlank).toList()
            }
        }
    }

    private fun String.isBlankFrom(start: Int): Boolean {
        for (index in start until length) if (!this[index].isWhitespace()) return false
        return true
    }

    /**
     * Whether an edit must be interpreted with document-wide cue context.  The common path
     * stays block-local; LRC offsets and WebVTT cross-cue transformations use the established
     * full parser so their global semantics are retained.
     */
    fun requiresFullParse(
        before: String,
        after: String,
        format: SubtitleParser.SubtitleFormat,
        startOffset: Int,
        oldEndOffset: Int,
        newEndOffset: Int
    ): Boolean {
        if (format == SubtitleParser.SubtitleFormat.UNKNOWN ||
            format == SubtitleParser.SubtitleFormat.ASS ||
            format == SubtitleParser.SubtitleFormat.SSA
        ) return true
        if (documentFormat != format) prepareDocument(before, format)
        if (documentHasGlobalCueContext) return true

        val touchedLines = linesInEditRange(before, startOffset, oldEndOffset) +
            linesInEditRange(after, startOffset, newEndOffset)
        val globalMarkerChanged = when (format) {
            SubtitleParser.SubtitleFormat.LRC ->
                touchedLines.any(lrcOffsetPrefixPattern::containsMatchIn)
            SubtitleParser.SubtitleFormat.VTT -> {
                var timelineTouched = false
                val markerTouched = touchedLines.any { line ->
                    if (line.contains("X-TIMESTAMP-MAP", ignoreCase = true) ||
                        vttWordTimestampPattern.containsMatchIn(line)
                    ) true else {
                        if (!timelineTouched && "-->" in line &&
                            WebVttSubtitleFormatHandler.parseTimeLine(line) != null
                        ) timelineTouched = true
                        false
                    }
                }
                markerTouched || (timelineTouched &&
                    (hasDuplicateVttTimelines(before) || hasDuplicateVttTimelines(after)))
            }
            else -> false
        }
        if (globalMarkerChanged) {
            documentHasGlobalCueContext = true
            return true
        }
        return false
    }

    private fun hasGlobalCueContext(
        content: String,
        format: SubtitleParser.SubtitleFormat
    ): Boolean = when (format) {
        SubtitleParser.SubtitleFormat.LRC -> containsLrcOffset(content)
        SubtitleParser.SubtitleFormat.VTT ->
            vttWordTimestampPattern.containsMatchIn(content) || hasDuplicateVttTimelines(content)
        else -> false
    }

    private fun containsLrcOffset(content: String): Boolean {
        var cursor = 0
        while (cursor <= content.length) {
            val end = content.indexOfAny(charArrayOf('\r', '\n'), cursor)
                .takeIf { it >= 0 } ?: content.length
            if (lrcOffsetLinePattern.matches(content.substring(cursor, end).trimStart('\uFEFF'))) {
                return true
            }
            if (end >= content.length) break
            cursor = nextLineStart(content, end) ?: break
        }
        return false
    }

    private fun hasDuplicateVttTimelines(content: String): Boolean {
        val seen = HashSet<Pair<Long, Long>>()
        var cursor = 0
        while (cursor <= content.length) {
            val end = content.indexOfAny(charArrayOf('\r', '\n'), cursor)
                .takeIf { it >= 0 } ?: content.length
            val timeline = WebVttSubtitleFormatHandler.parseTimeLine(content.substring(cursor, end))
            if (timeline != null && !seen.add(timeline.startTime to timeline.endTime)) return true
            if (end >= content.length) break
            cursor = nextLineStart(content, end) ?: break
        }
        return false
    }

    /** Include markers inside a multi-line paste, scanning only the affected physical lines. */
    private fun linesInEditRange(content: String, startOffset: Int, endOffset: Int): Sequence<String> = sequence {
        var cursor = lineStartAtOffset(content, startOffset)
        val limit = endOffset.coerceIn(cursor, content.length)
        while (cursor <= content.length) {
            val end = lineEnd(content, cursor)
            yield(content.substring(cursor, end))
            if (end >= limit) break
            cursor = nextLineStart(content, end) ?: break
        }
    }

    fun resolve(startLine: Int, oldLineCount: Int, newLineCount: Int): Update? {
        // VTT timestamp maps and merged/roll-up cue groups depend on the whole document.
        // Let the existing debounced source parser resolve these edits with that context.
        if (currentFormat() == SubtitleParser.SubtitleFormat.VTT) return null
        if (oldLineCount != 1 || newLineCount != 1) return null
        val count = lineCount()
        if (startLine !in 0 until count) return null
        if (currentFormat() == SubtitleParser.SubtitleFormat.LRC) {
            val currentEntries = entries()
            val index = cueIndexBeforeLine(startLine)
            val current = currentEntries.getOrNull(index) ?: return null
            val parsed = parseBlock(lineText(startLine), format = currentFormat())
                .entries.singleOrNull() ?: return null
            if (parsed.startTime != current.startTime) return null
            if (index < currentEntries.lastIndex || current.endTimeModified) {
                return Update(index, current.copy(text = parsed.text))
            }
            return Update(index, parsed.copy(stableId = current.stableId))
        }

        var blockStart = startLine
        while (blockStart > 0 && lineText(blockStart - 1).isNotBlank()) blockStart--
        var blockEnd = startLine
        while (blockEnd + 1 < count && lineText(blockEnd + 1).isNotBlank()) blockEnd++
        val block = buildString {
            for (line in blockStart..blockEnd) {
                if (line > blockStart) append('\n')
                append(lineText(line))
            }
        }
        val parsed = parseBlock(block, format = currentFormat()).entries
        if (parsed.size != 1) return null

        val index = cueIndexBeforeLine(blockStart)
        val current = entries().getOrNull(index) ?: return null
        val updated = parsed.single().copy(stableId = current.stableId)
        if (currentFormat() == SubtitleParser.SubtitleFormat.TXT) {
            updated.startTime = index * TXT_ENTRY_DURATION_MS
            updated.endTime = updated.startTime + TXT_ENTRY_DURATION_MS
        }
        return Update(index, updated)
    }

    /**
     * Parse only the source block touched by an edit.  The editor already has the pre-edit
     * snapshot for history, so structural changes can compare the old and new block without
     * reparsing the document around it.
     */
    fun resolveBlock(
        before: String,
        after: String,
        startLine: Int,
        oldLineCount: Int,
        newLineCount: Int,
        oldStartOffset: Int? = null,
        newStartOffset: Int? = null,
        liveSource: Boolean = true
    ): BlockUpdate? {
        val format = currentFormat()
        if (format == SubtitleParser.SubtitleFormat.UNKNOWN ||
            format == SubtitleParser.SubtitleFormat.ASS ||
            format == SubtitleParser.SubtitleFormat.SSA
        ) return null

        if (oldStartOffset != null && newStartOffset != null) {
            // For physical edits the caller already knows the changed line. Around CRLF
            // boundaries the same character offset can refer to a different physical row.
            val hint = startLine.takeUnless {
                oldStartOffset != newStartOffset || before.getOrNull(oldStartOffset - 1) == '\r'
            }
            val oldBlock = blockTextAtOffset(before, oldStartOffset, oldLineCount, format, hint)
            val newBlock = blockTextAtOffset(after, newStartOffset, newLineCount, format, hint)
            val oldParsed = parseBlock(oldBlock.text, format = format).entries
            val newParsed = parseBlock(newBlock.text, format = format).entries
            // After a list-mode undo the hidden editor can be several revisions behind.
            val entryIndex = if (liveSource) cueIndexBeforeLine(newBlock.startLine) else
                countCuesBeforeOffset(after, newBlock.startOffset, format)
            val currentEntries = entries()
            if (entryIndex < 0 || entryIndex + oldParsed.size > currentEntries.size) return null
            val replacement = associateBlockStableIds(
                currentEntries, entryIndex, oldParsed, newParsed, format
            )
            if ((oldParsed.isNotEmpty() && newParsed.isEmpty()) ||
                (oldParsed.isEmpty() && replacement.isEmpty())
            ) return null
            return BlockUpdate(entryIndex, oldParsed.size, replacement)
        }

        val oldLines = splitLines(before)
        val newLines = splitLines(after)
        val oldBounds = blockBounds(oldLines, startLine, oldLineCount, format)
        val newBounds = blockBounds(newLines, startLine, newLineCount, format)
        val oldBlock = slice(before, oldLines, oldBounds, format)
        val newBlock = slice(after, newLines, newBounds, format)
        val oldParsed = parseBlock(oldBlock, format = format).entries
        val newParsed = parseBlock(newBlock, format = format).entries
        val entryIndex = countEntriesBefore(oldLines, oldBounds.first, format)
        val currentEntries = entries()
        if (entryIndex < 0 || entryIndex + oldParsed.size > currentEntries.size) return null

        val replacement = associateBlockStableIds(
            currentEntries, entryIndex, oldParsed, newParsed, format
        )
        if ((oldParsed.isNotEmpty() && newParsed.isEmpty()) ||
            (oldParsed.isEmpty() && replacement.isEmpty())
        ) return null
        return BlockUpdate(entryIndex, oldParsed.size, replacement)
    }

    private data class TextBlock(val text: String, val startLine: Int, val startOffset: Int)

    private fun associateBlockStableIds(
        currentEntries: List<SubtitleEntry>,
        entryIndex: Int,
        oldParsed: List<SubtitleEntry>,
        newParsed: List<SubtitleEntry>,
        format: SubtitleParser.SubtitleFormat
    ): List<SubtitleEntry> {
        val oldEnd = (entryIndex + oldParsed.size).coerceAtMost(currentEntries.size)
        val previous = if (entryIndex in 0..oldEnd) currentEntries.subList(entryIndex, oldEnd) else emptyList()
        val globallyTimed = if (format == SubtitleParser.SubtitleFormat.TXT) {
            newParsed.mapIndexed { index, entry ->
                entry.copy(
                    startTime = (entryIndex + index) * TXT_ENTRY_DURATION_MS,
                    endTime = (entryIndex + index + 1) * TXT_ENTRY_DURATION_MS
                )
            }
        } else if (format == SubtitleParser.SubtitleFormat.LRC) {
            val oldLast = oldParsed.lastOrNull()
            val currentLast = previous.lastOrNull()
            val newLast = newParsed.lastOrNull()
            // The final line in the block may only be there to infer its neighbor's end.
            // Its own end depends on the text and time tags beyond the block.
            if (oldLast != null && currentLast != null && newLast != null &&
                oldLast.startTime == currentLast.startTime && oldLast.text == currentLast.text &&
                oldLast.startTime == newLast.startTime && oldLast.text == newLast.text &&
                oldLast.endTime == newLast.endTime && !newLast.endTimeModified
            ) {
                newParsed.dropLast(1) + newLast.copy(
                    endTime = currentLast.endTime,
                    endTimeModified = currentLast.endTimeModified
                )
            } else newParsed
        } else newParsed

        // A one-row-to-two-row split creates two new subtitle identities. For other structural
        // edits, match only against rows inside the replaced block; never borrow an ID from the
        // untouched suffix that remains in the document.
        val isSplitIntoTwo = oldParsed.size == 1 && globallyTimed.size == 2
        if (isSplitIntoTwo) return globallyTimed.map { it.copy() }
        if (oldParsed.size == globallyTimed.size) {
            return globallyTimed.mapIndexed { index, entry ->
                entry.copy(stableId = previous.getOrNull(index)?.stableId ?: entry.stableId)
            }
        }
        return SubtitleEntryOps.retainStableIds(previous, globallyTimed)
    }

    /** Extract only the affected block from the source string; do not split the whole document. */
    private fun blockTextAtOffset(
        content: String,
        offset: Int,
        affectedCount: Int,
        format: SubtitleParser.SubtitleFormat,
        lineHint: Int?
    ): TextBlock {
        if (content.isEmpty()) return TextBlock("", 0, 0)
        var start = lineStartAtOffset(content, offset)
        var startLine = lineHint ?: lineIndexAtOffset(content, offset)
        var end = lineEnd(content, start)
        repeat(affectedCount.coerceAtLeast(1) - 1) {
            val next = nextLineStart(content, end) ?: return@repeat
            end = lineEnd(content, next)
        }
        if (format == SubtitleParser.SubtitleFormat.TXT) {
            return TextBlock(content.substring(start, end), startLine, start)
        }
        if (format == SubtitleParser.SubtitleFormat.LRC) {
            while (start > 0) {
                val previousStart = previousLineStart(content, start) ?: break
                val previousEnd = lineEnd(content, previousStart)
                if (lrcTimeTagPattern.containsMatchIn(content.substring(previousStart, previousEnd))) {
                    start = previousStart
                    startLine--
                    break
                }
                start = previousStart
                startLine--
            }
            while (true) {
                val next = nextLineStart(content, end) ?: break
                end = lineEnd(content, next)
                if (hasLrcTimeTag(content.substring(next, end))) break
            }
        } else {
            val touchesSeparator = content.substring(start, end).lineSequence().any { it.isBlank() }
            while (start > 0) {
                val previousStart = previousLineStart(content, start) ?: break
                val previousEnd = lineEnd(content, previousStart)
                if (content.substring(previousStart, previousEnd).isBlank()) break
                start = previousStart
                startLine--
            }
            while (true) {
                val next = nextLineStart(content, end) ?: break
                val nextEnd = lineEnd(content, next)
                if (content.substring(next, nextEnd).isBlank()) break
                end = nextEnd
            }
            if (touchesSeparator) {
                val previousStart = previousLineStart(content, start)
                if (previousStart != null) {
                    start = previousStart
                    startLine--
                }
            }
        }
        val body = content.substring(start, end)
        return TextBlock(
            if (format == SubtitleParser.SubtitleFormat.VTT &&
                (start != 0 || !body.trimStart('\uFEFF').startsWith("WEBVTT", ignoreCase = true))
            ) vttParsePrefix(content, startLine) + body else body,
            startLine, start
        )
    }

    /** Carry the active map, extending the unchanged prefix only as far as this block. */
    private fun vttParsePrefix(content: String, startLine: Int): String {
        if (documentHasTimestampMap == false) return "WEBVTT\n\n"
        val target = startLine.coerceAtLeast(0)
        if (target < vttPrefixContext.nextLine) vttPrefixContext = VttPrefixContext()
        val context = vttPrefixContext
        while (context.nextLine < target && context.nextOffset < content.length) {
            val end = lineEnd(content, context.nextOffset)
            val line = content.substring(context.nextOffset, end)
            val trimmed = (if (context.nextLine == 0) line.removePrefix("\uFEFF") else line).trim()
            vttPrefixLinesRead++
            when {
                trimmed.isEmpty() -> context.insideMetadata = false
                context.insideMetadata -> Unit
                (context.previousBlank || !context.cueActive) && VTT_METADATA_MARKERS.any {
                    trimmed == it || trimmed.startsWith("$it ")
                } -> {
                    context.insideMetadata = true
                    context.cueActive = false
                }
                trimmed.startsWith("X-TIMESTAMP-MAP", ignoreCase = true) &&
                    WebVttSubtitleFormatHandler.isTimestampMap(trimmed) -> {
                    context.mapLine = trimmed
                    context.cueActive = false
                }
                !context.cueActive && "-->" in line &&
                    WebVttSubtitleFormatHandler.parseTimeLine(line) != null -> context.cueActive = true
            }
            context.previousBlank = trimmed.isEmpty()
            context.nextLine++
            context.nextOffset = nextLineStart(content, end) ?: content.length
        }
        return buildString {
            append("WEBVTT\n")
            context.mapLine?.let { append(it).append('\n') }
            append('\n')
        }
    }

    private fun lineStartAtOffset(content: String, offset: Int): Int {
        var index = offset.coerceIn(0, content.length)
        while (index > 0 && content[index - 1] != '\n' && content[index - 1] != '\r') index--
        return index
    }

    private fun lineIndexAtOffset(content: String, offset: Int): Int {
        var count = 0
        var index = 0
        val end = offset.coerceIn(0, content.length)
        while (index < end) {
            if (content[index] == '\r') {
                count++
                if (index + 1 < end && content[index + 1] == '\n') index++
            } else if (content[index] == '\n') count++
            index++
        }
        return count
    }

    private fun lineEnd(content: String, start: Int): Int {
        var index = start.coerceIn(0, content.length)
        while (index < content.length && content[index] != '\r' && content[index] != '\n') index++
        return index
    }

    private fun nextLineStart(content: String, end: Int): Int? {
        if (end >= content.length) return null
        var index = end
        if (content[index] == '\r' && index + 1 < content.length && content[index + 1] == '\n') index++
        return index + 1
    }

    private fun previousLineStart(content: String, start: Int): Int? {
        if (start <= 0) return null
        var index = start - 1
        if (index >= 0 && content[index] == '\n' && index > 0 && content[index - 1] == '\r') index--
        while (index > 0 && content[index - 1] != '\n' && content[index - 1] != '\r') index--
        return index
    }

    private fun splitLines(content: String): List<String> =
        content.replace("\r\n", "\n").replace('\r', '\n').split('\n')

    private fun slice(
        content: String,
        lines: List<String>,
        bounds: IntRange,
        format: SubtitleParser.SubtitleFormat
    ): String {
        val body = if (lines.isEmpty() || bounds.first > bounds.last || bounds.first !in lines.indices) {
            ""
        } else {
            lines.subList(bounds.first, (bounds.last + 1).coerceAtMost(lines.size)).joinToString("\n")
        }
        return if (format == SubtitleParser.SubtitleFormat.VTT &&
            (bounds.first != 0 || !body.trimStart('\uFEFF').startsWith("WEBVTT", ignoreCase = true))
        ) {
            vttParsePrefix(content, bounds.first) + body
        } else body
    }
    private fun blockBounds(
        lines: List<String>,
        startLine: Int,
        affectedCount: Int,
        format: SubtitleParser.SubtitleFormat
    ): IntRange {
        if (lines.isEmpty()) return 0..-1
        val safeStart = startLine.coerceIn(0, lines.lastIndex)
        val safeEnd = (safeStart + affectedCount.coerceAtLeast(1) - 1).coerceIn(safeStart, lines.lastIndex)
        if (format == SubtitleParser.SubtitleFormat.TXT) return safeStart..safeEnd

        if (format == SubtitleParser.SubtitleFormat.LRC) {
            var first = safeStart
            var last = safeEnd
            while (first > 0 && !hasLrcTimeTag(lines[first])) first--
            while (last + 1 < lines.size && !hasLrcTimeTag(lines[last + 1])) last++
            if (first > 0 && hasLrcTimeTag(lines[first - 1])) first--
            while (last + 1 < lines.size && hasLrcTimeTag(lines[last + 1])) last++
            return first..last
        }

        var first = safeStart
        var last = safeEnd
        while (first > 0 && lines[first - 1].isNotBlank()) first--
        while (last + 1 < lines.size && lines[last + 1].isNotBlank()) last++
        // Include neighboring cues only when the edit touches a blank separator. A normal
        // subtitle line split should replace one cue; deleting/inserting a separator may merge
        // or split two cues and therefore needs both sides of the boundary.
        val touchesSeparator = (safeStart..safeEnd).any { lines[it].isBlank() }
        if (touchesSeparator) {
            if (first > 0) {
                var previous = first - 1
                while (previous > 0 && lines[previous - 1].isNotBlank()) previous--
                first = previous
            }
            if (last + 1 < lines.size) {
                var next = last + 1
                while (next + 1 < lines.size && lines[next + 1].isNotBlank()) next++
                last = next
            }
        }
        return first..last
    }

    private fun hasLrcTimeTag(line: String): Boolean = lrcTimeTagPattern.containsMatchIn(line)

    private fun countEntriesBefore(
        lines: List<String>,
        lineIndex: Int,
        format: SubtitleParser.SubtitleFormat
    ): Int {
        var count = 0
        for (index in 0 until lineIndex.coerceIn(0, lines.size)) {
            count += cueCount(lines[index], format)
        }
        return count
    }

    private fun countCuesBeforeOffset(content: String, limit: Int, format: SubtitleParser.SubtitleFormat): Int {
        var cursor = 0
        var count = 0
        while (cursor < limit) {
            val end = lineEnd(content, cursor)
            count += cueCount(content.substring(cursor, end), format)
            cursor = nextLineStart(content, end) ?: break
        }
        return count
    }

    // The edit prefix counts raw cues. Some formats reorder or combine them for display.
    private fun navigationLines(format: SubtitleParser.SubtitleFormat): IntArray? {
        if (format != SubtitleParser.SubtitleFormat.LRC && format != SubtitleParser.SubtitleFormat.VTT) return null
        return navigationLines ?: prepareNavigation(
            format, lineCount(), lineText, showBlankLyrics(), entries().size
        ).also { navigationLines = it }
    }

    /** Map a list row to its timeline, including its SRT number or VTT identifier when present. */
    fun sourceLineForEntry(position: Int): Int {
        val count = lineCount()
        if (position < 0 || count == 0) return 0
        val format = currentFormat()
        navigationLines(format)?.getOrNull(position)?.let { return it }
        while (indexedLines < count && cuePrefix[indexedLines] <= position) extendPrefix(format)
        var low = 0
        var high = indexedLines
        while (low < high) {
            val middle = (low + high) ushr 1
            if (cuePrefix[middle] <= position) low = middle + 1 else high = middle
        }
        val timeline = (low - 1).coerceIn(0, count - 1)
        return if (timeline > 0 && isCueLabel(timeline - 1, format)) timeline - 1 else timeline
    }

    fun entryForSourceLine(line: Int): Int {
        if (line < 0 || line >= lineCount()) return 0
        val format = currentFormat()
        navigationLines(format)?.takeIf { it.isNotEmpty() }?.let { starts ->
            // A repeated lyric can represent several entries. Prefer its first occurrence.
            var closest = -1
            var entry = 0
            for (i in starts.indices) {
                if (starts[i] == line) return i
                if (starts[i] < line && starts[i] > closest) {
                    closest = starts[i]
                    entry = i
                }
            }
            return entry
        }
        val preceding = cueIndexBeforeLine(line)
        val startsCue = cueCount(lineText(line), format) > 0 || isCueLabel(line, format)
        return (if (startsCue) preceding else preceding - 1).coerceAtLeast(0)
    }

    private fun isCueLabel(line: Int, format: SubtitleParser.SubtitleFormat): Boolean {
        if (line + 1 >= lineCount()) return false
        val label = lineText(line)
        val candidate = when (format) {
            SubtitleParser.SubtitleFormat.SRT -> label.removePrefix("\uFEFF").trim().toIntOrNull() != null
            SubtitleParser.SubtitleFormat.VTT -> label.isNotBlank() && "-->" !in label &&
                !(line == 0 && label.removePrefix("\uFEFF").startsWith("WEBVTT", ignoreCase = true))
            else -> false
        }
        return candidate && cueCount(lineText(line + 1), format) > 0
    }

    private fun extendPrefix(format: SubtitleParser.SubtitleFormat) {
        if (indexedLines + 1 >= cuePrefix.size) cuePrefix = cuePrefix.copyOf(cuePrefix.size * 2)
        cuePrefix[indexedLines + 1] = cuePrefix[indexedLines] + cueCount(lineText(indexedLines), format)
        indexedLines++
    }

    private fun cueIndexBeforeLine(lineIndex: Int): Int {
        val count = lineCount()
        if (lineIndex >= count) return entries().size
        val target = lineIndex.coerceAtLeast(0)
        val format = currentFormat()
        if (cuePrefix.size <= target) cuePrefix = cuePrefix.copyOf(maxOf(target + 1, cuePrefix.size * 2))
        while (indexedLines < target) extendPrefix(format)
        return cuePrefix[target]
    }

    companion object {
        fun prepareNavigation(
            format: SubtitleParser.SubtitleFormat, size: Int, textAt: (Int) -> String,
            showBlankLyrics: Boolean, entryCount: Int, prefix: IntArray? = null
        ): IntArray? = when (format) {
            SubtitleParser.SubtitleFormat.LRC ->
                LrcSubtitleFormatHandler.lyricSourceLines(size, textAt, showBlankLyrics)
            SubtitleParser.SubtitleFormat.VTT -> {
                val rawCount = prefix?.last() ?: (0 until size).sumOf { cueCount(textAt(it), format, false) }
                if (rawCount == entryCount) IntArray(0) else {
                    val cues = WebVttSubtitleFormatHandler.parse(List(size, textAt)).cues
                    IntArray(cues.size) { cues[it].first().run { identifierLineIndex ?: timeLineIndex } }
                }
            }
            else -> null
        }

        /** Prepared alongside the native source rows, before publishing either to the UI. */
        fun prepareCuePrefix(format: SubtitleParser.SubtitleFormat, size: Int, textAt: (Int) -> String, showBlankLyrics: Boolean = false): IntArray {
            val prefix = IntArray(size + 1)
            for (line in 0 until size) prefix[line + 1] = prefix[line] + cueCount(textAt(line), format, showBlankLyrics)
            return prefix
        }

        // Caption text can contain arrows. Count only timelines accepted by the format,
        // including non-canonical arrows supported by the SRT parser.
        private fun cueCount(line: String, format: SubtitleParser.SubtitleFormat, showBlankLyrics: Boolean): Int = when (format) {
            SubtitleParser.SubtitleFormat.SRT -> if ('>' in line &&
                (isCanonicalCueTimeline(line, vtt = false) || SrtSubtitleFormatHandler.parseTimeLine(line) != null)
            ) 1 else 0
            SubtitleParser.SubtitleFormat.VTT -> if ("-->" in line &&
                (isCanonicalCueTimeline(line, vtt = true) || WebVttSubtitleFormatHandler.parseTimeLine(line) != null)
            ) 1 else 0
            SubtitleParser.SubtitleFormat.LRC -> LrcSubtitleFormatHandler.lyricCueCount(line, showBlankLyrics)
            SubtitleParser.SubtitleFormat.TXT -> if (line.isNotBlank()) 1 else 0
            else -> 0
        }

        private const val TXT_ENTRY_DURATION_MS = 3_000L
        private val VTT_METADATA_MARKERS = listOf("NOTE", "STYLE", "REGION")
    }
}
