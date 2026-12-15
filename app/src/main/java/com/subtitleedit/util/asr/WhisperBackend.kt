package com.subtitleedit.util.asr

import com.k2fsa.sherpa.onnx.OfflineModelConfig
import com.k2fsa.sherpa.onnx.OfflineRecognizerResult
import com.k2fsa.sherpa.onnx.OfflineWhisperModelConfig
import com.subtitleedit.util.AsrLanguageCatalog
import com.subtitleedit.util.WhisperRecognizer.SubtitleSegment

internal class WhisperBackend(
    private val language: String,
    explicitWhisper: Boolean,
    tokenTimestamps: Boolean,
) : SherpaBackend(
    name = "Whisper",
    // Unknown legacy model keys also used Whisper, with the generic timestamp flag and no hotwords.
    tokenTimestamps = !explicitWhisper && tokenTimestamps,
    supportsHotwords = explicitWhisper,
) {
    override val useSegmentBounds = false

    override fun modelConfig(files: AsrModelFiles, onHotwordsPrepared: HotwordsPrepared?) = OfflineModelConfig(
        whisper = whisperConfig(files.encoder(), files.decoder(), language),
        tokens = files.tokens(),
        numThreads = files.settings.getSpeechWhisperThreads(),
        debug = true,
        provider = "cpu",
    )

    override fun regularSegments(
        input: RecognitionInput,
        result: OfflineRecognizerResult,
        text: String,
    ) = whisperSegments(text, result.tokens, result.timestamps, input.startTimeMs, input.audioData.size)
}

internal fun whisperConfig(encoder: String, decoder: String, language: String) = OfflineWhisperModelConfig(
    encoder = encoder,
    decoder = decoder,
    language = if (language == "自动检测") "" else AsrLanguageCatalog.whisperCodeForLabel(language),
    task = "transcribe",
    tailPaddings = 1000,
    enableTokenTimestamps = true,
    enableSegmentTimestamps = false,
)

private const val SENTENCE_ENDINGS = ".。?？!！"
private val sentencePattern = Regex("([^.!?。！？]+[.!?。！？]+)")

/** Whisper 的时间戳相对于当前窗口。缺少时间戳时按原有字符占比估算句长。 */
internal fun whisperSegments(
    text: String,
    tokens: Array<String>,
    timestamps: FloatArray,
    startTimeMs: Long,
    sampleCount: Int,
): List<SubtitleSegment> {
    if (text.isEmpty()) return emptyList()
    val segments = mutableListOf<SubtitleSegment>()
    var start = startTimeMs
    if (tokens.isNotEmpty() && tokens.size == timestamps.size) {
        val sentence = StringBuilder()
        for ((index, token) in tokens.withIndex()) {
            sentence.append(token)
            val endsSentence = token.isNotEmpty() && token.last() in SENTENCE_ENDINGS
            if (!endsSentence && index != tokens.lastIndex) continue
            val end = startTimeMs + (timestamps[index] * 1000).toLong()
            val value = sentence.toString().trim()
            if (value.isNotEmpty()) segments.add(SubtitleSegment(start, end, value))
            sentence.clear()
            start = end
        }
    } else {
        val sentences = sentencePattern.findAll(text).map { it.value.trim() }.toList().ifEmpty { listOf(text) }
        val msPerChar = (sampleCount * 1000L / ASR_SAMPLE_RATE).toFloat() / text.length
        for (sentence in sentences) {
            val end = start + (sentence.length * msPerChar).toLong()
            segments.add(SubtitleSegment(start, end, sentence))
            start = end
        }
    }
    return segments
}
