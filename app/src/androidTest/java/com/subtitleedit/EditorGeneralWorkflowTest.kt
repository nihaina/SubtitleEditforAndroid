package com.subtitleedit

import android.content.Context
import androidx.compose.ui.test.junit4.v2.createEmptyComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.ViewModelProvider
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.subtitleedit.util.SettingsManager
import com.subtitleedit.util.settings.EditorGeneralSettings
import org.junit.After
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class EditorGeneralWorkflowTest {
    @get:Rule val compose = createEmptyComposeRule()
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val settings = SettingsManager.getInstance(context)
    private val original = settings.editorGeneral

    @After fun cleanUp() {
        settings.editorGeneral = original
    }

    @Test fun newAndInsertedDurationsAreIndependentAndDeleteCanSkipConfirmation() {
        settings.editorGeneral = EditorGeneralSettings(newDurationMs = 4200, insertDurationMs = 1250, confirmDelete = false)
        ActivityScenario.launch(EditorActivity::class.java).use { scenario ->
            compose.onNodeWithContentDescription(context.getString(R.string.menu_file)).performClick()
            compose.onNodeWithText(context.getString(R.string.menu_new)).performClick()
            scenario.onActivity {
                val model = ViewModelProvider(it)[EditorViewModel::class.java]
                assertEquals(4200L, model.subtitleEntries.single().endTime)
                it.rows.insertSubtitle(true, 0)
                assertEquals(5450L, model.subtitleEntries[1].endTime)
                it.rows.deleteSingleSubtitle(1)
                assertEquals(1, model.subtitleEntries.size)
                it.finish()
            }
            compose.waitUntil(5000) { scenario.state == Lifecycle.State.DESTROYED }
        }
    }
}
