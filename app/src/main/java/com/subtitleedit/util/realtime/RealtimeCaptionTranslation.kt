package com.subtitleedit.util.realtime

import com.subtitleedit.translation.PageTranslationIssue
import com.subtitleedit.translation.PageTranslationOptions
import com.subtitleedit.translation.TranslationServiceException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TimeMark
import kotlin.time.TimeSource

internal data class RealtimeCaption(
    val original: String,
    val translated: String? = null,
    val pending: Boolean = false,
) {
    fun display(enabled: Boolean, bilingual: Boolean): String = when {
        !enabled || translated.isNullOrBlank() || translated == original -> original
        bilingual -> "$original\n$translated"
        else -> translated
    }
}

/** Confined to the service's main dispatcher. Only completed speech advances the history index. */
internal class RealtimeCaptionTranslation(
    private val scope: CoroutineScope,
    private val translate: suspend (String, PageTranslationOptions) -> String,
    private val publish: (Int, RealtimeCaption) -> Unit,
    private val report: (PageTranslationIssue) -> Unit,
    private val previewDelayMillis: Long = 650,
) {
    private data class Request(val index: Int, val text: String, val options: PageTranslationOptions)

    private class Active(val request: Request, var final: Boolean)

    private data class DraftResult(val request: Request, val result: String, val visible: String?)

    private var index = 0
    private var hasDraft = false
    private var draft: Request? = null
    private var inFlight: Active? = null
    // The source of the visible translation can lag behind the latest ASR revision.
    // Only an exact match can skip a new request, especially at the VAD endpoint.
    private var translatedDraft: DraftResult? = null
    private val finals = ArrayDeque<Request>()
    private var worker: Job? = null
    private var retryAfter: TimeMark? = null

    fun accept(text: String, final: Boolean, options: PageTranslationOptions?) {
        if (text.isBlank()) {
            if (final && hasDraft) {
                hasDraft = false
                clearDraft()
                publish(index, RealtimeCaption(""))
            }
            return
        }
        hasDraft = !final
        val position = index
        if (final) index++
        if (options == null || options.source == options.target || retryAfter?.hasNotPassedNow() == true) {
            clearDraft()
            publish(position, RealtimeCaption(text))
            return
        }
        if (draft?.options != options) clearDraft()
        val request = Request(position, text, options)
        val exact = translatedDraft?.request == request
        val matching = inFlight?.takeIf { it.request == request }
        val settled = final && exact
        val translation = if (settled) translatedDraft?.result else translatedDraft?.visible
        publish(position, RealtimeCaption(text, translation, pending = !settled))
        if (final) {
            matching?.final = true
            clearDraft()
        } else {
            draft = request
        }
        if (exact || matching != null) return
        if (final) {
            // Stay close to live speech on a slow connection. Older lines retain their originals.
            if (finals.size == MAX_PENDING) showOriginal(finals.removeFirst())
            finals.addLast(request)
        }
        if (worker?.isActive != true) worker = scope.launch { drain() }
    }

    private suspend fun drain() {
        while (true) {
            if (finals.isEmpty()) {
                if (draft == null || draft == translatedDraft?.request) return
                delay(previewDelayMillis)
            }
            val final = finals.isNotEmpty()
            val request = finals.removeFirstOrNull() ?: draft ?: return
            if (request == translatedDraft?.request) continue
            val active = Active(request, final)
            inFlight = active
            try {
                val result = withTimeoutOrNull(5_000) { translate(request.text, request.options).trim() }
                currentCoroutineContext().ensureActive()
                if (result.isNullOrEmpty()) throw TranslationServiceException(PageTranslationIssue.UNAVAILABLE)
                if (inFlight !== active) continue
                if (active.final) {
                    publish(request.index, RealtimeCaption(request.text, result))
                } else {
                    // The speaker can outpace the network. Keep the newest original
                    // even when the translation is for an earlier partial sentence.
                    val latest = draft ?: continue
                    if (latest == translatedDraft?.request) continue
                    // A provider can echo a partial name or number. Keep the
                    // previous translation through that revision only while live.
                    val visible = result.takeUnless { it == request.text } ?: translatedDraft?.visible
                    translatedDraft = DraftResult(request, result, visible)
                    publish(latest.index, RealtimeCaption(latest.text, visible, pending = true))
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                currentCoroutineContext().ensureActive()
                if (inFlight !== active) continue
                val issue = (error as? TranslationServiceException)?.issue ?: PageTranslationIssue.UNAVAILABLE
                report(issue)
                retryAfter = TimeSource.Monotonic.markNow() + if (issue == PageTranslationIssue.RATE_LIMIT) 30.seconds else 10.seconds
                discardPending()
                return
            } finally {
                if (inFlight === active) inFlight = null
            }
        }
    }

    private fun clearDraft() {
        // An empty final can reuse this history index for a different utterance.
        if (inFlight?.final == false) inFlight = null
        draft = null
        translatedDraft = null
    }

    private fun showOriginal(request: Request) {
        publish(request.index, RealtimeCaption(request.text))
    }

    private fun discardPending() {
        // Never leave a partial translation attached to a final that won't be translated.
        inFlight?.takeIf { it.final }?.request?.let(::showOriginal)
        finals.forEach(::showOriginal)
        draft?.let(::showOriginal)
        finals.clear()
        inFlight = null
        clearDraft()
    }

    fun reset() {
        discardPending()
        worker?.cancel()
        worker = null
        retryAfter = null
    }

    private companion object {
        const val MAX_PENDING = 8
    }
}
