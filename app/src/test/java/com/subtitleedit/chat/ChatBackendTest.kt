package com.subtitleedit.chat

import com.subtitleedit.util.AiApiKeys
import com.subtitleedit.util.AiModelClient
import com.subtitleedit.util.AiProviderConfig
import kotlinx.coroutines.runBlocking
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.ResponseBody.Companion.toResponseBody
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ChatBackendTest {
    private val testKeys = AiApiKeys(listOf("test-key"))

    private fun backend(
        baseUrl: String = "https://example.com/v1",
        reasoningLevel: ChatReasoningLevel = ChatReasoningLevel.AUTO,
        modelSupportsReasoning: Boolean = false
    ) = ChatBackend(
        ChatBackendConfig(
            providerId = "custom",
            apiKeys = testKeys,
            model = "test-model",
            baseUrl = baseUrl,
            reasoningLevel = reasoningLevel,
            modelSupportsReasoning = modelSupportsReasoning
        )
    )

    @Test
    fun googleModelListAndToolContinuationUseGeminiCompatibilityProtocol() = runBlocking {
        val google = AiProviderConfig.getProvider(AiProviderConfig.GOOGLE)
        assertTrue(google.supportsModelFetch)
        assertFalse(google.customEndpoint)
        assertEquals("https://generativelanguage.googleapis.com/v1beta/openai", google.baseUrl)
        MockWebServer().use { server ->
            val baseUrl = server.url(google.baseUrl.removePrefix("https://generativelanguage.googleapis.com")).toString()
            server.enqueue(MockResponse().setBody("""{"data":[{"id":"models/gemini-3.8-flash"}]}"""))
            val model = AiModelClient.fetchModels(baseUrl, testKeys).single()
            val list = server.takeRequest()
            assertEquals("/v1beta/openai/models", list.path)
            assertEquals("Bearer test-key", list.getHeader("Authorization"))

            val call = """{"index":0,"id":"call-1","function":{"name":"lookup","arguments":"{}"},"extra_content":{"google":{"thought_signature":"sig"}}}"""
            server.enqueue(MockResponse().setBody(
                "data: {\"choices\":[{\"delta\":{\"tool_calls\":[$call]}}]}\n\ndata: [DONE]\n\n"
            ))
            server.enqueue(MockResponse().setBody(
                "data: {\"choices\":[{\"delta\":{\"content\":\"译文\"}}]}\n\ndata: [DONE]\n\n"
            ))
            val backend = ChatBackend(ChatBackendConfig(google.id, testKeys, model, baseUrl))
            val result = backend.send(
                emptyList(), "翻译",
                listOf(ChatBackend.ChatTool("lookup", "查询", JSONObject().put("type", "object")) { "词条" })
            )

            assertEquals("译文", result.text)
            val request = server.takeRequest()
            assertEquals("/v1beta/openai/chat/completions", request.path)
            assertEquals("Bearer test-key", request.getHeader("Authorization"))
            val body = JSONObject(request.body.readUtf8())
            assertEquals(google.defaultModel, body.getString("model"))
            assertFalse(body.has("reasoning_effort"))
            val continued = JSONObject(server.takeRequest().body.readUtf8()).getJSONArray("messages")
            val signature = continued.getJSONObject(1).getJSONArray("tool_calls").getJSONObject(0)
                .getJSONObject("extra_content").getJSONObject("google").getString("thought_signature")
            assertEquals("sig", signature)
        }
    }

    @Test
    fun googleReasoningUsesTheModelsSupportedRange() {
        val google = AiProviderConfig.getProvider(AiProviderConfig.GOOGLE)
        fun effort(model: String, level: ChatReasoningLevel) = ChatBackend(
            ChatBackendConfig(google.id, testKeys, model, google.baseUrl, level)
        ).buildRequestBody(emptyList()).getString("reasoning_effort")

        assertEquals("low", effort(google.defaultModel, ChatReasoningLevel.OFF))
        assertEquals("high", effort(google.defaultModel, ChatReasoningLevel.XHIGH))
        assertEquals("high", effort(google.defaultModel, ChatReasoningLevel.MAX))
        assertEquals("none", effort("gemini-2.5-flash", ChatReasoningLevel.OFF))
        assertEquals("xhigh", effort("gemini-4-hydrogen", ChatReasoningLevel.MAX))
    }

    @Test
    fun deepSeekReasoningParameters_useSupportedEffortValues() {
        val expectedEfforts = mapOf(
            ChatReasoningLevel.LOW to "low",
            ChatReasoningLevel.MEDIUM to "high",
            ChatReasoningLevel.HIGH to "high",
            ChatReasoningLevel.XHIGH to "high",
            ChatReasoningLevel.MAX to "max"
        )

        expectedEfforts.forEach { (level, effort) ->
            val body = backend(
                baseUrl = "https://api.deepseek.com/v1",
                reasoningLevel = level
            ).buildRequestBody(emptyList())

            assertEquals("enabled", body.getJSONObject("thinking").getString("type"))
            assertEquals(effort, body.getString("reasoning_effort"))
        }
    }

    @Test
    fun deepSeekReasoningParameters_disableThinkingWithoutEffort() {
        val body = backend(
            baseUrl = "https://api.deepseek.com/v1",
            reasoningLevel = ChatReasoningLevel.OFF
        ).buildRequestBody(emptyList())

        assertEquals("disabled", body.getJSONObject("thinking").getString("type"))
        assertFalse(body.has("reasoning_effort"))
    }

    @Test
    fun requestBody_preservesReasoningToolCallsAndToolResults() {
        val messages = listOf(
            ChatBackend.ChatMessage("user", "调用工具"),
            ChatBackend.ChatMessage(
                role = "assistant",
                content = "",
                reasoningContent = "先计算",
                toolCalls = listOf(ChatBackend.ToolCall("call-1", "calculate", "{\"a\":1}"))
            ),
            ChatBackend.ChatMessage(
                role = "tool",
                content = "1",
                toolCallId = "call-1",
                toolName = "calculate"
            )
        )

        val serialized = backend().buildRequestBody(messages).getJSONArray("messages")

        assertEquals("先计算", serialized.getJSONObject(1).getString("reasoning_content"))
        assertEquals("call-1", serialized.getJSONObject(1).getJSONArray("tool_calls")
            .getJSONObject(0).getString("id"))
        assertEquals("tool", serialized.getJSONObject(2).getString("role"))
        assertEquals("call-1", serialized.getJSONObject(2).getString("tool_call_id"))
    }

    @Test
    fun conversation_addsSystemPromptToLegacyHistoryOnce() = runBlocking {
        val conversation = ChatConversation(
            config = ChatBackendConfig(
                providerId = "custom",
                apiKeys = testKeys,
                model = "test-model",
                baseUrl = "https://example.com/v1",
            ),
            systemPrompt = "Be precise.",
            initialMessages = listOf(ChatBackend.ChatMessage("user", "已有消息"))
        )

        val snapshot = conversation.snapshot()

        assertEquals(2, snapshot.size)
        assertEquals("system", snapshot.first().role)
        assertEquals("Be precise.", snapshot.first().content)
    }

    @Test
    fun clearingConversationKeepsOnlyCurrentBatchInNextRequest() = runBlocking {
        MockWebServer().use { server ->
            repeat(2) {
                server.enqueue(MockResponse()
                    .setHeader("Content-Type", "text/event-stream")
                    .setBody("data: {\"choices\":[{\"delta\":{\"content\":\"合并结果\"}}]}\n\n" +
                        "data: [DONE]\n\n"))
            }
            val conversation = ChatConversation(
                config = ChatBackendConfig(
                    providerId = "custom",
                    apiKeys = testKeys,
                    model = "test-model",
                    baseUrl = server.url("/v1").toString(),
                ),
                systemPrompt = "根据当前字幕合并"
            )
            val first = conversation.sendUserMessage("第1至300条字幕")
            conversation.clear()
            val second = conversation.sendUserMessage("上一段最后一条合并结果\n第301至600条字幕")

            server.takeRequest()
            val messages = JSONObject(server.takeRequest().body.readUtf8()).getJSONArray("messages")
            assertEquals(2, messages.length())
            assertEquals("system", messages.getJSONObject(0).getString("role"))
            assertEquals("上一段最后一条合并结果\n第301至600条字幕", messages.getJSONObject(1).getString("content"))
            // Each result still supplies its messages to the persistent history archive.
            assertEquals("第1至300条字幕", first.messages.first().content)
            assertEquals("上一段最后一条合并结果\n第301至600条字幕", second.messages.first().content)
        }
    }

    @Test
    fun retainingLastExchangeKeepsOnlyThePreviousSegmentContext() = runBlocking {
        val conversation = ChatConversation(
            config = ChatBackendConfig(
                providerId = "custom",
                apiKeys = testKeys,
                model = "test-model",
                baseUrl = "https://example.com/v1"
            ),
            systemPrompt = "字幕处理规则"
        )

        conversation.appendInterruptedTurn("上一段字幕", "上一段结果")
        conversation.appendInterruptedTurn("当前段字幕", "当前段结果")
        conversation.retainLastExchange()

        val snapshot = conversation.snapshot()
        assertEquals(3, snapshot.size)
        assertEquals("system", snapshot[0].role)
        assertEquals("当前段字幕", snapshot[1].content)
        assertEquals("当前段结果", snapshot[2].content)
    }

    @Test
    fun apiContextOverLimit_isSummarizedAndOldMessagesAreRemovedFromFutureRequests() = runBlocking {
        MockWebServer().use { server ->
            server.enqueue(MockResponse()
                .setHeader("Content-Type", "text/event-stream")
                .setBody("data: {\"choices\":[{\"delta\":{\"content\":\"旧上下文摘要\"}}]}\n\n" +
                    "data: [DONE]\n\n"))
            server.enqueue(MockResponse()
                .setHeader("Content-Type", "text/event-stream")
                .setBody("data: {\"choices\":[{\"delta\":{\"content\":\"翻译结果\"}}]}\n\n" +
                    "data: [DONE]\n\n"))

            val oldContent = "旧上下文".repeat(250_000)
            val conversation = ChatConversation(
                config = ChatBackendConfig(
                    providerId = "custom",
                    apiKeys = testKeys,
                    model = "test-model",
                    baseUrl = server.url("/v1").toString(),
                ),
                systemPrompt = "翻译规则",
                initialMessages = listOf(
                    ChatBackend.ChatMessage("user", oldContent),
                    ChatBackend.ChatMessage("assistant", oldContent)
                )
            )

            val result = conversation.sendUserMessage("当前字幕")

            // The maintenance summary request is internal; callers and the history archive only
            // receive the actual user turn and its assistant reply.
            assertEquals(2, result.messages.size)
            assertEquals("当前字幕", result.messages.first().content)

            val summaryRequest = JSONObject(server.takeRequest().body.readUtf8())
            assertTrue(summaryRequest.getJSONArray("messages").toString().contains(oldContent))
            val continuationRequest = JSONObject(server.takeRequest().body.readUtf8())
            val messages = continuationRequest.getJSONArray("messages")
            assertEquals(3, messages.length())
            assertEquals("system", messages.getJSONObject(0).getString("role"))
            assertEquals("assistant", messages.getJSONObject(1).getString("role"))
            assertEquals("此前对话上下文摘要：旧上下文摘要", messages.getJSONObject(1).getString("content"))
            assertEquals("当前字幕", messages.getJSONObject(2).getString("content"))
            assertFalse(messages.toString().contains(oldContent))
        }
    }

    @Test
    fun interruptedTurnIsIncludedInTheNextRequestContext() = runBlocking {
        MockWebServer().use { server ->
            server.enqueue(MockResponse()
                .setHeader("Content-Type", "text/event-stream")
                .setBody("data: {\"choices\":[{\"delta\":{\"content\":\"重试后的译文\"}}]}\n\n" +
                    "data: [DONE]\n\n"))
            val conversation = ChatConversation(
                config = ChatBackendConfig(
                    providerId = "custom",
                    apiKeys = testKeys,
                    model = "test-model",
                    baseUrl = server.url("/v1").toString(),
                )
            )

            conversation.appendInterruptedTurn(
                userContent = "字幕 3 至 8 的翻译请求",
                partialAssistantContent = "3\n00:00:03,000 --> 00:00:04,000\n三\n\n4\n错误时间戳",
                partialReasoningContent = "先检查时间戳"
            )
            conversation.sendUserMessage("重新翻译字幕 3 至 8")

            val messages = JSONObject(server.takeRequest().body.readUtf8())
                .getJSONArray("messages")
            assertEquals(3, messages.length())
            assertEquals("user", messages.getJSONObject(0).getString("role"))
            assertEquals("字幕 3 至 8 的翻译请求", messages.getJSONObject(0).getString("content"))
            assertEquals("assistant", messages.getJSONObject(1).getString("role"))
            assertEquals(
                "3\n00:00:03,000 --> 00:00:04,000\n三\n\n4\n错误时间戳",
                messages.getJSONObject(1).getString("content")
            )
            assertEquals("先检查时间戳", messages.getJSONObject(1).getString("reasoning_content"))
            assertEquals("重新翻译字幕 3 至 8", messages.getJSONObject(2).getString("content"))
        }
    }

    @Test
    fun toolCall_isExecutedAndContinuedInsideBackend() = runBlocking {
        MockWebServer().use { server ->
            server.enqueue(MockResponse()
                .setHeader("Content-Type", "text/event-stream")
                .setBody(
                    "data: {\"choices\":[{\"delta\":{\"tool_calls\":[{" +
                        "\"index\":0,\"id\":\"call-1\",\"function\":{" +
                        "\"name\":\"calculate\",\"arguments\":\"{\\\"a\\\":2,\\\"b\\\":3}\"}}]}}]}\n\n" +
                        "data: [DONE]\n\n"
                ))
            server.enqueue(MockResponse()
                .setHeader("Content-Type", "text/event-stream")
                .setBody("data: {\"choices\":[{\"delta\":{\"content\":\"结果是 5\"}}]}\n\n" +
                    "data: [DONE]\n\n"))
            val tool = ChatBackend.ChatTool(
                name = "calculate",
                description = "加法",
                parameters = JSONObject().put("type", "object"),
                execute = { args -> (args.getInt("a") + args.getInt("b")).toString() }
            )

            val result = backend(server.url("/v1").toString()).send(
                conversation = emptyList(),
                userContent = "2 + 3 等于多少？",
                tools = listOf(tool)
            )

            assertEquals("结果是 5", result.text)
            assertEquals(4, result.messages.size)
            assertEquals("tool", result.messages[2].role)
            assertEquals("5", result.messages[2].content)
            assertEquals(2, server.requestCount)
            val firstRequest = server.takeRequest()
            assertEquals("identity", firstRequest.getHeader("Accept-Encoding"))
            assertEquals("no-cache", firstRequest.getHeader("Cache-Control"))
            val firstRequestBody = JSONObject(firstRequest.body.readUtf8())
            assertEquals("2 + 3 等于多少？", firstRequestBody.getJSONArray("messages")
                .getJSONObject(0).getString("content"))
            val toolSchema = firstRequestBody.getJSONArray("tools").getJSONObject(0)
                .getJSONObject("function")
            assertEquals("calculate", toolSchema.getString("name"))
            assertEquals("object", toolSchema.getJSONObject("parameters").getString("type"))
            val secondRequest = JSONObject(server.takeRequest().body.readUtf8())
            assertEquals("tool", secondRequest.getJSONArray("messages")
                .getJSONObject(2).getString("role"))
            assertEquals("call-1", secondRequest.getJSONArray("messages")
                .getJSONObject(2).getString("tool_call_id"))
        }
    }

    @Test
    fun requestBody_preservesTheCompleteConversationWithoutCompaction() {
        val messages = listOf(
            ChatBackend.ChatMessage("user", "旧请求".repeat(200)),
            ChatBackend.ChatMessage(
                role = "assistant",
                content = "",
                toolCalls = listOf(ChatBackend.ToolCall("call-1", "calculate", "{}"))
            ),
            ChatBackend.ChatMessage("tool", "旧结果", toolCallId = "call-1", toolName = "calculate"),
            ChatBackend.ChatMessage("user", "较新请求"),
            ChatBackend.ChatMessage("assistant", "较新结果")
        )

        val serialized = backend().buildRequestBody(messages).getJSONArray("messages")

        assertEquals(messages.size, serialized.length())
        assertEquals(messages.first().content, serialized.getJSONObject(0).getString("content"))
        assertEquals("call-1", serialized.getJSONObject(1).getJSONArray("tool_calls")
            .getJSONObject(0).getString("id"))
        assertEquals("tool", serialized.getJSONObject(2).getString("role"))
    }

    @Test
    fun unknownTool_isReturnedToModelBeforeFinalAnswer() = runBlocking {
        MockWebServer().use { server ->
            server.enqueue(MockResponse()
                .setHeader("Content-Type", "text/event-stream")
                .setBody(
                    "data: {\"choices\":[{\"delta\":{\"tool_calls\":[{" +
                        "\"index\":0,\"id\":\"call-missing\",\"function\":{" +
                        "\"name\":\"missing_tool\",\"arguments\":\"{}\"}}]}}]}\n\n" +
                        "data: [DONE]\n\n"
                ))
            server.enqueue(MockResponse()
                .setHeader("Content-Type", "text/event-stream")
                .setBody("data: {\"choices\":[{\"delta\":{\"content\":\"我无法使用该工具\"}}]}\n\n" +
                    "data: [DONE]\n\n"))

            val result = backend(server.url("/v1").toString()).send(emptyList(), "测试工具")

            assertEquals("我无法使用该工具", result.text)
            assertEquals(2, server.requestCount)
            server.takeRequest()
            val continuation = JSONObject(server.takeRequest().body.readUtf8())
            val toolMessage = continuation.getJSONArray("messages").getJSONObject(2)
            assertEquals("call-missing", toolMessage.getString("tool_call_id"))
            assertTrue(toolMessage.getString("content").contains("未注册工具：missing_tool"))
        }
    }

    @Test
    fun invalidToolArguments_areReturnedToModelBeforeFinalAnswer() = runBlocking {
        MockWebServer().use { server ->
            server.enqueue(MockResponse()
                .setHeader("Content-Type", "text/event-stream")
                .setBody(
                    "data: {\"choices\":[{\"delta\":{\"tool_calls\":[{" +
                        "\"index\":0,\"id\":\"call-invalid\",\"function\":{" +
                        "\"name\":\"calculate\",\"arguments\":\"not-json\"}}]}}]}\n\n" +
                        "data: [DONE]\n\n"
                ))
            server.enqueue(MockResponse()
                .setHeader("Content-Type", "text/event-stream")
                .setBody("data: {\"choices\":[{\"delta\":{\"content\":\"请提供有效参数\"}}]}\n\n" +
                    "data: [DONE]\n\n"))
            val tool = ChatBackend.ChatTool(
                name = "calculate",
                description = "加法",
                parameters = JSONObject().put("type", "object")
            )

            val result = backend(server.url("/v1").toString())
                .send(emptyList(), "测试参数", tools = listOf(tool))

            assertEquals("请提供有效参数", result.text)
            server.takeRequest()
            val continuation = JSONObject(server.takeRequest().body.readUtf8())
            assertTrue(continuation.getJSONArray("messages").getJSONObject(2)
                .getString("content").contains("工具参数不是有效 JSON"))
        }
    }

    @Test
    fun streamDoneEvent_stopsBeforeTrailingTransportContent() {
        val response = (
            "data: {\"choices\":[{\"delta\":{\"content\":\"你好\"}}]}\n\n" +
                "data: [DONE]\n\n" +
                "data: invalid trailing content\n\n"
            ).toResponseBody("text/event-stream".toMediaType())
        var captured: Pair<String, Boolean>? = null

        val content = response.use {
            backend().readStreamingContent(
                responseBody = it,
                onCaptured = { text, complete -> captured = text to complete }
            ) {}
        }

        assertEquals("你好", content)
        assertEquals("你好" to true, captured)
    }

    @Test
    fun streamedEofWithoutDone_isMarkedIncomplete() {
        val response = "data: {\"choices\":[{\"delta\":{\"content\":\"未完成\"}}]}\n\n"
            .toResponseBody("text/event-stream".toMediaType())
        var complete = true

        response.use {
            backend().readStreamingContent(
                responseBody = it,
                onCaptured = { _, value -> complete = value }
            ) {}
        }

        assertFalse(complete)
    }
}
