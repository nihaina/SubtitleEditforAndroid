package com.subtitleedit.chat

import android.content.Context
import android.net.Uri
import com.arthenica.ffmpegkit.FFmpegKitConfig
import com.subtitleedit.MediaConvertCoverImages
import com.subtitleedit.R
import com.subtitleedit.audio.executeWaveformFfmpeg
import com.subtitleedit.localllm.LocalLlmInput
import com.subtitleedit.util.PickedUriAccess
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.io.File
import java.nio.file.Files

/** Keep only URI references while composing. Photos taken in chat are owned by this turn. */
internal data class ChatAttachment(
    val uri: Uri,
    val name: String,
    val audio: Boolean,
    val temporaryPhoto: File? = null,
)

internal suspend fun <T> withGemmaMedia(
    context: Context,
    attachments: List<ChatAttachment>,
    send: suspend (List<LocalLlmInput>) -> T,
): T {
    if (attachments.isEmpty()) return send(emptyList())
    return withContext(Dispatchers.IO) {
        val root = File(context.cacheDir, "litertlm-media").apply { mkdirs() }
        val turn = Files.createTempDirectory(root.toPath(), "turn-").toFile()
        try {
            val parts = attachments.sortedBy { it.audio }.mapIndexed { index, attachment ->
                ensureActive()
                if (attachment.audio) {
                    val output = File(turn, "audio-$index.wav")
                    val source = PickedUriAccess.file(attachment.uri)?.absolutePath
                        ?: FFmpegKitConfig.getSafParameterForRead(context, attachment.uri)
                    // Read a little past the limit so an overlong recording is never silently cut.
                    val result = executeWaveformFfmpeg(arrayOf(
                        "-nostdin", "-hide_banner", "-loglevel", "error", "-y", "-i", source,
                        "-map", "0:a:0", "-vn", "-sn", "-dn", "-map_metadata", "-1",
                        "-t", "30.1", "-ac", "1", "-ar", "16000", "-c:a", "pcm_s16le",
                        "-bitexact", output.absolutePath,
                    ))
                    check(result.getReturnCode()?.isValueSuccess() == true && output.length() > WAV_HEADER) {
                        context.getString(R.string.chat_audio_unreadable, attachment.name)
                    }
                    require(output.length() - WAV_HEADER <= MAX_AUDIO_BYTES) {
                        context.getString(R.string.chat_audio_too_long)
                    }
                    LocalLlmInput.AudioFile(output.absolutePath)
                } else {
                    val image = try {
                        MediaConvertCoverImages.prepare(context, attachment.uri, File(turn, "image-$index"))
                    } catch (error: Exception) {
                        throw IllegalArgumentException(context.getString(R.string.chat_image_unreadable, attachment.name), error)
                    }
                    LocalLlmInput.ImageFile(image.absolutePath)
                }
            }
            send(parts)
        } finally {
            turn.deleteRecursively()
        }
    }
}

// The bitexact PCM WAV muxer writes a 44-byte header followed by 16-bit mono samples.
private const val WAV_HEADER = 44L
private const val MAX_AUDIO_BYTES = 30L * 16_000 * 2
