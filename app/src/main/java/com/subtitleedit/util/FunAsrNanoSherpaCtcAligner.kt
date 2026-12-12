package com.subtitleedit.util

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import java.io.Closeable
import java.io.File
import java.nio.FloatBuffer
import java.util.concurrent.CancellationException

/** Runs the CTC output of Sherpa's exported multi-output audio graph. */
internal class FunAsrNanoSherpaCtcAligner(
    modelDirectory: File,
    threads: Int,
) : Closeable {
    private val environment = OrtEnvironment.getEnvironment()
    private val ctcDirectory = File(modelDirectory, "ctc_alignment")
    private val ctcTokenizer: FunAsrNanoCtcTokenizer
    private val session: OrtSession

    init {
        require(threads > 0) { "线程数必须大于零" }
        val model = File(modelDirectory, "encoder_adaptor.int8.onnx")
        val vocabulary = File(ctcDirectory, "multilingual.tiktoken")
        require(model.isFile && model.canRead() && model.length() > 0L) {
            "Sherpa Fun-ASR-Nano CTC 模型文件缺失或不可读"
        }
        require(vocabulary.isFile && vocabulary.canRead() && vocabulary.length() > 0L) {
            "Sherpa Fun-ASR-Nano CTC 词表缺失或不可读"
        }
        ctcTokenizer = FunAsrNanoCtcTokenizer(vocabulary)
        val options = OrtSession.SessionOptions()
        options.use {
            it.setIntraOpNumThreads(threads)
            it.setInterOpNumThreads(1)
            session = environment.createSession(model.absolutePath, it)
        }
    }

    fun align(
        audio: FloatArray,
        text: String,
        isCancelled: () -> Boolean = { false },
    ): List<FunAsrNanoRecognizer.TokenSpan> {
        checkCancelled(isCancelled)
        if (audio.isEmpty() || text.isBlank()) return emptyList()

        val targets = ctcTokenizer.encode(text)
        if (targets.isEmpty()) return emptyList()
        val modelAudio = if (audio.size < MIN_AUDIO_SAMPLES) audio.copyOf(MIN_AUDIO_SAMPLES) else audio
        val features = FunAsrNanoFeatures.extract(modelAudio, isCancelled)
        val featureData = FloatArray(features.size * FEATURE_WIDTH)
        features.forEachIndexed { index, row -> row.copyInto(featureData, index * FEATURE_WIDTH) }

        checkCancelled(isCancelled)
        val logitsResult = tensor(featureData, 1, features.size.toLong(), FEATURE_WIDTH.toLong()).use { input ->
            session.run(mapOf(INPUT_NAME to input), setOf(CTC_OUTPUT_NAME))
        }
        logitsResult.use { output ->
            checkCancelled(isCancelled)
            val tensor = output[0] as OnnxTensor
            val shape = tensor.info.shape
            require(shape.size == 3 && shape[0] == 1L && shape[2] == CTC_CLASSES.toLong()) {
                "Sherpa Fun-ASR-Nano CTC 输出维度无效"
            }
            return FunAsrNanoCtcAlignment.align(
                text = text,
                targets = targets,
                logits = tensor.floatBuffer,
                frameCount = shape[1].toInt(),
                sampleCount = audio.size,
                isCancelled = isCancelled,
            )
        }
    }

    override fun close() = session.close()

    private fun tensor(values: FloatArray, vararg shape: Long): OnnxTensor =
        OnnxTensor.createTensor(environment, FloatBuffer.wrap(values), shape)

    private fun checkCancelled(isCancelled: () -> Boolean) {
        if (isCancelled()) throw CancellationException("用户取消")
    }

    private companion object {
        const val INPUT_NAME = "x"
        const val CTC_OUTPUT_NAME = "ctc_logits"
        const val FEATURE_WIDTH = 560
        const val CTC_CLASSES = 60_515
        const val MIN_AUDIO_SAMPLES = 1_040
    }
}
