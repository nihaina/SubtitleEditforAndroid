package com.subtitleedit.util

import java.io.File
import java.io.IOException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class InternalModelExportTest {
    @get:Rule val temporary = TemporaryFolder()
    private val funAsr = InternalModelExport.Kind.FUNASR_NPU_8

    private suspend fun createEncoder(cache: FunAsrNpuCache): File {
        assertTrue(cache.directory.mkdirs())
        val source = cache.directory.resolve("encoder8.bin.part").apply { writeText("encoder") }
        val target = cache.target(source.length(), FunAsrNanoModel.sha256(source))
        assertTrue(source.renameTo(target))
        return target
    }

    @Test fun everyDownloadDurationHasItsOwnExportDirectory() {
        val kinds = InternalModelExport.Kind.entries
        assertEquals(ModelDownloader.SENSEVOICE_NPU_DURATIONS, InternalModelExport.senseVoiceKinds.map { it.durationSeconds })
        assertEquals(kinds.size, kinds.map { it.directoryName }.distinct().size)
        assertEquals(
            "sensevoice-npu-int8-8s-bin-${SenseVoiceNpuModelImporter.QNN_RUNTIME_VERSION}",
            InternalModelExport.Kind.SENSEVOICE_NPU_8.directoryName
        )
    }

    @Test fun exportsSenseVoiceBinaryTogetherWithTokens() = runBlocking {
        val source = temporary.newFolder("sensevoice")
        source.resolve("model.bin").writeText("binary")
        source.resolve("tokens.txt").writeBytes(ByteArray(315894))
        source.resolve("frontend.bin").writeBytes(ByteArray(40320))
        val digest = FunAsrNanoModel.sha256(source.resolve("model.bin"))
        source.resolve("context.txt").writeText(SenseVoiceNpuModelImporter.deviceKey(5) + "\n6\n" + digest)
        val downloads = temporary.newFolder("downloads")

        val exported = InternalModelExport.export(
            source, downloads, InternalModelExport.Kind.SENSEVOICE_NPU_5
        ) { _, _ -> }
        val pair = InternalModelExport.completeSenseVoiceFiles(exported)
        assertNotNull(pair)
        assertEquals("binary", pair!!.first.readText())
        assertEquals(315894L, pair.second.length())
        assertEquals(40320L, exported.resolve("frontend.bin").length())
        assertEquals(source.resolve("context.txt").readText(), exported.resolve("context.txt").readText())
        source.resolve("model.bin").writeText("broken")
        val corrupt = runCatching {
            InternalModelExport.export(source, downloads, InternalModelExport.Kind.SENSEVOICE_NPU_5) { _, _ -> }
        }
        assertTrue(corrupt.exceptionOrNull() is IOException)
        assertEquals("binary", pair.first.readText())
        pair.second.delete()
        assertFalse(InternalModelExport.completeSenseVoiceFiles(exported) != null)
    }

    @Test fun exportsOnlyTheDeviceEncoderAndRecognizesItForMigration() = runBlocking {
        val cache = FunAsrNpuCache(temporary.root, "soc-a")
        val original = createEncoder(cache)
        cache.directory.resolve("encoder8.bin.part").writeText("pending")
        val downloads = temporary.newFolder("downloads")
        var progress = 0L to 0L
        val folder = InternalModelExport.export(cache.directory, downloads, funAsr, cache) { copied, total ->
            progress = copied to total
        }
        val bin = folder.listFiles()!!.single()
        assertEquals("encoder", bin.readText())
        assertEquals("encoder", original.readText())
        assertEquals(original.length() to original.length(), progress)
        assertEquals(bin, cache.exportedFile(folder))
        assertEquals(cache.digest(original), cache.restoreDigest(bin.name, bin.length()))
        assertNull(cache.restoreDigest(bin.name, bin.length() - 1))
        assertNull(cache.restoreDigest("other-" + bin.name, bin.length()))
        assertNull(FunAsrNpuCache(temporary.root, "soc-b").exportedFile(folder))
        assertNull(InternalModelExport.completeSenseVoiceFiles(folder))
        assertEquals(listOf(folder), ModelDirectoryMigration.findRecognizedModels(downloads))
        bin.writeText("short")
        assertNull(cache.exportedFile(folder))
        assertTrue(ModelDirectoryMigration.findRecognizedModels(downloads).isEmpty())
    }

    @Test fun cancellationAndBadDigestPreserveThePreviousExport() = runBlocking {
        val cache = FunAsrNpuCache(temporary.root, "soc-a")
        val original = createEncoder(cache)
        val downloads = temporary.newFolder("downloads")
        val folder = InternalModelExport.directory(downloads, funAsr).apply { mkdir() }
        val previous = folder.resolve("previous.bin").apply { writeText("old") }
        val cancelled = runCatching {
            InternalModelExport.export(cache.directory, downloads, funAsr, cache) { _, _ ->
                throw CancellationException("cancel")
            }
        }
        assertTrue(cancelled.exceptionOrNull() is CancellationException)
        assertEquals("old", previous.readText())
        original.writeText("corrupt")
        val failed = runCatching {
            InternalModelExport.export(cache.directory, downloads, funAsr, cache) { _, _ -> }
        }
        assertTrue(failed.exceptionOrNull() is IOException)
        assertEquals("old", previous.readText())
        assertEquals(folder, downloads.listFiles()!!.single())
        original.writeText("encoder")
        InternalModelExport.export(cache.directory, downloads, funAsr, cache) { _, _ -> }
        assertFalse(previous.exists())
        assertEquals("encoder", cache.exportedFile(folder)!!.readText())
        assertEquals(folder, downloads.listFiles()!!.single())
    }
}
