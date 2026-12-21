package com.subtitleedit.util

import java.io.IOException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import okhttp3.OkHttpClient

internal const val AI_API_MAX_RETRIES = 3

data class AiApiKey(val key: String, val retryCount: Int = 1) {
    init {
        require(retryCount > 0)
    }

    override fun toString() = "AiApiKey(retryCount=$retryCount)"
}

/** Credentials are snapshots. Only positions and usage counts are shared across files. */
class AiApiKeys private constructor(
    val entries: List<AiApiKey>,
    private val cursor: Cursor,
    internal val fileIndex: Int?
) {
    internal constructor(keys: List<AiApiKey>, cursor: Cursor = Cursor()) : this(normalize(keys), cursor, null)
    internal constructor(keys: Collection<String>) : this(keys.map(::AiApiKey))

    val values = entries.map { it.key }
    val multiple: Boolean get() = values.size > 1

    internal class Cursor {
        private var nextRequest = 0
        private var nextFile = 0
        private val active = mutableMapOf<Int, Int>()
        private val finished = ArrayDeque<Int>()

        // Chat and model listing must not consume a file's place in the queue.
        @Synchronized
        fun request(size: Int): Int = nextRequest.also { nextRequest = (it + 1) % size }

        @Synchronized
        fun acquire(size: Int, preferred: Int?): Int {
            val previous = finished.removeFirstOrNull()
            val selected = preferred?.takeIf { it in 0 until size } ?: run {
                var leastBusy = nextFile
                for (offset in 0 until size) {
                    val index = (nextFile + offset) % size
                    if (index != previous && index !in active) return@run index
                    if ((active[index] ?: 0) < (active[leastBusy] ?: 0)) leastBusy = index
                }
                // Refill a saturated slot on its previous key. Extra initial slots
                // have no predecessor, so spread them across the least busy keys.
                previous ?: leastBusy
            }
            active[selected] = (active[selected] ?: 0) + 1
            nextFile = (selected + 1) % size
            return selected
        }

        @Synchronized
        fun release(index: Int) {
            val count = active.getValue(index)
            if (count == 1) active.remove(index) else active[index] = count - 1
            if (active.isEmpty()) finished.clear() else finished.addLast(index)
        }
    }

    internal fun forFile(preferred: Int? = null): AiApiKeys =
        if (multiple) AiApiKeys(entries, cursor, cursor.acquire(entries.size, preferred)) else this

    /** Editor actions keep a single key across batches without occupying a queue slot. */
    internal fun forEditorSession(): AiApiKeys =
        if (multiple) AiApiKeys(entries, cursor, cursor.request(entries.size)) else this

    internal fun releaseFile() {
        fileIndex?.let(cursor::release)
    }

    /** Per-request progress survives backoff and the subtitle no-output watchdog. */
    internal class Turn(val index: Int, val retriesOnKey: Int = 0, val retry: Int = 0)

    /** A retry belongs to the current request and cannot advance either cursor. */
    internal fun takeTurn(previous: Turn? = null): Turn = when {
        previous == null -> Turn(fileIndex ?: if (multiple) cursor.request(entries.size) else 0)
        // Retries never move the file assignment. The initial attempt does not count.
        !multiple || previous.retriesOnKey < entries[previous.index].retryCount ->
            Turn(previous.index, previous.retriesOnKey + 1, previous.retry + 1)
        else -> Turn((previous.index + 1) % entries.size, 1, previous.retry + 1)
    }

    internal fun next() = values.getOrNull(takeTurn().index).orEmpty()

    companion object {
        internal fun normalize(keys: List<AiApiKey>): List<AiApiKey> = keys
            .flatMap { entry -> entry.key.lines().map { entry.copy(key = it.trim()) } }
            .filter { it.key.isNotEmpty() }
            .distinctBy { it.key }
    }
}

/** Let the application handle retries, including HTTP 408 and 503. */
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
