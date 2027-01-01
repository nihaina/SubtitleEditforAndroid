package com.subtitleedit.util.asr

import com.subtitleedit.util.AsrHotwords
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
        val root = files.bundleDirectory(if (haas) AsrReleases.haas else AsrReleases.v3)
        val words = if (haas || !settings.isSpeechHotwordsEnabled()) intArrayOf() else {
            vocabulary.hotwords(AsrHotwords.parse(settings.getSpeechHotwords()).filter(AsrHotwords::validWord))
        }
        return SpeechNative.nemo(
            root.absolutePath.encodeToByteArray(), if (haas) HAAS else TDT_V3,
            settings.getSpeechAsrThreads(), words, settings.getSpeechHotwordsScore()
        )
    }
}

internal class ParakeetCtcBackend(tokenTimestamps: Boolean) :
    OrtTokenBackend("Parakeet TDT-CTC 日语", tokenTimestamps, frameMs = 80) {
    override fun createSession(): Long {
        val root = files.bundleDirectory(AsrReleases.ja)
        val mode = if (files.settings.isParakeetJapaneseHybridEnabled()) JAPANESE_TDT_CTC else JAPANESE_CTC
        return SpeechNative.nemo(
            root.absolutePath.encodeToByteArray(), mode, files.settings.getSpeechAsrThreads(), intArrayOf(), 0f
        )
    }
}
