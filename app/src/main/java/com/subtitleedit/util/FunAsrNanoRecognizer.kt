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
internal class FunAsrNanoRecognizer @JvmOverloads constructor(
    private val modelDirectory: File,
    private val threads: Int,
    language: String? = null,
    hotwords: String = "",
    mode: FunAsrMode = FunAsrMode.FULL,
    npu: FunAsrNpuContext? = null,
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

    val nativeEngine = FunAsrEngine.create(models, threads, mode, npu)

    fun recognize(
        audio: FloatArray,
        alignTokens: Boolean = true,
        recoverText: (String) -> String = { it },
        onAlignmentFailure: (Exception) -> Unit = { throw it },
        isCancelled: () -> Boolean = { false },
    ): Result = recognizeLane(0, audio, alignTokens, recoverText, onAlignmentFailure, isCancelled)

    class Prepared(val handle: Long, val rows: Int) : Closeable {
        override fun close() = FunAsrNative.end(handle)
    }

    private fun features(audio: FloatArray, isCancelled: () -> Boolean): FloatArray {
        val modelAudio = if (audio.size < 1040) audio.copyOf(1040) else audio
        val frames = FunAsrNanoFeatures.extract(modelAudio, isCancelled)
        val data = FloatArray(frames.size * 560)
        frames.forEachIndexed { index, row -> row.copyInto(data, index * 560) }
        return data
    }

    fun prepare(lane: Int, audio: FloatArray, isCancelled: () -> Boolean): Prepared {
        checkCancelled(isCancelled)
        val data = features(audio, isCancelled)
        val handle = checkNotNull(nativeEngine).encodeAhead(lane, data, FunAsrCancellation(isCancelled))
        return Prepared(handle, data.size / 560)
    }

    fun recognizeLane(
        lane: Int,
        audio: FloatArray,
        alignTokens: Boolean,
        recoverText: (String) -> String,
        onAlignmentFailure: (Exception) -> Unit,
        isCancelled: () -> Boolean,
        trace: FunAsrTrace? = null,
        prepared: Prepared? = null,
    ): Result {
        checkCancelled(isCancelled)
        if (audio.isEmpty()) return Result("", emptyList())
        val featureData = if (prepared == null) features(audio, isCancelled) else null
        val start = if (trace != null) System.nanoTime() else 0L
        val rows = prepared?.rows ?: (checkNotNull(featureData).size / 560)
        val audioTokenCount = (rows + 7) / 8
        nativeEngine?.let { engine ->
            val cancel = FunAsrCancellation(isCancelled)
            fun consume(segment: Long): Result {
                if (trace != null) trace.encoderNs += System.nanoTime() - start
                fun generateNative(p: FunAsrNanoPrompt): String {
                    cancel.check()
                    val times = if (trace != null) LongArray(2) else null
                    val ids = FunAsrNative.generate(segment, p.ids(audioTokenCount), p.audioOffset, cancel, times)
                    if (trace != null && times != null) {
                        trace.prefillNs += times[0]
                        trace.decodeNs += times[1]
                        trace.generated.add(ids)
                    }
                    return tokenizer.decode(ids.asList()).replace("/sil", " ").trim()
                }
                val text = recoverText(generateNative(prompt))
                return finish(text, alignTokens, audio.size, isCancelled, onAlignmentFailure, trace,
                    retry = { generateNative(numberPrompt) },
                ) { align ->
                    val frames = FunAsrNative.ctc(segment)
                    if (engine.mode == FunAsrMode.FULL) {
                        align(null, frames, segment, cancel)
                    } else {
                        align(FloatBuffer.wrap(FunAsrNative.copyCtc(segment)), frames, 0L, cancel)
                    }
                }
            }
            if (prepared != null) return consume(prepared.handle)
            return engine.withSegment(lane, checkNotNull(featureData), cancel, ::consume)
        }
        checkNotNull(featureData)
        check(lane == 0)
        val encoderResult = sessions["audio_encoder.int8.onnx"].let { encoder ->
            floatTensor(featureData, 1, rows.toLong(), 560).use { input ->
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
            if (trace != null) trace.encoderNs += System.nanoTime() - start
            fun generateKotlin(p: FunAsrNanoPrompt) = generate(p, embeddings, audioTokenCount, isCancelled, trace)
            val text = recoverText(generateKotlin(prompt))
            return finish(text, alignTokens, audio.size, isCancelled, onAlignmentFailure, trace,
                retry = { generateKotlin(numberPrompt) },
            ) { align ->
                sessions["ctc_decoder.int8.onnx"].run(mapOf("encoder_out" to encoderTensor)).use { output ->
                    val tensor = output[0] as OnnxTensor
                    val shape = tensor.info.shape
                    require(shape.size == 3 && shape[0] == 1L && shape[2] == CTC_CLASSES.toLong()) {
                        "Fun-ASR-Nano CTC 输出维度无效"
                    }
                    align(tensor.floatBuffer, shape[1].toInt(), 0L, FunAsrCancellation(isCancelled))
                }
            }
        }
    }

    private fun finish(
        text: String,
        alignTokens: Boolean,
        samples: Int,
        isCancelled: () -> Boolean,
        onFailure: (Exception) -> Unit,
        trace: FunAsrTrace?,
        retry: () -> String,
        withCtc: ((FloatBuffer?, Int, Long, FunAsrCancellation) -> Result) -> Result,
    ): Result {
        if (text.isEmpty() || !alignTokens) return Result(text, emptyList())
        val start = if (trace != null) System.nanoTime() else 0L
        var retryNs = 0L
        val result = FunAsrNanoRecovery.attempt(onFailure) {
            val targets = ctcTokenizer.encode(text)
            if (targets.isEmpty()) return@attempt Result(text, emptyList())
            checkCancelled(isCancelled)
            withCtc { logits, frames, segment, cancel ->
                fun align(value: String): Result {
                    val tokens = if (value == text) targets else ctcTokenizer.encode(value)
                    val spans = when {
                        tokens.isEmpty() -> emptyList()
                        logits != null -> FunAsrNanoCtcAlignment.align(value, tokens, logits, frames, samples, isCancelled)
                        else -> {
                            val bounds = FunAsrNative.align(segment, IntArray(tokens.size) { tokens[it].id }, cancel)
                            funAsrNanoBuildTokenSpans(value, tokens, IntArray(tokens.size) { bounds[2*it] },
                                IntArray(tokens.size) { bounds[2*it+1] }, samples)
                        }
                    }
                    return Result(value, spans)
                }
                if (!restoreNumbers) align(text) else FunAsrNanoNumbers.align(
                    text,
                    greedy = {
                        if (logits != null) ctcTokenizer.greedyDecode(logits, frames, isCancelled)
                        else ctcTokenizer.decodeIds(FunAsrNative.greedy(segment, cancel))
                    },
                    retry = {
                        checkCancelled(isCancelled)
                        val before = if (trace != null) System.nanoTime() else 0L
                        retry().also { if (trace != null) retryNs += System.nanoTime() - before }
                    },
                    align = ::align,
                )
            }
        } ?: Result(text, emptyList())
        if (trace != null) trace.ctcNs += System.nanoTime() - start - retryNs
        return result
    }

    private fun generate(
        prompt: FunAsrNanoPrompt,
        audioEmbeddings: FloatArray,
        audioTokenCount: Int,
        isCancelled: () -> Boolean,
        trace: FunAsrTrace?,
    ): String {
        val start = if (trace != null) System.nanoTime() else 0L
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
            val split = if (trace != null) System.nanoTime() else 0L
            if (trace != null) trace.prefillNs += split - start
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
            if (trace != null) {
                trace.decodeNs += System.nanoTime() - split
                trace.generated.add(generated.toIntArray())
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

    override fun close() {
        nativeEngine?.close()
        sessions.close()
    }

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
