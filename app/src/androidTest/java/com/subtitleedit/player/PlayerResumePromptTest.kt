package com.subtitleedit.player

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.test.assertContentDescriptionEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.subtitleedit.R
import com.subtitleedit.ui.theme.SubtitleEditComposeTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class PlayerResumePromptTest {
    @get:Rule val compose = createComposeRule()

    @Test fun promptBackgroundFollowsThemeChangesWhileVisible() {
        val dark = mutableStateOf(false)
        val offer = PlayerResumeOffer(positionMs = 125_000L, token = 1L)
        compose.setContent {
            SubtitleEditComposeTheme(darkTheme = dark.value) {
                Box(Modifier.width(240.dp).background(Color.Gray)) {
                    PlayerResumePrompt(
                        offer = offer,
                        visible = true,
                        playing = false,
                        onAccept = {},
                        onDismiss = {},
                        onBoundsChanged = {}
                    )
                }
            }
        }

        fun backgroundLuminance(): Float {
            val pixels = compose.onNodeWithTag("player-resume-dismiss").captureToImage().toPixelMap()
            // Sample the prompt fill below the centered close icon.
            return pixels[pixels.width / 2, pixels.height * 3 / 4].luminance()
        }

        val light = backgroundLuminance()
        compose.runOnIdle { dark.value = true }
        assertTrue("The prompt fill should darken when the theme changes", light - backgroundLuminance() > 0.4f)
    }

    @Test fun compactPromptExposesTheTimeAndIndependentResumeAndDismissActions() {
        val first = PlayerResumeOffer(positionMs = 754_000L, token = 1L)
        val second = PlayerResumeOffer(positionMs = 125_000L, token = 2L)
        val pending = mutableStateOf<PlayerResumeOffer?>(first)
        val accepted = mutableListOf<PlayerResumeOffer>()
        val dismissed = mutableListOf<PlayerResumeOffer>()
        val context = InstrumentationRegistry.getInstrumentation().targetContext

        compose.setContent {
            SubtitleEditComposeTheme {
                Box(Modifier.width(240.dp)) {
                    PlayerResumePrompt(
                        offer = pending.value,
                        visible = true,
                        playing = false,
                        onAccept = {
                            accepted += it
                            pending.value = null
                        },
                        onDismiss = {
                            dismissed += it
                            pending.value = null
                        },
                        onBoundsChanged = {}
                    )
                }
            }
        }

        compose.onNodeWithTag("player-resume-accept").assertIsDisplayed()
            .assertContentDescriptionEquals(context.getString(R.string.player_resume_offer_accessibility, "12:34"))
            .performClick()
        compose.onNodeWithTag("player-resume-offer").assertDoesNotExist()

        compose.runOnIdle { pending.value = second }
        compose.onNodeWithTag("player-resume-dismiss").assertIsDisplayed()
            .assertContentDescriptionEquals(context.getString(R.string.player_resume_offer_dismiss))
            .performClick()
        compose.onNodeWithTag("player-resume-offer").assertDoesNotExist()

        compose.runOnIdle {
            assertEquals(listOf(first), accepted)
            assertEquals(listOf(second), dismissed)
        }
    }
}
