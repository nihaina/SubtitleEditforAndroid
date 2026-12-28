package com.subtitleedit

import android.net.Uri
import android.os.Process
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.junit4.v2.createEmptyComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.lifecycle.ViewModelProvider
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.subtitleedit.util.ModelDownloader
import com.subtitleedit.util.SettingsManager
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class LlmModelImportTest {
    @get:Rule val compose = createEmptyComposeRule()
    @get:Rule val folder = TemporaryFolder()

    @Test fun oneClickImportIsReplacedByResetUntilSelectionIsCleared() {
        val app = ApplicationProvider.getApplicationContext<SubtitleEditApplication>()
        assumeTrue(Process.is64Bit() && app.packageName.endsWith(".ci"))
        val settings = SettingsManager.getInstance(app)
        assumeTrue(settings.getLlmModelPath().isBlank())
        val download = app.getString(R.string.model_mgmt_llm_download_title)
        val reset = app.getString(R.string.model_mgmt_reset)
        val model = folder.newFile("test-gemma-4.litertlm").apply { writeText("LITERTLM") }
        try {
            ActivityScenario.launch(ModelManagementActivity::class.java).use { scenario ->
                // ASR and vocal separation retain their switch buttons.
                compose.onAllNodesWithText(app.getString(R.string.activity_model_settings_text_09))
                    .assertCountEquals(2)
                compose.onNodeWithContentDescription(download).performScrollTo().performClick()
                val options = ModelDownloader.LLM_MODELS
                options.forEach { compose.onNodeWithText(it.displayName, substring = true).assertIsDisplayed() }
                compose.onNodeWithText(options.first().displayName, substring = true).performClick()
                compose.onNodeWithText(app.getString(R.string.model_mgmt_download_and_import)).assertIsDisplayed()
                compose.onNodeWithText(app.getString(R.string.cancel)).performClick()

                scenario.onActivity {
                    ViewModelProvider(it)[ModelManagementViewModel::class.java]
                        .onDocumentPicked(ModelPickTarget.LLM_MODEL, Uri.fromFile(model))
                }
                compose.waitUntil(5_000) { settings.getLlmModelPath().isNotEmpty() }
                compose.onNodeWithText(model.name).assertExists()
                compose.onNodeWithContentDescription(download).assertDoesNotExist()
                compose.onNodeWithText(reset).performScrollTo().performClick()
                compose.onNode(hasText(reset) and hasAnyAncestor(isDialog())).performClick()
                compose.waitUntil(5_000) { settings.getLlmModelPath().isBlank() }
                compose.onNodeWithContentDescription(download).performScrollTo().assertIsDisplayed()
                assertTrue(model.isFile)
            }
        } finally {
            settings.clearLlmModelPath()
        }
    }
}
