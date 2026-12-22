package com.subtitleedit.util

import com.subtitleedit.chat.ChatBackend
import com.subtitleedit.chat.ChatBackendConfig
import java.io.IOException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.runBlocking
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.SocketPolicy
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class AiApiKeysTest {
    private val keys = AiApiKeys(listOf("A", "B", "C"))
    private val weighted = AiApiKeys(listOf(AiApiKey("A", 2), AiApiKey("B"), AiApiKey("C")))

    private fun MockWebServer.backend(credentials: AiApiKeys = keys) =
        ChatBackend(ChatBackendConfig("custom", credentials, "model", url("/v1").toString()))

    private fun error(code: Int) = MockResponse().setResponseCode(code)
        .setHeader("Retry-After", "0").setBody("""{"error":{"message":"failed"}}""")

    private fun success() = MockResponse().setBody("""{"choices":[{"message":{"content":"ok"}}]}""")

    private fun MockWebServer.assertKeys(vararg expected: String) {
        assertEquals(expected.size, requestCount)
        expected.forEach { assertEquals("Bearer $it", takeRequest().getHeader("Authorization")) }
    }

    @Test
    fun defaultRetriesThreeTimesOnEachKeyAndKeepsTheSuccessfulKey() = runBlocking {
        MockWebServer().use { server ->
            repeat(7) { server.enqueue(error(429)) }
            server.enqueue(success())
            server.enqueue(success())
            val retries = mutableListOf<Int>()
            val file = keys.forFile()
            val result = server.backend(file).send(emptyList(), "first", onEvent = {
                if (it is ChatBackend.Event.Retrying) retries += it.retry
            })
            assertEquals("ok", result.text)
            assertEquals(listOf(1, 2, 3, 0, 1, 2, 3), retries)
            assertEquals(8, server.requestCount)
            server.backend(file).send(emptyList(), "second")
            file.releaseFile()
            server.assertKeys("A", "A", "A", "A", "B", "B", "B", "B", "B")
            val next = keys.forFile()
            assertEquals("C", next.next())
            next.releaseFile()
        }
    }

    @Test
    fun differentFilesKeepTheirKeysAcrossBatchesRegardlessOfModelFetchingAndRetryCounts() = runBlocking {
        MockWebServer().use { server ->
            server.enqueue(MockResponse().setBody("""{"data":[{"id":"model"}]}"""))
            repeat(5) { server.enqueue(success()) }
            AiModelClient.fetchModels(server.url("/v1").toString(), weighted)
            val firstFile = weighted.forFile()
            val secondFile = weighted.forFile()
            val first = server.backend(firstFile)
            val second = server.backend(secondFile)
            repeat(5) { (if (it % 2 == 0) first else second).send(emptyList(), "message") }
            server.assertKeys("A", "A", "B", "A", "B", "A")
            firstFile.releaseFile()
            secondFile.releaseFile()
        }
    }

    @Test
    fun twoRetriesExcludeInitialRequestAndFailoverReleasesOriginalKey() = runBlocking {
        MockWebServer().use { server ->
            repeat(3) { server.enqueue(error(429)) }
            repeat(2) { server.enqueue(success()) }
            val retries = mutableListOf<Int>()
            val file = weighted.forFile()
            val result = server.backend(file).send(emptyList(), "first", onEvent = {
                if (it is ChatBackend.Event.Retrying) retries += it.retry
            })
            assertEquals("ok", result.text)
            assertEquals(listOf(1, 2, 0), retries)
            server.backend(file).send(emptyList(), "second")
            server.assertKeys("A", "A", "A", "B", "B")
            val next = weighted.forFile()
            assertEquals("C", next.next())
            val another = weighted.forFile()
            assertEquals("A", another.next())
            file.releaseFile()
            next.releaseFile()
            another.releaseFile()
        }
    }

    @Test
    fun laterFileStartsRetriesOnItsOwnKeyAndUsesEachSuccessorsCount() = runBlocking {
        MockWebServer().use { server ->
            val file = weighted.forFile(preferred = 2)
            repeat(6) { server.enqueue(error(429)) }
            repeat(2) { server.enqueue(success()) }
            val backend = server.backend(file)
            backend.send(emptyList(), "first")
            backend.send(emptyList(), "second")
            server.assertKeys("C", "C", "C", "C", "A", "A", "A", "A")
            file.releaseFile()
        }
    }

    @Test
    fun skipsOccupiedKeysAndFailsImmediatelyWhenNoOthersAreIdle() = runBlocking {
        MockWebServer().use { server ->
            val pool = AiApiKeys(listOf(AiApiKey("A", 1), AiApiKey("B", 5), AiApiKey("C", 2)))
            val first = pool.forFile()
            val busy = pool.forFile()
            repeat(5) { server.enqueue(error(401)) }
            server.enqueue(success())
            val failure = runCatching { server.backend(first).send(emptyList(), "first") }.exceptionOrNull()
            assertTrue(failure is AiRequestFailedException)
            assertTrue(failure?.message.orEmpty().contains("空闲"))
            assertEquals("B", busy.next())
            assertEquals("C", first.next())
            server.assertKeys("A", "A", "C", "C", "C")
            first.releaseFile()
            busy.releaseFile()
        }
    }

    @Test
    fun withoutAnIdleKeyTheFileStopsAfterItsOwnRetries() = runBlocking {
        val pool = AiApiKeys(listOf("A", "B"))
        val first = pool.forFile()
        val busy = pool.forFile()
        val sent = mutableListOf<String>()
        val failure = runCatching {
            first.requestWithRetry<Unit> { key, _ ->
                sent += key
                throw AiHttpException(429, "busy", "0")
            }
        }.exceptionOrNull()
        assertTrue(failure is AiRequestFailedException)
        assertTrue(failure?.message.orEmpty().contains("空闲"))
        assertEquals(listOf("A", "A", "A", "A"), sent)
        assertEquals("B", busy.next())
        first.releaseFile()
        busy.releaseFile()
    }

    @Test
    fun twoBusyFilesCannotClaimTheSameIdleKey() = runBlocking {
        val pool = AiApiKeys(listOf("A", "B", "C").map { AiApiKey(it, 1) })
        val files = List(2) { pool.forFile() }
        val gate = CompletableDeferred<Unit>()
        val attempts = files.map { file ->
            async(Dispatchers.Default) {
                val keysUsed = mutableListOf<String>()
                file.requestWithRetry { key, attempt ->
                    keysUsed += key
                    if (attempt == 2) gate.await()
                    if (attempt <= 2) throw AiHttpException(429, "busy", "0")
                }
                keysUsed
            }
        }
        gate.complete(Unit)
        val used = attempts.awaitAll()
        assertEquals(1, used.count { it.last() == "C" })
        // Once C is taken the other file can take the newly released A or B.
        assertTrue(used.all { it.size == 3 && it.first() != it.last() })
        assertEquals(used.map { it.last() }, files.map { it.next() })
        files.forEach { it.releaseFile() }
    }

    @Test
    fun customSingleKeyCountsBelowAndAboveThreeAreExact() = runBlocking {
        for (limit in listOf(1, 5)) {
            MockWebServer().use { server ->
                val file = AiApiKeys(listOf(AiApiKey("A", limit))).forFile()
                server.enqueue(error(503))
                repeat(limit) { server.enqueue(error(429)) }
                server.enqueue(success())
                val failure = runCatching { server.backend(file).send(emptyList(), "first") }.exceptionOrNull()
                assertTrue(failure is AiRequestFailedException)
                server.assertKeys(*Array(limit + 1) { "A" })
            }
        }
    }

    @Test
    fun waitingForRetryAfterDoesNotConsumeAnotherNoOutputRetry() = runBlocking {
        val pool = AiApiKeys(listOf(AiApiKey("A", 1), AiApiKey("B")))
        val file = pool.forFile()
        val sent = mutableListOf<String>()
        var timeouts = 0
        retryAiRequestWhenNoOutput(idleTimeoutMs = 100, onTimeout = { timeouts++ }) { _, timedOut ->
            file.requestWithRetry(isCancelled = timedOut) { key, attempt ->
                sent += key
                if (attempt == 1) throw AiHttpException(429, "busy", "1")
            }
        }
        assertEquals(0, timeouts)
        assertEquals(listOf("A", "A"), sent)
        file.releaseFile()
    }

    @Test
    fun noOutputAndTransportFailuresShareLongerCountsAndTheNewAssignment() = runBlocking {
        val pool = AiApiKeys(listOf(AiApiKey("A", 4), AiApiKey("B"), AiApiKey("C", 1)))
        val file = pool.forFile()
        val busy = pool.forFile()
        val sent = mutableListOf<String>()
        val retries = mutableListOf<Int>()
        retryAiRequestWhenNoOutput(idleTimeoutMs = 30, onTimeout = {}, onRetry = { retries += it }) { _, timedOut ->
            file.requestWithRetry(isCancelled = timedOut, onRetry = { retry, _ -> retries += retry }) { key, attempt ->
                sent += key
                when (attempt) {
                    2, 5, 6 -> awaitCancellation()
                    in 1..4 -> throw AiHttpException(429, "busy", "0")
                    else -> Unit
                }
            }
        }
        assertEquals(listOf("A", "A", "A", "A", "A", "C", "C"), sent)
        assertEquals(listOf(1, 2, 3, 4, 0, 1), retries)
        assertEquals("C", file.next())
        assertEquals("B", busy.next())
        file.releaseFile()
        busy.releaseFile()
    }

    @Test
    fun weightedTimeoutRetriesContinueAcrossWatchdogRestarts() = runBlocking {
        MockWebServer().use { server ->
            val backend = server.backend(weighted.forEditorSession())
            repeat(3) { server.enqueue(MockResponse().setSocketPolicy(SocketPolicy.NO_RESPONSE)) }
            server.enqueue(success())
            val response = retryAiRequestWhenNoOutput(
                idleTimeoutMs = 500,
                onTimeout = backend::cancel
            ) { _, timedOut ->
                backend.send(emptyList(), "test", isCancelled = timedOut)
            }
            assertEquals("ok", response.text)
            server.assertKeys("A", "A", "A", "B")
        }
    }

    @Test
    fun retryCountsStayWithTheFirstDistinctKeyAndDoNotExpandIntoCopies() {
        val entries = listOf(AiApiKey(" first ", Int.MAX_VALUE), AiApiKey("first", 2), AiApiKey("second"))
        val keys = AiApiKeys(entries)
        assertEquals(listOf(Int.MAX_VALUE, 3), keys.entries.map { it.retryCount })
        assertEquals(listOf("first", "second", "first"), List(3) { keys.next() })
        assertEquals(keys.entries, AiApiKeyCodec.decodeStored(AiApiKeyCodec.encodeStored(keys.entries)))
        assertEquals(listOf(AiApiKey("A"), AiApiKey("B")), AiApiKeyCodec.decodeStored("A\nB"))
        assertEquals(3, AiApiKeyCodec.decodeStored("old-key").single().retryCount)
        val custom = listOf(AiApiKey("A", 1), AiApiKey("B", 5), AiApiKey("C"))
        assertEquals(custom, AiApiKeyCodec.decodeStored(AiApiKeyCodec.encodeStored(custom)))
        assertEquals(custom, AiApiKeyCodec.decodeBackup(AiApiKeyCodec.encodeBackup(custom)))
    }

    @Test
    fun modelRequestsAndConsecutiveChatTurnsUseOneCursor() = runBlocking {
        MockWebServer().use { server ->
            val backend = server.backend()
            server.enqueue(error(429))
            server.enqueue(MockResponse().setBody("""{"data":[{"id":"model"}]}"""))
            server.enqueue(success())
            server.enqueue(success())
            assertEquals(listOf("model"), AiModelClient.fetchModels(server.url("/v1").toString(), keys))
            backend.send(emptyList(), "first")
            backend.send(emptyList(), "second")
            server.assertKeys("A", "A", "B", "C")
        }
    }

    @Test
    fun timeoutRetriesTheOriginalKeyEvenWhenOtherFilesHaveTakenTurns() = runBlocking {
        MockWebServer().use { server ->
            val backend = server.backend()
            server.enqueue(MockResponse().setSocketPolicy(SocketPolicy.NO_RESPONSE))
            server.enqueue(success())
            val response = retryAiRequestWhenNoOutput(
                idleTimeoutMs = 500,
                maxRetries = 1,
                onTimeout = {
                    // Another file takes its turn while this call is waiting.
                    keys.next()
                    backend.cancel()
                }
            ) { _, timedOut ->
                backend.send(emptyList(), "test", isCancelled = timedOut)
            }
            assertEquals("ok", response.text)
            server.assertKeys("A", "A")
        }
    }

    @Test
    fun exhaustedKeysCannotRotateBackDuringTheSameRequest() = runBlocking {
        MockWebServer().use { server ->
            repeat(8) { server.enqueue(error(408)) }
            server.enqueue(success())
            val backend = server.backend(AiApiKeys(listOf("A", "B")))
            val error = runCatching { backend.send(emptyList(), "test") }.exceptionOrNull()
            assertTrue(error is AiRequestFailedException)
            server.assertKeys("A", "A", "A", "A", "B", "B", "B", "B")
        }
    }

    @Test
    fun mixedFailuresSharePerKeyLimitsAndDoNotAffectAnUnrelatedTurn() = runBlocking {
        MockWebServer().use { server ->
            server.enqueue(error(429))
            server.enqueue(MockResponse().setSocketPolicy(SocketPolicy.NO_RESPONSE))
            repeat(3) { server.enqueue(error(401)) }
            server.enqueue(success())
            val backend = server.backend(AiApiKeys(listOf(AiApiKey("A", 2), AiApiKey("B", 1))))
            val retries = mutableListOf<Int>()
            val failure = runCatching {
                retryAiRequestWhenNoOutput(
                    idleTimeoutMs = 500,
                    onTimeout = backend::cancel,
                    onRetry = { retries += it }
                ) { _, timedOut ->
                    backend.send(emptyList(), "first", isCancelled = timedOut, onEvent = {
                        if (it is ChatBackend.Event.Retrying) retries += it.retry
                    })
                }
            }.exceptionOrNull()
            assertTrue(failure is AiRequestFailedException)
            assertEquals(listOf(1, 2, 0, 1), retries)
            assertEquals("ok", backend.send(emptyList(), "second").text)
            server.assertKeys("A", "A", "A", "B", "B", "B")
        }
    }

    @Test
    fun eachSuccessiveKeyGetsAnInitialRequestPlusItsOwnRetries() = runBlocking {
        val pool = AiApiKeys(listOf(AiApiKey("A", 1), AiApiKey("B", 2), AiApiKey("C", 1)))
        val file = pool.forFile()
        val sent = mutableListOf<Pair<String, Int>>()
        val retries = mutableListOf<Int>()
        file.requestWithRetry(onRetry = { n, _ -> retries += n }) { key, attempt ->
            sent += key to attempt
            if (attempt < 7) throw AiHttpException(429, "busy", "0")
        }
        assertEquals(listOf("A", "A", "B", "B", "B", "C", "C"), sent.map { it.first })
        assertEquals((1..7).toList(), sent.map { it.second })
        assertEquals(listOf(1, 0, 1, 2, 0, 1), retries)
        assertEquals("C", file.next())
        file.releaseFile()
    }

    @Test
    fun singleKeyKeepsHttpPolicyAndCancelledRequestsDoNotTakeATurn() = runBlocking {
        MockWebServer().use { server ->
            val single = server.backend(AiApiKeys(listOf(" same ", "", "same")))
            server.enqueue(error(401))
            server.enqueue(error(429))
            server.enqueue(success())
            assertTrue(runCatching { single.send(emptyList(), "test") }.exceptionOrNull() is IOException)
            single.send(emptyList(), "again")
            val error = runCatching {
                server.backend().send(emptyList(), "cancel", isCancelled = { true })
            }.exceptionOrNull()
            assertTrue(error is CancellationException)
            assertEquals("A", keys.next())
            server.assertKeys("same", "same", "same")
        }
    }

    @Test
    fun concurrentSessionsShareTheLoadAndDoNotChangeAFailedAttemptsSuccessor() = runBlocking {
        val position = AiApiKeys.Cursor()
        val sessions = List(12) { AiApiKeys(keys.entries, position) }
        val used = sessions.map { session ->
            async(Dispatchers.Default) { List(100) { session.next() } }
        }.awaitAll().flatten()
        assertEquals(mapOf("A" to 400, "B" to 400, "C" to 400), used.groupingBy { it }.eachCount())
        sessions[0].Request().use { state ->
            assertEquals("A", state.key)
            assertEquals("B", sessions[1].next())
            assertEquals("C", sessions[2].next())
            repeat(3) { state.retry(IOException()) }
            assertEquals("A", state.key)
            state.retry(IOException())
            assertEquals("B", state.key)
        }
    }

    @Test
    fun concurrentFilesShareOneRotationButKeepTheirOwnRetryCounts() = runBlocking {
        val cursor = AiApiKeys.Cursor()
        val sessions = List(12) { AiApiKeys(weighted.entries, cursor).forFile() }
        val used = sessions.map { session ->
            async(Dispatchers.Default) { List(100) { session.next() } }
        }.awaitAll().flatten()
        assertEquals(mapOf("A" to 400, "B" to 400, "C" to 400), used.groupingBy { it }.eachCount())
        listOf(sessions[0], sessions[3]).forEach { file ->
            file.Request().use { state ->
                repeat(2) { state.retry(IOException()) }
                assertEquals("A", state.key)
                val error = runCatching { state.retry(IOException()) }.exceptionOrNull()
                assertTrue(error is AiRequestFailedException)
                assertTrue(error?.message.orEmpty().contains("空闲"))
            }
        }
        sessions.forEach { it.releaseFile() }
    }

    @Test
    fun whenAllKeysAreBusyAReplacementFileReusesTheReleasedSlot() {
        val active = List(5) { keys.forFile() }
        assertEquals(listOf("A", "B", "C", "A", "B"), active.map { it.next() })
        active[0].releaseFile()
        val replacement = keys.forFile()
        assertEquals("A", replacement.next())
        replacement.releaseFile()
        active.drop(1).forEach { it.releaseFile() }
    }

    @Test
    fun editorKeepsItsKeyForTheWholeOperationAndDoesNotAdvanceTheFileQueue() {
        val editor = weighted.forEditorSession()
        assertEquals(listOf("A", "A", "A"), List(3) { editor.next() })
        assertEquals("B", weighted.forEditorSession().next())
        val file = weighted.forFile()
        assertEquals("A", file.next())
        file.releaseFile()
    }
}
