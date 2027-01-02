package com.subtitleedit.util.asr

import androidx.annotation.Keep
import java.nio.ByteBuffer
import java.util.concurrent.CancellationException

@Keep
internal class SpeechCancellation(private val cancelled: () -> Boolean) {
    fun check() {
        if (cancelled()) throw CancellationException("用户取消")
    }
}

/** Native input paths are UTF-8 byte strings so supplementary Unicode characters survive JNI. */
@Keep
internal object SpeechNative {
    init {
        System.loadLibrary("onnxruntime")
        System.loadLibrary("subtitleedit_speech")
    }

    external fun sense(model: ByteArray, frontend: ByteArray?, language: Int, workers: Int, seconds: Int, binary: ByteBuffer?): Long
    external fun nemo(
        encoder: ByteArray, decoder: ByteArray?, joiner: ByteArray?, mode: Int, workers: Int, words: IntArray, score: Float
    ): Long
    external fun qwen(
        frontend: ByteArray, encoder: ByteArray, decoder: ByteArray, workers: Int,
        prefix: IntArray, suffix: IntArray, maxTokens: Int, context: Int
    ): Long
    external fun run(handle: Long, samples: FloatArray, cancel: SpeechCancellation): IntArray
    external fun close(handle: Long)
    external fun addAdspDirectory(directory: ByteArray)
}
