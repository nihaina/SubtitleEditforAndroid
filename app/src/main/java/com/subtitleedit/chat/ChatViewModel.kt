package com.subtitleedit.chat

import android.app.Application
import android.net.Uri
import android.widget.Toast
import androidx.lifecycle.viewModelScope
import com.subtitleedit.AppViewModel
import com.subtitleedit.R
import com.subtitleedit.util.AiProviderConfig
import com.subtitleedit.util.UriDisplayName
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

internal data class ChatUiState(
    val providerSubtitle: String = "",
    val messages: List<ChatUiMessage> = emptyList(),
    val inputText: String = "",
    val allowMedia: Boolean = false,
    val attachments: List<ChatAttachment> = emptyList(),
    val isSending: Boolean = false,
    val historySessions: List<ChatHistoryStore.SessionSummary> = emptyList(),
    val showHistoryDialog: Boolean = false,
    /** Explicit jumps only, when sending a new message or opening history. */
    val scrollRevision: Int = 0
)

/**
 * Owns the chat conversation, the in-flight send job and the throttled stream
 * rendering so a configuration change does not cancel a running request.
 *
 * [ChatUiMessage.Assistant] keeps its snapshot-state fields; they are only
 * mutated on the main thread (stream flushes run on [Dispatchers.Main]).
 */
internal class ChatViewModel(
    application: Application
) : AppViewModel<ChatUiState, Nothing>(application, ChatUiState()) {
    private companion object {
        const val STREAM_FLUSH_MS = 16L
        const val STREAM_RENDER_CHARS_PER_FRAME = 24
    }

    private data class PendingAssistantCompletion(
        val assistantIndex: Int,
        val finalText: String,
        val outputTokens: Int,
        val generationMs: Long,
        val firstTokenMs: Long,
        val onFinished: () -> Unit
    )

    private val historyStore = ChatHistoryStore(application)
    private var configurationId: String? = null
    private var configuration: ChatLaunchConfiguration? = null
    private var conversation: ChatConversation? = null
    private var currentSessionId: String? = null
    private var sendJob: Job? = null
    var pendingPhoto: File? = null

    private val streamLock = Any()
    private val pendingText = StringBuilder()
    private val pendingReasoning = StringBuilder()
    private var streamFlushScheduled = false
    private var streamFlushJob: Job? = null
    private var pendingAssistantCompletion: PendingAssistantCompletion? = null

    /**
     * Reads the launch configuration once. Returns false when it is no longer
     * available (e.g. after process death) and the page should close.
     */
    fun initialize(configurationId: String?): Boolean {
        if (configuration != null) return true
        val config = ChatLaunchRegistry.get(configurationId) ?: run {
            toast(R.string.chat_configuration_expired, duration = Toast.LENGTH_LONG)
            return false
        }
        this.configurationId = configurationId
        configuration = config
        conversation = newConversation(config)
        setState {
            copy(
                allowMedia = config.backendConfig.providerId == AiProviderConfig.LOCAL && !config.backendConfig.localUseNpu,
                providerSubtitle = string(
                    R.string.chat_provider_subtitle,
                    config.providerName,
                    config.backendConfig.model
                )
            )
        }
        return true
    }

    fun setInputText(text: String) = setState { copy(inputText = text) }

    fun addAttachments(uris: List<Uri>, audio: Boolean, photo: File? = null) {
        if (!currentState.allowMedia || currentState.isSending || uris.isEmpty()) {
            photo?.delete()
            return
        }
        val owner = conversation
        viewModelScope.launch {
            val items = withContext(Dispatchers.IO) {
                uris.map { uri ->
                    val label = if (photo != null) string(R.string.chat_photo) else UriDisplayName.of(app, uri)
                    ChatAttachment(uri, label, audio, photo)
                }
            }
            if (owner !== conversation || currentState.isSending) photo?.delete()
            else setState { copy(attachments = (attachments + items).distinctBy { it.uri }) }
        }
    }

    fun removeAttachment(item: ChatAttachment) {
        item.temporaryPhoto?.delete()
        setState { copy(attachments = attachments - item) }
    }

    private fun clearAttachments() {
        currentState.attachments.forEach { it.temporaryPhoto?.delete() }
        setState { copy(attachments = emptyList()) }
    }

    fun sendOrCancel() {
        val conversation = conversation ?: return
        if (sendJob != null) {
            conversation.cancel()
            sendJob?.cancel()
            return
        }
        if (hasPendingVisualStream()) {
            stopVisualStream()
            return
        }
        val content = currentState.inputText.trim()
        val attachments = currentState.attachments
        if (content.isBlank() && attachments.isEmpty()) return
        val displayText = (attachments.map { "[${it.name}]" } + listOfNotNull(content.takeIf { it.isNotBlank() }))
            .joinToString("\n")
        val assistantIndex = currentState.messages.size + 1
        val assistant = ChatUiMessage.Assistant()
        setState {
            copy(
                messages = messages + ChatUiMessage.User(displayText) + assistant,
                inputText = "",
                attachments = emptyList(),
                isSending = true,
                scrollRevision = scrollRevision + 1
            )
        }
        sendJob = viewModelScope.launch {
            var waitingForVisualCompletion = false
            try {
                val result = withGemmaMedia(app, attachments) { parts ->
                    conversation.sendUserMessage(content, onEvent = { handleBackendEvent(assistant, it) }, inputs = parts)
                }
                finishAssistantResponse(
                    assistantIndex = assistantIndex,
                    finalText = result.text,
                    outputTokens = result.outputTokens,
                    generationMs = result.generationMs,
                    firstTokenMs = result.firstTokenMs,
                ) { setSending(false) }
                waitingForVisualCompletion = true
                // History stores only the displayed attachment names, never private media or URIs.
                val saved = if (attachments.isEmpty()) result.messages else result.messages.map {
                    if (it.role == "user") it.copy(content = displayText) else it
                }
                saveCurrentConversation(displayText, saved)
            } catch (_: CancellationException) {
                clearPendingStreamUpdates()
                assistantAt(assistantIndex)?.streaming = false
                setSending(false)
            } catch (error: Exception) {
                clearPendingStreamUpdates()
                setState { copy(messages = messages.filterIndexed { index, _ -> index != assistantIndex }) }
                append(ChatUiMessage.Status(error.message ?: string(R.string.chat_failed_default)))
                setSending(false)
            } finally {
                attachments.forEach { it.temporaryPhoto?.delete() }
                sendJob = null
                if (!waitingForVisualCompletion) setSending(false)
            }
        }
    }

    fun startNewConversation() {
        val config = configuration ?: return
        clearAttachments()
        sendJob?.cancel()
        clearPendingStreamUpdates()
        conversation?.cancel()
        conversation = newConversation(config)
        currentSessionId = null
        setState { copy(messages = emptyList()) }
        setSending(false)
    }

    fun showHistory() {
        viewModelScope.launch {
            val sessions = historyStore.list()
            if (sessions.isEmpty()) {
                toast(R.string.chat_history_empty)
                return@launch
            }
            setState { copy(historySessions = sessions, showHistoryDialog = true) }
        }
    }

    fun closeHistory() = setState { copy(showHistoryDialog = false) }

    fun openHistory(sessionId: String) {
        closeHistory()
        viewModelScope.launch {
            val session = historyStore.load(sessionId) ?: return@launch
            openLoadedHistory(session)
        }
    }

    fun clearHistory() {
        closeHistory()
        viewModelScope.launch {
            historyStore.clear()
            startNewConversation()
        }
    }

    private fun handleBackendEvent(assistant: ChatUiMessage.Assistant, event: ChatBackend.Event) {
        // Called from the backend's IO thread; setState is thread-safe.
        when (event) {
            is ChatBackend.Event.ContextCompaction -> viewModelScope.launch(Dispatchers.Main.immediate) {
                assistant.compacting = event.active
            }
            is ChatBackend.Event.TextDelta -> enqueueStreamUpdate(text = event.text)
            is ChatBackend.Event.ReasoningDelta -> enqueueStreamUpdate(reasoning = event.text)
            is ChatBackend.Event.ToolCalled ->
                append(ChatUiMessage.Status(string(R.string.chat_status_tool_called, event.toolCall.name)))
            is ChatBackend.Event.ToolResult ->
                append(ChatUiMessage.Status(string(R.string.chat_status_tool_finished, event.toolCall.name)))
            is ChatBackend.Event.Retrying -> {
                val message = if (event.retry == 0) string(R.string.ai_api_key_switched)
                else string(R.string.chat_status_retrying, event.retry)
                append(ChatUiMessage.Status(message))
            }
            is ChatBackend.Event.Request -> Unit
        }
    }

    private fun enqueueStreamUpdate(text: String = "", reasoning: String = "") {
        synchronized(streamLock) {
            pendingText.append(text)
            pendingReasoning.append(reasoning)
            if (streamFlushScheduled) return
            scheduleFlushLocked(STREAM_FLUSH_MS)
        }
    }

    /** Must hold [streamLock]. Posts a flush to the main thread after [delayMs]. */
    private fun scheduleFlushLocked(delayMs: Long) {
        streamFlushScheduled = true
        streamFlushJob = viewModelScope.launch(Dispatchers.Main) {
            if (delayMs > 0) delay(delayMs)
            flushStreamUpdates()
        }
    }

    private fun flushStreamUpdates() {
        val text: String
        val reasoning: String
        val hasMoreText: Boolean
        synchronized(streamLock) {
            val charCount = minOf(pendingText.length, STREAM_RENDER_CHARS_PER_FRAME)
            text = pendingText.substring(0, charCount)
            pendingText.delete(0, charCount)
            reasoning = pendingReasoning.toString()
            pendingReasoning.setLength(0)
            streamFlushScheduled = false
            hasMoreText = pendingText.isNotEmpty()
            if (hasMoreText) scheduleFlushLocked(STREAM_FLUSH_MS)
        }
        if (text.isNotEmpty() || reasoning.isNotEmpty()) {
            val messages = currentState.messages
            val assistant = messages.getOrNull(messages.indexOfLast { it is ChatUiMessage.Assistant })
                as? ChatUiMessage.Assistant
            if (assistant != null) {
                assistant.text += text
                assistant.reasoning += reasoning
            }
        }
        if (!hasMoreText) completeAssistantResponseIfReady()
    }

    private fun clearPendingStreamUpdates() {
        val job = synchronized(streamLock) {
            pendingText.setLength(0)
            pendingReasoning.setLength(0)
            streamFlushScheduled = false
            pendingAssistantCompletion = null
            streamFlushJob.also { streamFlushJob = null }
        }
        job?.cancel()
    }

    private fun finishAssistantResponse(
        assistantIndex: Int,
        finalText: String,
        outputTokens: Int,
        generationMs: Long,
        firstTokenMs: Long,
        onFinished: () -> Unit
    ) {
        val assistant = assistantAt(assistantIndex) ?: run {
            onFinished()
            return
        }
        synchronized(streamLock) {
            val renderedAndQueued = assistant.text + pendingText
            if (finalText.startsWith(renderedAndQueued)) {
                pendingText.append(finalText.removePrefix(renderedAndQueued))
            } else {
                pendingText.setLength(0)
                assistant.text = ""
                pendingText.append(finalText)
            }
            pendingAssistantCompletion = PendingAssistantCompletion(
                assistantIndex = assistantIndex,
                finalText = finalText,
                outputTokens = outputTokens,
                generationMs = generationMs,
                firstTokenMs = firstTokenMs,
                onFinished = onFinished
            )
            if (!streamFlushScheduled) scheduleFlushLocked(0L)
        }
    }

    private fun completeAssistantResponseIfReady() {
        val completion = synchronized(streamLock) {
            pendingAssistantCompletion.also { pendingAssistantCompletion = null }
        } ?: return
        assistantAt(completion.assistantIndex)?.let { assistant ->
            assistant.text = completion.finalText
            assistant.outputTokens = completion.outputTokens
            assistant.generationMs = completion.generationMs
            assistant.firstTokenMs = completion.firstTokenMs
            assistant.streaming = false
        }
        completion.onFinished()
    }

    private fun hasPendingVisualStream(): Boolean = synchronized(streamLock) {
        pendingAssistantCompletion != null
    }

    private fun stopVisualStream() {
        clearPendingStreamUpdates()
        val messages = currentState.messages
        (messages.getOrNull(messages.indexOfLast { it is ChatUiMessage.Assistant }) as? ChatUiMessage.Assistant)
            ?.streaming = false
        setSending(false)
    }

    private fun openLoadedHistory(session: ChatHistoryStore.Session) {
        val config = configuration ?: return
        clearAttachments()
        sendJob?.cancel()
        clearPendingStreamUpdates()
        conversation?.cancel()
        setSending(false)
        currentSessionId = session.id.takeIf { session.type == ChatHistoryStore.TYPE_CHAT }
        val chatMessages = session.messages.filter { message ->
            message.role != "tool" &&
                !(message.role == "assistant" && message.content.isBlank() && message.toolCalls.isNotEmpty())
        }
        conversation = newConversation(
            config,
            initialMessages = if (session.type == ChatHistoryStore.TYPE_CHAT) session.messages else emptyList()
        )
        val uiMessages = chatMessages.mapNotNull { message ->
            when (message.role) {
                "user" -> ChatUiMessage.User(message.content)
                "assistant" -> ChatUiMessage.Assistant(
                    text = message.content,
                    reasoning = message.reasoningContent,
                    streaming = false,
                    outputTokens = message.outputTokens,
                    generationMs = message.generationMs,
                    firstTokenMs = message.firstTokenMs,
                )
                else -> null
            }
        }
        setState { copy(messages = uiMessages, scrollRevision = scrollRevision + 1) }
    }

    private suspend fun saveCurrentConversation(
        firstUserText: String,
        newMessages: List<ChatBackend.ChatMessage>
    ) {
        val title = newMessages.firstOrNull { it.role == "user" }
            ?.content
            ?.lineSequence()
            ?.firstOrNull()
            .orEmpty()
        currentSessionId = historyStore.append(
            id = currentSessionId,
            title = title.ifBlank { firstUserText.lineSequence().firstOrNull().orEmpty() },
            type = ChatHistoryStore.TYPE_CHAT,
            messages = newMessages
        )
    }

    private fun assistantAt(index: Int): ChatUiMessage.Assistant? =
        currentState.messages.getOrNull(index) as? ChatUiMessage.Assistant

    private fun append(message: ChatUiMessage) {
        setState { copy(messages = messages + message) }
    }

    private fun setSending(sending: Boolean) = setState { copy(isSending = sending) }

    private fun newConversation(
        config: ChatLaunchConfiguration,
        initialMessages: List<ChatBackend.ChatMessage> = emptyList()
    ): ChatConversation {
        val isLocal = config.backendConfig.providerId == com.subtitleedit.util.AiProviderConfig.LOCAL
        val safeInitialMessages = if (isLocal) {
            initialMessages
                .filter { it.role == "system" || it.role == "user" || it.role == "assistant" }
                .map { it.copy(toolCalls = emptyList(), toolCallId = "", toolName = "") }
        } else {
            initialMessages
        }
        return ChatConversation(
            config = config.backendConfig,
            tools = if (isLocal) {
                emptyList()
            } else {
                ChatTools.create(app)
            },
            initialMessages = safeInitialMessages,
            context = app
        )
    }

    override fun onCleared() {
        pendingPhoto?.delete()
        clearAttachments()
        // Page is finishing for real (not a configuration change).
        clearPendingStreamUpdates()
        sendJob?.cancel()
        conversation?.cancel()
        ChatLaunchRegistry.remove(configurationId)
        super.onCleared()
    }
}
