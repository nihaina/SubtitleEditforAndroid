package com.subtitleedit.ui

import android.content.Context
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.material3.Surface
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasScrollAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.StateRestorationTester
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.subtitleedit.R
import com.subtitleedit.EditorSettingsPage
import com.subtitleedit.util.settings.EditorAppearanceSettings
import com.subtitleedit.util.settings.EditorGeneralSettings
import com.subtitleedit.util.settings.SaveAsName
import com.subtitleedit.util.settings.WaveformSettings
import com.subtitleedit.util.settings.WaveformCollision
import com.subtitleedit.util.settings.WaveformTapAction
import com.subtitleedit.util.settings.ExtractAudioFormat
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.test.assertIsNotEnabled
import com.subtitleedit.player.PlayerPreferences
import com.subtitleedit.player.PlayerUsbBitDepth
import com.subtitleedit.player.PlayerUsbDiagnostics
import com.subtitleedit.player.PlayerUsbSampleRate
import com.subtitleedit.player.PlayerUsbVolumeMode
import com.subtitleedit.ui.settings.PlayerUsbSettingsPage
import com.subtitleedit.ui.settings.SettingsPageState
import com.subtitleedit.ui.settings.SettingsScreen
import com.subtitleedit.ui.theme.SubtitleEditComposeTheme
import com.subtitleedit.util.FileUtils
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** Both existing presentations keep bottom actions and their viewport through a page reload. */
@RunWith(AndroidJUnit4::class)
class SettingsPageLayoutTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    @Test fun materialSettingsKeepBottomActionsAndScrollAfterStateRestoration() = checkLayout(true)

    @Test fun legacySettingsKeepBottomActionsAndScrollAfterStateRestoration() = checkLayout(false)

    @Test fun editorSettingsSlideIntoAllPagesAndReverseOnToolbarAndSystemBack() {
        compose.setContent {
            SubtitleEditComposeTheme {
                EditorSettingsPage(EditorGeneralSettings(), {}, WaveformSettings(), {}, EditorAppearanceSettings(), {}) {}
            }
        }
        fun node(id: Int) = compose.onNodeWithText(compose.activity.getString(id))
        fun left(id: Int) = node(id).getUnclippedBoundsInRoot().left
        val homeLeft = left(R.string.editor_settings)
        compose.mainClock.autoAdvance = false
        try {
            for (page in listOf(R.string.editor_general, R.string.editor_waveform, R.string.editor_appearance)) {
                node(page).performClick()
                compose.mainClock.advanceTimeBy(64)
                assertTrue(left(R.string.editor_settings) < homeLeft)
                compose.mainClock.advanceTimeBy(400)
                node(R.string.editor_settings).assertDoesNotExist()
                val detail = when (page) {
                    R.string.editor_general -> R.string.editor_new_duration
                    R.string.editor_waveform -> R.string.waveform_auto_generate
                    else -> R.string.editor_video_height
                }
                val pageLeft = left(detail)
                if (page == R.string.editor_general) {
                    compose.onNodeWithContentDescription(compose.activity.getString(R.string.tools_navigate_back))
                        .performClick()
                } else {
                    compose.runOnUiThread { compose.activity.onBackPressedDispatcher.onBackPressed() }
                }
                compose.mainClock.advanceTimeBy(64)
                assertTrue(left(R.string.editor_settings) < homeLeft)
                assertTrue(left(detail) > pageLeft)
                compose.mainClock.advanceTimeBy(400)
                assertEquals(homeLeft, left(R.string.editor_settings))
                node(R.string.editor_general).assertIsDisplayed()
                node(R.string.editor_waveform).assertIsDisplayed()
                node(R.string.editor_appearance).assertIsDisplayed()
            }
        } finally {
            compose.mainClock.autoAdvance = true
        }
    }

    @Test fun editorGeneralHasSeparateDurationsPlaybackAndConditionalBackupOptions() {
        val settings = mutableStateOf(EditorGeneralSettings())
        compose.setContent {
            SubtitleEditComposeTheme {
                EditorSettingsPage(settings.value, {}, WaveformSettings(), {}, EditorAppearanceSettings(), {}) { settings.value = it }
            }
        }
        fun row(id: Int) = compose.onNodeWithText(compose.activity.getString(id))
        fun scroll(id: Int) {
            compose.onNode(hasScrollAction()).performScrollToNode(hasText(compose.activity.getString(id)))
        }
        row(R.string.editor_general).performClick()
        row(R.string.editor_new_duration).performClick()
        compose.onNode(hasSetTextAction()).performTextReplacement("4200")
        row(R.string.confirm).performClick()
        row(R.string.editor_insert_duration).performClick()
        compose.onNode(hasSetTextAction()).performTextReplacement("1200")
        row(R.string.confirm).performClick()
        row(R.string.editor_trim_neighbors).assertDoesNotExist()
        row(R.string.editor_confirm_delete).assertIsOn()
        scroll(R.string.editor_remove_blanks)
        row(R.string.editor_remove_blanks).assertIsOn()
        scroll(R.string.editor_auto_open_video)
        row(R.string.editor_auto_open_video).assertIsOn().performClick().assertIsOff()
        scroll(R.string.settings_hardware_decoding)
        checkHardwareDecodingSwitch()
        scroll(R.string.editor_save_as_name)
        row(R.string.editor_save_as_name).performClick()
        row(R.string.editor_name_video).performClick()
        scroll(R.string.editor_backup_retention)
        row(R.string.editor_auto_save).assertIsOff()
        row(R.string.editor_auto_backup).assertIsOn().performClick()
        row(R.string.editor_backup_interval).assertDoesNotExist()
        row(R.string.editor_backup_retention).assertDoesNotExist()
        row(R.string.editor_auto_backup).performClick()
        scroll(R.string.editor_backup_retention)
        row(R.string.editor_backup_interval).performClick()
        compose.onNode(hasSetTextAction()).performTextReplacement("0")
        row(R.string.confirm).assertIsNotEnabled()
        row(R.string.cancel).performClick()
        row(R.string.editor_backup_retention).performClick()
        compose.onNode(hasSetTextAction()).performTextReplacement("0")
        row(R.string.confirm).performClick()
        compose.runOnIdle {
            assertEquals(EditorGeneralSettings(newDurationMs = 4200, insertDurationMs = 1200,
                autoOpenVideo = false, saveAsName = SaveAsName.VIDEO, retentionMinutes = 0), settings.value)
        }
    }

    @Test fun waveformOptionsAreExclusiveAndOnlyLossyAudioShowsBitrate() {
        val settings = mutableStateOf(WaveformSettings())
        compose.setContent {
            SubtitleEditComposeTheme {
                EditorSettingsPage(EditorGeneralSettings(), {}, settings.value, { settings.value = it }, EditorAppearanceSettings(), {}) {}
            }
        }
        fun row(id: Int) = compose.onNodeWithText(compose.activity.getString(id))
        fun scroll(id: Int) {
            compose.onNode(hasScrollAction()).performScrollToNode(hasText(compose.activity.getString(id)))
        }
        row(R.string.editor_waveform).performClick()
        row(R.string.waveform_auto_generate).assertIsOn().performClick()
        row(R.string.waveform_overlap).assertIsOff().performClick()
        row(R.string.editor_trim_neighbors).assertIsOff().performClick()
        row(R.string.waveform_overlap).assertIsOff().performClick()
        row(R.string.editor_trim_neighbors).assertIsOff()
        row(R.string.waveform_tap_action).performClick()
        row(R.string.waveform_pause_select_center).performScrollTo().performClick()
        scroll(R.string.waveform_font_size)
        row(R.string.waveform_font_size).performClick()
        compose.onNode(hasSetTextAction()).performTextReplacement("34")
        row(R.string.confirm).performClick()
        scroll(R.string.waveform_grid)
        row(R.string.waveform_seek_on_drag).assertIsOn().performClick()
        row(R.string.waveform_grid).assertIsOff().performClick().assertIsOn()
        scroll(R.string.waveform_audio_rate)
        row(R.string.waveform_audio_bitrate).assertDoesNotExist()
        row(R.string.waveform_audio_format).performClick()
        compose.onNodeWithText("M4A（AAC）").performClick()
        scroll(R.string.waveform_audio_bitrate)
        row(R.string.waveform_audio_bitrate).performClick()
        compose.onNodeWithText("256k").performClick()
        row(R.string.waveform_audio_rate).performClick()
        compose.onNodeWithText("48000 Hz").performClick()
        compose.runOnIdle {
            assertEquals(WaveformSettings(autoGenerate = false, collision = WaveformCollision.ALLOW,
                tapAction = WaveformTapAction.PAUSE_SELECT_CENTER, fontSizePx = 34,
                audioFormat = ExtractAudioFormat.M4A, sampleRate = 48000, bitrateKbps = 256,
                seekOnDrag = false, showGrid = true), settings.value)
        }
    }

    @Test fun audioModeShowsAppearanceSubtitleAndPlaybackSettings() {
        var subtitleSettingsOpened = 0
        var usbSettingsOpened = 0
        showSettingsPage(
            state = mutableStateOf(SettingsPageState()),
            material = true,
            restoration = StateRestorationTester(compose),
            actions = mutableListOf(),
            onOpenPlayerSubtitleSettings = { subtitleSettingsOpened++ },
            onOpenPlayerUsbSettings = { usbSettingsOpened++ },
        )

        compose.onNodeWithText(compose.activity.getString(R.string.activity_settings_text_01)).assertIsDisplayed()
        compose.onNodeWithText(compose.activity.getString(R.string.activity_settings_text_02)).assertIsDisplayed()
        compose.onAllNodes(hasClickAction()).assertCountEquals(6)
        compose.onNodeWithText(compose.activity.getString(R.string.player_subtitle_settings_title))
            .assertIsDisplayed().performClick()
        compose.onNodeWithText(compose.activity.getString(R.string.activity_settings_text_09)).assertIsDisplayed()
        checkHardwareDecodingSwitch()
        val concurrentPlayback = compose.onNodeWithText(compose.activity.getString(R.string.player_allow_concurrent_playback))
        concurrentPlayback.assertIsDisplayed().assertIsOff().performClick()
        concurrentPlayback.assertIsOn().performClick()
        concurrentPlayback.assertIsOff()
        val usbExclusive = compose.onNodeWithText(compose.activity.getString(R.string.player_usb_exclusive_title))
        val usbSwitch = compose.onNodeWithText(compose.activity.getString(R.string.player_usb_enable))
        usbSwitch.assertDoesNotExist()
        usbExclusive.assertIsDisplayed().performClick()
        usbSwitch.assertDoesNotExist()
        compose.onNodeWithText(compose.activity.getString(R.string.player_swipe_controls_title)).assertDoesNotExist()
        compose.runOnIdle {
            assertEquals(1, subtitleSettingsOpened)
            assertEquals(1, usbSettingsOpened)
        }
    }

    @Test fun usbSettingsPagePersistsHardwareVolumeSampleRateAndBitDepth() {
        val preferences = PlayerPreferences.getInstance(compose.activity)
        val raw = compose.activity.getSharedPreferences("player_settings", Context.MODE_PRIVATE)
        val originalEnabled = preferences.usbExclusiveEnabled
        val originalVolume = raw.getString("usb_volume_mode", null)
        val originalRate = preferences.usbSampleRate
        val originalBits = preferences.usbBitDepth
        val originalUsbActive = PlayerUsbDiagnostics.active.value
        val originalHardwareSupported = PlayerUsbDiagnostics.hardwareVolumeSupported.value
        try {
            PlayerUsbDiagnostics.setActive(false)
            preferences.usbExclusiveEnabled = false
            assertTrue(raw.edit().remove("usb_volume_mode").commit())
            preferences.usbSampleRate = PlayerUsbSampleRate.AUTO
            preferences.usbBitDepth = PlayerUsbBitDepth.AUTO
            compose.setContent {
                SubtitleEditComposeTheme { PlayerUsbSettingsPage(onBack = {}, onOpenLogs = {}) }
            }

            compose.onNodeWithText(compose.activity.getString(R.string.player_usb_settings_title)).assertIsDisplayed()
            compose.onNodeWithText(compose.activity.getString(R.string.file_picker_refresh)).assertIsDisplayed()
            compose.onNodeWithText(compose.activity.getString(R.string.player_usb_enable)).assertIsOff().performClick()
            val hardwareVolume = compose.onNodeWithText(compose.activity.getString(R.string.player_usb_volume_hardware))
            hardwareVolume.performScrollTo().assertIsSelected()
            compose.onNodeWithText(compose.activity.getString(R.string.player_usb_volume_software))
                .performScrollTo().performClick().assertIsSelected()
            assertEquals(PlayerUsbVolumeMode.SOFTWARE, preferences.usbVolumeMode)
            hardwareVolume.performScrollTo().performClick().assertIsSelected()
            compose.runOnIdle {
                PlayerUsbDiagnostics.setActive(true)
                PlayerUsbDiagnostics.setHardwareVolumeSupported(false)
            }
            compose.onNodeWithText(compose.activity.getString(R.string.player_usb_volume_software))
                .performScrollTo().assertIsSelected()
            compose.onNodeWithText(compose.activity.getString(R.string.player_usb_volume_hardware_fallback))
                .performScrollTo().assertIsDisplayed()
            compose.runOnIdle {
                assertEquals(PlayerUsbVolumeMode.HARDWARE, preferences.usbVolumeMode)
                PlayerUsbDiagnostics.setHardwareVolumeSupported(true)
            }
            hardwareVolume.performScrollTo().assertIsSelected()
            val adaptiveRate = compose.activity.getString(R.string.player_usb_sample_rate_auto)
            val fixedRate = compose.activity.getString(R.string.player_usb_sample_rate_khz, "96")
            compose.onNodeWithText(adaptiveRate).performScrollTo().performClick()
            compose.onNodeWithText(fixedRate).performScrollTo().performClick()
            compose.onNodeWithText(fixedRate).assertIsDisplayed()
            compose.onNodeWithText(compose.activity.getString(R.string.player_usb_bit_depth_auto))
                .performScrollTo().assertIsSelected()
            compose.onNodeWithText(compose.activity.getString(R.string.player_usb_bit_depth_32))
                .performScrollTo().performClick().assertIsSelected()
            compose.onNodeWithText(compose.activity.getString(R.string.player_usb_bit_depth_16))
                .performScrollTo().performClick().assertIsSelected()
            compose.onNodeWithText(compose.activity.getString(R.string.player_usb_open_logs)).performScrollTo().performClick()
            compose.onNodeWithText(compose.activity.getString(R.string.player_usb_log_title)).assertIsDisplayed()
            compose.onNodeWithText(compose.activity.getString(R.string.player_usb_settings_close)).performClick()
            compose.runOnIdle {
                assertEquals(PlayerUsbVolumeMode.HARDWARE, preferences.usbVolumeMode)
                assertEquals(PlayerUsbSampleRate.HZ_96000, preferences.usbSampleRate)
                assertEquals(PlayerUsbBitDepth.BIT_16, preferences.usbBitDepth)
            }
        } finally {
            preferences.usbExclusiveEnabled = originalEnabled
            assertTrue(raw.edit().putString("usb_volume_mode", originalVolume).commit())
            preferences.usbSampleRate = originalRate
            preferences.usbBitDepth = originalBits
            PlayerUsbDiagnostics.setActive(originalUsbActive)
            PlayerUsbDiagnostics.setHardwareVolumeSupported(originalHardwareSupported)
        }
    }

    private fun checkLayout(material: Boolean) {
        val state = mutableStateOf(SettingsPageState())
        val actions = mutableListOf<String>()
        val restoration = StateRestorationTester(compose)
        showSettingsPage(state, material, restoration, actions)
        val backup = compose.activity.getString(R.string.settings_backup)
        val restore = compose.activity.getString(R.string.settings_restore)
        // The general section is longer than this viewport. Its lower rows must be deferred,
        // while still becoming reachable through normal list scrolling.
        compose.onNodeWithText(compose.activity.getString(R.string.activity_settings_software_directory)).assertDoesNotExist()
        compose.onNodeWithText(backup).assertDoesNotExist()
        val translation = compose.activity.getString(R.string.page_translation)
        compose.onNode(hasScrollAction()).performScrollToNode(hasText(translation))
        compose.onNodeWithText(translation).assertIsDisplayed().performClick()
        val editor = compose.activity.getString(R.string.editor_settings)
        compose.onNode(hasScrollAction()).performScrollToNode(hasText(editor))
        compose.onNodeWithText(editor).assertIsDisplayed().performClick()
        compose.onNodeWithText(compose.activity.getString(R.string.player_allow_concurrent_playback)).assertDoesNotExist()
        compose.onNodeWithText(compose.activity.getString(R.string.player_usb_exclusive_title)).assertDoesNotExist()
        compose.onNodeWithText(compose.activity.getString(R.string.player_swipe_controls_title)).assertDoesNotExist()
        compose.onNode(hasScrollAction()).performScrollToNode(hasText(backup))
        val row = compose.onNodeWithText(backup)
        val before = row.fetchSemanticsNode().boundsInRoot
        compose.runOnIdle { state.value = state.value.copy(checkUpdatesOnStartup = true) }
        restoration.emulateSavedInstanceStateRestore()
        row.assertIsDisplayed()
        assertEquals(before, row.fetchSemanticsNode().boundsInRoot)
        val reset = compose.onNodeWithText(compose.activity.getString(R.string.settings_reset_defaults))
        val buttons = listOf(row, compose.onNodeWithText(restore), reset)
            .map { it.assertIsDisplayed().getUnclippedBoundsInRoot() }
        buttons.zipWithNext().forEach { (left, right) ->
            assertEquals(left.top, right.top)
            assertEquals(left.bottom, right.bottom)
            assertTrue(right.left - left.right in 1.dp..3.dp)
            assertEquals((left.right - left.left).value, (right.right - right.left).value, 1f)
        }
        row.performClick()
        compose.onNodeWithText(compose.activity.getString(R.string.settings_backup_continue)).performClick()
        compose.onNodeWithText(restore).assertIsDisplayed().performClick()
        reset.assertIsDisplayed().performClick()
        compose.onNodeWithText(compose.activity.getString(R.string.cancel)).performClick()
        compose.runOnIdle { assertEquals(listOf("translation", "editor", "backup", "restore"), actions) }
        reset.performClick()
        compose.onNodeWithText(compose.activity.getString(R.string.settings_reset_confirm)).performClick()
        compose.runOnIdle { assertEquals(listOf("translation", "editor", "backup", "restore", "reset"), actions) }
    }

    private fun checkHardwareDecodingSwitch() {
        val node = compose.onNodeWithText(compose.activity.getString(R.string.settings_hardware_decoding))
        node.assertIsDisplayed().assertIsOn().performClick()
        node.assertIsOff().performClick()
        node.assertIsOn()
    }

    private fun showSettingsPage(
        state: MutableState<SettingsPageState>,
        material: Boolean,
        restoration: StateRestorationTester,
        actions: MutableList<String>,
        onOpenPlayerSubtitleSettings: (() -> Unit)? = null,
        onOpenPlayerUsbSettings: () -> Unit = {},
    ) {
        restoration.setContent {
            SubtitleEditComposeTheme {
                Surface(Modifier.requiredSize(360.dp, if (onOpenPlayerSubtitleSettings == null) 500.dp else 560.dp)) {
                    SettingsScreen(
                        state = state.value, encodings = FileUtils.SUPPORTED_ENCODINGS,
                        showTopBar = false, useMaterial3Visuals = material,
                        onBack = {}, onEncodingSelected = {}, onThemeSelected = {},
                        onCheckUpdatesChanged = {}, onPreserveDirectoriesChanged = {},
                        onOpenEditorSettings = { actions += "editor" },
                        onHardwareDecodingChanged = { state.value = state.value.copy(hardwareDecodingEnabled = it) },
                        onAllowConcurrentPlaybackChanged = { state.value = state.value.copy(allowConcurrentPlayback = it) },
                        onOpenPlayerUsbSettings = onOpenPlayerUsbSettings,
                        onOpenAiSettings = {}, onOpenModelManagement = {}, onOpenTtsSettings = {},
                        onOpenPageTranslation = { actions += "translation" },
                        onOpenLogs = {}, onOpenAbout = {}, onSelectSoftwareDirectory = {},
                        onConfirmSoftwareDirectory = {}, onCancelSoftwareDirectory = {},
                        onBackup = { actions += "backup" }, onRestore = { actions += "restore" },
                        onResetDefaults = { actions += "reset" },
                        onOpenPlayerSubtitleSettings = onOpenPlayerSubtitleSettings,
                    )
                }
            }
        }
    }
}
