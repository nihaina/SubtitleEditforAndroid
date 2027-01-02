package com.subtitleedit.util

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

/** Installs the pinned ONNX pair and the shared Qwen3 tokenizer from the Release. */
internal object Qwen3ForcedAlignerReleaseDownloader {
    const val PROJECT_URL = "https://github.com/nihaina/Qwen3-ForcedAligner-0.6B-onnx"
    private const val RELEASE_TAG = "v1.2.0"
    private const val RELEASE_URL = "$PROJECT_URL/releases/download/$RELEASE_TAG"
    private const val ARCHIVE = "forced_aligner-onnx-int8.7z"
    const val GRAPH_NAME = "forced_aligner.int8.onnx"
    private const val DATA_NAME = "$GRAPH_NAME.data"
    const val GRAPH_SIZE = 10_857_737L
    const val DATA_SIZE = 931_207_616L
    private const val GRAPH_SHA256 = "663bd52537505a51985782192b0afc4b823ac8f9d6437cf02ba9d8fd48f038bd"
    private const val DATA_SHA256 = "cd841eccaa1dbe184424c54d68d51388fce22b257acf37c4a73a682b0db20ef9"
    private const val BUFFER_SIZE = 1024 * 1024
    private val tokenizerFiles = listOf(
        ReleaseAsset("chat_template.json", 1_161L, "75a8cfca24f00de72d796fbfed6858fc9614ef3dabd8696684cc3bc03a9c58ff"),
        ReleaseAsset("config.json", 5_982L, "d616c65d46c4b90bdc651b0a0963ea932732241140f337f9bb6b0335a9c8ef09"),
        ReleaseAsset("merges.txt", 1_671_853L, "8831e4f1a044471340f7c0a83d7bd71306a5b867e95fd870f74d0c5308a904d5"),
        ReleaseAsset("preprocessor_config.json", 330L, "45e120a4eda2c20c5d7f2ea9354e63536bf35e27aa573fb7cdf78017b378770d"),
        ReleaseAsset("tokenizer_config.json", 12_666L, "3ab80063f8511deb9566e6ad438d17b7a6277fcffd52d92854112f19d36bd81c"),
        ReleaseAsset("vocab.json", 2_776_833L, "ca10d7e9fb3ed18575dd1e277a2579c16d108e32f27439684afa0e10b1440910"),
    )
    private val volumes = listOf(
        ReleaseAsset("$ARCHIVE.001", 536_870_912L, "a360654af189fac68643e4e96a744d0403fddef2c6ab8ca693bc8f688ec10a31"),
        ReleaseAsset("$ARCHIVE.002", 309_001_668L, "cd4a98a476a3231f01940aacde4cf541f6d10216df646bb42b8606a5254decf9"),
    )
    private val mutex = Mutex()
    private val downloader = ResumableModelDownload(
        OkHttpClient.Builder()
            .connectTimeout(30, TimeUnit.SECONDS)
            .readTimeout(5, TimeUnit.MINUTES)
            .followRedirects(true)
            .followSslRedirects(true)
            .build()
    )

    private data class ReleaseAsset(val name: String, val size: Long, val sha256: String)

    suspend fun verified(graph: File): Boolean = Qwen3ForcedAlignerModelFiles.isComplete(graph) &&
        sha256(graph) == GRAPH_SHA256 && sha256(Qwen3ForcedAlignerModelFiles.dataFile(graph)) == DATA_SHA256

    suspend fun downloadAndInstall(
        modelDirectory: File,
        validate: (File) -> Unit,
        publish: (File) -> Unit,
        onProgress: (ModelDownloader.Progress) -> Unit,
        selectedGraph: File? = null,
    ): File = withContext(Dispatchers.IO) {
        mutex.withLock {
            val parent = requireNotNull(modelDirectory.parentFile)
            val cache = File(parent, ".forced-aligner-$RELEASE_TAG-download")
            val localGraph = selectedGraph?.takeIf {
                if (Qwen3ForcedAlignerModelFiles.isComplete(it)) verified(it)
                else Qwen3ForcedAlignerModelFiles.isUsable(it)
            } ?: Qwen3ForcedAlignerModelFiles.findCompleteGraph(modelDirectory)?.takeIf { verified(it) }
            val tokenizerDirectory = Qwen3ForcedAlignerModelFiles.sharedTokenizerDirectory(parent)
            val needsTokenizer = tokenizerFiles.any { asset ->
                val file = File(tokenizerDirectory, asset.name)
                file.length() != asset.size || sha256(file) != asset.sha256
            }
            val volumeBytes = if (localGraph == null) volumes.sumOf { it.size } else 0L
            val tokenizerBytes = if (needsTokenizer) tokenizerFiles.sumOf { it.size } else 0L
            val totalDownload = volumeBytes + tokenizerBytes
            if (needsTokenizer) {
                downloadTokenizer(tokenizerDirectory, totalDownload, onProgress)
            }
            localGraph?.let { graph ->
                onProgress(ModelDownloader.Progress("检测到本地 ForcedAligner 模型，跳过下载并直接导入"))
                validate(graph)
                currentCoroutineContext().ensureActive()
                publish(graph)
                return@withLock graph
            }
            check(cache.isDirectory || cache.mkdirs()) { "无法创建 ForcedAligner 下载目录" }
            var completed = tokenizerBytes
            for ((index, volume) in volumes.withIndex()) {
                currentCoroutineContext().ensureActive()
                val message = "正在下载 ForcedAligner 分卷 ${index + 1}/${volumes.size}"
                downloadVerifiedAsset(volume, cache, message) { progress ->
                    onProgress(ModelDownloader.Progress(message, completed + progress.downloadedBytes, totalDownload))
                }
                completed += volume.size
                onProgress(ModelDownloader.Progress("ForcedAligner 分卷校验完成", completed, totalDownload))
            }

            val staging = File(parent, ".forced-aligner-release-extract")
            if (staging.exists() && !staging.deleteRecursively()) throw IOException("无法清理上次解压的临时文件")
            // OfficialSevenZipArchive expands the split archive before unpacking the two model files.
            // Account for both the temporary archive and the extracted payload.
            val requiredSpace = volumeBytes + GRAPH_SIZE + DATA_SIZE + 128L * 1024 * 1024
            check(parent.usableSpace >= requiredSpace) {
                "空间不足，解压还需约 2 GB 可用空间（旧模型在成功安装前会保留）"
            }
            check(staging.mkdir()) { "无法创建 ForcedAligner 解压目录" }
            try {
                onProgress(ModelDownloader.Progress("正在解压 ForcedAligner 分卷"))
                OfficialSevenZipArchive.extractTo(File(cache, volumes.first().name), staging, null)
                currentCoroutineContext().ensureActive()
                val graph = File(staging, GRAPH_NAME)
                val data = File(staging, DATA_NAME)
                check(staging.listFiles()?.map { it.name }?.toSet() == setOf(GRAPH_NAME, DATA_NAME) &&
                    graph.length() == GRAPH_SIZE && data.length() == DATA_SIZE
                ) { "分卷中的 ForcedAligner 模型文件不完整" }
                onProgress(ModelDownloader.Progress("正在校验 ForcedAligner 模型"))
                check(sha256(graph) == GRAPH_SHA256 && sha256(data) == DATA_SHA256) {
                    "ForcedAligner 模型校验失败，请重试下载"
                }
                currentCoroutineContext().ensureActive()
                val installed = Qwen3ForcedAlignerImporter(modelDirectory).installPrepared(
                    staging = staging,
                    validate = validate,
                    publish = publish,
                    onProgress = { onProgress(ModelDownloader.Progress(it.message)) },
                )
                withContext(NonCancellable) { cache.deleteRecursively() }
                installed
            } finally {
                withContext(NonCancellable) { staging.deleteRecursively() }
            }
        }
    }

    private suspend fun downloadTokenizer(
        directory: File,
        totalDownload: Long,
        onProgress: (ModelDownloader.Progress) -> Unit,
    ) {
        check(directory.isDirectory || directory.mkdirs()) { "无法创建 Qwen3 tokenizer 目录" }
        var completed = 0L
        for ((index, asset) in tokenizerFiles.withIndex()) {
            currentCoroutineContext().ensureActive()
            val message = "正在下载 Qwen3 tokenizer ${index + 1}/${tokenizerFiles.size}"
            downloadVerifiedAsset(asset, directory, message) { progress ->
                onProgress(ModelDownloader.Progress(message, completed + progress.downloadedBytes, totalDownload))
            }
            completed += asset.size
        }
        QwenHuggingFaceTokenizer.open(directory).use { }
        onProgress(ModelDownloader.Progress("Qwen3 tokenizer 校验完成", completed, totalDownload))
    }

    private suspend fun downloadVerifiedAsset(
        asset: ReleaseAsset,
        directory: File,
        message: String,
        onProgress: (ModelDownloader.Progress) -> Unit,
    ) {
        val file = File(directory, asset.name)
        if (file.length() == asset.size && sha256(file) == asset.sha256) return
        if (file.exists() && !file.delete()) throw IOException("无法替换损坏的资源：${asset.name}")
        downloader.download("$RELEASE_URL/${asset.name}", file, message, onProgress, asset.size) { part ->
            part.length() == asset.size && sha256(part) == asset.sha256
        }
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
