package com.subtitleedit.util.asr

import org.junit.Assert.assertEquals
import org.junit.Test

class SpeechBoundsTest {
    @Test fun rejectShortBurstsAndPreservePrerollAndFinalSamples() {
        val output = mutableListOf<Pair<Long, Int>>()
        val config = SileroVadConfig("model", minSpeechDuration = .064f, minSilenceDuration = .064f)
        val detector = SpeechBounds(config, 576) { start, n -> output += start to n }
        repeat(2) { detector.accept(.8f) }
        repeat(6) { detector.accept(0f) }
        detector.flush(0)
        assertEquals(emptyList<Pair<Long, Int>>(), output)
        repeat(4) { detector.accept(.9f) }
        detector.flush(137)
        assertEquals(listOf(3456L to 2825), output)
        detector.reset()
        repeat(3) { detector.accept(.9f) }
        repeat(3) { detector.accept(.1f) }
        detector.flush(0)
        assertEquals(0L to 2048, output.last())
    }

    @Test fun hysteresisDoesNotEndSpeechInOneQuietFrame() {
        val output = mutableListOf<Int>()
        val detector = SpeechBounds(SileroVadConfig("", minSpeechDuration = .032f), 512) { _, n -> output += n }
        listOf(.8f, .8f, .2f, .48f, .8f, .36f, .4f).forEach(detector::accept)
        detector.flush(0)
        assertEquals(listOf(3584), output)
    }
}
