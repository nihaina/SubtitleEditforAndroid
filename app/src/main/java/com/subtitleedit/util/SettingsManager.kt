package com.subtitleedit.util

import android.content.Context
import android.content.SharedPreferences
import com.subtitleedit.model.FileBrowserViewMode
import com.subtitleedit.model.FileSortDirection
import com.subtitleedit.model.FileSortField
import com.subtitleedit.translation.PageTranslationOptions
import com.subtitleedit.util.settings.AiSettings
import com.subtitleedit.util.settings.AsrModelSettings
import com.subtitleedit.util.settings.DemixSettings
import com.subtitleedit.util.settings.EditorSettings
import com.subtitleedit.util.settings.FileSettings
import com.subtitleedit.util.settings.GeneralSettings
import com.subtitleedit.util.settings.LocalLlmSettings
import com.subtitleedit.util.settings.SettingsSnapshots
import com.subtitleedit.util.settings.SpeechTimelineSettings
import com.subtitleedit.util.settings.VadSettings
import java.io.File
import java.nio.charset.Charset

/** 统一的设置入口。持久化键、默认值和备份校验由各功能模块维护。 */
class SettingsManager private constructor(context: Context) {
    private val prefs: SharedPreferences = context.getSharedPreferences(
        PREFS_NAME, Context.MODE_PRIVATE
    )
    private val credentialPrefs: SharedPreferences = context.getSharedPreferences(
        CREDENTIAL_PREFS_NAME, Context.MODE_PRIVATE
    )
    private val general = GeneralSettings(prefs)
    private val editor = EditorSettings(prefs)
    private val files = FileSettings(prefs)
    private val demix = DemixSettings(prefs)
    private val llm = LocalLlmSettings(prefs, context.applicationContext)
    private val ai = AiSettings(prefs, credentialPrefs, llm)
    private val asr = AsrModelSettings(prefs)
    private val vad = VadSettings(prefs)
    private val timeline = SpeechTimelineSettings(prefs)
    private val snapshots = SettingsSnapshots(prefs, general, editor, files, demix, llm, ai, asr, vad, timeline)

    init {
        asr.migrateAsrPaths()
        files.applySoftwareDirectory()
    }

    companion object {
        /** Value persisted when the user asks the editor to detect text encoding. */
        const val AUTO_ENCODING = "auto"
        private const val PREFS_NAME = "subtitle_edit_settings"
        private const val CREDENTIAL_PREFS_NAME = "subtitle_edit_credentials"
        private const val KEY_PAGE_TRANSLATION_BAIDU_APP_ID = "page_translation_baidu_app_id"
        private const val KEY_PAGE_TRANSLATION_BAIDU_SECRET_KEY = "page_translation_baidu_secret_key"

        const val THEME_LIGHT = "light"
        const val THEME_DARK = "dark"
        const val THEME_SYSTEM = "system"

        const val ASR_MODEL_SENSEVOICE = "sensevoice"
        const val ASR_MODEL_HAAS = "haas"
        internal const val HAAS_MAX_SEGMENT_SECONDS = 30
        const val ASR_MODEL_PARAKEET_TDT = "parakeet_tdt"
        const val ASR_MODEL_PARAKEET_CTC_JA = "parakeet_ctc_ja"
        const val ASR_MODEL_QWEN3_ASR = "qwen3_asr"
        const val ASR_MODEL_FUNASR_NANO = "funasr_nano"
        internal val FIXED_SEGMENT_SECONDS_RANGE = 1..30

        const val SENSEVOICE_PROVIDER_CPU = "cpu"
        const val SENSEVOICE_PROVIDER_NPU = "npu"

        const val SECONDARY_VAD_MODE_NONE = "none"
        const val SECONDARY_VAD_MODE_UNCOVERED = "uncovered"
        const val SECONDARY_VAD_MODE_WITHIN_SEGMENTS = "within_segments"

        val ASR_MODEL_TYPES = setOf(
            ASR_MODEL_SENSEVOICE,
            ASR_MODEL_HAAS,
            ASR_MODEL_PARAKEET_TDT,
            ASR_MODEL_PARAKEET_CTC_JA,
            ASR_MODEL_QWEN3_ASR,
            ASR_MODEL_FUNASR_NANO
        )

        val TRANSCRIPTION_LANGUAGE_OPTIONS by lazy { AsrLanguageCatalog.allOptions.map(AsrLanguageOption::label) }

        val TRANSCRIPTION_LANGUAGE_IDS by lazy { AsrLanguageCatalog.allOptions.map(AsrLanguageOption::id) }

        const val DEMIX_MODEL_GENERAL = "general"
        const val DEMIX_MODEL_FT = "ft"

        const val TTS_LANGUAGE_SYSTEM = "system"
        const val TTS_LANGUAGE_CHINESE = "zh-CN"
        const val TTS_LANGUAGE_JAPANESE = "ja-JP"
        const val TTS_LANGUAGE_ENGLISH = "en-US"
        const val TTS_LANGUAGE_AUTO = "auto"

        @Volatile private var instance: SettingsManager? = null

        fun getInstance(context: Context): SettingsManager {
            return instance ?: synchronized(this) {
                instance ?: SettingsManager(context.applicationContext).also { instance = it }
            }
        }
    }

    // 备份、还原与重置
    internal val modelPathGroups get() = snapshots.modelPathGroups
    fun exportSettingsSnapshot() = snapshots.exportSettingsSnapshot()
    fun restoreSettingsSnapshot(values: Map<String, Any?>, onSkip: (String, RestoreSkipReason) -> Unit = { _, _ -> }) =
        snapshots.restoreSettingsSnapshot(values, onSkip)
    internal fun resetToDefaults() = snapshots.resetToDefaults()

    // 通用、朗读与页面翻译
    fun getDefaultEncoding() = general.getDefaultEncoding()
    fun setDefaultEncoding(charset: Charset) = general.setDefaultEncoding(charset)
    fun isDefaultEncodingAutomatic() = general.isDefaultEncodingAutomatic()
    fun setDefaultEncodingAutomatic() = general.setDefaultEncodingAutomatic()
    fun getDefaultEncodingOrNull() = general.getDefaultEncodingOrNull()
    fun getConfiguredEncoding() = general.getConfiguredEncoding()
    fun getThemeMode() = general.getThemeMode()
    fun setThemeMode(mode: String) = general.setThemeMode(mode)
    fun shouldCheckUpdatesOnStartup() = general.shouldCheckUpdatesOnStartup()
    fun setCheckUpdatesOnStartup(enabled: Boolean) = general.setCheckUpdatesOnStartup(enabled)
    fun getTtsEngine() = general.getTtsEngine()
    fun setTtsEngine(packageName: String) = general.setTtsEngine(packageName)
    fun getTtsLanguage() = general.getTtsLanguage()
    fun setTtsLanguage(language: String) = general.setTtsLanguage(language)
    internal fun getPageTranslationOptions() = general.getPageTranslationOptions()
    internal fun setPageTranslationOptions(options: PageTranslationOptions) =
        general.setPageTranslationOptions(options)
    internal fun getPageTranslationBaiduAppId(): String =
        credentialPrefs.getString(KEY_PAGE_TRANSLATION_BAIDU_APP_ID, "").orEmpty()
    internal fun getPageTranslationBaiduSecretKey(): String =
        credentialPrefs.getString(KEY_PAGE_TRANSLATION_BAIDU_SECRET_KEY, "").orEmpty()
    internal fun setPageTranslationBaiduCredentials(appId: String, secretKey: String) {
        credentialPrefs.edit()
            .putString(KEY_PAGE_TRANSLATION_BAIDU_APP_ID, appId.trim())
            .putString(KEY_PAGE_TRANSLATION_BAIDU_SECRET_KEY, secretKey.trim())
            .apply()
    }

    // 编辑器与播放
    internal var editorGeneral by editor::general
    internal var editorWaveform by editor::waveform
    internal var editorAppearance by editor::appearance

    fun isLoopSelectedSubtitleEnabled() = editor.isLoopSelectedSubtitleEnabled()
    fun setLoopSelectedSubtitleEnabled(enabled: Boolean) = editor.setLoopSelectedSubtitleEnabled(enabled)
    fun isSelectPlayingSubtitleEnabled() = editor.isSelectPlayingSubtitleEnabled()
    fun setSelectPlayingSubtitleEnabled(enabled: Boolean) = editor.setSelectPlayingSubtitleEnabled(enabled)
    fun isHardwareDecodingEnabled() = editor.isHardwareDecodingEnabled()
    fun setHardwareDecodingEnabled(enabled: Boolean) = editor.setHardwareDecodingEnabled(enabled)
    internal val hardwareDecodingChanges get() = editor.hardwareDecodingChanges
    fun getSubtitleColor() = editor.getSubtitleColor()
    fun getRecentSubtitleColors() = editor.getRecentSubtitleColors()
    fun rememberSubtitleColor(color: Int) = editor.rememberSubtitleColor(color)

    // 文件浏览、工作目录与输出
    fun getSoftwareDirectory() = files.getSoftwareDirectory()
    fun getModelDirectory() = files.getModelDirectory()
    fun getSoftwareDirectoryPath() = files.getSoftwareDirectoryPath()
    fun getModelDirectoryPath() = files.getModelDirectoryPath()
    fun setModelDirectory(path: String) = files.setModelDirectory(path)
    fun setSoftwareDirectory(path: String) = files.setSoftwareDirectory(path)
    fun resetModelDirectory() = files.resetModelDirectory()
    fun resetSoftwareDirectory() = files.resetSoftwareDirectory()
    fun rewriteModelDirectoryPaths(oldDirectory: File, newDirectory: File) =
        files.rewriteModelDirectoryPaths(oldDirectory, newDirectory)
    fun clearPersistedOutputDirectories() = files.clearPersistedOutputDirectories()
    fun isOutputDirectoryPersistenceEnabled() = files.isOutputDirectoryPersistenceEnabled()
    fun setOutputDirectoryPersistenceEnabled(enabled: Boolean) = files.setOutputDirectoryPersistenceEnabled(enabled)
    fun getPersistedOutputDirectory(tool: String) = files.getPersistedOutputDirectory(tool)
    fun setPersistedOutputDirectory(tool: String, uri: String) = files.setPersistedOutputDirectory(tool, uri)
    fun isSaveToSourceDirectoryEnabled(tool: String) = files.isSaveToSourceDirectoryEnabled(tool)
    fun setSaveToSourceDirectoryEnabled(tool: String, enabled: Boolean) =
        files.setSaveToSourceDirectoryEnabled(tool, enabled)
    fun isShowAllFileTypesEnabled() = files.isShowAllFileTypesEnabled()
    fun setShowAllFileTypesEnabled(enabled: Boolean) = files.setShowAllFileTypesEnabled(enabled)
    fun isShowHiddenFilesEnabled() = files.isShowHiddenFilesEnabled()
    fun setShowHiddenFilesEnabled(enabled: Boolean) = files.setShowHiddenFilesEnabled(enabled)
    fun isShowFullFileNamesEnabled() = files.isShowFullFileNamesEnabled()
    fun setShowFullFileNamesEnabled(enabled: Boolean) = files.setShowFullFileNamesEnabled(enabled)
    fun getFileSortField() = files.getFileSortField()
    fun setFileSortField(field: FileSortField) = files.setFileSortField(field)
    fun getFileSortDirection() = files.getFileSortDirection()
    fun setFileSortDirection(direction: FileSortDirection) = files.setFileSortDirection(direction)
    fun getFileViewMode() = files.getFileViewMode()
    fun setFileViewMode(mode: FileBrowserViewMode) = files.setFileViewMode(mode)
    internal fun getBatchRenameHistory() = files.getBatchRenameHistory()
    internal fun recordBatchRenameHistory(options: BatchRename.Options) = files.recordBatchRenameHistory(options)
    internal fun removeBatchRenameHistory(id: String) = files.removeBatchRenameHistory(id)

    // 人声分离
    fun getDemixModelUri(stem: String) = demix.getDemixModelUri(stem)
    fun setDemixModelUri(stem: String, uri: String) = demix.setDemixModelUri(stem, uri)
    fun selectDownloadedDemixModel(uri: String) = demix.selectDownloadedDemixModel(uri)
    fun getDemixModelType() = demix.getDemixModelType()
    fun setDemixModelType(type: String) = demix.setDemixModelType(type)
    fun isDemixOrtGraphOptimizationEnabled() = demix.isDemixOrtGraphOptimizationEnabled()
    fun setDemixOrtGraphOptimizationEnabled(enabled: Boolean) = demix.setDemixOrtGraphOptimizationEnabled(enabled)
    fun isDemixOrtCpuArenaEnabled() = demix.isDemixOrtCpuArenaEnabled()
    fun setDemixOrtCpuArenaEnabled(enabled: Boolean) = demix.setDemixOrtCpuArenaEnabled(enabled)
    fun getDemixOrtIntraOpThreads() = demix.getDemixOrtIntraOpThreads()
    fun setDemixOrtIntraOpThreads(threadCount: Int) = demix.setDemixOrtIntraOpThreads(threadCount)
    fun isDemixOrtChunkParallelEnabled() = demix.isDemixOrtChunkParallelEnabled()
    fun setDemixOrtChunkParallelEnabled(enabled: Boolean) = demix.setDemixOrtChunkParallelEnabled(enabled)

    // 本地语言模型
    fun isLlmNpuEnabled() = llm.isLlmNpuEnabled()
    fun setLlmNpuEnabled(enabled: Boolean) = llm.setLlmNpuEnabled(enabled)
    fun getLlmModelPath(npu: Boolean = isLlmNpuEnabled()) = llm.getLlmModelPath(npu)
    fun getLlmModelDisplayName() = llm.getLlmModelDisplayName()
    fun setLlmModelPath(path: String, npu: Boolean = isLlmNpuEnabled(), optionId: String? = null) =
        llm.setLlmModelPath(path, npu, optionId)
    fun clearLlmModelPath(npu: Boolean = isLlmNpuEnabled()) = llm.clearLlmModelPath(npu)
    fun resetLlmGenerationSettings() = llm.resetGenerationSettings()
    fun isLlmGpuPreferred() = llm.isLlmGpuPreferred()
    fun setLlmGpuPreferred(enabled: Boolean) = llm.setLlmGpuPreferred(enabled)
    fun isLlmMtpEnabled() = llm.isLlmMtpEnabled()
    fun setLlmMtpEnabled(enabled: Boolean) = llm.setLlmMtpEnabled(enabled)
    fun isLlmAutoCompactEnabled() = llm.isLlmAutoCompactEnabled()
    fun setLlmAutoCompactEnabled(enabled: Boolean) = llm.setLlmAutoCompactEnabled(enabled)
    fun getLlmContextSize() = llm.getLlmContextSize()
    fun getLlmMaxContextSize() = llm.getLlmMaxContextSize()
    fun setLlmContextSize(size: Int) = llm.setLlmContextSize(size)
    fun getLlmThinkingBudget() = llm.getLlmThinkingBudget()
    fun setLlmThinkingBudget(tokens: Int) = llm.setLlmThinkingBudget(tokens)
    fun getLlmTemperature() = llm.getLlmTemperature()
    fun setLlmTemperature(value: Float) = llm.setLlmTemperature(value)
    fun getLlmTopK() = llm.getLlmTopK()
    fun setLlmTopK(value: Int) = llm.setLlmTopK(value)
    fun getLlmTopP() = llm.getLlmTopP()
    fun setLlmTopP(value: Float) = llm.setLlmTopP(value)
    fun getLlmRepetitionPenalty() = llm.getLlmRepetitionPenalty()
    fun setLlmRepetitionPenalty(value: Float) = llm.setLlmRepetitionPenalty(value)

    // AI 平台、翻译与批处理
    fun getAiProviders() = ai.getAiProviders()
    fun getAiProviderConfig(provider: String) = ai.getAiProviderConfig(provider)
    fun isLocalAiProvider(provider: String) = ai.isLocalAiProvider(provider)
    fun addAiProvider(name: String, templateId: String) = ai.addAiProvider(name, templateId)
    fun removeAiProvider(provider: String) = ai.removeAiProvider(provider)
    fun getAiProvider() = ai.getAiProvider()
    fun setAiProvider(provider: String) = ai.setAiProvider(provider)
    fun getAiTranslationProvider() = ai.getAiTranslationProvider()
    fun setAiTranslationProvider(provider: String) = ai.setAiTranslationProvider(provider)
    fun getAiPunctuationProvider() = ai.getAiPunctuationProvider()
    fun setAiPunctuationProvider(provider: String) = ai.setAiPunctuationProvider(provider)
    fun getAiApiKey() = ai.getAiApiKey()
    fun setAiApiKey(apiKey: String) = ai.setAiApiKey(apiKey)
    fun getAiApiKey(provider: String) = ai.getAiApiKey(provider)
    fun setAiApiKey(provider: String, apiKey: String) = ai.setAiApiKey(provider, apiKey)
    fun getAiApiKeys(provider: String) = ai.getAiApiKeys(provider)
    fun setAiApiKeys(provider: String, keys: List<String>) = ai.setAiApiKeys(provider, keys)
    fun setAiApiKeyEntries(provider: String, keys: List<AiApiKey>) = ai.setAiApiKeyEntries(provider, keys)
    fun getAiModel() = ai.getAiModel()
    fun setAiModel(model: String) = ai.setAiModel(model)
    fun getAiModel(provider: String) = ai.getAiModel(provider)
    fun setAiModel(provider: String, model: String) = ai.setAiModel(provider, model)
    fun getAiTargetLanguage() = ai.getAiTargetLanguage()
    fun setAiTargetLanguage(language: String) = ai.setAiTargetLanguage(language)
    fun getAiCustomPrompt() = ai.getAiCustomPrompt()
    fun setAiCustomPrompt(prompt: String) = ai.setAiCustomPrompt(prompt)
    fun getAiPunctuationCustomPrompt() = ai.getAiPunctuationCustomPrompt()
    fun setAiPunctuationCustomPrompt(prompt: String) = ai.setAiPunctuationCustomPrompt(prompt)
    fun isAiLocalTranslationThinkingEnabled(provider: String = getAiTranslationProvider()) =
        ai.isAiLocalTranslationThinkingEnabled(provider)
    fun setAiLocalTranslationThinkingEnabled(enabled: Boolean, provider: String = getAiTranslationProvider()) =
        ai.setAiLocalTranslationThinkingEnabled(enabled, provider)
    fun isAiLocalPunctuationThinkingEnabled(provider: String = getAiPunctuationProvider()) =
        ai.isAiLocalPunctuationThinkingEnabled(provider)
    fun setAiLocalPunctuationThinkingEnabled(enabled: Boolean, provider: String = getAiPunctuationProvider()) =
        ai.setAiLocalPunctuationThinkingEnabled(enabled, provider)
    fun getAiReasoningLevel(provider: String = getAiProvider()) = ai.getAiReasoningLevel(provider)
    fun setAiReasoningLevel(level: AiProviderConfig.ReasoningLevel, provider: String = getAiProvider()) =
        ai.setAiReasoningLevel(level, provider)
    fun getAiPunctuationModel(provider: String = getAiPunctuationProvider()) = ai.getAiPunctuationModel(provider)
    fun setAiPunctuationModel(provider: String, model: String) = ai.setAiPunctuationModel(provider, model)
    fun getAiPunctuationReasoningLevel(provider: String = getAiPunctuationProvider()) =
        ai.getAiPunctuationReasoningLevel(provider)
    fun setAiPunctuationReasoningLevel(
        level: AiProviderConfig.ReasoningLevel,
        provider: String = getAiPunctuationProvider(),
    ) = ai.setAiPunctuationReasoningLevel(level, provider)
    fun getAiBaseUrl(provider: String = getAiProvider()) = ai.getAiBaseUrl(provider)
    fun setAiBaseUrl(provider: String, baseUrl: String) = ai.setAiBaseUrl(provider, baseUrl)
    fun getAiSubtitlesPerRequest(provider: String) = ai.getAiSubtitlesPerRequest(provider)
    fun setAiSubtitlesPerRequest(provider: String, count: Int) = ai.setAiSubtitlesPerRequest(provider, count)
    fun getAiSubtitleConcurrentFiles() = ai.getAiSubtitleConcurrentFiles()
    fun setAiSubtitleConcurrentFiles(count: Int) = ai.setAiSubtitleConcurrentFiles(count)
    fun exportAiApiKeys() = ai.exportAiApiKeys()
    fun restoreAiApiKeys(keys: Map<String, List<AiApiKey>>) = ai.restoreAiApiKeys(keys)

    // 语音模型、热词与识别参数
    fun getAsrModelType() = asr.getAsrModelType()
    fun setAsrModelType(type: String) = asr.setAsrModelType(type)
    fun getSenseVoiceProvider() = asr.getSenseVoiceProvider()
    fun setSenseVoiceProvider(provider: String) = asr.setSenseVoiceProvider(provider)
    fun isSenseVoiceParallelRecognitionEnabled() = asr.isSenseVoiceParallelRecognitionEnabled()
    fun setSenseVoiceParallelRecognitionEnabled(enabled: Boolean) =
        asr.setSenseVoiceParallelRecognitionEnabled(enabled)
    fun isFunAsrNanoParallelRecognitionEnabled() = asr.isFunAsrNanoParallelRecognitionEnabled()
    internal fun getFunAsrNanoThreads(parallel: Boolean = isFunAsrNanoParallelRecognitionEnabled()) =
        if (parallel) 3 else getSpeechAsrThreads()

    fun setFunAsrNanoParallelRecognitionEnabled(enabled: Boolean) =
        asr.setFunAsrNanoParallelRecognitionEnabled(enabled)
    internal fun saveSenseVoiceNpuSelection(model: SenseVoiceNpuModelImporter.InstalledModel) =
        asr.saveSenseVoiceNpuSelection(model)
    internal fun saveLocalAsrFiles(choice: AsrModelChoice, paths: AsrModelPaths) = asr.saveLocalFiles(choice, paths)
    fun getSenseVoiceModelPath(provider: String = getSenseVoiceProvider()) = asr.getSenseVoiceModelPath(provider)
    fun setSenseVoiceModelPath(path: String, provider: String = getSenseVoiceProvider()) =
        asr.setSenseVoiceModelPath(path, provider)
    fun getSenseVoiceTokensPath(provider: String = getSenseVoiceProvider()) = asr.getSenseVoiceTokensPath(provider)
    fun setSenseVoiceTokensPath(path: String, provider: String = getSenseVoiceProvider()) =
        asr.setSenseVoiceTokensPath(path, provider)
    fun getSenseVoiceNpuDurationSeconds() = asr.getSenseVoiceNpuDurationSeconds()
    fun setSenseVoiceNpuDurationSeconds(seconds: Int) = asr.setSenseVoiceNpuDurationSeconds(seconds)
    fun clearSenseVoiceModelPaths(provider: String = getSenseVoiceProvider()) =
        asr.clearSenseVoiceModelPaths(provider)
    fun getHaasEncoderPath() = asr.getHaasEncoderPath()
    fun setHaasEncoderPath(path: String) = asr.setHaasEncoderPath(path)
    fun getHaasDecoderPath() = asr.getHaasDecoderPath()
    fun setHaasDecoderPath(path: String) = asr.setHaasDecoderPath(path)
    fun getHaasJoinerPath() = asr.getHaasJoinerPath()
    fun setHaasJoinerPath(path: String) = asr.setHaasJoinerPath(path)
    fun getHaasTokensPath() = asr.getHaasTokensPath()
    fun setHaasTokensPath(path: String) = asr.setHaasTokensPath(path)
    fun clearHaasModelPaths() = asr.clearHaasModelPaths()
    fun getParakeetTdtEncoderPath() = asr.getParakeetTdtEncoderPath()
    fun setParakeetTdtEncoderPath(path: String) = asr.setParakeetTdtEncoderPath(path)
    fun getParakeetTdtDecoderPath() = asr.getParakeetTdtDecoderPath()
    fun setParakeetTdtDecoderPath(path: String) = asr.setParakeetTdtDecoderPath(path)
    fun getParakeetTdtJoinerPath() = asr.getParakeetTdtJoinerPath()
    fun setParakeetTdtJoinerPath(path: String) = asr.setParakeetTdtJoinerPath(path)
    fun getParakeetTdtTokensPath() = asr.getParakeetTdtTokensPath()
    fun setParakeetTdtTokensPath(path: String) = asr.setParakeetTdtTokensPath(path)
    fun clearParakeetTdtModelPaths() = asr.clearParakeetTdtModelPaths()
    fun isParakeetJapaneseHybridEnabled() = asr.isParakeetJapaneseHybridEnabled()
    fun setParakeetJapaneseHybridEnabled(enabled: Boolean) = asr.setParakeetJapaneseHybridEnabled(enabled)
    fun getParakeetCtcModelPath() = asr.getParakeetCtcModelPath()
    fun setParakeetCtcModelPath(path: String) = asr.setParakeetCtcModelPath(path)
    fun getParakeetCtcDecoderPath() = asr.getParakeetCtcDecoderPath()
    fun getParakeetCtcJoinerPath() = asr.getParakeetCtcJoinerPath()
    fun setParakeetCtcHeads(decoder: String, joiner: String) = asr.setParakeetCtcHeads(decoder, joiner)
    fun getParakeetCtcTokensPath() = asr.getParakeetCtcTokensPath()
    fun setParakeetCtcTokensPath(path: String) = asr.setParakeetCtcTokensPath(path)
    fun clearParakeetCtcModelPaths() = asr.clearParakeetCtcModelPaths()
    fun isFunAsrNpuEnabled() = asr.isFunAsrNpuEnabled()
    fun setFunAsrNpuEnabled(enabled: Boolean) = asr.setFunAsrNpuEnabled(enabled)
    fun getFunAsrNpuPath() = asr.getFunAsrNpuPath()
    fun setFunAsrNpuPath(path: String) = asr.setFunAsrNpuPath(path)
    fun getFunAsrNanoModelPath() = asr.getFunAsrNanoModelPath()
    fun setFunAsrNanoModelPath(path: String) = asr.setFunAsrNanoModelPath(path)
    fun clearFunAsrNanoModelPath() = asr.clearFunAsrNanoModelPath()
    fun isQwen3AsrHotwordsEnabled() = asr.isQwen3AsrHotwordsEnabled()
    fun setQwen3AsrHotwordsEnabled(enabled: Boolean) = asr.setQwen3AsrHotwordsEnabled(enabled)
    fun getQwen3AsrHotwordsText() = asr.getQwen3AsrHotwordsText()
    fun setQwen3AsrHotwordsText(text: String) = asr.setQwen3AsrHotwordsText(text)
    fun getQwen3AsrHotwords() = asr.getQwen3AsrHotwords()
    fun isFunAsrNanoHotwordsEnabled() = asr.isFunAsrNanoHotwordsEnabled()
    fun setFunAsrNanoHotwordsEnabled(enabled: Boolean) = asr.setFunAsrNanoHotwordsEnabled(enabled)
    fun getFunAsrNanoHotwordsText() = asr.getFunAsrNanoHotwordsText()
    fun setFunAsrNanoHotwordsText(text: String) = asr.setFunAsrNanoHotwordsText(text)
    fun getFunAsrNanoHotwords() = asr.getFunAsrNanoHotwords()
    fun getQwen3AsrModelVariant() = asr.getQwen3AsrModelVariant()
    fun setQwen3AsrModelVariant(variant: String) = asr.setQwen3AsrModelVariant(variant)
    fun getQwen3AsrEncoderPath(variant: String = getQwen3AsrModelVariant()) = asr.getQwen3AsrEncoderPath(variant)
    fun setQwen3AsrEncoderPath(path: String, variant: String = getQwen3AsrModelVariant()) =
        asr.setQwen3AsrEncoderPath(path, variant)
    fun getQwen3AsrDecoderPath(variant: String = getQwen3AsrModelVariant()) = asr.getQwen3AsrDecoderPath(variant)
    fun setQwen3AsrDecoderPath(path: String, variant: String = getQwen3AsrModelVariant()) =
        asr.setQwen3AsrDecoderPath(path, variant)
    fun getQwen3AsrConvFrontendPath(variant: String = getQwen3AsrModelVariant()) =
        asr.getQwen3AsrConvFrontendPath(variant)
    fun setQwen3AsrConvFrontendPath(path: String, variant: String = getQwen3AsrModelVariant()) =
        asr.setQwen3AsrConvFrontendPath(path, variant)
    internal fun getSelectedQwen3AsrTokenizerPath(variant: String = getQwen3AsrModelVariant()) =
        asr.getSelectedQwen3AsrTokenizerPath(variant)
    fun getQwen3AsrTokenizerPath(variant: String = getQwen3AsrModelVariant()) = asr.getQwen3AsrTokenizerPath(variant)
    fun setQwen3AsrTokenizerPath(path: String, variant: String = getQwen3AsrModelVariant()) =
        asr.setQwen3AsrTokenizerPath(path, variant)
    fun clearQwen3AsrModelPaths(variant: String = getQwen3AsrModelVariant()) = asr.clearQwen3AsrModelPaths(variant)
    fun getQwen3ForcedAlignerPath() = asr.getQwen3ForcedAlignerPath()
    fun setQwen3ForcedAlignerPath(path: String) = asr.setQwen3ForcedAlignerPath(path)
    fun clearQwen3ForcedAlignerPath() = asr.clearQwen3ForcedAlignerPath()
    fun getSpeechAsrThreads() = asr.getSpeechAsrThreads()
    fun setSpeechAsrThreads(threads: Int) = asr.setSpeechAsrThreads(threads)
    fun isSpeechHotwordsEnabled() = asr.isSpeechHotwordsEnabled()
    fun setSpeechHotwordsEnabled(enabled: Boolean) = asr.setSpeechHotwordsEnabled(enabled)
    fun getSpeechHotwords() = asr.getSpeechHotwords()
    fun setSpeechHotwords(hotwords: String) = asr.setSpeechHotwords(hotwords)
    fun getSpeechHotwordsScore() = asr.getSpeechHotwordsScore()
    fun setSpeechHotwordsScore(score: Float) = asr.setSpeechHotwordsScore(score)
    fun getQuickTranscribeSourceLanguage() = asr.getQuickTranscribeSourceLanguage()
    fun setQuickTranscribeSourceLanguage(language: String) = asr.setQuickTranscribeSourceLanguage(language)
    fun getQuickTranscribeSourceLanguageId() = asr.getQuickTranscribeSourceLanguageId()
    fun setQuickTranscribeSourceLanguageId(languageId: String) = asr.setQuickTranscribeSourceLanguageId(languageId)
    fun transcriptionLanguageLabel(languageId: String) = asr.transcriptionLanguageLabel(languageId)

    // 语音活动检测
    fun getVadModelPath() = vad.getVadModelPath()
    fun setVadModelPath(path: String) = vad.setVadModelPath(path)
    fun isVadUseBuiltInModel() = vad.isVadUseBuiltInModel()
    fun setVadUseBuiltInModel(useBuiltIn: Boolean) = vad.setVadUseBuiltInModel(useBuiltIn)
    fun getVadThreshold() = vad.getVadThreshold()
    fun setVadThreshold(threshold: Float) = vad.setVadThreshold(threshold)
    fun getVadMinSilenceDuration() = vad.getVadMinSilenceDuration()
    fun setVadMinSilenceDuration(duration: Float) = vad.setVadMinSilenceDuration(duration)
    fun getVadMinSpeechDuration() = vad.getVadMinSpeechDuration()
    fun setVadMinSpeechDuration(duration: Float) = vad.setVadMinSpeechDuration(duration)
    fun getVadMaxSpeechDuration() = vad.getVadMaxSpeechDuration()
    fun setVadMaxSpeechDuration(duration: Float) = vad.setVadMaxSpeechDuration(duration)
    fun isSpeechVadMergeEnabled() = vad.isSpeechVadMergeEnabled()
    fun setSpeechVadMergeEnabled(enabled: Boolean) = vad.setSpeechVadMergeEnabled(enabled)
    fun getSpeechVadMergeGapMs() = vad.getSpeechVadMergeGapMs()
    fun setSpeechVadMergeGapMs(gapMs: Int) = vad.setSpeechVadMergeGapMs(gapMs)
    fun getSpeechSecondaryVadMode() = vad.getSpeechSecondaryVadMode()
    fun setSpeechSecondaryVadMode(mode: String) = vad.setSpeechSecondaryVadMode(mode)
    fun getSpeechSecondaryVadThreshold() = vad.getSpeechSecondaryVadThreshold()
    fun setSpeechSecondaryVadThreshold(threshold: Float) = vad.setSpeechSecondaryVadThreshold(threshold)
    fun getSpeechSecondaryVadMinSilenceDuration() = vad.getSpeechSecondaryVadMinSilenceDuration()
    fun setSpeechSecondaryVadMinSilenceDuration(duration: Float) =
        vad.setSpeechSecondaryVadMinSilenceDuration(duration)
    fun getSpeechSecondaryVadMinSpeechDuration() = vad.getSpeechSecondaryVadMinSpeechDuration()
    fun setSpeechSecondaryVadMinSpeechDuration(duration: Float) = vad.setSpeechSecondaryVadMinSpeechDuration(duration)
    fun getSpeechSecondaryVadMaxSpeechDuration() = vad.getSpeechSecondaryVadMaxSpeechDuration()
    fun setSpeechSecondaryVadMaxSpeechDuration(duration: Float) = vad.setSpeechSecondaryVadMaxSpeechDuration(duration)
    fun isSpeechSecondaryVadMergeEnabled() = vad.isSpeechSecondaryVadMergeEnabled()
    fun setSpeechSecondaryVadMergeEnabled(enabled: Boolean) = vad.setSpeechSecondaryVadMergeEnabled(enabled)
    fun getSpeechSecondaryVadMergeGapMs() = vad.getSpeechSecondaryVadMergeGapMs()
    fun setSpeechSecondaryVadMergeGapMs(gapMs: Int) = vad.setSpeechSecondaryVadMergeGapMs(gapMs)

    // 分段与时间轴
    fun isAsrVadTimestampEnabled(type: String = getAsrModelType()) = timeline.isAsrVadTimestampEnabled(type)
    fun setAsrVadTimestampEnabled(type: String, enabled: Boolean) = timeline.setAsrVadTimestampEnabled(type, enabled)
    fun getSpeechFixedSegmentSeconds(type: String = getAsrModelType()) = timeline.getSpeechFixedSegmentSeconds(type)
    fun setSpeechFixedSegmentSeconds(seconds: Int, type: String = getAsrModelType()) =
        timeline.setSpeechFixedSegmentSeconds(seconds, type)
    fun isSpeechFixedVadSegmentationEnabled(type: String = getAsrModelType()) =
        timeline.isSpeechFixedVadSegmentationEnabled(type)
    fun setSpeechFixedVadSegmentationEnabled(type: String, enabled: Boolean) =
        timeline.setSpeechFixedVadSegmentationEnabled(type, enabled)
    fun isSpeechVadDynamicPaddingEnabled(type: String = getAsrModelType()) =
        timeline.isSpeechVadDynamicPaddingEnabled(type)
    fun setSpeechVadDynamicPaddingEnabled(enabled: Boolean, type: String = getAsrModelType()) =
        timeline.setSpeechVadDynamicPaddingEnabled(enabled, type)
    fun isSpeechTokenTimestampEnabled(type: String = getAsrModelType()) = timeline.isSpeechTokenTimestampEnabled(type)
    fun setSpeechTokenTimestampEnabled(enabled: Boolean, type: String = getAsrModelType()) =
        timeline.setSpeechTokenTimestampEnabled(enabled, type)
    fun isSenseVoiceTimelineEnabled(type: String) = timeline.isSenseVoiceTimelineEnabled(type)
    fun setSenseVoiceTimelineEnabled(type: String, enabled: Boolean) =
        timeline.setSenseVoiceTimelineEnabled(type, enabled)
    fun isQwen3AsrSenseVoiceTimelineEnabled() = timeline.isQwen3AsrSenseVoiceTimelineEnabled()
    fun setQwen3AsrSenseVoiceTimelineEnabled(enabled: Boolean) =
        timeline.setQwen3AsrSenseVoiceTimelineEnabled(enabled)
    fun isSpeechTokenTimestampMergeEnabled(type: String = getAsrModelType()) =
        timeline.isSpeechTokenTimestampMergeEnabled(type)
    fun setSpeechTokenTimestampMergeEnabled(enabled: Boolean, type: String = getAsrModelType()) =
        timeline.setSpeechTokenTimestampMergeEnabled(enabled, type)
    fun getSpeechTokenTimestampMergeGapMs(type: String = getAsrModelType()) =
        timeline.getSpeechTokenTimestampMergeGapMs(type)
    fun setSpeechTokenTimestampMergeGapMs(gapMs: Int, type: String = getAsrModelType()) =
        timeline.setSpeechTokenTimestampMergeGapMs(gapMs, type)
    fun isSpeechTokenTimestampSmartMergeEnabled(type: String = getAsrModelType()) =
        timeline.isSpeechTokenTimestampSmartMergeEnabled(type)
    fun setSpeechTokenTimestampSmartMergeEnabled(enabled: Boolean, type: String = getAsrModelType()) =
        timeline.setSpeechTokenTimestampSmartMergeEnabled(enabled, type)
    fun isSpeechTokenTimestampLongSegmentFilterEnabled(type: String = getAsrModelType()) =
        timeline.isSpeechTokenTimestampLongSegmentFilterEnabled(type)
    fun setSpeechTokenTimestampLongSegmentFilterEnabled(enabled: Boolean, type: String = getAsrModelType()) =
        timeline.setSpeechTokenTimestampLongSegmentFilterEnabled(enabled, type)
    fun isSpeechTokenTimestampPunctuationSplitEnabled(type: String = getAsrModelType()) =
        timeline.isSpeechTokenTimestampPunctuationSplitEnabled(type)
    fun setSpeechTokenTimestampPunctuationSplitEnabled(enabled: Boolean, type: String = getAsrModelType()) =
        timeline.setSpeechTokenTimestampPunctuationSplitEnabled(enabled, type)
    fun getSpeechTokenTimestampSplitPunctuation(type: String = getAsrModelType()) =
        timeline.getSpeechTokenTimestampSplitPunctuation(type)
    fun setSpeechTokenTimestampSplitPunctuation(punctuation: Collection<String>, type: String = getAsrModelType()) =
        timeline.setSpeechTokenTimestampSplitPunctuation(punctuation, type)
    fun getSpeechTokenTimestampMergeMaxCharacters(type: String = getAsrModelType()) =
        timeline.getSpeechTokenTimestampMergeMaxCharacters(type)
    fun setSpeechTokenTimestampMergeMaxCharacters(count: Int, type: String = getAsrModelType()) =
        timeline.setSpeechTokenTimestampMergeMaxCharacters(count, type)
    fun speechTokenTimestampMergeSummary(type: String = getAsrModelType()) =
        timeline.speechTokenTimestampMergeSummary(type)
}
