package com.subtitleedit.util.settings

import android.content.SharedPreferences
import android.net.Uri
import com.subtitleedit.util.AsrHotwords
import com.subtitleedit.util.AsrModelChoice
import com.subtitleedit.util.AsrModelPaths
import com.subtitleedit.util.asr.LocalAsrFiles
import com.subtitleedit.util.AsrLanguageCatalog
import com.subtitleedit.util.ModelDirectoryManager
import com.subtitleedit.util.ModelDownloader
import com.subtitleedit.util.PickedUriAccess
import com.subtitleedit.util.Qwen3ForcedAlignerModelFiles
import com.subtitleedit.util.QwenHuggingFaceTokenizer
import com.subtitleedit.util.SenseVoiceNpuModelImporter
import com.subtitleedit.util.SenseVoiceNpuModelPathPolicy
import com.subtitleedit.util.SettingsManager.Companion.ASR_MODEL_SENSEVOICE
import com.subtitleedit.util.SettingsManager.Companion.ASR_MODEL_TYPES
import com.subtitleedit.util.SettingsManager.Companion.SENSEVOICE_PROVIDER_CPU
import com.subtitleedit.util.SettingsManager.Companion.SENSEVOICE_PROVIDER_NPU
import com.subtitleedit.util.SettingsSnapshotFields

private const val KEY_ASR_MODEL_TYPE = "asr_model_type"
private const val KEY_SENSEVOICE_MODEL_PATH = "sensevoice_model_path"
private const val KEY_SENSEVOICE_TOKENS_PATH = "sensevoice_tokens_path"
private const val KEY_SENSEVOICE_PROVIDER = "sensevoice_provider"
private const val KEY_PARAKEET_JAPANESE_HYBRID = "parakeet_japanese_hybrid"
private const val KEY_SENSEVOICE_PARALLEL_RECOGNITION = "sensevoice_parallel_recognition"
private const val KEY_FUNASR_NANO_PARALLEL_RECOGNITION = "funasr_nano_parallel_recognition"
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
private const val KEY_PARAKEET_CTC_DECODER_PATH = "parakeet_ctc_decoder_path"
private const val KEY_PARAKEET_CTC_JOINER_PATH = "parakeet_ctc_joiner_path"
private const val KEY_PARAKEET_CTC_TOKENS_PATH = "parakeet_ctc_tokens_path"
private const val KEY_FUNASR_NANO_NPU_ENABLED = "funasr_nano_npu_enabled"
private const val KEY_FUNASR_NANO_NPU_PATH = "funasr_nano_npu_path"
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
private const val KEY_QWEN3_FORCED_ALIGNER_PATH = "qwen3_forced_aligner_path"
private const val KEY_STT_ASR_THREADS = "stt_whisper_threads"
private const val KEY_STT_HOTWORDS_ENABLED = "stt_hotwords_enabled"
private const val KEY_STT_HOTWORDS = "stt_hotwords"
private const val KEY_STT_HOTWORDS_SCORE = "stt_hotwords_score"
private const val KEY_QUICK_TRANSCRIBE_SOURCE_LANGUAGE = "quick_transcribe_source_language"

internal class AsrModelSettings(private val prefs: SharedPreferences) {
    /** Forget obsolete selections only. Existing files remain available under Other. */
    fun migrateAsrPaths() {
        val marker = "asr_ort_int8_paths_v1"
        if (prefs.getBoolean(marker, false)) return
        val edit = prefs.edit()
        modelPathGroups().flatten().filterNot { it == KEY_FUNASR_NANO_MODEL_PATH }.forEach(edit::remove)
        // The complete Fun-ASR-Nano CPU v1.1.0 package has not changed.
        edit.remove("whisper_encoder_path").remove("whisper_decoder_path").remove("whisper_tokens_path")
        edit.remove(KEY_FUNASR_NANO_NPU_ENABLED)
        edit.putBoolean(marker, true).apply()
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

    fun isParakeetJapaneseHybridEnabled(): Boolean = prefs.getBoolean(KEY_PARAKEET_JAPANESE_HYBRID, true)

    fun setParakeetJapaneseHybridEnabled(enabled: Boolean) {
        prefs.edit().putBoolean(KEY_PARAKEET_JAPANESE_HYBRID, enabled).apply()
    }

    fun isSenseVoiceParallelRecognitionEnabled(): Boolean =
        prefs.getBoolean(KEY_SENSEVOICE_PARALLEL_RECOGNITION, false)

    fun setSenseVoiceParallelRecognitionEnabled(enabled: Boolean) {
        prefs.edit().putBoolean(KEY_SENSEVOICE_PARALLEL_RECOGNITION, enabled).apply()
    }

    fun isFunAsrNanoParallelRecognitionEnabled(): Boolean =
        prefs.getBoolean(KEY_FUNASR_NANO_PARALLEL_RECOGNITION, false)

    fun setFunAsrNanoParallelRecognitionEnabled(enabled: Boolean) {
        prefs.edit().putBoolean(KEY_FUNASR_NANO_PARALLEL_RECOGNITION, enabled).apply()
    }

    fun getSenseVoiceModelPath(provider: String): String {
        val key = if (provider == SENSEVOICE_PROVIDER_NPU) {
            KEY_SENSEVOICE_NPU_MODEL_PATH
        } else {
            KEY_SENSEVOICE_MODEL_PATH
        }
        return senseVoicePath(key, provider)
    }

    private fun senseVoicePath(key: String, provider: String): String {
        val path = prefs.getString(key, "").orEmpty()
        return if (provider == SENSEVOICE_PROVIDER_NPU && SenseVoiceNpuModelPathPolicy.isObsoleteCache(path)) "" else path
    }

    fun setSenseVoiceModelPath(path: String, provider: String = getSenseVoiceProvider()) {
        val key = if (provider == SENSEVOICE_PROVIDER_NPU) {
            KEY_SENSEVOICE_NPU_MODEL_PATH
        } else {
            KEY_SENSEVOICE_MODEL_PATH
        }
        prefs.edit().putString(key, path).apply()
    }

    fun getSenseVoiceTokensPath(provider: String): String {
        val key = if (provider == SENSEVOICE_PROVIDER_NPU) {
            KEY_SENSEVOICE_NPU_TOKENS_PATH
        } else {
            KEY_SENSEVOICE_TOKENS_PATH
        }
        return senseVoicePath(key, provider)
    }

    fun setSenseVoiceTokensPath(path: String, provider: String = getSenseVoiceProvider()) {
        val key = if (provider == SENSEVOICE_PROVIDER_NPU) {
            KEY_SENSEVOICE_NPU_TOKENS_PATH
        } else {
            KEY_SENSEVOICE_TOKENS_PATH
        }
        prefs.edit().putString(key, path).apply()
    }

    fun saveSenseVoiceNpuSelection(model: SenseVoiceNpuModelImporter.InstalledModel) {
        prefs.edit()
            .putInt(KEY_SENSEVOICE_NPU_DURATION_SECONDS, model.durationSeconds)
            .putString(KEY_SENSEVOICE_NPU_MODEL_PATH, Uri.fromFile(model.contextBinary).toString())
            .putString(KEY_SENSEVOICE_NPU_TOKENS_PATH, Uri.fromFile(model.tokens).toString())
            .apply()
    }

    fun getSenseVoiceNpuDurationSeconds(): Int =
        prefs.getInt(KEY_SENSEVOICE_NPU_DURATION_SECONDS, 5)
            .takeIf { it in ModelDownloader.SENSEVOICE_NPU_DURATIONS } ?: 5

    fun setSenseVoiceNpuDurationSeconds(seconds: Int) {
        val duration = seconds.takeIf { it in ModelDownloader.SENSEVOICE_NPU_DURATIONS } ?: 5
        prefs.edit().putInt(KEY_SENSEVOICE_NPU_DURATION_SECONDS, duration).apply()
    }

    fun clearSenseVoiceModelPaths(provider: String) {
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

    fun getParakeetCtcDecoderPath(): String = prefs.getString(KEY_PARAKEET_CTC_DECODER_PATH, "").orEmpty()
    fun getParakeetCtcJoinerPath(): String = prefs.getString(KEY_PARAKEET_CTC_JOINER_PATH, "").orEmpty()

    fun setParakeetCtcHeads(decoder: String, joiner: String) {
        prefs.edit().putString(KEY_PARAKEET_CTC_DECODER_PATH, decoder)
            .putString(KEY_PARAKEET_CTC_JOINER_PATH, joiner).apply()
    }

    fun getParakeetCtcTokensPath(): String = prefs.getString(KEY_PARAKEET_CTC_TOKENS_PATH, "") ?: ""

    fun setParakeetCtcTokensPath(path: String) {
        prefs.edit().putString(KEY_PARAKEET_CTC_TOKENS_PATH, path).apply()
    }

    fun clearParakeetCtcModelPaths() {
        prefs.edit()
            .putString(KEY_PARAKEET_CTC_MODEL_PATH, "")
            .putString(KEY_PARAKEET_CTC_DECODER_PATH, "")
            .putString(KEY_PARAKEET_CTC_JOINER_PATH, "")
            .putString(KEY_PARAKEET_CTC_TOKENS_PATH, "")
            .apply()
    }

    fun isFunAsrNpuEnabled() = prefs.getBoolean(KEY_FUNASR_NANO_NPU_ENABLED, false)
    fun setFunAsrNpuEnabled(enabled: Boolean) = prefs.edit().putBoolean(KEY_FUNASR_NANO_NPU_ENABLED, enabled).apply()
    fun getFunAsrNpuPath() = prefs.getString(KEY_FUNASR_NANO_NPU_PATH, "").orEmpty()
    fun setFunAsrNpuPath(path: String) = prefs.edit().putString(KEY_FUNASR_NANO_NPU_PATH, path).apply()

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
        AsrHotwords.parse(getQwen3AsrHotwordsText()).joinToString(",")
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
        AsrHotwords.parse(getFunAsrNanoHotwordsText()).joinToString(", ")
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

    private fun qwen3AsrPathKey(key: String, variant: String): String =
        "$key.$variant"

    fun getQwen3AsrEncoderPath(variant: String): String =
        prefs.getString(qwen3AsrPathKey(KEY_QWEN3_ASR_ENCODER_PATH, variant), "") ?: ""

    fun setQwen3AsrEncoderPath(path: String, variant: String) {
        prefs.edit().putString(qwen3AsrPathKey(KEY_QWEN3_ASR_ENCODER_PATH, variant), path).apply()
    }

    fun getQwen3AsrDecoderPath(variant: String): String =
        prefs.getString(qwen3AsrPathKey(KEY_QWEN3_ASR_DECODER_PATH, variant), "") ?: ""

    fun setQwen3AsrDecoderPath(path: String, variant: String) {
        prefs.edit().putString(qwen3AsrPathKey(KEY_QWEN3_ASR_DECODER_PATH, variant), path).apply()
    }

    fun getQwen3AsrConvFrontendPath(variant: String): String =
        prefs.getString(qwen3AsrPathKey(KEY_QWEN3_ASR_CONV_FRONTEND_PATH, variant), "") ?: ""

    fun setQwen3AsrConvFrontendPath(path: String, variant: String) {
        prefs.edit().putString(qwen3AsrPathKey(KEY_QWEN3_ASR_CONV_FRONTEND_PATH, variant), path).apply()
    }

    internal fun getSelectedQwen3AsrTokenizerPath(variant: String): String =
        prefs.getString(qwen3AsrPathKey(KEY_QWEN3_ASR_TOKENIZER_PATH, variant), "") ?: ""

    fun getQwen3AsrTokenizerPath(variant: String): String {
        val selected = getSelectedQwen3AsrTokenizerPath(variant)
        val shared = Qwen3ForcedAlignerModelFiles.sharedTokenizerDirectory(ModelDirectoryManager.modelsDirectory())
        if (QwenHuggingFaceTokenizer.hasRequiredFiles(shared) &&
            (selected.isBlank() || !LocalAsrFiles.tokenizerReady(PickedUriAccess.file(Uri.parse(selected))))
        ) {
            return Uri.fromFile(shared).toString()
        }
        return selected
    }

    fun setQwen3AsrTokenizerPath(path: String, variant: String) {
        prefs.edit().putString(qwen3AsrPathKey(KEY_QWEN3_ASR_TOKENIZER_PATH, variant), path).apply()
    }

    fun clearQwen3AsrModelPaths(variant: String) {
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

    fun getSpeechAsrThreads(): Int {
        return prefs.getInt(KEY_STT_ASR_THREADS, 4)
    }

    fun setSpeechAsrThreads(threads: Int) {
        prefs.edit().putInt(KEY_STT_ASR_THREADS, threads.coerceIn(1, 8)).apply()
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

    private fun componentKeys(choice: AsrModelChoice): List<String> = when (choice) {
        AsrModelChoice.SENSEVOICE -> listOf(KEY_SENSEVOICE_MODEL_PATH, KEY_SENSEVOICE_TOKENS_PATH)
        AsrModelChoice.HAAS -> listOf(
            KEY_HAAS_ENCODER_PATH, KEY_HAAS_DECODER_PATH, KEY_HAAS_JOINER_PATH, KEY_HAAS_TOKENS_PATH
        )
        AsrModelChoice.PARAKEET_CTC -> listOf(
            KEY_PARAKEET_CTC_MODEL_PATH, KEY_PARAKEET_CTC_DECODER_PATH,
            KEY_PARAKEET_CTC_JOINER_PATH, KEY_PARAKEET_CTC_TOKENS_PATH
        )
        AsrModelChoice.PARAKEET_TDT -> listOf(
            KEY_PARAKEET_TDT_ENCODER_PATH, KEY_PARAKEET_TDT_DECODER_PATH,
            KEY_PARAKEET_TDT_JOINER_PATH, KEY_PARAKEET_TDT_TOKENS_PATH
        )
        AsrModelChoice.QWEN_SMALL, AsrModelChoice.QWEN_LARGE -> listOf(
            KEY_QWEN3_ASR_ENCODER_PATH, KEY_QWEN3_ASR_DECODER_PATH, KEY_QWEN3_ASR_CONV_FRONTEND_PATH,
            KEY_QWEN3_ASR_TOKENIZER_PATH
        ).map { qwen3AsrPathKey(it, requireNotNull(choice.variant)) }
        else -> error("此模型需要专用导入流程")
    }

    /** Publish the selected paths in the same order as the backup group, without switching recognizers. */
    fun saveLocalFiles(choice: AsrModelChoice, paths: AsrModelPaths) {
        val keys = componentKeys(choice)
        val values = if (choice == AsrModelChoice.SENSEVOICE) listOf(paths.encoder, paths.tokens)
            else listOf(paths.encoder, paths.decoder, paths.joiner, paths.tokens)
        val editor = prefs.edit()
        keys.forEachIndexed { index, key -> editor.putString(key, values[index]) }
        editor.apply()
    }

    fun modelPathGroups(): List<List<String>> = buildList {
        add(componentKeys(AsrModelChoice.SENSEVOICE))
        add(listOf(KEY_SENSEVOICE_NPU_MODEL_PATH, KEY_SENSEVOICE_NPU_TOKENS_PATH))
        add(componentKeys(AsrModelChoice.HAAS))
        add(componentKeys(AsrModelChoice.PARAKEET_TDT))
        add(componentKeys(AsrModelChoice.PARAKEET_CTC))
        add(listOf(KEY_FUNASR_NANO_MODEL_PATH))
        add(listOf(KEY_FUNASR_NANO_NPU_PATH))
        add(componentKeys(AsrModelChoice.QWEN_SMALL))
        add(componentKeys(AsrModelChoice.QWEN_LARGE))
        add(listOf(KEY_QWEN3_FORCED_ALIGNER_PATH))
    }

    fun registerFields(fields: SettingsSnapshotFields) = with(fields) {
        field(KEY_ASR_MODEL_TYPE, ::getAsrModelType) { it in ASR_MODEL_TYPES }
        field(KEY_SENSEVOICE_PROVIDER, ::getSenseVoiceProvider) { it == SENSEVOICE_PROVIDER_CPU || it == SENSEVOICE_PROVIDER_NPU }
        field(KEY_PARAKEET_JAPANESE_HYBRID, ::isParakeetJapaneseHybridEnabled)
        field(KEY_SENSEVOICE_PARALLEL_RECOGNITION, ::isSenseVoiceParallelRecognitionEnabled)
        field(KEY_FUNASR_NANO_NPU_ENABLED, ::isFunAsrNpuEnabled)
        field(KEY_FUNASR_NANO_PARALLEL_RECOGNITION, ::isFunAsrNanoParallelRecognitionEnabled)
        field(KEY_SENSEVOICE_NPU_DURATION_SECONDS, ::getSenseVoiceNpuDurationSeconds) {
            it in ModelDownloader.SENSEVOICE_NPU_DURATIONS
        }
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
        field(KEY_STT_ASR_THREADS, ::getSpeechAsrThreads) { it in 1..8 }
        field(KEY_STT_HOTWORDS_ENABLED, ::isSpeechHotwordsEnabled)
        field(KEY_STT_HOTWORDS, ::getSpeechHotwords)
        field(KEY_STT_HOTWORDS_SCORE, ::getSpeechHotwordsScore) { it in 0.5f..5f }
    }
}
