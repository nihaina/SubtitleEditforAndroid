package com.subtitleedit.localllm

import com.subtitleedit.util.ModelDownloader
import java.io.ByteArrayInputStream
import java.io.File
import java.io.RandomAccessFile
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class GemmaNpuModelsTest {
    @get:Rule val folder = TemporaryFolder()

    @Test fun variantsUseImmutableRevisionsAndDoNotReplaceGalleryModels() {
        val entries = GemmaNpuModels.entries
        assertEquals(setOf("SM8550", "SM8650", "SM8750", "SM8850", "SM8950"), entries.map { it.soc }.toSet())
        assertEquals(entries.size, entries.map { it.option.id }.distinct().size)
        val gallery = ModelDownloader.LLM_MODELS
        for (entry in entries) {
            val option = entry.option
            assertTrue(option.url.matches(Regex("https://huggingface[.]co/[^/]+/[^/]+/resolve/[0-9a-f]{40}/" +
                Regex.escape(option.fileName))))
            assertTrue(entry.sha256.matches(Regex("[a-f0-9]{64}")))
            assertTrue(option.minimumSizeBytes > Int.MAX_VALUE)
            assertTrue(gallery.none { it.id == option.id || it.fileName == option.fileName })
            assertEquals(entry, GemmaNpuModels.byId(option.id))
            assertEquals(entry, GemmaNpuModels.bySize(option.minimumSizeBytes, entry.soc))
            assertEquals(entry, GemmaNpuModels.byDigest(entry.sha256, entry.soc))
            assertEquals(entry.compiledSoc, GemmaNpuModels.socId(option.fileName))
            assertTrue(GemmaNpuModels.orderedFor(entry.soc).takeWhile { it.soc == entry.soc }.contains(entry))
        }
        for (aliases in entries.groupBy { it.option.fileName }.values) {
            assertEquals(1, aliases.map { it.sha256 }.distinct().size)
        }
    }

    @Test fun downloadsOfferOneE2bPerChipAndKeepAllE4bOptions() {
        val models = GemmaNpuModels.orderedFor("SM8650")
        assertEquals(8, models.size)
        val groups = models.groupBy { it.soc }
        assertEquals(listOf("SM8650", "SM8550", "SM8750", "SM8850", "SM8950"), groups.keys.toList())
        for ((soc, entries) in groups) {
            val e2b = entries.single { "E2B" in it.option.fileName }
            val author = if (soc == "SM8550") "Fertroll10" else "mortenfc"
            assertTrue(e2b.option.url.startsWith("https://huggingface.co/$author/"))
        }
        assertEquals(
            listOf("gemma-4-E4B-it-QAT_sm8650.litertlm", "gemma-4-E4B-it_SM8750_text_int4ple.litertlm",
                "gemma-4-E4B-it_SM8850_text_int4ple.litertlm"),
            models.filter { "E4B" in it.option.fileName }.map { it.option.fileName },
        )
    }

    @Test fun previouslyImportedFertrollModelsAreRecognizedOutsideTheDownloadList() {
        for (soc in listOf("SM8650", "SM8750", "SM8850")) {
            for (tokens in listOf(4096, 16384)) {
                val id = "gemma4-e2b-npu-${soc.lowercase()}-$tokens-fertroll10"
                val entry = requireNotNull(GemmaNpuModels.byId(id))
                assertFalse(entry in GemmaNpuModels.orderedFor(soc))
                assertEquals(tokens, entry.maxTokens)
                assertEquals(entry, GemmaNpuModels.bySize(entry.option.minimumSizeBytes, soc))
                assertEquals(entry, GemmaNpuModels.byDigest(entry.sha256, soc))
                assertTrue(GemmaNpuModels.hasFileName(entry.option.fileName))
            }
        }
    }

    @Test fun gen6CompatibilityIsLimitedToTheVerifiedE2bFile() {
        assertEquals("SM8650", GemmaNpuModels.socId("Qualcomm SM8650-AB"))
        assertEquals("SM8850", GemmaNpuModels.socId("sm8850"))
        assertNull(GemmaNpuModels.socId("SM86501"))
        val experimental = GemmaNpuModels.entries.single { it.experimental }
        assertEquals("SM8850", experimental.compiledSoc)
        assertEquals("SM8950", experimental.soc)
        GemmaNpuModels.requireCompatible(experimental, "SM8950")
        for (entry in GemmaNpuModels.entries) {
            for (wrong in listOf(null, "SM8975", "SM8845", "SM8950", "SM8650").filter { it != entry.soc }) {
                assertThrows(IllegalArgumentException::class.java) { GemmaNpuModels.requireCompatible(entry, wrong) }
            }
        }
    }

    @Test fun localReuseChecksExactLongSizeAndVerificationChecksTheContent() {
        val entry = GemmaNpuModels.orderedFor("SM8650").first()
        val option = entry.option
        assertEquals("gemma-4-E2B-it_SM8650.litertlm", option.fileName)
        val file = File(folder.newFolder(ModelDownloader.LLM_DIRECTORY_NAME), option.fileName)
        RandomAccessFile(file, "rw").use {
            it.setLength(option.minimumSizeBytes - 1)
            assertFalse(ModelDownloader.canImportLlmLocally(folder.root, option.id))
            it.setLength(option.minimumSizeBytes)
            assertTrue(ModelDownloader.canImportLlmLocally(folder.root, option.id))
            it.setLength(option.minimumSizeBytes + 1)
            assertFalse(ModelDownloader.canImportLlmLocally(folder.root, option.id))
        }
        val sample = "abc".toByteArray()
        file.writeBytes(sample)
        val digest = GemmaNpuModels.digest(ByteArrayInputStream(sample)) {}
        assertEquals("ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad", digest)
        val small = entry.copy(option = option.copy(minimumSizeBytes = 3), sha256 = digest)
        assertTrue(small.matches(file) {})
        file.writeText("abd")
        assertFalse(small.matches(file) {})
    }
}
