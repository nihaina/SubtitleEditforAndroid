package com.subtitleedit.util.asr

import com.subtitleedit.util.AsrHotwords
import com.subtitleedit.util.Qwen3AsrBudget
import com.subtitleedit.util.Qwen3AsrHotwords
import com.subtitleedit.util.Qwen3AsrLanguageMapper
import com.subtitleedit.util.Qwen3AsrModelBudget
import com.subtitleedit.util.Qwen3AsrTextNormalizer
import com.subtitleedit.util.QwenBpeTokenizer
import com.subtitleedit.util.SpeechRecognizer.QwenChunkResult
import com.subtitleedit.util.SpeechRecognizer.SubtitleSegment
import com.subtitleedit.util.TokenTimestampGenerator

internal class Qwen3AsrBackend(
    language: String,
    private val experiment: Boolean,
    private val hotwords: String,
) : AsrBackend("Qwen3-ASR", tokenTimestamps = false) {
    private val forcedLanguage = Qwen3AsrLanguageMapper.toModelLanguage(language)
    private var tokenizer: QwenBpeTokenizer? = null
    private lateinit var budget: Qwen3AsrBudget
    private var session = 0L
    private var align = false
    override val require16kHz = true
    override val maxSamples get() = budget.maxSegmentSamples
    override val tokenTimestamps get() = align

    override fun open(files: AsrModelFiles, onHotwordsPrepared: HotwordsPrepared?, initializeVad: () -> Unit) {
        check(session == 0L)
        val selected = files.qwenFiles()
        val decoder = requireNotNull(selected.decoder)
        val cacheLength = Qwen3AsrModelBudget.readCacheLength(decoder)
        val encoder = QwenBpeTokenizer(requireNotNull(selected.tokens))
        val prepared = Qwen3AsrHotwords.prepare(
            AsrHotwords.parse(hotwords), Qwen3AsrBudget.fromCacheLength(cacheLength), encoder::measure
        )
        tokenizer = encoder
        budget = prepared.budget
        require(maxSamples >= Qwen3AsrBudget.MIN_SAMPLES) { "Qwen 模型音频输入上限过小" }
        onHotwordsPrepared?.invoke(prepared.usage, budget)
        align = experiment && TokenTimestampGenerator.isQwen3ForcedAlignerConfigured(files.context, files.settings)
        initializeVad()

        // The official ASR template puts the hotwords in the system message. The audio projection
        // replaces the placeholders between audio_start and audio_end at inference time.
        fun encode(text: String) = encoder.encode(text).map(Long::toInt).toIntArray()
        val prefix = intArrayOf(151644, 8948, 198) + encode(prepared.csv.replace(',', ' ')) +
            intArrayOf(151645, 198, 151644, 872, 198, 151669)
        val suffix = intArrayOf(151670, 151645, 198, 151644, 77091, 198, 11528) +
            (forcedLanguage?.let { encode(" $it") + ASR_TEXT } ?: intArrayOf())
        require(prefix.size + suffix.size <= budget.promptTokens)
        session = SpeechNative.qwen(
            requireNotNull(selected.joiner).absolutePath.encodeToByteArray(),
            requireNotNull(selected.encoder).absolutePath.encodeToByteArray(), decoder.absolutePath.encodeToByteArray(),
            files.settings.getSpeechAsrThreads(),
            prefix, suffix, budget.outputTokens, budget.totalTokens
        )
    }

    override fun decode(
        input: RecognitionInput,
        isCancelled: () -> Boolean,
        retry: ((LongRange) -> String)?,
    ): List<SubtitleSegment> {
        val bounds = input.bounds
        val result = decodeChunk(input.audioData, bounds.startTimeMs, bounds.endTimeMs, isCancelled)
        if (result.text.isBlank()) return emptyList()
        return listOf(SubtitleSegment(bounds.startTimeMs, bounds.endTimeMs, result.text))
    }

    fun decodeChunk(audio: FloatArray, startTimeMs: Long, endTimeMs: Long, isCancelled: () -> Boolean): QwenChunkResult {
        val encoder = checkNotNull(tokenizer) { "Qwen 识别器未初始化" }
        val cancel = SpeechCancellation(isCancelled)
        cancel.check()
        if (audio.none { it != 0f }) return QwenChunkResult(startTimeMs, endTimeMs, audio, "", "")
        val ids = SpeechNative.run(session, qwenInferenceAudio(audio, budget), cancel)
        val boundary = ids.indexOf(ASR_TEXT)
        val detected = forcedLanguage ?: if (boundary >= 0) encoder.decode(ids.take(boundary)).trim() else ""
        val text = if (forcedLanguage == null && boundary < 0) "" else encoder.decode(ids.drop(boundary + 1))
        return QwenChunkResult(startTimeMs, endTimeMs, audio, Qwen3AsrTextNormalizer.normalize(text), detected)
    }

    override fun close() {
        if (session != 0L) SpeechNative.close(session)
        session = 0L
        tokenizer = null
    }

    private companion object {
        const val ASR_TEXT = 151704
    }
}

internal fun qwenInferenceAudio(audio: FloatArray, budget: Qwen3AsrBudget): FloatArray {
    val input = if (audio.size < Qwen3AsrBudget.MIN_SAMPLES) audio.copyOf(Qwen3AsrBudget.MIN_SAMPLES) else audio
    check(input.size <= budget.maxSegmentSamples && budget.accepts(input.size)) { "Qwen 音频超出单段时长或 token 预算" }
    return input
}
