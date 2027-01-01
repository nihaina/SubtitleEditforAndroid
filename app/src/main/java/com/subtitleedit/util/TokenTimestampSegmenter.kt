package com.subtitleedit.util

import kotlin.math.roundToLong

internal object TokenTimestampSegmenter {

    data class Segment(
        val startTimeMs: Long,
        val endTimeMs: Long,
        val text: String,
        val parts: List<TimedTextPart> = emptyList(),
    )

    fun fromTokens(
        tokens: Array<String>,
        timestamps: FloatArray,
        durations: FloatArray,
        audioStartTimeMs: Long,
        audioEndTimeMs: Long,
        preserveWordBoundaries: Boolean = false,
    ): List<Segment> {
        if (
            tokens.isEmpty() ||
            tokens.size != timestamps.size ||
            audioEndTimeMs <= audioStartTimeMs
        ) {
            return emptyList()
        }

        val alignedTokens = tokens.indices.mapNotNull { index ->
            val timestamp = timestamps[index]
            val duration = durations.getOrNull(index)
                ?.takeIf { it.isFinite() && it > 0f }
                ?: 0f
            if (!timestamp.isFinite()) {
                null
            } else {
                TimedToken(
                    text = normalizeToken(tokens[index]),
                    startTimeMs = (timestamp.coerceAtLeast(0f) * 1000f).roundToLong(),
                    durationMs = (duration * 1000f).roundToLong().coerceAtLeast(1L)
                )
            }
        }.filter { it.text.isNotEmpty() }
        if (alignedTokens.isEmpty()) return emptyList()

        val maxLocalTimeMs = audioEndTimeMs - audioStartTimeMs
        val boundaryContextMs = 100L
        var previousStartTimeMs = 0L
        val normalizedTokens = alignedTokens.map { token ->
            val normalizedStartTimeMs = token.startTimeMs
                .coerceIn(0L, maxLocalTimeMs - 1L)
                .coerceAtLeast(previousStartTimeMs)
            val normalizedEndTimeMs = (normalizedStartTimeMs + token.durationMs)
                .coerceIn(normalizedStartTimeMs + 1L, maxLocalTimeMs)
            previousStartTimeMs = normalizedStartTimeMs
            token.copy(
                startTimeMs = normalizedStartTimeMs,
                endTimeMs = normalizedEndTimeMs
            )
        }

        val segments = mutableListOf<Segment>()
        var segmentStartTimeMs = audioStartTimeMs +
            (normalizedTokens.first().startTimeMs - boundaryContextMs).coerceAtLeast(0L)
        var currentText = StringBuilder()
        var currentParts = mutableListOf<TimedTextPart>()

        normalizedTokens.forEachIndexed { index, token ->
            currentText.append(token.text)
            currentParts += TimedTextPart(
                text = token.text,
                startTimeMs = if (currentParts.isEmpty()) segmentStartTimeMs else audioStartTimeMs + token.startTimeMs,
                endTimeMs = audioStartTimeMs + token.endTimeMs,
                alignedStartTimeMs = audioStartTimeMs + token.startTimeMs,
                alignedEndTimeMs = audioStartTimeMs + token.endTimeMs,
                // Trimming a standalone word marker must not lose the space before the next token.
                spaceBefore = if (preserveWordBoundaries && index > 0) {
                    token.text.first().isWhitespace() || normalizedTokens[index - 1].text.last().isWhitespace()
                } else null,
            )
            val next = normalizedTokens.getOrNull(index + 1)
            val blankGapMs = next?.let { it.startTimeMs - token.endTimeMs }
            if (next != null && blankGapMs != null && blankGapMs >= 0L) {
                val boundaryExtensionMs = minOf(boundaryContextMs, blankGapMs / 2L)
                addSegment(
                    output = segments,
                    startTimeMs = segmentStartTimeMs,
                    endTimeMs = audioStartTimeMs + token.endTimeMs + boundaryExtensionMs,
                    text = currentText.toString(),
                    parts = currentParts,
                )
                currentText = StringBuilder()
                currentParts = mutableListOf()
                segmentStartTimeMs = audioStartTimeMs + next.startTimeMs - boundaryExtensionMs
            }
        }

        addSegment(
            output = segments,
            startTimeMs = segmentStartTimeMs,
            endTimeMs = audioStartTimeMs + minOf(
                maxLocalTimeMs,
                normalizedTokens.last().endTimeMs + boundaryContextMs
            ),
            text = currentText.toString(),
            parts = currentParts,
        )
        return segments
    }

    fun mergeSegments(
        segments: List<Segment>,
        maxGapMs: Int,
        smart: Boolean = false,
        maxCharacters: Int? = null,
        splitOnPunctuation: Boolean = true,
        punctuationMarks: Set<Int> = AsrPunctuationOptions.defaultCodePoints
    ): List<Segment> = TimedTextMergePolicy.merge(
        segments, maxGapMs, smart, maxCharacters,
        start = { it.startTimeMs },
        end = { it.endTimeMs },
        text = { it.text },
        combine = { current, next ->
            val mergedText = joinText(current.text, next.text, next.parts.firstOrNull()?.spaceBefore)
            current.copy(
                endTimeMs = maxOf(current.endTimeMs, next.endTimeMs),
                text = mergedText,
                parts = TimedTextSplitter.join(
                    sourceParts(current), sourceParts(next),
                    mergedText.substring(current.text.length, mergedText.length - next.text.length),
                ),
            )
        },
        split = { segment, index ->
            val (left, right) = TimedTextSplitter.split(sourceParts(segment), index)
            segment.copy(startTimeMs = left.startTimeMs, endTimeMs = left.endTimeMs, text = left.text, parts = left.parts) to
                segment.copy(startTimeMs = right.startTimeMs, endTimeMs = right.endTimeMs, text = right.text, parts = right.parts)
        },
        splitOnPunctuation = splitOnPunctuation,
        punctuationMarks = punctuationMarks,
    )

    private fun sourceParts(segment: Segment): List<TimedTextPart> = TimedTextSplitter.sourceParts(
        segment.text, segment.startTimeMs, segment.endTimeMs, parts = segment.parts,
    )

    private fun addSegment(
        output: MutableList<Segment>,
        startTimeMs: Long,
        endTimeMs: Long,
        text: String,
        parts: List<TimedTextPart>,
    ) {
        val normalizedText = text.trim()
        if (normalizedText.isEmpty()) return
        output += Segment(
            startTimeMs = startTimeMs,
            endTimeMs = endTimeMs.coerceAtLeast(startTimeMs + 1L),
            text = normalizedText,
            parts = TimedTextSplitter.trim(parts).let { trimmed ->
                trimmed.mapIndexed { index, part ->
                    part.copy(
                        startTimeMs = if (index == 0) startTimeMs else part.startTimeMs,
                        endTimeMs = if (index == trimmed.lastIndex) endTimeMs else part.endTimeMs,
                    )
                }
            },
        )
    }

    private fun joinText(left: String, right: String, spaceBefore: Boolean?): String {
        if (left.isEmpty()) return right
        if (right.isEmpty()) return left
        val needsSpace = spaceBefore ?: (left.last().isLetterOrDigit() && right.first().isLetterOrDigit() &&
            left.last().code < 128 && right.first().code < 128)
        return if (needsSpace) "$left $right" else left + right
    }

    private fun normalizeToken(token: String): String = token
        .replace('\u2581', ' ')
        .replace('\u0120', ' ')

    private data class TimedToken(
        val text: String,
        val startTimeMs: Long,
        val durationMs: Long,
        val endTimeMs: Long = startTimeMs + durationMs
    )
}
