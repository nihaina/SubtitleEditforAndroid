package com.subtitleedit.audio

import android.content.Context
import android.util.Log
import android.util.LruCache
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext

/** In-flight work and reusable full-resolution peaks belong only to this open media session. */
internal class FfmpegWaveformChunkLoader(
    context: Context,
    private val scope: CoroutineScope,
    private val source: WaveformAudioSource
) {
    private val appContext = context.applicationContext
    private val generationSemaphore = Semaphore(2)
    private val peaks = object : LruCache<Int, FloatArray>(8 * 1024 * 1024) {
        override fun sizeOf(key: Int, value: FloatArray) = value.size * Float.SIZE_BYTES
    }
    private val jobs = mutableMapOf<Int, Job>()
    private val pending = mutableMapOf<Int, Int>()

    // Called on the main thread. A zoom during extraction upgrades the pending request.
    fun requestChunk(
        chunkIndex: Int, startMs: Long, endMs: Long, targetSamples: Int,
        callback: (chunkIndex: Int, data: FloatArray) -> Unit
    ) {
        if (chunkIndex < 0 || endMs <= startMs) return
        val target = targetSamples.coerceAtLeast(1)
        peaks.get(chunkIndex)?.let {
            callback(chunkIndex, downsamplePairs(it, target))
            return
        }
        pending[chunkIndex] = maxOf(target, pending[chunkIndex] ?: 0)
        if (chunkIndex in jobs) return
        val job = scope.launch(start = CoroutineStart.LAZY) {
            try {
                val data = withContext(Dispatchers.IO) {
                    generationSemaphore.withPermit {
                        source.withChunk(appContext.cacheDir, startMs, endMs) { audio ->
                            FfmpegWaveformExtractor.generateWaveformChunk(appContext, audio, endMs - startMs)
                        }
                    }
                }
                if (data.isNotEmpty()) peaks.put(chunkIndex, data)
                callback(chunkIndex, downsamplePairs(data, pending[chunkIndex] ?: target))
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                Log.e("WaveformChunkLoader", "波形块处理失败：$chunkIndex", error)
                callback(chunkIndex, FloatArray(0))
            } finally {
                jobs.remove(chunkIndex)
                pending.remove(chunkIndex)
            }
        }
        jobs[chunkIndex] = job
        job.start()
    }

    fun release() {
        jobs.values.toList().forEach { it.cancel() }
        jobs.clear()
        pending.clear()
        peaks.evictAll()
    }

    private fun downsamplePairs(source: FloatArray, targetFrames: Int): FloatArray {
        val sourceFrames = source.size / 2
        if (sourceFrames <= targetFrames) return source

        val result = FloatArray(targetFrames * 2)
        val step = sourceFrames.toFloat() / targetFrames
        for (index in 0 until targetFrames) {
            val from = (index * step).toInt()
            val to = ((index + 1) * step).toInt().coerceIn(from + 1, sourceFrames)
            var peakMax = 0f
            var peakMin = 0f
            for (sourceIndex in from until to) {
                val max = source[sourceIndex * 2]
                val min = source[sourceIndex * 2 + 1]
                if (max > peakMax) peakMax = max
                if (min > peakMin) peakMin = min
            }
            result[index * 2] = peakMax
            result[index * 2 + 1] = peakMin
        }
        return result
    }
}
