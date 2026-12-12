package com.subtitleedit.feature.ui

import android.app.Activity
import androidx.activity.ComponentActivity
import androidx.activity.compose.LocalActivityResultRegistryOwner
import androidx.activity.result.ActivityResultRegistry
import androidx.activity.result.ActivityResultRegistryOwner
import androidx.activity.result.contract.ActivityResultContract
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.core.app.ActivityOptionsCompat
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.subtitleedit.R
import com.subtitleedit.filepicker.AppFilePickerContracts
import com.subtitleedit.ui.theme.SubtitleEditComposeTheme
import com.subtitleedit.util.FunAsrNanoHotwordFile
import com.subtitleedit.util.SettingsManager
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class FunAsrHotwordTransferTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()
    @get:Rule val folder = TemporaryFolder()

    @Test fun buttonsMergeAndExportTheDraftWithoutEnablingIt() {
        val input = folder.newFile("import.json").apply { writeText("""{"hotwords":["采样率","USB DAC","采样率"]}""") }
        val output = folder.newFile("export.json")
        val owner = object : ActivityResultRegistryOwner {
            override val activityResultRegistry = object : ActivityResultRegistry() {
                override fun <I, O> onLaunch(
                    requestCode: Int, contract: ActivityResultContract<I, O>, inputValue: I, options: ActivityOptionsCompat?,
                ) {
                    val target = when (contract) {
                        is AppFilePickerContracts.OpenDocument -> input
                        is AppFilePickerContracts.CreateDocument -> {
                            assertEquals("funasr-hotwords.json", inputValue)
                            output
                        }
                        else -> error("Unexpected document picker")
                    }
                    dispatchResult(requestCode, Activity.RESULT_OK, AppFilePickerContracts.result(listOf(target)))
                }
            }
        }
        val settings = SettingsManager.getInstance(compose.activity)
        val original = settings.getFunAsrNanoHotwordsText()
        val enabled = settings.isFunAsrNanoHotwordsEnabled()
        try {
            settings.setFunAsrNanoHotwordsText("USB DAC")
            settings.setFunAsrNanoHotwordsEnabled(false)
            compose.setContent {
                CompositionLocalProvider(LocalActivityResultRegistryOwner provides owner) {
                    SubtitleEditComposeTheme { FunAsrNanoHotwordsSettings(settings, 0, true) }
                }
            }
            compose.onNodeWithText(compose.activity.getString(R.string.funasr_hotwords_import)).performClick()
            compose.waitUntil(15_000) { settings.getFunAsrNanoHotwordsText() == "USB DAC\n采样率" }
            compose.onNodeWithText("采样率").assertExists()
            compose.onNodeWithText(compose.activity.getString(R.string.export)).performClick()
            compose.waitUntil(5_000) { output.length() > 0 }
            assertEquals(listOf("USB DAC", "采样率"), FunAsrNanoHotwordFile.read(output))
            assertEquals("", settings.getFunAsrNanoHotwords())
        } finally {
            settings.setFunAsrNanoHotwordsText(original)
            settings.setFunAsrNanoHotwordsEnabled(enabled)
        }
    }
}
