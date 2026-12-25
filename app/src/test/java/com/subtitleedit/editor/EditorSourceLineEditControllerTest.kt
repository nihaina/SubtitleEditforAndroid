package com.subtitleedit.editor

import com.subtitleedit.model.SubtitleEntry
import com.subtitleedit.util.SubtitleParser
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class EditorSourceLineEditControllerTest {
    @Test
    fun srtLineSplitReplacesOnlyTheTouchedCue() {
        val before = "1\n00:00:01,000 --> 00:00:02,000\nHello\n\n2\n00:00:03,000 --> 00:00:04,000\nWorld"
        val after = "1\n00:00:01,000 --> 00:00:02,000\nHello\nAgain\n\n2\n00:00:03,000 --> 00:00:04,000\nWorld"
        val entries = SubtitleParser.parseDocument(before, format = SubtitleParser.SubtitleFormat.SRT).entries
            .map { it.copy() }
        val lines = after.split('\n')
        val controller = controller(SubtitleParser.SubtitleFormat.SRT, lines, entries)

        val update = controller.resolveBlock(before, after, startLine = 2, oldLineCount = 1, newLineCount = 2)

        assertNotNull(update)
        assertEquals(0, update!!.entryIndex)
        assertEquals(1, update.oldEntryCount)
        assertEquals("Hello\nAgain", update.entries.single().text)
    }

    @Test
    fun vttCueSettingsAndTextAreParsedAsOneBlock() {
        val before = "WEBVTT\n\n00:00:01.000 --> 00:00:02.000\nHello"
        val after = "WEBVTT\n\n00:00:01.000 --> 00:00:02.000 align:start\nHello <b>there</b>"
        val entries = SubtitleParser.parseDocument(before, format = SubtitleParser.SubtitleFormat.VTT).entries
            .map { it.copy() }
        val lines = after.split('\n')
        val controller = controller(SubtitleParser.SubtitleFormat.VTT, lines, entries)

        val update = controller.resolveBlock(before, after, startLine = 2, oldLineCount = 1, newLineCount = 1)

        assertNotNull(update)
        assertEquals("align:start", update!!.entries.single().cueSettings)
        assertEquals("Hello <b>there</b>", update.entries.single().text)
    }

    @Test
    fun txtLineInsertionProducesOneNewEntryWithoutParsingTheDocument() {
        val before = "one\ntwo"
        val after = "one\nnew\ntwo"
        val entries = SubtitleParser.parseDocument(before, format = SubtitleParser.SubtitleFormat.TXT).entries
            .map { it.copy() }
        val lines = after.split('\n')
        val controller = controller(SubtitleParser.SubtitleFormat.TXT, lines, entries)

        val update = controller.resolveBlock(before, after, startLine = 1, oldLineCount = 1, newLineCount = 2)

        assertNotNull(update)
        assertEquals(1, update!!.entryIndex)
        assertEquals(1, update.oldEntryCount)
        assertEquals(listOf("new", "two"), update.entries.map { it.text })
    }

    @Test
    fun txtEditKeepsSyntheticTimelineRelativeToTheDocument() {
        val before = "one\ntwo\nthree"
        val after = "one\nchanged\nthree"
        val entries = SubtitleParser.parseDocument(before, format = SubtitleParser.SubtitleFormat.TXT).entries
            .map { it.copy() }
        val lines = after.split('\n')
        val controller = controller(SubtitleParser.SubtitleFormat.TXT, lines, entries)

        val update = controller.resolveBlock(before, after, startLine = 1, oldLineCount = 1, newLineCount = 1)

        assertNotNull(update)
        assertEquals(3_000L, update!!.entries.single().startTime)
        assertEquals(6_000L, update.entries.single().endTime)
    }

    @Test fun blankTxtLinesKeepTheParsedEntriesForInsertAndUndo() {
        for ((before, after) in listOf(
            "first\n\nlast" to "first\n\n\nlast",
            "first\r\n \t\r\nlast" to "first\r\n \r\n\t\r\nlast",
            "first\n" to "first\n\n",
            "" to "\n"
        )) {
            val edit = EditorSourceTextEdit.between(before, after)
            val controller = controller(SubtitleParser.SubtitleFormat.TXT, emptyList(), emptyList())

            assertTrue(controller.preservesEntriesForBlankLineEdit(before, after, edit))
            assertTrue(controller.preservesEntriesForBlankLineEdit(after, before, edit, undo = true))
        }
    }

    @Test fun splittingNonblankLinesStillUpdatesTheParsedEntries() {
        val before = "first last"
        val after = "first \nlast"
        val controller = controller(SubtitleParser.SubtitleFormat.TXT, emptyList(), emptyList())

        assertFalse(controller.preservesEntriesForBlankLineEdit(before, after, EditorSourceTextEdit.between(before, after)))
    }

    @Test fun timedCuesCanIgnoreExtraTrailingBlankLinesButNotBlankLinesInsideCueText() {
        for ((format, source) in listOf(
            SubtitleParser.SubtitleFormat.SRT to "1\n00:00:01,000 --> 00:00:02,000\nfirst\n\nlast\n\n",
            SubtitleParser.SubtitleFormat.VTT to "WEBVTT\n\n00:00:01.000 --> 00:00:02.000\nfirst\n\nlast\n\n"
        )) {
            val controller = controller(format, emptyList(), emptyList())
            val withTrailingBlank = source + "\n"
            val withInteriorBlank = source.replace("first\n\n", "first\n\n\n")

            assertTrue(controller.preservesEntriesForBlankLineEdit(
                source, withTrailingBlank, EditorSourceTextEdit.between(source, withTrailingBlank)
            ))
            assertFalse(controller.preservesEntriesForBlankLineEdit(
                source, withInteriorBlank, EditorSourceTextEdit.between(source, withInteriorBlank)
            ))
        }
    }

    @Test
    fun sourceBlockSplitDoesNotReuseFollowingStableId() {
        val before = "1\n00:00:01,000 --> 00:00:02,000\nOld\n\n2\n00:00:03,000 --> 00:00:04,000\nFollowing"
        val after = "1\n00:00:01,000 --> 00:00:01,500\nLeft\n2\n00:00:01,500 --> 00:00:02,000\nRight\n\n2\n00:00:03,000 --> 00:00:04,000\nFollowing"
        val entries = SubtitleParser.parseDocument(before, format = SubtitleParser.SubtitleFormat.SRT).entries
            .map { it.copy() }
        val lines = after.split('\n')
        val controller = controller(SubtitleParser.SubtitleFormat.SRT, lines, entries)

        val update = controller.resolveBlock(
            before,
            after,
            startLine = 2,
            oldLineCount = 1,
            newLineCount = 1,
            oldStartOffset = before.indexOf("Old"),
            newStartOffset = after.indexOf("Left")
        )

        assertNotNull(update)
        assertEquals(2, update!!.entries.size)
        assertEquals(2, update.entries.map { it.stableId }.distinct().size)
        assertTrue(update.entries.none { it.stableId == entries[1].stableId })
    }

    @Test
    fun lrcOffsetRequiresDocumentWideReparse() {
        val content = "[offset:500]\n[00:01.00]One\n[00:02.00]Two"
        val lines = content.split('\n')
        val controller = controller(
            SubtitleParser.SubtitleFormat.LRC,
            lines,
            SubtitleParser.parseDocument(content, format = SubtitleParser.SubtitleFormat.LRC).entries
        )

        controller.prepareDocument(content, SubtitleParser.SubtitleFormat.LRC)

        assertTrue(controller.requiresFullParse(content, content.replace("500", "700"), SubtitleParser.SubtitleFormat.LRC, 8, 11, 11))
    }

    @Test
    fun deletingAnLrcTerminatorClosesOnlyItsOwnGap() {
        val format = SubtitleParser.SubtitleFormat.LRC
        val before = "[0:01]One\n[0:02]\n[0:03]Two\n[0:07]Three"
        val after = before.replace("[0:02]\n", "")
        val entries = SubtitleParser.parseEditorDocument(before, "song.lrc").entries
        val offset = before.indexOf("[0:02]")
        val edit = controller(format, after.lines(), entries)
            .resolveBlock(before, after, 1, 1, 1, offset, offset)

        assertNotNull(edit)
        assertEquals(3_000L, edit!!.entries[0].endTime)
        assertEquals(7_000L, edit.entries[1].endTime)
    }

    @Test
    fun editingLyricTextAfterATerminatorKeepsItsImplicitEnd() {
        val format = SubtitleParser.SubtitleFormat.LRC
        val content = "[0:01]One\n[0:02]\n[0:03]Two\n[0:07]Three"
        val entries = SubtitleParser.parseEditorDocument(content, "song.lrc").entries
        val changedLines = content.replace("Two", "Changed").lines()
        val edit = controller(format, changedLines, entries).resolve(2, 1, 1)

        assertNotNull(edit)
        assertEquals(1, edit!!.entryIndex)
        assertEquals("Changed", edit.entry.text)
        assertEquals(7_000L, edit.entry.endTime)
    }

    @Test fun literalArrowsAndAlternativeSeparatorsDoNotShiftSubsequentRowEdits() {
        val format = SubtitleParser.SubtitleFormat.SRT
        for ((arrow, body) in listOf("-->" to "turn --> left", "->" to "first")) {
            val before = "1\n00:00:01,000 $arrow 00:00:02,000\n$body\n\n" +
                "2\n00:00:03,000 --> 00:00:04,000\nedit me\n\n3\n00:00:05,000 --> 00:00:06,000\nlast"
            val rows = SubtitleParser.parseEditorDocument(before, format = format).entries
            assertEquals(3, rows.size)
            val after = before.replace("edit me", "changed")
            val controller = controller(format, after.lines(), rows)
            val simple = requireNotNull(controller.resolve(6, 1, 1))
            assertEquals(1, simple.entryIndex)
            assertEquals(rows[1].stableId, simple.entry.stableId)
            val offset = before.indexOf("edit me")
            val block = requireNotNull(controller.resolveBlock(before, after, 6, 1, 1, offset, offset))
            assertEquals(1, block.entryIndex)
            assertEquals("changed", block.entries.single().text)
        }
    }

    @Test fun firstEntrySkipsHeadersAndLeadingBlankLines() {
        for ((format, content) in listOf(
            SubtitleParser.SubtitleFormat.SRT to "\n\n1\n00:00:01,000 --> 00:00:02,000\none",
            SubtitleParser.SubtitleFormat.VTT to "WEBVTT\n\nintro\n00:00:01.000 --> 00:00:02.000\none",
            SubtitleParser.SubtitleFormat.LRC to "[ar:Artist]\n[00:00.00]\n[00:01.00]one",
            SubtitleParser.SubtitleFormat.TXT to "\n\none"
        )) {
            val lines = content.lines()
            val entries = SubtitleParser.parseEditorDocument(content, format = format).entries
            val mapper = controller(format, lines, entries)
            assertEquals(format.name, 2, mapper.sourceLineForEntry(0))
            mapper.prepareDocument(content, format, EditorSourceLineEditController.prepareCuePrefix(format, lines.size, lines::get))
            assertEquals(format.name, 2, mapper.sourceLineForEntry(0))
        }
    }

    @Test fun navigationUsesParsedOrderForRepeatedLyricsAndMergedWebVttCues() {
        val lrc = "[ar:Artist]\n[00:01.00][00:05.00]A\n[00:02.00]B\n[00:03.00]\n[00:04.00]C"
        val vtt = "WEBVTT\n\n00:00:01.000 --> 00:00:02.000\nA\n\n" +
            "00:00:01.000 --> 00:00:02.000\nB\n\nlabel\n00:00:03.000 --> 00:00:04.000\nC"
        for ((format, text, expected) in listOf(
            Triple(SubtitleParser.SubtitleFormat.LRC, lrc, listOf(1, 2, 4, 1)),
            Triple(SubtitleParser.SubtitleFormat.VTT, vtt, listOf(2, 8))
        )) {
            val lines = text.lines()
            val rows = SubtitleParser.parseEditorDocument(text, format = format).entries
            val mapper = controller(format, lines, rows)
            val prefix = EditorSourceLineEditController.prepareCuePrefix(format, lines.size, lines::get)
            val navigation = EditorSourceLineEditController.prepareNavigation(format, lines.size, lines::get, false, rows.size, prefix)
            mapper.prepareDocument(text, format, prefix, navigation)
            assertEquals(expected, rows.indices.map(mapper::sourceLineForEntry))
            expected.distinct().forEach { line ->
                assertEquals(expected.indexOf(line), mapper.entryForSourceLine(line))
            }
            mapper.invalidateLineIndex()
            assertEquals(expected, rows.indices.map(mapper::sourceLineForEntry))
        }
    }

    @Test fun sourceAndListAnchorsFollowPhysicalRowsInsteadOfEstimatedHeights() {
        val examples = listOf(
            Triple(SubtitleParser.SubtitleFormat.SRT,
                "1\n00:00:01,000 --> 00:00:02,000\none\ncontinued\n\n2\n00:00:03,000 --> 00:00:04,000\ntwo", 5),
            Triple(SubtitleParser.SubtitleFormat.VTT,
                "WEBVTT\n\n00:00:01.000 --> 00:00:02.000\none\n\nlabel\n00:00:03.000 --> 00:00:04.000\ntwo", 5),
            Triple(SubtitleParser.SubtitleFormat.LRC, "[ar:Artist]\n[00:01.00]one\n[00:02.00]\n[00:03.00]two", 3)
        )
        for ((format, source, expectedLine) in examples) {
            val lines = source.lines()
            val rows = SubtitleParser.parseEditorDocument(source, format = format).entries
            val controller = controller(format, lines, rows)
            assertEquals(2, rows.size)
            assertEquals(expectedLine, controller.sourceLineForEntry(1))
            assertEquals(1, controller.entryForSourceLine(expectedLine))
            assertEquals(1, controller.entryForSourceLine(lines.lastIndex))
            assertEquals(0, controller.entryForSourceLine(2))
        }
    }

    @Test fun preparedPrefixAvoidsReadingTheUnchangedDocumentOnFirstEdit() {
        val format = SubtitleParser.SubtitleFormat.SRT
        val lines = (1..5000).flatMap { listOf("$it", "00:00:01,000 --> 00:00:02,000", "row $it", "") }
        val entries = (1..5000).map { SubtitleEntry(it, 1000, 2000, "row $it") }
        val prefix = EditorSourceLineEditController.prepareCuePrefix(format, lines.size, lines::get)
        var reads = 0
        val controller = EditorSourceLineEditController({ lines.size }, { reads++; lines[it] }, { format }, { entries })
        controller.prepareDocument(lines.joinToString("\n"), format, prefix)
        val line = 4900 * 4 + 2
        controller.invalidateLineIndex(line)
        assertEquals(4900, requireNotNull(controller.resolve(line, 1, 1)).entryIndex)
        assertTrue("First edit should only read the affected block", reads < 12)
    }

    @Test fun listHistoryNeverReadsStaleLinesFromTheHiddenEditor() {
        val format = SubtitleParser.SubtitleFormat.SRT
        val before = "1\n00:00:01,000 --> 00:00:02,000\none\n\n2\n00:00:03,000 --> 00:00:04,000\ntwo\n"
        val after = before.replace("two", "changed")
        val entries = SubtitleParser.parseEditorDocument(before, format = format).entries
        val stale = EditorSourceLineEditController({ error("hidden list") }, { error("hidden line") },
            { format }, { entries })
        val offset = before.indexOf("two")
        val update = requireNotNull(stale.resolveBlock(before, after, 6, 1, 1, offset, offset, liveSource = false))
        assertEquals(1, update.entryIndex)
        assertEquals("changed", update.entries.single().text)
    }

    @Test fun repeatedLocalEditsReuseTheUnchangedCueIndexPrefix() {
        val lines = mutableListOf<String>()
        repeat(1_000) { index -> lines += listOf("${index + 1}", "00:00:01,000 --> 00:00:02,000", "row $index", "") }
        val entries = (0 until 1_000).map { SubtitleEntry(it + 1, 1_000, 2_000, "row $it") }
        var reads = 0
        val controller = EditorSourceLineEditController({ lines.size }, { reads++; lines[it] },
            { SubtitleParser.SubtitleFormat.SRT }, { entries })
        val targetLine = 800 * 4 + 2
        assertNotNull(controller.resolve(targetLine, 1, 1))
        val firstReads = reads
        lines[targetLine] = "changed"
        controller.invalidateLineIndex(targetLine)
        assertNotNull(controller.resolve(targetLine, 1, 1))
        assertTrue(firstReads > 3_000)
        assertTrue("The second block edit must not scan its unchanged prefix", reads - firstReads < 20)
    }

    private fun controller(
        format: SubtitleParser.SubtitleFormat,
        lines: List<String>,
        entries: List<SubtitleEntry>
    ) = EditorSourceLineEditController(
        lineCount = { lines.size },
        lineText = { lines[it] },
        currentFormat = { format },
        entries = { entries }
    )
}
