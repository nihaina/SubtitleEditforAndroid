package com.subtitleedit.audio

import com.arthenica.ffmpegkit.FFmpegKit
import com.arthenica.ffmpegkit.FFmpegSession
import com.subtitleedit.nativebridge.NativeCommandOperation
import com.subtitleedit.nativebridge.NativeCommandSession
import com.subtitleedit.util.settings.ExtractAudioFormat
import com.subtitleedit.util.settings.WaveformSettings
import java.io.File
import java.io.IOException

private fun seconds(ms: Long) = "${ms / 1000}.${(ms % 1000).toString().padStart(3, '0')}"

/** Trim by timestamp first: a track starting minutes later must not allocate minutes of silence. */
internal fun alignedAudioFilter(durationMs: Long, sampleRate: Int? = null): String {
    val rate = sampleRate?.let { "$it:" }.orEmpty()
    // Fill missing packets as short as 10 ms, while tolerating container timestamp rounding.
    return "atrim=end=${seconds(durationMs)},aresample=${rate}async=1:first_pts=0:min_hard_comp=0.01"
}

/** A request owns its track and encoding for its entire lifetime, even after switching media. */
internal data class WaveformAudioSource(
    val file: File,
    val streamIndex: Int?,
    private val options: WaveformSettings,
    private val preparedWav: File? = null
) {
    private fun input(startMs: Long, endMs: Long): List<String> {
        require(startMs >= 0 && endMs - startMs in 1L..WaveformChunkRequest.DURATION_MS)
        return listOf("-hide_banner", "-loglevel", "error", "-nostdin", "-y",
            "-ss", seconds(startMs), "-i", file.absolutePath, "-t", seconds(endMs - startMs),
            "-map", streamIndex?.let { "0:$it" } ?: "0:a:0", "-vn", "-sn", "-dn", "-map_metadata", "-1")
    }

    // Fill timestamp gaps before a temporary container can discard the original timestamps.
    internal fun arguments(startMs: Long, endMs: Long, output: File): Array<String> {
        val duration = endMs - startMs
        return buildList {
            addAll(input(startMs, endMs))
            addAll(listOf("-filter_threads", "1",
                "-af", "${alignedAudioFilter(duration)},apad=whole_dur=${seconds(duration)}",
                "-c:a", options.audioFormat.codec))
            if (options.sampleRate != 0) addAll(listOf("-ar", options.sampleRate.toString()))
            if (options.audioFormat.hasBitrate) addAll(listOf("-b:a", "${options.bitrateKbps}k"))
            add(output.absolutePath)
        }.toTypedArray()
    }

    /** Keep explicit lossy/lossless encoding choices. Default WAV needs no intermediate file. */
    suspend fun waveform(cacheDir: File, startMs: Long, endMs: Long): WaveformPeaks {
        require(startMs >= 0)
        val duration = endMs - startMs
        val peaks = if (options.audioFormat == ExtractAudioFormat.WAV && options.sampleRate == 0) {
            // Playback already decoded this MP3. The original file still owns the transcription key
            // and is used for explicit encoding choices, other tracks and spectrum generation.
            val prepared = if (preparedWav != null && (streamIndex == null || streamIndex == 0)) {
                FfmpegWaveformExtractor.readPreparedWav(preparedWav, startMs, duration)
            } else null
            prepared ?: FfmpegWaveformExtractor.generateWaveformChunk(input(startMs, endMs), duration)
        } else {
            withChunk(cacheDir, startMs, endMs) { audio ->
                FfmpegWaveformExtractor.generateWaveformChunk(audio, duration)
            }
        }
        return WaveformPeaks(peaks)
    }

    /** A temporary extraction is shared only with its consumer and removed on completion or cancellation. */
    suspend fun <T> withChunk(cacheDir: File, startMs: Long, endMs: Long, consume: suspend (File) -> T): T {
        val audio = File.createTempFile("waveform_audio_", ".${options.audioFormat.extension}", cacheDir)
        try {
            executeTimelineCommand(arguments(startMs, endMs, audio))
            if (audio.length() == 0L) throw IOException("提取音频为空")
            return consume(audio)
        } finally {
            audio.delete()
        }
    }
}

/** Keep the output buffer or temporary file alive until this native session actually stops. */
internal suspend fun executeWaveformFfmpeg(arguments: Array<String>): FFmpegSession {
    lateinit var session: FFmpegSession
    val operation = NativeCommandOperation { args, complete ->
        session = FFmpegKit.executeWithArgumentsAsync(args) { result ->
            complete(result.getReturnCode()?.isValueSuccess() == true)
        }
        NativeCommandSession { session.cancel() }
    }
    operation.execute(arguments)
    return session
}

internal suspend fun executeTimelineCommand(arguments: Array<String>) {
    val session = executeWaveformFfmpeg(arguments)
    if (session.getReturnCode()?.isValueSuccess() != true) {
        throw IOException("时间轴音频处理失败：${session.getOutput().takeLast(500)}")
    }
}
