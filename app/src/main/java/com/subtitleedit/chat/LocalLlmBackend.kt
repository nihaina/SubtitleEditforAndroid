package com.subtitleedit.chat

import android.content.Context
import com.subtitleedit.localllm.LocalChatMessage
import com.subtitleedit.localllm.LocalLlmEngine
import com.subtitleedit.localllm.LocalLlmInput
import com.subtitleedit.localllm.localPrompt
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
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
    @Volatile private var activeRequest: Deferred<LocalLlmEngine.GenerationResult>? = null

    suspend fun send(
        conversation: List<ChatBackend.ChatMessage>,
        userContent: String,
        onEvent: (ChatBackend.Event) -> Unit = {},
        isCancelled: () -> Boolean = { false },
        inputs: List<LocalLlmInput> = emptyList(),
    ): ChatBackend.SendResult = coroutineScope {
        if (config.localModelPath.isBlank()) throw IOException("未选择本地 Gemma 4 模型")
        val parts = localPrompt(userContent, inputs)
        val user = ChatBackend.ChatMessage("user", parts.filterIsInstance<LocalLlmInput.Text>()
            .joinToString("\n") { it.value })
        onEvent(ChatBackend.Event.Request(conversation + user, 1))
        val deferred = async(Dispatchers.IO, start = CoroutineStart.LAZY) {
            LocalLlmEngine.generate(
                context = context,
                modelPath = config.localModelPath,
                preferGpu = config.localPreferGpu,
                contextSize = config.localContextSize,
                thinkingBudget = config.localThinkingBudget,
                temperature = config.localTemperature,
                topP = config.localTopP,
                repetitionPenalty = config.localRepetitionPenalty,
                thinkingEnabled = config.thinkingEnabled,
                conversation = conversation.map { LocalChatMessage(it.role, it.content) },
                conversationId = conversationId,
                inputs = parts,
                onDelta = { onEvent(ChatBackend.Event.TextDelta(it)) },
                onReasoningDelta = { onEvent(ChatBackend.Event.ReasoningDelta(it)) },
                isCancelled = isCancelled,
            )
        }
        activeRequest = deferred
        try {
            val generation = deferred.await()
            if (isCancelled()) throw CancellationException("对话已取消")
            ChatBackend.SendResult(
                text = generation.text,
                messages = listOf(
                    user,
                    ChatBackend.ChatMessage(
                        role = "assistant",
                        content = generation.text,
                        reasoningContent = generation.reasoning,
                        outputTokens = generation.outputTokens,
                        generationMs = generation.generationMs,
                    ),
                ),
                isComplete = true,
                outputTokens = generation.outputTokens,
                generationMs = generation.generationMs,
            )
        } finally {
            activeRequest = null
        }
    }

    fun cancel() {
        activeRequest?.cancel()
    }
}
