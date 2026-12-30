package com.subtitleedit.util

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.file.Files

class SenseVoiceNpuModelPathPolicyTest {
    @Test
    fun previousRuntimeIsRejectedOnlyForKnownCacheAndExportPaths() {
        val old = "2.40.0.251030"
        for (dir in listOf(
            "file:///data/user/0/example/files/models/sensevoice-qnn/$old/8s-0123456789abcdef",
            "/storage/emulated/0/models/sensevoice-npu-8s-bin-$old",
        )) {
            for (name in listOf("model.bin", "tokens.txt")) {
                val path = "$dir/$name"
                assertTrue(SenseVoiceNpuModelPathPolicy.isObsoleteCache(path))
                assertFalse(SenseVoiceNpuModelPathPolicy.isObsoleteCache(path.replace(old, QnnRuntimeAvailability.VERSION)))
            }
        }
        assertFalse(SenseVoiceNpuModelPathPolicy.isObsoleteCache("/custom/$old/model.bin"))
        assertFalse(SenseVoiceNpuModelPathPolicy.isObsoleteCache("/custom/$old/libmodel.so"))
    }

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
    fun relocatedCatalogPairsRequireTheRequestedDurationAndBothFiles() {
        val root = Files.createTempDirectory("sensevoice-backup-spec").toFile()
        try {
            val managed = root.resolve("managed").apply { mkdirs() }
            val models = root.resolve("models").apply { mkdirs() }
            fun recover(source: java.io.File, file: String, duration: Int) =
                SenseVoiceNpuModelPathPolicy.relocateBackupPair(source.resolve(file), source.resolve("tokens.txt"),
                    duration, managed, models)
            for (option in ModelDownloader.SENSEVOICE_NPU_MODELS) {
                val seconds = requireNotNull(option.durationSeconds)
                val source = root.resolve("old/${option.directoryName}")
                val kind = InternalModelExport.senseVoiceKinds.single { it.durationSeconds == seconds }
                val installed = managed.resolve("${seconds}s-0123456789abcdef").apply { mkdirs() }
                val binary = installed.resolve("model.bin").apply { writeText("context") }
                val tokens = installed.resolve("tokens.txt").apply { writeText("tokens") }
                assertTrue(recover(source, "libmodel.so", seconds)?.model == binary)
                val exportedName = root.resolve("old/${kind.directoryName}")
                assertTrue(recover(exportedName, "model.bin", seconds)?.tokens == tokens)
                assertTrue(recover(root.resolve("my-${seconds}s-model"), "model.bin", seconds) == null)
                assertTrue(recover(source, "libmodel.so", if (seconds == 5) 8 else 5) == null)
                val export = InternalModelExport.directory(models, kind).apply { mkdirs() }
                val exportedBinary = export.resolve("model.bin").apply { writeText("export") }
                export.resolve("tokens.txt").writeText("tokens")
                assertTrue(recover(exportedName, "model.bin", seconds)?.model == exportedBinary)
                require(export.resolve("tokens.txt").delete() && tokens.delete())
                assertTrue(recover(exportedName, "model.bin", seconds) == null)
            }
        } finally {
            root.deleteRecursively()
        }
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
