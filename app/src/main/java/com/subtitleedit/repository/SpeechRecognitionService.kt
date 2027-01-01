package com.subtitleedit.repository

import android.content.ContentResolver
import android.content.Context
import com.subtitleedit.util.SettingsManager
import com.subtitleedit.util.SpeechRecognizer

internal interface SpeechRecognitionService {
    fun createRecognizer(
        encoderPath: String,
        decoderPath: String,
        joinerPath: String = "",
        tokensPath: String,
        vadModelPath: String = "",
        useVad: Boolean = true,
        language: String = "auto",
        contentResolver: ContentResolver,
        context: Context,
        modelType: String = SettingsManager.ASR_MODEL_SENSEVOICE,
        tokenTimestampExperiment: Boolean = false,
        qwen3AsrHotwords: String = "",
        senseVoiceProvider: String? = null,
        senseVoiceNpuDurationSeconds: Int? = null,
        funAsrNpuPath: String? = null,
    ): SpeechRecognizer
}
