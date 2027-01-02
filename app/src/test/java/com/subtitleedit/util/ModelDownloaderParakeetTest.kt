package com.subtitleedit.util

import com.subtitleedit.util.asr.AsrReleases
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ModelDownloaderParakeetTest {
    @Test
    fun parakeetCatalogUsesExpectedReleasePackages() {
        val tdt = ModelDownloader.PARAKEET_TDT_MODEL
        assertEquals(SettingsManager.ASR_MODEL_PARAKEET_TDT, tdt.modelType)
        assertEquals(ModelDownloader.ParakeetArchitecture.TDT, tdt.architecture)
        assertTrue(tdt.url.endsWith("/${tdt.directoryName}.zip"))

        val ctc = ModelDownloader.PARAKEET_CTC_JA_MODEL
        assertEquals(SettingsManager.ASR_MODEL_PARAKEET_CTC_JA, ctc.modelType)
        assertEquals(ModelDownloader.ParakeetArchitecture.CTC, ctc.architecture)
        assertTrue(ctc.url.endsWith("/${ctc.directoryName}.zip"))
    }

    @Test
    fun allNemoPackagesContainTheirExternalEncoderWeightsAndDecoder() {
        for (bundle in listOf(AsrReleases.v3, AsrReleases.haas, AsrReleases.ja)) {
            val required = setOf("encoder.int8.onnx", "encoder.int8.onnx.data",
                "decoder.int8.onnx", "joiner.int8.onnx", "tokens.txt")
            assertTrue(bundle.files.map { it.path }.containsAll(required))
            val repository = if (bundle === AsrReleases.haas) "Haas-ja-v1.0-ONNX" else "Parakeet-ONNX"
            assertEquals("https://github.com/nihaina/$repository/releases/download/v1.0.0/${bundle.archiveName}", bundle.url)
        }
    }
}
