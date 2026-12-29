package com.subtitleedit.util.settings

import android.content.SharedPreferences
import com.subtitleedit.localllm.GemmaDefaults
import com.subtitleedit.util.AiProviderConfig
import com.subtitleedit.util.CustomAiProviders
import com.subtitleedit.util.RestoreSkipReason
import com.subtitleedit.util.SettingsSnapshotFields

/** 各功能登记自己的读写类型和约束。这里负责组合备份、处理跨字段依赖和一次性提交恢复结果。 */
internal class SettingsSnapshots(
    private val prefs: SharedPreferences,
    private val general: GeneralSettings,
    private val editor: EditorSettings,
    private val files: FileSettings,
    private val demix: DemixSettings,
    private val llm: LocalLlmSettings,
    private val ai: AiSettings,
    private val asr: AsrModelSettings,
    private val vad: VadSettings,
    private val timeline: SpeechTimelineSettings,
) {
    // 缺失组件时按整组跳过，避免用不同来源的文件拼成模型。
    val modelPathGroups by lazy {
        buildList {
            addAll(asr.modelPathGroups())
            add(listOf(KEY_VAD_MODEL_PATH))
            addAll(llm.modelPathGroups())
            addAll(demix.modelPathGroups())
        }
    }

    /** Export effective defaults even if the corresponding screen has never been opened. */
    fun exportSettingsSnapshot(): Map<String, Any> = snapshotFields(ai.getAiProviders()).export()

    private fun snapshotFields(providers: List<AiProviderConfig.Provider>) = SettingsSnapshotFields().apply {
        general.registerFields(this)
        editor.registerFields(this)
        files.registerFields(this)
        // References and history are optional. Do not erase local resources absent on the source.
        modelPathGroups.flatten().forEach { key -> field(key, { prefs.getString(key, null) }) }
        editor.registerHistory(this)
        files.registerHistory(this)
        general.registerLanguageFields(this)
        demix.registerFields(this)
        ai.registerFields(this, providers)
        asr.registerFields(this)
        vad.registerFields(this)
        timeline.registerFields(this)
    }

    /** Merge partial backups, rejecting unknown keys and mismatches before changing preferences. */
    fun restoreSettingsSnapshot(values: Map<String, Any?>, onSkip: (String, RestoreSkipReason) -> Unit = { _, _ -> }): Int {
        val restoredProviders = (values[KEY_AI_CUSTOM_PROVIDERS] as? String)?.let(CustomAiProviders::decodeBackup)
        val fields = snapshotFields(AiProviderConfig.providers + (restoredProviders ?: ai.getCustomAiProviders()))
        val editor = prefs.edit()
        if (restoredProviders != null) {
            val restoredIds = restoredProviders.map { it.id }.toSet()
            ai.getCustomAiProviders().filter { it.id !in restoredIds }.forEach { provider ->
                ai.removeAiProviderPreferences(provider.id, editor)
            }
        }
        var skipped = 0
        values.forEach { (key, value) ->
            if (key == "waveform_cache_location") return@forEach // Obsolete in older backups.
            val rejection = fields.rejection(key, value)
            when {
                rejection != null -> { skipped++; onSkip(key, rejection) }
                key == KEY_AI_CUSTOM_PROVIDERS -> if (restoredProviders == null) {
                    skipped++
                    onSkip(key, RestoreSkipReason.CUSTOM_PROVIDERS)
                } else {
                    editor.putString(key, CustomAiProviders.encode(restoredProviders))
                }
                value == null || (key == KEY_PAGE_TRANSLATION_SOURCE && value == "") -> editor.remove(key)
                value is String -> editor.putString(key, value)
                value is Boolean -> editor.putBoolean(key, value)
                value is Int && key == KEY_LLM_THINKING_BUDGET -> {
                    val context = (values[KEY_LLM_CONTEXT_SIZE] as? Int)
                        ?.takeIf { it in GemmaDefaults.MIN_CONTEXT..GemmaDefaults.MAX_CONTEXT }
                        ?: llm.getLlmContextSize()
                    editor.putInt(key, value.coerceAtMost(context))
                }
                value is Int -> editor.putInt(key, value)
                value is Float -> editor.putFloat(key, value)
            }
        }
        // Partial backups from older versions can contain only the trim preference.
        when {
            values[KEY_ALLOW_OVERLAP] == true -> editor.putBoolean(KEY_TRIM_NEIGHBORS, false)
            values[KEY_TRIM_NEIGHBORS] == true -> editor.putBoolean(KEY_ALLOW_OVERLAP, false)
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
        snapshotFields(ai.getAiProviders()).keys.forEach { key ->
            if (key !in preserved && !key.startsWith(KEY_OUTPUT_DIRECTORY_PREFIX) &&
                !key.startsWith("${KEY_AI_CUSTOM_BASE_URL}_")
            ) editor.remove(key)
        }
        // An external model path otherwise implicitly disables the built-in VAD.
        if (prefs.contains(KEY_VAD_MODEL_PATH)) editor.putBoolean(KEY_VAD_USE_BUILT_IN_MODEL, true)
        editor.apply()
    }
}
