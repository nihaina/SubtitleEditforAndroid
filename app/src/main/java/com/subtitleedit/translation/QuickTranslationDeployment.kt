package com.subtitleedit.translation

import com.subtitleedit.localllm.LocalLlmEngine
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.job
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/** One lease for all file names and document chunks. No Activity or document is retained by the timer. */
internal class QuickTranslationDeployment(
    private val scope: CoroutineScope,
    private val idleMillis: Long = IDLE_MILLIS,
    private val unload: suspend () -> Unit,
) {
    private val turns = Mutex()
    private val lock = Any()
    private var epoch = 0L
    private var active: Job? = null
    private var timer: Job? = null

    // Capture before asynchronous directory reads. An interrupted preview must not reload
    // the model for the remaining names, even if the editor is opened mid-request.
    fun session(): Long = synchronized(lock) {
        if (timer != null) armTimer()
        epoch
    }

    suspend fun <T> run(session: Long, translate: suspend () -> T): T = turns.withLock {
        try {
            coroutineScope {
                val turn = currentCoroutineContext().job
                synchronized(lock) {
                    if (session != epoch) throw TranslationServiceException(PageTranslationIssue.INTERRUPTED)
                    timer?.cancel()
                    timer = null
                    active = turn
                }
                try {
                    translate()
                } finally {
                    synchronized(lock) {
                        active = null
                        if (session == epoch) armTimer()
                    }
                }
            }
        } catch (cancelled: CancellationException) {
            // Cancellation of the enclosing screen still propagates normally.
            currentCoroutineContext().ensureActive()
            throw TranslationServiceException(PageTranslationIssue.INTERRUPTED)
        }
    }

    private fun armTimer() {
        timer?.cancel()
        timer = scope.launch {
            delay(idleMillis)
            turns.withLock {
                val self = currentCoroutineContext().job
                synchronized(lock) {
                    if (timer !== self) return@launch
                    timer = null
                }
                unload()
            }
        }
    }

    fun release() {
        val turn = synchronized(lock) {
            epoch++
            if (active == null && timer == null) return
            timer?.cancel()
            timer = null
            active
        }
        turn?.cancel()
        scope.launch {
            turns.withLock {
                // A newer manual translation may already have finished and rearmed its timer.
                if (synchronized(lock) { timer == null }) unload()
            }
        }
    }

    companion object {
        const val IDLE_MILLIS = 3 * 60_000L
        val shared = QuickTranslationDeployment(
            CoroutineScope(SupervisorJob() + Dispatchers.IO), unload = LocalLlmEngine::unloadTemporary,
        )
    }
}
