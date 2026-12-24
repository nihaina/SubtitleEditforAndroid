package com.subtitleedit

import android.content.Context
import com.subtitleedit.util.FfprobeMediaInformation
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.arthenica.ffmpegkit.FFmpegKit
import com.subtitleedit.audio.WaveformAudioSource
import com.subtitleedit.audio.FfmpegWaveformExtractor
import com.subtitleedit.util.settings.ExtractAudioFormat
import com.subtitleedit.util.settings.WaveformSettings
import java.io.File
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class WaveformExtractionTest {
    @Test fun everyFormatDecodesWithTheChosenRateAndLeavesNoChunkFiles() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val directory = File(context.cacheDir, "wave-test-${System.nanoTime()}").apply { check(mkdir()) }
        val input = File(directory, "silent.wav")
        try {
            val result = FFmpegKit.executeWithArguments(arrayOf("-f", "lavfi", "-i",
                "anullsrc=r=44100:cl=stereo", "-t", "2", "-c:a", "pcm_s16le", input.path))
            assertTrue(result.getReturnCode()?.isValueSuccess() == true)
            for (format in ExtractAudioFormat.entries) {
                val rate = if (format == ExtractAudioFormat.WAV) 0 else 48000
                val options = WaveformSettings(audioFormat = format, sampleRate = rate)
                val source = WaveformAudioSource(input, 0, options)
                source.withChunk(directory, 250, 1250) { audio ->
                    assertEquals(format.extension, audio.extension)
                    // Android's FLAC extractor can expose decoded PCM as audio/raw.
                    val track = FfprobeMediaInformation.read(audio.path, directory).getStreams().single()
                    assertEquals(if (rate == 0) 44100 else rate, track.getSampleRate()?.toIntOrNull())
                    assertEquals(when (format) {
                        ExtractAudioFormat.WAV -> "pcm_s16le"
                        ExtractAudioFormat.MP3 -> "mp3"
                        ExtractAudioFormat.M4A -> "aac"
                        ExtractAudioFormat.FLAC -> "flac"
                    }, track.getCodec())
                    val data = FfmpegWaveformExtractor.generateWaveformChunk(context, audio, 1000)
                    assertTrue("$format ${data.size}", data.size in 640..710)
                }
                assertEquals(listOf(input.name), directory.list()?.toList())
            }
        } finally {
            directory.deleteRecursively()
        }
    }
}
