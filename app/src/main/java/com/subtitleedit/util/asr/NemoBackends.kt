package com.subtitleedit.util.asr

import com.subtitleedit.util.AsrHotwords
import com.subtitleedit.util.AsrModelChoice
import com.subtitleedit.util.SettingsManager

// Values correspond to Mode in nemo_ort.cpp.
private const val JAPANESE_CTC = 0
private const val TDT_V3 = 1
private const val HAAS = 2
private const val JAPANESE_TDT_CTC = 3

internal class NemoTransducerBackend(tokenTimestamps: Boolean, private val haas: Boolean) : OrtTokenBackend(
    name = if (haas) "Haas-ja-v1.0" else "Parakeet TDT",
    tokenTimestamps = tokenTimestamps,
    frameMs = 80,
) {
    override val maxSamples = if (haas) SettingsManager.HAAS_MAX_SEGMENT_SECONDS * ASR_SAMPLE_RATE else null

    override fun createSession(): Long {
        val settings = files.settings
        val selected = files.selected(if (haas) AsrModelChoice.HAAS else AsrModelChoice.PARAKEET_TDT)
        val words = if (haas || !settings.isSpeechHotwordsEnabled()) intArrayOf() else {
            vocabulary.hotwords(AsrHotwords.parse(settings.getSpeechHotwords()).filter(AsrHotwords::validWord))
        }
        return SpeechNative.nemo(
            requireNotNull(selected.encoder).absolutePath.encodeToByteArray(),
            requireNotNull(selected.decoder).absolutePath.encodeToByteArray(),
            requireNotNull(selected.joiner).absolutePath.encodeToByteArray(), if (haas) HAAS else TDT_V3,
            settings.getSpeechAsrThreads(), words, settings.getSpeechHotwordsScore()
        )
    }
}

internal class ParakeetCtcBackend(tokenTimestamps: Boolean) :
    OrtTokenBackend("Parakeet TDT-CTC 日语", tokenTimestamps, frameMs = 80) {
    override fun createSession(): Long {
        val selected = files.selected(AsrModelChoice.PARAKEET_CTC)
        val hybrid = files.settings.isParakeetJapaneseHybridEnabled() && selected.decoder != null && selected.joiner != null
        val mode = if (hybrid) JAPANESE_TDT_CTC else JAPANESE_CTC
        return SpeechNative.nemo(
            requireNotNull(selected.encoder).absolutePath.encodeToByteArray(),
            selected.decoder?.absolutePath?.encodeToByteArray(), selected.joiner?.absolutePath?.encodeToByteArray(),
            mode, files.settings.getSpeechAsrThreads(), intArrayOf(), 0f
        )
    }
}
