package com.subtitleedit.util.asr

import android.net.Uri
import android.util.Log
import com.subtitleedit.util.FunAsrNanoModel
import com.subtitleedit.util.FunAsrNpu
import com.subtitleedit.util.FunAsrNpuContext
import com.subtitleedit.util.FunAsrNanoRecognizer
import com.subtitleedit.util.FunAsrNanoRecovery
import com.subtitleedit.util.PickedUriAccess
import com.subtitleedit.util.TokenTimestampSegmenter
import com.subtitleedit.util.WhisperRecognizer.SubtitleSegment
import java.util.concurrent.CancellationException

internal class FunAsrNanoBackend(
    private val language: String,
    tokenTimestamps: Boolean,
    private val hotwords: String,
) : AsrBackend("Fun-ASR-Nano", tokenTimestamps) {
    override val require16kHz = true
    override val useSegmentBounds = !tokenTimestamps
    override var fixedSeconds: Int? = null
        private set
    override val maxSamples get() = (fixedSeconds ?: 30) * ASR_SAMPLE_RATE
    private var funAsrNanoRecognizer: FunAsrNanoRecognizer? = null
    private var parallel = false

    override fun open(files: AsrModelFiles, onHotwordsPrepared: HotwordsPrepared?, initializeVad: () -> Unit) {
        val directory = PickedUriAccess.file(Uri.parse(files.encoderPath))
            ?: throw IllegalArgumentException("无法读取 Fun-ASR-Nano 模型目录")
        require(FunAsrNanoModel.isComplete(directory)) {
            "请重新导入 Fun-ASR-Nano 完整 INT8 组件包"
        }
        val settings = files.settings
        val npu = if (settings.isFunAsrNpuEnabled()) {
            try {
                val file = checkNotNull(PickedUriAccess.file(Uri.parse(settings.getFunAsrNpuPath())))
                val option = checkNotNull(FunAsrNpu.fromFile(file)) { "未找到 NPU 编码器" }
                val context = FunAsrNpuContext(option, option.map(files.context, file))
                FunAsrNanoRecognizer(directory, settings.getSpeechWhisperThreads(), language, hotwords, npu = context)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w(ASR_TAG, "Fun-ASR-Nano NPU 初始化失败，使用 CPU", e)
                null
            } catch (e: LinkageError) {
                Log.w(ASR_TAG, "Fun-ASR-Nano QNN 运行库不可用，使用 CPU", e)
                null
            }
        } else null
        fixedSeconds = if (npu != null) FunAsrNpu.SECONDS else null
        val useParallel = npu == null && settings.isFunAsrNanoParallelRecognitionEnabled()
        val threads = settings.getFunAsrNanoThreads(useParallel)
        val local = npu ?: FunAsrNanoRecognizer(directory, threads, language, hotwords)
        funAsrNanoRecognizer = local
        parallel = useParallel && local.nativeEngine != null
        onHotwordsPrepared?.invoke(local.hotwordUsage, null)
        Log.i(ASR_TAG, "Fun-ASR-Nano NPU=${npu != null} 线程数=$threads 双路并行=$parallel 热词 ${local.hotwordUsage}")
        initializeVad()
    }

    override fun processInputs(
        count: Int,
        isCancelled: () -> Boolean,
        onStart: (Int) -> Unit,
        readInput: (Int) -> RecognitionInput?,
        onResult: (Int, List<SubtitleSegment>) -> Unit,
        retry: ((LongRange) -> String)?,
    ) {
        // retry == null identifies the nested, text-only quick pass.
        if (fixedSeconds != null && retry != null) {
            val local = checkNotNull(funAsrNanoRecognizer)
            return processFunAsrPipeline(
                count, maxSamples, isCancelled, onStart, readInput, onResult,
                prepare = { input, cancelled -> local.prepare(input.audioData, cancelled) },
                decode = { input, prepared -> decodeLane(0, input, isCancelled, retry, prepared) },
            )
        }
        if (parallel && retry != null && !isCancelled()) {
            parallel = funAsrNanoRecognizer?.nativeEngine?.prepareSecondLane() == true
            if (parallel) {
                return FunAsrParallel(maxSamples, isCancelled, retry) { lane, input, cancelled, recover ->
                    decodeLane(lane, input, cancelled, recover)
                }.process(count, onStart, readInput, onResult)
            }
        }
        super.processInputs(count, isCancelled, onStart, readInput, onResult, retry)
    }

    override fun decode(
        input: RecognitionInput,
        isCancelled: () -> Boolean,
        retry: ((LongRange) -> String)?,
    ) = decodeLane(0, input, isCancelled, retry)

    private fun decodeLane(
        lane: Int,
        input: RecognitionInput,
        isCancelled: () -> Boolean,
        retry: ((LongRange) -> String)?,
        prepared: FunAsrNanoRecognizer.Prepared? = null,
    ): List<SubtitleSegment> {
        val audio = input.audioData
        val range = input.bounds
        val start = range.startTimeMs
        val end = range.endTimeMs
        // Only the nested quick pass has no retry callback. The caller aligns its text once.
        val align = tokenTimestamps && retry != null
        fun alignmentFailed(error: Exception) {
            Log.w(ASR_TAG, "Fun-ASR-Nano ${start}..${end}ms CTC 对齐失败，保留整段文本", error)
        }
        fun recover(raw: String): String {
            if (retry == null) return raw
            return FunAsrNanoRecovery.recoverText(raw, retry = {
                if (isCancelled()) throw CancellationException("用户取消")
                Log.w(ASR_TAG, "Fun-ASR-Nano ${start}..${end}ms 检测到异常重复，扩展选区快速转录")
                retry(start..end)
            }, onFailure = { Log.w(ASR_TAG, "快速转录重试失败，保留首轮有效文本", it) })
        }

        val local = checkNotNull(funAsrNanoRecognizer) { "Fun-ASR-Nano 识别器未初始化" }
        val result = local.recognizeLane(
            lane = lane,
            prepared = prepared,
            audio = audio,
            alignTokens = align,
            recoverText = ::recover,
            onAlignmentFailure = ::alignmentFailed,
            isCancelled = isCancelled,
        )
        if (isCancelled()) throw CancellationException("用户取消")
        return FunAsrNanoRecovery.alignOrKeepText(result.text, start, end, ::alignmentFailed) {
            if (result.tokens.isEmpty()) emptyList() else funAsrNanoTokenSegments(result.tokens, start, audio.size)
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
        audioEndTimeMs = audioStartTimeMs + audioSampleCount.toLong() * 1000L / ASR_SAMPLE_RATE,
    ).map { SubtitleSegment(it.startTimeMs, it.endTimeMs, it.text, it.parts) }

    override fun close() {
        val local = funAsrNanoRecognizer ?: return
        funAsrNanoRecognizer = null
        try {
            local.close()
        } catch (error: Exception) {
            Log.w(ASR_TAG, "释放 Fun-ASR-Nano 会话失败", error)
        }
    }
}
