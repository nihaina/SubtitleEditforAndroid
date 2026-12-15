package com.subtitleedit.util.settings

import android.content.SharedPreferences
import com.subtitleedit.util.SettingsManager.Companion.WAVEFORM_CACHE_APP
import com.subtitleedit.util.SettingsManager.Companion.WAVEFORM_CACHE_SOURCE
import com.subtitleedit.util.SettingsSnapshotFields
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import org.json.JSONArray

private const val KEY_WAVEFORM_CACHE_LOCATION = "waveform_cache_location"
private const val KEY_LOOP_SELECTED_SUBTITLE = "loop_selected_subtitle"
private const val KEY_SELECT_PLAYING_SUBTITLE = "select_playing_subtitle"
private const val KEY_HARDWARE_DECODING = "hardware_decoding_enabled"
private const val KEY_SUBTITLE_COLOR = "subtitle_color"
internal const val KEY_RECENT_SUBTITLE_COLORS = "recent_subtitle_colors"
private val DEFAULT_SUBTITLE_COLORS = listOf(
    0xFFFFFF00.toInt(), 0xFFFF0000.toInt(), 0xFF008000.toInt(), 0xFF0000FF.toInt(),
    0xFFFFFFFF.toInt(), 0xFF000000.toInt(), 0xFF00FFFF.toInt(), 0xFFFFA500.toInt()
)

internal class EditorSettings(private val prefs: SharedPreferences) {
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
    }

    fun registerHistory(fields: SettingsSnapshotFields) = with(fields) {
        field(KEY_RECENT_SUBTITLE_COLORS, { prefs.getString(KEY_RECENT_SUBTITLE_COLORS, null) }) {
            runCatching { JSONArray(it) }.isSuccess
        }
    }
}
