package com.subtitleedit.util

import android.content.Context
import android.os.Build
import com.k2fsa.sherpa.onnx.OfflineRecognizer
import java.io.File
import java.io.FileInputStream
import java.nio.ByteBuffer
import java.nio.channels.FileChannel
import java.nio.file.Files
import java.security.MessageDigest

internal class FunAsrNpuContext(val option: FunAsrNpu, val bytes: ByteBuffer)

/** The two fixed BIN files are retained only for existing SM8650 selections and manual imports. */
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

    val directoryName get() = "funasr-nano-$TAG-$id"
    val displayName get() = "$label 8 秒" + if (this == FP16) "（推荐）" else ""

    fun file(root: File) = File(File(root, directoryName), filename)
    fun present(file: File) = file.isFile && file.canRead() && file.length() == size

    companion object {
        const val SECONDS = 8
        // Keep the original release URL. Its model library now targets Android arm64.
        private const val TAG = "qnn-sm8650-v1.0.0"
        private const val RELEASES = "https://github.com/nihaina/funasr-nano-with-ctc/releases"
        const val RELEASE_URL = "$RELEASES/tag/$TAG"
        const val MODEL_NAME = "libfunasr_encoder_fp16.so"
        const val MODEL_URL = "$RELEASES/download/$TAG/$MODEL_NAME"
        const val MODEL_SIZE = 881097624L
        const val MODEL_SHA256 = "7b36c7055d9d9fb34d936a48b26542b34a88e5702aa95d03472338b63cf831d1"

        fun supportedDevice() = "arm64-v8a" in Build.SUPPORTED_ABIS
        fun supportsLegacyBin() = Build.VERSION.SDK_INT >= 31 &&
            Build.SOC_MODEL.substringBefore('-').equals("SM8650", ignoreCase = true)

        fun fromFile(context: Context, file: File): FunAsrNpu? {
            if (FunAsrNpuCache.forDevice(context).digest(file) != null) return FP16
            if (!supportsLegacyBin()) return null
            return entries.firstOrNull { it.filename == file.name && it.present(file) }
        }

        fun prepareRuntime(context: Context) {
            check(supportedDevice() && QnnRuntimeAvailability.isAvailable(context)) { "请安装 arm64 QNN 版" }
            val dir = QnnRuntimeAvailability.prepareAdspLibraryDir(context)
            OfflineRecognizer.prependAdspLibraryPath(dir.absolutePath)
            QnnRuntimeAvailability.keepHtpRuntimeLoaded()
        }

        // Validate the exact mapping passed to QNN, even when the path came from a backup.
        fun open(context: Context, file: File): FunAsrNpuContext {
            val option = checkNotNull(fromFile(context, file)) { "请在本机重新导入 NPU 编码器" }
            val expected = FunAsrNpuCache.forDevice(context).digest(file) ?: option.sha256
            val bytes = verifiedMapping(file, expected)
            prepareRuntime(context)
            return FunAsrNpuContext(option, bytes)
        }

        fun verifiedMapping(file: File, expected: String): ByteBuffer {
            val bytes = FileInputStream(file).channel.use {
                it.map(FileChannel.MapMode.READ_ONLY, 0L, it.size())
            }
            val digest = MessageDigest.getInstance("SHA-256")
            digest.update(bytes.duplicate())
            check(digest.digest().joinToString("") { "%02x".format(it.toInt() and 255) } == expected) {
                "Fun-ASR-Nano NPU 编码器校验失败"
            }
            return bytes
        }
    }
}

/** Local compiler output and explicitly restored exports share the same private cache. */
internal class FunAsrNpuCache(filesDir: File, device: String) {
    val root = File(filesDir, "models/funasr-qnn")
    private val key = MessageDigest.getInstance("SHA-256").digest(device.encodeToByteArray())
        .take(12).joinToString("") { "%02x".format(it.toInt() and 255) }
    val directory = File(root, "$version-$key")
    private val exportPrefix = "funasr-${directory.name}-"

    fun target(size: Long, digest: String) = File(directory, "encoder8-$size-$digest.bin")

    fun digest(file: File): String? {
        val match = binaryName.matchEntire(file.name) ?: return null
        if (file.parentFile != directory || !file.isFile || !file.canRead() ||
            Files.isSymbolicLink(file.toPath()) || Files.isSymbolicLink(directory.toPath()) ||
            Files.isSymbolicLink(root.toPath())) return null
        val length = file.length()
        if (length != match.groupValues[1].toLong() || length !in 1..Int.MAX_VALUE.toLong()) return null
        return match.groupValues[2]
    }

    fun installed(): File? = directory.listFiles()?.firstOrNull { digest(it) != null }

    // Keep the raw BIN usable on its own, including through a single-document picker.
    fun exportName(file: File): String {
        requireNotNull(digest(file)) { "本机 NPU 编码器不完整" }
        return exportPrefix + file.name
    }

    fun restoreDigest(name: String, size: Long): String? {
        if (!name.startsWith(exportPrefix) || size !in 1..Int.MAX_VALUE.toLong()) return null
        val match = binaryName.matchEntire(name.removePrefix(exportPrefix)) ?: return null
        return match.groupValues[2].takeIf { match.groupValues[1] == size.toString() }
    }

    fun exportedFile(folder: File): File? = findExport(folder)?.takeIf {
        restoreDigest(it.name, it.length()) != null
    }

    fun managedDirectories(): List<File> = root.listFiles().orEmpty().filter { dir ->
        dir.isDirectory && !Files.isSymbolicLink(dir.toPath()) &&
            dir.listFiles().orEmpty().any { it.isFile && binaryName.matches(it.name) }
    }

    companion object {
        private val version = "${QnnRuntimeAvailability.VERSION}-${FunAsrNpu.MODEL_SHA256.take(16)}"
        private val binaryName = Regex("""encoder8-([0-9]{1,10})-([a-f0-9]{64})\.bin""")
        private val exportName = Regex("""funasr-${Regex.escape(version)}-[a-f0-9]{24}-${binaryName.pattern}""")

        // Directory migration can preserve exports even when this device cannot load them.
        fun findExport(folder: File): File? = folder.listFiles().orEmpty().singleOrNull { file ->
            val match = exportName.matchEntire(file.name) ?: return@singleOrNull false
            file.isFile && !Files.isSymbolicLink(file.toPath()) &&
                file.length() in 1..Int.MAX_VALUE.toLong() && file.length().toString() == match.groupValues[1]
        }

        fun forDevice(context: Context): FunAsrNpuCache {
            val soc = if (Build.VERSION.SDK_INT >= 31) Build.SOC_MODEL else Build.BOARD
            return FunAsrNpuCache(context.filesDir, "$soc/${Build.HARDWARE}/${Build.DEVICE}")
        }
    }
}
