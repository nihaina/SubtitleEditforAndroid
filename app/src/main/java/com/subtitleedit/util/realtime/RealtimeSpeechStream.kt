package com.subtitleedit.util.realtime

import android.content.Context
import com.subtitleedit.util.AsrModelChoice
import com.subtitleedit.util.asr.ASR_SAMPLE_RATE
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.channels.ChannelResult
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.isActive
import kotlinx.coroutines.selects.onTimeout
import kotlinx.coroutines.selects.select

internal data class RealtimeSpeechSegment(val start: Long, val samples: FloatArray)

/** Capture owns fixed PCM boundaries. One decoder handles previews and ordered finals. */
internal class RealtimeSpeechStream {
    private val segments = Channel<RealtimeSpeechSegment>(capacity = 8)
    private val buffer = RealtimeSpeechBuffer()

    suspend fun accept(samples: FloatArray) {
        var offset = 0
        while (offset < samples.size) {
            val count = minOf(buffer.remaining, samples.size - offset)
            buffer.append(samples, offset, count)?.let { segments.send(it) }
            offset += count
        }
    }

    suspend fun finish() {
        try {
            buffer.flush()?.let { segments.send(it) }
        } finally {
            segments.close()
        }
    }

    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    suspend fun recognize(
        context: Context,
        model: AsrModelChoice,
        language: () -> String,
        stopping: () -> Boolean,
        onReady: suspend () -> Unit,
        onText: suspend (text: String, final: RealtimeSpeechSegment?, language: String) -> Unit,
    ) {
        val worker = currentCoroutineContext()
        // Load immediately alongside capture. Any windows completed during
        // initialization will already be in the queue on the first receive.
        var engine: RealtimeAsrRecognizer? = RealtimeAsrRecognizer(context, model, language())
        try {
            onReady()
            while (worker.isActive) {
                // A final already in the queue always wins over the preview timer.
                val result = select<ChannelResult<RealtimeSpeechSegment>?> {
                    segments.onReceiveCatching { it }
                    onTimeout(RealtimeSpeechBuffer.PREVIEW_INTERVAL_MS) { null }
                }
                if (result?.isClosed == true) break
                val final = result?.getOrNull()
                if (final == null && stopping()) continue
                val preview = if (final == null) buffer.takePreview() else null
                val selected = language()
                if (engine?.language != selected) {
                    engine?.close()
                    engine = null
                    engine = RealtimeAsrRecognizer(context, model, selected)
                }
                val samples = final?.samples ?: preview?.samples ?: continue
                fun obsolete() = preview != null &&
                    (stopping() || !buffer.isCurrent(preview) || selected != language())

                // Fun-ASR can abandon a stale draft between tokens. A graceful
                // stop still needs to decode every final, including the flush.
                val text = try {
                    engine.recognize(samples) { !worker.isActive || obsolete() }
                } catch (e: CancellationException) {
                    worker.ensureActive()
                    if (preview == null) throw e
                    continue
                }
                if (final != null || (text.isNotBlank() && !obsolete())) onText(text, final, selected)
            }
        } finally {
            engine?.close()
        }
    }
}

/** One writer. Only the current, growing window can be previewed by the decoder. */
internal class RealtimeSpeechBuffer {
    private var samples = FloatArray(SEGMENT_SAMPLES)
    private var size = 0
    private var lastPreviewSize = 0
    @Volatile private var start = 0L

    val remaining get() = samples.size - size

    @Synchronized
    fun append(chunk: FloatArray, offset: Int, count: Int): RealtimeSpeechSegment? {
        require(count in 1..remaining)
        chunk.copyInto(samples, size, offset, offset + count)
        size += count
        return if (remaining == 0) flush() else null
    }

    @Synchronized
    fun flush(): RealtimeSpeechSegment? {
        if (size == 0) return null
        val segment = RealtimeSpeechSegment(start, if (remaining == 0) samples else samples.copyOf(size))
        start += size
        if (remaining == 0) samples = FloatArray(SEGMENT_SAMPLES)
        size = 0
        lastPreviewSize = 0
        return segment
    }

    @Synchronized
    fun takePreview(): Preview? {
        if (size < MIN_PREVIEW_SAMPLES || size == lastPreviewSize) return null
        lastPreviewSize = size
        return Preview(samples.copyOf(size), start)
    }

    fun isCurrent(preview: Preview) = start == preview.start

    data class Preview(val samples: FloatArray, val start: Long)

    companion object {
        const val WINDOW_SIZE = 512
        const val SEGMENT_SAMPLES = ASR_SAMPLE_RATE * 2
        const val PREVIEW_INTERVAL_MS = 200L
        private const val MIN_PREVIEW_SAMPLES = ASR_SAMPLE_RATE * 4 / 10
    }
}
