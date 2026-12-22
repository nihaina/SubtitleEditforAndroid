package com.subtitleedit.util

import java.io.IOException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import okhttp3.OkHttpClient

internal const val AI_DEFAULT_RETRY_COUNT = 3

data class AiApiKey(val key: String, val retryCount: Int = AI_DEFAULT_RETRY_COUNT) {
    init {
        require(retryCount > 0)
    }

    override fun toString() = "AiApiKey(retryCount=$retryCount)"
}

/** Credentials are snapshots. The shared cursor owns the platform's active reservations. */
class AiApiKeys private constructor(
    val entries: List<AiApiKey>,
    private val cursor: Cursor,
    initialIndex: Int?,
    private val holdsFileSlot: Boolean = false
) {
    internal constructor(keys: List<AiApiKey>, cursor: Cursor = Cursor()) : this(normalize(keys), cursor, null)
    internal constructor(keys: Collection<String>) : this(keys.map(::AiApiKey))

    val values = entries.map { it.key }
    val multiple: Boolean get() = values.size > 1
    @Volatile
    internal var fileIndex = initialIndex
        private set

    internal class Cursor {
        private var nextRequest = 0
        private var nextFile = 0
        private val active = mutableMapOf<Int, Int>()
        private var fileCount = 0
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
            fileCount++
            nextFile = (selected + 1) % size
            return selected
        }

        @Synchronized
        fun reserveRequest(size: Int, assigned: Int?): Int {
            val index = assigned ?: request(size)
            active[index] = (active[index] ?: 0) + 1
            return index
        }

        // A handoff moves the reservation without creating a vacancy in the file queue.
        @Synchronized
        fun switchToIdle(current: Int, size: Int, exhausted: Set<Int>, file: Boolean): Int? {
            for (offset in 1 until size) {
                val index = (current + offset) % size
                if (index in exhausted || index in active) continue
                release(current)
                active[index] = 1
                if (file) nextFile = (index + 1) % size
                return index
            }
            return null
        }

        @Synchronized
        fun release(index: Int, fileDone: Boolean = false) {
            val count = active.getValue(index)
            if (count == 1) active.remove(index) else active[index] = count - 1
            if (fileDone) {
                fileCount--
                if (fileCount == 0) finished.clear() else finished.addLast(index)
            }
        }
    }

    internal fun forFile(preferred: Int? = null): AiApiKeys =
        if (multiple) AiApiKeys(entries, cursor, cursor.acquire(entries.size, preferred), holdsFileSlot = true) else this

    /** Editor actions keep a single key across batches without occupying a queue slot. */
    internal fun forEditorSession(): AiApiKeys =
        if (multiple) AiApiKeys(entries, cursor, cursor.request(entries.size)) else this

    internal fun releaseFile() {
        if (holdsFileSlot) cursor.release(checkNotNull(fileIndex), fileDone = true)
    }

    /** One prompt shares its retry counts across transport failures and no-output timeouts. */
    internal inner class Request : AutoCloseable {
        private var index = when {
            !multiple -> 0
            holdsFileSlot -> checkNotNull(fileIndex)
            else -> cursor.reserveRequest(entries.size, fileIndex)
        }
        private val exhausted = mutableSetOf<Int>()
        private var retriesOnKey = 0
        var retries = 0
            private set

        val key get() = values.getOrNull(index).orEmpty()
        // Each visited key contributes one initial attempt in addition to the actual retries.
        val attempt get() = exhausted.size + 1 + retries

        /** Returns the retry number on this key, or zero for a new key's initial request. */
        fun retry(error: IOException): Int {
            val limit = entries.getOrNull(index)?.retryCount ?: AI_DEFAULT_RETRY_COUNT
            if (retriesOnKey >= limit) {
                exhausted += index
                index = cursor.switchToIdle(index, entries.size, exhausted, holdsFileSlot)
                    ?: throw AiRequestFailedException(
                        if (multiple && exhausted.size < entries.size) "重试失败，没有其他空闲的 API 可用"
                        else "已用完重试次数，${error.message.orEmpty()}",
                        error
                    )
                if (fileIndex != null) fileIndex = index
                retriesOnKey = 0
            } else {
                retriesOnKey++
                retries++
            }
            return retriesOnKey
        }

        override fun close() {
            if (multiple && !holdsFileSlot) cursor.release(index)
        }
    }

    internal fun next() = values.getOrNull(fileIndex ?: if (multiple) cursor.request(entries.size) else 0).orEmpty()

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

/** The queue must not start another round through its generic batch error handler. */
internal open class AiRequestFailedException(message: String, cause: IOException? = null) : IOException(message, cause)

internal suspend fun <T> AiApiKeys.requestWithRetry(
    isCancelled: () -> Boolean = { false },
    onRetry: (Int, String) -> Unit = { _, _ -> },
    request: suspend (apiKey: String, attempt: Int) -> T
): T {
    val progress = currentCoroutineContext()[AiNoOutputRetryProgress]
    currentCoroutineContext().ensureActive()
    if (isCancelled()) throw CancellationException("对话已取消")
    val state = progress?.apiRequest ?: Request().also { progress?.apiRequest = it }
    try {
        while (true) {
            currentCoroutineContext().ensureActive()
            if (isCancelled()) throw CancellationException("对话已取消")
            try {
                val result = request(state.key, state.attempt)
                progress?.apiRequest = null
                return result
            } catch (error: IOException) {
                currentCoroutineContext().ensureActive()
                if (isCancelled()) throw CancellationException("对话已取消")
                val http = error as? AiHttpException
                if (!multiple && http != null && http.code !in setOf(408, 429) && http.code !in 500..599) {
                    throw AiRequestFailedException(error.message.orEmpty(), error)
                }
                val retry = state.retry(error)
                progress?.lastActivityNanos = null
                onRetry(retry, error.message.orEmpty())
                val backoff = if (retry == 0) 0L else 1_000L shl (retry - 1).coerceAtMost(2)
                delay(http?.retryAfter?.toLongOrNull()?.times(1_000L) ?: backoff)
                progress?.lastActivityNanos = System.nanoTime()
            }
        }
    } finally {
        // The watchdog owns an interrupted attempt until it resumes or exits.
        if (progress?.apiRequest !== state) state.close()
    }
}
