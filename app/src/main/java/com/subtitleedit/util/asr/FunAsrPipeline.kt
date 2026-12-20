package com.subtitleedit.util.asr

import com.subtitleedit.util.WhisperRecognizer.SubtitleSegment
import java.io.Closeable
import java.util.concurrent.CancellationException
import java.util.concurrent.CompletableFuture
import java.util.concurrent.CompletionException
import java.util.concurrent.Executors
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.atomic.AtomicBoolean

private data class Part(val index: Int, val input: RecognitionInput?, val last: Boolean)

private fun pipelineParts(
    count: Int,
    maxSamples: Int,
    readInput: (Int) -> RecognitionInput?,
    checkActive: () -> Unit,
) = iterator {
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
    val stopped = AtomicBoolean()
    val cancelled = { stopped.get() || isCancelled() }
    fun checkActive() {
        if (cancelled()) throw CancellationException("用户取消")
    }

    // Only the caller accesses the shared PCM reader, including during padded retries.
    val parts = pipelineParts(count, maxSamples, readInput, ::checkActive)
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

/** A single HTP encoder feeds two independent CPU decoders. Only the caller touches the WAV reader. */
internal fun <T : Closeable> processFunAsrDualPipeline(
    count: Int,
    maxSamples: Int,
    isCancelled: () -> Boolean,
    onStart: (Int) -> Unit,
    readInput: (Int) -> RecognitionInput?,
    onResult: (Int, List<SubtitleSegment>) -> Unit,
    prepare: (Int, RecognitionInput, () -> Boolean) -> T,
    decode: (Int, RecognitionInput, T, () -> Boolean, (LongRange) -> String) -> List<SubtitleSegment>,
    retry: (Int, LongRange) -> String,
) {
    class Work(val part: Part) {
        val response = CompletableFuture<Result<String>>()
        var task: CompletableFuture<List<SubtitleSegment>>? = null
        var result: List<SubtitleSegment>? = if (part.input == null) emptyList() else null
    }

    val stopped = AtomicBoolean()
    val cancelled = { stopped.get() || isCancelled() }
    fun checkActive() {
        if (cancelled()) throw CancellationException("用户取消")
    }

    val parts = pipelineParts(count, maxSamples, readInput, ::checkActive)
    val encoder = Executors.newSingleThreadExecutor()
    val decoders = Array(2) { Executors.newSingleThreadExecutor() }
    val load = IntArray(2)
    val events = LinkedBlockingQueue<() -> Unit>()
    val ordered = ArrayDeque<Work>()

    fun submit(work: Work, lane: Int) {
        val input = work.part.input ?: return
        load[lane]++
        val ready = CompletableFuture.supplyAsync({
            checkActive()
            prepare(lane, input, cancelled)
        }, encoder)
        val task = ready.thenApplyAsync({ prepared ->
            checkActive()
            decode(lane, input, prepared, cancelled) { range ->
                // Pause this lane until the caller has run the nested retry on its behalf.
                events.add {
                    checkActive()
                    work.response.complete(runCatching { retry(lane, range) })
                }
                work.response.join().getOrThrow()
            }
        }, decoders[lane]).whenComplete { _, _ ->
            if (!ready.isCompletedExceptionally) ready.join().close()
        }
        work.task = task
        task.whenComplete { _, _ ->
            events.add {
                load[lane]--
                work.result = task.join()
            }
        }
    }

    var index = -1
    var result = mutableListOf<SubtitleSegment>()
    try {
        while (true) {
            checkActive()
            // One active decode and one prefetched chunk per lane. Bound out-of-order
            // results too, in case one long generation holds up the head of the queue.
            while (ordered.size < 6) {
                val lane = if (load[0] <= load[1]) 0 else 1
                if (load[lane] >= 2) break
                val part = parts.nextOrNull() ?: break
                val work = Work(part)
                ordered.addLast(work)
                submit(work, lane)
            }
            val head = ordered.firstOrNull() ?: break
            if (index != head.part.index) {
                index = head.part.index
                onStart(index)
            }
            val segments = head.result
            if (segments == null) {
                events.take().invoke()
                continue
            }
            checkActive()
            ordered.removeFirst()
            result.addAll(segments)
            if (head.part.last) {
                onResult(index, result)
                result = mutableListOf()
            }
        }
    } catch (e: CompletionException) {
        throw e.cause ?: e
    } finally {
        stopped.set(true)
        // Unblock both potential retries before joining either decoder. Cancelling
        // a future directly could leave native code running after the engine closes.
        ordered.forEach { it.response.completeExceptionally(CancellationException("用户取消")) }
        ordered.forEach { it.task?.handle { _, _ -> Unit }?.join() }
        encoder.shutdown()
        decoders.forEach { it.shutdown() }
    }
}
