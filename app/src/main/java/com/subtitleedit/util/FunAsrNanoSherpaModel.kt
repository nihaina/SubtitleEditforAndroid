package com.subtitleedit.util

import android.content.Context
import android.net.Uri
import androidx.documentfile.provider.DocumentFile
import java.io.File
import java.io.IOException
import java.security.MessageDigest
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient

/** Sherpa Fun-ASR-Nano bundle with a shared adaptor and CTC graph. */
internal object FunAsrNanoSherpaModel {
    const val DIRECTORY_NAME = "sherpa-onnx-funasr-nano-int8-2025-12-30-with-ctc"
    private const val RELEASE_TAG = "v1.2.0"
    private const val ARCHIVE = "sherpa-onnx-funasr-nano-int8-2025-12-30-with-ctc-v1.2.0.7z.001"
    private const val ARCHIVE_URL =
        "https://github.com/nihaina/funasr-nano-with-ctc/releases/download/$RELEASE_TAG/$ARCHIVE"
    private const val ARCHIVE_SIZE = 856_461_029L
    private const val ARCHIVE_SHA256 = "904335cb48d4f65e433eebbefdce6a7d4a94d17be973e6b5574fbe454ad81619"
    private const val MANIFEST_SIZE = 825L
    private const val INSTALL_SAFETY_MARGIN = 128L * 1024 * 1024
    private const val BUFFER_SIZE = 1024 * 1024

    private data class ModelFile(val size: Long, val sha256: String)

    private val requiredFiles = linkedMapOf(
        "encoder_adaptor.int8.onnx" to ModelFile(
            4_529_128L,
            "fe1100651be41efb3cc26472abef6ebfaad22bcd4f4c2ace72730a82d50bbbb3",
        ),
        "encoder_adaptor.int8.onnx.data" to ModelFile(
            273_606_924L,
            "95d4ef14a464a3204b1811643ecfea7896ddb041ec7c58207b9bc736bcb0f9bd",
        ),
        "llm.int8.onnx" to ModelFile(
            600_339_316L,
            "7f0c5a508b41474b1b1ec1cdbdefafd2cf8b3642c6915a0a425265b7b7d2c960",
        ),
        "embedding.int8.onnx" to ModelFile(
            155_583_106L,
            "a05d2816e284fcca29a5dccb2c14b9edeb638fd983a84cd4a447248889b6a408",
        ),
        "Qwen3-0.6B/merges.txt" to ModelFile(
            1_671_853L,
            "8831e4f1a044471340f7c0a83d7bd71306a5b867e95fd870f74d0c5308a904d5",
        ),
        "Qwen3-0.6B/tokenizer.json" to ModelFile(
            11_422_654L,
            "aeb13307a71acd8fe81861d94ad54ab689df773318809eed3cbe794b4492dae4",
        ),
        "Qwen3-0.6B/vocab.json" to ModelFile(
            2_776_833L,
            "ca10d7e9fb3ed18575dd1e277a2579c16d108e32f27439684afa0e10b1440910",
        ),
        "ctc_alignment/tokens.txt" to ModelFile(
            939_815L,
            "2db4bb25d046e8849e336c9465e248e1694914d996c58c71bdeca18cfb722992",
        ),
        "ctc_alignment/multilingual.tiktoken" to ModelFile(
            907_395L,
            "747979631e813193436aabcff7c1c235d37de8097b71c563ec8b63b7a515c718",
        ),
    )
    private const val MANIFEST_NAME = "SHA256SUMS.txt"
    private val downloader = ResumableModelDownload(
        OkHttpClient.Builder()
            .connectTimeout(30, TimeUnit.SECONDS)
            .readTimeout(5, TimeUnit.MINUTES)
            .followRedirects(true)
            .followSslRedirects(true)
            .build()
    )
    private val mutex = Mutex()

    // The bundled Sherpa decoder shares 512 KV slots between the prompt, audio and output.
    // Its encoder produces one frame every 60 ms (499 frames for a 30-second input).
    private const val CONTEXT_TOKENS = 512
    private const val PROMPT_TOKENS = 32 // Includes language and chat markers (26 for Japanese).
    private const val HOTWORD_PROMPT_TOKENS = 48
    private const val OUTPUT_TOKENS = 128
    private const val AUDIO_TOKENS_PER_SECOND = 17

    fun maxSegmentSeconds(hotwords: String, countTokens: (String) -> Int): Int {
        // Match Sherpa's ParseHotwordsCsv and JoinWithComma before counting the list.
        val words = hotwords.splitToSequence(',', ';', '，', '；', '\n', '\r', '\t')
            .map(String::trim).filter(String::isNotEmpty).joinToString(", ")
        val extra = if (words.isEmpty()) 0 else HOTWORD_PROMPT_TOKENS + countTokens(words)
        val seconds = (CONTEXT_TOKENS - PROMPT_TOKENS - OUTPUT_TOKENS - extra) / AUDIO_TOKENS_PER_SECOND
        require(seconds > 0) { "Fun-ASR-Nano 热词过长，请减少热词后重试" }
        return seconds
    }

    fun isComplete(directory: File): Boolean =
        File(directory, MANIFEST_NAME).let { it.isFile && it.canRead() } &&
            requiredFiles.all { (relativePath, expected) ->
                File(directory, relativePath).let {
                    it.isFile && it.canRead() && it.length() == expected.size
                }
            }

    fun canImportLocally(root: File): Boolean =
        isComplete(File(root, DIRECTORY_NAME)) ||
            isComplete(File(root, ".$DIRECTORY_NAME-backup")) ||
            File(root, ".$DIRECTORY_NAME-download/$ARCHIVE")
                .let { it.isFile && it.length() == ARCHIVE_SIZE }

    suspend fun validateDirectory(directory: File): Boolean = withContext(Dispatchers.IO) {
        isComplete(directory) && verifyContents(directory)
    }

    suspend fun importDocumentTree(
        context: Context,
        uri: Uri,
        root: File,
        publish: (File) -> Unit,
        onProgress: (ModelDownloader.Progress) -> Unit,
    ): File = withContext(Dispatchers.IO) {
        mutex.withLock {
            val source = DocumentFile.fromTreeUri(context, uri)
                ?: throw IOException("无法读取 Sherpa Fun-ASR-Nano 模型目录")
            val sourceManifest = findDocument(source, MANIFEST_NAME)
                ?: throw IOException("模型目录缺少 $MANIFEST_NAME")
            val manifest = sourceManifest.uri.let { manifestUri ->
                context.contentResolver.openInputStream(manifestUri)?.bufferedReader()?.use { it.readText() }
            } ?: throw IOException("无法读取模型校验清单")
            validateManifestEntries(manifest)

            val documents = requiredFiles.map { (relativePath, expected) ->
                val document = findDocument(source, relativePath)
                    ?: throw IOException("模型文件缺失：$relativePath")
                check(document.isFile && document.canRead()) { "模型文件不可读：$relativePath" }
                Triple(relativePath, expected, document)
            }

            check(root.isDirectory || root.mkdirs()) { "无法创建模型目录" }
            val target = File(root, DIRECTORY_NAME)
            val backup = File(root, ".$DIRECTORY_NAME-backup")
            recoverBackup(target, backup)
            val staging = File(root, ".$DIRECTORY_NAME-import")
            if (staging.exists() && !staging.deleteRecursively()) throw IOException("无法清理导入临时目录")
            check(staging.mkdir()) { "无法创建导入临时目录" }
            try {
                val total = requiredFiles.values.sumOf(ModelFile::size)
                check(root.usableSpace >= total + 128L * 1024 * 1024) {
                    "空间不足，导入 Sherpa Fun-ASR-Nano CTC 模型需要约 1.2 GB 可用空间"
                }
                var copied = 0L
                for ((relativePath, expected, document) in documents) {
                    currentCoroutineContext().ensureActive()
                    val output = File(staging, relativePath)
                    check(output.canonicalPath.startsWith(staging.canonicalPath + File.separator)) {
                        "模型路径无效：$relativePath"
                    }
                    check(output.parentFile?.let { it.isDirectory || it.mkdirs() } == true) {
                        "无法创建模型子目录"
                    }
                    val input = context.contentResolver.openInputStream(document.uri)
                        ?: throw IOException("无法读取模型文件：$relativePath")
                    input.use { sourceStream ->
                        output.outputStream().use { destination ->
                            val buffer = ByteArray(64 * 1024)
                            var fileBytes = 0L
                            while (true) {
                                currentCoroutineContext().ensureActive()
                                val count = sourceStream.read(buffer)
                                if (count < 0) break
                                if (count == 0) continue
                                fileBytes += count
                                check(fileBytes <= expected.size) { "模型文件大小不符：$relativePath" }
                                destination.write(buffer, 0, count)
                                copied += count
                                onProgress(ModelDownloader.Progress("正在导入 $relativePath", copied, total))
                            }
                            destination.fd.sync()
                        }
                    }
                    check(output.length() == expected.size) { "模型文件大小不符：$relativePath" }
                }
                val stagedManifest = File(staging, MANIFEST_NAME)
                stagedManifest.writeText(
                    requiredFiles.entries.joinToString(separator = "\n", postfix = "\n") { (path, file) ->
                        "${file.sha256}  $path"
                    },
                    Charsets.US_ASCII,
                )
                onProgress(ModelDownloader.Progress("正在校验 Sherpa Fun-ASR-Nano CTC 模型"))
                check(isComplete(staging) && verifyContents(staging)) { "Sherpa Fun-ASR-Nano CTC 模型校验失败" }
                currentCoroutineContext().ensureActive()
                withContext(NonCancellable) {
                    installStaging(staging, target, backup, publish)
                }
                target
            } finally {
                withContext(NonCancellable) { staging.deleteRecursively() }
            }
        }
    }

    suspend fun downloadAndInstall(
        root: File,
        onProgress: (ModelDownloader.Progress) -> Unit,
    ): File = withContext(Dispatchers.IO) {
        mutex.withLock {
            check(root.isDirectory || root.mkdirs()) { "无法创建模型目录" }
            val target = File(root, DIRECTORY_NAME)
            val backup = File(root, ".$DIRECTORY_NAME-backup")
            recoverBackup(target, backup)
            if (isComplete(target) && verifyContents(target)) {
                onProgress(ModelDownloader.Progress("检测到本地 Sherpa Fun-ASR-Nano CTC 模型，直接导入"))
                return@withLock target
            }

            val cache = File(root, ".$DIRECTORY_NAME-download")
            check(cache.isDirectory || cache.mkdirs()) { "无法创建下载目录" }
            val archive = File(cache, ARCHIVE)
            val archiveReady = archive.length() == ARCHIVE_SIZE && sha256(archive) == ARCHIVE_SHA256
            if (!archiveReady) {
                if (archive.exists() && !archive.delete()) throw IOException("无法替换损坏的 Sherpa 模型归档")
            }

            val modelBytes = requiredFiles.values.sumOf(ModelFile::size) + MANIFEST_SIZE
            val downloadBytes = if (archiveReady) 0L else ARCHIVE_SIZE
            check(root.usableSpace >= downloadBytes + modelBytes + INSTALL_SAFETY_MARGIN) {
                "空间不足，下载并解压 Sherpa Fun-ASR-Nano CTC 模型需要约 2.0 GB 可用空间"
            }
            if (!archiveReady) {
                downloader.download(
                    url = ARCHIVE_URL,
                    destination = archive,
                    message = "正在下载 Sherpa Fun-ASR-Nano INT8 + CTC 模型",
                    onProgress = onProgress,
                    minimumSize = ARCHIVE_SIZE,
                ) { part ->
                    part.length() == ARCHIVE_SIZE && sha256(part) == ARCHIVE_SHA256
                }
            }

            currentCoroutineContext().ensureActive()
            val staging = File(root, ".$DIRECTORY_NAME-extract")
            if (staging.exists() && !staging.deleteRecursively()) {
                throw IOException("无法清理解压临时目录")
            }
            check(root.usableSpace >= modelBytes + INSTALL_SAFETY_MARGIN) {
                "空间不足，下载并解压 Sherpa Fun-ASR-Nano CTC 模型需要约 2.0 GB 可用空间"
            }
            check(staging.mkdir()) { "无法创建解压临时目录" }
            try {
                onProgress(ModelDownloader.Progress("正在解压 Sherpa Fun-ASR-Nano CTC 模型"))
                OfficialSevenZipArchive.extractTo(archive, staging, null)
                currentCoroutineContext().ensureActive()
                normalizeExtractedBundleRoot(staging)
                check(isComplete(staging)) { "Sherpa Fun-ASR-Nano 模型文件不完整" }
                onProgress(ModelDownloader.Progress("正在校验 Sherpa Fun-ASR-Nano CTC 模型"))
                check(verifyContents(staging)) { "Sherpa Fun-ASR-Nano 模型校验失败" }
                currentCoroutineContext().ensureActive()
                withContext(NonCancellable) {
                    installStaging(staging, target, backup) {}
                }
                cache.deleteRecursively()
                onProgress(ModelDownloader.Progress("Sherpa Fun-ASR-Nano CTC 模型已准备好"))
                target
            } finally {
                withContext(NonCancellable) { staging.deleteRecursively() }
            }
        }
    }

    private fun normalizeExtractedBundleRoot(staging: File) {
        if (isComplete(staging)) return
        val manifest = staging.walkTopDown().maxDepth(8)
            .firstOrNull { it.isFile && it.name == MANIFEST_NAME }
            ?: throw IOException("Sherpa Fun-ASR-Nano 压缩包中未找到模型清单")
        val bundleRoot = manifest.parentFile
            ?: throw IOException("Sherpa Fun-ASR-Nano 压缩包目录无效")
        check(bundleRoot.canonicalPath.startsWith(staging.canonicalPath + File.separator)) {
            "Sherpa Fun-ASR-Nano 压缩包目录无效"
        }
        check(isComplete(bundleRoot)) { "Sherpa Fun-ASR-Nano 模型文件不完整" }

        for (file in bundleRoot.listFiles().orEmpty()) {
            val destination = File(staging, file.name)
            check(!destination.exists()) { "Sherpa Fun-ASR-Nano 解压目录包含重复文件：${file.name}" }
            if (!file.renameTo(destination)) {
                throw IOException("无法整理 Sherpa Fun-ASR-Nano 模型文件：${file.name}")
            }
        }
        staging.walkBottomUp()
            .filter { it != staging && it.isDirectory && it.list().isNullOrEmpty() }
            .forEach { it.delete() }
    }

    private fun findDocument(root: DocumentFile, relativePath: String): DocumentFile? =
        relativePath.split('/').fold(root as DocumentFile?) { parent, segment ->
            parent?.findFile(segment)
        }

    private fun validateManifestEntries(manifest: String) {
        val entries = manifest.lineSequence().mapNotNull { line ->
            val parts = line.split("  ", limit = 2)
            if (parts.size == 2) parts[1] to parts[0] else null
        }.toMap()
        requiredFiles.forEach { (path, file) ->
            check(entries[path] == file.sha256) { "模型清单校验失败：$path" }
        }
    }

    private fun recoverBackup(target: File, backup: File) {
        if (!backup.exists()) return
        if (isComplete(target)) {
            if (!backup.deleteRecursively()) throw IOException("无法清理模型备份")
        } else if (isComplete(backup)) {
            if (target.exists() && !target.deleteRecursively()) throw IOException("无法恢复旧模型")
            if (!backup.renameTo(target)) throw IOException("无法恢复旧模型")
        }
    }

    private suspend fun installStaging(
        staging: File,
        target: File,
        backup: File,
        publish: (File) -> Unit,
    ) {
        if (backup.exists() && !backup.deleteRecursively()) throw IOException("无法清理模型备份")
        if (target.exists() && !target.renameTo(backup)) throw IOException("无法备份旧模型")
        try {
            if (!staging.renameTo(target)) throw IOException("无法安装 Sherpa Fun-ASR-Nano CTC 模型")
            check(isComplete(target) && verifyContents(target)) { "安装后的模型校验失败" }
            publish(target)
        } catch (error: Exception) {
            target.deleteRecursively()
            if (backup.exists() && !backup.renameTo(target)) error.addSuppressed(IOException("无法恢复旧模型"))
            throw error
        }
        backup.deleteRecursively()
    }

    private suspend fun verifyContents(directory: File): Boolean {
        val manifest = File(directory, MANIFEST_NAME)
        val entries = runCatching {
            manifest.readLines().mapNotNull { line ->
                val parts = line.split("  ", limit = 2)
                if (parts.size == 2) parts[1] to parts[0] else null
            }.toMap()
        }.getOrNull() ?: return false
        for ((relativePath, expected) in requiredFiles) {
            currentCoroutineContext().ensureActive()
            if (entries[relativePath] != expected.sha256) return false
            if (sha256(File(directory, relativePath)) != expected.sha256) return false
        }
        return true
    }

    private suspend fun sha256(file: File): String {
        if (!file.isFile) return ""
        val digest = MessageDigest.getInstance("SHA-256")
        file.inputStream().buffered().use { input ->
            val buffer = ByteArray(BUFFER_SIZE)
            while (true) {
                currentCoroutineContext().ensureActive()
                val count = input.read(buffer)
                if (count < 0) break
                digest.update(buffer, 0, count)
            }
        }
        return digest.digest().joinToString("") { "%02x".format(it.toInt() and 0xff) }
    }
}
