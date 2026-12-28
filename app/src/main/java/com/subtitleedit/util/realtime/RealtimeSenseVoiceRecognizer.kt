package com.subtitleedit.util.realtime

import android.content.ContentResolver
import android.content.Context
import com.subtitleedit.util.SettingsManager
import com.subtitleedit.util.WhisperRecognizer.SubtitleSegment
import com.subtitleedit.util.asr.AsrModelFiles
import com.subtitleedit.util.asr.RecognitionInput
import com.subtitleedit.util.asr.createAsrBackend
import java.io.Closeable

/** Keeps one SenseVoice session open while VAD emits live speech segments. */
internal class RealtimeSenseVoiceRecognizer(
    context: Context,
    contentResolver: ContentResolver,
    modelPath: String,
    tokensPath: String,
    provider: String,
    npuDurationSeconds: Int,
    val language: String,
) : Closeable {
    private val files = AsrModelFiles(
        context = context.applicationContext,
        contentResolver = contentResolver,
        encoderPath = modelPath,
        decoderPath = "",
        joinerPath = "",
        tokensPath = tokensPath,
    )
    private val backend = createAsrBackend(
        modelType = SettingsManager.ASR_MODEL_SENSEVOICE,
        language = language,
        // The floating caption needs the complete text for both partial and final
        // updates. Token timestamps are unnecessary here and can drop short partials
        // when an offline stream has no stable token boundaries yet.
        tokenTimestamps = false,
        hotwords = "",
        senseVoiceProvider = provider,
        senseVoiceNpuDurationSeconds = npuDurationSeconds,
    )

    init {
        try {
            require(modelPath.isNotBlank()) { "SenseVoice 模型未配置" }
            require(tokensPath.isNotBlank()) { "SenseVoice tokens 未配置" }
            backend.open(files, onHotwordsPrepared = null, initializeVad = {})
        } catch (error: Throwable) {
            backend.close()
            files.close()
            throw error
        }
    }

    fun recognize(audio: FloatArray): List<SubtitleSegment> {
        if (audio.isEmpty()) return emptyList()
        return backend.decodeLive(
            RecognitionInput(audioData = audio, startTimeMs = 0L),
        )
    }

    override fun close() {
        backend.close()
        files.close()
    }
}
