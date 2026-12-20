package com.subtitleedit

import android.content.Context
import android.content.Intent
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.junit4.v2.createEmptyComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.subtitleedit.util.FunAsrNpuCache
import com.subtitleedit.util.ModelDirectoryManager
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
        assumeTrue(!current.directory.exists() && !stale.directory.exists())
        val original = ModelDirectoryManager.softwareDirectory()
        val temporary = File(app.cacheDir, "models-ui-${System.nanoTime()}")
        try {
            ModelDirectoryManager.setSoftwareDirectory(temporary)
            for (cache in listOf(current, stale)) {
                check(cache.directory.mkdirs())
                cache.target(4, "a".repeat(64)).writeText("data")
            }
            // Open the model list directly without launching the storage permission screen.
            val intent = Intent(app, ModelManagementActivity::class.java)
                .putExtra("state_selected_page", 1)
            ActivityScenario.launch<ModelManagementActivity>(intent).use {
                val title = app.getString(R.string.model_mgmt_funasr_npu_internal)
                val invalid = app.getString(R.string.model_mgmt_funasr_npu_invalid)
                val export = app.getString(R.string.export)
                compose.waitUntil(10_000) {
                    compose.onAllNodes(androidx.compose.ui.test.hasText(title)).fetchSemanticsNodes().isNotEmpty()
                }
                compose.onNodeWithContentDescription("$title $export").assertIsDisplayed().assertIsEnabled()
                compose.onNodeWithText(invalid).assertExists()
                compose.onNodeWithContentDescription("$invalid $export").assertDoesNotExist()
            }
        } finally {
            ModelDirectoryManager.setSoftwareDirectory(original)
            current.directory.deleteRecursively()
            stale.directory.deleteRecursively()
            temporary.deleteRecursively()
        }
    }
}
