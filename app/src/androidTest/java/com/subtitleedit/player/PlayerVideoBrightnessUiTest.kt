package com.subtitleedit.player

import android.app.Application
import android.content.Context
import android.view.WindowManager.LayoutParams.BRIGHTNESS_OVERRIDE_NONE
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipe
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelStore
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.subtitleedit.library.MediaLibraryRepository
import com.subtitleedit.library.MediaLibraryTrack
import com.subtitleedit.ui.theme.SubtitleEditComposeTheme
import java.io.File
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class PlayerVideoBrightnessUiTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()
    private var fixture: Fixture? = null

    @After fun releasePlayer() {
        val player = fixture ?: return
        compose.runOnIdle { player.active.value = false }
        compose.runOnIdle {
            player.store.clear()
            player.restoreSwipePreferences()
            compose.activity.window.attributes = compose.activity.window.attributes.apply {
                screenBrightness = player.originalWindowBrightness
            }
        }
        runBlocking { PlayerLibraryWriter.execute {} }
        player.repository.close()
        compose.activity.deleteDatabase(player.database)
        player.video.delete()
    }

    @Test fun disabledSwitchesKeepTheWindowMinimumAndDoNotApplySavedBrightness() {
        val player = showPlayer(PlayerVideoSwipeSettings())
        assertWindowBrightness(ORIGINAL_BRIGHTNESS)

        swipeBrightness(fromY = 0.38f, toY = 0.9f)
        assertWindowBrightness(0.01f)
        compose.runOnIdle { player.model.toggleAudioMode() }
        assertWindowBrightness(ORIGINAL_BRIGHTNESS)
        compose.runOnIdle { player.model.toggleAudioMode() }
        assertWindowBrightness(ORIGINAL_BRIGHTNESS)
    }

    @Test fun rememberedBrightnessSurvivesVideoExitAndAutomaticModeCanReturnToManual() {
        val player = showPlayer(
            PlayerVideoSwipeSettings(rememberBrightness = true, autoBrightnessGestureEnabled = true)
        )
        assertWindowBrightness(SAVED_BRIGHTNESS)

        swipeBrightness(fromY = 0.38f, toY = 0.9f)
        assertWindowBrightness(BRIGHTNESS_OVERRIDE_NONE)
        compose.runOnIdle { assertEquals(BRIGHTNESS_OVERRIDE_NONE, player.preferences.videoSwipeBrightness ?: 0f, 0f) }

        compose.runOnIdle { player.active.value = false }
        assertWindowBrightness(ORIGINAL_BRIGHTNESS)
        compose.runOnIdle { player.active.value = true }
        assertWindowBrightness(BRIGHTNESS_OVERRIDE_NONE)

        swipeBrightness(fromY = 0.85f, toY = 0.36f)
        val manualBrightness = compose.runOnIdle {
            compose.activity.window.attributes.screenBrightness.also { actual ->
                assertTrue("An upward swipe returns to manual brightness", actual in 0.01f..1f)
                assertEquals(actual, player.preferences.videoSwipeBrightness ?: BRIGHTNESS_OVERRIDE_NONE, 0.001f)
            }
        }

        val scenario = compose.activityRule.scenario
        scenario.moveToState(Lifecycle.State.STARTED)
        scenario.onActivity { assertEquals(ORIGINAL_BRIGHTNESS, it.window.attributes.screenBrightness, 0.001f) }
        scenario.moveToState(Lifecycle.State.RESUMED)
        assertWindowBrightness(manualBrightness)

        compose.runOnIdle { player.model.toggleAudioMode() }
        assertWindowBrightness(ORIGINAL_BRIGHTNESS)
        compose.runOnIdle { player.model.toggleAudioMode() }
        assertWindowBrightness(manualBrightness)
    }

    private fun showPlayer(settings: PlayerVideoSwipeSettings): Fixture {
        val player = Fixture().also { fixture = it }
        compose.runOnIdle {
            player.preferences.videoSwipeSettings = settings
            player.preferences.videoSwipeBrightness = SAVED_BRIGHTNESS
            compose.activity.window.attributes = compose.activity.window.attributes.apply {
                screenBrightness = ORIGINAL_BRIGHTNESS
            }
            player.model.configure(listOf(PlayerTrack(player.video.path, player.video.name, isVideo = true)), 0)
            player.model.setControlsVisible(false)
        }
        compose.setContent {
            SubtitleEditComposeTheme {
                PlayerScreen(player.model, embedded = true, interactionsEnabled = player.active.value)
            }
        }
        compose.waitForIdle()
        return player
    }

    private fun swipeBrightness(fromY: Float, toY: Float) {
        compose.onNodeWithTag("player-screen").performTouchInput {
            val x = width * 0.15f
            swipe(Offset(x, height * fromY), Offset(x, height * toY), durationMillis = 300)
        }
    }

    private fun assertWindowBrightness(expected: Float) {
        compose.runOnIdle { assertEquals(expected, compose.activity.window.attributes.screenBrightness, 0.001f) }
    }

    private inner class Fixture {
        private val raw = compose.activity.getSharedPreferences("player_settings", Context.MODE_PRIVATE)
        private val originalSwipePreferences = raw.all.filterKeys { it.startsWith("video_swipe_") }
        val preferences = PlayerPreferences.getInstance(compose.activity)
        val originalWindowBrightness = compose.runOnIdle { compose.activity.window.attributes.screenBrightness }
        val active = mutableStateOf(true)
        private val name = "player-brightness-ui-${System.nanoTime()}"
        val video = File(compose.activity.cacheDir, "$name.mp4").apply { writeBytes(byteArrayOf(0)) }
        val database = "$name.db"
        val repository = MediaLibraryRepository.open(compose.activity, database) { metadata, duration ->
            MediaLibraryTrack(metadata.path, metadata.file.name, durationMs = duration)
        }
        val store = ViewModelStore()
        val model = compose.runOnIdle {
            ViewModelProvider(store, object : ViewModelProvider.Factory {
                @Suppress("UNCHECKED_CAST")
                override fun <T : ViewModel> create(modelClass: Class<T>): T =
                    PlayerViewModel(compose.activity.application as Application, repository, object : PlayerSystemVolume {
                        override fun read() = SystemMediaVolume(50, 0, 100)
                        override fun setIndex(index: Int) = Unit
                    }) as T
            })[PlayerViewModel::class.java]
        }

        fun restoreSwipePreferences() {
            val editor = raw.edit()
            raw.all.keys.filter { it.startsWith("video_swipe_") }.forEach(editor::remove)
            originalSwipePreferences.forEach { (key, value) ->
                when (value) {
                    is Boolean -> editor.putBoolean(key, value)
                    is Float -> editor.putFloat(key, value)
                    is Int -> editor.putInt(key, value)
                    is String -> editor.putString(key, value)
                    else -> error("Unexpected swipe preference type")
                }
            }
            editor.apply()
        }
    }

    private companion object {
        const val ORIGINAL_BRIGHTNESS = 0.35f
        const val SAVED_BRIGHTNESS = 0.23f
    }
}
