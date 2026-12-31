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
        assertNull(buffer.takePreview(0, false))
        assertNull(buffer.append(silence, 6399, 1))
        val first = checkNotNull(buffer.takePreview(0, false))
        assertEquals(6400, first.samples.size)
        assertNull(buffer.takePreview(0, false))
        buffer.append(silence, 6400, 512)
        assertNull(buffer.takePreview(0, false))
        buffer.append(silence, 6912, 2688)
        assertEquals(9600, buffer.takePreview(0, false)!!.samples.size)
        assertTrue(buffer.isCurrent(first))
        val final = checkNotNull(buffer.append(silence, 9600, buffer.remaining))
        assertEquals(0L, final.start)
        assertEquals(32_000, final.samples.size)
        assertFalse(buffer.isCurrent(first))
        assertNull(buffer.flush())
        assertNull(buffer.takePreview(final.end, true))
    }

    @Test fun previewTicksFollowPcmEvenWhenReadsAreNotAligned() {
        val ticks = mutableListOf<Int>()
        var captured = 0
        val buffer = RealtimeSpeechBuffer { ticks += captured }
        val frame = FloatArray(RealtimeSpeechBuffer.WINDOW_SIZE)
        while (captured < length) {
            val count = minOf(frame.size, buffer.remaining)
            captured += count
            buffer.append(frame, 0, count)
        }
        // Each 200 ms boundary wakes once on the first available PCM frame.
        // The tenth is already a full block and must not trigger a second decode.
        assertEquals(listOf(3584, 6656, 9728, 12800, 16384, 19456, 22528, 25600, 29184), ticks)
    }

    @Test fun slowDecoderConsumesOnlyTheNewestTickAndNeverPreviewsPastAQueuedBlock() {
        var ticks = 0
        val buffer = RealtimeSpeechBuffer { ticks++ }
        val pcm = FloatArray(length) { it.toFloat() }
        buffer.append(pcm, 0, 6400)
        val first = checkNotNull(buffer.takePreview(0, false))
        buffer.append(pcm, 6400, 3200)
        buffer.append(pcm, 9600, 3200)
        buffer.append(pcm, 12800, 400)
        assertEquals(3, ticks)
        val latest = checkNotNull(buffer.takePreview(0, false))
        assertArrayEquals(pcm.copyOf(13200), latest.samples, 0f)
        assertNull(buffer.takePreview(0, false))
        val block = checkNotNull(buffer.append(pcm, 13200, buffer.remaining))
        assertFalse(buffer.isCurrent(first))
        assertFalse(buffer.isCurrent(latest))
        buffer.append(pcm, 0, 3200)
        assertNull(buffer.takePreview(0, true))
        assertNull(buffer.takePreview(block.end, false))
        // A continuing utterance already has context, so 200 ms of new PCM suffices.
        val continued = checkNotNull(buffer.takePreview(block.end, true))
        assertEquals(block.end, continued.start)
        assertEquals(3200, continued.samples.size)
        val tail = checkNotNull(buffer.flush())
        assertFalse(buffer.isCurrent(continued))
        assertEquals(block.end + 3200, tail.end)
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
