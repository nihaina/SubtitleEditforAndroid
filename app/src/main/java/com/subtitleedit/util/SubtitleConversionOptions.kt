package com.subtitleedit.util

import com.subtitleedit.model.SubtitleEntry
import com.subtitleedit.util.SubtitleConversionOptions.Operation
import com.subtitleedit.util.SubtitleFormattingTagOps.Kind
import java.text.BreakIterator
import java.util.Locale
import kotlin.math.abs

internal data class SubtitleConversionOptions(
    val enabled: Set<Operation> = emptySet(),
    val deleteFirst: Int = 1,
    val deleteLast: Int = 0,
    val deleteContaining: String = "",
    val formattingToRemove: Set<Kind> = emptySet(),
    val unbreakShortSentencesOnly: Boolean = false,
    val offsetMs: Long = 0L,
    val offsetForward: Boolean = true,
    val sameTextMaxGapMs: Int = 250,
    val includeIncrementingLines: Boolean = true,
    val sameTimeMaxDifferenceMs: Int = 500,
    val makeDialogue: Boolean = false,
    val autoBreak: Boolean = true
) {
    enum class Operation {
        DELETE_LINES, REMOVE_FORMATTING, UNBREAK_LINES, OFFSET, MERGE_SAME_TEXT, MERGE_SAME_TIMES
    }

    val activeOperations: Set<Operation>
        get() = enabled.filterTo(mutableSetOf()) {
            when (it) {
                Operation.DELETE_LINES -> deleteFirst > 0 || deleteLast > 0 || deleteContaining.isNotBlank()
                Operation.REMOVE_FORMATTING -> formattingToRemove.isNotEmpty()
                Operation.OFFSET -> offsetMs > 0
                else -> true
            }
        }
}

/** Ports the selected Subtitle Edit batch actions in their execution order. */
internal object SubtitleConversionOperations {
    private val repeatedSpace = Regex("[ \\t]+")
    private val joinedFormatTags = Regex("</([ibu])> ?<\\1>")
    private val htmlTag = Regex("<[^>]*>")
    private val formattingTag = Regex("""<[^>]*>|\{\\[^}]*\}""")
    private val alignmentTag = Regex("\\{\\\\an[1-9]\\}")
    private val cueSettingSeparator = Regex("\\s+")
    private val webVttAlignmentSettings = setOf("align", "position", "line")
    private val shortLinePunctuation = setOf('.', '?', '!', ':', ';', '…', '♪', '♫', '。', '？', '！', '：', '；')

    fun apply(
        entries: List<SubtitleEntry>,
        options: SubtitleConversionOptions
    ): List<SubtitleEntry> {
        val active = options.activeOperations
        if (active.isEmpty()) return entries
        var result = entries
        if (Operation.DELETE_LINES in active) {
            result = result.drop(options.deleteFirst).dropLast(options.deleteLast)
            if (options.deleteContaining.isNotBlank()) {
                result = result.filterNot { options.deleteContaining in it.text }
            }
        }
        if (Operation.REMOVE_FORMATTING in active) {
            val kinds = if (Kind.ALL in options.formattingToRemove) setOf(Kind.ALL) else options.formattingToRemove
            result = result.map { entry ->
                val settings = when {
                    Kind.ALL in kinds -> ""
                    Kind.ALIGNMENT in kinds && entry.cueSettings.isNotBlank() ->
                        entry.cueSettings.split(cueSettingSeparator).filterNot {
                            it.substringBefore(':') in webVttAlignmentSettings
                        }.joinToString(" ")
                    else -> entry.cueSettings
                }
                entry.copy(
                    text = kinds.fold(entry.text, SubtitleFormattingTagOps::remove),
                    cueSettings = settings
                )
            }
        }
        if (Operation.OFFSET in active) {
            val delta = if (options.offsetForward) options.offsetMs else -options.offsetMs
            result = result.map { entry ->
                entry.copy(
                    startTime = entry.startTime + delta,
                    endTime = entry.endTime + delta
                )
            }
        }
        if (Operation.MERGE_SAME_TEXT in active) {
            result = mergeSameText(result, options)
        }
        if (Operation.MERGE_SAME_TIMES in active) {
            result = mergeSameTimes(result, options)
        }
        if (Operation.UNBREAK_LINES in active) {
            result = result.map { entry ->
                if (options.unbreakShortSentencesOnly && !isShortSentence(entry.text)) entry
                else entry.copy(text = unbreak(entry.text))
            }
        }
        return result.mapIndexed { index, entry ->
            if (entry.index == index + 1) entry else entry.copy(index = index + 1)
        }
    }

    private fun mergeSameText(
        entries: List<SubtitleEntry>,
        options: SubtitleConversionOptions
    ): List<SubtitleEntry> = buildList {
        entries.forEach { next ->
            val current = lastOrNull()
            val mergedText = current?.let { mergeText(it, next, options) }
            if (current != null && mergedText != null) {
                this[lastIndex] = current.copy(endTime = next.endTime, text = mergedText)
            } else {
                add(next)
            }
        }
    }

    private fun mergeText(
        current: SubtitleEntry,
        next: SubtitleEntry,
        options: SubtitleConversionOptions
    ): String? {
        if (next.startTime - current.endTime > options.sameTextMaxGapMs) return null
        val currentText = htmlTag.replace(current.text.trim(), "")
        val nextText = htmlTag.replace(next.text.trim(), "")
        if (currentText.equals(nextText, ignoreCase = true)) return next.text
        if (!options.includeIncrementingLines || currentText.isEmpty() || nextText.isEmpty()) return null
        if (nextText.startsWith(currentText, ignoreCase = true)) return next.text
        return current.text.takeIf {
            '\n' in currentText && currentText.substringAfterLast('\n').equals(nextText, ignoreCase = true)
        }
    }

    private fun mergeSameTimes(
        entries: List<SubtitleEntry>,
        options: SubtitleConversionOptions
    ): List<SubtitleEntry> = buildList {
        val difference = options.sameTimeMaxDifferenceMs.toLong()
        entries.forEach { next ->
            val first = lastOrNull()
            if (first != null &&
                abs(next.startTime - first.startTime) <= difference &&
                abs(next.endTime - first.endTime) <= difference
            ) {
                val text = joinMergedCues(first.text, alignmentTag.replace(next.text, ""), options.makeDialogue)
                this[lastIndex] = first.copy(
                    endTime = next.endTime,
                    text = if (options.autoBreak) autoBreak(text) else text
                )
            } else {
                add(next)
            }
        }
    }

    private fun joinMergedCues(first: String, second: String, dialogue: Boolean): String {
        val commonItalic = first.startsWith("<i>") && first.endsWith("</i>") &&
            second.startsWith("<i>") && second.endsWith("</i>")
        val left = if (commonItalic) first.removeSuffix("</i>") else first
        val right = if (commonItalic) second.removePrefix("<i>") else second
        if (!dialogue) return "$left\n$right"
        return (if (left.startsWith('-')) left else "- $left") + "\n- $right"
    }

    private fun isShortSentence(text: String): Boolean {
        if ('\n' !in text && '\r' !in text) return false
        val plain = SubtitleFormattingTagOps.remove(text, Kind.ALL)
        val oneLine = plain.lineSequence().joinToString(" ").replace(repeatedSpace, " ")
        if (oneLine.codePointCount(0, oneLine.length) >= SHORT_LINE_LENGTH) return false
        val body = plain.trimEnd().trimEnd { it in shortLinePunctuation && it !in "…♪♫" }.trimStart('-')
        return body.none { it in shortLinePunctuation } &&
            body.lineSequence().drop(1).none { it.trimStart().startsWith('-') } &&
            !((body.startsWith('[') && "]\n" in body) || (body.startsWith('(') && ")\n" in body)) &&
            (body == body.lowercase(Locale.ROOT) || body != body.uppercase(Locale.ROOT))
    }

    private fun unbreak(text: String): String {
        if ('\n' !in text && '\r' !in text) return text
        val joined = text.lineSequence().joinToString(" ") { it.trim() }.replace(repeatedSpace, " ")
        return joinedFormatTags.replace(joined, " ")
    }

    private fun autoBreak(text: String): String {
        if (text.lineSequence().drop(1).any { it.trimStart().startsWith('-') }) return text
        val joined = unbreak(text)
        val joinedLength = visibleLength(joined)
        if (joinedLength < SHORT_LINE_LENGTH) return joined
        if (joinedLength > 2 * MAX_LINE_LENGTH + 1) return text
        val lines = text.lines()
        if (lines.size == 2 && lines.all { visibleLength(it) <= MAX_LINE_LENGTH }) return text
        val tags = formattingTag.findAll(joined).map { it.range }.toList()
        val breaks = BreakIterator.getLineInstance(Locale.ROOT).apply { setText(joined) }
        var bestPosition = -1
        var bestDifference = Int.MAX_VALUE
        var position = breaks.first()
        while (position != BreakIterator.DONE) {
            if (position in 1 until joined.length && tags.none { position > it.first && position <= it.last }) {
                val left = visibleLength(joined.substring(0, position).trimEnd())
                val right = visibleLength(joined.substring(position).trimStart())
                if (left in 1..MAX_LINE_LENGTH && right in 1..MAX_LINE_LENGTH) {
                    val candidateDifference = abs(left - right)
                    if (candidateDifference < bestDifference) {
                        bestPosition = position
                        bestDifference = candidateDifference
                    }
                }
            }
            position = breaks.next()
        }
        if (bestPosition < 0) return text
        return joined.substring(0, bestPosition).trimEnd() + "\n" + joined.substring(bestPosition).trimStart()
    }

    private fun visibleLength(text: String): Int {
        val visible = SubtitleFormattingTagOps.remove(text, Kind.ALL)
        return visible.codePointCount(0, visible.length)
    }

    private const val SHORT_LINE_LENGTH = 33
    private const val MAX_LINE_LENGTH = 43
}
