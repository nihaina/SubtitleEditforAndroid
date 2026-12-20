package com.subtitleedit.util

import android.content.Context
import android.net.Uri
import android.os.ParcelFileDescriptor
import java.io.File
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

private object FunAsrQnnCompiler {
    init {
        System.loadLibrary("subtitleedit_funasr_qnn")
    }

    external fun compile(path: String, outputFd: Int)
    external fun validate(bytes: ByteBuffer)
}

internal class FunAsrNpuImporter(private val context: Context) {
    private val cache = FunAsrNpuCache.forDevice(context)
    private val staging = File(context.codeCacheDir, "funasr-qnn-import")
    private val download = File(staging, FunAsrNpu.MODEL_NAME)

    fun canImportLocally() = cache.installed() != null ||
        (download.isFile && download.length() == FunAsrNpu.MODEL_SIZE)

    suspend fun install(progress: (ModelDownloader.Progress) -> Unit): File = withContext(Dispatchers.IO) {
        mutex.withLock {
            checkRuntime()
            progress(ModelDownloader.Progress("正在检查本机 Fun-ASR-Nano NPU 编码器"))
            cached()?.let { return@withLock it }
            check(staging.isDirectory || staging.mkdirs()) { "无法创建 NPU 导入目录" }
            if (!verifiedLibrary(download)) {
                download.delete()
                FunAsrNanoModel.downloader.download(
                    FunAsrNpu.MODEL_URL, download, "正在下载 Fun-ASR-Nano FP16 模型库",
                    progress, FunAsrNpu.MODEL_SIZE, ::verifiedLibrary
                )
            }
            try {
                compile(download, progress)
            } finally {
                download.delete()
            }
        }
    }

    suspend fun importFile(
        uri: Uri, modelsRoot: File, progress: (ModelDownloader.Progress) -> Unit,
    ): File = withContext(Dispatchers.IO) {
        mutex.withLock {
            checkRuntime()
            check(staging.isDirectory || staging.mkdirs()) { "无法创建 NPU 导入目录" }
            val name = UriDisplayName.of(context, uri)
            val exported = name.startsWith("funasr-") && name.endsWith(".bin")
            val source = File(staging, if (exported) "manual.bin" else "manual.so")
            val limit = if (exported) Int.MAX_VALUE.toLong() else FunAsrNpu.MODEL_SIZE
            if (source.exists()) check(source.delete()) { "无法清理旧的导入文件" }
            try {
                progress(ModelDownloader.Progress("正在复制并校验 Fun-ASR-Nano NPU 模型"))
                val stream = PickedUriAccess.file(uri)?.inputStream() ?: context.contentResolver.openInputStream(uri)
                checkNotNull(stream) { "无法读取 NPU 编码器" }.use { input ->
                    source.outputStream().use { out ->
                        check(source.setReadOnly()) { "无法保护模型库" }
                        val buf = ByteArray(1024 * 1024)
                        var total = 0L
                        while (true) {
                            currentCoroutineContext().ensureActive()
                            val count = input.read(buf)
                            if (count < 0) break
                            total += count
                            check(total <= limit) { "NPU 编码器文件过大" }
                            out.write(buf, 0, count)
                        }
                    }
                }
                if (exported) {
                    restore(source, name, progress)
                } else if (source.length() == FunAsrNpu.MODEL_SIZE) {
                    check(verifiedLibrary(source)) { "Fun-ASR-Nano 模型库校验失败" }
                    cached() ?: compile(source, progress)
                } else {
                    val legacy = FunAsrNpu.entries.firstOrNull {
                        it.present(source) && FunAsrNanoModel.sha256(source) == it.sha256
                    } ?: error("请选择 ${FunAsrNpu.MODEL_NAME} 或保留原文件名的本机导出 BIN")
                    check(FunAsrNpu.supportsLegacyBin()) { "旧版 BIN 仅支持 SM8650，请导入 FP16 模型库" }
                    installLegacy(source, legacy.file(modelsRoot))
                }
            } finally {
                source.delete()
            }
        }
    }

    private suspend fun restore(
        source: File, name: String, progress: (ModelDownloader.Progress) -> Unit,
    ): File {
        val digest = checkNotNull(cache.restoreDigest(name, source.length())) {
            "BIN 文件不完整或与本机、模型及 QNN 版本不匹配，请保留原文件名或重新导入模型库"
        }
        val bytes = FunAsrNpu.verifiedMapping(source, digest)
        currentCoroutineContext().ensureActive()
        cached()?.let { return it }
        progress(ModelDownloader.Progress("正在本机 NPU 上验证导出的 FP16 编码器"))
        try {
            FunAsrNpu.prepareRuntime(context)
            FunAsrQnnCompiler.validate(bytes)
        } catch (e: LinkageError) {
            throw IOException("无法加载 QNN 运行库，请检查安装包", e)
        } catch (e: IOException) {
            throw IOException("本机无法运行该 BIN，请重新导入 FP16 模型库（${e.message}）", e)
        }
        currentCoroutineContext().ensureActive()
        check(cache.directory.isDirectory || cache.directory.mkdirs()) { "无法创建 NPU 模型目录" }
        val target = cache.target(source.length(), digest)
        Files.move(source.toPath(), target.toPath(), StandardCopyOption.ATOMIC_MOVE)
        return target
    }

    private suspend fun cached(): File? {
        val file = cache.installed() ?: return null
        if (FunAsrNanoModel.sha256(file) == cache.digest(file)) return file
        file.delete()
        return null
    }

    private fun checkRuntime() {
        check(FunAsrNpu.supportedDevice() && QnnRuntimeAvailability.isAvailable(context)) {
            "请安装 arm64 QNN 版"
        }
    }

    private suspend fun verifiedLibrary(file: File) =
        file.isFile && file.length() == FunAsrNpu.MODEL_SIZE && FunAsrNanoModel.sha256(file) == FunAsrNpu.MODEL_SHA256

    private suspend fun compile(source: File, progress: (ModelDownloader.Progress) -> Unit): File {
        // Only private files checked against MODEL_SHA256 are accepted by both callers.
        check(source.setReadOnly()) { "无法保护模型库" }
        check(cache.directory.isDirectory || cache.directory.mkdirs()) { "无法创建 NPU 模型目录" }
        val pending = File(cache.directory, "encoder8.bin.part")
        try {
            progress(ModelDownloader.Progress("正在为本机 NPU 生成并测试 FP16 编码器，首次处理可能需要较长时间"))
            currentCoroutineContext().ensureActive()
            FunAsrNpu.prepareRuntime(context)
            val flags = ParcelFileDescriptor.MODE_CREATE or ParcelFileDescriptor.MODE_TRUNCATE or
                ParcelFileDescriptor.MODE_READ_WRITE
            ParcelFileDescriptor.open(pending, flags).use {
                FunAsrQnnCompiler.compile(source.absolutePath, it.fd)
            }
            currentCoroutineContext().ensureActive()
            check(pending.length() in 1..Int.MAX_VALUE.toLong()) { "生成的 BIN 文件大小无效" }
            progress(ModelDownloader.Progress("正在校验并保存本机 NPU 编码器"))
            val target = cache.target(pending.length(), FunAsrNanoModel.sha256(pending))
            currentCoroutineContext().ensureActive()
            Files.move(pending.toPath(), target.toPath(), StandardCopyOption.ATOMIC_MOVE)
            return target
        } catch (e: CancellationException) {
            throw e
        } catch (e: LinkageError) {
            throw IOException("无法加载 QNN 运行库，请检查安装包", e)
        } catch (e: IOException) {
            throw IOException("生成 NPU 编码器失败，请检查剩余空间及设备的 HTP FP16 支持（${e.message}）", e)
        } finally {
            pending.delete()
        }
    }

    private suspend fun installLegacy(source: File, target: File): File {
        val directory = requireNotNull(target.parentFile)
        check(directory.isDirectory || directory.mkdirs()) { "无法创建 NPU 模型目录" }
        val pending = File.createTempFile("legacy-", ".part", directory)
        try {
            source.copyTo(pending, overwrite = true)
            currentCoroutineContext().ensureActive()
            Files.move(pending.toPath(), target.toPath(), StandardCopyOption.REPLACE_EXISTING)
            return target
        } finally {
            pending.delete()
        }
    }

    companion object {
        private val mutex = Mutex()
    }
}
