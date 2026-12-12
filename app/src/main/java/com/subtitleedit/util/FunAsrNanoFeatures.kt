package com.subtitleedit.util

import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.sin

/** Kaldi fbank, followed by the seven-frame/six-stride FunASR stacking. */
internal object FunAsrNanoFeatures {
    private const val WINDOW = 400
    private const val SHIFT = 160
    private const val FFT = 512
    private const val MEL_BINS = 80
    private val hamming = FloatArray(WINDOW) { i ->
        (0.54 - 0.46 * cos(2.0 * PI * i / (WINDOW - 1))).toFloat()
    }
    private val melWeights = Array(MEL_BINS) { FloatArray(FFT / 2) }

    init {
        val low = 1127.0 * ln(1.0 + 20.0 / 700.0)
        val high = 1127.0 * ln(1.0 + 8000.0 / 700.0)
        val step = (high - low) / (MEL_BINS + 1)
        for (bin in 0 until MEL_BINS) {
            val left = low + bin * step
            val center = left + step
            val right = center + step
            for (frequency in 0 until FFT / 2) {
                val mel = 1127.0 * ln(1.0 + frequency * 16000.0 / FFT / 700.0)
                melWeights[bin][frequency] = when {
                    mel <= left || mel >= right -> 0f
                    mel <= center -> ((mel - left) / (center - left)).toFloat()
                    else -> ((right - mel) / (right - center)).toFloat()
                }
            }
        }
    }

    fun extract(samples: FloatArray, isCancelled: () -> Boolean = { false }): Array<FloatArray> {
        val frameCount = (samples.size + SHIFT / 2) / SHIFT
        require(frameCount >= 7) { "Fun-ASR-Nano 音频过短，至少需要 65 毫秒" }
        val fbank = Array(frameCount) { FloatArray(MEL_BINS) }
        val real = FloatArray(FFT)
        val imaginary = FloatArray(FFT)
        for (frame in 0 until frameCount) {
            if (isCancelled()) throw java.util.concurrent.CancellationException("用户取消")
            real.fill(0f)
            imaginary.fill(0f)
            val start = frame * SHIFT + SHIFT / 2 - WINDOW / 2
            var mean = 0f
            for (i in 0 until WINDOW) {
                var source = start + i
                while (source < 0 || source >= samples.size) {
                    source = if (source < 0) -source - 1 else 2 * samples.size - 1 - source
                }
                real[i] = samples[source] * 32768f
                mean += real[i]
            }
            mean /= WINDOW
            for (i in 0 until WINDOW) real[i] -= mean
            for (i in WINDOW - 1 downTo 1) real[i] -= 0.97f * real[i - 1]
            real[0] *= 0.03f
            for (i in 0 until WINDOW) real[i] *= hamming[i]
            fft(real, imaginary)
            val power = FloatArray(FFT / 2) { i -> real[i] * real[i] + imaginary[i] * imaginary[i] }
            for (bin in 0 until MEL_BINS) {
                var energy = 0f
                for (i in power.indices) energy += power[i] * melWeights[bin][i]
                fbank[frame][bin] = ln(max(energy, 1.1920929e-7f))
            }
        }
        val stackedCount = (frameCount - 7) / 6 + 1
        return Array(stackedCount) { index ->
            FloatArray(7 * MEL_BINS) { offset -> fbank[index * 6 + offset / MEL_BINS][offset % MEL_BINS] }
        }
    }

    private fun fft(real: FloatArray, imaginary: FloatArray) {
        var j = 0
        for (i in 1 until FFT) {
            var bit = FFT shr 1
            while (j and bit != 0) { j = j xor bit; bit = bit shr 1 }
            j = j xor bit
            if (i < j) {
                val r = real[i]; real[i] = real[j]; real[j] = r
                val im = imaginary[i]; imaginary[i] = imaginary[j]; imaginary[j] = im
            }
        }
        var size = 2
        while (size <= FFT) {
            val half = size / 2
            val angle = -2.0 * PI / size
            val stepReal = cos(angle).toFloat()
            val stepImaginary = sin(angle).toFloat()
            for (start in 0 until FFT step size) {
                var wr = 1f
                var wi = 0f
                for (offset in 0 until half) {
                    val right = start + offset + half
                    val left = start + offset
                    val tr = wr * real[right] - wi * imaginary[right]
                    val ti = wr * imaginary[right] + wi * real[right]
                    real[right] = real[left] - tr
                    imaginary[right] = imaginary[left] - ti
                    real[left] += tr
                    imaginary[left] += ti
                    val next = wr * stepReal - wi * stepImaginary
                    wi = wr * stepImaginary + wi * stepReal
                    wr = next
                }
            }
            size *= 2
        }
    }
}
