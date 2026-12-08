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
    private const val RELEASE_TAG = "v1.1.0"
    private const val RELEASE_URL = "$PROJECT_URL/releases/download/$RELEASE_TAG"
    private const val ARCHIVE = "forced_aligner-onnx-fp32.7z"
    private const val GRAPH_NAME = "forced_aligner.onnx"
    private const val DATA_NAME = "$GRAPH_NAME.data"
    private const val GRAPH_SIZE = 7_725_577L
    private const val DATA_SIZE = 3_670_915_584L
    private const val GRAPH_SHA256 = "414d5221807ba2ebedac0553a3d486d4b19bc9e806328975d1e2ecb58f13f80d"
    private const val DATA_SHA256 = "b3ff3947b0a61189772509bdb088f5007a112c34540be944c4d74503486e7471"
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
        ReleaseAsset("$ARCHIVE.001", 1_048_576_000L, "97e1a6050d5e2f865316997b2326f25c2f4a5785d9e5751c9b6b513c16e568e1"),
        ReleaseAsset("$ARCHIVE.002", 334_569_827L, "596c79fe224e4f2d0a27dbdfbadf2640bcf387598a4bbd01524c1da48d61a34a"),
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
            val localGraph = selectedGraph?.takeIf(Qwen3ForcedAlignerModelFiles::isComplete)
                ?: Qwen3ForcedAlignerModelFiles.findCompleteGraph(modelDirectory)
            val tokenizerDirectory = Qwen3ForcedAlignerModelFiles.sharedTokenizerDirectory(parent)
            val needsTokenizer = !QwenHuggingFaceTokenizer.hasRequiredFiles(tokenizerDirectory)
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
                "空间不足，解压还需约 5.2 GB 可用空间（旧模型在成功安装前会保留）"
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
