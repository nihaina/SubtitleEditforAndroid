package com.subtitleedit.util.asr

import android.util.Log
import com.k2fsa.sherpa.onnx.OfflineModelConfig
import com.k2fsa.sherpa.onnx.OfflineQwen3AsrModelConfig
import com.k2fsa.sherpa.onnx.OfflineRecognizerResult
import com.k2fsa.sherpa.onnx.OfflineStream
import com.subtitleedit.util.Qwen3AsrBudget
import com.subtitleedit.util.Qwen3AsrHotwords
import com.subtitleedit.util.Qwen3AsrLanguageMapper
import com.subtitleedit.util.Qwen3AsrModelBudget
import com.subtitleedit.util.Qwen3AsrTextNormalizer
import com.subtitleedit.util.TokenTimestampGenerator
import com.subtitleedit.util.WhisperRecognizer.QwenChunkResult
import java.io.File

internal class Qwen3AsrBackend(
    private val language: String,
    private val experiment: Boolean,
    private val hotwords: String,
) : SherpaBackend("Qwen3-ASR", tokenTimestamps = false, failOnDecodeError = true) {
    private var prompt: Qwen3AsrHotwords? = null
    override val require16kHz = true
    override val maxSamples get() = checkNotNull(prompt).budget.maxSamples
    override val tokenTimestamps get() = experiment &&
        TokenTimestampGenerator.isQwen3ForcedAlignerConfigured(files.context, files.settings)

    override fun modelConfig(files: AsrModelFiles, onHotwordsPrepared: HotwordsPrepared?): OfflineModelConfig {
        val encoder = files.encoder()
        val decoder = files.decoder()
        val frontend = files.convFrontend()
        val tokenizer = files.tokenizerDirectory()
        val cacheLength = Qwen3AsrModelBudget.readCacheLength(File(decoder))
        val prepared = Qwen3AsrHotwords.prepare(hotwords, Qwen3AsrBudget.fromCacheLength(cacheLength), File(tokenizer))
        val budget = prepared.budget
        require(budget.maxSamples >= Qwen3AsrBudget.MIN_SAMPLES) { "Qwen 模型音频输入上限过小" }
        prompt = prepared
        onHotwordsPrepared?.invoke(prepared.usage, budget)
        Log.i(ASR_TAG, "Qwen 上下文预算：总量=${budget.totalTokens}, 热词=${prepared.usage}, " +
            "生成预留=${budget.outputTokens}, 音频=${budget.audioTokens}, " +
            "单段上限=${budget.maxSamples * 1000L / ASR_SAMPLE_RATE}ms")
        return OfflineModelConfig(
            qwen3Asr = OfflineQwen3AsrModelConfig(
                convFrontend = frontend,
                encoder = encoder,
                decoder = decoder,
                tokenizer = tokenizer,
                maxTotalLen = budget.totalTokens,
                maxNewTokens = budget.outputTokens,
            ),
            tokens = "",
            numThreads = files.settings.getSpeechWhisperThreads(),
            debug = true,
            provider = "cpu",
        )
    }

    override fun prepareAudio(stream: OfflineStream, audio: FloatArray): FloatArray {
        Qwen3AsrLanguageMapper.toModelLanguage(language)?.let { stream.setOption("language", it) }
        val prepared = checkNotNull(prompt)
        if (prepared.csv.isNotEmpty()) stream.setOption("hotwords", prepared.csv)
        // 仅为推理补齐短尾段，保留强制对齐使用的原始音频和范围。
        return qwenInferenceAudio(audio, prepared.budget)
    }

    override fun normalizeText(result: OfflineRecognizerResult, audioSamples: Int): String {
        val text = Qwen3AsrTextNormalizer.normalize(result.text)
        if (text.isEmpty()) {
            Log.w(ASR_TAG, "Qwen 当前预算内音频段返回空文本：samples=$audioSamples, tokens=${result.tokens.size}")
        }
        return text
    }

    fun decodeChunk(audio: FloatArray, startTimeMs: Long, endTimeMs: Long, isCancelled: () -> Boolean): QwenChunkResult {
        val rec = requireNotNull(recognizer) { "Qwen 识别器未初始化" }
        val result = runStream(rec, audio, isCancelled)
        return QwenChunkResult(
            startTimeMs = startTimeMs,
            endTimeMs = endTimeMs,
            audio = audio,
            text = Qwen3AsrTextNormalizer.normalize(result.text),
            detectedLanguage = result.lang,
        )
    }

    override fun close() {
        prompt = null
        super.close()
    }
}

internal fun qwenInferenceAudio(audio: FloatArray, budget: Qwen3AsrBudget): FloatArray {
    val input = if (audio.size < Qwen3AsrBudget.MIN_SAMPLES) audio.copyOf(Qwen3AsrBudget.MIN_SAMPLES) else audio
    check(budget.accepts(input.size)) { "Qwen 音频分段超出 token 预算" }
    return input
}
