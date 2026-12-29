package com.subtitleedit

import android.content.Intent
import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.Rect
import android.graphics.SurfaceTexture
import android.os.SystemClock
import android.view.ContextThemeWrapper
import android.view.InputDevice
import android.view.MotionEvent
import android.view.View
import android.widget.TextView
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createEmptyComposeRule
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.ViewModelProvider
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.arthenica.ffmpegkit.FFmpegKit
import com.arthenica.ffmpegkit.ReturnCode
import com.google.android.material.card.MaterialCardView
import com.subtitleedit.adapter.SubtitleAdapter
import com.subtitleedit.editor.EditorDocumentViews
import com.subtitleedit.editor.EditorMediaType
import com.subtitleedit.editor.EditorMediaViews
import com.subtitleedit.editor.EditorPlaybackController
import com.subtitleedit.editor.EditorWaveformController
import com.subtitleedit.model.SubtitleEntry
import com.subtitleedit.ui.components.AppScrollbarStyle
import com.subtitleedit.util.SettingsManager
import com.subtitleedit.util.TimeUtils
import com.subtitleedit.util.settings.EditorAppearanceSettings
import com.subtitleedit.util.settings.WaveformSettings
import com.subtitleedit.util.settings.WaveformTapAction
import com.subtitleedit.util.settings.ExtractAudioFormat
import com.subtitleedit.mpv.MPVLib
import com.subtitleedit.view.SourceEditorView
import com.subtitleedit.view.WaveformTimelineView
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/** Muted fixtures only. Exercise the actual MPV engine and the Compose touch/seek paths. */
@RunWith(AndroidJUnit4::class)
class EditorMediaComposeTest {
    @get:Rule val compose = createEmptyComposeRule()
    private val context get() = InstrumentationRegistry.getInstrumentation().targetContext
    private fun surfaces(activity: EditorActivity) = activity.editorField<EditorMediaViews>("mediaViews")
    private fun player(activity: EditorActivity) = activity.editorField<EditorPlaybackController>("playbackController")
    private fun model(activity: EditorActivity) = ViewModelProvider(activity)[EditorViewModel::class.java]

    private fun withMedia(video: Boolean, block: (ActivityScenario<EditorActivity>) -> Unit) {
        val root = File(context.cacheDir, "editor-media-" + System.nanoTime()).apply { check(mkdir()) }
        try {
            val fixture = File(root, if (video) "sample.mp4" else "sample.wav")
            val subtitles = File(root, "sample.srt").apply {
                writeText("1\n00:00:00,000 --> 00:00:03,000\nfirst\n\n2\n00:00:04,000 --> 00:00:14,000\nsecond\n")
            }
            val args = buildList {
                if (video) addAll(listOf("-f", "lavfi", "-i", "testsrc2=size=160x90:rate=15"))
                addAll(listOf("-f", "lavfi", "-i", "anullsrc=r=16000:cl=mono", "-t", "20"))
                if (video) addAll(listOf("-c:v", "mpeg4", "-c:a", "aac")) else addAll(listOf("-c:a", "pcm_s16le"))
                add(fixture.path)
            }
            val result = FFmpegKit.executeWithArguments(args.toTypedArray())
            assertTrue(result.getAllLogsAsString().takeLast(500), ReturnCode.isSuccess(result.getReturnCode()))
            val intent = Intent(context, EditorActivity::class.java)
                .putExtra(EditorActivity.EXTRA_FILE_PATH, fixture.path)
                .putExtra(EditorActivity.EXTRA_SUBTITLE_FILE_PATH, subtitles.path)
                .putExtra(EditorActivity.EXTRA_MEDIA_TYPE, if (video) EditorMediaType.VIDEO.name else EditorMediaType.AUDIO.name)
            ActivityScenario.launch<EditorActivity>(intent).use { scenario ->
                scenario.await {
                    player(it).controlsEnabled && player(it).durationMs > 18_000 &&
                        surfaces(it).timeline.width > 0 && surfaces(it).timeline.getSubtitles().size == 2
                }
                block(scenario)
            }
        } finally {
            root.deleteRecursively()
        }
    }

    private fun ActivityScenario<EditorActivity>.await(check: (EditorActivity) -> Boolean) {
        compose.waitUntil(20_000) {
            var ready = false
            onActivity { ready = check(it) }
            ready
        }
    }

    private fun clickIcon(description: Int) {
        compose.onNodeWithContentDescription(context.getString(description)).performClick()
    }

    private fun tapVideoCenter(scenario: ActivityScenario<EditorActivity>) {
        val rect = Rect()
        scenario.onActivity { assertTrue(surfaces(it).video.getGlobalVisibleRect(rect)) }
        tap(rect.exactCenterX(), rect.exactCenterY())
    }

    private fun tap(x: Float, y: Float) {
        val down = SystemClock.uptimeMillis()
        for (action in listOf(MotionEvent.ACTION_DOWN, MotionEvent.ACTION_UP)) {
            val event = MotionEvent.obtain(down, SystemClock.uptimeMillis(), action, x, y, 0)
            try {
                event.source = InputDevice.SOURCE_TOUCHSCREEN
                InstrumentationRegistry.getInstrumentation().sendPointerSync(event)
            } finally {
                event.recycle()
            }
        }
    }

    @Test fun compactRowsFillTheWidthAndShrinkIconsWithoutShrinkingTouchTargets() {
        InstrumentationRegistry.getInstrumentation().runOnMainSync {
            val themed = ContextThemeWrapper(context, R.style.Theme_SubtitleEditforAndroid)
            val document = EditorDocumentViews(themed)
            val list = document.list
            list.itemAnimator = null
            val adapter = SubtitleAdapter({ _, _ -> }, { _, _ -> }, { _, _, _ -> },
                { _, _ -> }, { _, _ -> }, { _, _ -> }, hasPlayableMedia = true)
            list.layoutManager = LinearLayoutManager(themed)
            list.adapter = adapter
            adapter.submitList(List(30) { i -> SubtitleEntry(i + 1, i * 2000L, i * 2000L + 1600, "第 ${i + 1} 条字幕") })
            adapter.toggleSelection(2)
            val density = themed.resources.displayMetrics.density
            fun render(compact: Boolean): View {
                adapter.compactList = compact
                document.updateListInset(hasMedia = true, compact = compact)
                fun spec(dp: Int) = View.MeasureSpec.makeMeasureSpec((dp * density).toInt(), View.MeasureSpec.EXACTLY)
                list.measure(spec(360), spec(360))
                list.layout(0, 0, list.measuredWidth, list.measuredHeight)
                return requireNotNull(list.findViewHolderForAdapterPosition(0)).itemView
            }
            fun assertButtonSize(row: View, id: Int, iconSizeDp: Int) {
                val button = row.findViewById<View>(id)
                assertEquals(32 * density, button.width.toFloat(), 1f)
                assertEquals(32 * density, button.height.toFloat(), 1f)
                val iconWidth = button.width - button.paddingLeft - button.paddingRight
                val iconHeight = button.height - button.paddingTop - button.paddingBottom
                assertEquals(iconSizeDp * density, iconWidth.toFloat(), 1.5f)
                assertEquals(iconSizeDp * density, iconHeight.toFloat(), 1.5f)
            }
            val ids = listOf(R.id.btnJumpToTime, R.id.btnSetTime)
            val card = render(false)
            for (id in ids) assertButtonSize(card, id, 32)
            val margin = card.left
            assertTrue(margin > 0)
            val compact = render(true)
            assertEquals(0, compact.left)
            assertEquals(list.width, compact.right)
            for (id in ids) assertButtonSize(compact, id, 28)
            val pencil = compact.findViewById<View>(R.id.btnSetTime)
            val bounds = Rect()
            pencil.getDrawingRect(bounds)
            list.offsetDescendantRectToMyCoords(pencil, bounds)
            val thumbLeft = list.width - (AppScrollbarStyle.EdgeMargin + AppScrollbarStyle.ThumbWidth) * density
            assertTrue(bounds.right < thumbLeft)
            assertEquals(12 * density, (list.width - bounds.right).toFloat(), 1f)
            val play = compact.findViewById<View>(R.id.btnJumpToTime)
            assertEquals(play.right, pencil.left)
            assertEquals(play.top, pencil.top)
            assertTrue(list.canScrollVertically(1))
            list.showDragThumb()
            val bitmap = Bitmap.createBitmap(list.width, list.height, Bitmap.Config.ARGB_8888)
            list.draw(android.graphics.Canvas(bitmap))
            bitmap.recycle()
            val now = SystemClock.uptimeMillis()
            val down = MotionEvent.obtain(now, now, MotionEvent.ACTION_DOWN, bounds.exactCenterX(), bounds.exactCenterY(), 0)
            try {
                assertFalse(list.onInterceptTouchEvent(down))
                down.setLocation(bounds.right - 1f, bounds.exactCenterY())
                assertFalse(list.onInterceptTouchEvent(down))
                down.setLocation(thumbLeft + AppScrollbarStyle.ThumbWidth * density / 2, bounds.exactCenterY())
                assertTrue(list.onInterceptTouchEvent(down))
                adapter.actionButtonsHorizontal = false
                render(true)
                assertEquals(play.left, pencil.left)
                assertEquals(play.bottom, pencil.top)
                adapter.listShowTimestamps = false
                adapter.listShowIndex = false
                adapter.listShowJump = false
                adapter.listShowSetTime = false
                val text = render(true).findViewById<View>(R.id.tvSubtitleText)
                val body = Rect()
                text.getDrawingRect(body)
                list.offsetDescendantRectToMyCoords(text, body)
                down.setLocation(bounds.right - 1f, body.exactCenterY())
                assertFalse("The old button edge belongs to the row", list.onInterceptTouchEvent(down))
                down.setLocation(thumbLeft + AppScrollbarStyle.ThumbWidth * density / 2, body.exactCenterY())
                assertTrue(list.onInterceptTouchEvent(down))
            } finally { down.recycle() }
            assertEquals(margin, render(false).left)
        }
    }

    @Test fun hiddenActionsLeaveTheirTouchAreaForSelectionInBothListStyles() {
        ActivityScenario.launch(EditorActivity::class.java).use { scenario ->
            fun list(a: EditorActivity) = a.findViewById<RecyclerView>(R.id.rvSubtitles)
            fun adapter(a: EditorActivity) = list(a).adapter as SubtitleAdapter
            scenario.onActivity { a ->
                a.parseTestSubtitle("1\n00:00:01,000 --> 00:00:03,000\n" + "长字幕".repeat(30) + "\n", "touch.srt")
                adapter(a).apply {
                    listShowTimestamps = false
                    listShowIndex = false
                    selectedShowTimestamps = false
                    selectedShowIndex = false
                    selectedShowJump = false
                    selectedShowSetTime = false
                }
            }
            fun bounds(id: Int): Rect {
                val result = Rect()
                scenario.await { a ->
                    val list = list(a)
                    val row = list.findViewHolderForAdapterPosition(0)?.itemView
                    a.hasWindowFocus() && !list.hasPendingAdapterUpdates() && !list.isLayoutRequested && !list.isAnimating &&
                        row?.findViewById<View>(id)?.getGlobalVisibleRect(result) == true
                }
                return result
            }
            fun tapRow(x: Int, selected: Boolean) {
                tap(x.toFloat(), bounds(R.id.tvSubtitleText).exactCenterY())
                compose.waitForIdle()
                compose.onNodeWithText("编辑字幕文本").assertDoesNotExist()
                scenario.onActivity { assertEquals("tap at x=$x", selected, adapter(it).isSelected(0)) }
            }
            for (compact in listOf(false, true)) for (horizontal in listOf(true, false)) {
                scenario.onActivity { a ->
                    adapter(a).apply {
                        compactList = compact
                        actionButtonsHorizontal = horizontal
                        setHasPlayableMedia(true)
                        listShowJump = true
                        listShowSetTime = true
                    }
                }
                val editEnd = bounds(R.id.tvSubtitleText).right
                val jumpX = bounds(R.id.btnJumpToTime).centerX()
                if (horizontal) {
                    scenario.onActivity { adapter(it).listShowSetTime = false }
                    tapRow(editEnd, selected = true)
                    tapRow(jumpX, selected = false)
                }
                scenario.onActivity { a ->
                    adapter(a).listShowJump = false
                    adapter(a).listShowSetTime = false
                }
                val hidden = bounds(R.id.tvSubtitleText)
                assertTrue(hidden.right > editEnd)
                tapRow(editEnd, selected = true)
                tapRow(jumpX, selected = false)
                tap(editEnd - 1f, bounds(R.id.tvSubtitleText).exactCenterY())
                compose.onNodeWithText("编辑字幕文本").assertIsDisplayed()
                compose.onNodeWithText(context.getString(R.string.cancel)).performClick()

                // Subtitle-only documents have no actions even if the user enabled both.
                scenario.onActivity { a ->
                    adapter(a).setHasPlayableMedia(false)
                    adapter(a).listShowJump = true
                    adapter(a).listShowSetTime = true
                }
                tapRow(jumpX, selected = true)
                tapRow(editEnd, selected = false)
            }
        }
    }

    @Test fun compactListCentersTheNumberAcrossTheEntireCueAndKeepsSelectionWhenSwitching() {
        val settings = SettingsManager.getInstance(context)
        val old = settings.editorAppearance
        val source = "WEBVTT\n\n00:00:00.000 --> 00:00:01.600\nFirst\n\n" +
            "intro\n00:00:02.000 --> 00:00:03.600\nSecond\n\n" +
            "00:00:04.000 --> 00:00:05.600\nThird\nContinued\n"
        fun list(a: EditorActivity) = a.findViewById<RecyclerView>(R.id.rvSubtitles)
        fun row(a: EditorActivity, i: Int) = list(a).findViewHolderForAdapterPosition(i)?.itemView
        fun assertCentered(item: View, child: View) {
            val location = IntArray(2)
            item.getLocationInWindow(location)
            val middle = location[1] + item.height / 2f
            child.getLocationInWindow(location)
            assertEquals(middle, location[1] + child.height / 2f, 1f)
            if (child is TextView) assertEquals(android.view.Gravity.CENTER, child.gravity)
        }
        try {
            settings.editorAppearance = EditorAppearanceSettings()
            withMedia(false) { scenario ->
                scenario.onActivity { it.parseTestSubtitle(source, "compact.vtt") }
                scenario.await { list(it).adapter?.itemCount == 3 && row(it, 2) != null }
                var cardHeight = 0
                scenario.onActivity { cardHeight = requireNotNull(row(it, 0)).height }
                fun switchStyle(compact: Boolean) {
                    scenario.moveToState(Lifecycle.State.CREATED)
                    settings.editorAppearance = settings.editorAppearance.copy(compactList = compact)
                    scenario.moveToState(Lifecycle.State.RESUMED)
                    scenario.await {
                        val item = row(it, 2) ?: return@await false
                        !list(it).hasPendingAdapterUpdates() && item.height > 0 &&
                            (item is MaterialCardView) != compact
                    }
                }
                switchStyle(true)
                var multipleHeight = 0
                scenario.onActivity { activity ->
                    val single = requireNotNull(row(activity, 0))
                    assertTrue(single.height < cardHeight)
                    for (i in 0..2) {
                        val item = requireNotNull(row(activity, i))
                        val index = item.findViewById<TextView>(R.id.tvIndex)
                        assertCentered(item, index)
                        assertEquals((i + 1).toString(), index.text.toString())
                        assertEquals(i == 1, item.findViewById<View>(R.id.tvFormatMetadata).isShown)
                        val jump = item.findViewById<View>(R.id.btnJumpToTime)
                        val set = item.findViewById<View>(R.id.btnSetTime)
                        assertTrue(jump.isShown && set.isShown && jump.right <= set.left)
                        assertEquals(jump.top, set.top)
                        for (id in listOf(R.id.tvStartTime, R.id.tvEndTime)) {
                            val time = item.findViewById<TextView>(id)
                            assertEquals(time.length(), time.layout.getLineEnd(0))
                        }
                    }
                    val multi = requireNotNull(row(activity, 2))
                    multipleHeight = multi.height
                    assertTrue(multipleHeight > single.height)
                    assertTrue(multi.performClick())
                }
                scenario.await { row(it, 2)?.isSelected == true }
                scenario.onActivity {
                    val item = requireNotNull(row(it, 2))
                    assertEquals(multipleHeight, item.height)
                    val index = item.findViewById<TextView>(R.id.tvIndex)
                    assertTrue(index.isShown)
                    assertCentered(item, index)
                    assertEquals("3", index.text.toString())
                    assertEquals(it.getColor(R.color.editor_subtitle_selected),
                        (item.background as android.graphics.drawable.ColorDrawable).color)
                }
                switchStyle(false)
                var selectedHeight = 0
                scenario.onActivity {
                    assertEquals(setOf(2), (list(it).adapter as SubtitleAdapter).getSelectedPositions())
                    val item = requireNotNull(row(it, 2))
                    assertTrue(item.isSelected)
                    assertTrue(item.findViewById<View>(R.id.tvIndex).isShown)
                    assertEquals(it.getColor(R.color.editor_subtitle_selected),
                        (item as MaterialCardView).cardBackgroundColor.defaultColor)
                    selectedHeight = item.height
                    item.performClick()
                    assertFalse(model(it).hasUnsavedChanges)
                }
                scenario.await { row(it, 2)?.isSelected == false }
                scenario.onActivity { assertEquals(selectedHeight, requireNotNull(row(it, 2)).height) }

                scenario.moveToState(Lifecycle.State.CREATED)
                settings.editorAppearance = settings.editorAppearance.copy(compactList = true, subtitleIndexRight = true)
                scenario.moveToState(Lifecycle.State.RESUMED)
                scenario.await {
                    val item = row(it, 0) ?: return@await false
                    !list(it).hasPendingAdapterUpdates() && item.findViewById<View>(R.id.tvIndex).right >= item.width - 1
                }
                scenario.onActivity {
                    val item = requireNotNull(row(it, 0))
                    val index = item.findViewById<View>(R.id.tvIndex)
                    val text = item.findViewById<View>(R.id.tvSubtitleText)
                    assertTrue(index.right >= item.width - 1)
                    assertTrue(text.right <= index.left)
                }
            }
        } finally {
            settings.editorAppearance = old
        }
    }

    @Test fun appearanceChangesResizeMediaAndLimitPreviewWithoutChangingTextOrSubtitleBlocks() {
        val settings = SettingsManager.getInstance(context)
        val original = settings.editorAppearance
        val text = "one\ntwo\nthree\nfour\nfive\nsix"
        fun preview(activity: EditorActivity) = activity.findViewById<RecyclerView>(R.id.rvSubtitles)
            .findViewHolderForAdapterPosition(0)?.itemView?.findViewById<TextView>(R.id.tvSubtitleText)
        try {
            settings.editorAppearance = EditorAppearanceSettings()
            withMedia(true) { scenario ->
                scenario.onActivity { it.parseTestSubtitle("1\n00:00:01,000 --> 00:00:09,000\n$text\n", "preview.srt") }
                scenario.await { preview(it)?.text?.toString() == text && preview(it)?.lineCount == 2 }
                var initialTrack = 0
                fun trackHeight(activity: EditorActivity): Int {
                    val view = surfaces(activity).timeline
                    val frame = Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888)
                    view.draw(android.graphics.Canvas(frame))
                    val x = view.width / 3
                    val pixels = (0 until view.height).count { frame.getPixel(x, it) == 0xff4caf50.toInt() }
                    frame.recycle()
                    return pixels
                }
                scenario.onActivity {
                    initialTrack = trackHeight(it)
                    assertTrue(initialTrack > 0)
                }
                for (appearance in listOf(EditorAppearanceSettings(120, 96, 1), EditorAppearanceSettings(150, 225, 5))) {
                    scenario.moveToState(Lifecycle.State.CREATED)
                    settings.editorAppearance = appearance
                    scenario.moveToState(Lifecycle.State.RESUMED)
                    scenario.await {
                        val density = it.resources.displayMetrics.density
                        kotlin.math.abs(surfaces(it).viewport.height - appearance.videoHeightDp * density) <= 1 &&
                            kotlin.math.abs(surfaces(it).timeline.height - appearance.waveformHeightDp * density) <= 1 &&
                            preview(it)?.lineCount == appearance.subtitleLines
                    }
                    scenario.onActivity {
                        assertEquals(initialTrack, trackHeight(it))
                        assertEquals(text, preview(it)?.text?.toString())
                        assertEquals(text, model(it).subtitleEntries.single().text)
                    }
                }
                scenario.moveToState(Lifecycle.State.CREATED)
                settings.editorAppearance = EditorAppearanceSettings(600, 96, 3)
                scenario.moveToState(Lifecycle.State.RESUMED)
                // RecyclerView can rebind before the Compose media panel completes its layout.
                scenario.await {
                    val density = it.resources.displayMetrics.density
                    preview(it)?.lineCount == 3 && surfaces(it).viewport.height > 150 * density &&
                        kotlin.math.abs(surfaces(it).timeline.height - 96 * density) <= 1
                }
                scenario.onActivity {
                    val density = it.resources.displayMetrics.density
                    assertEquals(96 * density, surfaces(it).timeline.height.toFloat(), 1f)
                    assertTrue(surfaces(it).viewport.height <= 600 * density + 1)
                    assertTrue(it.findViewById<RecyclerView>(R.id.rvSubtitles).height > 0)
                    assertEquals(initialTrack, trackHeight(it))
                }
            }
        } finally {
            settings.editorAppearance = original
        }
    }

    @Test fun fullscreenAndMixedVideoRetainTheEngineAndReturnToSelectedRows() = withMedia(true) { scenario ->
        lateinit var initial: EditorMediaViews
        lateinit var list: RecyclerView
        lateinit var texture: SurfaceTexture
        fun mixedLayersAligned(): Boolean {
            val timeline = Rect()
            val video = Rect()
            return initial.timeline.getGlobalVisibleRect(timeline) &&
                initial.video.getGlobalVisibleRect(video) && timeline == video
        }
        scenario.await { surfaces(it).video.isAvailable }
        scenario.onActivity {
            initial = surfaces(it)
            list = it.findViewById(R.id.rvSubtitles)
            assertSame(initial.viewport, initial.video.parent)
            texture = requireNotNull(initial.video.surfaceTexture)
        }
        // Seek off the first keyframe so an output restart cannot pass as ordinary jitter.
        compose.onNodeWithContentDescription("播放进度").performTouchInput { click(center) }
        scenario.await { player(it).currentPositionMs in 9_000L..11_000L }
        clickIcon(R.string.editor_video_play)
        scenario.await { player(it).isCurrentlyPlaying && player(it).currentPositionMs > 10_200L }
        // A slow decoder can outlast the inline auto-hide delay. Exercise the same tap
        // that a user needs when the seek bar and More menu have faded out.
        val more = context.getString(R.string.editor_video_more)
        compose.waitUntil(8_000) { compose.onAllNodesWithContentDescription(more).fetchSemanticsNodes().isEmpty() }
        scenario.onActivity {
            assertTrue(player(it).isCurrentlyPlaying)
            assertFalse(player(it).videoControlsVisible)
        }
        tapVideoCenter(scenario)
        scenario.await { player(it).videoControlsVisible }
        clickIcon(R.string.editor_video_more)
        compose.onNodeWithText(context.getString(R.string.editor_video_mixed_display)).performClick()
        scenario.await { model(it).isVideoMixed && mixedLayersAligned() }
        scenario.onActivity {
            assertSame(texture, initial.video.surfaceTexture)
            assertEquals(0.5f, initial.timeline.alpha)
        }
        clickIcon(R.string.editor_video_fullscreen)
        scenario.await {
            model(it).isVideoFullscreen && initial.video.parent === initial.viewport &&
                initial.video.isAvailable && it.resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE
        }
        scenario.onActivity {
            assertSame(initial.video, surfaces(it).video)
            assertSame(texture, initial.video.surfaceTexture)
            assertSame(list, it.findViewById(R.id.rvSubtitles))
            assertTrue(player(it).isCurrentlyPlaying)
            it.onBackPressedDispatcher.onBackPressed()
        }
        scenario.await {
            !model(it).isVideoFullscreen && model(it).isVideoMixed && initial.video.isAvailable &&
                initial.timeline.isAttachedToWindow && mixedLayersAligned() &&
                ViewCompat.getRootWindowInsets(it.window.decorView)?.isVisible(WindowInsetsCompat.Type.statusBars()) == false
        }
        clickIcon(R.string.editor_video_pause)
        scenario.await { !player(it).isCurrentlyPlaying }
        clickIcon(R.string.editor_video_more)
        compose.onNodeWithText(context.getString(R.string.editor_video_expand)).performClick()
        scenario.await { !model(it).isVideoMixed && !model(it).isVideoCollapsed && !mixedLayersAligned() }
        scenario.onActivity {
            assertSame(initial.video, surfaces(it).video)
            assertSame(initial.viewport, initial.video.parent)
            assertSame(texture, initial.video.surfaceTexture)
            assertEquals(1f, initial.timeline.alpha)
            val actual = requireNotNull(MPVLib.getPropertyDouble("time-pos")) * 1_000
            val displayed = player(it).currentPositionMs
            assertTrue("Native position was $actual ms", actual >= 10_000)
            assertTrue("UI position was $displayed ms", displayed >= 10_000L)
            assertEquals("Native and UI pause positions differ", actual, displayed.toDouble(), 300.0)
            assertEquals(2, list.adapter!!.itemCount)
        }
    }

    @Test fun waveformAndSpectrumAreGeneratedPerOpenAndTapCanPauseAndSelect() {
        val settings = SettingsManager.getInstance(context)
        val original = settings.editorWaveform
        fun controller(activity: EditorActivity) = activity.editorField<EditorWaveformController>("waveformController")
        fun hasWaveform(view: WaveformTimelineView): Boolean {
            val data = WaveformTimelineView::class.java.getDeclaredField("chunkData").apply { isAccessible = true }
            return ((data.get(view) as Array<*>).firstOrNull() as? FloatArray)?.isNotEmpty() == true
        }
        fun hasSpectrum(view: WaveformTimelineView): Boolean {
            val data = WaveformTimelineView::class.java.getDeclaredField("spectrogramChunks").apply { isAccessible = true }
            return (data.get(view) as android.util.LruCache<*, *>).size() > 0
        }
        try {
            settings.editorWaveform = WaveformSettings(audioFormat = ExtractAudioFormat.M4A, sampleRate = 32000,
                tapAction = WaveformTapAction.PAUSE_SELECT, fontSizePx = 32, showGrid = true)
            withMedia(true) { scenario ->
                scenario.await { hasWaveform(surfaces(it).timeline) }
                scenario.onActivity {
                    val view = surfaces(it).timeline
                    assertEquals(settings.editorWaveform, view.options)
                    assertNull(controller(it).cacheButton)
                    controller(it).toggleDisplayMode()
                }
                scenario.await { hasSpectrum(surfaces(it).timeline) }
                scenario.onActivity { player(it).togglePlayPause() }
                scenario.await { player(it).isCurrentlyPlaying }
                scenario.onActivity {
                    val view = surfaces(it).timeline
                    var selection = emptySet<Int>()
                    view.onSelectedIndicesChangeListener = { selected -> selection = selected }
                    view.performWaveformTap(view.width / 2f)
                    assertFalse(player(it).isCurrentlyPlaying)
                    assertEquals(setOf(1), selection)
                    assertTrue(player(it).currentPositionMs in 9500L..10500L)
                    val model = model(it)
                    settings.editorWaveform = settings.editorWaveform.copy(autoGenerate = false)
                    val waves = controller(it)
                    waves.refreshSettings()
                    waves.load(requireNotNull(model.currentFile), player(it).durationMs,
                        model.subtitleEntries, model.selectedAudioStreamIndex)
                    assertFalse(hasSpectrum(view))
                    assertFalse(hasWaveform(view))
                    assertEquals("生成频谱图", waves.cacheButton?.label)
                    waves.toggleDisplayMode()
                    assertEquals("生成波形图", waves.cacheButton?.label)
                    waves.generateCache()
                    assertNull(waves.cacheButton)
                }
                scenario.await { hasWaveform(surfaces(it).timeline) }
                scenario.onActivity { it.finish() }
                compose.waitUntil(5000) { scenario.state == Lifecycle.State.DESTROYED }
            }
        } finally {
            settings.editorWaveform = original
        }
    }

    @Test fun waveformSelectionFollowsTheVisibleEditorAcrossModeChanges() = withMedia(false) { scenario ->
        val content = buildString {
            repeat(40) { i ->
                appendLine(i + 1)
                val start = TimeUtils.formatSRT(i * 500L)
                val end = TimeUtils.formatSRT(i * 500L + 490L)
                appendLine("$start --> $end")
                appendLine("cue $i")
                if (i % 2 == 0) appendLine("second line")
                appendLine()
            }
        }
        fun first(view: RecyclerView) = (view.layoutManager as LinearLayoutManager).findFirstVisibleItemPosition()
        fun source(a: EditorActivity) = a.findViewById<SourceEditorView>(R.id.etSourceView)
        fun list(a: EditorActivity) = a.findViewById<RecyclerView>(R.id.rvSubtitles)
        scenario.onActivity { it.parseTestSubtitle(content, "sample.srt") }
        scenario.await { list(it).adapter?.itemCount == 40 && surfaces(it).timeline.getSubtitles().size == 40 }
        scenario.onActivity { assertTrue(surfaces(it).timeline.selectSubtitleIndex(10)) }
        scenario.await { first(list(it)) == 10 }
        scenario.onActivity { it.source.toggleSourceView() }
        scenario.await { !it.source.switching && source(it).isShown && first(source(it)) == 45 }
        val settings = SettingsManager.getInstance(context)
        val previous = settings.isSelectPlayingSubtitleEnabled()
        try {
            settings.setSelectPlayingSubtitleEnabled(true)
            scenario.onActivity {
                player(it).togglePlayPause()
                player(it).seekTo(8_100)
                player(it).pauseForLifecycle()
            }
            scenario.await { first(source(it)) == 72 }
        } finally {
            settings.setSelectPlayingSubtitleEnabled(previous)
        }
        scenario.onActivity { assertTrue(surfaces(it).timeline.selectSubtitleIndex(24)) }
        scenario.await { first(source(it)) == 108 }
        scenario.onActivity {
            assertEquals("25", source(it).getDocumentLineText(108))
            assertTrue(surfaces(it).timeline.selectSubtitleIndex(4))
        }
        scenario.await { first(source(it)) == 18 }
        scenario.onActivity { it.source.toggleSourceView() }
        scenario.await { !it.source.switching && list(it).isShown && first(list(it)) == 4 }
        scenario.onActivity { assertFalse(model(it).hasUnsavedChanges) }
    }

    @Test fun collapseAndResumeRetainSpectrogramAndSeekControls() = withMedia(false) { scenario ->
        lateinit var timeline: WaveformTimelineView
        scenario.await { it.findViewById<RecyclerView>(R.id.rvSubtitles).findViewHolderForAdapterPosition(0) != null }
        val seek = compose.onNodeWithContentDescription("播放进度").fetchSemanticsNode().boundsInRoot
        val play = compose.onNodeWithContentDescription(context.getString(R.string.activity_editor_contentdescription_08))
            .fetchSemanticsNode().boundsInRoot
        val speed = compose.onNodeWithContentDescription("播放速度").fetchSemanticsNode().boundsInRoot
        val controlsHeight = seek.height + maxOf(play.height, speed.height)
        scenario.onActivity { activity ->
            timeline = surfaces(activity).timeline
            val list = activity.findViewById<RecyclerView>(R.id.rvSubtitles)
            val first = list.findViewHolderForAdapterPosition(0)!!.itemView
            val waveBounds = Rect()
            val rowBounds = Rect()
            assertTrue(timeline.getGlobalVisibleRect(waveBounds))
            assertTrue(first.getGlobalVisibleRect(rowBounds))
            // The two gutters are measured independently by Compose and RecyclerView.
            assertEquals(rowBounds.left.toDouble(), waveBounds.left.toDouble(), 1.0)
            assertEquals(rowBounds.right.toDouble(), waveBounds.right.toDouble(), 1.0)
            val density = activity.resources.displayMetrics.density
            assertTrue("Keep the seek target", seek.height >= 28 * density - 1)
            assertTrue("Keep the play target", play.height >= 32 * density - 1)
            val gapDp = (rowBounds.top - waveBounds.bottom - controlsHeight) / density
            assertTrue("Space outside the playback controls was $gapDp dp", gapDp in 0f..14f)
        }
        clickIcon(R.string.activity_editor_contentdescription_05)
        scenario.await { timeline.getDisplayMode() == WaveformTimelineView.DisplayMode.SPECTROGRAM }
        clickIcon(R.string.activity_editor_contentdescription_02)
        scenario.await { !timeline.isAttachedToWindow }
        scenario.onActivity {
            // A chunk may finish while the AndroidView is detached. Its indices are still valid.
            val size = requireNotNull(timeline.getSpectrogramCacheDimensions())
            val sample = Bitmap.createBitmap(size.first, size.second, Bitmap.Config.ARGB_8888)
            assertTrue(timeline.updateSpectrogramChunk(0, sample))
            timeline.markSpectrogramChunkFailed(0)
        }
        clickIcon(R.string.activity_editor_contentdescription_02)
        scenario.await { timeline.isAttachedToWindow }
        scenario.onActivity { assertSame(timeline, surfaces(it).timeline) }
        clickIcon(R.string.activity_editor_contentdescription_05)
        compose.onNodeWithContentDescription("播放进度").performTouchInput { click(center) }
        scenario.await { player(it).currentPositionMs in 9_000L..11_000L }
        compose.onNodeWithContentDescription("播放速度").performClick()
        compose.onNode(hasSetTextAction()).performTextReplacement("4.1")
        compose.onNodeWithText("确定").performClick()
        compose.onNodeWithText("设置播放速率").assertExists()
        compose.onNode(hasSetTextAction()).performTextReplacement("1.5")
        compose.onNodeWithText("确定").performClick()
        clickIcon(R.string.activity_editor_contentdescription_08)
        scenario.await { player(it).isCurrentlyPlaying && player(it).currentPositionMs > 10_200L }
        scenario.moveToState(Lifecycle.State.CREATED)
        scenario.onActivity {
            assertFalse(player(it).isCurrentlyPlaying)
            assertEquals(1.5f, model(it).playbackSpeed)
        }
        scenario.moveToState(Lifecycle.State.RESUMED)
        scenario.await { timeline.isAttachedToWindow && player(it).controlsEnabled }
        scenario.onActivity { assertEquals(2, timeline.getSubtitles().size) }
    }
}
