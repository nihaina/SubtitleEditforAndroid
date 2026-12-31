package com.subtitleedit.util.realtime

import com.subtitleedit.translation.PageTranslationIssue
import com.subtitleedit.translation.GemmaCaptionEngine
import com.subtitleedit.translation.PageTranslationEngine
import com.subtitleedit.translation.PageTranslationLanguage
import com.subtitleedit.translation.TranslationEngine
import com.subtitleedit.translation.TranslationServiceException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.job
import kotlinx.coroutines.launch
import kotlinx.coroutines.plus
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TimeMark
import kotlin.time.TimeSource

internal data class CaptionTranslationRequest(
    val source: PageTranslationLanguage? = null,
    val target: PageTranslationLanguage = PageTranslationLanguage.CHINESE,
    val engine: TranslationEngine = PageTranslationEngine.GOOGLE,
)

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

/** Stop translation before the save prompt, but keep Gemma until the subtitle service ends. */
internal fun CoroutineScope.captionTranslationScope(
    selectedEngine: () -> TranslationEngine?,
    unloadGemma: () -> Unit,
): CoroutineScope {
    val service = coroutineContext.job
    service.invokeOnCompletion {
        if (selectedEngine() is GemmaCaptionEngine) unloadGemma()
    }
    return this + SupervisorJob(service)
}

/** Confined to the service's main dispatcher. Only completed speech advances the history index. */
internal class RealtimeCaptionTranslation(
    private val scope: CoroutineScope,
    private val translate: suspend (String, CaptionTranslationRequest, (String) -> Unit) -> String,
    private val publish: (Int, RealtimeCaption) -> Unit,
    private val report: (PageTranslationIssue) -> Unit,
    private val clock: TimeSource = TimeSource.Monotonic,
) {
    private class Row(val index: Int, val options: CaptionTranslationRequest) {
        var text = ""
        var submitted = ""
        var translated: String? = null
        var fallbackAt: TimeMark? = null
        val dirty get() = text != submitted
    }

    private class Request(val row: Row, val text: String)

    var nextIndex = 0
        private set
    private var hasDraft = false
    private var draft: Row? = null
    private var waitingFinal: Row? = null
    private var inFlight: Request? = null
    private val updates = Channel<Unit>(Channel.CONFLATED)
    private var worker: Job? = null
    private var lastStart: TimeMark? = null
    private var retryAfter: TimeMark? = null

    fun accept(text: String, final: Boolean, options: CaptionTranslationRequest?) {
        val value = text.trim()
        if (value.isEmpty()) {
            if (final && hasDraft) {
                hasDraft = false
                dropDraft()
                publish(nextIndex, RealtimeCaption(""))
            }
            return
        }
        hasDraft = !final
        val index = nextIndex
        if (final) nextIndex++
        if (options == null || options.source == options.target || retryAfter?.hasNotPassedNow() == true) {
            dropDraft()
            publish(index, RealtimeCaption(value))
            return
        }

        if (draft?.options != options) dropDraft()
        val row = draft ?: Row(index, options)
        if (row.text == value && !final) return
        if (!row.dirty && row.text != value) {
            val tick = lastStart?.plus(FALLBACK)
            row.fallbackAt = tick?.takeIf { it.hasNotPassedNow() } ?: (clock.markNow() + FALLBACK)
        }
        row.text = value
        draft = if (final) null else row
        if (final && row.dirty) {
            // Keep only the newest waiting final when a slow engine falls behind.
            waitingFinal?.let { skipped ->
                // A revised final may supersede a preview that is still decoding.
                if (inFlight?.row === skipped) inFlight = null
                showOriginal(skipped)
            }
            waitingFinal = row
        }
        render(row)
        if (worker?.isActive == true) updates.trySend(Unit)
        else if (row.dirty) worker = scope.launch { drain() }
    }

    private fun render(row: Row) {
        val pending = row === draft || row.dirty || inFlight?.row === row
        publish(row.index, RealtimeCaption(row.text, row.translated, pending))
    }

    private fun dropDraft() {
        if (draft == null) return
        if (inFlight?.row === draft) inFlight = null
        draft = null
        updates.trySend(Unit)
    }

    private fun waitFor(row: Row): Duration {
        val previous = lastStart
        if (hasNewPause(row.text, row.submitted)) {
            return if (previous == null) Duration.ZERO else MIN_INTERVAL - previous.elapsedNow()
        }
        // Each burst starts on the first change. Subsequent edits never postpone the tick.
        val untilTick = -checkNotNull(row.fallbackAt).elapsedNow()
        return if (previous == null) untilTick else maxOf(untilTick, FALLBACK - previous.elapsedNow())
    }

    private suspend fun drain() {
        while (true) {
            val row = waitingFinal ?: draft?.takeIf { it.dirty } ?: return
            val remaining = waitFor(row)
            if (remaining.isPositive()) {
                // A pause can bring the deadline forward. Re-read the latest ASR revision on wake.
                withTimeoutOrNull(remaining) { updates.receive() }
                continue
            }
            if (waitingFinal === row) waitingFinal = null
            val request = Request(row, row.text)
            // Stream the first translation. Revisions must not clear a readable line
            // and start typing it again from the first token.
            val streamPartial = row.translated.isNullOrEmpty()
            row.submitted = request.text
            lastStart = clock.markNow()
            inFlight = request
            try {
                // A cold local request includes opening and verifying a multi-GB model.
                val timeout = if (row.options.engine is GemmaCaptionEngine) 60_000L else 5_000L
                val result = withTimeoutOrNull(timeout) {
                    translate(request.text, row.options) { partial ->
                        if (!streamPartial) return@translate
                        scope.launch {
                            if (inFlight !== request || row.dirty || partial.isBlank() || partial == request.text) {
                                return@launch
                            }
                            row.translated = partial
                            render(row)
                        }
                    }.trim()
                }
                currentCoroutineContext().ensureActive()
                if (inFlight !== request) continue
                if (result.isNullOrEmpty()) throw TranslationServiceException(PageTranslationIssue.UNAVAILABLE)
                // The visible original can already be newer than this translation.
                if (!row.dirty || row === draft) row.translated = result.takeUnless { it == request.text }
                inFlight = null
                render(row)
            } catch (cancelled: CancellationException) {
                currentCoroutineContext().ensureActive()
                if (inFlight === request) showOriginal(row)
            } catch (error: Exception) {
                currentCoroutineContext().ensureActive()
                if (inFlight !== request) continue
                val issue = (error as? TranslationServiceException)?.issue ?: PageTranslationIssue.UNAVAILABLE
                report(issue)
                retryAfter = clock.markNow() +
                    if (issue == PageTranslationIssue.RATE_LIMIT) 30.seconds else 10.seconds
                discardPending()
                return
            } finally {
                if (inFlight === request) inFlight = null
            }
        }
    }

    private fun showOriginal(row: Row) {
        row.translated = null
        publish(row.index, RealtimeCaption(row.text))
    }

    private fun discardPending() {
        listOfNotNull(inFlight?.row, waitingFinal, draft).distinct().forEach(::showOriginal)
        waitingFinal = null
        inFlight = null
        draft = null
    }

    suspend fun finish() {
        // Allow a short final translation without holding the save dialog up on a cold model.
        withTimeoutOrNull(4_000L) { worker?.join() }
        reset()
    }

    fun reset() {
        discardPending()
        worker?.cancel()
        worker = null
        retryAfter = null
    }

    private companion object {
        val MIN_INTERVAL = 1.seconds
        val FALLBACK = 1500.milliseconds

        fun hasNewPause(text: String, submitted: String): Boolean {
            // A comma already translated in an unchanged prefix cannot retrigger on each word.
            val start = text.commonPrefixWith(submitted).length
            for (i in start until text.length) {
                val ch = text[i]
                if (ch !in "，。！？、；：…,.!?;:｡､؟،؛") continue
                if (ch in ".,:，：" && text.getOrNull(i - 1)?.isDigit() == true &&
                    text.getOrNull(i + 1)?.isDigit() == true
                ) continue
                return true
            }
            return false
        }
    }
}
