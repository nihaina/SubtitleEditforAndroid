package com.subtitleedit

import com.subtitleedit.audio.FfmpegWaveformExtractor
import com.subtitleedit.audio.WaveformAudioSource
import com.subtitleedit.util.settings.ExtractAudioFormat
import com.subtitleedit.util.settings.WaveformSettings
import com.subtitleedit.util.settings.WaveformTapAction
import java.io.ByteArrayInputStream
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

    @Test fun inMemoryPeaksRetainTheLastPartialFrameWithOddReads() {
        val pcm = ByteBuffer.allocate(129 * 2).order(ByteOrder.LITTLE_ENDIAN)
        pcm.putShort(Short.MIN_VALUE).putShort(16384)
        repeat(126) { pcm.putShort(0) }
        pcm.putShort(-8192)
        val input = object : ByteArrayInputStream(pcm.array()) {
            override fun read(b: ByteArray, off: Int, len: Int) = super.read(b, off, minOf(7, len))
        }
        assertArrayEquals(floatArrayOf(0.5f, 1f, 0.25f, 0.25f), FfmpegWaveformExtractor.readAmplitudes(input), 0f)
    }

    @Test fun sixTapActionsHaveDistinctEffects() {
        assertEquals(listOf("000", "100", "010", "110", "101", "111"), WaveformTapAction.entries.map { action ->
            listOf(action.pause, action.center, action.select).joinToString("") { if (it) "1" else "0" }
        })
    }
}
