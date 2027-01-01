package com.subtitleedit.util.asr

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import android.content.res.AssetManager
import java.io.Closeable
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer
import java.nio.LongBuffer

internal data class SileroVadConfig(
    val model: String,
    val threshold: Float = 0.5f,
    val minSilenceDuration: Float = 0.25f,
    val minSpeechDuration: Float = 0.25f,
    val maxSpeechDuration: Float = 60f,
    val numThreads: Int = 2,
)

/** One recurrent state per recording. Keep only segment bounds and one partial frame. */
internal class SileroVad(assetManager: AssetManager?, private val config: SileroVadConfig) : Closeable {
    private val env = OrtEnvironment.getEnvironment()
    private val session = OrtSession.SessionOptions().use { options ->
        options.setIntraOpNumThreads(config.numThreads)
        options.setInterOpNumThreads(1)
        if (assetManager == null) env.createSession(config.model, options)
        else assetManager.open(config.model).use { env.createSession(it.readBytes(), options) }
    }
    private val names = session.inputNames
    private val v5 = "state" in names
    private val window = if (v5) 576 else 512
    private val channels = if (v5) listOf("state") else listOf("h", "c")
    private val state = channels.map { FloatArray(if (v5) 256 else 128) }
    private val rate = try {
        require(names == channels.toSet() + (if ("x" in names) setOf("x") else setOf("input", "sr")) &&
            session.numOutputs == channels.size + 1L) { "不支持的 Silero VAD 输入输出" }
        if ("sr" in names) OnnxTensor.createTensor(env, LongBuffer.wrap(longArrayOf(16_000)), longArrayOf(1)) else null
    } catch (e: Throwable) {
        session.close()
        throw e
    }
    private val pending = FloatArray(window)
    private val frame = FloatArray(512)
    private var pendingSize = 0
    private val bounds = ArrayDeque<Pair<Long, Int>>()
    private val detection = SpeechBounds(config, window) { start, length -> bounds.addLast(start to length) }

    fun reset() {
        state.forEach { it.fill(0f) }
        pendingSize = 0
        detection.reset()
        bounds.clear()
    }

    /** Fixed-cut scoring consumes exactly 512 samples. Endpointing additionally overlaps 64 samples in v5. */
    fun compute(samples: FloatArray): Float {
        require(samples.size == 512 || samples.size == window)
        val feed = mutableMapOf<String, OnnxTensor>()
        try {
            feed[if (rate == null) "x" else "input"] = OnnxTensor.createTensor(
                env, FloatBuffer.wrap(samples), longArrayOf(1, samples.size.toLong())
            )
            channels.forEachIndexed { i, name ->
                feed[name] = OnnxTensor.createTensor(env, FloatBuffer.wrap(state[i]), longArrayOf(2, 1, state[i].size / 2L))
            }
            if (rate != null) feed["sr"] = rate
            return session.run(feed).use { result ->
                state.forEachIndexed { i, values ->
                    (result[i + 1] as OnnxTensor).floatBuffer.get(values)
                }
                (result[0] as OnnxTensor).floatBuffer.get(0).also { require(it in 0f..1f) }
            }
        } finally {
            feed.values.forEach { if (it !== rate) it.close() }
        }
    }

    fun acceptWaveform(samples: FloatArray, count: Int = samples.size) {
        require(count in 0..samples.size)
        var pos = 0
        while (pos < count) {
            val n = minOf(count - pos, window - pendingSize)
            samples.copyInto(pending, pendingSize, pos, pos + n)
            pos += n
            pendingSize += n
            if (pendingSize == window) {
                detection.accept(compute(pending))
                pending.copyInto(pending, 0, 512, window)
                pendingSize -= 512
            }
        }
    }

    fun processPcm16(buffer: ByteBuffer, channelCount: Int, samples: Int, scores: FloatArray? = null, offset: Int = 0) {
        val pcm = buffer.duplicate().order(ByteOrder.LITTLE_ENDIAN).apply { rewind() }.asShortBuffer()
        require(channelCount >= 1 && samples >= 0 && samples <= pcm.remaining() / channelCount)
        var pos = 0
        while (pos < samples) {
            val n = minOf(samples - pos, 512)
            if (scores != null && n < 512) break
            for (i in 0 until n) {
                var sum = 0f
                repeat(channelCount) { sum += pcm.get() / 32768f }
                frame[i] = sum / channelCount
            }
            if (scores != null) scores[offset + pos / 512] = compute(frame)
            else acceptWaveform(frame, n)
            pos += n
        }
    }

    fun popBounds(out: LongArray): Boolean {
        val item = bounds.removeFirstOrNull() ?: return false
        out[0] = item.first
        out[1] = item.second.toLong()
        return true
    }

    fun flush() {
        detection.flush(pendingSize)
        pendingSize = 0
    }

    override fun close() {
        rate?.close()
        session.close()
    }
}

internal class SpeechBounds(
    config: SileroVadConfig,
    window: Int,
    private val emit: (Long, Int) -> Unit,
) {
    private val threshold = config.threshold
    private val minSilence = (16_000 * config.minSilenceDuration).toInt()
    private val minSpeech = (16_000 * config.minSpeechDuration).toInt()
    private val maxSpeech = (16_000 * config.maxSpeechDuration).toInt()
    private val preRoll = 2 * window + minSpeech
    private var head = 0L
    private var tail = 0L
    private var highSince = 0L
    private var lowSince = 0L
    private var start = -1L

    fun reset() {
        head = 0
        tail = 0
        highSince = 0
        lowSince = 0
        start = -1
    }

    fun accept(probability: Float) {
        val overtime = tail - head > maxSpeech
        val high = if (overtime) .90f else threshold
        val low = maxOf(.01f, high - .15f)
        val silence = if (overtime) 1600 else minSilence
        tail += 512
        if (probability > high) lowSince = 0
        if (start < 0) {
            if (probability > high) {
                if (highSince == 0L) highSince = tail
                else if (tail - highSince >= minSpeech) start = maxOf(head, tail - preRoll)
            } else if (probability < high) {
                highSince = 0
                lowSince = 0
            }
            head = maxOf(head, tail - preRoll)
        } else if (probability <= low) {
            if (lowSince == 0L) lowSince = tail
            if (tail - lowSince >= silence) finish(tail - silence)
        }
    }

    private fun finish(end: Long) {
        if (end > start) emit(start, (end - start).toInt())
        head = maxOf(head, end)
        start = -1
        highSince = 0
        lowSince = 0
    }

    fun flush(remaining: Int) {
        if (start >= 0) finish(tail + remaining)
    }
}
