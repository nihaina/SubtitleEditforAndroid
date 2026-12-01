package com.subtitleedit.player

import android.content.Context
import android.graphics.Bitmap
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.material3.Surface
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.ViewModelProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.subtitleedit.ui.theme.SubtitleEditComposeTheme
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import kotlin.math.abs

/** Verifies actual text layout and the audio-only subtitle controls without starting native playback. */
@RunWith(AndroidJUnit4::class)
class PlayerAudioSubtitleLayoutTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    @Test fun floatingCaptionMovesContinuouslyBetweenLeftAndRightMargins() {
        val style = mutableStateOf(PlayerFloatingSubtitleStyle())
        val caption = "Current lyric"
        compose.setContent {
            SubtitleEditComposeTheme {
                Surface(Modifier.requiredSize(340.dp, 180.dp)) {
                    PlayerFloatingSubtitle(caption, style.value)
                }
            }
        }
        fun setMargin(percent: Int): Float {
            compose.runOnIdle { style.value = style.value.copy(leftMarginPercent = percent) }
            val result = mutableListOf<TextLayoutResult>()
            val captionNode = compose.onNodeWithTag("player-floating-subtitle-text").assertIsDisplayed().assertTextEquals(caption)
            captionNode
                .performSemanticsAction(SemanticsActions.GetTextLayoutResult) { it(result) }
            val layout = result.single()
            assertEquals(28.sp, layout.layoutInput.style.fontSize)
            assertEquals(FontWeight.Bold, layout.layoutInput.style.fontWeight)
            assertEquals(Color.Yellow, layout.layoutInput.style.color)
            return captionNode.fetchSemanticsNode().boundsInRoot.left
        }

        compose.runOnIdle {
            assertEquals(50, style.value.leftMarginPercent)
            style.value = style.value.copy(fontSize = 28, weight = PlayerFloatingSubtitleWeight.BOLD,
                colorArgb = android.graphics.Color.YELLOW)
        }
        val left = setMargin(0)
        val quarter = setMargin(25)
        val center = setMargin(50)
        val right = setMargin(100)
        assertTrue(left < quarter && quarter < center && center < right)
        val positions = "0%=$left, 25%=$quarter, 50%=$center, 100%=$right"
        assertEquals(positions, left + (right - left) * .25f, quarter, 2f)
        assertEquals(positions, (left + right) / 2f, center, 2f)
    }

    @Test fun alignmentMovesGlyphsWithoutChangingTheSubtitleOrItsFullWidthRow() {
        val alignment = mutableStateOf(PlayerSubtitleAlignment.CENTER)
        val text = "Short lyric"
        compose.setContent {
            SubtitleEditComposeTheme {
                Surface(Modifier.requiredSize(360.dp, 400.dp)) {
                    PlayerLyricsView(listOf(PlayerLyricLine(0L, 10_000L, text)), 1_000L,
                        "", false, 20, {}, {}, alignment = alignment.value)
                }
            }
        }
        fun layout(): TextLayoutResult {
            val result = mutableListOf<TextLayoutResult>()
            compose.onNodeWithTag("player-lyrics-line:0").assertIsDisplayed().assertTextEquals(text)
                .performSemanticsAction(SemanticsActions.GetTextLayoutResult) { it(result) }
            return result.single()
        }
        val centered = layout()
        val rowWidth = compose.onNodeWithTag("player-lyrics-line:0").fetchSemanticsNode().boundsInRoot.width
        assertEquals("Centered text has equal left and right free space", centered.getLineLeft(0),
            centered.size.width - centered.getLineRight(0), 1.5f)

        compose.runOnIdle { alignment.value = PlayerSubtitleAlignment.LEFT }
        val left = layout()
        assertEquals(0f, left.getLineLeft(0), 1.5f)
        compose.runOnIdle { alignment.value = PlayerSubtitleAlignment.RIGHT }
        val right = layout()
        assertEquals(right.size.width.toFloat(), right.getLineRight(0), 1.5f)
        assertTrue("The three alignments must occupy different horizontal positions",
            left.getLineLeft(0) < centered.getLineLeft(0) && centered.getLineLeft(0) < right.getLineLeft(0))
        assertEquals("Alignment must keep the highlight row full width", rowWidth,
            compose.onNodeWithTag("player-lyrics-line:0").fetchSemanticsNode().boundsInRoot.width, 1f)
    }

    @Test fun lineSpacingChangesMultilineLayoutWhilePreservingBlankLines() {
        val spacing = mutableStateOf(0)
        val text = "First line\n\nThird line"
        compose.setContent {
            SubtitleEditComposeTheme {
                Surface(Modifier.requiredSize(360.dp, 440.dp)) {
                    PlayerLyricsView(listOf(PlayerLyricLine(0L, 10_000L, text)), 1_000L,
                        "", false, 20, {}, {}, lineSpacing = spacing.value)
                }
            }
        }
        fun layout(): TextLayoutResult {
            val result = mutableListOf<TextLayoutResult>()
            compose.onNodeWithTag("player-lyrics-line:0").assertIsDisplayed().assertTextEquals(text)
                .performSemanticsAction(SemanticsActions.GetTextLayoutResult) { it(result) }
            return result.single()
        }
        val compact = layout()
        assertEquals(3, compact.lineCount)
        compose.runOnIdle { spacing.value = 48 }
        val expanded = layout()
        assertEquals(3, expanded.lineCount)
        assertTrue("Line spacing must enlarge spacing within multiline cues",
            expanded.getLineBaseline(2) - expanded.getLineBaseline(0) >
                compact.getLineBaseline(2) - compact.getLineBaseline(0))
        val row = compose.onNodeWithTag("player-lyrics-line:0").fetchSemanticsNode().boundsInRoot
        val list = compose.onNodeWithTag("player-lyrics-list").fetchSemanticsNode().boundsInRoot
        assertTrue("Changing spacing while paused must recenter the newly measured current cue",
            abs(row.center.y - list.center.y) <= 4f)
    }

    @Test fun wrappedLyricsAndGapsBetweenCuesUseIndependentSpacing() {
        val lineSpacing = mutableStateOf(0)
        val paragraphSpacing = mutableStateOf(8)
        val lines = listOf(
            PlayerLyricLine(0L, 10_000L, "First lyric"),
            PlayerLyricLine(10_000L, 20_000L, "A long lyric without manual line breaks that wraps on narrow screens"),
            PlayerLyricLine(20_000L, 30_000L, "Final lyric")
        )
        compose.setContent {
            SubtitleEditComposeTheme {
                Surface(Modifier.requiredSize(360.dp, 440.dp)) {
                    PlayerLyricsView(lines, 12_000L, "", false, 20, {}, {},
                        lineSpacing = lineSpacing.value, paragraphSpacing = paragraphSpacing.value)
                }
            }
        }
        fun text(index: Int) = compose.onNodeWithTag("player-lyrics-text:$index", useUnmergedTree = true)
            .assertIsDisplayed()
        fun textLayout(index: Int): TextLayoutResult {
            val results = mutableListOf<TextLayoutResult>()
            text(index).performSemanticsAction(SemanticsActions.GetTextLayoutResult) { it(results) }
            return results.single()
        }
        fun gap(index: Int) = text(index + 1).fetchSemanticsNode().boundsInRoot.top -
            text(index).fetchSemanticsNode().boundsInRoot.bottom
        fun wrappedBaselineGap(result: TextLayoutResult) = result.getLineBaseline(1) - result.getLineBaseline(0)

        val short = textLayout(0)
        val wrapped = textLayout(1)
        assertEquals(1, short.lineCount)
        assertTrue(wrapped.lineCount > 1)
        val oldGaps = listOf(gap(0), gap(1))

        compose.runOnIdle { lineSpacing.value = 32 }
        val expanded = textLayout(1)
        assertTrue(wrappedBaselineGap(expanded) > wrappedBaselineGap(wrapped))
        assertEquals(short.size.height, textLayout(0).size.height)
        oldGaps.forEachIndexed { index, old -> assertEquals(old, gap(index), 1.5f) }

        compose.runOnIdle { paragraphSpacing.value = 36 }
        assertEquals(wrappedBaselineGap(expanded), wrappedBaselineGap(textLayout(1)), 0.1f)
        assertEquals(short.size.height, textLayout(0).size.height)
        val extraGap = with(compose.density) { 28.dp.toPx() }
        oldGaps.forEachIndexed { index, old -> assertEquals(old + extraGap, gap(index), 2f) }
    }

    @Test fun preferencesRestoreLayoutChoicesAndClampSpacingWithoutChangingVideoFontSize() {
        val name = "player-audio-subtitle-layout-${System.nanoTime()}"
        val raw = compose.activity.getSharedPreferences(name, Context.MODE_PRIVATE)
        try {
            val preferences = PlayerPreferences(raw)
            assertEquals(12, preferences.audioSubtitleLineSpacing)
            assertEquals(24, preferences.audioSubtitleParagraphSpacing)
            assertEquals(PlayerSubtitleAlignment.CENTER, preferences.audioSubtitleAlignment)
            assertTrue(raw.edit().putInt("audio_subtitle_line_spacing", 17).commit())
            assertEquals(17, preferences.audioSubtitleParagraphSpacing)
            preferences.subtitleFontSize = 31
            preferences.audioSubtitleLineSpacing = 35
            preferences.audioSubtitleAlignment = PlayerSubtitleAlignment.RIGHT
            val restored = PlayerPreferences(raw)
            assertEquals(35, restored.audioSubtitleLineSpacing)
            assertEquals(17, restored.audioSubtitleParagraphSpacing)
            assertEquals(PlayerSubtitleAlignment.RIGHT, restored.audioSubtitleAlignment)
            assertEquals(31, restored.subtitleFontSize)
            restored.audioSubtitleLineSpacing = -10
            assertEquals(0, PlayerPreferences(raw).audioSubtitleLineSpacing)
            restored.audioSubtitleLineSpacing = 100
            assertEquals(48, PlayerPreferences(raw).audioSubtitleLineSpacing)
            restored.audioSubtitleParagraphSpacing = -10
            assertEquals(0, PlayerPreferences(raw).audioSubtitleParagraphSpacing)
            restored.audioSubtitleParagraphSpacing = 100
            assertEquals(48, PlayerPreferences(raw).audioSubtitleParagraphSpacing)
            assertTrue(raw.edit().putInt("audio_subtitle_line_spacing", -99)
                .putString("audio_subtitle_alignment", "invalid").commit())
            assertEquals(0, PlayerPreferences(raw).audioSubtitleLineSpacing)
            assertEquals(PlayerSubtitleAlignment.CENTER, PlayerPreferences(raw).audioSubtitleAlignment)
        } finally { compose.activity.deleteSharedPreferences(name) }
    }

    @Test fun subtitlePanelAppliesAudioLayoutImmediatelyAndHidesItForVideo() {
        val preferences = compose.activity.getSharedPreferences("player_settings", Context.MODE_PRIVATE)
        val keys = listOf("audio_subtitle_line_spacing", "audio_subtitle_paragraph_spacing", "audio_subtitle_alignment")
        val previous = keys.associateWith { preferences.all[it] }
        val video = mutableStateOf(false)
        lateinit var model: PlayerViewModel
        try {
            InstrumentationRegistry.getInstrumentation().runOnMainSync {
                model = ViewModelProvider(compose.activity)[PlayerViewModel::class.java]
                model.setAudioSubtitleLineSpacing(24)
                model.setAudioSubtitleParagraphSpacing(24)
                model.setAudioSubtitleAlignment(PlayerSubtitleAlignment.CENTER)
            }
            compose.setContent {
                val state by model.state.collectAsState()
                SubtitleEditComposeTheme {
                    PlayerPanelSheet(state.copy(panel = PlayerPanel.SUBTITLE, isVideo = video.value), model)
                }
            }
            compose.onNodeWithTag("player-subtitle-align:CENTER").performScrollTo().assertIsSelected()
            compose.onNodeWithTag("player-subtitle-align:LEFT").performScrollTo().performClick().assertIsSelected()
            compose.runOnIdle {
                assertEquals(PlayerSubtitleAlignment.LEFT, model.state.value.audioSubtitleAlignment)
                assertEquals(PlayerSubtitleAlignment.LEFT, PlayerPreferences(preferences).audioSubtitleAlignment)
            }
            compose.onNodeWithTag("player-subtitle-align:RIGHT").performScrollTo().performClick().assertIsSelected()
            compose.onNodeWithTag("player-subtitle-paragraph-spacing").performScrollTo()
                .performSemanticsAction(SemanticsActions.SetProgress) { it(12f) }
            compose.runOnIdle {
                assertEquals(24, model.state.value.audioSubtitleLineSpacing)
                assertEquals(12, model.state.value.audioSubtitleParagraphSpacing)
            }
            compose.onNodeWithTag("player-subtitle-line-spacing").performScrollTo()
                .performSemanticsAction(SemanticsActions.SetProgress) { it(36f) }
            compose.runOnIdle {
                assertEquals(36, model.state.value.audioSubtitleLineSpacing)
                assertEquals(36, PlayerPreferences(preferences).audioSubtitleLineSpacing)
                assertEquals(12, model.state.value.audioSubtitleParagraphSpacing)
                assertEquals(12, PlayerPreferences(preferences).audioSubtitleParagraphSpacing)
                assertEquals(PlayerSubtitleAlignment.RIGHT, PlayerPreferences(preferences).audioSubtitleAlignment)
            }
            if (InstrumentationRegistry.getArguments().getString("playerScreenshot") == "true") {
                compose.waitForIdle()
                val instrumentation = InstrumentationRegistry.getInstrumentation()
                instrumentation.uiAutomation.waitForIdle(300L, 3_000L)
                val screenshot = instrumentation.uiAutomation.takeScreenshot()
                if (screenshot != null) try {
                    File(instrumentation.targetContext.getExternalFilesDir(null), "player-audio-subtitle-layout.png")
                        .outputStream().use { screenshot.compress(Bitmap.CompressFormat.PNG, 100, it) }
                } finally { screenshot.recycle() }
            }
            compose.runOnIdle { video.value = true }
            compose.onNodeWithTag("player-subtitle-line-spacing").assertDoesNotExist()
            compose.onNodeWithTag("player-subtitle-paragraph-spacing").assertDoesNotExist()
            PlayerSubtitleAlignment.entries.forEach {
                compose.onNodeWithTag("player-subtitle-align:${it.name}").assertDoesNotExist()
            }
        } finally {
            val editor = preferences.edit()
            previous.forEach { (key, value) ->
                when (value) {
                    null -> editor.remove(key)
                    is Int -> editor.putInt(key, value)
                    is String -> editor.putString(key, value)
                    else -> error("Unexpected test preference value")
                }
            }
            assertTrue(editor.commit())
        }
    }
}
