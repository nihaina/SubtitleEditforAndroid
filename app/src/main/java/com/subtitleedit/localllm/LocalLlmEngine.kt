package com.subtitleedit.localllm

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.os.IBinder
import android.os.Process
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import java.io.File
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

/** Client for the single LiteRT-LM service. Model and media IO stay off the UI thread. */
object LocalLlmEngine {
    data class GenerationResult(
        val text: String,
        val reasoning: String,
        val outputTokens: Int,
        val generationMs: Long,
        val firstTokenMs: Long,
        val contextTokens: Int,
    )

    data class LoadResult(
        val loaded: Boolean,
        val memoryBytes: Long = 0L,
        val error: String = "",
        val backend: String = "",
    )

    suspend fun load(
        context: Context,
        modelPath: String,
        contextSize: Int,
        preferGpu: Boolean,
        enableMtp: Boolean = GemmaDefaults.ADAPTIVE_MTP,
        useNpu: Boolean = false,
        temporaryLoad: Boolean = false,
        realtimeSession: IBinder? = null,
        onProgress: (Float) -> Unit = {},
    ): LoadResult = withContext(Dispatchers.IO) {
        require(modelPath.isNotBlank()) { "本地模型路径为空" }
        require(contextSize in GemmaDefaults.MIN_CONTEXT..GemmaDefaults.MAX_CONTEXT)
        val service = service(context)
        val reportProgress = onProgress
        request<LoadResult>(service) { active, finish ->
            val callback = object : ILocalLlmLoadCallback.Stub() {
                override fun onProgress(progress: Float) {
                    if (active()) reportProgress(progress.coerceIn(0f, 1f))
                }

                override fun onComplete(backend: String, memoryBytes: Long, error: String) {
                    finish(Result.success(LoadResult(backend.isNotEmpty(), memoryBytes, error, backend)))
                }
            }
            val gpu = preferGpu && !useNpu
            service.loadModel(modelPath, contextSize, gpu, gpu && enableMtp, useNpu, temporaryLoad, realtimeSession, callback)
        }
    }

    suspend fun loadedBackend(
        context: Context, modelPath: String, contextSize: Int, preferGpu: Boolean,
        enableMtp: Boolean = GemmaDefaults.ADAPTIVE_MTP,
        useNpu: Boolean = false,
    ): String {
        if (!Process.is64Bit() || modelPath.isBlank()) return ""
        return runCatching {
            val gpu = preferGpu && !useNpu
            service(context).loadedBackend(modelPath, contextSize, gpu, gpu && enableMtp, useNpu)
        }.getOrDefault("")
    }

    suspend fun memoryBytes(context: Context): Long =
        runCatching { service(context).memoryBytes() }.getOrDefault(0L)

    suspend fun generate(
        context: Context,
        modelPath: String,
        preferGpu: Boolean,
        contextSize: Int,
        thinkingBudget: Int,
        temperature: Float,
        topP: Float,
        repetitionPenalty: Float,
        thinkingEnabled: Boolean,
        conversation: List<LocalChatMessage>,
        conversationId: String,
        inputs: List<LocalLlmInput>,
        onDelta: (String) -> Unit,
        onReasoningDelta: (String) -> Unit,
        isCancelled: () -> Boolean,
        topK: Int = GemmaDefaults.TOP_K,
        enableMtp: Boolean = GemmaDefaults.ADAPTIVE_MTP,
        summaryMaxTokens: Int = 0,
        measuredHistoryTokens: Int = 0,
        useNpu: Boolean = false,
        temporaryLoad: Boolean = false,
        realtimeSession: IBinder? = null,
    ): GenerationResult = withContext(Dispatchers.IO) {
        require(modelPath.isNotBlank()) { "本地模型路径为空" }
        require(inputs.isNotEmpty()) { "请输入消息或添加图片、音频" }
        require(!useNpu || inputs.all { it is LocalLlmInput.Text }) { "当前 Gemma 4 NPU 模型仅支持文本输入" }
        if (isCancelled()) throw CancellationException("本地生成已取消")
        val service = service(context)
        val prompt = inputs.filterIsInstance<LocalLlmInput.Text>().joinToString("\n") { it.value }
        // The compactor has checked headroom for its bounded request. Trimming it here would
        // discard the very messages it needs and stop it from reusing the existing KV cache.
        val history = if (summaryMaxTokens > 0) {
            conversation
        } else {
            localHistory(conversation, contextSize, prompt, measuredHistoryTokens)
        }
        val temporary = mutableListOf<File>()
        fun stage(bytes: ByteArray, suffix: String): String {
            require(bytes.isNotEmpty()) { "媒体文件为空" }
            val dir = File(context.cacheDir, "litertlm-media").apply { mkdirs() }
            val file = File.createTempFile("part-", suffix, dir)
            temporary += file
            file.writeBytes(bytes)
            return file.absolutePath
        }
        try {
            val parts = inputs.map {
                when (it) {
                    is LocalLlmInput.Text -> "text" to it.value
                    is LocalLlmInput.ImageFile -> "image" to it.absolutePath
                    is LocalLlmInput.AudioFile -> "audio" to it.absolutePath
                    is LocalLlmInput.ImageBytes -> "image" to stage(it.value, ".png")
                    is LocalLlmInput.AudioBytes -> "audio" to stage(it.value, ".wav")
                }
            }
            val visible = StringBuilder()
            val reasoning = StringBuilder()
            request<GenerationResult>(service) { active, finish ->
                val callback = object : ILocalLlmCallback.Stub() {
                    override fun onDelta(text: String, thought: String) {
                        if (!active()) return
                        if (isCancelled()) {
                            finish(Result.failure(CancellationException("本地生成已取消")))
                            return
                        }
                        try {
                            if (thought.isNotEmpty()) {
                                reasoning.append(thought)
                                onReasoningDelta(thought)
                            }
                            if (text.isNotEmpty()) {
                                visible.append(text)
                                onDelta(text)
                            }
                        } catch (error: Throwable) {
                            finish(Result.failure(error))
                        }
                    }

                    override fun onComplete(
                        status: Int, error: String, outputTokens: Int, generationMs: Long, firstTokenMs: Long,
                        contextTokens: Int,
                    ) {
                        if (!active()) return
                        when {
                            status == 2 || isCancelled() -> finish(Result.failure(CancellationException(error)))
                            status != 0 -> finish(Result.failure(IllegalStateException(error)))
                            else -> finish(Result.success(GenerationResult(
                                visible.toString(), reasoning.toString(), outputTokens, generationMs, firstTokenMs, contextTokens,
                            )))
                        }
                    }
                }
                val gpu = preferGpu && !useNpu
                service.generate(
                    modelPath, contextSize, gpu, gpu && enableMtp, useNpu, temporaryLoad, realtimeSession, conversationId,
                    temperature.coerceIn(0f, 2f), topK.coerceIn(GemmaDefaults.MIN_TOP_K, GemmaDefaults.MAX_TOP_K),
                    topP.coerceIn(0f, 1f), repetitionPenalty.coerceIn(1f, 2f),
                    thinkingBudget.coerceIn(0, contextSize), thinkingEnabled,
                    summaryMaxTokens,
                    history.map { it.role }.toTypedArray(), history.map { it.content }.toTypedArray(),
                    parts.map { it.first }.toTypedArray(), parts.map { it.second }.toTypedArray(), callback,
                )
            }
        } finally {
            temporary.forEach { it.delete() }
        }
    }

    internal fun unloadRealtime(session: IBinder) {
        val binder = synchronized(connectionLock) { connectedBinder } ?: return
        runCatching { ILocalLlmService.Stub.asInterface(binder).unloadRealtime(session) }
    }

    internal suspend fun unloadTemporary() = withContext(Dispatchers.IO) {
        // Never bind or start a model service just to release a stale timer.
        val binder = synchronized(connectionLock) { connectedBinder } ?: return@withContext
        runCatching { ILocalLlmService.Stub.asInterface(binder).unloadTemporary() }
        Unit
    }

    suspend fun unload() {
        if (!Process.is64Bit()) return
        withContext(Dispatchers.IO) {
            val binder = synchronized(connectionLock) { connectedBinder } ?: return@withContext
            runCatching { ILocalLlmService.Stub.asInterface(binder).unload() }
        }
    }

    /** Handle cancellation even if it arrives before Binder returns the request id. */
    private suspend fun <T> request(
        service: ILocalLlmService,
        start: (active: () -> Boolean, finish: (Result<T>) -> Unit) -> Int,
    ): T = suspendCancellableCoroutine { continuation ->
        val id = AtomicInteger()
        val completed = AtomicBoolean()
        val stopped = AtomicBoolean()
        fun stop() {
            stopped.set(true)
            id.get().takeIf { it > 0 }?.let { runCatching { service.cancel(it) } }
        }
        val registration = pendingRequests.register(service.asBinder()) { error ->
            if (completed.compareAndSet(false, true)) continuation.resumeWith(Result.failure(error))
        }
        continuation.invokeOnCancellation {
            if (completed.compareAndSet(false, true)) {
                registration.close()
                stop()
            }
        }
        if (completed.get()) return@suspendCancellableCoroutine
        fun finish(result: Result<T>) {
            if (!completed.compareAndSet(false, true)) return
            registration.close()
            if (result.isFailure) stop()
            continuation.resumeWith(result)
        }
        try {
            id.set(start({ !completed.get() && continuation.isActive }, ::finish))
            if (stopped.get()) stop()
        } catch (error: Throwable) {
            finish(Result.failure(error))
        }
    }

    private suspend fun service(context: Context): ILocalLlmService {
        check(Process.is64Bit()) { "本地 Gemma 4 需要 64 位运行环境" }
        val appContext = context.applicationContext
        val deferred: CompletableDeferred<ILocalLlmService>
        var shouldBind = false
        synchronized(connectionLock) {
            val existing = serviceDeferred
            if (existing != null) deferred = existing
            else {
                deferred = CompletableDeferred()
                serviceDeferred = deferred
                shouldBind = true
            }
        }
        if (shouldBind) {
            val bound = appContext.bindService(
                Intent(appContext, LocalLlmService::class.java),
                connection,
                Context.BIND_AUTO_CREATE,
            )
            if (!bound) {
                synchronized(connectionLock) { if (serviceDeferred === deferred) serviceDeferred = null }
                deferred.completeExceptionally(IllegalStateException("无法连接本地 LiteRT-LM 服务"))
            }
        }
        return deferred.await()
    }

    private val connectionLock = Any()
    private val pendingRequests = ServiceRequestRegistry()
    private var connectedBinder: IBinder? = null
    private var serviceDeferred: CompletableDeferred<ILocalLlmService>? = null
    private val connection = object : android.content.ServiceConnection {
        override fun onServiceConnected(name: ComponentName, binder: IBinder) {
            synchronized(connectionLock) {
                connectedBinder = binder
                pendingRequests.connected(binder)
                serviceDeferred?.complete(ILocalLlmService.Stub.asInterface(binder))
            }
        }

        override fun onServiceDisconnected(name: ComponentName) {
            val error = IllegalStateException("本地 LiteRT-LM 服务已断开")
            val binder = synchronized(connectionLock) {
                serviceDeferred?.completeExceptionally(error)
                serviceDeferred = null
                connectedBinder.also { connectedBinder = null }
            }
            pendingRequests.disconnected(binder, error)
        }

        override fun onBindingDied(name: ComponentName) = onServiceDisconnected(name)
        override fun onNullBinding(name: ComponentName) = onServiceDisconnected(name)
    }
}
