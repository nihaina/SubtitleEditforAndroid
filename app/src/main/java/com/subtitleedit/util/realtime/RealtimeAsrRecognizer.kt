package com.subtitleedit.util.realtime

import android.content.Context
import com.subtitleedit.util.AsrModelChoice
import com.subtitleedit.util.SettingsManager
import com.subtitleedit.util.asr.AsrModelFiles
import com.subtitleedit.util.asr.RecognitionInput
import com.subtitleedit.util.asr.createAsrBackend
import java.io.Closeable

internal val realtimeModels = listOf(AsrModelChoice.SENSEVOICE, AsrModelChoice.FUNASR)

/** One offline session per language, shared by the previews and completed fixed windows. */
internal class RealtimeAsrRecognizer(
    context: Context,
    model: AsrModelChoice,
    val language: String,
) : Closeable {
    init {
        require(model in realtimeModels)
    }

    private val settings = SettingsManager.getInstance(context)
    private val paths = model.paths(settings)
    private val files = AsrModelFiles(
        context.applicationContext, context.contentResolver,
        paths.encoder, paths.decoder, paths.joiner, paths.tokens,
    )
    private val backend = createAsrBackend(
        modelType = model.type,
        language = language,
        // Capture supplies the timing. Live captions need only the text.
        tokenTimestamps = false,
        hotwords = if (model == AsrModelChoice.FUNASR) settings.getFunAsrNanoHotwords() else "",
        senseVoiceProvider = SettingsManager.SENSEVOICE_PROVIDER_CPU,
        senseVoiceNpuDurationSeconds = null,
        // null would inherit the NPU selection used by file transcription.
        funAsrNpuPath = "",
    )

    init {
        try {
            require(model.isImported(context, paths)) { "请先导入 ${model.label} 模型" }
            backend.open(files, onHotwordsPrepared = null, initializeVad = {})
        } catch (error: Throwable) {
            close()
            throw error
        }
    }

    fun recognize(audio: FloatArray, isCancelled: () -> Boolean): String {
        if (audio.isEmpty()) return ""
        val input = RecognitionInput(audioData = audio, startTimeMs = 0L)
        // Respect the backend limit independently of the capture window.
        val windows = backend.maxSamples?.let(input::split) ?: sequenceOf(input)
        return windows.flatMap { backend.decodeLive(it, isCancelled) }
            .joinToString("") { it.text }.trim()
            // Still decode every window. A punctuation-only hypothesis or a phrase
            // invented over digital zero must not become a subtitle or a translation.
            .takeIf { text -> text.any(Char::isLetterOrDigit) && audio.any { it != 0f } }.orEmpty()
    }

    override fun close() {
        try {
            backend.close()
        } finally {
            files.close()
        }
    }
}
