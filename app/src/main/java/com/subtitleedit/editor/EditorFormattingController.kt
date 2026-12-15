package com.subtitleedit.editor

import com.subtitleedit.model.SubtitleEntry
import com.subtitleedit.util.SubtitleAlignmentOps
import com.subtitleedit.util.SubtitleCoordinate
import com.subtitleedit.util.SubtitleCoordinateOps
import com.subtitleedit.util.SubtitleFontOps
import com.subtitleedit.util.SubtitleFormattingTagOps
import com.subtitleedit.util.SubtitleParser
import com.subtitleedit.util.SubtitleStyleOps

/** 仅处理目标行，具体提交、历史记录和 UI 刷新交给编辑会话。 */
internal object EditorFormattingController {
    fun removeTags(entries: List<SubtitleEntry>, positions: Set<Int>, kind: SubtitleFormattingTagOps.Kind) =
        transform(entries, positions) { SubtitleFormattingTagOps.remove(it, kind) }

    fun toggle(entries: List<SubtitleEntry>, positions: Set<Int>, style: SubtitleStyleOps.Style): List<Pair<Int, String>> {
        val targets = positions.sorted().mapNotNull { position ->
            entries.getOrNull(position)?.let { position to it.text }
        }
        val updatedTexts = SubtitleStyleOps.toggle(targets.map { it.second }, style)
        return targets.zip(updatedTexts).mapNotNull { (target, updatedText) ->
            (target.first to updatedText).takeIf { updatedText != target.second }
        }
    }

    fun font(
        entries: List<SubtitleEntry>, positions: Set<Int>, name: String, format: SubtitleParser.SubtitleFormat,
    ) = transform(entries, positions) { SubtitleFontOps.setFontName(it, name, format) }

    fun placement(
        entries: List<SubtitleEntry>, positions: Set<Int>, alignment: Int?, coordinate: SubtitleCoordinate?,
    ) = transform(entries, positions) { text ->
        val aligned = alignment?.let { SubtitleAlignmentOps.set(text, it) } ?: text
        coordinate?.let { SubtitleCoordinateOps.set(aligned, it) } ?: aligned
    }

    private inline fun transform(
        entries: List<SubtitleEntry>, positions: Set<Int>, update: (String) -> String,
    ): List<Pair<Int, String>> = positions.sorted().mapNotNull { position ->
        val text = entries.getOrNull(position)?.text ?: return@mapNotNull null
        val updated = update(text)
        if (updated == text) null else position to updated
    }

    data class Placement(val alignment: Int?, val coordinate: SubtitleCoordinate?, val coordinateEnabled: Boolean)

    fun initialPlacement(
        entries: List<SubtitleEntry>, positions: Set<Int>, format: SubtitleParser.SubtitleFormat,
        alignmentOverride: Int?, coordinateOverride: SubtitleCoordinate?, coordinateOverrideEnabled: Boolean,
    ): Placement {
        val sorted = positions.sorted()
        val initialAlignment = alignmentOverride ?: sorted.firstNotNullOfOrNull { position ->
            entries.getOrNull(position)?.text?.let(::alignmentFromText)
        }
        val initialCoordinate = coordinateOverride ?: sorted.firstNotNullOfOrNull { position ->
            entries.getOrNull(position)?.let {
                SubtitleCoordinateOps.fromExplicitEntry(it, format)
            }
        }
        val firstVttEntry = sorted.firstNotNullOfOrNull { position ->
            entries.getOrNull(position)
        }
        val vttCoordinateMode = if (format == SubtitleParser.SubtitleFormat.VTT) {
            val settings = firstVttEntry?.cueSettings.orEmpty()
            val hasPlacement = Regex("(?:^|\\s)(?:position|line):", RegexOption.IGNORE_CASE)
                .containsMatchIn(settings)
            if (!hasPlacement) {
                false
            } else {
                val standard = SubtitleCoordinateOps.defaultForAlignment(initialAlignment ?: 2)
                val exact = SubtitleCoordinateOps.fromVttSettings(settings)
                initialAlignment == null || exact == null ||
                    exact.xPercent != standard.xPercent || exact.yPercent != standard.yPercent
            }
        } else {
            false
        }
        val inferredCoordinateEnabled = coordinateOverrideEnabled || (
            vttCoordinateMode && alignmentOverride == null
        )
        return Placement(initialAlignment, initialCoordinate, inferredCoordinateEnabled)
    }

    private fun alignmentFromText(text: String): Int? = Regex("\\\\an([1-9])")
        .find(text)
        ?.groupValues
        ?.getOrNull(1)
        ?.toIntOrNull()

    fun fontNameFromText(text: String): String? {
        val match = Regex(
            "<font\\b[^>]*\\b(?:face|font-family)\\s*=\\s*(['\"])(.*?)\\1",
            RegexOption.IGNORE_CASE
        ).find(text) ?: return null
        return match.groupValues[2].trim().takeIf { it.isNotEmpty() }
    }
}
