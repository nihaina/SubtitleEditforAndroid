package com.subtitleedit.player

import android.content.Context
import androidx.activity.ComponentActivity
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTouchInput
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.subtitleedit.ui.theme.SubtitleEditComposeTheme
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class PlayerEqualizerPresetsTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()
    private val prefs get() = compose.activity.getSharedPreferences("test_eq_presets", Context.MODE_PRIVATE)

    @After fun cleanup() {
        prefs.edit().clear().apply()
    }

    @Test fun saveApplyAndLongPressDeleteAreSeparateFromBuiltIns() {
        prefs.edit().clear().apply()
        val storage = PlayerPreferences(prefs)
        val original = List(10) { it - 4.5f }
        val gains = mutableStateOf(original)
        compose.setContent {
            SubtitleEditComposeTheme {
                PlayerEqualizerPresetControls(
                    gains = gains.value,
                    savedPresets = storage.equalizerPresetChanges.collectAsState(emptyList()).value,
                    onApply = { gains.value = it.gains },
                    onSave = { storage.addEqualizerPreset(it, gains.value) },
                    onDelete = storage::deleteEqualizerPreset
                )
            }
        }
        compose.onNodeWithText("低音").assertDoesNotExist()
        compose.onNodeWithText("预设").performClick()
        compose.onNodeWithText("暂无预设").assertExists()
        compose.onNodeWithContentDescription("新建预设").performClick()
        compose.onNodeWithText("保存").assertIsNotEnabled()
        compose.onNode(hasSetTextAction()).performTextInput("bass")
        compose.onNodeWithText("保存").performClick()
        compose.onNodeWithText("bass").assertIsSelected().performClick()

        compose.onNodeWithText("内置").performClick()
        compose.onNodeWithContentDescription("新建预设").assertDoesNotExist()
        compose.onNodeWithText("低音").performClick()
        val bass = PlayerEqualizer.PRESETS.first { it.id == "bass" }.gains
        compose.runOnIdle { assertEquals(bass, gains.value) }
        compose.onNodeWithText("预设").performClick()
        compose.onNodeWithText("bass").performClick()
        compose.runOnIdle { assertEquals(original, gains.value) }

        compose.runOnIdle { gains.value = bass }
        compose.onNodeWithText("预设").performClick()
        compose.onNodeWithText("bass").performTouchInput { longClick() }
        compose.onNodeWithText("删除").performClick()
        compose.onNodeWithText("暂无预设").assertExists()
        compose.runOnIdle { assertEquals(bass, gains.value) }
    }
}
