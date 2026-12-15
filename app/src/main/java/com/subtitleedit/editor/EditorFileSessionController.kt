package com.subtitleedit.editor

import android.content.ContentResolver
import android.content.Context
import android.net.Uri
import com.subtitleedit.repository.SubtitleRepository
import com.subtitleedit.util.FileTypePolicy
import com.subtitleedit.util.FileUtils
import com.subtitleedit.util.SettingsManager
import java.io.File
import java.io.FileOutputStream
import java.nio.charset.Charset
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

/** File and URI session operations kept independent from editor view state. */
internal class EditorFileSessionController(
    private val context: Context,
    private val repository: SubtitleRepository,
    private val contentResolver: ContentResolver = context.contentResolver
) {
    fun readFile(file: File, charset: Charset): String = repository.readFile(file, charset)

    fun readUri(uri: Uri, charset: Charset? = null): String =
        repository.readUri(context, uri, charset)

    fun fileName(uri: Uri): String {
        val fallback = uri.lastPathSegment?.substringAfterLast('/')
            ?.takeIf { it.isNotBlank() } ?: "未命名"
        if (uri.scheme != ContentResolver.SCHEME_CONTENT) return fallback

        // A readable external provider may omit DISPLAY_NAME or reject metadata queries.
        // That should not prevent opening the content we have already read successfully.
        return runCatching {
            contentResolver.query(uri, null, null, null, null)?.use { cursor ->
                val index = cursor.getColumnIndex(android.provider.OpenableColumns.DISPLAY_NAME)
                if (cursor.moveToFirst() && index >= 0) cursor.getString(index) else null
            }
        }.getOrNull()?.takeIf { it.isNotBlank() } ?: fallback
    }

    fun charsetFor(file: File): Charset =
        SettingsManager.getInstance(context).getConfiguredEncoding() ?: FileUtils.detectEncoding(file)

    sealed interface Opened {
        data class Subtitle(val name: String, val charset: Charset, val content: String) : Opened
        data class Media(val name: String, val file: File, val type: EditorMediaType, val inspectMp3: Boolean) : Opened
        data object Unsupported : Opened
    }

    /** 只准备数据。调用方检查请求版本后，才能更新当前文档。 */
    suspend fun prepareOpen(uri: Uri): Opened {
        var staged: File? = null
        try {
            return withContext(Dispatchers.IO) {
                val name = fileName(uri)
                val mime = contentResolver.getType(uri)
                when (val kind = classify(name, mime)) {
                    OpenedUriKind.SUBTITLE -> {
                        val charset = SettingsManager.getInstance(context).getConfiguredEncoding()
                            ?: FileUtils.detectEncoding(context, uri)
                        ensureActive()
                        Opened.Subtitle(name, charset, readUri(uri, charset))
                    }
                    OpenedUriKind.AUDIO, OpenedUriKind.VIDEO -> {
                        val type = if (kind == OpenedUriKind.AUDIO) EditorMediaType.AUDIO else EditorMediaType.VIDEO
                        val mp3 = isMp3MimeType(mime) || name.substringAfterLast('.', "").equals("mp3", ignoreCase = true)
                        val directory = File(context.cacheDir, "editor_open_media").apply { mkdirs() }
                        val target = File.createTempFile("open_", "_${cacheName(name, mp3)}", directory)
                        staged = target
                        copyMedia(uri, target)
                        Opened.Media(name, target, type, mp3)
                    }
                    OpenedUriKind.UNSUPPORTED -> Opened.Unsupported
                }
            }
        } catch (error: Throwable) {
            // Cancellation may also happen after writing, before withContext delivers its result.
            staged?.delete()
            throw error
        }
    }

    private suspend fun copyMedia(uri: Uri, target: File) {
        val worker = currentCoroutineContext()
        val input = contentResolver.openInputStream(uri) ?: throw IllegalStateException("无法读取文件")
        input.use { source ->
            FileOutputStream(target).use { output ->
                val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
                while (true) {
                    worker.ensureActive()
                    val count = source.read(buffer)
                    if (count < 0) break
                    output.write(buffer, 0, count)
                }
            }
        }
    }

    enum class OpenedUriKind { SUBTITLE, AUDIO, VIDEO, UNSUPPORTED }

    companion object {
        private val subtitleOpenExtensions = FileUtils.SUBTITLE_EXTENSIONS + FileTypePolicy.textExtensions
        private val subtitleOpenMimeTypes = setOf(
            "text/vtt",
            "text/srt",
            "text/ass",
            "text/ssa",
            "application/x-subrip",
            "application/srt",
            "application/ttml+xml",
            "text/plain"
        )

        fun classify(fileName: String, mimeType: String?): OpenedUriKind {
            val extension = fileName.substringAfterLast('.', "").lowercase()
            val mime = mimeType?.lowercase().orEmpty()
            return when {
                mime.startsWith("audio/") || extension in FileUtils.AUDIO_EXTENSIONS ->
                    OpenedUriKind.AUDIO
                mime.startsWith("video/") || extension in FileTypePolicy.videoExtensions ->
                    OpenedUriKind.VIDEO
                extension in subtitleOpenExtensions || mime in subtitleOpenMimeTypes ->
                    OpenedUriKind.SUBTITLE
                else -> OpenedUriKind.UNSUPPORTED
            }
        }

        fun isMp3MimeType(mimeType: String?): Boolean {
            val mime = mimeType?.substringBefore(';')?.trim()?.lowercase() ?: return false
            return mime in setOf("audio/mpeg", "audio/mp3", "audio/x-mpeg", "audio/x-mp3", "audio/mpeg3")
        }

        fun cacheName(fileName: String, ensureMp3Extension: Boolean): String {
            val safeName = fileName.replace(Regex("[^A-Za-z0-9._-]"), "_")
                .ifBlank { "media" }
            return if (ensureMp3Extension &&
                !safeName.substringAfterLast('.', "").equals("mp3", ignoreCase = true)
            ) {
                "${safeName.substringBeforeLast('.', safeName)}.mp3"
            } else {
                safeName
            }
        }
    }
}
