package com.subtitleedit.util

import android.content.Context
import android.os.Build
import android.os.ParcelFileDescriptor
import androidx.annotation.Keep
import com.subtitleedit.util.asr.AsrBundle
import com.subtitleedit.util.asr.AsrFile
import com.subtitleedit.util.asr.AsrPart
import com.subtitleedit.util.asr.AsrReleases
import com.subtitleedit.util.asr.LocalAsrFiles
import com.subtitleedit.util.asr.SenseVoiceLocalSource
import com.subtitleedit.util.asr.SpeechNative
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.security.MessageDigest
import java.util.UUID
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

@Keep
private object SenseVoiceQnn {
    init { System.loadLibrary("subtitleedit_funasr_qnn") }
    external fun compile(path: String, outputFd: Int, seconds: Int)
}

/** Native model code is loaded only from a hash-verified, read-only private copy. */
class SenseVoiceNpuModelImporter(private val context: Context) {
    data class InstalledModel(val durationSeconds: Int, val contextBinary: File, val tokens: File)

    fun findInstalledModel(durationSeconds: Int): InstalledModel? {
        if (durationSeconds !in ModelDownloader.SENSEVOICE_NPU_DURATIONS) return null
        return readModel(File(managedModelsRoot(context), directoryName(durationSeconds)), durationSeconds)
    }

    internal fun findExportedModel(root: File, seconds: Int): InstalledModel? {
        val kind = InternalModelExport.senseVoiceKinds.singleOrNull { it.durationSeconds == seconds } ?: return null
        return readModel(InternalModelExport.directory(root, kind), seconds)
    }

    private fun readModel(folder: File, seconds: Int): InstalledModel? {
        val (model, tokens) = InternalModelExport.completeSenseVoiceFiles(folder) ?: return null
        if (!matchesDevice(model, seconds)) return null
        return InstalledModel(seconds, model, tokens)
    }

    /** Expensive checks are reserved for installation and reuse, never the model list. */
    internal suspend fun verified(model: InstalledModel): Boolean {
        val expected = digest(model.contextBinary, model.durationSeconds) ?: return false
        val files = AsrReleases.npu(model.durationSeconds).files
        return listOf(model.tokens, File(model.tokens.parentFile, "frontend.bin")).all { file ->
            AsrBundle.sha256(file) == files.single { it.path == file.name }.sha256
        } && AsrBundle.sha256(model.contextBinary) == expected
    }

    fun obsoleteCacheDirectories(): List<File> {
        val current = managedModelsRoot(context)
        return current.parentFile?.listFiles().orEmpty().filter {
            it != current && it.isDirectory && !Files.isSymbolicLink(it.toPath()) &&
                it.name.matches(Regex("""(?:int8-)?\d+(?:[.]\d+){3}"""))
        }
    }

    suspend fun importFromFiles(
        modelFile: File, tokensFile: File, durationSeconds: Int, onStatus: (String) -> Unit = {}
    ): InstalledModel = install(
        modelFile, tokensFile, File(tokensFile.parentFile, "frontend.bin"), durationSeconds, null, onStatus
    )

    internal suspend fun importSelection(files: LocalAsrFiles, onStatus: (String) -> Unit): InstalledModel {
        val model = requireNotNull(files.encoder) { "请选择 SenseVoice NPU 模型" }
        val seconds = SenseVoiceLocalSource.identify(model)
        val tokens = requireNotNull(files.tokens) { "请选择配套词表" }
        val frontend = requireNotNull(files.joiner) { "请选择配套的 frontend.bin" }
        SenseVoiceLocalSource.checkAsset(tokens, AsrPart.TOKENS)
        SenseVoiceLocalSource.checkAsset(frontend, AsrPart.JOINER)
        val expected = if (model.length() == AsrReleases.npu(seconds).library.bytes) null
            else requireNotNull(sourceDigest(model, seconds)) { "本机缓存信息无效" }
        return install(model, tokens, frontend, seconds, expected, onStatus)
    }

    private suspend fun install(
        modelFile: File, tokensFile: File, frontend: File, durationSeconds: Int,
        restoredDigest: String?, onStatus: (String) -> Unit
    ): InstalledModel = mutex.withLock {
        val bundle = AsrReleases.npu(durationSeconds)
        val root = managedModelsRoot(context)
        check(root.isDirectory || root.mkdirs()) { "无法创建本机 NPU 模型目录" }
        val target = File(root, directoryName(durationSeconds))
        val backup = File(root, ".${target.name}.previous")
        if (!target.exists() && backup.isDirectory) check(backup.renameTo(target)) { "无法恢复 NPU 模型" }
        findInstalledModel(durationSeconds)?.let {
            if (verified(it) && (restoredDigest == null || it.contextBinary.canonicalFile == modelFile.canonicalFile)) {
                return@withLock it
            }
        }
        val pending = File(root, ".compile-${UUID.randomUUID()}")
        check(pending.mkdir()) { "无法创建编译临时目录" }
        try {
            val lib = File(pending, bundle.library.path)
            val binary = File(pending, "model.bin")
            val resources = listOf(
                modelFile to (if (restoredDigest == null) lib else binary),
                tokensFile to File(pending, "tokens.txt"), frontend to File(pending, "frontend.bin")
            )
            for ((source, destination) in resources) {
                currentCoroutineContext().ensureActive()
                val spec = if (destination == binary) {
                    AsrFile("model.bin", modelFile.length(), requireNotNull(restoredDigest))
                } else bundle.files.single { it.path == destination.name }
                check(source.isFile && source.length() == spec.bytes) { "模型组件不完整：${spec.path}" }
                source.inputStream().use { input ->
                    destination.outputStream().use { output ->
                        check(destination.setReadOnly()) { "无法保护本机 NPU 文件" }
                        input.copyTo(output, 1024 * 1024)
                    }
                }
                check(AsrBundle.sha256(destination) == spec.sha256) { "校验失败：${spec.path}" }
            }
            FunAsrNpu.prepareRuntime(context)
            currentCoroutineContext().ensureActive()
            if (restoredDigest == null) {
                onStatus("正在为本机编译并验证 SenseVoice INT8 权重，首次导入可能需要几分钟")
                ParcelFileDescriptor.open(binary, ParcelFileDescriptor.MODE_CREATE or
                    ParcelFileDescriptor.MODE_TRUNCATE or ParcelFileDescriptor.MODE_READ_WRITE).use {
                    SenseVoiceQnn.compile(lib.absolutePath, it.fd, durationSeconds)
                }
                check(lib.delete() && binary.length() in 1L..Int.MAX_VALUE.toLong()) { "生成 SenseVoice NPU 模型失败" }
            } else {
                onStatus("正在验证 SenseVoice NPU 本机缓存")
                val mapping = FunAsrNpu.verifiedMapping(binary, restoredDigest)
                val handle = SpeechNative.sense(byteArrayOf(), File(pending, "frontend.bin").absolutePath.encodeToByteArray(),
                    0, 1, durationSeconds, mapping)
                SpeechNative.close(handle)
            }
            File(pending, "context.txt").writeText(
                listOf(deviceKey(durationSeconds), binary.length(), AsrBundle.sha256(binary)).joinToString("\n")
            )
            currentCoroutineContext().ensureActive()
            if (backup.exists()) check(backup.deleteRecursively())
            if (target.exists()) check(target.renameTo(backup))
            if (!pending.renameTo(target)) {
                if (backup.exists()) backup.renameTo(target)
                throw IOException("无法发布本机 NPU 模型")
            }
            if (backup.exists()) backup.deleteRecursively()
            checkNotNull(findInstalledModel(durationSeconds)) { "生成的 NPU 文件不完整" }
        } finally {
            pending.deleteRecursively()
        }
    }

    companion object {
        private val mutex = Mutex()
        internal const val QNN_RUNTIME_VERSION = QnnRuntimeAvailability.VERSION
        internal fun managedModelsRoot(context: Context) =
            File(context.filesDir, "models/sensevoice-qnn/int8-$QNN_RUNTIME_VERSION")
        internal fun directoryName(seconds: Int) =
            "${seconds}s-${AsrReleases.npu(seconds).library.sha256.take(16)}"

        internal fun deviceKey(seconds: Int): String {
            val soc = if (Build.VERSION.SDK_INT >= 31) Build.SOC_MODEL else Build.BOARD
            val data = "$soc/${Build.HARDWARE}/${Build.DEVICE}/$QNN_RUNTIME_VERSION/${directoryName(seconds)}"
            return AsrBundle.hex(MessageDigest.getInstance("SHA-256").digest(data.encodeToByteArray()))
        }

        internal fun digest(file: File, seconds: Int): String? =
            if (file.name == "model.bin") sourceDigest(file, seconds) else null

        internal fun sourceDigest(file: File, seconds: Int): String? {
            if (seconds !in ModelDownloader.SENSEVOICE_NPU_DURATIONS) return null
            val meta = File(file.parentFile, "context.txt")
            if (meta.length() !in 130..180 || !file.isFile || file.length() !in 1..Int.MAX_VALUE.toLong()) return null
            val rows = runCatching { meta.readLines() }.getOrNull() ?: return null
            if (rows.size != 3 || rows[0] != deviceKey(seconds) || rows[1].toLongOrNull() != file.length()) return null
            return rows[2].takeIf { it.matches(Regex("[a-f0-9]{64}")) }
        }

        internal fun matchesDevice(file: File, seconds: Int) = digest(file, seconds) != null
    }
}
