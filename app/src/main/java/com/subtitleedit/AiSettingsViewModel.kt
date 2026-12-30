package com.subtitleedit

import android.app.Application
import android.content.ClipData
import android.content.ClipboardManager
import android.os.PersistableBundle
import androidx.lifecycle.viewModelScope
import com.subtitleedit.chat.ChatBackendConfig
import com.subtitleedit.chat.ChatLaunchConfiguration
import com.subtitleedit.chat.ChatReasoningLevel
import com.subtitleedit.feature.ui.AiModelChooserUi
import com.subtitleedit.feature.ui.AiModelTarget
import com.subtitleedit.feature.ui.AiSettingsScreenState
import com.subtitleedit.repository.AiTranslationService
import com.subtitleedit.localllm.LocalLlmEngine
import com.subtitleedit.util.AiApiKey
import com.subtitleedit.util.AiApiKeys
import com.subtitleedit.util.AiKeyAccessSession
import com.subtitleedit.util.AiProviderConfig
import com.subtitleedit.util.SettingsManager
import kotlinx.coroutines.launch
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job

internal sealed interface AiSettingsEvent {
    /** Ask the Activity to show the biometric / device credential prompt. */
    data object Authenticate : AiSettingsEvent
    data class OpenChat(val configuration: ChatLaunchConfiguration) : AiSettingsEvent
}

internal class AiSettingsViewModel(
    application: Application
) : AppViewModel<AiSettingsScreenState, AiSettingsEvent>(
    application,
    AiSettingsScreenState.from(SettingsManager.getInstance(application))
) {
    private sealed interface SensitiveAction {
        data class Reveal(val index: Int) : SensitiveAction
        data class Copy(val index: Int) : SensitiveAction
    }

    private val settingsManager = SettingsManager.getInstance(application)
    private val aiTranslationService: AiTranslationService get() = dependencies.aiTranslationService
    private var authenticationInProgress = false
    private var pendingSensitiveAction: SensitiveAction? = null
    @Volatile private var localModelOperation = 0L
    private var localLoadJob: Job? = null
    private var lastLocalModel = localModelConfig()

    private data class LocalModelConfig(
        val path: String, val contextSize: Int, val preferGpu: Boolean, val enableMtp: Boolean, val useNpu: Boolean,
    )

    private fun localModelConfig(): LocalModelConfig {
        val gpu = settingsManager.isLlmGpuPreferred()
        return LocalModelConfig(
            settingsManager.getLlmModelPath(), settingsManager.getLlmContextSize(),
            preferGpu = gpu, enableMtp = gpu && settingsManager.isLlmMtpEnabled(),
            useNpu = settingsManager.isLlmNpuEnabled(),
        )
    }

    private val modelFetchJobs = mutableMapOf<AiModelTarget, Job>()

    /** Applies [transform] and persists the fields it changed. */
    fun updateScreenState(transform: (AiSettingsScreenState) -> AiSettingsScreenState) {
        val current = currentState
        val next = transform(current)
        persistChangedFields(current, next)
        setState { next }
    }

    /** Activity.onStop: hide the key and drop the authorization window. */
    fun onStop() {
        setState { copy(visibleApiKeyIndex = null) }
        AiKeyAccessSession.reset()
    }

    /** Check the model URI and the engine settings, even if the displayed filename is unchanged. */
    fun onResume() {
        val config = localModelConfig()
        if (lastLocalModel != config) {
            localLoadJob?.cancel()
            lastLocalModel = config
            setState {
                copy(
                    localModelName = settingsManager.getLlmModelDisplayName(),
                    localModelLoaded = false, localModelLoading = false, localModelLoadProgress = null,
                    localModelMemoryBytes = 0L, localModelStatus = ""
                )
            }
        }
        if (currentState.localModelLoading) return
        val operation = ++localModelOperation
        viewModelScope.launch(Dispatchers.IO) {
            val backend = LocalLlmEngine.loadedBackend(
                app, config.path, config.contextSize, config.preferGpu, config.enableMtp, config.useNpu,
            )
            val loaded = backend.isNotEmpty()
            val memory = if (loaded) LocalLlmEngine.memoryBytes(app) else 0L
            if (operation != localModelOperation) return@launch
            if (!loaded) LocalLlmEngine.unload()
            if (operation != localModelOperation) return@launch
            setState {
                copy(
                    localModelLoaded = loaded,
                    localModelLoadProgress = if (loaded) 100 else null,
                    localModelMemoryBytes = memory,
                    localModelStatus = backend
                )
            }
        }
    }

    fun loadLocalModel() {
        val config = localModelConfig()
        if (config.path.isBlank()) {
            toast(R.string.ai_local_model_required)
            return
        }
        if (currentState.localModelLoading) return
        lastLocalModel = config
        val operation = ++localModelOperation
        setState {
            copy(
                localModelLoading = true,
                localModelLoaded = false,
                localModelLoadProgress = 0,
                localModelMemoryBytes = 0L,
                localModelStatus = ""
            )
        }
        localLoadJob = viewModelScope.launch(Dispatchers.IO) {
            val result = try {
                LocalLlmEngine.load(
                    app, config.path, config.contextSize, config.preferGpu, config.enableMtp, config.useNpu,
                ) { progress ->
                    if (operation != localModelOperation) return@load
                    setState {
                        copy(
                            localModelLoading = true,
                            localModelLoadProgress = (progress * 100f).toInt().coerceIn(0, 100)
                        )
                    }
                }
            } catch (error: CancellationException) {
                throw error
            } catch (error: Throwable) {
                LocalLlmEngine.LoadResult(false, error = error.message ?: "无法加载本地模型")
            }
            if (operation != localModelOperation) return@launch
            if (result.loaded) {
                setState {
                    copy(
                        localModelLoading = false,
                        localModelLoaded = true,
                        localModelLoadProgress = 100,
                        localModelMemoryBytes = result.memoryBytes,
                        localModelStatus = result.backend
                    )
                }
            } else {
                setState {
                    copy(
                        localModelLoading = false,
                        localModelLoaded = false,
                        localModelLoadProgress = null,
                        localModelMemoryBytes = 0L,
                        localModelStatus = result.error
                    )
                }
                if (result.error.isNotBlank()) toast(result.error)
            }
        }
    }

    fun unloadLocalModel() {
        if (!currentState.localModelLoaded && !currentState.localModelLoading) return
        val operation = ++localModelOperation
        localLoadJob?.cancel()
        viewModelScope.launch(Dispatchers.IO) {
            LocalLlmEngine.unload()
            if (operation != localModelOperation) return@launch
            setState {
                copy(
                    localModelLoading = false,
                    localModelLoaded = false,
                    localModelLoadProgress = null,
                    localModelMemoryBytes = 0L,
                    localModelStatus = ""
                )
            }
        }
    }

    private fun persistChangedFields(current: AiSettingsScreenState, next: AiSettingsScreenState) {
        if (current.subtitlesPerRequest != next.subtitlesPerRequest) {
            settingsManager.setAiSubtitlesPerRequest(current.provider, next.subtitlesPerRequest)
        }
        if (current.provider == next.provider && current.baseUrl != next.baseUrl) {
            settingsManager.setAiBaseUrl(current.provider, next.baseUrl.trim())
        }

        if (current.translationProvider == next.translationProvider) {
            val provider = current.translationProvider
            if (current.translationModel != next.translationModel) {
                settingsManager.setAiModel(provider, next.translationModel.trim())
            }
            if (current.targetLanguage != next.targetLanguage) {
                settingsManager.setAiTargetLanguage(next.targetLanguage.trim())
            }
            if (current.translationReasoning != next.translationReasoning) {
                settingsManager.setAiReasoningLevel(next.translationReasoning, provider)
            }
            if (current.translationPrompt != next.translationPrompt) {
                settingsManager.setAiCustomPrompt(next.translationPrompt)
            }
            if (current.translationLocalThinkingEnabled != next.translationLocalThinkingEnabled) {
                settingsManager.setAiLocalTranslationThinkingEnabled(next.translationLocalThinkingEnabled, provider)
            }
        }

        if (current.punctuationProvider == next.punctuationProvider) {
            val provider = current.punctuationProvider
            if (current.punctuationModel != next.punctuationModel) {
                settingsManager.setAiPunctuationModel(provider, next.punctuationModel.trim())
            }
            if (current.punctuationReasoning != next.punctuationReasoning) {
                settingsManager.setAiPunctuationReasoningLevel(next.punctuationReasoning, provider)
            }
            if (current.punctuationPrompt != next.punctuationPrompt) {
                settingsManager.setAiPunctuationCustomPrompt(next.punctuationPrompt)
            }
            if (current.punctuationLocalThinkingEnabled != next.punctuationLocalThinkingEnabled) {
                settingsManager.setAiLocalPunctuationThinkingEnabled(next.punctuationLocalThinkingEnabled, provider)
            }
        }
    }

    fun addProvider(name: String, templateId: String): String? {
        val provider = try {
            settingsManager.addAiProvider(name, templateId)
        } catch (error: IllegalArgumentException) {
            return error.message
        }
        setState { copy(providers = settingsManager.getAiProviders()) }
        selectProvider(provider.id)
        return null
    }

    fun deleteProvider(provider: String) {
        if (!settingsManager.removeAiProvider(provider)) return
        modelFetchJobs.values.forEach { it.cancel() }
        modelFetchJobs.clear()
        pendingSensitiveAction = null
        val refreshed = AiSettingsScreenState.from(settingsManager)
        setState {
            refreshed.copy(
                localModelLoaded = localModelLoaded,
                localModelLoading = localModelLoading,
                localModelLoadProgress = localModelLoadProgress,
                localModelMemoryBytes = localModelMemoryBytes,
                localModelStatus = localModelStatus
            )
        }
    }

    fun selectProvider(provider: String) {
        val current = currentState
        if (provider == current.provider) return
        pendingSensitiveAction = null
        settingsManager.setAiBaseUrl(current.provider, current.baseUrl.trim())
        settingsManager.setAiProvider(provider)
        setState {
            current.copy(
                provider = provider,
                apiKeyCount = settingsManager.getAiApiKeys(provider).values.size,
                apiKeyDraft = null,
                subtitlesPerRequest = settingsManager.getAiSubtitlesPerRequest(provider),
                baseUrl = if (settingsManager.getAiProviderConfig(provider).customEndpoint) {
                    settingsManager.getAiBaseUrl(provider)
                } else {
                    ""
                },
                visibleApiKeyIndex = null
            )
        }
    }

    fun selectTranslationProvider(provider: String) {
        val current = currentState
        if (provider == current.translationProvider) return
        persistDedicatedFields(current)
        settingsManager.setAiTranslationProvider(provider)
        setState {
            current.copy(
                translationProvider = provider,
                translationModel = settingsManager.getAiModel(provider),
                translationReasoning = settingsManager.getAiReasoningLevel(provider),
                translationLocalThinkingEnabled = settingsManager.isAiLocalTranslationThinkingEnabled(provider),
                targetLanguage = settingsManager.getAiTargetLanguage(),
                translationPrompt = settingsManager.getAiCustomPrompt(),
                modelChooser = null
            )
        }
    }

    fun selectPunctuationProvider(provider: String) {
        val current = currentState
        if (provider == current.punctuationProvider) return
        persistDedicatedFields(current)
        settingsManager.setAiPunctuationProvider(provider)
        setState {
            current.copy(
                punctuationProvider = provider,
                punctuationModel = settingsManager.getAiPunctuationModel(provider),
                punctuationReasoning = settingsManager.getAiPunctuationReasoningLevel(provider),
                punctuationLocalThinkingEnabled = settingsManager.isAiLocalPunctuationThinkingEnabled(provider),
                punctuationPrompt = settingsManager.getAiPunctuationCustomPrompt(),
                modelChooser = null
            )
        }
    }

    private fun persistDedicatedFields(state: AiSettingsScreenState) {
        val translationProvider = state.translationProvider
        if (settingsManager.getAiProviderConfig(translationProvider).models.isEmpty()) {
            settingsManager.setAiModel(translationProvider, state.translationModel.trim())
        }
        settingsManager.setAiTargetLanguage(state.targetLanguage.trim())
        settingsManager.setAiReasoningLevel(state.translationReasoning, translationProvider)
        settingsManager.setAiLocalTranslationThinkingEnabled(state.translationLocalThinkingEnabled, translationProvider)
        settingsManager.setAiCustomPrompt(state.translationPrompt)

        val punctuationProvider = state.punctuationProvider
        if (settingsManager.getAiProviderConfig(punctuationProvider).models.isEmpty()) {
            settingsManager.setAiPunctuationModel(punctuationProvider, state.punctuationModel.trim())
        }
        settingsManager.setAiPunctuationReasoningLevel(state.punctuationReasoning, punctuationProvider)
        settingsManager.setAiLocalPunctuationThinkingEnabled(state.punctuationLocalThinkingEnabled, punctuationProvider)
        settingsManager.setAiPunctuationCustomPrompt(state.punctuationPrompt)
    }

    fun fetchModels(target: AiModelTarget) {
        val state = currentState
        val provider = when (target) {
            AiModelTarget.TRANSLATION -> state.translationProvider
            AiModelTarget.PUNCTUATION -> state.punctuationProvider
        }
        if (!settingsManager.getAiProviderConfig(provider).supportsModelFetch) return

        val baseUrl = settingsManager.getAiBaseUrl(provider)
        if (baseUrl.isBlank()) {
            toast(R.string.ai_base_url_required)
            return
        }

        updateScreenState {
            when (target) {
                AiModelTarget.TRANSLATION -> it.copy(fetchingTranslationModels = true)
                AiModelTarget.PUNCTUATION -> it.copy(fetchingPunctuationModels = true)
            }
        }
        modelFetchJobs[target]?.cancel()
        modelFetchJobs[target] = viewModelScope.launch {
            try {
                val models = aiTranslationService.fetchModels(baseUrl, settingsManager.getAiApiKeys(provider))
                if (settingsManager.getAiProviders().none { it.id == provider }) return@launch
                if (models.isEmpty()) {
                    toast(R.string.ai_models_empty)
                } else {
                    updateScreenState {
                        it.copy(modelChooser = AiModelChooserUi(provider, target, models))
                    }
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                toast(error.message ?: string(R.string.ai_models_fetch_failed))
            } finally {
                updateScreenState {
                    when (target) {
                        AiModelTarget.TRANSLATION -> it.copy(fetchingTranslationModels = false)
                        AiModelTarget.PUNCTUATION -> it.copy(fetchingPunctuationModels = false)
                    }
                }
            }
        }
    }

    fun chooseModel(model: String) {
        val chooser = currentState.modelChooser ?: return
        if (settingsManager.getAiProviders().none { it.id == chooser.provider }) {
            dismissModelChooser()
            return
        }
        when (chooser.target) {
            AiModelTarget.TRANSLATION -> {
                settingsManager.setAiModel(chooser.provider, model)
                updateScreenState {
                    it.copy(
                        modelChooser = null,
                        translationModel = if (it.translationProvider == chooser.provider) model else it.translationModel
                    )
                }
            }
            AiModelTarget.PUNCTUATION -> {
                settingsManager.setAiPunctuationModel(chooser.provider, model)
                updateScreenState {
                    it.copy(
                        modelChooser = null,
                        punctuationModel = if (it.punctuationProvider == chooser.provider) model else it.punctuationModel
                    )
                }
            }
        }
    }

    fun dismissModelChooser() = updateScreenState { it.copy(modelChooser = null) }

    fun openApiKeys() {
        val keys = settingsManager.getAiApiKeys(currentState.provider).entries
        setState { copy(apiKeyDraft = keys.ifEmpty { listOf(AiApiKey("")) }, visibleApiKeyIndex = null) }
    }

    fun dismissApiKeys() {
        pendingSensitiveAction = null
        setState { copy(apiKeyDraft = null, visibleApiKeyIndex = null) }
    }

    fun saveApiKeys() {
        val state = currentState
        val keys = AiApiKeys.normalize(state.apiKeyDraft ?: return)
        if (keys != settingsManager.getAiApiKeys(state.provider).entries) {
            settingsManager.setAiApiKeyEntries(state.provider, keys)
        }
        pendingSensitiveAction = null
        setState { copy(apiKeyCount = keys.size, apiKeyDraft = null, visibleApiKeyIndex = null) }
    }

    fun revealApiKey(index: Int) = requestSensitiveAccess(SensitiveAction.Reveal(index))

    fun requestCopyApiKey(index: Int) {
        if (currentState.apiKeyDraft?.getOrNull(index)?.key.isNullOrBlank()) {
            toast(R.string.ai_api_key_empty)
            return
        }
        requestSensitiveAccess(SensitiveAction.Copy(index))
    }

    private fun copyApiKey(index: Int) {
        val apiKey = currentState.apiKeyDraft?.getOrNull(index)?.key?.trim() ?: return
        if (apiKey.isEmpty()) {
            toast(R.string.ai_api_key_empty)
            return
        }
        val clip = ClipData.newPlainText("API Key", apiKey).apply {
            description.extras = PersistableBundle().apply {
                putBoolean("android.content.extra.IS_SENSITIVE", true)
            }
        }
        app.getSystemService(ClipboardManager::class.java).setPrimaryClip(clip)
        toast(R.string.ai_api_key_copied)
    }

    private fun runSensitiveAction(action: SensitiveAction) = when (action) {
        is SensitiveAction.Reveal -> setState { copy(visibleApiKeyIndex = action.index) }
        is SensitiveAction.Copy -> copyApiKey(action.index)
    }

    private fun requestSensitiveAccess(action: SensitiveAction) {
        if (AiKeyAccessSession.isAuthorized) {
            runSensitiveAction(action)
            return
        }
        if (authenticationInProgress) return

        authenticationInProgress = true
        pendingSensitiveAction = action
        sendEvent(AiSettingsEvent.Authenticate)
    }

    fun onAuthenticationSucceeded() {
        authenticationInProgress = false
        AiKeyAccessSession.authorize()
        pendingSensitiveAction.also { pendingSensitiveAction = null }?.let(::runSensitiveAction)
    }

    /** [message] is shown when non-null (user cancellations pass null). */
    fun onAuthenticationError(message: CharSequence?) {
        authenticationInProgress = false
        pendingSensitiveAction = null
        if (message != null) {
            toast(string(R.string.ai_settings_error_with_detail, string(R.string.ai_api_key_auth_error), message))
        }
    }

    /** The prompt could not be shown at all. */
    fun onAuthenticationUnavailable(error: Throwable) {
        authenticationInProgress = false
        pendingSensitiveAction = null
        toast(error.message?.takeIf { it.isNotBlank() } ?: string(R.string.ai_api_key_auth_error))
    }

    fun openAiChat() {
        val state = currentState
        settingsManager.setAiBaseUrl(state.provider, state.baseUrl.trim())
        persistDedicatedFields(state)

        val chatProvider = settingsManager.getAiTranslationProvider()
        val config = settingsManager.getAiProviderConfig(chatProvider)
        val apiKeys = settingsManager.getAiApiKeys(chatProvider)
        if (!config.isLocal && apiKeys.values.isEmpty()) {
            toast(R.string.ai_api_key_empty)
            return
        }
        val baseUrl = settingsManager.getAiBaseUrl(chatProvider)
        if (!config.isLocal && baseUrl.isBlank()) {
            toast(R.string.ai_base_url_required)
            return
        }
        val model = settingsManager.getAiModel(chatProvider)
        if (config.isLocal && settingsManager.getLlmModelPath().isBlank()) {
            toast(R.string.ai_local_model_required)
            return
        }
        if (config.isLocal && !currentState.localModelLoaded) {
            toast(R.string.ai_local_model_not_loaded)
            return
        }
        if (!config.isLocal && model.isBlank()) {
            toast(R.string.ai_model_name_required)
            return
        }
        sendEvent(
            AiSettingsEvent.OpenChat(
                ChatLaunchConfiguration(
                    providerName = config.displayName,
                    backendConfig = ChatBackendConfig(
                        // Dispatch by template while credentials remain scoped to chatProvider.
                        providerId = config.templateId,
                        apiKeys = apiKeys,
                        model = model,
                        baseUrl = baseUrl,
                        reasoningLevel = ChatReasoningLevel.valueOf(
                            settingsManager.getAiReasoningLevel(chatProvider).name
                        ),
                        modelSupportsReasoning = AiProviderConfig
                            .modelCapabilities(config.templateId, model)
                            .reasoning,
                        thinkingEnabled = if (config.isLocal) {
                            settingsManager.isAiLocalTranslationThinkingEnabled()
                        } else {
                            settingsManager.getAiReasoningLevel(chatProvider) != AiProviderConfig.ReasoningLevel.OFF
                        },
                        localModelPath = if (config.isLocal) {
                            settingsManager.getLlmModelPath()
                        } else {
                            ""
                        },
                        localPreferGpu = settingsManager.isLlmGpuPreferred(),
                        localUseNpu = settingsManager.isLlmNpuEnabled(),
                        localMtpEnabled = settingsManager.isLlmMtpEnabled(),
                        localAutoCompact = settingsManager.isLlmAutoCompactEnabled(),
                        localContextSize = settingsManager.getLlmContextSize(),
                        localThinkingBudget = settingsManager.getLlmThinkingBudget(),
                        localTemperature = settingsManager.getLlmTemperature(),
                        localTopK = settingsManager.getLlmTopK(),
                        localTopP = settingsManager.getLlmTopP(),
                        localRepetitionPenalty = settingsManager.getLlmRepetitionPenalty()
                    )
                )
            )
        )
    }
}
