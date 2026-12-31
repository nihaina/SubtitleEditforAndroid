package com.subtitleedit.audio

import com.arthenica.ffmpegkit.FFmpegKitOutputBuffer
import com.subtitleedit.util.Pcm16WavReader
import java.io.File
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.abs
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

/** Decode only the requested time range. The native buffer lives until its peaks are collected. */
internal object FfmpegWaveformExtractor {
    const val SAMPLES_PER_FRAME = 128
    const val SAMPLE_RATE = 44_100

    suspend fun generateWaveformChunk(audio: File, durationMs: Long): FloatArray =
        generateWaveformChunk(
            listOf("-hide_banner", "-loglevel", "error", "-nostdin", "-y", "-i", audio.absolutePath),
            durationMs
        )

    private fun pcmOptions(durationMs: Long, samples: Int): List<String> = listOf(
        // Each active 30 s block already has its own decoder and resampler.
        "-filter_threads", "1",
        "-af", "${alignedAudioFilter(durationMs, SAMPLE_RATE)},apad=whole_len=$samples,atrim=end_sample=$samples",
        "-ac", "1", "-ar", SAMPLE_RATE.toString(), "-f", "s16le"
    )

    private fun sampleCount(durationMs: Long): Int {
        require(durationMs in 1L..WaveformChunkRequest.DURATION_MS)
        return ((durationMs * SAMPLE_RATE + 500L) / 1000L).toInt()
    }

    suspend fun generateWaveformChunk(input: List<String>, durationMs: Long): FloatArray {
        val samples = sampleCount(durationMs)
        // At most 2.53 MiB per decoder. No FIFO open/read can outlive a cancelled session.
        val bytes = samples * Short.SIZE_BYTES.toLong()
        return FFmpegKitOutputBuffer.create("pcm", bytes, bytes).use { output ->
            val arguments = input + pcmOptions(durationMs, samples) + output.getUrl()
            executeTimelineCommand(arguments.toTypedArray())
            if (output.getSize() != bytes) {
                throw IOException("波形数据长度异常 (${output.getSize()}/$bytes)")
            }
            readAmplitudes(output.asDirectByteBuffer())
        }
    }

    /** Only for the editor's own 44.1 kHz stereo PCM file, never an arbitrary file named .wav. */
    suspend fun readPreparedWav(file: File, startMs: Long, durationMs: Long): FloatArray? {
        val context = currentCoroutineContext()
        context.ensureActive()
        val start = startMs * SAMPLE_RATE / 1000L
        val count = sampleCount(durationMs)
        return try {
            Pcm16WavReader(file).use { reader ->
                if (reader.channels != 2 || reader.sampleRate != SAMPLE_RATE || start >= reader.totalSamples) {
                    return null
                }
                val peaks = PeakBuffer(count, channels = 2)
                reader.forEachPcm16Block(start, minOf(start + count, reader.totalSamples)) { block, _ ->
                    context.ensureActive()
                    peaks.append(block)
                }
                peaks.data
            }
        } catch (_: IOException) {
            // The temporary playback file can disappear while the editor is still open.
            null
        }
    }

    internal fun readAmplitudes(pcm: ByteBuffer): FloatArray {
        require(pcm.remaining() % Short.SIZE_BYTES == 0) { "PCM 包含不完整的 16-bit sample" }
        return PeakBuffer(pcm.remaining() / Short.SIZE_BYTES, channels = 1).apply { append(pcm) }.data
    }

    /** PCM reader blocks and all full batches are multiples of 128 samples per channel. */
    private class PeakBuffer(samples: Int, private val channels: Int) {
        val data = FloatArray(((samples + SAMPLES_PER_FRAME - 1) / SAMPLES_PER_FRAME) * 2)
        private val batch = ShortArray(minOf(samples * channels, 128 * SAMPLES_PER_FRAME))
        private val scale = 1f / (32768f * channels)
        private var out = 0

        fun append(pcm: ByteBuffer) {
            val input = pcm.order(ByteOrder.LITTLE_ENDIAN).asShortBuffer()
            while (input.hasRemaining()) {
                val count = minOf(input.remaining(), batch.size)
                input.get(batch, 0, count)
                var offset = 0
                while (offset < count) {
                    val end = minOf(offset + SAMPLES_PER_FRAME * channels, count)
                    var low = Int.MAX_VALUE
                    var high = Int.MIN_VALUE
                    while (offset < end) {
                        var sample = batch[offset++].toInt()
                        if (channels == 2) sample += batch[offset++]
                        if (sample < low) low = sample
                        if (sample > high) high = sample
                    }
                    data[out++] = abs(high) * scale
                    data[out++] = abs(low) * scale
                }
            }
        }
    }
}
