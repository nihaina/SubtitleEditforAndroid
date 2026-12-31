package com.subtitleedit.util.realtime

import com.subtitleedit.util.TimedTextMergePolicy
import com.subtitleedit.util.asr.ASR_SAMPLE_RATE
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.isActive

/** One owner per language. Capture continues to enqueue 2 s blocks independently of ASR boundaries. */
internal class SenseVoiceLiveWindow(
    private val decode: (RealtimeSpeechSegment, () -> Boolean) -> SenseVoiceText,
    private val publish: suspend (String, RealtimeSpeechSpan?) -> Unit,
) {
    private var retained: RealtimeSpeechSegment? = null
    val hasRetainedAudio get() = retained != null
    private var last = SenseVoiceText("")
    private var overlap: SenseVoiceOverlap? = null
    private var displayed = ""
    private var displayedTokens = emptyList<SpeechToken>()
    private var lastGrowth = 0L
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
            showDraft(hypothesis, audio.end)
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
                showDraft(last, audio.end)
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
        // The next hypothesis starts at the cut. Do not match its tokens against
        // a prefix already included in the new row.
        displayedTokens = emptyList()
        showDraft(last, audio.end)
    }

    // Use only already available, consecutive primary decodes. Never schedule a second
    // recognition or use the same tail as both evidence and the proposed correction.
    private fun resolved(result: SenseVoiceText, end: Long): SenseVoiceText {
        val prior = overlap ?: return result
        val previous = last.tokens.takeIf { (retained?.end ?: 0) > prior.previousEnd }
        val tokens = prior.repair(result.tokens, end, previous)
        return if (tokens === result.tokens) result else result.copy(text = tokens.captionText())
    }

    private suspend fun showDraft(result: SenseVoiceText, end: Long) {
        var draft = joinCaptionText(prefix, result.text)
        if (draft.isEmpty()) return
        val shown = displayed.withoutStop()
        val holdExpired = end - lastGrowth >= MAX_HOLD_SAMPLES
        var tokens = result.tokens
        if (!draft.startsWith(shown) && displayedTokens.isNotEmpty()) {
            // Only the preview can reuse a visible prefix. Cuts, export and final
            // translations still use the actual recognition of the entire window.
            val aligned = alignPreviewTail(displayedTokens, tokens, lastGrowth.takeIf { holdExpired })
            if (aligned != null) {
                tokens = aligned
                draft = joinCaptionText(prefix, tokens.captionText())
            }
        }
        val candidate = draft.withoutStop()
        val previous = previousDraft
        previousDraft = candidate
        val newPause = candidate == displayed && draft.length > displayed.length
        if (candidate.length <= shown.length && !newPause) return
        // Do not let a changing first word block new speech indefinitely. Use the
        // PCM clock so missed ticks and faster-than-real-time replay behave alike.
        if (!candidate.startsWith(shown) && !holdExpired &&
            previous.commonPrefixWith(candidate).length <= shown.length
        ) return
        if (!newPause) lastGrowth = end
        displayedTokens = tokens
        displayed = draft
        publish(draft, null)
    }

    private fun String.withoutStop() = trimEnd { it in "。！？.!?．｡؟" }

    private suspend fun commit(start: Long, end: Long, text: String) {
        val from = if (prefix.isEmpty()) start else prefixStart
        publish(joinCaptionText(prefix, text), RealtimeSpeechSpan(from, (end - from).toInt()))
        prefix = ""
        displayed = ""
        displayedTokens = emptyList()
        lastGrowth = 0L
        previousDraft = ""
    }

    /** Also used when the last read ended exactly on a tick or when changing language. */
    suspend fun finish() {
        val audio = retained ?: return
        commit(audio.start, audio.end, last.text)
        retained = null
    }

    private companion object {
        const val MAX_HOLD_SAMPLES = ASR_SAMPLE_RATE * 8 / 10
    }
}
