package com.subtitleedit.util

import java.util.concurrent.atomic.AtomicBoolean
import kotlin.coroutines.AbstractCoroutineContextElement
import kotlin.coroutines.CoroutineContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/** Shared only by the successive attempts of one prompt, never by later chat turns. */
internal class AiNoOutputRetryProgress : AbstractCoroutineContextElement(Key) {
    companion object Key : CoroutineContext.Key<AiNoOutputRetryProgress>
    var apiRequest: AiApiKeys.Request? = null

    // A null timestamp suspends the idle timer during a scheduled retry delay.
    @Volatile var lastActivityNanos: Long? = null
}

internal class AiNoOutputTimeoutException(
    message: String = "AI 连续等待 3 分钟无推理或输出，翻译失败"
) : AiRequestFailedException(message)

internal suspend fun <T> retryAiRequestWhenNoOutput(
    idleTimeoutMs: Long = 3 * 60 * 1_000L,
    maxRetries: Int? = null,
    isCancelled: () -> Boolean = { false },
    onTimeout: () -> Unit,
    onRetry: suspend (Int) -> Unit = {},
    request: suspend (onOutput: () -> Unit, isTimedOut: () -> Boolean) -> T
): T {
    require(idleTimeoutMs > 0) { "无输出超时时间必须大于 0" }
    require(maxRetries == null || maxRetries >= 0) { "无输出重试次数不能小于 0" }

    val progress = AiNoOutputRetryProgress()
    try {
        return progress.runWithWatchdog(idleTimeoutMs, maxRetries, isCancelled, onTimeout, onRetry, request)
    } finally {
        progress.apiRequest?.close()
    }
}

private suspend fun <T> AiNoOutputRetryProgress.runWithWatchdog(
    idleTimeoutMs: Long,
    maxRetries: Int?,
    isCancelled: () -> Boolean,
    onTimeout: () -> Unit,
    onRetry: suspend (Int) -> Unit,
    request: suspend (onOutput: () -> Unit, isTimedOut: () -> Boolean) -> T
): T {
    var retries = 0
    while (true) {
        if (isCancelled()) throw CancellationException("AI 请求已取消")
        val timedOut = AtomicBoolean(false)
        lastActivityNanos = System.nanoTime()
        try {
            return coroutineScope {
                val requestTask = async(this@runWithWatchdog) {
                    request(
                        { lastActivityNanos = System.nanoTime() },
                        timedOut::get
                    )
                }
                val watchdog = launch {
                    while (requestTask.isActive) {
                        if (isCancelled()) return@launch
                        val elapsedMs = lastActivityNanos?.let { (System.nanoTime() - it) / 1_000_000L } ?: 0L
                        val remainingMs = idleTimeoutMs - elapsedMs
                        if (remainingMs <= 0L) {
                            if (requestTask.isActive && timedOut.compareAndSet(false, true)) {
                                runCatching(onTimeout)
                                requestTask.cancel(CancellationException("AI 请求 3 分钟无输出"))
                            }
                            return@launch
                        }
                        delay(remainingMs.coerceAtMost(1_000L))
                    }
                }
                try {
                    val result = requestTask.await()
                    if (timedOut.get()) throw NoOutputAttemptTimedOut()
                    result
                } catch (error: CancellationException) {
                    if (timedOut.get()) throw NoOutputAttemptTimedOut()
                    throw error
                } finally {
                    watchdog.cancelAndJoin()
                }
            }
        } catch (_: NoOutputAttemptTimedOut) {
            if (isCancelled()) throw CancellationException("AI 请求已取消")
            // Only local generation lacks a per-key retry policy.
            val api = apiRequest
            if (api != null) {
                if (maxRetries != null && api.retries >= maxRetries) throw AiNoOutputTimeoutException()
                retries = api.retry(AiNoOutputTimeoutException())
            } else {
                if (retries >= (maxRetries ?: AI_DEFAULT_RETRY_COUNT)) throw AiNoOutputTimeoutException()
                retries++
            }
            onRetry(retries)
        }
    }
}

private class NoOutputAttemptTimedOut : Exception()
