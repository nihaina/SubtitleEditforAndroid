package com.subtitleedit.util

import com.subtitleedit.chat.ChatBackend
import com.subtitleedit.chat.ChatBackendConfig
import java.io.IOException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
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
    fun defaultCountsRetryTheCurrentKeyFirstAndThenRotate() = runBlocking {
        MockWebServer().use { server ->
            server.enqueue(error(401))
            server.enqueue(error(503))
            server.enqueue(error(429))
            server.enqueue(success())
            server.enqueue(success())
            val retries = mutableListOf<Int>()
            val file = keys.forFile()
            val result = server.backend(file).send(emptyList(), "first", onEvent = {
                if (it is ChatBackend.Event.Retrying) retries += it.retry
            })
            assertEquals("ok", result.text)
            assertEquals(listOf(1, 2, 3), retries)
            server.backend(file).send(emptyList(), "second")
            file.releaseFile()
            server.assertKeys("A", "A", "B", "C", "A")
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
    fun twoRetriesExcludeInitialRequestAndSuccessfulFailoverDoesNotReassignFile() = runBlocking {
        MockWebServer().use { server ->
            repeat(3) { server.enqueue(error(429)) }
            repeat(2) { server.enqueue(success()) }
            val retries = mutableListOf<Int>()
            val file = weighted.forFile()
            val result = server.backend(file).send(emptyList(), "first", onEvent = {
                if (it is ChatBackend.Event.Retrying) retries += it.retry
            })
            assertEquals("ok", result.text)
            assertEquals(listOf(1, 2, 3), retries)
            server.backend(file).send(emptyList(), "second")
            server.assertKeys("A", "A", "A", "B", "A")
            file.releaseFile()
            val next = weighted.forFile()
            assertEquals("B", next.next())
            next.releaseFile()
        }
    }

    @Test
    fun laterFileStartsRetriesOnItsOwnKeyAndUsesEachSuccessorsCount() = runBlocking {
        MockWebServer().use { server ->
            val files = List(3) { weighted.forFile() }
            repeat(3) { server.enqueue(error(503)) }
            repeat(2) { server.enqueue(success()) }
            val backend = server.backend(files.last())
            backend.send(emptyList(), "first")
            backend.send(emptyList(), "second")
            server.assertKeys("C", "C", "A", "A", "C")
            files.forEach { it.releaseFile() }
        }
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
        assertEquals(listOf(Int.MAX_VALUE, 1), keys.entries.map { it.retryCount })
        assertEquals(listOf("first", "second", "first"), List(3) { keys.next() })
        assertEquals(keys.entries, AiApiKeyCodec.decodeStored(AiApiKeyCodec.encodeStored(keys.entries)))
        assertEquals(listOf(AiApiKey("A"), AiApiKey("B")), AiApiKeyCodec.decodeStored("A\nB"))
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
    fun twoKeysWrapAndStopAfterThreeRetries() = runBlocking {
        MockWebServer().use { server ->
            repeat(4) { server.enqueue(error(408)) }
            server.enqueue(success())
            val backend = server.backend(AiApiKeys(listOf("A", "B")))
            val error = runCatching { backend.send(emptyList(), "test") }.exceptionOrNull()
            assertTrue(error is IOException)
            server.assertKeys("A", "A", "B", "A")
        }
    }

    @Test
    fun mixedFailuresShareThreeRetriesAndDoNotAffectAnUnrelatedTurn() = runBlocking {
        MockWebServer().use { server ->
            server.enqueue(error(429))
            server.enqueue(MockResponse().setSocketPolicy(SocketPolicy.NO_RESPONSE))
            repeat(2) { server.enqueue(error(401)) }
            server.enqueue(success())
            val backend = server.backend(weighted)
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
            assertTrue(failure is IOException)
            assertEquals(listOf(1, 2, 3), retries)
            assertEquals("ok", backend.send(emptyList(), "second").text)
            server.assertKeys("A", "A", "A", "B", "B")
        }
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
        val failed = sessions[0].takeTurn()
        assertEquals(0, failed.index)
        assertEquals("B", sessions[1].next())
        assertEquals("C", sessions[2].next())
        val retry = sessions[0].takeTurn(failed)
        assertEquals(0, retry.index)
        assertEquals(1, sessions[0].takeTurn(retry).index)
    }

    @Test
    fun concurrentFilesShareOneRotationButKeepTheirOwnRetryCounts() = runBlocking {
        val cursor = AiApiKeys.Cursor()
        val sessions = List(12) { AiApiKeys(weighted.entries, cursor).forFile() }
        val used = sessions.map { session ->
            async(Dispatchers.Default) { List(100) { session.next() } }
        }.awaitAll().flatten()
        assertEquals(mapOf("A" to 400, "B" to 400, "C" to 400), used.groupingBy { it }.eachCount())
        val first = sessions[0].takeTurn()
        val second = sessions[3].takeTurn()
        assertEquals("B", sessions[1].next())
        listOf(first, second).forEach { failed ->
            val retry1 = sessions[0].takeTurn(failed)
            val retry2 = sessions[0].takeTurn(retry1)
            val retry3 = sessions[0].takeTurn(retry2)
            assertEquals(listOf(0, 0, 1), listOf(retry1.index, retry2.index, retry3.index))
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
