package com.subtitleedit.util.settings

import android.content.SharedPreferences
import com.subtitleedit.util.SettingsManager.Companion.WAVEFORM_CACHE_APP
import com.subtitleedit.util.SettingsManager.Companion.WAVEFORM_CACHE_SOURCE
import com.subtitleedit.util.SettingsSnapshotFields
import com.subtitleedit.util.SubtitleEntryOps
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import org.json.JSONArray

private const val KEY_WAVEFORM_CACHE_LOCATION = "waveform_cache_location"
private const val KEY_LOOP_SELECTED_SUBTITLE = "loop_selected_subtitle"
private const val KEY_SELECT_PLAYING_SUBTITLE = "select_playing_subtitle"
private const val KEY_HARDWARE_DECODING = "hardware_decoding_enabled"
private const val KEY_NEW_DURATION = "editor_new_duration_ms"
private const val KEY_INSERT_DURATION = "editor_insert_duration_ms"
private const val KEY_TRIM_NEIGHBORS = "editor_trim_neighbors"
private const val KEY_CONFIRM_DELETE = "editor_confirm_delete"
private const val KEY_REMOVE_BLANKS = "editor_remove_blank_on_open"
private const val KEY_AUTO_OPEN_VIDEO = "editor_auto_open_video"
private const val KEY_SAVE_AS_NAME = "editor_save_as_name"
private const val KEY_AUTO_SAVE = "editor_auto_save"
private const val KEY_AUTO_BACKUP = "editor_auto_backup"
private const val KEY_BACKUP_INTERVAL = "editor_backup_interval_minutes"
private const val KEY_BACKUP_RETENTION = "editor_backup_retention_minutes"
private const val KEY_SUBTITLE_COLOR = "subtitle_color"
internal const val KEY_RECENT_SUBTITLE_COLORS = "recent_subtitle_colors"
private val DEFAULT_SUBTITLE_COLORS = listOf(
    0xFFFFFF00.toInt(), 0xFFFF0000.toInt(), 0xFF008000.toInt(), 0xFF0000FF.toInt(),
    0xFFFFFFFF.toInt(), 0xFF000000.toInt(), 0xFF00FFFF.toInt(), 0xFFFFA500.toInt()
)

internal enum class SaveAsName { SUBTITLE, VIDEO, TIME }

internal data class EditorGeneralSettings(
    val newDurationMs: Int = 3000,
    val insertDurationMs: Int = SubtitleEntryOps.DEFAULT_NEW_SUBTITLE_DURATION_MS.toInt(),
    val loopSelected: Boolean = false,
    val selectPlaying: Boolean = false,
    val hardwareDecoding: Boolean = true,
    val trimNeighbors: Boolean = false,
    val confirmDelete: Boolean = true,
    val removeBlanks: Boolean = false,
    val autoOpenVideo: Boolean = true,
    val saveAsName: SaveAsName = SaveAsName.SUBTITLE,
    val autoSave: Boolean = false,
    val autoBackup: Boolean = true,
    val backupIntervalMinutes: Int = 5,
    val retentionMinutes: Int = 90
)

internal class EditorSettings(private val prefs: SharedPreferences) {
    private val defaults = EditorGeneralSettings()

    var general: EditorGeneralSettings
        get() = EditorGeneralSettings(
            newDurationMs = prefs.getInt(KEY_NEW_DURATION, defaults.newDurationMs),
            insertDurationMs = prefs.getInt(KEY_INSERT_DURATION, defaults.insertDurationMs),
            loopSelected = isLoopSelectedSubtitleEnabled(),
            selectPlaying = isSelectPlayingSubtitleEnabled(),
            hardwareDecoding = isHardwareDecodingEnabled(),
            trimNeighbors = prefs.getBoolean(KEY_TRIM_NEIGHBORS, defaults.trimNeighbors),
            confirmDelete = prefs.getBoolean(KEY_CONFIRM_DELETE, defaults.confirmDelete),
            removeBlanks = prefs.getBoolean(KEY_REMOVE_BLANKS, defaults.removeBlanks),
            autoOpenVideo = prefs.getBoolean(KEY_AUTO_OPEN_VIDEO, defaults.autoOpenVideo),
            saveAsName = SaveAsName.entries.firstOrNull { it.name == prefs.getString(KEY_SAVE_AS_NAME, null) }
                ?: defaults.saveAsName,
            autoSave = prefs.getBoolean(KEY_AUTO_SAVE, defaults.autoSave),
            autoBackup = prefs.getBoolean(KEY_AUTO_BACKUP, defaults.autoBackup),
            backupIntervalMinutes = prefs.getInt(KEY_BACKUP_INTERVAL, defaults.backupIntervalMinutes),
            retentionMinutes = prefs.getInt(KEY_BACKUP_RETENTION, defaults.retentionMinutes)
        )
        set(value) {
            require(value.newDurationMs > 0 && value.insertDurationMs > 0)
            require(value.backupIntervalMinutes > 0 && value.retentionMinutes >= 0)
            prefs.edit()
                .putInt(KEY_NEW_DURATION, value.newDurationMs)
                .putInt(KEY_INSERT_DURATION, value.insertDurationMs)
                .putBoolean(KEY_LOOP_SELECTED_SUBTITLE, value.loopSelected)
                .putBoolean(KEY_SELECT_PLAYING_SUBTITLE, value.selectPlaying)
                .putBoolean(KEY_HARDWARE_DECODING, value.hardwareDecoding)
                .putBoolean(KEY_TRIM_NEIGHBORS, value.trimNeighbors)
                .putBoolean(KEY_CONFIRM_DELETE, value.confirmDelete)
                .putBoolean(KEY_REMOVE_BLANKS, value.removeBlanks)
                .putBoolean(KEY_AUTO_OPEN_VIDEO, value.autoOpenVideo)
                .putString(KEY_SAVE_AS_NAME, value.saveAsName.name)
                .putBoolean(KEY_AUTO_SAVE, value.autoSave)
                .putBoolean(KEY_AUTO_BACKUP, value.autoBackup)
                .putInt(KEY_BACKUP_INTERVAL, value.backupIntervalMinutes)
                .putInt(KEY_BACKUP_RETENTION, value.retentionMinutes)
                .apply()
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

    fun registerFields(fields: SettingsSnapshotFields) = with(fields) {
        field(KEY_WAVEFORM_CACHE_LOCATION, ::getWaveformCacheLocation) {
            it == WAVEFORM_CACHE_APP || it == WAVEFORM_CACHE_SOURCE
        }
        field(KEY_LOOP_SELECTED_SUBTITLE, ::isLoopSelectedSubtitleEnabled)
        field(KEY_SELECT_PLAYING_SUBTITLE, ::isSelectPlayingSubtitleEnabled)
        field(KEY_HARDWARE_DECODING, ::isHardwareDecodingEnabled)
        field(KEY_SUBTITLE_COLOR, ::getSubtitleColor)
        field(KEY_NEW_DURATION, { general.newDurationMs }) { it > 0 }
        field(KEY_INSERT_DURATION, { general.insertDurationMs }) { it > 0 }
        field(KEY_TRIM_NEIGHBORS, { general.trimNeighbors })
        field(KEY_CONFIRM_DELETE, { general.confirmDelete })
        field(KEY_REMOVE_BLANKS, { general.removeBlanks })
        field(KEY_AUTO_OPEN_VIDEO, { general.autoOpenVideo })
        field(KEY_SAVE_AS_NAME, { general.saveAsName.name }) { name -> SaveAsName.entries.any { it.name == name } }
        field(KEY_AUTO_SAVE, { general.autoSave })
        field(KEY_AUTO_BACKUP, { general.autoBackup })
        field(KEY_BACKUP_INTERVAL, { general.backupIntervalMinutes }) { it > 0 }
        field(KEY_BACKUP_RETENTION, { general.retentionMinutes }) { it >= 0 }
    }

    fun registerHistory(fields: SettingsSnapshotFields) = with(fields) {
        field(KEY_RECENT_SUBTITLE_COLORS, { prefs.getString(KEY_RECENT_SUBTITLE_COLORS, null) }) {
            runCatching { JSONArray(it) }.isSuccess
        }
    }
}
