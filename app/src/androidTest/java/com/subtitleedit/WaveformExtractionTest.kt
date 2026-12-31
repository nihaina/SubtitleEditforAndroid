package com.subtitleedit

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.arthenica.ffmpegkit.FFmpegKit
import com.subtitleedit.audio.FfmpegWaveformExtractor
import com.subtitleedit.audio.WaveformAudioSource
import com.subtitleedit.repository.DefaultMediaRepository
import com.subtitleedit.util.FfprobeMediaInformation
import com.subtitleedit.util.settings.ExtractAudioFormat
import com.subtitleedit.util.settings.WaveformSettings
import java.io.File
import java.io.IOException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class WaveformExtractionTest {
    @Test fun mp3PlaybackPcmIsReusedOnlyForDefaultPeaksAndFallsBackIfRemoved() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val directory = File(context.cacheDir, "wave-mp3-" + System.nanoTime()).apply { check(mkdir()) }
        val input = File(directory, "markers.mp3")
        val repository = DefaultMediaRepository(directory)
        try {
            val result = FFmpegKit.executeWithArguments(arrayOf(
                "-hide_banner", "-loglevel", "error",
                "-f", "lavfi", "-i", "aevalsrc=sin(2*PI*880*t)*between(t\\,31\\,31.1):s=48000:d=32",
                "-ac", "2", "-c:a", "libmp3lame", "-q:a", "3", input.path
            ))
            assertTrue(result.getOutput(), result.getReturnCode()?.isValueSuccess() == true)
            val prepared = repository.prepareAudio(input)
            assertTrue(prepared.wasFixed)
            val options = WaveformSettings()
            val source = WaveformAudioSource(input, 0, options, prepared.playbackFile)
            suspend fun data(audio: WaveformAudioSource) =
                audio.waveform(directory, 30_000, 32_000).forPixels(1200f).data
            val expected = data(WaveformAudioSource(prepared.playbackFile, 0, options))
            val peaks = data(source)
            assertArrayEquals(expected, peaks, 1f / 32768)
            val missing = source.copy(file = File(directory, "missing.mp3"))
            assertArrayEquals(peaks, data(missing), 0f)
            for (other in listOf(
                missing.copy(options = options.copy(sampleRate = 16000)),
                missing.copy(options = options.copy(audioFormat = ExtractAudioFormat.FLAC)),
                missing.copy(streamIndex = 1)
            )) {
                assertTrue(runCatching { data(other) }.exceptionOrNull() is IOException)
            }
            repository.release()
            assertFalse(prepared.playbackFile.exists())
            val fromOriginal = data(source)
            assertTrue(peaks.any { it > 0.1f })
            assertEquals(peaks.indexOfFirst { it > 0.1f }, fromOriginal.indexOfFirst { it > 0.1f })
            assertEquals(listOf(input.name), directory.list()?.toList())
        } finally {
            repository.release()
            directory.deleteRecursively()
        }
    }

    @Test fun selectedTrackKeepsMediaTimeAcrossLeadingSilenceGapsAndEarlyEof() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val directory = File(context.cacheDir, "wave-time-" + System.nanoTime()).apply { check(mkdir()) }
        val input = File(directory, "markers.mkv")
        try {
            // Track 1 is silent. Track 2 runs from 3 to 15 s. Track 3 loses both long and short bursts.
            val result = FFmpegKit.executeWithArguments(arrayOf(
                "-hide_banner", "-loglevel", "error",
                "-f", "lavfi", "-i", "color=c=black:s=64x64:r=2:d=65",
                "-f", "lavfi", "-i", "anullsrc=r=16000:cl=mono:d=56",
                "-itsoffset", "3", "-f", "lavfi", "-i", "aevalsrc=sin(2*PI*880*t)*between(t\\,3\\,3.1):s=48000:d=12",
                "-f", "lavfi", "-i", "aevalsrc=sin(2*PI*880*t)*between(t\\,44\\,44.1):s=48000:d=60",
                "-itsoffset", "600", "-f", "lavfi", "-i", "sine=frequency=440:sample_rate=48000:duration=1",
                "-map", "0:v", "-map", "1:a", "-map", "2:a", "-map", "3:a", "-map", "4:a",
                "-filter:a:2", "aselect='not(between(t,36,41)+between(t,42,42.05))'",
                "-c:v", "mpeg4", "-c:a", "pcm_s16le", input.path
            ))
            assertTrue(result.getOutput(), result.getReturnCode()?.isValueSuccess() == true)

            suspend fun peaks(track: Int?, start: Long, end: Long, settings: WaveformSettings = WaveformSettings()): FloatArray {
                val data = WaveformAudioSource(input, track, settings).waveform(directory, start, end)
                    .forPixels(100_000f).data
                val samples = ((end - start) * 44_100L + 500L) / 1000L
                assertEquals(((samples + 127L) / 128L * 2L).toInt(), data.size)
                return data
            }
            fun assertMarker(expectedMs: Long, start: Long, data: FloatArray) {
                val first = data.indexOfFirst { it > 0.1f }
                assertTrue(first >= 0)
                val time = start + (first / 2) * 128_000L / 44_100L
                assertEquals(expectedMs.toDouble(), time.toDouble(), 5.0)
            }
            assertTrue(peaks(null, 0, 30_000).all { it == 0f })
            assertMarker(6000, 0, peaks(2, 0, 30_000))
            assertTrue(peaks(2, 30_000, 60_000).all { it == 0f })
            assertMarker(44_000, 30_000, peaks(3, 30_000, 60_000))
            assertTrue(peaks(4, 0, 30_000).all { it == 0f })
            assertMarker(600_000, 600_000, peaks(4, 600_000, 601_000))
            for (format in ExtractAudioFormat.entries) {
                val settings = WaveformSettings(audioFormat = format, sampleRate = 16000)
                assertMarker(6000, 0, peaks(2, 0, 30_000, settings))
            }
            for (ms in listOf(1L, 5L, 1111L, 5000L)) {
                assertTrue(peaks(2, 60_000, 60_000 + ms).all { it == 0f })
            }
            assertEquals(listOf(input.name), directory.list()?.toList())
        } finally {
            directory.deleteRecursively()
        }
    }

    @Test fun cancelledOrFailedRequestsReleaseTheirOutputsAndAllowAnotherDecode() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val directory = File(context.cacheDir, "wave-cancel-" + System.nanoTime()).apply { check(mkdir()) }
        val input = File(directory, "tone.wav")
        try {
            val result = FFmpegKit.executeWithArguments(arrayOf("-f", "lavfi", "-i",
                "sine=frequency=440:sample_rate=48000:duration=30", "-c:a", "pcm_s16le", input.path))
            assertTrue(result.getReturnCode()?.isValueSuccess() == true)
            val direct = WaveformAudioSource(input, 0, WaveformSettings())
            val staged = WaveformAudioSource(input, 0, WaveformSettings(audioFormat = ExtractAudioFormat.M4A))
            withTimeout(15_000) {
                for (source in listOf(direct, staged)) {
                    for (waitMs in listOf(0L, 1L, 5L, 10L)) {
                        val job = launch(start = CoroutineStart.UNDISPATCHED) {
                            source.waveform(directory, 0, 30_000)
                        }
                        delay(waitMs)
                        job.cancelAndJoin()
                        assertEquals(listOf(input.name), directory.list()?.toList())
                    }
                }
                val invalid = WaveformAudioSource(input, 99, WaveformSettings())
                val error = runCatching { invalid.waveform(directory, 0, 1000) }.exceptionOrNull()
                assertTrue(error is IOException)
                assertTrue(direct.waveform(directory, 0, 1000).forPixels(1200f).data.any { it > 0.1f })
                assertEquals(listOf(input.name), directory.list()?.toList())
            }
        } finally {
            directory.deleteRecursively()
        }
    }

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
                    val data = FfmpegWaveformExtractor.generateWaveformChunk(audio, 1000)
                    assertEquals("$format", 345 * 2, data.size)
                }
                assertEquals(listOf(input.name), directory.list()?.toList())
            }
        } finally {
            directory.deleteRecursively()
        }
    }
}
