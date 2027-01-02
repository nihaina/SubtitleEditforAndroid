package com.subtitleedit.util

import com.subtitleedit.util.asr.AsrReleases
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ModelDownloaderQwen3AsrTest {
    @Test fun qwen3AsrVariantsUseFullQuantizedBundles() {
        val models = ModelDownloader.QWEN3_ASR_MODELS
        assertEquals(listOf("0.6b", "1.7b"), models.map { it.id })
        assertEquals(listOf(AsrReleases.q06.url, AsrReleases.q17.url), models.map { it.url })
        for (model in models) {
            val files = AsrReleases.byName(model.directoryName).files.map { it.path }
            assertTrue(model.url.startsWith("https://github.com/nihaina/Qwen3-ASR-ONNX/releases/download/v1.0.0/"))
            assertTrue(model.url.endsWith("-int8-v1.0.0.zip"))
            assertTrue(files.containsAll(listOf(
                "encoder.int8.onnx", "encoder.int8.onnx.data", "decoder.int8.onnx", "decoder.int8.onnx.data",
                "conv_frontend.onnx", "tokenizer/vocab.json", "tokenizer/merges.txt"
            )))
        }
    }
}
