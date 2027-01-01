package com.subtitleedit

import android.content.Context
import android.content.Intent
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.hasScrollToIndexAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.performScrollToNode
import androidx.lifecycle.ViewModelProvider
import androidx.compose.ui.test.junit4.v2.createEmptyComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.subtitleedit.util.FunAsrNpuCache
import com.subtitleedit.util.ModelDirectoryManager
import com.subtitleedit.util.QnnRuntimeAvailability
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import java.io.File
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class FunAsrModelManagementTest {
    @get:Rule val compose = createEmptyComposeRule()

    @Test fun onlyCurrentDeviceEncoderOffersExport() {
        val app = ApplicationProvider.getApplicationContext<Context>()
        assumeTrue(app.packageName.endsWith(".ci"))
        val current = FunAsrNpuCache.forDevice(app)
        val stale = FunAsrNpuCache(app.filesDir, "different-device")
        val legacy = File(app.filesDir, "models/sensevoice-qnn/${QnnRuntimeAvailability.VERSION}")
        assumeTrue(!current.directory.exists() && !stale.directory.exists() && !legacy.exists())
        val original = ModelDirectoryManager.softwareDirectory()
        val temporary = File(app.cacheDir, "models-ui-${System.nanoTime()}")
        try {
            ModelDirectoryManager.setSoftwareDirectory(temporary)
            for (cache in listOf(current, stale)) {
                check(cache.directory.mkdirs())
                cache.target(4, "a".repeat(64)).writeText("data")
            }
            check(legacy.mkdirs())
            val oldModel = legacy.resolve("model.bin").apply { writeText("archived") }
            // Open the model list directly without launching the storage permission screen.
            val intent = Intent(app, ModelManagementActivity::class.java)
                .putExtra("state_selected_page", 1)
            ActivityScenario.launch<ModelManagementActivity>(intent).use { scenario ->
                val title = app.getString(R.string.model_mgmt_funasr_npu_internal)
                val invalid = app.getString(R.string.model_mgmt_funasr_npu_invalid)
                val export = app.getString(R.string.export)
                compose.waitUntil(10_000) {
                    compose.onAllNodes(androidx.compose.ui.test.hasText(title)).fetchSemanticsNodes().isNotEmpty()
                }
                compose.onNodeWithContentDescription("$title $export").assertIsDisplayed().assertIsEnabled()
                scenario.onActivity { activity ->
                    val state = ViewModelProvider(activity)[ModelManagementViewModel::class.java].state.value
                    for (directory in listOf(stale.directory, legacy)) {
                        val row = state.models.single { it.path == directory.absolutePath }
                        assertEquals(app.getString(R.string.model_mgmt_category_other), row.category)
                        assertFalse(row.canExport)
                    }
                }
                assertEquals("archived", oldModel.readText())
                // Other files are at the bottom and may be outside the composed viewport.
                compose.onNode(hasScrollToIndexAction() and
                    SemanticsMatcher.keyIsDefined(SemanticsProperties.VerticalScrollAxisRange))
                    .performScrollToNode(hasText(invalid))
                compose.onNodeWithText(invalid).assertIsDisplayed()
                compose.onNodeWithContentDescription("$invalid $export").assertDoesNotExist()
            }
        } finally {
            ModelDirectoryManager.setSoftwareDirectory(original)
            current.directory.deleteRecursively()
            stale.directory.deleteRecursively()
            legacy.resolve("model.bin").delete()
            legacy.delete()
            temporary.deleteRecursively()
        }
    }
}
