package com.subtitleedit.util

import org.json.JSONArray
import org.json.JSONObject

/** Keep plain single keys and unweighted lists readable in existing installations and backups. */
internal object AiApiKeyCodec {
    // Keep the original marker and "weight" field for installed credentials and old backups.
    private const val WEIGHTED = "\u0000weighted-v1:"

    fun encodeStored(entries: List<AiApiKey>): String =
        if (entries.all { it.retryCount == AI_DEFAULT_RETRY_COUNT }) entries.joinToString("\n") { it.key }
        else WEIGHTED + encodeBackup(entries)

    fun decodeStored(value: String): List<AiApiKey> {
        if (!value.startsWith(WEIGHTED)) return value.lines().map(::AiApiKey)
        val array = runCatching { JSONArray(value.removePrefix(WEIGHTED)) }.getOrNull()
        return decodeBackup(array).orEmpty()
    }

    fun encodeBackup(entries: List<AiApiKey>): Any {
        entries.singleOrNull()?.takeIf { it.retryCount == AI_DEFAULT_RETRY_COUNT }?.let { return it.key }
        return JSONArray().apply {
            entries.forEach { entry ->
                if (entry.retryCount == AI_DEFAULT_RETRY_COUNT) put(entry.key)
                else put(JSONObject().put("key", entry.key).put("weight", entry.retryCount))
            }
        }
    }

    /** Reject the entire provider on malformed input so a partial restore cannot drop keys. */
    fun decodeBackup(value: Any?): List<AiApiKey>? {
        if (value is String) return listOf(AiApiKey(value))
        if (value !is JSONArray) return null
        return List(value.length()) { index ->
            when (val item = value.opt(index)) {
                is String -> AiApiKey(item)
                is JSONObject -> {
                    val key = item.opt("key") as? String ?: return null
                    val retryCount = item.opt("weight") as? Int ?: return null
                    if (retryCount <= 0) return null
                    AiApiKey(key, retryCount)
                }
                else -> return null
            }
        }
    }
}
