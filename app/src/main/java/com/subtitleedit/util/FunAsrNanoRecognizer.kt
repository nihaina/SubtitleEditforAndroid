package com.subtitleedit.util

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import java.io.Closeable
import java.io.File
import java.nio.FloatBuffer
import java.nio.LongBuffer
import java.util.concurrent.CancellationException

/** Runs the complete Fun-ASR-Nano INT8 ONNX component package. */
internal class FunAsrNanoRecognizer(
    private val modelDirectory: File,
    private val threads: Int,
    language: String? = null,
    hotwords: String = "",
) : Closeable {
    data class TokenSpan(val text: String, val startTimeMs: Long, val endTimeMs: Long)
    data class Result(val text: String, val tokens: List<TokenSpan>)

    private val environment = OrtEnvironment.getEnvironment()
    private val models = File(modelDirectory, "models")
    private val sessions = FunAsrNanoSessions(::openSession)
    private val assets = File(modelDirectory, "assets")
    private val tokenizer = FunAsrNanoQwenTokenizer(File(assets, "qwen3-tokenizer"))
    private val prompt = FunAsrNanoPrompt(language, hotwords, encode = tokenizer::encode)
    private val numberPrompt by lazy {
        FunAsrNanoPrompt(language, hotwords, inverseTextNormalization = false, encode = tokenizer::encode)
    }
    private val restoreNumbers = FunAsrNanoNumbers.supports(language)
    val hotwordUsage get() = prompt.usage
    private val ctcTokenizer by lazy { FunAsrNanoCtcTokenizer(File(assets, "multilingual.tiktoken")) }

    init {
        require(threads > 0) { "线程数必须大于零" }
        for (name in listOf(
            "audio_encoder.int8.onnx", "audio_adaptor.int8.onnx", "ctc_decoder.int8.onnx",
            "qwen3_prefill.int8.onnx", "qwen3_decode.int8.onnx", "qwen3_embed_tokens.int8.onnx",
            "qwen3_prefill.int8.onnx.data",
        )) {
            require(File(models, name).let { it.isFile && it.length() > 0 }) { "Fun-ASR-Nano 缺少模型文件 $name" }
        }
    }

    fun recognize(
        audio: FloatArray,
        alignTokens: Boolean = true,
        recoverText: (String) -> String = { it },
        onAlignmentFailure: (Exception) -> Unit = { throw it },
        isCancelled: () -> Boolean = { false },
    ): Result {
        checkCancelled(isCancelled)
        if (audio.isEmpty()) return Result("", emptyList())
        val modelAudio = if (audio.size < 1040) audio.copyOf(1040) else audio
        val features = FunAsrNanoFeatures.extract(modelAudio, isCancelled)
        val featureData = FloatArray(features.size * 560)
        features.forEachIndexed { index, row -> row.copyInto(featureData, index * 560) }
        val encoderResult = sessions["audio_encoder.int8.onnx"].let { encoder ->
            floatTensor(featureData, 1, features.size.toLong(), 560).use { input ->
                encoder.run(mapOf("fbank" to input))
            }
        }
        encoderResult.use { encoded ->
            checkCancelled(isCancelled)
            val encoderTensor = encoded[0] as OnnxTensor
            val embeddings = sessions["audio_adaptor.int8.onnx"].let { adaptor ->
                adaptor.run(mapOf("encoder_out" to encoderTensor)).use { output ->
                    (output[0] as OnnxTensor).floatBuffer.toArray()
                }
            }
            val audioTokenCount = (features.size + 7) / 8
            require(embeddings.size >= audioTokenCount * HIDDEN_SIZE) { "Fun-ASR-Nano 音频向量长度无效" }
            val text = recoverText(generate(prompt, embeddings, audioTokenCount, isCancelled))
            if (text.isEmpty() || !alignTokens) return Result(text, emptyList())
            return FunAsrNanoRecovery.attempt(onAlignmentFailure) {
                val targets = ctcTokenizer.encode(text)
                if (targets.isEmpty()) return@attempt Result(text, emptyList())
                checkCancelled(isCancelled)
                sessions["ctc_decoder.int8.onnx"].let { ctc ->
                    ctc.run(mapOf("encoder_out" to encoderTensor)).use { output ->
                        val tensor = output[0] as OnnxTensor
                        val shape = tensor.info.shape
                        require(shape.size == 3 && shape[0] == 1L && shape[2] == CTC_CLASSES.toLong()) {
                            "Fun-ASR-Nano CTC 输出维度无效"
                        }
                        val logits = tensor.floatBuffer
                        val frames = shape[1].toInt()
                        fun align(value: String): Result {
                            val spans = FunAsrNanoCtcAlignment.align(
                                text = value,
                                targets = if (value == text) targets else ctcTokenizer.encode(value),
                                logits = logits,
                                frameCount = frames,
                                sampleCount = audio.size,
                                isCancelled = isCancelled,
                            )
                            return Result(value, spans)
                        }
                        if (!restoreNumbers) return@use align(text)
                        FunAsrNanoNumbers.align(
                            text,
                            greedy = { ctcTokenizer.greedyDecode(logits, frames, isCancelled) },
                            retry = {
                                checkCancelled(isCancelled)
                                generate(numberPrompt, embeddings, audioTokenCount, isCancelled)
                            },
                            align = ::align,
                        )
                    }
                }
            } ?: Result(text, emptyList())
        }
    }

    private fun generate(
        prompt: FunAsrNanoPrompt,
        audioEmbeddings: FloatArray,
        audioTokenCount: Int,
        isCancelled: () -> Boolean,
    ): String {
        val ids = prompt.ids(audioTokenCount)
        val generated = mutableListOf<Int>()
        sessions["qwen3_embed_tokens.int8.onnx"].let { embedding ->
            val promptEmbedding = embedding.runIds(ids).also {
                audioEmbeddings.copyInto(it, prompt.audioOffset * HIDDEN_SIZE, 0, audioTokenCount * HIDDEN_SIZE)
            }
            val size = ids.size
            val mask = FloatArray(size * size) { index ->
                if (index % size > index / size) -Float.MAX_VALUE else 0f
            }
            val prefillResult = sessions["qwen3_prefill.int8.onnx"].let { prefill ->
                floatTensor(promptEmbedding, 1, size.toLong(), HIDDEN_SIZE.toLong()).use { input ->
                    floatTensor(mask, 1, 1, size.toLong(), size.toLong()).use { attention ->
                        longTensor(LongArray(size) { it.toLong() }, 1, size.toLong()).use { positions ->
                            prefill.run(mapOf("inputs_embeds" to input, "attention_mask" to attention, "position_ids" to positions))
                        }
                    }
                }
            }
            var past = prefillResult
            try {
                sessions["qwen3_decode.int8.onnx"].let { decode ->
                    var token = argmax((past[0] as OnnxTensor).floatBuffer)
                    for (step in 0 until 512) {
                        checkCancelled(isCancelled)
                        if (token == IM_END.toInt()) break
                        generated += token
                        val current = embedding.runIds(longArrayOf(token.toLong()))
                        val previousLength = (past[1] as OnnxTensor).info.shape[2]
                        val feed = mutableMapOf<String, OnnxTensor>()
                        for (layer in 0 until LAYERS) {
                            feed["past_key_$layer"] = past[1 + layer * 2] as OnnxTensor
                            feed["past_value_$layer"] = past[2 + layer * 2] as OnnxTensor
                        }
                        val next = floatTensor(current, 1, 1, HIDDEN_SIZE.toLong()).use { input ->
                            floatTensor(FloatArray((previousLength + 1).toInt()), 1, 1, 1, previousLength + 1).use { maskTensor ->
                                longTensor(longArrayOf(previousLength), 1, 1).use { position ->
                                    feed["inputs_embeds"] = input
                                    feed["attention_mask"] = maskTensor
                                    feed["position_ids"] = position
                                    decode.run(feed)
                                }
                            }
                        }
                        past.close()
                        past = next
                        token = argmax((past[0] as OnnxTensor).floatBuffer)
                    }
                }
            } finally {
                past.close()
            }
        }
        return tokenizer.decode(generated).replace("/sil", " ").trim()
    }

    private fun openSession(name: String): OrtSession = OrtSession.SessionOptions().use { options ->
        options.setIntraOpNumThreads(threads)
        options.setInterOpNumThreads(1)
        environment.createSession(File(models, name).absolutePath, options)
    }

    private fun OrtSession.runIds(ids: LongArray): FloatArray =
        longTensor(ids, 1, ids.size.toLong()).use { input ->
            run(mapOf("input_ids" to input)).use { output -> (output[0] as OnnxTensor).floatBuffer.toArray() }
        }

    private fun floatTensor(values: FloatArray, vararg shape: Long): OnnxTensor =
        OnnxTensor.createTensor(environment, FloatBuffer.wrap(values), shape)

    private fun longTensor(values: LongArray, vararg shape: Long): OnnxTensor =
        OnnxTensor.createTensor(environment, LongBuffer.wrap(values), shape)

    private fun FloatBuffer.toArray(): FloatArray = FloatArray(remaining()).also { get(it) }

    private fun argmax(values: FloatBuffer): Int {
        var result = 0
        var best = Float.NEGATIVE_INFINITY
        for (index in 0 until values.remaining()) {
            val value = values.get(index)
            if (value > best) { best = value; result = index }
        }
        return result
    }

    override fun close() = sessions.close()

    companion object {
        private const val HIDDEN_SIZE = 1024
        private const val LAYERS = 28
        internal const val CTC_CLASSES = 60515
        private const val IM_END = 151645L
        private fun checkCancelled(isCancelled: () -> Boolean) {
            if (isCancelled()) throw CancellationException("用户取消")
        }
    }

}
