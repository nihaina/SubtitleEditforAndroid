package com.subtitleedit.ui

import android.content.Context
import androidx.activity.ComponentActivity
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.click
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.unit.LayoutDirection
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.subtitleedit.R
import com.subtitleedit.player.PlayerPreferences
import com.subtitleedit.player.PlayerSwipeAction
import com.subtitleedit.player.PlayerVideoSwipeSettings
import com.subtitleedit.ui.settings.PlayerSwipeControlsSettingsPage
import com.subtitleedit.ui.settings.rememberPlayerSwipeControlsBinding
import com.subtitleedit.ui.theme.SubtitleEditComposeTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class PlayerSwipeControlsDiagramTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    @Test fun tappingEachZoneOpensItsSettingAndSavesChanges() {
        val raw = compose.activity.getSharedPreferences("player_settings", Context.MODE_PRIVATE)
        val preferences = PlayerPreferences.getInstance(compose.activity)
        val original = raw.all.filterKeys { it.startsWith("video_swipe_") }
        val layoutDirection = mutableStateOf(LayoutDirection.Ltr)
        try {
            compose.runOnUiThread { preferences.videoSwipeSettings = PlayerVideoSwipeSettings() }
            compose.setContent {
                SubtitleEditComposeTheme {
                    CompositionLocalProvider(LocalLayoutDirection provides layoutDirection.value) {
                        val (state, callbacks) = rememberPlayerSwipeControlsBinding()
                        PlayerSwipeControlsSettingsPage(state, callbacks, onBack = {})
                    }
                }
            }

            tapZone("left")
            dialogText(R.string.player_swipe_left_title).assertIsDisplayed()
            dialogText(R.string.player_swipe_action_brightness).assertIsSelected()
            dialogText(R.string.player_swipe_action_speed).performClick()
            compose.runOnIdle { assertEquals(PlayerSwipeAction.SPEED, preferences.videoSwipeSettings.leftAction) }
            tapZone("left")
            dialogText(R.string.player_swipe_action_speed).assertIsSelected()
            dialogText(R.string.cancel).performClick()

            tapZone("right")
            dialogText(R.string.player_swipe_right_title).assertIsDisplayed()
            dialogText(R.string.player_swipe_action_volume).assertIsSelected()
            dialogText(R.string.cancel).performClick()

            for (horizontalPosition in listOf(0.1f, 0.5f, 0.9f)) {
                tapZone("top", x = horizontalPosition)
                dialogText(R.string.player_swipe_top_title).assertIsDisplayed()
                dialogText(R.string.player_swipe_action_off).assertIsSelected()
                dialogText(R.string.cancel).performClick()
            }

            tapZone("center")
            dialogText(R.string.player_swipe_edge_width_title).assertIsDisplayed()
            dialogText(R.string.cancel).performClick()

            compose.runOnIdle { layoutDirection.value = LayoutDirection.Rtl }
            val left = compose.onNodeWithTag("player-swipe-zone-left").fetchSemanticsNode().boundsInRoot
            val right = compose.onNodeWithTag("player-swipe-zone-right").fetchSemanticsNode().boundsInRoot
            assertTrue("Physical left and right must match the player in RTL", left.center.x < right.center.x)
            tapZone("left")
            dialogText(R.string.player_swipe_left_title).assertIsDisplayed()
            dialogText(R.string.cancel).performClick()

            compose.runOnIdle {
                preferences.videoSwipeSettings = preferences.videoSwipeSettings.copy(
                    sideWidthPercent = 50,
                    topAction = PlayerSwipeAction.SPEED,
                    topHeightPercent = 75,
                )
            }
            compose.onNodeWithTag("player-swipe-zone-center").assertDoesNotExist()
            val top = compose.onNodeWithTag("player-swipe-zone-top").performScrollTo()
                .fetchSemanticsNode().boundsInRoot
            val leftEdge = compose.onNodeWithTag("player-swipe-zone-left").fetchSemanticsNode().boundsInRoot
            val rightEdge = compose.onNodeWithTag("player-swipe-zone-right").fetchSemanticsNode().boundsInRoot
            assertEquals(leftEdge.left, top.left, 1f)
            assertEquals(rightEdge.right, top.right, 1f)
            tapZone("top", x = 0.1f)
            dialogText(R.string.player_swipe_top_title).assertIsDisplayed()
            dialogText(R.string.player_swipe_action_speed).assertIsSelected()
            dialogText(R.string.cancel).performClick()
            tapZone("right", y = 0.9f)
            dialogText(R.string.player_swipe_right_title).assertIsDisplayed()
            dialogText(R.string.cancel).performClick()

            compose.runOnIdle { preferences.videoSwipeSettings = PlayerVideoSwipeSettings() }
            compose.onNodeWithText(compose.activity.getString(R.string.player_swipe_remember_brightness_title))
                .performScrollTo().assertIsOff().performClick().assertIsOn()
            compose.onNodeWithText(compose.activity.getString(R.string.player_swipe_auto_brightness_title))
                .performScrollTo().assertIsOff().performClick().assertIsOn()
            compose.runOnIdle {
                assertTrue(preferences.videoSwipeSettings.rememberBrightness)
                assertTrue(preferences.videoSwipeSettings.autoBrightnessGestureEnabled)
            }
        } finally {
            compose.runOnUiThread {
                val editor = raw.edit()
                raw.all.keys.filter { it.startsWith("video_swipe_") }.forEach(editor::remove)
                original.forEach { (key, value) ->
                    when (value) {
                        is String -> editor.putString(key, value)
                        is Int -> editor.putInt(key, value)
                        is Boolean -> editor.putBoolean(key, value)
                        is Float -> editor.putFloat(key, value)
                        else -> error("Unexpected swipe preference type")
                    }
                }
                editor.apply()
            }
        }
    }

    private fun tapZone(zone: String, x: Float = 0.5f, y: Float = 0.5f) {
        compose.onNodeWithTag("player-swipe-zone-$zone")
            .performScrollTo()
            .assertIsDisplayed()
            .performTouchInput { click(Offset(width * x, height * y)) }
    }

    private fun dialogText(resId: Int) = compose.onNode(
        hasText(compose.activity.getString(resId)) and hasAnyAncestor(isDialog())
    )
}
