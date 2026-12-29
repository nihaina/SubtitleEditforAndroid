package com.subtitleedit.chat

import androidx.compose.foundation.Image
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.IconButton
import androidx.compose.material3.InputChip
import androidx.compose.material3.ListItem
import androidx.compose.material3.LocalMinimumInteractiveComponentSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.subtitleedit.R
import com.subtitleedit.ui.components.AppDialog
import com.subtitleedit.ui.components.AppToolScaffold

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun ChatScreen(
    providerSubtitle: String,
    messages: List<ChatUiMessage>,
    listState: LazyListState,
    inputText: String,
    allowMedia: Boolean,
    attachments: List<ChatAttachment>,
    onAddMedia: (ChatMediaAction) -> Unit,
    onRemoveMedia: (ChatAttachment) -> Unit,
    isSending: Boolean,
    historySessions: List<ChatHistoryStore.SessionSummary>,
    showHistoryDialog: Boolean,
    scrollRevision: Int,
    onInputTextChange: (String) -> Unit,
    onSendOrStop: () -> Unit,
    onNavigateBack: () -> Unit,
    onShowHistory: () -> Unit,
    onClearConversation: () -> Unit,
    onCloseHistory: () -> Unit,
    onOpenHistory: (String) -> Unit,
    onClearHistory: () -> Unit
) {
    val compactActions = LocalConfiguration.current.screenWidthDp < 360
    var overflowExpanded by remember { mutableStateOf(false) }
    FollowChatOutput(listState, scrollRevision, messages.size, isSending)

    AppToolScaffold(
        title = stringResource(R.string.chat_title),
        onBack = onNavigateBack,
        scrollable = false,
        imePadding = true,
        imePaddingContent = false,
        titleContent = {
            Column {
                Text(stringResource(R.string.chat_title), maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(
                    providerSubtitle,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        },
        actions = {
                    IconButton(onClick = onShowHistory) {
                        Image(
                            painter = painterResource(R.drawable.ic_history),
                            contentDescription = stringResource(R.string.chat_history),
                            colorFilter = ColorFilter.tint(MaterialTheme.colorScheme.onSurfaceVariant)
                        )
                    }
                    if (compactActions) {
                        Box {
                            IconButton(onClick = { overflowExpanded = true }) {
                                Image(
                                    painter = painterResource(R.drawable.ic_more_vertical),
                                    contentDescription = stringResource(R.string.chat_more_options),
                                    colorFilter = ColorFilter.tint(MaterialTheme.colorScheme.onSurfaceVariant)
                                )
                            }
                            DropdownMenu(
                                expanded = overflowExpanded,
                                onDismissRequest = { overflowExpanded = false }
                            ) {
                                DropdownMenuItem(
                                    text = { Text(stringResource(R.string.chat_new_conversation)) },
                                    onClick = {
                                        overflowExpanded = false
                                        onClearConversation()
                                    }
                                )
                            }
                        }
                    } else {
                        IconButton(onClick = onClearConversation) {
                            Image(
                                painter = painterResource(R.drawable.ic_new_conversation),
                                contentDescription = stringResource(R.string.chat_new_conversation),
                                colorFilter = ColorFilter.tint(MaterialTheme.colorScheme.onSurfaceVariant)
                            )
                        }
                    }
        },
        bottomBar = {
            Surface(color = MaterialTheme.colorScheme.surfaceContainer, tonalElevation = 0.dp) {
                Column {
                    if (attachments.isNotEmpty()) {
                        LazyRow(
                            contentPadding = PaddingValues(horizontal = 12.dp),
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            items(attachments, key = { it.uri.toString() }) { attachment ->
                                InputChip(
                                    selected = true,
                                    onClick = { onRemoveMedia(attachment) },
                                    label = {
                                        Text(
                                            attachment.name, modifier = Modifier.widthIn(max = 180.dp),
                                            maxLines = 1, overflow = TextOverflow.MiddleEllipsis
                                        )
                                    },
                                    trailingIcon = {
                                        Image(
                                            painterResource(R.drawable.ic_close),
                                            stringResource(R.string.chat_remove_media, attachment.name),
                                            modifier = Modifier.size(18.dp),
                                            colorFilter = ColorFilter.tint(MaterialTheme.colorScheme.onSurface)
                                        )
                                    }
                                )
                            }
                        }
                    }
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(start = 12.dp, top = 8.dp, end = 12.dp, bottom = 12.dp),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.Bottom
                    ) {
                        if (allowMedia) ChatMediaMenu(!isSending, onAddMedia)
                        OutlinedTextField(
                            value = inputText,
                            onValueChange = onInputTextChange,
                            enabled = !isSending,
                            placeholder = { Text(stringResource(R.string.chat_input_hint)) },
                            shape = MaterialTheme.shapes.small,
                            minLines = 1,
                            maxLines = 6,
                            modifier = Modifier
                                .weight(1f)
                                .heightIn(min = 56.dp, max = 168.dp),
                            keyboardOptions = KeyboardOptions(
                                capitalization = KeyboardCapitalization.Sentences,
                                imeAction = ImeAction.Send
                            ),
                            keyboardActions = KeyboardActions(onSend = { onSendOrStop() })
                        )
                        IconButton(onClick = onSendOrStop, modifier = Modifier.width(48.dp)) {
                            Image(
                                painter = painterResource(if (isSending) R.drawable.ic_stop else R.drawable.ic_send),
                                contentDescription = stringResource(
                                    if (isSending) R.string.chat_stop_generation else R.string.chat_send_message
                                ),
                                colorFilter = ColorFilter.tint(MaterialTheme.colorScheme.primary)
                            )
                        }
                    }
                }
            }
        }
    ) {
        LazyColumn(
            state = listState,
            modifier = Modifier
                .fillMaxSize(),
            contentPadding = PaddingValues(start = 16.dp, top = 12.dp, end = 16.dp),
            verticalArrangement = Arrangement.Bottom
        ) {
            itemsIndexed(
                items = messages,
                key = { index, _ -> index }
            ) { _, message ->
                ChatMessageRow(message)
            }
            // The bottom inset is a separate anchor even when a single reply spans many screens.
            item(key = "chat-end") { Spacer(Modifier.height(12.dp)) }
        }
    }

    if (showHistoryDialog) {
        AppDialog(
            onDismissRequest = onCloseHistory,
            title = { Text(stringResource(R.string.chat_history)) },
            text = {
                LazyColumn(modifier = Modifier.heightIn(max = 440.dp)) {
                    items(historySessions, key = { it.id }) { session ->
                        val type = stringResource(
                            if (session.type == ChatHistoryStore.TYPE_TRANSLATION) {
                                R.string.chat_ai_translation
                            } else {
                                R.string.chat_ai_conversation
                            }
                        )
                        ListItem(
                            headlineContent = {
                                Text("$type · ${session.title}", maxLines = 1, overflow = TextOverflow.Ellipsis)
                            },
                            modifier = Modifier.clickable(
                                role = Role.Button,
                                onClick = { onOpenHistory(session.id) }
                            )
                        )
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = onCloseHistory) { Text(stringResource(R.string.cancel)) }
            },
            dismissButton = {
                TextButton(onClick = onClearHistory) { Text(stringResource(R.string.chat_clear_history)) }
            }
        )
    }
}

@Composable
private fun FollowChatOutput(listState: LazyListState, revision: Int, endIndex: Int, isSending: Boolean) {
    val currentEnd by rememberUpdatedState(endIndex)
    val sending by rememberUpdatedState(isSending)
    var following by rememberSaveable { mutableStateOf(true) }
    var handledRevision by rememberSaveable { mutableIntStateOf(-1) }

    LaunchedEffect(listState, revision) {
        if (handledRevision != revision) {
            handledRevision = revision
            following = true
            if (currentEnd > 0) listState.requestScrollToItem(currentEnd)
        }
        var wasScrolling = false
        var wasSending = sending
        snapshotFlow { Triple(listState.isScrollInProgress, listState.canScrollForward, sending) }
            .collect { (scrolling, moreBelow, streaming) ->
                when {
                    !moreBelow -> following = true
                    scrolling || wasScrolling -> following = false
                    following && (streaming || wasSending) -> listState.requestScrollToItem(currentEnd)
                }
                wasScrolling = scrolling
                wasSending = streaming
            }
    }
}

internal enum class ChatMediaAction(val label: Int) {
    IMAGES(R.string.chat_select_images),
    AUDIO(R.string.chat_select_audio),
    CAMERA(R.string.chat_take_photo),
    RECORD(R.string.chat_record_audio)
}

@Composable
private fun ChatMediaMenu(enabled: Boolean, select: (ChatMediaAction) -> Unit) {
    var expanded by remember { mutableStateOf(false) }
    Box {
        IconButton(enabled = enabled, onClick = { expanded = true }) {
            Image(
                painterResource(R.drawable.ic_add), stringResource(R.string.chat_add_media),
                colorFilter = ColorFilter.tint(MaterialTheme.colorScheme.primary)
            )
        }
        DropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }) {
            ChatMediaAction.entries.forEach { action ->
                DropdownMenuItem(
                    text = { Text(stringResource(action.label)) },
                    onClick = {
                        expanded = false
                        select(action)
                    }
                )
            }
        }
    }
}

@Composable
private fun ChatMessageRow(message: ChatUiMessage) {
    when (message) {
        is ChatUiMessage.User -> UserMessage(message)
        is ChatUiMessage.Assistant -> AssistantMessage(message)
        is ChatUiMessage.Status -> Text(
            text = message.text,
            modifier = Modifier.fillMaxWidth().padding(vertical = 6.dp),
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            style = MaterialTheme.typography.bodySmall,
            textAlign = androidx.compose.ui.text.style.TextAlign.Center
        )
    }
}

@Composable
private fun AssistantMessage(message: ChatUiMessage.Assistant) {
    val clipboardManager = LocalClipboardManager.current
    Column(Modifier.fillMaxWidth().padding(vertical = 4.dp)) {
        Text(
            text = stringResource(R.string.chat_ai_conversation),
            modifier = Modifier.padding(bottom = 4.dp),
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            style = MaterialTheme.typography.bodySmall
        )
        if (message.reasoning.isNotBlank()) {
            Surface(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(bottom = 6.dp)
                    .clickable(
                        role = Role.Button,
                        onClick = { message.reasoningExpanded = !message.reasoningExpanded }
                    ),
                shape = MaterialTheme.shapes.small,
                color = MaterialTheme.colorScheme.tertiaryContainer
            ) {
                Column(
                    Modifier.heightIn(min = 42.dp).padding(10.dp),
                    verticalArrangement = Arrangement.Center
                ) {
                    Text(
                        stringResource(
                            if (message.reasoningExpanded) R.string.chat_collapse_reasoning
                            else R.string.chat_expand_reasoning
                        ),
                        color = MaterialTheme.colorScheme.onTertiaryContainer,
                        style = MaterialTheme.typography.bodyMedium
                    )
                    if (message.reasoningExpanded) {
                        Spacer(Modifier.height(8.dp))
                        SelectionContainer {
                            Text(
                                message.reasoning,
                                color = MaterialTheme.colorScheme.onTertiaryContainer,
                                style = MaterialTheme.typography.bodyMedium
                            )
                        }
                    }
                }
            }
        }
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.Start) {
            Surface(
                modifier = Modifier.widthIn(max = 440.dp),
                shape = MaterialTheme.shapes.large,
                color = MaterialTheme.colorScheme.surfaceContainerHigh
            ) {
                SelectionContainer {
                    Text(
                        text = message.text.ifBlank {
                            when {
                                !message.streaming -> ""
                                message.compacting -> stringResource(R.string.chat_compacting_context)
                                else -> stringResource(R.string.chat_generating)
                            }
                        },
                        modifier = Modifier.padding(12.dp),
                        color = MaterialTheme.colorScheme.onSurface,
                        style = MaterialTheme.typography.bodyLarge
                    )
                }
            }
        }
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.Start
        ) {
            CompactCopyButton(
                text = message.text,
                enabled = message.text.isNotBlank() && !message.streaming,
                clipboardManager = clipboardManager
            )
            if (!message.streaming && message.outputTokens > 0 && message.generationMs > 0L) {
                val speed = decodeTokensPerSecond(message.outputTokens, message.generationMs, message.firstTokenMs)
                Text(
                    text = when {
                        message.firstTokenMs < 0L -> stringResource(
                            R.string.chat_generation_stats, message.outputTokens,
                            message.outputTokens * 1000f / message.generationMs
                        )
                        speed == null -> stringResource(
                            R.string.chat_first_token_stats, message.outputTokens, message.firstTokenMs
                        )
                        else -> stringResource(
                            R.string.chat_decode_stats, message.outputTokens, message.firstTokenMs, speed
                        )
                    },
                    modifier = Modifier.align(Alignment.CenterVertically),
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    style = MaterialTheme.typography.labelSmall
                )
            }
        }
    }
}

@Composable
private fun UserMessage(message: ChatUiMessage.User) {
    val clipboardManager = LocalClipboardManager.current
    Column(Modifier.fillMaxWidth().padding(vertical = 4.dp), horizontalAlignment = Alignment.End) {
        Surface(
            modifier = Modifier.widthIn(min = 64.dp, max = 420.dp),
            shape = MaterialTheme.shapes.large,
            color = MaterialTheme.colorScheme.primaryContainer
        ) {
            SelectionContainer {
                Text(
                    text = message.text,
                    modifier = Modifier.padding(12.dp),
                    color = MaterialTheme.colorScheme.onPrimaryContainer,
                    style = MaterialTheme.typography.bodyLarge
                )
            }
        }
        CompactCopyButton(
            text = message.text,
            enabled = message.text.isNotBlank(),
            clipboardManager = clipboardManager
        )
    }
}

@Composable
private fun CompactCopyButton(
    text: String,
    enabled: Boolean,
    clipboardManager: androidx.compose.ui.platform.ClipboardManager
) {
    CompositionLocalProvider(LocalMinimumInteractiveComponentSize provides 0.dp) {
        IconButton(
            onClick = { clipboardManager.setText(AnnotatedString(text)) },
            enabled = enabled,
            modifier = Modifier
                .size(38.dp)
                .padding(top = 2.dp)
        ) {
            Image(
                painter = painterResource(R.drawable.ic_content_copy),
                contentDescription = stringResource(R.string.chat_copy_message),
                modifier = Modifier.size(20.dp),
                colorFilter = ColorFilter.tint(MaterialTheme.colorScheme.onSurfaceVariant)
            )
        }
    }
}

/** Gallery measures the intervals after the first output, including thinking tokens. */
internal fun decodeTokensPerSecond(outputTokens: Int, generationMs: Long, firstTokenMs: Long): Double? {
    if (outputTokens <= 1 || firstTokenMs < 0L || generationMs <= firstTokenMs) return null
    return (outputTokens - 1) * 1000.0 / (generationMs - firstTokenMs)
}

internal sealed class ChatUiMessage {
    data class User(val text: String, val messageId: String = "") : ChatUiMessage()

    class Assistant(
        text: String = "",
        reasoning: String = "",
        streaming: Boolean = true,
        outputTokens: Int = 0,
        generationMs: Long = 0L,
        firstTokenMs: Long = -1L,
        reasoningExpanded: Boolean = false,
        val messageId: String = ""
    ) : ChatUiMessage() {
        var text by mutableStateOf(text)
        var reasoning by mutableStateOf(reasoning)
        var streaming by mutableStateOf(streaming)
        var compacting by mutableStateOf(false)
        var outputTokens by mutableStateOf(outputTokens)
        var generationMs by mutableStateOf(generationMs)
        var firstTokenMs by mutableStateOf(firstTokenMs)
        var reasoningExpanded by mutableStateOf(reasoningExpanded)
    }

    data class Status(val text: String) : ChatUiMessage()
}
