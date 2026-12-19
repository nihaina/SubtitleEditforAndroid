package com.subtitleedit.work

import com.subtitleedit.usecase.DownloadAsrModelUseCase
import com.subtitleedit.usecase.DownloadedAsrModel
import com.subtitleedit.util.ModelDownloader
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

    @Test fun completeSenseVoiceBundleOrReadableArchiveCanBeImportedOffline() {
        val option = ModelDownloader.SENSEVOICE_CPU_MODEL
        val kind = DownloadAsrModelUseCase.KIND_SENSEVOICE
        sizedFile("${option.directoryName}/model.int8.onnx")
        assertFalse(canImportModelLocally(root, kind, option.id))
        File(root, "${option.directoryName}/tokens.txt").writeText("word 0")
        assertTrue(canImportModelLocally(root, kind, option.id))
        assertFalse(canImportModelLocally(root, kind, "unknown"))
        val whisper = ModelDownloader.WHISPER_MODELS.first()
        val archive = File(root, "${whisper.directoryName}.tar.bz2")
        archive.createNewFile()
        assertFalse(canImportModelLocally(root, DownloadAsrModelUseCase.KIND_WHISPER, whisper.id))
        archive.writeText("cached archive")
        assertTrue(canImportModelLocally(root, DownloadAsrModelUseCase.KIND_WHISPER, whisper.id))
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
        assertEquals("https://github.com/k2-fsa/sherpa-onnx/releases/download/asr-models-qnn/sherpa-onnx-qnn-8-seconds-sense-voice-zh-en-ja-ko-yue-2024-07-17-int8-android-aarch64.tar.bz2", eight.url)
        assertTrue(eight.url.endsWith("/${eight.directoryName}.tar.bz2"))
        File(root, "${eight.directoryName}.tar.bz2").writeText("cached archive")
        assertTrue(canImportModelLocally(root, kind, eight.id))
        assertFalse(canImportModelLocally(root, kind, "npu-10s"))
    }

    @Test fun haasAcceptsOnlyItsOwnCompleteTransducerBundle() {
        val haas = ModelDownloader.HAAS_MODEL
        val parakeet = ModelDownloader.PARAKEET_TDT_MODEL
        val kind = DownloadAsrModelUseCase.KIND_HAAS
        val required = ModelDownloader.parakeetRequiredFileNames(haas.architecture)

        required.forEach { sizedFile("${parakeet.directoryName}/$it") }
        assertFalse(canImportModelLocally(root, kind, haas.modelType))

        required.filterNot { it == "tokens.txt" }.forEach { sizedFile("${haas.directoryName}/$it") }
        assertFalse(canImportModelLocally(root, kind, haas.modelType))
        File(root, "${haas.directoryName}/tokens.txt").writeText("word 0")
        assertTrue(canImportModelLocally(root, kind, haas.modelType))
        assertFalse(canImportModelLocally(root, kind, parakeet.modelType))
    }

    @Test fun qwenStagingRequiresTheFullBundleForTheRequestedVariant() {
        val option = ModelDownloader.QWEN3_ASR_MODELS.first()
        val staging = ".qwen3_${option.id}_modelscope_downloading"
        for (name in listOf("conv_frontend.onnx", "encoder.int8.onnx", "decoder.int8.onnx")) {
            sizedFile("$staging/${option.remoteModelDirectory}/$name")
        }
        val kind = DownloadAsrModelUseCase.KIND_QWEN3_ASR
        assertFalse(canImportModelLocally(root, kind, option.id))
        val tokenizer = File(root, "$staging/tokenizer").apply { mkdir() }
        listOf("config.json", "tokenizer_config.json", "vocab.json", "merges.txt", "chat_template.json", "preprocessor_config.json")
            .forEach { File(tokenizer, it).writeText("tokenizer data") }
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

    @Test fun cachedForcedAlignerIsValidatedAndPublishedWithoutCreatingDownloadCache() = runBlocking {
        val directory = File(root, Qwen3ForcedAlignerModelFiles.DIRECTORY_NAME).apply { mkdir() }
        val graph = File(directory, "forced_aligner.onnx").apply { writeText("local graph") }
        val kind = ModelDownloadWorker.KIND_QWEN3_FORCED_ALIGNER
        assertFalse(canImportModelLocally(root, kind, null))
        Qwen3ForcedAlignerModelFiles.dataFile(graph).writeText("local tensors")
        assertFalse(canImportModelLocally(root, kind, null))
        val tokenizer = writeSharedTokenizer()
        assertTrue(canImportModelLocally(root, kind, null))
        val actions = mutableListOf<String>()
        val result = Qwen3ForcedAlignerReleaseDownloader.downloadAndInstall(
            directory,
            validate = { assertEquals(graph, it); actions += "validate" },
            publish = { assertEquals(graph, it); actions += "publish" },
            onProgress = {},
        )
        assertEquals(graph, result)
        assertEquals(listOf("validate", "publish"), actions)
        assertEquals(setOf(directory.name, tokenizer.name), root.listFiles()?.map(File::getName)?.toSet())
    }

    @Test fun selectedForcedAlignerInAnotherFolderIsReadyWhenSharedTokenizerExists() {
        val graph = folder.newFile("forced_aligner.onnx").apply { writeText("local graph") }
        Qwen3ForcedAlignerModelFiles.dataFile(graph).writeText("local tensors")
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

    @Test fun funAsrNpuNeedsBothExactEncoderAndBasePackage() {
        val root = kotlin.io.path.createTempDirectory().toFile()
        try {
            val option = com.subtitleedit.util.FunAsrNpu.FP16
            val kind = DownloadAsrModelUseCase.KIND_FUNASR_NANO
            val binary = option.file(root)
            binary.parentFile!!.mkdirs()
            java.io.RandomAccessFile(binary, "rw").use { it.setLength(option.size) }
            assertFalse(canImportModelLocally(root, kind, option.id))
            val base = File(root, ".${FunAsrNanoModel.DIRECTORY_NAME}-download/funasr-nano-full-onnx-int8.7z")
            base.parentFile!!.mkdirs()
            java.io.RandomAccessFile(base, "rw").use { it.setLength(840_913_273L) }
            assertTrue(canImportModelLocally(root, kind, option.id))
            assertFalse(canImportModelLocally(root, kind, com.subtitleedit.util.FunAsrNpu.W8A16.id))
            binary.writeText("truncated")
            assertFalse(canImportModelLocally(root, kind, option.id))
        } finally {
            root.deleteRecursively()
        }
    }
}
