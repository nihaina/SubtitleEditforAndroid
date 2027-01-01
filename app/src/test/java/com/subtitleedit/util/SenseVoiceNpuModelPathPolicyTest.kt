package com.subtitleedit.util

import java.io.File
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class SenseVoiceNpuModelPathPolicyTest {
    @get:Rule val tmp = TemporaryFolder()

    @Test fun onlyCurrentCompiledModelAndExportNamesAreSupported() {
        val version = QnnRuntimeAvailability.VERSION
        for (kind in InternalModelExport.senseVoiceKinds) {
            val id = SenseVoiceNpuModelImporter.directoryName(kind.durationSeconds)
            val path = "file:///data/user/0/app/files/models/sensevoice-qnn/int8-$version/$id/model.bin"
            val exported = "/storage/emulated/0/models/${kind.directoryName}/tokens.txt"
            for (current in listOf(path, exported)) {
                assertFalse(SenseVoiceNpuModelPathPolicy.isObsoleteCache(current))
                assertTrue(SenseVoiceNpuModelPathPolicy.isObsoleteCache(current.replace(version, "2.0.0.0")))
                assertTrue(SenseVoiceNpuModelPathPolicy.isObsoleteCache(current.replace("int8-", "")))
            }
            assertTrue(SenseVoiceNpuModelPathPolicy.isObsoleteCache(path.replace(id, "8s-ffffffffffffffff")))
            assertTrue(SenseVoiceNpuModelPathPolicy.isObsoleteCache("/custom/$id/model.bin"))
        }
    }

    @Test fun oldCacheAndMixedOrIncompleteBackupsCannotBeReactivated() {
        val kind = InternalModelExport.Kind.SENSEVOICE_NPU_8
        val cache = tmp.newFolder("sensevoice-qnn", "int8-${QnnRuntimeAvailability.VERSION}")
        val source = File(cache, SenseVoiceNpuModelImporter.directoryName(8)).apply { mkdirs() }
        val downloads = tmp.newFolder("models")
        val model = source.resolve("model.bin").apply { writeText("model") }
        val tokens = source.resolve("tokens.txt").apply { writeText("tokens") }
        fun restore(m: File, t: File, seconds: Int?) =
            SenseVoiceNpuModelPathPolicy.relocateBackupPair(m, t, seconds, cache, downloads)
        assertNull(restore(model, tokens, 5))
        assertNull(restore(source.resolve("libmodel.so"), tokens, 8))
        assertNull(restore(model, File(downloads, "tokens.txt"), 8))
        assertNull(restore(model, tokens, 8))
        val export = InternalModelExport.directory(downloads, kind).apply { mkdirs() }
        model.copyTo(export.resolve("model.bin"))
        tokens.copyTo(export.resolve("tokens.txt"))
        assertNull(restore(model, tokens, null))
        assertNull(InternalModelExport.completeSenseVoiceFiles(export))
    }
}
