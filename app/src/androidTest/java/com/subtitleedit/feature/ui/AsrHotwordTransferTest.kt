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
import com.subtitleedit.util.AsrHotwordFile
import com.subtitleedit.util.SettingsManager
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class AsrHotwordTransferTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()
    @get:Rule val folder = TemporaryFolder()

    @Test fun funAsrImportsAndExports() = verifyTransfer(true)
    @Test fun qwenImportsAndExports() = verifyTransfer(false)

    private fun verifyTransfer(funAsr: Boolean) {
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
                            assertEquals(if (funAsr) "funasr-hotwords.json" else "qwen3-asr-hotwords.json", inputValue)
                            output
                        }
                        else -> error("Unexpected document picker")
                    }
                    dispatchResult(requestCode, Activity.RESULT_OK, AppFilePickerContracts.result(listOf(target)))
                }
            }
        }
        val settings = SettingsManager.getInstance(compose.activity)
        val read = if (funAsr) settings::getFunAsrNanoHotwordsText else settings::getQwen3AsrHotwordsText
        val write = if (funAsr) settings::setFunAsrNanoHotwordsText else settings::setQwen3AsrHotwordsText
        val toggle = if (funAsr) settings::setFunAsrNanoHotwordsEnabled else settings::setQwen3AsrHotwordsEnabled
        val original = read()
        val enabled = if (funAsr) settings.isFunAsrNanoHotwordsEnabled() else settings.isQwen3AsrHotwordsEnabled()
        try {
            write("USB DAC")
            toggle(false)
            compose.setContent {
                CompositionLocalProvider(LocalActivityResultRegistryOwner provides owner) {
                    SubtitleEditComposeTheme { AsrHotwordsSettings(settings, 0, true, funAsr) }
                }
            }
            compose.onNodeWithText(compose.activity.getString(R.string.asr_hotwords_import)).performClick()
            compose.waitUntil(15_000) { read() == "USB DAC\n采样率" }
            compose.onNodeWithText("采样率").assertExists()
            compose.onNodeWithText(compose.activity.getString(R.string.export)).performClick()
            compose.waitUntil(5_000) { output.length() > 0 }
            assertEquals(listOf("USB DAC", "采样率"), AsrHotwordFile.read(output))
            assertEquals("", if (funAsr) settings.getFunAsrNanoHotwords() else settings.getQwen3AsrHotwords())
        } finally {
            write(original)
            toggle(enabled)
        }
    }
}
