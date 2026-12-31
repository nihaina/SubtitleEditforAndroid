package com.subtitleedit.util.realtime

import com.subtitleedit.translation.GemmaCaptionEngine
import com.subtitleedit.translation.PageTranslationIssue
import com.subtitleedit.translation.PageTranslationLanguage
import com.subtitleedit.translation.TranslationServiceException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class RealtimeCaptionTranslationTest {
    private val options = CaptionTranslationRequest(source = PageTranslationLanguage.JAPANESE)
    private val rows = mutableMapOf<Int, RealtimeCaption>()
    private val calls = mutableListOf<String>()
    private val issues = mutableListOf<PageTranslationIssue>()

    private fun TestScope.pipeline(
        respond: suspend (String) -> String = { "译文" },
    ) = RealtimeCaptionTranslation(
        scope = this,
        clock = testScheduler.timeSource,
        translate = { text, _, _ -> calls += text; respond(text) },
        publish = { index, line ->
            if (line.original.isEmpty()) rows.remove(index) else rows[index] = line
        },
        report = { issues.add(it) },
    )

    private fun TestScope.tick(ms: Long) {
        advanceTimeBy(ms)
        runCurrent()
    }

    @Test fun stoppingTranslationKeepsGemmaUntilTheSaveFlowEnds() = runTest {
        for (engine in GemmaCaptionEngine.entries) {
            val events = mutableListOf<String>()
            val service = CoroutineScope(coroutineContext + Job())
            val translation = service.captionTranslationScope({ engine }) { events += "unload" }
            translation.launch {
                try { awaitCancellation() } finally { events += "warmup stopped" }
            }
            runCurrent()
            translation.cancel()
            runCurrent()
            assertEquals(listOf("warmup stopped"), events)
            // The prompt can stay open past the quick translation idle timeout.
            tick(180_001)
            assertEquals(listOf("warmup stopped"), events)
            service.cancel()
            service.cancel()
            assertEquals(listOf("warmup stopped", "unload"), events)
        }
    }

    @Test fun serviceDestructionChecksTheLastSelectedEngine() = runTest {
        val released = mutableListOf<String>()
        val service = CoroutineScope(Job())
        var selection = options.copy(engine = GemmaCaptionEngine.CPU)
        service.captionTranslationScope({ null }) { released += "uninitialized" }
        service.captionTranslationScope({ selection.engine }) { released += "online" }
        selection = options
        service.captionTranslationScope({ GemmaCaptionEngine.NPU }) { released += "npu" }
        service.cancel()
        assertEquals(listOf("npu"), released)
    }

    @Test fun exportWaitsForFinalTextAndReusesAnIdenticalPreview() = runTest {
        val transcript = RealtimeTranscript()
        val stream = RealtimeCaptionTranslation(
            scope = this, clock = testScheduler.timeSource,
            translate = { text, _, partial ->
                calls += text
                partial("临时")
                "完成"
            },
            publish = transcript::onCaption,
            report = { error("Unexpected issue $it") },
        )
        stream.accept("Hello!", false, options)
        runCurrent()
        assertTrue(transcript.isEmpty)
        transcript.append(0, 32000, "Hello!", stream.nextIndex)
        stream.accept("Hello!", true, options)
        assertTrue(transcript.hasTranslations)
        transcript.append(32000, 8000, "Goodbye", stream.nextIndex)
        stream.accept("Goodbye", true, options)
        stream.finish()
        assertEquals(listOf("Hello!", "Goodbye"), calls)
        val root = org.junit.rules.TemporaryFolder().apply { create() }
        try {
            assertEquals(listOf("Hello!", "完成", "Goodbye", "完成"),
                transcript.save(root.root, false, true).readLines())
        } finally {
            root.delete()
        }
    }

    @Test fun pauseTriggersDuringPreviewAndIdenticalFinalReusesIt() = runTest {
        val stream = pipeline()
        repeat(20) {
            stream.accept("草稿$it", false, options)
            runCurrent()
        }
        assertTrue(calls.isEmpty())
        assertEquals(RealtimeCaption("草稿19", pending = true), rows[0])
        stream.accept("こんにちは。", false, options)
        runCurrent()
        assertEquals("译文", rows[0]?.translated)
        stream.accept("こんにちは。", true, options)
        tick(2000)
        assertEquals(listOf("こんにちは。"), calls)
        val line = rows.getValue(0)
        assertEquals("こんにちは。\n译文", line.display(true, true))
        assertEquals("译文", line.display(true, false))
        assertEquals("こんにちは。", line.display(false, true))
        assertEquals("你好", RealtimeCaption("你好", "你好").display(true, true))
    }

    @Test fun aPauseDuringCooldownUsesLatestRevisionAndNeverRepeatsOldPunctuation() = runTest {
        val stream = pipeline()
        stream.accept("你好，", false, options)
        runCurrent()
        tick(200)
        stream.accept("你好，明天！", false, options)
        tick(400)
        stream.accept("你好，明天！再见", false, options)
        tick(399)
        assertEquals(listOf("你好，"), calls)
        tick(1)
        assertEquals(listOf("你好，", "你好，明天！再见"), calls)
        tick(120)
        stream.accept("你好，明天！再见朋友", false, options)
        tick(1379)
        assertEquals(2, calls.size)
        tick(1)
        assertEquals("你好，明天！再见朋友", calls.last())
        stream.accept("你好，明天！再见朋友", true, options)
        tick(4000)
        assertEquals(3, calls.size)
    }

    @Test fun continuousUnpunctuatedChangesUseFixedTicksAndSilenceDoesNotRepeat() = runTest {
        val times = mutableListOf<Long>()
        val stream = pipeline { times += currentTime; "译文" }
        repeat(30) {
            stream.accept("new text $it", false, options)
            tick(100)
        }
        assertEquals(listOf(1500L, 3000L), times)
        assertEquals(listOf("new text 14", "new text 29"), calls)
        stream.accept("new text 29", true, options)
        tick(5000)
        assertEquals(2, calls.size)
        stream.accept("下一段", true, options)
        tick(1499)
        assertEquals(2, calls.size)
        tick(1)
        assertEquals("下一段", calls.last())
    }

    @Test fun noPunctuationFinalDoesNotBypassFallbackAndAnEarlierPauseAdvancesTheDeadline() = runTest {
        val stream = pipeline()
        stream.accept("明天", false, options)
        tick(600)
        stream.accept("明天见！", false, options)
        runCurrent()
        assertEquals(listOf("明天见！"), calls)
        stream.accept("明天见！", true, options)
        tick(150)
        stream.accept("另一段", true, options)
        tick(1349)
        assertEquals(1, calls.size)
        tick(1)
        assertEquals(listOf("明天见！", "另一段"), calls)
    }

    @Test fun pausesAreDetectedAcrossWindowsWithOneSecondBetweenStarts() = runTest {
        val times = mutableListOf<Long>()
        val stream = pipeline { times += currentTime; "译" }
        val marks = "，。！？、；：…,.!?;:"
        marks.forEachIndexed { i, mark ->
            stream.accept("text$mark", true, options)
            if (i == 0) runCurrent() else {
                tick(999)
                assertEquals(i, calls.size)
                tick(1)
            }
        }
        assertEquals(marks.indices.map { it * 1000L }, times)
    }

    @Test fun numbersAreNotPausesAndRetractedDraftDoesNotLeaveATimer() = runTest {
        val stream = pipeline()
        stream.accept("3.14 1,234 12:30", false, options)
        tick(1499)
        assertTrue(calls.isEmpty())
        stream.accept("", true, options)
        tick(2000)
        assertTrue(rows.isEmpty())
        assertTrue(calls.isEmpty())
    }

    @Test fun aSlowPreviewNeverReplacesTheRevisedSourceAndFinalIsTranslatedOnce() = runTest {
        val gate = CompletableDeferred<String>()
        val stream = pipeline { if (it == "旧，") gate.await() else "新译" }
        stream.accept("旧，", false, options)
        runCurrent()
        tick(300)
        stream.accept("新。", false, options)
        stream.accept("新。", true, options)
        gate.complete("旧译")
        runCurrent()
        assertEquals(RealtimeCaption("新。", pending = true), rows[0])
        tick(700)
        assertEquals(RealtimeCaption("新。", "新译"), rows[0])
        assertEquals(listOf("旧，", "新。"), calls)
    }

    @Test fun anEmptyFinalInvalidatesInFlightPreviewBeforeIndexReuse() = runTest {
        val gate = CompletableDeferred<String>()
        val stream = pipeline { if (it == "误识别。") gate.await() else "译" }
        stream.accept("误识别。", false, options)
        runCurrent()
        stream.accept("", true, options)
        stream.accept("有效！", true, options)
        gate.complete("旧译")
        tick(1000)
        assertEquals(RealtimeCaption("有效！", "译"), rows[0])
    }

    @Test fun revisionKeepsThePreviousTranslationUntilTheNewOneIsComplete() = runTest {
        val first = CompletableDeferred<String>()
        val second = CompletableDeferred<String>()
        val stream = RealtimeCaptionTranslation(this, clock = testScheduler.timeSource,
            translate = { text, _, partial ->
                partial("你")
                if (text == "Hello,") first.await() else second.await()
            },
            publish = { i, line -> rows[i] = line }, report = { issues.add(it) })
        stream.accept("Hello,", false, options)
        runCurrent()
        assertEquals("你", rows[0]?.translated)
        first.complete("你好，")
        runCurrent()
        stream.accept("Hello, world!", true, options)
        tick(1000)
        assertEquals("你好，", rows[0]?.translated)
        second.complete("你好，世界！")
        runCurrent()
        assertEquals(RealtimeCaption("Hello, world!", "你好，世界！"), rows[0])
    }

    @Test fun translationChunksStayOnTheirOwnWindowAndLateChunksAreIgnored() = runTest {
        lateinit var send: (String) -> Unit
        val gate = CompletableDeferred<String>()
        val stream = RealtimeCaptionTranslation(this, clock = testScheduler.timeSource,
            translate = { _, _, partial -> send = partial; gate.await() },
            publish = { i, line -> rows[i] = line }, report = { issues.add(it) })
        stream.accept("hello", true, options)
        tick(1500)
        stream.accept("next", false, options)
        send("你")
        runCurrent()
        assertEquals(RealtimeCaption("hello", "你", pending = true), rows[0])
        assertEquals("next", rows[1]?.original)
        gate.complete("你好")
        runCurrent()
        send("late")
        runCurrent()
        assertEquals(RealtimeCaption("hello", "你好"), rows[0])
    }

    @Test fun slowerEnginesSkipWaitingWorkWithoutErasingOriginals() = runTest {
        val gate = CompletableDeferred<Unit>()
        val stream = pipeline { gate.await(); "译 $it" }
        stream.accept("第一", true, options)
        tick(1500)
        stream.accept("第二", true, options)
        stream.accept("第三", true, options)
        gate.complete(Unit)
        stream.finish()
        assertEquals(listOf("第一", "第三"), calls)
        assertEquals(RealtimeCaption("第二"), rows[1])
        assertEquals(RealtimeCaption("第三", "译 第三"), rows[2])
    }

    @Test fun slowPreviewCannotRestorePendingStateAfterItsCorrectionWasSkipped() = runTest {
        val gate = CompletableDeferred<String>()
        val stream = pipeline { if (it == "前，") gate.await() else "新译" }
        stream.accept("前，", false, options)
        runCurrent()
        stream.accept("前句。", true, options)
        stream.accept("后句。", true, options)
        gate.complete("旧译")
        tick(1000)
        assertEquals(RealtimeCaption("前句。"), rows[0])
        assertEquals(RealtimeCaption("后句。", "新译"), rows[1])
    }

    @Test fun resetCancelsFallbackWithoutOpeningASecondImmediateRequest() = runTest {
        val stream = pipeline()
        stream.accept("开始！", true, options)
        runCurrent()
        stream.accept("旧草稿", false, options)
        tick(200)
        stream.reset()
        stream.accept("新语言。", true, options.copy(target = PageTranslationLanguage.ENGLISH))
        tick(799)
        assertEquals(listOf("开始！"), calls)
        tick(1)
        assertEquals(listOf("开始！", "新语言。"), calls)
        tick(2000)
        assertEquals(2, calls.size)
    }

    @Test fun echoedFinalAndFailedFinalLeaveOnlyOriginals() = runTest {
        val stream = pipeline { if (it == "final") error("offline") else it }
        stream.accept("ABC", true, options)
        tick(1500)
        assertEquals(RealtimeCaption("ABC"), rows[0])
        stream.accept("final", true, options)
        tick(1500)
        assertEquals(RealtimeCaption("final"), rows[1])
        assertEquals(listOf(PageTranslationIssue.UNAVAILABLE), issues)
    }

    @Test fun noRequestsForSameLanguageOrDisabledAndBlankFinalRemovesOnlyDraft() = runTest {
        val stream = pipeline()
        stream.accept("甲", true, null)
        stream.accept("乙", true, options.copy(source = options.target))
        stream.accept("临时", false, null)
        stream.accept("", true, null)
        runCurrent()
        assertTrue(calls.isEmpty())
        assertEquals(listOf("甲", "乙"), rows.values.map { it.original })
        stream.accept("丙", true, null)
        assertEquals("丙", rows.getValue(2).original)
    }

    @Test fun rateLimitFallsBackToOriginalAndPausesFurtherRequests() = runTest {
        val stream = pipeline { throw TranslationServiceException(PageTranslationIssue.RATE_LIMIT) }
        stream.accept("第一句", true, options)
        tick(1500)
        stream.accept("第二句", true, options)
        runCurrent()
        stream.accept("第三句", true, options)
        runCurrent()
        assertEquals(listOf("第一句"), calls)
        assertEquals(listOf(PageTranslationIssue.RATE_LIMIT), issues)
        assertEquals(listOf("第一句", "第二句", "第三句"), rows.values.map { it.display(true, false) })
    }

    @Test fun languageChangeCancelsOldTranslationAndQueuedRequests() = runTest {
        val gate = CompletableDeferred<String>()
        val stream = pipeline { if (it == "旧") gate.await() else "new" }
        stream.accept("旧", true, options)
        tick(1500)
        stream.accept("排队", true, options)
        stream.reset()
        stream.accept("新", true, options.copy(target = PageTranslationLanguage.ENGLISH))
        gate.complete("late")
        tick(1500)
        assertEquals(listOf("旧", "新"), calls)
        assertEquals(RealtimeCaption("旧"), rows[0])
        assertEquals(RealtimeCaption("新", "new"), rows[2])
        assertTrue(issues.isEmpty())
    }
}
