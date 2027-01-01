package com.subtitleedit.util

import com.subtitleedit.util.asr.AsrReleases
import java.nio.file.Files
import java.io.File
import java.io.IOException
import java.util.UUID
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/** Publish a complete NPU export only after validating its staged files. */
internal object InternalModelExport {
    private val exportMutex = Mutex()

    enum class Kind(val durationSeconds: Int, private val prefix: String = "sensevoice-npu-int8") {
        SENSEVOICE_NPU_5(5),
        SENSEVOICE_NPU_8(8),
        SENSEVOICE_NPU_10(10),
        FUNASR_NPU_8(FunAsrNpu.SECONDS, "funasr-nano-npu-int8");

        val directoryName = "$prefix-${durationSeconds}s-bin-${QnnRuntimeAvailability.VERSION}"
    }

    val senseVoiceKinds = Kind.entries.filter { it != Kind.FUNASR_NPU_8 }

    fun directory(modelsRoot: File, kind: Kind): File = File(modelsRoot, kind.directoryName)

    fun completeSenseVoiceFiles(directory: File): Pair<File, File>? {
        val binary = File(directory, "model.bin")
        val tokens = File(directory, "tokens.txt")
        if (Files.isSymbolicLink(directory.toPath())) return null
        val localFiles = listOf(binary, tokens, File(directory, "frontend.bin"), File(directory, "context.txt"))
        if (localFiles.any { !it.isFile || !it.canRead() || Files.isSymbolicLink(it.toPath()) }) return null
        if (binary.length() !in 1..Int.MAX_VALUE.toLong() || localFiles.last().length() !in 130..180) return null
        // All three durations use the same vocabulary and frontend.
        val specs = AsrReleases.sv8.files
        if (localFiles.slice(1..2).any { f -> f.length() != specs.single { it.path == f.name }.bytes }) return null
        return binary to tokens
    }

    private fun senseVoiceFiles(directory: File): List<File> {
        val (binary, tokens) = completeSenseVoiceFiles(directory)
            ?: error("SenseVoice NPU BIN 模型或 tokens 文件不完整")
        return listOf(binary, tokens, File(directory, "frontend.bin"), File(directory, "context.txt"))
    }

    suspend fun export(
        sourceDirectory: File,
        modelsRoot: File,
        kind: Kind,
        funAsrCache: FunAsrNpuCache? = null,
        onProgress: suspend (copied: Long, total: Long) -> Unit
    ): File = exportMutex.withLock {
        val cache = if (kind == Kind.FUNASR_NPU_8) requireNotNull(funAsrCache) else null
        val files = if (cache != null) {
            require(sourceDirectory == cache.directory) { "只能导出本机的 Fun-ASR-Nano 编码器" }
            listOf(checkNotNull(cache.installed()) { "本机 NPU 编码器不完整" })
        } else senseVoiceFiles(sourceDirectory)
        val target = directory(modelsRoot, kind)
        require(sourceDirectory.canonicalFile != target.canonicalFile) { "导出目录与模型目录相同" }
        if (!modelsRoot.isDirectory && !modelsRoot.mkdirs()) throw IOException("无法创建下载模型目录")
        val backup = File(modelsRoot, ".${kind.directoryName}.backup")
        if (backup.exists()) {
            if (!target.exists()) {
                if (!backup.renameTo(target)) throw IOException("无法恢复上次导出的模型")
            } else if (!backup.deleteRecursively()) {
                throw IOException("无法清理旧导出备份")
            }
        }
        modelsRoot.listFiles().orEmpty()
            .filter { it.isDirectory && it.name.startsWith(".${kind.directoryName}.exporting-") }
            .forEach { if (!it.deleteRecursively()) throw IOException("无法清理上次导出暂存文件") }
        val total = files.sumOf { it.length() }
        if (modelsRoot.usableSpace > 0L && modelsRoot.usableSpace < total) {
            throw IOException("下载目录空间不足，导出还需约 ${total / (1024 * 1024)} MB")
        }
        val staging = File(modelsRoot, ".${kind.directoryName}.exporting-${UUID.randomUUID()}")
        if (!staging.mkdir()) throw IOException("无法创建模型导出暂存目录")
        try {
            var copied = 0L
            var lastProgress = 0L
            for (source in files) {
                val destination = File(staging, cache?.exportName(source) ?: source.name)
                source.inputStream().buffered().use { input ->
                    destination.outputStream().buffered().use { output ->
                        val buffer = ByteArray(1024 * 1024)
                        while (true) {
                            currentCoroutineContext().ensureActive()
                            val count = input.read(buffer)
                            if (count < 0) break
                            output.write(buffer, 0, count)
                            copied += count
                            val now = System.nanoTime()
                            if (now - lastProgress > 200_000_000L) {
                                onProgress(copied, total)
                                lastProgress = now
                            }
                        }
                    }
                }
                if (destination.length() != source.length()) throw IOException("${source.name} 导出不完整")
            }
            if (cache != null) {
                val binary = cache.exportedFile(staging) ?: throw IOException("导出的 BIN 文件不完整")
                if (binary.length() != total || FunAsrNanoModel.sha256(binary) != cache.digest(files.single())) {
                    throw IOException("Fun-ASR-Nano BIN 文件校验失败")
                }
            } else {
                val staged = senseVoiceFiles(staging)
                val binary = staged.first()
                val digest = SenseVoiceNpuModelImporter.digest(binary, kind.durationSeconds)
                if (staged.sumOf { it.length() } != total || digest == null || FunAsrNanoModel.sha256(binary) != digest) {
                    throw IOException("SenseVoice NPU BIN 文件校验失败")
                }
            }
            currentCoroutineContext().ensureActive()
            withContext(NonCancellable) {
                if (backup.exists()) {
                    if (!target.exists()) {
                        if (!backup.renameTo(target)) throw IOException("无法恢复上次导出的模型")
                    } else if (!backup.deleteRecursively()) {
                        throw IOException("无法清理旧导出备份")
                    }
                }
                if (target.exists() && !target.renameTo(backup)) throw IOException("无法备份原有导出模型")
                try {
                    if (!staging.renameTo(target)) throw IOException("无法完成模型导出")
                } catch (error: Exception) {
                    if (backup.exists() && !backup.renameTo(target)) {
                        error.addSuppressed(IOException("无法恢复原有导出模型"))
                    }
                    throw error
                }
                backup.deleteRecursively()
            }
            onProgress(total, total)
            target
        } finally {
            withContext(NonCancellable) { staging.deleteRecursively() }
        }
    }
}
