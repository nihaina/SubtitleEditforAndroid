package com.subtitleedit.chat

import android.content.Context
import com.subtitleedit.localllm.LocalChatMessage
import com.subtitleedit.localllm.LocalLlmEngine
import com.subtitleedit.localllm.LocalLlmInput
import com.subtitleedit.localllm.compactLocalContext
import com.subtitleedit.localllm.localPrompt
import com.subtitleedit.util.AiNoOutputRetryProgress
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import java.io.IOException
import java.util.UUID

/** Chat adapter over the LiteRT-LM Gemma 4 service. */
class LocalLlmBackend(
    private val context: Context,
    private val config: ChatBackendConfig,
) {
    private val conversationId = UUID.randomUUID().toString()
    @Volatile private var activeRequest: Job? = null

    /** Only the two visible messages in [response] go to chat history and subtitle consumers. */
    internal data class Turn(
        val response: ChatBackend.SendResult,
        val contextTokens: Int,
        val compactedHistory: List<ChatBackend.ChatMessage>?,
    )

    internal suspend fun send(
        conversation: List<ChatBackend.ChatMessage>,
        userContent: String,
        previousTokens: Int,
        onEvent: (ChatBackend.Event) -> Unit = {},
        isCancelled: () -> Boolean = { false },
        inputs: List<LocalLlmInput> = emptyList(),
    ): Turn = coroutineScope {
        if (config.localModelPath.isBlank()) throw IOException("未选择本地 Gemma 4 模型")
        val parts = localPrompt(userContent, inputs)
        val user = ChatBackend.ChatMessage("user", parts.filterIsInstance<LocalLlmInput.Text>()
            .joinToString("\n") { it.value })
        val deferred = async(Dispatchers.IO, start = CoroutineStart.LAZY) {
            val history = conversation.map { LocalChatMessage(it.role, it.content) }
            val retryProgress = coroutineContext[AiNoOutputRetryProgress]
            // Hidden tokens are still progress for the subtitle no-output timeout.
            val hiddenProgress: (String) -> Unit = { retryProgress?.lastActivityNanos = System.nanoTime() }
            suspend fun generate(
                messages: List<LocalChatMessage>,
                input: List<LocalLlmInput>,
                summaryLimit: Int = 0,
                measuredTokens: Int = 0,
            ): LocalLlmEngine.GenerationResult = LocalLlmEngine.generate(
                context = context,
                modelPath = config.localModelPath,
                preferGpu = config.localPreferGpu,
                useNpu = config.localUseNpu,
                enableMtp = config.localMtpEnabled,
                contextSize = config.localContextSize,
                thinkingBudget = config.localThinkingBudget,
                temperature = config.localTemperature,
                topK = config.localTopK,
                topP = config.localTopP,
                repetitionPenalty = if (summaryLimit > 0) 1f else config.localRepetitionPenalty,
                thinkingEnabled = summaryLimit == 0 && config.thinkingEnabled,
                conversation = messages,
                conversationId = conversationId,
                inputs = input,
                summaryMaxTokens = summaryLimit,
                measuredHistoryTokens = measuredTokens,
                onDelta = if (summaryLimit > 0) hiddenProgress else { text -> onEvent(ChatBackend.Event.TextDelta(text)) },
                onReasoningDelta = if (summaryLimit > 0) hiddenProgress else { text ->
                    onEvent(ChatBackend.Event.ReasoningDelta(text))
                },
                isCancelled = isCancelled,
            )
            val compacted = if (config.localAutoCompact) {
                compactLocalContext(history, config.localContextSize, previousTokens, user.content) { prompt, limit ->
                    onEvent(ChatBackend.Event.ContextCompaction(active = true))
                    try {
                        val summary = generate(history, listOf(LocalLlmInput.Text(prompt)), limit)
                        // Some runtimes finish a capped stream without a max_tokens reason.
                        // Fall back to whole exchanges instead of seeding a cut-off summary.
                        if (summary.outputTokens >= limit) "" else summary.text
                    } finally {
                        onEvent(ChatBackend.Event.ContextCompaction(active = false))
                    }
                }
            } else null
            val newHistory = compacted?.map { ChatBackend.ChatMessage(it.role, it.content) }
            onEvent(ChatBackend.Event.Request((newHistory ?: conversation) + user, 1))
            val generation = generate(
                compacted ?: history, parts,
                measuredTokens = if (config.localAutoCompact && compacted == null) previousTokens else 0,
            )
            if (isCancelled()) throw CancellationException("对话已取消")
            val response = ChatBackend.SendResult(
                text = generation.text,
                messages = listOf(
                    user,
                    ChatBackend.ChatMessage(
                        role = "assistant",
                        content = generation.text,
                        reasoningContent = generation.reasoning,
                        outputTokens = generation.outputTokens,
                        generationMs = generation.generationMs,
                        firstTokenMs = generation.firstTokenMs,
                    ),
                ),
                isComplete = true,
                outputTokens = generation.outputTokens,
                generationMs = generation.generationMs,
                firstTokenMs = generation.firstTokenMs,
            )
            Turn(response, generation.contextTokens, newHistory)
        }
        activeRequest = deferred
        try {
            deferred.await()
        } finally {
            activeRequest = null
        }
    }

    fun cancel() {
        activeRequest?.cancel()
    }
}
