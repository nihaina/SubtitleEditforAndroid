package com.subtitleedit.feature.ui

import androidx.compose.foundation.layout.size
import androidx.compose.material3.Surface
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.subtitleedit.R
import com.subtitleedit.ui.theme.SubtitleEditComposeTheme
import com.subtitleedit.util.AsrModelChoice
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class SpeechModelPickerTest {
    @get:Rule val compose = createComposeRule()

    private val context get() = InstrumentationRegistry.getInstrumentation().targetContext
    private val options = SpeechModelOptionsUi(
        imported = listOf(AsrModelChoice.SENSEVOICE),
        missing = AsrModelChoice.entries - AsrModelChoice.SENSEVOICE
    )

    @Test fun largeTextRevealsCurrentModelAndAllowsScrollingToImportedModels() {
        val selections = mutableListOf<AsrModelChoice>()
        compose.setContent {
            CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, 1.8f)) {
                SubtitleEditComposeTheme(darkTheme = true) {
                    Surface(modifier = Modifier.size(280.dp)) {
                        SpeechModelList(options, AsrModelChoice.WHISPER) { selections += it }
                    }
                }
            }
        }
        compose.onNodeWithText(AsrModelChoice.WHISPER.label).assertIsSelected().assertIsDisplayed()
        compose.onNodeWithText(context.getString(R.string.speech_to_subtitle_models_imported, 1))
            .performScrollTo().assertIsDisplayed()
        compose.onNodeWithText(AsrModelChoice.SENSEVOICE.label).performScrollTo().performClick()
        assertEquals(listOf(AsrModelChoice.SENSEVOICE), selections)
    }

    @Test fun disablingPickerClosesDialogWithoutSelectingOrReopening() {
        val enabled = mutableStateOf(true)
        compose.setContent {
            SubtitleEditComposeTheme {
                SpeechModelPicker(AsrModelChoice.WHISPER, options, enabled.value) { error("Unexpected selection") }
            }
        }
        val picker = compose.onNodeWithText(context.getString(R.string.speech_to_subtitle_recognition_model))
        picker.performClick()
        compose.onNode(isDialog()).assertExists()
        compose.runOnIdle { enabled.value = false }
        picker.assertIsNotEnabled()
        compose.onNode(isDialog()).assertDoesNotExist()
        compose.runOnIdle { enabled.value = true }
        compose.onNode(isDialog()).assertDoesNotExist()
    }
}
