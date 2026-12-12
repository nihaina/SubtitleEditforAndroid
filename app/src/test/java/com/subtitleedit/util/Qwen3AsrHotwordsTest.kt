package com.subtitleedit.util

import org.junit.Assert.*
import org.junit.Test
import java.io.File

class Qwen3AsrHotwordsTest {
    private val base = Qwen3AsrBudget.fromCacheLength(512)

    @Test fun disabledOrEmptyDoesNotLoadTokenizer() {
        val empty = Qwen3AsrHotwords.prepare("  \n ,", base, File("missing"))
        assertEquals("", empty.csv)
        assertEquals(0, empty.budget.hotwordTokens)
        assertSame(base, empty.budget)
    }

    @Test fun canonicalCsvIsMeasuredOnceForTheWholeTask() {
        var calls = 0
        val result = Qwen3AsrHotwords.prepare(AsrHotwords.parse("酯,含氧酸盐\n酯"), base) { csv, limit ->
            calls++
            assertEquals("酯,含氧酸盐", csv)
            assertEquals(128, limit)
            2 to 6
        }
        assertEquals("酯,含氧酸盐", result.csv)
        assertEquals(6, result.budget.hotwordTokens)
        assertEquals(1, calls)
    }

    @Test fun overBudgetStopsBeforeTheFirstWordThatDoesNotFit() {
        val list = listOf("a".repeat(64), "b".repeat(63), "last")
        val plan = Qwen3AsrHotwords.prepare(list, base) { _, _ -> 2 to 128 }
        assertEquals(AsrHotwords.Usage(3, 2, 128), plan.usage)
        assertEquals(list.take(2).joinToString(","), plan.csv)
        assertEquals(88, plan.budget.audioTokens)
        assertEquals(256, plan.budget.outputTokens)
        val small = Qwen3AsrHotwords.prepare(list, Qwen3AsrBudget.fromCacheLength(128)) { _, limit ->
            assertEquals(12, limit)
            0 to 0
        }
        assertEquals("", small.csv)
        assertEquals(0, small.budget.hotwordTokens)
    }

    @Test fun longRestoredListNeverReachesTheStreamUnbounded() {
        val words = (1..522).map { "word$it" }
        val plan = Qwen3AsrHotwords.prepare(words, base) { csv, _ ->
            assertEquals(128, csv.split(',').size)
            64 to 128
        }
        assertEquals(words.take(64), plan.csv.split(','))
        assertEquals(AsrHotwords.Usage(522, 64, 128), plan.usage)
    }
}
