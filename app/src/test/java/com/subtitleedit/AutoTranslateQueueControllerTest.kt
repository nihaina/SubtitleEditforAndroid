package com.subtitleedit

import com.subtitleedit.util.AiApiKey
import com.subtitleedit.util.AiApiKeys
import com.subtitleedit.util.AiHttpException
import com.subtitleedit.util.requestWithRetry
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.yield
import org.junit.Assert.*
import org.junit.Test

class AutoTranslateQueueControllerTest {
    private val configuration = AutoTranslateRunConfiguration(null, 8, "custom", false, true, false)

    @Test fun oneHundredFilesPersistOnceAndRestoreInSelectionOrder() {
        val initial = AutoTranslateQueueSnapshot(true, false, listOf(file("existing")))
        val writes = mutableListOf<AutoTranslateQueueSnapshot>()
        val queue = AutoTranslateQueueController({ initial }, { writes += it })
        val selected = List(100) { file(it.toString()) }

        assertTrue(queue.addAll(selected))

        val expected = initial.copy(files = initial.files + selected)
        assertEquals(expected, queue.snapshot())
        assertEquals(expected, AutoTranslateQueueCodec.decode(AutoTranslateQueueCodec.encode(writes.single())))
    }

    @Test fun batchRejectsDuplicateUrisAndSessionsWithoutReservingUnusedKeys() {
        val initial = AutoTranslateQueueSnapshot(false, true, listOf(file("A")))
        val writes = mutableListOf<AutoTranslateQueueSnapshot>()
        val queue = AutoTranslateQueueController({ initial }, { writes += it })
        val selected = listOf(
            file("B").copy(uri = file("A").uri),
            file("C").copy(sessionId = "A"),
            file("B"),
            file("C").copy(sessionId = "B"),
            file("D").copy(uri = file("B").uri),
            file("C"), file("D"), file("C")
        )

        assertTrue(queue.addAll(selected))
        assertFalse(queue.addAll(selected))
        assertFalse(queue.addAll(emptyList()))
        assertEquals(listOf("A", "B", "C", "D").map(::file), writes.single().files)
    }

    @Test fun batchKeepsLiveProgressAndDoesNotJoinTheRunningJob() = runBlocking {
        val queue = queue(file("A"))
        queue.prepare(setOf("A"), configuration)
        val started = mutableListOf<String>()
        queue.runPendingFiles(1) { id ->
            started += id
            queue.runFile(id, requirePrepared = true, onStop = {}) { execution ->
                queue.liveProgress(execution, 3, 10, "live")
                val running = queue.snapshot()
                val additions = listOf(file("B"), file("C"))
                assertTrue(queue.addAll(additions))
                assertEquals(running.copy(files = running.files + additions), queue.snapshot())
                queue.progress(execution, execution.initial.copy(status = "COMPLETED"))
            }
        }
        assertEquals(listOf("A"), started)
        assertEquals(listOf(file("B"), file("C")), queue.snapshot().files)
        assertFalse(queue.snapshot().workRunning)
    }

    @Test fun workerProgressPreservesNewFilesAndPageOptions(): Unit = runBlocking {
        var durable: AutoTranslateQueueSnapshot? = null
        val queue = AutoTranslateQueueController({ durable }, { durable = it })
        queue.add(file("A"))
        queue.runFile("A", onStop = {}) { execution ->
            queue.add(file("B"))
            queue.setOptions(punctuationEnabled = true, translationEnabled = false)
            queue.progress(execution, execution.initial.copy(status = "RUNNING", processedLines = 4))
            assertEquals(listOf("A", "B"), durable!!.files.map { it.sessionId })
            assertEquals(4, durable!!.files.first().processedLines)
            assertTrue(durable!!.punctuationPredictionEnabled)
            assertFalse(durable!!.translationEnabled)
        }
    }

    @Test fun preparingAnotherFileDoesNotRestoreStaleProgress(): Unit = runBlocking {
        val queue = queue(file("A"), file("B"))
        queue.runFile("A", onStop = {}) { execution ->
            queue.progress(execution, execution.initial.copy(status = "RUNNING", processedLines = 7))
            queue.prepare(setOf("B"), configuration)
            assertEquals(7, queue.snapshot().files.first().processedLines)
        }
    }

    @Test fun removalCancelsRealExecutionRejectsLateProgressAndContinuesNextFile() = runBlocking {
        val queue = queue(file("A"), file("B"))
        val started = CompletableDeferred<Unit>()
        var requestCancelled = false
        var outputWritten = false
        val worker = async {
            queue.runFile("A", onStop = { requestCancelled = true }) { execution ->
                started.complete(Unit)
                try {
                    awaitCancellation()
                } finally {
                    queue.progress(execution, execution.initial.copy(status = "RUNNING", processedLines = 9))
                    runCatching { queue.writeOutputAndComplete(execution) { outputWritten = true } }
                }
            }
        }
        started.await()
        queue.remove("A")
        assertFalse(withTimeout(1_000) { worker.await() })
        assertTrue(requestCancelled)
        assertFalse(outputWritten)
        assertEquals(listOf("B"), queue.snapshot().files.map { it.sessionId })
        assertTrue(queue.runFile("B", onStop = {}) { execution ->
            queue.progress(execution, execution.initial.copy(status = "COMPLETED"))
        })
        assertTrue(queue.snapshot().files.isEmpty())
    }

    @Test fun removedWaitingFileCannotBeClaimedFromAnOldWorkerPlan() = runBlocking {
        val queue = queue(file("A"))
        queue.remove("A")
        assertFalse(queue.runFile("A", onStop = {}) { fail("Removed file must not run") })
    }

    @Test fun pauseRetainsLatestCheckpointAndResumeConfiguration() = runBlocking {
        val original = file("A").copy(translationBatchSize = 8, processingStage = "TRANSLATION")
        val queue = queue(original)
        val started = CompletableDeferred<Unit>()
        var pauseDelivered = false
        val worker = async {
            runCatching {
                queue.runFile("A", onStop = { pauseDelivered = it == AutoTranslateQueueController.StopReason.PAUSED }) { execution ->
                    started.complete(Unit)
                    try {
                        awaitCancellation()
                    } finally {
                        queue.progress(execution, original.copy(processedLines = 6, status = "RUNNING"))
                    }
                }
            }.exceptionOrNull()
        }
        started.await()
        queue.pause("A")
        assertTrue(withTimeout(1_000) { worker.await() } is CancellationException)
        assertTrue(pauseDelivered)
        assertEquals("PAUSED", queue.snapshot().files.single().status)
        queue.prepare(setOf("A"), configuration.copy(batchSize = 99))
        val resumed = queue.snapshot().files.single()
        assertEquals(6, resumed.processedLines)
        assertEquals(8, resumed.translationBatchSize)
        assertEquals("TRANSLATION", resumed.processingStage)
    }

    @Test fun completedExecutionCannotOverwriteANewerExecution(): Unit = runBlocking {
        val queue = queue(file("A"))
        lateinit var previous: AutoTranslateQueueController.Execution
        queue.runFile("A", onStop = {}) { previous = it }
        queue.runFile("A", onStop = {}) { current ->
            queue.progress(current, current.initial.copy(processedLines = 7))
            queue.progress(previous, previous.initial.copy(processedLines = 1))
            assertEquals(7, queue.snapshot().files.single().processedLines)
        }
    }

    @Test fun replacementWorkersWaitForPreviousCleanup() = runBlocking {
        val queue = queue(file("A"))
        val started = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        var firstCleaned = false
        var secondStarted = false
        val first = async {
            queue.withWorker {
                started.complete(Unit)
                release.await()
                firstCleaned = true
            }
        }
        started.await()
        val second = async(start = CoroutineStart.UNDISPATCHED) {
            queue.withWorker {
                assertTrue(firstCleaned)
                secondStarted = true
            }
        }
        assertFalse(secondStarted)
        release.complete(Unit)
        withTimeout(1_000) { first.await(); second.await() }
        assertTrue(secondStarted)
        assertFalse(queue.snapshot().workRunning)
    }

    @Test fun failedPersistenceLeavesTheWholeBatchAvailableForRetry() {
        val initial = AutoTranslateQueueSnapshot(false, true, listOf(file("A")))
        var failWrite = true
        val queue = AutoTranslateQueueController({ initial }, { if (failWrite) error("disk full") })
        val selected = listOf(file("B"), file("C"))

        assertThrows(IllegalStateException::class.java) { queue.addAll(selected) }
        assertSame(initial, queue.snapshot())

        failWrite = false
        assertTrue(queue.addAll(selected))
        assertEquals(initial.files + selected, queue.snapshot().files)
    }

    @Test fun pauseOrRemovalBeforeWorkerStartsClearsPendingRunningFlag() {
        val queue = queue(file("A"))
        queue.prepare(setOf("A"), configuration)
        assertTrue(queue.snapshot().workRunning)
        queue.pause("A")
        assertFalse(queue.snapshot().workRunning)
        queue.prepare(setOf("A"), configuration)
        queue.remove("A")
        assertFalse(queue.snapshot().workRunning)
        assertTrue(queue.snapshot().files.isEmpty())
    }

    @Test fun localFilesKeepOneSlotUntilCompletionOrPauseEvenWithUnlimitedConcurrency() = runBlocking {
        withTimeout(5_000) {
            val ids = listOf("A", "B", "C")
            val queue = queue(*ids.map(::file).toTypedArray())
            queue.prepare(ids.toSet(), configuration.copy(punctuationEnabled = true, punctuationProvider = "local"))
            val release = ids.associateWith { CompletableDeferred<Unit>() }
            val started = Channel<String>(Channel.UNLIMITED)
            val batch = async {
                queue.runPendingFiles(0, usesLocalModel = { it.punctuationProvider == "local" }) { id ->
                    queue.runFile(id, requirePrepared = true, onStop = {}) { execution ->
                        started.send(id)
                        release.getValue(id).await()
                        queue.progress(execution, execution.initial.copy(status = "COMPLETED"))
                    }
                }
            }
            assertEquals("A", started.receive())
            yield()
            assertTrue(started.tryReceive().isFailure)
            assertEquals(listOf("RUNNING", "WAITING", "WAITING"), queue.snapshot().files.map { it.status })
            release.getValue("A").complete(Unit)
            assertEquals("B", started.receive())
            assertTrue(started.tryReceive().isFailure)
            queue.pause("B")
            assertEquals("C", started.receive())
            release.getValue("C").complete(Unit)
            batch.await()
            assertEquals("PAUSED", queue.snapshot().files.single().status)
        }
    }

    @Test fun parallelBatchStartsInListOrderAndFillsFreedSlots() = runBlocking {
        withTimeout(5_000) {
            val ids = listOf("A", "B", "C", "D", "E")
            val queue = queue(*ids.map(::file).toTypedArray())
            queue.prepare(setOf("D", "C", "B", "A"), configuration)
            val release = ids.associateWith { CompletableDeferred<Unit>() }
            val started = Channel<String>(Channel.UNLIMITED)
            val batch = async {
                queue.runPendingFiles(2) { id ->
                    queue.runFile(id, requirePrepared = true, onStop = {}) { execution ->
                        started.send(id)
                        release.getValue(id).await()
                        queue.progress(execution, execution.initial.copy(status = "COMPLETED"))
                    }
                }
            }
            assertEquals(listOf("A", "B"), List(2) { started.receive() })
            assertTrue(started.tryReceive().isFailure)
            release.getValue("B").complete(Unit)
            assertEquals("C", started.receive())
            queue.pause("A")
            assertEquals("D", started.receive())
            release.getValue("D").complete(Unit)
            release.getValue("C").complete(Unit)
            batch.await()
            assertEquals(listOf("PAUSED", "WAITING"), queue.snapshot().files.map { it.status })
            assertFalse(queue.snapshot().workRunning)
        }
    }

    @Test fun filesKeepOneKeyForBothStagesAndRefillInOrderSkippingBusyKeys() = runBlocking {
        withTimeout(5_000) {
            val ids = (1..6).map { it.toString() }
            val queue = queue(*ids.map(::file).toTypedArray())
            queue.prepare(ids.toSet(), configuration.copy(punctuationEnabled = true))
            val keys = AiApiKeys(listOf(AiApiKey("A", 2), AiApiKey("B"), AiApiKey("C"), AiApiKey("D"), AiApiKey("E")))
            val release = ids.associateWith { CompletableDeferred<Unit>() }
            val started = Channel<Pair<String, String>>(Channel.UNLIMITED)
            val batch = async {
                queue.runPendingFiles(3) { id ->
                    queue.runFile(id, requirePrepared = true, onStop = {}) { execution ->
                        AutoTranslateFileKeys(execution.initial, "custom", "custom") { keys }.use { assigned ->
                            yield()
                            val first = assigned.punctuation.next()
                            started.send(id to first)
                            release.getValue(id).await()
                            repeat(4) { assertEquals(first, assigned.translation.next()) }
                            queue.progress(execution, execution.initial.copy(status = "COMPLETED"))
                        }
                    }
                }
            }
            assertEquals(listOf("1" to "A", "2" to "B", "3" to "C"), List(3) { started.receive() })
            release.getValue("2").complete(Unit)
            assertEquals("4" to "D", started.receive())
            release.getValue("3").complete(Unit)
            assertEquals("5" to "E", started.receive())
            release.getValue("4").complete(Unit)
            assertEquals("6" to "B", started.receive()) // A still belongs to file 1.
            release.values.forEach { it.complete(Unit) }
            batch.await()
            assertTrue(queue.snapshot().files.isEmpty())
        }
    }

    @Test fun pausedFileRestoresOnlyKeyPositionsAndToleratesShortenedLists() {
        val original = file("1").copy(punctuationEnabled = true, status = "PAUSED")
        val translation = AiApiKeys(listOf("translate-first", "translate-second"))
        val punctuation = AiApiKeys(listOf("punctuate-first", "punctuate-second"))
        val previous = translation.forFile()
        val paused = AutoTranslateFileKeys(original, "t", "p") { if (it == "t") translation else punctuation }.use {
            assertEquals("translate-second", it.translation.next())
            assertEquals("punctuate-first", it.punctuation.next())
            original.copy(apiKeyIndices = it.indices)
        }
        previous.releaseFile()
        val json = AutoTranslateQueueCodec.encode(AutoTranslateQueueSnapshot(true, true, listOf(paused)))
        assertFalse(json.contains("translate-second"))
        assertFalse(json.contains("punctuate-first"))
        val restored = AutoTranslateQueueCodec.decode(json).files.single()
        AutoTranslateFileKeys(restored, "t", "p") { if (it == "t") translation else punctuation }.use {
            assertEquals("translate-second", it.translation.next())
            assertEquals("punctuate-first", it.punctuation.next())
        }
        val changed = restored.copy(apiKeyIndices = mapOf("t" to 99), punctuationPredictionCompleted = true)
        AutoTranslateFileKeys(changed, "t", "p") { translation }.use {
            assertEquals(mapOf("t" to 0), it.indices)
            assertEquals("translate-first", it.translation.next())
        }
    }

    @Test fun handoffChangesBothStagesAndThePersistedResumeKey() = runBlocking {
        val source = file("1").copy(punctuationEnabled = true)
        val pool = AiApiKeys(listOf(AiApiKey("A", 1), AiApiKey("B"), AiApiKey("C")))
        val paused = AutoTranslateFileKeys(source, "custom", "custom") { pool }.use { keys ->
            assertEquals(mapOf("custom" to 0), keys.indices)
            keys.punctuation.requestWithRetry { key, _ ->
                if (key == "A") throw AiHttpException(429, "busy", "0")
            }
            assertEquals("B", keys.translation.next())
            assertEquals(mapOf("custom" to 1), keys.indices)
            source.copy(status = "PAUSED", apiKeyIndices = keys.indices)
        }
        val restored = AutoTranslateQueueCodec.decode(
            AutoTranslateQueueCodec.encode(AutoTranslateQueueSnapshot(true, true, listOf(paused)))
        ).files.single()
        val fresh = AiApiKeys(listOf("A", "B", "C"))
        AutoTranslateFileKeys(restored, "custom", "custom") { fresh }.use {
            assertEquals("B", it.translation.next())
            assertEquals("B", it.punctuation.next())
        }
    }

    @Test fun stoppingAFileReleasesItsKeyForTheNextRotation() = runBlocking {
        for (reason in AutoTranslateQueueController.StopReason.entries) {
            val queue = queue(file("1"))
            val keys = AiApiKeys(listOf("A", "B", "C"))
            val worker = async(start = CoroutineStart.UNDISPATCHED) {
                runCatching {
                    queue.runFile("1", onStop = {}) { execution ->
                        AutoTranslateFileKeys(execution.initial, "t", "p") { keys }.use {
                            assertEquals("A", it.translation.next())
                            awaitCancellation()
                        }
                    }
                }.exceptionOrNull()
            }
            when (reason) {
                AutoTranslateQueueController.StopReason.PAUSED -> queue.pause("1")
                AutoTranslateQueueController.StopReason.REMOVED -> queue.remove("1")
            }
            val error = withTimeout(1_000) { worker.await() }
            if (reason == AutoTranslateQueueController.StopReason.PAUSED) {
                assertTrue(error is CancellationException)
            } else {
                assertNull(error)
            }
            val next = List(3) { id ->
                AutoTranslateFileKeys(file("next$id"), "t", "p") { keys }.use { it.translation.next() }
            }
            assertEquals(listOf("B", "C", "A"), next)
        }
    }

    @Test fun allStartsEveryPreparedFileAndLiveProgressSkipsDisk() = runBlocking {
        withTimeout(5_000) {
            var writes = 0
            val files = listOf(file("A"), file("B"), file("C"))
            val queue = AutoTranslateQueueController({ AutoTranslateQueueSnapshot(false, true, files) }, { writes++ })
            queue.prepare(files.mapTo(mutableSetOf()) { it.sessionId }, configuration)
            val started = Channel<AutoTranslateQueueController.Execution>(Channel.UNLIMITED)
            val release = CompletableDeferred<Unit>()
            val batch = async {
                queue.runPendingFiles(0) { id ->
                    queue.runFile(id, requirePrepared = true, onStop = {}) { execution ->
                        started.send(execution)
                        release.await()
                        queue.progress(execution, execution.initial.copy(status = "COMPLETED"))
                    }
                }
            }
            val executions = List(3) { started.receive() }
            assertEquals(listOf("A", "B", "C"), executions.map { it.initial.sessionId })
            queue.liveProgress(executions.first(), 2, 10, "live")
            assertEquals(1, writes)
            assertEquals("live", queue.snapshot().files.first().message)
            release.complete(Unit)
            batch.await()
            assertTrue(queue.snapshot().files.isEmpty())
        }
    }

    @Test fun restartingPreparedQueueDoesNotStartFilesAddedAfterTheBatch() = runBlocking {
        val running = file("A").copy(status = "RUNNING")
        val queue = AutoTranslateQueueController({
            AutoTranslateQueueSnapshot(false, true, listOf(running, file("B")), workRunning = true)
        }, {})
        val started = mutableListOf<String>()

        queue.runPendingFiles(1) { id ->
            queue.runFile(id, requirePrepared = true, onStop = {}) { execution ->
                started += id
                queue.progress(execution, execution.initial.copy(status = "COMPLETED"))
            }
        }

        assertEquals(listOf("A"), started)
        assertEquals("B", queue.snapshot().files.single().sessionId)
        assertFalse(queue.snapshot().workRunning)
    }

    private fun queue(vararg files: AutoTranslateFileSnapshot) = AutoTranslateQueueController(
        { AutoTranslateQueueSnapshot(false, true, files.toList()) }, {}
    )

    private fun file(id: String) = AutoTranslateFileSnapshot(
        uri = "content://subtitle/$id", fileName = "$id.srt", fileSize = 1L, sessionId = id,
        status = "WAITING", processingStage = "READING", totalLines = 10, processedLines = 0,
        progressStage = null, documentContent = null, originalText = null,
        punctuationPredictionCompleted = false, translatedTexts = emptyList(),
        translationResumeStart = null, translationBatchSize = null, translationConfig = null,
        punctuationProvider = null, punctuationEnabled = false, translationEnabled = true,
        overwriteOutput = false, punctuationCompletedTexts = emptyList(), textPunctuationPredictions = emptyList(),
        textTranslations = emptyList(), punctuationResumeHistory = false, translationResumeHistory = false
    )
}
