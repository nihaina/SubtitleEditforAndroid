package com.subtitleedit.audio

import com.arthenica.ffmpegkit.FFmpegKit
import com.arthenica.ffmpegkit.FFmpegSession
import com.subtitleedit.util.settings.WaveformSettings
import java.io.File
import java.io.IOException
import java.util.concurrent.atomic.AtomicReference
import kotlin.coroutines.resume
import kotlinx.coroutines.suspendCancellableCoroutine

/** A request owns its track and encoding for its entire lifetime, even after switching media. */
internal class WaveformAudioSource(
    val file: File,
    val streamIndex: Int?,
    private val options: WaveformSettings
) {
    internal fun arguments(startMs: Long, endMs: Long, output: File): Array<String> {
        require(startMs >= 0 && endMs > startMs)
        fun seconds(ms: Long) = "${ms / 1000}.${(ms % 1000).toString().padStart(3, '0')}"
        return buildList {
            addAll(listOf("-hide_banner", "-loglevel", "error", "-nostdin", "-y",
                "-ss", seconds(startMs), "-i", file.absolutePath, "-t", seconds(endMs - startMs),
                "-map", streamIndex?.let { "0:$it" } ?: "0:a:0", "-vn", "-sn", "-dn",
                "-map_metadata", "-1", "-c:a", options.audioFormat.codec))
            if (options.sampleRate != 0) addAll(listOf("-ar", options.sampleRate.toString()))
            if (options.audioFormat.hasBitrate) addAll(listOf("-b:a", "${options.bitrateKbps}k"))
            add(output.absolutePath)
        }.toTypedArray()
    }

    /** A temporary extraction is shared only with its consumer and removed on completion or cancellation. */
    suspend fun <T> withChunk(cacheDir: File, startMs: Long, endMs: Long, consume: suspend (File) -> T): T {
        val audio = File.createTempFile("waveform_audio_", ".${options.audioFormat.extension}", cacheDir)
        try {
            val result = executeWaveformFfmpeg(arguments(startMs, endMs, audio))
            if (result.getReturnCode()?.isValueSuccess() != true || audio.length() == 0L) {
                throw IOException("提取音频失败：${result.getOutput()?.takeLast(500)}")
            }
            return consume(audio)
        } finally {
            audio.delete()
        }
    }
}

internal suspend fun executeWaveformFfmpeg(arguments: Array<String>): FFmpegSession {
    return suspendCancellableCoroutine { continuation ->
        val sessionRef = AtomicReference<FFmpegSession?>()
        continuation.invokeOnCancellation {
            sessionRef.get()?.cancel()
        }
        val session = FFmpegKit.executeWithArgumentsAsync(arguments) { completedSession ->
            if (continuation.isActive) {
                continuation.resume(completedSession)
            }
        }
        sessionRef.set(session)
        if (!continuation.isActive) {
            session.cancel()
        }
    }
}
