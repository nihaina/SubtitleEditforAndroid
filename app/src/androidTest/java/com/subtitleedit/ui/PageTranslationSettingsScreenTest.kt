package com.subtitleedit.ui

import androidx.activity.ComponentActivity
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.subtitleedit.PageTranslationSettingsState
import com.subtitleedit.R
import com.subtitleedit.translation.PageTranslationLanguage.Companion.CHINESE
import com.subtitleedit.translation.PageTranslationOptions
import com.subtitleedit.ui.settings.PageTranslationSettingsScreen
import com.subtitleedit.ui.theme.SubtitleEditComposeTheme
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class PageTranslationSettingsScreenTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    @Test fun defaultsToGoogleAndShowsProviderChoices() {
        val state = mutableStateOf(PageTranslationSettingsState(
            options = PageTranslationOptions(target = CHINESE),
        ))
        compose.setContent {
            SubtitleEditComposeTheme {
                PageTranslationSettingsScreen(
                    state = state.value,
                    onEngineChanged = { state.value = state.value.copy(options = state.value.options.copy(engine = it)) },
                    onSourceChanged = { state.value = state.value.copy(options = state.value.options.copy(source = it)) },
                    onTargetChanged = { state.value = state.value.copy(options = state.value.options.copy(target = it)) },
                    onBaiduAppIdChanged = { state.value = state.value.copy(baiduAppId = it) },
                    onBaiduSecretKeyChanged = { state.value = state.value.copy(baiduSecretKey = it) },
                    onBack = {},
                )
            }
        }

        fun node(id: Int) = compose.onNodeWithText(compose.activity.getString(id))
        node(R.string.page_translation_engine_google).assertIsDisplayed()
        node(R.string.page_translation_google_disclaimer).performScrollTo().assertIsDisplayed()
        node(R.string.page_translation_baidu_settings).assertDoesNotExist()

        node(R.string.page_translation_engine_google).performScrollTo().performClick()
        node(R.string.page_translation_engine_baidu).performClick()
        node(R.string.page_translation_baidu_settings).performScrollTo().assertIsDisplayed()
        node(R.string.page_translation_baidu_credentials_required).performScrollTo().assertIsDisplayed()
        node(R.string.page_translation_baidu_app_id).performScrollTo().performTextInput("demo-id")
        node(R.string.page_translation_baidu_secret_key).performScrollTo().performTextInput("demo-key")
        node(R.string.page_translation_baidu_credentials_required).assertDoesNotExist()
        node(R.string.page_translation_baidu_secret_key)
            .assert(SemanticsMatcher.keyIsDefined(SemanticsProperties.Password))
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.EditableText, AnnotatedString("••••••••")))

        node(R.string.page_translation_engine_baidu).performScrollTo().performClick()
        node(R.string.page_translation_engine_google).performClick()
        node(R.string.page_translation_baidu_settings).assertDoesNotExist()
        node(R.string.page_translation_engine_google).performScrollTo().performClick()
        node(R.string.realtime_subtitle_gemma_cpu).performClick()
        node(R.string.page_translation_gemma_notice).performScrollTo().assertIsDisplayed()
        compose.onNodeWithText(compose.activity.getString(R.string.realtime_subtitle_gemma_selected, "CPU"))
            .performScrollTo().performClick()
        node(R.string.realtime_subtitle_gemma_npu).performClick()
        compose.onNodeWithText(compose.activity.getString(R.string.realtime_subtitle_gemma_selected, "NPU"))
            .performScrollTo().assertIsDisplayed()
        node(R.string.page_translation_google_disclaimer).assertDoesNotExist()
        node(R.string.page_translation_baidu_disclaimer).assertDoesNotExist()
    }
}
