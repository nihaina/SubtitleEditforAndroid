package com.subtitleedit.util.asr

import android.os.Build
import android.util.Log
import com.k2fsa.sherpa.onnx.OfflineModelConfig
import com.k2fsa.sherpa.onnx.OfflineRecognizer
import com.k2fsa.sherpa.onnx.OfflineSenseVoiceModelConfig
import com.k2fsa.sherpa.onnx.QnnConfig
import com.subtitleedit.util.AsrLanguageCatalog
import com.subtitleedit.util.QnnRuntimeAvailability
import com.subtitleedit.util.SenseVoiceNpuModelPathPolicy
import com.subtitleedit.util.SettingsManager
import com.subtitleedit.util.WhisperRecognizer.SubtitleSegment
import java.io.File
import java.util.concurrent.CancellationException
import java.util.concurrent.CompletableFuture
import java.util.concurrent.CompletionException
import java.util.concurrent.Executors

internal class SenseVoiceBackend(
    private val language: String,
    tokenTimestamps: Boolean,
    private val provider: String?,
    private val npuDurationSeconds: Int?,
) : SherpaBackend("SenseVoice", tokenTimestamps) {
    override val useSegmentBounds = !tokenTimestamps
    private var qnn = false
    private var qnnExecutableModelCopy: File? = null

    override var fixedSeconds: Int? = null
        private set
    override val maxSamples get() = fixedSeconds?.times(ASR_SAMPLE_RATE)

    /** Keep the original token positions, before file transcription groups them into subtitles.
     * Each CPU call owns its stream, including a concurrent check of a previous boundary. */
    internal fun decodeLiveTokens(audio: FloatArray, isCancelled: () -> Boolean) =
        runStream(checkNotNull(recognizer), audio, isCancelled)

    private data class ParallelSegment(
        val index: Int,
        val input: RecognitionInput?,
        val lastInWindow: Boolean,
    )

    private data class SenseVoiceNpuRuntimeFiles(
        val modelPath: String,
        val contextBinaryPath: String
    )

    override fun modelConfig(files: AsrModelFiles, onHotwordsPrepared: HotwordsPrepared?): OfflineModelConfig {
        val settings = files.settings
        qnn = (provider ?: settings.getSenseVoiceProvider()) == SettingsManager.SENSEVOICE_PROVIDER_NPU
        fixedSeconds = if (qnn) npuDurationSeconds ?: settings.getSenseVoiceNpuDurationSeconds() else null
        if (!qnn) {
            return senseVoiceConfig(files.model("sensevoice.onnx"), files.tokens(), language)
        }
        if ("arm64-v8a" !in Build.SUPPORTED_ABIS) {
            throw Exception("SenseVoice NPU 仅支持 arm64-v8a 骁龙设备")
        }
        if (!QnnRuntimeAvailability.isAvailable(files.context)) {
            throw Exception("当前安装包不包含 QNN 运行库，请安装 arm64 QNN 版")
        }
        val runtime = if (SenseVoiceNpuModelPathPolicy.isContextBinarySelection(files.encoderPath)) {
            require(!SenseVoiceNpuModelPathPolicy.isObsoleteCache(files.encoderPath)) {
                "QNN 运行库已更新，请重新导入 SenseVoice NPU 模型"
            }
            SenseVoiceNpuRuntimeFiles(modelPath = "", contextBinaryPath = files.model("model.bin"))
        } else {
            prepareSenseVoiceNpuRuntimeFiles(files.model("libmodel.so"), files.encoderPath)
        }
        return senseVoiceConfig(runtime.modelPath, files.tokens(), language, runtime.contextBinaryPath)
    }

    override fun prepareRuntime() {
        if (!qnn) return
        val adspLibraryDir = QnnRuntimeAvailability.prepareAdspLibraryDir(files.context)
        OfflineRecognizer.prependAdspLibraryPath(adspLibraryDir.absolutePath)
        QnnRuntimeAvailability.keepHtpRuntimeLoaded()
    }

    override fun close() {
        try {
            super.close()
        } finally {
            if (qnn) {
                deleteQnnExecutableModelCopy()
                QnnRuntimeAvailability.deletePreparedAdspLibraryDir(files.context)
            }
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

        val runtimeDir = File(files.context.codeCacheDir, "sensevoice-qnn")
        if (!runtimeDir.exists() && !runtimeDir.mkdirs()) {
            throw IllegalStateException("无法创建 SenseVoice NPU 运行时目录")
        }
        val durationSeconds = checkNotNull(fixedSeconds)
        val modelKey = Integer.toHexString(modelIdentity.hashCode())
        val contextBinary = if (modelPath.startsWith("/proc/self/fd/")) {
            File(runtimeDir, "model-${durationSeconds}s-$modelKey.bin")
        } else {
            sourceModel.resolveSibling("model.bin")
        }
        if (contextBinary.isFile && contextBinary.length() > 0L) {
            deleteQnnExecutableModelCopy()
            Log.d(ASR_TAG, "使用 QNN context binary: ${contextBinary.absolutePath}")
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
        Log.d(ASR_TAG, "已准备 QNN 临时可执行模型: ${runtimeModel.absolutePath}")
        return SenseVoiceNpuRuntimeFiles(runtimeModel.absolutePath, contextBinary.absolutePath)
    }

    private fun deleteQnnExecutableModelCopy() {
        qnnExecutableModelCopy?.let { model ->
            if (model.exists() && !model.delete()) {
                Log.w(ASR_TAG, "无法删除 QNN 临时模型: ${model.absolutePath}")
            }
        }
        qnnExecutableModelCopy = null
    }

    override fun processInputs(
        count: Int,
        isCancelled: () -> Boolean,
        onStart: (Int) -> Unit,
        readInput: (Int) -> RecognitionInput?,
        onResult: (Int, List<SubtitleSegment>) -> Unit,
        retry: ((LongRange) -> String)?,
    ) {
        if (!files.settings.isSenseVoiceParallelRecognitionEnabled()) {
            return super.processInputs(count, isCancelled, onStart, readInput, onResult, retry)
        }

        val primary = checkNotNull(recognizer)
        val maxSamples = this.maxSamples
        val jobs = sequence {
            repeat(count) { index ->
                if (isCancelled()) throw CancellationException("用户取消")
                val input = readInput(index)
                val chunks = when {
                    input == null -> emptySequence()
                    maxSamples != null -> input.split(maxSamples)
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
                if (inputs.size == 2 && qnn && secondary == null && !secondLaneUnavailable) {
                    try {
                        secondary = OfflineRecognizer(config = primary.config)
                    } catch (e: Exception) {
                        secondLaneUnavailable = true
                        Log.w(ASR_TAG, "双路并行识别器初始化失败，继续单路识别", e)
                    }
                }
                // CPU shares one ONNX session with independent streams. QNN serializes graph
                // execution within each instance, so its second lane needs a separate context.
                val secondLane = if (qnn) secondary else primary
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
}

internal fun senseVoiceConfig(
    model: String,
    tokens: String,
    language: String,
    contextBinary: String? = null,
): OfflineModelConfig {
    val qnn = contextBinary != null
    return OfflineModelConfig(
        senseVoice = OfflineSenseVoiceModelConfig(
            model = model,
            language = AsrLanguageCatalog.senseVoiceCode(language),
            useInverseTextNormalization = true,
            qnnConfig = if (contextBinary != null) {
                QnnConfig(
                    backendLib = "libQnnHtp.so",
                    systemLib = "libQnnSystem.so",
                    contextBinary = contextBinary,
                )
            } else QnnConfig(),
        ),
        tokens = tokens,
        numThreads = if (qnn) 1 else 4,
        debug = true,
        provider = if (qnn) "qnn" else "cpu",
    )
}
