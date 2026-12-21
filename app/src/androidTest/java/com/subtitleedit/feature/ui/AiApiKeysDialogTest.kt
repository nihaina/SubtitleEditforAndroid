package com.subtitleedit.feature.ui

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextReplacement
import androidx.lifecycle.ViewModelProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.subtitleedit.AiSettingsActivity
import com.subtitleedit.AiSettingsEvent
import com.subtitleedit.AiSettingsViewModel
import com.subtitleedit.R
import com.subtitleedit.util.AiApiKey
import com.subtitleedit.util.AiProviderConfig
import com.subtitleedit.util.SettingsManager
import java.util.UUID
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class AiApiKeysDialogTest {
    @get:Rule val compose = createAndroidComposeRule<AiSettingsActivity>()

    @Test
    fun authenticationTargetsOnlyTheSelectedKeyAndResetsOnStop() = runBlocking {
        // Drive the callback on a separate model so the test never opens the system
        // prompt or writes credentials to the device clipboard.
        val model = AiSettingsViewModel(compose.activity.application)
        model.onStop()
        model.updateScreenState { it.copy(apiKeyDraft = listOf(AiApiKey("first"), AiApiKey("second"))) }
        model.revealApiKey(1)
        assertEquals(AiSettingsEvent.Authenticate, withTimeout(2_000) { model.events.first() })
        assertNull(model.state.value.visibleApiKeyIndex)
        model.onAuthenticationSucceeded()
        assertEquals(1, model.state.value.visibleApiKeyIndex)
        model.revealApiKey(0)
        assertEquals(0, model.state.value.visibleApiKeyIndex)
        model.onStop()
        assertNull(model.state.value.visibleApiKeyIndex)
        model.requestCopyApiKey(1)
        assertEquals(AiSettingsEvent.Authenticate, withTimeout(2_000) { model.events.first() })
        model.onAuthenticationError(null)
        assertNull(model.state.value.visibleApiKeyIndex)
    }

    @Test
    fun editingReorderingAndCancellingKeepTheSavedOrder() {
        val activity = compose.activity
        val settings = SettingsManager.getInstance(activity)
        val original = settings.getAiProvider()
        val provider = compose.runOnIdle {
            val model = ViewModelProvider(activity)[AiSettingsViewModel::class.java]
            check(model.addProvider("API ${UUID.randomUUID().toString().take(8)}", AiProviderConfig.CUSTOM) == null)
            settings.getAiProvider()
        }
        fun button(id: Int) = compose.onNodeWithText(activity.getString(id))
        fun field(number: Int) = compose.onNode(hasSetTextAction() and hasText(
            activity.getString(R.string.ai_api_key_number, number)
        ))
        fun menu(number: Int) = compose.onNodeWithContentDescription(
            activity.getString(R.string.ai_api_key_actions, number)
        ).performScrollTo().performClick()
        fun editRetryCount(number: Int, value: String) {
            menu(number)
            button(R.string.ai_api_key_retry_count).performClick()
            val input = compose.onNode(hasSetTextAction() and hasText(activity.getString(R.string.ai_api_key_retry_count)))
            input.performTextReplacement("0")
            button(R.string.confirm).assertIsNotEnabled()
            input.performTextReplacement(value)
            button(R.string.confirm).performClick()
        }

        try {
            settings.setAiApiKey(provider, "original")
            button(R.string.ai_api_keys_settings).performScrollTo().performClick()
            field(1).assertIsDisplayed()
            button(R.string.ai_api_keys_add).performScrollTo().performClick()
            field(2).performTextReplacement("second\nthird")
            editRetryCount(3, "2")
            menu(3)
            button(R.string.ai_api_key_move_up).performClick()
            button(R.string.save).performClick()
            val expected = listOf("original", "third", "second")
            assertEquals(expected, settings.getAiApiKeys(provider).values)
            assertEquals(listOf(1, 2, 1), settings.getAiApiKeys(provider).entries.map { it.retryCount })

            button(R.string.ai_api_keys_settings).performScrollTo().performClick()
            editRetryCount(2, "5")
            menu(1)
            button(R.string.delete).performClick()
            field(2).performTextReplacement("discarded")
            button(R.string.cancel).performClick()
            assertEquals(expected, settings.getAiApiKeys(provider).values)
            assertEquals(listOf(1, 2, 1), settings.getAiApiKeys(provider).entries.map { it.retryCount })
            button(R.string.ai_api_keys_settings).performScrollTo().performClick()
            menu(2)
            button(R.string.delete).performClick()
            button(R.string.save).performClick()
            assertEquals(listOf("original", "second"), settings.getAiApiKeys(provider).values)
            assertEquals(listOf(1, 1), settings.getAiApiKeys(provider).entries.map { it.retryCount })
        } finally {
            settings.setAiProvider(original)
            settings.removeAiProvider(provider)
        }
    }
}
