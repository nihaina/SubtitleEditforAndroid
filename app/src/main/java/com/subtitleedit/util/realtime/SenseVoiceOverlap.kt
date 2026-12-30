package com.subtitleedit.util.realtime

import com.subtitleedit.util.asr.ASR_SAMPLE_RATE
import java.text.Normalizer
import kotlin.math.abs

private fun ms(value: Int) = value * ASR_SAMPLE_RATE / 1000

/** Group contiguous Latin subwords before comparing words. Keep the original token indices for output. */
private data class Word(val key: String, val first: Int, val last: Int, val start: Long, val end: Long) {
    val numeric get() = key.all(Char::isDigit)
    fun matches(other: Word, tolerance: Int) = key == other.key && abs(start - other.start) <= tolerance
}

private fun List<SpeechToken>.words(): List<Word> {
    val words = ArrayList<Word>()
    var space = true
    forEachIndexed { i, token ->
        val text = Normalizer.normalize(token.text, Normalizer.Form.NFKC).lowercase()
        val key = text.filter(Char::isLetterOrDigit)
        val prev = words.lastOrNull()
        if (key.isEmpty()) {
            space = !text.endsWith("'") && !text.endsWith("’")
            return@forEachIndexed
        }
        if (prev != null && !space && !text.first().isWhitespace() &&
            key.all { it.code < 128 } && prev.key.all { it.code < 128 }
        ) {
            words[words.lastIndex] = prev.copy(key = prev.key + key, last = i, end = token.sample)
        } else {
            words += Word(key, i, i, token.sample, token.sample)
        }
        space = text.last().isWhitespace()
    }
    return words
}

private fun needsSpace(left: String, right: String): Boolean {
    val a = left.lastOrNull() ?: return false
    val b = right.firstOrNull() ?: return false
    return a.code < 128 && b.code < 128 && (a.isLetterOrDigit() || a in ",.!?;:") && b.isLetterOrDigit()
}

internal fun joinCaptionText(left: String, right: String): String =
    if (needsSpace(left, right)) "$left $right" else left + right

/** The uncommitted suffix of just one boundary. Uses absolute PCM positions throughout. */
internal class SenseVoiceOverlap(
    private val cut: SpeechCut,
    val previousEnd: Long,
    previous: List<SpeechToken>,
) {
    private val tail = previous.drop(cut.tokenCount)
    private val old = tail.words()
    private val lastCommitted = previous.take(cut.tokenCount).words().lastOrNull()

    fun needsCheck(tokens: List<SpeechToken>): Boolean {
        if (cut.reason != CutReason.COMMA) return false
        val current = tokens.words()
        if (current.isEmpty()) return false
        var missing = 0
        for (word in old) {
            if (word.end > previousEnd - ms(300) || word.numeric) continue
            if (current.none { abs(word.start - it.start) <= ms(240) || word.matches(it, ms(420)) }) {
                if (++missing >= 2) return true
            }
        }
        return false
    }

    /** Insert only into gaps. A failed, late or conflicting check never overwrites the primary text. */
    fun repair(
        incoming: List<SpeechToken>,
        end: Long,
        checked: List<SpeechToken>?,
    ): List<SpeechToken> {
        if (cut.reason == CutReason.COMMA && checked.isNullOrEmpty()) return incoming
        val tokens = trimRepeatedStart(incoming)
        return insertMissing(tokens, end, checked)
    }

    // A low-energy cut can bisect a syllable. Require the following word to align with
    // the previous tail, and keep real repetitions that were present on both passes.
    private fun trimRepeatedStart(tokens: List<SpeechToken>): List<SpeechToken> {
        if (cut.reason != CutReason.ENERGY || lastCommitted == null || old.isEmpty()) return tokens
        val current = tokens.words()
        if (current.size < 2 || current.first().first != 0 || lastCommitted.numeric) return tokens
        val first = current.first()
        if (!lastCommitted.matches(first, ms(240)) || old.first().key == first.key) return tokens
        if (!old.first().matches(current[1], ms(240))) return tokens
        return tokens.drop(first.last + 1)
    }

    private fun insertMissing(
        tokens: List<SpeechToken>,
        end: Long,
        checked: List<SpeechToken>?,
    ): List<SpeechToken> {
        val verify = cut.reason == CutReason.COMMA
        val source = if (verify) checked ?: return tokens else tail
        if (source.isEmpty() || tokens.isEmpty() || old.isEmpty()) return tokens
        val evidence = if (verify) source.words() else old
        val current = tokens.words()
        fun anchor(word: Word) = evidence.filter { it.matches(word, ms(240)) }
            .minByOrNull { abs(it.start - word.start) }

        val result = ArrayList<SpeechToken>()
        var copied = 0
        for ((index, next) in current.withIndex()) {
            val before = current.getOrNull(index - 1)
            val lower = maxOf(cut.sample, before?.end?.plus(1) ?: cut.sample)
            val upper = minOf(end, next.start, previousEnd + if (verify) ms(180) else -ms(300))
            if (lower >= upper) continue
            val left = before?.let(::anchor)
            val right = anchor(next)
            if (before != null && (left == null || before.numeric || next.numeric)) continue
            if (right == null && (next.start < previousEnd - ms(240) ||
                    (left == null && next.start < previousEnd))) continue
            val gap = evidence.filter { word ->
                word.start >= lower && word.end < upper && (left == null || word.first > left.last) &&
                    (if (right == null) word.end <= next.start - ms(360) else word.last < right.first)
            }
            if (gap.isEmpty() || gap.any { it.numeric }) continue
            if (gap.any { v -> current.any { it.matches(v, ms(360)) } }) continue
            if (verify) {
                val matches = gap.count { v -> old.any { it.matches(v, ms(240)) } }
                if (matches * 2 < gap.size || (gap.size == 1 && (left == null || right == null))) continue
            } else {
                if (before != null && gap.size < 2) continue
                if (before == null && lastCommitted?.matches(gap.first(), ms(240)) == true) continue
            }
            val first = gap.first()
            val last = gap.last()
            if (next.first > 0 && tokens[next.first - 1].sample >= first.start) continue
            result.addAll(tokens.subList(copied, next.first))
            val patch = source.subList(first.first, last.last + 1)
            appendWords(result, patch)
            if (!verify && last == old.last() && next.start - last.end >= ms(800)) {
                tail.drop(last.last + 1).firstOrNull {
                    it.text.singleOrNull()?.let { ch -> ch in "。！？.!?" } == true && it.sample < next.start
                }?.let(result::add)
            }
            copied = next.first
            appendWords(result, listOf(tokens[copied++]))
        }
        if (copied == 0) return tokens
        result.addAll(tokens.subList(copied, tokens.size))
        return result
    }

    private fun appendWords(out: MutableList<SpeechToken>, part: List<SpeechToken>) {
        val left = out.lastOrNull()?.text.orEmpty()
        val right = part.first().text
        if (needsSpace(left, right)) {
            out += part.first().copy(text = " $right")
            out.addAll(part.subList(1, part.size))
        } else out.addAll(part)
    }
}
