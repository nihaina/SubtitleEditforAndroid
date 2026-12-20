package com.subtitleedit.util

import java.io.File
import java.nio.file.Files
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class FunAsrNpuCacheTest {
    @get:Rule val folder = TemporaryFolder()
    private val hash = "a".repeat(64)

    @Test fun cacheOnlyRecognizesCurrentDeviceAndCompleteBinary() {
        val cache = FunAsrNpuCache(folder.root, "soc-a")
        cache.directory.mkdirs()
        File(cache.directory, "encoder8.bin.part").writeText("temp")
        File(cache.directory, "encoder8-4-invalid.bin").writeText("temp")
        assertNull(cache.installed())
        val file = cache.target(4, hash)
        file.writeText("data")
        assertEquals(file, cache.installed())
        assertEquals(hash, cache.digest(file))
        assertNull(FunAsrNpuCache(folder.root, "soc-b").digest(file))
        assertNull(cache.digest(file.copyTo(File(folder.root, file.name))))
        file.writeText("bad")
        assertNull(cache.installed())
    }

    @Test fun cacheRejectsEmptyOversizedAndLinkedBinaries() {
        val cache = FunAsrNpuCache(folder.root, "soc-a")
        cache.directory.mkdirs()
        cache.target(0, hash).createNewFile()
        File(cache.directory, "encoder8-99999999999999999999-$hash.bin").writeText("bad")
        assertNull(cache.installed())
        val outside = folder.newFile().apply { writeText("bad") }
        val link = cache.target(3, hash)
        // Windows may require elevation for symbolic links.
        if (runCatching { Files.createSymbolicLink(link.toPath(), outside.toPath()) }.isSuccess) {
            assertNull(cache.installed())
        }
    }
}
