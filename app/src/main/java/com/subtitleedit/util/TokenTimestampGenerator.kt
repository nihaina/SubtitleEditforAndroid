package com.subtitleedit.util

import android.content.Context
import android.net.Uri
import android.util.Log
import com.subtitleedit.repository.DefaultSpeechRecognitionService
import com.subtitleedit.repository.SpeechRecognitionService
import java.io.File

class TokenTimestampGenerator(context: Context) {
    internal var onHotwordsPrepared: ((AsrHotwords.Usage, Qwen3AsrBudget?) -> Unit)? = null

    data class Segment(
        val startTime: Long,
        val endTime: Long,
        val text: String = ""
    )

    private val appContext = context.applicationContext
    private val settingsManager = SettingsManager.getInstance(appContext)
    private val speechRecognitionService: SpeechRecognitionService = DefaultSpeechRecognitionService()

    /**
     * Adapts an independent aligner's character/word spans to the experiment timeline format.
     * The Qwen3-ForcedAligner path uses this after its ONNX inference; ASR token timestamps use
     * [TokenTimestampSegmenter] directly.
     */
    fun segmentsFromForcedAlignment(
        units: List<ForcedAlignmentUnit>,
        audioStartTimeMs: Long,
        audioEndTimeMs: Long,
    ): List<Segment> {
        val modelType = SettingsManager.ASR_MODEL_QWEN3_ASR
        val mergeEnabled = settingsManager.isSpeechTokenTimestampMergeEnabled(modelType)
        val smart = settingsManager.isSpeechTokenTimestampSmartMergeEnabled(modelType)
        val punctuationSplitEnabled = smart &&
            settingsManager.isSpeechTokenTimestampPunctuationSplitEnabled(modelType)
        val punctuationMarks = AsrPunctuationOptions.codePoints(
            settingsManager.getSpeechTokenTimestampSplitPunctuation(modelType)
        )
        val aligned = ForcedAlignmentSegmenter.split(
            units = units,
            audioStartTimeMs = audioStartTimeMs,
            audioEndTimeMs = audioEndTimeMs,
            // Do not pre-group aligned units. The configured merge/filter pass must see each
            // unit boundary, including when segment merging is disabled.
            splitGapMs = 0,
        )
        val segments = if (mergeEnabled) {
            ForcedAlignmentSegmenter.mergeSegments(
                segments = aligned,
                maxGapMs = settingsManager.getSpeechTokenTimestampMergeGapMs(modelType),
                smart = smart,
                maxCharacters = settingsManager.getSpeechTokenTimestampMergeMaxCharacters(modelType)
                    .takeIf { smart && settingsManager.isSpeechTokenTimestampLongSegmentFilterEnabled(modelType) },
                splitOnPunctuation = punctuationSplitEnabled,
                punctuationMarks = punctuationMarks,
            ).map { Segment(it.startTimeMs, it.endTimeMs, it.text) }
        } else {
            aligned.map { Segment(it.startTimeMs, it.endTimeMs, it.text) }
        }
        return segments
    }

    fun generateSegments(
        pcmFile: File,
        language: String = "自动检测",
        progressCallback: (progress: Int, status: String) -> Unit = { _, _ -> },
        isCancelled: () -> Boolean = { false }
    ): Result<List<Segment>> = generateSegments(
        pcmFile = pcmFile,
        language = language,
        progressCallback = progressCallback,
        isCancelled = isCancelled,
        modelConfig = currentModelConfig(settingsManager),
    )

    internal fun generateSegments(
        pcmFile: File,
        language: String,
        progressCallback: (Int, String) -> Unit,
        isCancelled: () -> Boolean,
        modelConfig: ModelConfig
    ): Result<List<Segment>> {
        if (modelConfig.modelType == SettingsManager.ASR_MODEL_QWEN3_ASR) {
            return generateQwen3Segments(pcmFile, language, progressCallback, isCancelled, modelConfig)
        }
        if (!isConfigured(appContext, modelConfig)) {
            return Result.failure(
                Exception("实验打轴需要先配置当前ASR 模型")
            )
        }

        val recognizer = speechRecognitionService.createRecognizer(
            encoderPath = modelConfig.encoderPath,
            decoderPath = modelConfig.decoderPath,
            joinerPath = modelConfig.joinerPath,
            tokensPath = modelConfig.tokensPath,
            vadModelPath = "",
            useVad = false,
            language = language,
            contentResolver = appContext.contentResolver,
            context = appContext,
            modelType = modelConfig.modelType,
            tokenTimestampExperiment = true,
            qwen3AsrHotwords = modelConfig.qwen3AsrHotwords,
            senseVoiceProvider = modelConfig.senseVoiceProvider,
            senseVoiceNpuDurationSeconds = modelConfig.senseVoiceNpuDurationSeconds,
        )
        return recognizer.recognize(
            audioFile = pcmFile,
            progressCallback = { progress, status, _ ->
                progressCallback(progress, status)
            },
            isCancelled = isCancelled
        ).mapCatching { recognizedSegments ->
            recognizedSegments.map { segment ->
                Segment(segment.startTime, segment.endTime, segment.text)
            }.ifEmpty {
                error("当前模型未生成有效 token 时间轴")
            }
        }
    }

    private fun generateQwen3Segments(
        pcmFile: File,
        language: String,
        progressCallback: (Int, String) -> Unit,
        isCancelled: () -> Boolean,
        modelConfig: ModelConfig,
    ): Result<List<Segment>> {
        val tokenizerPath = modelConfig.tokensPath
        val alignerPath = modelConfig.forcedAlignerPath
        val tokenizerDirectory = localFile(tokenizerPath)
        val alignerFile = localFile(alignerPath)
        if (tokenizerDirectory == null || !tokenizerDirectory.isDirectory) {
            return Result.failure(IllegalStateException("无法读取 Qwen3 tokenizer 目录"))
        }
        if (!Qwen3ForcedAlignerModelFiles.isConfigured(alignerFile, appContext.filesDir)) {
            return Result.failure(IllegalStateException("请重新导入配套的 ForcedAligner .onnx 和 .onnx.data 两个文件"))
        }
        if (!QwenHuggingFaceTokenizer.isAvailable()) {
            return Result.failure(IllegalStateException("未加载 libqwen_tokenizer，请检查 APK ABI"))
        }
        return runCatching {
            if (isCancelled()) error("用户取消")
            progressCallback(1, "检查 Qwen3 对齐 tokenizer")
            // Validate official token IDs before spending time on ASR or loading ONNX weights.
            Qwen3ForcedAlignmentTextEncoder(tokenizerDirectory).use { encoder ->
                progressCallback(5, "Qwen3-ASR 识别文本")
                val recognizer = speechRecognitionService.createRecognizer(
                    encoderPath = modelConfig.encoderPath,
                    decoderPath = modelConfig.decoderPath,
                    joinerPath = modelConfig.joinerPath,
                    tokensPath = tokenizerPath,
                    vadModelPath = "",
                    useVad = false,
                    language = language,
                    contentResolver = appContext.contentResolver,
                    context = appContext,
                    modelType = SettingsManager.ASR_MODEL_QWEN3_ASR,
                    qwen3AsrHotwords = modelConfig.qwen3AsrHotwords,
                )
                recognizer.onHotwordsPrepared = onHotwordsPrepared
                val recognized = recognizer.recognizeQwenChunks(
                    audioFile = pcmFile,
                    progressCallback = { progress, status -> progressCallback(5 + progress / 3, status) },
                    isCancelled = isCancelled,
                ).getOrThrow()
                if (recognized.isEmpty()) error("Qwen3-ASR 未识别到文本")
                val extractor = QwenLogMelExtractor()
                val output = mutableListOf<ForcedAlignmentUnit>()
                if (isCancelled()) error("用户取消")
                progressCallback(40, "加载 Qwen3 ForcedAligner")
                Qwen3ForcedAlignerOnnx(requireNotNull(alignerFile)).use { aligner ->
                    recognized.forEachIndexed { index, segment ->
                            if (isCancelled()) error("用户取消")
                            if (segment.text.isBlank()) return@forEachIndexed
                            // Qwen ASR may emit a punctuation-only tail. It has no alignable
                            // units after the official tokenizer's character filtering; skip it
                            // instead of aborting the whole audio job.
                            if (!hasAlignableQwenText(segment.text)) {
                                Log.w(TAG, "跳过不可对齐的 Qwen 文本段 ${index + 1}/${recognized.size}: ${segment.text}")
                                progressCallback(40 + (index + 1) * 50 / recognized.size, "跳过不可对齐片段 ${index + 1}/${recognized.size}")
                                return@forEachIndexed
                            }
                            val samples = segment.audio
                            if (samples.isEmpty()) return@forEachIndexed
                            val features = extractor.extract(samples)
                            val alignmentLanguage = Qwen3AsrLanguageMapper.forForcedAlignment(
                                language, segment.detectedLanguage,
                            )
                            val alignmentText = JapaneseNumberNormalizer.normalize(segment.text, alignmentLanguage)
                            val encoded = runCatching {
                                encoder.encode(alignmentText.textForAlignment, alignmentLanguage, features.first().size)
                            }.getOrElse { error ->
                                if (error.message?.contains("没有可对齐") == true) {
                                    Log.w(TAG, "跳过不可对齐的 Qwen 文本段 ${index + 1}/${recognized.size}: ${segment.text}")
                                    progressCallback(40 + (index + 1) * 50 / recognized.size, "跳过不可对齐片段 ${index + 1}/${recognized.size}")
                                    return@forEachIndexed
                                }
                                throw error
                            }
                            val aligned = aligner.align(
                                Qwen3ForcedAlignerOnnx.Input(
                                    inputIds = encoded.inputIds,
                                    inputFeatures = features,
                                    attentionMask = LongArray(encoded.inputIds.size) { 1L },
                                    featureAttentionMask = LongArray(features.first().size) { 1L },
                                    timestampPositions = encoded.timestampPositions,
                                    units = encoded.units,
                                )
                            )
                            output += alignmentText.restore(aligned).map { unit ->
                                unit.copy(
                                    startTimeMs = unit.startTimeMs + segment.startTimeMs,
                                    endTimeMs = unit.endTimeMs + segment.startTimeMs,
                                )
                            }
                            progressCallback(40 + (index + 1) * 50 / recognized.size, "对齐 ${index + 1}/${recognized.size}")
                    }
                }
                val durationMs = Pcm16WavReader(pcmFile).use { it.totalSamples * 1000L / it.sampleRate }
                val segments = segmentsFromForcedAlignment(output, 0L, durationMs)
                if (segments.isEmpty()) error("Qwen3 ForcedAligner 未生成有效时间轴")
                progressCallback(100, "Qwen3 对齐完成")
                segments
            }
        }
    }

    private fun hasAlignableQwenText(text: String): Boolean =
        text.any { it == '\'' || it.isLetterOrDigit() }

    private fun localFile(path: String): File? {
        if (path.isBlank()) return null
        val uri = Uri.parse(path)
        return if (uri.scheme.isNullOrEmpty() || uri.scheme == "file") {
            File(uri.path ?: path)
        } else null
    }

    fun generateUncoveredSegments(
        pcmFile: File,
        occupiedTimeRangesMs: List<Pair<Long, Long>>,
        language: String = "自动检测",
        progressCallback: (progress: Int, status: String) -> Unit = { _, _ -> },
        isCancelled: () -> Boolean = { false }
    ): Result<List<Segment>> {
        return generateSegments(
            pcmFile = pcmFile,
            language = language,
            progressCallback = progressCallback,
            isCancelled = isCancelled
        ).map { segments ->
            subtractOccupiedRanges(segments, occupiedTimeRangesMs)
        }
    }

    private fun subtractOccupiedRanges(
        segments: List<Segment>,
        occupiedTimeRangesMs: List<Pair<Long, Long>>
    ): List<Segment> {
        if (segments.isEmpty() || occupiedTimeRangesMs.isEmpty()) return segments

        val occupiedRanges = mergeRanges(
            occupiedTimeRangesMs.mapNotNull { (startTime, endTime) ->
                val start = startTime.coerceAtLeast(0L)
                val end = endTime.coerceAtLeast(start)
                if (end > start) Segment(start, end) else null
            }
        )
        if (occupiedRanges.isEmpty()) return segments

        return segments.flatMap { segment ->
            val uncovered = mutableListOf<Segment>()
            var cursor = segment.startTime
            for (occupied in occupiedRanges) {
                if (occupied.endTime <= cursor) continue
                if (occupied.startTime >= segment.endTime) break

                val uncoveredEnd = minOf(occupied.startTime, segment.endTime)
                if (uncoveredEnd > cursor) {
                    uncovered += Segment(cursor, uncoveredEnd)
                }
                cursor = maxOf(cursor, occupied.endTime)
                if (cursor >= segment.endTime) break
            }
            if (cursor < segment.endTime) {
                uncovered += Segment(cursor, segment.endTime)
            }
            uncovered
        }
    }

    private fun mergeRanges(ranges: List<Segment>): List<Segment> {
        if (ranges.size < 2) return ranges

        val sortedRanges = ranges.sortedBy { it.startTime }
        val merged = mutableListOf<Segment>()
        var current = sortedRanges.first()
        for (next in sortedRanges.drop(1)) {
            if (next.startTime <= current.endTime) {
                current = current.copy(endTime = maxOf(current.endTime, next.endTime))
            } else {
                merged += current
                current = next
            }
        }
        merged += current
        return merged
    }

    internal data class ModelConfig(
        val modelType: String,
        val encoderPath: String = "",
        val decoderPath: String = "",
        val joinerPath: String = "",
        val tokensPath: String = "",
        val forcedAlignerPath: String = "",
        val qwen3AsrHotwords: String = "",
        val senseVoiceProvider: String? = null,
        val senseVoiceNpuDurationSeconds: Int? = null,
    )

    companion object {
        private const val TAG = "TokenTimestampGenerator"

        fun isSupported(context: Context, settingsManager: SettingsManager): Boolean =
                (settingsManager.getAsrModelType() != SettingsManager.ASR_MODEL_QWEN3_ASR ||
                    isQwen3ForcedAlignerConfigured(context, settingsManager))

        fun isConfigured(
            context: Context,
            model: AsrModelChoice = AsrModelChoice.current(SettingsManager.getInstance(context)),
        ): Boolean {
            val settings = SettingsManager.getInstance(context.applicationContext)
            return model.isImported(context, model.paths(settings)) &&
                (model.variant == null || isQwen3ForcedAlignerConfigured(context, settings))
        }

        internal fun isSenseVoiceConfigured(context: Context): Boolean {
            val settings = SettingsManager.getInstance(context.applicationContext)
            return isConfigured(context, AsrModelChoice.current(settings, SettingsManager.ASR_MODEL_SENSEVOICE))
        }

        fun modelPath(settingsManager: SettingsManager): String =
            if (settingsManager.getAsrModelType() == SettingsManager.ASR_MODEL_QWEN3_ASR) {
                settingsManager.getQwen3ForcedAlignerPath()
            } else {
                currentModelConfig(settingsManager).encoderPath
            }

        fun tokensPath(settingsManager: SettingsManager): String =
            if (settingsManager.getAsrModelType() == SettingsManager.ASR_MODEL_QWEN3_ASR) {
                settingsManager.getQwen3AsrTokenizerPath()
            } else {
                currentModelConfig(settingsManager).tokensPath
            }

        fun modelDisplayName(settingsManager: SettingsManager): String =
            modelDisplayName(settingsManager.getAsrModelType())

        internal fun modelDisplayName(modelType: String): String = when (modelType) {
            SettingsManager.ASR_MODEL_SENSEVOICE -> "SenseVoice"
            SettingsManager.ASR_MODEL_HAAS -> "Haas-ja-v1.0"
            SettingsManager.ASR_MODEL_PARAKEET_TDT -> "Parakeet TDT"
            SettingsManager.ASR_MODEL_PARAKEET_CTC_JA -> "Parakeet TDT-CTC 日语"
            SettingsManager.ASR_MODEL_FUNASR_NANO -> "Fun-ASR-Nano"
            SettingsManager.ASR_MODEL_QWEN3_ASR -> "Qwen3-ForcedAligner"
            else -> "ASR"
        }

        fun isQwen3ForcedAlignerConfigured(context: Context, settingsManager: SettingsManager): Boolean {
            val path = settingsManager.getQwen3ForcedAlignerPath()
            if (path.isBlank()) return false
            val uri = Uri.parse(path)
            val file = if (uri.scheme.isNullOrEmpty() || uri.scheme == "file") {
                File(uri.path ?: path)
            } else {
                null
            }
            return Qwen3ForcedAlignerModelFiles.isConfigured(file, context.filesDir)
        }

        private fun currentModelConfig(
            settings: SettingsManager,
            model: AsrModelChoice = AsrModelChoice.current(settings),
        ): ModelConfig {
            val paths = model.paths(settings)
            return ModelConfig(
                modelType = model.type,
                senseVoiceProvider = model.provider,
                senseVoiceNpuDurationSeconds = settings.getSenseVoiceNpuDurationSeconds(),
                encoderPath = paths.encoder,
                decoderPath = paths.decoder,
                joinerPath = paths.joiner,
                tokensPath = paths.tokens,
                forcedAlignerPath = if (model.variant != null) settings.getQwen3ForcedAlignerPath() else "",
                qwen3AsrHotwords = when (model.type) {
                    SettingsManager.ASR_MODEL_FUNASR_NANO -> settings.getFunAsrNanoHotwords()
                    SettingsManager.ASR_MODEL_QWEN3_ASR -> settings.getQwen3AsrHotwords()
                    else -> ""
                },
            )
        }

        private fun isConfigured(context: Context, config: ModelConfig): Boolean {
            val settings = SettingsManager.getInstance(context)
            val model = when (config.modelType) {
                SettingsManager.ASR_MODEL_SENSEVOICE -> {
                    val provider = config.senseVoiceProvider ?: settings.getSenseVoiceProvider()
                    if (provider == SettingsManager.SENSEVOICE_PROVIDER_NPU) AsrModelChoice.SENSEVOICE_NPU
                    else AsrModelChoice.SENSEVOICE
                }
                // The full CPU package is also the basis for the NPU backend and its fallback.
                SettingsManager.ASR_MODEL_FUNASR_NANO -> AsrModelChoice.FUNASR
                else -> AsrModelChoice.entries.singleOrNull { it.type == config.modelType } ?: return false
            }
            val paths = AsrModelPaths(config.encoderPath, config.decoderPath, config.joinerPath, config.tokensPath)
            return model.isImported(context, paths, config.senseVoiceNpuDurationSeconds)
        }
    }
}
