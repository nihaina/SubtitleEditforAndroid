package com.subtitleedit.ui

import androidx.compose.ui.test.assertHasNoClickAction
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.subtitleedit.R
import com.subtitleedit.RealtimeSubtitleActivity
import com.subtitleedit.player.RealtimeSubtitlePreferences
import com.subtitleedit.translation.GemmaCaptionEngine
import com.subtitleedit.translation.PageTranslationEngine
import com.subtitleedit.util.AsrModelChoice
import com.subtitleedit.util.SettingsManager
import com.subtitleedit.util.asr.AsrReleases
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class RealtimeTranslationSettingsTest {
    @get:Rule val compose = createAndroidComposeRule<RealtimeSubtitleActivity>()

    @Test fun senseVoiceIsFixedAndReadinessIsIndependentOfFileTranscription() {
        val activity = compose.activity
        assumeTrue(activity.packageName.endsWith(".ci"))
        val settings = SettingsManager.getInstance(activity)
        val global = settings.getAsrModelType()
        val provider = settings.getSenseVoiceProvider()
        val cpu = SettingsManager.SENSEVOICE_PROVIDER_CPU
        val original = AsrModelChoice.SENSEVOICE.paths(settings)
        val fixture = InstrumentationRegistry.getArguments().getString("realtimeFixture")?.let(::File)
        fun node(id: Int) = compose.onNodeWithText(activity.getString(id))
        try {
            settings.setAsrModelType(AsrModelChoice.FUNASR.type)
            settings.setSenseVoiceProvider(SettingsManager.SENSEVOICE_PROVIDER_NPU)
            settings.setSenseVoiceModelPath("", cpu)
            settings.setSenseVoiceTokensPath("", cpu)
            compose.activityRule.scenario.recreate()
            val warning = node(R.string.realtime_subtitle_model_required)
            compose.waitUntil(5000) { runCatching { warning.assertExists() }.isSuccess }
            warning.performScrollTo().assertIsDisplayed()
            node(R.string.realtime_subtitle_start).assertIsNotEnabled()
            node(R.string.speech_to_subtitle_recognition_model).performScrollTo().assertHasNoClickAction()
            compose.onNodeWithText(AsrModelChoice.SENSEVOICE.label).assertIsDisplayed()
            compose.onNodeWithText(AsrModelChoice.FUNASR.label).assertDoesNotExist()
            if (fixture != null) {
                settings.setSenseVoiceModelPath(File(fixture, "${AsrReleases.sv.name}/model.int8.onnx").path, cpu)
                settings.setSenseVoiceTokensPath(File(fixture, "${AsrReleases.sv.name}/tokens.txt").path, cpu)
                compose.activityRule.scenario.recreate()
                compose.waitUntil(5000) {
                    runCatching { node(R.string.realtime_subtitle_start).assertIsEnabled() }.isSuccess
                }
                node(R.string.realtime_subtitle_model_required).assertDoesNotExist()
            }
            assertEquals(AsrModelChoice.FUNASR.type, settings.getAsrModelType())
            assertEquals(SettingsManager.SENSEVOICE_PROVIDER_NPU, settings.getSenseVoiceProvider())
        } finally {
            settings.setAsrModelType(global)
            settings.setSenseVoiceProvider(provider)
            settings.setSenseVoiceModelPath(original.encoder, cpu)
            settings.setSenseVoiceTokensPath(original.tokens, cpu)
        }
    }

    @Test fun switchesEnginesWithoutChangingQuickTranslationSettings() {
        val activity = compose.activity
        assumeTrue(activity.packageName.endsWith(".ci"))
        val settings = SettingsManager.getInstance(activity)
        val prefs = RealtimeSubtitlePreferences(activity)
        val original = prefs.translation
        val quick = settings.getPageTranslationOptions()
        fun node(id: Int) = compose.onNodeWithText(activity.getString(id))
        try {
            val follow = activity.getString(R.string.realtime_subtitle_follow_engine, activity.getString(quick.engine.label))
            compose.onNodeWithText(follow).performScrollTo().performClick()
            node(R.string.page_translation_engine_baidu).performClick()
            node(R.string.realtime_subtitle_translate).performScrollTo().assertIsOff().performClick()
            node(R.string.page_translation_baidu_credentials_required).performScrollTo().assertIsDisplayed()
            node(R.string.realtime_subtitle_bilingual).performScrollTo().assertIsOn().performClick()
            assertEquals(false, prefs.translation.bilingual)
            assertEquals(PageTranslationEngine.BAIDU, prefs.translation.engine)
            node(R.string.page_translation_engine_baidu).performScrollTo().performClick()
            node(R.string.page_translation_engine_google_name).performClick()
            node(R.string.page_translation_baidu_credentials_required).assertDoesNotExist()
            node(R.string.page_translation).performScrollTo().assertIsDisplayed()
            assertEquals("快速翻译设置", activity.getString(R.string.page_translation))
            node(R.string.page_translation_engine_google_name).performScrollTo().performClick()
            node(R.string.realtime_subtitle_gemma_cpu).performClick()
            assertEquals(GemmaCaptionEngine.CPU, prefs.translation.engine)
            node(R.string.realtime_subtitle_local_notice).performScrollTo().assertIsDisplayed()
            compose.onNodeWithText(activity.getString(R.string.realtime_subtitle_gemma_selected, "CPU"))
                .performScrollTo().performClick()
            node(R.string.realtime_subtitle_gemma_npu).performClick()
            assertEquals(GemmaCaptionEngine.NPU, prefs.translation.engine)
            compose.onNodeWithText(activity.getString(R.string.realtime_subtitle_gemma_selected, "NPU"))
                .performScrollTo().assertIsDisplayed()
            assertEquals(quick, settings.getPageTranslationOptions())
        } finally {
            prefs.translation = original
        }
    }
}
