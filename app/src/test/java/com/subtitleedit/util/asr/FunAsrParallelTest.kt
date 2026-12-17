package com.subtitleedit.util.asr

import com.subtitleedit.util.WhisperRecognizer.SubtitleSegment
import java.util.concurrent.CancellationException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import org.junit.Assert.*
import org.junit.Test

class FunAsrParallelTest {
    private fun input(i: Int) = RecognitionInput(FloatArray(16), i * 10L)
    private fun output(text: String) = listOf(SubtitleSegment(0, 1, text))

    @Test(timeout = 5000)
    fun readsAndReportsOnCallerInOrderEvenWhenSecondFinishesFirst() {
        val caller = Thread.currentThread()
        val second = CountDownLatch(1)
        val windows = mutableListOf<List<SubtitleSegment>>()
        val starts = mutableListOf<Int>()
        val scheduler = FunAsrParallel(16, { false }, { error("unexpected retry") }) { lane, audio, _, _ ->
            if (lane == 1) second.countDown() else assertTrue(second.await(2, TimeUnit.SECONDS))
            output(audio.startTimeMs.toString())
        }
        scheduler.process(5, {
            assertSame(caller, Thread.currentThread())
            starts.add(it)
        }, {
            assertSame(caller, Thread.currentThread())
            when (it) {
                0 -> RecognitionInput(FloatArray(33), 0)
                1 -> null
                else -> input(it)
            }
        }, { index, result ->
            assertSame(caller, Thread.currentThread())
            assertEquals(windows.size, index)
            windows.add(result)
        })
        assertEquals((0..4).toList(), starts)
        assertEquals(listOf(listOf("0", "1", "2"), emptyList(), listOf("20"), listOf("30"), listOf("40")),
            windows.map { group -> group.map { it.text } })
    }

    @Test(timeout = 5000)
    fun simultaneousRetryRequestsRunOnCoordinatorAndReturnToTheRightLane() {
        val caller = Thread.currentThread()
        val requests = mutableListOf<LongRange>()
        val results = mutableListOf<String>()
        FunAsrParallel(16, { false }, { range ->
            assertSame(caller, Thread.currentThread())
            requests.add(range)
            "retry ${range.first}"
        }) { _, audio, _, retry ->
            output(retry(audio.startTimeMs..audio.audioEndTimeMs))
        }.process(2, {}, ::input) { _, result -> results += result.single().text }
        assertEquals(listOf(0L..1L, 10L..11L), requests)
        assertEquals(listOf("retry 0", "retry 10"), results)
    }

    @Test(timeout = 5000)
    fun primaryFailureUnblocksWaitingRetryAndJoinsWorkerBeforeRethrowing() {
        val finished = AtomicBoolean()
        val cause = IllegalStateException("primary")
        val error = runCatching {
            FunAsrParallel(16, { false }, { error("must not retry") }) { lane, _, _, retry ->
                if (lane == 0) throw cause
                try { output(retry(1L..2L)) } finally { finished.set(true) }
            }.process(2, {}, ::input) { _, _ -> fail() }
        }.exceptionOrNull()
        assertTrue(finished.get())
        assertSame(cause, error)
    }

    @Test(timeout = 5000)
    fun workerCancellationDoesNotPublishPartialResults() {
        val error = runCatching {
            FunAsrParallel(16, { false }, { throw CancellationException("cancel") }) { lane, _, _, retry ->
                if (lane == 0) output("first") else output(retry(1L..2L))
            }.process(2, {}, ::input) { _, _ -> fail() }
        }.exceptionOrNull()
        assertTrue(error is CancellationException)
    }
}
