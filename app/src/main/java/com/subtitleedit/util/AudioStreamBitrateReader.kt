package com.subtitleedit.util

import com.arthenica.ffmpegkit.FFprobeKit
import com.arthenica.ffmpegkit.ReturnCode
import java.io.File
import java.util.concurrent.Semaphore
import kotlin.math.roundToLong

/** Measures average bitrate from the selected stream's compressed audio packets. */
internal object AudioStreamBitrateReader {
    private val probePermit = Semaphore(1, true)

    fun read(
        input: String,
        cacheDirectory: File,
        streamIndex: Long,
        streamDurationSeconds: Double?,
        execute: (Array<String>) -> Boolean = { arguments ->
            ReturnCode.isSuccess(FFprobeKit.executeWithArguments(arguments).getReturnCode())
        }
    ): Long? {
        require(input.isNotBlank() && streamIndex >= 0L)
        // A full packet scan is only needed when the stream has no reported bitrate.
        probePermit.acquire()
        try {
            val output = File.createTempFile("ffprobe_packets_", ".txt", cacheDirectory)
            try {
                val arguments = arrayOf(
                    "-v", "quiet", "-hide_banner",
                    "-select_streams", streamIndex.toString(),
                    "-show_packets", "-show_entries", "packet=duration_time,size:packet_side_data=",
                    "-of", "compact=p=1:nk=0",
                    "-o", output.absolutePath, "-i", input
                )
                if (!execute(arguments)) return null
                return output.useLines { averageBitsPerSecond(it, streamDurationSeconds) }
            } finally {
                output.delete()
            }
        } finally {
            probePermit.release()
        }
    }

    internal fun averageBitsPerSecond(lines: Sequence<String>, streamDurationSeconds: Double?): Long? {
        var audioBytes = 0L
        var totalPacketSeconds = 0.0
        var completePacketDurations = true
        for (line in lines) {
            if (!line.startsWith("packet|")) continue
            val fields = line.split('|')
            val size = fields.firstOrNull { it.startsWith("size=") }
                ?.substringAfter('=')?.toLongOrNull()?.takeIf { it >= 0L } ?: return null
            if (size > Long.MAX_VALUE - audioBytes) return null
            audioBytes += size
            val duration = fields.firstOrNull { it.startsWith("duration_time=") }
                ?.substringAfter('=')?.toDoubleOrNull()
            if (duration == null || !duration.isFinite() || duration <= 0.0) {
                completePacketDurations = false
            } else {
                totalPacketSeconds += duration
            }
        }
        if (audioBytes == 0L) return null
        val duration = (if (completePacketDurations) totalPacketSeconds else streamDurationSeconds)
            ?.takeIf { it.isFinite() && it > 0.0 } ?: return null
        return (audioBytes * 8.0 / duration)
            .takeIf { it.isFinite() && it >= 1.0 && it < Long.MAX_VALUE.toDouble() }?.roundToLong()
    }
}
