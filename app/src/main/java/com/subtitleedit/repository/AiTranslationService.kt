package com.subtitleedit.repository

import android.content.Context
import com.subtitleedit.chat.ChatBackend
import com.subtitleedit.util.AiApiKeys
import com.subtitleedit.util.AiProviderConfig
import com.subtitleedit.util.AiTranslationConversation
import com.subtitleedit.util.SubtitleParser

internal interface AiTranslationService {
    suspend fun fetchModels(baseUrl: String, apiKeys: AiApiKeys): List<String>

    fun createConversation(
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
        historyTitle: String? = null,
        thinkingEnabled: Boolean = reasoningLevel != AiProviderConfig.ReasoningLevel.OFF,
        initialMessages: List<ChatBackend.ChatMessage> = emptyList(),
        localParallelSessionKey: String? = null
    ): AiTranslationConversation
}
