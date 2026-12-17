package com.subtitleedit.util

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.k2fsa.sherpa.onnx.SileroVadModelConfig
import com.k2fsa.sherpa.onnx.Vad
import com.k2fsa.sherpa.onnx.VadModelConfig
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.CancellationException
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class VadFrameReaderNativeTest {
    @Test
    fun pcmBlocksMatchFrameCallsAcrossStereoBoundariesAndTail() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val file = File.createTempFile("vad-frames", ".wav", context.cacheDir)
        val config = VadModelConfig(sileroVadModelConfig = SileroVadModelConfig(model = "silero_vad.onnx"))
        val vad = Vad(context.assets, config)
        try {
            file.writeBytes(stereoWav(8192 * 3 + 511))
            Pcm16WavReader(file).use { reader ->
                val expected = FloatArray((reader.totalSamples / 512).toInt()) { i ->
                    vad.compute(reader.readRange(i * 512L, 512))
                }
                vad.reset()
                val actual = VadFrameReader.probabilities(reader, vad) { false }
                assertArrayEquals(expected, actual, 0f)

                vad.reset()
                val start = 37L
                val end = reader.totalSamples - 11
                val reference = mutableListOf<Pair<Long, Int>>()
                fun drain() {
                    while (!vad.empty()) {
                        val segment = vad.front()
                        reference += segment.start to segment.samples.size
                        vad.pop()
                    }
                }
                for (cursor in start until end step 512L) {
                    vad.acceptWaveform(reader.readRange(cursor, minOf(512L, end - cursor).toInt()))
                    drain()
                }
                vad.flush()
                drain()
                vad.reset()
                val ranges = mutableListOf<Pair<Long, Int>>()
                VadFrameReader.forEachSpeechSegment(reader, vad, start, end) { first, count ->
                    ranges += first to count
                }
                assertEquals(reference, ranges)

                vad.reset()
                var checks = 0
                val error = runCatching {
                    VadFrameReader.probabilities(reader, vad) { ++checks == 2 }
                }.exceptionOrNull()
                assertTrue(error is CancellationException)
            }
        } finally {
            vad.release()
            file.delete()
        }
    }

    private fun stereoWav(samples: Int): ByteArray {
        val bytes = samples * 4
        return ByteBuffer.allocate(44 + bytes).order(ByteOrder.LITTLE_ENDIAN).apply {
            put("RIFF".toByteArray())
            putInt(36 + bytes)
            put("WAVEfmt ".toByteArray())
            putInt(16)
            putShort(1)
            putShort(2)
            putInt(16000)
            putInt(64000)
            putShort(4)
            putShort(16)
            put("data".toByteArray())
            putInt(bytes)
            repeat(samples) {
                putShort((it * 151).toShort())
                putShort((it * 419 - 32768).toShort())
            }
        }.array()
    }
}
