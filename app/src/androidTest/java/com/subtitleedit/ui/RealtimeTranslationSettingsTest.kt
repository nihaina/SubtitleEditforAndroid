package com.subtitleedit.ui

import android.graphics.Bitmap
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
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
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class RealtimeTranslationSettingsTest {
    @get:Rule val compose = createAndroidComposeRule<RealtimeSubtitleActivity>()

    @Test fun onlyCpuModelsAreOfferedAndConfirmationDoesNotChangeFileTranscription() {
        val activity = compose.activity
        assumeTrue(activity.packageName.endsWith(".ci"))
        val settings = SettingsManager.getInstance(activity)
        val prefs = RealtimeSubtitlePreferences(activity)
        val original = prefs.model
        val global = settings.getAsrModelType()
        val provider = settings.getSenseVoiceProvider()
        val npu = settings.isFunAsrNpuEnabled()
        val cpu = SettingsManager.SENSEVOICE_PROVIDER_CPU
        val sense = AsrModelChoice.SENSEVOICE.paths(settings)
        val funAsr = settings.getFunAsrNanoModelPath()
        val args = InstrumentationRegistry.getArguments()
        val fixture = args.getString("realtimeFixture")?.let(::File)
        fun node(id: Int) = compose.onNodeWithText(activity.getString(id))
        fun waitForOptions() {
            val row = node(R.string.speech_to_subtitle_recognition_model)
            compose.waitUntil(5000) { runCatching { row.assertIsEnabled() }.isSuccess }
        }
        fun open() = node(R.string.speech_to_subtitle_recognition_model).performScrollTo().performClick()
        fun option(label: String) = compose.onNode(hasText(label) and hasAnyAncestor(isDialog()))
        fun capture(name: String, image: () -> Bitmap) {
            if (args.getString("captureRealtime") != "true") return
            File(activity.cacheDir, "realtime-$name.png").outputStream().use {
                image().compress(Bitmap.CompressFormat.PNG, 100, it)
            }
        }
        try {
            settings.setSenseVoiceProvider(SettingsManager.SENSEVOICE_PROVIDER_NPU)
            settings.setFunAsrNpuEnabled(true)
            settings.clearFunAsrNanoModelPath()
            prefs.model = AsrModelChoice.SENSEVOICE
            compose.activityRule.scenario.recreate()
            waitForOptions()
            open()
            option("SenseVoice CPU").assertIsSelected()
            for (choice in AsrModelChoice.entries - setOf(AsrModelChoice.SENSEVOICE, AsrModelChoice.FUNASR)) {
                option(choice.label).assertDoesNotExist()
            }
            option("Fun-ASR-Nano CPU").performClick()
            option("Fun-ASR-Nano CPU").assertIsSelected()
            node(R.string.cancel).performClick()
            assertEquals(AsrModelChoice.SENSEVOICE, prefs.model)
            open()
            option("Fun-ASR-Nano CPU").performClick()
            node(R.string.confirm).performClick()
            assertEquals(AsrModelChoice.FUNASR, prefs.model)
            assertEquals(global, settings.getAsrModelType())
            assertEquals(true, settings.isFunAsrNpuEnabled())
            assertEquals(SettingsManager.SENSEVOICE_PROVIDER_NPU, settings.getSenseVoiceProvider())
            node(R.string.realtime_subtitle_funasr_required).assertIsDisplayed()
            node(R.string.realtime_subtitle_start).assertIsNotEnabled()
            settings.setAsrModelType(SettingsManager.ASR_MODEL_WHISPER)
            if (fixture != null) {
                settings.setSenseVoiceModelPath(File(fixture, "sense-ja/model.int8.onnx").path, cpu)
                settings.setSenseVoiceTokensPath(File(fixture, "sense-ja/tokens.txt").path, cpu)
                settings.setFunAsrNanoModelPath(File(fixture, "model").path)
            }
            compose.activityRule.scenario.recreate()
            waitForOptions()
            compose.onNodeWithText("Fun-ASR-Nano CPU").assertIsDisplayed()
            if (fixture != null) {
                node(R.string.realtime_subtitle_start).assertIsEnabled()
                capture("models-page") { compose.onRoot().captureToImage().asAndroidBitmap() }
                open()
                compose.onNodeWithText(activity.getString(R.string.speech_to_subtitle_models_imported, 2))
                    .assertIsDisplayed()
                option("Fun-ASR-Nano CPU").assertIsSelected()
                capture("models-dialog") { compose.onNode(isDialog()).captureToImage().asAndroidBitmap() }
                node(R.string.cancel).performClick()
            }
        } finally {
            prefs.model = original
            settings.setAsrModelType(global)
            settings.setSenseVoiceProvider(provider)
            settings.setFunAsrNpuEnabled(npu)
            settings.setSenseVoiceModelPath(sense.encoder, cpu)
            settings.setSenseVoiceTokensPath(sense.tokens, cpu)
            settings.setFunAsrNanoModelPath(funAsr)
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
