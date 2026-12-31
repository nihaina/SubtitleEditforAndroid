package com.subtitleedit

import com.subtitleedit.audio.FfmpegWaveformExtractor
import com.subtitleedit.audio.WaveformAudioSource
import com.subtitleedit.audio.WaveformPeaks
import com.subtitleedit.util.settings.ExtractAudioFormat
import com.subtitleedit.util.settings.WaveformSettings
import com.subtitleedit.util.settings.WaveformTapAction
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import org.junit.Assert.*
import org.junit.Test

class WaveformSettingsTest {
    @Test fun allCombinationsUseTheSelectedTrackRateAndOnlyApplicableBitrates() {
        for (format in ExtractAudioFormat.entries) for (rate in WaveformSettings.SAMPLE_RATES) {
            for (bitrate in WaveformSettings.BITRATES) {
                val settings = WaveformSettings(audioFormat = format, sampleRate = rate, bitrateKbps = bitrate)
                val input = WaveformAudioSource(File("test name.mp4"), 3, settings)
                val args = input.arguments(30_050, 31_156, File("test.${format.extension}")).toList()
                fun option(key: String) = args.indexOf(key).takeIf { it >= 0 }?.let { args[it + 1] }
                assertEquals("30.050", option("-ss"))
                assertEquals("1.106", option("-t"))
                assertEquals("0:3", option("-map"))
                assertEquals(format.codec, option("-c:a"))
                assertEquals(rate.takeUnless { it == 0 }?.toString(), option("-ar"))
                assertEquals(if (format.hasBitrate) "${bitrate}k" else null, option("-b:a"))
            }
        }
    }

    @Test fun directPcmRetainsTheLastPartialFrame() {
        val pcm = ByteBuffer.allocateDirect(129 * 2).order(ByteOrder.LITTLE_ENDIAN)
        pcm.putShort(Short.MIN_VALUE).putShort(16384)
        repeat(126) { pcm.putShort(0) }
        pcm.putShort(-8192)
        pcm.flip()
        assertArrayEquals(floatArrayOf(0.5f, 1f, 0.25f, 0.25f),
            FfmpegWaveformExtractor.readAmplitudes(pcm.asReadOnlyBuffer()), 0f)
        pcm.limit(pcm.limit() - 1)
        assertThrows(IllegalArgumentException::class.java) { FfmpegWaveformExtractor.readAmplitudes(pcm) }
    }

    @Test fun peaksStayAlignedAcrossDirectBufferBatches() {
        val pcm = ByteBuffer.allocateDirect(2 * (128 * 128 + 1)).order(ByteOrder.LITTLE_ENDIAN)
        pcm.putShort(pcm.capacity() - 4, 16384)
        pcm.putShort(pcm.capacity() - 2, Short.MIN_VALUE)
        val peaks = FfmpegWaveformExtractor.readAmplitudes(pcm)
        assertEquals(129 * 2, peaks.size)
        assertArrayEquals(floatArrayOf(0.5f, 0f, 1f, 1f), peaks.copyOfRange(254, 258), 0f)
    }

    @Test fun coarsePeaksPreserveBothExtremaAndPartialGroupsWithoutLosingZoomDetail() {
        val full = FloatArray(513 * 2)
        full[0] = 0.75f
        full[7] = 1f
        full[8] = 0.5f
        full[full.lastIndex] = 0.25f
        val peaks = WaveformPeaks(full)
        val level = peaks.forPixels(30f)
        val coarse = level.data
        assertEquals(129 * 2, coarse.size)
        assertArrayEquals(floatArrayOf(0.75f, 1f, 0.5f, 0f), coarse.copyOf(4), 0f)
        assertEquals(0.25f, coarse.last(), 0f)
        assertEquals(44.1 / 512, level.framesPerMs, 1e-12)
        assertSame(full, peaks.forPixels(500f).data)
        assertEquals((full.size + coarse.size) * Float.SIZE_BYTES, peaks.byteCount)
    }

    @Test fun sixTapActionsHaveDistinctEffects() {
        assertEquals(listOf("000", "100", "010", "110", "101", "111"), WaveformTapAction.entries.map { action ->
            listOf(action.pause, action.center, action.select).joinToString("") { if (it) "1" else "0" }
        })
    }
}
