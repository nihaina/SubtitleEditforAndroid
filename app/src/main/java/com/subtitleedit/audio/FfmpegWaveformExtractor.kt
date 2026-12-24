package com.subtitleedit.audio

import android.content.Context
import android.util.Log
import com.arthenica.ffmpegkit.FFmpegKit
import com.arthenica.ffmpegkit.FFmpegKitConfig
import com.arthenica.ffmpegkit.FFmpegSession
import com.arthenica.ffmpegkit.ReturnCode
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/** A single chunk is decoded through a FIFO. Only its amplitude envelope survives in memory. */
internal object FfmpegWaveformExtractor {
    private const val TAG = "FfmpegWaveformExtractor"

    /** 每帧的采样点数（128 samples @ 44100Hz 约 2.9ms） */
    const val SAMPLES_PER_FRAME = 128

    /** PCM 采样率 */
    const val SAMPLE_RATE = 44100

    private const val PCM_READ_BUFFER_SIZE = 32 * 1024
    private const val PIPE_READER_SHUTDOWN_TIMEOUT_MS = 5_000L

    private class PipeReaderState {
        var opened = false
    }

    suspend fun generateWaveformChunk(
        context: Context,
        audioFile: File,
        durationMs: Long
    ): FloatArray = coroutineScope {
        require(durationMs > 0)
        val pipePath = FFmpegKitConfig.registerNewFFmpegPipe(context.applicationContext)
        if (pipePath.isNullOrBlank()) {
            Log.e(TAG, "创建 FFmpeg PCM 管道失败")
            return@coroutineScope FloatArray(0)
        }

        val readerState = PipeReaderState()
        val sessionRef = AtomicReference<FFmpegSession?>()
        val sessionComplete = CompletableDeferred<FFmpegSession>()

        val reader = async(Dispatchers.IO) {
            FileInputStream(pipePath).use { input ->
                synchronized(readerState) {
                    readerState.opened = true
                }
                readAmplitudes(input)
            }
        }
        reader.invokeOnCompletion { error ->
            if (error != null && error !is CancellationException) {
                sessionRef.get()?.cancel()
            }
        }

        try {
            val arguments = arrayOf(
                "-hide_banner", "-loglevel", "error", "-nostdin", "-y", "-i", audioFile.absolutePath,
                "-t", formatSeconds(durationMs), "-vn", "-sn", "-dn", "-f", "s16le",
                "-ac", "1", "-ar", SAMPLE_RATE.toString(), pipePath
            )
            val session = FFmpegKit.executeWithArgumentsAsync(arguments) { completedSession ->
                if (!ReturnCode.isSuccess(completedSession.getReturnCode())) {
                    unblockPipeReaderIfNeeded(pipePath, readerState)
                }
                sessionComplete.complete(completedSession)
            }
            sessionRef.set(session)
            if (reader.isCancelled) {
                session.cancel()
            }

            val completedSession = sessionComplete.await()
            val amplitudes = reader.await()
            if (ReturnCode.isSuccess(completedSession.getReturnCode())) amplitudes else {
                Log.e(TAG, "波形块生成失败：${completedSession.getOutput()}")
                FloatArray(0)
            }
        } catch (e: CancellationException) {
            sessionRef.get()?.cancel()
            throw e
        } catch (e: Exception) {
            sessionRef.get()?.cancel()
            Log.e(TAG, "生成波形块失败", e)
            FloatArray(0)
        } finally {
            sessionRef.get()?.let { session ->
                if (session.getReturnCode() == null) {
                    session.cancel()
                }
            }
            unblockPipeReaderIfNeeded(pipePath, readerState)
            withContext(NonCancellable) {
                withTimeoutOrNull(PIPE_READER_SHUTDOWN_TIMEOUT_MS) {
                    reader.join()
                }
            }
            runCatching { FFmpegKitConfig.closeFFmpegPipe(pipePath) }
                .onFailure { Log.w(TAG, "关闭 FFmpeg PCM 管道失败：$pipePath", it) }
        }
    }

    private fun formatSeconds(milliseconds: Long): String {
        val seconds = milliseconds / 1000L
        val remainder = milliseconds % 1000L
        return "$seconds.${remainder.toString().padStart(3, '0')}"
    }

    /**
     * 失败发生在 FFmpeg 打开输出端之前时，FIFO 读端会阻塞在 open()。
     * 短暂打开并关闭一个写端可让读端得到 EOF 并正常退出。
     */
    private fun unblockPipeReaderIfNeeded(pipePath: String, state: PipeReaderState) {
        synchronized(state) {
            if (state.opened) return
            runCatching {
                FileOutputStream(pipePath).use { }
            }.onFailure {
                Log.w(TAG, "解除 PCM 管道读端阻塞失败：$pipePath", it)
            }
        }
    }

    internal fun readAmplitudes(input: java.io.InputStream): FloatArray {
        val buffer = ByteArray(PCM_READ_BUFFER_SIZE)
        var trailingByte = -1
        var samplesInFrame = 0
        var minValue = Short.MAX_VALUE
        var maxValue = Short.MIN_VALUE
        var result = FloatArray(2048)
        var size = 0

        fun appendFrame() {
            if (size == result.size) result = result.copyOf(size * 2)
            result[size++] = kotlin.math.abs(maxValue.toFloat()) / 32768f
            result[size++] = kotlin.math.abs(minValue.toFloat()) / 32768f
        }

        fun acceptSample(sample: Short) {
            if (sample < minValue) minValue = sample
            if (sample > maxValue) maxValue = sample
            samplesInFrame++

            if (samplesInFrame == SAMPLES_PER_FRAME) {
                appendFrame()
                samplesInFrame = 0
                minValue = Short.MAX_VALUE
                maxValue = Short.MIN_VALUE
            }
        }

        while (true) {
            val read = input.read(buffer)
            if (read < 0) break
            if (read == 0) continue

            var offset = 0
            if (trailingByte >= 0) {
                val sample = (trailingByte or (buffer[0].toInt() shl 8)).toShort()
                acceptSample(sample)
                trailingByte = -1
                offset = 1
            }

            while (offset + 1 < read) {
                val sample = (
                    (buffer[offset].toInt() and 0xff) or
                        (buffer[offset + 1].toInt() shl 8)
                    ).toShort()
                acceptSample(sample)
                offset += 2
            }

            if (offset < read) {
                trailingByte = buffer[offset].toInt() and 0xff
            }
        }

        if (trailingByte >= 0) {
            throw IllegalStateException("PCM 管道包含不完整的 16-bit sample")
        }
        if (samplesInFrame > 0) appendFrame()
        return result.copyOf(size)
    }
}
