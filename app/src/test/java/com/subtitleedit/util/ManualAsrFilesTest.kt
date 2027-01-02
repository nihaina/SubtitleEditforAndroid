package com.subtitleedit.util

import com.subtitleedit.util.asr.AsrPart
import com.subtitleedit.util.asr.AsrReleases
import com.subtitleedit.util.asr.LocalAsrFiles
import com.subtitleedit.util.asr.OnnxGraphInfo
import com.subtitleedit.util.asr.SenseVoiceLocalSource
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.RandomAccessFile
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class ManualAsrFilesTest {
    @get:Rule val temp = TemporaryFolder()

    private fun number(n: Int): ByteArray = if (n < 128) byteArrayOf(n.toByte())
        else byteArrayOf((128 or (n and 127)).toByte()) + number(n ushr 7)
    private fun field(id: Int, data: ByteArray) = number(id * 8 + 2) + number(data.size) + data
    private fun named(id: Int, key: String) = field(id, field(1, key.encodeToByteArray()))
    private fun entry(key: String, value: String) =
        field(13, field(1, key.encodeToByteArray()) + field(2, value.encodeToByteArray()))
    private fun graph(
        name: String, input: String, output: String, data: String? = null, dir: File = temp.root,
    ): File {
        var bytes = byteArrayOf()
        if (data != null) bytes += field(5, entry("location", data) + entry("offset", "1") + entry("length", "3"))
        input.split(" ").forEach { bytes += named(11, it) }
        output.split(" ").forEach { bytes += named(12, it) }
        return File(dir, name).apply { writeBytes(field(7, bytes)) }
    }

    private fun vocab(dir: File = temp.root) = File(dir, "中文 词表").apply { writeText("<unk> 0\nA 1\n") }

    @Test fun npuSelectionDoesNotAdoptUnrelatedCompanions() = runBlocking {
        val model = temp.newFile("engine")
        val userTokens = vocab(temp.newFolder())
        val files = LocalAsrFiles(encoder = model, tokens = userTokens)
        temp.newFile("tokens.txt").writeText("other")
        temp.newFile("frontend.bin").writeBytes(ByteArray(40_320))
        assertEquals(files, SenseVoiceLocalSource.withSiblings(files))
    }

    @Test fun npuArchiveUsesTheLibraryInsideAndLimitsPrecedingEntries() {
        fun archive(seconds: Int, size: Int): File = temp.newFile().also { file ->
            ZipOutputStream(file.outputStream()).use { zip ->
                zip.putNextEntry(ZipEntry("frontend.bin"))
                zip.write(ByteArray(size))
                zip.putNextEntry(ZipEntry(AsrReleases.npu(seconds).library.path))
            }
        }
        for (seconds in listOf(5, 8, 10)) {
            assertEquals(seconds, SenseVoiceLocalSource.archiveDuration(archive(seconds, 40_320).inputStream()))
        }
        assertThrows(IllegalArgumentException::class.java) {
            SenseVoiceLocalSource.archiveDuration(archive(10, 40_321).inputStream())
        }
    }

    @Test fun looseSenseVoiceUsesGraphPortsAndAcceptsIndependentTokenPath() {
        val file = graph("自选模型.bin", "x x_length language text_norm", "logits")
        val tokens = vocab(temp.newFolder())
        val files = LocalAsrFiles(tokens = tokens).with(AsrPart.ENCODER, file)
        assertEquals(files, files.requireComplete(AsrModelChoice.SENSEVOICE))
        assertThrows(IllegalArgumentException::class.java) {
            files.requireComplete(AsrModelChoice.PARAKEET_TDT)
        }
        assertFalse(File(temp.root, "SHA256SUMS.txt").exists())
    }

    @Test fun embeddedWeightsAreSkippedAndTruncationIsRejected() {
        val file = temp.newFile()
        val payload = 128 * 1024 * 1024
        val names = named(11, "x") + named(12, "logits")
        val raw = number(9 * 8 + 2) + number(payload)
        val tensor = number(5 * 8 + 2) + number(payload + raw.size)
        RandomAccessFile(file, "rw").use { f ->
            f.write(number(7 * 8 + 2) + number(tensor.size + raw.size + payload + names.size))
            f.write(tensor + raw)
            f.seek(f.filePointer + payload)
            f.write(names)
        }
        assertTrue(OnnxGraphInfo.read(file).requireWeights(file).isEmpty())
        RandomAccessFile(file, "rw").use { it.setLength(file.length() - 1) }
        assertThrows(IllegalArgumentException::class.java) { OnnxGraphInfo.read(file) }
    }

    @Test fun readsDeclaredShardInsteadOfGuessingFromGraphFilename() {
        val graph = graph("改名.onnx", "audio", "encoded ctc_logits", "tensors.raw")
        val data = temp.newFile("tensors.raw").apply { writeText("1234") }
        val token = vocab()
        val files = LocalAsrFiles.fromDirectory(AsrModelChoice.PARAKEET_CTC, temp.root)
        assertEquals(LocalAsrFiles(graph, tokens = token), files)
        assertEquals(listOf(data.canonicalFile), OnnxGraphInfo.read(graph).requireWeights(graph))
        data.writeText("12")
        assertThrows(IllegalArgumentException::class.java) { files.requireComplete(AsrModelChoice.PARAKEET_CTC) }
        assertTrue(data.delete())
        assertThrows(IllegalArgumentException::class.java) { files.requireComplete(AsrModelChoice.PARAKEET_CTC) }
    }

    @Test fun externalReferencesCannotEscapeModelDirectory() {
        val parent = temp.newFolder()
        File(temp.root, "outside").writeText("1234")
        val bad = graph("bad", "audio", "encoded", "../outside", parent)
        assertThrows(IllegalArgumentException::class.java) { OnnxGraphInfo.read(bad) }
    }

    @Test fun detectsNemoGraphsAndRejectsAmbiguousOrIncompleteFolders() {
        val encoder = graph("A", "audio", "encoded")
        val decoder = graph("任意名字", "token s0 s1", "prediction next0 next1")
        val tokens = vocab()
        assertThrows(IllegalArgumentException::class.java) {
            LocalAsrFiles.fromDirectory(AsrModelChoice.HAAS, temp.root)
        }
        val joiner = graph("link", "encoder prediction", "scores")
        val selected = LocalAsrFiles.fromDirectory(AsrModelChoice.HAAS, temp.root)
        assertEquals(LocalAsrFiles(encoder, decoder, joiner, tokens), selected)
        graph("B", "audio", "encoded")
        assertThrows(IllegalArgumentException::class.java) {
            LocalAsrFiles.fromDirectory(AsrModelChoice.PARAKEET_TDT, temp.root)
        }
    }

    @Test fun qwenTokenizerFolderAndGraphsCanBeRenamed() {
        val enc = graph("A", "features", "audio")
        val dec = graph("B", "input_ids audio indexes key_0 value_0", "logits next_key_0")
        val conv = graph("C", "chunks length", "features")
        val tokenizer = temp.newFolder("分词器")
        File(tokenizer, "vocab.json").writeText("{}")
        assertFalse(LocalAsrFiles.tokenizerReady(tokenizer))
        File(tokenizer, "merges.txt").writeText("a b")
        assertEquals(
            LocalAsrFiles(enc, dec, conv, tokenizer),
            LocalAsrFiles.fromDirectory(AsrModelChoice.QWEN_SMALL, temp.root)
        )
    }

    @Test fun customAlignerCanBeMonolithicOrReferenceOtherFiles() {
        val names = "input_ids input_features attention_mask feature_attention_mask"
        val mono = graph("freestanding", names, "logits")
        assertEquals(mono, Qwen3ForcedAlignerModelFiles.select(listOf(mono)))
        val split = graph("自选对齐器", names, "logits", "weights.bin")
        val weights = temp.newFile("weights.bin").apply { writeText("1234") }
        assertEquals(split, Qwen3ForcedAlignerModelFiles.select(listOf(split)))
        assertEquals(split, Qwen3ForcedAlignerModelFiles.select(listOf(weights, split)))
        assertThrows(IllegalArgumentException::class.java) {
            Qwen3ForcedAlignerModelFiles.select(listOf(temp.newFile(), split))
        }
        assertFalse(Qwen3ForcedAlignerModelFiles.isComplete(split))
        assertTrue(Qwen3ForcedAlignerModelFiles.isUsable(split))
    }
}
