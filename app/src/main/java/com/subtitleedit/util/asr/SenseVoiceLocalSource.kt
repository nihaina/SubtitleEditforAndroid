package com.subtitleedit.util.asr

import com.subtitleedit.util.ModelDownloader
import com.subtitleedit.util.SenseVoiceNpuModelImporter
import java.io.File
import java.io.InputStream
import java.util.zip.ZipInputStream

/** The filename is not an identity for an executable. Match the chosen SO against all supported
 * builds and recheck the private copy before loading. Exported contexts must match this device. */
internal object SenseVoiceLocalSource {
    private val durations get() = ModelDownloader.SENSEVOICE_NPU_DURATIONS
    private fun asset(name: String) = AsrReleases.sv8.files.single { it.path == name }

    /** Detect renamed release archives without inflating arbitrary entries before verification. */
    fun archiveDuration(input: InputStream): Int {
        val releases = durations.associateWith(AsrReleases::npu)
        val companions = releases.values.flatMap { it.files }.filterNot { it.path.endsWith(".so") }
            .groupBy { it.path }.mapValues { (_, files) -> files.maxOf { it.bytes } }.toMutableMap()
        ZipInputStream(input.buffered()).use { stream ->
            val buffer = ByteArray(8192)
            while (true) {
                val entry = stream.nextEntry ?: error("模型包缺少 SenseVoice NPU 模型库")
                releases.entries.firstOrNull { it.value.library.path == entry.name }?.let { return it.key }
                var remaining = requireNotNull(companions.remove(entry.name)) { "模型包包含未知或重复文件：${entry.name}" }
                while (true) {
                    val n = stream.read(buffer)
                    if (n < 0) break
                    remaining -= n
                    require(remaining >= 0) { "模型文件大小异常：${entry.name}" }
                }
            }
        }
    }

    fun fromDirectory(folder: File): LocalAsrFiles {
        val entries = requireNotNull(folder.listFiles()) { "无法读取模型目录" }.filter { it.isFile && it.canRead() }
        val exported = File(folder, "context.txt").isFile
        val candidates = entries.filter { file ->
            durations.any { AsrReleases.npu(it).library.bytes == file.length() } ||
                (exported && durations.any { SenseVoiceNpuModelImporter.sourceDigest(file, it) != null })
        }
        require(candidates.size == 1) { "请选择单个 SenseVoice NPU 模型库或本机导出目录" }
        fun companion(name: String): File? {
            val spec = asset(name)
            return entries.singleOrNull { it.name == name } ?: entries.singleOrNull { it.length() == spec.bytes }
        }
        return LocalAsrFiles(encoder = candidates.single(), tokens = companion("tokens.txt"), joiner = companion("frontend.bin"))
    }

    suspend fun withSiblings(files: LocalAsrFiles): LocalAsrFiles {
        val folder = files.encoder?.parentFile ?: return files
        suspend fun sibling(name: String): File? {
            val spec = asset(name)
            return File(folder, name).takeIf {
                it.isFile && it.canRead() && it.length() == spec.bytes && AsrBundle.sha256(it) == spec.sha256
            }
        }
        return files.copy(
            tokens = files.tokens ?: sibling("tokens.txt"),
            joiner = files.joiner ?: sibling("frontend.bin"),
        )
    }

    suspend fun checkAsset(file: File, part: AsrPart) {
        val spec = asset(if (part == AsrPart.TOKENS) "tokens.txt" else "frontend.bin")
        require(file.isFile && file.length() == spec.bytes && AsrBundle.sha256(file) == spec.sha256) {
            "请使用与 SenseVoice NPU 配套的 ${spec.path}"
        }
    }

    suspend fun identify(file: File): Int {
        require(file.isFile && file.canRead()) { "无法读取 NPU 文件" }
        val possible = durations.filter { file.length() == AsrReleases.npu(it).library.bytes }
        if (possible.isNotEmpty()) {
            val digest = AsrBundle.sha256(file)
            return requireNotNull(possible.singleOrNull { digest == AsrReleases.npu(it).library.sha256 }) {
                "无法验证 SenseVoice NPU 模型库，请使用受支持的模型库"
            }
        }
        return requireNotNull(durations.singleOrNull {
            SenseVoiceNpuModelImporter.sourceDigest(file, it) != null
        }) { "请选择受支持的 SenseVoice NPU 模型库或带有本机 context.txt 的 BIN" }
    }
}
