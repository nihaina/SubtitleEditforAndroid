package com.subtitleedit.util

import java.io.IOException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import okhttp3.OkHttpClient

internal const val AI_API_MAX_RETRIES = 3

data class AiApiKey(val key: String, val weight: Int = 1) {
    init {
        require(weight > 0)
    }

    override fun toString() = "AiApiKey(weight=$weight)"
}

/** A snapshot of one platform's credentials. Only its position is shared between sessions. */
class AiApiKeys internal constructor(
    keys: List<AiApiKey>,
    private val cursor: Cursor = Cursor()
) {
    internal constructor(keys: Collection<String>) : this(keys.map(::AiApiKey))

    val entries = normalize(keys)
    val values = entries.map { it.key }
    val multiple: Boolean get() = values.size > 1

    internal class Cursor {
        var index = 0
        var used = 0
    }

    /** Per-request progress survives backoff and the subtitle no-output watchdog. */
    internal class Turn(val index: Int, val retriesOnKey: Int = 0, val retry: Int = 0)

    /** Reading settings or preparing a conversation must not consume a turn. */
    internal fun takeTurn(previous: Turn? = null): Turn = synchronized(cursor) {
        // The initial request uses a normal turn, never a retry. Even a weight of
        // one therefore gives the original key the first retry.
        val turn = when {
            previous == null -> Turn(cursor.index)
            !multiple || previous.retriesOnKey < entries[previous.index].weight ->
                Turn(previous.index, previous.retriesOnKey + 1, previous.retry + 1)
            else -> Turn((previous.index + 1) % entries.size, 1, previous.retry + 1)
        }
        // Other files can advance the shared rotation during backoff. Never rewind it.
        if (multiple && cursor.index == turn.index) {
            cursor.used++
            if (cursor.used == entries[turn.index].weight) {
                cursor.index = (cursor.index + 1) % entries.size
                cursor.used = 0
            }
        }
        turn
    }

    internal fun next() = values.getOrNull(takeTurn().index).orEmpty()

    companion object {
        internal fun normalize(keys: List<AiApiKey>): List<AiApiKey> = keys
            .flatMap { entry -> entry.key.lines().map { entry.copy(key = it.trim()) } }
            .filter { it.key.isNotEmpty() }
            .distinctBy { it.key }
    }
}

/** Let the application rotate credentials on every retry, including HTTP 408 and 503. */
internal fun OkHttpClient.Builder.useExplicitAiRetries(): OkHttpClient.Builder =
    retryOnConnectionFailure(false).addNetworkInterceptor { chain ->
        val response = chain.proceed(chain.request())
        // OkHttp still replays a 503 with Retry-After: 0 even with connection retries off.
        if (response.code == 503 && response.header("Retry-After")?.toLongOrNull() == 0L) {
            response.newBuilder().removeHeader("Retry-After").build()
        } else response
    }

internal class AiHttpException(
    val code: Int,
    message: String,
    val retryAfter: String? = null
) : IOException(message)

internal suspend fun <T> AiApiKeys.requestWithRetry(
    isCancelled: () -> Boolean = { false },
    onRetry: (Int, String) -> Unit = { _, _ -> },
    request: (apiKey: String, attempt: Int) -> T
): T {
    val progress = currentCoroutineContext()[AiNoOutputRetryProgress]
    var previous = progress?.lastTurn
    while (true) {
        currentCoroutineContext().ensureActive()
        if (isCancelled()) throw CancellationException("对话已取消")
        val turn = takeTurn(previous)
        progress?.lastTurn = turn
        try {
            val result = request(values.getOrNull(turn.index).orEmpty(), turn.retry + 1)
            progress?.lastTurn = null
            return result
        } catch (error: IOException) {
            if (isCancelled()) throw CancellationException("对话已取消")
            if (turn.retry >= AI_API_MAX_RETRIES) throw error
            val http = error as? AiHttpException
            if (!multiple && http != null && http.code !in setOf(408, 429) && http.code !in 500..599) {
                throw error
            }
            previous = turn
            onRetry(turn.retry + 1, error.message.orEmpty())
            delay(http?.retryAfter?.toLongOrNull()?.times(1_000L) ?: (1_000L shl turn.retry))
        }
    }
}
