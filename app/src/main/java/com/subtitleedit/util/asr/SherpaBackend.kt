package com.subtitleedit.util.asr

import android.util.Log
import com.k2fsa.sherpa.onnx.FeatureConfig
import com.k2fsa.sherpa.onnx.OfflineModelConfig
import com.k2fsa.sherpa.onnx.OfflineRecognizer
import com.k2fsa.sherpa.onnx.OfflineRecognizerConfig
import com.k2fsa.sherpa.onnx.OfflineRecognizerResult
import com.k2fsa.sherpa.onnx.OfflineStream
import com.subtitleedit.util.TokenTimestampSegmenter
import com.subtitleedit.util.WhisperRecognizer.SubtitleSegment
import java.util.concurrent.CancellationException

/** Sherpa 模型共用会话和逐窗口的 stream，具体模型只配置自己的输入和结果处理。 */
internal abstract class SherpaBackend(
    name: String,
    tokenTimestamps: Boolean,
    private val supportsHotwords: Boolean = false,
    private val failOnDecodeError: Boolean = false,
) : AsrBackend(name, tokenTimestamps) {
    protected lateinit var files: AsrModelFiles
        private set
    protected var recognizer: OfflineRecognizer? = null
        private set

    protected abstract fun modelConfig(files: AsrModelFiles, onHotwordsPrepared: HotwordsPrepared?): OfflineModelConfig

    protected open fun prepareRuntime() = Unit

    final override fun open(files: AsrModelFiles, onHotwordsPrepared: HotwordsPrepared?, initializeVad: () -> Unit) {
        this.files = files
        val model = modelConfig(files, onHotwordsPrepared)
        initializeVad()
        prepareRuntime()
        val config = OfflineRecognizerConfig(
            featConfig = FeatureConfig(sampleRate = ASR_SAMPLE_RATE, featureDim = 80),
            modelConfig = model,
            hotwordsScore = if (supportsHotwords) files.settings.getSpeechHotwordsScore() else 1.0f,
        )
        recognizer = OfflineRecognizer(assetManager = null, config = config)
        Log.d(ASR_TAG, "$name 识别器初始化成功")
    }

    override fun close() {
        val local = recognizer
        recognizer = null
        local?.release()
    }

    protected open fun prepareAudio(stream: OfflineStream, audio: FloatArray): FloatArray = audio

    protected fun runStream(
        rec: OfflineRecognizer,
        audio: FloatArray,
        isCancelled: () -> Boolean,
    ): OfflineRecognizerResult {
        val hotwords = if (supportsHotwords) buildSpeechHotwords() else ""
        val stream = if (hotwords.isEmpty()) rec.createStream() else rec.createStream(hotwords)
        try {
            stream.acceptWaveform(prepareAudio(stream, audio), ASR_SAMPLE_RATE)
            rec.decode(stream)
            if (isCancelled()) throw CancellationException("用户取消")
            return rec.getResult(stream)
        } finally {
            stream.release()
        }
    }

    private fun buildSpeechHotwords(): String {
        val settings = files.settings
        if (!settings.isSpeechHotwordsEnabled()) return ""

        return settings.getSpeechHotwords()
            .lines()
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .joinToString("\n")
    }

    protected open fun normalizeText(result: OfflineRecognizerResult, audioSamples: Int): String = result.text.trim()

    protected open fun regularSegments(
        input: RecognitionInput,
        result: OfflineRecognizerResult,
        text: String,
    ): List<SubtitleSegment> {
        val range = input.bounds
        return listOf(SubtitleSegment(range.startTimeMs, range.endTimeMs, text))
    }

    final override fun decode(
        input: RecognitionInput,
        isCancelled: () -> Boolean,
        retry: ((LongRange) -> String)?,
    ) = decodeInput(input, isCancelled, checkNotNull(recognizer) { "$name 识别器未初始化" })

    protected fun decodeInput(
        input: RecognitionInput,
        isCancelled: () -> Boolean,
        recognizer: OfflineRecognizer,
    ): List<SubtitleSegment> {
        if (isCancelled()) throw CancellationException("用户取消")
        try {
            val result = runStream(recognizer, input.audioData, isCancelled)
            val text = normalizeText(result, input.audioData.size)
            if (text.isEmpty()) return emptyList()
            if (!tokenTimestamps) return regularSegments(input, result, text)

            val segments = TokenTimestampSegmenter.fromTokens(
                tokens = result.tokens,
                timestamps = result.timestamps,
                durations = result.durations,
                audioStartTimeMs = input.startTimeMs,
                audioEndTimeMs = input.audioEndTimeMs,
            ).map { SubtitleSegment(it.startTimeMs, it.endTimeMs, it.text, it.parts) }
            if (segments.isEmpty()) {
                Log.w(ASR_TAG, "$name 未返回有效 token 时间戳，跳过当前输入窗口")
            }
            return segments
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.e(ASR_TAG, "$name 识别段失败", e)
            if (failOnDecodeError) throw e
            return emptyList()
        }
    }
}
