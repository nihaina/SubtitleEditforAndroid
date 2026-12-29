package com.subtitleedit

import androidx.activity.ComponentActivity
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.test.hasScrollToIndexAction
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipe
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.subtitleedit.chat.ChatScreen
import com.subtitleedit.chat.ChatUiMessage
import com.subtitleedit.ui.theme.SubtitleEditComposeTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class ChatStreamingScrollTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    private lateinit var list: LazyListState
    private val assistant = ChatUiMessage.Assistant()
    private var messages by mutableStateOf(listOf<ChatUiMessage>(ChatUiMessage.User("Question"), assistant))
    private var revision by mutableIntStateOf(1)
    private var sending by mutableStateOf(true)
    private val lines = (1..110).joinToString("\n") { "Line $it" }

    private fun showChat() {
        compose.setContent {
            list = rememberLazyListState()
            SubtitleEditComposeTheme {
                ChatScreen(
                    providerSubtitle = "Test", messages = messages, listState = list,
                    inputText = "", allowMedia = false, attachments = emptyList(),
                    onAddMedia = {}, onRemoveMedia = {}, isSending = sending,
                    historySessions = emptyList(), showHistoryDialog = false, scrollRevision = revision,
                    onInputTextChange = {}, onSendOrStop = {}, onNavigateBack = {},
                    onShowHistory = {}, onClearConversation = {}, onCloseHistory = {},
                    onOpenHistory = {}, onClearHistory = {},
                )
            }
        }
    }

    private fun assertAtEnd() = compose.runOnIdle {
        assertFalse("The last reply still extends below the viewport", list.canScrollForward)
        assertTrue("The test needs a reply taller than the viewport", list.canScrollBackward)
    }

    private fun readEarlier() {
        compose.onNode(hasScrollToIndexAction()).performTouchInput {
            swipe(Offset(centerX, height * 0.25f), Offset(centerX, height * 0.70f), durationMillis = 550)
        }
        compose.runOnIdle {
            assertTrue(list.canScrollForward)
            assertEquals(1, list.firstVisibleItemIndex)
            assertTrue(list.firstVisibleItemScrollOffset > 0)
        }
    }

    @Test fun oversizedReplyFollowsItsBottomAndPausesWhileReadingWithinTheSameBubble() {
        showChat()
        compose.runOnIdle { assistant.text = lines }
        assertAtEnd()
        readEarlier()
        val readingPosition = compose.runOnIdle { list.firstVisibleItemScrollOffset }
        repeat(4) { part ->
            compose.runOnIdle { assistant.text += "\nMore $part" }
            compose.runOnIdle { assertEquals(readingPosition, list.firstVisibleItemScrollOffset) }
        }
        compose.onNode(hasScrollToIndexAction()).performTouchInput {
            swipe(Offset(centerX, height * 0.90f), Offset(centerX, height * 0.10f), durationMillis = 200)
        }
        assertAtEnd()
        compose.runOnIdle { assistant.text += "\nFollow again\nLast line" }
        assertAtEnd()
    }

    @Test fun manualReadingPositionSurvivesReasoningGrowthAndCompletion() {
        assistant.reasoningExpanded = true
        showChat()
        compose.runOnIdle { assistant.reasoning = lines }
        assertAtEnd()
        readEarlier()
        val offset = compose.runOnIdle { list.firstVisibleItemScrollOffset }
        compose.runOnIdle { assistant.reasoning += "\nStill thinking" }
        compose.runOnIdle {
            assertEquals(offset, list.firstVisibleItemScrollOffset)
            assistant.text = "Here is the final reply."
            assistant.streaming = false
            sending = false
        }
        compose.runOnIdle {
            assertEquals(offset, list.firstVisibleItemScrollOffset)
            assertTrue(list.canScrollForward)
        }
    }

    @Test fun streamingDoesNotInterruptAnActiveDragOrStealThePartialScrollBackDown() {
        showChat()
        compose.runOnIdle { assistant.text = lines }
        assertAtEnd()
        val viewport = compose.onNode(hasScrollToIndexAction())
        viewport.performTouchInput {
            down(Offset(centerX, height * 0.15f))
            moveTo(Offset(centerX, height * 0.80f), delayMillis = 300L)
        }
        val middle = compose.runOnIdle {
            assertTrue(list.isScrollInProgress)
            assertTrue(list.canScrollForward)
            list.firstVisibleItemScrollOffset
        }
        compose.runOnIdle { assistant.text += "\nDuring drag\nNext line" }
        compose.runOnIdle { assertEquals(middle, list.firstVisibleItemScrollOffset) }
        viewport.performTouchInput {
            moveTo(Offset(centerX, height * 0.55f), delayMillis = 250L)
            advanceEventTime(250L)
            up()
        }
        val furtherDown = compose.runOnIdle {
            assertTrue(list.canScrollForward)
            assertTrue(list.firstVisibleItemScrollOffset > middle)
            list.firstVisibleItemScrollOffset
        }
        compose.runOnIdle {
            assistant.text += "\nAfter drag"
            messages = messages + ChatUiMessage.Status("Retry")
        }
        compose.runOnIdle { assertEquals(furtherDown, list.firstVisibleItemScrollOffset) }
    }

    @Test fun finalChunkAndExplicitHistoryChangesLandAtTheActualEnd() {
        showChat()
        repeat(12) { chunk ->
            compose.runOnIdle { assistant.text += "\n$chunk\n".repeat(6) }
        }
        assertAtEnd()
        compose.runOnIdle {
            assistant.text += "\nLast chunk\nFinal line"
            assistant.outputTokens = 800
            assistant.generationMs = 32000L
            assistant.firstTokenMs = 890L
            assistant.streaming = false
            sending = false
        }
        assertAtEnd()
        readEarlier()
        compose.runOnIdle {
            messages = listOf(ChatUiMessage.User("History"), ChatUiMessage.Assistant(lines, streaming = false))
            revision++
        }
        assertAtEnd()
        readEarlier()
        compose.runOnIdle {
            messages = messages + ChatUiMessage.User("Next question") + ChatUiMessage.Assistant()
            sending = true
            revision++
        }
        assertAtEnd()
    }
}
