package com.subtitleedit.util.realtime

import android.content.Context
import com.subtitleedit.util.asr.ASR_SAMPLE_RATE
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.channels.ChannelResult
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.isActive
import kotlinx.coroutines.selects.select

internal data class RealtimeSpeechSegment(val start: Long, val samples: FloatArray) {
    val end get() = start + samples.size
}

internal data class RealtimeSpeechSpan(val start: Long, val sampleCount: Int)

/** Capture owns the PCM clock. A recognizer can retain speech across consecutive ticks. */
internal class RealtimeSpeechStream {
    private val segments = Channel<RealtimeSpeechSegment>(capacity = 8)
    // Capture drives the preview clock. Keep at most one wake-up while the decoder
    // is busy, then snapshot the newest samples instead of replaying missed ticks.
    private val previews = Channel<Unit>(Channel.CONFLATED)
    private val buffer = RealtimeSpeechBuffer { previews.trySend(Unit) }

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

    suspend fun recognize(
        context: Context,
        language: () -> String,
        stopping: () -> Boolean,
        onReady: suspend () -> Unit,
        onText: suspend (text: String, final: RealtimeSpeechSpan?, language: String) -> Unit,
    ) {
        val worker = currentCoroutineContext()
        fun live(engine: RealtimeAsrRecognizer) =
            SenseVoiceLiveWindow(engine::recognize) { text, span -> onText(text, span, engine.language) }
        // Load immediately alongside capture. Any windows completed during
        // initialization will already be in the queue on the first receive.
        var engine: RealtimeAsrRecognizer? = RealtimeAsrRecognizer(context, language())
        var window = live(checkNotNull(engine))
        var consumed = 0L
        try {
            onReady()
            while (worker.isActive) {
                // Biased select gives every queued block (including the final flush) priority.
                val result = select<ChannelResult<RealtimeSpeechSegment>?> {
                    segments.onReceiveCatching { it }
                    previews.onReceive { null }
                }
                if (result?.isClosed == true) break
                val final = result?.getOrNull()
                if (final == null && stopping()) continue
                val selected = language()
                if (engine?.language != selected) {
                    window.finish()
                    engine?.close()
                    engine = null
                    engine = RealtimeAsrRecognizer(context, selected)
                    window = live(engine)
                }
                if (final != null) {
                    window.accept(final)
                    consumed = final.end
                } else {
                    val preview = buffer.takePreview(consumed, window.hasRetainedAudio) ?: continue
                    fun obsolete() = stopping() || !buffer.isCurrent(preview) || selected != language()
                    if (obsolete()) continue
                    try {
                        window.preview(RealtimeSpeechSegment(preview.start, preview.samples)) {
                            !worker.isActive || obsolete()
                        }
                    } catch (e: CancellationException) {
                        worker.ensureActive()
                    }
                }
            }
            worker.ensureActive()
            window.finish()
        } finally {
            engine?.close()
        }
    }
}

/** One writer. Only the current, growing window can be previewed by the decoder. */
internal class RealtimeSpeechBuffer(private val onPreviewTick: () -> Unit = {}) {
    private var samples = FloatArray(SEGMENT_SAMPLES)
    private var size = 0
    private var lastPreviewTick = 0
    @Volatile private var start = 0L

    val remaining get() = samples.size - size

    @Synchronized
    fun append(chunk: FloatArray, offset: Int, count: Int): RealtimeSpeechSegment? {
        require(count in 1..remaining)
        val previousTick = size / PREVIEW_SAMPLES
        chunk.copyInto(samples, size, offset, offset + count)
        size += count
        if (remaining == 0) return flush()
        if (size / PREVIEW_SAMPLES > previousTick) onPreviewTick()
        return null
    }

    @Synchronized
    fun flush(): RealtimeSpeechSegment? {
        if (size == 0) return null
        val segment = RealtimeSpeechSegment(start, if (remaining == 0) samples else samples.copyOf(size))
        start += size
        if (remaining == 0) samples = FloatArray(SEGMENT_SAMPLES)
        size = 0
        lastPreviewTick = 0
        return segment
    }

    @Synchronized
    fun takePreview(consumed: Long, hasRetainedAudio: Boolean): Preview? {
        // A late wake-up may belong to the previous block. Do not consume the
        // new block's tick before its predecessor has been decoded.
        if (start != consumed) return null
        val tick = size / PREVIEW_SAMPLES
        if (tick <= lastPreviewTick || (!hasRetainedAudio && size < MIN_PREVIEW_SAMPLES)) return null
        lastPreviewTick = tick
        return Preview(samples.copyOf(size), start)
    }

    fun isCurrent(preview: Preview) = start == preview.start

    data class Preview(val samples: FloatArray, val start: Long)

    companion object {
        const val WINDOW_SIZE = 512
        const val SEGMENT_SAMPLES = ASR_SAMPLE_RATE * 2
        private const val PREVIEW_SAMPLES = ASR_SAMPLE_RATE / 5 // 200 ms, independent of decode time
        private const val MIN_PREVIEW_SAMPLES = ASR_SAMPLE_RATE * 4 / 10
    }
}
