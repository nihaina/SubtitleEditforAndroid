package com.subtitleedit.util

import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID

/** Stores identities and template references; credentials and settings stay scoped by identity. */
internal object CustomAiProviders {
    private val userIdPattern = Regex("user_[a-zA-Z0-9_-]+")

    fun create(name: String, templateId: String): AiProviderConfig.Provider {
        val template = AiProviderConfig.providers.firstOrNull { it.id == templateId }
        require(template != null) { "请选择已有的平台类型" }
        require(name.isNotBlank()) { "请输入平台名称" }
        return template.copy(
            id = "user_${UUID.randomUUID()}",
            displayName = name.trim(),
            templateId = template.id
        )
    }

    fun encode(providers: List<AiProviderConfig.Provider>): String = JSONArray().apply {
        providers.filter { it.isUserAdded }.forEach { provider ->
            put(JSONObject()
                .put("id", provider.id)
                .put("name", provider.displayName)
                .put("template", provider.templateId))
        }
    }.toString()

    /** A partially decoded list must never remove existing providers and their keys. */
    fun decodeBackup(json: String): List<AiProviderConfig.Provider>? {
        val array = runCatching { JSONArray(json) }.getOrNull() ?: return null
        return decode(json).takeIf { it.size == array.length() }
    }

    /** Settings and credentials are scoped by ID. A matching display name alone is not an identity. */
    fun mergeBackup(
        local: List<AiProviderConfig.Provider>,
        incoming: List<AiProviderConfig.Provider>,
    ): List<AiProviderConfig.Provider> {
        val ids = incoming.mapTo(mutableSetOf()) { it.id }
        val retained = local.filterNot { it.id in ids }
        val names = retained.mapTo(mutableSetOf()) { it.displayName.lowercase() }
        return incoming.map { provider ->
            var name = provider.displayName
            var suffix = 1
            while (!names.add(name.lowercase())) name = "${provider.displayName}（导入 ${suffix++}）"
            provider.copy(displayName = name)
        } + retained
    }

    fun decode(json: String): List<AiProviderConfig.Provider> {
        val array = runCatching { JSONArray(json) }.getOrNull() ?: return emptyList()
        if (array.length() == 0) return emptyList()
        val ids = AiProviderConfig.providers.mapTo(mutableSetOf()) { it.id }
        val names = AiProviderConfig.providers.mapTo(mutableSetOf()) { it.displayName.lowercase() }
        // Google was a valid custom name before it became a built-in platform.
        val googleName = AiProviderConfig.getProvider(AiProviderConfig.GOOGLE).displayName.lowercase()
        names.remove(googleName)
        val decoded = buildList {
            for (index in 0 until array.length()) {
                val entry = array.optJSONObject(index) ?: continue
                val id = entry.opt("id") as? String ?: continue
                val name = (entry.opt("name") as? String)?.trim() ?: continue
                val template = AiProviderConfig.providers.firstOrNull {
                    it.id == entry.opt("template")
                } ?: continue
                if (!id.matches(userIdPattern) || name.isBlank() ||
                    id in ids || name.lowercase() in names
                ) continue
                ids += id
                names += name.lowercase()
                add(template.copy(id = id, displayName = name, templateId = template.id))
            }
        }
        if (googleName !in names) return decoded
        return decoded.map { provider ->
            if (!provider.displayName.equals(googleName, ignoreCase = true)) return@map provider
            var name = "${provider.displayName}（自定义）"
            var suffix = 2
            while (name.lowercase() in names) name = "${provider.displayName}（自定义 ${suffix++}）"
            provider.copy(displayName = name)
        }
    }
}
