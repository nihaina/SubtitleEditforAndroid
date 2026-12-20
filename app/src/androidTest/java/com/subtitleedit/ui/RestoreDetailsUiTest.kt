package com.subtitleedit.ui

import android.app.Activity
import android.app.Instrumentation
import androidx.activity.ComponentActivity
import androidx.compose.runtime.remember
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasScrollAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.subtitleedit.MainTopLevelPages
import com.subtitleedit.MainTopLevelPagesState
import com.subtitleedit.R
import com.subtitleedit.model.FileBrowserViewMode
import com.subtitleedit.ui.theme.SubtitleEditComposeTheme
import com.subtitleedit.SettingsActivity
import com.subtitleedit.filepicker.AppFilePickerContracts
import com.subtitleedit.filepicker.FilePickerActivity
import com.subtitleedit.util.SettingsManager
import org.json.JSONObject
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

@RunWith(AndroidJUnit4::class)
class RestoreDetailsUiTest {
    @get:Rule val compose = createAndroidComposeRule<SettingsActivity>()

    /** Exercise the actual restore button, picker result, IO and dialog using a synthetic backup. */
    @Test fun pickerResultShowsSkippedItemsAndReasonsOnlyWhenNeeded() {
        val activity = compose.activity
        val settings = SettingsManager.getInstance(activity)
        val player = com.subtitleedit.player.PlayerPreferences.getInstance(activity)
        val wasPlayerMode = player.playerModeEnabled
        val before = settings.isHardwareDecodingEnabled()
        val fixture = File.createTempFile("restore-report-", ".json", activity.cacheDir)
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val monitor = instrumentation.addMonitor(FilePickerActivity::class.java.name,
            Instrumentation.ActivityResult(Activity.RESULT_OK, AppFilePickerContracts.result(listOf(fixture))), true)
        fun clickRestore() {
            val label = activity.getString(R.string.settings_restore)
            compose.onNode(hasScrollAction()).performScrollToNode(hasText(label))
            compose.onNodeWithText(label).performClick()
        }
        fun backup(fields: JSONObject) = fixture.writeText(JSONObject().put("schemaVersion", 1)
            .put("settings", fields).toString())
        fun hardware(value: Boolean) = JSONObject().put("hardware_decoding_enabled",
            JSONObject().put("type", "boolean").put("value", value))
        try {
            // The standalone restore action belongs to the editor settings, not the player-only panel.
            if (wasPlayerMode) {
                player.playerModeEnabled = false
                compose.activityRule.scenario.recreate()
            }
            backup(hardware(false).apply {
                repeat(18) { put("future_$it", JSONObject().put("type", "string").put("value", "private-value")) }
            })
            clickRestore()
            val title = activity.getString(R.string.settings_restore_details_title, 18)
            compose.waitUntil(15_000) { compose.onAllNodes(hasText(title)).fetchSemanticsNodes().isNotEmpty() }
            compose.onNodeWithText(title).assertIsDisplayed()
            compose.onNode(hasScrollAction() and androidx.compose.ui.test.hasAnyAncestor(androidx.compose.ui.test.isDialog()))
                .performScrollToNode(hasText("设置 · future_17"))
            compose.onNodeWithText("设置 · future_17").assertIsDisplayed()
            assertTrue(compose.onAllNodes(hasText(activity.getString(R.string.restore_reason_unknown)))
                .fetchSemanticsNodes().isNotEmpty())
            compose.onNodeWithText("private-value").assertDoesNotExist()
            assertFalse(settings.isHardwareDecodingEnabled())
            compose.onNodeWithText(activity.getString(android.R.string.ok)).performClick()
            compose.onNodeWithText(title).assertDoesNotExist()

            backup(hardware(true))
            clickRestore()
            compose.waitUntil(15_000) { settings.isHardwareDecodingEnabled() }
            compose.waitForIdle()
            compose.onNode(androidx.compose.ui.test.isDialog()).assertDoesNotExist()
        } finally {
            instrumentation.removeMonitor(monitor)
            fixture.delete()
            settings.setHardwareDecodingEnabled(before)
            player.playerModeEnabled = wasPlayerMode
        }
    }
}


@RunWith(AndroidJUnit4::class)
class MainRestoreDetailsUiTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    @Test fun settingsTabShowsTheFailedItemAndSpecificReason() {
        val activity = compose.activity
        val file = File.createTempFile("tab-restore-report-", ".json", activity.cacheDir).apply {
            writeText("""{"schemaVersion":1,"settings":{"theme_mode":{"type":"string","value":"invalid-fixture"}}}""")
        }
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val monitor = instrumentation.addMonitor(FilePickerActivity::class.java.name,
            Instrumentation.ActivityResult(Activity.RESULT_OK, AppFilePickerContracts.result(listOf(file))), true)
        try {
            compose.setContent {
                SubtitleEditComposeTheme {
                    MainTopLevelPages(selectedPage = R.id.nav_settings, activePage = R.id.nav_settings,
                        refreshVersion = 0, selectionVersion = 0, state = remember { MainTopLevelPagesState() },
                        playerModeEnabled = false, viewMode = FileBrowserViewMode.DETAILED,
                        onOpenDirectory = {}, onToolbarChanged = { _, _, _ -> })
                }
            }
            val label = activity.getString(R.string.settings_restore)
            compose.onNode(hasScrollAction()).performScrollToNode(hasText(label))
            compose.onNodeWithText(label).performClick()
            val title = activity.getString(R.string.settings_restore_details_title, 1)
            compose.waitUntil(15_000) { compose.onAllNodes(hasText(title)).fetchSemanticsNodes().isNotEmpty() }
            compose.onNodeWithText("设置 · 主题模式 · theme_mode").assertIsDisplayed()
            compose.onNodeWithText(activity.getString(R.string.restore_reason_value)).assertIsDisplayed()
            compose.onNodeWithText("invalid-fixture").assertDoesNotExist()
            compose.onNodeWithText(activity.getString(android.R.string.ok)).performClick()
            compose.onNodeWithText(title).assertDoesNotExist()
        } finally {
            instrumentation.removeMonitor(monitor)
            file.delete()
        }
    }
}
