package com.subtitleedit.localllm

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class LocalContextCompactorTest {
    private val system = LocalChatMessage("system", "Translate only.")
    private fun exchange(text: String) =
        listOf(LocalChatMessage("user", text), LocalChatMessage("assistant", "答复"))
    private val recent = exchange("最近一轮")
    private val history = listOf(system) + exchange("旧".repeat(400)) + recent

    @Test fun noHiddenGenerationForNewOrUnderBudgetConversation() = runBlocking<Unit> {
        for (messages in listOf(listOf(system), history)) {
            val result = compactLocalContext(messages, 1024, 700, "继续") { _, _ -> error("unexpected") }
            assertNull(result)
        }
    }

    @Test fun actualKvUsageTriggersBoundedSummaryThatRetainsSystemAndLastTurn() = runBlocking<Unit> {
        val compacted = compactLocalContext(history, 1024, 800, "尚未发送的问题") { instruction, limit ->
            assertTrue(instruction.contains("原名（译名）") && instruction.contains("约束"))
            assertFalse(instruction.contains("尚未发送的问题"))
            assertTrue(limit in 64..160)
            "  术语表\n  火车站  "
        }!!
        assertEquals(system, compacted.first())
        assertEquals(listOf("system", "user", "assistant", "user", "assistant"), compacted.map { it.role })
        assertEquals("此前对话上下文摘要：术语表 火车站", compacted[2].content)
        assertEquals(recent, compacted.takeLast(2))
        assertEquals(compacted, localHistory(compacted, 1024, "尚未发送的问题"))
        assertTrue(compacted.sumOf { estimateLocalTokens(it.content) } <= 512)
    }

    @Test fun measuredChatIsNeitherSummarizedNorClippedByAnOverestimate() = runBlocking<Unit> {
        val repetitive = exchange("测试内容".repeat(760))
        val prompt = "继续"
        assertTrue(localHistory(repetitive, 4000, prompt).isEmpty())
        assertNull(compactLocalContext(repetitive, 4000, 1572, prompt) { _, _ ->
            fail("the actual conversation is only 39% full")
            ""
        })
        assertEquals(repetitive, localHistory(repetitive, 4000, prompt, measuredTokens = 1572))
    }

    @Test fun unusuallyLargeSerializedHistoryIsBoundedEvenWithASmallTokenCount() = runBlocking<Unit> {
        val oversized = listOf(system) + exchange("a".repeat(270_000)) + recent
        assertEquals(listOf(system) + recent, compactLocalContext(oversized, 4000, 2000, "继续") { _, _ ->
            fail("oversized history must not be sent over Binder")
            ""
        })
    }

    @Test fun pendingPromptTriggersCompressionBeforeTheOldestTurnIsLost() = runBlocking<Unit> {
        val prompt = "长".repeat(390)
        assertEquals(listOf(system) + recent, localHistory(history, 1024, prompt))
        val compacted = compactLocalContext(history, 1024, 0, prompt) { _, _ -> "摘要" }!!
        assertTrue(compacted.any { it.content.endsWith("摘要") })
        assertEquals(compacted, localHistory(compacted, 1024, prompt))
    }

    @Test fun repeatedCompactionReplacesThePreviousSummaryAndKeepsOnlyTheLatestPair() = runBlocking<Unit> {
        val first = compactLocalContext(history, 1024, 800, "下一批") { _, _ -> "初次摘要" }!!
        val latest = exchange("最新一批")
        val next = first + exchange("中间一批".repeat(100)) + latest
        val second = compactLocalContext(next, 1024, 800, "继续") { _, _ -> "更新后的摘要" }!!
        assertEquals(listOf(system, first[1], LocalChatMessage("assistant", "此前对话上下文摘要：更新后的摘要")) + latest, second)
        assertEquals(second, localHistory(second, 1024, "继续"))
    }

    @Test fun limitDependsOnRemainingRoomAndIsCappedForLargeWindows() = runBlocking<Unit> {
        val compacted = compactLocalContext(history, 32768, 25000, "继续") { _, limit ->
            assertEquals(1350, limit)
            "长会话摘要"
        }
        assertTrue(compacted!!.any { it.content.endsWith("长会话摘要") })
        val incoming = "字".repeat(700)
        val trimmed = compactLocalContext(history, 1024, 500, incoming) { _, _ ->
            fail("a summary would not fit beside the incoming message")
            ""
        }
        assertEquals(listOf(system) + recent, trimmed)
    }

    @Test fun nearFullMediaCacheCanFallBackToOnlyTheTextOfTheSameTurns() = runBlocking<Unit> {
        val text = listOf(system) + recent
        val compacted = compactLocalContext(text, 1024, 990, "继续") { _, _ ->
            fail("not enough tokens left for summarization")
            ""
        }
        assertEquals(text, compacted)
        assertTrue(990 > localHistoryBudget(1024, "继续"))
    }

    @Test fun invalidSummaryAndInsufficientRoomKeepWholeRecentExchanges() = runBlocking<Unit> {
        val long = listOf(system) + exchange("长".repeat(650)) + recent
        val fallback = listOf(system) + recent
        assertEquals(fallback, compactLocalContext(long, 1024, 805, "继续") { _, _ -> " " })
        assertEquals(fallback, compactLocalContext(long, 1024, 805, "继续") { _, _ -> error("summary failed") })
        assertEquals(fallback, compactLocalContext(long, 1024, 805, "继续") { _, _ -> "大".repeat(600) })
        assertEquals(fallback, compactLocalContext(long, 1024, 980, "继续") { _, _ ->
            fail("no headroom")
            ""
        })
        val restored = listOf(system) + exchange("超".repeat(20_000)) + recent
        assertEquals(fallback, compactLocalContext(restored, 1024, 0, "继续") { _, _ ->
            fail("oversized restored chat must not be sent over Binder")
            ""
        })
    }

    @Test fun cancellationDoesNotTriggerFallbackOrContinueGeneration() {
        assertThrows(CancellationException::class.java) {
            runBlocking {
                compactLocalContext(history, 1024, 800, "继续") { _, _ -> throw CancellationException() }
            }
        }
    }
}
