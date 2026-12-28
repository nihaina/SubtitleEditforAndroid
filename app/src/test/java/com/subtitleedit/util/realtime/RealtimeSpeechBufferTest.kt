package com.subtitleedit.util.realtime

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class RealtimeSpeechBufferTest {
    private val frame = FloatArray(512) { 1f }

    @Test fun retainsOnsetWhileIgnoringSilenceAndAvoidingDuplicatePreviews() {
        val buffer = RealtimeSpeechBuffer(0.25f)
        repeat(100) { buffer.append(FloatArray(512), false) }
        assertNull(buffer.takePreview())
        repeat(8) { buffer.append(frame, false) }
        buffer.append(frame, true)
        repeat(6) { buffer.append(frame, true) }
        assertNull(buffer.takePreview())
        buffer.append(frame, true)
        val first = checkNotNull(buffer.takePreview())
        assertEquals(6400 + 7 * 512, first.samples.size)
        assertEquals(16 * 512, first.samples.count { it == 1f })
        assertNull(buffer.takePreview())
        repeat(12) { buffer.append(frame, true) }
        val latest = checkNotNull(buffer.takePreview())
        assertEquals(first.samples.size + 12 * 512, latest.samples.size)
        assertTrue(buffer.isCurrent(first))
        buffer.clear()
        assertFalse(buffer.isCurrent(latest))
        assertNull(buffer.takePreview())
        repeat(8) { buffer.append(frame, true) }
        assertEquals(8 * 512, checkNotNull(buffer.takePreview()).samples.size)
        assertFalse(buffer.isCurrent(first))
    }

    @Test fun honorsLongerVadTriggerAndExtendsThroughContinuousSpeech() {
        val buffer = RealtimeSpeechBuffer(1f)
        repeat(60) { buffer.append(frame, false) }
        repeat(120) { buffer.append(frame, true) }
        assertEquals(16_000 + 1024 + 119 * 512, checkNotNull(buffer.takePreview()).samples.size)
    }
}
