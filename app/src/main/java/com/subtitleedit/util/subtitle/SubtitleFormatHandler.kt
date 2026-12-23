package com.subtitleedit.util.subtitle

import com.subtitleedit.util.SubtitleParser

/** Subtitle Edit 风格的格式策略：探测、加载、序列化由同一个实现负责。 */
interface SubtitleFormatHandler {
    val format: SubtitleParser.SubtitleFormat
    val extensions: Set<String>

    fun isMine(lines: List<String>, fileName: String? = null): Boolean

    fun load(lines: List<String>, fileName: String? = null): SubtitleDocument

    fun write(document: SubtitleDocument): String
}

internal fun String.toSubtitleLines(): List<String> =
    replace("\r\n", "\n").replace('\r', '\n').split('\n')

/** Boundary scans need no timestamp objects for the ordinary fixed-width form. */
internal fun isCanonicalCueTimeline(line: String, vtt: Boolean, start: Int = 0, end: Int = line.length): Boolean {
    if (end - start != 29 || line[start + 2] != ':' || line[start + 5] != ':' ||
        line[start + 19] != ':' || line[start + 22] != ':' ||
        line[start + 8] != (if (vtt) '.' else ',') || line[start + 25] != line[start + 8] ||
        !line.regionMatches(start + 12, " --> ", 0, 5)
    ) return false
    for (index in 0 until 29) {
        if (index == 2 || index == 5 || index == 8 || index in 12..16 ||
            index == 19 || index == 22 || index == 25
        ) continue
        if (line[start + index] !in '0'..'9') return false
    }
    return true
}
