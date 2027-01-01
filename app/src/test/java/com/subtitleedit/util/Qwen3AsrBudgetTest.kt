package com.subtitleedit.util

import org.junit.Assert.*
import org.junit.Test

class Qwen3AsrBudgetTest {
    @Test
    fun reservesGenerationAndUsesActualModelCacheLength() {
        for (cache in listOf(256, 512, 1024, 4096)) {
            val budget = Qwen3AsrBudget.fromCacheLength(cache)
            assertEquals(cache, budget.totalTokens)
            assertTrue(budget.outputTokens >= 64)
            assertTrue(budget.accepts(budget.maxSamples))
            assertFalse(budget.accepts(budget.maxSamples + Qwen3AsrBudget.FRAME_SHIFT))
            assertEquals(budget.totalTokens, budget.audioTokens + budget.outputTokens +
                budget.promptTokens + Qwen3AsrBudget.SAFETY_TOKENS)
        }
        val budget = Qwen3AsrBudget.fromCacheLength(512)
        assertEquals(256, budget.outputTokens)
        assertEquals(216, budget.audioTokens)
        assertEquals(266240, budget.maxSamples)
        val largerBudget = Qwen3AsrBudget.fromCacheLength(4096)
        assertTrue(largerBudget.maxSamples > budget.maxSamples * 10)
    }

    @Test
    fun hotwordsReservePromptTokensWithoutReducingOutputOrMinimumAudio() {
        for ((cache, hotwordTokens) in mapOf(128 to 12, 256 to 44, 512 to 128, 4096 to 128)) {
            val baseline = Qwen3AsrBudget.fromCacheLength(cache)
            assertEquals(hotwordTokens, baseline.hotwordLimit)
            val budget = baseline.withHotwords(hotwordTokens)

            assertEquals(0, baseline.hotwordTokens)
            assertEquals(hotwordTokens, budget.hotwordTokens)
            assertEquals(baseline.outputTokens, budget.outputTokens)
            assertEquals(baseline.audioTokens - budget.hotwordTokens, budget.audioTokens)
            assertTrue(budget.accepts(Qwen3AsrBudget.MIN_SAMPLES))
            assertTrue(budget.maxSamples < baseline.maxSamples)
        }
    }

    @Test
    fun reportedSegmentLimitAccountsForBothAudioWindowAndDecoderBudget() {
        assertEquals(30 * Qwen3AsrBudget.SAMPLE_RATE, Qwen3AsrBudget.fromCacheLength(null).maxSegmentSamples)
        val small = Qwen3AsrBudget.fromCacheLength(512).withHotwords(128)
        assertEquals(small.maxSamples, small.maxSegmentSamples)
    }

    @Test
    fun budgetsChargeOnlyTheTokensActuallyUsed() {
        val base = Qwen3AsrBudget.fromCacheLength(512)
        assertEquals(1664 * 160, base.maxSamples)
        assertEquals(1616 * 160, base.withHotwords(6).maxSamples)
        assertEquals(680 * 160, base.withHotwords(128).maxSamples)
        assertThrows(IllegalArgumentException::class.java) { base.withHotwords(129) }
        assertThrows(IllegalArgumentException::class.java) { base.withHotwords(-1) }
    }

    @Test
    fun audioTokensMatchOfficialFrameBoundaryFixtures() {
        mapOf(0 to 0, 1 to 1, 8 to 1, 9 to 2, 99 to 13, 100 to 13,
            101 to 14, 199 to 26, 200 to 26, 3000 to 390).forEach { (frames, tokens) ->
            assertEquals(tokens, Qwen3AsrBudget.audioTokensForFrames(frames))
        }
    }

    @Test
    fun rejectsInsufficientCacheAndSupportsLargeModels() {
        for (cache in listOf(-1, 0, 64, 127)) {
            assertThrows(IllegalArgumentException::class.java) { Qwen3AsrBudget.fromCacheLength(cache) }
        }
        assertEquals(1024, Qwen3AsrBudget.fromCacheLength(null).totalTokens)
        val budget = Qwen3AsrBudget.fromCacheLength(4096)
        assertTrue(budget.maxSamples > 120 * Qwen3AsrBudget.SAMPLE_RATE)
    }

    @Test
    fun fixedCutsUseTheRequestedPeriodAndRespectTheQwenLimit() {
        val rate = Qwen3AsrBudget.SAMPLE_RATE.toLong()
        for (cache in listOf(128, 256, 512, 1024, 4096)) {
            for (withHotwords in listOf(false, true)) {
                val base = Qwen3AsrBudget.fromCacheLength(cache)
                val budget = if (withHotwords) base.withHotwords(base.hotwordLimit) else base
                val total = 61 * rate + 7
                val ranges = FixedVadSegmenter.plan(total, 7 * rate, budget.maxSamples, null, 512)
                assertEquals(0L, ranges.first().startSample)
                assertEquals(total, ranges.last().endSample)
                assertTrue(ranges.zipWithNext().all { (a, b) -> a.endSample == b.startSample })
                val period = minOf(7 * rate, budget.maxSamples.toLong())
                ranges.forEach {
                    val count = it.endSample - it.startSample
                    assertEquals(minOf(period, total - it.startSample), count)
                    assertTrue(budget.accepts(count.toInt().coerceAtLeast(Qwen3AsrBudget.MIN_SAMPLES)))
                }
            }
        }
    }

    @Test
    fun vadCutsMatchSenseVoiceUnlessTheModelLimitsTheWindow() {
        val total = 64_000L
        val probabilities = FloatArray(125) { if (it in 34..36) 0f else 1f }
        val expected = FixedVadSegmenter.splitByLowestVadProbability(total, 16_000, probabilities, 512)
        val shared = FixedVadSegmenter.plan(total, 16_000, 320_000, probabilities, 512)
        assertEquals(expected, shared)
        assertEquals(35 * 512L, shared.first().endSample)
        val limited = FixedVadSegmenter.plan(total, 30 * 16_000L, 16_000, probabilities, 512)
        assertTrue(limited.all { it.endSample - it.startSample in 1L..16_000L })
        assertTrue(limited.zipWithNext().all { (a, b) -> a.endSample == b.startSample })
        assertEquals(total, limited.last().endSample)
    }
}
