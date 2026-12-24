package com.subtitleedit.util

import com.subtitleedit.model.SubtitleEntry
import com.subtitleedit.util.subtitle.LrcSubtitleFormatHandler
import com.subtitleedit.util.subtitle.LrcVariant
import com.subtitleedit.util.subtitle.SrtParseResult
import com.subtitleedit.util.subtitle.SrtSubtitleFormatHandler
import com.subtitleedit.util.subtitle.WebVttParseResult
import com.subtitleedit.util.subtitle.WebVttSubtitleFormatHandler
import com.subtitleedit.util.subtitle.WebVttTextFormatting
import com.subtitleedit.util.subtitle.isCanonicalCueTimeline
import com.subtitleedit.util.subtitle.toSubtitleLines
import java.util.Locale
import kotlin.math.roundToLong

/** Applies list edits to the current in-memory source without rebuilding the whole document. */
object SubtitleSourceSynchronizer {

    fun apply(
        content: String,
        format: SubtitleParser.SubtitleFormat,
        oldEntries: List<SubtitleEntry>,
        newEntries: List<SubtitleEntry>
    ): String {
        // stableId is an editor-only association and must not make an otherwise unchanged
        // source document get reserialized (especially important for preserving raw LRC layout).
        if (sameSerializedEntries(oldEntries, newEntries)) return content
        // Parser results are freshly allocated and therefore have fresh IDs. Associate them
        // with the caller's in-memory rows before applying structural edits, enabling raw cue
        // blocks to follow their stable subtitle identity across insertions/deletions.
        val associatedOldEntries = if (haveSameStableOrder(oldEntries, newEntries)) {
            oldEntries
        } else {
            val newIds = newEntries.mapTo(HashSet(newEntries.size)) { it.stableId }
            if (oldEntries.any { it.stableId in newIds }) oldEntries
            else SubtitleEntryOps.retainStableIds(newEntries, oldEntries)
        }
        return when (format) {
            SubtitleParser.SubtitleFormat.SRT ->
                patchSingleSrtCue(content, associatedOldEntries, newEntries)
                    ?: patchMultipleSrtCues(content, associatedOldEntries, newEntries)
                    ?: patchStructure(content, associatedOldEntries, newEntries, vtt = false)
                    ?: patchSrt(content, associatedOldEntries, newEntries)
            SubtitleParser.SubtitleFormat.VTT ->
                patchSingleVttCue(content, associatedOldEntries, newEntries)
                    ?: patchMultipleVttCues(content, associatedOldEntries, newEntries)
                    ?: patchStructure(content, associatedOldEntries, newEntries, vtt = true)
                    ?: patchVtt(content, associatedOldEntries, newEntries)
            SubtitleParser.SubtitleFormat.LRC ->
                patchSingleLrcText(content, associatedOldEntries, newEntries)
                    ?: patchMultipleLrcTexts(content, associatedOldEntries, newEntries)
                    ?: patchLrc(content, associatedOldEntries, newEntries)
            SubtitleParser.SubtitleFormat.TXT ->
                patchSingleTxtLine(content, associatedOldEntries, newEntries)
                    ?: patchMultipleTxtLines(content, associatedOldEntries, newEntries)
                    ?: content
            else -> content
        }
    }

    private fun patchSingleTxtLine(
        content: String,
        oldEntries: List<SubtitleEntry>,
        newEntries: List<SubtitleEntry>
    ): String? {
        val target = singleChangedEntry(oldEntries, newEntries) ?: return null
        val old = oldEntries[target.first]
        val new = newEntries[target.first]
        if (old.startTime != new.startTime || old.endTime != new.endTime) return null
        var cursor = 0
        var nonBlank = 0
        while (cursor <= content.length) {
            val lineEnd = content.indexOfAny(charArrayOf('\r', '\n'), cursor)
                .takeIf { it >= 0 } ?: content.length
            val line = content.substring(cursor, lineEnd)
            if (line.isNotBlank()) {
                if (nonBlank == target.first) {
                    // parseTXT trims physical lines. Verify the source row before replacing it;
                    // this keeps a stale/mismatched history snapshot from patching an unrelated
                    // non-empty line.
                    if (line.trim() != old.text.trim()) return null
                    return replaceContentRange(content, cursor, lineEnd, new.text)
                }
                nonBlank++
            }
            if (lineEnd >= content.length) break
            cursor = lineEnd + if (content[lineEnd] == '\r' && content.getOrNull(lineEnd + 1) == '\n') 2 else 1
        }
        return null
    }

    private fun patchMultipleTxtLines(
        content: String,
        oldEntries: List<SubtitleEntry>,
        newEntries: List<SubtitleEntry>
    ): String? {
        val changes = changedEntriesInStableOrder(oldEntries, newEntries) ?: return null
        if (changes.size < 2 || changes.any { (_, old, new) ->
                old.startTime != new.startTime || old.endTime != new.endTime
            }
        ) return null
        val byIndex = changes.associate { it.first to it.second }
        val replacements = ArrayList<RawReplacement>(changes.size)
        var cursor = 0
        var entryIndex = 0
        while (cursor <= content.length) {
            val lineEnd = content.indexOfAny(charArrayOf('\r', '\n'), cursor)
                .takeIf { it >= 0 } ?: content.length
            val line = content.substring(cursor, lineEnd)
            if (line.isNotBlank()) {
                val old = byIndex[entryIndex]
                if (old != null) {
                    val new = newEntries[entryIndex]
                    if (line.trim() != old.text.trim()) return null
                    replacements += RawReplacement(cursor, lineEnd, new.text)
                }
                entryIndex++
            }
            if (lineEnd >= content.length) break
            cursor = lineEnd + if (content[lineEnd] == '\r' && content.getOrNull(lineEnd + 1) == '\n') 2 else 1
        }
        return replacements.takeIf { it.size == changes.size }?.let { applyReplacements(content, it) }
    }

    private fun patchSingleLrcText(
        content: String,
        oldEntries: List<SubtitleEntry>,
        newEntries: List<SubtitleEntry>
    ): String? {
        val target = singleChangedEntry(oldEntries, newEntries) ?: return null
        val old = oldEntries[target.first]
        val new = newEntries[target.first]
        if (old.endTime != new.endTime ||
            old.endTimeModified != new.endTimeModified
        ) return null
        val metadata = detectLrcMetadata(content)
        val tagPattern = lrcTimeTagPattern
        var cursor = 0
        var entryIndex = 0
        while (cursor <= content.length) {
            val lineEnd = content.indexOfAny(charArrayOf('\r', '\n'), cursor)
                .takeIf { it >= 0 } ?: content.length
            val line = content.substring(cursor, lineEnd)
            val tags = tagPattern.findAll(line).toList()
            if (tags.isNotEmpty()) {
                if (tags.size != 1) return null
                if (entryIndex == target.first) {
                    val text = line.substring(tags.single().range.last + 1)
                    if (text.trimEnd() != old.text.trimEnd()) return null
                    val tag = if (old.startTime == new.startTime) tags.single().value
                        else formatLrcTag(new.startTime, metadata.variant, metadata.offsetMs)
                    val replacement = line.substring(0, tags.single().range.first) + tag +
                        LrcSubtitleFormatHandler.normalizeLrcText(new.text)
                    return replaceContentRange(content, cursor, lineEnd, replacement)
                }
                entryIndex += tags.size
            }
            if (lineEnd >= content.length) break
            cursor = lineEnd + if (content[lineEnd] == '\r' && content.getOrNull(lineEnd + 1) == '\n') 2 else 1
        }
        return null
    }

    private fun patchMultipleLrcTexts(
        content: String,
        oldEntries: List<SubtitleEntry>,
        newEntries: List<SubtitleEntry>
    ): String? {
        val changes = changedEntriesInStableOrder(oldEntries, newEntries) ?: return null
        if (changes.size < 2 || changes.any { (_, old, new) ->
                old.endTime != new.endTime ||
                    old.endTimeModified != new.endTimeModified
            }
        ) return null
        val metadata = detectLrcMetadata(content)
        val byIndex = changes.associate { it.first to it.second }
        val replacements = ArrayList<RawReplacement>(changes.size)
        val tagPattern = lrcTimeTagPattern
        var cursor = 0
        var entryIndex = 0
        while (cursor <= content.length) {
            val lineEnd = content.indexOfAny(charArrayOf('\r', '\n'), cursor)
                .takeIf { it >= 0 } ?: content.length
            val line = content.substring(cursor, lineEnd)
            val tagCount = tagPattern.findAll(line).count()
            if (tagCount > 0) {
                val changed = (entryIndex until entryIndex + tagCount).firstOrNull { it in byIndex }
                if (changed != null) {
                    if (tagCount != 1) return null
                    val tag = tagPattern.find(line) ?: return null
                    val old = byIndex.getValue(changed)
                    val new = newEntries[changed]
                    val text = line.substring(tag.range.last + 1)
                    if (text.trimEnd() != old.text.trimEnd()) return null
                    val updatedTag = if (old.startTime == new.startTime) tag.value
                        else formatLrcTag(new.startTime, metadata.variant, metadata.offsetMs)
                    val replacement = line.substring(0, tag.range.first) + updatedTag +
                        LrcSubtitleFormatHandler.normalizeLrcText(new.text)
                    replacements += RawReplacement(cursor, lineEnd, replacement)
                }
                entryIndex += tagCount
            }
            if (lineEnd >= content.length) break
            cursor = lineEnd + if (content[lineEnd] == '\r' && content.getOrNull(lineEnd + 1) == '\n') 2 else 1
        }
        return replacements.takeIf { it.size == changes.size }?.let { applyReplacements(content, it) }
    }

    /** Patch one SRT cue by scanning cue boundaries, without parsing or splitting the document. */
    private fun patchSingleSrtCue(
        content: String,
        oldEntries: List<SubtitleEntry>,
        newEntries: List<SubtitleEntry>
    ): String? {
        val target = singleChangedEntry(oldEntries, newEntries) ?: return null
        val old = oldEntries[target.first]
        val new = newEntries[target.first]
        val textChanged = old.text != new.text
        val timingChanged = old.startTime != new.startTime || old.endTime != new.endTime ||
            old.endTimeModified != new.endTimeModified
        if ((!textChanged && !timingChanged) || old.index != new.index ||
            old.cueIdentifier != new.cueIdentifier || old.cueSettings != new.cueSettings
        ) return null
        val span = findCueSpan(content, target.first, vtt = false) ?: return null
        val patched = patchSrtBlock(content.substring(span.start, span.endExclusive), old, new) ?: return null
        return replaceContentRange(content, span.start, span.endExclusive, patched)
    }

    private fun patchSrtBlock(raw: String, old: SubtitleEntry, new: SubtitleEntry): String? {
        val timingChanged = old.startTime != new.startTime || old.endTime != new.endTime ||
            old.endTimeModified != new.endTimeModified
        val block = splitLines(raw)
        val timelineOffset = block.indexOfFirst { SrtSubtitleFormatHandler.parseTimeLine(it.text) != null }
        if (timelineOffset < 0) return null
        val rawTimeline = SrtSubtitleFormatHandler.parseTimeLine(block[timelineOffset].text) ?: return null
        if (rawTimeline.isFrameCandidate) {
            if (timingChanged) return null
        } else if (rawTimeline.startTime != old.startTime || rawTimeline.endTime != old.endTime) {
            return null
        }
        if (block.count { SrtSubtitleFormatHandler.parseTimeLine(it.text) != null } != 1) return null
        val originalBody = block.drop(timelineOffset + 1).takeLastWhile { it.text.isBlank() }
        val body = block.drop(timelineOffset + 1).dropLast(originalBody.size)
            .joinToString("\n") { it.text }
        if (body.trimEnd() != old.text.trimEnd()) return null
        return patchSrtCue(block, timelineOffset, old, new)
    }

    /**
     * An editor session can identify a single changed cue without diffing either list. Retain
     * only primitive offsets and a weak identity of the exact source they describe. Any other
     * source installation (including undo, paste or a source edit) invalidates the offsets.
     */
    internal class SrtIndex {
        private var source = java.lang.ref.WeakReference<String>(null)
        private var offsets = IntArray(0)
        private var lines = IntArray(0)

        data class Patch(
            val content: String, val offset: Int, val line: Int,
            val originalBlock: String, val updatedBlock: String
        )

        /** Building an index on a worker is safe before it is handed to the edit session. */
        fun prepare(content: String, count: Int): Boolean {
            if (source.get() === content && offsets.size == count + 1) return true
            source.clear()
            offsets = IntArray(count + 1)
            lines = IntArray(count)
            var line = 0
            var cursor = 0
            val scan = scanCueSpans(content, null, vtt = false) { index, span ->
                if (index >= count || span.start < cursor || span.endExclusive < span.start) return false
                offsets[index] = span.start
                line += lineBreaks(content, cursor, span.start)
                lines[index] = line
                cursor = span.start
            }
            if (scan.cueCount != count) return false
            offsets[count] = content.length
            source = java.lang.ref.WeakReference(content)
            return true
        }

        fun patch(
            content: String, count: Int, position: Int, old: SubtitleEntry, new: SubtitleEntry
        ): Patch? {
            if (position !in 0 until count || old.stableId != new.stableId || old.index != new.index ||
                old.cueIdentifier != new.cueIdentifier || old.cueSettings != new.cueSettings
            ) return null
            if (!prepare(content, count)) return null
            val start = offsets[position]
            val end = offsets[position + 1]
            val raw = content.substring(start, end)
            val replacement = patchSrtBlock(raw, old, new) ?: return null
            val result = replaceContentRange(content, start, end, replacement)
            val delta = replacement.length - raw.length
            val lineDelta = lineBreaks(replacement) - lineBreaks(raw)
            // A timeline embedded in new text or an ambiguous numeric prefix can change
            // the next scan's cue boundaries. Re-scan on the next edit in either case.
            if (new.text != old.text && ('>' in new.text ||
                    new.text.trimEnd().substringAfterLast('\n').substringAfterLast('\r')
                        .trimStart('\uFEFF').trim().toIntOrNull() != null)) {
                source.clear()
            } else {
                if (delta != 0) for (i in position + 1..count) offsets[i] += delta
                if (lineDelta != 0) for (i in position + 1 until count) lines[i] += lineDelta
                source = java.lang.ref.WeakReference(result)
            }
            return Patch(result, start, lines[position], raw, replacement)
        }

        private fun lineBreaks(text: String, start: Int = 0, end: Int = text.length): Int {
            var line = 0
            var cursor = start
            while (cursor < end) {
                when (text[cursor++]) {
                    '\r' -> {
                        if (cursor < end && text[cursor] == '\n') cursor++
                        line++
                    }
                    '\n', '\u0085', '\u2028', '\u2029' -> line++
                }
            }
            return line
        }
    }

    /** Patch multiple ordinary SRT cues by reparsing only the changed cue blocks. */
    private fun patchMultipleSrtCues(
        content: String,
        oldEntries: List<SubtitleEntry>,
        newEntries: List<SubtitleEntry>
    ): String? {
        val changes = changedEntriesInStableOrder(oldEntries, newEntries) ?: return null
        if (changes.size < 2 || changes.any { (_, old, new) ->
                old.index != new.index || old.cueIdentifier != new.cueIdentifier ||
                    old.cueSettings != new.cueSettings
            }
        ) return null
        val spans = findCueSpans(content, changes.mapTo(HashSet(changes.size)) { it.first }, vtt = false)
        if (spans.size != changes.size) return null
        val replacements = ArrayList<RawReplacement>(changes.size)
        for ((entryIndex, old, new) in changes) {
            val span = spans[entryIndex] ?: return null
            val patched = patchSrtBlock(content.substring(span.start, span.endExclusive), old, new) ?: return null
            replacements += RawReplacement(span.start, span.endExclusive, patched)
        }
        return applyReplacements(content, replacements)
    }

    /** The editor knows the unchanged runs. Other callers may supply an unrelated parse or a reorder. */
    internal fun applySplices(
        content: String,
        format: SubtitleParser.SubtitleFormat,
        oldEntries: List<SubtitleEntry>,
        newEntries: List<SubtitleEntry>,
        splices: List<SubtitleSplice>
    ): String {
        val vtt = format == SubtitleParser.SubtitleFormat.VTT
        if (splices.isEmpty() || (!vtt && format != SubtitleParser.SubtitleFormat.SRT) ||
            splices.sumOf { it.removed } == oldEntries.size
        ) return apply(content, format, oldEntries, newEntries)

        if (sameSerializedEntries(oldEntries, newEntries)) return content
        return patchStructure(content, oldEntries, newEntries, vtt, splices)
            ?: if (vtt) patchVtt(content, oldEntries, newEntries) else patchSrt(content, oldEntries, newEntries)
    }

    /** Only callers without edit ranges need to discover common IDs. Never infer a move as a delete + insert. */
    private fun inferSplices(old: List<SubtitleEntry>, new: List<SubtitleEntry>): List<SubtitleSplice>? {
        if (haveSameStableOrder(old, new)) return null
        val oldIds = old.mapTo(hashSetOf()) { it.stableId }
        val newIds = new.mapTo(hashSetOf()) { it.stableId }
        if (oldIds.size != old.size || newIds.size != new.size) return null
        val splices = mutableListOf<SubtitleSplice>()
        var i = 0
        var j = 0
        while (i < old.size || j < new.size) {
            val oldStart = i
            val newStart = j
            while (i < old.size && old[i].stableId !in newIds) i++
            while (j < new.size && new[j].stableId !in oldIds) j++
            if (i != oldStart || j != newStart) splices += SubtitleSplice(oldStart, i - oldStart, newStart, j - newStart)
            if (i == old.size && j == new.size) break
            if (i == old.size || j == new.size || old[i].stableId != new[j].stableId) return null
            i++
            j++
        }
        return splices
    }

    /** Stream raw cues in order. The output is discarded if any source guard fails. */
    private fun patchStructure(
        content: String,
        oldEntries: List<SubtitleEntry>,
        newEntries: List<SubtitleEntry>,
        vtt: Boolean,
        knownSplices: List<SubtitleSplice>? = null
    ): String? {
        val splices = knownSplices ?: inferSplices(oldEntries, newEntries) ?: return null
        if (vtt && content.contains("X-TIMESTAMP-MAP", ignoreCase = true)) return null
        val ending = preferredEndingFromContent(content)
        val output = StringBuilder(content.length + 64)
        var cursor = 0
        var next = 0
        var newIndex = 0
        fun appendInsertions(end: Int) {
            while (newIndex < end) {
                val row = newEntries[newIndex++]
                output.append(if (vtt) appendVttCue(row, ending) else appendSrtCue(row, ending))
            }
        }
        val scan = scanCueSpans(content, targetIndices = null, vtt) { oldIndex, span ->
            val old = oldEntries.getOrNull(oldIndex) ?: return null
            output.append(content, cursor, span.start)
            cursor = span.endExclusive
            // Insert at the next surviving cue, after any intervening NOTE/STYLE blocks.
            val splice = splices.getOrNull(next)
            if (splice != null && oldIndex == splice.oldEnd) {
                appendInsertions(splice.newEnd)
                next++
            }
            val removed = splice != null && oldIndex in splice.oldStart until splice.oldEnd
            val new = if (removed) null else newEntries.getOrNull(newIndex++) ?: return null
            if (new != null && new.stableId != old.stableId) return null
            if (new != null && sameCueFields(old, new)) {
                if (vtt || new.index == old.index) {
                    output.append(content, span.start, span.endExclusive)
                } else {
                    if (!srtBodyMatches(content, span, old)) return null
                    output.appendRenumberedSrtCue(content, span, new.index)
                }
            } else {
                // Deleted blocks need the same validation: never discard a footer as cue text.
                val block = splitLines(content.substring(span.start, span.endExclusive))
                val timeline = block.indexOfFirst { isParsedTimeline(it.text, vtt) }
                if (timeline < 0 || block.count { isParsedTimeline(it.text, vtt) } != 1) return null
                if (vtt) {
                    if (!vttBodyMatches(block, timeline, old)) return null
                    if (new != null) output.append(patchVttCue(block, timeline, old, new))
                } else {
                    if (!srtBodyMatches(block, timeline, old)) return null
                    if (new != null) output.append(patchSrtCue(block, timeline, old, new))
                }
            }
        }
        if (scan.cueCount != oldEntries.size || scan.hasFrameTiming) return null
        if (vtt && oldEntries.isNotEmpty() && newIndex < newEntries.size &&
            content.substring(cursor).any { !it.isWhitespace() }
        ) return null
        output.append(content, cursor, content.length)
        if (newIndex < newEntries.size) {
            if (output.isNotEmpty() && !output.endsWith("\n")) output.append(ending)
            appendInsertions(newEntries.size)
        }
        return output.toString()
    }

    private fun patchSingleVttCue(
        content: String,
        oldEntries: List<SubtitleEntry>,
        newEntries: List<SubtitleEntry>
    ): String? {
        val target = singleChangedEntry(oldEntries, newEntries) ?: return null
        val old = oldEntries[target.first]
        val new = newEntries[target.first]
        val textChanged = old.text != new.text
        val timingChanged = old.startTime != new.startTime || old.endTime != new.endTime ||
            old.endTimeModified != new.endTimeModified
        if ((!textChanged && !timingChanged) || old.index != new.index ||
            old.cueIdentifier != new.cueIdentifier || old.cueSettings != new.cueSettings
        ) return null
        if (content.lineSequence().any { it.contains("X-TIMESTAMP-MAP", ignoreCase = true) }) return null
        if (countCueTimelines(content, vtt = true) != oldEntries.size) return null
        val span = findCueSpan(content, target.first, vtt = true) ?: return null
        val block = splitLines(content.substring(span.start, span.endExclusive))
        val timelineOffset = block.indexOfFirst { WebVttSubtitleFormatHandler.parseTimeLine(it.text) != null }
        if (timelineOffset < 0) return null
        if (block.count { WebVttSubtitleFormatHandler.parseTimeLine(it.text) != null } != 1) return null
        val rawTimeline = WebVttSubtitleFormatHandler.parseTimeLine(block[timelineOffset].text) ?: return null
        if (rawTimeline.startTime != old.startTime || rawTimeline.endTime != old.endTime) return null
        val trailing = block.drop(timelineOffset + 1).takeLastWhile { it.text.isBlank() }
        val body = block.drop(timelineOffset + 1).dropLast(trailing.size)
            .joinToString("\n") { it.text }
        val expectedBody = WebVttTextFormatting.writeText(old.text).replace("\r\n", "\n").trimEnd()
        if (body.trimEnd() != expectedBody) return null
        val patched = patchVttCue(block, timelineOffset, old, new)
        return replaceContentRange(content, span.start, span.endExclusive, patched)
    }

    /** Patch several ordinary VTT cues locally; special sections/maps remain on the safe path. */
    private fun patchMultipleVttCues(
        content: String,
        oldEntries: List<SubtitleEntry>,
        newEntries: List<SubtitleEntry>
    ): String? {
        val changes = changedEntriesInStableOrder(oldEntries, newEntries) ?: return null
        if (changes.size < 2 ||
            content.lineSequence().any { it.contains("X-TIMESTAMP-MAP", ignoreCase = true) } ||
            countCueTimelines(content, vtt = true) != oldEntries.size
        ) return null
        val spans = findCueSpans(content, changes.mapTo(HashSet(changes.size)) { it.first }, vtt = true)
        if (spans.size != changes.size) return null
        val replacements = ArrayList<RawReplacement>(changes.size)
        for ((entryIndex, old, new) in changes) {
            val span = spans[entryIndex] ?: return null
            val block = splitLines(content.substring(span.start, span.endExclusive))
            val timelineOffset = block.indexOfFirst { WebVttSubtitleFormatHandler.parseTimeLine(it.text) != null }
            if (timelineOffset < 0 ||
                block.count { WebVttSubtitleFormatHandler.parseTimeLine(it.text) != null } != 1
            ) return null
            val rawTimeline = WebVttSubtitleFormatHandler.parseTimeLine(block[timelineOffset].text) ?: return null
            if (rawTimeline.startTime != old.startTime || rawTimeline.endTime != old.endTime) return null
            val trailing = block.drop(timelineOffset + 1).takeLastWhile { it.text.isBlank() }
            val body = block.drop(timelineOffset + 1).dropLast(trailing.size)
                .joinToString("\n") { it.text }
            val expectedBody = WebVttTextFormatting.writeText(old.text).replace("\r\n", "\n").trimEnd()
            if (body.trimEnd() != expectedBody) return null
            replacements += RawReplacement(
                span.start,
                span.endExclusive,
                patchVttCue(block, timelineOffset, old, new)
            )
        }
        return applyReplacements(content, replacements)
    }

    private fun countCueTimelines(content: String, vtt: Boolean): Int {
        var cursor = 0
        var count = 0
        while (cursor <= content.length) {
            val lineEnd = content.indexOfAny(charArrayOf('\r', '\n'), cursor)
                .takeIf { it >= 0 } ?: content.length
            val line = content.substring(cursor, lineEnd)
            if (isCueTimeline(line, vtt)) count++
            if (lineEnd >= content.length) break
            cursor = lineEnd + if (content[lineEnd] == '\r' && content.getOrNull(lineEnd + 1) == '\n') 2 else 1
        }
        return count
    }

    private fun singleChangedEntry(
        oldEntries: List<SubtitleEntry>,
        newEntries: List<SubtitleEntry>
    ): Pair<Int, Unit>? {
        if (oldEntries.size != newEntries.size || oldEntries.isEmpty()) return null
        var changedIndex = -1
        for (index in oldEntries.indices) {
            if (oldEntries[index].stableId != newEntries[index].stableId) {
                return null
            }
            if (oldEntries[index] != newEntries[index]) {
                if (changedIndex >= 0) return null
                changedIndex = index
            }
        }
        return changedIndex.takeIf { it >= 0 }?.let { it to Unit }
    }

    private data class RawCueSpan(
        val start: Int,
        val endExclusive: Int,
        val timelineStart: Int = -1,
        val bodyStart: Int = -1
    )

    private data class RawCueScan(val cueCount: Int, val hasFrameTiming: Boolean)

    private data class RawReplacement(val start: Int, val endExclusive: Int, val text: String)

    private fun changedEntriesInStableOrder(
        oldEntries: List<SubtitleEntry>,
        newEntries: List<SubtitleEntry>
    ): List<Triple<Int, SubtitleEntry, SubtitleEntry>>? {
        if (!haveSameStableOrder(oldEntries, newEntries)) return null
        val changes = ArrayList<Triple<Int, SubtitleEntry, SubtitleEntry>>()
        for (index in oldEntries.indices) {
            val old = oldEntries[index]
            val new = newEntries[index]
            if (old != new) changes += Triple(index, old, new)
        }
        return changes.takeIf { it.isNotEmpty() }
    }

    private fun applyReplacements(content: String, replacements: List<RawReplacement>): String {
        if (replacements.isEmpty()) return content
        val sorted = replacements.sortedBy { it.start }
        val capacity = content.length + sorted.sumOf { it.text.length - (it.endExclusive - it.start) }
        return buildString(capacity.coerceAtLeast(0)) {
            var cursor = 0
            sorted.forEach { replacement ->
                if (replacement.start < cursor || replacement.endExclusive < replacement.start) return@forEach
                append(content, cursor, replacement.start)
                append(replacement.text)
                cursor = replacement.endExclusive
            }
            append(content, cursor, content.length)
        }
    }

    private fun findCueSpans(
        content: String,
        targetIndices: Set<Int>,
        vtt: Boolean
    ): Map<Int, RawCueSpan> {
        if (targetIndices.isEmpty()) return emptyMap()
        val spans = HashMap<Int, RawCueSpan>(targetIndices.size)
        scanCueSpans(content, targetIndices, vtt) { index, span -> spans[index] = span }
        return spans
    }

    private inline fun scanCueSpans(
        content: String,
        targetIndices: Set<Int>?,
        vtt: Boolean,
        visit: (Int, RawCueSpan) -> Unit
    ): RawCueScan {
        var cursor = 0
        var cueIndex = 0
        var activeIndex = -1
        var activeStart = -1
        var activeTimelineStart = -1
        var activeBodyStart = -1
        var hasFrameTiming = false
        var candidatePrefixStart = -1
        var blankSinceTimeline = true
        while (cursor <= content.length) {
            // Common SRT rows can be classified in place. Only unusual timestamps,
            // non-canonical numbers and WebVTT prefix lines need a String.
            var lineEnd = cursor
            var hasArrow = false
            while (lineEnd < content.length) {
                val ch = content[lineEnd]
                if (ch == '\r' || ch == '\n') break
                if (ch == '>') hasArrow = true
                lineEnd++
            }
            val canonical = hasArrow && isCanonicalCueTimeline(content, vtt, cursor, lineEnd)
            val line = if (canonical || (!vtt && !hasArrow)) null else content.substring(cursor, lineEnd)
            val srtTimeline = if (!vtt && line != null) SrtSubtitleFormatHandler.parseTimeLine(line) else null
            val timeline = canonical || srtTimeline != null || (vtt && line != null && isCueTimeline(line, true))
            if (srtTimeline?.isFrameCandidate == true) hasFrameTiming = true
            val trimmed = if (vtt && line != null) line.trimStart('\uFEFF').trim() else ""
            if (vtt && activeIndex >= 0 &&
                (trimmed == "NOTE" || trimmed.startsWith("NOTE ") ||
                    trimmed == "STYLE" || trimmed.startsWith("STYLE ") ||
                    trimmed == "REGION" || trimmed.startsWith("REGION "))
            ) {
                visit(activeIndex, RawCueSpan(activeStart, cursor, activeTimelineStart, activeBodyStart))
                activeIndex = -1
                activeStart = -1
            }
            if (timeline) {
                val start = if (candidatePrefixStart >= 0) candidatePrefixStart else cursor
                if (activeIndex >= 0) visit(activeIndex, RawCueSpan(activeStart, start, activeTimelineStart, activeBodyStart))
                activeIndex = if (targetIndices == null || cueIndex in targetIndices) cueIndex else -1
                activeStart = start
                activeTimelineStart = cursor
                activeBodyStart = lineEnd + when {
                    lineEnd >= content.length -> 0
                    content[lineEnd] == '\r' && content.getOrNull(lineEnd + 1) == '\n' -> 2
                    else -> 1
                }
                cueIndex++
                candidatePrefixStart = -1
                blankSinceTimeline = false
            } else if (cursor == lineEnd || (content[cursor].isWhitespace() && content.substring(cursor, lineEnd).isBlank())) {
                blankSinceTimeline = true
            } else if (!vtt && isSequenceNumber(content, cursor, lineEnd)) {
                candidatePrefixStart = cursor
                blankSinceTimeline = false
            } else if (vtt && blankSinceTimeline && !trimmed.equals("WEBVTT", ignoreCase = true) &&
                !trimmed.startsWith("X-TIMESTAMP-MAP", ignoreCase = true) &&
                trimmed != "NOTE" && !trimmed.startsWith("NOTE ") &&
                trimmed != "STYLE" && !trimmed.startsWith("STYLE ") &&
                trimmed != "REGION" && !trimmed.startsWith("REGION ")
            ) {
                candidatePrefixStart = cursor
                blankSinceTimeline = false
            } else {
                if (!vtt) candidatePrefixStart = -1
                blankSinceTimeline = false
            }
            if (lineEnd >= content.length) break
            cursor = lineEnd + if (content[lineEnd] == '\r' && content.getOrNull(lineEnd + 1) == '\n') 2 else 1
        }
        if (activeIndex >= 0) visit(activeIndex, RawCueSpan(activeStart, content.length, activeTimelineStart, activeBodyStart))
        return RawCueScan(cueIndex, hasFrameTiming)
    }

    private fun isSequenceNumber(content: String, start: Int, end: Int): Boolean {
        val first = content[start]
        if (first in '0'..'9' && end - start <= 9) {
            var next = start + 1
            while (next < end && content[next] in '0'..'9') next++
            if (next == end) return true
        }
        if (!first.isDigit() && first != '+' && first != '-' && first != '\uFEFF' && !first.isWhitespace()) return false
        return content.substring(start, end).trimStart('\uFEFF').trim().toIntOrNull() != null
    }

    private fun findCueSpan(content: String, targetIndex: Int, vtt: Boolean): RawCueSpan? {
        var cursor = 0
        var cueIndex = 0
        var activeStart = -1
        var candidatePrefixStart = -1
        var blankSinceTimeline = true
        while (cursor <= content.length) {
            val lineEnd = content.indexOfAny(charArrayOf('\r', '\n'), cursor)
                .takeIf { it >= 0 } ?: content.length
            val line = content.substring(cursor, lineEnd)
            val timeline = isCueTimeline(line, vtt)
            val trimmed = line.trimStart('\uFEFF').trim()
            if (vtt && activeStart >= 0 && cueIndex > targetIndex &&
                (trimmed == "NOTE" || trimmed.startsWith("NOTE ") ||
                    trimmed == "STYLE" || trimmed.startsWith("STYLE ") ||
                    trimmed == "REGION" || trimmed.startsWith("REGION "))
            ) return RawCueSpan(activeStart, cursor)
            if (timeline) {
                val candidateStart = candidatePrefixStart.takeIf { it >= 0 } ?: cursor
                if (cueIndex == targetIndex) activeStart = candidateStart
                else if (cueIndex > targetIndex && activeStart >= 0) {
                    return RawCueSpan(activeStart, candidateStart)
                }
                cueIndex++
                candidatePrefixStart = -1
                blankSinceTimeline = false
            } else if (line.isBlank()) {
                blankSinceTimeline = true
            } else if (!vtt && trimmed.toIntOrNull() != null) {
                candidatePrefixStart = cursor
                blankSinceTimeline = false
            } else if (vtt && blankSinceTimeline && !trimmed.equals("WEBVTT", ignoreCase = true) &&
                !trimmed.startsWith("X-TIMESTAMP-MAP", ignoreCase = true) &&
                trimmed != "NOTE" && !trimmed.startsWith("NOTE ") &&
                trimmed != "STYLE" && !trimmed.startsWith("STYLE ") &&
                trimmed != "REGION" && !trimmed.startsWith("REGION ")
            ) {
                candidatePrefixStart = cursor
                blankSinceTimeline = false
            } else {
                // A numeric SRT line may be a sequence number immediately before a timeline;
                // clear it once another body line follows so numeric subtitle text is not reused
                // as a later cue prefix.
                if (!vtt) candidatePrefixStart = -1
                blankSinceTimeline = false
            }
            if (lineEnd >= content.length) break
            cursor = lineEnd + if (content[lineEnd] == '\r' && content.getOrNull(lineEnd + 1) == '\n') 2 else 1
        }
        return activeStart.takeIf { it >= 0 }?.let { RawCueSpan(it, content.length) }
    }

    private fun sameSerializedEntries(
        oldEntries: List<SubtitleEntry>,
        newEntries: List<SubtitleEntry>
    ): Boolean {
        if (oldEntries.size != newEntries.size) return false
        for (index in oldEntries.indices) {
            if (!sameSerializedEntry(oldEntries[index], newEntries[index])) return false
        }
        return true
    }

    private fun isCueTimeline(line: String, vtt: Boolean): Boolean =
        isCanonicalCueTimeline(line, vtt) || ('>' in line && isParsedTimeline(line, vtt))

    private fun isParsedTimeline(line: String, vtt: Boolean): Boolean =
        if (vtt) WebVttSubtitleFormatHandler.parseTimeLine(line) != null
        else SrtSubtitleFormatHandler.parseTimeLine(line) != null

    private fun sameSerializedEntry(old: SubtitleEntry, new: SubtitleEntry): Boolean =
        old.index == new.index && sameCueFields(old, new)

    private fun sameCueFields(old: SubtitleEntry, new: SubtitleEntry): Boolean =
        old.startTime == new.startTime &&
            old.endTime == new.endTime &&
            old.text == new.text &&
            old.endTimeModified == new.endTimeModified &&
            old.cueIdentifier == new.cueIdentifier &&
            old.cueSettings == new.cueSettings

    /** Compare normalized cue text in place, without allocating split-line/body lists. */
    private fun srtBodyMatches(content: String, span: RawCueSpan, entry: SubtitleEntry): Boolean {
        if (span.bodyStart < 0 || span.bodyStart > span.endExclusive) return false
        var end = span.endExclusive
        while (end > span.bodyStart && content[end - 1].isWhitespace()) end--
        var expectedEnd = entry.text.length
        while (expectedEnd > 0 && entry.text[expectedEnd - 1].isWhitespace()) expectedEnd--
        var cursor = span.bodyStart
        var expected = 0
        while (cursor < end && expected < expectedEnd) {
            var char = content[cursor++]
            if (char == '\r') {
                if (cursor < end && content[cursor] == '\n') cursor++
                char = '\n'
            }
            if (char != entry.text[expected++]) return false
        }
        return cursor == end && expected == expectedEnd
    }

    private fun StringBuilder.appendRenumberedSrtCue(content: String, span: RawCueSpan, index: Int) {
        if (span.start >= span.timelineStart) {
            append(content, span.start, span.endExclusive)
            return
        }
        var digitEnd = span.start
        while (digitEnd < span.timelineStart && content[digitEnd] in '0'..'9') digitEnd++
        if (digitEnd > span.start && digitEnd < span.timelineStart &&
            (content[digitEnd] == '\r' || content[digitEnd] == '\n')
        ) {
            append(index).append(content, digitEnd, span.endExclusive)
            return
        }
        val lineEnd = content.indexOfAny(charArrayOf('\r', '\n'), span.start)
            .takeIf { it in span.start until span.timelineStart } ?: span.timelineStart
        val number = content.substring(span.start, lineEnd)
        if (number.trimStart('\uFEFF').trim().toIntOrNull() == null) {
            append(content, span.start, span.endExclusive)
            return
        }
        append(replaceSrtSequenceNumber(number, index))
        append(content, lineEnd, span.endExclusive)
    }

    private fun srtBodyMatches(block: List<RawLine>, timelineOffset: Int, entry: SubtitleEntry): Boolean {
        val trailing = block.drop(timelineOffset + 1).takeLastWhile { it.text.isBlank() }
        val body = block.drop(timelineOffset + 1).dropLast(trailing.size)
            .joinToString("\n") { it.text }
        return body.trimEnd() == entry.text.trimEnd()
    }

    private fun vttBodyMatches(block: List<RawLine>, timelineOffset: Int, entry: SubtitleEntry): Boolean {
        val trailing = block.drop(timelineOffset + 1).takeLastWhile { it.text.isBlank() }
        val body = block.drop(timelineOffset + 1).dropLast(trailing.size)
            .joinToString("\n") { it.text }
        val expected = WebVttTextFormatting.writeText(entry.text).replace("\r\n", "\n").trimEnd()
        return body.trimEnd() == expected
    }

    private fun preferredEndingFromContent(content: String): String {
        var index = 0
        while (index < content.length && content[index] != '\r' && content[index] != '\n') index++
        if (index >= content.length) return "\n"
        return if (content[index] == '\r' && content.getOrNull(index + 1) == '\n') "\r\n"
        else content[index].toString()
    }

    private fun haveSameStableOrder(
        oldEntries: List<SubtitleEntry>,
        newEntries: List<SubtitleEntry>
    ): Boolean {
        if (oldEntries.size != newEntries.size) return false
        for (index in oldEntries.indices) {
            if (oldEntries[index].stableId != newEntries[index].stableId) return false
        }
        return true
    }

    /** Build the new immutable source with one destination buffer and no intermediate substrings. */
    private fun replaceContentRange(
        content: String,
        start: Int,
        endExclusive: Int,
        replacement: String
    ): String {
        val safeStart = start.coerceIn(0, content.length)
        val safeEnd = endExclusive.coerceIn(safeStart, content.length)
        return buildString(content.length - (safeEnd - safeStart) + replacement.length) {
            append(content, 0, safeStart)
            append(replacement)
            append(content, safeEnd, content.length)
        }
    }

    private data class RawLine(val text: String, val ending: String) {
        val serialized: String get() = text + ending
    }

    private data class CueSpan(val start: Int, val endExclusive: Int, val timeLine: Int)

    private data class LrcCue(
        val lineIndex: Int,
        val tags: List<MatchResult>,
        val entryStart: Int,
        var terminatorLineIndex: Int? = null
    )

    private data class LrcMetadata(val variant: LrcVariant, val offsetMs: Long)

    private fun patchSrt(
        content: String,
        oldEntries: List<SubtitleEntry>,
        newEntries: List<SubtitleEntry>
    ): String {
        val parsed = SrtSubtitleFormatHandler.parse(content.toSubtitleLines())
        fun patchSource(source: String, sourceParsed: SrtParseResult): String {
            val lines = splitLines(source)
            val spans = sourceParsed.cues.map { cue ->
                var end = cue.endExclusive.coerceAtMost(lines.size)
                while (end < lines.size && lines[end].text.isBlank()) end++
                CueSpan(cue.numberLineIndex ?: cue.timeLineIndex, end, cue.timeLineIndex)
            }
            return patchCueSpans(
                source, lines, spans, oldEntries, newEntries, ::patchSrtCue, ::appendSrtCue
            )
        }
        val updated = patchSource(content, parsed)
        val updatedParsed = SrtSubtitleFormatHandler.parse(updated.toSubtitleLines())
        if (parsed.usesFrameTiming == updatedParsed.usesFrameTiming || newEntries.isEmpty()) return updated

        // Frame interpretation is a whole-file decision. Inserting a millisecond
        // cue or removing the last such cue must not reinterpret untouched rows.
        val lines = splitLines(content).toMutableList()
        parsed.cues.zip(parsed.document.entries).forEach { (cue, entry) ->
            val line = lines[cue.timeLineIndex]
            lines[cue.timeLineIndex] = line.copy(
                text = SrtSubtitleFormatHandler.rewriteTimeLine(line.text, entry.startTime, entry.endTime)
                    ?: "${TimeUtils.formatSRT(entry.startTime)} --> ${TimeUtils.formatSRT(entry.endTime)}"
            )
        }
        val canonicalTimes = lines.joinToString("") { it.serialized }
        return patchSource(canonicalTimes, SrtSubtitleFormatHandler.parse(canonicalTimes.toSubtitleLines()))
    }

    private fun patchVtt(
        content: String,
        oldEntries: List<SubtitleEntry>,
        newEntries: List<SubtitleEntry>
    ): String {
        val parsed = WebVttSubtitleFormatHandler.parse(content.toSubtitleLines())
        if (parsed.hasTextTransformations || parsed.cues.any { it.size != 1 } ||
            parsed.cues.size != parsed.rawCues.size || parsed.cues.size != oldEntries.size
        ) {
            return rebuildVttCues(content, parsed, newEntries)
        }

        fun patchSource(source: String, sourceParsed: WebVttParseResult): String {
            val lines = splitLines(source)
            val locations = sourceParsed.cues.map { it.single() }
            val spans = locations.map { cue ->
                var end = cue.endExclusive.coerceAtMost(lines.size)
                while (end < lines.size && lines[end].text.isBlank()) end++
                CueSpan(cue.identifierLineIndex ?: cue.timeLineIndex, end, cue.timeLineIndex)
            }
            val offsetByInsertionLine = spans.zip(locations)
                .associate { (span, cue) -> span.start to cue.timestampOffsetMs }
            return patchCueSpans(
                source, lines, spans, oldEntries, newEntries, ::patchVttCue, ::appendVttCue,
                appendAt = { entry, ending, lineIndex ->
                    val offset = offsetByInsertionLine[lineIndex] ?: sourceParsed.finalTimestampOffsetMs
                    val previousLine = lines.getOrNull(lineIndex - 1)
                    val separator = if (previousLine != null && previousLine.text.isNotBlank()) {
                        if (previousLine.ending.isEmpty()) ending + ending else ending
                    } else ""
                    separator + appendVttCue(
                        entry.copy(startTime = entry.startTime - offset, endTime = entry.endTime - offset),
                        ending
                    )
                }
            )
        }

        val oldIndexById = oldEntries.mapIndexed { index, entry -> entry.stableId to index }.toMap()
        var followingOldIndex: Int? = null
        val requiresAbsoluteTimes = newEntries.asReversed().any { entry ->
            val oldIndex = oldIndexById[entry.stableId]
            val offset = when {
                oldIndex != null -> parsed.cues[oldIndex].single().timestampOffsetMs
                followingOldIndex != null -> parsed.cues[followingOldIndex].single().timestampOffsetMs
                else -> parsed.finalTimestampOffsetMs
            }
            if (oldIndex != null) followingOldIndex = oldIndex
            offset > 0L && (entry.startTime < offset || entry.endTime < offset)
        }
        if (!requiresAbsoluteTimes) return patchSource(content, parsed)

        // Move edits before a map's local origin to absolute media time.
        val absoluteSource = removeVttTimestampMaps(content, parsed)
        return patchSource(absoluteSource, WebVttSubtitleFormatHandler.parse(absoluteSource.toSubtitleLines()))
    }

    private fun removeVttTimestampMaps(content: String, parsed: WebVttParseResult): String {
        val lines = splitLines(content)
        val cueByTimeLine = parsed.rawCues.associateBy { it.timeLineIndex }
        val mapLines = parsed.timestampMapLineIndices.toHashSet()
        return buildString(content.length) {
            lines.forEachIndexed { lineIndex, line ->
                if (lineIndex in mapLines) return@forEachIndexed
                val cue = cueByTimeLine[lineIndex]
                val times = cue?.let { WebVttSubtitleFormatHandler.parseTimeLine(line.text) }
                append(if (cue != null && times != null && cue.timestampOffsetMs != 0L) {
                    WebVttSubtitleFormatHandler.rewriteTimeLine(
                        line.text, times.startTime + cue.timestampOffsetMs, times.endTime + cue.timestampOffsetMs
                    ) ?: line.text
                } else line.text)
                append(line.ending)
            }
        }
    }

    private fun rebuildVttCues(
        content: String,
        parsed: WebVttParseResult,
        newEntries: List<SubtitleEntry>
    ): String {
        val absoluteSource = removeVttTimestampMaps(content, parsed)
        val absoluteParsed = WebVttSubtitleFormatHandler.parse(absoluteSource.toSubtitleLines())
        val lines = splitLines(absoluteSource)
        val ending = preferredEnding(lines)
        val locations = absoluteParsed.rawCues.sortedBy { it.timeLineIndex }
        if (locations.isEmpty()) {
            return appendEntries(absoluteSource, lines, newEntries) { entry, lineEnding ->
                lineEnding + appendVttCue(entry, lineEnding)
            }
        }

        // Merged/roll-up cues no longer map one-to-one to the original blocks.
        // Replace those blocks while retaining unrelated source sections in place.
        return buildString(content.length) {
            var cursor = 0
            locations.forEachIndexed { index, cue ->
                val start = cue.identifierLineIndex ?: cue.timeLineIndex
                append(lines.subList(cursor, start).joinToString("") { it.serialized })
                if (index == 0) newEntries.forEach { append(appendVttCue(it, ending)) }
                cursor = cue.endExclusive.coerceAtMost(lines.size)
            }
            append(lines.drop(cursor).joinToString("") { it.serialized })
        }
    }

    private fun patchCueSpans(
        content: String,
        lines: List<RawLine>,
        spans: List<CueSpan>,
        oldEntries: List<SubtitleEntry>,
        newEntries: List<SubtitleEntry>,
        patch: (List<RawLine>, Int, SubtitleEntry, SubtitleEntry) -> String,
        appendCue: (SubtitleEntry, String) -> String,
        appendAt: (SubtitleEntry, String, Int) -> String = { entry, ending, _ -> appendCue(entry, ending) }
    ): String {
        if (spans.isEmpty()) {
            return if (newEntries.isEmpty()) content
            else appendEntries(content, lines, newEntries) { entry, ending ->
                appendAt(entry, ending, lines.size)
            }
        }

        // When callers have associated parsed rows with the in-memory stable IDs, use those
        // identities instead of shifting every following cue after an insertion/deletion.
        // This preserves the original raw block (including metadata and spacing) belonging to
        // each surviving subtitle. Positional mapping remains the fallback for legacy callers.
        val oldIndexById = oldEntries.mapIndexed { index, entry -> entry.stableId to index }.toMap()
        val newIndexById = newEntries.mapIndexed { index, entry -> entry.stableId to index }.toMap()
        val survivingOldOrder = oldEntries.map { it.stableId }.filter { it in newIndexById }
        val survivingNewOrder = newEntries.map { it.stableId }.filter { it in oldIndexById }
        val canUseStableMapping = spans.size == oldEntries.size &&
            oldIndexById.size == oldEntries.size &&
            newIndexById.size == newEntries.size &&
            survivingOldOrder == survivingNewOrder &&
            oldEntries.any { it.stableId in newIndexById }
        if (canUseStableMapping) {
            val insertionsBeforeOld = Array(oldEntries.size) { mutableListOf<SubtitleEntry>() }
            val trailingInsertions = mutableListOf<SubtitleEntry>()
            val nextOldIndex = arrayOfNulls<Int>(newEntries.size)
            var followingOldIndex: Int? = null
            for (index in newEntries.indices.reversed()) {
                nextOldIndex[index] = followingOldIndex
                oldIndexById[newEntries[index].stableId]?.let { followingOldIndex = it }
            }
            newEntries.forEachIndexed { newIndex, entry ->
                if (entry.stableId in oldIndexById) return@forEachIndexed
                val insertionPoint = nextOldIndex[newIndex]
                if (insertionPoint == null) trailingInsertions += entry
                else insertionsBeforeOld[insertionPoint] += entry
            }

            val output = StringBuilder(content.length)
            val ending = preferredEnding(lines)
            var cursor = 0
            spans.forEachIndexed { oldIndex, span ->
                output.append(lines.subList(cursor, span.start).joinToString("") { it.serialized })
                insertionsBeforeOld[oldIndex].forEach { output.append(appendAt(it, ending, span.start)) }
                val oldEntry = oldEntries[oldIndex]
                val newEntry = newIndexById[oldEntry.stableId]?.let { newEntries[it] }
                if (newEntry != null) {
                    output.append(
                        patch(
                            lines.subList(span.start, span.endExclusive),
                            span.timeLine - span.start,
                            oldEntry,
                            newEntry
                        )
                    )
                }
                cursor = span.endExclusive
            }
            output.append(lines.drop(cursor).joinToString("") { it.serialized })
            trailingInsertions.forEach { output.append(appendAt(it, ending, lines.size)) }
            return output.toString()
        }

        val mappedCount = minOf(spans.size, oldEntries.size, newEntries.size)
        val output = StringBuilder(content.length)
        var cursor = 0
        spans.forEachIndexed { index, span ->
            output.append(lines.subList(cursor, span.start).joinToString("") { it.serialized })
            if (index < mappedCount) {
                output.append(
                    patch(
                        lines.subList(span.start, span.endExclusive),
                        span.timeLine - span.start,
                        oldEntries[index],
                        newEntries[index]
                    )
                )
            }
            cursor = span.endExclusive
        }
        output.append(lines.drop(cursor).joinToString("") { it.serialized })
        return appendEntries(output.toString(), lines, newEntries.drop(mappedCount)) { entry, ending ->
            appendAt(entry, ending, lines.size)
        }
    }

    private fun patchSrtCue(
        block: List<RawLine>,
        timeLineOffset: Int,
        old: SubtitleEntry,
        new: SubtitleEntry
    ): String {
        if (timeLineOffset !in block.indices) return block.joinToString("") { it.serialized }
        val ending = preferredEnding(block)
        val prefix = block.take(timeLineOffset).map { line ->
            if (old.index != new.index && line.text.trimStart('\uFEFF').trim().toIntOrNull() != null) {
                line.copy(text = replaceSrtSequenceNumber(line.text, new.index))
            } else {
                line
            }
        }.joinToString("") { it.serialized }
        val timeline = block[timeLineOffset]
        val trailing = block.drop(timeLineOffset + 1).takeLastWhile { it.text.isBlank() }
        val originalBody = block.drop(timeLineOffset + 1).dropLast(trailing.size)
            .joinToString("") { it.serialized }
        val body = when {
            old.text == new.text -> originalBody
            new.text.isEmpty() -> ""
            else -> normalizeText(new.text, ending) + ending
        }
        val timeText = if (old.startTime == new.startTime && old.endTime == new.endTime) {
            timeline.text
        } else {
            patchTimeLine(timeline.text, new.startTime, new.endTime, vtt = false)
        }
        return prefix + timeText + timeline.ending.ifEmpty { ending } + body +
            trailing.joinToString("") { it.serialized }
    }

    private fun patchVttCue(
        block: List<RawLine>,
        timeLineOffset: Int,
        old: SubtitleEntry,
        new: SubtitleEntry
    ): String {
        if (timeLineOffset !in block.indices) return block.joinToString("") { it.serialized }
        val ending = preferredEnding(block)
        val identifier = when {
            old.cueIdentifier == new.cueIdentifier ->
                block.take(timeLineOffset).joinToString("") { it.serialized }
            new.cueIdentifier.isBlank() -> ""
            else -> new.cueIdentifier + ending
        }
        val timeline = block[timeLineOffset]
        val settings = WebVttSubtitleFormatHandler.getCueSettings(new)
        val oldSettings = WebVttSubtitleFormatHandler.getCueSettings(old)
        val timeText = if (
            old.startTime == new.startTime && old.endTime == new.endTime &&
            oldSettings == settings
        ) {
            timeline.text
        } else {
            val rawTimes = WebVttSubtitleFormatHandler.parseTimeLine(timeline.text)
            patchTimeLine(
                timeline.text,
                rawTimes?.startTime?.plus(new.startTime - old.startTime) ?: new.startTime,
                rawTimes?.endTime?.plus(new.endTime - old.endTime) ?: new.endTime,
                vtt = true,
                settings = settings.takeIf { it != oldSettings }
            )
        }
        val trailing = block.drop(timeLineOffset + 1).takeLastWhile { it.text.isBlank() }
        val originalBody = block.drop(timeLineOffset + 1).dropLast(trailing.size)
            .joinToString("") { it.serialized }
        val body = when {
            old.text == new.text -> originalBody
            new.text.isEmpty() -> ""
            else -> normalizeText(WebVttTextFormatting.writeText(new.text), ending) + ending
        }
        return identifier + timeText + timeline.ending.ifEmpty { ending } + body +
            trailing.joinToString("") { it.serialized }
    }

    private fun patchLrc(
        content: String,
        oldEntries: List<SubtitleEntry>,
        newEntries: List<SubtitleEntry>
    ): String {
        val lines = splitLines(content)
        val lrcVariant = detectLrcVariant(lines)
        val lrcOffsetMs = detectLrcOffset(lines)
        val tagPattern = Regex("\\[-?\\d{1,4}:\\d{1,2}(?:[.:]\\d{1,3})?]")
        val cues = mutableListOf<LrcCue>()
        var entryIndex = 0
        // A visible timestamp-only line has its own stable ID and can be edited or deleted.
        val visibleBlankLyrics = oldEntries.any { it.text.isBlank() }
        var previousCue: LrcCue? = null
        lines.forEachIndexed { lineIndex, line ->
            val tags = parseLeadingLrcTags(line.text, tagPattern)
            if (tags.isEmpty()) return@forEachIndexed

            val text = line.text.substring(tags.last().range.last + 1).trim()
            if (text.isEmpty() && !visibleBlankLyrics) {
                // Empty timed lines terminate the preceding cue. Keep the first one;
                // duplicate terminators are left untouched as unrelated source text.
                if (previousCue?.terminatorLineIndex == null) {
                    previousCue?.terminatorLineIndex = lineIndex
                }
            } else {
                val cue = LrcCue(lineIndex, tags, entryIndex)
                cues += cue
                previousCue = cue
                entryIndex += tags.size
            }
        }

        val cueByLine = cues.associateBy { it.lineIndex }
        val terminatorByLine = cues.mapNotNull { cue ->
            cue.terminatorLineIndex?.let { it to cue }
        }.toMap()

        val oldIds = oldEntries.map { it.stableId }
        val newIds = newEntries.map { it.stableId }
        val oldIdSet = oldIds.toHashSet()
        val newIdSet = newIds.toHashSet()
        if (
            oldIds.any { it in newIdSet } &&
            oldIdSet.size == oldIds.size &&
            newIdSet.size == newIds.size &&
            oldIds.filter { it in newIdSet } == newIds.filter { it in oldIdSet }
        ) {
            return rebuildLrcStableBlocks(
                lines,
                cues,
                oldEntries,
                newEntries,
                lrcVariant,
                lrcOffsetMs
            )
        }

        val output = buildString(content.length) {
            lines.forEachIndexed { lineIndex, line ->
                val cue = cueByLine[lineIndex]
                if (cue != null) {
                    val oldSlice = oldEntries.drop(cue.entryStart).take(cue.tags.size)
                    val newSlice = newEntries.drop(cue.entryStart).take(cue.tags.size)
                    if (newSlice.isNotEmpty()) {
                        append(
                            patchLrcCue(
                                cue,
                                line,
                                oldSlice,
                                newSlice,
                                lrcVariant,
                                lrcOffsetMs
                            )
                        )
                    }

                    val endIndex = cue.entryStart + cue.tags.size - 1
                    val oldEnd = oldEntries.getOrNull(endIndex)
                    val newEnd = newEntries.getOrNull(endIndex)
                    val oldNext = oldEntries.getOrNull(endIndex + 1)
                    val newNext = newEntries.getOrNull(endIndex + 1)
                    val timingChanged = lrcTimingChanged(oldEnd, newEnd, oldNext, newNext, lrcVariant)
                    val hasTerminator = cue.terminatorLineIndex != null
                    // Preserve the original terminator layout when the pair's timing was not edited.
                    val shouldHaveTerminator = when {
                        newEnd == null -> false
                        !timingChanged -> hasTerminator
                        else -> lrcNeedsTerminator(newEnd, newNext, lrcVariant)
                    }
                    if (!hasTerminator && shouldHaveTerminator) {
                        append(formatLrcTag(newEnd!!.endTime, lrcVariant, lrcOffsetMs))
                            .append(line.ending)
                    }
                    return@forEachIndexed
                }

                val terminatorCue = terminatorByLine[lineIndex]
                if (terminatorCue == null) {
                    append(line.serialized)
                    return@forEachIndexed
                }

                val endIndex = terminatorCue.entryStart + terminatorCue.tags.size - 1
                val oldEnd = oldEntries.getOrNull(endIndex)
                val newEnd = newEntries.getOrNull(endIndex)
                val oldNext = oldEntries.getOrNull(endIndex + 1)
                val newNext = newEntries.getOrNull(endIndex + 1)
                val keptEnd = newEnd ?: return@forEachIndexed
                val timingChanged = lrcTimingChanged(oldEnd, newEnd, oldNext, newNext, lrcVariant)
                val shouldKeep = if (!timingChanged) true else lrcNeedsTerminator(keptEnd, newNext, lrcVariant)
                if (!shouldKeep) return@forEachIndexed

                if (timingChanged && oldEnd != null && oldEnd.endTime != keptEnd.endTime) {
                    val rawEnd = parseLrcTag(terminatorCue.tags.first().value)
                    append(
                        formatLrcTag(
                            rawEnd?.plus(keptEnd.endTime - oldEnd.endTime) ?: keptEnd.endTime,
                            lrcVariant
                        )
                    ).append(line.ending)
                } else {
                    append(line.serialized)
                }
            }
        }
        return appendLrcEntries(
            output,
            lines,
            newEntries.drop(entryIndex.coerceAtMost(newEntries.size)),
            lrcVariant,
            lrcOffsetMs
        )
    }

    private fun parseLeadingLrcTags(text: String, tagPattern: Regex): List<MatchResult> {
        var cursor = if (text.startsWith('\uFEFF')) 1 else 0
        if (text.getOrNull(cursor) != '[') return emptyList()

        val tags = mutableListOf<MatchResult>()
        while (cursor < text.length) {
            val match = tagPattern.find(text, cursor) ?: break
            if (match.range.first != cursor) break
            tags += match
            cursor = match.range.last + 1
            while (cursor < text.length && text[cursor].isWhitespace()) cursor++
            if (text.getOrNull(cursor) != '[') break
        }
        return tags
    }

    private fun rebuildLrcStableBlocks(
        lines: List<RawLine>,
        cues: List<LrcCue>,
        oldEntries: List<SubtitleEntry>,
        newEntries: List<SubtitleEntry>,
        lrcVariant: LrcVariant,
        lrcOffsetMs: Long
    ): String {
        val newIndexById = newEntries.mapIndexed { index, entry -> entry.stableId to index }.toMap()
        val oldIdSet = oldEntries.mapTo(mutableSetOf()) { it.stableId }
        val added = newEntries.indices.filter { newEntries[it].stableId !in oldIdSet }
        val output = StringBuilder(lines.sumOf { it.serialized.length })
        var cursor = 0
        var lastNewIndex = -1
        val ending = preferredEnding(lines)

        fun appendLine(text: String) {
            if (output.isNotEmpty() && output.last() != '\n' && output.last() != '\r') {
                output.append(ending)
            }
            output.append(text).append(ending)
        }

        var nextAdded = 0
        fun appendAddedBefore(limit: Int) {
            while (nextAdded < added.size && added[nextAdded] < limit) {
                val index = added[nextAdded++]
                val entry = newEntries[index]
                appendLrcEntry(
                    entry,
                    newEntries.getOrNull(index + 1),
                    lrcVariant,
                    lrcOffsetMs,
                    ::appendLine
                )
                lastNewIndex = index
            }
        }

        cues.forEach { cue ->
            output.append(lines.subList(cursor, cue.lineIndex).joinToString("") { it.serialized })
            val oldSlice = oldEntries.drop(cue.entryStart).take(cue.tags.size)
            val mapped = oldSlice.mapNotNull { old ->
                newIndexById[old.stableId]?.let { it to newEntries[it] }
            }.sortedBy { it.first }
            appendAddedBefore(mapped.firstOrNull()?.first ?: newEntries.size)
            if (mapped.isEmpty()) {
                cursor = cue.terminatorLineIndex?.plus(1) ?: cue.lineIndex + 1
                return@forEach
            }

            val mappedEntries = mapped.map { it.second }
            if (mapped.size == oldSlice.size) {
                output.append(
                    patchLrcCue(
                        cue,
                        lines[cue.lineIndex],
                        oldSlice,
                        mappedEntries,
                        lrcVariant,
                        lrcOffsetMs
                    )
                )
            } else {
                mappedEntries.forEach { entry ->
                    appendLine(
                        formatLrcTag(entry.startTime, lrcVariant, lrcOffsetMs) +
                            LrcSubtitleFormatHandler.normalizeLrcText(entry.text)
                    )
                }
            }

            val lastOldIndex = oldSlice.indexOfLast { old -> newIndexById.containsKey(old.stableId) }
            val oldEnd = oldSlice.getOrNull(lastOldIndex)
            val lastNewIndexForCue = mapped.last().first
            val newEnd = newEntries[lastNewIndexForCue]
            val oldNext = oldEntries.getOrNull(cue.entryStart + oldSlice.size)
            val newNext = newEntries.getOrNull(lastNewIndexForCue + 1)
            val timingChanged = lrcTimingChanged(oldEnd, newEnd, oldNext, newNext, lrcVariant)
            val hasTerminator = cue.terminatorLineIndex != null
            val shouldHaveTerminator = when {
                !timingChanged -> hasTerminator
                oldNext?.text?.isBlank() == true && oldNext.stableId !in newIndexById -> false
                else -> lrcNeedsTerminator(newEnd, newNext, lrcVariant)
            }
            if (shouldHaveTerminator) {
                val terminator = cue.terminatorLineIndex?.let { lines[it] }
                if (terminator != null && !timingChanged) {
                    output.append(terminator.serialized)
                } else {
                    appendLine(formatLrcTag(newEnd.endTime, lrcVariant, lrcOffsetMs))
                }
            }
            lastNewIndex = maxOf(lastNewIndex, mapped.maxOf { it.first })
            cursor = cue.terminatorLineIndex?.plus(1) ?: cue.lineIndex + 1
        }

        output.append(lines.drop(cursor).joinToString("") { it.serialized })
        added.filter { it > lastNewIndex }.forEach { index ->
            val entry = newEntries[index]
            appendLrcEntry(
                entry,
                newEntries.getOrNull(index + 1),
                lrcVariant,
                lrcOffsetMs,
                ::appendLine
            )
        }
        return output.toString()
    }

    private fun patchLrcCue(
        cue: LrcCue,
        line: RawLine,
        oldSlice: List<SubtitleEntry>,
        newSlice: List<SubtitleEntry>,
        lrcVariant: LrcVariant,
        lrcOffsetMs: Long
    ): String {
        val texts = newSlice.map { LrcSubtitleFormatHandler.normalizeLrcText(it.text) }
        if (texts.distinct().size == 1) {
            return buildString(line.text.length + line.ending.length) {
                newSlice.forEachIndexed { offset, entry ->
                    val old = oldSlice.getOrNull(offset)
                    append(
                        if (old?.startTime == entry.startTime) cue.tags[offset].value
                        else {
                            val rawStart = parseLrcTag(cue.tags[offset].value)
                            formatLrcTag(
                                rawStart?.plus(entry.startTime - (old?.startTime ?: entry.startTime))
                                    ?: entry.startTime,
                                lrcVariant
                            )
                        }
                    )
                }
                append(texts.first()).append(line.ending)
            }
        }
        return buildString(newSlice.sumOf { it.text.length + 16 }) {
            newSlice.forEachIndexed { index, entry ->
                append(formatLrcTag(entry.startTime, lrcVariant, lrcOffsetMs))
                    .append(texts[index])
                    .append(line.ending)
            }
        }
    }

    private fun appendLrcEntries(
        content: String,
        lines: List<RawLine>,
        entries: List<SubtitleEntry>,
        lrcVariant: LrcVariant,
        lrcOffsetMs: Long
    ): String {
        if (entries.isEmpty()) return content
        val ending = preferredEnding(lines)
        return buildString(content.length + entries.sumOf { it.text.length + 24 }) {
            append(content)
            if (isNotEmpty() && !endsWith("\n")) append(ending)
            entries.forEachIndexed { offset, entry ->
                append(formatLrcTag(entry.startTime, lrcVariant, lrcOffsetMs))
                    .append(LrcSubtitleFormatHandler.normalizeLrcText(entry.text))
                    .append(ending)
                val next = entries.getOrNull(offset + 1)
                if (lrcNeedsTerminator(entry, next, lrcVariant)) {
                    append(formatLrcTag(entry.endTime, lrcVariant, lrcOffsetMs)).append(ending)
                }
            }
        }
    }

    private fun appendEntries(
        content: String,
        lines: List<RawLine>,
        entries: List<SubtitleEntry>,
        appendCue: (SubtitleEntry, String) -> String
    ): String {
        if (entries.isEmpty()) return content
        val ending = preferredEnding(lines)
        return buildString(content.length + entries.sumOf { it.text.length + 48 }) {
            append(content)
            if (isNotEmpty() && !endsWith("\n")) append(ending)
            entries.forEach { append(appendCue(it, ending)) }
        }
    }

    private fun appendSrtCue(entry: SubtitleEntry, ending: String): String = buildString {
        append(entry.index).append(ending)
        append(formatTimestamp(entry.startTime, vtt = false)).append(" --> ")
            .append(formatTimestamp(entry.endTime, vtt = false)).append(ending)
        if (entry.text.isNotEmpty()) append(normalizeText(entry.text, ending)).append(ending)
        append(ending)
    }

    private fun replaceSrtSequenceNumber(original: String, index: Int): String {
        val leading = original.takeWhile { it.isWhitespace() || it == '\uFEFF' }
        val trailing = original.takeLastWhile { it.isWhitespace() }
        return leading + index + trailing
    }

    private fun appendLrcEntry(
        entry: SubtitleEntry,
        next: SubtitleEntry?,
        lrcVariant: LrcVariant,
        lrcOffsetMs: Long,
        appendLine: (String) -> Unit
    ) {
        appendLine(
            formatLrcTag(entry.startTime, lrcVariant, lrcOffsetMs) +
                LrcSubtitleFormatHandler.normalizeLrcText(entry.text)
        )
        if (lrcNeedsTerminator(entry, next, lrcVariant)) {
            appendLine(formatLrcTag(entry.endTime, lrcVariant, lrcOffsetMs))
        }
    }

    private fun lrcTimingChanged(
        oldEnd: SubtitleEntry?,
        newEnd: SubtitleEntry?,
        oldNext: SubtitleEntry?,
        newNext: SubtitleEntry?,
        lrcVariant: LrcVariant = LrcVariant.CENTISECONDS
    ): Boolean =
        !lrcTimesEquivalent(oldEnd?.endTime, newEnd?.endTime, lrcVariant) ||
            !lrcTimesEquivalent(oldNext?.startTime, newNext?.startTime, lrcVariant) ||
            oldEnd?.endTimeModified != newEnd?.endTimeModified

    private fun lrcNeedsTerminator(
        entry: SubtitleEntry,
        next: SubtitleEntry?,
        lrcVariant: LrcVariant = LrcVariant.CENTISECONDS
    ): Boolean {
        if (lrcVariant == LrcVariant.NO_END_TIME || entry.text.isBlank()) return false
        if (next == null) return true
        return !lrcTimesEquivalent(entry.endTime, next.startTime, lrcVariant)
    }

    private fun lrcTimesEquivalent(
        first: Long?,
        second: Long?,
        lrcVariant: LrcVariant = LrcVariant.CENTISECONDS
    ): Boolean {
        if (first == null || second == null) return first == second
        return formatLrcTag(first, lrcVariant) == formatLrcTag(second, lrcVariant)
    }

    private fun appendVttCue(entry: SubtitleEntry, ending: String): String = buildString {
        if (entry.cueIdentifier.isNotBlank()) append(entry.cueIdentifier).append(ending)
        append(formatTimestamp(entry.startTime, vtt = true)).append(" --> ")
            .append(formatTimestamp(entry.endTime, vtt = true))
        val settings = WebVttSubtitleFormatHandler.getCueSettings(entry)
        if (settings.isNotBlank()) append(' ').append(settings.trim())
        append(ending)
        if (entry.text.isNotEmpty()) {
            append(normalizeText(WebVttTextFormatting.writeText(entry.text), ending)).append(ending)
        }
        append(ending)
    }

    private fun patchTimeLine(
        original: String,
        startTime: Long,
        endTime: Long,
        vtt: Boolean,
        settings: String? = null
    ): String {
        if (!vtt) {
            return SrtSubtitleFormatHandler.rewriteTimeLine(original, startTime, endTime)
                ?: (formatTimestamp(startTime, false) + " --> " + formatTimestamp(endTime, false))
        }
        val rewritten = WebVttSubtitleFormatHandler.rewriteTimeLine(original, startTime, endTime)
            ?: (formatTimestamp(startTime, true) + " --> " + formatTimestamp(endTime, true))
        if (settings == null) return rewritten
        val timeline = WebVttSubtitleFormatHandler.parseTimeLine(rewritten) ?: return rewritten
        return rewritten.take(timeline.endRange.last + 1) +
            if (settings.isBlank()) "" else " ${settings.trim()}"
    }

    private fun splitLines(content: String): List<RawLine> {
        if (content.isEmpty()) return emptyList()
        val result = mutableListOf<RawLine>()
        var offset = 0
        while (offset < content.length) {
            val newline = content.indexOfAny(charArrayOf('\r', '\n'), offset)
            if (newline < 0) {
                result += RawLine(content.substring(offset), "")
                break
            }
            val endingLength = if (content[newline] == '\r' && content.getOrNull(newline + 1) == '\n') 2 else 1
            result += RawLine(
                content.substring(offset, newline),
                content.substring(newline, newline + endingLength)
            )
            offset = newline + endingLength
        }
        return result
    }

    private fun preferredEnding(lines: List<RawLine>): String =
        lines.firstOrNull { it.ending.isNotEmpty() }?.ending ?: "\n"

    private fun normalizeText(text: String, ending: String): String =
        text.replace("\r\n", "\n").replace('\r', '\n').replace("\n", ending)

    private fun formatTimestamp(timeMs: Long, vtt: Boolean): String {
        if (!vtt) return TimeUtils.formatSRT(timeMs)
        return WebVttSubtitleFormatHandler.formatTimestamp(timeMs)
    }

    private fun formatLrcTag(
        timeMs: Long,
        lrcVariant: LrcVariant,
        offsetMs: Long = 0L
    ): String {
        val safe = (timeMs - offsetMs).coerceAtLeast(0L)
        if (lrcVariant != LrcVariant.MILLISECONDS) return TimeUtils.formatLRC(safe)
        return String.format(
            Locale.US,
            "[%02d:%02d.%03d]",
            safe / 60_000,
            safe % 60_000 / 1_000,
            safe % 1_000
        )
    }

    private fun parseLrcTag(value: String): Long? {
        val match = Regex("\\[(-?\\d{1,4}):(\\d{1,2})(?:[.:](\\d{1,3}))?]")
            .matchEntire(value) ?: return null
        val minutes = match.groupValues[1].toLongOrNull() ?: return null
        val seconds = match.groupValues[2].toLongOrNull() ?: return null
        val fraction = match.groupValues[3]
        val millis = if (fraction.isEmpty()) 0L else fraction.take(3).padEnd(3, '0').toLong()
        return minutes * 60_000 + seconds * 1_000 + millis
    }

    private fun detectLrcVariant(lines: List<RawLine>): LrcVariant {
        if (lines.any {
                it.text.trim().equals("[re: Subtitle Edit - LRC No End Time]", ignoreCase = true)
            }
        ) {
            return LrcVariant.NO_END_TIME
        }
        return if (lines.any {
                lrcMillisecondsTagPattern.containsMatchIn(it.text.trimStart('\uFEFF'))
            }
        ) {
            LrcVariant.MILLISECONDS
        } else {
            LrcVariant.CENTISECONDS
        }
    }

    private fun detectLrcOffset(lines: List<RawLine>): Long = lines.asSequence()
        .mapNotNull { line ->
            lrcOffsetPattern.matchEntire(line.text.trim())?.groupValues?.getOrNull(1)
                ?.toDoubleOrNull()?.roundToLong()
        }
        .lastOrNull() ?: 0L

    /** Read only the format-wide LRC attributes needed to rewrite a cue tag. */
    private fun detectLrcMetadata(content: String): LrcMetadata {
        var cursor = 0
        var milliseconds = false
        var offsetMs = 0L
        while (cursor <= content.length) {
            val lineEnd = content.indexOfAny(charArrayOf('\r', '\n'), cursor)
                .takeIf { it >= 0 } ?: content.length
            val line = content.substring(cursor, lineEnd)
            val trimmed = line.trim()
            if (lrcMillisecondsTagPattern.containsMatchIn(line.trimStart('\uFEFF'))) milliseconds = true
            lrcOffsetPattern.matchEntire(trimmed)?.groupValues?.getOrNull(1)
                ?.toDoubleOrNull()?.roundToLong()?.let { offsetMs = it }
            if (lineEnd >= content.length) break
            cursor = lineEnd + if (content[lineEnd] == '\r' && content.getOrNull(lineEnd + 1) == '\n') 2 else 1
        }
        return LrcMetadata(
            if (milliseconds) LrcVariant.MILLISECONDS else LrcVariant.CENTISECONDS,
            offsetMs
        )
    }

    private val lrcMillisecondsTagPattern = Regex("^\\[\\d+:\\d{2}\\.\\d{3}]")
    private val lrcTimeTagPattern = Regex("\\[-?\\d{1,4}[:.]\\d{1,2}(?:[.:]\\d{1,3})?]")
    private val lrcOffsetPattern = Regex(
        "^\\[offset:\\s*([+-]?\\d+(?:\\.\\d+)?)\\]\\s*$",
        RegexOption.IGNORE_CASE
    )

}
