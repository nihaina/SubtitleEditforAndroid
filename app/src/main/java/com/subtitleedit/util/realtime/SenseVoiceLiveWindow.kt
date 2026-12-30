package com.subtitleedit.util.realtime

import com.subtitleedit.util.TimedTextMergePolicy
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.async
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.time.TimeSource

/** One owner per language. Capture continues to enqueue 2 s blocks independently of ASR boundaries. */
internal class SenseVoiceLiveWindow(
    private val scope: CoroutineScope,
    private val decode: (RealtimeSpeechSegment, () -> Boolean) -> SenseVoiceText,
    private val publish: suspend (String, RealtimeSpeechSpan?) -> Unit,
    private val dispatcher: CoroutineDispatcher = Dispatchers.Default,
) {
    private var retained: RealtimeSpeechSegment? = null
    private var last = SenseVoiceText("")
    private var overlap: SenseVoiceOverlap? = null
    private var checkAudio: RealtimeSpeechSegment? = null
    private var checkJob: Deferred<List<SpeechToken>?>? = null
    private var worker: Deferred<List<SpeechToken>?>? = null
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
            val text = corrected(hypothesis, audio.end, wait = false)
            publish(joinCaptionText(prefix, text), null)
        }
    }

    suspend fun accept(block: RealtimeSpeechSegment) {
        val audio = extend(block)
        val result = decode(audio) { !scope.isActive }
        val cut = if (block.samples.size == RealtimeSpeechBuffer.SEGMENT_SAMPLES) result.findCut(audio) else null
        maybeCheck(audio, result)
        if (cut == null) {
            retained = audio
            last = result
            if (block.samples.size < RealtimeSpeechBuffer.SEGMENT_SAMPLES) {
                finish()
            } else if (result.text.isNotEmpty()) {
                publish(joinCaptionText(prefix, corrected(result, audio.end, wait = false)), null)
            }
            return
        }

        val n = (cut.sample - audio.start).toInt()
        val head = result.tokens.take(cut.tokenCount)
        val part = if (result.tokens.isEmpty()) result else SenseVoiceText(head.captionText(), head)
        val text = corrected(part, cut.sample, wait = true)
        val tail = result.tokens.drop(cut.tokenCount)
        last = SenseVoiceText(tail.captionText(), tail)
        retained = if (n == audio.samples.size) null else
            RealtimeSpeechSegment(cut.sample, audio.samples.copyOfRange(n, audio.samples.size))
        overlap = if (cut.reason == CutReason.SENTENCE) null else SenseVoiceOverlap(cut, audio.end, result.tokens)
        checkJob = null
        checkAudio = if (cut.reason == CutReason.COMMA) {
            val start = (n - SenseVoiceText.LOOKAHEAD).coerceAtLeast(0)
            RealtimeSpeechSegment(audio.start + start, audio.samples.copyOfRange(start, n))
        } else null

        // A forced audio cut need not end the sentence. Hold at most one short prefix for translation.
        if (cut.reason != CutReason.SENTENCE && prefix.isEmpty() && text.isNotEmpty() &&
            TimedTextMergePolicy.characterCount(text) < 25
        ) {
            prefixStart = audio.start
            prefix = text
        } else {
            commit(audio.start, cut.sample, text)
        }
        val draft = joinCaptionText(prefix, last.text)
        if (draft.isNotEmpty()) publish(draft, null)
    }

    private fun maybeCheck(audio: RealtimeSpeechSegment, result: SenseVoiceText) {
        val left = checkAudio ?: return
        val prior = overlap ?: return
        if (!prior.needsCheck(result.tokens)) return
        checkAudio = null // At most one attempt per comma. Never queue a second native call.
        if (worker?.isCompleted == false) return
        val count = minOf(audio.samples.size, (prior.previousEnd - audio.start).toInt() + SenseVoiceText.LOOKAHEAD)
        val probe = RealtimeSpeechSegment(left.start, left.samples + audio.samples.copyOf(count))
        val started = TimeSource.Monotonic.markNow()
        val task = scope.async(dispatcher) {
            val context = currentCoroutineContext()
            try {
                val checked = decode(probe) { !context.isActive }
                checked.tokens.takeIf { started.elapsedNow().inWholeMilliseconds <= CHECK_TIMEOUT_MS }
            } catch (_: CancellationException) {
                context.ensureActive()
                null
            } catch (_: Exception) {
                null
            }
        }
        worker = task
        checkJob = task
    }

    private suspend fun corrected(result: SenseVoiceText, end: Long, wait: Boolean): String {
        val prior = overlap ?: return result.text
        val task = checkJob
        val checked = when {
            task == null -> null
            task.isCompleted -> task.await()
            wait -> withTimeoutOrNull(CHECK_TIMEOUT_MS) { task.await() }
            else -> null
        }
        val tokens = prior.repair(result.tokens, end, checked)
        return if (tokens === result.tokens) result.text else tokens.captionText()
    }

    private suspend fun commit(start: Long, end: Long, text: String) {
        val from = if (prefix.isEmpty()) start else prefixStart
        publish(joinCaptionText(prefix, text), RealtimeSpeechSpan(from, (end - from).toInt()))
        prefix = ""
    }

    /** Also used when the last read ended exactly on a tick or when changing language. */
    suspend fun finish() {
        val audio = retained ?: return
        commit(audio.start, audio.end, corrected(last, audio.end, wait = true))
        retained = null
    }

    suspend fun close() {
        // Cancelling a coroutine cannot interrupt an in-progress JNI decode.
        withContext(NonCancellable) { worker?.join() }
    }

    private companion object {
        const val CHECK_TIMEOUT_MS = 250L
    }
}
