package com.subtitleedit

import android.content.Intent
import android.os.SystemClock
import android.util.Log
import androidx.lifecycle.ViewModelProvider
import androidx.recyclerview.widget.RecyclerView
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.subtitleedit.editor.EditorMediaType
import com.subtitleedit.util.SubtitleParser
import com.subtitleedit.view.SourceEditorView
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/** Exercises the Activity's real source change listener and incremental list renderer. */
@RunWith(AndroidJUnit4::class)
class EditorIncrementalEditingTest {
    @Test fun rangeReplacementReportsOnlyThePhysicalLinesTouchedByTheEdit() {
        InstrumentationRegistry.getInstrumentation().runOnMainSync {
            val editor = SourceEditorView(InstrumentationRegistry.getInstrumentation().targetContext)
            val source = (0 until 1_000).joinToString("\r\n") { "line $it" }
            editor.setDocumentText(source)
            lateinit var change: SourceEditorView.DocumentChange
            editor.addOnDocumentChangeListener { change = it }
            val start = source.indexOf("line 500") + "line 500".length
            replaceRange(editor, start, start, "\r\ncontinued")
            assertEquals(1, change.oldLineCount)
            assertEquals(2, change.newLineCount)
            assertEquals(1_001, editor.getDocumentLineCount())
            assertEquals(source.replace("line 500\r\n", "line 500\r\ncontinued\r\n"), editor.getDocumentText())
            replaceRange(editor, start, start + "\r\ncontinued".length, "")
            assertEquals(2, change.oldLineCount)
            assertEquals(1, change.newLineCount)
            assertEquals(source, editor.getDocumentText())
        }
    }

    @Test fun rangeHintsPreserveTerminalRowsAndCarriageReturnBoundaries() {
        InstrumentationRegistry.getInstrumentation().runOnMainSync {
            val editor = SourceEditorView(InstrumentationRegistry.getInstrumentation().targetContext)
            val samples = listOf("", "a", "a\n", "a\r\nb\r\n", "\r\nx", "a\u2028b")
            samples.forEach { original ->
                val ranges = listOf(0 to 0, original.length to original.length, 0 to original.length) +
                    original.indices.map { it to it + 1 }
                ranges.forEach { (start, end) ->
                    listOf("", "X", "\n", "\r\n", "X\nY").forEach { replacement ->
                        editor.setDocumentText(original)
                        replaceRange(editor, start, end, replacement)
                        val expected = original.replaceRange(start, end, replacement)
                        assertEquals(expected, editor.getDocumentText())
                        val lines = expected.replace("\r\n", "\n").replace('\r', '\n')
                            .replace('\u2028', '\n').replace('\u2029', '\n').replace('\u0085', '\n').split('\n')
                        assertEquals("$original [$start,$end] $replacement", lines.size, editor.getDocumentLineCount())
                        lines.indices.forEach { assertEquals(lines[it], editor.getDocumentLineText(it)) }
                    }
                }
            }
        }
    }

    @Test fun multilineReplacementAndHistoryPreserveExactPhysicalRowsAtEof() {
        ActivityScenario.launch(EditorActivity::class.java).use { scenario ->
            val original = "one\r\ntwo\r\nthree\r\n"
            val updated = "one\r\nchanged\r\nthree\r\n"
            scenario.onActivity { it.parseTestSubtitle(original, "example.txt") }
            idle()
            scenario.onActivity { activity ->
                val editor = activity.findViewById<SourceEditorView>(R.id.etSourceView)
                fun assertRows(text: String) {
                    assertEquals(text, editor.getDocumentText())
                    assertEquals(text.lines(), (0 until editor.getDocumentLineCount()).map(editor::getDocumentLineText))
                }
                editor.replaceDocumentText(updated)
                assertRows(updated)
                repeat(3) {
                    activity.edits.undo()
                    assertRows(original)
                    activity.edits.redo()
                    assertRows(updated)
                }
                val start = updated.indexOf("three")
                replaceRange(editor, start, start + 5, "last")
                repeat(3) {
                    activity.edits.undo()
                    assertRows(updated)
                    activity.edits.redo()
                    assertRows(updated.replace("three", "last"))
                }
            }
        }
    }

    @Test fun sourceNewlineAndCueInsertionStayLocalAndKeepInputEnabled() {
        ActivityScenario.launch(EditorActivity::class.java).use { scenario ->
            for (size in listOf(30, 5_000)) {
                val source = source(size)
                scenario.onActivity { activity ->
                    activity.window.addFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
                    activity.parseTestSubtitle(source, "test.srt")
                    activity.enterTestSourceView()
                }
                idle()
                scenario.onActivity { activity ->
                    val model = ViewModelProvider(activity)[EditorViewModel::class.java]
                    val editor = activity.findViewById<SourceEditorView>(R.id.etSourceView)
                    val list = model.subtitleEntries
                    val rows = list.toList()
                    val snapshot = model.document.value
                    val position = size / 2
                    val offset = source.indexOf("row $position\n") + "row $position".length
                    val started = System.nanoTime()
                    replaceRange(editor, offset, offset, "\ncontinued")
                    report("source-newline rows=$size elapsedNs=${System.nanoTime() - started}")
                    assertEquals(size, model.subtitleEntries.size)
                    assertEquals("row $position\ncontinued", list[position].text)
                    assertSame(list, model.subtitleEntries)
                    assertSame(snapshot, model.document.value)
                    rows.indices.forEach { assertSame(rows[it], list[it]) }
                    assertTrue(editor.isEnabled)
                    assertTrue(model.sourceViewContent.contains("row $position\ncontinued"))

                    val inserted = "1\n00:00:00,000 --> 00:00:00,500\ninserted\n\n"
                    val cueStarted = System.nanoTime()
                    replaceRange(editor, 0, 0, inserted)
                    report("source-insert rows=$size elapsedNs=${System.nanoTime() - cueStarted}")
                    assertEquals(size + 1, model.subtitleEntries.size)
                    assertEquals("inserted", list.first().text)
                    assertSame(list, model.subtitleEntries)
                    // The existing one-cue-to-two-cue rule assigns new IDs to
                    // the replaced first block. The untouched suffix is reused.
                    (1 until rows.size).forEach { assertSame(rows[it], list[it + 1]) }
                    assertSame(snapshot, model.document.value)
                    assertTrue(editor.isEnabled)
                }
                idle()
            }
        }
    }

    /** Timings are diagnostic. Assertions check work performed, never a device-specific limit. */
    @Test fun largeListCommitsKeepUntouchedRowsAndDoNotInvalidateTheWholeAdapter() {
        val size = 20_000
        val text = source(size)
        ActivityScenario.launch(EditorActivity::class.java).use { scenario ->
            scenario.onActivity { it.parseTestSubtitle(text, "list.srt") }
            val deadline = SystemClock.elapsedRealtime() + 15_000L
            var ready = false
            while (!ready && SystemClock.elapsedRealtime() < deadline) {
                scenario.onActivity {
                    ready = it.findViewById<RecyclerView>(R.id.rvSubtitles).adapter?.itemCount == size &&
                        !it.renderer.loading
                }
                if (!ready) SystemClock.sleep(20L)
            }
            assertTrue(ready)
            scenario.onActivity { activity ->
                val model = ViewModelProvider(activity)[EditorViewModel::class.java]
                val adapter = activity.findViewById<RecyclerView>(R.id.rvSubtitles).adapter!!
                val untouched = model.document.value.entries.first()
                val observer = object : RecyclerView.AdapterDataObserver() {
                    override fun onChanged() = fail("Unexpected full refresh")
                    override fun onItemRangeChanged(start: Int, count: Int, payload: Any?) {
                        assertTrue("Unrelated rows were rebound", count <= 3)
                    }
                }
                adapter.registerAdapterDataObserver(observer)
                try {
                    for (distributed in listOf(false, true)) {
                        val warmup = if (distributed) 4 else 2
                        val samples = (0 until warmup + 20).map { step ->
                            val position = if (distributed) (step + 1) * 7919 % size else size / 2
                            val row = model.subtitleEntries[position]
                            val edit = EditorEntryEdit.Text(row.stableId, "edit $step")
                            val started = System.nanoTime()
                            val committed = activity.edits.commitSingleEdit(edit)
                            val elapsed = System.nanoTime() - started
                            assertTrue(committed)
                            assertEquals(edit.text, row.text)
                            elapsed
                        }.drop(warmup).sorted()
                        report("rows=$size distributed=$distributed medianNs=" + samples[10] + " p90Ns=" + samples[17])
                    }
                    assertSame(untouched, model.document.value.entries.first())
                    assertEquals(model.subtitleEntries, model.document.value.entries)
                    assertEquals(model.subtitleEntries, model.historyEntriesSnapshot)
                    assertTrue(model.hasUnsavedChanges)
                } finally {
                    adapter.unregisterAdapterDataObserver(observer)
                }
            }
        }
    }

    @Test fun largeFileRoundTripKeepsSourceEditsAndCrossModeHistory() {
        val text = source(20_000)
        val file = File.createTempFile("editor-large", ".srt", InstrumentationRegistry.getInstrumentation().targetContext.cacheDir)
        try {
            file.writeText(text)
            ActivityScenario.launch(EditorActivity::class.java).use { scenario ->
                scenario.onActivity { it.documents.loadFile(file) }
                fun awaitReady(sourceMode: Boolean) {
                    val deadline = SystemClock.elapsedRealtime() + 30_000L
                    while (SystemClock.elapsedRealtime() < deadline) {
                        var ready = false
                        scenario.onActivity { activity ->
                            val model = ViewModelProvider(activity)[EditorViewModel::class.java]
                            ready = !activity.documents.opening && !activity.source.switching &&
                                !activity.source.syncing && !activity.renderer.loading &&
                                model.subtitleEntries.size == 20_000 && model.isSourceViewMode == sourceMode
                        }
                        if (ready) return
                        SystemClock.sleep(20L)
                    }
                    fail("Large document did not reach sourceMode=$sourceMode")
                }
                awaitReady(false)
                val enter = SystemClock.elapsedRealtime()
                scenario.onActivity { it.source.toggleSourceView() }
                awaitReady(true)
                report("list-to-source rows=20000 elapsedMs=" + (SystemClock.elapsedRealtime() - enter))
                val index = 10_000
                val start = text.indexOf("row $index\n")
                scenario.onActivity { activity ->
                    val source = activity.findViewById<SourceEditorView>(R.id.etSourceView)
                    val model = ViewModelProvider(activity)[EditorViewModel::class.java]
                    assertEquals(text, source.getDocumentText())
                    val previous = model.subtitleEntries[index - 1]
                    val next = model.subtitleEntries[index + 1]
                    val edit = System.nanoTime()
                    replaceRange(source, start, start + "row $index".length, "改过的字幕\nsecond")
                    report("source-multiline rows=20000 elapsedNs=" + (System.nanoTime() - edit))
                    assertTrue(source.isEnabled)
                    assertFalse(activity.source.syncing)
                    assertEquals("改过的字幕\nsecond", model.subtitleEntries[index].text)
                    assertSame(previous, model.subtitleEntries[index - 1])
                    assertSame(next, model.subtitleEntries[index + 1])
                }
                val exit = SystemClock.elapsedRealtime()
                scenario.onActivity { it.source.toggleSourceView() }
                awaitReady(false)
                report("source-to-list rows=20000 elapsedMs=" + (SystemClock.elapsedRealtime() - exit))
                scenario.onActivity {
                    val model = ViewModelProvider(it)[EditorViewModel::class.java]
                    assertEquals("改过的字幕\nsecond", model.document.value.entries[index].text)
                    it.edits.undo()
                }
                awaitReady(false)
                scenario.onActivity {
                    val model = ViewModelProvider(it)[EditorViewModel::class.java]
                    assertEquals(text, model.originalFileContent)
                    assertEquals("row $index", model.subtitleEntries[index].text)
                    assertEquals(model.subtitleEntries, model.document.value.entries)
                }
            }
            assertEquals(text, file.readText())
        } finally {
            file.delete()
        }
    }

    @Test fun repeatedEnterOnBlankTxtLinesKeepsSourceInputEnabledThroughUndoAndRedo() {
        val source = "first\r\n\r\nlast\r\n"
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val file = File.createTempFile("blank-source-line-", ".txt", context.cacheDir).apply { writeText(source) }
        val intent = Intent(context, EditorActivity::class.java)
            .putExtra(EditorActivity.EXTRA_FILE_PATH, file.absolutePath)
            .putExtra(EditorActivity.EXTRA_MEDIA_TYPE, EditorMediaType.SUBTITLE_ONLY.name)
        try {
            ActivityScenario.launch<EditorActivity>(intent).use { scenario ->
                awaitSourceInstallation(scenario, expectedSource = source)
                scenario.onActivity { activity ->
                    val editor = activity.findViewById<SourceEditorView>(R.id.etSourceView)
                    val model = ViewModelProvider(activity)[EditorViewModel::class.java]
                    val rows = model.subtitleEntries.toList()
                    fun assertLocalEdit(expected: String) {
                        assertEquals(expected, editor.getDocumentText())
                        assertEquals(expected, model.buildSaveContent())
                        assertTrue(editor.isEnabled)
                        assertFalse(activity.renderer.loading)
                        assertFalse(sourceSyncPending(activity))
                        assertEquals(model.documentState.sourceViewEditGeneration, model.documentState.sourceViewEntriesGeneration)
                        assertEquals(rows.size, model.subtitleEntries.size)
                        rows.indices.forEach { assertSame(rows[it], model.subtitleEntries[it]) }
                    }

                    val splitTypes = arrayOf<Class<*>>(Int::class.javaPrimitiveType!!, Int::class.javaPrimitiveType!!)
                    repeat(3) { count ->
                        assertEquals(true, invoke(editor, "splitLineAt", splitTypes, count + 1, 0))
                        assertLocalEdit("first" + "\r\n".repeat(count + 3) + "last\r\n")
                    }
                    activity.edits.undo()
                    assertLocalEdit("first\r\n\r\n\r\n\r\nlast\r\n")
                    activity.edits.redo()
                    assertLocalEdit("first\r\n\r\n\r\n\r\n\r\nlast\r\n")
                }
            }
        } finally {
            file.delete()
        }
    }

    @Test fun listInsertionDoesNotFullyRebindExistingRowsOrResetTheWaveform() {
        ActivityScenario.launch(EditorActivity::class.java).use { scenario ->
            scenario.onActivity { activity ->
                activity.window.addFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
                activity.parseTestSubtitle(source(30), "test.srt")
            }
            idle()
            var fullRefreshes = 0
            var fullSuffixBinds = 0
            lateinit var originalRows: List<com.subtitleedit.model.SubtitleEntry>
            scenario.onActivity { activity ->
                val model = ViewModelProvider(activity)[EditorViewModel::class.java]
                originalRows = model.subtitleEntries.toList()
                val adapter = activity.findViewById<RecyclerView>(R.id.rvSubtitles).adapter!!
                adapter.registerAdapterDataObserver(object : RecyclerView.AdapterDataObserver() {
                    override fun onChanged() { fullRefreshes++ }
                    override fun onItemRangeChanged(start: Int, count: Int, payload: Any?) {
                        if (payload == null && count > 3) fullSuffixBinds++
                    }
                })
                val started = System.nanoTime()
                activity.rows.insertSubtitle(after = true, refPosition = 15)
                report("list-insert rows=30 elapsedNs=${System.nanoTime() - started}")
                assertEquals(31, model.subtitleEntries.size)
            }
            idle()
            scenario.onActivity { activity ->
                val model = ViewModelProvider(activity)[EditorViewModel::class.java]
                assertEquals(0, fullRefreshes)
                assertEquals(0, fullSuffixBinds)
                originalRows.indices.forEach { index ->
                    assertSame(originalRows[index], model.subtitleEntries[if (index > 15) index + 1 else index])
                }
            }
        }
    }

    @Test fun listInsertionUndoAndRedoKeepLocalNotificationsAndCommittedState() {
        ActivityScenario.launch(EditorActivity::class.java).use { scenario ->
            val originalSource = source(30)
            scenario.onActivity { activity ->
                activity.parseTestSubtitle(originalSource, "test.srt")
            }
            idle()
            var fullRefreshes = 0
            var fullSuffixBinds = 0
            lateinit var originalRows: List<com.subtitleedit.model.SubtitleEntry>
            lateinit var originalList: MutableList<com.subtitleedit.model.SubtitleEntry>
            lateinit var insertedSource: String
            var insertedId = 0L
            scenario.onActivity { activity ->
                val model = ViewModelProvider(activity)[EditorViewModel::class.java]
                originalList = model.subtitleEntries
                originalRows = originalList.toList()
                activity.findViewById<RecyclerView>(R.id.rvSubtitles).adapter!!
                    .registerAdapterDataObserver(object : RecyclerView.AdapterDataObserver() {
                        override fun onChanged() { fullRefreshes++ }
                        override fun onItemRangeChanged(start: Int, count: Int, payload: Any?) {
                            if (payload == null && count > 3) fullSuffixBinds++
                        }
                    })
                activity.rows.insertSubtitle(after = true, refPosition = 15)
                insertedSource = model.originalFileContent
                insertedId = model.subtitleEntries[16].stableId
                assertEquals(31, model.subtitleEntries.size)
                assertCommittedHistory(model)
            }
            idle()
            scenario.onActivity { activity ->
                val model = ViewModelProvider(activity)[EditorViewModel::class.java]
                activity.edits.undo()
                assertSame(originalList, model.subtitleEntries)
                assertEquals(30, model.subtitleEntries.size)
                assertEquals(originalSource, model.originalFileContent)
                originalRows.indices.forEach { assertSame(originalRows[it], model.subtitleEntries[it]) }
                assertCommittedHistory(model)
                assertNotNull(model.peekRedo())
            }
            idle()
            scenario.onActivity { activity ->
                val model = ViewModelProvider(activity)[EditorViewModel::class.java]
                activity.edits.redo()
                assertSame(originalList, model.subtitleEntries)
                assertEquals(31, model.subtitleEntries.size)
                assertEquals(insertedId, model.subtitleEntries[16].stableId)
                assertEquals(insertedSource, model.originalFileContent)
                originalRows.indices.forEach { index ->
                    assertSame(originalRows[index], model.subtitleEntries[if (index > 15) index + 1 else index])
                }
                assertCommittedHistory(model)
            }
            idle()
            scenario.onActivity {
                assertEquals(0, fullRefreshes)
                assertEquals(0, fullSuffixBinds)
            }
        }
    }

    @Test fun sameCountUndoAndRedoRefreshPublishedRowsAndVisibleSearchResults() {
        ActivityScenario.launch(EditorActivity::class.java).use { scenario ->
            val originalSource = source(30)
            scenario.onActivity { activity ->
                activity.parseTestSubtitle(originalSource, "test.srt")
            }
            idle()
            scenario.onActivity { activity ->
                val model = ViewModelProvider(activity)[EditorViewModel::class.java]
                val originalList = model.subtitleEntries
                val rows = originalList.toList()
                val target = rows[15]
                val original = target.copy()
                val query = "history-search-marker"
                activity.testSearch.show()
                activity.testSearch.updateQuery(query)
                fun assertSearchCount(count: Int) {
                    assertEquals(
                        activity.getString(R.string.search_result_position, if (count == 0) 0 else 1, count),
                        activity.testSearch.state.resultText
                    )
                }
                assertSearchCount(0)
                assertEquals(true, activity.edits.commitSingleEdit(EditorEntryEdit.Text(target.stableId, query)))
                val afterTextSource = model.originalFileContent
                assertSearchCount(1)
                assertEquals(true, activity.edits.commitSingleEdit(EditorEntryEdit.Time(target.stableId, 3_000, 4_500)))
                val afterTimeSource = model.originalFileContent
                val afterTimeDocument = model.document.value

                activity.edits.undo()
                assertEquals(original.startTime, target.startTime)
                assertEquals(original.endTime, target.endTime)
                assertEquals(afterTextSource, model.originalFileContent)
                assertEquals(query, model.document.value.entries[15].text)
                assertEquals(original.startTime, model.document.value.entries[15].startTime)
                assertEquals(3_000L, afterTimeDocument.entries[15].startTime)
                assertSearchCount(1)
                assertCommittedHistory(model)

                activity.edits.undo()
                assertEquals(original, target)
                assertEquals(originalSource, model.originalFileContent)
                assertSearchCount(0)
                assertCommittedHistory(model)

                activity.edits.redo()
                assertEquals(query, target.text)
                assertEquals(afterTextSource, model.originalFileContent)
                assertSearchCount(1)
                assertCommittedHistory(model)

                activity.edits.redo()
                assertEquals(3_000L, target.startTime)
                assertEquals(4_500L, target.endTime)
                assertEquals(afterTimeSource, model.originalFileContent)
                assertSearchCount(1)
                assertCommittedHistory(model)
                assertSame(originalList, model.subtitleEntries)
                rows.indices.forEach { assertSame(rows[it], model.subtitleEntries[it]) }
            }
        }
    }

    @Test fun newDocumentKeepsItsSourceBaselineAcrossSaveAndRedo() {
        ActivityScenario.launch(EditorActivity::class.java).use { scenario ->
            scenario.onActivity { activity -> invoke(activity, "doNewFile", emptyArray()) }
            idle()
            lateinit var sourceAfterRedo: String
            scenario.onActivity { activity ->
                val model = ViewModelProvider(activity)[EditorViewModel::class.java]
                val list = model.subtitleEntries
                val row = list.single()
                val initialSource = model.originalFileContent
                assertTrue(initialSource.contains("请输入文本"))
                assertEquals(initialSource, model.sourceViewContent)
                assertEquals(initialSource, model.sourceHistoryTextSnapshot)
                assertEquals(row.text, SubtitleParser.parseSRT(initialSource).single().text)

                assertEquals(true, activity.edits.commitSingleEdit(EditorEntryEdit.Text(row.stableId, "saved-history-edit")))
                sourceAfterRedo = model.originalFileContent
                activity.edits.undo()
                assertEquals(initialSource, model.originalFileContent)
                assertEquals("请输入文本", row.text)
                val redoOperation = model.peekRedo()
                assertNotNull(redoOperation)

                // Model the successful I/O completion without replacing the editing buffer.
                assertNotNull(model.buildSaveContent())
                model.markDocumentSaved()
                assertFalse(model.hasUnsavedChanges)
                assertSame(redoOperation, model.peekRedo())
                assertEquals(initialSource, model.originalFileContent)
                activity.edits.redo()
                assertEquals("saved-history-edit", row.text)
                assertEquals(sourceAfterRedo, model.originalFileContent)
                assertSame(list, model.subtitleEntries)
                assertSame(row, model.subtitleEntries.single())
                assertCommittedHistory(model)

                model.markDocumentSaved()
                activity.enterTestSourceView()
            }
            idle()
            scenario.onActivity { activity ->
                val editor = activity.findViewById<SourceEditorView>(R.id.etSourceView)
                assertEquals(sourceAfterRedo, editor.getDocumentText())
                assertTrue(editor.getDocumentText().contains("saved-history-edit"))
            }
        }
    }

    @Test fun normalizedSaveOutputDoesNotInvalidateActivityUndoOrRebindTheWholeList() {
        ActivityScenario.launch(EditorActivity::class.java).use { scenario ->
            val originalSource = "\uFEFF" + source(30).replace("\n", "\r\n")
            scenario.onActivity { activity ->
                activity.parseTestSubtitle(originalSource, "test.srt")
            }
            idle()
            var fullRefreshes = 0
            scenario.onActivity { activity ->
                val model = ViewModelProvider(activity)[EditorViewModel::class.java]
                val list = model.subtitleEntries
                val rows = list.toList()
                val target = rows[15]
                activity.findViewById<RecyclerView>(R.id.rvSubtitles).adapter!!
                    .registerAdapterDataObserver(object : RecyclerView.AdapterDataObserver() {
                        override fun onChanged() { fullRefreshes++ }
                    })
                assertEquals(true, activity.edits.commitSingleEdit(EditorEntryEdit.Text(target.stableId, "saved row")))
                val editedSource = model.originalFileContent
                val published = model.document.value
                val history = model.historyEntriesSnapshot
                val operation = model.peekUndo()
                val output = model.buildSaveContent()!!
                assertNotEquals(editedSource, output)
                val savedFile = File.createTempFile("saved-history-", ".srt", activity.cacheDir)
                try {
                    savedFile.writeText(output)
                    model.markDocumentSaved()
                    assertEquals(output, savedFile.readText())
                    assertEquals(editedSource, model.originalFileContent)
                    assertEquals(editedSource, model.sourceViewContent)
                    assertEquals(editedSource, model.sourceHistoryTextSnapshot)
                    assertSame(operation, model.peekUndo())
                    assertSame(published, model.document.value)
                    assertSame(history, model.historyEntriesSnapshot)
                    assertFalse(model.hasUnsavedChanges)

                    activity.edits.undo()
                    assertEquals("row 15", target.text)
                    assertEquals(originalSource, model.originalFileContent)
                    assertCommittedHistory(model)
                    activity.edits.redo()
                    assertEquals("saved row", target.text)
                    assertEquals(editedSource, model.originalFileContent)
                    assertCommittedHistory(model)
                    assertSame(list, model.subtitleEntries)
                    rows.indices.forEach { assertSame(rows[it], model.subtitleEntries[it]) }
                    assertEquals(0, fullRefreshes)
                } finally { savedFile.delete() }
            }
        }
    }

    @Test fun recreationDuringSourceParseRestoresTheLatestTextAndWaveformRows() {
        val before = "[offset:500]\n[00:01.00]body\n[00:02.00]\n"
        ActivityScenario.launch(EditorActivity::class.java).use { scenario ->
            scenario.onActivity {
                it.parseTestSubtitle(before, "editing.lrc")
                it.enterTestSourceView()
            }
            idle()
            scenario.onActivity { activity ->
                val editor = activity.findViewById<SourceEditorView>(R.id.etSourceView)
                replaceRange(editor, 0, before.indexOf('\n') + 1, "")
                assertTrue(sourceSyncPending(activity))
            }
            scenario.recreate()
            awaitSourceInstallation(scenario, before.substringAfter('\n'))
            scenario.onActivity { activity ->
                val model = ViewModelProvider(activity)[EditorViewModel::class.java]
                assertTrue(model.isSourceViewMode)
                assertTrue(model.hasUnsavedChanges)
                assertEquals(1000L, model.subtitleEntries.single().startTime)
                activity.edits.undo()
            }
            awaitSourceInstallation(scenario, before)
            scenario.onActivity { activity ->
                val model = ViewModelProvider(activity)[EditorViewModel::class.java]
                assertEquals(1500L, model.subtitleEntries.single().startTime)
            }
        }
    }

    @Test fun staleParseResumesLatestSourceAndUnlocksWithoutLeavingTheEditor() {
        val before = "[offset:500]\n[00:01.00]body\n[00:02.00]\n"
        val after = before.substringAfter('\n')
        ActivityScenario.launch(EditorActivity::class.java).use { scenario ->
            scenario.onActivity {
                it.parseTestSubtitle(before, "stale.lrc")
                it.enterTestSourceView()
            }
            idle()
            scenario.onActivity { activity ->
                val editor = activity.findViewById<SourceEditorView>(R.id.etSourceView)
                replaceRange(editor, 0, before.indexOf('\n') + 1, "")
                assertTrue(sourceSyncPending(activity))
                assertFalse(editor.isEnabled)
                // Invalidate the queued full parse while its debounce is still pending.
                ViewModelProvider(activity)[EditorViewModel::class.java].documentState.sourceViewEditGeneration++
            }
            awaitSourceInstallation(scenario, after)
            scenario.onActivity { activity ->
                val model = ViewModelProvider(activity)[EditorViewModel::class.java]
                assertEquals(1000L, model.subtitleEntries.single().startTime)
                val editor = activity.findViewById<SourceEditorView>(R.id.etSourceView)
                val start = after.indexOf("body")
                replaceRange(editor, start, start + 4, "typed")
                assertEquals("typed", model.subtitleEntries.single().text)
                assertFalse(sourceSyncPending(activity))
                assertTrue(editor.isEnabled)
            }
        }
    }

    @Test fun removingGlobalSourceMarkersRestoresLocalEditsAfterTheFullParseIsInstalled() {
        val samples = listOf(
            Triple("[offset:500]\n[00:01.00]body\n[00:02.00]\n", "test.lrc", "[offset:500]\n"),
            Triple("WEBVTT\n\n00:00:01.000 --> 00:00:02.000\n<00:00:01.500>body\n", "test.vtt", "<00:00:01.500>")
        )
        ActivityScenario.launch(EditorActivity::class.java).use { scenario ->
            samples.forEach { (original, fileName, marker) ->
                scenario.onActivity { activity ->
                    activity.parseTestSubtitle(original, fileName)
                    activity.enterTestSourceView()
                }
                idle()
                scenario.onActivity { activity ->
                    val editor = activity.findViewById<SourceEditorView>(R.id.etSourceView)
                    val start = editor.getDocumentText().indexOf(marker)
                    assertTrue(start >= 0)
                    replaceRange(editor, start, start + marker.length, "")
                    assertTrue(sourceSyncPending(activity))
                }
                awaitSourceInstallation(scenario)
                scenario.onActivity { activity ->
                    val model = ViewModelProvider(activity)[EditorViewModel::class.java]
                    val editor = activity.findViewById<SourceEditorView>(R.id.etSourceView)
                    val list = model.subtitleEntries
                    val row = list.single()
                    val snapshot = model.document.value
                    assertEquals(1_000L, row.startTime)
                    val start = editor.getDocumentText().indexOf("body")
                    assertTrue(start >= 0)

                    replaceRange(editor, start, start + "body".length, "changed")

                    assertEquals("changed", row.text)
                    assertSame(list, model.subtitleEntries)
                    assertSame(row, model.subtitleEntries.single())
                    assertSame(snapshot, model.document.value)
                    assertFalse(sourceSyncPending(activity))
                    assertTrue(editor.isEnabled)
                    assertEquals(model.documentState.sourceViewEditGeneration,
                        model.documentState.sourceViewEntriesGeneration)
                }
            }
        }
    }

    @Test fun editingTheSecondVttMapSegmentKeepsItsOffsetThroughSourceUndoAndRedo() {
        val original = "\uFEFFWEBVTT\r\nX-TIMESTAMP-MAP=LOCAL:00:00:00.000,MPEGTS:900000\r\n\r\n" +
            "first-id\r\n00:00:01.000 --> 00:00:02.000\r\nfirst\r\n\r\n" +
            "X-TIMESTAMP-MAP=LOCAL:00:00:00.000,MPEGTS:1800000\r\n\r\n" +
            "second-id\r\n00:00:03.000 --> 00:00:04.000\r\nsecond\r\n"
        ActivityScenario.launch(EditorActivity::class.java).use { scenario ->
            scenario.onActivity { activity ->
                activity.parseTestSubtitle(original, "test.vtt")
                activity.enterTestSourceView()
            }
            idle()
            scenario.onActivity { activity ->
                val model = ViewModelProvider(activity)[EditorViewModel::class.java]
                val editor = activity.findViewById<SourceEditorView>(R.id.etSourceView)
                val first = model.subtitleEntries[0]
                val second = model.subtitleEntries[1]
                val snapshot = model.document.value
                val start = editor.getDocumentText().lastIndexOf("second\r\n")
                assertTrue(start >= 0)
                assertEquals(23_000L, second.startTime)

                replaceRange(editor, start, start + "second".length, "changed")

                assertEquals("changed", second.text)
                assertEquals(23_000L, second.startTime)
                assertEquals(24_000L, second.endTime)
                assertEquals(11_000L, first.startTime)
                assertSame(second, model.subtitleEntries[1])
                assertSame(snapshot, model.document.value)
                assertFalse(sourceSyncPending(activity))
                activity.edits.undo()
                assertEquals("second", second.text)
                assertEquals(23_000L, second.startTime)
                assertEquals(original, editor.getDocumentText())
                activity.edits.redo()
                assertEquals("changed", second.text)
                assertEquals(23_000L, second.startTime)
                assertSame(second, model.subtitleEntries[1])
                assertFalse(sourceSyncPending(activity))
                assertTrue(editor.isEnabled)
            }
        }
    }

    @Test fun sourceIdentifierUndoAndRedoDoNotDuplicateTheFirstCueInTheSavedVtt() {
        val original = "\uFEFFWEBVTT\r\n\r\nfirst-id\r\n00:00:01.000 --> 00:00:02.000\r\nbody\r\n"
        ActivityScenario.launch(EditorActivity::class.java).use { scenario ->
            scenario.onActivity { activity ->
                activity.parseTestSubtitle(original, "test.vtt")
                activity.enterTestSourceView()
            }
            idle()
            scenario.onActivity { activity ->
                val model = ViewModelProvider(activity)[EditorViewModel::class.java]
                val editor = activity.findViewById<SourceEditorView>(R.id.etSourceView)
                val start = original.indexOf("first-id")
                replaceRange(editor, start, start + "first-id".length, "renamed-id")
                assertEquals("renamed-id", model.subtitleEntries.single().cueIdentifier)
                assertFalse(sourceSyncPending(activity))

                activity.edits.undo()
                assertEquals("first-id", model.subtitleEntries.single().cueIdentifier)
                assertFalse(model.documentHeader.contains("first-id"))
                activity.edits.redo()
                assertEquals("renamed-id", model.subtitleEntries.single().cueIdentifier)
                assertFalse(model.documentHeader.contains("renamed-id"))
                activity.source.toggleSourceView()
            }
            awaitSourceInstallation(scenario)
            scenario.onActivity { activity ->
                val model = ViewModelProvider(activity)[EditorViewModel::class.java]
                assertFalse(model.isSourceViewMode)
                val saved = model.buildSaveContent()!!
                assertEquals(1, saved.lineSequence().count { it == "renamed-id" })
                assertEquals("renamed-id", SubtitleParser.parseVTT(saved).single().cueIdentifier)
                assertFalse(model.documentHeader.contains("renamed-id"))
            }
        }
    }

    private fun sourceSyncPending(activity: EditorActivity): Boolean =
        activity.source.sourceHistorySyncPending

    private fun awaitSourceInstallation(scenario: ActivityScenario<EditorActivity>, expectedSource: String? = null) {
        val deadline = SystemClock.elapsedRealtime() + 5_000L
        while (SystemClock.elapsedRealtime() < deadline) {
            var complete = false
            scenario.onActivity { activity ->
                val model = ViewModelProvider(activity)[EditorViewModel::class.java]
                val editor = activity.findViewById<SourceEditorView>(R.id.etSourceView)
                complete = !sourceSyncPending(activity) && !model.isSourceViewTransitioning &&
                    model.documentState.sourceViewEntriesGeneration == model.documentState.sourceViewEditGeneration &&
                    editor.isEnabled && (expectedSource == null || editor.getDocumentText() == expectedSource)
            }
            if (complete) return
            SystemClock.sleep(20L)
        }
        fail("Source parsing did not install the current generation before the timeout")
    }

    private fun assertCommittedHistory(model: EditorViewModel) {
        assertTrue(model.hasUnsavedChanges)
        assertFalse(model.sourceViewNeedsListSync)
        assertEquals(model.originalFileContent, model.sourceViewContent)
        assertEquals(model.originalFileContent, model.sourceHistoryTextSnapshot)
        assertEquals(model.subtitleEntries, model.historyEntriesSnapshot)
        assertEquals(model.subtitleEntries, model.document.value.entries)
    }

    private fun replaceRange(editor: SourceEditorView, start: Int, end: Int, replacement: String) {
        invoke(editor, "replaceDocumentRange", arrayOf(Pair::class.java, String::class.java), start to end, replacement)
    }
    private fun report(metric: String) {
        Log.i("EditorIncrementalTest", metric)
        InstrumentationRegistry.getInstrumentation().sendStatus(2, android.os.Bundle().apply {
            putString("stream", "\nEDIT_COST $metric\n")
        })
    }
    private fun invoke(target: Any, name: String, types: Array<Class<*>>, vararg arguments: Any?) =
        target.javaClass.getDeclaredMethod(name, *types).apply { isAccessible = true }.invoke(target, *arguments)
    private fun idle() {
        // Cursor/IME animations may keep the global queue non-idle indefinitely.
        // Let the submitted list diff finish, then cross one main-thread barrier.
        Thread.sleep(150L)
        InstrumentationRegistry.getInstrumentation().runOnMainSync {}
    }
    private fun source(size: Int) = buildString {
        repeat(size) { index -> append(index + 1).append("\n00:00:01,000 --> 00:00:02,000\nrow ").append(index).append("\n\n") }
    }
}
