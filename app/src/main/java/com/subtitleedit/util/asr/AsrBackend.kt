package com.subtitleedit.util.asr

import com.subtitleedit.util.AsrHotwords
import com.subtitleedit.util.Qwen3AsrBudget
import com.subtitleedit.util.SettingsManager
import com.subtitleedit.util.WhisperRecognizer.SubtitleSegment
import java.io.Closeable
import java.util.concurrent.CancellationException

internal const val ASR_SAMPLE_RATE = 16_000
internal const val ASR_TAG = "WhisperRecognizer"

internal typealias HotwordsPrepared = (AsrHotwords.Usage, Qwen3AsrBudget?) -> Unit

internal data class SegmentTimeRange(val startTimeMs: Long, val endTimeMs: Long)

internal data class RecognitionInput(
    val audioData: FloatArray,
    val startTimeMs: Long,
    val resultRange: SegmentTimeRange? = null,
) {
    val audioEndTimeMs get() = startTimeMs + audioData.size.toLong() * 1000L / ASR_SAMPLE_RATE
    val bounds get() = resultRange ?: SegmentTimeRange(startTimeMs, audioEndTimeMs)

    /** Keep the original speech bounds when splitting a padded input. */
    fun split(maxSamples: Int): Sequence<RecognitionInput> = sequence {
        if (audioData.size <= maxSamples) {
            yield(this@RecognitionInput)
            return@sequence
        }
        for (offset in audioData.indices step maxSamples) {
            val size = minOf(maxSamples, audioData.size - offset)
            val start = startTimeMs + offset.toLong() * 1000L / ASR_SAMPLE_RATE
            val end = if (offset + size == audioData.size && resultRange != null) {
                resultRange.endTimeMs
            } else startTimeMs + (offset + size).toLong() * 1000L / ASR_SAMPLE_RATE
            val range = resultRange?.let {
                SegmentTimeRange(maxOf(it.startTimeMs, start), minOf(it.endTimeMs, end))
            }
            if (range == null || range.endTimeMs > range.startTimeMs) {
                yield(RecognitionInput(audioData.copyOfRange(offset, offset + size), start, range))
            }
        }
    }
}

/** Owns one model's native sessions. Audio reading, VAD and progress belong to the caller. */
internal abstract class AsrBackend(
    val name: String,
    open val tokenTimestamps: Boolean,
) : Closeable {
    open val useSegmentBounds: Boolean get() = true
    open val require16kHz: Boolean get() = false
    open val fixedSeconds: Int? get() = null
    open val maxSamples: Int? get() = null

    abstract fun open(files: AsrModelFiles, onHotwordsPrepared: HotwordsPrepared?, initializeVad: () -> Unit)

    protected abstract fun decode(
        input: RecognitionInput,
        isCancelled: () -> Boolean,
        retry: ((LongRange) -> String)?,
    ): List<SubtitleSegment>

    /** Decode one already captured live-audio segment without reopening the model. */
    internal fun decodeLive(
        input: RecognitionInput,
        isCancelled: () -> Boolean = { false },
    ): List<SubtitleSegment> = decode(input, isCancelled, null)

    open fun processInputs(
        count: Int,
        isCancelled: () -> Boolean,
        onStart: (Int) -> Unit,
        readInput: (Int) -> RecognitionInput?,
        onResult: (Int, List<SubtitleSegment>) -> Unit,
        retry: ((LongRange) -> String)?,
    ) {
        repeat(count) { index ->
            if (isCancelled()) throw CancellationException("用户取消")
            onStart(index)
            val input = readInput(index)
            if (input == null) {
                onResult(index, emptyList())
                return@repeat
            }
            if (isCancelled()) throw CancellationException("用户取消")
            val limit = maxSamples
            val result = if (limit == null || input.audioData.size <= limit) {
                decode(input, isCancelled, retry)
            } else {
                input.split(limit).flatMap { part ->
                    if (isCancelled()) throw CancellationException("用户取消")
                    decode(part, isCancelled, retry)
                }.toList()
            }
            onResult(index, result)
        }
    }
}

internal fun createAsrBackend(
    modelType: String,
    language: String,
    tokenTimestamps: Boolean,
    hotwords: String,
    senseVoiceProvider: String?,
    senseVoiceNpuDurationSeconds: Int?,
    funAsrNpuPath: String? = null,
): AsrBackend = when (modelType) {
    SettingsManager.ASR_MODEL_SENSEVOICE -> SenseVoiceBackend(
        language, tokenTimestamps, senseVoiceProvider, senseVoiceNpuDurationSeconds
    )
    SettingsManager.ASR_MODEL_HAAS -> NemoTransducerBackend(tokenTimestamps, haas = true)
    SettingsManager.ASR_MODEL_PARAKEET_TDT -> NemoTransducerBackend(tokenTimestamps, haas = false)
    SettingsManager.ASR_MODEL_PARAKEET_CTC_JA -> ParakeetCtcBackend(tokenTimestamps)
    SettingsManager.ASR_MODEL_QWEN3_ASR -> Qwen3AsrBackend(language, tokenTimestamps, hotwords)
    SettingsManager.ASR_MODEL_FUNASR_NANO -> FunAsrNanoBackend(language, tokenTimestamps, hotwords, funAsrNpuPath)
    else -> WhisperBackend(language, modelType == SettingsManager.ASR_MODEL_WHISPER, tokenTimestamps)
}
