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

/** The pinned complete INT8 Fun-ASR-Nano release, including its CTC branch. */
internal object FunAsrNanoModel {
    const val DIRECTORY_NAME = "funasr-nano-full-onnx-int8-v1.1.0"
    const val OPTION_ID = "int8"
    private const val ARCHIVE = "funasr-nano-full-onnx-int8.7z"
    private const val URL = "https://github.com/nihaina/funasr-nano-with-ctc/releases/download/v1.1.0/$ARCHIVE.001"
    private const val ARCHIVE_SIZE = 840_913_273L
    private const val ARCHIVE_HASH = "39ff883b08cb194b03b418c27c941e2315e4bfe3fc9de321bf02f6f540416a91"
    private const val MANIFEST_HASH = "bda5a4d695e429ecbdbd5d87ea002592a77819db183304f6f3f38a1ab011b070"
    private val mutex = Mutex()
    private val downloader = ResumableModelDownload(
        OkHttpClient.Builder().connectTimeout(30, TimeUnit.SECONDS)
            .readTimeout(5, TimeUnit.MINUTES).followRedirects(true).followSslRedirects(true).build()
    )

    private val requiredFiles = mapOf(
        "assets/multilingual.tiktoken" to 907_395L,
        "assets/qwen3-tokenizer/config.json" to 726L,
        "assets/qwen3-tokenizer/generation_config.json" to 239L,
        "assets/qwen3-tokenizer/merges.txt" to 1_671_853L,
        "assets/qwen3-tokenizer/tokenizer.json" to 11_422_654L,
        "assets/qwen3-tokenizer/tokenizer_config.json" to 9_732L,
        "assets/qwen3-tokenizer/vocab.json" to 2_776_833L,
        "models/audio_adaptor.int8.onnx" to 12_786_422L,
        "models/audio_encoder.int8.onnx" to 225_161_765L,
        "models/ctc_decoder.int8.onnx" to 39_848_275L,
        "models/qwen3_decode.int8.onnx" to 4_997_628L,
        "models/qwen3_embed_tokens.int8.onnx" to 156_190_673L,
        "models/qwen3_prefill.int8.onnx" to 4_991_517L,
        "models/qwen3_prefill.int8.onnx.data" to 596_217_856L,
    )

    fun isComplete(directory: File): Boolean =
        File(directory, "SHA256SUMS.txt").let { it.isFile && it.canRead() && it.length() == 1_608L } &&
            requiredFiles.all { (name, size) ->
                File(directory, name).let { it.isFile && it.canRead() && it.length() == size }
            }

    fun isSupportedBundle(directory: File): Boolean =
        isComplete(directory) || FunAsrNanoSherpaModel.isComplete(directory)

    fun canImportLocally(root: File): Boolean =
        isComplete(File(root, DIRECTORY_NAME)) || isComplete(File(root, ".$DIRECTORY_NAME-backup")) ||
            FunAsrNanoSherpaModel.isComplete(File(root, FunAsrNanoSherpaModel.DIRECTORY_NAME)) ||
            FunAsrNanoSherpaModel.isComplete(File(root, ".${FunAsrNanoSherpaModel.DIRECTORY_NAME}-backup")) ||
            File(root, ".$DIRECTORY_NAME-download/$ARCHIVE").let { it.isFile && it.length() == ARCHIVE_SIZE }

    suspend fun validateDirectory(directory: File): Boolean = withContext(Dispatchers.IO) {
        isComplete(directory) && verifyContents(directory)
    }

    suspend fun validateSupportedBundle(directory: File): Boolean = when {
        isComplete(directory) -> validateDirectory(directory)
        FunAsrNanoSherpaModel.isComplete(directory) -> FunAsrNanoSherpaModel.validateDirectory(directory)
        else -> false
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
                ?: throw IOException("无法读取模型目录")
            val expected = requiredFiles + ("SHA256SUMS.txt" to 1_608L)
            val documents = expected.map { (name, size) ->
                val document = name.split('/').fold(source as DocumentFile?) { parent, part ->
                    parent?.findFile(part)
                } ?: throw IOException("模型文件缺失：$name")
                check(document.isFile && document.canRead()) { "模型文件缺失：$name" }
                Triple(name, size, document)
            }
            check(root.isDirectory || root.mkdirs()) { "无法创建模型目录" }
            val target = File(root, DIRECTORY_NAME)
            val backup = File(root, ".$DIRECTORY_NAME-backup")
            recoverBackup(target, backup)
            val staging = File(root, ".$DIRECTORY_NAME-import")
            if (staging.exists() && !staging.deleteRecursively()) throw IOException("无法清理导入临时目录")
            check(staging.mkdir()) { "无法创建导入临时目录" }
            try {
                val total = expected.values.sum()
                check(root.usableSpace >= total) { "空间不足，导入模型需要约 1 GB 可用空间" }
                var copied = 0L
                var lastUpdate = 0L
                for ((name, size, document) in documents) {
                    currentCoroutineContext().ensureActive()
                    val output = File(staging, name)
                    check(output.parentFile?.let { it.isDirectory || it.mkdirs() } == true) { "无法创建模型子目录" }
                    val input = context.contentResolver.openInputStream(document.uri)
                        ?: throw IOException("无法读取模型文件：$name")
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
                                check(fileBytes <= size) { "模型文件大小不符：$name" }
                                destination.write(buffer, 0, count)
                                copied += count
                                val now = System.nanoTime()
                                if (now - lastUpdate >= 200_000_000L) {
                                    onProgress(ModelDownloader.Progress("正在导入 $name", copied, total))
                                    lastUpdate = now
                                }
                            }
                            destination.fd.sync()
                        }
                    }
                    check(output.length() == size) { "模型文件大小不符：$name" }
                }
                onProgress(ModelDownloader.Progress("正在校验 Fun-ASR-Nano 模型"))
                check(isComplete(staging) && verifyContents(staging)) { "Fun-ASR-Nano 模型校验失败" }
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

    private fun recoverBackup(target: File, backup: File) {
        if (!backup.exists()) return
        if (isComplete(target)) {
            if (!backup.deleteRecursively()) throw IOException("无法清理模型备份")
        } else if (isComplete(backup)) {
            if (target.exists() && !target.deleteRecursively()) throw IOException("无法恢复旧模型")
            if (!backup.renameTo(target)) throw IOException("无法恢复旧模型")
        }
    }

    private fun installStaging(staging: File, target: File, backup: File, publish: (File) -> Unit = {}) {
        if (backup.exists() && !backup.deleteRecursively()) throw IOException("无法清理模型备份")
        if (target.exists() && !target.renameTo(backup)) throw IOException("无法备份旧模型")
        try {
            if (!staging.renameTo(target)) throw IOException("无法安装 Fun-ASR-Nano 模型")
            check(isComplete(target)) { "安装后的模型不完整" }
            publish(target)
        } catch (error: Exception) {
            target.deleteRecursively()
            if (backup.exists() && !backup.renameTo(target)) error.addSuppressed(IOException("无法恢复旧模型"))
            throw error
        }
        backup.deleteRecursively()
    }

    suspend fun downloadAndInstall(root: File, onProgress: (ModelDownloader.Progress) -> Unit): File =
        withContext(Dispatchers.IO) {
            mutex.withLock {
                check(root.isDirectory || root.mkdirs()) { "无法创建模型目录" }
                val target = File(root, DIRECTORY_NAME)
                val backup = File(root, ".$DIRECTORY_NAME-backup")
                recoverBackup(target, backup)
                if (isComplete(target) && verifyContents(target)) {
                    onProgress(ModelDownloader.Progress("检测到本地 Fun-ASR-Nano 模型，直接导入"))
                    return@withLock target
                }
                val cache = File(root, ".$DIRECTORY_NAME-download")
                check(cache.isDirectory || cache.mkdirs()) { "无法创建下载目录" }
                val archive = File(cache, ARCHIVE)
                if (archive.length() != ARCHIVE_SIZE || sha256(archive) != ARCHIVE_HASH) {
                    if (archive.exists() && !archive.delete()) throw IOException("无法替换损坏的模型归档")
                    downloader.download(URL, archive, "正在下载 Fun-ASR-Nano INT8 模型", onProgress, ARCHIVE_SIZE) {
                        it.length() == ARCHIVE_SIZE && sha256(it) == ARCHIVE_HASH
                    }
                }
                currentCoroutineContext().ensureActive()
                val staging = File(root, ".$DIRECTORY_NAME-extract")
                if (staging.exists() && !staging.deleteRecursively()) throw IOException("无法清理解压临时目录")
                check(root.usableSpace >= 1_057_026_658L + 128L * 1024 * 1024) {
                    "空间不足，解压 Fun-ASR-Nano 需要约 1.2 GB 可用空间"
                }
                check(staging.mkdir()) { "无法创建解压目录" }
                try {
                    onProgress(ModelDownloader.Progress("正在解压 Fun-ASR-Nano 模型"))
                    OfficialSevenZipArchive.extractTo(archive, staging, null)
                    currentCoroutineContext().ensureActive()
                    check(isComplete(staging)) { "Fun-ASR-Nano 模型文件不完整" }
                    onProgress(ModelDownloader.Progress("正在校验 Fun-ASR-Nano 模型"))
                    check(verifyContents(staging)) { "Fun-ASR-Nano 模型校验失败" }
                    currentCoroutineContext().ensureActive()
                    withContext(NonCancellable) { installStaging(staging, target, backup) }
                    cache.deleteRecursively()
                    onProgress(ModelDownloader.Progress("Fun-ASR-Nano 模型已准备好"))
                    target
                } finally {
                    withContext(NonCancellable) { staging.deleteRecursively() }
                }
            }
        }

    private suspend fun sha256(file: File): String {
        if (!file.isFile) return ""
        val digest = MessageDigest.getInstance("SHA-256")
        file.inputStream().buffered().use { input ->
            val buffer = ByteArray(1024 * 1024)
            while (true) {
                currentCoroutineContext().ensureActive()
                val count = input.read(buffer)
                if (count < 0) break
                digest.update(buffer, 0, count)
            }
        }
        return digest.digest().joinToString("") { "%02x".format(it.toInt() and 0xff) }
    }

    private suspend fun verifyContents(directory: File): Boolean {
        val manifest = File(directory, "SHA256SUMS.txt")
        if (sha256(manifest) != MANIFEST_HASH) return false
        val checksums = manifest.readLines().mapNotNull { line ->
            val parts = line.split("  ", limit = 2)
            if (parts.size == 2) parts[1] to parts[0] else null
        }.toMap()
        for (name in requiredFiles.keys) {
            currentCoroutineContext().ensureActive()
            if (sha256(File(directory, name)) != checksums[name]) return false
        }
        return true
    }
}
