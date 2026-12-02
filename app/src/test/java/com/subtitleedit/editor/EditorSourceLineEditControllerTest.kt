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
