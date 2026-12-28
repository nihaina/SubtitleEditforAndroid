package com.subtitleedit.localllm

import android.content.Context
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.provider.DocumentsContract
import android.system.Os
import android.system.OsConstants
import android.util.Log
import com.subtitleedit.util.UriDisplayName
import java.io.Closeable
import java.io.File
import java.io.InputStream
import java.security.MessageDigest

/** All descriptor paths are constructed in the inference process, where LiteRT-LM reopens them. */
internal object LiteRtModelFileResolver {
    private const val TAG = "LiteRtModel"
    private const val DIRECTORY = "litertlm-models"
    private const val BUFFER_SIZE = 1024 * 1024
    private val magic = "LITERTLM".toByteArray(Charsets.US_ASCII)

    class ModelFile(
        val path: String,
        private val descriptor: ParcelFileDescriptor? = null,
    ) : Closeable {
        val direct get() = descriptor != null
        override fun close() {
            if (descriptor != null) {
                File(path).delete() // unlink the private alias, never the SAF target
                descriptor.close()
            }
        }
    }

    fun resolve(
        context: Context,
        key: String,
        allowDirect: Boolean = true,
        onCopy: (Float) -> Unit = {},
    ): ModelFile {
        val uri = Uri.parse(key)
        val name = UriDisplayName.of(context, uri, uri.lastPathSegment.orEmpty())
        require(name.endsWith(".litertlm", true)) { "请选择 .litertlm 格式的 Gemma 4 模型" }
        if (uri.scheme != "content") {
            val file = File(if (uri.scheme == "file") uri.path.orEmpty() else key)
            require(file.isFile && file.canRead()) { "无法读取本地 Gemma 4 模型" }
            file.inputStream().use(::validateHeader)
            return ModelFile(file.absolutePath)
        }

        val resolver = context.contentResolver
        // Keep the very first descriptor for a streaming provider. Some URIs cannot be reopened.
        val descriptor = runCatching { resolver.openFileDescriptor(uri, "r") }.getOrNull()
        val stat = descriptor?.let { runCatching { Os.fstat(it.fileDescriptor) }.getOrNull() }
        val regular = stat != null && OsConstants.S_ISREG(stat.st_mode) && stat.st_size > 0
        if (allowDirect && descriptor != null && regular) {
            directFile(context, key, descriptor)?.let { return it }
        }
        val input = descriptor?.let { ParcelFileDescriptor.AutoCloseInputStream(it) }
            ?: resolver.openInputStream(uri) ?: error("无法打开 Gemma 4 模型")
        return input.use {
            copyDocument(
                context, key, uri, it,
                stat?.st_size?.takeIf { regular },
                stat?.st_mtime?.takeIf { regular && it > 0 },
                onCopy,
            )
        }
    }

    private fun directFile(context: Context, key: String, fd: ParcelFileDescriptor): ModelFile? {
        // LiteRT-LM 0.21 dispatches by extension and rejects a bare /proc/self/fd/N.
        // Use a private alias outside the cache exposed by the application's FileProvider.
        val links = File(context.noBackupFilesDir, "litertlm-links").apply { mkdirs() }
        links.listFiles()?.forEach { it.delete() } // stale links after service death
        val link = File(links, "${digest(key)}.litertlm")
        return try {
            Os.symlink("/proc/self/fd/${fd.fd}", link.absolutePath)
            link.inputStream().use { input ->
                validateHeader(input)
                Os.lseek(input.fd, 0L, OsConstants.SEEK_SET)
            }
            ModelFile(link.absolutePath, fd)
        } catch (error: Exception) {
            link.delete()
            if (error is IllegalArgumentException) {
                fd.close()
                throw error
            }
            Log.i(TAG, "Descriptor cannot be reopened, using model copy")
            null
        }
    }

    private fun copyDocument(
        context: Context, key: String, uri: Uri, input: InputStream,
        descriptorSize: Long?, descriptorModified: Long?, onCopy: (Float) -> Unit,
    ): ModelFile {
        val info = runCatching {
            val columns = arrayOf(
                DocumentsContract.Document.COLUMN_SIZE,
                DocumentsContract.Document.COLUMN_LAST_MODIFIED,
            )
            context.contentResolver.query(uri, columns, null, null, null)?.use { cursor ->
                if (!cursor.moveToFirst()) return@use null
                fun positive(column: String) = cursor.getColumnIndex(column)
                    .takeIf { it >= 0 && !cursor.isNull(it) }?.let(cursor::getLong)?.takeIf { it > 0 }
                positive(columns[0]) to positive(columns[1])
            }
        }.getOrNull()
        val size = info?.first ?: descriptorSize
        val modified = info?.second ?: descriptorModified
        val directory = File(context.cacheDir, DIRECTORY).apply { mkdirs() }
        val cacheKey = digest("$key|$size|$modified")
        val target = File(directory, "$cacheKey.litertlm")
        if (size != null && modified != null && target.isFile && target.length() == size) {
            target.inputStream().use(::validateHeader)
            return ModelFile(target.absolutePath)
        }
        clearCopies(context)
        if (size != null) require(directory.usableSpace >= size) { "存储空间不足，无法复制 Gemma 4 模型" }
        val temporary = File.createTempFile("import-", ".part", directory)
        try {
            copyModel(input, temporary, size, onCopy)
            check(temporary.renameTo(target)) { "无法保存 Gemma 4 模型副本" }
            return ModelFile(target.absolutePath)
        } finally {
            temporary.delete()
        }
    }

    internal fun copyModel(input: InputStream, temporary: File, size: Long?, onCopy: (Float) -> Unit) {
        validateHeader(input)
        temporary.outputStream().use { output ->
            output.write(magic)
            val buffer = ByteArray(BUFFER_SIZE)
            var bytes = magic.size.toLong()
            while (true) {
                val count = input.read(buffer)
                if (count < 0) break
                output.write(buffer, 0, count)
                bytes += count
                onCopy(if (size == null) 0f else (bytes.toFloat() / size).coerceIn(0f, 1f))
            }
            require(bytes > magic.size && (size == null || bytes == size)) { "Gemma 4 模型复制不完整" }
            output.fd.sync()
        }
    }

    private fun digest(value: String) = MessageDigest.getInstance("SHA-256")
        .digest(value.toByteArray()).joinToString("") { "%02x".format(it) }

    private fun validateHeader(input: InputStream) {
        require(magic.all { input.read() == it.toInt() }) { "文件不是有效的 LiteRT-LM 模型" }
    }

    /** Only app-created fallback copies live here. The user's model is never deleted. */
    fun clearCopies(context: Context) {
        File(context.cacheDir, DIRECTORY).listFiles()?.forEach {
            if (it.isFile && !it.delete()) Log.w(TAG, "Could not clean up model cache")
        }
    }
}
