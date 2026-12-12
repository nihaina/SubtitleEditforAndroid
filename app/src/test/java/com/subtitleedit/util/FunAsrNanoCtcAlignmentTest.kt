package com.subtitleedit.util

import java.nio.FloatBuffer
import org.junit.Assert.assertEquals
import org.junit.Test

class FunAsrNanoCtcAlignmentTest {
    @Test
    fun unalignableTextReturnsNoTokenSpans() {
        val spans = FunAsrNanoCtcAlignment.align(
            text = "。",
            targets = emptyList(),
            logits = FloatBuffer.wrap(FloatArray(0)),
            frameCount = 0,
            sampleCount = 16000,
        )

        assertEquals(emptyList<FunAsrNanoRecognizer.TokenSpan>(), spans)
    }

    @Test
    fun viterbiSpansFollowLogitsAndReattachIgnoredPunctuation() {
        val text = "AB."
        val targets = listOf(
            FunAsrNanoCtcTokenizer.Token(10, byteArrayOf('A'.code.toByte()), 0, 1),
            FunAsrNanoCtcTokenizer.Token(20, byteArrayOf('B'.code.toByte()), 1, 2),
        )
        val frames = 4
        val logits = FloatArray(frames * FunAsrNanoRecognizer.CTC_CLASSES) { -10f }
        logits[10] = 10f
        logits[FunAsrNanoRecognizer.CTC_CLASSES + 60_514] = 10f
        logits[2 * FunAsrNanoRecognizer.CTC_CLASSES + 20] = 10f
        logits[3 * FunAsrNanoRecognizer.CTC_CLASSES + 20] = 10f

        val spans = FunAsrNanoCtcAlignment.align(
            text = text,
            targets = targets,
            logits = FloatBuffer.wrap(logits),
            frameCount = frames,
            sampleCount = 6_400,
        )

        assertEquals(listOf("A", "B."), spans.map(FunAsrNanoRecognizer.TokenSpan::text))
        assertEquals(listOf(0L, 120L), spans.map(FunAsrNanoRecognizer.TokenSpan::startTimeMs))
        assertEquals(listOf(60L, 240L), spans.map(FunAsrNanoRecognizer.TokenSpan::endTimeMs))
        assertEquals(text, spans.joinToString("") { it.text })
    }
}
