package com.subtitleedit.util

import org.json.JSONArray
import org.json.JSONObject

/** Keep plain single keys and unweighted lists readable in existing installations and backups. */
internal object AiApiKeyCodec {
    // A NUL is not a valid HTTP header character, so this cannot match an existing key.
    private const val WEIGHTED = "\u0000weighted-v1:"

    fun encodeStored(entries: List<AiApiKey>): String =
        if (entries.all { it.weight == 1 }) entries.joinToString("\n") { it.key }
        else WEIGHTED + encodeBackup(entries)

    fun decodeStored(value: String): List<AiApiKey> {
        if (!value.startsWith(WEIGHTED)) return value.lines().map(::AiApiKey)
        val array = runCatching { JSONArray(value.removePrefix(WEIGHTED)) }.getOrNull()
        return decodeBackup(array).orEmpty()
    }

    fun encodeBackup(entries: List<AiApiKey>): Any {
        entries.singleOrNull()?.takeIf { it.weight == 1 }?.let { return it.key }
        return JSONArray().apply {
            entries.forEach { entry ->
                if (entry.weight == 1) put(entry.key)
                else put(JSONObject().put("key", entry.key).put("weight", entry.weight))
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
                    val weight = item.opt("weight") as? Int ?: return null
                    if (weight <= 0) return null
                    AiApiKey(key, weight)
                }
                else -> return null
            }
        }
    }
}
