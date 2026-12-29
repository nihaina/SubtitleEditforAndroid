package com.subtitleedit

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.text.Spanned
import android.text.style.BackgroundColorSpan
import android.view.MotionEvent
import android.view.View
import androidx.lifecycle.ViewModelProvider
import android.widget.TextView
import androidx.core.content.ContextCompat
import androidx.recyclerview.widget.RecyclerView
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.google.android.material.card.MaterialCardView
import com.subtitleedit.adapter.SubtitleAdapter
import com.subtitleedit.editor.EditorDocumentViews
import com.subtitleedit.editor.EditorSearchController
import com.subtitleedit.model.SubtitleEntry
import com.subtitleedit.util.SearchReplaceEngine
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class EditorSearchIncrementalTest {
    /** Include the first scan and the replace-all confirmation, outside the waveform MOVE timer. */
    @Test fun measureLargeListSearchAndReplacePreparation() {
        val rows = List(20_000) {
            SubtitleEntry(index = it + 1, startTime = it * 3_000L,
                text = if (it % 4 == 0) "needle and Needle" else "另一条字幕 $it")
        }
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        ActivityScenario.launch(EditorActivity::class.java).use { scenario ->
            lateinit var h: Harness
            scenario.onActivity {
                h = Harness(it, rows)
                h.controller.show()
                h.controller.updateReplacement("result")
            }
            fun measure(name: String, block: () -> Unit) {
                val times = List(6) {
                    var elapsed = 0L
                    scenario.onActivity {
                        val start = System.nanoTime()
                        block()
                        elapsed = System.nanoTime() - start
                    }
                    elapsed
                }.drop(1).sorted()
                instrumentation.sendStatus(2, android.os.Bundle().apply {
                    putString("stream", "\nSEARCH_COST rows=${rows.size} operation=$name medianNs=${times[2]}\n")
                })
            }
            measure("missing") {
                h.controller.updateQuery("")
                h.controller.updateQuery("找不到")
                assertTrue(h.engine.results.isEmpty())
            }
            measure("time") {
                h.controller.updateQuery("")
                h.controller.updateQuery(".000")
                assertEquals(rows.size, h.engine.results.size)
            }
            measure("text") {
                h.controller.updateQuery("")
                h.controller.updateQuery("needle")
                assertEquals(5_000, h.engine.results.size)
            }
            measure("replace-preview") {
                h.confirmCount = 0
                h.controller.replaceAll()
                assertEquals(10_000, h.confirmCount)
            }
            assertEquals("needle and Needle", rows.first().text)
        }
    }

    @Test fun touchTimingDragUnderSearchStaysLocalAndKeepsUndoRedo() {
        ActivityScenario.launch(EditorActivity::class.java).use { scenario ->
            val size = 30 // Keep history synchronous; large-document costs are measured separately.
            val source = buildString {
                repeat(size) { index ->
                    val start = index * 10_000L + 1_000L
                    append("${index + 1}\n${com.subtitleedit.util.TimeUtils.formatSRT(start)} --> ")
                    append("${com.subtitleedit.util.TimeUtils.formatSRT(start + 2_000L)}\nneedle row $index\n\n")
                }
            }
            scenario.onActivity { activity ->
                activity.parseTestSubtitle(source, "touch-drag.srt")
            }
            val deadline = android.os.SystemClock.elapsedRealtime() + 5_000L
            var installed = false
            while (!installed && android.os.SystemClock.elapsedRealtime() < deadline) {
                scenario.onActivity { installed = it.findViewById<RecyclerView>(R.id.rvSubtitles).adapter!!.itemCount == size }
                if (!installed) android.os.SystemClock.sleep(20L)
            }
            assertTrue(installed)
            scenario.onActivity { activity ->
                val model = ViewModelProvider(activity)[EditorViewModel::class.java]
                val waveform = activity.editorField<com.subtitleedit.editor.EditorMediaViews>("mediaViews").timeline
                val adapter = activity.findViewById<RecyclerView>(R.id.rvSubtitles).adapter!!
                waveform.layout(0, 0, 1_000, 400)
                waveform.initialize(10_000L, model.subtitleEntries)
                waveform.setSelectedIndices(setOf(0))
                activity.testSearch.show()
                activity.testSearch.updateQuery("needle")
                var fullRanges = 0
                val observer = object : RecyclerView.AdapterDataObserver() {
                    override fun onItemRangeChanged(start: Int, count: Int, payload: Any?) { if (count > 3) fullRanges++ }
                }
                adapter.registerAdapterDataObserver(observer)
                try {
                    val downTime = android.os.SystemClock.uptimeMillis()
                    fun touch(action: Int, x: Float, elapsed: Long) {
                        val event = MotionEvent.obtain(downTime, downTime + elapsed, action, x, 399f, 0)
                        try { assertTrue(waveform.onTouchEvent(event)) } finally { event.recycle() }
                    }
                    touch(MotionEvent.ACTION_DOWN, 200f, 0)
                    touch(MotionEvent.ACTION_MOVE, 220f, 16)
                    touch(MotionEvent.ACTION_MOVE, 240f, 32)
                    touch(MotionEvent.ACTION_UP, 240f, 48)
                    assertEquals(1_400L, model.subtitleEntries[0].startTime)
                    assertEquals(0, fullRanges)
                    activity.edits.undo()
                    assertEquals(1_000L, model.subtitleEntries[0].startTime)
                    assertNull("One gesture must make exactly one history operation", model.peekUndo())
                    activity.edits.redo()
                    assertEquals(1_400L, model.subtitleEntries[0].startTime)
                    assertEquals(0, fullRanges)
                } finally {
                    adapter.unregisterAdapterDataObserver(observer)
                }
            }
        }
    }

    @Test fun removingTheCurrentRowHighlightsItsReplacementEvenWhenThePositionIsUnchanged() {
        ActivityScenario.launch(EditorActivity::class.java).use { scenario ->
            lateinit var h: Harness
            val rows = (0..2).map { SubtitleEntry(text = "needle $it") }
            scenario.onActivity { activity ->
                h = Harness(activity, rows)
                h.document.list.adapter = h.adapter
                (h.document.list.parent as android.view.ViewGroup).removeView(h.document.list)
                activity.setContentView(h.document.list)
                h.search("needle")
            }
            InstrumentationRegistry.getInstrumentation().waitForIdleSync()
            scenario.onActivity {
                h.input = CountingList(rows.drop(1))
                h.adapter.submitList(rows.drop(1))
                h.controller.onDocumentChanged()
            }
            val deadline = android.os.SystemClock.elapsedRealtime() + 5_000L
            var installed = false
            while (!installed && android.os.SystemClock.elapsedRealtime() < deadline) {
                scenario.onActivity { installed = h.adapter.itemCount == 2 }
                if (!installed) android.os.SystemClock.sleep(20L)
            }
            assertTrue(installed)
            InstrumentationRegistry.getInstrumentation().waitForIdleSync()
            scenario.onActivity { activity ->
                val row = h.document.list.findViewHolderForAdapterPosition(0)!!.itemView
                assertEquals(ContextCompat.getColor(activity, R.color.primary_container),
                    (row as MaterialCardView).cardBackgroundColor.defaultColor)
            }
        }
    }

    @Test fun unchangedMatchesReadOnlyTheEditedRowAndDoNotRefreshSearchHighlights() = withActivity { activity ->
        val rows = MutableList(20_000) { SubtitleEntry(index = it + 1, startTime = it * 3_000L, text = "needle $it") }
        val h = Harness(activity, rows)
        h.search("needle")
        val results = h.engine.results
        h.input.reads = 0
        h.notifications.clear()
        repeat(50) {
            rows[10_000].startTime++
            h.controller.onDocumentChanged(listOf(10_000))
        }
        assertEquals(50, h.input.reads)
        assertSame(results, h.engine.results)
        assertTrue(h.notifications.isEmpty())
        assertEquals(20_000, h.engine.results.size)
    }

    @Test fun timestampMembershipChangesRetainTheCurrentOrPreviousSurvivingResult() = withActivity { activity ->
        val rows = MutableList(4) { SubtitleEntry(index = it + 1, startTime = it * 1_000L, text = "row $it") }
        rows[1].startTime++
        val h = Harness(activity, rows)
        h.search(".000")
        assertEquals(listOf(0, 2, 3), h.engine.results)
        h.controller.moveToNext()
        assertEquals(2, h.engine.currentResultPositionOrNull())
        rows[1].startTime = 1_000L
        h.controller.onDocumentChanged(listOf(1))
        assertEquals(listOf(0, 1, 2, 3), h.engine.results)
        assertEquals(2, h.engine.currentResultPositionOrNull())
        rows[2].startTime++
        rows[1].startTime++
        h.controller.onDocumentChanged(listOf(2, 1, 2))
        assertEquals(listOf(0, 3), h.engine.results)
        assertEquals(0, h.engine.currentResultPositionOrNull())
        rows[0].startTime++
        h.controller.onDocumentChanged(listOf(0))
        assertEquals(3, h.engine.currentResultPositionOrNull())
        rows[3].startTime++
        h.controller.onDocumentChanged(listOf(3))
        assertTrue(h.engine.results.isEmpty())
        assertNull(h.engine.currentResultPositionOrNull())
        assertEquals(activity.getString(R.string.search_result_position, 0, 0), h.controller.state.resultText)
    }

    @Test fun timeAndTextSearchMatchTheVisibleStartIncludingSignsAndBoundaries() = withActivity { activity ->
        val entries = listOf(
            SubtitleEntry(startTime = -1_001L, text = "我喜欢书"),
            SubtitleEntry(startTime = 360_000_000L, text = "cat!"),
            SubtitleEntry(startTime = 10_320L, text = "scatter 11:09"),
            SubtitleEntry(startTime = 91_987L, text = "CAT .000")
        )
        val h = Harness(activity, entries)
        for (caseSensitive in listOf(false, true)) {
            if (h.controller.state.matchCase != caseSensitive) h.controller.toggleMatchCase()
            for (word in listOf(false, true)) {
                if (h.controller.state.wholeWord != word) h.controller.toggleWholeWord()
                for (q in listOf("-", "-00:00", "100:", "00", ".", ".000", "11:09", "cat", "喜欢", ".*", "CAT")) {
                    h.search(q)
                    fun matches(text: String) =
                        com.subtitleedit.util.SearchTextMatcher.contains(text, q, caseSensitive, word)
                    val expected = entries.indices.filter {
                        matches(entries[it].text) ||
                            matches(com.subtitleedit.util.TimeUtils.formatForDisplay(entries[it].startTime))
                    }
                    assertEquals("query=$q case=$caseSensitive word=$word", expected, h.engine.results)
                }
            }
        }
    }

    @Test fun queryOptionsAndDocumentReplacementsInvalidateTheLocalSearchCache() = withActivity { activity ->
        val rows = mutableListOf(SubtitleEntry(text = "Cat"), SubtitleEntry(text = "scatter"), SubtitleEntry(text = "cat"))
        val h = Harness(activity, rows)
        h.search("cat")
        assertEquals(listOf(0, 1, 2), h.engine.results)
        h.controller.toggleMatchCase()
        h.controller.toggleWholeWord()
        assertEquals(listOf(2), h.engine.results)
        rows[0].text = "cat"
        h.controller.onDocumentChanged(listOf(0))
        assertEquals(listOf(0, 2), h.engine.results)
        rows.add(SubtitleEntry(text = "cat"))
        h.controller.onDocumentChanged(listOf(3))
        assertEquals(listOf(0, 2, 3), h.engine.results)
        h.input = CountingList(listOf(SubtitleEntry(text = "none"), SubtitleEntry(text = "cat")))
        h.controller.onDocumentChanged(listOf(0))
        assertEquals(listOf(1), h.engine.results)
        h.controller.updateQuery("")
        h.input.reads = 0
        h.controller.onDocumentChanged(listOf(0))
        assertEquals(0, h.input.reads)
        assertTrue(h.engine.results.isEmpty())
    }

    @Test fun compactRowsFitNarrowScreensAndRetainHighlightsAfterSelection() = withActivity { activity ->
        val h = Harness(activity, listOf(
            SubtitleEntry(100_031, 1000, 3000, "needle\n2\n3\n4\n5\n6"),
            SubtitleEntry(100_032, 2000, 4000, "next")
        ))
        val adapter = h.adapter
        adapter.compactList = true
        adapter.subtitleLines = 5
        adapter.setHasPlayableMedia(true)
        val holder = adapter.onCreateViewHolder(h.document.list, adapter.getItemViewType(0))
        adapter.onBindViewHolder(holder, 0)
        val item = holder.itemView
        val width = (296 * activity.resources.displayMetrics.density).toInt()
        item.measure(View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED))
        item.layout(0, 0, width, item.measuredHeight)
        for (id in listOf(R.id.tvIndex, R.id.tvStartTime, R.id.tvEndTime)) {
            val label = item.findViewById<TextView>(id)
            assertEquals(label.length(), label.layout.getLineEnd(0))
            assertTrue(label.paint.measureText(label.text.toString()) <= label.width - label.paddingStart - label.paddingEnd)
        }
        val body = item.findViewById<TextView>(R.id.tvSubtitleText)
        assertEquals(5, body.lineCount)
        assertEquals(activity.getColor(R.color.error), item.findViewById<TextView>(R.id.tvEndTime).currentTextColor)
        fun checkBackground(payload: String, color: Int) {
            adapter.onBindViewHolder(holder, 0, mutableListOf(payload))
            assertTrue(item.isSelected)
            assertEquals(activity.getColor(color), (item.background as android.graphics.drawable.ColorDrawable).color)
        }
        adapter.toggleSelection(0)
        checkBackground(SubtitleAdapter.PAYLOAD_SELECTION, R.color.editor_subtitle_selected)
        adapter.highlightCurrentPlaying(0)
        checkBackground(SubtitleAdapter.PAYLOAD_PLAYING, R.color.playing_highlight)
        adapter.highlightSearchResult(0, "needle")
        checkBackground(SubtitleAdapter.PAYLOAD_SEARCH_HIGHLIGHT, R.color.primary_container)
        assertTrue(body.text is Spanned)
        adapter.clearSearchHighlight()
        checkBackground(SubtitleAdapter.PAYLOAD_SEARCH_HIGHLIGHT, R.color.playing_highlight)
        adapter.clearPlayingHighlight()
        checkBackground(SubtitleAdapter.PAYLOAD_PLAYING, R.color.editor_subtitle_selected)
        adapter.setHasPlayableMedia(false)
        adapter.onBindViewHolder(holder, 1)
        assertFalse(item.isSelected)
        assertEquals(Color.TRANSPARENT, (item.background as android.graphics.drawable.ColorDrawable).color)
        assertEquals(View.GONE, item.findViewById<View>(R.id.btnJumpToTime).visibility)
        assertEquals(View.GONE, item.findViewById<View>(R.id.btnSetTime).visibility)
        assertEquals(View.VISIBLE, item.findViewById<View>(R.id.tvIndex).visibility)
    }

    @Test fun cardHighlightsStayInsideTheOutlineAndResetOnReuse() = withActivity { activity ->
        val h = Harness(activity, listOf(SubtitleEntry(text = "needle"), SubtitleEntry(text = "other")))
        val adapter = h.adapter
        val holder = adapter.onCreateViewHolder(h.document.list, adapter.getItemViewType(0))
        val card = holder.itemView as MaterialCardView
        val originalShape = card.background
        adapter.onBindViewHolder(holder, 0)
        val width = (320 * activity.resources.displayMetrics.density).toInt()
        card.measure(View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED))
        card.layout(0, 0, width, card.measuredHeight)
        val bitmap = Bitmap.createBitmap(width, card.height, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        fun checkFill(color: Int, selected: Boolean) {
            assertSame(originalShape, card.background)
            assertEquals(selected, card.isSelected)
            assertEquals(color, card.cardBackgroundColor.defaultColor)
            val stroke = requireNotNull(card.strokeColorStateList)
            val expectedStroke = if (selected) R.color.primary else R.color.outline_variant
            assertEquals(activity.getColor(expectedStroke), stroke.getColorForState(card.drawableState, 0))
            bitmap.eraseColor(Color.TRANSPARENT)
            card.draw(canvas)
            for (x in listOf(0, width - 1)) for (y in listOf(0, card.height - 1)) {
                assertEquals("corner ($x, $y)", Color.TRANSPARENT, bitmap.getPixel(x, y))
            }
            assertEquals(color, bitmap.getPixel(width / 2, (card.radius / 2).toInt()))
        }
        fun update(payload: String) = adapter.onBindViewHolder(holder, 0, mutableListOf(payload))
        try {
            val blue = activity.getColor(R.color.editor_subtitle_selected)
            val yellow = activity.getColor(R.color.playing_highlight)
            checkFill(Color.TRANSPARENT, false)
            adapter.toggleSelection(0)
            update(SubtitleAdapter.PAYLOAD_SELECTION)
            checkFill(blue, true)
            adapter.highlightCurrentPlaying(0)
            update(SubtitleAdapter.PAYLOAD_PLAYING)
            checkFill(yellow, true)
            adapter.highlightSearchResult(0, "needle")
            update(SubtitleAdapter.PAYLOAD_SEARCH_HIGHLIGHT)
            checkFill(activity.getColor(R.color.primary_container), true)
            adapter.clearSearchHighlight()
            update(SubtitleAdapter.PAYLOAD_SEARCH_HIGHLIGHT)
            checkFill(yellow, true)
            adapter.clearSelection()
            update(SubtitleAdapter.PAYLOAD_SELECTION)
            checkFill(yellow, false)
            adapter.onBindViewHolder(holder, 1)
            checkFill(Color.TRANSPARENT, false)
        } finally {
            bitmap.recycle()
        }
    }

    @Test fun waveformSelectedRowsUseSelectedInfoWithoutListSelection() = withActivity { activity ->
        val h = Harness(activity, listOf(SubtitleEntry(1, 1000, 3000, "waveform row")))
        val adapter = h.adapter
        adapter.compactList = true
        adapter.setHasPlayableMedia(true)
        adapter.selectedShowTimestamps = false
        adapter.selectedShowIndex = false
        adapter.selectedWaveformPositions = setOf(0)
        val holder = adapter.onCreateViewHolder(h.document.list, adapter.getItemViewType(0))
        adapter.onBindViewHolder(holder, 0)
        val item = holder.itemView
        assertFalse(item.isSelected)
        assertEquals(View.GONE, item.findViewById<View>(R.id.tvStartTime).visibility)
        assertEquals(View.GONE, item.findViewById<View>(R.id.tvIndex).visibility)
        assertEquals(View.VISIBLE, item.findViewById<View>(R.id.tvSubtitleText).visibility)
        assertTrue(item.findViewById<View>(R.id.tvSubtitleText).parent === item.findViewById<View>(R.id.subtitleTimeRow))
    }

    @Test fun cardRowsKeepTextImmediatelyBelowTimestampRowAndActionsAtTop() = withActivity { activity ->
        val h = Harness(activity, listOf(SubtitleEntry(1, 1000, 3000, "card row")))
        val adapter = h.adapter
        adapter.setHasPlayableMedia(true)
        adapter.actionButtonsHorizontal = false
        val holder = adapter.onCreateViewHolder(h.document.list, adapter.getItemViewType(0))
        adapter.onBindViewHolder(holder, 0)
        val item = holder.itemView
        val width = (360 * activity.resources.displayMetrics.density).toInt()
        item.measure(View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED))
        item.layout(0, 0, width, item.measuredHeight)
        val time = item.findViewById<View>(R.id.subtitleTimeRow)
        val text = item.findViewById<View>(R.id.tvSubtitleText)
        val actions = item.findViewById<View>(R.id.subtitleActions)
        fun bounds(view: View): android.graphics.Rect = android.graphics.Rect().also {
            view.getDrawingRect(it)
            (item as android.view.ViewGroup).offsetDescendantRectToMyCoords(view, it)
        }
        val timeBounds = bounds(time)
        val textBounds = bounds(text)
        val actionBounds = bounds(actions)
        assertEquals(timeBounds.bottom + (4 * activity.resources.displayMetrics.density).toInt(), textBounds.top)
        val contentCenter = (timeBounds.top + textBounds.bottom) / 2f
        val actionCenter = (actionBounds.top + actionBounds.bottom) / 2f
        assertEquals(item.height / 2f, contentCenter, 1f)
        assertEquals(contentCenter, actionCenter, 1f)

        adapter.actionButtonsHorizontal = true
        adapter.onBindViewHolder(holder, 0)
        item.measure(View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED))
        item.layout(0, 0, width, item.measuredHeight)
        val horizontalTimeBounds = bounds(time)
        val horizontalActionBounds = bounds(actions)
        assertEquals(horizontalTimeBounds.top, horizontalActionBounds.top)
        assertTrue(item.findViewById<View>(R.id.btnSetTime).left > item.findViewById<View>(R.id.btnJumpToTime).left)
    }

    @Test fun highlightChangesTouchOnlyOldAndNewRowsAndKeepPlaybackAndTextSpansCorrect() = withActivity { activity ->
        val h = Harness(activity, listOf(SubtitleEntry(text = "needle zero"), SubtitleEntry(text = "needle one")))
        val adapter = h.adapter
        val holders = (0..1).map { adapter.onCreateViewHolder(h.document.list, 0) }
        h.notifications.clear()
        adapter.highlightSearchResult(0, "needle")
        assertEquals(listOf(Triple(0, 1, SubtitleAdapter.PAYLOAD_SEARCH_HIGHLIGHT)), h.notifications)
        adapter.onBindViewHolder(holders[0], 0)
        val card = holders[0].itemView as MaterialCardView
        val firstText = card.findViewById<TextView>(R.id.tvSubtitleText)
        assertEquals(1, (firstText.text as Spanned).getSpans(0, firstText.length(), BackgroundColorSpan::class.java).size)
        h.notifications.clear()
        adapter.highlightSearchResult(0, "needle")
        assertTrue(h.notifications.isEmpty())
        adapter.highlightCurrentPlaying(0)
        adapter.onBindViewHolder(holders[0], 0, mutableListOf(SubtitleAdapter.PAYLOAD_PLAYING))
        assertEquals(ContextCompat.getColor(activity, R.color.primary_container),
            card.cardBackgroundColor.defaultColor)
        h.notifications.clear()
        adapter.highlightSearchResult(1, "needle")
        assertEquals(setOf(0, 1), h.notifications.map { it.first }.toSet())
        adapter.onBindViewHolder(holders[0], 0, mutableListOf(SubtitleAdapter.PAYLOAD_SEARCH_HIGHLIGHT))
        assertEquals(ContextCompat.getColor(activity, R.color.playing_highlight),
            card.cardBackgroundColor.defaultColor)
        assertFalse(firstText.text is Spanned && (firstText.text as Spanned)
            .getSpans(0, firstText.length(), BackgroundColorSpan::class.java).isNotEmpty())
        h.notifications.clear()
        adapter.clearSearchHighlight()
        assertEquals(listOf(Triple(1, 1, SubtitleAdapter.PAYLOAD_SEARCH_HIGHLIGHT)), h.notifications)
        h.notifications.clear()
        adapter.clearSearchHighlight()
        assertTrue(h.notifications.isEmpty())
    }

    private class CountingList(private val rows: List<SubtitleEntry>) : AbstractList<SubtitleEntry>() {
        var reads = 0
        override val size get() = rows.size
        override fun get(index: Int): SubtitleEntry { reads++; return rows[index] }
    }

    private class Harness(activity: EditorActivity, rows: List<SubtitleEntry>) {
        val document = EditorDocumentViews(activity)
        var input = CountingList(rows)
        val adapter = SubtitleAdapter({ _, _ -> }, { _, _ -> }, { _, _, _ -> },
            { _, _ -> }, { _, _ -> }, { _, _ -> })
        val notifications = mutableListOf<Triple<Int, Int, Any?>>()
        var confirmCount = 0
        val controller = EditorSearchController(activity, document, adapter, { false }, { false }, { input },
            {}, { 0 }, { count, _ -> confirmCount = count }, {})
        val engine get() = controller.javaClass.getDeclaredField("engine").apply { isAccessible = true }.get(controller) as SearchReplaceEngine
        init {
            document.list.layoutManager = androidx.recyclerview.widget.LinearLayoutManager(activity)
            adapter.submitList(rows.toList())
            adapter.registerAdapterDataObserver(object : RecyclerView.AdapterDataObserver() {
                override fun onItemRangeChanged(start: Int, count: Int, payload: Any?) { notifications += Triple(start, count, payload) }
            })
        }
        fun search(query: String) { controller.show(); controller.updateQuery(query) }
    }

    private fun withActivity(block: (EditorActivity) -> Unit) {
        ActivityScenario.launch(EditorActivity::class.java).use { scenario -> scenario.onActivity(block) }
    }
}
