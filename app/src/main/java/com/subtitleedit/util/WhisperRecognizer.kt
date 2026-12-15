package com.subtitleedit.util

import android.content.ContentResolver
import android.content.Context
import android.content.res.AssetManager
import android.util.Log
import com.k2fsa.sherpa.onnx.SileroVadModelConfig
import com.k2fsa.sherpa.onnx.Vad
import com.k2fsa.sherpa.onnx.VadModelConfig
import com.subtitleedit.util.asr.ASR_SAMPLE_RATE as SAMPLE_RATE
import com.subtitleedit.util.asr.ASR_TAG as TAG
import com.subtitleedit.util.asr.AsrModelFiles
import com.subtitleedit.util.asr.HotwordsPrepared
import com.subtitleedit.util.asr.Qwen3AsrBackend
import com.subtitleedit.util.asr.RecognitionInput
import com.subtitleedit.util.asr.SegmentTimeRange
import com.subtitleedit.util.asr.createAsrBackend
import java.io.File
import java.util.concurrent.CancellationException

/** 离线语音识别入口，负责音频读取、VAD、分段、进度和结果合并。 */
class WhisperRecognizer(
    encoderPath: String,
    decoderPath: String,
    joinerPath: String = "",
    tokensPath: String,
    private val vadModelPath: String = "",
    private val useVad: Boolean = true,
    language: String = "auto",
    contentResolver: ContentResolver,
    private val context: Context,
    private val modelType: String = SettingsManager.ASR_MODEL_WHISPER,
    tokenTimestampExperiment: Boolean = false,
    qwen3AsrHotwords: String = "",
    senseVoiceProvider: String? = null,
    senseVoiceNpuDurationSeconds: Int? = null,
) {

    companion object {
        private const val FIXED_CUT_VAD_FRAME_SAMPLES = 512
        private const val VAD_CONTEXT_PADDING_MS = 500L
    }

    private val files = AsrModelFiles(context, contentResolver, encoderPath, decoderPath, joinerPath, tokensPath)
    private val backend = createAsrBackend(
        modelType, language, tokenTimestampExperiment, qwen3AsrHotwords, senseVoiceProvider, senseVoiceNpuDurationSeconds
    )
    internal var onHotwordsPrepared: HotwordsPrepared? = null
    private var vad: Vad? = null
    private var secondaryVad: Vad? = null

    /**
     * 字幕片段
     */
    data class SubtitleSegment(
        val startTime: Long,  // 毫秒
        val endTime: Long,    // 毫秒
        val text: String,
        val parts: List<TimedTextPart> = emptyList(),
    )

    /** Keep the original audio and absolute range for forced alignment. */
    data class QwenChunkResult(
        val startTimeMs: Long,
        val endTimeMs: Long,
        val audio: FloatArray,
        val text: String,
        val detectedLanguage: String,
    )

    fun recognizeQwenChunks(
        audioFile: File,
        progressCallback: (progress: Int, status: String) -> Unit = { _, _ -> },
        isCancelled: () -> Boolean = { false },
    ): Result<List<QwenChunkResult>> = runCatching {
        val qwen = backend as? Qwen3AsrBackend
            ?: throw IllegalArgumentException("Qwen 专用识别接口只能用于 Qwen3-ASR")
        withRecognizer {
            val chunks = mutableListOf<QwenChunkResult>()
            Pcm16WavReader(audioFile).use { reader ->
                require(reader.sampleRate == SAMPLE_RATE) { "Qwen 音频必须是 16kHz" }
                val total = reader.totalSamples
                val ranges = planFixedSegments(reader, isCancelled) { progressCallback(0, it) }
                ranges.forEachIndexed { index, range ->
                    if (isCancelled()) throw CancellationException("用户取消")
                    val audio = reader.readRange(range.startSample, (range.endSample - range.startSample).toInt())
                    val start = range.startSample * 1000L / SAMPLE_RATE
                    val end = range.endSample * 1000L / SAMPLE_RATE
                    progressCallback((range.startSample * 100L / total).toInt(),
                        "正在识别第 ${index + 1}/${ranges.size} 段")
                    val chunk = qwen.decodeChunk(audio, start, end, isCancelled)
                    if (chunk.text.isNotEmpty()) chunks += chunk
                }
            }
            chunks
        }
    }

    private fun planFixedSegments(
        reader: Pcm16WavReader,
        isCancelled: () -> Boolean,
        onStatus: (String) -> Unit,
    ): List<FixedVadSegmenter.Range> {
        val seconds = backend.fixedSeconds ?: settingsManager().getSpeechFixedSegmentSeconds(modelType)
        val limit = backend.maxSamples
        val useVadCuts = !useVad && settingsManager().isSpeechFixedVadSegmentationEnabled(modelType)
        val probabilities = if (useVadCuts) {
            onStatus("正在用 VAD 查找相对静音切点...")
            detectFixedSegmentationVadProbabilities(reader, isCancelled)
        } else null
        Log.d(TAG, "固定分段：基准=${seconds}s，VAD 相对静音切点=$useVadCuts，单段上限采样点=$limit")
        return FixedVadSegmenter.plan(
            totalSamples = reader.totalSamples,
            requestedSamples = seconds.toLong() * SAMPLE_RATE,
            maxSamples = limit,
            probabilities = probabilities,
            frameSamples = FIXED_CUT_VAD_FRAME_SAMPLES,
            checkCancelled = { if (isCancelled()) throw CancellationException("用户取消") },
        )
    }

    /**
     * VAD 检测到的语音段
     */
    data class VadSegment(
        val startSample: Int,  // 起始采样点（相对于原始音频）
        val sampleCount: Int,  // 语音段采样点数量
        val startTime: Long,   // 起始时间（毫秒）
        val endTime: Long      // 结束时间（毫秒）
    )

    private data class RecognitionWindow(
        val startSample: Long,
        val sampleCount: Int
    )

    private data class SampleRange(
        val startSample: Long,
        val endSample: Long
    )

    private enum class VadSegmentSource {
        PRIMARY,
        SECONDARY
    }

    private data class SourcedVadSegment(
        val segment: VadSegment,
        val tailSource: VadSegmentSource
    )

    data class RangeContext(
        val previousEndTimeMs: Long?,
        val nextStartTimeMs: Long?
    )

    // 多个入口共用同一生命周期，初始化中途失败也要释放已打开的模型和文件。
    private inline fun <T> withRecognizer(block: () -> T): T {
        try {
            backend.open(files, onHotwordsPrepared) {
                if (useVad) initializeVadInstances()
            }
            return block()
        } finally {
            release()
        }
    }

    private fun initializeVadInstances() {
        val settings = settingsManager()
        val modelPath: String
        val assetManager: AssetManager?
        val modelSource: String

        if (vadModelPath.isNotEmpty()) {
            val resolvedModel = files.resolveModelPath(vadModelPath, "vad.onnx")
            if (resolvedModel == null) {
                Log.w(TAG, "VAD 外部模型文件读取失败")
                vad = null
                secondaryVad = null
                return
            }
            modelPath = resolvedModel
            assetManager = null
            modelSource = "外部模型"
            Log.d(TAG, "  vad: $resolvedModel")
        } else {
            modelPath = "silero_vad.onnx"
            assetManager = context.assets
            modelSource = "内置模型"
            Log.d(TAG, "使用内置 VAD 模型")
        }

        try {
            vad = Vad(
                assetManager = assetManager,
                config = createVadConfig(
                    modelPath = modelPath,
                    threshold = settings.getVadThreshold(),
                    minSilenceDuration = settings.getVadMinSilenceDuration(),
                    minSpeechDuration = settings.getVadMinSpeechDuration(),
                    maxSpeechDuration = settings.getVadMaxSpeechDuration()
                )
            )
            Log.d(TAG, "VAD 初始化成功（$modelSource）")
        } catch (e: Exception) {
            vad = null
            Log.w(TAG, "VAD 初始化失败（$modelSource）: ${e.message}")
            return
        }

        if (settings.getSpeechSecondaryVadMode() == SettingsManager.SECONDARY_VAD_MODE_NONE) {
            secondaryVad = null
            return
        }

        try {
            secondaryVad = Vad(
                assetManager = assetManager,
                config = createVadConfig(
                    modelPath = modelPath,
                    threshold = settings.getSpeechSecondaryVadThreshold(),
                    minSilenceDuration = settings.getSpeechSecondaryVadMinSilenceDuration(),
                    minSpeechDuration = settings.getSpeechSecondaryVadMinSpeechDuration(),
                    maxSpeechDuration = settings.getSpeechSecondaryVadMaxSpeechDuration()
                )
            )
            Log.d(TAG, "二次 VAD 初始化成功（$modelSource）")
        } catch (e: Exception) {
            secondaryVad = null
            Log.w(TAG, "二次 VAD 初始化失败，将仅使用第一次 VAD: ${e.message}")
        }
    }

    private fun createVadConfig(
        modelPath: String,
        threshold: Float,
        minSilenceDuration: Float,
        minSpeechDuration: Float,
        maxSpeechDuration: Float
    ): VadModelConfig {
        return VadModelConfig(
            sileroVadModelConfig = SileroVadModelConfig(
                model = modelPath,
                threshold = threshold,
                minSilenceDuration = minSilenceDuration,
                minSpeechDuration = minSpeechDuration,
                windowSize = 512,
                maxSpeechDuration = maxSpeechDuration
            ),
            sampleRate = SAMPLE_RATE,
            numThreads = 2,
            provider = "cpu",
            debug = true
        )
    }

    private fun detectFixedSegmentationVadProbabilities(
        reader: Pcm16WavReader,
        isCancelled: () -> Boolean,
    ): FloatArray {
        val settings = settingsManager()
        val externalPath = if (settings.isVadUseBuiltInModel()) null else settings.getVadModelPath()
        val resolvedModel = externalPath?.let { path ->
            require(path.isNotBlank()) { "请先选择 VAD 模型，或启用内置 VAD 模型" }
            files.resolveModelPath(path, "vad.onnx") ?: error("无法读取当前 VAD 模型")
        }
        val fixedVad = Vad(
            assetManager = if (resolvedModel == null) context.assets else null,
            config = createVadConfig(
                modelPath = resolvedModel ?: "silero_vad.onnx",
                threshold = settings.getVadThreshold(),
                minSilenceDuration = settings.getVadMinSilenceDuration(),
                minSpeechDuration = settings.getVadMinSpeechDuration(),
                maxSpeechDuration = 60f,
            ),
        )
        return try {
            val frameCount = reader.totalSamples / FIXED_CUT_VAD_FRAME_SAMPLES
            require(frameCount <= Int.MAX_VALUE) { "音频过长，无法计算 VAD 切点" }
            val probabilities = FloatArray(frameCount.toInt())
            var frameIndex = 0
            reader.forEachChunk(chunkSamples = FIXED_CUT_VAD_FRAME_SAMPLES * 16) { chunk, _ ->
                if (isCancelled()) throw CancellationException("用户取消")
                for (offset in 0..chunk.size - FIXED_CUT_VAD_FRAME_SAMPLES
                    step FIXED_CUT_VAD_FRAME_SAMPLES) {
                    val probability = fixedVad.compute(
                        chunk.copyOfRange(offset, offset + FIXED_CUT_VAD_FRAME_SAMPLES)
                    )
                    require(probability.isFinite() && probability in 0f..1f) {
                        "VAD 返回无效语音概率"
                    }
                    probabilities[frameIndex++] = probability
                }
            }
            check(frameIndex == probabilities.size) { "VAD 语音概率计算不完整" }
            probabilities
        } finally {
            fixedVad.release()
        }
    }

    /**
     * 识别音频文件
     */
    fun recognize(
        audioFile: File,
        progressCallback: (progress: Int, status: String, segmentResult: SubtitleSegment?) -> Unit,
        isCancelled: () -> Boolean = { false }
    ): Result<List<SubtitleSegment>> = try {
        withRecognizer {
            if (isCancelled()) {
                return@withRecognizer Result.failure(Exception("用户取消"))
            }

            progressCallback(0, "正在加载音频...", null)

            val allSegments = mutableListOf<SubtitleSegment>()

            Pcm16WavReader(audioFile).use { reader ->
                if (backend.require16kHz) require(reader.sampleRate == SAMPLE_RATE) { "音频必须是 16kHz" }
                val totalSamples = reader.totalSamples
                val totalDurationMs = (totalSamples * 1000L) / SAMPLE_RATE

                Log.d(
                    TAG,
                    "音频总时长: ${totalDurationMs}ms, 总采样点: $totalSamples, sampleRate=${reader.sampleRate}, channels=${reader.channels}"
                )

                // 如果启用了 VAD，先进行语音段检测
                val vadSegments = if (vad != null) {
                    Log.d(TAG, "使用 VAD 进行语音段检测...")
                    progressCallback(5, "正在检测语音段...", null)

                    val primarySegments = detectSpeechSegments(reader)
                    Log.d(TAG, "VAD 检测到 ${primarySegments.size} 个语音段")

                    val segments = if (
                        secondaryVad != null &&
                        settingsManager().getSpeechSecondaryVadMode() !=
                        SettingsManager.SECONDARY_VAD_MODE_NONE
                    ) {
                        progressCallback(5, "正在进行二次 VAD 检测...", null)
                        applySecondaryVad(reader, primarySegments)
                    } else {
                        applyRecognitionFlowVadMerge(
                            primarySegments.map {
                                SourcedVadSegment(it, VadSegmentSource.PRIMARY)
                            }
                        ).map { it.segment }
                    }

                    if (segments.isEmpty()) {
                        Log.w(TAG, "VAD 未检测到任何语音段，将使用固定分段方式")
                        null
                    } else {
                        segments
                    }
                } else {
                    null
                }

                if (vadSegments != null) {
                    val dynamicPaddingEnabled = shouldUseDynamicPadding()
                    Log.d(TAG, "VAD 动态 padding：${if (dynamicPaddingEnabled) "启用" else "关闭"}")
                    fun report(index: Int, segment: SubtitleSegment?) {
                        progressCallback(
                            5 + index * 95 / vadSegments.size,
                            "正在识别第 ${index + 1}/${vadSegments.size} 个语音段...",
                            segment,
                        )
                    }
                    backend.processInputs(
                        retry = retryWithPadding(reader, isCancelled),
                        count = vadSegments.size,
                        isCancelled = isCancelled,
                        onStart = { report(it, null) },
                        readInput = { index ->
                            val window = createRecognitionWindow(
                                segments = vadSegments,
                                index = index,
                                totalSamples = totalSamples,
                                dynamicPaddingEnabled = dynamicPaddingEnabled,
                            )
                            val startMs = window.startSample * 1000L / SAMPLE_RATE
                            val endMs = (window.startSample + window.sampleCount) * 1000L / SAMPLE_RATE
                            val vadSegment = vadSegments[index]
                            Log.d(
                                TAG,
                                "识别语音段 ${index + 1}/${vadSegments.size}: " +
                                    "原始 ${vadSegment.startTime}ms - ${vadSegment.endTime}ms, " +
                                    "识别窗口 ${startMs}ms - ${endMs}ms"
                            )
                            RecognitionInput(
                                audioData = reader.readRange(window.startSample, window.sampleCount),
                                startTimeMs = startMs,
                                resultRange = SegmentTimeRange(startMs, endMs).takeIf { backend.useSegmentBounds },
                            )
                        },
                        onResult = { index, recognizedSegments ->
                            // 扩展窗口用于识别，输出仍裁回原始 VAD 段。
                            val segments = constrainToVadRange(recognizedSegments, vadSegments[index])
                            allSegments.addAll(segments)
                            segments.forEach { report(index, it) }
                        },
                    )
                } else {
                    val segmentRanges = planFixedSegments(reader, isCancelled) { progressCallback(0, it, null) }
                    val segmentCount = segmentRanges.size

                    Log.d(TAG, "将分为 $segmentCount 段处理")

                    fun report(index: Int, segment: SubtitleSegment?) {
                        progressCallback(
                            index * 100 / segmentCount,
                            "正在识别第 ${index + 1}/$segmentCount 段...",
                            segment,
                        )
                    }
                    backend.processInputs(
                        retry = retryWithPadding(reader, isCancelled),
                        count = segmentCount,
                        isCancelled = isCancelled,
                        onStart = { report(it, null) },
                        readInput = { index ->
                            val range = segmentRanges[index]
                            val startMs = range.startSample * 1000L / SAMPLE_RATE
                            val endMs = range.endSample * 1000L / SAMPLE_RATE
                            Log.d(TAG, "识别第 ${index + 1}/$segmentCount 段 (${startMs}ms - ${endMs}ms)")
                            RecognitionInput(
                                audioData = reader.readRange(
                                    range.startSample,
                                    (range.endSample - range.startSample).toInt(),
                                ),
                                startTimeMs = startMs,
                                resultRange = SegmentTimeRange(startMs, endMs).takeIf { backend.useSegmentBounds },
                            )
                        },
                        onResult = { index, segments ->
                            allSegments.addAll(segments)
                            segments.forEach { report(index, it) }
                        },
                    )
                }
            }

            val sortedSegments = allSegments.sortedBy { it.startTime }
            val finalSegments = if (backend.tokenTimestamps) {
                val tokenSegments = sortedSegments.map {
                    TokenTimestampSegmenter.Segment(
                        startTimeMs = it.startTime,
                        endTimeMs = it.endTime,
                        text = it.text,
                        parts = it.parts,
                    )
                }
                val settings = settingsManager()
                val smart = settings.isSpeechTokenTimestampSmartMergeEnabled(modelType)
                val mergedSegments = if (settings.isSpeechTokenTimestampMergeEnabled(modelType)) {
                    TokenTimestampSegmenter.mergeSegments(
                        segments = tokenSegments,
                        maxGapMs = settings.getSpeechTokenTimestampMergeGapMs(modelType),
                        smart = smart,
                        maxCharacters = settings.getSpeechTokenTimestampMergeMaxCharacters(modelType)
                            .takeIf { smart && settings.isSpeechTokenTimestampLongSegmentFilterEnabled(modelType) },
                        splitOnPunctuation = smart && settings.isSpeechTokenTimestampPunctuationSplitEnabled(modelType),
                        punctuationMarks = AsrPunctuationOptions.codePoints(
                            settings.getSpeechTokenTimestampSplitPunctuation(modelType)
                        ),
                    ).also {
                        Log.d(
                            TAG,
                            "实验打轴合并语音段：${tokenSegments.size} -> ${it.size}，" +
                                settings.speechTokenTimestampMergeSummary(modelType)
                        )
                    }
                } else {
                    tokenSegments
                }
                mergedSegments.map {
                    SubtitleSegment(
                        startTime = it.startTimeMs,
                        endTime = it.endTimeMs,
                        text = it.text.trim()
                    )
                }
            } else {
                sortedSegments
            }

            progressCallback(100, "识别完成", null)

            Log.d(TAG, "识别完成，共生成 ${finalSegments.size} 个字幕片段")
            Result.success(finalSegments)
        }
    } catch (e: Exception) {
        Log.e(TAG, "识别失败", e)
        Result.failure(e)
    }

    private fun retryWithPadding(
        reader: Pcm16WavReader,
        isCancelled: () -> Boolean,
    ): (LongRange) -> String = { range ->
        recognizeRanges(
            reader = reader,
            ranges = listOf(range),
            rangeContexts = null,
            progressCallback = { _, _ -> },
            isCancelled = isCancelled,
            useDynamicPadding = true,
            isRetry = true,
        ).single()
    }

    /**
     * 按既有字幕时间范围识别音频。每个范围对应一条返回文本，适用于编辑时补录字幕。
     */
    fun recognizeRanges(
        audioFile: File,
        ranges: List<LongRange>,
        rangeContexts: List<RangeContext>? = null,
        progressCallback: (current: Int, total: Int) -> Unit,
        isCancelled: () -> Boolean = { false },
        useDynamicPadding: Boolean? = null,
    ): Result<List<String>> = try {
        withRecognizer {
            val texts = Pcm16WavReader(audioFile).use { reader ->
                recognizeRanges(reader, ranges, rangeContexts, progressCallback, isCancelled, useDynamicPadding)
            }
            Result.success(texts)
        }
    } catch (e: Exception) {
        Log.e(TAG, "按时间范围识别失败", e)
        Result.failure(e)
    }

    // Both the editor and a local retry use the current recognizer and the same PCM range path.
    private fun recognizeRanges(
        reader: Pcm16WavReader,
        ranges: List<LongRange>,
        rangeContexts: List<RangeContext>?,
        progressCallback: (Int, Int) -> Unit,
        isCancelled: () -> Boolean,
        useDynamicPadding: Boolean?,
        isRetry: Boolean = false,
    ): List<String> {
        val texts = mutableListOf<String>()
        if (backend.require16kHz) require(reader.sampleRate == SAMPLE_RATE) { "音频必须是 16kHz" }
        val dynamicPaddingEnabled = useDynamicPadding ?: shouldUseDynamicPadding()
        val sampleRanges = ranges.map { range ->
            val startMs = range.first.coerceAtLeast(0L)
            val endMs = range.last.coerceAtLeast(startMs)
            val startSample = (startMs * SAMPLE_RATE / 1000L)
                .coerceAtMost(reader.totalSamples)
            val endSample = (endMs * SAMPLE_RATE / 1000L)
                .coerceIn(startSample, reader.totalSamples)
            startSample to endSample
        }

        backend.processInputs(
            retry = if (isRetry) null else retryWithPadding(reader, isCancelled),
            count = ranges.size,
            isCancelled = isCancelled,
            onStart = { index -> progressCallback(index + 1, ranges.size) },
            readInput = { index ->
                val range = ranges[index]
                val startMs = range.first.coerceAtLeast(0L)
                val endMs = range.last.coerceAtLeast(startMs)
                val (startSample, endSample) = sampleRanges[index]
                val rangeContext = rangeContexts?.getOrNull(index)
                val previousEnd = if (rangeContexts != null) {
                    rangeContext?.previousEndTimeMs
                        ?.let { timeMsToSample(it, reader.totalSamples) }
                        ?.coerceIn(0L, startSample)
                        ?: 0L
                } else if (index > 0) {
                    sampleRanges[index - 1].second.coerceIn(0L, startSample)
                } else {
                    0L
                }
                val nextStart = if (rangeContexts != null) {
                    rangeContext?.nextStartTimeMs
                        ?.let { timeMsToSample(it, reader.totalSamples) }
                        ?.coerceIn(endSample, reader.totalSamples)
                        ?: reader.totalSamples
                } else if (index < sampleRanges.lastIndex) {
                    sampleRanges[index + 1].first.coerceIn(endSample, reader.totalSamples)
                } else {
                    reader.totalSamples
                }
                val recognitionWindow = createRecognitionWindow(
                    currentStart = startSample,
                    currentEnd = endSample,
                    previousEnd = previousEnd,
                    nextStart = nextStart,
                    dynamicPaddingEnabled = dynamicPaddingEnabled
                )
                Log.d(
                    TAG,
                    "范围识别 ${index + 1}/${ranges.size}: " +
                        "目标=${startMs}..${endMs}ms, " +
                        "窗口=${recognitionWindow.startSample * 1000L / SAMPLE_RATE}.." +
                        "${(recognitionWindow.startSample + recognitionWindow.sampleCount) * 1000L / SAMPLE_RATE}ms"
                )
                val recognitionStartMs = recognitionWindow.startSample * 1000L / SAMPLE_RATE
                val recognitionEndMs =
                    (recognitionWindow.startSample + recognitionWindow.sampleCount) *
                        1000L / SAMPLE_RATE
                if (recognitionWindow.sampleCount > 0) {
                    RecognitionInput(
                        // 快速转录也直接识别 padding 后的连续时间范围。
                        audioData = reader.readRange(
                            recognitionWindow.startSample,
                            recognitionWindow.sampleCount,
                        ),
                        startTimeMs = recognitionStartMs,
                        resultRange = SegmentTimeRange(recognitionStartMs, recognitionEndMs)
                            .takeIf { backend.useSegmentBounds },
                    )
                } else {
                    null
                }
            },
            onResult = { index, segments ->
                val range = ranges[index]
                val startMs = range.first.coerceAtLeast(0L)
                val endMs = range.last.coerceAtLeast(startMs)
                texts += constrainToTimeRange(segments, startMs, endMs)
                    .joinToString(separator = "") { it.text }
                    .trim()
            },
        )
        return texts
    }

    private fun release() {
        fun releaseSafely(action: () -> Unit) {
            try {
                action()
            } catch (e: Exception) {
                Log.e(TAG, "释放资源失败", e)
            }
        }
        releaseSafely { backend.close() }
        releaseSafely { vad?.release() }
        vad = null
        releaseSafely { secondaryVad?.release() }
        secondaryVad = null
        files.close()
    }

    private fun shouldUseDynamicPadding(): Boolean =
        settingsManager().isSpeechVadDynamicPaddingEnabled(modelType)

    /**
     * 为 VAD 原始段构建识别窗口。相邻段共享的静音间隔最多各使用一半，
     * 因此 padding 不会覆盖相邻语音，避免重复识别同一段内容。
     */
    private fun createRecognitionWindow(
        segments: List<VadSegment>,
        index: Int,
        totalSamples: Long,
        dynamicPaddingEnabled: Boolean
    ): RecognitionWindow {
        val current = segments[index]
        val currentStart = current.startSample.toLong().coerceIn(0L, totalSamples)
        val currentEnd = (current.startSample.toLong() + current.sampleCount)
            .coerceIn(currentStart, totalSamples)

        val previousEnd = if (index > 0) {
            val previous = segments[index - 1]
            (previous.startSample.toLong() + previous.sampleCount)
                .coerceIn(0L, currentStart)
        } else {
            0L
        }
        val nextStart = if (index < segments.lastIndex) {
            segments[index + 1].startSample.toLong().coerceIn(currentEnd, totalSamples)
        } else {
            totalSamples
        }

        return createRecognitionWindow(
            currentStart = currentStart,
            currentEnd = currentEnd,
            previousEnd = previousEnd,
            nextStart = nextStart,
            dynamicPaddingEnabled = dynamicPaddingEnabled
        )
    }

    private fun createRecognitionWindow(
        currentStart: Long,
        currentEnd: Long,
        previousEnd: Long,
        nextStart: Long,
        dynamicPaddingEnabled: Boolean
    ): RecognitionWindow {
        val safeStart = currentStart.coerceAtLeast(0L)
        val safeEnd = currentEnd.coerceAtLeast(safeStart)
        if (!dynamicPaddingEnabled) {
            return RecognitionWindow(
                startSample = safeStart,
                sampleCount = safeSampleCount(safeEnd - safeStart)
            )
        }

        val targetPaddingSamples = (VAD_CONTEXT_PADDING_MS * SAMPLE_RATE) / 1000L
        val boundedPreviousEnd = previousEnd.coerceIn(0L, safeStart)
        val boundedNextStart = nextStart.coerceAtLeast(safeEnd)
        val leftPadding = minOf(targetPaddingSamples, (safeStart - boundedPreviousEnd) / 2)
        val rightPadding = minOf(targetPaddingSamples, (boundedNextStart - safeEnd) / 2)
        val startSample = safeStart - leftPadding
        val endSample = safeEnd + rightPadding

        return RecognitionWindow(
            startSample = startSample,
            sampleCount = safeSampleCount(endSample - startSample)
        )
    }

    private fun timeMsToSample(timeMs: Long, totalSamples: Long): Long {
        val safeTimeMs = timeMs.coerceAtLeast(0L)
        val samples = safeTimeMs / 1000L * SAMPLE_RATE +
            safeTimeMs % 1000L * SAMPLE_RATE / 1000L
        return samples.coerceAtMost(totalSamples)
    }

    private fun safeSampleCount(sampleCount: Long): Int =
        sampleCount.coerceIn(0L, Int.MAX_VALUE.toLong()).toInt()

    /**
     * Padding 只服务于识别上下文，字幕时间轴仍以原始 VAD 段为准。
     */
    private fun constrainToVadRange(
        recognizedSegments: List<SubtitleSegment>,
        vadSegment: VadSegment
    ): List<SubtitleSegment> = constrainToTimeRange(
        recognizedSegments = recognizedSegments,
        rangeStartTime = vadSegment.startTime,
        rangeEndTime = vadSegment.endTime
    )

    private fun constrainToTimeRange(
        recognizedSegments: List<SubtitleSegment>,
        rangeStartTime: Long,
        rangeEndTime: Long
    ): List<SubtitleSegment> {
        val constrained = recognizedSegments.mapNotNull { segment ->
            val startTime = segment.startTime.coerceIn(rangeStartTime, rangeEndTime)
            val endTime = segment.endTime.coerceIn(rangeStartTime, rangeEndTime)
            if (endTime > startTime) {
                segment.copy(startTime = startTime, endTime = endTime)
            } else {
                null
            }
        }

        if (constrained.isEmpty()) return emptyList()

        return constrained.mapIndexed { index, segment ->
            segment.copy(
                startTime = if (index == 0) rangeStartTime else segment.startTime,
                endTime = if (index == constrained.lastIndex) rangeEndTime else segment.endTime
            )
        }
    }

    private fun applySecondaryVad(
        reader: Pcm16WavReader,
        primarySegments: List<VadSegment>
    ): List<VadSegment> {
        val settings = settingsManager()
        val processedSegments = when (settings.getSpeechSecondaryVadMode()) {
            SettingsManager.SECONDARY_VAD_MODE_UNCOVERED -> {
                val uncoveredRanges = findUncoveredRanges(reader.totalSamples, primarySegments)
                Log.d(TAG, "二次 VAD 方案一：处理 ${uncoveredRanges.size} 个未划分区间")
                val secondarySegments = uncoveredRanges.flatMap { range ->
                    detectSecondarySpeechSegments(reader, range)
                }
                Log.d(TAG, "二次 VAD 方案一：新增 ${secondarySegments.size} 个语音段")
                (
                    primarySegments.map { SourcedVadSegment(it, VadSegmentSource.PRIMARY) } +
                        secondarySegments.map { SourcedVadSegment(it, VadSegmentSource.SECONDARY) }
                    ).sortedBy { it.segment.startSample }
            }

            SettingsManager.SECONDARY_VAD_MODE_WITHIN_SEGMENTS -> {
                Log.d(TAG, "二次 VAD 方案二：处理 ${primarySegments.size} 个第一次 VAD 语音段")
                val refinedSegments = primarySegments.sortedBy { it.startSample }.flatMap { segment ->
                    val range = SampleRange(
                        startSample = segment.startSample.toLong(),
                        endSample = segment.startSample.toLong() + segment.sampleCount.toLong()
                    )
                    val secondarySegments = detectSecondarySpeechSegments(reader, range)
                    if (secondarySegments.isEmpty()) {
                        listOf(SourcedVadSegment(segment, VadSegmentSource.PRIMARY))
                    } else {
                        secondarySegments.map { SourcedVadSegment(it, VadSegmentSource.SECONDARY) }
                    }
                }
                Log.d(TAG, "二次 VAD 方案二：生成 ${refinedSegments.size} 个语音段")
                refinedSegments.sortedBy { it.segment.startSample }
            }

            else -> primarySegments.map { SourcedVadSegment(it, VadSegmentSource.PRIMARY) }
        }
        val recognitionMergedSegments = applyRecognitionFlowVadMerge(processedSegments)
        if (!settings.isSpeechSecondaryVadMergeEnabled()) {
            return recognitionMergedSegments.map { it.segment }
        }

        val mergedSegments = mergeCrossSourceVadSegments(
            recognitionMergedSegments,
            settings.getSpeechSecondaryVadMergeGapMs()
        )
        Log.d(
            TAG,
            "二次 VAD 异源合并语音段：${recognitionMergedSegments.size} -> ${mergedSegments.size}，" +
                "最大间隔 ${settings.getSpeechSecondaryVadMergeGapMs()}ms"
        )
        return mergedSegments.map { it.segment }
    }

    private fun applyRecognitionFlowVadMerge(
        segments: List<SourcedVadSegment>
    ): List<SourcedVadSegment> {
        val settings = settingsManager()
        if (!settings.isSpeechVadMergeEnabled()) return segments

        val mergedSegments = mergeSameSourceVadSegments(
            segments,
            settings.getSpeechVadMergeGapMs()
        )
        Log.d(
            TAG,
            "识别流程同源合并语音段：${segments.size} -> ${mergedSegments.size}，" +
                "最大间隔 ${settings.getSpeechVadMergeGapMs()}ms"
        )
        return mergedSegments
    }

    private fun mergeSameSourceVadSegments(
        segments: List<SourcedVadSegment>,
        maxGapMs: Int
    ): List<SourcedVadSegment> = mergeVadSegments(
        segments = segments,
        maxGapMs = maxGapMs,
        canMergeSources = { current, next -> current == next }
    )

    private fun mergeCrossSourceVadSegments(
        segments: List<SourcedVadSegment>,
        maxGapMs: Int
    ): List<SourcedVadSegment> = mergeVadSegments(
        segments = segments,
        maxGapMs = maxGapMs,
        canMergeSources = { current, next -> current != next }
    )

    private fun mergeVadSegments(
        segments: List<SourcedVadSegment>,
        maxGapMs: Int,
        canMergeSources: (VadSegmentSource, VadSegmentSource) -> Boolean
    ): List<SourcedVadSegment> {
        if (segments.size < 2) return segments.sortedBy { it.segment.startSample }

        val maxGapSamples = (maxGapMs.toLong() * SAMPLE_RATE) / 1000L
        val sorted = segments.sortedBy { it.segment.startSample }
        val merged = mutableListOf<SourcedVadSegment>()
        var current = sorted.first()

        for (next in sorted.drop(1)) {
            val currentEnd = current.segment.startSample.toLong() + current.segment.sampleCount.toLong()
            val nextStart = next.segment.startSample.toLong()
            if (
                canMergeSources(current.tailSource, next.tailSource) &&
                nextStart - currentEnd <= maxGapSamples
            ) {
                val mergedStart = current.segment.startSample.toLong()
                val mergedEnd = maxOf(
                    currentEnd,
                    next.segment.startSample.toLong() + next.segment.sampleCount.toLong()
                )
                current = SourcedVadSegment(
                    segment = VadSegment(
                        startSample = mergedStart.toInt(),
                        sampleCount = (mergedEnd - mergedStart).toInt(),
                        startTime = (mergedStart * 1000L) / SAMPLE_RATE,
                        endTime = (mergedEnd * 1000L) / SAMPLE_RATE
                    ),
                    tailSource = next.tailSource
                )
            } else {
                merged.add(current)
                current = next
            }
        }
        merged.add(current)
        return merged
    }

    private fun findUncoveredRanges(
        totalSamples: Long,
        segments: List<VadSegment>
    ): List<SampleRange> {
        val ranges = mutableListOf<SampleRange>()
        var coveredUntil = 0L

        for (segment in segments.sortedBy { it.startSample }) {
            val segmentStart = segment.startSample.toLong().coerceIn(0L, totalSamples)
            val segmentEnd = (segment.startSample.toLong() + segment.sampleCount.toLong())
                .coerceIn(segmentStart, totalSamples)
            if (segmentStart > coveredUntil) {
                ranges.add(SampleRange(coveredUntil, segmentStart))
            }
            coveredUntil = maxOf(coveredUntil, segmentEnd)
        }

        if (coveredUntil < totalSamples) {
            ranges.add(SampleRange(coveredUntil, totalSamples))
        }
        return ranges
    }

    private fun detectSecondarySpeechSegments(
        reader: Pcm16WavReader,
        range: SampleRange
    ): List<VadSegment> {
        val vadInstance = secondaryVad ?: return emptyList()
        val rangeStart = range.startSample.coerceIn(0L, reader.totalSamples)
        val rangeEnd = range.endSample.coerceIn(rangeStart, reader.totalSamples)
        if (rangeEnd <= rangeStart) return emptyList()

        val segments = mutableListOf<VadSegment>()
        return try {
            vadInstance.reset()
            var cursor = rangeStart
            while (cursor < rangeEnd) {
                val chunkSize = minOf(512L, rangeEnd - cursor).toInt()
                vadInstance.acceptWaveform(reader.readRange(cursor, chunkSize))
                cursor += chunkSize
                drainSecondaryVadSegments(vadInstance, rangeStart, rangeEnd, segments)
            }

            vadInstance.flush()
            drainSecondaryVadSegments(vadInstance, rangeStart, rangeEnd, segments)
            segments
        } catch (e: Exception) {
            Log.e(
                TAG,
                "二次 VAD 检测失败: $rangeStart - $rangeEnd 采样点",
                e
            )
            emptyList()
        } finally {
            runCatching { vadInstance.reset() }
        }
    }

    private fun drainSecondaryVadSegments(
        vadInstance: Vad,
        rangeStart: Long,
        rangeEnd: Long,
        output: MutableList<VadSegment>
    ) {
        while (!vadInstance.empty()) {
            val speechSegment = vadInstance.front()
            vadInstance.pop()

            val startSample = (rangeStart + speechSegment.start.toLong())
                .coerceIn(rangeStart, rangeEnd)
            val endSample = (rangeStart + speechSegment.start.toLong() + speechSegment.samples.size)
                .coerceIn(startSample, rangeEnd)
            if (endSample <= startSample || startSample > Int.MAX_VALUE) continue

            val sampleCount = (endSample - startSample).toInt()
            output.add(
                VadSegment(
                    startSample = startSample.toInt(),
                    sampleCount = sampleCount,
                    startTime = (startSample * 1000L) / SAMPLE_RATE,
                    endTime = (endSample * 1000L) / SAMPLE_RATE
                )
            )
        }
    }

    /**
     * 使用 VAD 检测语音段（流式处理）
     */
    private fun detectSpeechSegments(
        reader: Pcm16WavReader,
        vadOverride: Vad? = null,
        isCancelled: () -> Boolean = { false },
        failOnError: Boolean = false,
    ): List<VadSegment> {
        val segments = mutableListOf<VadSegment>()
        val vadInstance = vadOverride ?: vad ?: return segments

        try {
            var totalProcessed = 0

            Log.d(TAG, "开始流式输入音频到 VAD，总长度: ${reader.totalSamples} 采样点")

            reader.forEachChunk(chunkSamples = 512) { chunk, _ ->
                if (isCancelled()) throw CancellationException("用户取消")
                // 输入音频块
                vadInstance.acceptWaveform(chunk)
                totalProcessed += chunk.size

                // 立即检查是否有语音段产生
                while (!vadInstance.empty()) {
                    val speechSegment = vadInstance.front()
                    vadInstance.pop()

                    // 计算时间（毫秒）
                    val startSample = speechSegment.start
                    val endSample = startSample + speechSegment.samples.size
                    val startTime = (startSample * 1000L) / SAMPLE_RATE
                    val endTime = (endSample * 1000L) / SAMPLE_RATE

                    segments.add(VadSegment(
                        startSample = startSample.toInt(),
                        sampleCount = speechSegment.samples.size,
                        startTime = startTime,
                        endTime = endTime
                    ))

                    Log.d(TAG, "VAD 检测到语音段: ${startTime}ms - ${endTime}ms (${speechSegment.samples.size} 采样点)")
                }
            }

            // 刷新 VAD 缓冲区，获取剩余的语音段
            if (isCancelled()) throw CancellationException("用户取消")
            vadInstance.flush()
            Log.d(TAG, "VAD flush 完成，已处理 $totalProcessed 采样点")

            // 提取 flush 后产生的语音段
            while (!vadInstance.empty()) {
                val speechSegment = vadInstance.front()
                vadInstance.pop()

                val startSample = speechSegment.start
                val endSample = startSample + speechSegment.samples.size
                val startTime = (startSample * 1000L) / SAMPLE_RATE
                val endTime = (endSample * 1000L) / SAMPLE_RATE

                segments.add(VadSegment(
                    startSample = startSample.toInt(),
                    sampleCount = speechSegment.samples.size,
                    startTime = startTime,
                    endTime = endTime
                ))

                Log.d(TAG, "VAD flush 后检测到语音段: ${startTime}ms - ${endTime}ms (${speechSegment.samples.size} 采样点)")
            }

            vadInstance.reset()
            Log.d(TAG, "VAD 检测完成，共 ${segments.size} 个语音段")
        } catch (e: Exception) {
            if (e is CancellationException || failOnError) throw e
            Log.e(TAG, "VAD 检测失败", e)
        }

        return segments
    }

    private fun settingsManager(): SettingsManager {
        return SettingsManager.getInstance(context)
    }
}
