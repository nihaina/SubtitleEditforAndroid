package com.subtitleedit.localllm

import android.app.Service
import android.content.Intent
import android.os.Debug
import android.os.IBinder
import android.util.Log
import com.google.ai.edge.litertlm.Backend
import com.google.ai.edge.litertlm.Content
import com.google.ai.edge.litertlm.Contents
import com.google.ai.edge.litertlm.Conversation
import com.google.ai.edge.litertlm.ConversationConfig
import com.google.ai.edge.litertlm.Engine
import com.google.ai.edge.litertlm.EngineConfig
import com.google.ai.edge.litertlm.ExperimentalApi
import com.google.ai.edge.litertlm.ExperimentalFlags
import com.google.ai.edge.litertlm.Message
import com.google.ai.edge.litertlm.MessageCallback
import com.google.ai.edge.litertlm.Modality
import com.google.ai.edge.litertlm.ModelInfo
import com.google.ai.edge.litertlm.RepetitionPenaltyConfig
import com.google.ai.edge.litertlm.SamplerConfig
import com.google.ai.edge.litertlm.SpeculativeDecodingConfig
import com.google.ai.edge.litertlm.SpeculativeDecodingMode
import com.google.ai.edge.litertlm.ThinkingConfig
import com.subtitleedit.util.QnnRuntimeAvailability
import java.io.File
import java.util.concurrent.CancellationException
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger

/** The :litertlm process owns one engine and at most one KV cache, including during cancellation. */
class LocalLlmService : Service() {
    private val executor = Executors.newSingleThreadExecutor { Thread(it, "litertlm-generation") }
    private val requests = ConcurrentHashMap<Int, Request>()
    private val nextId = AtomicInteger()
    @Volatile private var resident: Resident? = null
    // Accessed only by the executor. Different clients never share a conversation.
    private var previous: Turn? = null

    private data class Model(
        val key: String, val contextSize: Int, val preferGpu: Boolean, val enableMtp: Boolean, val useNpu: Boolean,
    )

    private data class Accelerator(val backend: Backend, val mtp: Boolean = false) {
        val label get() = if (mtp) "GPU + MTP" else backend.name.uppercase()
    }

    private class Resident(
        val model: Model,
        val file: LiteRtModelFileResolver.ModelFile,
        val engine: Engine,
        val accelerator: Accelerator,
        var temporary: Boolean = false,
    ) {
        var realtimeSession: IBinder? = null
            private set

        // Only the generation executor changes ownership. Quick translations borrow a resident model.
        fun claim(temporaryLoad: Boolean, session: IBinder?) {
            if (temporaryLoad) return
            temporary = false
            realtimeSession = session
        }
    }
    private data class Turn(
        val owner: String,
        val messages: List<LocalChatMessage>,
        val conversation: Conversation,
        val tokens: Int,
        val thinking: Boolean,
        val hasMedia: Boolean,
    )

    private val binder = object : ILocalLlmService.Stub() {
        override fun loadModel(
            modelKey: String, contextSize: Int, preferGpu: Boolean, enableMtp: Boolean, useNpu: Boolean,
            temporaryLoad: Boolean, realtimeSession: IBinder?, callback: ILocalLlmLoadCallback,
        ): Int = submit { request ->
            try {
                val model = Model(modelKey, contextSize, preferGpu, enableMtp, useNpu)
                request.checkActive()
                if (resident?.model != model) {
                    release()
                    callback.onProgress(0.01f)
                    val loaded = load(model, request, callback)
                    loaded.temporary = temporaryLoad
                    resident = loaded
                    if (request.cancelled) {
                        release()
                        throw CancellationException()
                    }
                }
                resident?.claim(temporaryLoad, realtimeSession)
                callback.onProgress(1f)
                callback.onComplete(checkNotNull(resident).accelerator.label, memoryBytes(), "")
            } catch (error: Throwable) {
                if (!request.cancelled) Log.e(TAG, "Model load failed", error)
                runCatching { callback.onComplete("", 0L, error.message ?: "模型加载已取消") }
            }
        }

        override fun loadedBackend(
            modelKey: String, contextSize: Int, preferGpu: Boolean, enableMtp: Boolean, useNpu: Boolean,
        ): String = resident?.takeIf {
            it.model == Model(modelKey, contextSize, preferGpu, enableMtp, useNpu)
        }?.accelerator?.label.orEmpty()

        override fun memoryBytes(): Long =
            Debug.MemoryInfo().also { Debug.getMemoryInfo(it) }.totalPss * 1024L

        override fun generate(
            modelKey: String, contextSize: Int, preferGpu: Boolean, enableMtp: Boolean, useNpu: Boolean,
            temporaryLoad: Boolean, realtimeSession: IBinder?, conversationId: String,
            temperature: Float, topK: Int, topP: Float, repetitionPenalty: Float, thinkingBudget: Int,
            thinkingEnabled: Boolean, summaryMaxTokens: Int, roles: Array<String>, contents: Array<String>,
            inputTypes: Array<String>, inputValues: Array<String>, callback: ILocalLlmCallback,
        ): Int = submit { request ->
            try {
                request.checkActive()
                val loaded = resident
                check(loaded != null && loaded.model == Model(modelKey, contextSize, preferGpu, enableMtp, useNpu)) {
                    "本地模型未加载或配置已更改，请先在 AI 设置中点击“加载”"
                }
                loaded.claim(temporaryLoad, realtimeSession)
                require(roles.size == contents.size && inputTypes.size == inputValues.size && inputTypes.isNotEmpty())
                val history = roles.indices.map { LocalChatMessage(roles[it], contents[it]) }
                val inputs = inputTypes.indices.map { index ->
                    val value = inputValues[index]
                    when (inputTypes[index]) {
                        "text" -> Content.Text(value)
                        "image" -> Content.ImageFile(value)
                        // Gallery sends normalized WAV data as AudioBytes. Reading the
                        // app-private temporary WAV here avoids AudioFile path handling
                        // differences across the isolated service process.
                        "audio" -> Content.AudioBytes(File(value).readBytes())
                        else -> error("不支持的多模态输入")
                    }
                }
                val config = ConversationConfig(
                    systemInstruction = history.filter { it.role == "system" }.joinToString("\n") { it.content }
                        .takeIf { it.isNotBlank() }?.let { Contents.of(Content.Text(it)) },
                    initialMessages = history.filterNot { it.role == "system" }.map {
                        val text = Contents.of(Content.Text(it.content))
                        if (it.role == "assistant") Message.model(text) else Message.user(text)
                    },
                    samplerConfig = SamplerConfig(
                        topK = topK, topP = topP.toDouble(), temperature = temperature.toDouble(),
                    ),
                    thinkingConfig = ThinkingConfig(thinkingEnabled, if (thinkingEnabled) thinkingBudget else -1),
                )
                generateTurn(
                    loaded, conversationId, history, inputs, config, repetitionPenalty, summaryMaxTokens, request, callback,
                )
            } catch (error: Throwable) {
                if (!request.cancelled) Log.e(TAG, "Generation failed", error)
                runCatching {
                    callback.onComplete(
                        if (request.cancelled) 2 else 1,
                        error.message ?: "本地生成已取消", 0, 0L, -1L, 0,
                    )
                }
            }
        }

        override fun cancel(requestId: Int) { requests[requestId]?.cancel() }

        override fun unloadRealtime(realtimeSession: IBinder) {
            executor.execute { if (resident?.realtimeSession == realtimeSession) release() }
        }

        override fun unloadTemporary() {
            // Check ownership on the same queue as load/generate. Never cancel other clients.
            executor.submit { if (resident?.temporary == true) release() }.get()
        }

        override fun unload() {
            requests.values.forEach { it.cancel() }
            // Clients call this on IO and may immediately remove a cached model or reload it.
            executor.submit { release() }.get()
        }
    }

    private fun submit(block: (Request) -> Unit): Int {
        val id = nextId.incrementAndGet()
        val request = Request()
        requests[id] = request
        executor.execute {
            try { block(request) } finally { requests.remove(id) }
        }
        return id
    }

    override fun onBind(intent: Intent): IBinder = binder

    override fun onDestroy() {
        requests.values.forEach { it.cancel() }
        executor.execute { release() }
        executor.shutdown()
        super.onDestroy()
    }

    private fun release() {
        val loaded = resident
        resident = null
        runCatching { previous?.conversation?.close() }
        previous = null
        runCatching { loaded?.engine?.close() }
        runCatching { loaded?.file?.close() }
    }

    @OptIn(ExperimentalApi::class)
    private fun load(model: Model, request: Request, callback: ILocalLlmLoadCallback): Resident {
        val npu = if (model.useNpu) {
            val dir = File(applicationInfo.nativeLibraryDir)
            check(QnnRuntimeAvailability.hasCompleteRuntime(dir) && File(dir, "libLiteRtDispatch_Qualcomm.so").isFile) {
                "Gemma 4 NPU 需要安装 arm64 QNN 版"
            }
            Backend.NPU(nativeLibraryDir = dir.absolutePath)
        } else null
        val cache = File(cacheDir, "litertlm").apply { mkdirs() }
        var lastError: Throwable? = null
        var progress = 0
        fun report(percent: Int) {
            request.checkActive()
            if (percent > progress) {
                progress = percent
                callback.onProgress(percent / 100f)
            }
        }
        for (allowDirect in listOf(true, false)) {
            request.checkActive()
            val file = LiteRtModelFileResolver.resolve(this, model.key, allowDirect) { fraction ->
                report(30 + (fraction * 45).toInt())
            }
            var retained = false
            try {
                // Imported files can be replaced outside the app. Verify the actual
                // descriptor before passing compiled bytecode to the vendor driver.
                val npuEntry = if (npu != null) {
                    val source = File(file.path)
                    val chip = GemmaNpuModels.deviceSoc()
                    val entry = requireNotNull(GemmaNpuModels.bySize(source.length(), chip)) {
                        "无法识别该 NPU 模型，请使用一键导入中的对应机型版本"
                    }
                    GemmaNpuModels.requireCompatible(entry, chip)
                    require(model.contextSize <= entry.maxTokens) { "该模型最多支持 ${entry.maxTokens} tokens" }
                    val start = progress
                    val end = if (file.direct) 25 else 90
                    require(entry.matches(source) { bytes ->
                        report(start + (bytes * (end - start) / entry.option.minimumSizeBytes).toInt())
                    }) { "NPU 模型校验失败，请重新导入匹配当前设备的文件" }
                    entry
                } else null
                val useMtp = try {
                    ModelInfo.from(file.path).use { info ->
                        val modes = info.inputModalities()
                        if (npuEntry != null) {
                            require(info is ModelInfo.Llm && modes.text) { "请选择 Gemma 4 NPU 文本模型" }
                            val soc = info.socName(Modality.TEXT)?.let(GemmaNpuModels::socId)
                            require(soc == null || soc == npuEntry.compiledSoc) { "NPU 模型的目标芯片不匹配" }
                            return@use false
                        }
                        require(info is ModelInfo.Llm && modes.text && modes.vision && modes.audio) {
                            "请选择支持图片和音频的 Gemma 4 E2B 或 E4B 模型"
                        }
                        model.preferGpu && model.enableMtp && runCatching {
                            info.hasSpeculativeDecodingSupport()
                        }.onFailure { Log.w(TAG, "MTP metadata unavailable, using plain GPU", it) }
                            .getOrDefault(false)
                    }
                } catch (error: Exception) {
                    if (!file.direct || error is IllegalArgumentException) throw error
                    lastError = error
                    continue
                }
                val accelerators = if (npu != null) listOf(Accelerator(npu)) else buildList {
                    // A rejected drafter must not force the entire model to CPU.
                    if (useMtp) add(Accelerator(Backend.GPU(), mtp = true))
                    if (model.preferGpu) add(Accelerator(Backend.GPU()))
                    add(Accelerator(Backend.CPU()))
                }
                for ((index, accelerator) in accelerators.withIndex()) {
                    val backend = accelerator.backend
                    report((if (file.direct) 5 else 76) + index * 6)
                    val candidate = Engine(
                        EngineConfig(
                            modelPath = file.path,
                            backend = backend,
                            visionBackend = if (model.useNpu) null else backend,
                            audioBackend = if (model.useNpu) null else Backend.CPU(),
                            maxNumTokens = model.contextSize,
                            cacheDir = cache.absolutePath,
                            speculativeDecodingConfig = if (accelerator.mtp) {
                                SpeculativeDecodingConfig(mode = SpeculativeDecodingMode.ADAPTIVE)
                            } else null,
                        )
                    )
                    try {
                        // With MTP a single stream event can represent several tokens.
                        ExperimentalFlags.enableBenchmark = true
                        candidate.initialize()
                        request.checkActive()
                        if (file.direct) {
                            LiteRtModelFileResolver.clearCopies(this)
                        }
                        Log.i(TAG, "Loaded ${accelerator.label}, procfs=${file.direct}, context=${model.contextSize}")
                        retained = true
                        return Resident(model, file, candidate, accelerator)
                    } catch (error: Throwable) {
                        runCatching { candidate.close() }
                        request.checkActive()
                        lastError = error
                        Log.w(TAG, "Load failed: ${accelerator.label}, procfs=${file.direct}", error)
                    } finally {
                        ExperimentalFlags.enableBenchmark = false
                    }
                }
                if (!file.direct) break
                Log.i(TAG, "procfs unavailable, falling back to a private model copy")
            } finally {
                if (!retained) file.close()
            }
        }
        throw lastError ?: IllegalStateException("无法初始化 Gemma 4")
    }

    @OptIn(ExperimentalApi::class)
    private fun generateTurn(
        loaded: Resident,
        owner: String,
        history: List<LocalChatMessage>,
        inputs: List<Content>,
        config: ConversationConfig,
        penalty: Float,
        summaryMaxTokens: Int,
        request: Request,
        callback: ILocalLlmCallback,
    ) {
        val start = System.nanoTime()
        val prior = previous
        previous = null
        val summarizing = summaryMaxTokens > 0
        val prompt = inputs.filterIsInstance<Content.Text>().joinToString("\n") { it.text }
        val cached = prior?.takeIf {
            owner.isNotBlank() && it.owner == owner && it.messages == history && when {
                // Gemma may keep thinking on a warm conversation despite the per-turn
                // override. Rebuild with thinking off unless the cache holds original media.
                summarizing -> !it.thinking || it.hasMedia
                // Media and hidden reasoning can fill the cache even when all text fits.
                else -> it.tokens <= localHistoryBudget(loaded.model.contextSize, prompt)
            }
        }
        val conversation = if (cached != null) {
            cached.conversation
        } else {
            prior?.conversation?.close()
            loaded.engine.createConversation(config)
        }
        try {
            val stream = Stream(request, callback)
            request.start(conversation) {
                conversation.sendMessageStream(
                    Contents.of(inputs), stream,
                    repetitionPenaltyConfig = penalty.takeIf { it > 1f }?.let { RepetitionPenaltyConfig(it) },
                    // Ordinary turns use the remaining context. Only compaction needs a separate cap.
                    maxOutputToken = if (summarizing) summaryMaxTokens else null,
                    thinkingConfig = config.thinkingConfig,
                )
            }
            // sendMessageStream schedules native work and returns immediately. Keep the executor
            // occupied until the terminal callback, and never close on a JNI callback thread.
            stream.awaitEnd()
            request.detach()
            request.checkActive()
            val elapsed = (stream.finishedAt - start) / 1_000_000L
            // A one-chunk answer has no measurable inter-token interval.
            val firstTokenMs = if (stream.chunks > 1) (stream.firstAt - start) / 1_000_000L else elapsed
            val tokens = runCatching { conversation.getBenchmarkInfo().lastDecodeTokenCount }
                .getOrNull()?.takeIf { it > 0 } ?: if (loaded.accelerator.mtp) 0 else stream.chunks
            check(!stream.exhausted) { "本地模型上下文不足，请减少输入或增大上下文窗口" }
            var contextTokens = 0
            // A summary is the last request on the old conversation. Close it before the
            // next queued request creates a fresh conversation from the compacted messages.
            if (!summarizing && owner.isNotBlank()) {
                contextTokens = runCatching { conversation.getTokenCount() }.getOrDefault(0)
                val updated = history + LocalChatMessage("user", prompt) + LocalChatMessage("assistant", stream.text.toString())
                previous = Turn(
                    owner, updated, conversation, contextTokens,
                    thinking = config.thinkingConfig?.enableThinking == true,
                    hasMedia = cached?.hasMedia == true || inputs.any { it !is Content.Text },
                )
            }
            callback.onComplete(0, "", tokens, elapsed, firstTokenMs, contextTokens)
        } finally {
            request.detach()
            if (previous == null) runCatching { conversation.close() }
        }
    }

    private class Stream(
        private val request: Request, private val callback: ILocalLlmCallback,
    ) : MessageCallback {
        private val done = CountDownLatch(1)
        private var failure: Throwable? = null
        val text = StringBuilder()
        var chunks = 0
        var firstAt = 0L
        var finishedAt = 0L
        var exhausted = false

        override fun onMessage(message: Message) {
            if (request.cancelled) return
            if (message.finishReason == "max_tokens") exhausted = true
            val thought = message.channels["thought"].orEmpty()
            val visible = message.toString()
            if (thought.isEmpty() && visible.isEmpty()) return
            if (chunks == 0) firstAt = System.nanoTime()
            chunks++
            text.append(visible)
            runCatching { callback.onDelta(visible, thought) }.onFailure { failure = it }
        }

        override fun onDone() {
            finishedAt = System.nanoTime()
            done.countDown()
        }

        override fun onError(throwable: Throwable) {
            failure = throwable
            done.countDown()
        }

        fun awaitEnd() {
            done.await()
            failure?.let { throw it }
        }
    }

    /** cancelProcess and native deletion must never race. */
    private class Request {
        @Volatile var cancelled = false
            private set
        private var active: Conversation? = null

        fun checkActive() { if (cancelled) throw CancellationException("本地任务已取消") }

        @Synchronized fun start(conversation: Conversation, send: () -> Unit) {
            checkActive()
            active = conversation
            send()
        }

        @Synchronized fun detach() { active = null }

        @Synchronized fun cancel() {
            cancelled = true
            runCatching { active?.cancelProcess() }
        }
    }

    private companion object {
        const val TAG = "LocalLlmService"
    }
}
