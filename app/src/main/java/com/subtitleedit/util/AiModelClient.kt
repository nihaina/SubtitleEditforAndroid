package com.subtitleedit.util

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import java.io.IOException

/** Loads model ids from OpenAI-compatible providers. */
object AiModelClient {
    private val client = OkHttpClient()
    private val rotatingClient = client.newBuilder().useExplicitAiRetries().build()

    suspend fun fetchModels(baseUrl: String, apiKeys: AiApiKeys): List<String> = withContext(Dispatchers.IO) {
        apiKeys.requestWithRetry { key, _ ->
            fetchModels(if (apiKeys.multiple) rotatingClient else client, baseUrl, key)
        }
    }

    private fun fetchModels(client: OkHttpClient, baseUrl: String, apiKey: String): List<String> {
        val request = Request.Builder()
            .url(AiProviderConfig.modelsUrl(baseUrl))
            .apply {
                if (apiKey.isNotBlank()) addHeader("Authorization", "Bearer $apiKey")
                addHeader("Accept", "application/json")
            }
            .get()
            .build()

        return client.newCall(request).execute().use { response ->
            val body = response.body?.string().orEmpty()
            if (!response.isSuccessful) {
                throw AiHttpException(
                    response.code,
                    "获取模型列表失败：${response.code} ${parseError(body)}",
                    response.header("Retry-After")
                )
            }
            try {
                parseModelIds(body)
            } catch (error: JSONException) {
                throw IOException(error.message, error)
            }
        }
    }

    internal fun parseModelIds(body: String): List<String> {
        val root = JSONObject(body)
        if (root.has("error") && !root.isNull("error")) {
            throw IOException("获取模型列表失败：${parseError(body)}")
        }
        val data = root.optJSONArray("data") ?: root.optJSONArray("models") ?: JSONArray()
        return buildList {
            for (index in 0 until data.length()) {
                val value = data.opt(index)
                val id = when (value) {
                    is JSONObject -> value.optString("id").ifBlank {
                        value.optString("name")
                    }
                    else -> value?.toString().orEmpty()
                }.trim()
                if (id.isNotEmpty()) add(id)
            }
        }.distinct().sorted()
    }

    private fun parseError(body: String): String = runCatching {
        JSONObject(body).optJSONObject("error")?.optString("message")
    }.getOrNull()?.takeIf { it.isNotBlank() } ?: body.take(300)
}
