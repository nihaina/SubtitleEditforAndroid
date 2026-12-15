package com.subtitleedit

import com.subtitleedit.editor.EditorHistoryDescriptionFormatter
import com.subtitleedit.model.SubtitleEntry
import com.subtitleedit.util.SubtitleParser
import com.subtitleedit.util.SubtitleSourceSynchronizer
import org.junit.Assert.*
import org.junit.Test

class EditorIncrementalCommitTest {
    @Test fun localHistoryMatchesTheFullDiffIncludingSelectionsAndShiftedEdits() {
        val commands = listOf(
            EditorCommand.Insert(0, listOf(SubtitleEntry(text = "first"), SubtitleEntry(text = "second"))),
            EditorCommand.Insert(12, listOf(SubtitleEntry(text = "last"))),
            EditorCommand.Delete(setOf(0, 3, 4, 8, 11)),
            EditorCommand.UpdateTexts(listOf(0 to "a", 1 to "", 2 to "", 4 to "b", 6 to "", 9 to "c")),
            EditorCommand.Split(5, 1500, "left", "right"),
            EditorCommand.Merge(listOf(3, 4, 5)),
            EditorCommand.PasteToSelection(listOf(1, 5), listOf("x", "y", "z", "extra"))
        )
        for (command in commands) {
            val model = loaded(12)
            val old = model.subtitleEntries.map { it.copy() }
            val selected = old.mapTo(linkedSetOf()) { it.stableId }
            val before = EditorEditHistory.ListState(old, selected)
            val source = model.originalFileContent
            model.setHistoryBaseline(before, source, true)
            val requested = setOf(old[9].stableId, old[1].stableId)
            val result = model.commitListEdit(command, selected, requested)!!
            val after = EditorEditHistory.ListState(model.subtitleEntries, result.selectedIds)
            val diff = EditorEditHistory.difference(before, after)
            val expectedSource = SubtitleSourceSynchronizer.apply(source, model.currentFormat, old, after.entries)
            val expected = EditorEditHistory.Operation.ListChange.fromStates(
                before, after, EditorHistoryDescriptionFormatter.describeListStateChange(diff), source, expectedSource
            )
            assertEquals(command.toString(), expectedSource, model.originalFileContent)
            assertEquals(command.toString(), expected, model.peekUndo())
            assertEquals(after.entries, model.historyEntriesSnapshot)
            assertEquals(after.entries, model.document.value.entries)
            after.entries.forEachIndexed { i, row ->
                assertNotSame(row, model.historyEntriesSnapshot[i])
                assertNotSame(row, model.document.value.entries[i])
            }
        }
    }

    @Test fun staleHistoryCoordinatesRemoveOnlyTheExpectedIdsAndGroupAdjacentRows() {
        val model = loaded(10)
        val entries = model.subtitleEntries.toList()
        val operation = EditorEditHistory.Operation.ListChange(
            added = listOf(2, 3, 4, 8).map { i ->
                EditorEditHistory.Operation.ListChange.IndexedEntry(i - 1, entries[i].copy())
            }
        )
        val undone = model.executeHistoryCommand(operation, undo = true)
        assertEquals(listOf(8 to 1, 2 to 3), undone.ranges.map { it.start to it.removedCount })
        assertEquals(listOf(0, 1, 5, 6, 7, 9).map { entries[it] }, model.subtitleEntries)
        assertEquals(setOf(1, 2, 4, 5), undone.timeConflictPositions)
    }

    @Test fun structuralEditRetainsEarlierUnrecordedFieldsWhenTheBaselineIsStale() {
        val model = loaded(5)
        model.subtitleEntries[1].text = "pending"
        model.commitListEdit(EditorCommand.Delete(setOf(3)), emptySet())!!
        val history = model.peekUndo() as EditorEditHistory.Operation.ListChange
        assertEquals("row 1", history.updated.single().before.text)
        assertEquals("pending", history.updated.single().after.text)
        assertEquals("row 3", history.deleted.single().entry.text)
        assertEquals(model.subtitleEntries, model.historyEntriesSnapshot)
        assertEquals(model.subtitleEntries, model.document.value.entries)
    }

    @Test fun structuralSourceFailureDoesNotRenumberOrPublishAnySurvivors() {
        val model = loaded(20)
        val rows = model.subtitleEntries.map { it.copy() }
        val original = model.originalFileContent
        val published = model.document.value
        val session = EditorListEditSession(
            model.documentState,
            { _, _, _, _, _ -> fail("Must validate the source before recording history") },
            { _, _ -> fail("Unexpected source history") },
            { _, _, old, new ->
                assertEquals(18, new.last().index)
                assertEquals(20, old.last().index)
                error("cannot synchronize")
            }
        )
        assertThrows(IllegalStateException::class.java) { session.commit(EditorCommand.Delete(setOf(1, 4)), emptySet()) }
        assertEquals(rows, model.subtitleEntries)
        assertEquals(rows, model.historyEntriesSnapshot)
        assertSame(published, model.document.value)
        assertEquals(original, model.originalFileContent)
        assertNull(model.peekUndo())
        assertFalse(model.hasUnsavedChanges)
    }

    @Test fun structuralVttFallbackPreservesTheTimeMapAndTrailingNotesAcrossUndo() {
        val source = "WEBVTT\nX-TIMESTAMP-MAP=LOCAL:00:00:00.000,MPEGTS:900000\n\n" +
            "00:01.000 --> 00:02.000\nOld\n\nNOTE footer\nretained"
        val model = EditorViewModel()
        model.loadSubtitleContent(source, "test.vtt")
        model.setHistoryBaseline(EditorEditHistory.ListState(model.subtitleEntries, emptySet()), source, true)
        val inserted = SubtitleEntry(startTime = 13_000, endTime = 14_000, text = "New")
        model.commitListEdit(EditorCommand.Insert(1, listOf(inserted)), emptySet())!!
        val edited = model.originalFileContent
        assertTrue(edited.contains("NOTE footer\nretained"))
        assertTrue(edited.contains("X-TIMESTAMP-MAP"))
        assertEquals(listOf("Old" to 11_000L, "New" to 13_000L), SubtitleParser.parseVTT(edited).map { it.text to it.startTime })
        assertTrue(model.undo(false) { op, undo -> model.executeHistoryCommand(op, undo) })
        assertEquals(source, model.originalFileContent)
        assertTrue(model.redo(false) { op, undo -> model.executeHistoryCommand(op, undo) })
        assertEquals(edited, model.originalFileContent)
    }

    @Test fun rawSequenceFormattingAndNonSequentialPrefixSurviveStructuralHistory() {
        val model = EditorViewModel()
        val source = "\uFEFF99\r\n00:00:01,000 --> 00:00:02,000\r\none\r\n\r\n" +
            "  22  \r\n00:00:03,000 --> 00:00:04,000\r\ntwo\r\n\r\n"
        model.loadSubtitleContent(source, "test.srt")
        model.setHistoryBaseline(EditorEditHistory.ListState(model.subtitleEntries, emptySet()), source, true)
        val oldSnapshot = model.document.value
        val after = model.commitListEdit(EditorCommand.PasteAt(0, listOf("edit", "new")), emptySet())!!
        assertEquals(setOf(0), after.updatedPositions)
        val patched = model.originalFileContent
        assertTrue(patched.startsWith("\uFEFF99\r\n"))
        assertTrue(patched.contains("  3  \r\n00:00:03,000 --> 00:00:04,000\r\ntwo\r\n"))
        assertEquals("one", oldSnapshot.entries.first().text)
        assertTrue(model.undo(false) { op, undo -> model.executeHistoryCommand(op, undo) })
        assertEquals(source, model.originalFileContent)
        assertEquals("one", model.subtitleEntries.first().text)
        assertTrue(model.redo(false) { op, undo -> model.executeHistoryCommand(op, undo) })
        assertEquals(patched, model.originalFileContent)
        assertEquals(model.subtitleEntries, model.document.value.entries)
    }

    @Test fun oneRowBatchPreparesOnlyOneWritableRowAndNeverReplacesTheLiveList() {
        val model = loaded(10_000)
        val originalList = model.subtitleEntries
        val originalRows = originalList.toList()
        val change = model.commitListEdit(EditorCommand.UpdateTexts(listOf(5_000 to "changed"), false), emptySet())!!
        assertEquals(1, change.copiedEntryCount)
        assertTrue(change.ranges.isEmpty())
        assertSame(originalList, model.subtitleEntries)
        originalRows.indices.forEach { assertSame(originalRows[it], model.subtitleEntries[it]) }
    }

    @Test fun appendingRowsCopiesNoExistingRowsAndReturnsOnlyTheInsertionRange() {
        val model = loaded(10_000)
        val snapshot = model.document.value
        val history = model.historyEntriesSnapshot.toList()
        val change = model.commitListEdit(EditorCommand.Insert(10_000,
            listOf(SubtitleEntry(startTime = 2_000, endTime = 3_000, text = "new"))), emptySet())!!
        assertEquals(0, change.copiedEntryCount)
        assertEquals(1, change.ranges.size)
        assertEquals(10_000, change.ranges.single().start)
        assertEquals(0, change.ranges.single().removedCount)
        assertEquals(1, change.ranges.single().inserted.size)
        repeat(10_000) {
            assertSame(history[it], model.historyEntriesSnapshot[it])
            assertSame(snapshot.entries[it], model.document.value.entries[it])
        }
    }

    @Test fun contiguousDeletionProducesOneSpliceAndOnlyRenumbersTheSuffix() {
        val model = loaded(100)
        val rows = model.subtitleEntries.toList()
        val change = model.commitListEdit(EditorCommand.Delete((40..49).toSet()), emptySet())!!
        assertEquals(50, change.copiedEntryCount)
        assertEquals(listOf(EditorListRangeChange(40, 10, emptyList())), change.ranges)
        repeat(40) { assertSame(rows[it], model.subtitleEntries[it]) }
        repeat(50) { assertSame(rows[it + 50], model.subtitleEntries[it + 40]) }
        assertEquals((1..90).toList(), model.subtitleEntries.map { it.index })
    }

    @Test fun sourcePatchReceivesBorrowedUntouchedRowsWhileLiveRowsRemainUnmodified() {
        val model = loaded(100)
        val live = model.subtitleEntries
        val before = live[50].copy()
        var calls = 0
        val session = EditorListEditSession(model.documentState, { _, _, _, _, _ -> }, { _, _ -> },
            synchronizeSource = { source, _, old, updated ->
                calls++
                assertEquals(before, live[50])
                assertSame(live, old)
                assertNotSame(live[50], updated[50])
                assertSame(live[49], updated[49])
                assertSame(live[51], updated[51])
                source.replace("row 50", "changed")
            })
        val change = session.commit(EditorCommand.UpdateTexts(listOf(50 to "changed"), false), emptySet())!!
        assertEquals(1, calls)
        assertEquals(1, change.copiedEntryCount)
        assertEquals("changed", live[50].text)
    }

    @Test fun structuralPasteReportsTheSurvivingTextEditSeparatelyFromInsertedRows() {
        val model = loaded(100)
        val change = model.commitListEdit(EditorCommand.PasteAt(40, listOf("changed", "new")), emptySet())!!
        assertEquals(setOf(40), change.updatedPositions)
        assertEquals(1, change.ranges.size)
        assertEquals(41, change.ranges.single().start)
        assertEquals("new", change.ranges.single().inserted.single().text)
    }

    @Test fun replacingWithAFewerRowsReportsTheOriginalRemovedCount() {
        val model = loaded(100)
        val change = model.commitListEdit(EditorCommand.ReplaceEntries(model.subtitleEntries.take(80)), emptySet())!!
        assertEquals(20, change.result.removedCount)
        assertTrue(change.updatedPositions.isEmpty())
    }

    private fun loaded(size: Int): EditorViewModel {
        val source = buildString {
            repeat(size) { index -> append(index + 1).append("\n00:00:01,000 --> 00:00:02,000\nrow ").append(index).append("\n\n") }
        }
        return EditorViewModel().apply {
            loadSubtitleContent(source, "test.srt")
            setHistoryBaseline(EditorEditHistory.ListState(subtitleEntries, emptySet()), source, true)
        }
    }
}
