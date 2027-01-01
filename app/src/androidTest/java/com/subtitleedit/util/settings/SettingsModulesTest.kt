package com.subtitleedit.util.settings

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.subtitleedit.localllm.GemmaNpuModels
import com.subtitleedit.util.SettingsManager
import kotlinx.coroutines.flow.take
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.util.UUID

/** Exercise the real Android preference store without changing the application's singleton. */
@RunWith(AndroidJUnit4::class)
class SettingsModulesTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val name = "settings-test-${UUID.randomUUID()}"
    private val prefs = context.getSharedPreferences(name, Context.MODE_PRIVATE)
    private val credentials = context.getSharedPreferences("$name-credentials", Context.MODE_PRIVATE)
    private val files = FileSettings(prefs)
    private val editor = EditorSettings(prefs)
    private val llm = LocalLlmSettings(prefs, context, npuAvailable = true)
    private val ai = AiSettings(prefs, credentials, llm)
    private val asr = AsrModelSettings(prefs)
    private val vad = VadSettings(prefs)
    private val timeline = SpeechTimelineSettings(prefs)
    private val snapshots = SettingsSnapshots(
        prefs, GeneralSettings(prefs), editor, files, DemixSettings(prefs), llm, ai, asr, vad, timeline,
    )

    @After
    fun cleanUp() {
        context.deleteSharedPreferences(name)
        context.deleteSharedPreferences("$name-credentials")
    }

    @Test fun waveformPreferencesPreserveLegacyTrimAndRejectInvalidValues() {
        assertTrue(editor.general.removeBlanks)
        assertEquals(WaveformSettings(), editor.waveform)
        assertFalse(editor.waveform.showGrid)
        val configured = WaveformSettings(false, WaveformCollision.ALLOW, WaveformTapAction.CENTER, 36,
            ExtractAudioFormat.MP3, 44100, 256, seekOnDrag = false, showGrid = true)
        editor.waveform = configured
        val backup = snapshots.exportSettingsSnapshot().filterKeys { it.startsWith("editor_") }
        snapshots.resetToDefaults()
        assertEquals(WaveformSettings(), editor.waveform)
        assertEquals(0, snapshots.restoreSettingsSnapshot(backup))
        assertEquals(configured, editor.waveform)
        snapshots.restoreSettingsSnapshot(mapOf("editor_trim_neighbors" to true))
        assertEquals(WaveformCollision.TRIM, editor.waveform.collision)
        assertFalse(prefs.getBoolean("editor_allow_overlap", true))
        assertEquals(4, snapshots.restoreSettingsSnapshot(mapOf(
            "editor_extract_sample_rate" to 1234, "editor_extract_bitrate_kbps" to 33,
            "editor_waveform_font_size_px" to -1, "editor_waveform_tap_action" to "other"
        )))
        assertEquals(configured.copy(collision = WaveformCollision.TRIM), editor.waveform)
    }

    @Test fun editorAppearanceDefaultsAndBackupValidation() {
        assertEquals(EditorAppearanceSettings(180, 185, 2), editor.appearance)
        assertFalse(editor.appearance.compactList)
        val configured = EditorAppearanceSettings(
            215, 144, 5, compactList = true,
            interfaceFontSizeSp = 16, listTimeFontSizeSp = 11,
            listSubtitleFontSizeSp = 18, sourceFontSizeSp = 17, subtitleIndexRight = true,
            listShowTimestamps = false, listShowIndex = false, listShowJump = false,
            listShowSetTime = false, selectedShowTimestamps = false, selectedShowIndex = false,
            selectedShowJump = false, selectedShowSetTime = false, actionButtonsHorizontal = true
        )
        editor.appearance = configured
        val backup = snapshots.exportSettingsSnapshot().filterKeys { it.startsWith("editor_") }
        snapshots.resetToDefaults()
        assertEquals(EditorAppearanceSettings(), editor.appearance)
        assertEquals(0, snapshots.restoreSettingsSnapshot(backup))
        assertEquals(configured, editor.appearance)
        assertEquals(3, snapshots.restoreSettingsSnapshot(mapOf(
            "editor_video_height_dp" to 63, "editor_waveform_height_dp" to 601, "editor_subtitle_text_lines" to 6
        )))
        assertEquals(configured, editor.appearance)
        assertEquals(0, snapshots.restoreSettingsSnapshot(mapOf("editor_subtitle_text_lines" to 1)))
        assertEquals(configured.copy(subtitleLines = 1), editor.appearance)
    }

    @Test fun editorGeneralDefaultsAndSettingsRoundTrip() {
        val defaults = EditorGeneralSettings()
        assertEquals(defaults, editor.general)
        assertTrue(editor.general.autoOpenVideo)
        val configured = EditorGeneralSettings(
            newDurationMs = 4200, insertDurationMs = 1250, loopSelected = true, selectPlaying = true,
            hardwareDecoding = false, confirmDelete = false, removeBlanks = false,
            autoOpenVideo = false,
            saveAsName = SaveAsName.VIDEO, autoSave = true, autoBackup = false,
            backupIntervalMinutes = 7, retentionMinutes = 0
        )
        editor.general = configured
        val snapshot = snapshots.exportSettingsSnapshot().filterKeys {
            it.startsWith("editor_") || it in setOf("loop_selected_subtitle", "select_playing_subtitle", "hardware_decoding_enabled")
        }
        snapshots.resetToDefaults()
        assertEquals(defaults, editor.general)
        assertEquals(0, snapshots.restoreSettingsSnapshot(snapshot))
        assertEquals(configured, editor.general)
        assertEquals(5, snapshots.restoreSettingsSnapshot(mapOf(
            "editor_backup_interval_minutes" to 0, "editor_backup_retention_minutes" to -1,
            "editor_save_as_name" to "other", "editor_new_duration_ms" to -1, "editor_insert_duration_ms" to 0
        )))
        assertEquals(configured, editor.general)
    }

    @Test
    fun eightSecondNpuSelectionSurvivesBackupAndRejectsInvalidDurations() {
        val key = "sensevoice_npu_duration_seconds"
        assertEquals(5, asr.getSenseVoiceNpuDurationSeconds())
        asr.setSenseVoiceNpuDurationSeconds(8)
        val duration = snapshots.exportSettingsSnapshot().getValue(key)
        assertEquals(8, duration)
        asr.setSenseVoiceNpuDurationSeconds(10)
        assertEquals(0, snapshots.restoreSettingsSnapshot(mapOf(key to duration)))
        assertEquals(8, asr.getSenseVoiceNpuDurationSeconds())
        assertEquals(1, snapshots.restoreSettingsSnapshot(mapOf(key to 9)))
        assertEquals(8, asr.getSenseVoiceNpuDurationSeconds())
    }

    @Test
    fun resetRetainsResourcePathsAndHistoryButResetsTheirActiveOptions() {
        files.setOutputDirectoryPersistenceEnabled(true)
        files.setPersistedOutputDirectory("batch_convert", "content://sample/output")
        editor.rememberSubtitleColor(123)
        vad.setVadModelPath("/models/custom.onnx")
        asr.setSenseVoiceModelPath("/models/cpu.onnx")
        asr.setSenseVoiceProvider(SettingsManager.SENSEVOICE_PROVIDER_NPU)
        val currentPath = "/models/" + com.subtitleedit.util.InternalModelExport.Kind.SENSEVOICE_NPU_5.directoryName + "/model.bin"
        asr.setSenseVoiceModelPath("/models/npu.bin")
        assertEquals("", asr.getSenseVoiceModelPath(SettingsManager.SENSEVOICE_PROVIDER_NPU))
        asr.setSenseVoiceModelPath(currentPath)
        llm.setLlmModelPath("/models/gemma-4-E2B-it.litertlm")
        ai.setAiSubtitleConcurrentFiles(0)
        assertFalse(vad.isVadUseBuiltInModel())

        snapshots.resetToDefaults()

        assertEquals(1, ai.getAiSubtitleConcurrentFiles())
        assertTrue(vad.isVadUseBuiltInModel())
        assertEquals("/models/custom.onnx", vad.getVadModelPath())
        assertEquals(SettingsManager.SENSEVOICE_PROVIDER_CPU, asr.getSenseVoiceProvider())
        assertEquals("/models/cpu.onnx", asr.getSenseVoiceModelPath(SettingsManager.SENSEVOICE_PROVIDER_CPU))
        assertEquals(currentPath, asr.getSenseVoiceModelPath(SettingsManager.SENSEVOICE_PROVIDER_NPU))
        assertEquals("/models/gemma-4-E2B-it.litertlm", llm.getLlmModelPath())
        assertEquals(123, editor.getRecentSubtitleColors().first())
        assertFalse(prefs.contains("subtitle_color"))
        assertNull(files.getPersistedOutputDirectory("batch_convert"))
        files.setOutputDirectoryPersistenceEnabled(true)
        assertEquals("content://sample/output", files.getPersistedOutputDirectory("batch_convert"))
    }

    @Test
    fun gemmaSettingsUseGalleryValuesAndPreserveExistingSelections() {
        assertEquals(4000, llm.getLlmContextSize())
        assertEquals(1000, llm.getLlmThinkingBudget())
        assertEquals(1f, llm.getLlmTemperature(), 0f)
        assertEquals(64, llm.getLlmTopK())
        assertEquals(0.95f, llm.getLlmTopP(), 0f)
        assertTrue(llm.isLlmGpuPreferred())
        assertFalse(llm.isLlmMtpEnabled())
        val defaults = snapshots.exportSettingsSnapshot()
        assertEquals(64, defaults["llm_top_k"])
        assertEquals(false, defaults["llm_adaptive_mtp"])
        assertEquals(true, defaults["llm_auto_context_compact"])
        llm.setLlmModelPath("/models/gemma-4-E4B-it.litertlm")
        llm.setLlmMtpEnabled(true)
        llm.setLlmAutoCompactEnabled(false)
        llm.setLlmTopK(8)
        assertEquals(0, snapshots.restoreSettingsSnapshot(mapOf("llm_context_size" to 2048, "llm_temperature" to 0.8f)))
        assertTrue(llm.isLlmMtpEnabled())
        assertFalse(llm.isLlmAutoCompactEnabled())
        assertEquals(8, llm.getLlmTopK())
        assertEquals(2048, llm.getLlmContextSize())
        assertEquals(0.8f, llm.getLlmTemperature(), 0f)
        assertEquals(2, snapshots.restoreSettingsSnapshot(mapOf("llm_top_k" to 101, "llm_adaptive_mtp" to 1)))
        assertEquals(8, llm.getLlmTopK())
        llm.resetGenerationSettings()
        assertTrue(llm.isLlmAutoCompactEnabled())
        assertEquals(4000, llm.getLlmContextSize())
        assertEquals(64, llm.getLlmTopK())
        assertFalse(llm.isLlmMtpEnabled())
        assertEquals("/models/gemma-4-E4B-it.litertlm", llm.getLlmModelPath())
    }

    @Test
    fun gemmaNpuSelectionRoundTripsSeparatelyAndMasksOnlyEffectiveGpuPreferences() {
        val model = GemmaNpuModels.orderedFor("SM8650").first()
        llm.setLlmModelPath("/cpu/model.litertlm")
        llm.setLlmGpuPreferred(true)
        llm.setLlmMtpEnabled(true)
        llm.setLlmContextSize(8192)
        llm.setLlmNpuEnabled(true)
        assertEquals("", llm.getLlmModelPath())
        llm.setLlmModelPath("/npu/model.litertlm", optionId = model.option.id)
        assertFalse(llm.isLlmGpuPreferred())
        assertFalse(llm.isLlmMtpEnabled())
        assertEquals(4096, llm.getLlmContextSize())
        val snapshot = snapshots.exportSettingsSnapshot().filterKeys { it.startsWith("llm_") }
        assertEquals(true, snapshot["llm_prefer_gpu"])
        assertEquals(true, snapshot["llm_adaptive_mtp"])
        assertEquals(8192, snapshot["llm_context_size"])
        prefs.edit().clear().commit()
        assertEquals(0, snapshots.restoreSettingsSnapshot(snapshot))
        assertTrue(llm.isLlmNpuEnabled())
        assertEquals("/npu/model.litertlm", llm.getLlmModelPath())
        assertEquals("/cpu/model.litertlm", LocalLlmSettings(prefs, context, npuAvailable = false).getLlmModelPath())
        llm.clearLlmModelPath()
        assertTrue(llm.getLlmModelPath().isEmpty())
        llm.setLlmNpuEnabled(false)
        assertEquals("/cpu/model.litertlm", llm.getLlmModelPath())
        assertTrue(llm.isLlmGpuPreferred())
        assertTrue(llm.isLlmMtpEnabled())
        assertEquals(8192, llm.getLlmContextSize())
    }

    @Test
    fun partialRestoreValidatesEachFeatureAndAppliesTheIncomingContextLimit() {
        ai.setAiSubtitleConcurrentFiles(4)
        val skipped = snapshots.restoreSettingsSnapshot(linkedMapOf(
            "llm_thinking_budget" to 8192,
            "llm_context_size" to 2048,
            "vad_threshold" to Float.NaN,
            "hardware_decoding_enabled" to 1,
            "ai_subtitle_concurrent_files" to -1,
            "unknown" to true,
        ))
        assertEquals(4, skipped)
        assertEquals(2048, llm.getLlmContextSize())
        assertEquals(2048, prefs.getInt("llm_thinking_budget", -1))
        assertEquals(4, ai.getAiSubtitleConcurrentFiles())
        assertTrue(editor.isHardwareDecodingEnabled())
        assertFalse(prefs.contains("vad_threshold"))
        assertFalse(prefs.contains("unknown"))
    }

    @Test
    fun timelineSnapshotRetainsMaskedChoicesAndSharedParakeetKeys() {
        val qwen = SettingsManager.ASR_MODEL_QWEN3_ASR
        timeline.setSpeechTokenTimestampEnabled(true, qwen)
        timeline.setAsrVadTimestampEnabled(qwen, true)
        timeline.setSpeechFixedSegmentSeconds(12, SettingsManager.ASR_MODEL_PARAKEET_TDT)
        assertFalse(timeline.isSpeechTokenTimestampEnabled(qwen))
        val exported = snapshots.exportSettingsSnapshot()
        assertEquals(true, exported["asr_timeline_qwen3_asr_token_enabled"])
        assertEquals(12, exported["asr_timeline_parakeet_fixed_segment_seconds"])

        snapshots.resetToDefaults()
        assertEquals(0, snapshots.restoreSettingsSnapshot(exported))
        assertFalse(timeline.isSpeechTokenTimestampEnabled(qwen))
        timeline.setAsrVadTimestampEnabled(qwen, false)
        assertTrue(timeline.isSpeechTokenTimestampEnabled(qwen))
        assertEquals(12, timeline.getSpeechFixedSegmentSeconds(SettingsManager.ASR_MODEL_PARAKEET_CTC_JA))
    }

    @Test
    fun restoringHardwareDecodingNotifiesExistingCollectors() = runBlocking {
        val values = withTimeout(5000) {
            editor.hardwareDecodingChanges.onEach { enabled ->
                if (enabled) snapshots.restoreSettingsSnapshot(mapOf("hardware_decoding_enabled" to false))
            }.take(2).toList()
        }
        assertEquals(listOf(true, false), values)
    }
}
