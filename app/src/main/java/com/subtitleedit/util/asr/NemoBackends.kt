package com.subtitleedit.util.asr

import com.k2fsa.sherpa.onnx.OfflineModelConfig
import com.k2fsa.sherpa.onnx.OfflineNemoEncDecCtcModelConfig
import com.k2fsa.sherpa.onnx.OfflineTransducerModelConfig
import com.subtitleedit.util.SettingsManager

internal class NemoTransducerBackend(tokenTimestamps: Boolean, haas: Boolean) : SherpaBackend(
    name = if (haas) "Haas-ja-v1.0" else "Parakeet TDT",
    tokenTimestamps = tokenTimestamps,
    supportsHotwords = !haas,
) {
    override val maxSamples = if (haas) SettingsManager.HAAS_MAX_SEGMENT_SECONDS * ASR_SAMPLE_RATE else null

    override fun modelConfig(files: AsrModelFiles, onHotwordsPrepared: HotwordsPrepared?) = OfflineModelConfig(
        transducer = OfflineTransducerModelConfig(
            encoder = files.encoder(),
            decoder = files.decoder(),
            joiner = files.joiner(),
        ),
        tokens = files.tokens(),
        numThreads = files.settings.getSpeechWhisperThreads(),
        debug = true,
        provider = "cpu",
        modelType = "nemo_transducer",
    )
}

internal class ParakeetCtcBackend(tokenTimestamps: Boolean) : SherpaBackend("Parakeet CTC 日语", tokenTimestamps) {
    override fun modelConfig(files: AsrModelFiles, onHotwordsPrepared: HotwordsPrepared?) = OfflineModelConfig(
        nemo = OfflineNemoEncDecCtcModelConfig(model = files.model("model.int8.onnx")),
        tokens = files.tokens(),
        numThreads = files.settings.getSpeechWhisperThreads(),
        debug = true,
        provider = "cpu",
    )
}
