package com.subtitleedit.util

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import java.io.File
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class SettingsBackupManagerTest {

    @Test
    fun senseVoiceNpuRestoreRelocatesTheExactPairAndStillReportsMissingCustomFiles() {
        val app = ApplicationProvider.getApplicationContext<Context>()
        val settings = SettingsManager.getInstance(app)
        val modelKey = "sensevoice_npu_model_path"
        val tokensKey = "sensevoice_npu_tokens_path"
        val durationKey = "sensevoice_npu_duration_seconds"
        val prefs = app.getSharedPreferences("subtitle_edit_settings", Context.MODE_PRIVATE)
        val original = listOf(modelKey, tokensKey, durationKey).associateWith(prefs.all::get)
        val name = SenseVoiceNpuModelImporter.directoryName(8)
        val local = File(SenseVoiceNpuModelImporter.managedModelsRoot(app), name)
        org.junit.Assume.assumeFalse(local.exists())
        check(local.mkdirs())
        val model = File(local, "model.bin")
        val tokens = File(local, "tokens.txt")
        fun typed(type: String, value: Any) = JSONObject().put("type", type).put("value", value)
        fun restore(from: File, seconds: Int?, unknown: Boolean = false): SettingsBackupManager.RestoreResult {
            val fields = JSONObject()
                .put(modelKey, typed("string", android.net.Uri.fromFile(File(from, "model.bin")).toString()))
                .put(tokensKey, typed("string", android.net.Uri.fromFile(File(from, "tokens.txt")).toString()))
            if (seconds != null) fields.put(durationKey, typed("int", seconds))
            if (unknown) fields.put("future_setting", typed("boolean", true))
            return SettingsBackupManager.restore(app,
                JSONObject().put("schemaVersion", 1).put("settings", fields).toString())
        }
        try {
            val old = File(app.cacheDir, "absent-install/files/models/sensevoice-qnn/${local.parentFile!!.name}/$name")
            assertEquals(2, restore(File(app.cacheDir, "files/models/sensevoice-qnn/old-runtime/$name"), 8).skippedPaths)
            model.writeText("synthetic model")
            tokens.writeBytes(ByteArray(315894))
            File(local, "frontend.bin").writeBytes(ByteArray(40320))
            File(local, "context.txt").writeText(
                listOf(SenseVoiceNpuModelImporter.deviceKey(8), model.length(), "0".repeat(64)).joinToString("\n")
            )
            settings.setSenseVoiceNpuDurationSeconds(5)
            val restored = restore(old, null)
            assertEquals(0, restored.skippedCount)
            assertTrue(restored.issues.isEmpty())
            assertEquals(8, settings.getSenseVoiceNpuDurationSeconds())
            assertEquals(android.net.Uri.fromFile(model).toString(), settings.getSenseVoiceModelPath(SettingsManager.SENSEVOICE_PROVIDER_NPU))
            assertEquals(android.net.Uri.fromFile(tokens).toString(), settings.getSenseVoiceTokensPath(SettingsManager.SENSEVOICE_PROVIDER_NPU))
            assertEquals("设置 · future_setting", restore(old, 8, unknown = true).issues.single().item)
            assertEquals(2, restore(File(app.cacheDir, "arbitrary-custom-model"), 8).skippedPaths)
            assertEquals(2, restore(File(old.parentFile, "8s-ffffffffffffffff"), 8).skippedPaths)
            assertEquals(2, restore(old, 5).skippedPaths)
            assertEquals(8, settings.getSenseVoiceNpuDurationSeconds())
            check(tokens.delete())
            assertEquals(2, restore(old, 8).skippedPaths)
        } finally {
            settings.restoreSettingsSnapshot(original)
            model.delete()
            tokens.delete()
            File(local, "frontend.bin").delete()
            File(local, "context.txt").delete()
            local.delete()
        }
    }

    @Test
    fun missingFunAsrDeviceCacheDoesNotEnableNpuOnRestore() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val settings = SettingsManager.getInstance(context)
        val enabled = "funasr_nano_npu_enabled"
        val path = "funasr_nano_npu_path"
        val prefs = context.getSharedPreferences("subtitle_edit_settings", Context.MODE_PRIVATE)
        val original = mapOf(enabled to prefs.all[enabled], path to prefs.all[path])
        try {
            settings.setFunAsrNpuEnabled(true)
            settings.setFunAsrNpuPath("file:///missing/foreign-device/encoder8.bin")
            val exported = JSONObject(SettingsBackupManager.export(context)).getJSONObject("settings")
            val fields = JSONObject().put(enabled, exported.get(enabled)).put(path, exported.get(path))
            settings.setFunAsrNpuEnabled(false)
            settings.setFunAsrNpuPath("")
            val backup = JSONObject().put("schemaVersion", 1).put("settings", fields)
            val result = SettingsBackupManager.restore(context, backup.toString())
            assertEquals(2, result.skippedCount)
            assertEquals(setOf(RestoreSkipReason.MISSING, RestoreSkipReason.DEPENDENCY),
                result.issues.map { it.reason }.toSet())
            assertTrue(result.issues.any { it.item.endsWith(path) })
            assertFalse(result.issues.toString().contains("foreign-device"))
            assertFalse(settings.isFunAsrNpuEnabled())
            assertEquals("", settings.getFunAsrNpuPath())
        } finally {
            settings.restoreSettingsSnapshot(original)
        }
    }

    @Test
    fun funAsrNpuSelectionSurvivesRestoreIndependentlyOfSenseVoice() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val settings = SettingsManager.getInstance(context)
        val prefs = context.getSharedPreferences("subtitle_edit_settings", Context.MODE_PRIVATE)
        val key = "funasr_nano_npu_enabled"
        val original = mapOf(key to prefs.all[key])
        val senseVoice = settings.getSenseVoiceProvider()
        val parallel = settings.isFunAsrNanoParallelRecognitionEnabled()
        try {
            prefs.edit().remove(key).commit()
            assertFalse(settings.isFunAsrNpuEnabled())
            settings.setFunAsrNpuEnabled(true)
            val field = JSONObject(SettingsBackupManager.export(context)).getJSONObject("settings").getJSONObject(key)
            settings.setFunAsrNpuEnabled(false)
            val backup = JSONObject().put("schemaVersion", 1).put("settings", JSONObject().put(key, field))
            assertEquals(0, SettingsBackupManager.restore(context, backup.toString()).skippedCount)
            assertTrue(settings.isFunAsrNpuEnabled())
            assertEquals(senseVoice, settings.getSenseVoiceProvider())
            assertEquals(parallel, settings.isFunAsrNanoParallelRecognitionEnabled())
        } finally {
            settings.restoreSettingsSnapshot(original)
        }
    }

    @Test
    fun funAsrParallelDefaultAndBackupAreIndependentOfSenseVoice() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val settings = SettingsManager.getInstance(context)
        val prefs = context.getSharedPreferences("subtitle_edit_settings", Context.MODE_PRIVATE)
        val key = "funasr_nano_parallel_recognition"
        val original = mapOf(key to prefs.all[key])
        val senseVoice = settings.isSenseVoiceParallelRecognitionEnabled()
        fun export() = JSONObject(SettingsBackupManager.export(context)).getJSONObject("settings").getJSONObject(key)
        fun restore(fields: JSONObject) {
            val backup = JSONObject().put("schemaVersion", 1).put("settings", fields)
            assertEquals(0, SettingsBackupManager.restore(context, backup.toString()).skippedCount)
        }
        try {
            prefs.edit().remove(key).commit()
            assertFalse(settings.isFunAsrNanoParallelRecognitionEnabled())
            val defaults = export()
            settings.setFunAsrNanoParallelRecognitionEnabled(true)
            val enabled = export()
            restore(JSONObject())
            assertTrue(settings.isFunAsrNanoParallelRecognitionEnabled())
            restore(JSONObject().put(key, defaults))
            assertFalse(settings.isFunAsrNanoParallelRecognitionEnabled())
            restore(JSONObject().put(key, enabled))
            assertTrue(settings.isFunAsrNanoParallelRecognitionEnabled())
            assertEquals(senseVoice, settings.isSenseVoiceParallelRecognitionEnabled())
        } finally {
            settings.restoreSettingsSnapshot(original)
        }
    }

    @Test
    fun untouchedTimelineAndEditorDefaultsReplaceDifferentPreferences() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val settings = SettingsManager.getInstance(context)
        val prefs = context.getSharedPreferences("subtitle_edit_settings", Context.MODE_PRIVATE)
        val keys = listOf(
            "asr_timeline_haas_vad_enabled", "asr_timeline_haas_token_enabled",
            "asr_timeline_haas_fixed_segment_seconds", "asr_timeline_funasr_nano_fixed_segment_seconds",
            "asr_timeline_funasr_nano_token_enabled", "funasr_nano_sensevoice_timeline_enabled",
            "asr_timeline_qwen3_asr_token_enabled", "qwen3_asr_sensevoice_timeline_enabled",
            "asr_timeline_funasr_nano_vad_enabled", "asr_timeline_qwen3_asr_vad_enabled",
            "theme_mode", "stt_whisper_threads", "funasr_nano_hotwords_text", "default_encoding"
        )
        val original = keys.associateWith(prefs.all::get)
        try {
            prefs.edit().apply { keys.forEach(::remove) }.apply()
            val defaults = JSONObject(SettingsBackupManager.export(context)).getJSONObject("settings")
            val partial = JSONObject().apply { keys.forEach { put(it, defaults.getJSONObject(it)) } }
            settings.setAsrVadTimestampEnabled(SettingsManager.ASR_MODEL_HAAS, false)
            settings.setSpeechTokenTimestampEnabled(false, SettingsManager.ASR_MODEL_HAAS)
            settings.setSpeechFixedSegmentSeconds(8, SettingsManager.ASR_MODEL_HAAS)
            settings.setSenseVoiceTimelineEnabled(SettingsManager.ASR_MODEL_FUNASR_NANO, true)
            settings.setSpeechFixedSegmentSeconds(9, SettingsManager.ASR_MODEL_FUNASR_NANO)
            settings.setSpeechTokenTimestampEnabled(true, SettingsManager.ASR_MODEL_QWEN3_ASR)
            settings.setThemeMode(SettingsManager.THEME_DARK)
            settings.setSpeechAsrThreads(7)
            settings.setFunAsrNanoHotwordsText("test")
            settings.setDefaultEncoding(Charsets.UTF_8)

            val result = SettingsBackupManager.restore(context, JSONObject()
                .put("schemaVersion", 1).put("settings", partial).toString())

            assertEquals(0, result.skippedCount)
            assertTrue(settings.isAsrVadTimestampEnabled(SettingsManager.ASR_MODEL_HAAS))
            assertEquals(5, settings.getSpeechFixedSegmentSeconds(SettingsManager.ASR_MODEL_HAAS))
            settings.setAsrVadTimestampEnabled(SettingsManager.ASR_MODEL_HAAS, false)
            assertTrue(settings.isSpeechTokenTimestampEnabled(SettingsManager.ASR_MODEL_HAAS))
            assertTrue(settings.isSpeechTokenTimestampEnabled(SettingsManager.ASR_MODEL_FUNASR_NANO))
            assertEquals(7, settings.getSpeechFixedSegmentSeconds(SettingsManager.ASR_MODEL_FUNASR_NANO))
            assertTrue(settings.isQwen3AsrSenseVoiceTimelineEnabled())
            assertEquals(SettingsManager.THEME_SYSTEM, settings.getThemeMode())
            assertEquals(4, settings.getSpeechAsrThreads())
            assertEquals("", settings.getFunAsrNanoHotwordsText())
            assertTrue(settings.isDefaultEncodingAutomatic())
        } finally {
            settings.restoreSettingsSnapshot(original)
        }
    }

    @Test
    fun malformedValuesAndIncompleteModelsLeaveExistingPreferencesIntact() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val settings = SettingsManager.getInstance(context)
        val prefs = context.getSharedPreferences("subtitle_edit_settings", Context.MODE_PRIVATE)
        val directory = File.createTempFile("empty-model", ".tmp", context.cacheDir)
        check(directory.delete() && directory.mkdir())
        val variant = settings.getQwen3AsrModelVariant()
        val graph = File(directory, "test.onnx").apply { writeText("test") }
        fun typed(type: String, value: Any) = JSONObject().put("type", type).put("value", value)
        val input = JSONObject()
            .put("hardware_decoding_enabled", typed("string", "false"))
            .put("show_hidden_files", typed("boolean", "true"))
            .put("theme_mode", typed("string", "unknown"))
            .put("llm_temperature", typed("float", "NaN"))
            .put("stt_whisper_threads", typed("int", 100))
            .put("funasr_nano_model_path", typed("string", directory.path))
            .put("qwen3_asr_tokenizer_path.$variant", typed("string", directory.path))
            .put("qwen3_forced_aligner_path", typed("string", graph.path))
            .put("haas_encoder_path", typed("string", graph.path))
            .put("haas_decoder_path", typed("string", File(directory, "missing").path))
            .put("ai_custom_providers", typed("string", "[{}]"))
            .put("unknown_key", typed("boolean", true))
        val before = prefs.all
        try {
            val result = SettingsBackupManager.restore(context, JSONObject()
                .put("schemaVersion", 1).put("settings", input).toString())
            assertEquals(input.length(), result.skippedCount)
            assertEquals(input.length(), result.issues.size)
            fun reason(key: String) = result.issues.single { it.item.endsWith(" · $key") }.reason
            assertEquals(RestoreSkipReason.UNKNOWN, reason("unknown_key"))
            assertEquals(RestoreSkipReason.TYPE, reason("hardware_decoding_enabled"))
            assertEquals(RestoreSkipReason.VALUE, reason("theme_mode"))
            assertEquals(RestoreSkipReason.GROUP, reason("haas_encoder_path"))
            assertEquals(RestoreSkipReason.MISSING, reason("haas_decoder_path"))
            assertEquals(RestoreSkipReason.CUSTOM_PROVIDERS, reason("ai_custom_providers"))
            assertEquals(before, prefs.all)
            assertFalse(prefs.contains("unknown_key"))
        } finally {
            graph.delete()
            directory.delete()
        }
    }

    @Test
    fun privateValuesAreNeverIncludedInPartialRestoreReports() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val backup = JSONObject().put("schemaVersion", 1)
            .put("settings", JSONObject().put("future/unsafe-id", 1))
            .put("credentials", JSONObject().put("aiApiKeys", JSONObject().put("missing_provider", "secret-fixture")))
            .put("favorites", JSONObject().put("directories", JSONArray().put("/private-fixture/missing")))
            .put("audioModeSettings", JSONObject().put("future_audio", JSONObject()))
        val result = SettingsBackupManager.restore(context, backup.toString())
        assertEquals(4, result.issues.size)
        assertEquals(result.issues.size, result.skippedCount)
        assertEquals(setOf(RestoreSkipReason.BAD_ENTRY, RestoreSkipReason.UNKNOWN,
            RestoreSkipReason.PROVIDER, RestoreSkipReason.MISSING), result.issues.map { it.reason }.toSet())
        for (privateValue in listOf("unsafe-id", "private-fixture", "secret-fixture")) {
            assertFalse(result.issues.toString().contains(privateValue))
        }
    }

    @Test
    fun hardwareDecodingDefaultsToEnabledAndSurvivesBackupRestore() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val settings = SettingsManager.getInstance(context)
        val key = "hardware_decoding_enabled"
        val prefs = context.getSharedPreferences("subtitle_edit_settings", Context.MODE_PRIVATE)
        val original = prefs.all[key]
        try {
            settings.restoreSettingsSnapshot(mapOf(key to null))
            assertTrue(settings.isHardwareDecodingEnabled())
            assertTypedValue(JSONObject(SettingsBackupManager.export(context)).getJSONObject("settings"),
                key, "boolean", true)

            settings.setHardwareDecodingEnabled(false)
            val options = JSONObject(SettingsBackupManager.export(context)).getJSONObject("settings")
            assertTypedValue(options, key, "boolean", false)
            settings.setHardwareDecodingEnabled(true)
            val backup = JSONObject().put("schemaVersion", 1)
            SettingsBackupManager.restore(context, backup.put("settings", JSONObject().put(key, options.getJSONObject(key))).toString())
            assertEquals(false, settings.isHardwareDecodingEnabled())
            SettingsBackupManager.restore(context, backup.put("settings", JSONObject()).toString())
            assertEquals(false, settings.isHardwareDecodingEnabled())
        } finally {
            settings.restoreSettingsSnapshot(mapOf(key to original))
        }
    }

    @Test
    fun localLlmSettingsAreExportedAndRestored() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val settings = SettingsManager.getInstance(context)
        val original = LlmSettingsSnapshot.from(settings)
        try {
            settings.setLlmGpuPreferred(false)
            settings.setLlmMtpEnabled(false)
            settings.setLlmAutoCompactEnabled(false)
            settings.setLlmTopK(37)
            settings.setLlmContextSize(8192)
            settings.setLlmThinkingBudget(1536)
            settings.setLlmTemperature(0.35f)
            settings.setLlmTopP(0.72f)
            settings.setLlmRepetitionPenalty(1.25f)

            val backup = JSONObject(SettingsBackupManager.export(context))
                .getJSONObject("settings")
            assertTypedValue(backup, "llm_prefer_gpu", "boolean", false)
            assertTypedValue(backup, "llm_adaptive_mtp", "boolean", false)
            assertTypedValue(backup, "llm_auto_context_compact", "boolean", false)
            assertTypedValue(backup, "llm_top_k", "int", 37)
            assertTypedValue(backup, "llm_context_size", "int", 8192)
            assertTypedValue(backup, "llm_thinking_budget", "int", 1536)
            assertTypedValue(backup, "llm_temperature", "float", 0.35f)
            assertTypedValue(backup, "llm_top_p", "float", 0.72f)
            assertTypedValue(backup, "llm_repetition_penalty", "float", 1.25f)

            settings.setLlmGpuPreferred(true)
            settings.setLlmMtpEnabled(true)
            settings.setLlmAutoCompactEnabled(true)
            settings.setLlmTopK(64)
            settings.setLlmContextSize(2048)
            settings.setLlmThinkingBudget(512)
            settings.setLlmTemperature(0.8f)
            settings.setLlmTopP(0.95f)
            settings.setLlmRepetitionPenalty(1.0f)

            SettingsBackupManager.restore(context, JSONObject()
                .put("schemaVersion", 1)
                .put("settings", backup)
                .toString())

            assertEquals(false, settings.isLlmGpuPreferred())
            assertEquals(false, settings.isLlmMtpEnabled())
            assertEquals(false, settings.isLlmAutoCompactEnabled())
            assertEquals(37, settings.getLlmTopK())
            assertEquals(8192, settings.getLlmContextSize())
            assertEquals(1536, settings.getLlmThinkingBudget())
            assertEquals(0.35f, settings.getLlmTemperature(), 0.0001f)
            assertEquals(0.72f, settings.getLlmTopP(), 0.0001f)
            assertEquals(1.25f, settings.getLlmRepetitionPenalty(), 0.0001f)
        } finally {
            original.restore(settings)
        }
    }

    @Test
    fun backupWithoutLocalLlmSettingsLeavesExistingValuesUntouched() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val settings = SettingsManager.getInstance(context)
        val original = LlmSettingsSnapshot.from(settings)
        try {
            settings.setLlmGpuPreferred(false)
            settings.setLlmMtpEnabled(false)
            settings.setLlmAutoCompactEnabled(false)
            settings.setLlmTopK(27)
            settings.setLlmContextSize(8192)
            settings.setLlmThinkingBudget(1536)
            settings.setLlmTemperature(0.35f)
            settings.setLlmTopP(0.72f)
            settings.setLlmRepetitionPenalty(1.25f)

            SettingsBackupManager.restore(context, JSONObject()
                .put("schemaVersion", 1)
                .put("settings", JSONObject())
                .toString())

            // A backup from before these settings existed does not overwrite
            // the current values; a fresh install still gets the getter defaults.
            assertEquals(false, settings.isLlmGpuPreferred())
            assertEquals(false, settings.isLlmMtpEnabled())
            assertEquals(false, settings.isLlmAutoCompactEnabled())
            assertEquals(27, settings.getLlmTopK())
            assertEquals(8192, settings.getLlmContextSize())
            assertEquals(1536, settings.getLlmThinkingBudget())
            assertEquals(0.35f, settings.getLlmTemperature(), 0.0001f)
            assertEquals(0.72f, settings.getLlmTopP(), 0.0001f)
            assertEquals(1.25f, settings.getLlmRepetitionPenalty(), 0.0001f)
        } finally {
            original.restore(settings)
        }
    }

    @Test
    fun demixOrtSettingsAreExportedAndRestored() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val settings = SettingsManager.getInstance(context)
        val original = DemixOrtSettingsSnapshot.from(settings)
        try {
            settings.setDemixOrtIntraOpThreads(7)
            settings.setDemixOrtChunkParallelEnabled(true)
            settings.setDemixOrtGraphOptimizationEnabled(false)
            settings.setDemixOrtCpuArenaEnabled(false)

            val backup = JSONObject(SettingsBackupManager.export(context))
                .getJSONObject("settings")
            assertTypedValue(backup, "demix_ort_intra_op_threads", "int", 7)
            assertTypedValue(backup, "demix_ort_chunk_parallel", "boolean", true)
            assertTypedValue(backup, "demix_ort_graph_optimization", "boolean", false)
            assertTypedValue(backup, "demix_ort_cpu_arena", "boolean", false)

            original.restore(settings)
            SettingsBackupManager.restore(context, JSONObject()
                .put("schemaVersion", 1)
                .put("settings", backup)
                .toString())

            assertEquals(7, settings.getDemixOrtIntraOpThreads())
            assertEquals(true, settings.isDemixOrtChunkParallelEnabled())
            assertEquals(false, settings.isDemixOrtGraphOptimizationEnabled())
            assertEquals(false, settings.isDemixOrtCpuArenaEnabled())
        } finally {
            original.restore(settings)
        }
    }

    @Test
    fun asrPunctuationSplitSettingsAreExportedAndRestoredPerModel() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val settings = SettingsManager.getInstance(context)
        val modelTypes = listOf(
            SettingsManager.ASR_MODEL_SENSEVOICE,
            SettingsManager.ASR_MODEL_PARAKEET_TDT
        )
        val original = modelTypes.associateWith { type ->
            PunctuationSplitSnapshot(
                enabled = settings.isSpeechTokenTimestampPunctuationSplitEnabled(type),
                punctuation = settings.getSpeechTokenTimestampSplitPunctuation(type)
            )
        }
        try {
            settings.setSpeechTokenTimestampPunctuationSplitEnabled(
                enabled = false,
                type = SettingsManager.ASR_MODEL_SENSEVOICE
            )
            settings.setSpeechTokenTimestampSplitPunctuation(
                punctuation = listOf("。", "？", "["),
                type = SettingsManager.ASR_MODEL_SENSEVOICE
            )
            settings.setSpeechTokenTimestampPunctuationSplitEnabled(
                enabled = true,
                type = SettingsManager.ASR_MODEL_PARAKEET_TDT
            )
            settings.setSpeechTokenTimestampSplitPunctuation(
                punctuation = listOf("！", "!", "…"),
                type = SettingsManager.ASR_MODEL_PARAKEET_TDT
            )

            val backup = JSONObject(SettingsBackupManager.export(context))
                .getJSONObject("settings")
            assertTypedValue(
                backup,
                "asr_timeline_sensevoice_token_merge_punctuation_split_enabled",
                "boolean",
                false
            )
            assertTypedStringArray(
                backup,
                "asr_timeline_sensevoice_token_merge_split_punctuation",
                listOf("。", "？", "[")
            )
            assertTypedValue(
                backup,
                "asr_timeline_parakeet_token_merge_punctuation_split_enabled",
                "boolean",
                true
            )
            assertTypedStringArray(
                backup,
                "asr_timeline_parakeet_token_merge_split_punctuation",
                listOf("！", "!", "…")
            )

            settings.setSpeechTokenTimestampPunctuationSplitEnabled(
                enabled = true,
                type = SettingsManager.ASR_MODEL_SENSEVOICE
            )
            settings.setSpeechTokenTimestampSplitPunctuation(
                punctuation = listOf("，"),
                type = SettingsManager.ASR_MODEL_SENSEVOICE
            )
            settings.setSpeechTokenTimestampPunctuationSplitEnabled(
                enabled = false,
                type = SettingsManager.ASR_MODEL_PARAKEET_TDT
            )
            settings.setSpeechTokenTimestampSplitPunctuation(
                punctuation = listOf("。"),
                type = SettingsManager.ASR_MODEL_PARAKEET_TDT
            )

            SettingsBackupManager.restore(
                context,
                JSONObject()
                    .put("schemaVersion", 1)
                    .put("settings", backup)
                    .toString()
            )

            assertEquals(
                false,
                settings.isSpeechTokenTimestampPunctuationSplitEnabled(
                    SettingsManager.ASR_MODEL_SENSEVOICE
                )
            )
            assertEquals(
                listOf("。", "？", "["),
                settings.getSpeechTokenTimestampSplitPunctuation(
                    SettingsManager.ASR_MODEL_SENSEVOICE
                )
            )
            assertEquals(
                true,
                settings.isSpeechTokenTimestampPunctuationSplitEnabled(
                    SettingsManager.ASR_MODEL_PARAKEET_TDT
                )
            )
            assertEquals(
                listOf("！", "!", "…"),
                settings.getSpeechTokenTimestampSplitPunctuation(
                    SettingsManager.ASR_MODEL_PARAKEET_TDT
                )
            )
        } finally {
            original.forEach { (type, value) ->
                settings.setSpeechTokenTimestampPunctuationSplitEnabled(value.enabled, type)
                settings.setSpeechTokenTimestampSplitPunctuation(value.punctuation, type)
            }
        }
    }

    private data class LlmSettingsSnapshot(
        val preferGpu: Boolean,
        val mtp: Boolean,
        val autoCompact: Boolean,
        val topK: Int,
        val contextSize: Int,
        val thinkingBudget: Int,
        val temperature: Float,
        val topP: Float,
        val repetitionPenalty: Float
    ) {
        fun restore(settings: SettingsManager) {
            settings.setLlmGpuPreferred(preferGpu)
            settings.setLlmMtpEnabled(mtp)
            settings.setLlmAutoCompactEnabled(autoCompact)
            settings.setLlmTopK(topK)
            settings.setLlmContextSize(contextSize)
            settings.setLlmThinkingBudget(thinkingBudget)
            settings.setLlmTemperature(temperature)
            settings.setLlmTopP(topP)
            settings.setLlmRepetitionPenalty(repetitionPenalty)
        }

        companion object {
            fun from(settings: SettingsManager) = LlmSettingsSnapshot(
                preferGpu = settings.isLlmGpuPreferred(),
                mtp = settings.isLlmMtpEnabled(),
                autoCompact = settings.isLlmAutoCompactEnabled(),
                topK = settings.getLlmTopK(),
                contextSize = settings.getLlmContextSize(),
                thinkingBudget = settings.getLlmThinkingBudget(),
                temperature = settings.getLlmTemperature(),
                topP = settings.getLlmTopP(),
                repetitionPenalty = settings.getLlmRepetitionPenalty()
            )
        }
    }

    private data class DemixOrtSettingsSnapshot(
        val intraOpThreads: Int,
        val chunkParallelEnabled: Boolean,
        val graphOptimizationEnabled: Boolean,
        val cpuArenaEnabled: Boolean
    ) {
        fun restore(settings: SettingsManager) {
            settings.setDemixOrtIntraOpThreads(intraOpThreads)
            settings.setDemixOrtChunkParallelEnabled(chunkParallelEnabled)
            settings.setDemixOrtGraphOptimizationEnabled(graphOptimizationEnabled)
            settings.setDemixOrtCpuArenaEnabled(cpuArenaEnabled)
        }

        companion object {
            fun from(settings: SettingsManager) = DemixOrtSettingsSnapshot(
                intraOpThreads = settings.getDemixOrtIntraOpThreads(),
                chunkParallelEnabled = settings.isDemixOrtChunkParallelEnabled(),
                graphOptimizationEnabled = settings.isDemixOrtGraphOptimizationEnabled(),
                cpuArenaEnabled = settings.isDemixOrtCpuArenaEnabled()
            )
        }
    }

    private data class PunctuationSplitSnapshot(
        val enabled: Boolean,
        val punctuation: List<String>
    )

    private fun assertTypedValue(
        settings: JSONObject,
        key: String,
        type: String,
        expected: Any
    ) {
        val value = settings.getJSONObject(key)
        assertEquals(type, value.getString("type"))
        when (expected) {
            is Boolean -> assertEquals(expected, value.getBoolean("value"))
            is Int -> assertEquals(expected, value.getInt("value"))
            is Float -> assertEquals(expected.toDouble(), value.getDouble("value"), 0.0001)
            else -> assertTrue("Unsupported test value type", false)
        }
    }

    private fun assertTypedStringArray(
        settings: JSONObject,
        key: String,
        expected: List<String>
    ) {
        val value = settings.getJSONObject(key)
        assertEquals("string", value.getString("type"))
        val actual = JSONArray(value.getString("value"))
        assertEquals(expected.size, actual.length())
        expected.forEachIndexed { index, punctuation ->
            assertEquals(punctuation, actual.getString(index))
        }
    }
}
