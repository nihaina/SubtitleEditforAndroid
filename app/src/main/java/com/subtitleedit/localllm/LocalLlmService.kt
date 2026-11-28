package com.subtitleedit.localllm

import android.app.Service
import android.content.Intent
import android.os.Debug
import android.os.IBinder
import android.os.ParcelFileDescriptor
import android.util.Log
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.locks.ReentrantReadWriteLock
import kotlin.concurrent.withLock

/**
 * Owns the native model and its generation contexts. It is intentionally a
 * bound service in the dedicated :llama process; the JNI boundary and opaque
 * handle keep native model failures isolated from the editor UI process.
 */
class LocalLlmService : Service() {
    private val executor: ExecutorService = Executors.newSingleThreadExecutor { runnable ->
        Thread(runnable, "local-llm-generation").apply { isDaemon = true }
    }
    private val parallelExecutor = Executors.newCachedThreadPool { runnable ->
        Thread(runnable, "parallel-local-llm-generation").apply { isDaemon = true }
    }
    private val parallelSessions = ConcurrentHashMap<String, InferenceSession>()
    private val requests = ConcurrentHashMap<Int, GenerationRequest>()
    private val nextRequestId = AtomicInteger(1)
    private val modelLock = ReentrantReadWriteLock(true)
    @Volatile private var modelHandle = 0L
    @Volatile private var modelKey: String? = null
    @Volatile private var modelRepackEnabled = false
    private var modelFd: ParcelFileDescriptor? = null

    private val binder = object : ILocalLlmService.Stub() {
        override fun loadModel(
            requestedModelKey: String,
            modelPath: String,
            modelFd: ParcelFileDescriptor?,
            repackEnabled: Boolean,
            callback: ILocalLlmLoadCallback,
        ): Int {
            val loadId = nextRequestId.getAndIncrement().coerceAtLeast(1)
            executor.execute {
                try {
                    val backendDirectory = LocalLlmBackendStager.resolve(this@LocalLlmService)
                    modelLock.writeLock().withLock {
                        if (
                            modelHandle != 0L &&
                            modelKey == requestedModelKey &&
                            modelRepackEnabled == repackEnabled
                        ) {
                            // The descriptor is a binder-owned copy. The resident
                            // descriptor remains held by the first successful load.
                            modelFd?.close()
                            reportLoadProgress(callback, 1f)
                            reportLoadComplete(callback, 0, memoryBytesLocked(), "")
                            return@withLock
                        }

                        unloadModelLocked()
                        val loadPath = if (modelFd != null) {
                            "/proc/self/fd/${modelFd.fd}"
                        } else {
                            modelPath
                        }
                        if (loadPath.isBlank()) {
                            error("本地模型路径为空")
                        }

                        val handle = LocalLlmNative.loadModelWithProgress(
                            loadPath,
                            disableRepack = !repackEnabled,
                            backendDirectory = backendDirectory,
                            callback = object : LocalLlmNative.LoadCallback {
                                override fun onProgress(progress: Float) {
                                    reportLoadProgress(callback, progress)
                                }
                            },
                        )
                        if (handle == 0L) {
                            error("llama.cpp 无法加载模型")
                        }
                        modelHandle = handle
                        modelKey = requestedModelKey
                        modelRepackEnabled = repackEnabled
                        this@LocalLlmService.modelFd = modelFd
                        reportLoadProgress(callback, 1f)
                        reportLoadComplete(callback, 0, memoryBytesLocked(), "")
                    }
                } catch (t: Throwable) {
                    modelFd?.close()
                    Log.e(TAG, "Failed to load local model", t)
                    reportLoadComplete(callback, 1, 0L, t.message ?: "无法加载本地模型")
                }
            }
            return loadId
        }

        override fun generate(
            requestedModelKey: String,
            modelPath: String,
            modelFd: ParcelFileDescriptor?,
            repackEnabled: Boolean,
            contextSize: Int,
            temperature: Float,
            topP: Float,
            repetitionPenalty: Float,
            thinkingBudget: Int,
            roles: Array<String>,
            contents: Array<String>,
            thinkingEnabled: Boolean,
            parallelSessionKey: String,
            callback: ILocalLlmCallback,
        ): Int {
            if (roles.size != contents.size || roles.isEmpty()) {
                modelFd?.close()
                return 0
            }

            // Loading is explicitly controlled from AI settings. Generation only
            // uses a model that is already resident and matches its configuration.
            modelFd?.close()
            val ownerHandle = modelHandle
            if (ownerHandle == 0L || modelKey != requestedModelKey || modelRepackEnabled != repackEnabled) {
                reportGenerationError(callback, "本地模型未加载，请先在 AI 设置中点击“加载”")
                return 0
            }

            val session = parallelSessionKey.takeIf { it.isNotEmpty() }?.let { key ->
                parallelSessions.computeIfAbsent(key) { InferenceSession() }
            }
            val requestId = nextRequestId.getAndIncrement().coerceAtLeast(1)
            val request = GenerationRequest()
            requests[requestId] = request
            val generationExecutor = if (session == null) executor else parallelExecutor
            generationExecutor.execute {
                try {
                    modelLock.readLock().withLock {
                        check(modelHandle == ownerHandle && modelKey == requestedModelKey &&
                            modelRepackEnabled == repackEnabled) {
                            "本地模型已被另一请求替换"
                        }
                        fun generate(handle: Long) {
                            check(handle != 0L) { "无法创建本地模型上下文" }
                            if (!request.start(handle)) return
                            try {
                                val status = LocalLlmNative.generate(
                                    handle = handle,
                                    contextSize = contextSize.coerceIn(MIN_CONTEXT, MAX_CONTEXT),
                                    temperature = temperature.coerceIn(0f, 2f),
                                    topP = topP.coerceIn(0f, 1f),
                                    repetitionPenalty = repetitionPenalty.coerceIn(1f, 2f),
                                    thinkingBudget = thinkingBudget.coerceIn(64, contextSize.coerceIn(MIN_CONTEXT, MAX_CONTEXT)),
                                    roles = roles,
                                    contents = contents,
                                    thinkingEnabled = thinkingEnabled,
                                    callback = object : LocalLlmNative.Callback {
                                        override fun onDelta(text: String) {
                                            try {
                                                callback.onDelta(text)
                                            } catch (_: Throwable) {
                                                request.cancel()
                                            }
                                        }

                                        override fun onComplete(
                                            status: Int,
                                            response: String,
                                            error: String,
                                            outputTokens: Int,
                                            generationMs: Long,
                                        ) {
                                            runCatching {
                                                callback.onComplete(status, response, error, outputTokens, generationMs)
                                            }
                                        }
                                    },
                                )
                                check(status == 0) { "本地模型生成失败" }
                            } finally {
                                request.finish()
                            }
                        }

                        if (session == null) {
                            generate(ownerHandle)
                        } else synchronized(session) {
                            if (!session.released && !request.cancelled) {
                                if (session.handle == 0L) session.handle = LocalLlmNative.createSession(ownerHandle)
                                generate(session.handle)
                            }
                        }
                    }
                } catch (t: Throwable) {
                    Log.e(TAG, "Local generation failed", t)
                    reportGenerationError(callback, t.message ?: "本地模型生成失败")
                } finally {
                    requests.remove(requestId)
                }
            }
            return requestId
        }

        override fun cancel(requestId: Int) {
            requests[requestId]?.cancel()
        }

        override fun releaseSession(sessionKey: String) {
            val session = parallelSessions[sessionKey] ?: return
            session.released = true
            parallelExecutor.execute {
                modelLock.readLock().withLock {
                    synchronized(session) {
                        if (parallelSessions.remove(sessionKey, session)) session.close()
                    }
                }
            }
        }

        override fun isModelLoaded(requestedModelKey: String, repackEnabled: Boolean): Boolean =
            modelHandle != 0L && modelKey == requestedModelKey && modelRepackEnabled == repackEnabled

        override fun memoryBytes(): Long = memoryBytesLocked()

        override fun unload() {
            executor.execute { unloadModel() }
        }
    }

    override fun onBind(intent: Intent): IBinder = binder

    override fun onDestroy() {
        requests.values.forEach { it.cancel() }
        executor.shutdownNow()
        parallelExecutor.shutdownNow()
        unloadModel()
        super.onDestroy()
    }

    private fun unloadModel() = modelLock.writeLock().withLock { unloadModelLocked() }

    private fun unloadModelLocked() {
        parallelSessions.values.forEach { it.close() }
        parallelSessions.clear()
        if (modelHandle != 0L) {
            runCatching { LocalLlmNative.unloadModel(modelHandle) }
        }
        modelHandle = 0L
        modelKey = null
        modelRepackEnabled = false
        modelFd?.close()
        modelFd = null
    }

    private class InferenceSession {
        @Volatile var released = false
        var handle = 0L

        fun close() {
            released = true
            if (handle != 0L) LocalLlmNative.unloadModel(handle)
            handle = 0L
        }
    }

    private class GenerationRequest {
        @Volatile var cancelled = false
            private set
        private var handle = 0L

        @Synchronized fun start(handle: Long): Boolean {
            if (cancelled) return false
            LocalLlmNative.resetCancellation(handle)
            this.handle = handle
            return true
        }

        @Synchronized fun finish() {
            handle = 0L
        }

        @Synchronized fun cancel() {
            cancelled = true
            if (handle != 0L) LocalLlmNative.cancel(handle)
        }
    }

    private fun reportGenerationError(callback: ILocalLlmCallback, error: String) {
        runCatching { callback.onComplete(1, "", error, 0, 0L) }
    }

    private fun memoryBytesLocked(): Long {
        val memoryInfo = Debug.MemoryInfo()
        Debug.getMemoryInfo(memoryInfo)
        return memoryInfo.totalPss.toLong() * 1024L
    }

    private fun reportLoadProgress(callback: ILocalLlmLoadCallback, progress: Float) {
        runCatching { callback.onProgress(progress.coerceIn(0f, 1f)) }
    }

    private fun reportLoadComplete(
        callback: ILocalLlmLoadCallback,
        status: Int,
        memoryBytes: Long,
        error: String,
    ) {
        runCatching { callback.onComplete(status, memoryBytes, error) }
    }

    companion object {
        private const val TAG = "LocalLlmService"
        private const val MIN_CONTEXT = 1024
        private const val MAX_CONTEXT = 32768
    }
}
