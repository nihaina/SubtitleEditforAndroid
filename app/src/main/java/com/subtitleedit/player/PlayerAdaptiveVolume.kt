package com.subtitleedit.player

import com.arthenica.ffmpegkit.FFmpegKit
import com.arthenica.ffmpegkit.ReturnCode
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.coroutines.resume

/** Measure the selected stream once, before playback. Only the resulting constant gain reaches mpv. */
internal object PlayerAdaptiveVolume {
    private const val TARGET_LUFS = -16.0
    private const val MAX_BOOST_DB = 12.0
    private const val PEAK_CEILING_DB = -1.0
    private const val TIMEOUT_MS = 30_000L
    private val integrated = Regex("""\bI:\s*([-+\d.]+)\s+LUFS""")
    private val truePeak = Regex("""Peak:\s*([-+\d.]+)\s+dBFS""")

    fun gainFromSummary(log: String): Double {
        val summary = log.substringAfterLast("Integrated loudness:", "")
        val lufs = integrated.find(summary)?.groupValues?.get(1)?.toDoubleOrNull() ?: return 0.0
        val peak = truePeak.find(summary)?.groupValues?.get(1)?.toDoubleOrNull() ?: return 0.0
        // EBU R128 reports -70 LUFS when no complete block clears the absolute gate.
        if (!lufs.isFinite() || lufs <= -70.0 || !peak.isFinite()) return 0.0
        return minOf(TARGET_LUFS - lufs, MAX_BOOST_DB, PEAK_CEILING_DB - peak)
    }

    suspend fun analyze(path: String, streamIndex: Int?): Double = withTimeoutOrNull(TIMEOUT_MS) {
        suspendCancellableCoroutine { continuation ->
            val stream = streamIndex?.takeIf { it >= 0 }?.let { "0:$it" } ?: "0:a:0"
            val args = arrayOf(
                "-hide_banner", "-nostdin", "-nostats", "-i", path, "-map", stream,
                "-af", "ebur128=peak=true:framelog=verbose", "-f", "null", "-"
            )
            val session = FFmpegKit.executeWithArgumentsAsync(args) { completed ->
                val gain = if (ReturnCode.isSuccess(completed.getReturnCode())) {
                    gainFromSummary(completed.getAllLogsAsString())
                } else 0.0
                continuation.resume(gain)
            }
            continuation.invokeOnCancellation { session.cancel() }
        }
    } ?: 0.0
}
