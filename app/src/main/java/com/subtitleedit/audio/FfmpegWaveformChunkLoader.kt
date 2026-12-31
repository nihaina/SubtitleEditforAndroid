package com.subtitleedit.audio

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

internal data class WaveformChunkRequest(
    val index: Int,
    val startMs: Long,
    val endMs: Long,
    val spectrumSize: Pair<Int, Int>? = null
) {
    companion object {
        const val DURATION_MS = 30_000L
    }
}

/**
 * One main-thread scheduler for both display modes of an open file. Only the
 * two running decodes can survive a scroll. Queued work follows the latest
 * viewport in priority order, without one suspended coroutine per old block.
 */
internal class FfmpegWaveformChunkLoader(
    private val scope: CoroutineScope,
    private val onFailure: (WaveformChunkRequest, Exception) -> Unit,
    private val load: suspend (WaveformChunkRequest) -> Unit
) {
    private val wanted = linkedSetOf<WaveformChunkRequest>()
    private val running = mutableMapOf<WaveformChunkRequest, Job>()
    private val retryJobs = mutableMapOf<WaveformChunkRequest, Job>()
    private val failures = mutableMapOf<WaveformChunkRequest, Int>()
    private var visible = IntRange.EMPTY
    private var released = false

    fun replace(requests: List<WaveformChunkRequest>, visibleIndices: IntRange) {
        if (released) return
        visible = visibleIndices
        wanted.clear()
        wanted.addAll(requests)
        failures.keys.removeAll { key ->
            val obsolete = key !in wanted || key.index !in visible
            if (obsolete) retryJobs.remove(key)?.cancel()
            obsolete
        }
        pump()
    }

    private fun pump() {
        while (!released && scope.isActive && running.size < MAX_DECODES) {
            val key = wanted.firstOrNull {
                it !in running && it !in retryJobs && (failures[it] ?: 0) <= RETRY_DELAYS_MS.size
            } ?: return
            val job = scope.launch(start = CoroutineStart.LAZY) {
                try {
                    load(key)
                    wanted.remove(key)
                    failures.remove(key)
                } catch (cancelled: CancellationException) {
                    wanted.remove(key)
                    throw cancelled
                } catch (error: Exception) {
                    onFailure(key, error)
                    if (key in wanted && key.index in visible) retry(key)
                    else wanted.remove(key)
                } finally {
                    running.remove(key)
                    pump()
                }
            }
            running[key] = job
            job.start()
        }
    }

    private fun retry(key: WaveformChunkRequest) {
        val attempt = failures[key] ?: 0
        failures[key] = attempt + 1
        val backoff = RETRY_DELAYS_MS.getOrNull(attempt) ?: return
        retryJobs[key] = scope.launch {
            delay(backoff)
            retryJobs.remove(key)
            pump()
        }
    }

    fun release() {
        released = true
        wanted.clear()
        running.values.toList().forEach { it.cancel() }
        running.clear()
        retryJobs.values.forEach { it.cancel() }
        retryJobs.clear()
        failures.clear()
    }

    companion object {
        const val MAX_DECODES = 2
        private val RETRY_DELAYS_MS = longArrayOf(750L, 3_000L)
    }
}
