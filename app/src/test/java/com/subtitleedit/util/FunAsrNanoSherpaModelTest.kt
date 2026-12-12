package com.subtitleedit.util

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class FunAsrNanoSherpaModelTest {
    @Test
    fun defaultWindowsLeaveRoomForJapaneseOutputAndKeepTheTail() {
        val seconds = FunAsrNanoSherpaModel.maxSegmentSeconds("") { error("No hotwords to tokenize") }
        assertEquals(20, seconds)
        val ranges = FixedVadSegmenter.plan(30L * 16_000, 30L * 16_000, seconds * 16_000, null, 512)
        assertEquals(
            listOf(FixedVadSegmenter.Range(0, 320_000), FixedVadSegmenter.Range(320_000, 480_000)),
            ranges,
        )
        for (range in ranges) {
            val frames = ((range.endSample - range.startSample) / 160 - 7) / 6 + 1
            assertTrue(26 + frames + 128 <= 512)
        }
    }

    @Test
    fun hotwordsAreCountedAsPresentedToSherpa() {
        val seconds = FunAsrNanoSherpaModel.maxSegmentSeconds(" USB DAC，采样率;;\n 音量回读 ") {
            assertEquals("USB DAC, 采样率, 音量回读", it)
            12
        }
        assertEquals(17, seconds)
    }

    @Test
    fun excessiveHotwordsFailBeforeRecognition() {
        val error = runCatching { FunAsrNanoSherpaModel.maxSegmentSeconds("long list") { 300 } }.exceptionOrNull()
        assertTrue(error is IllegalArgumentException && error.message.orEmpty().contains("热词"))
    }
}
