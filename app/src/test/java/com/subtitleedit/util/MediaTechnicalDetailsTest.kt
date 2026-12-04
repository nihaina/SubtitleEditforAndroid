package com.subtitleedit.util

import com.subtitleedit.R
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Test

class MediaTechnicalDetailsTest {
    @Test fun pcmShowsItsStoredBitDepthAndCodec() {
        val info = FfprobeMediaInformation.parse("""
            {
              "streams": [{"index":0,"codec_type":"audio","codec_name":"pcm_s24le","codec_long_name":"PCM signed 24-bit little-endian",
                "sample_rate":"44100","channels":2,"bit_rate":"2116800","bits_per_sample":24,"bits_per_raw_sample":"0"}],
              "format": {"format_name":"wav","duration":"3671.2","bit_rate":"2116800"}
            }
        """.trimIndent())
        val details = MediaTechnicalDetails.fromProbe(File("song.wav"), info, info.getStreams().single(), null)
        assertEquals("1:01:11", formatMediaDuration(details.durationMs))
        assertEquals(mapOf(
            R.string.media_details_bitrate to "2116 kbps",
            R.string.media_details_sample_rate to "44100 Hz",
            R.string.media_details_bit_depth to "24 bit",
            R.string.media_details_format to "WAV",
            R.string.media_details_codec to "PCM signed 24-bit little-endian",
            R.string.media_details_channels to "立体声"
        ), details.properties(isVideo = false).associate { it.label to it.value })
    }

    @Test fun validRawBitsTakePrecedenceOverPaddedStorageBits() {
        val info = FfprobeMediaInformation.parse("""
            {"streams": [{"index":0,"codec_type":"audio","codec_name":"pcm_s32le",
                "bits_per_sample":32,"bits_per_raw_sample":"24","sample_fmt":"s32"}]}
        """.trimIndent())
        val details = MediaTechnicalDetails.fromProbe(File("song.wav"), info, info.getStreams().single(), null)
        assertEquals("24 bit", details.properties(isVideo = false).single { it.label == R.string.media_details_bit_depth }.value)
    }

    @Test fun videoShowsBothCodecsAndDoesNotInventPrecisionFromDecodedSamples() {
        val info = FfprobeMediaInformation.parse("""
            {"streams": [
                {"index":0,"codec_type":"video","codec_name":"h264","width":1920,"height":1080,"bit_rate":"2500000",
                 "avg_frame_rate":"30000/1001","side_data_list":[{"rotation":-90}]},
                {"index":1,"codec_type":"audio","codec_name":"aac","sample_rate":"48000","channels":1,
                 "bits_per_sample":0,"bits_per_raw_sample":"N/A","sample_fmt":"fltp","tags":{"BPS-eng":"128000"}}
              ],
              "format":{"bit_rate":"3000000"}}
        """.trimIndent())
        val (video, audio) = info.getStreams()
        val fields = MediaTechnicalDetails.fromProbe(File("clip.mp4"), info, audio, video)
            .properties(isVideo = true).associate { it.label to it.value }
        assertEquals("h264", fields[R.string.media_details_video_codec])
        assertEquals("aac", fields[R.string.media_details_audio_codec])
        assertEquals("2500 kbps", fields[R.string.media_details_video_bitrate])
        assertEquals("128 kbps", fields[R.string.media_details_audio_bitrate])
        assertFalse(R.string.media_details_bitrate in fields)
        assertEquals("1080 × 1920", fields[R.string.media_details_resolution])
        assertEquals("29.97 fps", fields[R.string.media_details_frame_rate])
        assertEquals("48000 Hz", fields[R.string.media_details_sample_rate])
        assertEquals("—", fields[R.string.media_details_bit_depth])
    }

    @Test fun audioQualitySummaryFormatsCompactSingleLine() {
        val wav = MediaTechnicalDetails(
            format = "wav",
            sampleRate = 48_000,
            bitDepth = 16,
            audioBitrate = 2_304_000L
        )
        assertEquals("WAV 48kHz | 16bit | 2304Kbps", wav.audioQualitySummary())

        val mp3 = MediaTechnicalDetails(
            format = "mp3",
            sampleRate = 44_100,
            bitDepth = null,
            audioBitrate = 320_000L
        )
        assertEquals("MP3 44.1kHz | 320Kbps", mp3.audioQualitySummary())
        assertEquals("WAV 22.05kHz", MediaTechnicalDetails(format = "wav", sampleRate = 22_050).audioQualitySummary())
    }

    @Test fun audioQualitySummaryUsesStreamBitrateWhenCoverInflatesFileBitrate() {
        val info = FfprobeMediaInformation.parse("""
            {
              "streams": [
                {"index":0,"codec_type":"audio","codec_name":"mp3","sample_rate":"44100","bit_rate":"128000"},
                {"index":1,"codec_type":"video","codec_name":"mjpeg","disposition":{"attached_pic":1}}
              ],
              "format":{"format_name":"mp3","duration":"30","bit_rate":"498000"}
            }
        """.trimIndent())
        val details = MediaTechnicalDetails.fromProbe(File("song.mp3"), info, info.getStreams().first(), null)
            .withAudioBitrateFallback { error("A reported stream bitrate should not scan packets") }

        assertEquals("MP3 44.1kHz | 128Kbps", details.audioQualitySummary())
        assertEquals("128 kbps", details.properties(isVideo = false)
            .single { it.label == R.string.media_details_bitrate }.value)
        assertNull(details.audioQuality())
    }

    @Test fun audioQualitySummaryOmitsUnknownStreamBitrate() {
        val info = FfprobeMediaInformation.parse("""
            {
              "streams":[{"index":0,"codec_type":"audio","codec_name":"flac","sample_rate":"48000",
                "bits_per_raw_sample":"24","bit_rate":"N/A"}],
              "format":{"format_name":"flac","bit_rate":"1100000"}
            }
        """.trimIndent())
        val details = MediaTechnicalDetails.fromProbe(File("song.flac"), info, info.getStreams().single(), null)

        assertEquals("FLAC 48kHz | 24bit", details.audioQualitySummary())
        assertFalse(details.properties(isVideo = false).any { it.label == R.string.media_details_bitrate })

        val measured = details.withAudioBitrateFallback { 1_015_230L }
        assertEquals("FLAC 48kHz | 24bit | 1015Kbps", measured.audioQualitySummary())
        assertEquals("1015 kbps", measured.properties(isVideo = false)
            .single { it.label == R.string.media_details_bitrate }.value)
    }

    @Test fun audioBitrateBelowOneKilobitUsesBitsPerSecondInBothViews() {
        val details = MediaTechnicalDetails(format = "flac", audioBitrate = 800L)
        assertEquals("FLAC | 800bps", details.audioQualitySummary())
        assertEquals("800 bps", details.properties(isVideo = false)
            .single { it.label == R.string.media_details_bitrate }.value)
    }

    @Test fun audioBadgesUseAudioStreamCodecAndNativeResolution() {
        val info = FfprobeMediaInformation.parse("""
            {"streams":[
              {"index":0,"codec_type":"audio","codec_name":"alac","sample_rate":"96000","bits_per_raw_sample":"24"},
              {"index":1,"codec_type":"audio","codec_name":"flac","sample_rate":"44100","bits_per_raw_sample":"16"},
              {"index":2,"codec_type":"audio","codec_name":"aac","sample_rate":"96000","bit_rate":"320000"},
              {"index":3,"codec_type":"audio","codec_name":"pcm_mulaw","sample_rate":"8000"},
              {"index":4,"codec_type":"audio","codec_name":"dsd_lsbf_planar","sample_rate":"352800"},
              {"index":5,"codec_type":"audio","codec_name":"opus","sample_rate":"48000"}
            ],"format":{"bit_rate":"8000000"}}
        """.trimIndent())
        val badges = info.getStreams().map { MediaTechnicalDetails.fromProbe(File("track.m4a"), info, it, null).audioQuality() }
        assertEquals(listOf(MediaAudioQuality.HI_RES, MediaAudioQuality.SQ, MediaAudioQuality.HQ,
            null, MediaAudioQuality.HI_RES, null), badges)
    }
}
