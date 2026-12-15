package com.subtitleedit.player

import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.test.performTouchInput
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.subtitleedit.ui.theme.SubtitleEditComposeTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class PlayerSeekActionsTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()
    private val state = mutableStateOf(PlayerUiState(ready = true, durationMs = 120_000L, positionMs = 5_000L))
    private val commits = mutableListOf<Long>()
    private val slider get() = compose.onNodeWithTag("player-seek")

    private fun show(video: Boolean = false) {
        state.value = state.value.copy(isVideo = video)
        compose.setContent {
            SubtitleEditComposeTheme {
                Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    PlayerSeekBar(
                        state.value,
                        onSeekPreview = { state.value = state.value.copy(seekPreviewMs = it) },
                        onSeekFinished = {
                            commits.add(it)
                            state.value = state.value.copy(positionMs = it, seekPreviewMs = null)
                        },
                        onSeekCancelled = { state.value = state.value.copy(seekPreviewMs = null) }
                    )
                }
            }
        }
    }

    private fun dragTo(button: String) {
        slider.performTouchInput {
            down(Offset(width * 0.25f, centerY))
            moveTo(center)
        }
        compose.runOnIdle { assertEquals(60_000L, state.value.seekPreviewMs) }
        hover(button)
    }

    private fun hover(button: String) {
        val target = compose.onNodeWithTag("player-seek-$button").assertIsDisplayed()
        val delta = target.fetchSemanticsNode().boundsInRoot.center - slider.fetchSemanticsNode().boundsInRoot.center
        slider.performTouchInput { moveTo(center + delta) }
        target.assertIsSelected()
        compose.onNodeWithTag("player-seek-confirm").assertDoesNotExist()
        compose.runOnIdle {
            assertTrue(commits.isEmpty())
            assertEquals(5_000L, state.value.positionMs)
            val preview = requireNotNull(state.value.seekPreviewMs)
            assertTrue(if (button == "jump") preview < 60_000L else preview > 60_000L)
        }
    }

    @Test fun crossingBothActionsKeepsTrackingAboveTheSliderUntilRelease() {
        show(video = true)
        dragTo("jump")
        hover("cancel")
        val buttonY = compose.onNodeWithTag("player-seek-cancel").fetchSemanticsNode().boundsInRoot.center.y
        val deltaY = buttonY - slider.fetchSemanticsNode().boundsInRoot.center.y
        slider.performTouchInput { moveTo(Offset(centerX, centerY + deltaY)) }
        compose.runOnIdle {
            assertEquals(60_000L, state.value.seekPreviewMs)
            assertTrue(commits.isEmpty())
        }
        slider.performTouchInput { up() }
        compose.runOnIdle {
            assertEquals(listOf(60_000L), commits)
            assertNull(state.value.seekPreviewMs)
        }
    }

    @Test fun cancelDiscardsTheDragAndReleasesTheSlider() {
        show()
        dragTo("cancel")
        slider.performTouchInput { up() }
        compose.onNodeWithTag("player-seek-jump").assertDoesNotExist()
        compose.runOnIdle {
            assertTrue(commits.isEmpty())
            assertNull(state.value.seekPreviewMs)
            assertEquals(5_000L, state.value.positionMs)
        }
        slider.performTouchInput { down(center); up() }
        compose.runOnIdle { assertEquals(listOf(60_000L), commits) }
    }

    @Test fun returningToTheTrackCommitsOnlyTheFinalPosition() {
        show(video = true)
        dragTo("jump")
        slider.performTouchInput {
            moveTo(Offset(width * 0.75f, centerY))
            up()
        }
        compose.onNodeWithTag("player-seek-confirm").assertDoesNotExist()
        compose.runOnIdle { assertTrue(commits.single() in 88_000L..100_000L) }
    }

    @Test fun preciseVideoSeekIsValidatedAndCommittedOnlyOnConfirm() {
        show(video = true)
        dragTo("jump")
        slider.performTouchInput { up() }
        compose.onNodeWithText("前往").assertIsDisplayed()
        val minute = compose.onNodeWithTag("player-seek-mm")
        val second = compose.onNodeWithTag("player-seek-ss")
        val confirm = compose.onNodeWithTag("player-seek-confirm")
        minute.performTextReplacement("60")
        confirm.assertIsNotEnabled()
        minute.performTextReplacement("2")
        second.performTextReplacement("01")
        confirm.assertIsNotEnabled()
        minute.performTextReplacement("1")
        second.performTextReplacement("04")
        compose.runOnIdle {
            assertTrue(commits.isEmpty())
            assertNull(state.value.seekPreviewMs)
        }
        confirm.performClick()
        compose.runOnIdle { assertEquals(listOf(64_000L), commits) }
    }

    @Test fun dismissOrInterruptedDragLeavesPlaybackUntouched() {
        show()
        dragTo("jump")
        slider.performTouchInput { up() }
        compose.onNodeWithText("取消").performClick()
        dragTo("cancel")
        slider.performTouchInput { cancel() }
        compose.runOnIdle {
            assertTrue(commits.isEmpty())
            assertNull(state.value.seekPreviewMs)
        }
    }

    @Test fun changingTracksDismissesOldDialog() {
        show()
        dragTo("jump")
        slider.performTouchInput { up() }
        compose.onNodeWithTag("player-seek-confirm").assertExists()
        compose.runOnIdle {
            state.value = state.value.copy(playlist = listOf(PlayerTrack("next", "next", false)), currentIndex = 0)
        }
        compose.onNodeWithTag("player-seek-confirm").assertDoesNotExist()
        compose.runOnIdle { assertTrue(commits.isEmpty()) }
    }
}
