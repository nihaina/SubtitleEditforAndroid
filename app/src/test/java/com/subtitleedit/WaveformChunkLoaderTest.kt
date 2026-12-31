package com.subtitleedit

import com.subtitleedit.audio.FfmpegWaveformChunkLoader
import com.subtitleedit.audio.WaveformChunkRequest
import java.io.IOException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.*
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class WaveformChunkLoaderTest {
    private fun request(i: Int) = WaveformChunkRequest(i, i * 30_000L, (i + 1) * 30_000L)

    @Test fun rapidSeeksReplacePendingWorkAndKeepAtMostTwoDecoders() = runTest {
        val started = mutableListOf<Int>()
        val gates = List(2) { CompletableDeferred<Unit>() }
        val loader = FfmpegWaveformChunkLoader(this, { _, e -> throw e }) {
            started.add(it.index)
            gates.getOrNull(it.index)?.await()
        }
        loader.replace((0..7).map(::request), 0..5)
        runCurrent()
        assertEquals(listOf(0, 1), started)
        loader.replace((10..17).map(::request), 10..15)
        loader.replace(listOf(49, 48, 49, 50).map(::request), 48..50)
        runCurrent()
        assertEquals(listOf(0, 1), started)
        gates[0].complete(Unit)
        runCurrent()
        assertEquals(listOf(0, 1, 49, 48, 50), started)
        gates[1].complete(Unit)
        advanceUntilIdle()
        assertEquals(5, started.size)
    }

    @Test fun overlapsJoinRunningWorkButModeAndSizeArePartOfTheKey() = runTest {
        val started = mutableListOf<WaveformChunkRequest>()
        val gate = CompletableDeferred<Unit>()
        val loader = FfmpegWaveformChunkLoader(this, { _, e -> throw e }) {
            started.add(it)
            gate.await()
        }
        val wave = request(0)
        val small = wave.copy(spectrumSize = 512 to 200)
        val large = wave.copy(spectrumSize = 1024 to 300)
        loader.replace(listOf(wave), 0..0)
        runCurrent()
        loader.replace(listOf(wave, small), 0..0)
        runCurrent()
        loader.replace(listOf(large), 0..0)
        gate.complete(Unit)
        advanceUntilIdle()
        assertEquals(listOf(wave, small, large), started)
    }

    @Test fun failedVisibleChunksBackOffTwiceAndPrefetchWaitsUntilVisible() = runTest {
        val started = mutableListOf<Int>()
        val loader = FfmpegWaveformChunkLoader(this, { _, _ -> }) {
            started.add(it.index)
            throw IOException()
        }
        loader.replace(listOf(request(0), request(1)), 0..0)
        advanceTimeBy(750)
        assertEquals(listOf(0, 1), started)
        runCurrent()
        assertEquals(listOf(0, 1, 0), started)
        advanceTimeBy(3000)
        assertEquals(3, started.size)
        advanceUntilIdle()
        assertEquals(listOf(0, 1, 0, 0), started)
        loader.replace(listOf(request(0), request(1)), 0..1)
        advanceUntilIdle()
        assertEquals(listOf(0, 1, 0, 0, 1, 1, 1), started)
    }

    @Test fun leavingTheViewportDropsRetriesAndReleaseCancelsRunningJobs() = runTest {
        val started = mutableListOf<Int>()
        var cancelled = false
        val loader = FfmpegWaveformChunkLoader(this, { _, _ -> }) {
            started.add(it.index)
            if (it.index == 0) throw IOException()
            try { awaitCancellation() } finally { cancelled = true }
        }
        loader.replace(listOf(request(0)), 0..0)
        runCurrent()
        loader.replace(listOf(request(1)), 1..1)
        advanceUntilIdle()
        assertEquals(listOf(0, 1), started)
        loader.replace(listOf(request(0)), 0..0)
        runCurrent()
        loader.release()
        loader.replace(listOf(request(2)), 2..2)
        advanceUntilIdle()
        assertTrue(cancelled)
        assertEquals(listOf(0, 1, 0), started)
    }

    @Test fun cancelledDecodeDoesNotSpinOrBlockTheNextChunk() = runTest {
        val started = mutableListOf<Int>()
        val loader = FfmpegWaveformChunkLoader(this, { _, e -> throw e }) {
            started.add(it.index)
            if (it.index == 0) throw CancellationException()
        }
        loader.replace((0..2).map(::request), 0..2)
        advanceUntilIdle()
        assertEquals(listOf(0, 1, 2), started)
    }
}
