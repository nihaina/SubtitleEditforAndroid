package com.subtitleedit

import android.net.Uri
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.v2.createEmptyComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.lifecycle.Lifecycle
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.subtitleedit.demix.VocalSeparationEngine.Stem
import com.subtitleedit.util.AiProviderConfig
import com.subtitleedit.util.ModelDirectoryManager
import com.subtitleedit.util.SettingsManager
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class ToolModelWarningTest {
    @get:Rule val compose = createEmptyComposeRule()
    @get:Rule val folder = TemporaryFolder()
    private val app get() = ApplicationProvider.getApplicationContext<SubtitleEditApplication>()
    private val settings get() = SettingsManager.getInstance(app)

    @Before fun requireIsolatedApp() {
        assumeTrue("Use -PciDeviceTests=true", app.packageName.endsWith(".ci"))
    }

    private fun assertWarningAbovePicker(message: String, picker: Int) {
        val warning = compose.onNodeWithText(message, substring = true).assertIsDisplayed()
        val input = compose.onNodeWithText(app.getString(picker))
        assertTrue(
            "The model warning should appear before file selection",
            warning.fetchSemanticsNode().boundsInRoot.bottom < input.fetchSemanticsNode().boundsInRoot.top
        )
    }

    @Test fun speechWarningPrecedesFileSelection() {
        val type = settings.getAsrModelType()
        val encoder = settings.getWhisperEncoderPath()
        try {
            settings.setAsrModelType(SettingsManager.ASR_MODEL_WHISPER)
            settings.setWhisperEncoderPath("")
            ActivityScenario.launch(SpeechToSubtitleActivity::class.java).use {
                assertWarningAbovePicker(
                    app.getString(R.string.speech_to_subtitle_asr_model_required),
                    R.string.activity_speech_to_subtitle_text_01
                )
            }
        } finally {
            settings.setWhisperEncoderPath(encoder)
            settings.setAsrModelType(type)
        }
    }

    @Test fun transcriptWarningPrecedesFileSelection() {
        val aligner = settings.getQwen3ForcedAlignerPath()
        try {
            settings.setQwen3ForcedAlignerPath("")
            ActivityScenario.launch(TranscriptMatchActivity::class.java).use {
                assertWarningAbovePicker(
                    app.getString(R.string.transcript_match_aligner_required),
                    R.string.transcript_match_select_text
                )
            }
        } finally {
            settings.setQwen3ForcedAlignerPath(aligner)
        }
    }

    @Test fun separationWarningFollowsUsableModelsOnResume() {
        val previousType = settings.getDemixModelType()
        val keys = listOf("general") + Stem.entries.map { it.fileSuffix }
        val previousUris = keys.associateWith(settings::getDemixModelUri)
        val previousDirectory = ModelDirectoryManager.softwareDirectory()
        val model = Uri.fromFile(folder.newFile("model.onnx").apply { writeText("test") }).toString()
        val warning = app.getString(R.string.vocal_separation_model_required)
        try {
            ModelDirectoryManager.setSoftwareDirectory(folder.root)
            keys.forEach { settings.setDemixModelUri(it, "") }
            settings.setDemixModelType(SettingsManager.DEMIX_MODEL_GENERAL)
            ActivityScenario.launch(VocalSeparationActivity::class.java).use { scenario ->
                assertWarningAbovePicker(warning, R.string.activity_speech_to_subtitle_text_01)
                scenario.moveToState(Lifecycle.State.STARTED)
                settings.setDemixModelUri(Stem.DRUMS.fileSuffix, model)
                scenario.moveToState(Lifecycle.State.RESUMED)
                compose.onNodeWithText(warning).assertExists()

                scenario.moveToState(Lifecycle.State.STARTED)
                settings.setDemixModelType(SettingsManager.DEMIX_MODEL_FT)
                scenario.moveToState(Lifecycle.State.RESUMED)
                compose.onNodeWithText(warning).assertDoesNotExist()
                compose.onNodeWithText(Stem.DRUMS.displayName).assertIsEnabled()
                compose.onNodeWithText(Stem.VOCALS.displayName).assertIsNotEnabled()

                scenario.moveToState(Lifecycle.State.STARTED)
                settings.setDemixModelUri("general", model)
                scenario.moveToState(Lifecycle.State.RESUMED)
                compose.onNodeWithText(warning).assertDoesNotExist()
                compose.onNodeWithText(Stem.VOCALS.displayName).assertIsEnabled()
            }
        } finally {
            previousUris.forEach { (key, uri) -> settings.setDemixModelUri(key, uri) }
            settings.setDemixModelType(previousType)
            ModelDirectoryManager.setSoftwareDirectory(previousDirectory)
        }
    }

    @Test fun aiWarningOnlyAppliesToEnabledLocalFeatures() {
        val translation = settings.getAiTranslationProvider()
        val punctuation = settings.getAiPunctuationProvider()
        val path = settings.getLlmModelPath()
        val queue = app.dependencies.autoTranslateQueue
        val options = queue.snapshot()
        val warning = app.getString(R.string.ai_local_model_required)
        val start = app.getString(R.string.activity_auto_translate_text_06)
        try {
            settings.clearLlmModelPath()
            settings.setAiTranslationProvider(AiProviderConfig.SILICONFLOW)
            settings.setAiPunctuationProvider(AiProviderConfig.LOCAL)
            queue.setOptions(punctuationEnabled = false, translationEnabled = true)
            ActivityScenario.launch(AutoTranslateActivity::class.java).use { scenario ->
                compose.onNodeWithText(warning).assertDoesNotExist()
                compose.onNodeWithText(app.getString(R.string.activity_auto_translate_text_08)).performClick()
                assertWarningAbovePicker(warning, R.string.batch_convert_select_subtitle_files)
                compose.onNodeWithText(start).assertIsNotEnabled()
                compose.onNodeWithText(app.getString(R.string.activity_auto_translate_text_08)).performClick()
                compose.onNodeWithText(warning).assertDoesNotExist()

                scenario.moveToState(Lifecycle.State.STARTED)
                settings.setAiTranslationProvider(AiProviderConfig.LOCAL)
                scenario.moveToState(Lifecycle.State.RESUMED)
                compose.onNodeWithText(warning).assertExists()
                scenario.moveToState(Lifecycle.State.STARTED)
                settings.setLlmModelPath(folder.newFile("gemma-4-E2B-it.litertlm").absolutePath)
                scenario.moveToState(Lifecycle.State.RESUMED)
                compose.onNodeWithText(warning).assertDoesNotExist()
            }
        } finally {
            settings.setAiTranslationProvider(translation)
            settings.setAiPunctuationProvider(punctuation)
            settings.setLlmModelPath(path)
            queue.setOptions(options.punctuationPredictionEnabled, options.translationEnabled)
        }
    }
}
