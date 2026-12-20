package com.subtitleedit.util.asr

import com.subtitleedit.util.WhisperRecognizer.SubtitleSegment
import java.io.Closeable
import java.util.concurrent.CancellationException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import org.junit.Assert.*
import org.junit.Test

class FunAsrPipelineTest {
    private class Part(val first: Float, val released: AtomicInteger) : Closeable {
        override fun close() { released.incrementAndGet() }
    }

    @Test fun preservesOrderAcrossEmptyAndOversizedInputs() {
        val closed = AtomicInteger()
        val starts = mutableListOf<Int>()
        val results = mutableListOf<Int>()
        val order = mutableListOf<Float>()
        val thread = Thread.currentThread()
        val nextReady = CountDownLatch(1)
        processFunAsrPipeline(3, 2, { false }, { starts.add(it) }, { i ->
            assertSame(thread, Thread.currentThread())
            when (i) {
                0 -> RecognitionInput(floatArrayOf(1f,2f,3f), 0)
                1 -> null
                else -> RecognitionInput(floatArrayOf(4f), 100)
            }
        }, { i, _ -> results.add(i) }, { input, _ ->
            val first = input.audioData.first()
            if (first == 3f) nextReady.countDown()
            Part(first, closed)
        }, { _, part ->
            if (part.first == 1f) assertTrue(nextReady.await(5, TimeUnit.SECONDS))
            order.add(part.first)
            emptyList()
        })
        assertEquals(listOf(0,1,2), starts)
        assertEquals(starts, results)
        assertEquals(listOf(1f,3f,4f), order)
        assertEquals(3, closed.get())
    }

    @Test fun cancelsAndReleasesInFlightResultBeforeReturning() {
        val closed = AtomicInteger()
        val running = CountDownLatch(1)
        assertThrows(CancellationException::class.java) {
            processFunAsrPipeline(2, 8, { false }, {}, { RecognitionInput(floatArrayOf(it.toFloat()),0) },
                { _, _ -> fail() }, { input, cancelled ->
                    if (input.audioData.first() == 1f) {
                        running.countDown()
                        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5)
                        while (!cancelled() && System.nanoTime() < deadline) Thread.yield()
                    }
                    Part(input.audioData.first(), closed)
                }, { _, _ ->
                    assertTrue(running.await(5, TimeUnit.SECONDS))
                    throw CancellationException()
                })
        }
        assertEquals(2, closed.get())
    }

    @Test(timeout = 8000) fun dualDecodersRefillIndependentlyButReportInOrder() {
        val caller = Thread.currentThread()
        val released = AtomicInteger()
        val encoderBusy = AtomicBoolean()
        val busy = Array(2) { AtomicBoolean() }
        val fastLaneRefilled = CountDownLatch(1)
        val events = mutableListOf<String>()
        val results = mutableListOf<List<String>>()
        processFunAsrDualPipeline(7, 1, { false }, {
            assertSame(caller, Thread.currentThread())
            events += "start$it"
        }, { index ->
            assertSame(caller, Thread.currentThread())
            when (index) {
                0 -> RecognitionInput(floatArrayOf(1f, 2f, 3f), 0)
                1 -> null
                2 -> RecognitionInput(floatArrayOf(), 100)
                else -> RecognitionInput(floatArrayOf((index + 1).toFloat()), 100)
            }
        }, { index, segments ->
            assertSame(caller, Thread.currentThread())
            events += "end$index"
            results += segments.map { it.text }
        }, { lane, _, _ ->
            assertTrue(encoderBusy.compareAndSet(false, true))
            Part(lane.toFloat(), released).also { encoderBusy.set(false) }
        }, { lane, input, prepared, _, _ ->
            assertEquals(lane, prepared.first.toInt())
            assertTrue(busy[lane].compareAndSet(false, true))
            val id = input.audioData.single().toInt()
            if (id == 1) assertTrue(fastLaneRefilled.await(4, TimeUnit.SECONDS))
            if (id == 4) fastLaneRefilled.countDown()
            busy[lane].set(false)
            listOf(SubtitleSegment(0, 1, id.toString()))
        }, { _, _ -> error("unexpected retry") })
        assertEquals((0..6).flatMap { listOf("start$it", "end$it") }, events)
        assertEquals(listOf(listOf("1","2","3"), emptyList(), emptyList(), listOf("4"), listOf("5"),
            listOf("6"), listOf("7")), results)
        assertEquals(7, released.get())
    }

    @Test(timeout = 8000) fun simultaneousRetriesUseTheRequestingLaneOnTheCaller() {
        val caller = Thread.currentThread()
        val ready = CountDownLatch(2)
        val released = AtomicInteger()
        val results = mutableListOf<String>()
        processFunAsrDualPipeline(2, 16, { false }, {}, { RecognitionInput(FloatArray(16), it * 10L) },
            { _, segments -> results += segments.single().text },
            { lane, _, _ -> Part(lane.toFloat(), released) },
            { _, input, _, _, retry ->
                ready.countDown()
                assertTrue(ready.await(4, TimeUnit.SECONDS))
                listOf(SubtitleSegment(0, 1, retry(input.startTimeMs..input.audioEndTimeMs)))
            }, { lane, range ->
                assertSame(caller, Thread.currentThread())
                assertEquals(lane * 10L, range.first)
                "lane $lane"
            })
        assertEquals(listOf("lane 0", "lane 1"), results)
        assertEquals(2, released.get())
    }

    @Test(timeout = 8000) fun encoderFailureReleasesPendingHandlesAndUnblocksDecoders() {
        val released = AtomicInteger()
        val active = CountDownLatch(2)
        val failure = IllegalStateException("encoder")
        val actual = runCatching {
            processFunAsrDualPipeline(6, 1, { false }, {}, { RecognitionInput(floatArrayOf(it.toFloat()), 0) },
                { _, _ -> fail() }, { _, input, _ ->
                    val id = input.audioData.single()
                    if (id == 3f) {
                        assertTrue(active.await(4, TimeUnit.SECONDS))
                        throw failure
                    }
                    Part(id, released)
                }, { _, _, _, cancelled, retry ->
                    active.countDown()
                    val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(4)
                    while (!cancelled() && System.nanoTime() < deadline) Thread.yield()
                    retry(0L..1L)
                    emptyList()
                }, { _, _ -> error("retry after failure") })
        }.exceptionOrNull()
        assertSame(failure, actual)
        assertEquals(3, released.get())
    }

    @Test(timeout = 8000) fun cancellationDuringRetryJoinsBothLanesBeforeReturning() {
        val ready = CountDownLatch(2)
        val finished = AtomicInteger()
        val released = AtomicInteger()
        assertThrows(CancellationException::class.java) {
            processFunAsrDualPipeline(2, 1, { false }, {}, { RecognitionInput(floatArrayOf(1f), 0) },
                { _, _ -> fail() }, { _, _, _ -> Part(1f, released) },
                { _, _, _, _, retry ->
                    try {
                        ready.countDown()
                        assertTrue(ready.await(4, TimeUnit.SECONDS))
                        retry(0L..1L)
                        emptyList()
                    } finally {
                        finished.incrementAndGet()
                    }
                }, { _, _ -> throw CancellationException("cancel") })
        }
        assertEquals(2, finished.get())
        assertEquals(2, released.get())
    }
}
