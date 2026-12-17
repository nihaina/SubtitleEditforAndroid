package com.subtitleedit.util

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.file.Files

class SenseVoiceNpuModelPathPolicyTest {
    @Test
    fun detectsSupportedDurationsWithoutMatchingLongerNumbers() {
        for (seconds in listOf(5, 8, 10)) {
            for (separator in listOf("-", "_", " ", "%20")) {
                val path = "content://models/qnn-$seconds${separator}seconds-sense-voice/libmodel.so"
                assertTrue(SenseVoiceNpuModelPathPolicy.detectDuration(path) == seconds)
            }
        }
        assertTrue(SenseVoiceNpuModelPathPolicy.detectDuration("qnn-18-seconds/libmodel.so") == null)
    }

    @Test
    fun contextBinarySelectionRecognizesFileAndContentPaths() {
        assertTrue(
            SenseVoiceNpuModelPathPolicy.isContextBinarySelection(
                "file:///data/user/0/com.TusmugiSub/files/model.bin"
            )
        )
        assertTrue(
            SenseVoiceNpuModelPathPolicy.isContextBinarySelection(
                "content://provider/models/MODEL.BIN?token=1"
            )
        )
        assertFalse(
            SenseVoiceNpuModelPathPolicy.isContextBinarySelection(
                "content://provider/models/libmodel.so"
            )
        )
    }

    @Test
    fun managedFileCheckRejectsSiblingDirectories() {
        val parent = Files.createTempDirectory("sensevoice-path-policy").toFile()
        try {
            val root = parent.resolve("models").apply { mkdirs() }
            val nested = root.resolve("npu/libmodel.so").apply {
                requireNotNull(parentFile).mkdirs()
                writeText("model")
            }
            val sibling = parent.resolve("models-backup/libmodel.so").apply {
                requireNotNull(parentFile).mkdirs()
                writeText("model")
            }

            assertTrue(SenseVoiceNpuModelPathPolicy.isInside(root, nested))
            assertFalse(SenseVoiceNpuModelPathPolicy.isInside(root, sibling))
        } finally {
            parent.deleteRecursively()
        }
    }

    @Test
    fun installedModelLookupRequiresMatchingDurationBinAndTokens() {
        val root = Files.createTempDirectory("sensevoice-installed-models").toFile()
        try {
            val incomplete = root.resolve("5s-old").apply { mkdirs() }
            incomplete.resolve("model.bin").writeText("bin")

            val fiveSecond = root.resolve("5s-current").apply { mkdirs() }
            val fiveSecondBin = fiveSecond.resolve("model.bin").apply { writeText("bin") }
            fiveSecond.resolve("tokens.txt").writeText("tokens")

            val tenSecond = root.resolve("10s-current").apply { mkdirs() }
            tenSecond.resolve("model.bin").writeText("bin")
            tenSecond.resolve("tokens.txt").writeText("tokens")

            val selected = SenseVoiceNpuModelPathPolicy.findLatestCompleteModel(root, 5)

            assertTrue(selected?.first?.canonicalFile == fiveSecondBin.canonicalFile)
            assertTrue(SenseVoiceNpuModelPathPolicy.findLatestCompleteModel(root, 10) != null)
            assertTrue(SenseVoiceNpuModelPathPolicy.findLatestCompleteModel(root, 8) == null)
            val eightSecond = root.resolve("8s-current").apply { mkdirs() }
            val binary = eightSecond.resolve("model.bin").apply { writeText("bin") }
            val tokens = eightSecond.resolve("tokens.txt").apply { writeText("tokens") }
            assertTrue(SenseVoiceNpuModelPathPolicy.findLatestCompleteModel(root, 8) == (binary to tokens))
            assertTrue(SenseVoiceNpuModelPathPolicy.findLatestCompleteModel(root, 9) == null)
        } finally {
            root.deleteRecursively()
        }
    }
}
