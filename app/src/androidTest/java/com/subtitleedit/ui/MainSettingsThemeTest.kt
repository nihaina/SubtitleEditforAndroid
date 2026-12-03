package com.subtitleedit.ui

import android.content.Context
import android.content.res.Configuration
import android.os.Environment
import androidx.appcompat.app.AppCompatDelegate
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasScrollAction
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createEmptyComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.subtitleedit.MainActivity
import com.subtitleedit.R
import com.subtitleedit.player.PlayerPreferences
import com.subtitleedit.util.AppThemeMode
import com.subtitleedit.util.SettingsManager
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class MainSettingsThemeTest {
    @get:Rule val compose = createEmptyComposeRule()

    @Test fun themeChangesInPlaceWhileUsbStatusFollowsTheSavedPreference() {
        assumeTrue("MainActivity must be able to open the directory page", Environment.isExternalStorageManager())
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        val settings = SettingsManager.getInstance(context)
        val raw = context.getSharedPreferences("player_settings", Context.MODE_PRIVATE)
        val preferences = PlayerPreferences.getInstance(context)
        val previous = listOf("player_mode_enabled", "usb_exclusive_enabled").associateWith { raw.all[it] as? Boolean }
        val previousTheme = settings.getThemeMode()
        val previousNightMode = AppCompatDelegate.getDefaultNightMode()
        val startupUpdates = settings.shouldCheckUpdatesOnStartup()
        try {
            instrumentation.runOnMainSync {
                preferences.playerModeEnabled = true
                preferences.usbExclusiveEnabled = false
                settings.setCheckUpdatesOnStartup(false)
                settings.setThemeMode(SettingsManager.THEME_LIGHT)
                AppThemeMode.apply(context, SettingsManager.THEME_LIGHT)
            }

            ActivityScenario.launch(MainActivity::class.java).use { scenario ->
                lateinit var initialActivity: MainActivity
                scenario.onActivity { initialActivity = it }
                compose.onNode(hasText(context.getString(R.string.menu_main_title_02)) and hasClickAction()).performClick()
                val usbTitle = context.getString(R.string.player_usb_exclusive_title)
                val themeTitle = context.getString(R.string.activity_settings_text_02)
                fun scrollTo(title: String) = compose.onNode(
                    hasScrollAction() and SemanticsMatcher.keyIsDefined(SemanticsProperties.VerticalScrollAxisRange) and
                        !hasTestTag("directory-files")
                ).performScrollToNode(hasText(title))
                val usbRow = compose.onNodeWithText(usbTitle)
                val usbOff = compose.onNodeWithText(context.getString(R.string.player_usb_exclusive_off))
                scrollTo(usbTitle)
                usbOff.assertIsDisplayed()
                fun usbRowLuminance(): Float {
                    val pixels = usbRow.captureToImage().toPixelMap()
                    return pixels[pixels.width / 2, pixels.height / 2].luminance()
                }
                val light = usbRowLuminance()

                val themeRow = compose.onNodeWithText(themeTitle)
                scrollTo(themeTitle)
                themeRow.performClick()
                compose.onNodeWithText(context.getString(R.string.settings_theme_option_dark)).performClick()
                scrollTo(usbTitle)
                usbOff.assertIsDisplayed()
                assertEquals(SettingsManager.THEME_DARK, settings.getThemeMode())
                scenario.onActivity { activity ->
                    assertSame(initialActivity, activity)
                    assertEquals(Configuration.UI_MODE_NIGHT_YES,
                        activity.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK)
                }
                val dark = usbRowLuminance()
                assertTrue("The row should render using the dark theme", light - dark > 0.4f)

                compose.runOnIdle { preferences.usbExclusiveEnabled = true }
                compose.onNodeWithText(context.getString(R.string.player_usb_exclusive_on)).assertIsDisplayed()
                scrollTo(themeTitle)
                themeRow.performClick()
                compose.onNodeWithText(context.getString(R.string.settings_theme_option_light)).performClick()
                scrollTo(usbTitle)
                compose.onNodeWithText(context.getString(R.string.player_usb_exclusive_on)).assertIsDisplayed()
                scenario.onActivity { assertSame(initialActivity, it) }
                assertEquals(SettingsManager.THEME_LIGHT, settings.getThemeMode())
                assertTrue("The row should render using the light theme again", usbRowLuminance() - dark > 0.4f)
            }
        } finally {
            instrumentation.runOnMainSync {
                val editor = raw.edit()
                previous.forEach { (key, value) ->
                    if (value == null) editor.remove(key) else editor.putBoolean(key, value)
                }
                editor.apply()
                settings.setCheckUpdatesOnStartup(startupUpdates)
                settings.setThemeMode(previousTheme)
                AppCompatDelegate.setDefaultNightMode(previousNightMode)
            }
        }
    }
}
