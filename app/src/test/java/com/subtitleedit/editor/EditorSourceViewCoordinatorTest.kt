package com.subtitleedit.editor

import com.subtitleedit.EditorEditHistory
import com.subtitleedit.util.SubtitleParser
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class EditorSourceViewCoordinatorTest {
    @Test
    fun fullCueDeletionUsesThePatchAndCurrentRows() {
        val before = "1\n00:00:01,000 --> 00:00:02,000\nremove\n\n" +
            "2\n00:00:03,000 --> 00:00:04,000\nkeep\n"
        val after = "2\n00:00:03,000 --> 00:00:04,000\nkeep\n"
        val currentEntries = SubtitleParser.parseDocument(
            before,
            format = SubtitleParser.SubtitleFormat.SRT
        ).entries.toMutableList()
        val history = EditorEditHistory()
        history.record(
            EditorEditHistory.Operation.SourceChange(
                edit = EditorSourceTextEdit.between(before, after),
                description = "删除第一条"
            )
        )
        val retained = currentEntries.last()
        var generationUpdated = false
        var pendingCleared = false
        val coordinator = EditorSourceViewCoordinator(
            format = { SubtitleParser.SubtitleFormat.SRT },
            peekUndo = { history.peekUndo() },
            entries = { currentEntries },
            deleteRange = { start, count -> currentEntries.subList(start, start + count).clear() },
            setEntriesGeneration = { generationUpdated = true },
            clearPendingEdits = { pendingCleared = true }
        )

        assertTrue(coordinator.applyDeletionLocally(after))
        assertSame(retained, currentEntries.single())
        assertEquals("keep", retained.text)
        assertTrue(generationUpdated)
        assertTrue(pendingCleared)
    }

    @Test
    fun ambiguousOrPartialCuesAreLeftForTheFullParser() {
        val cue = "1\n00:00:01,000 --> 00:00:02,000\nsame\n\n"
        val another = cue.replace("1\n", "2\n")
        val format = SubtitleParser.SubtitleFormat.SRT
        fun apply(document: String, after: String, patch: EditorSourceTextEdit): Boolean {
            val rows = SubtitleParser.parseEditorDocument(document, format = format).entries
            return EditorSourceViewCoordinator(
                { format }, { EditorEditHistory.Operation.SourceChange(patch, "delete") }, { rows },
                { _, _ -> error("ambiguous edit must not remove a row") }, {}, {}
            ).applyDeletionLocally(after)
        }

        assertFalse(apply(cue + another, another, EditorSourceTextEdit.between(cue + another, another)))
        assertFalse(apply("intro$cue", "intro", EditorSourceTextEdit(5, cue, "", 0)))
        assertFalse(apply(cue, "tail", EditorSourceTextEdit(0, cue.trimEnd(), "", 0)))

        val first = "1\n00:00:00,000 --> 00:00:00,900\nkeep\n"
        val tail = "also removed\n\n"
        val next = "3\n00:00:03,000 --> 00:00:04,000\nend\n"
        // Whole physical lines can still be partial cues. Neither neighbouring row is unchanged.
        assertFalse(apply(first + tail + another + next, first + next,
            EditorSourceTextEdit(first.length, tail + another, "", 3)))
        assertFalse(apply(cue + next, next.drop(2), EditorSourceTextEdit(0, cue + "3\n", "", 0)))
    }
}
