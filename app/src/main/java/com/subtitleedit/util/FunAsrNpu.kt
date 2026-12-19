package com.subtitleedit.util

import android.content.Context
import android.net.Uri
import android.os.Build
import com.k2fsa.sherpa.onnx.OfflineRecognizer
import java.io.File
import java.io.FileInputStream
import java.nio.ByteBuffer
import java.nio.channels.FileChannel
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.security.MessageDigest
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

internal class FunAsrNpuContext(val option: FunAsrNpu, val bytes: ByteBuffer)

internal enum class FunAsrNpu(
    val id: String,
    val label: String,
    val filename: String,
    val size: Long,
    val sha256: String,
    val paddingBias: Float,
) {
    FP16("npu-8s-fp16", "FP16", "encoder8_mask.bin", 469831680L,
        "9dab5876f93d15f5036f8eb6b08a36fa935a396923b6f86a8e3d48316fb6ea23", -10000f),
    W8A16("npu-8s-w8a16", "W8A16", "encoder8_wmask.bin", 242049024L,
        "546f605e8a76e8319e46d4bb276ad70bd44a4cbf0c315715c628665cd8e0147a", -120f);

    val url get() = "$RELEASES/download/$TAG/$filename"
    val directoryName get() = "funasr-nano-$TAG-$id"
    val displayName get() = "$label 8 秒" + if (this == FP16) "（推荐）" else ""
    val sizeLabel get() = "约 ${(size + 524288L) / 1048576L} MiB"

    fun file(root: File) = File(File(root, directoryName), filename)
    fun present(file: File) = file.isFile && file.canRead() && file.length() == size
    private suspend fun verified(file: File) = present(file) && FunAsrNanoModel.sha256(file) == sha256

    suspend fun install(root: File, progress: (ModelDownloader.Progress) -> Unit): File =
        withContext(Dispatchers.IO) {
            mutex.withLock {
                val target = file(root)
                val dir = requireNotNull(target.parentFile)
                check(dir.isDirectory || dir.mkdirs()) { "无法创建 NPU 模型目录" }
                progress(ModelDownloader.Progress("正在校验 Fun-ASR-Nano NPU $label"))
                if (!verified(target)) {
                    FunAsrNanoModel.downloader.download(
                        url, target, "正在下载 Fun-ASR-Nano NPU $label", progress, size, ::verified
                    )
                }
                target
            }
        }

    // Check the mapping consumed by QNN, including after a backup restore or external file change.
    fun map(context: Context, file: File): ByteBuffer {
        check(supportedDevice() && QnnRuntimeAvailability.isAvailable(context)) { "需要 SM8650 和 QNN 版" }
        check(present(file)) { "Fun-ASR-Nano NPU 编码器文件不完整" }
        val bytes = FileInputStream(file).channel.use { it.map(FileChannel.MapMode.READ_ONLY, 0L, size) }
        val digest = MessageDigest.getInstance("SHA-256")
        digest.update(bytes.duplicate())
        check(digest.digest().joinToString("") { "%02x".format(it.toInt() and 255) } == sha256) {
            "Fun-ASR-Nano NPU 编码器校验失败"
        }
        val dir = QnnRuntimeAvailability.prepareAdspLibraryDir(context)
        OfflineRecognizer.prependAdspLibraryPath(dir.absolutePath)
        QnnRuntimeAvailability.keepHtpRuntimeLoaded()
        return bytes
    }

    companion object {
        const val SECONDS = 8
        private const val TAG = "qnn-sm8650-v1.0.0"
        private const val RELEASES = "https://github.com/nihaina/funasr-nano-with-ctc/releases"
        const val RELEASE_URL = "$RELEASES/tag/$TAG"
        private val mutex = Mutex()

        fun fromId(id: String?) = entries.firstOrNull { it.id == id }
        fun fromFile(file: File) = entries.firstOrNull { it.filename == file.name && it.present(file) }
        fun supportedDevice() = Build.VERSION.SDK_INT >= 31 && "arm64-v8a" in Build.SUPPORTED_ABIS &&
            Build.SOC_MODEL.substringBefore('-').equals("SM8650", ignoreCase = true)

        suspend fun importFile(context: Context, uri: Uri, root: File): File = withContext(Dispatchers.IO) {
            mutex.withLock {
                check(root.isDirectory || root.mkdirs()) { "无法创建模型目录" }
                val staging = File.createTempFile(".funasr-npu-", ".part", root)
                try {
                    val stream = PickedUriAccess.file(uri)?.inputStream() ?: context.contentResolver.openInputStream(uri)
                    checkNotNull(stream) { "无法读取 NPU 编码器" }.use { input ->
                        staging.outputStream().use { out ->
                            val buf = ByteArray(1024 * 1024)
                            var total = 0L
                            val limit = entries.maxOf { it.size }
                            while (true) {
                                currentCoroutineContext().ensureActive()
                                val count = input.read(buf)
                                if (count < 0) break
                                total += count
                                check(total <= limit) { "NPU 编码器文件过大" }
                                out.write(buf, 0, count)
                            }
                            out.fd.sync()
                        }
                    }
                    val option = entries.firstOrNull { it.verified(staging) }
                        ?: error("请选择已发布的 SM8650 8 秒 FP16 或 W8A16 编码器，文件校验失败")
                    val target = option.file(root)
                    val directory = requireNotNull(target.parentFile)
                    check(directory.isDirectory || directory.mkdirs()) { "无法创建 NPU 模型目录" }
                    currentCoroutineContext().ensureActive()
                    Files.move(staging.toPath(), target.toPath(), StandardCopyOption.REPLACE_EXISTING)
                    target
                } finally {
                    staging.delete()
                }
            }
        }
    }
}
