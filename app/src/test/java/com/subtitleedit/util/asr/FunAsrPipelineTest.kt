package com.subtitleedit.util.asr

import java.io.Closeable
import java.util.concurrent.CancellationException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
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
}
