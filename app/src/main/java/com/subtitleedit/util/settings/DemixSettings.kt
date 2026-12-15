package com.subtitleedit.util.settings

import android.content.SharedPreferences
import com.subtitleedit.util.SettingsManager.Companion.DEMIX_MODEL_FT
import com.subtitleedit.util.SettingsManager.Companion.DEMIX_MODEL_GENERAL
import com.subtitleedit.util.SettingsSnapshotFields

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

internal class DemixSettings(private val prefs: SharedPreferences) {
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

    fun modelPathGroups(): List<List<String>> = buildList {
        add(listOf(KEY_DEMIX_GENERAL_MODEL_URI))
        add(listOf(KEY_DEMIX_VOCALS_MODEL_URI, KEY_DEMIX_DRUMS_MODEL_URI,
            KEY_DEMIX_BASS_MODEL_URI, KEY_DEMIX_OTHER_MODEL_URI))
    }

    fun registerFields(fields: SettingsSnapshotFields) = with(fields) {
        field(KEY_DEMIX_MODEL_TYPE, ::getDemixModelType) { it == DEMIX_MODEL_GENERAL || it == DEMIX_MODEL_FT }
        field(KEY_DEMIX_ORT_INTRA_OP_THREADS, ::getDemixOrtIntraOpThreads) {
            it in MIN_DEMIX_ORT_INTRA_OP_THREADS..MAX_DEMIX_ORT_INTRA_OP_THREADS
        }
        field(KEY_DEMIX_ORT_CHUNK_PARALLEL, ::isDemixOrtChunkParallelEnabled)
        field(KEY_DEMIX_ORT_GRAPH_OPTIMIZATION, ::isDemixOrtGraphOptimizationEnabled)
        field(KEY_DEMIX_ORT_CPU_ARENA, ::isDemixOrtCpuArenaEnabled)
    }
}
