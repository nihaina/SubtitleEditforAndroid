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

internal data class RealtimeCaption(val original: String, val translated: String? = null) {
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

    private var index = 0
    private var hasDraft = false
    private var draft: Request? = null
    private var inFlight: Active? = null
    private var completed: Pair<Request, String>? = null
    private val finals = ArrayDeque<Request>()
    private var worker: Job? = null
    private var retryAfter: TimeMark? = null

    fun accept(text: String, final: Boolean, options: PageTranslationOptions?) {
        if (text.isBlank()) {
            if (final && hasDraft) {
                hasDraft = false
                draft = null
                publish(index, RealtimeCaption(""))
            }
            return
        }
        hasDraft = !final
        val position = index
        if (final) index++
        val request = options?.takeUnless { it.source == it.target }?.let { Request(position, text, it) }
        val cached = completed?.takeIf { it.first == request }?.second
        publish(position, RealtimeCaption(text, cached))
        draft = if (final) null else request
        if (request == null || cached != null || retryAfter?.hasNotPassedNow() == true) return
        if (inFlight?.request == request) {
            if (final) inFlight?.final = true
            return
        }
        if (final) {
            // Stay close to live speech on a slow connection. Older lines retain their originals.
            if (finals.size == MAX_PENDING) finals.removeFirst()
            finals.addLast(request)
        }
        if (worker?.isActive != true) worker = scope.launch { drain() }
    }

    private suspend fun drain() {
        while (true) {
            if (finals.isEmpty()) {
                if (draft == null || draft == completed?.first) return
                delay(previewDelayMillis)
            }
            val final = finals.isNotEmpty()
            val request = finals.removeFirstOrNull() ?: draft ?: return
            if (request == completed?.first) continue
            val active = Active(request, final)
            inFlight = active
            try {
                val result = withTimeoutOrNull(5_000) { translate(request.text, request.options).trim() }
                currentCoroutineContext().ensureActive()
                if (result.isNullOrEmpty()) throw TranslationServiceException(PageTranslationIssue.UNAVAILABLE)
                // A preview can finish after its final sentence or another revision was received.
                if (active.final || request == draft) {
                    completed = request to result
                    publish(request.index, RealtimeCaption(request.text, result))
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                currentCoroutineContext().ensureActive()
                val issue = (error as? TranslationServiceException)?.issue ?: PageTranslationIssue.UNAVAILABLE
                report(issue)
                retryAfter = TimeSource.Monotonic.markNow() + if (issue == PageTranslationIssue.RATE_LIMIT) 30.seconds else 10.seconds
                finals.clear()
                return
            } finally {
                if (inFlight === active) inFlight = null
            }
        }
    }

    fun reset() {
        worker?.cancel()
        worker = null
        finals.clear()
        inFlight = null
        draft = null
        completed = null
        retryAfter = null
    }

    private companion object {
        const val MAX_PENDING = 8
    }
}
