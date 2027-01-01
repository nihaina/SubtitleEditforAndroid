package com.subtitleedit.feature.ui

import androidx.activity.ComponentActivity
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeLeft
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.subtitleedit.Qwen3AsrSettingsActivity
import com.subtitleedit.R
import com.subtitleedit.ui.settings.AsrTimelineSettingsScreen
import com.subtitleedit.ui.settings.AsrTimelineSettingsState
import com.subtitleedit.ui.settings.ModelSettingsGroup
import com.subtitleedit.ui.settings.ModelSettingsSliderTile
import com.subtitleedit.ui.settings.SettingsTileSwitchRow
import com.subtitleedit.ui.settings.AsrRuntimeSettingsScreen
import com.subtitleedit.ui.settings.AsrRuntimeSettingsState
import com.subtitleedit.ui.theme.SubtitleEditComposeTheme
import com.subtitleedit.util.SettingsManager
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class AsrSettingsPresentationTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    @Test fun middleSliderUsesInnerCornersAndTheGroupKeepsItsRoundedOutline() {
        compose.setContent {
            SubtitleEditComposeTheme {
                CompositionLocalProvider(LocalDensity provides Density(2f)) {
                    Box(Modifier.width(240.dp).background(Color.Magenta)) {
                        ModelSettingsGroup(title = "Settings") {
                            SettingsTileSwitchRow(
                                title = "Merge",
                                checked = false,
                                onCheckedChange = {},
                                modifier = Modifier.testTag("first-tile"),
                            )
                            Box(Modifier.testTag("middle-tile")) {
                                ModelSettingsSliderTile("Gap", 0.5f, {}, 0f..1f, steps = 0)
                            }
                            SettingsTileSwitchRow(title = "Smart merge", checked = false, onCheckedChange = {})
                        }
                    }
                }
            }
        }
        val first = compose.onNodeWithTag("first-tile").captureToImage().toPixelMap()
        val middle = compose.onNodeWithTag("middle-tile").captureToImage().toPixelMap()
        assertEquals(Color.Magenta.toArgb(), first[12, 6].toArgb())
        assertEquals(middle[middle.width / 2, 6].toArgb(), middle[12, 6].toArgb())
    }

    @Test fun timelineVadSwitchKeepsTheExistingNavigationAndAlignmentAvailability() {
        val state = mutableStateOf(AsrTimelineSettingsState(useVadTimestamp = true))
        val showParallel = mutableStateOf(true)
        var vadOpens = 0
        compose.setContent {
            SubtitleEditComposeTheme {
                AsrTimelineSettingsScreen(
                    title = "SenseVoice",
                    state = state.value,
                    onBack = {},
                    onOpenVadSettings = { vadOpens++ },
                    onUseVadTimestampChanged = { state.value = state.value.copy(useVadTimestamp = it) },
                    onDynamicPaddingEnabledChanged = {},
                    onFixedSegmentSecondsChanged = {},
                    onFixedSegmentSecondsTextChanged = {},
                    onFixedVadSegmentationChanged = {},
                    onTokenTimestampEnabledChanged = {},
                    onTokenTimestampMergeChanged = {},
                    onSmartMergeChanged = {},
                    onFilterLongMergeChanged = {},
                    onPunctuationSplitChanged = {},
                    onSplitPunctuationChanged = {},
                    onMergeMaxCharactersChanged = {},
                    onMergeGapChanged = {},
                    onMergeGapTextChanged = {},
                    onParallelRecognitionEnabledChanged = if (showParallel.value) {
                        { state.value = state.value.copy(parallelRecognitionEnabled = it) }
                    } else {
                        null
                    },
                )
            }
        }
        val vadLink = compose.onNodeWithText(label(R.string.asr_vad_settings_entry))
        val vadSwitch = compose.onNodeWithText(label(R.string.qwen3_asr_vad_switch))
        val alignment = compose.onNodeWithText(label(R.string.activity_speech_to_subtitle_settings_text_42))
        val parallel = compose.onNodeWithText(label(R.string.sensevoice_parallel_recognition_title))
        vadLink.performScrollTo().performClick()
        compose.runOnIdle { assertEquals(1, vadOpens) }
        alignment.assertDoesNotExist()
        parallel.performScrollTo().assertIsOff().performClick().assertIsOn()
        vadSwitch.performScrollTo().assertIsOn().performClick()
        vadSwitch.assertIsOff()
        vadLink.assertDoesNotExist()
        alignment.performScrollTo().assertIsNotEnabled()
        compose.onNodeWithText(label(R.string.activity_speech_to_subtitle_settings_text_47))
            .performScrollTo().assertIsDisplayed()
        parallel.performScrollTo().assertIsOn()
        compose.runOnIdle { showParallel.value = false }
        parallel.assertDoesNotExist()
    }

    @Test fun funAsrParallelSwitchIsIndependentOfTimelineAndSenseVoice() {
        val settings = SettingsManager.getInstance(compose.activity)
        val model = SettingsManager.ASR_MODEL_FUNASR_NANO
        val prefs = compose.activity.getSharedPreferences("subtitle_edit_settings", 0)
        val original = listOf("asr_timeline_funasr_nano_vad_enabled", "funasr_nano_parallel_recognition", "funasr_nano_npu_enabled")
            .associateWith(prefs.all::get)
        val senseVoice = settings.isSenseVoiceParallelRecognitionEnabled()
        val selected = mutableStateOf(model)
        val refresh = mutableStateOf(0)
        try {
            settings.setAsrVadTimestampEnabled(model, true)
            settings.setFunAsrNpuEnabled(false)
            settings.setFunAsrNanoParallelRecognitionEnabled(false)
            compose.setContent {
                SubtitleEditComposeTheme {
                    Qwen3AsrSettingsScreen(
                        settingsManager = settings, forcedAlignmentAvailable = true,
                        refreshKey = refresh.value, onNavigateBack = {}, onOpenVadSettings = {},
                        modelType = selected.value,
                    )
                }
            }
            val toggle = compose.onNodeWithText(label(R.string.sensevoice_parallel_recognition_title))
            toggle.performScrollTo().assertIsOff().performClick().assertIsOn()
            compose.onNodeWithText(label(R.string.qwen3_asr_vad_switch)).performScrollTo().performClick()
            compose.runOnIdle {
                assertTrue(settings.isFunAsrNanoParallelRecognitionEnabled())
                assertEquals(senseVoice, settings.isSenseVoiceParallelRecognitionEnabled())
                settings.setFunAsrNpuEnabled(true)
                refresh.value++
            }
            toggle.performScrollTo().assertIsOn().performClick().assertIsOff()
            compose.runOnIdle {
                assertFalse(settings.isFunAsrNanoParallelRecognitionEnabled())
                assertEquals(senseVoice, settings.isSenseVoiceParallelRecognitionEnabled())
                selected.value = SettingsManager.ASR_MODEL_QWEN3_ASR
            }
            toggle.assertDoesNotExist()
        } finally {
            settings.restoreSettingsSnapshot(original)
        }
    }

    @Test fun runtimeHotwordsRemainEditableAndRequireExplicitSave() {
        val state = mutableStateOf(AsrRuntimeSettingsState())
        var saved: String? = null
        compose.setContent {
            SubtitleEditComposeTheme {
                AsrRuntimeSettingsScreen(
                    state = state.value,
                    onBack = {},
                    onOpenVadSettings = {},

                    onThreadsChanged = {},
                    onHotwordsEnabledChanged = { state.value = state.value.copy(hotwordsEnabled = it) },
                    onHotwordsChanged = { state.value = state.value.copy(hotwords = it) },
                    onSaveHotwords = { saved = state.value.hotwords },
                    onHotwordsScoreChanged = {},
                )
            }
        }
        compose.onNodeWithText(label(R.string.activity_asr_runtime_settings_hotwords_title))
            .performScrollTo().assertIsOff().performClick().assertIsOn()
        compose.onNode(hasSetTextAction()).performScrollTo().performTextReplacement("Parakeet")
        compose.runOnIdle { assertEquals(null, saved) }
        compose.onNodeWithText(label(R.string.activity_asr_runtime_settings_hotwords_save)).performScrollTo().performClick()
        compose.runOnIdle { assertEquals("Parakeet", saved) }
    }

    @Test fun qwenHotwordsPageOpensBySwipingLeftAndKeepsTheDraftWhenDisabled() {
        val settings = SettingsManager.getInstance(compose.activity)
        val originalHotwords = settings.getQwen3AsrHotwordsText()
        val originalEnabled = settings.isQwen3AsrHotwordsEnabled()
        val draft = "USB DAC\n采样率"
        val funAsrDraft = settings.getFunAsrNanoHotwordsText()
        try {
            settings.setQwen3AsrHotwordsEnabled(false)
            settings.setQwen3AsrHotwordsText("USB DAC")
            compose.setContent {
                SubtitleEditComposeTheme {
                    Qwen3AsrSettingsScreen(
                        settingsManager = settings,
                        forcedAlignmentAvailable = false,
                        refreshKey = 0,
                        onNavigateBack = {},
                        onOpenVadSettings = {},
                    )
                }
            }
            compose.onNodeWithText(label(R.string.qwen3_asr_vad_switch)).assertIsDisplayed()
            compose.onNodeWithTag("qwen3-asr-settings-pager").performTouchInput { swipeLeft() }
            val toggle = compose.onNodeWithText(label(R.string.qwen3_asr_use_hotwords))
            toggle.assertIsDisplayed().assertIsOff()
            compose.onNodeWithText(label(R.string.qwen3_asr_hotwords_help)).performScrollTo().performClick()
            compose.onNodeWithText(compose.activity.getString(R.string.qwen3_asr_hotwords_help_message, 128)).assertIsDisplayed()
            compose.onNodeWithText(label(R.string.confirm)).performClick()
            compose.onNodeWithText("USB DAC").assertIsDisplayed()
            compose.onNodeWithContentDescription(label(R.string.asr_hotwords_add)).performClick()
            val field = compose.onNodeWithTag("asr-hotword-input")
            field.performTextReplacement("采样率,USB DAC")
            compose.onNodeWithText(label(R.string.asr_hotwords_add_action)).assertIsNotEnabled()
            field.performTextReplacement("采样率")
            compose.onNodeWithText(label(R.string.asr_hotwords_add_action)).performClick()
            compose.waitUntil(15_000) { settings.getQwen3AsrHotwordsText() == draft }
            compose.runOnIdle {
                assertEquals(draft, settings.getQwen3AsrHotwordsText())
                assertEquals("", settings.getQwen3AsrHotwords())
            }
            toggle.performScrollTo().performClick().assertIsOn()
            compose.runOnIdle { assertEquals("USB DAC,采样率", settings.getQwen3AsrHotwords()) }
            toggle.performClick().assertIsOff()
            compose.runOnIdle {
                assertEquals(draft, settings.getQwen3AsrHotwordsText())
                assertEquals("", settings.getQwen3AsrHotwords())
            }
            compose.onNodeWithContentDescription(compose.activity.getString(R.string.asr_hotwords_remove, "USB DAC"))
                .performScrollTo().performClick()
            compose.runOnIdle {
                assertEquals("采样率", settings.getQwen3AsrHotwordsText())
                assertEquals(funAsrDraft, settings.getFunAsrNanoHotwordsText())
            }
        } finally {
            settings.setQwen3AsrHotwordsText(originalHotwords)
            settings.setQwen3AsrHotwordsEnabled(originalEnabled)
        }
    }

    @Test fun funAsrNanoUsesItsOwnCtcAndHotwordSettings() {
        val settings = SettingsManager.getInstance(compose.activity)
        val model = SettingsManager.ASR_MODEL_FUNASR_NANO
        val originalVad = settings.isAsrVadTimestampEnabled(model)
        settings.setAsrVadTimestampEnabled(model, false)
        val originalCtc = settings.isSpeechTokenTimestampEnabled(model)
        val originalSenseVoice = settings.isSenseVoiceTimelineEnabled(model)
        val originalHotwords = settings.getFunAsrNanoHotwordsText()
        val originalEnabled = settings.isFunAsrNanoHotwordsEnabled()
        val qwenHotwords = settings.getQwen3AsrHotwordsText()
        val qwen = SettingsManager.ASR_MODEL_QWEN3_ASR
        val qwenSeconds = settings.getSpeechFixedSegmentSeconds(qwen)
        val qwenVadCuts = settings.isSpeechFixedVadSegmentationEnabled(qwen)
        val originalSeconds = settings.getSpeechFixedSegmentSeconds(model)
        val originalVadCuts = settings.isSpeechFixedVadSegmentationEnabled(model)
        try {
            settings.setSpeechFixedSegmentSeconds(8, model)
            settings.setSpeechFixedVadSegmentationEnabled(model, true)
            settings.setSpeechTokenTimestampEnabled(true, model)
            settings.setFunAsrNanoHotwordsEnabled(false)
            settings.setFunAsrNanoHotwordsText("")
            compose.setContent {
                SubtitleEditComposeTheme {
                    Qwen3AsrSettingsScreen(
                        settingsManager = settings,
                        forcedAlignmentAvailable = true,
                        refreshKey = 0,
                        onNavigateBack = {},
                        onOpenVadSettings = {},
                        modelType = model,
                        funAsrNpu = false,
                    )
                }
            }
            val cuts = compose.onNodeWithText(label(R.string.asr_timeline_fixed_vad_title))
            cuts.performScrollTo().assertIsOn().performClick().assertIsOff()
            compose.onNode(hasSetTextAction() and hasText("8")).performScrollTo().performTextReplacement("12")
            compose.runOnIdle {
                assertEquals(12, settings.getSpeechFixedSegmentSeconds(model))
                assertEquals(false, settings.isSpeechFixedVadSegmentationEnabled(model))
                assertEquals(qwenSeconds, settings.getSpeechFixedSegmentSeconds(qwen))
                assertEquals(qwenVadCuts, settings.isSpeechFixedVadSegmentationEnabled(qwen))
            }
            val vad = compose.onNodeWithText(label(R.string.qwen3_asr_vad_switch))
            vad.performScrollTo().performClick()
            cuts.assertDoesNotExist()
            vad.performScrollTo().performClick()
            cuts.performScrollTo().assertIsOff()
            compose.onNodeWithText(label(R.string.funasr_nano_ctc_alignment_switch))
                .performScrollTo().assertIsOn().performClick().assertIsOff()
            compose.onNodeWithText(label(R.string.qwen3_asr_sensevoice_timeline_switch))
                .performScrollTo().assertIsOff().assertIsNotEnabled()
            compose.runOnIdle { assertEquals(false, settings.isSpeechTokenTimestampEnabled(model)) }
            compose.onNodeWithTag("qwen3-asr-settings-pager").performTouchInput { swipeLeft() }
            compose.onNodeWithTag("qwen3-asr-hotwords-input").assertDoesNotExist()
            compose.onNodeWithText(label(R.string.asr_hotwords_import)).assertIsDisplayed()
            compose.onNodeWithText(label(R.string.export)).assertIsNotEnabled()
            val plus = compose.onNodeWithContentDescription(label(R.string.asr_hotwords_add))
            val field = compose.onNodeWithTag("asr-hotword-input")
            val add = compose.onNodeWithText(label(R.string.asr_hotwords_add_action))
            plus.performClick()
            field.performTextReplacement("USB DAC,采样率")
            add.assertIsNotEnabled()
            field.performTextReplacement(" USB DAC ")
            add.performClick()
            compose.waitUntil(15_000) { settings.getFunAsrNanoHotwordsText() == "USB DAC" }
            plus.performClick()
            field.performTextReplacement("USB DAC")
            add.assertIsNotEnabled()
            field.performTextReplacement("采样率")
            add.performClick()
            compose.waitUntil(15_000) { settings.getFunAsrNanoHotwordsText() == "USB DAC\n采样率" }
            assertEquals("", settings.getFunAsrNanoHotwords())
            compose.onNodeWithText(label(R.string.qwen3_asr_use_hotwords)).performScrollTo().performClick()
            compose.runOnIdle {
                assertEquals("USB DAC, 采样率", settings.getFunAsrNanoHotwords())
                assertEquals(qwenHotwords, settings.getQwen3AsrHotwordsText())
            }
            compose.onNodeWithContentDescription(compose.activity.getString(R.string.asr_hotwords_remove, "USB DAC"))
                .performScrollTo().performClick()
            compose.runOnIdle { assertEquals("采样率", settings.getFunAsrNanoHotwords()) }
        } finally {
            settings.setSpeechFixedSegmentSeconds(originalSeconds, model)
            settings.setSpeechFixedVadSegmentationEnabled(model, originalVadCuts)
            settings.setAsrVadTimestampEnabled(model, false)
            settings.setSpeechTokenTimestampEnabled(originalCtc, model)
            settings.setSenseVoiceTimelineEnabled(model, originalSenseVoice)
            settings.setAsrVadTimestampEnabled(model, originalVad)
            settings.setFunAsrNanoHotwordsText(originalHotwords)
            settings.setFunAsrNanoHotwordsEnabled(originalEnabled)
        }
    }

    @Test fun funAsrDefaultsToCtcAndCanSwitchToSenseVoiceIndependently() {
        val settings = SettingsManager.getInstance(compose.activity)
        val model = SettingsManager.ASR_MODEL_FUNASR_NANO
        val prefs = compose.activity.getSharedPreferences("subtitle_edit_settings", 0)
        val keys = listOf(
            "asr_timeline_funasr_nano_vad_enabled",
            "asr_timeline_funasr_nano_token_enabled",
            "funasr_nano_sensevoice_timeline_enabled",
        )
        val saved = prefs.all.filterKeys { it in keys }
        val qwenSenseVoice = settings.isQwen3AsrSenseVoiceTimelineEnabled()
        val qwenAlignment = settings.isSpeechTokenTimestampEnabled(SettingsManager.ASR_MODEL_QWEN3_ASR)
        try {
            prefs.edit().apply { keys.forEach { remove(it) } }.apply()
            assertTrue(settings.isSpeechTokenTimestampEnabled(model))
            assertEquals(false, settings.isSenseVoiceTimelineEnabled(model))
            compose.setContent {
                SubtitleEditComposeTheme {
                    Qwen3AsrSettingsScreen(
                        settingsManager = settings,
                        forcedAlignmentAvailable = true,
                        senseVoiceAvailable = true,
                        refreshKey = 0,
                        onNavigateBack = {},
                        onOpenVadSettings = {},
                        modelType = model,
                        funAsrNpu = false,
                    )
                }
            }
            val ctc = compose.onNodeWithText(label(R.string.funasr_nano_ctc_alignment_switch))
            val senseVoice = compose.onNodeWithText(label(R.string.qwen3_asr_sensevoice_timeline_switch))
            val fixed = compose.onNodeWithText(label(R.string.activity_speech_to_subtitle_settings_text_02))
            val vad = compose.onNodeWithText(label(R.string.qwen3_asr_vad_switch))
            ctc.performScrollTo().assertIsOn()
            senseVoice.performScrollTo().assertIsOff().performClick().assertIsOn()
            ctc.assertIsOff()
            fixed.assertDoesNotExist()
            compose.runOnIdle {
                assertTrue(settings.isSenseVoiceTimelineEnabled(model))
                assertEquals(false, settings.isSpeechTokenTimestampEnabled(model))
                assertEquals(qwenSenseVoice, settings.isQwen3AsrSenseVoiceTimelineEnabled())
            }
            vad.performScrollTo().performClick()
            senseVoice.assertDoesNotExist()
            compose.runOnIdle { assertEquals(false, settings.isSenseVoiceTimelineEnabled(model)) }
            vad.performScrollTo().performClick()
            senseVoice.performScrollTo().assertIsOn()
            ctc.performScrollTo().performClick().assertIsOn()
            senseVoice.assertIsOff()
            fixed.performScrollTo().assertIsDisplayed()
            compose.runOnIdle {
                assertTrue(settings.isSpeechTokenTimestampEnabled(model))
                assertEquals(false, settings.isSenseVoiceTimelineEnabled(model))
                assertEquals(qwenSenseVoice, settings.isQwen3AsrSenseVoiceTimelineEnabled())
                assertEquals(qwenAlignment, settings.isSpeechTokenTimestampEnabled(SettingsManager.ASR_MODEL_QWEN3_ASR))
            }
        } finally {
            prefs.edit().apply {
                keys.forEach { remove(it) }
                saved.forEach { (key, value) -> putBoolean(key, value as Boolean) }
            }.apply()
        }
    }

    @Test fun qwenSenseVoiceTimelineAndForcedAlignmentAreMutuallyExclusive() {
        val settings = SettingsManager.getInstance(compose.activity)
        val model = SettingsManager.ASR_MODEL_QWEN3_ASR
        val originalVad = settings.isAsrVadTimestampEnabled(model)
        settings.setAsrVadTimestampEnabled(model, false)
        val originalSenseVoice = settings.isQwen3AsrSenseVoiceTimelineEnabled()
        val originalForcedAlignment = settings.isSpeechTokenTimestampEnabled(model)
        try {
            settings.setSpeechTokenTimestampEnabled(true, model)
            compose.setContent {
                SubtitleEditComposeTheme {
                    Qwen3AsrSettingsScreen(
                        settingsManager = settings,
                        forcedAlignmentAvailable = true,
                        senseVoiceAvailable = true,
                        refreshKey = 0,
                        onNavigateBack = {},
                        onOpenVadSettings = {},
                    )
                }
            }
            val forcedAlignment = compose.onNodeWithText(label(R.string.qwen3_asr_forced_alignment_switch))
            val senseVoice = compose.onNodeWithText(label(R.string.qwen3_asr_sensevoice_timeline_switch))
            val merge = compose.onNodeWithText(label(R.string.activity_speech_to_subtitle_settings_text_50))
            val fixed = compose.onNodeWithText(label(R.string.activity_speech_to_subtitle_settings_text_02))
            fixed.performScrollTo().assertIsDisplayed()
            forcedAlignment.performScrollTo().assertIsOn()
            senseVoice.performScrollTo().assertIsOff().performClick().assertIsOn()
            forcedAlignment.assertIsOff()
            merge.assertDoesNotExist()
            fixed.assertDoesNotExist()
            compose.runOnIdle {
                assertTrue(settings.isQwen3AsrSenseVoiceTimelineEnabled())
                assertEquals(false, settings.isSpeechTokenTimestampEnabled(model))
            }
            forcedAlignment.performScrollTo().performClick().assertIsOn()
            senseVoice.assertIsOff()
            merge.performScrollTo().assertIsDisplayed()
            fixed.performScrollTo().assertIsDisplayed()
            compose.runOnIdle {
                assertEquals(false, settings.isQwen3AsrSenseVoiceTimelineEnabled())
                assertTrue(settings.isSpeechTokenTimestampEnabled(model))
            }
        } finally {
            settings.setQwen3AsrSenseVoiceTimelineEnabled(originalSenseVoice)
            settings.setSpeechTokenTimestampEnabled(originalForcedAlignment, model)
            settings.setAsrVadTimestampEnabled(model, originalVad)
        }
    }

    @Test fun qwenSenseVoiceTimelineDefaultsOnUntilExplicitlyDisabled() {
        val settings = SettingsManager.getInstance(compose.activity)
        val model = SettingsManager.ASR_MODEL_QWEN3_ASR
        val preferences = compose.activity.getSharedPreferences("subtitle_edit_settings", 0)
        val timelineKey = "qwen3_asr_sensevoice_timeline_enabled"
        val hadTimelineSetting = preferences.contains(timelineKey)
        val originalTimelineSetting = preferences.getBoolean(timelineKey, false)
        val originalVad = settings.isAsrVadTimestampEnabled(model)
        try {
            settings.setAsrVadTimestampEnabled(model, false)
            preferences.edit().remove(timelineKey).commit()
            assertTrue(settings.isQwen3AsrSenseVoiceTimelineEnabled())

            preferences.edit().putBoolean(timelineKey, false).commit()
            assertEquals(false, settings.isQwen3AsrSenseVoiceTimelineEnabled())
        } finally {
            if (hadTimelineSetting) {
                preferences.edit().putBoolean(timelineKey, originalTimelineSetting).commit()
            } else {
                preferences.edit().remove(timelineKey).commit()
            }
            settings.setAsrVadTimestampEnabled(model, originalVad)
        }
    }

    private fun label(id: Int): String = compose.activity.getString(id)
}

@RunWith(AndroidJUnit4::class)
class QwenHotwordsKeyboardTest {
    @get:Rule val compose = createAndroidComposeRule<Qwen3AsrSettingsActivity>()

    @Test fun addingOpensOneFocusedFieldAndCancelLeavesTheListUntouched() {
        val settings = SettingsManager.getInstance(compose.activity)
        val before = settings.getQwen3AsrHotwordsText()
        compose.onNodeWithTag("qwen3-asr-settings-pager").performTouchInput { swipeLeft() }
        val field = compose.onNodeWithTag("asr-hotword-input")
        field.assertDoesNotExist()
        compose.onNodeWithContentDescription(compose.activity.getString(R.string.asr_hotwords_add)).performClick()
        field.assertIsDisplayed().assertIsFocused().performTextReplacement("测试词")
        compose.onNodeWithText(compose.activity.getString(R.string.cancel)).performClick()
        field.assertDoesNotExist()
        assertEquals(before, settings.getQwen3AsrHotwordsText())
    }
}
