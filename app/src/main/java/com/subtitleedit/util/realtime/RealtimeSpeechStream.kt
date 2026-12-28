package com.subtitleedit.util.realtime

import android.content.Context
import com.k2fsa.sherpa.onnx.SpeechSegment
import com.k2fsa.sherpa.onnx.Vad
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

/** The capture coroutine owns VAD. One decoder handles both previews and ordered finals. */
internal class RealtimeSpeechStream(private val vad: Vad) {
    private val segments = Channel<SpeechSegment>(capacity = 8)
    private val buffer = RealtimeSpeechBuffer(vad.config.sileroVadModelConfig.minSpeechDuration)

    suspend fun accept(samples: FloatArray) {
        vad.acceptWaveform(samples)
        if (vad.empty()) buffer.append(samples, vad.isSpeechDetected()) else drain()
    }

    suspend fun finish() {
        try {
            vad.flush()
            drain()
        } finally {
            segments.close()
        }
    }

    private suspend fun drain() {
        buffer.clear()
        while (!vad.empty()) {
            val segment = vad.front()
            vad.pop()
            segments.send(segment)
        }
    }

    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    suspend fun recognize(
        context: Context,
        model: AsrModelChoice,
        language: () -> String,
        stopping: () -> Boolean,
        onReady: suspend () -> Unit,
        onText: suspend (text: String, final: SpeechSegment?, language: String) -> Unit,
    ) {
        val worker = currentCoroutineContext()
        // Load immediately alongside capture. Any endpoints detected during
        // initialization will already be in the queue on the first receive.
        var engine: RealtimeAsrRecognizer? = RealtimeAsrRecognizer(context, model, language())
        try {
            onReady()
            while (worker.isActive) {
                // A final already in the queue always wins over the preview timer.
                val result = select<ChannelResult<SpeechSegment>?> {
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

/** Capture writes PCM here. The decoder only ever takes the newest preview of the current utterance. */
internal class RealtimeSpeechBuffer(minSpeechSeconds: Float) {
    // As in sherpa-onnx's Android simulated streaming example, keep 400 ms at
    // speech onset. A longer configured VAD trigger needs more lookback.
    private val lookback = maxOf(
        ASR_SAMPLE_RATE * 4 / 10,
        (minSpeechSeconds * ASR_SAMPLE_RATE).toInt() + 2 * WINDOW_SIZE,
    )
    private var samples = FloatArray(lookback + ASR_SAMPLE_RATE)
    private var size = 0
    private var speechStart = -1
    private var lastPreviewSize = 0
    @Volatile private var utterance = 0L

    @Synchronized
    fun append(chunk: FloatArray, speechDetected: Boolean) {
        if (speechStart < 0 && size + chunk.size > lookback) {
            val keep = (lookback - chunk.size).coerceAtLeast(0)
            samples.copyInto(samples, 0, size - keep, size)
            size = keep
        }
        val required = size + chunk.size
        if (required > samples.size) samples = samples.copyOf(maxOf(required, samples.size * 2))
        chunk.copyInto(samples, size)
        size = required
        if (speechDetected && speechStart < 0) speechStart = size
    }

    @Synchronized
    fun takePreview(): Preview? {
        if (speechStart < 0 || size - speechStart < MIN_PREVIEW_SAMPLES || size == lastPreviewSize) return null
        lastPreviewSize = size
        return Preview(samples.copyOf(size), utterance)
    }

    @Synchronized
    fun clear() {
        utterance++
        size = 0
        speechStart = -1
        lastPreviewSize = 0
    }

    fun isCurrent(preview: Preview) = utterance == preview.utterance

    data class Preview(val samples: FloatArray, val utterance: Long)

    companion object {
        const val WINDOW_SIZE = 512
        const val PREVIEW_INTERVAL_MS = 200L
        private const val MIN_PREVIEW_SAMPLES = (ASR_SAMPLE_RATE * PREVIEW_INTERVAL_MS / 1000).toInt()
    }
}
