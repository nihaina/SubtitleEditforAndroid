package com.subtitleedit.util.asr

import com.subtitleedit.util.ModelDownloader
import com.subtitleedit.util.ResumableModelDownload
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.nio.file.Files
import java.security.MessageDigest
import java.util.zip.ZipInputStream
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

internal data class AsrFile(val path: String, val bytes: Long, val sha256: String)

/** The original release of the very same INT8 graphs had different notices and checksums. */
internal class AsrPackaging(
    val bytes: Long,
    val sha256: String,
    notice: AsrFile,
    checksums: AsrFile,
) {
    init {
        require(notice.path == "NOTICE.txt" && checksums.path == "SHA256SUMS.txt")
    }
    val metadata = mapOf(notice.path to notice, checksums.path to checksums)
}

/** One manifest for manual ZIPs, offline reuse and network downloads. */
internal class AsrBundle(
    val name: String,
    release: String,
    val bytes: Long,
    val sha256: String,
    val files: List<AsrFile>,
    private val previousPackaging: AsrPackaging? = null,
) {
    val archiveName = "$name.zip"
    val url = release.replace("/tag/", "/download/") + "/$archiveName"
    val library get() = files.single { it.path.endsWith(".so") }
    private val lock = Mutex()

    private val layouts = buildList {
        add(files)
        previousPackaging?.let { old -> add(files.map { old.metadata[it.path] ?: it }) }
    }

    private fun matchingLayout(folder: File): List<AsrFile>? {
        if (!folder.isDirectory || Files.isSymbolicLink(folder.toPath())) return null
        return layouts.firstOrNull { layout ->
            layout.all { spec ->
                val f = File(folder, spec.path)
                f.isFile && f.canRead() && f.length() == spec.bytes && !Files.isSymbolicLink(f.toPath()) &&
                    (f.parentFile == folder || !Files.isSymbolicLink(requireNotNull(f.parentFile).toPath()))
            }
        }
    }

    fun complete(folder: File) = matchingLayout(folder) != null

    suspend fun verified(folder: File): Boolean =
        matchingLayout(folder)?.all { sha256(File(folder, it.path)) == it.sha256 } == true

    private fun hasArchiveSize(zip: File) = zip.isFile && zip.canRead() &&
        (zip.length() == bytes || zip.length() == previousPackaging?.bytes)

    private suspend fun reusable(zip: File): Boolean {
        if (!hasArchiveSize(zip)) return false
        val hash = sha256(zip)
        return hash == sha256 || hash == previousPackaging?.sha256
    }

    private fun backup(root: File) = File(root, ".$name.previous")
    fun available(root: File) = complete(File(root, name)) || complete(backup(root)) ||
        hasArchiveSize(File(root, archiveName))

    suspend fun install(
        root: File,
        downloader: ResumableModelDownload,
        progress: (ModelDownloader.Progress) -> Unit,
        input: (() -> InputStream)? = null,
    ): File = withContext(Dispatchers.IO) {
        lock.withLock {
            // App-specific storage is writable without broad access to shared files.
            check((root.isDirectory || root.mkdirs()) && root.canWrite()) {
                "模型目录不可写，请检查保存位置和文件访问权限：$root"
            }
            val target = File(root, name)
            val previous = backup(root)
            val staging = File(root, ".$name.extracting")
            val zip = File(root, archiveName)
            for (path in listOf(target, previous, staging, zip)) {
                check(!Files.isSymbolicLink(path.toPath())) { "模型路径不能为符号链接" }
            }
            progress(ModelDownloader.Progress("正在检查本地 INT8 模型"))
            if (previous.exists()) {
                if (verified(target)) clear(previous)
                else if (!target.exists() && previous.renameTo(target)) Unit
                else throw IOException("请检查上次安装的模型备份：$previous")
            }
            if (input == null && verified(target)) return@withLock target
            val reuse = input == null && reusable(zip)
            if (input == null && !reuse) {
                downloader.download(url, zip, "正在下载 $name", progress, bytes) { part ->
                    part.length() == bytes && sha256(part) == sha256
                }
            }
            if (staging.exists()) clear(staging)
            val required = files.sumOf { it.bytes } + 32L * 1024 * 1024
            check(root.usableSpace >= required) { "解压模型需要至少 ${required / 1048576 + 1} MiB 可用空间" }
            check(staging.mkdir()) { "无法创建模型临时目录" }
            try {
                (input?.invoke() ?: zip.inputStream()).use { extract(it, staging, progress) }
                check(complete(staging)) { "模型解压不完整" }
                currentCoroutineContext().ensureActive()
                if (target.exists()) check(target.renameTo(previous)) { "无法备份现有模型" }
                if (!staging.renameTo(target)) {
                    if (previous.exists()) check(previous.renameTo(target)) { "请从 $previous 恢复原模型" }
                    throw IOException("无法安装 $name")
                }
                if (previous.exists()) clear(previous)
                if (input == null && !reuse) zip.delete()
                target
            } finally {
                if (staging.exists()) clear(staging)
            }
        }
    }

    private suspend fun extract(source: InputStream, staging: File, progress: (ModelDownloader.Progress) -> Unit) {
        val missing = files.associateBy { it.path }.toMutableMap()
        var originalMetadata: Boolean? = null
        val buf = ByteArray(1024 * 1024)
        val total = files.sumOf { it.bytes }
        var done = 0L
        var last = -1L
        ZipInputStream(source.buffered(128 * 1024)).use { stream ->
            while (true) {
                val entry = stream.nextEntry ?: break
                val spec = missing.remove(entry.name) ?: throw IOException("模型包包含未知或重复文件：${entry.name}")
                val prior = previousPackaging?.metadata?.get(spec.path)
                val limit = maxOf(spec.bytes, prior?.bytes ?: 0L)
                val target = File(staging, spec.path)
                val parent = requireNotNull(target.parentFile)
                check(parent.isDirectory || parent.mkdirs()) { "无法写入模型目录" }
                val md = MessageDigest.getInstance("SHA-256")
                var written = 0L
                target.outputStream().buffered().use { out ->
                    while (true) {
                        currentCoroutineContext().ensureActive()
                        val n = stream.read(buf)
                        if (n < 0) break
                        written += n
                        check(written <= limit) { "模型文件大小异常：${spec.path}" }
                        out.write(buf, 0, n)
                        md.update(buf, 0, n)
                        done += n
                        if (last < 0L || done - last >= 8 * 1024 * 1024 || done == total) {
                            progress(ModelDownloader.Progress("解压并校验 ${spec.path}", done, total))
                            last = done
                        }
                    }
                }
                val digest = hex(md.digest())
                val matchesCurrent = written == spec.bytes && digest == spec.sha256
                val matchesOriginal = prior != null && written == prior.bytes && digest == prior.sha256
                check(matchesCurrent || matchesOriginal) { "模型文件校验失败：${spec.path}" }
                if (prior != null && prior != spec) {
                    check(originalMetadata == null || originalMetadata == matchesOriginal) { "模型包清单版本不一致" }
                    originalMetadata = matchesOriginal
                }
                stream.closeEntry()
            }
        }
        check(missing.isEmpty()) { "模型包缺少 ${missing.keys.first()}" }
    }

    private fun clear(dir: File) {
        if (dir.isDirectory && !Files.isSymbolicLink(dir.toPath())) {
            dir.listFiles().orEmpty().forEach { clear(it) }
        }
        check(dir.delete() || !dir.exists()) { "无法清理临时文件：$dir" }
    }

    companion object {
        fun hex(bytes: ByteArray) = bytes.joinToString("") { "%02x".format(it.toInt() and 255) }
        suspend fun sha256(file: File): String {
            val md = MessageDigest.getInstance("SHA-256")
            file.inputStream().use { source ->
                val buf = ByteArray(1024 * 1024)
                while (true) {
                    currentCoroutineContext().ensureActive()
                    val n = source.read(buf)
                    if (n < 0) break
                    md.update(buf, 0, n)
                }
            }
            return hex(md.digest())
        }
    }
}
