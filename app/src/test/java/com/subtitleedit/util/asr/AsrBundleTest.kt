package com.subtitleedit.util.asr

import com.subtitleedit.util.LocalModelImportOnly
import com.subtitleedit.util.ResumableModelDownload
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.net.InetAddress
import java.net.Proxy
import java.security.MessageDigest
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okio.Buffer
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class AsrBundleTest {
    @get:Rule val tmp = TemporaryFolder()
    private val root get() = tmp.root
    private val downloader = ResumableModelDownload(OkHttpClient.Builder().proxy(Proxy.NO_PROXY).build())
    private val files = linkedMapOf(
        "encoder.int8.onnx" to "graph",
        "encoder.int8.onnx.data" to "weights",
        "tokenizer/vocab.json" to "vocabulary",
    )
    private val original = archive(files)

    private fun archive(parts: Map<String, String>): ByteArray = ByteArrayOutputStream().also { bytes ->
        ZipOutputStream(bytes).use { zip ->
            parts.forEach { (name, text) ->
                zip.putNextEntry(ZipEntry(name))
                zip.write(text.toByteArray())
                zip.closeEntry()
            }
        }
    }.toByteArray()

    private fun hash(bytes: ByteArray) = AsrBundle.hex(MessageDigest.getInstance("SHA-256").digest(bytes))

    private fun bundle(base: String = "https://example.invalid") = AsrBundle(
        "test-int8", "$base/releases/tag/v1", original.size.toLong(), hash(original),
        files.map { (name, text) -> AsrFile(name, text.length.toLong(), hash(text.toByteArray())) },
    )

    @Test fun manualAndOfflineImportsValidateEveryFileIncludingExternalWeights() = runBlocking {
        val model = bundle()
        assertFalse(model.available(root))
        val installed = model.install(root, downloader, {}) { original.inputStream() }
        assertTrue(model.verified(installed))
        assertTrue(model.available(root))
        assertEquals(installed, withContext(LocalModelImportOnly) { model.install(root, downloader, {}) })
        val data = installed.resolve("encoder.int8.onnx.data")
        data.writeText("corrupt")
        assertFalse(model.verified(installed))
        val fail = runCatching { withContext(LocalModelImportOnly) { model.install(root, downloader, {}) } }
        assertTrue(fail.exceptionOrNull() is IOException)
        assertTrue(data.delete())
        assertFalse(model.complete(installed))
        assertFalse(model.available(root))
        val savedZip = root.resolve(model.archiveName).apply { writeBytes(original) }
        withContext(LocalModelImportOnly) { model.install(root, downloader, {}) }
        assertTrue(savedZip.isFile)
        assertTrue(model.verified(installed))
    }

    @Test fun invalidOrCancelledManualImportKeepsPreviousPackage() = runBlocking {
        val model = bundle()
        val installed = model.install(root, downloader, {}) { original.inputStream() }
        val duplicate = archive(files + ("encoder.int8.onnx.datz" to "weights"))
            .toString(Charsets.ISO_8859_1).replace("onnx.datz", "onnx.data").toByteArray(Charsets.ISO_8859_1)
        val failures = listOf(
            archive(files - "tokenizer/vocab.json"),
            archive(files + ("encoder.int8.onnx" to "other")),
            archive(files + ("encoder.int8.onnx.data" to "oversized")),
            archive(files + ("unknown" to "unregistered")),
            archive(files + ("../escape.txt" to "unexpected")),
            duplicate,
        )
        failures.forEach { bad ->
            assertTrue(runCatching { model.install(root, downloader, {}) { bad.inputStream() } }.isFailure)
            assertTrue(model.verified(installed))
            assertEquals(listOf(installed), root.listFiles()!!.toList())
        }
        val cancelled = runCatching {
            model.install(root, downloader, { if (it.totalBytes > 0) throw CancellationException() }) {
                original.inputStream()
            }
        }
        assertTrue(cancelled.exceptionOrNull() is CancellationException)
        assertTrue(model.verified(installed))
        assertEquals(listOf(installed), root.listFiles()!!.toList())
    }

    @Test fun singleDownloadServesConcurrentRequestsAndRecoversInterruptedSwap() = runBlocking {
        MockWebServer().use { server ->
            server.start(InetAddress.getByName("127.0.0.1"), 0)
            val model = bundle("http://127.0.0.1:" + server.port)
            server.enqueue(MockResponse().setBody(Buffer().write(original)))
            server.enqueue(MockResponse().setResponseCode(503))
            val results = List(2) { async { model.install(root, downloader, {}) } }.awaitAll()
            assertEquals(1, server.requestCount)
            assertEquals("/releases/download/v1/test-int8.zip", server.takeRequest().path)
            val target = results.first()
            assertEquals(target, results.last())
            assertFalse(root.resolve(model.archiveName).exists())
            assertTrue(target.renameTo(root.resolve(".test-int8.previous")))
            assertTrue(model.available(root))
            assertEquals(target, withContext(LocalModelImportOnly) { model.install(root, downloader, {}) })
            assertTrue(model.verified(target))
            assertEquals(listOf(target), root.listFiles()!!.toList())
        }
    }

    @Test fun repoSplitKeepsExistingWeightsAndOnlyAcceptsCompleteMetadataPairs() = runBlocking {
        val current = files + mapOf("NOTICE.txt" to "new notice", "SHA256SUMS.txt" to "new")
        val previous = files + mapOf("NOTICE.txt" to "original notice", "SHA256SUMS.txt" to "old")
        fun entry(k: String, v: String) = AsrFile(k, v.length.toLong(), hash(v.toByteArray()))
        val archive = archive(current)
        val old = archive(previous)
        val model = AsrBundle(
            "same-weights", "https://example.invalid", archive.size.toLong(), hash(archive),
            current.map { (k, v) -> entry(k, v) },
            AsrPackaging(old.size.toLong(), hash(old),
                entry("NOTICE.txt", previous.getValue("NOTICE.txt")), entry("SHA256SUMS.txt", "old")),
        )
        val cached = root.resolve(model.archiveName).apply { writeBytes(old) }
        withContext(LocalModelImportOnly) {
            assertTrue(model.available(root))
            val installed = model.install(root, downloader, {})
            assertTrue(model.verified(installed))
            assertTrue(cached.delete())
            assertEquals(installed, model.install(root, downloader, {}))
            assertEquals("original notice", installed.resolve("NOTICE.txt").readText())
            for (bad in listOf(
                previous + ("SHA256SUMS.txt" to "new"),
                current + ("NOTICE.txt" to "original notice"),
                previous + ("encoder.int8.onnx.data" to "corrupt"),
            )) {
                assertTrue(runCatching { model.install(root, downloader, {}) { archive(bad).inputStream() } }.isFailure)
                assertTrue(model.verified(installed))
            }
            model.install(root, downloader, {}) { archive.inputStream() }
            assertEquals("new notice", installed.resolve("NOTICE.txt").readText())
            assertTrue(model.verified(installed))
            model.install(root, downloader, {}) { old.inputStream() }
            assertTrue(model.verified(installed))
        }
    }

    @Test fun noTwoReleasesShareAnInstallLocationAndEveryArchiveIsPinned() {
        assertEquals(9, AsrReleases.all.size)
        assertEquals(AsrReleases.all.size, AsrReleases.all.map { it.name }.distinct().size)
        val digest = Regex("[0-9a-f]{64}")
        for (bundle in AsrReleases.all) {
            assertTrue(bundle.url.startsWith("https://github.com/nihaina/"))
            assertTrue(bundle.url.contains("/releases/download/"))
            assertTrue(bundle.name.contains("int8", ignoreCase = true))
            assertTrue(bundle.bytes > 0 && digest.matches(bundle.sha256))
            assertTrue(bundle.files.all { it.bytes > 0 && digest.matches(it.sha256) })
            assertEquals(bundle.files.size, bundle.files.map { it.path }.distinct().size)
        }
    }
}
