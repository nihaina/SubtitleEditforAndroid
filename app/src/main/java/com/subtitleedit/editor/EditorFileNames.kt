package com.subtitleedit.editor

import com.subtitleedit.util.SubtitleFormatPolicy
import com.subtitleedit.util.SubtitleParser
import com.subtitleedit.util.settings.SaveAsName
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter
import java.util.Locale

private val timeName = DateTimeFormatter.ofPattern("yyyyMMdd_HHmmss", Locale.ROOT)

internal fun editorSaveFileName(
    choice: SaveAsName,
    subtitle: String?,
    media: String?,
    format: SubtitleParser.SubtitleFormat,
    now: LocalDateTime = LocalDateTime.now()
): String {
    val base = when (choice) {
        SaveAsName.TIME -> timeName.format(now)
        SaveAsName.SUBTITLE -> subtitle ?: media
        SaveAsName.VIDEO -> media ?: subtitle
    }
    val stem = base?.substringBeforeLast('.')?.takeIf { it.isNotBlank() } ?: "subtitle"
    return "$stem.${SubtitleFormatPolicy.extension(format)}"
}
