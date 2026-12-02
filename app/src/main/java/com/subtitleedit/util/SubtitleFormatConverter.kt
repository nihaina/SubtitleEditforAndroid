package com.subtitleedit.util

import android.content.Context
import android.net.Uri
import com.subtitleedit.repository.DefaultSubtitleRepository
import com.subtitleedit.usecase.ConvertSubtitleFormatUseCase
import java.io.File
import java.util.Locale

/** 字幕格式转换工具页和文件管理页共用的转换入口。 */
object SubtitleFormatConverter {
    private val subtitleRepository = DefaultSubtitleRepository()
    private val convertSubtitleFormat = ConvertSubtitleFormatUseCase()
    val supportedTargetFormats = listOf(
        SubtitleParser.SubtitleFormat.SRT,
        SubtitleParser.SubtitleFormat.LRC,
        SubtitleParser.SubtitleFormat.VTT
    )
    val supportedSourceFormats = supportedTargetFormats + SubtitleParser.SubtitleFormat.TXT

    /**
     * Source file extensions accepted by the conversion workflow.
     *
     * Keep this check filename based: MIME types can be generic. The file picker uses this
     * same extension set, and consumers still validate restored queues and other entry points
     * before a file is added to the conversion queue.
     */
    val supportedSourceExtensions = setOf("srt", "lrc", "txt", "vtt")

    fun isSupportedSourceFileName(fileName: String): Boolean =
        fileName.substringAfterLast('.', "").lowercase(Locale.ROOT) in supportedSourceExtensions

    data class Source(
        val fileName: String,
        val content: String,
        val format: SubtitleParser.SubtitleFormat
    )

    fun readFile(context: Context, file: File): Source {
        val content = subtitleRepository.readFile(
            file,
            charset = SettingsManager.getInstance(context).getConfiguredEncoding()
        )
        return source(content, file.name)
    }

    fun readUri(context: Context, uri: Uri, fileName: String): Source {
        val content = subtitleRepository.readUri(
            context,
            uri,
            charset = SettingsManager.getInstance(context).getConfiguredEncoding()
        )
        return source(content, fileName)
    }

    fun convert(source: Source, targetFormat: SubtitleParser.SubtitleFormat): String =
        convertSubtitleFormat(source.content, source.format, targetFormat)

    internal fun convert(
        source: Source,
        targetFormat: SubtitleParser.SubtitleFormat,
        options: SubtitleConversionOptions
    ): String = SubtitleParser.convertFormat(source.content, source.format, targetFormat, options)

    fun extension(format: SubtitleParser.SubtitleFormat): String =
        when (format) {
            SubtitleParser.SubtitleFormat.SRT -> "srt"
            SubtitleParser.SubtitleFormat.LRC -> "lrc"
            SubtitleParser.SubtitleFormat.VTT -> "vtt"
            else -> error("不支持的字幕目标格式")
        }

    fun displayName(format: SubtitleParser.SubtitleFormat): String =
        when (format) {
            SubtitleParser.SubtitleFormat.VTT -> "WebVTT"
            else -> format.name
        }

    private fun source(content: String, fileName: String): Source = Source(
        fileName = fileName,
        content = content,
        format = SubtitleParser.detectFormat(content, fileName)
    )
}
