package com.subtitleedit.repository

import android.content.Context
import com.subtitleedit.chat.ChatBackend
import com.subtitleedit.util.AiModelClient
import com.subtitleedit.util.AiApiKeys
import com.subtitleedit.util.AiProviderConfig
import com.subtitleedit.util.AiTranslationConversation
import com.subtitleedit.util.SubtitleParser

internal class DefaultAiTranslationService : AiTranslationService {
    override suspend fun fetchModels(baseUrl: String, apiKeys: AiApiKeys): List<String> =
        AiModelClient.fetchModels(baseUrl, apiKeys)

    override fun createConversation(
        context: Context,
        provider: String,
        apiKeys: AiApiKeys,
        model: String,
        targetLanguage: String,
        customPrompt: String,
        baseUrl: String,
        subtitleFormat: SubtitleParser.SubtitleFormat,
        reasoningLevel: AiProviderConfig.ReasoningLevel,
        historySessionId: String,
        historyTitle: String?,
        thinkingEnabled: Boolean,
        initialMessages: List<ChatBackend.ChatMessage>,
        localParallelSessionKey: String?
    ) = AiTranslationConversation(
        context = context,
        provider = provider,
        apiKeys = apiKeys,
        model = model,
        targetLanguage = targetLanguage,
        customPrompt = customPrompt,
        baseUrl = baseUrl,
        subtitleFormat = subtitleFormat,
        reasoningLevel = reasoningLevel,
        thinkingEnabled = thinkingEnabled,
        historySessionId = historySessionId,
        historyTitle = historyTitle,
        initialMessages = initialMessages,
        localParallelSessionKey = localParallelSessionKey
    )
}
