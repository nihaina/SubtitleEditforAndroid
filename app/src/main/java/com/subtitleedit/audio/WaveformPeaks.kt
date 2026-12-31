package com.subtitleedit.audio

/**
 * Each level stores [positive peak, magnitude of negative peak] pairs. Build the
 * smaller levels once on the decoder thread. Zooming never has to resubmit a chunk.
 */
internal class WaveformPeaks(full: FloatArray) {
    init {
        require(full.isNotEmpty() && full.size % 2 == 0)
    }

    class Level(val data: FloatArray, samplesPerFrame: Int) {
        // A partial final group is shorter than the others. It must not stretch the time axis.
        val framesPerMs = FfmpegWaveformExtractor.SAMPLE_RATE / (samplesPerFrame * 1000.0)
    }

    private val levels = buildList {
        var data = full
        var stride = FfmpegWaveformExtractor.SAMPLES_PER_FRAME
        add(Level(data, stride))
        while (data.size / 2 >= 4 * 128) {
            val reduced = FloatArray(((data.size / 2 + 3) / 4) * 2)
            var i = 0
            while (i < data.size) {
                val j = i / 8 * 2
                reduced[j] = maxOf(reduced[j], data[i])
                reduced[j + 1] = maxOf(reduced[j + 1], data[i + 1])
                i += 2
            }
            stride *= 4
            add(Level(reduced, stride))
            data = reduced
        }
    }

    val byteCount = levels.sumOf { it.data.size * Float.SIZE_BYTES }

    fun forPixels(pixels: Float): Level {
        // Keep at least four peak pairs per pixel, up to the source resolution.
        for (i in levels.lastIndex downTo 1) {
            if (levels[i].data.size / 2 >= pixels * 4) return levels[i]
        }
        return levels.first()
    }
}
