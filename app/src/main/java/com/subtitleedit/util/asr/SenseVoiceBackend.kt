package com.subtitleedit.util.asr

import android.util.Log
import com.subtitleedit.util.AsrLanguageCatalog
import com.subtitleedit.util.FunAsrNpu
import com.subtitleedit.util.InternalModelExport
import com.subtitleedit.util.SenseVoiceNpuModelImporter
import java.nio.ByteBuffer
import com.subtitleedit.util.AsrModelChoice
import com.subtitleedit.util.SettingsManager
import com.subtitleedit.util.SpeechRecognizer.SubtitleSegment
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
) : OrtTokenBackend("SenseVoice", tokenTimestamps, frameMs = 60, promptFrames = 4) {
    override val useSegmentBounds = !tokenTimestamps
    private val qnn get() = fixedSeconds != null
    private var mapping: ByteBuffer? = null

    override var fixedSeconds: Int? = null
        private set
    override val maxSamples get() = fixedSeconds?.times(ASR_SAMPLE_RATE)

    /** Keep the original token positions before file transcription groups them into subtitles. */
    internal fun decodeLiveTokens(audio: FloatArray, isCancelled: () -> Boolean) =
        runStream(recognizer, audio, isCancelled)

    private data class ParallelSegment(
        val index: Int,
        val input: RecognitionInput?,
        val lastInWindow: Boolean,
    )

    override fun createSession(): Long {
        val settings = files.settings
        val useNpu = (provider ?: settings.getSenseVoiceProvider()) == SettingsManager.SENSEVOICE_PROVIDER_NPU
        val id = senseVoiceLanguageId(language)
        if (!useNpu) {
            val model = requireNotNull(files.selected(AsrModelChoice.SENSEVOICE).encoder)
            return SpeechNative.sense(
                model.absolutePath.encodeToByteArray(), null, id,
                settings.getSpeechAsrThreads(), 0, null
            )
        }

        val seconds = npuDurationSeconds ?: settings.getSenseVoiceNpuDurationSeconds()
        fixedSeconds = seconds
        val model = File(files.model("model.bin"))
        val frontend = model.resolveSibling("frontend.bin")
        if (mapping == null) {
            val digest = requireNotNull(SenseVoiceNpuModelImporter.digest(model, seconds)) {
                "请在本机重新导入 SenseVoice NPU 模型"
            }
            require(InternalModelExport.completeSenseVoiceFiles(requireNotNull(model.parentFile)) ==
                (model to File(files.tokens()))) { "SenseVoice NPU 词表或前端文件不完整" }
            val bundle = AsrReleases.npu(seconds)
            for (file in listOf(frontend, model.resolveSibling("tokens.txt"))) {
                val expected = bundle.files.single { it.path == file.name }.sha256
                check(AsrBundle.hex(java.security.MessageDigest.getInstance("SHA-256").digest(file.readBytes())) == expected) { "SenseVoice NPU 前端或词表校验失败" }
            }
            FunAsrNpu.prepareRuntime(files.context)
            mapping = FunAsrNpu.verifiedMapping(model, digest)
        }
        return SpeechNative.sense(
            byteArrayOf(), frontend.absolutePath.encodeToByteArray(), id, 1, seconds, mapping
        )
    }

    override fun close() {
        super.close()
        mapping = null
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

        val primary = recognizer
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
        var secondary: Long? = null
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
                        secondary = createSession()
                    } catch (e: Exception) {
                        secondLaneUnavailable = true
                        Log.w(ASR_TAG, "双路并行识别器初始化失败，继续单路识别", e)
                    }
                }
                // CPU shares one ONNX session with independent calls. QNN serializes graph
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
            secondary?.let(SpeechNative::close)
        }
    }
}

internal fun senseVoiceLanguageId(language: String): Int = when (AsrLanguageCatalog.senseVoiceCode(language)) {
    "zh" -> 3
    "en" -> 4
    "yue" -> 7
    "ja" -> 11
    "ko" -> 12
    else -> 0
}
