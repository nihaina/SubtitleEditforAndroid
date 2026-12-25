package com.subtitleedit

import android.graphics.Bitmap
import android.graphics.Canvas
import android.os.SystemClock
import android.view.MotionEvent
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.subtitleedit.view.WaveformTimelineView
import com.subtitleedit.view.WaveformTimelineView.DisplayMode
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class WaveformGridTest {
    private fun withTimeline(check: WaveformTimelineView.() -> Unit) {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        instrumentation.runOnMainSync {
            val timeline = WaveformTimelineView(instrumentation.targetContext)
            try {
                timeline.layout(0, 0, 1200, 400)
                timeline.initialize(6000, emptyList())
                check(timeline)
            } finally {
                timeline.release()
            }
        }
    }

    private fun WaveformTimelineView.frame() =
        Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888).also { draw(Canvas(it)) }

    private fun WaveformTimelineView.pinchToDoubleZoom() {
        val start = SystemClock.uptimeMillis()
        val properties = Array(2) { index ->
            MotionEvent.PointerProperties().apply {
                id = index
                toolType = MotionEvent.TOOL_TYPE_FINGER
            }
        }
        fun send(action: Int, span: Float, count: Int, ms: Long) {
            val points = Array(count) { i ->
                MotionEvent.PointerCoords().apply {
                    x = width / 2f + (i - 0.5f) * span
                    y = 120f
                }
            }
            val event = MotionEvent.obtain(start, start + ms, action, count, properties, points,
                0, 0, 1f, 1f, 0, 0, android.view.InputDevice.SOURCE_TOUCHSCREEN, 0)
            try { assertTrue(onTouchEvent(event)) } finally { event.recycle() }
        }
        send(MotionEvent.ACTION_DOWN, 300f, 1, 0)
        send(MotionEvent.ACTION_POINTER_DOWN or (1 shl MotionEvent.ACTION_POINTER_INDEX_SHIFT), 300f, 2, 16)
        send(MotionEvent.ACTION_MOVE, 600f, 2, 32)
        send(MotionEvent.ACTION_CANCEL, 600f, 2, 48)
    }

    @Test fun pinchScalesBothAxesAndPanKeepsColumnsAlignedToTime() = withTimeline {
        assertFalse(options.showGrid)
        options = options.copy(showGrid = true)
        fun assertSquares(side: Int, shift: Int = 0) {
            val image = frame()
            val background = image.getPixel(5, 37)
            // The ruler ends at y = 32. Sample clear of the playhead and the waveform center.
            // Antialiasing may cover two pixels, so count only the leading edge of each line.
            val columns = (10 until 130).filter {
                image.getPixel(it, 37) != background && image.getPixel(it - 1, 37) == background
            }
            val rows = (36 until 148).filter {
                image.getPixel(5, it) != background && image.getPixel(5, it - 1) == background
            }
            assertTrue("columns=$columns", columns.size >= 3)
            assertTrue("rows=$rows", rows.size >= 2)
            assertEquals("columns=$columns", side, columns[1] - columns[0])
            assertEquals("rows=$rows", side, rows[1] - rows[0])
            assertEquals((side - shift).toFloat(), columns.first().toFloat(), 1f)
        }
        assertSquares(20)
        pinchToDoubleZoom()
        assertSquares(40)
        scrollToTime(1525L)
        assertSquares(40, shift = 10)
    }

    @Test fun longTimelinesUseLargerSquaresWithoutChangingTheTimeOrigin() = withTimeline {
        options = options.copy(showGrid = true)
        layout(0, 0, (360 * resources.displayMetrics.density).toInt(), 400)
        initialize(600_000L, emptyList())
        val image = frame()
        val background = image.getPixel(4, 36)
        val columns = (5 until width - 2).filter {
            image.getPixel(it, 36) != background && image.getPixel(it - 1, 36) == background
        }
        // At 360 dp the initial 180-second viewport has 36 five-second cells.
        assertEquals(35, columns.size)
        val rows = (5 until 120).filter {
            image.getPixel(4, 32 + it) != background && image.getPixel(4, 31 + it) == background
        }
        assertEquals(columns.filter { it < 120 }, rows)
        scrollToTime(180_000)
        val panned = frame()
        assertTrue((5 until width).all { image.getPixel(it, 36) == panned.getPixel(it, 36) })
    }

    @Test fun resizingOnlyTheWaveformKeepsTheTrackAndRulerAndRefreshesTheSpectrum() = withTimeline {
        referenceHeightPx = height
        setSubtitles(listOf(com.subtitleedit.model.SubtitleEntry(1, 500, 2500, "cue")))
        setSelectedIndices(setOf(0))
        setDisplayMode(DisplayMode.SPECTROGRAM)
        val requests = mutableListOf<Int>()
        onSpectrogramChunkRequest = { _, _, _, _, h -> requests.add(h) }
        frame()
        val (widthPx, heightPx) = requireNotNull(getSpectrogramCacheDimensions())
        assertTrue(updateSpectrogramChunk(0, Bitmap.createBitmap(widthPx, heightPx, Bitmap.Config.ARGB_8888)))
        val original = frame()
        layout(0, 0, width, 300)
        val smaller = frame()
        assertEquals(listOf(268, 168), requests)
        assertTrue(Bitmap.createBitmap(original, 0, 300, width, 100)
            .sameAs(Bitmap.createBitmap(smaller, 0, 200, width, 100)))
        assertTrue(Bitmap.createBitmap(original, 0, 0, width, 32)
            .sameAs(Bitmap.createBitmap(smaller, 0, 0, width, 32)))
    }

    @Test fun spectrogramNeverDrawsGridAndReturningToWaveformRestoresIt() = withTimeline {
        options = options.copy(showGrid = true)
        val enabled = frame()
        options = options.copy(showGrid = false)
        assertFalse(enabled.sameAs(frame()))
        setDisplayMode(DisplayMode.SPECTROGRAM)
        val loading = frame()
        options = options.copy(showGrid = true)
        assertTrue(loading.sameAs(frame()))
        val (w, h) = requireNotNull(getSpectrogramCacheDimensions())
        assertTrue(updateSpectrogramChunk(0, Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888).apply {
            eraseColor(0xff456789.toInt())
        }))
        val loaded = frame()
        options = options.copy(showGrid = false)
        assertTrue(loaded.sameAs(frame()))
        options = options.copy(showGrid = true)
        setDisplayMode(DisplayMode.WAVEFORM)
        assertTrue(enabled.sameAs(frame()))
    }
}
