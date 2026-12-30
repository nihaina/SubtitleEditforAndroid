package com.subtitleedit.util.realtime

import com.subtitleedit.util.TimedTextMergePolicy
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.isActive

/** One owner per language. Capture continues to enqueue 2 s blocks independently of ASR boundaries. */
internal class SenseVoiceLiveWindow(
    private val decode: (RealtimeSpeechSegment, () -> Boolean) -> SenseVoiceText,
    private val publish: suspend (String, RealtimeSpeechSpan?) -> Unit,
) {
    private var retained: RealtimeSpeechSegment? = null
    private var last = SenseVoiceText("")
    private var overlap: SenseVoiceOverlap? = null
    private var displayed = ""
    private var previousDraft = ""
    private var prefix = ""
    private var prefixStart = 0L

    private fun extend(block: RealtimeSpeechSegment): RealtimeSpeechSegment {
        val prev = retained ?: return block
        check(prev.end == block.start)
        return RealtimeSpeechSegment(prev.start, prev.samples + block.samples)
    }

    suspend fun preview(block: RealtimeSpeechSegment, obsolete: () -> Boolean) {
        val audio = extend(block)
        val hypothesis = decode(audio, obsolete)
        if (!obsolete() && hypothesis.text.isNotEmpty()) {
            showDraft(hypothesis.text)
        }
    }

    suspend fun accept(block: RealtimeSpeechSegment) {
        val audio = extend(block)
        val context = currentCoroutineContext()
        val result = decode(audio) { !context.isActive }
        val cut = if (block.samples.size == RealtimeSpeechBuffer.SEGMENT_SAMPLES) result.findCut(audio) else null
        if (cut == null) {
            last = resolved(result, audio.end)
            retained = audio
            if (block.samples.size < RealtimeSpeechBuffer.SEGMENT_SAMPLES) {
                finish()
            } else if (result.text.isNotEmpty()) {
                showDraft(last.text)
            }
            return
        }

        val n = (cut.sample - audio.start).toInt()
        val head = result.tokens.take(cut.tokenCount)
        val part = if (result.tokens.isEmpty()) result else SenseVoiceText(head.captionText(), head)
        val text = resolved(part, cut.sample).text
        val tail = result.tokens.drop(cut.tokenCount)
        last = SenseVoiceText(tail.captionText(), tail)
        retained = if (n == audio.samples.size) null else
            RealtimeSpeechSegment(cut.sample, audio.samples.copyOfRange(n, audio.samples.size))
        overlap = if (cut.reason == CutReason.SENTENCE) null else SenseVoiceOverlap(cut, audio.end, result.tokens)

        // A forced audio cut need not end the sentence. Hold at most one short prefix for translation.
        if (cut.reason != CutReason.SENTENCE && prefix.isEmpty() && text.isNotEmpty() &&
            TimedTextMergePolicy.characterCount(text) < 25
        ) {
            prefixStart = audio.start
            prefix = text
        } else {
            commit(audio.start, cut.sample, text)
        }
        showDraft(last.text)
    }

    // Use only already available, consecutive primary decodes. Never schedule a second
    // recognition or use the same tail as both evidence and the proposed correction.
    private fun resolved(result: SenseVoiceText, end: Long): SenseVoiceText {
        val prior = overlap ?: return result
        val previous = last.tokens.takeIf { (retained?.end ?: 0) > prior.previousEnd }
        val tokens = prior.repair(result.tokens, end, previous)
        return if (tokens === result.tokens) result else result.copy(text = tokens.captionText())
    }

    private suspend fun showDraft(text: String) {
        val draft = joinCaptionText(prefix, text)
        if (draft.isEmpty()) return
        // A provisional full stop often moves as the speaker continues. Ignore it
        // when checking for growth, but keep punctuation for translation triggers.
        val shown = displayed.trimEnd { it in "。！？.!?．｡؟" }
        val candidate = draft.trimEnd { it in "。！？.!?．｡؟" }
        val previous = previousDraft
        previousDraft = candidate
        // A newly appended pause can trigger translation once. Never alternate
        // between punctuation variants on an otherwise unchanged line.
        val newPause = candidate == displayed && draft.length > displayed.length
        if (candidate.length <= shown.length && !newPause) return
        // For a revision to an earlier word, wait until two successive reads agree
        // past the visible text. A single shorter or conflicting read cannot rewind it.
        if (!candidate.startsWith(shown) && previous.commonPrefixWith(candidate).length <= shown.length) return
        displayed = draft
        publish(draft, null)
    }

    private suspend fun commit(start: Long, end: Long, text: String) {
        val from = if (prefix.isEmpty()) start else prefixStart
        publish(joinCaptionText(prefix, text), RealtimeSpeechSpan(from, (end - from).toInt()))
        prefix = ""
        displayed = ""
        previousDraft = ""
    }

    /** Also used when the last read ended exactly on a tick or when changing language. */
    suspend fun finish() {
        val audio = retained ?: return
        commit(audio.start, audio.end, last.text)
        retained = null
    }
}
