package com.subtitleedit.localllm

import com.subtitleedit.llmDirectoryCategory
import com.subtitleedit.chat.ChatBackendConfig
import com.subtitleedit.chat.decodeTokensPerSecond
import com.subtitleedit.util.AiApiKeys
import com.subtitleedit.util.AiProviderConfig
import com.subtitleedit.util.ModelDownloader
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class GemmaRuntimeContractTest {
    @get:Rule val folder = TemporaryFolder()

    @Test fun localChatDefaultConfigMatchesGemmaSettings() {
        val config = ChatBackendConfig(AiProviderConfig.LOCAL, AiApiKeys(emptyList<String>()), "Gemma 4", "")
        assertEquals(4000, config.localContextSize)
        assertEquals(1000, config.localThinkingBudget)
        assertEquals(64, config.localTopK)
        assertEquals(0.95f, config.localTopP, 0f)
        assertEquals(1f, config.localTemperature, 0f)
        assertTrue(config.localPreferGpu)
        assertFalse(config.localMtpEnabled)
        assertTrue(config.localAutoCompact)
        assertFalse(config.thinkingEnabled)
    }

    @Test fun decodeRateCountsOnlyIntervalsAfterFirstOutput() {
        assertEquals(20.0, decodeTokensPerSecond(101, 6000, 1000)!!, 1e-6)
        assertEquals(20.0, decodeTokensPerSecond(101, 9000, 4000)!!, 1e-6)
        assertNull(decodeTokensPerSecond(101, 9000, -1))
        assertNull(decodeTokensPerSecond(1, 500, 100))
        assertNull(decodeTokensPerSecond(3, 500, 500))
    }

    @Test fun oldGgufFilesAreManagedAsOtherAndOnlyLiteRtModelsAppearUnderLlm() {
        val legacy = listOf(
            "Index-Translate-2B.Q4_K_M.gguf", "Index-Translate-9B.Q4_K_M.gguf",
            "gemma-4-E2B_q4_0-it.gguf", "gemma-4-E4B_q4_0-it.gguf", "custom.GGuF"
        )
        for (name in legacy) {
            assertEquals(name, "other", llmDirectoryCategory(folder.newFile(name), "llm", "other"))
        }
        for (option in ModelDownloader.LLM_MODELS) {
            assertEquals("llm", llmDirectoryCategory(folder.newFile(option.fileName), "llm", "other"))
        }
        assertNull(llmDirectoryCategory(folder.newFile("old.gguf.part"), "llm", "other"))
        assertNull(llmDirectoryCategory(folder.newFile("model.litertlm.backup"), "llm", "other"))
        assertNull(llmDirectoryCategory(folder.newFolder("directory.gguf"), "llm", "other"))
    }

    @Test fun galleryCatalogHasOnlyTheTwoMultimodalModelsAndUsesLongSizes() {
        val models = ModelDownloader.LLM_MODELS
        assertEquals(listOf("gemma-4-E2B-it.litertlm", "gemma-4-E4B-it.litertlm"), models.map { it.fileName })
        assertTrue(models.all { it.minimumSizeBytes > Int.MAX_VALUE && it.url.endsWith("/${it.fileName}") })
        assertEquals(2, models.map { it.id }.distinct().size)
    }

    @Test fun mediaAlwaysPrecedesThePromptAndDoesNotReplaceIt() {
        val image = LocalLlmInput.ImageFile("/cache/file.png")
        val audio = LocalLlmInput.AudioFile("/cache/file.wav")
        val text = LocalLlmInput.Text("Describe both.")
        assertEquals(listOf(image, audio, text), localPrompt(text.value, listOf(image, audio)))
        assertEquals(listOf(image, audio, text), localPrompt(text.value, listOf(text, image, audio)))
        assertEquals(listOf(image), localPrompt("", listOf(image)))
        assertThrows(IllegalArgumentException::class.java) { localPrompt(" ", emptyList()) }
    }

    @Test fun compactedHistoryPreservesSystemAndWholeExchanges() {
        val system = LocalChatMessage("system", "Translate.")
        val large = listOf(LocalChatMessage("user", "字".repeat(1300)), LocalChatMessage("assistant", "Old"))
        val recent = listOf(LocalChatMessage("user", "Hello."), LocalChatMessage("assistant", "你好。"))
        val messages = listOf(system) + large + recent
        assertEquals(listOf(system) + recent, localHistory(messages, 1024, "Good morning."))
        assertEquals(messages, localHistory(messages, 4096, "Good morning."))
        assertEquals(listOf(system), localHistory(messages, 1024, "字".repeat(1000)))
    }

    @Test fun streamingCopyChecksMagicAndFullLengthAndHandlesUnknownSize() {
        val target = folder.newFile("model.part")
        val sample = "LITERTLM".toByteArray() + ByteArray(1_200_000) { it.toByte() }
        val progress = mutableListOf<Float>()
        LiteRtModelFileResolver.copyModel(sample.inputStream(), target, sample.size.toLong()) { progress.add(it) }
        assertArrayEquals(sample, target.readBytes())
        assertEquals(1f, progress.last(), 0.001f)
        LiteRtModelFileResolver.copyModel(sample.inputStream(), target, null) {}
        assertArrayEquals(sample, target.readBytes())
        assertThrows(IllegalArgumentException::class.java) {
            LiteRtModelFileResolver.copyModel(sample.inputStream(), target, 3_659_530_240L) {}
        }
        assertThrows(IllegalArgumentException::class.java) {
            LiteRtModelFileResolver.copyModel("wrong format".byteInputStream(), target, null) {}
        }
    }
}
