package com.subtitleedit.util.settings

import android.content.SharedPreferences
import com.subtitleedit.util.AiApiKey
import com.subtitleedit.util.AiApiKeyCodec
import com.subtitleedit.util.AiApiKeyStore
import com.subtitleedit.util.AiApiKeys
import com.subtitleedit.util.AiProviderConfig
import com.subtitleedit.util.CustomAiProviders
import com.subtitleedit.util.SettingsSnapshotFields
import com.subtitleedit.util.defaultAiSubtitlesPerRequest
import com.subtitleedit.util.normalizeAiSubtitlesPerRequest

private const val KEY_AI_PROVIDER = "ai_provider"
internal const val KEY_AI_CUSTOM_PROVIDERS = "ai_custom_providers"
private const val KEY_AI_API_KEY = "ai_api_key"
private const val KEY_AI_MODEL = "ai_model"
private const val KEY_AI_TARGET_LANGUAGE = "ai_target_language"
private const val KEY_AI_CUSTOM_PROMPT = "ai_custom_prompt"
internal const val KEY_AI_CUSTOM_BASE_URL = "ai_custom_base_url"
private const val LEGACY_AI_CONTEXT_WINDOW_TOKENS = "ai_context_window_tokens"
private const val LEGACY_AI_PUNCTUATION_CONTEXT_WINDOW_TOKENS =
    "ai_punctuation_context_window_tokens"
private const val KEY_AI_REASONING_LEVEL = "ai_reasoning_level"
private const val KEY_AI_TRANSLATION_PROVIDER = "ai_translation_provider"
private const val KEY_AI_PUNCTUATION_PROVIDER = "ai_punctuation_provider"
private const val KEY_AI_PUNCTUATION_MODEL = "ai_punctuation_model"
private const val KEY_AI_PUNCTUATION_REASONING_LEVEL = "ai_punctuation_reasoning_level"
private const val KEY_AI_PUNCTUATION_CUSTOM_PROMPT = "ai_punctuation_custom_prompt"
private const val KEY_AI_LOCAL_TRANSLATION_THINKING = "ai_local_translation_thinking"
private const val KEY_AI_LOCAL_PUNCTUATION_THINKING = "ai_local_punctuation_thinking"
private const val KEY_LLM_SUBTITLES_PER_REQUEST = "llm_subtitles_per_request"
private const val KEY_AI_SUBTITLES_PER_REQUEST = "ai_subtitles_per_request"
private const val KEY_AI_SUBTITLE_CONCURRENT_FILES = "ai_subtitle_concurrent_files"

internal class AiSettings(
    private val prefs: SharedPreferences,
    private val credentialPrefs: SharedPreferences,
    private val llm: LocalLlmSettings,
) {
    private val apiKeyCursors = mutableMapOf<String, AiApiKeys.Cursor>()

    init {
        migrateAiApiKeys()
        clearRemovedAiContextPreferences()
    }

    /**
     * 获取 AI 平台
     */
    fun getAiProviders(): List<AiProviderConfig.Provider> {
        val providers = AiProviderConfig.providers + getCustomAiProviders()
        return if (android.os.Process.is64Bit()) providers else providers.filterNot { it.isLocal }
    }

    fun getAiProviderConfig(provider: String): AiProviderConfig.Provider {
        // A persisted local job must never fall through to a network provider on a 32-bit APK.
        if (provider == AiProviderConfig.LOCAL) return AiProviderConfig.getProvider(provider)
        return AiProviderConfig.getProvider(provider, getAiProviders())
    }

    fun isLocalAiProvider(provider: String): Boolean = getAiProviderConfig(provider).isLocal

    fun getCustomAiProviders(): List<AiProviderConfig.Provider> =
        CustomAiProviders.decode(prefs.getString(KEY_AI_CUSTOM_PROVIDERS, "[]").orEmpty())

    fun addAiProvider(name: String, templateId: String): AiProviderConfig.Provider {
        require(getAiProviders().none { it.displayName.equals(name.trim(), ignoreCase = true) }) {
            "平台名称已存在"
        }
        val provider = CustomAiProviders.create(name, templateId)
        prefs.edit().putString(
            KEY_AI_CUSTOM_PROVIDERS,
            CustomAiProviders.encode(getCustomAiProviders() + provider)
        ).apply()
        return provider
    }

    fun removeAiProvider(provider: String): Boolean {
        val customProviders = getCustomAiProviders()
        if (customProviders.none { it.id == provider }) return false
        val editor = prefs.edit().putString(
            KEY_AI_CUSTOM_PROVIDERS,
            CustomAiProviders.encode(customProviders.filterNot { it.id == provider })
        )
        removeAiProviderPreferences(provider, editor)
        listOf(KEY_AI_PROVIDER, KEY_AI_TRANSLATION_PROVIDER, KEY_AI_PUNCTUATION_PROVIDER).forEach { key ->
            if (prefs.getString(key, null) == provider) editor.putString(key, AiProviderConfig.SILICONFLOW)
        }
        editor.apply()
        return true
    }

    @Synchronized
    fun removeAiProviderPreferences(provider: String, editor: SharedPreferences.Editor) {
        listOf(
            KEY_AI_API_KEY, KEY_AI_MODEL, KEY_AI_CUSTOM_BASE_URL, KEY_AI_REASONING_LEVEL,
            KEY_AI_PUNCTUATION_MODEL, KEY_AI_PUNCTUATION_REASONING_LEVEL, KEY_AI_SUBTITLES_PER_REQUEST,
            KEY_AI_LOCAL_TRANSLATION_THINKING, KEY_AI_LOCAL_PUNCTUATION_THINKING
        ).forEach { editor.remove(providerKey(it, provider)) }
        credentialPrefs.edit().remove(providerKey(KEY_AI_API_KEY, provider)).apply()
        apiKeyCursors.remove(provider)
    }

    fun getAiProvider(): String =
        prefs.getString(KEY_AI_PROVIDER, null)?.takeIf { id -> getAiProviders().any { it.id == id } }
            ?: AiProviderConfig.SILICONFLOW

    /**
     * 设置 AI 平台
     */
    fun setAiProvider(provider: String) {
        prefs.edit().putString(KEY_AI_PROVIDER, provider).apply()
    }

    fun getAiTranslationProvider(): String =
        prefs.getString(KEY_AI_TRANSLATION_PROVIDER, null)?.takeIf { getAiProviders().any { p -> p.id == it } }
            ?: getAiProvider()

    fun setAiTranslationProvider(provider: String) {
        prefs.edit().putString(KEY_AI_TRANSLATION_PROVIDER, provider).apply()
    }

    fun getAiPunctuationProvider(): String =
        prefs.getString(KEY_AI_PUNCTUATION_PROVIDER, null)?.takeIf { getAiProviders().any { p -> p.id == it } }
            ?: getAiProvider()

    fun setAiPunctuationProvider(provider: String) {
        prefs.edit().putString(KEY_AI_PUNCTUATION_PROVIDER, provider).apply()
    }

    /**
     * 获取 AI API Key
     */
    fun getAiApiKey(): String {
        return getAiApiKey(getAiProvider())
    }

    /**
     * 设置 AI API Key
     */
    fun setAiApiKey(apiKey: String) {
        setAiApiKey(getAiProvider(), apiKey)
    }

    fun getAiApiKey(provider: String): String = getAiApiKeys(provider).values.firstOrNull().orEmpty()

    @Synchronized
    fun getAiApiKeys(provider: String): AiApiKeys {
        val stored = credentialPrefs.getString(providerKey(KEY_AI_API_KEY, provider), "").orEmpty()
        val keys = AiApiKeyCodec.decodeStored(AiApiKeyStore.decrypt(stored))
        return AiApiKeys(keys, apiKeyCursors.getOrPut(provider) { AiApiKeys.Cursor() })
    }

    fun setAiApiKey(provider: String, apiKey: String) = setAiApiKeys(provider, listOf(apiKey))

    fun setAiApiKeys(provider: String, keys: List<String>) =
        setAiApiKeyEntries(provider, keys.map(::AiApiKey))

    @Synchronized
    fun setAiApiKeyEntries(provider: String, keys: List<AiApiKey>) {
        val normalized = AiApiKeys.normalize(keys)
        val encrypted = AiApiKeyStore.encrypt(AiApiKeyCodec.encodeStored(normalized))
        credentialPrefs.edit()
            .putString(providerKey(KEY_AI_API_KEY, provider), encrypted)
            .apply()
        apiKeyCursors.remove(provider)
        removeLegacyAiApiKey(provider)
    }

    /**
     * 获取 AI 模型名称
     */
    fun getAiModel(): String {
        return getAiModel(getAiProvider())
    }

    /**
     * 设置 AI 模型名称
     */
    fun setAiModel(model: String) {
        setAiModel(getAiProvider(), model)
    }

    fun getAiModel(provider: String): String {
        if (isLocalAiProvider(provider)) {
            return llm.getLlmModelDisplayName()
        }
        val defaultModel = getAiProviderConfig(provider).defaultModel
        val stored = prefs.getString(providerKey(KEY_AI_MODEL, provider), null)
            ?: if (provider == AiProviderConfig.SILICONFLOW) {
                prefs.getString(KEY_AI_MODEL, defaultModel) ?: defaultModel
            } else {
                defaultModel
            }
        val model = stored.ifBlank { defaultModel }
        return if (getAiProviderConfig(provider).templateId == AiProviderConfig.DEEPSEEK &&
            model in setOf("deepseek-v4-flash", "deepseek-v4-flash-vision-exp")
        ) {
            // DeepSeek retired the V4 Flash aliases; the official API model name is now
            // deepseek-flash (currently backed by DeepSeek-V4.1-Flash).
            "deepseek-flash"
        } else {
            model
        }
    }

    fun setAiModel(provider: String, model: String) {
        if (isLocalAiProvider(provider)) return
        prefs.edit().putString(providerKey(KEY_AI_MODEL, provider), model).apply()
    }

    /**
     * 获取 AI 翻译目标语言
     */
    fun getAiTargetLanguage(): String {
        return prefs.getString(KEY_AI_TARGET_LANGUAGE, "中文") ?: "中文"
    }

    /**
     * 设置 AI 翻译目标语言
     */
    fun setAiTargetLanguage(language: String) {
        prefs.edit().putString(KEY_AI_TARGET_LANGUAGE, language).apply()
    }

    /** 获取 AI 翻译自定义提示词 */
    fun getAiCustomPrompt(): String {
        return prefs.getString(KEY_AI_CUSTOM_PROMPT, "") ?: ""
    }

    /** 设置 AI 翻译自定义提示词 */
    fun setAiCustomPrompt(prompt: String) {
        prefs.edit().putString(KEY_AI_CUSTOM_PROMPT, prompt).apply()
    }

    /** 获取标点预测自定义提示词 */
    fun getAiPunctuationCustomPrompt(): String {
        return prefs.getString(KEY_AI_PUNCTUATION_CUSTOM_PROMPT, "") ?: ""
    }

    /** 设置标点预测自定义提示词 */
    fun setAiPunctuationCustomPrompt(prompt: String) {
        prefs.edit().putString(KEY_AI_PUNCTUATION_CUSTOM_PROMPT, prompt).apply()
    }

    private fun localAiThinkingKey(base: String, provider: String): String =
        if (getAiProviderConfig(provider).isUserAdded) providerKey(base, provider) else base

    fun isAiLocalTranslationThinkingEnabled(provider: String): Boolean =
        prefs.getBoolean(localAiThinkingKey(KEY_AI_LOCAL_TRANSLATION_THINKING, provider), false)

    fun setAiLocalTranslationThinkingEnabled(enabled: Boolean, provider: String) {
        prefs.edit().putBoolean(localAiThinkingKey(KEY_AI_LOCAL_TRANSLATION_THINKING, provider), enabled).apply()
    }

    fun isAiLocalPunctuationThinkingEnabled(provider: String): Boolean =
        prefs.getBoolean(localAiThinkingKey(KEY_AI_LOCAL_PUNCTUATION_THINKING, provider), false)

    fun setAiLocalPunctuationThinkingEnabled(enabled: Boolean, provider: String) {
        prefs.edit().putBoolean(localAiThinkingKey(KEY_AI_LOCAL_PUNCTUATION_THINKING, provider), enabled).apply()
    }

    fun getAiReasoningLevel(provider: String): AiProviderConfig.ReasoningLevel =
        prefs.getString(
            providerKey(KEY_AI_REASONING_LEVEL, provider),
            AiProviderConfig.defaultReasoningLevel(getAiProviderConfig(provider).templateId).name
        )
            ?.let { value ->
                runCatching { AiProviderConfig.ReasoningLevel.valueOf(value) }.getOrNull()
            }
            ?: AiProviderConfig.defaultReasoningLevel(getAiProviderConfig(provider).templateId)

    fun setAiReasoningLevel(
        level: AiProviderConfig.ReasoningLevel,
        provider: String
    ) {
        if (isLocalAiProvider(provider)) return
        prefs.edit().putString(providerKey(KEY_AI_REASONING_LEVEL, provider), level.name).apply()
    }

    fun getAiPunctuationModel(provider: String): String {
        if (isLocalAiProvider(provider)) {
            return llm.getLlmModelDisplayName()
        }
        val defaultModel = getAiProviderConfig(provider).defaultModel
        return prefs.getString(providerKey(KEY_AI_PUNCTUATION_MODEL, provider), null)
            ?.takeIf { it.isNotBlank() } ?: defaultModel
    }

    fun setAiPunctuationModel(provider: String, model: String) {
        if (isLocalAiProvider(provider)) return
        prefs.edit().putString(providerKey(KEY_AI_PUNCTUATION_MODEL, provider), model).apply()
    }

    fun getAiPunctuationReasoningLevel(provider: String): AiProviderConfig.ReasoningLevel =
        prefs.getString(providerKey(KEY_AI_PUNCTUATION_REASONING_LEVEL, provider), null)
            ?.let { runCatching { AiProviderConfig.ReasoningLevel.valueOf(it) }.getOrNull() }
            ?: AiProviderConfig.defaultReasoningLevel(getAiProviderConfig(provider).templateId)

    fun setAiPunctuationReasoningLevel(level: AiProviderConfig.ReasoningLevel, provider: String) {
        if (isLocalAiProvider(provider)) return
        prefs.edit().putString(providerKey(KEY_AI_PUNCTUATION_REASONING_LEVEL, provider), level.name).apply()
    }

    fun getAiBaseUrl(provider: String): String {
        val config = getAiProviderConfig(provider)
        if (config.isLocal) return ""
        return if (config.customEndpoint) {
            val key = if (config.isUserAdded) providerKey(KEY_AI_CUSTOM_BASE_URL, provider) else KEY_AI_CUSTOM_BASE_URL
            prefs.getString(key, config.baseUrl) ?: config.baseUrl
        } else {
            config.baseUrl
        }
    }

    fun setAiBaseUrl(provider: String, baseUrl: String) {
        val config = getAiProviderConfig(provider)
        if (config.customEndpoint) {
            val key = if (config.isUserAdded) providerKey(KEY_AI_CUSTOM_BASE_URL, provider) else KEY_AI_CUSTOM_BASE_URL
            prefs.edit().putString(key, baseUrl).apply()
        }
    }

    fun getAiSubtitlesPerRequest(provider: String): Int {
        val templateId = getAiProviderConfig(provider).templateId
        val key = if (provider == AiProviderConfig.LOCAL) {
            KEY_LLM_SUBTITLES_PER_REQUEST
        } else {
            providerKey(KEY_AI_SUBTITLES_PER_REQUEST, provider)
        }
        return normalizeAiSubtitlesPerRequest(
            templateId,
            prefs.getInt(key, defaultAiSubtitlesPerRequest(templateId))
        )
    }

    fun setAiSubtitlesPerRequest(provider: String, count: Int) {
        val key = if (provider == AiProviderConfig.LOCAL) {
            KEY_LLM_SUBTITLES_PER_REQUEST
        } else {
            providerKey(KEY_AI_SUBTITLES_PER_REQUEST, provider)
        }
        prefs.edit().putInt(key, normalizeAiSubtitlesPerRequest(getAiProviderConfig(provider).templateId, count)).apply()
    }

    /** Zero processes all files in the queue. */
    fun getAiSubtitleConcurrentFiles(): Int =
        prefs.getInt(KEY_AI_SUBTITLE_CONCURRENT_FILES, 1).takeIf { it >= 0 } ?: 1

    fun setAiSubtitleConcurrentFiles(count: Int) {
        require(count >= 0)
        prefs.edit().putInt(KEY_AI_SUBTITLE_CONCURRENT_FILES, count).apply()
    }

    /** Export decrypted provider API keys so a backup can be restored on another install. */
    fun exportAiApiKeys(): Map<String, List<AiApiKey>> = getAiProviders()
        .mapNotNull { provider ->
            getAiApiKeys(provider.id).entries.takeIf { it.isNotEmpty() }?.let { provider.id to it }
        }
        .toMap()

    fun restoreAiApiKeys(keys: Map<String, List<AiApiKey>>) {
        keys.forEach { (provider, entries) ->
            if (getAiProviders().any { it.id == provider }) setAiApiKeyEntries(provider, entries)
        }
    }

    private fun providerKey(base: String, provider: String): String {
        return "${base}_$provider"
    }

    private fun migrateAiApiKeys() {
        getAiProviders().forEach { providerConfig ->
            val provider = providerConfig.id
            val scopedKey = providerKey(KEY_AI_API_KEY, provider)
            val credentialValue = credentialPrefs.getString(scopedKey, null)
            val legacyValue = prefs.getString(scopedKey, null)
                ?: if (provider == AiProviderConfig.SILICONFLOW) {
                    prefs.getString(KEY_AI_API_KEY, null)
                } else {
                    null
                }

            val valueToMigrate = when {
                credentialValue != null && AiApiKeyStore.needsMigration(credentialValue) -> credentialValue
                credentialValue == null -> legacyValue
                else -> null
            } ?: return@forEach

            val apiKey = AiApiKeyStore.decrypt(valueToMigrate)
            val migrated = runCatching {
                credentialPrefs.edit()
                    .putString(scopedKey, AiApiKeyStore.encrypt(apiKey))
                    .commit()
            }.getOrDefault(false)
            if (migrated) removeLegacyAiApiKey(provider)
        }
    }

    private fun clearRemovedAiContextPreferences() {
        prefs.edit().apply {
            remove(LEGACY_AI_CONTEXT_WINDOW_TOKENS)
            remove(LEGACY_AI_PUNCTUATION_CONTEXT_WINDOW_TOKENS)
            AiProviderConfig.providers.forEach { provider ->
                remove(providerKey(LEGACY_AI_CONTEXT_WINDOW_TOKENS, provider.id))
                remove(providerKey(LEGACY_AI_PUNCTUATION_CONTEXT_WINDOW_TOKENS, provider.id))
            }
        }.apply()
    }

    private fun removeLegacyAiApiKey(provider: String) {
        prefs.edit()
            .remove(providerKey(KEY_AI_API_KEY, provider))
            .apply {
                if (provider == AiProviderConfig.SILICONFLOW) remove(KEY_AI_API_KEY)
            }
            .apply()
    }

    fun registerFields(fields: SettingsSnapshotFields, providers: List<AiProviderConfig.Provider>) = with(fields) {
        val knownProvider = { id: String -> providers.any { it.id == id } }
        field(KEY_AI_CUSTOM_PROVIDERS, { CustomAiProviders.encode(providers) })
        field(KEY_AI_PROVIDER, ::getAiProvider, knownProvider)
        field(KEY_AI_TRANSLATION_PROVIDER, ::getAiTranslationProvider, knownProvider)
        field(KEY_AI_PUNCTUATION_PROVIDER, ::getAiPunctuationProvider, knownProvider)
        field(KEY_AI_TARGET_LANGUAGE, ::getAiTargetLanguage)
        field(KEY_AI_CUSTOM_PROMPT, ::getAiCustomPrompt)
        field(KEY_AI_PUNCTUATION_CUSTOM_PROMPT, ::getAiPunctuationCustomPrompt)
        field(KEY_AI_SUBTITLE_CONCURRENT_FILES, ::getAiSubtitleConcurrentFiles) { it >= 0 }
        llm.registerFields(this)
        val knownLevel = { level: String -> AiProviderConfig.ReasoningLevel.entries.any { it.name == level } }
        providers.forEach { provider ->
            val id = provider.id
            fun scoped(key: String) = if (provider.isUserAdded) providerKey(key, id) else key
            val countKey = if (id == AiProviderConfig.LOCAL) KEY_LLM_SUBTITLES_PER_REQUEST
                else providerKey(KEY_AI_SUBTITLES_PER_REQUEST, id)
            field(countKey, { getAiSubtitlesPerRequest(id) }) {
                it == normalizeAiSubtitlesPerRequest(provider.templateId, it)
            }
            if (provider.isLocal) {
                field(scoped(KEY_AI_LOCAL_TRANSLATION_THINKING), { isAiLocalTranslationThinkingEnabled(id) })
                field(scoped(KEY_AI_LOCAL_PUNCTUATION_THINKING), { isAiLocalPunctuationThinkingEnabled(id) })
            } else {
                if (provider.customEndpoint) field(scoped(KEY_AI_CUSTOM_BASE_URL), { getAiBaseUrl(id) })
                field(providerKey(KEY_AI_MODEL, id), { getAiModel(id) })
                field(providerKey(KEY_AI_PUNCTUATION_MODEL, id), { getAiPunctuationModel(id) })
                field(providerKey(KEY_AI_REASONING_LEVEL, id), { getAiReasoningLevel(id).name }, knownLevel)
                field(providerKey(KEY_AI_PUNCTUATION_REASONING_LEVEL, id), { getAiPunctuationReasoningLevel(id).name }, knownLevel)
            }
        }
        // Legacy unscoped model selection is still read for SiliconFlow.
        field(KEY_AI_MODEL, { prefs.getString(KEY_AI_MODEL, null) })
    }
}
