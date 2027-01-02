package com.subtitleedit.feature.ui

import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTextReplacement
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.subtitleedit.R
import com.subtitleedit.VocalSeparationSettingsScreen
import com.subtitleedit.ui.theme.SubtitleEditComposeTheme
import com.subtitleedit.util.SettingsManager
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class ModelSettingsPresentationTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    @Test fun asrFilesFoldersAndArchivesHaveSeparateActions() {
        val state = mutableStateOf(AsrModelImportUiState())
        val actions = mutableListOf<AsrModelImportAction>()
        compose.setContent {
            SubtitleEditComposeTheme {
                Column(Modifier.verticalScroll(rememberScrollState())) {
                    ModelManagementImportContent(
                        asr = state.value,
                        llm = LlmModelImportUiState(),
                        demucs = DemucsModelImportUiState(),
                        onAsrAction = { actions += it },
                        onBuiltInVadChanged = {},
                        onLlmAction = {},
                        onDemucsAction = {},
                    )
                }
            }
        }
        fun select(text: Int, expected: AsrModelImportAction) {
            compose.onNodeWithText(label(text)).performScrollTo().assertIsDisplayed().performClick()
            compose.runOnIdle {
                assertEquals(listOf(expected), actions)
                actions.clear()
            }
        }
        select(R.string.model_import_select_model, AsrModelImportAction.SelectEncoder)
        select(R.string.model_import_select_tokens, AsrModelImportAction.SelectTokens)
        select(R.string.model_import_select_folder, AsrModelImportAction.SelectDirectory)
        select(R.string.model_import_archive_select, AsrModelImportAction.SelectArchive)
        compose.runOnIdle {
            state.value = AsrModelImportUiState(
                modelTitleRes = R.string.model_import_qwen3_model,
                encoderLabelRes = R.string.model_import_encoder_model,
                encoderButtonLabelRes = R.string.activity_model_settings_text_06,
                decoderValue = "", joinerValue = "", tokensIsDirectory = true, showForcedAligner = true,
            )
        }
        compose.onNodeWithText(label(R.string.model_import_select_tokens)).assertDoesNotExist()
        select(R.string.activity_model_settings_text_06, AsrModelImportAction.SelectEncoder)
        select(R.string.model_import_select_decoder, AsrModelImportAction.SelectDecoder)
        select(R.string.model_import_select_conv_frontend, AsrModelImportAction.SelectJoiner)
        select(R.string.model_import_select_tokenizer_folder, AsrModelImportAction.SelectTokens)
    }

    @Test fun gemmaDownloadAndResetAreMutuallyExclusiveForBothProviders() {
        assumeTrue(android.os.Process.is64Bit())
        val state = mutableStateOf(LlmModelImportUiState())
        compose.setContent {
            SubtitleEditComposeTheme {
                ModelManagementImportContent(
                    asr = AsrModelImportUiState(),
                    llm = state.value,
                    demucs = DemucsModelImportUiState(),
                    onAsrAction = {},
                    onBuiltInVadChanged = {},
                    onLlmAction = {},
                    onDemucsAction = {},
                )
            }
        }
        val download = compose.onNodeWithContentDescription(label(R.string.model_mgmt_llm_download_title))
        val reset = compose.onNodeWithText(label(R.string.activity_model_settings_text_07))
        for (npu in listOf(false, true)) {
            compose.runOnIdle { state.value = LlmModelImportUiState(useNpu = npu, npuAvailable = true) }
            download.assertExists()
            reset.assertDoesNotExist()
            compose.runOnIdle { state.value = state.value.copy(hasModel = true, modelValue = "gemma.litertlm") }
            download.assertDoesNotExist()
            reset.assertExists()
            compose.runOnIdle { state.value = state.value.copy(hasModel = false, modelValue = "") }
            download.assertExists()
            reset.assertDoesNotExist()
        }
    }

    @Test fun gemmaControlsPersistAndResetOnlyGenerationParameters() {
        assumeTrue(compose.activity.packageName.endsWith(".ci"))
        val settings = SettingsManager.getInstance(compose.activity)
        val original = settings.exportSettingsSnapshot().filterKeys { it.startsWith("llm_") }
        try {
            settings.setLlmNpuEnabled(false)
            val model = settings.getLlmModelPath()
            settings.resetLlmGenerationSettings()
            compose.setContent { SubtitleEditComposeTheme { LlmSettingsScreen(settings, onNavigateBack = {}) } }
            val gpu = compose.onNodeWithText(label(R.string.llm_settings_gpu_title))
            val mtp = compose.onNodeWithText(label(R.string.llm_settings_mtp_title))
            mtp.performScrollTo().assertIsOff().performClick().assertIsOn()
            compose.runOnIdle { assertTrue(settings.isLlmMtpEnabled()) }
            gpu.performScrollTo().performClick()
            mtp.performScrollTo().assertIsNotEnabled()
            val compact = compose.onNodeWithText(label(R.string.llm_settings_auto_compact_title))
            compact.performScrollTo().assertIsOn().performClick().assertIsOff()
            compose.runOnIdle { assertEquals(false, settings.isLlmAutoCompactEnabled()) }
            compose.onNodeWithText(label(R.string.llm_settings_top_k)).performScrollTo().assertIsDisplayed()
            compose.onAllNodes(SemanticsMatcher.keyIsDefined(SemanticsActions.SetProgress))[1]
                .performScrollTo().performSemanticsAction(SemanticsActions.SetProgress) { assertTrue(it(32f)) }
            compose.runOnIdle { assertEquals(32, settings.getLlmTopK()) }
            compose.onNodeWithText(label(R.string.llm_settings_restore_defaults)).performScrollTo().performClick()
            compose.runOnIdle {
                assertEquals(model, settings.getLlmModelPath())
                assertEquals(64, settings.getLlmTopK())
                assertEquals(false, settings.isLlmMtpEnabled())
                assertTrue(settings.isLlmAutoCompactEnabled())
                assertTrue(settings.isLlmGpuPreferred())
            }
            mtp.performScrollTo().assertIsOff()
            compact.performScrollTo().assertIsOn()
        } finally {
            settings.restoreSettingsSnapshot(original)
            check(compose.activity.getSharedPreferences("subtitle_edit_settings", 0).edit().commit())
        }
    }

    @Test fun llmContextChangeStillRescalesAndPersistsTheThinkingBudget() {
        val settings = SettingsManager.getInstance(compose.activity)
        val originalContext = settings.getLlmContextSize()
        val originalBudget = settings.getLlmThinkingBudget()
        try {
            settings.setLlmContextSize(2048)
            settings.setLlmThinkingBudget(512)
            compose.setContent { SubtitleEditComposeTheme { LlmSettingsScreen(settings, onNavigateBack = {}) } }

            compose.onNode(hasSetTextAction() and hasText(label(R.string.llm_settings_context_size)))
                .performScrollTo().performTextReplacement("4096")
            compose.runOnIdle {
                assertEquals(4096, settings.getLlmContextSize())
                assertEquals(1024, settings.getLlmThinkingBudget())
            }
            compose.onNode(hasSetTextAction() and hasText(label(R.string.llm_settings_thinking_budget)))
                .performScrollTo().performTextReplacement("1")
            compose.runOnIdle { assertEquals(64, settings.getLlmThinkingBudget()) }
        } finally {
            settings.setLlmContextSize(originalContext)
            settings.setLlmThinkingBudget(originalBudget)
        }
    }

    @Test fun vocalSeparationThreadAndParallelControlsUseTheOriginalCallbacks() {
        val threads = mutableStateOf(4)
        val parallel = mutableStateOf(false)
        val committedThreads = mutableListOf<Int>()
        compose.setContent {
            SubtitleEditComposeTheme {
                VocalSeparationSettingsScreen(
                    intraOpThreads = threads.value,
                    onIntraOpThreadsChanged = {
                        committedThreads += it
                        threads.value = it
                    },
                    chunkParallelEnabled = parallel.value,
                    onChunkParallelChanged = { parallel.value = it },
                    graphOptimizationEnabled = true,
                    cpuArenaEnabled = true,
                    onGraphOptimizationChanged = {},
                    onCpuArenaChanged = {},
                    onBack = {},
                )
            }
        }
        compose.onNode(SemanticsMatcher.keyIsDefined(SemanticsActions.SetProgress))
            .performScrollTo().performSemanticsAction(SemanticsActions.SetProgress) { assertTrue(it(7f)) }
        compose.runOnIdle { assertEquals(listOf(7), committedThreads) }
        val count = compose.activity.getString(R.string.activity_vocal_separation_settings_text_22, 7)
        compose.onNodeWithText(count).performScrollTo().assertIsDisplayed()
        compose.onNodeWithText(label(R.string.activity_vocal_separation_settings_text_23))
            .performScrollTo().assertIsOff().performClick().assertIsOn()
    }

    private fun label(id: Int): String = compose.activity.getString(id)
}
