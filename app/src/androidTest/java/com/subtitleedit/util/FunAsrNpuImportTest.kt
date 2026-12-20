package com.subtitleedit.util

import android.content.Context
import android.content.ContextWrapper
import android.net.Uri
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import java.io.RandomAccessFile
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeNotNull
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class FunAsrNpuImportTest {
    /** Opt in with -e funAsrQnnLibrary <app-readable SO path> on an HTP FP16 device. */
    @Test fun compileAndReuseDeviceContext() {
        val path = InstrumentationRegistry.getArguments().getString("funAsrQnnLibrary")
        assumeNotNull(path)
        val source = File(requireNotNull(path))
        val base = ApplicationProvider.getApplicationContext<Context>()
        val root = File(base.filesDir, "qnn-test-${System.nanoTime()}")
        val exports = File(requireNotNull(base.getExternalFilesDir(null)), root.name)
        val context = object : ContextWrapper(base) {
            override fun getFilesDir() = root
            override fun getCodeCacheDir() = File(base.codeCacheDir, root.name)
        }
        try {
            runBlocking {
                val importer = FunAsrNpuImporter(context)
                assertFalse(importer.canImportLocally())
                val binary = importer.importFile(Uri.fromFile(source), root) { }
                assertTrue(importer.canImportLocally())
                assertEquals(FunAsrNpu.FP16, FunAsrNpu.fromFile(context, binary))
                assertEquals(binary.length(), FunAsrNpu.open(context, binary).bytes.capacity().toLong())
                val time = binary.lastModified()
                val reused = kotlinx.coroutines.withContext(LocalModelImportOnly) { importer.install { } }
                assertEquals(binary, reused)
                assertEquals(time, reused.lastModified())
                assertFalse(context.codeCacheDir.walk().any { it.extension == "so" && it.name.startsWith("manual") })
                val cache = FunAsrNpuCache.forDevice(context)
                val folder = InternalModelExport.export(
                    cache.directory, exports, InternalModelExport.Kind.FUNASR_NPU_8, cache
                ) { _, _ -> }
                val copy = folder.listFiles()!!.single()
                assertEquals(copy, cache.exportedFile(folder))
                assertEquals(binary.length(), copy.length())
                assertEquals(cache.digest(binary), FunAsrNanoModel.sha256(copy))
                assertEquals(time, binary.lastModified())
                RandomAccessFile(binary, "rw").use {
                    val first = it.read()
                    it.seek(0L)
                    it.write(first xor 1)
                }
                assertTrue(runCatching { FunAsrNpu.open(context, binary) }.isFailure)
                assertTrue(binary.delete())
                assertFalse(importer.canImportLocally())
                val restored = importer.importFile(Uri.fromFile(copy), root) { }
                assertEquals(binary, restored)
                assertEquals(copy.length(), FunAsrNpu.open(context, restored).bytes.capacity().toLong())
                assertEquals(restored, kotlinx.coroutines.withContext(LocalModelImportOnly) { importer.install { } })
                RandomAccessFile(copy, "rw").use {
                    val first = it.read()
                    it.seek(0L)
                    it.write(first xor 1)
                }
                assertTrue(runCatching { importer.importFile(Uri.fromFile(copy), root) { } }.isFailure)
                assertEquals(cache.digest(restored), FunAsrNanoModel.sha256(restored))
                assertFalse(context.codeCacheDir.walk().any { it.name == "manual.bin" })
            }
        } finally {
            exports.deleteRecursively()
            context.codeCacheDir.deleteRecursively()
            root.deleteRecursively()
        }
    }
}
