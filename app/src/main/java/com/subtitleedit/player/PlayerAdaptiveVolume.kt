package com.subtitleedit.player

import com.arthenica.ffmpegkit.FFmpegKit
import com.arthenica.ffmpegkit.ReturnCode
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull
import java.io.File
import java.io.RandomAccessFile
import kotlin.coroutines.resume
import kotlin.math.log10

/** Measure the selected stream once, before playback. Only the resulting constant gain reaches mpv. */
internal object PlayerAdaptiveVolume {
    private const val TARGET_LUFS = -16.0
    private const val MAX_BOOST_DB = 12.0
    private const val PEAK_CEILING_DB = -1.0
    private const val TIMEOUT_MS = 30_000L

    fun gainFromMetadata(metadata: String): Double {
        val frame = metadata.substringAfterLast("frame:", "")
        fun value(key: String) = frame.substringAfter("lavfi.r128.$key=", "")
            .substringBefore('\n').trim().toDoubleOrNull()
        val lufs = value("I") ?: return 0.0
        val peak = value("true_peak") ?: return 0.0
        // EBU R128 reports -70 LUFS when no complete block clears the absolute gate.
        if (!lufs.isFinite() || lufs <= -70.0 || !peak.isFinite() || peak <= 0.0) return 0.0
        return minOf(TARGET_LUFS - lufs, MAX_BOOST_DB, PEAK_CEILING_DB - 20.0 * log10(peak))
    }

    suspend fun analyze(path: String, streamIndex: Int?, cacheDir: File): Double {
        // FFmpegKit's session logs can be empty during playback. The final metadata frame
        // carries cumulative integrated loudness and true peak for the selected audio stream.
        val report = File.createTempFile("player-r128-", ".txt", cacheDir)
        try {
            val success = withTimeoutOrNull(TIMEOUT_MS) {
                suspendCancellableCoroutine { continuation ->
                    val stream = streamIndex?.takeIf { it >= 0 }?.let { "0:$it" } ?: "0:a:0"
                    val args = arrayOf(
                        "-v", "error", "-nostdin", "-nostats", "-i", path, "-map", stream,
                        "-af", "ebur128=metadata=1:peak=true,ametadata=mode=print:file='${report.absolutePath}'",
                        "-f", "null", "-"
                    )
                    val session = FFmpegKit.executeWithArgumentsAsync(args) { completed ->
                        if (continuation.isCancelled) report.delete()
                        continuation.resume(ReturnCode.isSuccess(completed.getReturnCode()))
                    }
                    continuation.invokeOnCancellation { session.cancel() }
                }
            }
            if (success != true) return 0.0
            return RandomAccessFile(report, "r").use { file ->
                val tail = ByteArray(minOf(file.length(), 8192L).toInt())
                file.seek(file.length() - tail.size)
                file.readFully(tail)
                gainFromMetadata(tail.decodeToString())
            }
        } finally {
            report.delete()
        }
    }
}
