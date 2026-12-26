package com.subtitleedit.util.settings

import android.content.SharedPreferences
import com.subtitleedit.util.SettingsSnapshotFields
import com.subtitleedit.util.SubtitleEntryOps
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import org.json.JSONArray

private const val KEY_LOOP_SELECTED_SUBTITLE = "loop_selected_subtitle"
private const val KEY_SELECT_PLAYING_SUBTITLE = "select_playing_subtitle"
private const val KEY_HARDWARE_DECODING = "hardware_decoding_enabled"
private const val KEY_NEW_DURATION = "editor_new_duration_ms"
private const val KEY_INSERT_DURATION = "editor_insert_duration_ms"
internal const val KEY_TRIM_NEIGHBORS = "editor_trim_neighbors"
internal const val KEY_ALLOW_OVERLAP = "editor_allow_overlap"
private const val KEY_AUTO_GENERATE = "editor_waveform_auto_generate"
private const val KEY_TAP_ACTION = "editor_waveform_tap_action"
private const val KEY_FONT_SIZE = "editor_waveform_font_size_px"
private const val KEY_AUDIO_FORMAT = "editor_extract_audio_format"
private const val KEY_SAMPLE_RATE = "editor_extract_sample_rate"
private const val KEY_BITRATE = "editor_extract_bitrate_kbps"
private const val KEY_SEEK_ON_DRAG = "editor_waveform_seek_on_drag"
private const val KEY_SHOW_GRID = "editor_waveform_grid"
private const val KEY_VIDEO_HEIGHT = "editor_video_height_dp"
private const val KEY_WAVEFORM_HEIGHT = "editor_waveform_height_dp"
private const val KEY_SUBTITLE_LINES = "editor_subtitle_text_lines"
private const val KEY_COMPACT_LIST = "editor_compact_list"
private const val KEY_INTERFACE_FONT_SIZE = "editor_interface_font_size_sp"
private const val KEY_LIST_TIME_FONT_SIZE = "editor_list_time_font_size_sp"
private const val KEY_LIST_SUBTITLE_FONT_SIZE = "editor_list_subtitle_font_size_sp"
private const val KEY_SOURCE_FONT_SIZE = "editor_source_font_size_sp"
private const val KEY_SUBTITLE_INDEX_RIGHT = "editor_subtitle_index_right"
private const val KEY_LIST_SHOW_TIMESTAMPS = "editor_list_show_timestamps"
private const val KEY_LIST_SHOW_INDEX = "editor_list_show_index"
private const val KEY_LIST_SHOW_JUMP = "editor_list_show_jump"
private const val KEY_LIST_SHOW_SET_TIME = "editor_list_show_set_time"
private const val KEY_SELECTED_SHOW_TIMESTAMPS = "editor_selected_show_timestamps"
private const val KEY_SELECTED_SHOW_INDEX = "editor_selected_show_index"
private const val KEY_SELECTED_SHOW_JUMP = "editor_selected_show_jump"
private const val KEY_SELECTED_SHOW_SET_TIME = "editor_selected_show_set_time"
private const val KEY_ACTION_BUTTONS_HORIZONTAL = "editor_action_buttons_horizontal"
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

internal data class EditorAppearanceSettings(
    val videoHeightDp: Int = DEFAULT_VIDEO_HEIGHT,
    val waveformHeightDp: Int = DEFAULT_WAVEFORM_HEIGHT,
    val subtitleLines: Int = 2,
    val compactList: Boolean = false,
    val interfaceFontSizeSp: Int = DEFAULT_INTERFACE_FONT_SIZE,
    val listTimeFontSizeSp: Int = DEFAULT_LIST_TIME_FONT_SIZE,
    val listSubtitleFontSizeSp: Int = DEFAULT_LIST_SUBTITLE_FONT_SIZE,
    val sourceFontSizeSp: Int = DEFAULT_SOURCE_FONT_SIZE,
    val subtitleIndexRight: Boolean = false,
    val listShowTimestamps: Boolean = true,
    val listShowIndex: Boolean = true,
    val listShowJump: Boolean = true,
    val listShowSetTime: Boolean = true,
    val selectedShowTimestamps: Boolean = true,
    val selectedShowIndex: Boolean = true,
    val selectedShowJump: Boolean = true,
    val selectedShowSetTime: Boolean = true,
    val actionButtonsHorizontal: Boolean = false
) {
    init {
        require(videoHeightDp in VIDEO_HEIGHTS && waveformHeightDp in WAVEFORM_HEIGHTS && subtitleLines in LINE_COUNTS &&
            interfaceFontSizeSp in INTERFACE_FONT_SIZES && listTimeFontSizeSp in LIST_TIME_FONT_SIZES &&
            listSubtitleFontSizeSp in LIST_SUBTITLE_FONT_SIZES && sourceFontSizeSp in SOURCE_FONT_SIZES)
    }

    companion object {
        const val DEFAULT_VIDEO_HEIGHT = 180
        const val DEFAULT_WAVEFORM_HEIGHT = 185
        val VIDEO_HEIGHTS = 64..600
        val WAVEFORM_HEIGHTS = 96..600
        val LINE_COUNTS = 1..5
        const val DEFAULT_INTERFACE_FONT_SIZE = 14
        const val DEFAULT_LIST_TIME_FONT_SIZE = 12
        const val DEFAULT_LIST_SUBTITLE_FONT_SIZE = 14
        const val DEFAULT_SOURCE_FONT_SIZE = 14
        val INTERFACE_FONT_SIZES = 10..24
        val LIST_TIME_FONT_SIZES = 8..24
        val LIST_SUBTITLE_FONT_SIZES = 8..32
        val SOURCE_FONT_SIZES = 8..32
    }
}

internal data class EditorGeneralSettings(
    val newDurationMs: Int = 3000,
    val insertDurationMs: Int = SubtitleEntryOps.DEFAULT_NEW_SUBTITLE_DURATION_MS.toInt(),
    val loopSelected: Boolean = false,
    val selectPlaying: Boolean = false,
    val hardwareDecoding: Boolean = true,
    val confirmDelete: Boolean = true,
    val removeBlanks: Boolean = true,
    val autoOpenVideo: Boolean = true,
    val saveAsName: SaveAsName = SaveAsName.SUBTITLE,
    val autoSave: Boolean = false,
    val autoBackup: Boolean = true,
    val backupIntervalMinutes: Int = 5,
    val retentionMinutes: Int = 90
)

internal class EditorSettings(private val prefs: SharedPreferences) {
    private val defaults = EditorGeneralSettings()
    private val appearanceDefaults = EditorAppearanceSettings()

    private val waveDefaults = WaveformSettings()

    var appearance: EditorAppearanceSettings
        get() = EditorAppearanceSettings(
            videoHeightDp = prefs.getInt(KEY_VIDEO_HEIGHT, appearanceDefaults.videoHeightDp)
                .coerceIn(EditorAppearanceSettings.VIDEO_HEIGHTS),
            waveformHeightDp = prefs.getInt(KEY_WAVEFORM_HEIGHT, appearanceDefaults.waveformHeightDp)
                .coerceIn(EditorAppearanceSettings.WAVEFORM_HEIGHTS),
            subtitleLines = prefs.getInt(KEY_SUBTITLE_LINES, appearanceDefaults.subtitleLines)
                .coerceIn(EditorAppearanceSettings.LINE_COUNTS),
            compactList = prefs.getBoolean(KEY_COMPACT_LIST, appearanceDefaults.compactList),
            interfaceFontSizeSp = prefs.getInt(KEY_INTERFACE_FONT_SIZE, appearanceDefaults.interfaceFontSizeSp)
                .coerceIn(EditorAppearanceSettings.INTERFACE_FONT_SIZES),
            listTimeFontSizeSp = prefs.getInt(KEY_LIST_TIME_FONT_SIZE, appearanceDefaults.listTimeFontSizeSp)
                .coerceIn(EditorAppearanceSettings.LIST_TIME_FONT_SIZES),
            listSubtitleFontSizeSp = prefs.getInt(KEY_LIST_SUBTITLE_FONT_SIZE, appearanceDefaults.listSubtitleFontSizeSp)
                .coerceIn(EditorAppearanceSettings.LIST_SUBTITLE_FONT_SIZES),
            sourceFontSizeSp = prefs.getInt(KEY_SOURCE_FONT_SIZE, appearanceDefaults.sourceFontSizeSp)
                .coerceIn(EditorAppearanceSettings.SOURCE_FONT_SIZES),
            subtitleIndexRight = prefs.getBoolean(KEY_SUBTITLE_INDEX_RIGHT, appearanceDefaults.subtitleIndexRight),
            listShowTimestamps = prefs.getBoolean(KEY_LIST_SHOW_TIMESTAMPS, appearanceDefaults.listShowTimestamps),
            listShowIndex = prefs.getBoolean(KEY_LIST_SHOW_INDEX, appearanceDefaults.listShowIndex),
            listShowJump = prefs.getBoolean(KEY_LIST_SHOW_JUMP, appearanceDefaults.listShowJump),
            listShowSetTime = prefs.getBoolean(KEY_LIST_SHOW_SET_TIME, appearanceDefaults.listShowSetTime),
            selectedShowTimestamps = prefs.getBoolean(KEY_SELECTED_SHOW_TIMESTAMPS, appearanceDefaults.selectedShowTimestamps),
            selectedShowIndex = prefs.getBoolean(KEY_SELECTED_SHOW_INDEX, appearanceDefaults.selectedShowIndex),
            selectedShowJump = prefs.getBoolean(KEY_SELECTED_SHOW_JUMP, appearanceDefaults.selectedShowJump),
            selectedShowSetTime = prefs.getBoolean(KEY_SELECTED_SHOW_SET_TIME, appearanceDefaults.selectedShowSetTime),
            actionButtonsHorizontal = prefs.getBoolean(KEY_ACTION_BUTTONS_HORIZONTAL, appearanceDefaults.actionButtonsHorizontal)
        )
        set(value) {
            prefs.edit()
                .putInt(KEY_VIDEO_HEIGHT, value.videoHeightDp)
                .putInt(KEY_WAVEFORM_HEIGHT, value.waveformHeightDp)
                .putInt(KEY_SUBTITLE_LINES, value.subtitleLines)
                .putBoolean(KEY_COMPACT_LIST, value.compactList)
                .putInt(KEY_INTERFACE_FONT_SIZE, value.interfaceFontSizeSp)
                .putInt(KEY_LIST_TIME_FONT_SIZE, value.listTimeFontSizeSp)
                .putInt(KEY_LIST_SUBTITLE_FONT_SIZE, value.listSubtitleFontSizeSp)
                .putInt(KEY_SOURCE_FONT_SIZE, value.sourceFontSizeSp)
                .putBoolean(KEY_SUBTITLE_INDEX_RIGHT, value.subtitleIndexRight)
                .putBoolean(KEY_LIST_SHOW_TIMESTAMPS, value.listShowTimestamps)
                .putBoolean(KEY_LIST_SHOW_INDEX, value.listShowIndex)
                .putBoolean(KEY_LIST_SHOW_JUMP, value.listShowJump)
                .putBoolean(KEY_LIST_SHOW_SET_TIME, value.listShowSetTime)
                .putBoolean(KEY_SELECTED_SHOW_TIMESTAMPS, value.selectedShowTimestamps)
                .putBoolean(KEY_SELECTED_SHOW_INDEX, value.selectedShowIndex)
                .putBoolean(KEY_SELECTED_SHOW_JUMP, value.selectedShowJump)
                .putBoolean(KEY_SELECTED_SHOW_SET_TIME, value.selectedShowSetTime)
                .putBoolean(KEY_ACTION_BUTTONS_HORIZONTAL, value.actionButtonsHorizontal)
                .apply()
        }

    var waveform: WaveformSettings
        get() = WaveformSettings(
            autoGenerate = prefs.getBoolean(KEY_AUTO_GENERATE, waveDefaults.autoGenerate),
            collision = when {
                prefs.getBoolean(KEY_ALLOW_OVERLAP, false) -> WaveformCollision.ALLOW
                prefs.getBoolean(KEY_TRIM_NEIGHBORS, false) -> WaveformCollision.TRIM
                else -> WaveformCollision.LIMIT
            },
            tapAction = WaveformTapAction.entries.firstOrNull { it.name == prefs.getString(KEY_TAP_ACTION, null) }
                ?: waveDefaults.tapAction,
            fontSizePx = prefs.getInt(KEY_FONT_SIZE, waveDefaults.fontSizePx),
            audioFormat = ExtractAudioFormat.entries.firstOrNull { it.name == prefs.getString(KEY_AUDIO_FORMAT, null) }
                ?: waveDefaults.audioFormat,
            sampleRate = prefs.getInt(KEY_SAMPLE_RATE, waveDefaults.sampleRate),
            bitrateKbps = prefs.getInt(KEY_BITRATE, waveDefaults.bitrateKbps),
            seekOnDrag = prefs.getBoolean(KEY_SEEK_ON_DRAG, waveDefaults.seekOnDrag),
            showGrid = prefs.getBoolean(KEY_SHOW_GRID, waveDefaults.showGrid)
        )
        set(value) {
            prefs.edit()
                .putBoolean(KEY_AUTO_GENERATE, value.autoGenerate)
                .putBoolean(KEY_ALLOW_OVERLAP, value.collision == WaveformCollision.ALLOW)
                .putBoolean(KEY_TRIM_NEIGHBORS, value.collision == WaveformCollision.TRIM)
                .putString(KEY_TAP_ACTION, value.tapAction.name)
                .putInt(KEY_FONT_SIZE, value.fontSizePx)
                .putString(KEY_AUDIO_FORMAT, value.audioFormat.name)
                .putInt(KEY_SAMPLE_RATE, value.sampleRate)
                .putInt(KEY_BITRATE, value.bitrateKbps)
                .putBoolean(KEY_SEEK_ON_DRAG, value.seekOnDrag)
                .putBoolean(KEY_SHOW_GRID, value.showGrid)
                .apply()
        }

    var general: EditorGeneralSettings
        get() = EditorGeneralSettings(
            newDurationMs = prefs.getInt(KEY_NEW_DURATION, defaults.newDurationMs),
            insertDurationMs = prefs.getInt(KEY_INSERT_DURATION, defaults.insertDurationMs),
            loopSelected = isLoopSelectedSubtitleEnabled(),
            selectPlaying = isSelectPlayingSubtitleEnabled(),
            hardwareDecoding = isHardwareDecodingEnabled(),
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
        field(KEY_LOOP_SELECTED_SUBTITLE, ::isLoopSelectedSubtitleEnabled)
        field(KEY_SELECT_PLAYING_SUBTITLE, ::isSelectPlayingSubtitleEnabled)
        field(KEY_HARDWARE_DECODING, ::isHardwareDecodingEnabled)
        field(KEY_SUBTITLE_COLOR, ::getSubtitleColor)
        field(KEY_NEW_DURATION, { general.newDurationMs }) { it > 0 }
        field(KEY_INSERT_DURATION, { general.insertDurationMs }) { it > 0 }
        field(KEY_AUTO_GENERATE, { waveform.autoGenerate })
        field(KEY_ALLOW_OVERLAP, { waveform.collision == WaveformCollision.ALLOW })
        field(KEY_TRIM_NEIGHBORS, { waveform.collision == WaveformCollision.TRIM })
        field(KEY_TAP_ACTION, { waveform.tapAction.name }) { name -> WaveformTapAction.entries.any { it.name == name } }
        field(KEY_FONT_SIZE, { waveform.fontSizePx }) { it in WaveformSettings.FONT_SIZES }
        field(KEY_AUDIO_FORMAT, { waveform.audioFormat.name }) { name -> ExtractAudioFormat.entries.any { it.name == name } }
        field(KEY_SAMPLE_RATE, { waveform.sampleRate }) { it in WaveformSettings.SAMPLE_RATES }
        field(KEY_BITRATE, { waveform.bitrateKbps }) { it in WaveformSettings.BITRATES }
        field(KEY_SEEK_ON_DRAG, { waveform.seekOnDrag })
        field(KEY_SHOW_GRID, { waveform.showGrid })
        field(KEY_VIDEO_HEIGHT, { appearance.videoHeightDp }) { it in EditorAppearanceSettings.VIDEO_HEIGHTS }
        field(KEY_WAVEFORM_HEIGHT, { appearance.waveformHeightDp }) { it in EditorAppearanceSettings.WAVEFORM_HEIGHTS }
        field(KEY_SUBTITLE_LINES, { appearance.subtitleLines }) { it in EditorAppearanceSettings.LINE_COUNTS }
        field(KEY_COMPACT_LIST, { appearance.compactList })
        field(KEY_INTERFACE_FONT_SIZE, { appearance.interfaceFontSizeSp }) { it in EditorAppearanceSettings.INTERFACE_FONT_SIZES }
        field(KEY_LIST_TIME_FONT_SIZE, { appearance.listTimeFontSizeSp }) { it in EditorAppearanceSettings.LIST_TIME_FONT_SIZES }
        field(KEY_LIST_SUBTITLE_FONT_SIZE, { appearance.listSubtitleFontSizeSp }) { it in EditorAppearanceSettings.LIST_SUBTITLE_FONT_SIZES }
        field(KEY_SOURCE_FONT_SIZE, { appearance.sourceFontSizeSp }) { it in EditorAppearanceSettings.SOURCE_FONT_SIZES }
        field(KEY_SUBTITLE_INDEX_RIGHT, { appearance.subtitleIndexRight })
        field(KEY_LIST_SHOW_TIMESTAMPS, { appearance.listShowTimestamps })
        field(KEY_LIST_SHOW_INDEX, { appearance.listShowIndex })
        field(KEY_LIST_SHOW_JUMP, { appearance.listShowJump })
        field(KEY_LIST_SHOW_SET_TIME, { appearance.listShowSetTime })
        field(KEY_SELECTED_SHOW_TIMESTAMPS, { appearance.selectedShowTimestamps })
        field(KEY_SELECTED_SHOW_INDEX, { appearance.selectedShowIndex })
        field(KEY_SELECTED_SHOW_JUMP, { appearance.selectedShowJump })
        field(KEY_SELECTED_SHOW_SET_TIME, { appearance.selectedShowSetTime })
        field(KEY_ACTION_BUTTONS_HORIZONTAL, { appearance.actionButtonsHorizontal })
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
