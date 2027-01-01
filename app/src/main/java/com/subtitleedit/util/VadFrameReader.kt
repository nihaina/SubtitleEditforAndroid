package com.subtitleedit.util

import com.subtitleedit.util.asr.SileroVad
import java.util.concurrent.CancellationException

/** Silero state is carried across blocks. Only the caller resets or releases the detector. */
internal object VadFrameReader {
    const val FRAME_SAMPLES = 512

    fun probabilities(reader: Pcm16WavReader, vad: SileroVad, isCancelled: () -> Boolean): FloatArray {
        val count = reader.totalSamples / FRAME_SAMPLES
        require(count <= Int.MAX_VALUE) { "音频过长，无法计算 VAD 切点" }
        val result = FloatArray(count.toInt())
        var offset = 0
        reader.forEachPcm16Block(0L, reader.totalSamples) { pcm, samples ->
            if (isCancelled()) throw CancellationException("用户取消")
            vad.processPcm16(pcm, reader.channels, samples, result, offset)
            val end = offset + samples / FRAME_SAMPLES
            for (i in offset until end) {
                require(result[i] in 0f..1f) { "VAD 返回无效语音概率" }
            }
            offset = end
        }
        check(offset == result.size) { "VAD 语音概率计算不完整" }
        return result
    }

    /** Reports the same relative start and length as the detector, including flush results. */
    fun forEachSpeechSegment(
        reader: Pcm16WavReader,
        vad: SileroVad,
        startSample: Long = 0L,
        endSample: Long = reader.totalSamples,
        isCancelled: () -> Boolean = { false },
        onSegment: (Long, Int) -> Unit,
    ) {
        val bounds = LongArray(2)
        fun drain() {
            while (vad.popBounds(bounds)) onSegment(bounds[0], bounds[1].toInt())
        }
        reader.forEachPcm16Block(startSample, endSample) { pcm, samples ->
            if (isCancelled()) throw CancellationException("用户取消")
            vad.processPcm16(pcm, reader.channels, samples)
            drain()
        }
        if (isCancelled()) throw CancellationException("用户取消")
        vad.flush()
        drain()
    }
}
