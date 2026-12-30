package com.subtitleedit.util.realtime

import com.subtitleedit.localllm.GemmaNpuModels
import com.subtitleedit.translation.GemmaCaptionEngine
import com.subtitleedit.translation.PageTranslationLanguage
import com.subtitleedit.util.ModelDownloader
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class GemmaCaptionTranslatorTest {
    @Test fun backendMustMatchE2bAndItsDevice() {
        val cpu = GemmaCaptionEngine.CPU
        val npu = GemmaCaptionEngine.NPU
        val soc = "SM8650"
        for (model in ModelDownloader.LLM_MODELS) {
            val size = model.minimumSizeBytes
            assertTrue(GemmaCaptionTranslator.matches(cpu, size, soc) == model.id.contains("e2b"))
            assertFalse(GemmaCaptionTranslator.matches(npu, size, soc))
        }
        for (model in GemmaNpuModels.entries) {
            val size = model.option.minimumSizeBytes
            assertFalse(GemmaCaptionTranslator.matches(cpu, size, model.soc))
            assertTrue(GemmaCaptionTranslator.matches(npu, size, model.soc) == model.option.id.contains("e2b"))
            assertFalse(GemmaCaptionTranslator.matches(npu, size, "SM0000"))
        }
    }

    @Test fun promptUsesLiveLanguageAndLiteralSubtitle() {
        val options = CaptionTranslationRequest(
            PageTranslationLanguage.JAPANESE, PageTranslationLanguage.TRADITIONAL_CHINESE, GemmaCaptionEngine.CPU,
        )
        val prompt = GemmaCaptionTranslator.prompt(options, "こんにちは")
        assertTrue(prompt.contains("from Japanese into Traditional Chinese"))
        assertTrue(prompt.endsWith("\nこんにちは"))
    }
}
