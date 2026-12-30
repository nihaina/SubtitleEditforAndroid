package com.subtitleedit.util.realtime

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class RealtimeSpeechBufferTest {
    private val length = RealtimeSpeechBuffer.SEGMENT_SAMPLES

    @Test fun previewsGrowDuringSilenceAndExpireOnlyAtFixedBoundary() {
        val buffer = RealtimeSpeechBuffer()
        val silence = FloatArray(length)
        assertNull(buffer.append(silence, 0, 6399))
        assertNull(buffer.takePreview())
        assertNull(buffer.append(silence, 6399, 1))
        val first = checkNotNull(buffer.takePreview())
        assertEquals(6400, first.samples.size)
        assertNull(buffer.takePreview())
        buffer.append(silence, 6400, 512)
        assertEquals(6912, buffer.takePreview()!!.samples.size)
        assertTrue(buffer.isCurrent(first))
        val final = checkNotNull(buffer.append(silence, 6912, buffer.remaining))
        assertEquals(0L, final.start)
        assertEquals(32_000, final.samples.size)
        assertFalse(buffer.isCurrent(first))
        assertNull(buffer.flush())
        assertNull(buffer.takePreview())
    }

    @Test fun unalignedReadsAndTailPreserveEverySampleOnce() {
        val buffer = RealtimeSpeechBuffer()
        val audio = FloatArray(2 * length + 317) { it.toFloat() }
        val segments = mutableListOf<RealtimeSpeechSegment>()
        for (begin in audio.indices step 777) {
            var offset = begin
            val end = minOf(begin + 777, audio.size)
            while (offset < end) {
                val count = minOf(buffer.remaining, end - offset)
                buffer.append(audio, offset, count)?.let(segments::add)
                offset += count
            }
        }
        segments += checkNotNull(buffer.flush())
        assertNull(buffer.flush())
        assertEquals(listOf(0L, 32_000L, 64_000L), segments.map { it.start })
        assertEquals(listOf(length, length, 317), segments.map { it.samples.size })
        segments.forEach {
            val start = it.start.toInt()
            assertArrayEquals(audio.copyOfRange(start, start + it.samples.size), it.samples, 0f)
        }
    }
}
