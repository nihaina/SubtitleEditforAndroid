package com.subtitleedit.util.asr

import com.subtitleedit.util.WhisperRecognizer.SubtitleSegment
import java.io.Closeable
import java.util.concurrent.CancellationException
import java.util.concurrent.CompletableFuture
import java.util.concurrent.CompletionException
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

/** One HTP context prepares the next chunk while the caller decodes the current chunk. */
internal fun <T : Closeable> processFunAsrPipeline(
    count: Int,
    maxSamples: Int,
    isCancelled: () -> Boolean,
    onStart: (Int) -> Unit,
    readInput: (Int) -> RecognitionInput?,
    onResult: (Int, List<SubtitleSegment>) -> Unit,
    prepare: (RecognitionInput, () -> Boolean) -> T,
    decode: (RecognitionInput, T) -> List<SubtitleSegment>,
) {
    data class Part(val index: Int, val input: RecognitionInput?, val last: Boolean)
    val stopped = AtomicBoolean()
    val cancelled = { stopped.get() || isCancelled() }
    fun checkActive() {
        if (cancelled()) throw CancellationException("用户取消")
    }

    // Only the caller accesses the shared PCM reader, including during padded retries.
    val parts = iterator {
        repeat(count) { index ->
            checkActive()
            val chunks = readInput(index)?.takeIf { it.audioData.isNotEmpty() }?.split(maxSamples)?.iterator()
            if (chunks == null || !chunks.hasNext()) {
                yield(Part(index, null, true))
            } else {
                while (chunks.hasNext()) yield(Part(index, chunks.next(), !chunks.hasNext()))
            }
        }
    }
    val worker = Executors.newSingleThreadExecutor()
    var pending: CompletableFuture<T>? = null
    var index = -1
    var result = mutableListOf<SubtitleSegment>()
    try {
        var current = parts.nextOrNull()
        while (current != null) {
            checkActive()
            val part = checkNotNull(current)
            if (index != part.index) {
                index = part.index
                onStart(index)
            }
            val ready = pending?.join() ?: part.input?.let { prepare(it, cancelled) }
            pending = null
            ready.use {
                checkActive()
                current = parts.nextOrNull()
                current?.input?.let { next ->
                    pending = CompletableFuture.supplyAsync({ prepare(next, cancelled) }, worker)
                }
                if (it != null) result.addAll(decode(checkNotNull(part.input), it))
            }
            checkActive()
            if (part.last) {
                onResult(index, result)
                result = mutableListOf()
            }
        }
    } catch (e: CompletionException) {
        throw e.cause ?: e
    } finally {
        stopped.set(true)
        try {
            // Cancelling the future may abandon a native handle still being created.
            pending?.handle { prepared, _ -> prepared?.close() }?.join()
        } finally {
            worker.shutdown()
        }
    }
}

private fun <T> Iterator<T>.nextOrNull(): T? = if (hasNext()) next() else null
