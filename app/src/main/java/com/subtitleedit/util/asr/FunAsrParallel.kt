package com.subtitleedit.util.asr

import com.subtitleedit.util.WhisperRecognizer.SubtitleSegment
import java.util.concurrent.CancellationException
import java.util.concurrent.CompletableFuture
import java.util.concurrent.CompletionException
import java.util.concurrent.Executor
import java.util.concurrent.Executors

/** The caller owns the PCM reader, progress callbacks and any nested padded retries. */
internal class FunAsrParallel(
    private val maxSamples: Int,
    private val isCancelled: () -> Boolean,
    private val retry: (LongRange) -> String,
    private val decode: (Int, RecognitionInput, () -> Boolean, (LongRange) -> String) -> List<SubtitleSegment>,
) {
    private data class Part(val index: Int, val audio: RecognitionInput?, val last: Boolean)

    fun process(
        count: Int,
        onStart: (Int) -> Unit,
        readInput: (Int) -> RecognitionInput?,
        onResult: (Int, List<SubtitleSegment>) -> Unit,
    ) {
        val parts = sequence {
            repeat(count) { index ->
                checkCancelled()
                val chunks = readInput(index)?.split(maxSamples)?.iterator()
                if (chunks == null || !chunks.hasNext()) {
                    yield(Part(index, null, true))
                } else {
                    while (chunks.hasNext()) yield(Part(index, chunks.next(), !chunks.hasNext()))
                }
            }
        }
        val worker = Executors.newSingleThreadExecutor()
        var current = -1
        var window = mutableListOf<SubtitleSegment>()
        fun start(index: Int) {
            if (index != current) {
                current = index
                onStart(index)
            }
        }
        try {
            for (pair in parts.chunked(2)) {
                checkCancelled()
                start(pair.first().index)
                val a = pair.first().audio
                val b = pair.getOrNull(1)?.audio
                val results = if (a != null && b != null) {
                    decodePair(worker, a, b)
                } else {
                    pair.map { part -> part.audio?.let { decode(0, it, isCancelled, retry) }.orEmpty() }
                }
                for ((i, part) in pair.withIndex()) {
                    checkCancelled()
                    start(part.index)
                    window.addAll(results[i])
                    if (part.last) {
                        onResult(part.index, window)
                        window = mutableListOf()
                    }
                }
            }
        } finally {
            worker.shutdown()
        }
    }

    private fun decodePair(worker: Executor, first: RecognitionInput, second: RecognitionInput): List<List<SubtitleSegment>> {
        // A segment can request at most one padded retry. Lane 1 must never seek
        // the shared WAV reader or recursively dispatch a job to its own executor.
        val request = CompletableFuture<LongRange?>()
        val response = CompletableFuture<Result<String>>()
        val pending = CompletableFuture.supplyAsync({
            try {
                decode(1, second, isCancelled) { range ->
                    check(request.complete(range))
                    response.join().getOrThrow()
                }
            } finally {
                request.complete(null)
            }
        }, worker)
        val primary = runCatching { decode(0, first, isCancelled, retry) }
        request.join()?.let { range ->
            response.complete(runCatching {
                if (primary.isFailure) throw CancellationException("主通道已停止")
                checkCancelled()
                retry(range)
            })
        }
        // Always join before releasing native sessions, even after a cancellation.
        val secondary = try {
            pending.join()
        } catch (e: CompletionException) {
            throw primary.exceptionOrNull() ?: e.cause ?: e
        }
        return listOf(primary.getOrThrow(), secondary)
    }

    private fun checkCancelled() {
        if (isCancelled()) throw CancellationException("用户取消")
    }
}
