package com.subtitleedit.util.realtime

import com.subtitleedit.translation.PageTranslationIssue
import com.subtitleedit.translation.PageTranslationLanguage
import com.subtitleedit.translation.PageTranslationOptions
import com.subtitleedit.translation.TranslationServiceException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.yield
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class RealtimeCaptionTranslationTest {
    private val options = PageTranslationOptions(source = PageTranslationLanguage.JAPANESE)
    private val rows = mutableMapOf<Int, RealtimeCaption>()
    private val calls = mutableListOf<String>()
    private val issues = mutableListOf<PageTranslationIssue>()

    private fun CoroutineScope.pipeline(
        respond: suspend (String) -> String = { "译文" },
    ) = RealtimeCaptionTranslation(
        scope = this,
        translate = { text, _ -> calls += text; respond(text) },
        publish = { index, line ->
            if (line.original.isEmpty()) rows.remove(index) else rows[index] = line
        },
        report = { issues.add(it) },
        previewDelayMillis = 0,
    )

    @Test fun revisionsReplaceOneRowAndIdenticalFinalReusesTheResult() = runBlocking {
        val stream = pipeline()
        stream.accept("こ", false, options)
        stream.accept("こんにちは", false, options)
        yield()
        stream.accept("こんにちは", true, options)
        stream.accept("こんにちは", true, options)
        yield()
        assertEquals(listOf("こんにちは", "こんにちは"), calls)
        assertEquals(listOf(0, 1), rows.keys.toList())
        val line = rows.getValue(0)
        assertEquals("こんにちは\n译文", line.display(true, true))
        assertEquals("译文", line.display(true, false))
        assertEquals("こんにちは", line.display(false, true))
        assertEquals("你好", RealtimeCaption("你好", "你好").display(true, true))
    }

    @Test fun latePreviewCannotOverwriteFinalOrLaterSpeech() = runBlocking {
        val gate = CompletableDeferred<Unit>()
        val stream = pipeline { gate.await(); "译 $it" }
        stream.accept("草稿", false, options)
        yield()
        stream.accept("最终", true, options)
        stream.accept("下一句", true, options)
        assertEquals("下一句", rows.getValue(1).original)
        gate.complete(Unit)
        yield()
        assertEquals(RealtimeCaption("最终", "译 最终"), rows[0])
        assertEquals(RealtimeCaption("下一句", "译 下一句"), rows[1])
        assertEquals(listOf("草稿", "最终", "下一句"), calls)
    }

    @Test fun inFlightPreviewBecomesFinalWithoutRepeatingRequest() = runBlocking {
        val gate = CompletableDeferred<String>()
        val stream = pipeline { gate.await() }
        stream.accept("hello", false, options)
        yield()
        stream.accept("hello", true, options)
        stream.accept("世界", true, null)
        gate.complete("你好")
        yield()
        assertEquals(listOf("hello"), calls)
        assertEquals(RealtimeCaption("hello", "你好"), rows[0])
        assertEquals(RealtimeCaption("世界"), rows[1])
    }

    @Test fun noRequestsForSameLanguageOrDisabledAndBlankFinalRemovesOnlyDraft() = runBlocking {
        val stream = pipeline()
        stream.accept("甲", true, null)
        stream.accept("乙", true, options.copy(source = options.target))
        stream.accept("临时", false, null)
        stream.accept("", true, null)
        yield()
        assertTrue(calls.isEmpty())
        assertEquals(listOf("甲", "乙"), rows.values.map { it.original })
        stream.accept("丙", true, null)
        assertEquals("丙", rows.getValue(2).original)
    }

    @Test fun rateLimitFallsBackToOriginalAndPausesFurtherRequests() = runBlocking {
        val stream = pipeline { throw TranslationServiceException(PageTranslationIssue.RATE_LIMIT) }
        stream.accept("第一句", true, options)
        stream.accept("第二句", true, options)
        yield()
        stream.accept("第三句", true, options)
        yield()
        assertEquals(listOf("第一句"), calls)
        assertEquals(listOf(PageTranslationIssue.RATE_LIMIT), issues)
        assertEquals(listOf("第一句", "第二句", "第三句"), rows.values.map { it.display(true, false) })
    }

    @Test fun languageChangeCancelsOldTranslationAndQueuedRequests() = runBlocking {
        val gate = CompletableDeferred<String>()
        val stream = pipeline { if (it == "旧") gate.await() else "new" }
        stream.accept("旧", true, options)
        yield()
        stream.accept("排队", true, options)
        stream.reset()
        stream.accept("新", true, options.copy(target = PageTranslationLanguage.ENGLISH))
        gate.complete("late")
        yield()
        assertEquals(listOf("旧", "新"), calls)
        assertEquals(RealtimeCaption("旧"), rows[0])
        assertEquals(RealtimeCaption("新", "new"), rows[2])
        assertTrue(issues.isEmpty())
    }
}
