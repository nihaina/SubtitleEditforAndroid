package com.subtitleedit.util

import android.content.ContentResolver
import android.content.Context
import android.content.res.AssetManager
import android.net.Uri
import android.os.Build
import android.os.ParcelFileDescriptor
import android.util.Log
import com.k2fsa.sherpa.onnx.*
import java.io.File
import java.util.concurrent.CancellationException
import java.util.concurrent.CompletableFuture
import java.util.concurrent.CompletionException
import java.util.concurrent.Executors

/**
 * Whisper 语音识别器
 * 使用 sherpa-onnx 进行离线语音识别，支持长音频分段处理
 * 支持 VAD (Voice Activity Detection) 进行精确的语音段检测
 */
class WhisperRecognizer(
    private val encoderPath: String,
    private val decoderPath: String,
    private val joinerPath: String = "",
    private val tokensPath: String,
    private val vadModelPath: String = "",
    private val useVad: Boolean = true,
    private val language: String = "auto",
    private val contentResolver: ContentResolver,
    private val context: Context,
    private val modelType: String = SettingsManager.ASR_MODEL_WHISPER,
    private val tokenTimestampExperiment: Boolean = false,
    private val qwen3AsrHotwords: String = "",
    private val senseVoiceProvider: String? = null,
    private val senseVoiceNpuDurationSeconds: Int? = null,
) {

    companion object {
        private const val TAG = "WhisperRecognizer"
        private const val SAMPLE_RATE = 16000 // Whisper 需要 16kHz
        private const val FIXED_CUT_VAD_FRAME_SAMPLES = 512
        private const val VAD_CONTEXT_PADDING_MS = 500L
    }

    private var recognizer: OfflineRecognizer? = null
    private var funAsrNanoRecognizer: FunAsrNanoRecognizer? = null
    private var funAsrNanoSherpaCtcAligner: FunAsrNanoSherpaCtcAligner? = null
    private var funAsrNanoSherpaMaxSeconds: Int? = null
    private var vad: Vad? = null
    private var secondaryVad: Vad? = null
    private var qwenBudget: Qwen3AsrBudget? = null
    private var qnnExecutableModelCopy: File? = null
    // 原生识别器只接受文件路径。对 SAF URI 保持描述符存活，避免复制大型模型文件。
    private val modelFileDescriptors = mutableListOf<ParcelFileDescriptor>()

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
        require(isQwen3Asr()) { "Qwen 专用识别接口只能用于 Qwen3-ASR" }
        initRecognizer().getOrThrow()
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
                val chunk = decodeQwenChunk(audio, start, end)
                if (chunk.text.isNotEmpty()) chunks += chunk
            }
        }
        chunks
    }

    private fun planFixedSegments(
        reader: Pcm16WavReader,
        isCancelled: () -> Boolean,
        onStatus: (String) -> Unit,
    ): List<FixedVadSegmenter.Range> {
        val seconds = fixedSegmentDurationSeconds()
        val limit = maxRecognitionSamples()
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

    private data class SegmentTimeRange(
        val startTimeMs: Long,
        val endTimeMs: Long
    )

    private data class RecognitionInput(
        val audioData: FloatArray,
        val startTimeMs: Long,
        val resultRange: SegmentTimeRange? = null,
    )

    private data class ParallelSegment(
        val index: Int,
        val input: RecognitionInput?,
        val lastInWindow: Boolean,
    )

    private data class SenseVoiceNpuRuntimeFiles(
        val modelPath: String,
        val contextBinaryPath: String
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

    /**
     * 初始化识别器
     */
    private fun initRecognizer(): Result<Unit> {
        return try {
            if (isFunAsrNano()) {
                val directory = PickedUriAccess.file(Uri.parse(encoderPath))
                    ?: throw IllegalArgumentException("无法读取 Fun-ASR-Nano 模型目录")
                val threads = settingsManager().getSpeechWhisperThreads()
                when {
                    FunAsrNanoModel.isComplete(directory) -> {
                        funAsrNanoRecognizer = FunAsrNanoRecognizer(directory, threads)
                    }
                    FunAsrNanoSherpaModel.isComplete(directory) -> {
                        val tokenizerDirectory = File(directory, "Qwen3-0.6B")
                        funAsrNanoSherpaMaxSeconds = FunAsrNanoSherpaModel.maxSegmentSeconds(qwen3AsrHotwords) {
                            FunAsrNanoQwenTokenizer(tokenizerDirectory).encode(it).size
                        }
                        Log.i(TAG, "Sherpa Fun-ASR-Nano 单次识别上限：$funAsrNanoSherpaMaxSeconds 秒")
                        val sherpaModel = OfflineFunAsrNanoModelConfig(
                            encoderAdaptor = File(directory, "encoder_adaptor.int8.onnx").absolutePath,
                            llm = File(directory, "llm.int8.onnx").absolutePath,
                            embedding = File(directory, "embedding.int8.onnx").absolutePath,
                            tokenizer = tokenizerDirectory.absolutePath,
                            language = language.takeUnless { it == "自动检测" || it == "auto" }.orEmpty(),
                            hotwords = qwen3AsrHotwords,
                        )
                        recognizer = OfflineRecognizer(
                            assetManager = null,
                            config = OfflineRecognizerConfig(
                                featConfig = FeatureConfig(sampleRate = SAMPLE_RATE, featureDim = 80),
                                modelConfig = OfflineModelConfig(
                                    funasrNano = sherpaModel,
                                    tokens = "",
                                    numThreads = threads,
                                    debug = true,
                                    provider = "cpu",
                                ),
                            ),
                        )
                        if (shouldUseTokenTimestampExperiment()) {
                            funAsrNanoSherpaCtcAligner = FunAsrNanoRecovery.attempt(
                                onFailure = { Log.w(TAG, "Fun-ASR-Nano CTC 初始化失败，改用整段时间", it) },
                            ) { FunAsrNanoSherpaCtcAligner(directory, threads) }
                        }
                    }
                    else -> throw IllegalArgumentException("Fun-ASR-Nano 模型目录不完整或格式不受支持")
                }
                if (useVad) initializeVadInstances()
                return Result.success(Unit)
            }
            if (isSenseVoiceNpu() && "arm64-v8a" !in Build.SUPPORTED_ABIS) {
                return Result.failure(Exception("SenseVoice NPU 仅支持 arm64-v8a 骁龙设备"))
            }
            if (isSenseVoiceNpu() && !QnnRuntimeAvailability.isAvailable(context)) {
                return Result.failure(
                    Exception("当前安装包不包含 QNN 运行库，请安装 arm64 QNN 版")
                )
            }
            val useNpuContextBinary = isSenseVoiceNpu() &&
                isSenseVoiceNpuContextBinary(encoderPath)
            val primaryFileName = when {
                useNpuContextBinary -> "model.bin"
                isSenseVoiceNpu() -> "libmodel.so"
                isSenseVoice() -> "sensevoice.onnx"
                isParakeetCtc() -> "model.int8.onnx"
                isQwen3Asr() -> "encoder.int8.onnx"
                else -> "encoder.int8.onnx"
            }
            val resolvedEncoderFile = resolveModelPath(
                encoderPath,
                primaryFileName
            )
            val npuRuntimeFiles = when {
                !isSenseVoiceNpu() || resolvedEncoderFile == null -> null
                useNpuContextBinary -> SenseVoiceNpuRuntimeFiles(
                    modelPath = "",
                    contextBinaryPath = resolvedEncoderFile
                )
                else -> prepareSenseVoiceNpuRuntimeFiles(resolvedEncoderFile, encoderPath)
            }
            val encoderFile = npuRuntimeFiles?.modelPath ?: resolvedEncoderFile
            val decoderFile = if (requiresDecoder()) {
                resolveModelPath(decoderPath, "decoder.int8.onnx")
            } else {
                null
            }
            val joinerFile = if (isNemoTransducer() || isQwen3Asr()) {
                resolveModelPath(
                    joinerPath,
                    if (isQwen3Asr()) "conv_frontend.onnx" else "joiner.int8.onnx"
                )
            } else {
                null
            }
            val tokenizerDirectory = if (isQwen3Asr()) resolveModelDirectory(tokensPath) else null
            val tokensFile = if (isQwen3Asr()) null else resolveModelPath(tokensPath, "tokens.txt")

            if (encoderFile == null) {
                return Result.failure(Exception("无法读取${if (isSingleFileModel()) "模型" else " encoder"}文件"))
            }
            if (requiresDecoder() && decoderFile == null) {
                return Result.failure(Exception("无法读取 decoder 文件"))
            }
            if (isNemoTransducer() && joinerFile == null) {
                return Result.failure(Exception("无法读取 joiner 文件"))
            }
            if (isQwen3Asr() && joinerFile == null) {
                return Result.failure(Exception("无法读取 Qwen3-ASR conv_frontend 文件"))
            }
            if (!isQwen3Asr() && tokensFile == null) {
                return Result.failure(Exception("无法读取 tokens 文件"))
            }
            if (isQwen3Asr() && tokenizerDirectory == null) {
                return Result.failure(Exception("无法读取 Qwen3-ASR tokenizer 文件夹"))
            }
            qwenBudget = if (isQwen3Asr()) {
                val cacheLength = Qwen3AsrModelBudget.readCacheLength(File(requireNotNull(decoderFile)))
                Qwen3AsrBudget.fromCacheLength(cacheLength, hasHotwords = qwen3AsrHotwords.isNotBlank()).also {
                    require(it.maxSamples >= Qwen3AsrBudget.MIN_SAMPLES) { "Qwen 模型音频输入上限过小" }
                    Log.i(TAG, "Qwen 上下文预算：总量=${it.totalTokens}, 热词预留=${it.hotwordTokens}, " +
                        "生成预留=${it.outputTokens}, 音频=${it.audioTokens}, " +
                        "单段上限=${it.maxSamples * 1000L / SAMPLE_RATE}ms")
                }
            } else null

            Log.d(TAG, "模型文件准备完成:")
            if (useNpuContextBinary) {
                Log.d(TAG, "  QNN context binary: ${npuRuntimeFiles?.contextBinaryPath}")
            } else if (npuRuntimeFiles != null && encoderFile != resolvedEncoderFile) {
                Log.d(TAG, "  model source: $resolvedEncoderFile")
                Log.d(TAG, "  model runtime: $encoderFile")
            } else {
                Log.d(TAG, "  ${if (isSingleFileModel()) "model" else "encoder"}: $encoderFile")
            }
            decoderFile?.let { Log.d(TAG, "  decoder: $it") }
            joinerFile?.let { Log.d(TAG, "  joiner: $it") }
            if (isQwen3Asr()) Log.d(TAG, "  tokenizer: $tokenizerDirectory")
            else Log.d(TAG, "  tokens: $tokensFile")

            if (useVad) {
                initializeVadInstances()
            } else {
                vad = null
                secondaryVad = null
                val fixedSegmentSeconds = fixedSegmentDurationSeconds()
                val useFixedVadSegmentation =
                    settingsManager().isSpeechFixedVadSegmentationEnabled(modelType)
                Log.d(
                    TAG,
                    if (useFixedVadSegmentation) {
                        "固定分段将使用 VAD 相对静音切点，基准时长 ${fixedSegmentSeconds}s"
                    } else if (isSenseVoiceNpu()) {
                        "已禁用 VAD 分段，将使用 SenseVoice NPU 模型固定时长 ${fixedSegmentSeconds}s"
                    } else {
                        "已禁用 VAD 分段，将使用固定时长 ${fixedSegmentSeconds}s"
                    }
                )
            }

            val modelConfig = when {
                isSenseVoice() -> {
                    val senseVoiceLanguage = mapSenseVoiceLanguage(language)
                    Log.d(TAG, "SenseVoice language=$senseVoiceLanguage (selected=$language)")
                    val qnn = isSenseVoiceNpu()
                    if (qnn) {
                        val adspLibraryDir =
                            QnnRuntimeAvailability.prepareAdspLibraryDir(context)
                        OfflineRecognizer.prependAdspLibraryPath(adspLibraryDir.absolutePath)
                        QnnRuntimeAvailability.keepHtpRuntimeLoaded()
                    }
                    OfflineModelConfig(
                        senseVoice = OfflineSenseVoiceModelConfig(
                            model = encoderFile,
                            language = senseVoiceLanguage,
                            useInverseTextNormalization = true,
                            qnnConfig = if (qnn) {
                                QnnConfig(
                                    backendLib = "libQnnHtp.so",
                                    systemLib = "libQnnSystem.so",
                                    contextBinary = npuRuntimeFiles!!.contextBinaryPath
                                )
                            } else {
                                QnnConfig()
                            }
                        ),
                        tokens = tokensFile.orEmpty(),
                        numThreads = if (qnn) 1 else 4,
                        debug = true,
                        provider = if (qnn) "qnn" else "cpu"
                    )
                }
                isNemoTransducer() -> OfflineModelConfig(
                    transducer = OfflineTransducerModelConfig(
                        encoder = encoderFile,
                        decoder = decoderFile!!,
                        joiner = joinerFile!!
                    ),
                    tokens = tokensFile.orEmpty(),
                    numThreads = settingsManager().getSpeechWhisperThreads(),
                    debug = true,
                    provider = "cpu",
                    modelType = "nemo_transducer"
                )
                isQwen3Asr() -> OfflineModelConfig(
                    qwen3Asr = OfflineQwen3AsrModelConfig(
                        convFrontend = joinerFile!!,
                        encoder = encoderFile,
                        decoder = decoderFile!!,
                        tokenizer = tokenizerDirectory!!,
                        maxTotalLen = requireNotNull(qwenBudget).totalTokens,
                        maxNewTokens = requireNotNull(qwenBudget).outputTokens,
                    ),
                    tokens = "",
                    numThreads = settingsManager().getSpeechWhisperThreads(),
                    debug = true,
                    provider = "cpu"
                )
                isParakeetCtc() -> OfflineModelConfig(
                    nemo = OfflineNemoEncDecCtcModelConfig(model = encoderFile),
                    tokens = tokensFile.orEmpty(),
                    numThreads = settingsManager().getSpeechWhisperThreads(),
                    debug = true,
                    provider = "cpu"
                )
                else -> OfflineModelConfig(
                    whisper = OfflineWhisperModelConfig(
                        encoder = encoderFile,
                        decoder = decoderFile!!,
                        language = if (language == "自动检测") "" else mapLanguage(language),
                        task = "transcribe",
                        tailPaddings = 1000,
                        enableTokenTimestamps = true,
                        enableSegmentTimestamps = false
                    ),
                    tokens = tokensFile.orEmpty(),
                    numThreads = settingsManager().getSpeechWhisperThreads(),
                    debug = true,
                    provider = "cpu"
                )
            }

            val config = OfflineRecognizerConfig(
                featConfig = FeatureConfig(
                    sampleRate = SAMPLE_RATE,
                    featureDim = 80
                ),
                modelConfig = modelConfig,
                hotwordsScore = if (supportsHotwords()) settingsManager().getSpeechHotwordsScore() else 1.0f
            )

            Log.d(TAG, "开始初始化 OfflineRecognizer...")
            recognizer = OfflineRecognizer(assetManager = null, config = config)

            if (recognizer == null) {
                return Result.failure(Exception("OfflineRecognizer 初始化返回 null"))
            }

            Log.d(TAG, "${modelDisplayName()} 识别器初始化成功")
            Result.success(Unit)
        } catch (e: Exception) {
            Log.e(TAG, "初始化识别器失败", e)
            recognizer?.release()
            recognizer = null
            funAsrNanoRecognizer?.close()
            funAsrNanoRecognizer = null
            funAsrNanoSherpaCtcAligner?.close()
            funAsrNanoSherpaCtcAligner = null
            deleteQnnExecutableModelCopy()
            QnnRuntimeAvailability.deletePreparedAdspLibraryDir(context)
            Result.failure(e)
        }
    }

    /**
     * QNN 首次初始化会 dlopen libmodel.so。Android 共享存储不可执行，因此模型仍保存在
     * 公共目录，但首次生成 model.bin 时使用 codeCacheDir 中的临时可执行副本。
     */
    private fun prepareSenseVoiceNpuRuntimeFiles(
        modelPath: String,
        modelIdentity: String
    ): SenseVoiceNpuRuntimeFiles {
        val sourceModel = File(modelPath)
        if (!sourceModel.isFile || sourceModel.length() <= 0L) {
            throw IllegalStateException("SenseVoice NPU 模型文件无效：$modelPath")
        }

        val runtimeDir = File(context.codeCacheDir, "sensevoice-qnn")
        if (!runtimeDir.exists() && !runtimeDir.mkdirs()) {
            throw IllegalStateException("无法创建 SenseVoice NPU 运行时目录")
        }
        val durationSeconds = selectedSenseVoiceNpuDurationSeconds()
        val modelKey = Integer.toHexString(modelIdentity.hashCode())
        val contextBinary = if (modelPath.startsWith("/proc/self/fd/")) {
            File(runtimeDir, "model-${durationSeconds}s-$modelKey.bin")
        } else {
            sourceModel.resolveSibling("model.bin")
        }
        if (contextBinary.isFile && contextBinary.length() > 0L) {
            deleteQnnExecutableModelCopy()
            Log.d(TAG, "使用 QNN context binary: ${contextBinary.absolutePath}")
            return SenseVoiceNpuRuntimeFiles(sourceModel.absolutePath, contextBinary.absolutePath)
        }
        if (contextBinary.exists() && !contextBinary.delete()) {
            throw IllegalStateException("无法清理无效的 QNN context binary：${contextBinary.absolutePath}")
        }

        val runtimeModel = File(
            runtimeDir,
            "libmodel-${durationSeconds}s-$modelKey.so"
        )
        val copyRequired = !runtimeModel.isFile ||
            runtimeModel.length() != sourceModel.length() ||
            runtimeModel.lastModified() != sourceModel.lastModified()
        if (copyRequired) {
            val temporaryModel = File(runtimeDir, "${runtimeModel.name}.part")
            temporaryModel.delete()
            try {
                sourceModel.inputStream().buffered().use { input ->
                    temporaryModel.outputStream().buffered().use { output ->
                        input.copyTo(output, 1024 * 1024)
                    }
                }
                if (temporaryModel.length() != sourceModel.length()) {
                    throw IllegalStateException("SenseVoice NPU 临时模型复制不完整")
                }
                if (runtimeModel.exists() && !runtimeModel.delete()) {
                    throw IllegalStateException("无法替换 SenseVoice NPU 临时模型")
                }
                if (!temporaryModel.renameTo(runtimeModel)) {
                    temporaryModel.copyTo(runtimeModel, overwrite = true)
                    temporaryModel.delete()
                }
                runtimeModel.setLastModified(sourceModel.lastModified())
            } finally {
                temporaryModel.delete()
            }
        }

        qnnExecutableModelCopy = runtimeModel
        Log.d(TAG, "已准备 QNN 临时可执行模型: ${runtimeModel.absolutePath}")
        return SenseVoiceNpuRuntimeFiles(runtimeModel.absolutePath, contextBinary.absolutePath)
    }

    private fun deleteQnnExecutableModelCopy() {
        qnnExecutableModelCopy?.let { model ->
            if (model.exists() && !model.delete()) {
                Log.w(TAG, "无法删除 QNN 临时模型: ${model.absolutePath}")
            }
        }
        qnnExecutableModelCopy = null
    }

    private fun initializeVadInstances() {
        val settings = settingsManager()
        val modelPath: String
        val assetManager: AssetManager?
        val modelSource: String

        if (vadModelPath.isNotEmpty()) {
            val resolvedModel = resolveModelPath(vadModelPath, "vad.onnx")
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
            resolveModelPath(path, "vad.onnx") ?: error("无法读取当前 VAD 模型")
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
     * 优先将 URI 作为 Linux 文件描述符路径交给原生引擎，避免复制模型。
     * 个别内容提供方不支持文件描述符时，才退回到原有缓存方式。
     */
    private fun resolveModelPath(uriString: String, fileName: String): String? {
        val uri = Uri.parse(uriString)
        if (uri.scheme.isNullOrEmpty() || uri.scheme == "file") {
            val file = File(uri.path ?: uriString)
            return file.takeIf { it.exists() && it.isFile }?.absolutePath
        }

        try {
            val descriptor = contentResolver.openFileDescriptor(uri, "r")
            if (descriptor != null) {
                modelFileDescriptors.add(descriptor)
                val directPath = "/proc/self/fd/${descriptor.fd}"
                Log.d(TAG, "直接使用模型文件描述符: $fileName")
                return directPath
            }
        } catch (e: Exception) {
            Log.w(TAG, "无法直接打开模型 $fileName，将使用缓存", e)
        }

        return copyUriToCache(uri, fileName)?.absolutePath
    }

    private fun resolveModelDirectory(uriString: String): String? {
        val uri = Uri.parse(uriString)
        if (uri.scheme.isNullOrEmpty() || uri.scheme == "file") {
            val directory = File(uri.path ?: uriString)
            return directory.takeIf { it.isDirectory }?.absolutePath
        }
        return null
    }

    /** 仅用于不支持文件描述符的内容提供方。 */
    private fun copyUriToCache(uri: Uri, fileName: String): File? {
        return try {
            val cacheFile = File(context.cacheDir, fileName)

            contentResolver.openInputStream(uri)?.use { input ->
                cacheFile.outputStream().use { output ->
                    input.copyTo(output)
                }
            }

            if (cacheFile.exists()) {
                Log.d(TAG, "文件复制成功: ${cacheFile.absolutePath} (${cacheFile.length()} bytes)")
                cacheFile
            } else {
                Log.e(TAG, "文件复制失败: 文件不存在")
                null
            }
        } catch (e: Exception) {
            Log.e(TAG, "复制文件失败: $fileName", e)
            null
        }
    }

    /**
     * 识别音频文件
     */
    fun recognize(
        audioFile: File,
        progressCallback: (progress: Int, status: String, segmentResult: SubtitleSegment?) -> Unit,
        isCancelled: () -> Boolean = { false }
    ): Result<List<SubtitleSegment>> {
        return try {
            // 初始化识别器
            val initResult = initRecognizer()
            if (initResult.isFailure) {
                return Result.failure(initResult.exceptionOrNull()!!)
            }

            if (isCancelled()) {
                return Result.failure(Exception("用户取消"))
            }

            progressCallback(0, "正在加载音频...", null)

            val allSegments = mutableListOf<SubtitleSegment>()

            Pcm16WavReader(audioFile).use { reader ->
                if (isQwen3Asr() || isFunAsrNano()) require(reader.sampleRate == SAMPLE_RATE) { "音频必须是 16kHz" }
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
                    processRecognitionInputs(
                        retryReader = reader,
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
                                resultRange = SegmentTimeRange(startMs, endMs).takeIf { usesSegmentLevelResult() },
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
                    processRecognitionInputs(
                        retryReader = reader,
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
                                resultRange = SegmentTimeRange(startMs, endMs).takeIf { usesSegmentLevelResult() },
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
            val finalSegments = if (shouldUseTokenTimestampExperiment()) {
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

        } catch (e: Exception) {
            Log.e(TAG, "识别失败", e)
            Result.failure(e)
        } finally {
            release()
        }
    }

    // Pad short tails only for inference, keeping the original audio and subtitle bounds.
    private fun qwenInput(audio: FloatArray): FloatArray {
        val input = if (audio.size < Qwen3AsrBudget.MIN_SAMPLES) audio.copyOf(Qwen3AsrBudget.MIN_SAMPLES) else audio
        check(checkNotNull(qwenBudget).accepts(input.size)) { "Qwen 音频分段超出 token 预算" }
        return input
    }

    private fun decodeFunAsrNano(
        audio: FloatArray,
        range: SegmentTimeRange,
        retryReader: Pcm16WavReader?,
        isCancelled: () -> Boolean,
    ): List<SubtitleSegment> {
        val start = range.startTimeMs
        val end = range.endTimeMs
        // Only the nested quick pass has no retry reader. The caller aligns its text once.
        val align = shouldUseTokenTimestampExperiment() && retryReader != null
        fun alignmentFailed(error: Exception) {
            Log.w(TAG, "Fun-ASR-Nano ${start}..${end}ms CTC 对齐失败，保留整段文本", error)
        }
        fun recover(raw: String): String {
            if (retryReader == null) return raw
            return FunAsrNanoRecovery.recoverText(raw, retry = {
                if (isCancelled()) throw CancellationException("用户取消")
                Log.w(TAG, "Fun-ASR-Nano ${start}..${end}ms 检测到异常重复，扩展选区快速转录")
                recognizeRanges(
                    reader = retryReader,
                    ranges = listOf(start..end),
                    rangeContexts = null,
                    progressCallback = { _, _ -> },
                    isCancelled = isCancelled,
                    useDynamicPadding = true,
                    isRetry = true,
                ).single()
            }, onFailure = { Log.w(TAG, "快速转录重试失败，保留首轮有效文本", it) })
        }

        val local = funAsrNanoRecognizer
        val result = if (local != null) {
            local.recognize(
                audio = audio,
                language = language.takeUnless { it == "自动检测" || it == "auto" },
                hotwords = qwen3AsrHotwords,
                alignTokens = align,
                recoverText = ::recover,
                onAlignmentFailure = ::alignmentFailed,
                isCancelled = isCancelled,
            )
        } else {
            val raw = FunAsrNanoRecovery.attempt(
                onFailure = { Log.e(TAG, "Fun-ASR-Nano ${start}..${end}ms 识别段失败", it) },
            ) {
                val rec = checkNotNull(recognizer) { "Fun-ASR-Nano 识别器未初始化" }
                val stream = rec.createStream()
                try {
                    stream.acceptWaveform(audio, SAMPLE_RATE)
                    rec.decode(stream)
                    if (isCancelled()) throw CancellationException("用户取消")
                    rec.getResult(stream).text.trim()
                } finally {
                    stream.release()
                }
            } ?: return emptyList()
            val text = recover(raw)
            Log.d(TAG, "识别结果: $text")
            FunAsrNanoRecognizer.Result(text, emptyList())
        }
        if (isCancelled()) throw CancellationException("用户取消")
        return FunAsrNanoRecovery.alignOrKeepText(result.text, start, end, ::alignmentFailed) {
            if (!align) return@alignOrKeepText emptyList()
            val tokens = if (local != null) result.tokens else {
                funAsrNanoSherpaCtcAligner?.align(audio, result.text, isCancelled).orEmpty()
            }
            if (isCancelled()) throw CancellationException("用户取消")
            if (tokens.isEmpty()) emptyList() else funAsrNanoTokenSegments(tokens, start, audio.size)
        }
    }

    private fun decodeSegment(
        audioData: FloatArray,
        startTimeMs: Long,
        segmentResultTimeRange: SegmentTimeRange? = null,
        isCancelled: () -> Boolean = { false },
        rec: OfflineRecognizer? = recognizer,
        retryReader: Pcm16WavReader? = null,
    ): List<SubtitleSegment> {
        if (isCancelled()) throw CancellationException("用户取消")
        val maxSamples = maxRecognitionSamples()
        if (maxSamples != null && audioData.size > maxSamples) {
            val input = RecognitionInput(audioData, startTimeMs, segmentResultTimeRange)
            return splitFixedLengthInput(input, maxSamples).flatMap { chunk ->
                decodeSegment(chunk.audioData, chunk.startTimeMs, chunk.resultRange, isCancelled, rec, retryReader)
            }.toList()
        }
        if (isFunAsrNano()) {
            val range = segmentResultTimeRange ?: SegmentTimeRange(
                startTimeMs, startTimeMs + audioData.size.toLong() * 1000L / SAMPLE_RATE
            )
            return decodeFunAsrNano(audioData, range, retryReader, isCancelled)
        }
        val segments = mutableListOf<SubtitleSegment>()
        var openedStream: OfflineStream? = null

        try {
            // 检查 recognizer 是否已初始化
            if (rec == null) {
                if (isQwen3Asr()) error("Qwen 识别器未初始化")
                Log.e(TAG, "recognizer 为 null，无法创建 stream")
                return segments
            }

            Log.d(TAG, "创建 stream...")
            val stream = try {
                if (isQwen3Asr()) {
                    rec.createStream()
                } else {
                    val hotwords = if (supportsHotwords()) buildSpeechHotwords() else ""
                    if (hotwords.isEmpty()) rec.createStream() else rec.createStream(hotwords)
                }
            } catch (e: Exception) {
                if (isQwen3Asr()) throw e
                Log.e(TAG, "创建 stream 失败", e)
                return segments
            }
            openedStream = stream

            if (isQwen3Asr()) {
                configureQwenStream(stream)
            }

            Log.d(TAG, "输入音频数据: ${audioData.size} 个采样点")
            // 输入音频数据
            stream.acceptWaveform(if (isQwen3Asr()) qwenInput(audioData) else audioData, SAMPLE_RATE)

            Log.d(TAG, "执行识别...")
            // 执行识别
            rec.decode(stream)
            if (isCancelled()) throw CancellationException("用户取消")

            Log.d(TAG, "获取识别结果...")
            // 获取结果
            val result = rec.getResult(stream)
            val text = if (isQwen3Asr()) {
                Qwen3AsrTextNormalizer.normalize(result.text)
            } else {
                result.text.trim()
            }
            if (isQwen3Asr() && text.isEmpty()) {
                Log.w(TAG, "Qwen 当前预算内音频段返回空文本：samples=${audioData.size}, tokens=${result.tokens.size}")
            }

            Log.d(TAG, "识别结果: $text")

            if (text.isNotEmpty()) {
                if (shouldUseTokenTimestampExperiment()) {
                    val tokenSegments = TokenTimestampSegmenter.fromTokens(
                        tokens = result.tokens,
                        timestamps = result.timestamps,
                        durations = result.durations,
                        audioStartTimeMs = startTimeMs,
                        audioEndTimeMs = startTimeMs + audioData.size.toLong() * 1000L / SAMPLE_RATE
                    ).map {
                        SubtitleSegment(
                            startTime = it.startTimeMs,
                            endTime = it.endTimeMs,
                            text = it.text,
                            parts = it.parts,
                        )
                    }
                    if (tokenSegments.isEmpty()) {
                        Log.w(TAG, "${modelDisplayName()} 未返回有效 token 时间戳，跳过当前输入窗口")
                    } else {
                        segments += tokenSegments
                        Log.d(
                            TAG,
                            "${modelDisplayName()} token 时间戳生成 ${tokenSegments.size} 个逐 token 时间段"
                        )
                    }
                } else if (usesSegmentLevelResult()) {
                    val resultRange = segmentResultTimeRange ?: SegmentTimeRange(
                        startTimeMs,
                        startTimeMs + audioData.size.toLong() * 1000L / SAMPLE_RATE
                    )
                    segments.add(
                        SubtitleSegment(
                            startTime = resultRange.startTimeMs,
                            endTime = resultRange.endTimeMs,
                            text = text
                        )
                    )
                    Log.d(
                        TAG,
                        "段级识别结果: ${resultRange.startTimeMs}ms - " +
                            "${resultRange.endTimeMs}ms, 文本: ${text.take(50)}..."
                    )
                } else {
                    // Whisper 返回的时间戳是相对于当前段的
                    val tokens = result.tokens
                    val timestamps = result.timestamps

                    Log.d(TAG, "Token 数量: ${tokens.size}, 时间戳数量: ${timestamps.size}")

                    if (tokens.isNotEmpty() && timestamps.isNotEmpty() && tokens.size == timestamps.size) {
                        // 如果有详细的 token 时间戳，使用它们
                        Log.d(TAG, "使用 token 时间戳进行分段")
                        var currentText = StringBuilder()
                        var segmentStart = startTimeMs

                        for (j in tokens.indices) {
                            val token = tokens[j]
                            currentText.append(token)

                            // 检查是否是句子结束
                            if (token.endsWith(".") || token.endsWith("。") ||
                                token.endsWith("?") || token.endsWith("？") ||
                                token.endsWith("!") || token.endsWith("！") ||
                                j == tokens.size - 1) {

                                // timestamps 是秒为单位，转换为毫秒
                                val segmentEnd = startTimeMs + (timestamps[j] * 1000).toLong()

                                val segmentText = currentText.toString().trim()
                                if (segmentText.isNotEmpty()) {
                                    segments.add(SubtitleSegment(
                                        startTime = segmentStart,
                                        endTime = segmentEnd,
                                        text = segmentText
                                    ))
                                    Log.d(TAG, "添加字幕段: ${segmentStart}ms - ${segmentEnd}ms, 文本: ${segmentText.take(50)}...")
                                }

                                currentText = StringBuilder()
                                segmentStart = segmentEnd
                            }
                        }
                    } else {
                        // 没有详细时间戳，按句子手动分割
                        Log.d(TAG, "没有 token 时间戳，按句子手动分割")
                        val sentences = splitIntoSentences(text)
                        val totalDuration = (audioData.size * 1000L) / SAMPLE_RATE
                        val avgDurationPerChar = totalDuration.toFloat() / text.length

                        var currentTime = startTimeMs
                        for (sentence in sentences) {
                            if (sentence.isNotEmpty()) {
                                val duration = (sentence.length * avgDurationPerChar).toLong()
                                val endTime = currentTime + duration

                                segments.add(SubtitleSegment(
                                    startTime = currentTime,
                                    endTime = endTime,
                                    text = sentence
                                ))
                                Log.d(TAG, "添加字幕段: ${currentTime}ms - ${endTime}ms, 文本: ${sentence.take(50)}...")

                                currentTime = endTime
                            }
                        }
                    }
                }
            }

        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.e(TAG, "识别段失败", e)
            if (isQwen3Asr()) throw e
        } finally {
            openedStream?.release()
        }

        return segments
    }

    private fun splitFixedLengthInput(input: RecognitionInput, maxSamples: Int): Sequence<RecognitionInput> = sequence {
        if (input.audioData.size <= maxSamples) {
            yield(input)
            return@sequence
        }
        for (offset in input.audioData.indices step maxSamples) {
            val size = minOf(maxSamples, input.audioData.size - offset)
            val start = input.startTimeMs + offset.toLong() * 1000L / SAMPLE_RATE
            val end = if (offset + size == input.audioData.size && input.resultRange != null) {
                input.resultRange.endTimeMs
            } else input.startTimeMs + (offset + size).toLong() * 1000L / SAMPLE_RATE
            val range = input.resultRange?.let {
                SegmentTimeRange(maxOf(it.startTimeMs, start), minOf(it.endTimeMs, end))
            }
            if (range == null || range.endTimeMs > range.startTimeMs) {
                yield(RecognitionInput(input.audioData.copyOfRange(offset, offset + size), start, range))
            }
        }
    }

    private fun processRecognitionInputs(
        count: Int,
        isCancelled: () -> Boolean,
        onStart: (Int) -> Unit,
        readInput: (Int) -> RecognitionInput?,
        onResult: (Int, List<SubtitleSegment>) -> Unit,
        retryReader: Pcm16WavReader?,
    ) {
        if (!isSenseVoice() || !settingsManager().isSenseVoiceParallelRecognitionEnabled()) {
            repeat(count) { index ->
                if (isCancelled()) throw CancellationException("用户取消")
                onStart(index)
                val input = readInput(index)
                val result = input?.let {
                    decodeSegment(it.audioData, it.startTimeMs, it.resultRange, isCancelled, retryReader = retryReader)
                }.orEmpty()
                onResult(index, result)
            }
            return
        }

        val primary = checkNotNull(recognizer)
        val maxSamples = maxRecognitionSamples()
        val isQnn = primary.config.modelConfig.provider == "qnn"
        val jobs = sequence {
            repeat(count) { index ->
                if (isCancelled()) throw CancellationException("用户取消")
                val input = readInput(index)
                val chunks = when {
                    input == null -> emptySequence()
                    maxSamples != null -> splitFixedLengthInput(input, maxSamples)
                    else -> sequenceOf(input)
                }.iterator()
                if (!chunks.hasNext()) yield(ParallelSegment(index, null, lastInWindow = true))
                while (chunks.hasNext()) {
                    val chunk = chunks.next()
                    yield(ParallelSegment(index, chunk, lastInWindow = !chunks.hasNext()))
                }
            }
        }
        val windowResults = mutableListOf<SubtitleSegment>()
        var lastStarted = -1
        var secondary: OfflineRecognizer? = null
        var secondLaneUnavailable = false
        val executor = Executors.newSingleThreadExecutor()
        try {
            for (pair in jobs.chunked(2)) {
                if (isCancelled()) throw CancellationException("用户取消")
                if (lastStarted != pair.first().index) {
                    lastStarted = pair.first().index
                    onStart(lastStarted)
                }
                val inputs = pair.mapNotNull { it.input }
                if (inputs.size == 2 && isQnn && secondary == null && !secondLaneUnavailable) {
                    try {
                        secondary = OfflineRecognizer(config = primary.config)
                    } catch (e: Exception) {
                        secondLaneUnavailable = true
                        Log.w(TAG, "双路并行识别器初始化失败，继续单路识别", e)
                    }
                }
                // CPU shares one ONNX session with independent streams. QNN serializes graph
                // execution within each instance, so its second lane needs a separate context.
                val secondLane = if (isQnn) secondary else primary
                val results = if (inputs.size == 2 && secondLane != null) {
                    val pending = CompletableFuture.supplyAsync(
                        { decodeInput(inputs[1], isCancelled, secondLane) },
                        executor,
                    )
                    val secondResult: List<SubtitleSegment>
                    val first = try {
                        decodeInput(inputs[0], isCancelled, primary)
                    } finally {
                        // A running native decode must finish before either recognizer is released.
                        secondResult = try {
                            pending.join()
                        } catch (e: CompletionException) {
                            throw e.cause ?: e
                        }
                    }
                    listOf(first, secondResult)
                } else {
                    inputs.map { decodeInput(it, isCancelled, primary) }
                }.iterator()
                if (isCancelled()) throw CancellationException("用户取消")
                for (job in pair) {
                    if (lastStarted != job.index) {
                        lastStarted = job.index
                        onStart(lastStarted)
                    }
                    if (job.input != null) windowResults.addAll(results.next())
                    if (job.lastInWindow) {
                        onResult(job.index, windowResults)
                        windowResults.clear()
                    }
                }
            }
        } finally {
            executor.shutdown()
            secondary?.release()
        }
    }

    private fun decodeInput(
        input: RecognitionInput,
        isCancelled: () -> Boolean,
        recognizer: OfflineRecognizer,
    ): List<SubtitleSegment> =
        decodeSegment(input.audioData, input.startTimeMs, input.resultRange, isCancelled, recognizer)

    private fun decodeQwenChunk(audioData: FloatArray, startTimeMs: Long, endTimeMs: Long): QwenChunkResult {
        val rec = requireNotNull(recognizer) { "Qwen 识别器未初始化" }
        val stream = rec.createStream()
        try {
            configureQwenStream(stream)
            stream.acceptWaveform(qwenInput(audioData), SAMPLE_RATE)
            rec.decode(stream)
            val result = rec.getResult(stream)
            return QwenChunkResult(
                startTimeMs = startTimeMs,
                endTimeMs = endTimeMs,
                audio = audioData,
                text = Qwen3AsrTextNormalizer.normalize(result.text),
                detectedLanguage = result.lang,
            )
        } finally {
            stream.release()
        }
    }

    private fun configureQwenStream(stream: OfflineStream) {
        Qwen3AsrLanguageMapper.toModelLanguage(language)?.let { stream.setOption("language", it) }
        if (qwen3AsrHotwords.isNotBlank()) stream.setOption("hotwords", qwen3AsrHotwords)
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
    ): Result<List<String>> {
        return try {
            val initResult = initRecognizer()
            if (initResult.isFailure) return Result.failure(initResult.exceptionOrNull()!!)

            val texts = Pcm16WavReader(audioFile).use { reader ->
                recognizeRanges(reader, ranges, rangeContexts, progressCallback, isCancelled, useDynamicPadding)
            }
            Result.success(texts)
        } catch (e: Exception) {
            Log.e(TAG, "按时间范围识别失败", e)
            Result.failure(e)
        } finally {
            release()
        }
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
        if (isQwen3Asr() || isFunAsrNano()) require(reader.sampleRate == SAMPLE_RATE) { "音频必须是 16kHz" }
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

        processRecognitionInputs(
            retryReader = if (isRetry) null else reader,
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
                            .takeIf { usesSegmentLevelResult() },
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

    private fun buildSpeechHotwords(): String {
        val settings = settingsManager()
        if (!settings.isSpeechHotwordsEnabled()) return ""

        return settings.getSpeechHotwords()
            .lines()
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .joinToString("\n")
    }

    /**
     * 将文本按句子分割
     */
    private fun splitIntoSentences(text: String): List<String> {
        // 按句子结束符分割
        val sentences = mutableListOf<String>()
        val regex = Regex("([^.!?。！？]+[.!?。！？]+)")
        val matches = regex.findAll(text)

        for (match in matches) {
            sentences.add(match.value.trim())
        }

        // 如果没有匹配到任何句子（可能没有标点符号），返回原文本
        if (sentences.isEmpty() && text.isNotEmpty()) {
            sentences.add(text)
        }

        return sentences
    }

    /**
     * 映射语言代码
     */
    private fun mapLanguage(language: String): String {
        return AsrLanguageCatalog.whisperCodeForLabel(language)
    }

    /**
     * 释放资源
     */
    private fun release() {
        try {
            recognizer?.release()
            recognizer = null
            funAsrNanoRecognizer?.close()
            funAsrNanoRecognizer = null
            funAsrNanoSherpaCtcAligner?.close()
            funAsrNanoSherpaCtcAligner = null
            qwenBudget = null
            vad?.release()
            vad = null
            secondaryVad?.release()
            secondaryVad = null
            modelFileDescriptors.forEach { descriptor ->
                try {
                    descriptor.close()
                } catch (e: Exception) {
                    Log.w(TAG, "关闭模型文件描述符失败", e)
                }
            }
            modelFileDescriptors.clear()
            Log.d(TAG, "识别器资源已释放")
        } catch (e: Exception) {
            Log.e(TAG, "释放资源失败", e)
        } finally {
            deleteQnnExecutableModelCopy()
            QnnRuntimeAvailability.deletePreparedAdspLibraryDir(context)
        }
    }

    private fun funAsrNanoTokenSegments(
        tokens: List<FunAsrNanoRecognizer.TokenSpan>,
        audioStartTimeMs: Long,
        audioSampleCount: Int,
    ): List<SubtitleSegment> = TokenTimestampSegmenter.fromTokens(
        tokens = tokens.map { it.text }.toTypedArray(),
        timestamps = tokens.map { it.startTimeMs / 1000f }.toFloatArray(),
        durations = tokens.map { (it.endTimeMs - it.startTimeMs) / 1000f }.toFloatArray(),
        audioStartTimeMs = audioStartTimeMs,
        audioEndTimeMs = audioStartTimeMs + audioSampleCount.toLong() * 1000L / SAMPLE_RATE,
    ).map { SubtitleSegment(it.startTimeMs, it.endTimeMs, it.text, it.parts) }

    private fun mapSenseVoiceLanguage(language: String): String =
        AsrLanguageCatalog.senseVoiceCode(language)

    private fun isSenseVoice(): Boolean = modelType == SettingsManager.ASR_MODEL_SENSEVOICE

    private fun isSenseVoiceNpu(): Boolean =
        isSenseVoice() &&
            (senseVoiceProvider ?: settingsManager().getSenseVoiceProvider()) == SettingsManager.SENSEVOICE_PROVIDER_NPU

    private fun selectedSenseVoiceNpuDurationSeconds(): Int =
        senseVoiceNpuDurationSeconds ?: settingsManager().getSenseVoiceNpuDurationSeconds()

    private fun isSenseVoiceNpuContextBinary(path: String): Boolean {
        return SenseVoiceNpuModelPathPolicy.isContextBinarySelection(path)
    }

    private fun fixedSegmentDurationSeconds(): Int = if (isSenseVoiceNpu()) {
        selectedSenseVoiceNpuDurationSeconds()
    } else {
        settingsManager().getSpeechFixedSegmentSeconds(modelType)
    }

    private fun maxRecognitionSamples(): Int? = when {
        isSenseVoiceNpu() -> selectedSenseVoiceNpuDurationSeconds() * SAMPLE_RATE
        isHaas() -> SettingsManager.HAAS_MAX_SEGMENT_SECONDS * SAMPLE_RATE
        isQwen3Asr() -> checkNotNull(qwenBudget).maxSamples
        isFunAsrNano() -> (funAsrNanoSherpaMaxSeconds ?: 30) * SAMPLE_RATE
        else -> null
    }

    private fun isHaas(): Boolean = modelType == SettingsManager.ASR_MODEL_HAAS

    private fun isParakeetTdt(): Boolean = modelType == SettingsManager.ASR_MODEL_PARAKEET_TDT

    private fun isNemoTransducer(): Boolean = isParakeetTdt() || isHaas()

    private fun isParakeetCtc(): Boolean = modelType == SettingsManager.ASR_MODEL_PARAKEET_CTC_JA

    private fun isQwen3Asr(): Boolean = modelType == SettingsManager.ASR_MODEL_QWEN3_ASR

    private fun isFunAsrNano(): Boolean = modelType == SettingsManager.ASR_MODEL_FUNASR_NANO

    private fun isParakeet(): Boolean = isParakeetTdt() || isParakeetCtc()

    private fun usesSegmentLevelResult(): Boolean =
        (isSenseVoice() && !shouldUseTokenTimestampExperiment()) || isHaas() || isParakeet() || isQwen3Asr() ||
            (isFunAsrNano() && !shouldUseTokenTimestampExperiment())

    private fun shouldUseTokenTimestampExperiment(): Boolean =
        tokenTimestampExperiment &&
            modelType != SettingsManager.ASR_MODEL_WHISPER &&
            (!isQwen3Asr() ||
                TokenTimestampGenerator.isQwen3ForcedAlignerConfigured(context, settingsManager()))

    private fun shouldUseDynamicPadding(): Boolean =
        settingsManager().isSpeechVadDynamicPaddingEnabled(modelType)

    private fun isSingleFileModel(): Boolean = isSenseVoice() || isParakeetCtc()

    private fun requiresDecoder(): Boolean = !isSingleFileModel()

    private fun supportsHotwords(): Boolean =
        modelType == SettingsManager.ASR_MODEL_WHISPER || isParakeetTdt()

    private fun modelDisplayName(): String = when (modelType) {
        SettingsManager.ASR_MODEL_SENSEVOICE -> "SenseVoice"
        SettingsManager.ASR_MODEL_HAAS -> "Haas-ja-v1.0"
        SettingsManager.ASR_MODEL_PARAKEET_TDT -> "Parakeet TDT"
        SettingsManager.ASR_MODEL_PARAKEET_CTC_JA -> "Parakeet CTC 日语"
        SettingsManager.ASR_MODEL_FUNASR_NANO -> "Fun-ASR-Nano"
        SettingsManager.ASR_MODEL_QWEN3_ASR -> "Qwen3-ASR"
        else -> "Whisper"
    }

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
