package com.subtitleedit

import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createEmptyComposeRule
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.subtitleedit.util.SettingsManager
import com.subtitleedit.util.settings.EditorAppearanceSettings
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class EditorAppearanceTest {
    @get:Rule val compose = createEmptyComposeRule()
    private val context get() = InstrumentationRegistry.getInstrumentation().targetContext
    private fun row(id: Int) = compose.onNodeWithText(context.getString(id))

    @Test fun appearanceValidatesHeightsAndPersistsLineCountAcrossRecreation() {
        val manager = SettingsManager.getInstance(context)
        val original = manager.editorAppearance
        try {
            manager.editorAppearance = EditorAppearanceSettings()
            ActivityScenario.launch(EditorSettingsActivity::class.java).use { scenario ->
                row(R.string.editor_appearance).performClick()
                compose.onNodeWithText("180 dp").assertIsDisplayed()
                compose.onNodeWithText("185 dp").assertIsDisplayed()
                compose.onNodeWithText("2 行").assertIsDisplayed()
                row(R.string.editor_list_cards).assertIsDisplayed()
                row(R.string.editor_list_style).performClick()
                row(R.string.editor_list_compact).performClick()
                compose.onNodeWithText(context.getString(R.string.editor_appearance_list_info)).assertExists()
                compose.onNodeWithText(context.getString(R.string.editor_appearance_selected_info)).assertExists()
                compose.onNodeWithText(context.getString(R.string.editor_appearance_actions)).assertExists()
                fun editHeight(title: Int, invalid: String, valid: String) {
                    row(title).performClick()
                    compose.onNode(hasSetTextAction()).performTextReplacement(invalid)
                    row(R.string.confirm).assertIsNotEnabled()
                    compose.onNode(hasSetTextAction()).performTextReplacement(valid)
                    row(R.string.confirm).performClick()
                    compose.onNodeWithText("$valid dp").assertIsDisplayed()
                }
                editHeight(R.string.editor_video_height, "63", "215")
                editHeight(R.string.editor_waveform_height, "601", "150")
                row(R.string.editor_subtitle_lines).performClick()
                for (lines in 1..5) {
                    compose.onNode(hasText("$lines 行") and hasAnyAncestor(isDialog())).assertIsDisplayed()
                }
                compose.onNodeWithText("5 行").performClick()
                assertEquals(EditorAppearanceSettings(215, 150, 5, compactList = true), manager.editorAppearance)
                scenario.recreate()
                compose.onNodeWithText("215 dp").assertIsDisplayed()
                compose.onNodeWithText("150 dp").assertIsDisplayed()
                compose.onNodeWithText("5 行").assertIsDisplayed()
                row(R.string.editor_list_compact).assertIsDisplayed()
                row(R.string.editor_list_style).performClick()
                row(R.string.editor_list_cards).performClick()
                assertEquals(EditorAppearanceSettings(215, 150, 5), manager.editorAppearance)
            }
        } finally {
            manager.editorAppearance = original
        }
    }
}
