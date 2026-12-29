package com.subtitleedit

import android.content.Context
import android.net.Uri
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.arthenica.ffmpegkit.FFmpegKit
import com.subtitleedit.chat.ChatAttachment
import com.subtitleedit.chat.withGemmaMedia
import com.subtitleedit.localllm.LocalLlmInput
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * Gallery accepts a file named .wav even when its RIFF payload is MP3. Keep the
 * local Gemma attachment path protected against that case.
 */
@RunWith(AndroidJUnit4::class)
class GemmaChatMediaTest {
    @Test
    fun providedMp3InWavIsDecodedToCanonicalPcm() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val source = File(context.cacheDir, "record-user.wav")
        org.junit.Assume.assumeTrue("Push record-user.wav to the isolated app cache first", source.isFile)
        withGemmaMedia(
            context,
            listOf(ChatAttachment(Uri.fromFile(source), source.name, audio = true)),
        ) { inputs ->
            val output = File((inputs.single() as LocalLlmInput.AudioFile).absolutePath)
            val header = output.inputStream().use { it.readNBytes(44) }
            val view = ByteBuffer.wrap(header).order(ByteOrder.LITTLE_ENDIAN)
            assertEquals("RIFF", String(header, 0, 4))
            assertEquals("WAVE", String(header, 8, 4))
            assertEquals(1, view.getShort(20).toInt())
            assertEquals(1, view.getShort(22).toInt())
            assertEquals(16000, view.getInt(24))
            assertEquals(16, view.getShort(34).toInt())
            assertEquals("data", String(header, 36, 4))
            assertTrue(output.length() > 44L)
        }
    }

    @Test
    fun compressedWavIsDecodedToCanonicalPcmBeforeLiteRtLm() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val root = File(context.cacheDir, "gemma-audio-\${System.nanoTime()}").apply { mkdirs() }
        val source = File(root, "mp3-in-wav.wav")
        try {
            val generated = FFmpegKit.executeWithArguments(
                arrayOf(
                    "-hide_banner", "-loglevel", "error", "-y",
                    "-f", "lavfi", "-i", "sine=frequency=440:sample_rate=48000",
                    "-t", "1.2", "-ac", "1", "-c:a", "libmp3lame", "-b:a", "64k",
                    "-f", "wav", source.absolutePath,
                )
            )
            assertTrue(generated.getAllLogsAsString(), generated.getReturnCode()?.isValueSuccess() == true)

            withGemmaMedia(
                context,
                listOf(ChatAttachment(Uri.fromFile(source), source.name, audio = true)),
            ) { inputs ->
                val audio = inputs.single() as LocalLlmInput.AudioFile
                val output = File(audio.absolutePath)
                val header = output.inputStream().use { it.readNBytes(44) }
                val view = ByteBuffer.wrap(header).order(ByteOrder.LITTLE_ENDIAN)
                assertEquals("RIFF", String(header, 0, 4))
                assertEquals("WAVE", String(header, 8, 4))
                assertEquals(1, view.getShort(20).toInt())
                assertEquals(1, view.getShort(22).toInt())
                assertEquals(16000, view.getInt(24))
                assertEquals(16, view.getShort(34).toInt())
                assertEquals("data", String(header, 36, 4))
                assertTrue(output.length() > 44L)
            }
        } finally {
            root.deleteRecursively()
        }
    }
}
