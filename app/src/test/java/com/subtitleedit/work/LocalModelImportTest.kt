package com.subtitleedit.work

import com.subtitleedit.usecase.DownloadAsrModelUseCase
import com.subtitleedit.usecase.DownloadedAsrModel
import com.subtitleedit.util.ModelDownloader
import com.subtitleedit.util.asr.AsrBundle
import com.subtitleedit.util.asr.AsrReleases
import com.subtitleedit.util.FunAsrNanoModel
import com.subtitleedit.util.Qwen3ForcedAlignerModelFiles
import com.subtitleedit.util.Qwen3ForcedAlignerReleaseDownloader
import java.io.File
import java.io.RandomAccessFile
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class LocalModelImportTest {
    @get:Rule val folder = TemporaryFolder()
    private val root get() = folder.root

    private fun bundle(release: AsrBundle, omit: String = "") {
        release.files.filterNot { it.path == omit }.forEach { sizedFile("${release.name}/${it.path}", it.bytes) }
    }

    @Test fun completeSenseVoiceBundleOrReadableArchiveCanBeImportedOffline() {
        val option = ModelDownloader.SENSEVOICE_CPU_MODEL
        val kind = DownloadAsrModelUseCase.KIND_SENSEVOICE
        sizedFile("${option.directoryName}/model.int8.onnx")
        assertFalse(canImportModelLocally(root, kind, option.id))
        bundle(AsrReleases.sv)
        assertTrue(canImportModelLocally(root, kind, option.id))
        assertFalse(canImportModelLocally(root, kind, "unknown"))
    }

    @Test fun onlyTenSecondSenseVoiceNpuModelIsRecommended() {
        val recommended = ModelDownloader.SENSEVOICE_NPU_MODELS.single { "推荐" in it.displayName }
        assertEquals("npu-10s", recommended.id)
        assertEquals("SenseVoice INT8 10 秒（推荐）", recommended.displayName)
        assertEquals(AsrReleases.sv10.url, recommended.url)
    }

    @Test fun privateNpuModelUsesTheRequestedDuration() {
        val kind = DownloadAsrModelUseCase.KIND_SENSEVOICE
        val options = ModelDownloader.SENSEVOICE_NPU_MODELS
        assertEquals(listOf(5, 8, 10), options.map { it.durationSeconds })
        for (option in options) {
            val duration = checkNotNull(option.durationSeconds)
            assertFalse(canImportModelLocally(root, kind, option.id))
            assertTrue(canImportModelLocally(root, kind, option.id) { it == duration })
        }
        val eight = options.single { it.id == "npu-8s" }
        assertEquals(AsrReleases.sv8.url, eight.url)
        assertTrue(eight.url.endsWith("/${eight.directoryName}.zip"))
        sizedFile(AsrReleases.sv8.archiveName, AsrReleases.sv8.bytes - 1)
        assertFalse(canImportModelLocally(root, kind, eight.id))
        sizedFile(AsrReleases.sv8.archiveName, AsrReleases.sv8.bytes)
        assertTrue(canImportModelLocally(root, kind, eight.id))
        assertFalse(canImportModelLocally(root, kind, "npu-10s"))
    }

    @Test fun haasAcceptsOnlyItsOwnCompleteTransducerBundle() {
        val haas = ModelDownloader.HAAS_MODEL
        val parakeet = ModelDownloader.PARAKEET_TDT_MODEL
        val kind = DownloadAsrModelUseCase.KIND_HAAS
        bundle(AsrReleases.v3)
        assertFalse(canImportModelLocally(root, kind, haas.modelType))
        bundle(AsrReleases.haas, "encoder.int8.onnx.data")
        assertFalse(canImportModelLocally(root, kind, haas.modelType))
        bundle(AsrReleases.haas)
        assertTrue(canImportModelLocally(root, kind, haas.modelType))
        assertFalse(canImportModelLocally(root, kind, parakeet.modelType))
    }

    @Test fun qwenStagingRequiresTheFullBundleForTheRequestedVariant() {
        val option = ModelDownloader.QWEN3_ASR_MODELS.first()
        val kind = DownloadAsrModelUseCase.KIND_QWEN3_ASR
        bundle(AsrReleases.q06, "decoder.int8.onnx.data")
        assertFalse(canImportModelLocally(root, kind, option.id))
        bundle(AsrReleases.q06, "tokenizer/config.json")
        File(root, "${option.directoryName}/tokenizer/config.json").delete()
        assertFalse(canImportModelLocally(root, kind, option.id))
        bundle(AsrReleases.q06)
        assertTrue(canImportModelLocally(root, kind, option.id))
        assertFalse(canImportModelLocally(root, kind, ModelDownloader.QWEN3_ASR_MODELS.last().id))
    }

    @Test fun funAsrNanoUsesFullInt8ArchiveAndEncoder() {
        val kind = DownloadAsrModelUseCase.KIND_FUNASR_NANO
        val id = FunAsrNanoModel.OPTION_ID
        val name = FunAsrNanoModel.DIRECTORY_NAME
        val archive = ".$name-download/funasr-nano-full-onnx-int8.7z"
        sizedFile(archive, 840_913_272L)
        assertFalse(canImportModelLocally(root, kind, id))
        sizedFile(archive, 840_913_273L)
        assertTrue(canImportModelLocally(root, kind, id))
        assertFalse(canImportModelLocally(root, kind, "unknown"))

        val model = DownloadedAsrModel.FunAsrNano(File(root, name))
        assertEquals(File(root, "$name/models/audio_encoder.int8.onnx"), model.modelFile)
        assertEquals("https://github.com/nihaina/funasr-nano-with-ctc/releases/tag/v1.1.0", FunAsrNanoModel.RELEASE_URL)
    }

    @Test fun funAsrNanoRejectsIncompleteBundlesAndUnknownVariants() = runBlocking {
        val kind = DownloadAsrModelUseCase.KIND_FUNASR_NANO
        val directory = File(root, FunAsrNanoModel.DIRECTORY_NAME)
        File(directory, "models").mkdirs()
        File(directory, "models/audio_encoder.int8.onnx").writeText("incomplete")
        assertFalse(FunAsrNanoModel.isComplete(directory))
        assertFalse(FunAsrNanoModel.validateDirectory(directory))
        assertFalse(canImportModelLocally(root, kind, FunAsrNanoModel.OPTION_ID))
        assertFalse(canImportModelLocally(root, kind, "unknown"))
    }

    @Test fun legacyDemixModelIsReusedButLlmPartialFilesAreNot() {
        val demix = ModelDownloadWorker.KIND_DEMIX_GENERAL
        assertFalse(canImportModelLocally(root, demix, null))
        sizedFile("htdemucs_fp16weights.onnx")
        assertTrue(canImportModelLocally(root, demix, null))
        val option = ModelDownloader.LLM_MODELS.first()
        val relativePath = "llm/${option.fileName}"
        sizedFile("$relativePath.part")
        assertFalse(canImportModelLocally(root, ModelDownloadWorker.KIND_LLM, option.id))
        sizedFile(relativePath, option.minimumSizeBytes)
        assertTrue(canImportModelLocally(root, ModelDownloadWorker.KIND_LLM, option.id))
    }

    private fun localAligner(directory: File): File {
        val model = File(directory, Qwen3ForcedAlignerReleaseDownloader.GRAPH_NAME)
        RandomAccessFile(model, "rw").use { it.setLength(Qwen3ForcedAlignerReleaseDownloader.GRAPH_SIZE) }
        RandomAccessFile(File(model.path + ".data"), "rw").use { it.setLength(Qwen3ForcedAlignerReleaseDownloader.DATA_SIZE) }
        return model
    }

    @Test fun forcedAlignerRejectsOldPackagesAndSameSizedCorruption() = runBlocking {
        val directory = File(root, Qwen3ForcedAlignerModelFiles.DIRECTORY_NAME).apply { mkdir() }
        val kind = ModelDownloadWorker.KIND_QWEN3_FORCED_ALIGNER
        File(directory, "forced_aligner.onnx").writeText("old")
        File(directory, "forced_aligner.onnx.data").writeText("old weights")
        writeSharedTokenizer()
        assertFalse(canImportModelLocally(root, kind, null))
        val graph = localAligner(directory)
        assertTrue(canImportModelLocally(root, kind, null))
        assertFalse(Qwen3ForcedAlignerReleaseDownloader.verified(graph))
    }

    @Test fun selectedForcedAlignerInAnotherFolderIsReadyWhenSharedTokenizerExists() {
        val graph = localAligner(root)
        val modelRoot = folder.newFolder("models")
        val kind = ModelDownloadWorker.KIND_QWEN3_FORCED_ALIGNER
        assertFalse(canImportModelLocally(modelRoot, kind, null, graph))
        writeSharedTokenizer(modelRoot)
        assertTrue(canImportModelLocally(modelRoot, kind, null, graph))
    }

    private fun writeSharedTokenizer(modelsRoot: File = root): File =
        Qwen3ForcedAlignerModelFiles.sharedTokenizerDirectory(modelsRoot).apply {
            mkdir()
            listOf("config.json", "tokenizer_config.json", "vocab.json", "merges.txt", "chat_template.json", "preprocessor_config.json")
                .forEach { File(this, it).writeText("local tokenizer") }
        }

    private fun sizedFile(path: String, size: Long = 1024L * 1024): File = File(root, path).also { file ->
        file.parentFile?.mkdirs()
        RandomAccessFile(file, "rw").use { it.setLength(size) }
    }

    @Test fun funAsrNpuNeedsLocalInt8AndBasePackage() {
        val id = com.subtitleedit.util.FunAsrNpu.INT8.id
        val kind = DownloadAsrModelUseCase.KIND_FUNASR_NANO
        assertFalse(canImportModelLocally(root, kind, id, hasLocalFunAsrNpu = { true }))
        sizedFile(".${FunAsrNanoModel.DIRECTORY_NAME}-download/funasr-nano-full-onnx-int8.7z", 840_913_273L)
        assertTrue(canImportModelLocally(root, kind, id, hasLocalFunAsrNpu = { true }))
        assertFalse(canImportModelLocally(root, kind, id))
        assertFalse(canImportModelLocally(root, kind, "npu-8s-fp16", hasLocalFunAsrNpu = { true }))
        assertFalse(canImportModelLocally(root, kind, "npu-8s-w8a16", hasLocalFunAsrNpu = { true }))
    }
}
