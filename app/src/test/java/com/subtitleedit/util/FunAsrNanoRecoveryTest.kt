package com.subtitleedit.util

import com.subtitleedit.util.WhisperRecognizer.SubtitleSegment
import java.nio.FloatBuffer
import java.util.concurrent.CancellationException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class FunAsrNanoRecoveryTest {
    private val runaway = "前の言葉" + "ー".repeat(290)
    private val start = 4_126_272L
    private val end = 4_136_192L

    @Test
    fun normalRepetitionAndShortVowelsDoNotRetry() {
        for (text in listOf("", "いけいけくるくるくる。びくびくぞわぞわじん。", "あ" + "ー".repeat(23), "不必担心啊".repeat(5))) {
            val result = FunAsrNanoRecovery.recoverText(text, { error("unexpected retry") }, { throw it })
            assertEquals(text, result)
        }
    }

    @Test
    fun runawayLongVowelIsReplacedByOneQuickPass() {
        var attempts = 0
        val replacement = "前の言葉と続き。"
        val result = FunAsrNanoRecovery.recoverText(runaway, {
            attempts++
            " $replacement "
        }, { throw it })

        assertEquals(1, attempts)
        assertEquals(replacement, result)
    }

    @Test
    fun suffixLimitsAndPunctuationAreRespected() {
        assertEquals("前ーん", FunAsrNanoRecovery.withoutRepeatLoop("前" + "ーん".repeat(12) + "。"))
        assertEquals("前！", FunAsrNanoRecovery.withoutRepeatLoop("前" + "！".repeat(24)))
        assertEquals("", FunAsrNanoRecovery.withoutRepeatLoop("ー".repeat(24)))
        assertEquals("前abcd", FunAsrNanoRecovery.withoutRepeatLoop("前" + "abcd".repeat(6)))
        val phrase = "abcdefghijklmnop"
        assertEquals(phrase, FunAsrNanoRecovery.withoutRepeatLoop(phrase.repeat(6)))
        assertNull(FunAsrNanoRecovery.withoutRepeatLoop((phrase + "q").repeat(6)))
        assertNull(FunAsrNanoRecovery.withoutRepeatLoop("あ".repeat(24) + "その後の言葉"))
    }

    @Test
    fun unusableRetryKeepsPrefixWithoutRepeatingAgain() {
        for (retry in listOf(null, "  ", "……。", "ー", "別の文" + "んー".repeat(50))) {
            var attempts = 0
            val result = FunAsrNanoRecovery.recoverText(runaway, { attempts++; retry }, { throw it })
            assertEquals(1, attempts)
            assertEquals("前の言葉ー", result)
        }
    }

    @Test
    fun failedRetryKeepsPrefixAndReportsFailure() {
        val issue = IllegalStateException("retry failed")
        var reported: Exception? = null
        val result = FunAsrNanoRecovery.recoverText(runaway, { throw issue }, { reported = it })
        assertEquals(issue, reported)
        assertEquals("前の言葉ー", result)
    }

    @Test(expected = CancellationException::class)
    fun cancellationDuringRetryPropagates() {
        FunAsrNanoRecovery.recoverText(runaway, { throw CancellationException() }, { error("cancelled") })
    }

    @Test
    fun insufficientCtcFramesKeepTextAtOriginalBounds() {
        var failure: Exception? = null
        val segments = FunAsrNanoRecovery.alignOrKeepText("AA", start, end, { failure = it }) {
            val targets = List(2) { FunAsrNanoCtcTokenizer.Token(10, byteArrayOf(65), it, it + 1) }
            FunAsrNanoCtcAlignment.align("AA", targets, FloatBuffer.allocate(0), frameCount = 2, sampleCount = 1920)
            error("Adjacent identical targets need a blank frame")
        }
        assertEquals("音频过短，无法对齐识别文本", failure?.message)
        assertEquals(listOf(SubtitleSegment(start, end, "AA")), segments)
    }

    @Test
    fun emptySpansKeepRecoveredTextAndEmptyTextProducesNoSubtitle() {
        val text = FunAsrNanoRecovery.recoverText(runaway, { "修正後の文章" }, { throw it })
        val result = FunAsrNanoRecovery.alignOrKeepText(text, start, end, { throw it }) { emptyList() }
        assertEquals(listOf(SubtitleSegment(start, end, "修正後の文章")), result)
        val blank = FunAsrNanoRecovery.alignOrKeepText(" ", start, end, { throw it }) { error("unexpected CTC") }
        assertEquals(emptyList<SubtitleSegment>(), blank)
    }

    @Test
    fun successfulAlignmentKeepsTokenTimes() {
        val aligned = listOf(SubtitleSegment(start + 80, end - 400, "言葉"))
        assertEquals(aligned, FunAsrNanoRecovery.alignOrKeepText("言葉", start, end, { throw it }) { aligned })
    }

    @Test(expected = CancellationException::class)
    fun cancellationDuringAlignmentPropagates() {
        FunAsrNanoRecovery.alignOrKeepText("言葉", start, end, { error("cancelled") }) {
            throw CancellationException()
        }
    }
}
