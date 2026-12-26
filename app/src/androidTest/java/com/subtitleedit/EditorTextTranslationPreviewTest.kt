package com.subtitleedit

import android.content.Intent
import android.os.SystemClock
import android.view.View
import androidx.activity.compose.setContent
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createEmptyComposeRule
import androidx.lifecycle.ViewModelProvider
import com.subtitleedit.editor.ui.EditorTopBar
import com.subtitleedit.ui.theme.SubtitleEditComposeTheme
import org.junit.Rule
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.subtitleedit.editor.EditorMediaType
import com.subtitleedit.editor.EditorMenuController
import com.subtitleedit.translation.FoxletPageTranslation
import com.subtitleedit.translation.PageTranslationLanguage.Companion.CHINESE
import com.subtitleedit.translation.PageTranslationLanguage.Companion.ENGLISH
import com.subtitleedit.translation.PageTranslationOptions
import com.subtitleedit.util.SettingsManager
import com.subtitleedit.util.SubtitleParser.SubtitleFormat
import com.subtitleedit.view.SourceEditorView
import java.io.File
import java.util.Locale
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class EditorTextTranslationPreviewTest {
    @get:Rule val compose = createEmptyComposeRule()
    private val context get() = InstrumentationRegistry.getInstrumentation().targetContext

    @Test fun translationActionFollowsTheEditorMenusForPlainTextOnly() {
        withDocument(".txt", "This is a plain text file.\n") { scenario ->
            assertTranslationFollowsMenus(scenario)
        }
        withDocument(".md", "# An English heading\n\nA short paragraph.\n") { scenario ->
            assertTranslationFollowsMenus(scenario)
        }
        withDocument(".srt", "1\n00:00:00,000 --> 00:00:01,000\nThis is a subtitle.\n") { scenario ->
            assertActionHidden(scenario, SubtitleFormat.SRT)
        }
        withDocument(".ass", "[Script Info]\nScriptType: v4.00+\n[Events]\n") { scenario ->
            assertActionHidden(scenario, SubtitleFormat.ASS)
        }
    }

    @Test fun translationButtonShowsProgressAndCanCancelWhileTranslating() {
        assumeTrue("Foxlet must be available", FoxletPageTranslation.isSupported)
        ActivityScenario.launch(EditorActivity::class.java).use { scenario ->
            val actions = mutableListOf<EditorMenuController.Action>()
            val controller = EditorMenuController { actions.add(it) }
            scenario.onActivity { activity ->
                activity.setContent { SubtitleEditComposeTheme { EditorTopBar(controller) {} } }
            }
            fun prepare(active: Boolean, running: Boolean = false, transitioning: Boolean = false) {
                compose.runOnIdle {
                    controller.prepare(
                        title = "test.txt", subtitle = "TXT", sourceMode = true, selectedCount = 0,
                        undo = null, redo = null, sourceTransitioning = transitioning,
                        showTextTranslation = true, textTranslationActive = active, textTranslationRunning = running
                    )
                }
            }
            val idle = context.getString(R.string.editor_text_translation_preview)
            val active = context.getString(R.string.editor_text_translation_show_original)
            val progress = SemanticsMatcher.keyIsDefined(SemanticsProperties.ProgressBarRangeInfo)
            prepare(active = false)
            compose.onNodeWithContentDescription(idle).assertIsDisplayed().assertIsEnabled()
            compose.onNode(progress).assertDoesNotExist()
            prepare(active = true, running = true)
            compose.onNode(progress, useUnmergedTree = true).assertWidthIsEqualTo(androidx.compose.ui.unit.Dp(18f))
            compose.onNodeWithContentDescription(active)
                .assert(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription,
                    context.getString(R.string.editor_text_translation_loading)))
                .assertIsEnabled().performClick()
            compose.runOnIdle { assertEquals(listOf(EditorMenuController.Action.TEXT_TRANSLATION), actions) }
            prepare(active = true, running = true, transitioning = true)
            compose.onNodeWithContentDescription(active).assertIsNotEnabled()
            prepare(active = true)
            compose.onNodeWithContentDescription(active).assertIsEnabled()
            compose.onNode(progress).assertDoesNotExist()
            prepare(active = false)
            compose.onNodeWithContentDescription(idle).assertIsDisplayed()
            compose.onNodeWithContentDescription(active).assertDoesNotExist()
        }
    }

    @Test fun previewUsesUnsavedChangesAndLeavesTheSourceIntact() {
        assumeTrue("Foxlet must be available", FoxletPageTranslation.isSupported)
        val options = PageTranslationOptions(ENGLISH, CHINESE)
        val prefix = "\n".repeat(120)
        val suffix = "\n".repeat(120)
        val editedLine = "It has been raining since yesterday afternoon."
        val savedText = prefix + "The train crosses the bridge every day." + suffix
        val editedText = prefix + editedLine + suffix
        val translatedText = runBlocking {
            FoxletPageTranslation.openPreview(context, options, Locale.ENGLISH).use { session ->
                if (session.missingModels(session.plan.requiredModels).isNotEmpty()) null
                else prefix + session.translate(editedLine, ENGLISH).trim() + suffix
            }
        }
        assumeTrue("Install the English to Chinese Foxlet language pack to verify the native preview", translatedText != null)
        val settings = SettingsManager.getInstance(context)
        val oldOptions = settings.getPageTranslationOptions()
        try {
            settings.setPageTranslationOptions(options)
            withDocument(".txt", savedText) { scenario ->
                var originalViewport: SourceEditorView.DocumentViewport? = null
                awaitTranslationAction()
                scenario.onActivity { activity ->
                    activity.findViewById<SourceEditorView>(R.id.etSourceView).apply {
                        replaceDocumentText(editedText)
                        scrollTextToTop(prefix.length)
                    }
                    assertTrue(ViewModelProvider(activity)[EditorViewModel::class.java].hasUnsavedChanges)
                }
                await(scenario) {
                    it.findViewById<SourceEditorView>(R.id.etSourceView).captureDocumentViewport()?.lineOffset == prefix.length
                }
                scenario.onActivity { activity ->
                    val source = activity.findViewById<SourceEditorView>(R.id.etSourceView)
                    source.scrollBy(0, 5)
                    originalViewport = requireNotNull(source.captureDocumentViewport())
                }
                compose.onNodeWithContentDescription(translationLabel()).performClick()
                await(scenario) {
                    it.findViewById<SourceEditorView>(R.id.editor_text_translation_content)
                        ?.captureDocumentViewport()?.lineOffset == prefix.length
                }
                scenario.onActivity { activity ->
                    val preview = activity.findViewById<SourceEditorView>(R.id.editor_text_translation_content)
                    val source = activity.findViewById<SourceEditorView>(R.id.etSourceView)
                    assertFalse(preview.isEnabled)
                    assertEquals(translatedText, preview.getDocumentText())
                    assertNotEquals(savedText, preview.getDocumentText())
                    assertEquals(editedText, source.getDocumentText())
                    assertEquals(View.INVISIBLE, source.visibility)
                    preview.scrollBy(0, 250)
                    activity.onBackPressedDispatcher.onBackPressed()
                    assertNull(activity.findViewById<SourceEditorView>(R.id.editor_text_translation_content))
                    assertEquals(View.VISIBLE, source.visibility)
                    assertEquals(editedText, source.getDocumentText())
                    assertTrue(ViewModelProvider(activity)[EditorViewModel::class.java].hasUnsavedChanges)
                    assertEquals(savedText, File(requireNotNull(activity.intent.getStringExtra(EditorActivity.EXTRA_FILE_PATH))).readText())
                }
                await(scenario) {
                    it.findViewById<SourceEditorView>(R.id.etSourceView).captureDocumentViewport() == originalViewport
                }
            }
        } finally {
            settings.setPageTranslationOptions(oldOptions)
        }
    }

    private fun translationLabel() = context.getString(
        if (FoxletPageTranslation.isSupported) R.string.editor_text_translation_preview
        else R.string.page_translation_unsupported
    )

    private fun awaitTranslationAction() {
        compose.waitUntil(15_000) {
            compose.onAllNodesWithContentDescription(translationLabel()).fetchSemanticsNodes().size == 1
        }
    }

    private fun assertTranslationFollowsMenus(scenario: ActivityScenario<EditorActivity>) {
        await(scenario) { ViewModelProvider(it)[EditorViewModel::class.java].documentLoaded }
        awaitTranslationAction()
        val action = compose.onNodeWithContentDescription(translationLabel()).assertIsDisplayed()
        val file = compose.onNodeWithText(context.getString(R.string.menu_file)).assertIsDisplayed()
        val edit = compose.onNodeWithText(context.getString(R.string.menu_edit)).assertIsDisplayed()
        assertTrue(file.fetchSemanticsNode().boundsInRoot.right <= edit.fetchSemanticsNode().boundsInRoot.left)
        assertTrue(edit.fetchSemanticsNode().boundsInRoot.right <= action.fetchSemanticsNode().boundsInRoot.left)
    }

    private fun assertActionHidden(scenario: ActivityScenario<EditorActivity>, format: SubtitleFormat) {
        await(scenario) {
            val model = ViewModelProvider(it)[EditorViewModel::class.java]
            model.documentLoaded && model.currentFormat == format && model.isSourceViewMode == format.isSourceOnly
        }
        compose.onNodeWithContentDescription(translationLabel()).assertDoesNotExist()
    }

    private fun withDocument(suffix: String, text: String, test: (ActivityScenario<EditorActivity>) -> Unit) {
        val file = File.createTempFile("translation-preview-", suffix, context.cacheDir).apply { writeText(text) }
        try {
            val intent = Intent(context, EditorActivity::class.java)
                .putExtra(EditorActivity.EXTRA_FILE_PATH, file.absolutePath)
                .putExtra(EditorActivity.EXTRA_MEDIA_TYPE, EditorMediaType.SUBTITLE_ONLY.name)
            ActivityScenario.launch<EditorActivity>(intent).use(test)
        } finally {
            file.delete()
        }
    }

    private fun await(scenario: ActivityScenario<EditorActivity>, predicate: (EditorActivity) -> Boolean) {
        val deadline = SystemClock.uptimeMillis() + 15_000
        do {
            var ready = false
            scenario.onActivity { ready = predicate(it) }
            if (ready) return
            SystemClock.sleep(50)
        } while (SystemClock.uptimeMillis() < deadline)
        throw AssertionError("Translation preview did not reach the expected state")
    }
}
