package com.subtitleedit.util

import com.subtitleedit.util.WhisperRecognizer.SubtitleSegment
import java.util.concurrent.CancellationException

/** Recover an individual Fun-ASR window without changing neighboring subtitle boundaries. */
internal object FunAsrNanoRecovery {
    // A short repeated word or a sustained vowel can be intentional. Only flag long loops.
    private const val MIN_LOOP_CHARS = 24
    private const val MIN_COPIES = 6
    private const val MAX_PERIOD = 16

    /** Return null for ordinary speech. Retain one copy of a runaway suffix as a fallback. */
    fun withoutRepeatLoop(text: String): String? {
        val end = text.trimEnd().length
        if (end < MIN_LOOP_CHARS) return null
        // Check the original suffix first, since punctuation can itself be the loop.
        findLoop(text, end)?.let { return it }
        val speechEnd = text.trimEnd { it.isWhitespace() || it in "。.,，、！？!?…" }.length
        return if (speechEnd < end) findLoop(text, speechEnd) else null
    }

    private fun findLoop(text: String, end: Int): String? {
        for (period in 1..minOf(MAX_PERIOD, end / MIN_COPIES)) {
            var start = end - period
            while (start >= period && text.regionMatches(start - period, text, start, period)) {
                start -= period
            }
            if (end - start >= maxOf(MIN_LOOP_CHARS, period * MIN_COPIES)) {
                return text.take(start + period).trimEnd().takeIf { it.hasSpeech() }.orEmpty()
            }
        }
        return null
    }

    private fun String.hasSpeech() = any { it.isLetterOrDigit() && it != 'ー' }

    fun recoverText(
        text: String,
        retry: () -> String?,
        onFailure: (Exception) -> Unit,
    ): String {
        val fallback = withoutRepeatLoop(text) ?: return text
        val candidate = attempt(onFailure, retry)?.trim()
        return if (candidate == null || !candidate.hasSpeech() || withoutRepeatLoop(candidate) != null) {
            fallback
        } else {
            candidate
        }
    }

    fun alignOrKeepText(
        text: String,
        startTimeMs: Long,
        endTimeMs: Long,
        onFailure: (Exception) -> Unit,
        align: () -> List<SubtitleSegment>,
    ): List<SubtitleSegment> {
        if (text.isBlank()) return emptyList()
        return attempt(onFailure, align).orEmpty().ifEmpty {
            listOf(SubtitleSegment(startTimeMs, endTimeMs, text))
        }
    }

    fun <T> attempt(onFailure: (Exception) -> Unit, action: () -> T): T? = try {
        action()
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (failure: Exception) {
        onFailure(failure)
        null
    }
}
