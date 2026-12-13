package com.subtitleedit.util

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.subtitleedit.model.FileBrowserSearch
import java.net.URI
import java.nio.file.Files
import java.nio.file.Paths
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class DirectoryEncodingTest {
    @Test fun malformedNameCannotCrashOrAliasARealFile() {
        val root = Files.createTempDirectory(
            InstrumentationRegistry.getInstrumentation().targetContext.cacheDir.toPath(), "directory-encoding"
        )
        // Raw bytes 2e c3 14 20 20 from the failing Android directory.
        val invalid = Paths.get(URI.create(root.toUri().toASCIIString() + ".%C3%14%20%20"))
        val valid = root.resolve(".\uFFFD\u0014  ")
        val subtitle = root.resolve("\u5b57\u5e55\uD83C\uDFB5.srt")
        try {
            Files.createFile(invalid)
            Files.createFile(valid)
            Files.write(subtitle, byteArrayOf(1, 2, 3))
            val directory = root.toFile()
            val cache = BrowserDirectoryCache()
            assertEquals(2, cache.itemCount(directory))
            val listing = cache.load(directory)
            assertTrue(listing.listingSucceeded)
            assertEquals(setOf(valid.toFile(), subtitle.toFile()), listing.entries.map { it.file }.toSet())
            assertEquals(3L, DirectorySizeReader.size(directory))
            assertEquals(listOf(subtitle.toFile()), FileBrowserSearch.search(
                directory, "srt", includeHidden = true, includeFile = { true }
            ))
            assertNull(directory.listDirectoryEntries(requireComplete = true))
            assertTrue(Files.exists(invalid))
            assertTrue(Files.exists(valid))
        } finally {
            Files.deleteIfExists(invalid)
            Files.deleteIfExists(valid)
            Files.deleteIfExists(subtitle)
            Files.deleteIfExists(root)
        }
    }
}
