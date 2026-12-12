package com.subtitleedit.util

import android.content.Context
import android.content.SharedPreferences
import android.net.Uri
import com.subtitleedit.model.FileBrowserViewMode
import com.subtitleedit.model.FileSortDirection
import com.subtitleedit.model.FileSortField
import com.subtitleedit.translation.PageTranslationLanguage
import com.subtitleedit.translation.PageTranslationOptions
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import java.io.File
import java.nio.charset.Charset
import java.nio.charset.StandardCharsets
import org.json.JSONArray

/**
 * 设置管理器 - 保存和读取用户设置
 */
class SettingsManager private constructor(context: Context) {

    private val appContext: Context = context.applicationContext
    
    private val prefs: SharedPreferences = context.getSharedPreferences(
        PREFS_NAME, Context.MODE_PRIVATE
    )
    private val credentialPrefs: SharedPreferences = context.getSharedPreferences(
        CREDENTIAL_PREFS_NAME, Context.MODE_PRIVATE
    )

    init {
        migrateAiApiKeys()
        clearRemovedAiContextPreferences()
        ModelDirectoryManager.setSoftwareDirectory(
            prefs.getString(KEY_MODEL_DIRECTORY, null)
                ?.takeIf { it.isNotBlank() }
                ?.let(::File)
        )
    }
    
    companion object {
        /** Value persisted when the user asks the editor to detect text encoding. */
        const val AUTO_ENCODING = "auto"
        private const val PREFS_NAME = "subtitle_edit_settings"
        private const val CREDENTIAL_PREFS_NAME = "subtitle_edit_credentials"
        
        private const val KEY_DEFAULT_ENCODING = "default_encoding"
        private const val KEY_AI_PROVIDER = "ai_provider"
        private const val KEY_AI_CUSTOM_PROVIDERS = "ai_custom_providers"
        private const val KEY_AI_API_KEY = "ai_api_key"
        private const val KEY_AI_MODEL = "ai_model"
        private const val KEY_AI_TARGET_LANGUAGE = "ai_target_language"
        private const val KEY_AI_CUSTOM_PROMPT = "ai_custom_prompt"
        private const val KEY_AI_CUSTOM_BASE_URL = "ai_custom_base_url"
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
        private const val KEY_WAVEFORM_CACHE_LOCATION = "waveform_cache_location"
        private const val KEY_MODEL_DIRECTORY = "model_directory"
        private const val KEY_LOOP_SELECTED_SUBTITLE = "loop_selected_subtitle"
        private const val KEY_SELECT_PLAYING_SUBTITLE = "select_playing_subtitle"
        private const val KEY_HARDWARE_DECODING = "hardware_decoding_enabled"
        private const val KEY_SUBTITLE_COLOR = "subtitle_color"
        private const val KEY_RECENT_SUBTITLE_COLORS = "recent_subtitle_colors"
        private val DEFAULT_SUBTITLE_COLORS = listOf(
            0xFFFFFF00.toInt(), 0xFFFF0000.toInt(), 0xFF008000.toInt(), 0xFF0000FF.toInt(),
            0xFFFFFFFF.toInt(), 0xFF000000.toInt(), 0xFF00FFFF.toInt(), 0xFFFFA500.toInt()
        )
        private const val KEY_SHOW_ALL_FILE_TYPES = "show_all_file_types"
        private const val KEY_SHOW_HIDDEN_FILES = "show_hidden_files"
        private const val KEY_SHOW_FULL_FILE_NAMES = "show_full_file_names"
        private const val KEY_FILE_SORT_FIELD = "file_sort_field"
        private const val KEY_FILE_SORT_DIRECTION = "file_sort_direction"
        private const val KEY_FILE_VIEW_MODE = "file_view_mode"
        private const val KEY_BATCH_RENAME_HISTORY = "batch_rename_history"
        private const val KEY_CHECK_UPDATES_ON_STARTUP = "check_updates_on_startup"
        private const val KEY_PRESERVE_OUTPUT_DIRECTORIES = "preserve_output_directories"
        private const val KEY_OUTPUT_DIRECTORY_PREFIX = "output_directory_"
        private const val KEY_SAVE_TO_SOURCE_DIRECTORY_PREFIX = "save_to_source_directory_"
        private const val KEY_WHISPER_ENCODER_PATH = "whisper_encoder_path"
        private const val KEY_WHISPER_DECODER_PATH = "whisper_decoder_path"
        private const val KEY_WHISPER_TOKENS_PATH = "whisper_tokens_path"
        private const val KEY_ASR_MODEL_TYPE = "asr_model_type"
        private const val KEY_SENSEVOICE_MODEL_PATH = "sensevoice_model_path"
        private const val KEY_SENSEVOICE_TOKENS_PATH = "sensevoice_tokens_path"
        private const val KEY_SENSEVOICE_PROVIDER = "sensevoice_provider"
        private const val KEY_SENSEVOICE_PARALLEL_RECOGNITION = "sensevoice_parallel_recognition"
        private const val KEY_SENSEVOICE_NPU_MODEL_PATH = "sensevoice_npu_model_path"
        private const val KEY_SENSEVOICE_NPU_TOKENS_PATH = "sensevoice_npu_tokens_path"
        private const val KEY_SENSEVOICE_NPU_DURATION_SECONDS =
            "sensevoice_npu_duration_seconds"
        private const val KEY_HAAS_ENCODER_PATH = "haas_encoder_path"
        private const val KEY_HAAS_DECODER_PATH = "haas_decoder_path"
        private const val KEY_HAAS_JOINER_PATH = "haas_joiner_path"
        private const val KEY_HAAS_TOKENS_PATH = "haas_tokens_path"
        private const val KEY_PARAKEET_TDT_ENCODER_PATH = "parakeet_tdt_encoder_path"
        private const val KEY_PARAKEET_TDT_DECODER_PATH = "parakeet_tdt_decoder_path"
        private const val KEY_PARAKEET_TDT_JOINER_PATH = "parakeet_tdt_joiner_path"
        private const val KEY_PARAKEET_TDT_TOKENS_PATH = "parakeet_tdt_tokens_path"
        private const val KEY_PARAKEET_CTC_MODEL_PATH = "parakeet_ctc_model_path"
        private const val KEY_PARAKEET_CTC_TOKENS_PATH = "parakeet_ctc_tokens_path"
        private const val KEY_FUNASR_NANO_MODEL_PATH = "funasr_nano_model_path"
        private const val KEY_QWEN3_ASR_ENCODER_PATH = "qwen3_asr_encoder_path"
        private const val KEY_QWEN3_ASR_DECODER_PATH = "qwen3_asr_decoder_path"
        private const val KEY_QWEN3_ASR_CONV_FRONTEND_PATH = "qwen3_asr_conv_frontend_path"
        private const val KEY_QWEN3_ASR_TOKENIZER_PATH = "qwen3_asr_tokenizer_path"
        private const val KEY_QWEN3_ASR_MODEL_VARIANT = "qwen3_asr_model_variant"
        private const val KEY_QWEN3_ASR_HOTWORDS_ENABLED = "qwen3_asr_hotwords_enabled"
        private const val KEY_QWEN3_ASR_HOTWORDS_TEXT = "qwen3_asr_hotwords_text"
        private const val KEY_FUNASR_NANO_HOTWORDS_ENABLED = "funasr_nano_hotwords_enabled"
        private const val KEY_FUNASR_NANO_HOTWORDS_TEXT = "funasr_nano_hotwords_text"
        private const val KEY_QWEN3_ASR_SENSEVOICE_TIMELINE_ENABLED = "qwen3_asr_sensevoice_timeline_enabled"
        private const val KEY_FUNASR_NANO_SENSEVOICE_TIMELINE_ENABLED = "funasr_nano_sensevoice_timeline_enabled"
        private const val KEY_QWEN3_FORCED_ALIGNER_PATH = "qwen3_forced_aligner_path"
        private const val KEY_VAD_MODEL_PATH = "vad_model_path"
        private const val KEY_VAD_USE_BUILT_IN_MODEL = "vad_use_built_in_model"
        private const val KEY_LLM_MODEL_PATH_INDEX_TRANSLATE = "llm_model_path_index_translate"
        private const val KEY_LLM_MODEL_PATH_GEMMA4 = "llm_model_path_gemma4"
        private const val KEY_LLM_MODEL_PATH_CUSTOM = "llm_model_path_custom"
        private const val KEY_LLM_MODEL_FAMILY = "llm_model_family"
        private const val KEY_LLM_REPACK_ENABLED = "llm_repack_enabled"
        private const val KEY_LLM_CONTEXT_SIZE = "llm_context_size"
        private const val KEY_LLM_THINKING_BUDGET = "llm_thinking_budget"
        private const val KEY_LLM_TEMPERATURE = "llm_temperature"
        private const val KEY_LLM_TOP_P = "llm_top_p"
        private const val KEY_LLM_REPETITION_PENALTY = "llm_repetition_penalty"
        private const val KEY_LLM_SUBTITLES_PER_REQUEST = "llm_subtitles_per_request"
        private const val KEY_AI_SUBTITLES_PER_REQUEST = "ai_subtitles_per_request"
        private const val KEY_AI_SUBTITLE_CONCURRENT_FILES = "ai_subtitle_concurrent_files"
        private const val KEY_VAD_THRESHOLD = "vad_threshold"
        private const val KEY_VAD_MIN_SILENCE_DURATION = "vad_min_silence_duration"
        private const val KEY_VAD_MIN_SPEECH_DURATION = "vad_min_speech_duration"
        private const val KEY_VAD_MAX_SPEECH_DURATION = "vad_max_speech_duration"
        private const val KEY_STT_FIXED_SEGMENT_SECONDS = "stt_fixed_segment_seconds"
        private const val KEY_STT_VAD_DYNAMIC_PADDING_ENABLED = "stt_vad_dynamic_padding_enabled"
        private const val KEY_STT_VAD_MERGE_ENABLED = "stt_vad_merge_enabled"
        private const val KEY_STT_VAD_MERGE_GAP_MS = "stt_vad_merge_gap_ms"
        private const val KEY_STT_SECONDARY_VAD_MODE = "stt_secondary_vad_mode"
        private const val KEY_STT_SECONDARY_VAD_THRESHOLD = "stt_secondary_vad_threshold"
        private const val KEY_STT_SECONDARY_VAD_MIN_SILENCE_DURATION =
            "stt_secondary_vad_min_silence_duration"
        private const val KEY_STT_SECONDARY_VAD_MIN_SPEECH_DURATION =
            "stt_secondary_vad_min_speech_duration"
        private const val KEY_STT_SECONDARY_VAD_MAX_SPEECH_DURATION =
            "stt_secondary_vad_max_speech_duration"
        private const val KEY_STT_SECONDARY_VAD_MERGE_ENABLED =
            "stt_secondary_vad_merge_enabled"
        private const val KEY_STT_SECONDARY_VAD_MERGE_GAP_MS =
            "stt_secondary_vad_merge_gap_ms"
        private const val KEY_STT_WHISPER_THREADS = "stt_whisper_threads"
        private const val KEY_STT_HOTWORDS_ENABLED = "stt_hotwords_enabled"
        private const val KEY_STT_HOTWORDS = "stt_hotwords"
        private const val KEY_STT_HOTWORDS_SCORE = "stt_hotwords_score"
        private const val KEY_STT_TOKEN_TIMESTAMP_ENABLED =
            "stt_token_timestamp_enabled"
        private const val KEY_STT_TOKEN_TIMESTAMP_MERGE_ENABLED =
            "stt_token_timestamp_merge_enabled"
        private const val KEY_STT_TOKEN_TIMESTAMP_MERGE_GAP_MS =
            "stt_token_timestamp_merge_gap_ms"
        private const val KEY_ASR_TIMELINE_PREFIX = "asr_timeline_"
        private const val KEY_QUICK_TRANSCRIBE_SOURCE_LANGUAGE = "quick_transcribe_source_language"
        private const val KEY_THEME_MODE = "theme_mode"
        private const val KEY_TTS_ENGINE = "tts_engine"
        private const val KEY_TTS_LANGUAGE = "tts_language"
        private const val KEY_PAGE_TRANSLATION_SOURCE = "page_translation_source"
        private const val KEY_PAGE_TRANSLATION_TARGET = "page_translation_target"
        private const val KEY_DEMIX_VOCALS_MODEL_URI = "demix_vocals_model_uri"
        private const val KEY_DEMIX_DRUMS_MODEL_URI = "demix_drums_model_uri"
        private const val KEY_DEMIX_BASS_MODEL_URI = "demix_bass_model_uri"
        private const val KEY_DEMIX_OTHER_MODEL_URI = "demix_other_model_uri"
        private const val KEY_DEMIX_GENERAL_MODEL_URI = "demix_general_model_uri"
        private const val KEY_DEMIX_MODEL_TYPE = "demix_model_type"
        private const val KEY_DEMIX_ORT_GRAPH_OPTIMIZATION = "demix_ort_graph_optimization"
        private const val KEY_DEMIX_ORT_CPU_ARENA = "demix_ort_cpu_arena"
        private const val KEY_DEMIX_ORT_INTRA_OP_THREADS = "demix_ort_intra_op_threads"
        private const val KEY_DEMIX_ORT_CHUNK_PARALLEL = "demix_ort_chunk_parallel"
        private const val DEFAULT_DEMIX_ORT_INTRA_OP_THREADS = 6
        private const val MIN_DEMIX_ORT_INTRA_OP_THREADS = 1
        private const val MAX_DEMIX_ORT_INTRA_OP_THREADS = 8

        const val WAVEFORM_CACHE_APP = "app_cache"
        const val WAVEFORM_CACHE_SOURCE = "source_dir"

        const val THEME_LIGHT = "light"
        const val THEME_DARK = "dark"
        const val THEME_SYSTEM = "system"

        const val ASR_MODEL_WHISPER = "whisper"
        const val ASR_MODEL_SENSEVOICE = "sensevoice"
        const val ASR_MODEL_HAAS = "haas"
        internal const val HAAS_MAX_SEGMENT_SECONDS = 30
        const val ASR_MODEL_PARAKEET_TDT = "parakeet_tdt"
        const val ASR_MODEL_PARAKEET_CTC_JA = "parakeet_ctc_ja"
        const val ASR_MODEL_QWEN3_ASR = "qwen3_asr"
        const val ASR_MODEL_FUNASR_NANO = "funasr_nano"
        internal val FIXED_SEGMENT_SECONDS_RANGE = 1..30

        /** Local LLM model families available from the model manager. */
        const val LLM_MODEL_INDEX_TRANSLATE = "index_translate"
        const val LLM_MODEL_GEMMA4 = "gemma4"
        const val LLM_MODEL_CUSTOM = "custom"

        val LLM_MODEL_FAMILIES = setOf(
            LLM_MODEL_INDEX_TRANSLATE,
            LLM_MODEL_GEMMA4,
            LLM_MODEL_CUSTOM
        )

        const val SENSEVOICE_PROVIDER_CPU = "cpu"
        const val SENSEVOICE_PROVIDER_NPU = "npu"

        const val SECONDARY_VAD_MODE_NONE = "none"
        const val SECONDARY_VAD_MODE_UNCOVERED = "uncovered"
        const val SECONDARY_VAD_MODE_WITHIN_SEGMENTS = "within_segments"

        val ASR_MODEL_TYPES = setOf(
            ASR_MODEL_WHISPER,
            ASR_MODEL_SENSEVOICE,
            ASR_MODEL_HAAS,
            ASR_MODEL_PARAKEET_TDT,
            ASR_MODEL_PARAKEET_CTC_JA,
            ASR_MODEL_QWEN3_ASR,
            ASR_MODEL_FUNASR_NANO
        )

        val TRANSCRIPTION_LANGUAGE_OPTIONS = AsrLanguageCatalog.allOptions.map(AsrLanguageOption::label)

        val TRANSCRIPTION_LANGUAGE_IDS = AsrLanguageCatalog.allOptions.map(AsrLanguageOption::id)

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
    
    /**
     * 获取默认编码
     */
    fun getDefaultEncoding(): Charset {
        val encodingName = prefs.getString(KEY_DEFAULT_ENCODING, AUTO_ENCODING)
        if (encodingName.equals(AUTO_ENCODING, ignoreCase = true)) {
            // Keep this getter non-null for existing callers that use UTF-8 as a fallback
            // outside the editor's file-open path. Automatic reads check the flag below.
            return StandardCharsets.UTF_8
        }
        return try {
            Charset.forName(encodingName ?: StandardCharsets.UTF_8.name())
        } catch (e: Exception) {
            StandardCharsets.UTF_8
        }
    }

    /**
     * 设置默认编码
     */
    fun setDefaultEncoding(charset: Charset) {
        prefs.edit().putString(KEY_DEFAULT_ENCODING, charset.name()).apply()
    }

    fun isDefaultEncodingAutomatic(): Boolean =
        prefs.getString(KEY_DEFAULT_ENCODING, AUTO_ENCODING)
            .equals(AUTO_ENCODING, ignoreCase = true)

    fun setDefaultEncodingAutomatic() {
        prefs.edit().putString(KEY_DEFAULT_ENCODING, AUTO_ENCODING).apply()
    }

    /** Returns the configured charset, or null when automatic detection is enabled. */
    fun getDefaultEncodingOrNull(): Charset? =
        if (isDefaultEncodingAutomatic()) null else getDefaultEncoding()

    /** Alias used by file-open flows to make the automatic/null contract explicit. */
    fun getConfiguredEncoding(): Charset? = getDefaultEncodingOrNull()

    /** Root directory for application-owned files. Models are stored in its models child. */
    fun getSoftwareDirectory(): File = ModelDirectoryManager.softwareDirectory()

    fun getModelDirectory(): File = ModelDirectoryManager.modelsDirectory()

    fun getSoftwareDirectoryPath(): String = getSoftwareDirectory().absolutePath

    fun getModelDirectoryPath(): String = getModelDirectory().absolutePath

    fun setModelDirectory(path: String) {
        val normalized = path.trim()
        require(normalized.isNotEmpty()) { "软件目录不能为空" }
        val directory = File(normalized).absoluteFile
        prefs.edit().putString(KEY_MODEL_DIRECTORY, directory.path).apply()
        ModelDirectoryManager.setSoftwareDirectory(directory)
    }

    fun setSoftwareDirectory(path: String) = setModelDirectory(path)

    private val outputTools = listOf(
        "auto_translate", "batch_convert", "media_convert", "media_mux",
        "speech_to_subtitle", "transcript_match", "vocal_separation"
    )

    // Keep related model references together when an imported file is missing.
    internal val modelPathGroups by lazy {
        buildList {
            add(listOf(KEY_WHISPER_ENCODER_PATH, KEY_WHISPER_DECODER_PATH, KEY_WHISPER_TOKENS_PATH))
            add(listOf(KEY_SENSEVOICE_MODEL_PATH, KEY_SENSEVOICE_TOKENS_PATH))
            add(listOf(KEY_SENSEVOICE_NPU_MODEL_PATH, KEY_SENSEVOICE_NPU_TOKENS_PATH))
            add(listOf(KEY_HAAS_ENCODER_PATH, KEY_HAAS_DECODER_PATH, KEY_HAAS_JOINER_PATH, KEY_HAAS_TOKENS_PATH))
            add(listOf(KEY_PARAKEET_TDT_ENCODER_PATH, KEY_PARAKEET_TDT_DECODER_PATH,
                KEY_PARAKEET_TDT_JOINER_PATH, KEY_PARAKEET_TDT_TOKENS_PATH))
            add(listOf(KEY_PARAKEET_CTC_MODEL_PATH, KEY_PARAKEET_CTC_TOKENS_PATH))
            add(listOf(KEY_FUNASR_NANO_MODEL_PATH))
            ModelDownloader.QWEN3_ASR_MODELS.forEach { model ->
                add(listOf(KEY_QWEN3_ASR_ENCODER_PATH, KEY_QWEN3_ASR_DECODER_PATH,
                    KEY_QWEN3_ASR_CONV_FRONTEND_PATH, KEY_QWEN3_ASR_TOKENIZER_PATH)
                    .map { qwen3AsrPathKey(it, model.id) })
            }
            add(listOf(KEY_QWEN3_FORCED_ALIGNER_PATH))
            add(listOf(KEY_VAD_MODEL_PATH))
            LLM_MODEL_FAMILIES.forEach { add(listOfNotNull(llmModelPathKey(it))) }
            add(listOf(KEY_DEMIX_GENERAL_MODEL_URI))
            add(listOf(KEY_DEMIX_VOCALS_MODEL_URI, KEY_DEMIX_DRUMS_MODEL_URI,
                KEY_DEMIX_BASS_MODEL_URI, KEY_DEMIX_OTHER_MODEL_URI))
        }
    }

    /** Export effective defaults even if the corresponding screen has never been opened. */
    fun exportSettingsSnapshot(): Map<String, Any> = snapshotFields(getAiProviders()).export()

    private fun snapshotFields(providers: List<AiProviderConfig.Provider>) = SettingsSnapshotFields().apply {
        field(KEY_DEFAULT_ENCODING, { getDefaultEncodingOrNull()?.name() ?: AUTO_ENCODING }) {
            it == AUTO_ENCODING || runCatching { Charset.isSupported(it) }.getOrDefault(false)
        }
        field(KEY_THEME_MODE, ::getThemeMode) { it in setOf(THEME_LIGHT, THEME_DARK, THEME_SYSTEM) }
        field(KEY_CHECK_UPDATES_ON_STARTUP, ::shouldCheckUpdatesOnStartup)
        field(KEY_WAVEFORM_CACHE_LOCATION, ::getWaveformCacheLocation) {
            it == WAVEFORM_CACHE_APP || it == WAVEFORM_CACHE_SOURCE
        }
        field(KEY_LOOP_SELECTED_SUBTITLE, ::isLoopSelectedSubtitleEnabled)
        field(KEY_SELECT_PLAYING_SUBTITLE, ::isSelectPlayingSubtitleEnabled)
        field(KEY_HARDWARE_DECODING, ::isHardwareDecodingEnabled)
        field(KEY_SUBTITLE_COLOR, ::getSubtitleColor)
        field(KEY_SHOW_ALL_FILE_TYPES, ::isShowAllFileTypesEnabled)
        field(KEY_SHOW_HIDDEN_FILES, ::isShowHiddenFilesEnabled)
        field(KEY_SHOW_FULL_FILE_NAMES, ::isShowFullFileNamesEnabled)
        field(KEY_FILE_SORT_FIELD, { getFileSortField().name }) { name -> FileSortField.entries.any { it.name == name } }
        field(KEY_FILE_SORT_DIRECTION, { getFileSortDirection().name }) { name ->
            FileSortDirection.entries.any { it.name == name }
        }
        field(KEY_FILE_VIEW_MODE, { getFileViewMode().name }) { name -> FileBrowserViewMode.entries.any { it.name == name } }
        field(KEY_PRESERVE_OUTPUT_DIRECTORIES, ::isOutputDirectoryPersistenceEnabled)
        outputTools.forEach { tool ->
            field(saveToSourceDirectoryKey(tool), { isSaveToSourceDirectoryEnabled(tool) })
            field(outputDirectoryKey(tool), { prefs.getString(outputDirectoryKey(tool), null) })
        }
        // References and history are optional. Do not erase local resources absent on the source.
        modelPathGroups.flatten().forEach { key -> field(key, { prefs.getString(key, null) }) }
        field(KEY_RECENT_SUBTITLE_COLORS, { prefs.getString(KEY_RECENT_SUBTITLE_COLORS, null) }) {
            runCatching { JSONArray(it) }.isSuccess
        }
        field(KEY_BATCH_RENAME_HISTORY, { prefs.getString(KEY_BATCH_RENAME_HISTORY, null) }) {
            runCatching { JSONArray(it) }.isSuccess
        }
        field(KEY_TTS_ENGINE, ::getTtsEngine)
        field(KEY_TTS_LANGUAGE, ::getTtsLanguage) {
            it in setOf(TTS_LANGUAGE_AUTO, TTS_LANGUAGE_SYSTEM, TTS_LANGUAGE_CHINESE, TTS_LANGUAGE_JAPANESE, TTS_LANGUAGE_ENGLISH)
        }
        field(KEY_PAGE_TRANSLATION_SOURCE, { getPageTranslationOptions().source?.tag.orEmpty() }) {
            it.isEmpty() || PageTranslationLanguage.fromTag(it) != null
        }
        field(KEY_PAGE_TRANSLATION_TARGET, { getPageTranslationOptions().target.tag }) {
            PageTranslationLanguage.fromTag(it) != null
        }
        field(KEY_DEMIX_MODEL_TYPE, ::getDemixModelType) { it == DEMIX_MODEL_GENERAL || it == DEMIX_MODEL_FT }
        field(KEY_DEMIX_ORT_INTRA_OP_THREADS, ::getDemixOrtIntraOpThreads) {
            it in MIN_DEMIX_ORT_INTRA_OP_THREADS..MAX_DEMIX_ORT_INTRA_OP_THREADS
        }
        field(KEY_DEMIX_ORT_CHUNK_PARALLEL, ::isDemixOrtChunkParallelEnabled)
        field(KEY_DEMIX_ORT_GRAPH_OPTIMIZATION, ::isDemixOrtGraphOptimizationEnabled)
        field(KEY_DEMIX_ORT_CPU_ARENA, ::isDemixOrtCpuArenaEnabled)
        aiFields(providers)
        speechFields()
    }

    private fun SettingsSnapshotFields.aiFields(providers: List<AiProviderConfig.Provider>) {
        val knownProvider = { id: String -> providers.any { it.id == id } }
        field(KEY_AI_CUSTOM_PROVIDERS, { CustomAiProviders.encode(providers) })
        field(KEY_AI_PROVIDER, ::getAiProvider, knownProvider)
        field(KEY_AI_TRANSLATION_PROVIDER, ::getAiTranslationProvider, knownProvider)
        field(KEY_AI_PUNCTUATION_PROVIDER, ::getAiPunctuationProvider, knownProvider)
        field(KEY_AI_TARGET_LANGUAGE, ::getAiTargetLanguage)
        field(KEY_AI_CUSTOM_PROMPT, ::getAiCustomPrompt)
        field(KEY_AI_PUNCTUATION_CUSTOM_PROMPT, ::getAiPunctuationCustomPrompt)
        field(KEY_AI_SUBTITLE_CONCURRENT_FILES, ::getAiSubtitleConcurrentFiles) { it >= 0 }
        field(KEY_LLM_MODEL_FAMILY, ::getLlmModelFamily) { it in LLM_MODEL_FAMILIES }
        field(KEY_LLM_REPACK_ENABLED, ::isLlmRepackEnabled)
        field(KEY_LLM_CONTEXT_SIZE, ::getLlmContextSize) { it in 1024..32768 }
        field(KEY_LLM_THINKING_BUDGET, ::getLlmThinkingBudget) { it in 64..32768 }
        field(KEY_LLM_TEMPERATURE, ::getLlmTemperature) { it in 0f..2f }
        field(KEY_LLM_TOP_P, ::getLlmTopP) { it in 0f..1f }
        field(KEY_LLM_REPETITION_PENALTY, ::getLlmRepetitionPenalty) { it in 1f..2f }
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

    private fun SettingsSnapshotFields.speechFields() {
        field(KEY_ASR_MODEL_TYPE, ::getAsrModelType) { it in ASR_MODEL_TYPES }
        field(KEY_SENSEVOICE_PROVIDER, ::getSenseVoiceProvider) { it == SENSEVOICE_PROVIDER_CPU || it == SENSEVOICE_PROVIDER_NPU }
        field(KEY_SENSEVOICE_PARALLEL_RECOGNITION, ::isSenseVoiceParallelRecognitionEnabled)
        field(KEY_SENSEVOICE_NPU_DURATION_SECONDS, ::getSenseVoiceNpuDurationSeconds) { it == 5 || it == 10 }
        field(KEY_QWEN3_ASR_MODEL_VARIANT, ::getQwen3AsrModelVariant) { id ->
            ModelDownloader.QWEN3_ASR_MODELS.any { it.id == id }
        }
        field(KEY_QWEN3_ASR_HOTWORDS_ENABLED, ::isQwen3AsrHotwordsEnabled)
        field(KEY_QWEN3_ASR_HOTWORDS_TEXT, ::getQwen3AsrHotwordsText)
        field(KEY_FUNASR_NANO_HOTWORDS_ENABLED, ::isFunAsrNanoHotwordsEnabled)
        field(KEY_FUNASR_NANO_HOTWORDS_TEXT, ::getFunAsrNanoHotwordsText)
        field(KEY_QUICK_TRANSCRIBE_SOURCE_LANGUAGE, ::getQuickTranscribeSourceLanguageId) {
            AsrLanguageCatalog.isKnownId(it) || AsrLanguageCatalog.isKnownLabel(it)
        }
        field(KEY_STT_WHISPER_THREADS, ::getSpeechWhisperThreads) { it in 1..8 }
        field(KEY_STT_HOTWORDS_ENABLED, ::isSpeechHotwordsEnabled)
        field(KEY_STT_HOTWORDS, ::getSpeechHotwords)
        field(KEY_STT_HOTWORDS_SCORE, ::getSpeechHotwordsScore) { it in 0.5f..5f }
        field(KEY_VAD_USE_BUILT_IN_MODEL, ::isVadUseBuiltInModel)
        field(KEY_VAD_THRESHOLD, ::getVadThreshold) { it in 0.01f..0.9f }
        field(KEY_VAD_MIN_SILENCE_DURATION, ::getVadMinSilenceDuration) { it in 0.01f..2f }
        field(KEY_VAD_MIN_SPEECH_DURATION, ::getVadMinSpeechDuration) { it in 0.01f..1f }
        field(KEY_VAD_MAX_SPEECH_DURATION, ::getVadMaxSpeechDuration) { it in 1f..60f }
        field(KEY_STT_VAD_MERGE_ENABLED, ::isSpeechVadMergeEnabled)
        field(KEY_STT_VAD_MERGE_GAP_MS, ::getSpeechVadMergeGapMs) { it in 0..5000 }
        field(KEY_STT_SECONDARY_VAD_MODE, ::getSpeechSecondaryVadMode) {
            it in setOf(SECONDARY_VAD_MODE_NONE, SECONDARY_VAD_MODE_UNCOVERED, SECONDARY_VAD_MODE_WITHIN_SEGMENTS)
        }
        field(KEY_STT_SECONDARY_VAD_THRESHOLD, ::getSpeechSecondaryVadThreshold) { it in 0.01f..0.9f }
        field(KEY_STT_SECONDARY_VAD_MIN_SILENCE_DURATION, ::getSpeechSecondaryVadMinSilenceDuration) { it in 0.01f..2f }
        field(KEY_STT_SECONDARY_VAD_MIN_SPEECH_DURATION, ::getSpeechSecondaryVadMinSpeechDuration) { it in 0.01f..1f }
        field(KEY_STT_SECONDARY_VAD_MAX_SPEECH_DURATION, ::getSpeechSecondaryVadMaxSpeechDuration) { it in 1f..60f }
        field(KEY_STT_SECONDARY_VAD_MERGE_ENABLED, ::isSpeechSecondaryVadMergeEnabled)
        field(KEY_STT_SECONDARY_VAD_MERGE_GAP_MS, ::getSpeechSecondaryVadMergeGapMs) { it in 0..5000 }
        ASR_MODEL_TYPES.distinctBy(::timelineModel).forEach { type ->
            val fixedKey = timelineKey("fixed_segment_seconds", type) ?: KEY_STT_FIXED_SEGMENT_SECONDS
            field(fixedKey, { getSpeechFixedSegmentSeconds(type) }) { it in getSpeechFixedSegmentSecondsRange(type) }
            speechVadDynamicPaddingKey(type)?.let { field(it, { isSpeechVadDynamicPaddingEnabled(type) }) }
            senseVoiceTimelineKey(type)?.let { field(it, { senseVoiceTimelinePreference(type) }) }
            val model = timelineModel(type) ?: return@forEach
            val prefix = "$KEY_ASR_TIMELINE_PREFIX${model}_"
            field(prefix + "vad_enabled", { isAsrVadTimestampEnabled(type) })
            field(prefix + "fixed_vad_segmentation", { isSpeechFixedVadSegmentationEnabled(type) })
            field(prefix + "token_enabled", { tokenTimestampPreference(type) })
            field(prefix + "token_merge_enabled", { isSpeechTokenTimestampMergeEnabled(type) })
            field(prefix + "token_merge_gap_ms", { getSpeechTokenTimestampMergeGapMs(type) }) { it in 0..5000 }
            field(prefix + "token_smart_merge_enabled", { isSpeechTokenTimestampSmartMergeEnabled(type) })
            field(prefix + "token_merge_length_filter_enabled", { isSpeechTokenTimestampLongSegmentFilterEnabled(type) })
            field(prefix + "token_merge_max_characters", { getSpeechTokenTimestampMergeMaxCharacters(type) }) { it in 15..50 }
            field(prefix + "token_merge_punctuation_split_enabled", { isSpeechTokenTimestampPunctuationSplitEnabled(type) })
            field(prefix + "token_merge_split_punctuation", { JSONArray(getSpeechTokenTimestampSplitPunctuation(type)).toString() }) {
                runCatching {
                    val marks = JSONArray(it)
                    (0 until marks.length()).all { index -> marks.opt(index) in AsrPunctuationOptions.choices }
                }.getOrDefault(false)
            }
        }
        // Keep older version 1 snapshots that predate per-model timeline keys readable.
        field(KEY_STT_VAD_DYNAMIC_PADDING_ENABLED, { prefs.getBoolean(KEY_STT_VAD_DYNAMIC_PADDING_ENABLED, true) })
        field(KEY_STT_TOKEN_TIMESTAMP_ENABLED, { prefs.getBoolean(KEY_STT_TOKEN_TIMESTAMP_ENABLED, true) })
        field(KEY_STT_TOKEN_TIMESTAMP_MERGE_ENABLED, { prefs.getBoolean(KEY_STT_TOKEN_TIMESTAMP_MERGE_ENABLED, true) })
        field(KEY_STT_TOKEN_TIMESTAMP_MERGE_GAP_MS, { prefs.getInt(KEY_STT_TOKEN_TIMESTAMP_MERGE_GAP_MS, 500) }) { it in 0..5000 }
    }

    /** Merge partial backups, rejecting unknown keys and mismatches before changing preferences. */
    fun restoreSettingsSnapshot(values: Map<String, Any?>): Int {
        val restoredProviders = (values[KEY_AI_CUSTOM_PROVIDERS] as? String)?.let(CustomAiProviders::decodeBackup)
        val fields = snapshotFields(AiProviderConfig.providers + (restoredProviders ?: getCustomAiProviders()))
        val editor = prefs.edit()
        if (restoredProviders != null) {
            val restoredIds = restoredProviders.map { it.id }.toSet()
            getCustomAiProviders().filter { it.id !in restoredIds }.forEach { provider ->
                removeAiProviderPreferences(provider.id, editor)
            }
        }
        var skipped = 0
        values.forEach { (key, value) ->
            when {
                !fields.accepts(key, value) -> skipped++
                key == KEY_AI_CUSTOM_PROVIDERS -> if (restoredProviders == null) {
                    skipped++
                } else {
                    editor.putString(key, CustomAiProviders.encode(restoredProviders))
                }
                value == null || (key == KEY_PAGE_TRANSLATION_SOURCE && value == "") -> editor.remove(key)
                value is String -> editor.putString(key, value)
                value is Boolean -> editor.putBoolean(key, value)
                value is Int && key == KEY_LLM_THINKING_BUDGET -> {
                    val context = (values[KEY_LLM_CONTEXT_SIZE] as? Int)?.takeIf { it in 1024..32768 }
                        ?: getLlmContextSize()
                    editor.putInt(key, value.coerceAtMost(context))
                }
                value is Int -> editor.putInt(key, value)
                value is Float -> editor.putFloat(key, value)
            }
        }
        editor.apply()
        return skipped
    }

    /** Remove preferences, retaining resources, provider identities, endpoints and history. */
    internal fun resetToDefaults() {
        val preserved = modelPathGroups.flatten().toSet() + setOf(
            KEY_AI_CUSTOM_PROVIDERS, KEY_AI_CUSTOM_BASE_URL, KEY_BATCH_RENAME_HISTORY, KEY_RECENT_SUBTITLE_COLORS
        )
        val editor = prefs.edit()
        snapshotFields(getAiProviders()).keys.forEach { key ->
            if (key !in preserved && !key.startsWith(KEY_OUTPUT_DIRECTORY_PREFIX) &&
                !key.startsWith("${KEY_AI_CUSTOM_BASE_URL}_")
            ) editor.remove(key)
        }
        // An external model path otherwise implicitly disables the built-in VAD.
        if (prefs.contains(KEY_VAD_MODEL_PATH)) editor.putBoolean(KEY_VAD_USE_BUILT_IN_MODEL, true)
        editor.apply()
    }

    /** Export decrypted provider API keys so a backup can be restored on another install. */
    fun exportAiApiKeys(): Map<String, String> = getAiProviders()
        .mapNotNull { provider ->
            getAiApiKey(provider.id).takeIf { it.isNotBlank() }?.let { provider.id to it }
        }
        .toMap()

    fun restoreAiApiKeys(keys: Map<String, String>) {
        keys.forEach { (provider, key) ->
            if (getAiProviders().any { it.id == provider }) setAiApiKey(provider, key)
        }
    }

    fun resetModelDirectory() {
        prefs.edit().remove(KEY_MODEL_DIRECTORY).apply()
        ModelDirectoryManager.setSoftwareDirectory(null)
    }

    fun resetSoftwareDirectory() = resetModelDirectory()

    /** Rewrites persisted file and file-URI model references after a directory move. */
    fun rewriteModelDirectoryPaths(oldDirectory: File, newDirectory: File) {
        val oldPath = oldDirectory.absoluteFile.path
        val newPath = newDirectory.absoluteFile.path
        if (oldPath == newPath) return
        val editor = prefs.edit()
        prefs.all.forEach { (key, value) ->
            if (value is String && value.contains(oldPath)) {
                editor.putString(key, value.replace(oldPath, newPath))
            }
        }
        editor.apply()
    }

    /** Output folders under the previous software root must be recreated under the new root. */
    fun clearPersistedOutputDirectories() {
        val editor = prefs.edit()
        prefs.all.keys.filter { it.startsWith(KEY_OUTPUT_DIRECTORY_PREFIX) }
            .forEach(editor::remove)
        editor.apply()
    }
    
    /**
     * 获取 AI 平台
     */
    fun getAiProviders(): List<AiProviderConfig.Provider> = AiProviderConfig.providers + getCustomAiProviders()

    fun getAiProviderConfig(provider: String): AiProviderConfig.Provider =
        AiProviderConfig.getProvider(provider, getAiProviders())

    fun isLocalAiProvider(provider: String): Boolean = getAiProviderConfig(provider).isLocal

    private fun getCustomAiProviders(): List<AiProviderConfig.Provider> =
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

    private fun removeAiProviderPreferences(provider: String, editor: SharedPreferences.Editor) {
        listOf(
            KEY_AI_API_KEY, KEY_AI_MODEL, KEY_AI_CUSTOM_BASE_URL, KEY_AI_REASONING_LEVEL,
            KEY_AI_PUNCTUATION_MODEL, KEY_AI_PUNCTUATION_REASONING_LEVEL, KEY_AI_SUBTITLES_PER_REQUEST,
            KEY_AI_LOCAL_TRANSLATION_THINKING, KEY_AI_LOCAL_PUNCTUATION_THINKING
        ).forEach { editor.remove(providerKey(it, provider)) }
        credentialPrefs.edit().remove(providerKey(KEY_AI_API_KEY, provider)).apply()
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

    fun getAiApiKey(provider: String): String {
        val stored = credentialPrefs.getString(providerKey(KEY_AI_API_KEY, provider), "").orEmpty()
        return AiApiKeyStore.decrypt(stored)
    }

    fun setAiApiKey(provider: String, apiKey: String) {
        credentialPrefs.edit()
            .putString(providerKey(KEY_AI_API_KEY, provider), AiApiKeyStore.encrypt(apiKey))
            .apply()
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
            return getLlmModelDisplayName()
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

    fun isAiLocalTranslationThinkingEnabled(provider: String = getAiTranslationProvider()): Boolean =
        prefs.getBoolean(localAiThinkingKey(KEY_AI_LOCAL_TRANSLATION_THINKING, provider), false)

    fun setAiLocalTranslationThinkingEnabled(enabled: Boolean, provider: String = getAiTranslationProvider()) {
        prefs.edit().putBoolean(localAiThinkingKey(KEY_AI_LOCAL_TRANSLATION_THINKING, provider), enabled).apply()
    }

    fun isAiLocalPunctuationThinkingEnabled(provider: String = getAiPunctuationProvider()): Boolean =
        prefs.getBoolean(localAiThinkingKey(KEY_AI_LOCAL_PUNCTUATION_THINKING, provider), false)

    fun setAiLocalPunctuationThinkingEnabled(enabled: Boolean, provider: String = getAiPunctuationProvider()) {
        prefs.edit().putBoolean(localAiThinkingKey(KEY_AI_LOCAL_PUNCTUATION_THINKING, provider), enabled).apply()
    }

    fun getAiReasoningLevel(provider: String = getAiProvider()): AiProviderConfig.ReasoningLevel =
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
        provider: String = getAiProvider()
    ) {
        if (isLocalAiProvider(provider)) return
        prefs.edit().putString(providerKey(KEY_AI_REASONING_LEVEL, provider), level.name).apply()
    }

    fun getAiPunctuationModel(provider: String = getAiPunctuationProvider()): String {
        if (isLocalAiProvider(provider)) {
            return getLlmModelDisplayName()
        }
        val defaultModel = getAiProviderConfig(provider).defaultModel
        return prefs.getString(providerKey(KEY_AI_PUNCTUATION_MODEL, provider), null)
            ?.takeIf { it.isNotBlank() } ?: defaultModel
    }

    fun setAiPunctuationModel(provider: String, model: String) {
        if (isLocalAiProvider(provider)) return
        prefs.edit().putString(providerKey(KEY_AI_PUNCTUATION_MODEL, provider), model).apply()
    }

    fun getAiPunctuationReasoningLevel(provider: String = getAiPunctuationProvider()): AiProviderConfig.ReasoningLevel =
        prefs.getString(providerKey(KEY_AI_PUNCTUATION_REASONING_LEVEL, provider), null)
            ?.let { runCatching { AiProviderConfig.ReasoningLevel.valueOf(it) }.getOrNull() }
            ?: AiProviderConfig.defaultReasoningLevel(getAiProviderConfig(provider).templateId)

    fun setAiPunctuationReasoningLevel(level: AiProviderConfig.ReasoningLevel, provider: String = getAiPunctuationProvider()) {
        if (isLocalAiProvider(provider)) return
        prefs.edit().putString(providerKey(KEY_AI_PUNCTUATION_REASONING_LEVEL, provider), level.name).apply()
    }

    fun getAiBaseUrl(provider: String = getAiProvider()): String {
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
    
    /**
     * 获取波形缓存存放位置
     */
    fun getWaveformCacheLocation(): String =
        prefs.getString(KEY_WAVEFORM_CACHE_LOCATION, WAVEFORM_CACHE_APP) ?: WAVEFORM_CACHE_APP
    
    /**
     * 设置波形缓存存放位置
     */
    fun setWaveformCacheLocation(location: String) {
        prefs.edit().putString(KEY_WAVEFORM_CACHE_LOCATION, location).apply()
    }
    
    /** 获取限定字幕区间播放结束后是否循环。 */
    fun isLoopSelectedSubtitleEnabled(): Boolean =
        prefs.getBoolean(KEY_LOOP_SELECTED_SUBTITLE, false)
    
    /** 设置限定字幕区间播放结束后是否循环。 */
    fun setLoopSelectedSubtitleEnabled(enabled: Boolean) =
        prefs.edit().putBoolean(KEY_LOOP_SELECTED_SUBTITLE, enabled).apply()

    /** 获取播放时是否自动选中播放头经过的字幕。 */
    fun isSelectPlayingSubtitleEnabled(): Boolean =
        prefs.getBoolean(KEY_SELECT_PLAYING_SUBTITLE, false)

    /** 设置播放时是否自动选中播放头经过的字幕。 */
    fun setSelectPlayingSubtitleEnabled(enabled: Boolean) =
        prefs.edit().putBoolean(KEY_SELECT_PLAYING_SUBTITLE, enabled).apply()

    fun isHardwareDecodingEnabled(): Boolean = prefs.getBoolean(KEY_HARDWARE_DECODING, true)

    fun setHardwareDecodingEnabled(enabled: Boolean) =
        prefs.edit().putBoolean(KEY_HARDWARE_DECODING, enabled).apply()

    internal val hardwareDecodingChanges: Flow<Boolean> = callbackFlow {
        val listener = SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
            if (key == KEY_HARDWARE_DECODING || key == null) trySend(isHardwareDecodingEnabled())
        }
        prefs.registerOnSharedPreferenceChangeListener(listener)
        trySend(isHardwareDecodingEnabled())
        awaitClose { prefs.unregisterOnSharedPreferenceChangeListener(listener) }
    }.distinctUntilChanged()

    fun getSubtitleColor(): Int = prefs.getInt(KEY_SUBTITLE_COLOR, DEFAULT_SUBTITLE_COLORS.first())

    fun getRecentSubtitleColors(): List<Int> {
        val saved = runCatching {
            val values = JSONArray(prefs.getString(KEY_RECENT_SUBTITLE_COLORS, "[]"))
            List(values.length()) { values.getInt(it) }
        }.getOrDefault(emptyList())
        return (saved + DEFAULT_SUBTITLE_COLORS).distinct().take(8)
    }

    fun rememberSubtitleColor(color: Int) {
        val recent = (listOf(color) + getRecentSubtitleColors()).distinct().take(8)
        prefs.edit()
            .putInt(KEY_SUBTITLE_COLOR, color)
            .putString(KEY_RECENT_SUBTITLE_COLORS, JSONArray(recent).toString())
            .apply()
    }

    /**
     * 获取 Whisper Encoder 文件路径
     */
    fun getWhisperEncoderPath(): String {
        return prefs.getString(KEY_WHISPER_ENCODER_PATH, "") ?: ""
    }

    /**
     * 设置 Whisper Encoder 文件路径
     */
    fun setWhisperEncoderPath(path: String) {
        prefs.edit().putString(KEY_WHISPER_ENCODER_PATH, path).apply()
    }

    /**
     * 获取 Whisper Decoder 文件路径
     */
    fun getWhisperDecoderPath(): String {
        return prefs.getString(KEY_WHISPER_DECODER_PATH, "") ?: ""
    }

    /**
     * 设置 Whisper Decoder 文件路径
     */
    fun setWhisperDecoderPath(path: String) {
        prefs.edit().putString(KEY_WHISPER_DECODER_PATH, path).apply()
    }

    /**
     * 获取 Whisper Tokens 文件路径
     */
    fun getWhisperTokensPath(): String {
        return prefs.getString(KEY_WHISPER_TOKENS_PATH, "") ?: ""
    }

    /**
     * 设置 Whisper Tokens 文件路径
     */
    fun setWhisperTokensPath(path: String) {
        prefs.edit().putString(KEY_WHISPER_TOKENS_PATH, path).apply()
    }

    fun clearWhisperModelPaths() {
        prefs.edit()
            .putString(KEY_WHISPER_ENCODER_PATH, "")
            .putString(KEY_WHISPER_DECODER_PATH, "")
            .putString(KEY_WHISPER_TOKENS_PATH, "")
            .apply()
    }

    fun getAsrModelType(): String = prefs.getString(KEY_ASR_MODEL_TYPE, ASR_MODEL_SENSEVOICE)
        ?.takeIf { it in ASR_MODEL_TYPES }
        ?: ASR_MODEL_SENSEVOICE

    fun setAsrModelType(type: String) {
        prefs.edit().putString(KEY_ASR_MODEL_TYPE, type).apply()
    }

    fun getSenseVoiceProvider(): String =
        prefs.getString(KEY_SENSEVOICE_PROVIDER, SENSEVOICE_PROVIDER_CPU)
            ?.takeIf { it == SENSEVOICE_PROVIDER_CPU || it == SENSEVOICE_PROVIDER_NPU }
            ?: SENSEVOICE_PROVIDER_CPU

    fun setSenseVoiceProvider(provider: String) {
        val normalized = if (provider == SENSEVOICE_PROVIDER_NPU) {
            SENSEVOICE_PROVIDER_NPU
        } else {
            SENSEVOICE_PROVIDER_CPU
        }
        prefs.edit().putString(KEY_SENSEVOICE_PROVIDER, normalized).apply()
    }

    fun isSenseVoiceParallelRecognitionEnabled(): Boolean =
        prefs.getBoolean(KEY_SENSEVOICE_PARALLEL_RECOGNITION, false)

    fun setSenseVoiceParallelRecognitionEnabled(enabled: Boolean) {
        prefs.edit().putBoolean(KEY_SENSEVOICE_PARALLEL_RECOGNITION, enabled).apply()
    }

    fun getSenseVoiceModelPath(provider: String = getSenseVoiceProvider()): String {
        val key = if (provider == SENSEVOICE_PROVIDER_NPU) {
            KEY_SENSEVOICE_NPU_MODEL_PATH
        } else {
            KEY_SENSEVOICE_MODEL_PATH
        }
        return prefs.getString(key, "") ?: ""
    }

    fun setSenseVoiceModelPath(path: String) {
        val key = if (getSenseVoiceProvider() == SENSEVOICE_PROVIDER_NPU) {
            KEY_SENSEVOICE_NPU_MODEL_PATH
        } else {
            KEY_SENSEVOICE_MODEL_PATH
        }
        prefs.edit().putString(key, path).apply()
    }

    fun getSenseVoiceTokensPath(provider: String = getSenseVoiceProvider()): String {
        val key = if (provider == SENSEVOICE_PROVIDER_NPU) {
            KEY_SENSEVOICE_NPU_TOKENS_PATH
        } else {
            KEY_SENSEVOICE_TOKENS_PATH
        }
        return prefs.getString(key, "") ?: ""
    }

    fun setSenseVoiceTokensPath(path: String) {
        val key = if (getSenseVoiceProvider() == SENSEVOICE_PROVIDER_NPU) {
            KEY_SENSEVOICE_NPU_TOKENS_PATH
        } else {
            KEY_SENSEVOICE_TOKENS_PATH
        }
        prefs.edit().putString(key, path).apply()
    }

    fun getSenseVoiceNpuDurationSeconds(): Int =
        prefs.getInt(KEY_SENSEVOICE_NPU_DURATION_SECONDS, 5).takeIf { it == 10 } ?: 5

    fun setSenseVoiceNpuDurationSeconds(seconds: Int) {
        prefs.edit().putInt(KEY_SENSEVOICE_NPU_DURATION_SECONDS, if (seconds == 10) 10 else 5).apply()
    }

    fun clearSenseVoiceModelPaths(provider: String = getSenseVoiceProvider()) {
        if (provider == SENSEVOICE_PROVIDER_NPU) {
            prefs.edit()
                .putString(KEY_SENSEVOICE_NPU_MODEL_PATH, "")
                .putString(KEY_SENSEVOICE_NPU_TOKENS_PATH, "")
                .apply()
        } else {
            prefs.edit()
                .putString(KEY_SENSEVOICE_MODEL_PATH, "")
                .putString(KEY_SENSEVOICE_TOKENS_PATH, "")
                .apply()
        }
    }

    fun getHaasEncoderPath(): String = prefs.getString(KEY_HAAS_ENCODER_PATH, "") ?: ""

    fun setHaasEncoderPath(path: String) {
        prefs.edit().putString(KEY_HAAS_ENCODER_PATH, path).apply()
    }

    fun getHaasDecoderPath(): String = prefs.getString(KEY_HAAS_DECODER_PATH, "") ?: ""

    fun setHaasDecoderPath(path: String) {
        prefs.edit().putString(KEY_HAAS_DECODER_PATH, path).apply()
    }

    fun getHaasJoinerPath(): String = prefs.getString(KEY_HAAS_JOINER_PATH, "") ?: ""

    fun setHaasJoinerPath(path: String) {
        prefs.edit().putString(KEY_HAAS_JOINER_PATH, path).apply()
    }

    fun getHaasTokensPath(): String = prefs.getString(KEY_HAAS_TOKENS_PATH, "") ?: ""

    fun setHaasTokensPath(path: String) {
        prefs.edit().putString(KEY_HAAS_TOKENS_PATH, path).apply()
    }

    fun clearHaasModelPaths() {
        prefs.edit()
            .putString(KEY_HAAS_ENCODER_PATH, "")
            .putString(KEY_HAAS_DECODER_PATH, "")
            .putString(KEY_HAAS_JOINER_PATH, "")
            .putString(KEY_HAAS_TOKENS_PATH, "")
            .apply()
    }

    fun getParakeetTdtEncoderPath(): String = prefs.getString(KEY_PARAKEET_TDT_ENCODER_PATH, "") ?: ""

    fun setParakeetTdtEncoderPath(path: String) {
        prefs.edit().putString(KEY_PARAKEET_TDT_ENCODER_PATH, path).apply()
    }

    fun getParakeetTdtDecoderPath(): String = prefs.getString(KEY_PARAKEET_TDT_DECODER_PATH, "") ?: ""

    fun setParakeetTdtDecoderPath(path: String) {
        prefs.edit().putString(KEY_PARAKEET_TDT_DECODER_PATH, path).apply()
    }

    fun getParakeetTdtJoinerPath(): String = prefs.getString(KEY_PARAKEET_TDT_JOINER_PATH, "") ?: ""

    fun setParakeetTdtJoinerPath(path: String) {
        prefs.edit().putString(KEY_PARAKEET_TDT_JOINER_PATH, path).apply()
    }

    fun getParakeetTdtTokensPath(): String = prefs.getString(KEY_PARAKEET_TDT_TOKENS_PATH, "") ?: ""

    fun setParakeetTdtTokensPath(path: String) {
        prefs.edit().putString(KEY_PARAKEET_TDT_TOKENS_PATH, path).apply()
    }

    fun clearParakeetTdtModelPaths() {
        prefs.edit()
            .putString(KEY_PARAKEET_TDT_ENCODER_PATH, "")
            .putString(KEY_PARAKEET_TDT_DECODER_PATH, "")
            .putString(KEY_PARAKEET_TDT_JOINER_PATH, "")
            .putString(KEY_PARAKEET_TDT_TOKENS_PATH, "")
            .apply()
    }

    fun getParakeetCtcModelPath(): String = prefs.getString(KEY_PARAKEET_CTC_MODEL_PATH, "") ?: ""

    fun setParakeetCtcModelPath(path: String) {
        prefs.edit().putString(KEY_PARAKEET_CTC_MODEL_PATH, path).apply()
    }

    fun getParakeetCtcTokensPath(): String = prefs.getString(KEY_PARAKEET_CTC_TOKENS_PATH, "") ?: ""

    fun setParakeetCtcTokensPath(path: String) {
        prefs.edit().putString(KEY_PARAKEET_CTC_TOKENS_PATH, path).apply()
    }

    fun clearParakeetCtcModelPaths() {
        prefs.edit()
            .putString(KEY_PARAKEET_CTC_MODEL_PATH, "")
            .putString(KEY_PARAKEET_CTC_TOKENS_PATH, "")
            .apply()
    }

    fun getFunAsrNanoModelPath(): String = prefs.getString(KEY_FUNASR_NANO_MODEL_PATH, "").orEmpty()

    fun setFunAsrNanoModelPath(path: String) {
        prefs.edit().putString(KEY_FUNASR_NANO_MODEL_PATH, path).apply()
    }

    fun clearFunAsrNanoModelPath() = setFunAsrNanoModelPath("")

    fun isQwen3AsrHotwordsEnabled(): Boolean = prefs.getBoolean(KEY_QWEN3_ASR_HOTWORDS_ENABLED, false)

    fun setQwen3AsrHotwordsEnabled(enabled: Boolean) {
        prefs.edit().putBoolean(KEY_QWEN3_ASR_HOTWORDS_ENABLED, enabled).apply()
    }

    fun getQwen3AsrHotwordsText(): String = prefs.getString(KEY_QWEN3_ASR_HOTWORDS_TEXT, "").orEmpty()

    fun setQwen3AsrHotwordsText(text: String) {
        prefs.edit().putString(KEY_QWEN3_ASR_HOTWORDS_TEXT, text).apply()
    }

    fun getQwen3AsrHotwords(): String = if (isQwen3AsrHotwordsEnabled()) {
        getQwen3AsrHotwordsText().lineSequence()
            .map { it.trim() }
            .filter(String::isNotEmpty)
            .joinToString(",")
    } else ""

    fun isFunAsrNanoHotwordsEnabled(): Boolean = prefs.getBoolean(KEY_FUNASR_NANO_HOTWORDS_ENABLED, false)

    fun setFunAsrNanoHotwordsEnabled(enabled: Boolean) {
        prefs.edit().putBoolean(KEY_FUNASR_NANO_HOTWORDS_ENABLED, enabled).apply()
    }

    fun getFunAsrNanoHotwordsText(): String = prefs.getString(KEY_FUNASR_NANO_HOTWORDS_TEXT, "").orEmpty()

    fun setFunAsrNanoHotwordsText(text: String) {
        prefs.edit().putString(KEY_FUNASR_NANO_HOTWORDS_TEXT, text).apply()
    }

    fun getFunAsrNanoHotwords(): String = if (isFunAsrNanoHotwordsEnabled()) {
        getFunAsrNanoHotwordsText().lineSequence()
            .map { it.trim() }
            .filter(String::isNotEmpty)
            .joinToString(",")
    } else ""

    fun getQwen3AsrModelVariant(): String =
        prefs.getString(KEY_QWEN3_ASR_MODEL_VARIANT, ModelDownloader.QWEN3_ASR_0_6B_MODEL.id)
            ?.takeIf { it in ModelDownloader.QWEN3_ASR_MODELS.map(ModelDownloader.Qwen3AsrModelOption::id) }
            ?: ModelDownloader.QWEN3_ASR_0_6B_MODEL.id

    fun setQwen3AsrModelVariant(variant: String) {
        val normalized = variant.takeIf {
            it in ModelDownloader.QWEN3_ASR_MODELS.map(ModelDownloader.Qwen3AsrModelOption::id)
        } ?: ModelDownloader.QWEN3_ASR_0_6B_MODEL.id
        prefs.edit().putString(KEY_QWEN3_ASR_MODEL_VARIANT, normalized).apply()
    }

    private fun qwen3AsrPathKey(key: String, variant: String = getQwen3AsrModelVariant()): String =
        "$key.$variant"

    fun getQwen3AsrEncoderPath(variant: String = getQwen3AsrModelVariant()): String =
        prefs.getString(qwen3AsrPathKey(KEY_QWEN3_ASR_ENCODER_PATH, variant), "") ?: ""

    fun setQwen3AsrEncoderPath(path: String, variant: String = getQwen3AsrModelVariant()) {
        prefs.edit().putString(qwen3AsrPathKey(KEY_QWEN3_ASR_ENCODER_PATH, variant), path).apply()
    }

    fun getQwen3AsrDecoderPath(variant: String = getQwen3AsrModelVariant()): String =
        prefs.getString(qwen3AsrPathKey(KEY_QWEN3_ASR_DECODER_PATH, variant), "") ?: ""

    fun setQwen3AsrDecoderPath(path: String, variant: String = getQwen3AsrModelVariant()) {
        prefs.edit().putString(qwen3AsrPathKey(KEY_QWEN3_ASR_DECODER_PATH, variant), path).apply()
    }

    fun getQwen3AsrConvFrontendPath(variant: String = getQwen3AsrModelVariant()): String =
        prefs.getString(qwen3AsrPathKey(KEY_QWEN3_ASR_CONV_FRONTEND_PATH, variant), "") ?: ""

    fun setQwen3AsrConvFrontendPath(path: String, variant: String = getQwen3AsrModelVariant()) {
        prefs.edit().putString(qwen3AsrPathKey(KEY_QWEN3_ASR_CONV_FRONTEND_PATH, variant), path).apply()
    }

    internal fun getSelectedQwen3AsrTokenizerPath(variant: String = getQwen3AsrModelVariant()): String =
        prefs.getString(qwen3AsrPathKey(KEY_QWEN3_ASR_TOKENIZER_PATH, variant), "") ?: ""

    fun getQwen3AsrTokenizerPath(variant: String = getQwen3AsrModelVariant()): String {
        val selected = getSelectedQwen3AsrTokenizerPath(variant)
        val shared = Qwen3ForcedAlignerModelFiles.sharedTokenizerDirectory(getModelDirectory())
        if (QwenHuggingFaceTokenizer.hasRequiredFiles(shared) &&
            (selected.isBlank() || !QwenHuggingFaceTokenizer.hasRequiredFiles(PickedUriAccess.file(Uri.parse(selected))))
        ) {
            return Uri.fromFile(shared).toString()
        }
        return selected
    }

    fun setQwen3AsrTokenizerPath(path: String, variant: String = getQwen3AsrModelVariant()) {
        prefs.edit().putString(qwen3AsrPathKey(KEY_QWEN3_ASR_TOKENIZER_PATH, variant), path).apply()
    }

    fun clearQwen3AsrModelPaths(variant: String = getQwen3AsrModelVariant()) {
        prefs.edit()
            .putString(qwen3AsrPathKey(KEY_QWEN3_ASR_ENCODER_PATH, variant), "")
            .putString(qwen3AsrPathKey(KEY_QWEN3_ASR_DECODER_PATH, variant), "")
            .putString(qwen3AsrPathKey(KEY_QWEN3_ASR_CONV_FRONTEND_PATH, variant), "")
            .putString(qwen3AsrPathKey(KEY_QWEN3_ASR_TOKENIZER_PATH, variant), "")
            .apply()
    }

    /** Selected local Qwen3-ForcedAligner ONNX graph. */
    fun getQwen3ForcedAlignerPath(): String =
        prefs.getString(KEY_QWEN3_FORCED_ALIGNER_PATH, "") ?: ""

    fun setQwen3ForcedAlignerPath(path: String) {
        prefs.edit().putString(KEY_QWEN3_FORCED_ALIGNER_PATH, path).apply()
    }

    fun clearQwen3ForcedAlignerPath() {
        prefs.edit().putString(KEY_QWEN3_FORCED_ALIGNER_PATH, "").apply()
    }

    /**
     * 获取 VAD 模型文件路径
     */
    fun getVadModelPath(): String {
        return prefs.getString(KEY_VAD_MODEL_PATH, "") ?: ""
    }

    /**
     * 设置 VAD 模型文件路径
     */
    fun setVadModelPath(path: String) {
        prefs.edit().putString(KEY_VAD_MODEL_PATH, path).apply()
    }

    fun getLlmModelPath(): String = getLlmModelPath(getLlmModelFamily())

    /** Returns the selected path for a specific local LLM family. */
    fun getLlmModelPath(family: String): String {
        val key = llmModelPathKey(family) ?: return ""
        return prefs.getString(key, "") ?: ""
    }

    /** Returns the selected local LLM family. */
    fun getLlmModelFamily(): String {
        val stored = prefs.getString(KEY_LLM_MODEL_FAMILY, null)
            ?.takeIf(LLM_MODEL_FAMILIES::contains)
        if (stored != null) return stored

        return LLM_MODEL_INDEX_TRANSLATE
    }

    fun setLlmModelFamily(family: String) {
        val normalized = family.trim().lowercase()
        require(normalized in LLM_MODEL_FAMILIES) { "不支持的 LLM 模型类型" }
        prefs.edit().putString(KEY_LLM_MODEL_FAMILY, normalized).apply()
    }

    /** Infers a model family from a persisted file/content URI, when the name is recognizable. */
    fun inferLlmModelFamily(path: String): String? {
        val normalized = path.lowercase()
        return when {
            normalized.contains("gemma-4") || normalized.contains("gemma4") -> LLM_MODEL_GEMMA4
            normalized.contains("index-translate") || normalized.contains("index_translate") ->
                LLM_MODEL_INDEX_TRANSLATE
            else -> null
        }
    }

    /** User-visible name of the currently selected local LLM model. */
    fun getLlmModelDisplayName(): String {
        val path = getLlmModelPath().takeIf(String::isNotBlank) ?: return ""
        return UriDisplayName.of(appContext, android.net.Uri.parse(path))
    }

    fun setLlmModelPath(path: String) = setLlmModelPath(getLlmModelFamily(), path)

    fun setLlmModelPath(family: String, path: String) {
        val key = llmModelPathKey(family) ?: return
        prefs.edit().putString(key, path).apply()
    }

    fun clearLlmModelPath() = clearLlmModelPath(getLlmModelFamily())

    fun clearLlmModelPath(family: String) {
        llmModelPathKey(family)?.let { key -> prefs.edit().remove(key).apply() }
    }

    private fun llmModelPathKey(family: String): String? = when (family) {
        LLM_MODEL_INDEX_TRANSLATE -> KEY_LLM_MODEL_PATH_INDEX_TRANSLATE
        LLM_MODEL_GEMMA4 -> KEY_LLM_MODEL_PATH_GEMMA4
        LLM_MODEL_CUSTOM -> KEY_LLM_MODEL_PATH_CUSTOM
        else -> null
    }

    fun isLlmRepackEnabled(): Boolean = prefs.getBoolean(KEY_LLM_REPACK_ENABLED, true)

    fun setLlmRepackEnabled(enabled: Boolean) {
        prefs.edit().putBoolean(KEY_LLM_REPACK_ENABLED, enabled).apply()
    }

    fun getLlmContextSize(): Int = prefs.getInt(KEY_LLM_CONTEXT_SIZE, 2048)
        .coerceIn(1024, 32768)

    fun setLlmContextSize(size: Int) {
        prefs.edit().putInt(KEY_LLM_CONTEXT_SIZE, size.coerceIn(1024, 32768)).apply()
    }

    fun getLlmThinkingBudget(): Int {
        val contextSize = getLlmContextSize()
        return prefs.getInt(KEY_LLM_THINKING_BUDGET, contextSize / 4)
            .coerceIn(64, contextSize)
    }

    fun setLlmThinkingBudget(tokens: Int) {
        prefs.edit().putInt(
            KEY_LLM_THINKING_BUDGET,
            tokens.coerceIn(64, getLlmContextSize())
        ).apply()
    }

    fun getLlmTemperature(): Float = prefs.getFloat(KEY_LLM_TEMPERATURE, 0.8f)
        .coerceIn(0f, 2f)

    fun setLlmTemperature(value: Float) {
        prefs.edit().putFloat(KEY_LLM_TEMPERATURE, value.coerceIn(0f, 2f)).apply()
    }

    fun getLlmTopP(): Float = prefs.getFloat(KEY_LLM_TOP_P, 0.95f)
        .coerceIn(0f, 1f)

    fun setLlmTopP(value: Float) {
        prefs.edit().putFloat(KEY_LLM_TOP_P, value.coerceIn(0f, 1f)).apply()
    }

    fun getLlmRepetitionPenalty(): Float = prefs.getFloat(KEY_LLM_REPETITION_PENALTY, 1.0f)
        .coerceIn(1f, 2f)

    fun setLlmRepetitionPenalty(value: Float) {
        prefs.edit().putFloat(KEY_LLM_REPETITION_PENALTY, value.coerceIn(1f, 2f)).apply()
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

    /**
     * 是否使用内置 VAD 模型
     */
    fun isVadUseBuiltInModel(): Boolean {
        return if (prefs.contains(KEY_VAD_USE_BUILT_IN_MODEL)) {
            prefs.getBoolean(KEY_VAD_USE_BUILT_IN_MODEL, true)
        } else {
            getVadModelPath().isBlank()
        }
    }

    /**
     * 设置是否使用内置 VAD 模型
     */
    fun setVadUseBuiltInModel(useBuiltIn: Boolean) {
        prefs.edit().putBoolean(KEY_VAD_USE_BUILT_IN_MODEL, useBuiltIn).apply()
    }

    /**
     * 获取 VAD 阈值
     */
    fun getVadThreshold(): Float {
        return normalizeVadThreshold(prefs.getFloat(KEY_VAD_THRESHOLD, 0.3f))
    }

    /**
     * 设置 VAD 阈值
     */
    fun setVadThreshold(threshold: Float) {
        prefs.edit().putFloat(KEY_VAD_THRESHOLD, normalizeVadThreshold(threshold)).apply()
    }

    /**
     * 获取 VAD 最小静音时长
     */
    fun getVadMinSilenceDuration(): Float {
        return normalizeVadValue(
            prefs.getFloat(KEY_VAD_MIN_SILENCE_DURATION, 0.3f),
            step = 0.01f,
            min = 0.01f,
            max = 2.0f
        )
    }

    /**
     * 设置 VAD 最小静音时长
     */
    fun setVadMinSilenceDuration(duration: Float) {
        val normalized = normalizeVadValue(duration, step = 0.01f, min = 0.01f, max = 2.0f)
        prefs.edit().putFloat(KEY_VAD_MIN_SILENCE_DURATION, normalized).apply()
    }

    /**
     * 获取 VAD 最小语音时长
     */
    fun getVadMinSpeechDuration(): Float {
        return normalizeVadValue(
            prefs.getFloat(KEY_VAD_MIN_SPEECH_DURATION, 0.25f),
            step = 0.01f,
            min = 0.01f,
            max = 1.0f
        )
    }

    /**
     * 设置 VAD 最小语音时长
     */
    fun setVadMinSpeechDuration(duration: Float) {
        val normalized = normalizeVadValue(duration, step = 0.01f, min = 0.01f, max = 1.0f)
        prefs.edit().putFloat(KEY_VAD_MIN_SPEECH_DURATION, normalized).apply()
    }

    /**
     * 获取 VAD 最大语音时长
     */
    fun getVadMaxSpeechDuration(): Float {
        return normalizeVadValue(
            prefs.getFloat(KEY_VAD_MAX_SPEECH_DURATION, 10.0f),
            step = 1.0f,
            min = 1.0f,
            max = 60.0f
        )
    }

    /**
     * 设置 VAD 最大语音时长
     */
    fun setVadMaxSpeechDuration(duration: Float) {
        val normalized = normalizeVadValue(duration, step = 1.0f, min = 1.0f, max = 60.0f)
        prefs.edit().putFloat(KEY_VAD_MAX_SPEECH_DURATION, normalized).apply()
    }

    private fun timelineModel(type: String = getAsrModelType()): String? = when (type) {
        ASR_MODEL_SENSEVOICE -> ASR_MODEL_SENSEVOICE
        ASR_MODEL_HAAS -> ASR_MODEL_HAAS
        ASR_MODEL_PARAKEET_TDT, ASR_MODEL_PARAKEET_CTC_JA -> "parakeet"
        ASR_MODEL_QWEN3_ASR -> ASR_MODEL_QWEN3_ASR
        ASR_MODEL_FUNASR_NANO -> ASR_MODEL_FUNASR_NANO
        else -> null
    }

    private fun timelineKey(name: String, type: String = getAsrModelType()): String? =
        timelineModel(type)?.let { "$KEY_ASR_TIMELINE_PREFIX${it}_$name" }

    fun isAsrVadTimestampEnabled(type: String = getAsrModelType()): Boolean {
        val key = timelineKey("vad_enabled", type) ?: return true
        val default = when (type) {
            ASR_MODEL_SENSEVOICE, ASR_MODEL_QWEN3_ASR, ASR_MODEL_FUNASR_NANO -> false
            else -> true
        }
        return prefs.getBoolean(key, default)
    }

    fun setAsrVadTimestampEnabled(type: String, enabled: Boolean) {
        timelineKey("vad_enabled", type)?.let { prefs.edit().putBoolean(it, enabled).apply() }
    }

    fun getSpeechFixedSegmentSeconds(type: String = getAsrModelType()): Int {
        val key = timelineKey("fixed_segment_seconds", type)
        val fallback = when {
            type == ASR_MODEL_HAAS || type == ASR_MODEL_PARAKEET_TDT || type == ASR_MODEL_PARAKEET_CTC_JA -> 5
            type == ASR_MODEL_SENSEVOICE || type == ASR_MODEL_QWEN3_ASR || type == ASR_MODEL_FUNASR_NANO -> 7
            type == ASR_MODEL_WHISPER ->
                prefs.getInt(KEY_STT_FIXED_SEGMENT_SECONDS, 30)
            else -> 30
        }
        return (key?.let { prefs.getInt(it, fallback) } ?: fallback)
            .coerceIn(getSpeechFixedSegmentSecondsRange(type))
    }

    private fun getSpeechFixedSegmentSecondsRange(type: String): IntRange =
        if (type == ASR_MODEL_WHISPER) 5..120 else FIXED_SEGMENT_SECONDS_RANGE

    fun setSpeechFixedSegmentSeconds(seconds: Int, type: String = getAsrModelType()) {
        val key = timelineKey("fixed_segment_seconds", type)
            ?: if (type == ASR_MODEL_WHISPER) KEY_STT_FIXED_SEGMENT_SECONDS else null
        key?.let {
            prefs.edit().putInt(it, seconds.coerceIn(getSpeechFixedSegmentSecondsRange(type))).apply()
        }
    }

    fun isSpeechFixedVadSegmentationEnabled(type: String = getAsrModelType()): Boolean {
        val key = timelineKey("fixed_vad_segmentation", type) ?: return false
        return prefs.getBoolean(key, true)
    }

    fun setSpeechFixedVadSegmentationEnabled(type: String, enabled: Boolean) {
        timelineKey("fixed_vad_segmentation", type)?.let {
            prefs.edit().putBoolean(it, enabled).apply()
        }
    }

    fun isSpeechVadDynamicPaddingEnabled(type: String = getAsrModelType()): Boolean {
        val key = speechVadDynamicPaddingKey(type)
            ?: return prefs.getBoolean(KEY_STT_VAD_DYNAMIC_PADDING_ENABLED, true)
        return prefs.getBoolean(
            key,
            prefs.getBoolean(KEY_STT_VAD_DYNAMIC_PADDING_ENABLED, true)
        )
    }

    fun setSpeechVadDynamicPaddingEnabled(
        enabled: Boolean,
        type: String = getAsrModelType()
    ) {
        val key = speechVadDynamicPaddingKey(type) ?: return
        prefs.edit().putBoolean(key, enabled).apply()
    }

    private fun speechVadDynamicPaddingKey(type: String): String? = when (type) {
        ASR_MODEL_WHISPER -> "${KEY_ASR_TIMELINE_PREFIX}${ASR_MODEL_WHISPER}_dynamic_padding_enabled"
        else -> timelineKey("dynamic_padding_enabled", type)
    }

    fun isSpeechVadMergeEnabled(): Boolean {
        return prefs.getBoolean(KEY_STT_VAD_MERGE_ENABLED, false)
    }

    fun setSpeechVadMergeEnabled(enabled: Boolean) {
        prefs.edit().putBoolean(KEY_STT_VAD_MERGE_ENABLED, enabled).apply()
    }

    fun getSpeechVadMergeGapMs(): Int {
        return prefs.getInt(KEY_STT_VAD_MERGE_GAP_MS, 200).coerceIn(0, 5000)
    }

    fun setSpeechVadMergeGapMs(gapMs: Int) {
        prefs.edit().putInt(KEY_STT_VAD_MERGE_GAP_MS, gapMs.coerceIn(0, 5000)).apply()
    }

    fun getSpeechSecondaryVadMode(): String {
        return prefs.getString(KEY_STT_SECONDARY_VAD_MODE, SECONDARY_VAD_MODE_NONE)
            ?.takeIf {
                it == SECONDARY_VAD_MODE_NONE ||
                    it == SECONDARY_VAD_MODE_UNCOVERED ||
                    it == SECONDARY_VAD_MODE_WITHIN_SEGMENTS
            }
            ?: SECONDARY_VAD_MODE_NONE
    }

    fun setSpeechSecondaryVadMode(mode: String) {
        val normalized = mode.takeIf {
            it == SECONDARY_VAD_MODE_NONE ||
                it == SECONDARY_VAD_MODE_UNCOVERED ||
                it == SECONDARY_VAD_MODE_WITHIN_SEGMENTS
        } ?: SECONDARY_VAD_MODE_NONE
        prefs.edit().putString(KEY_STT_SECONDARY_VAD_MODE, normalized).apply()
    }

    fun getSpeechSecondaryVadThreshold(): Float {
        return normalizeSecondaryVadThreshold(
            prefs.getFloat(KEY_STT_SECONDARY_VAD_THRESHOLD, 0.2f)
        )
    }

    fun setSpeechSecondaryVadThreshold(threshold: Float) {
        prefs.edit()
            .putFloat(KEY_STT_SECONDARY_VAD_THRESHOLD, normalizeSecondaryVadThreshold(threshold))
            .apply()
    }

    fun getSpeechSecondaryVadMinSilenceDuration(): Float {
        return prefs.getFloat(KEY_STT_SECONDARY_VAD_MIN_SILENCE_DURATION, 0.1f)
            .coerceIn(0.01f, 2.0f)
    }

    fun setSpeechSecondaryVadMinSilenceDuration(duration: Float) {
        prefs.edit()
            .putFloat(KEY_STT_SECONDARY_VAD_MIN_SILENCE_DURATION, duration.coerceIn(0.01f, 2.0f))
            .apply()
    }

    fun getSpeechSecondaryVadMinSpeechDuration(): Float {
        return prefs.getFloat(KEY_STT_SECONDARY_VAD_MIN_SPEECH_DURATION, 0.1f)
            .coerceIn(0.01f, 1.0f)
    }

    fun setSpeechSecondaryVadMinSpeechDuration(duration: Float) {
        prefs.edit()
            .putFloat(KEY_STT_SECONDARY_VAD_MIN_SPEECH_DURATION, duration.coerceIn(0.01f, 1.0f))
            .apply()
    }

    fun getSpeechSecondaryVadMaxSpeechDuration(): Float {
        return prefs.getFloat(KEY_STT_SECONDARY_VAD_MAX_SPEECH_DURATION, 5.0f)
            .coerceIn(1.0f, 60.0f)
    }

    fun setSpeechSecondaryVadMaxSpeechDuration(duration: Float) {
        prefs.edit()
            .putFloat(KEY_STT_SECONDARY_VAD_MAX_SPEECH_DURATION, duration.coerceIn(1.0f, 60.0f))
            .apply()
    }

    fun isSpeechSecondaryVadMergeEnabled(): Boolean {
        return prefs.getBoolean(KEY_STT_SECONDARY_VAD_MERGE_ENABLED, false)
    }

    fun setSpeechSecondaryVadMergeEnabled(enabled: Boolean) {
        prefs.edit().putBoolean(KEY_STT_SECONDARY_VAD_MERGE_ENABLED, enabled).apply()
    }

    fun getSpeechSecondaryVadMergeGapMs(): Int {
        return prefs.getInt(KEY_STT_SECONDARY_VAD_MERGE_GAP_MS, 200).coerceIn(0, 5000)
    }

    fun setSpeechSecondaryVadMergeGapMs(gapMs: Int) {
        prefs.edit().putInt(KEY_STT_SECONDARY_VAD_MERGE_GAP_MS, gapMs.coerceIn(0, 5000)).apply()
    }

    fun getSpeechWhisperThreads(): Int {
        return prefs.getInt(KEY_STT_WHISPER_THREADS, 4)
    }

    fun setSpeechWhisperThreads(threads: Int) {
        prefs.edit().putInt(KEY_STT_WHISPER_THREADS, threads.coerceIn(1, 8)).apply()
    }

    fun isSpeechHotwordsEnabled(): Boolean {
        return prefs.getBoolean(KEY_STT_HOTWORDS_ENABLED, false)
    }

    fun setSpeechHotwordsEnabled(enabled: Boolean) {
        prefs.edit().putBoolean(KEY_STT_HOTWORDS_ENABLED, enabled).apply()
    }

    fun getSpeechHotwords(): String {
        return prefs.getString(KEY_STT_HOTWORDS, "") ?: ""
    }

    fun setSpeechHotwords(hotwords: String) {
        prefs.edit().putString(KEY_STT_HOTWORDS, hotwords).apply()
    }

    fun getSpeechHotwordsScore(): Float {
        return prefs.getFloat(KEY_STT_HOTWORDS_SCORE, 1.5f)
    }

    fun setSpeechHotwordsScore(score: Float) {
        prefs.edit().putFloat(KEY_STT_HOTWORDS_SCORE, score.coerceIn(0.5f, 5.0f)).apply()
    }

    fun isSpeechTokenTimestampEnabled(type: String = getAsrModelType()): Boolean {
        if (isAsrVadTimestampEnabled(type)) return false
        if (isSenseVoiceTimelineEnabled(type)) return false
        return tokenTimestampPreference(type)
    }

    // VAD and SenseVoice temporarily mask the underlying choices. Back up the choices themselves.
    private fun tokenTimestampPreference(type: String): Boolean {
        val key = timelineKey("token_enabled", type) ?: return false
        val fallback = when (type) {
            ASR_MODEL_SENSEVOICE -> prefs.getBoolean(KEY_STT_TOKEN_TIMESTAMP_ENABLED, true)
            ASR_MODEL_HAAS, ASR_MODEL_QWEN3_ASR, ASR_MODEL_FUNASR_NANO -> true
            else -> false
        }
        return prefs.getBoolean(key, fallback)
    }

    fun setSpeechTokenTimestampEnabled(enabled: Boolean, type: String = getAsrModelType()) {
        val key = timelineKey("token_enabled", type) ?: return
        val editor = prefs.edit().putBoolean(key, enabled)
        if (enabled) {
            senseVoiceTimelineKey(type)?.let { editor.putBoolean(it, false) }
        }
        editor.apply()
    }

    private fun senseVoiceTimelineKey(type: String): String? = when (type) {
        ASR_MODEL_QWEN3_ASR -> KEY_QWEN3_ASR_SENSEVOICE_TIMELINE_ENABLED
        ASR_MODEL_FUNASR_NANO -> KEY_FUNASR_NANO_SENSEVOICE_TIMELINE_ENABLED
        else -> null
    }

    fun isSenseVoiceTimelineEnabled(type: String): Boolean =
        !isAsrVadTimestampEnabled(type) && senseVoiceTimelinePreference(type)

    private fun senseVoiceTimelinePreference(type: String): Boolean {
        val key = senseVoiceTimelineKey(type) ?: return false
        return prefs.getBoolean(key, type == ASR_MODEL_QWEN3_ASR)
    }

    fun setSenseVoiceTimelineEnabled(type: String, enabled: Boolean) {
        val key = senseVoiceTimelineKey(type) ?: return
        val editor = prefs.edit().putBoolean(key, enabled)
        if (enabled) {
            timelineKey("token_enabled", type)?.let { editor.putBoolean(it, false) }
        }
        editor.apply()
    }

    fun isQwen3AsrSenseVoiceTimelineEnabled(): Boolean = isSenseVoiceTimelineEnabled(ASR_MODEL_QWEN3_ASR)

    fun setQwen3AsrSenseVoiceTimelineEnabled(enabled: Boolean) =
        setSenseVoiceTimelineEnabled(ASR_MODEL_QWEN3_ASR, enabled)

    fun isSpeechTokenTimestampMergeEnabled(type: String = getAsrModelType()): Boolean {
        val key = timelineKey("token_merge_enabled", type) ?: return false
        val fallback = if (type == ASR_MODEL_SENSEVOICE) {
            prefs.getBoolean(KEY_STT_TOKEN_TIMESTAMP_MERGE_ENABLED, true)
        } else true
        return prefs.getBoolean(key, fallback)
    }

    fun setSpeechTokenTimestampMergeEnabled(enabled: Boolean, type: String = getAsrModelType()) {
        timelineKey("token_merge_enabled", type)?.let { prefs.edit().putBoolean(it, enabled).apply() }
    }

    fun getSpeechTokenTimestampMergeGapMs(type: String = getAsrModelType()): Int {
        val key = timelineKey("token_merge_gap_ms", type) ?: return 500
        val fallback = if (type == ASR_MODEL_SENSEVOICE) {
            prefs.getInt(KEY_STT_TOKEN_TIMESTAMP_MERGE_GAP_MS, 500)
        } else 500
        return prefs.getInt(key, fallback).coerceIn(0, 5000)
    }

    fun setSpeechTokenTimestampMergeGapMs(gapMs: Int, type: String = getAsrModelType()) {
        timelineKey("token_merge_gap_ms", type)?.let {
            prefs.edit().putInt(it, gapMs.coerceIn(0, 5000)).apply()
        }
    }

    fun isSpeechTokenTimestampSmartMergeEnabled(type: String = getAsrModelType()): Boolean =
        timelineKey("token_smart_merge_enabled", type)?.let { prefs.getBoolean(it, true) } ?: true

    fun setSpeechTokenTimestampSmartMergeEnabled(enabled: Boolean, type: String = getAsrModelType()) {
        timelineKey("token_smart_merge_enabled", type)?.let { prefs.edit().putBoolean(it, enabled).apply() }
    }

    fun isSpeechTokenTimestampLongSegmentFilterEnabled(type: String = getAsrModelType()): Boolean =
        timelineKey("token_merge_length_filter_enabled", type)?.let { prefs.getBoolean(it, true) } ?: true

    fun setSpeechTokenTimestampLongSegmentFilterEnabled(enabled: Boolean, type: String = getAsrModelType()) {
        timelineKey("token_merge_length_filter_enabled", type)?.let { prefs.edit().putBoolean(it, enabled).apply() }
    }

    fun isSpeechTokenTimestampPunctuationSplitEnabled(type: String = getAsrModelType()): Boolean =
        timelineKey("token_merge_punctuation_split_enabled", type)?.let { prefs.getBoolean(it, true) } ?: true

    fun setSpeechTokenTimestampPunctuationSplitEnabled(enabled: Boolean, type: String = getAsrModelType()) {
        timelineKey("token_merge_punctuation_split_enabled", type)?.let { prefs.edit().putBoolean(it, enabled).apply() }
    }

    fun getSpeechTokenTimestampSplitPunctuation(type: String = getAsrModelType()): List<String> {
        val key = timelineKey("token_merge_split_punctuation", type) ?: return AsrPunctuationOptions.defaults.toList()
        val stored = prefs.getString(key, null) ?: return AsrPunctuationOptions.defaults.toList()
        return runCatching {
            val selected = JSONArray(stored).let { array ->
                buildSet {
                    for (index in 0 until array.length()) add(array.getString(index))
                }
            }
            AsrPunctuationOptions.choices.filter { it in selected }
        }.getOrDefault(AsrPunctuationOptions.defaults.toList())
    }

    fun setSpeechTokenTimestampSplitPunctuation(punctuation: Collection<String>, type: String = getAsrModelType()) {
        val key = timelineKey("token_merge_split_punctuation", type) ?: return
        val selected = punctuation.toSet()
        val stored = JSONArray().apply {
            AsrPunctuationOptions.choices.filter { it in selected }.forEach(::put)
        }
        prefs.edit().putString(key, stored.toString()).apply()
    }

    fun getSpeechTokenTimestampMergeMaxCharacters(type: String = getAsrModelType()): Int =
        timelineKey("token_merge_max_characters", type)?.let { prefs.getInt(it, 25).coerceIn(15, 50) } ?: 25

    fun setSpeechTokenTimestampMergeMaxCharacters(count: Int, type: String = getAsrModelType()) {
        timelineKey("token_merge_max_characters", type)?.let {
            prefs.edit().putInt(it, count.coerceIn(15, 50)).apply()
        }
    }

    fun speechTokenTimestampMergeSummary(type: String = getAsrModelType()): String = buildString {
        if (isSpeechTokenTimestampSmartMergeEnabled(type)) {
            append("智能合并 0–${getSpeechTokenTimestampMergeGapMs(type)}ms，每轮增加 1ms")
            if (isSpeechTokenTimestampLongSegmentFilterEnabled(type)) {
                append("，目标 ${getSpeechTokenTimestampMergeMaxCharacters(type)} 字")
            }
            if (isSpeechTokenTimestampPunctuationSplitEnabled(type)) {
                append("，按标点切分")
            }
        } else {
            append("最大间隔 ${getSpeechTokenTimestampMergeGapMs(type)}ms")
        }
    }

    fun getQuickTranscribeSourceLanguage(): String =
        transcriptionLanguageLabel(getQuickTranscribeSourceLanguageId())

    fun setQuickTranscribeSourceLanguage(language: String) {
        require(AsrLanguageCatalog.isKnownLabel(language))
        setQuickTranscribeSourceLanguageId(AsrLanguageCatalog.idForLabel(language))
    }

    fun getQuickTranscribeSourceLanguageId(): String {
        val stored = prefs.getString(KEY_QUICK_TRANSCRIBE_SOURCE_LANGUAGE, null)
        return when {
            stored != null && AsrLanguageCatalog.isKnownId(stored) -> stored
            stored != null && AsrLanguageCatalog.isKnownLabel(stored) ->
                AsrLanguageCatalog.idForLabel(stored)
            else -> AsrLanguageCatalog.automatic.id
        }
    }

    fun setQuickTranscribeSourceLanguageId(languageId: String) {
        require(AsrLanguageCatalog.isKnownId(languageId))
        prefs.edit().putString(KEY_QUICK_TRANSCRIBE_SOURCE_LANGUAGE, languageId).apply()
    }

    fun transcriptionLanguageLabel(languageId: String): String = AsrLanguageCatalog.labelForId(languageId)

    fun getThemeMode(): String {
        return prefs.getString(KEY_THEME_MODE, THEME_SYSTEM) ?: THEME_SYSTEM
    }

    fun setThemeMode(mode: String) {
        prefs.edit().putString(KEY_THEME_MODE, mode).apply()
    }

    fun shouldCheckUpdatesOnStartup(): Boolean {
        return prefs.getBoolean(KEY_CHECK_UPDATES_ON_STARTUP, true)
    }

    fun setCheckUpdatesOnStartup(enabled: Boolean) {
        prefs.edit().putBoolean(KEY_CHECK_UPDATES_ON_STARTUP, enabled).apply()
    }

    /** 是否在重新打开工具时恢复用户上次选择的输出目录。 */
    fun isOutputDirectoryPersistenceEnabled(): Boolean {
        return prefs.getBoolean(KEY_PRESERVE_OUTPUT_DIRECTORIES, false)
    }

    fun setOutputDirectoryPersistenceEnabled(enabled: Boolean) {
        // 该设置会直接影响各工具启动时的目录选择，点击后立即落盘，避免快速退出应用时丢失。
        prefs.edit().putBoolean(KEY_PRESERVE_OUTPUT_DIRECTORIES, enabled).commit()
    }

    /**
     * 获取指定工具上次选择的输出目录 URI。关闭“输出目录保持”时始终不恢复。
     */
    fun getPersistedOutputDirectory(tool: String): String? {
        if (!isOutputDirectoryPersistenceEnabled()) return null
        return prefs.getString(outputDirectoryKey(tool), null)?.takeIf { it.isNotBlank() }
    }

    /** 仅在“输出目录保持”开启时记录指定工具的输出目录。 */
    fun setPersistedOutputDirectory(tool: String, uri: String) {
        if (!isOutputDirectoryPersistenceEnabled()) return
        prefs.edit().putString(outputDirectoryKey(tool), uri).apply()
    }

    fun isSaveToSourceDirectoryEnabled(tool: String): Boolean =
        prefs.getBoolean(saveToSourceDirectoryKey(tool), false)

    fun setSaveToSourceDirectoryEnabled(tool: String, enabled: Boolean) {
        prefs.edit().putBoolean(saveToSourceDirectoryKey(tool), enabled).apply()
    }

    /** Zero processes all files in the queue. */
    fun getAiSubtitleConcurrentFiles(): Int =
        prefs.getInt(KEY_AI_SUBTITLE_CONCURRENT_FILES, 1).takeIf { it >= 0 } ?: 1

    fun setAiSubtitleConcurrentFiles(count: Int) {
        require(count >= 0)
        prefs.edit().putInt(KEY_AI_SUBTITLE_CONCURRENT_FILES, count).apply()
    }

    fun isShowAllFileTypesEnabled(): Boolean =
        prefs.getBoolean(KEY_SHOW_ALL_FILE_TYPES, true)

    fun setShowAllFileTypesEnabled(enabled: Boolean) {
        prefs.edit().putBoolean(KEY_SHOW_ALL_FILE_TYPES, enabled).apply()
    }

    fun isShowHiddenFilesEnabled(): Boolean =
        prefs.getBoolean(KEY_SHOW_HIDDEN_FILES, false)

    fun setShowHiddenFilesEnabled(enabled: Boolean) {
        prefs.edit().putBoolean(KEY_SHOW_HIDDEN_FILES, enabled).apply()
    }

    fun isShowFullFileNamesEnabled(): Boolean =
        prefs.getBoolean(KEY_SHOW_FULL_FILE_NAMES, true)

    fun setShowFullFileNamesEnabled(enabled: Boolean) {
        prefs.edit().putBoolean(KEY_SHOW_FULL_FILE_NAMES, enabled).apply()
    }

    fun getFileSortField(): com.subtitleedit.model.FileSortField = runCatching {
        com.subtitleedit.model.FileSortField.valueOf(
            prefs.getString(KEY_FILE_SORT_FIELD, null) ?: com.subtitleedit.model.FileSortField.NAME.name
        )
    }.getOrDefault(com.subtitleedit.model.FileSortField.NAME)

    fun setFileSortField(field: com.subtitleedit.model.FileSortField) {
        prefs.edit().putString(KEY_FILE_SORT_FIELD, field.name).apply()
    }

    fun getFileSortDirection(): com.subtitleedit.model.FileSortDirection = runCatching {
        com.subtitleedit.model.FileSortDirection.valueOf(
            prefs.getString(KEY_FILE_SORT_DIRECTION, null)
                ?: com.subtitleedit.model.FileSortDirection.ASCENDING.name
        )
    }.getOrDefault(com.subtitleedit.model.FileSortDirection.ASCENDING)

    fun setFileSortDirection(direction: com.subtitleedit.model.FileSortDirection) {
        prefs.edit().putString(KEY_FILE_SORT_DIRECTION, direction.name).apply()
    }

    fun getFileViewMode(): com.subtitleedit.model.FileBrowserViewMode = runCatching {
        com.subtitleedit.model.FileBrowserViewMode.valueOf(
            prefs.getString(KEY_FILE_VIEW_MODE, null) ?: com.subtitleedit.model.FileBrowserViewMode.DETAILED.name
        )
    }.getOrDefault(com.subtitleedit.model.FileBrowserViewMode.DETAILED)

    fun setFileViewMode(mode: com.subtitleedit.model.FileBrowserViewMode) {
        prefs.edit().putString(KEY_FILE_VIEW_MODE, mode.name).apply()
    }

    internal fun getBatchRenameHistory(): List<BatchRenameHistory.Entry> =
        BatchRenameHistory.decode(prefs.getString(KEY_BATCH_RENAME_HISTORY, "[]").orEmpty())

    internal fun recordBatchRenameHistory(options: BatchRename.Options) {
        val entries = BatchRenameHistory.record(getBatchRenameHistory(), options)
        prefs.edit().putString(KEY_BATCH_RENAME_HISTORY, BatchRenameHistory.encode(entries)).apply()
    }

    internal fun removeBatchRenameHistory(id: String) {
        val entries = BatchRenameHistory.remove(getBatchRenameHistory(), id)
        prefs.edit().putString(KEY_BATCH_RENAME_HISTORY, BatchRenameHistory.encode(entries)).apply()
    }

    /** 空字符串表示跟随系统默认 TTS 引擎。 */
    fun getTtsEngine(): String = prefs.getString(KEY_TTS_ENGINE, "") ?: ""

    fun setTtsEngine(packageName: String) {
        prefs.edit().putString(KEY_TTS_ENGINE, packageName).apply()
    }

    fun getTtsLanguage(): String = prefs.getString(KEY_TTS_LANGUAGE, TTS_LANGUAGE_AUTO)
        ?.takeIf {
            it == TTS_LANGUAGE_SYSTEM || it == TTS_LANGUAGE_CHINESE ||
                it == TTS_LANGUAGE_JAPANESE || it == TTS_LANGUAGE_ENGLISH ||
                it == TTS_LANGUAGE_AUTO
        }
        ?: TTS_LANGUAGE_AUTO

    fun setTtsLanguage(language: String) {
        prefs.edit().putString(KEY_TTS_LANGUAGE, language).apply()
    }

    internal fun getPageTranslationOptions(): PageTranslationOptions = PageTranslationOptions(
        source = PageTranslationLanguage.fromTag(prefs.getString(KEY_PAGE_TRANSLATION_SOURCE, null)),
        target = PageTranslationLanguage.fromTag(prefs.getString(KEY_PAGE_TRANSLATION_TARGET, null))
            ?: PageTranslationLanguage.CHINESE,
    )

    internal fun setPageTranslationOptions(options: PageTranslationOptions) {
        prefs.edit()
            .putString(KEY_PAGE_TRANSLATION_SOURCE, options.source?.tag)
            .putString(KEY_PAGE_TRANSLATION_TARGET, options.target.tag)
            .apply()
    }

    fun getDemixModelUri(stem: String): String = prefs.getString(demixModelKey(stem), "") ?: ""

    fun setDemixModelUri(stem: String, uri: String) {
        prefs.edit().putString(demixModelKey(stem), uri).apply()
    }

    fun selectDownloadedDemixModel(uri: String) {
        check(
            prefs.edit()
                .putString(demixModelKey("general"), uri)
                .putString(KEY_DEMIX_MODEL_TYPE, DEMIX_MODEL_GENERAL)
                .commit()
        ) { "模型选择保存失败" }
    }

    fun getDemixModelType(): String = prefs.getString(KEY_DEMIX_MODEL_TYPE, DEMIX_MODEL_GENERAL)
        ?.takeIf { it == DEMIX_MODEL_GENERAL || it == DEMIX_MODEL_FT }
        ?: DEMIX_MODEL_GENERAL

    fun setDemixModelType(type: String) {
        require(type == DEMIX_MODEL_GENERAL || type == DEMIX_MODEL_FT)
        prefs.edit().putString(KEY_DEMIX_MODEL_TYPE, type).apply()
    }

    fun isDemixOrtGraphOptimizationEnabled(): Boolean =
        prefs.getBoolean(KEY_DEMIX_ORT_GRAPH_OPTIMIZATION, true)

    fun setDemixOrtGraphOptimizationEnabled(enabled: Boolean) {
        prefs.edit().putBoolean(KEY_DEMIX_ORT_GRAPH_OPTIMIZATION, enabled).apply()
    }

    fun isDemixOrtCpuArenaEnabled(): Boolean =
        prefs.getBoolean(KEY_DEMIX_ORT_CPU_ARENA, true)

    fun setDemixOrtCpuArenaEnabled(enabled: Boolean) {
        prefs.edit().putBoolean(KEY_DEMIX_ORT_CPU_ARENA, enabled).apply()
    }

    fun getDemixOrtIntraOpThreads(): Int = prefs.getInt(
        KEY_DEMIX_ORT_INTRA_OP_THREADS,
        DEFAULT_DEMIX_ORT_INTRA_OP_THREADS
    ).coerceIn(MIN_DEMIX_ORT_INTRA_OP_THREADS, MAX_DEMIX_ORT_INTRA_OP_THREADS)

    fun setDemixOrtIntraOpThreads(threadCount: Int) {
        prefs.edit().putInt(
            KEY_DEMIX_ORT_INTRA_OP_THREADS,
            threadCount.coerceIn(MIN_DEMIX_ORT_INTRA_OP_THREADS, MAX_DEMIX_ORT_INTRA_OP_THREADS)
        ).apply()
    }

    fun isDemixOrtChunkParallelEnabled(): Boolean =
        prefs.getBoolean(KEY_DEMIX_ORT_CHUNK_PARALLEL, false)

    fun setDemixOrtChunkParallelEnabled(enabled: Boolean) {
        prefs.edit().putBoolean(KEY_DEMIX_ORT_CHUNK_PARALLEL, enabled).apply()
    }

    private fun demixModelKey(stem: String): String = when (stem.lowercase()) {
        "general" -> KEY_DEMIX_GENERAL_MODEL_URI
        "vocals" -> KEY_DEMIX_VOCALS_MODEL_URI
        "drums" -> KEY_DEMIX_DRUMS_MODEL_URI
        "bass" -> KEY_DEMIX_BASS_MODEL_URI
        "other" -> KEY_DEMIX_OTHER_MODEL_URI
        else -> throw IllegalArgumentException("未知的人声分离音轨：$stem")
    }

    private fun providerKey(base: String, provider: String): String {
        return "${base}_$provider"
    }

    private fun outputDirectoryKey(tool: String): String = KEY_OUTPUT_DIRECTORY_PREFIX + tool

    private fun saveToSourceDirectoryKey(tool: String): String =
        KEY_SAVE_TO_SOURCE_DIRECTORY_PREFIX + tool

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

    private fun normalizeVadThreshold(threshold: Float): Float {
        return normalizeVadValue(threshold, step = 0.01f, min = 0.01f, max = 0.9f)
    }

    private fun normalizeSecondaryVadThreshold(threshold: Float): Float {
        val clamped = threshold.coerceIn(0.01f, 0.9f)
        return Math.round(clamped * 100f) / 100f
    }

    private fun normalizeVadValue(value: Float, step: Float, min: Float, max: Float): Float {
        val clamped = value.coerceIn(min, max)
        return (Math.round((clamped - min) / step) * step + min).coerceIn(min, max)
    }
}
