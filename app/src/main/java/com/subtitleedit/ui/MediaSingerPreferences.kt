package com.subtitleedit.ui

import android.content.Context
import com.subtitleedit.library.AlbumSortField
import com.subtitleedit.library.AlbumTrackSortField
import com.subtitleedit.library.AlbumTrackSortOptions
import com.subtitleedit.library.MediaCreditRole
import com.subtitleedit.library.SingerSortField
import com.subtitleedit.util.RestoreSkipReason
import com.subtitleedit.util.SettingsSnapshotStore
import com.subtitleedit.util.restoreSettingsSnapshot

internal enum class SingerMoreInfo { AUTO, NONE, TRACK_COUNT, DURATION, UPDATED_AT, YEAR }

internal data class MediaSingerViewOptions(
    val moreInfo: SingerMoreInfo = SingerMoreInfo.AUTO,
    val groupTracks: Boolean = true,
    val quickSearch: Boolean = true,
    val sortField: SingerSortField = SingerSortField.NAME,
    val ascending: Boolean = true,
    val albumSortField: AlbumSortField = AlbumSortField.NAME,
    val albumAscending: Boolean = true,
    val trackSort: AlbumTrackSortOptions = AlbumTrackSortOptions()
)

/** Each credit category owns its presentation; the existing singer store remains compatible. */
internal class MediaSingerPreferences(context: Context, role: MediaCreditRole = MediaCreditRole.SINGER) : SettingsSnapshotStore {
    private val preferences = context.applicationContext.getSharedPreferences(
        when (role) {
            MediaCreditRole.SINGER -> "media_singer_view"
            MediaCreditRole.ARTIST -> "media_artist_view"
            MediaCreditRole.COMPOSER -> "media_composer_view"
            MediaCreditRole.GENRE -> "media_genre_view"
        },
        Context.MODE_PRIVATE
    )

    fun load(): MediaSingerViewOptions = MediaSingerViewOptions(
        moreInfo = enumPreference("more_info", SingerMoreInfo.AUTO),
        groupTracks = preferences.getBoolean("group_tracks", true),
        quickSearch = preferences.getBoolean("quick_search", true),
        sortField = enumPreference("sort_field", SingerSortField.NAME),
        ascending = preferences.getBoolean("ascending", true),
        albumSortField = enumPreference("album_sort_field", AlbumSortField.NAME),
        albumAscending = preferences.getBoolean("album_ascending", true),
        trackSort = AlbumTrackSortOptions(
            field = enumPreference("track_sort_field", AlbumTrackSortField.TRACK_NUMBER),
            ascending = preferences.getBoolean("track_sort_ascending", true)
        )
    )

    fun save(options: MediaSingerViewOptions) {
        preferences.edit()
            .putString("more_info", options.moreInfo.name)
            .putBoolean("group_tracks", options.groupTracks)
            .putBoolean("quick_search", options.quickSearch)
            .putString("sort_field", options.sortField.name)
            .putBoolean("ascending", options.ascending)
            .putString("album_sort_field", options.albumSortField.name)
            .putBoolean("album_ascending", options.albumAscending)
            .putString("track_sort_field", options.trackSort.field.name)
            .putBoolean("track_sort_ascending", options.trackSort.ascending)
            .apply()
    }

    override fun exportSettingsSnapshot(): Map<String, Any> = load().let { options ->
        linkedMapOf(
            "more_info" to options.moreInfo.name,
            "group_tracks" to options.groupTracks,
            "quick_search" to options.quickSearch,
            "sort_field" to options.sortField.name,
            "ascending" to options.ascending,
            "album_sort_field" to options.albumSortField.name,
            "album_ascending" to options.albumAscending,
            "track_sort_field" to options.trackSort.field.name,
            "track_sort_ascending" to options.trackSort.ascending
        )
    }

    override fun restoreSettingsSnapshot(values: Map<String, Any>, onSkip: (String, RestoreSkipReason) -> Unit): Int =
        preferences.restoreSettingsSnapshot(values, exportSettingsSnapshot(), onSkip = onSkip) { key, value ->
            when (key) {
                "more_info" -> SingerMoreInfo.entries.any { it.name == value }
                "sort_field" -> SingerSortField.entries.any { it.name == value }
                "album_sort_field" -> AlbumSortField.entries.any { it.name == value }
                "track_sort_field" -> AlbumTrackSortField.entries.any { it.name == value }
                else -> true
            }
        }

    override fun resetToDefaults() = preferences.edit().clear().apply()

    private inline fun <reified T : Enum<T>> enumPreference(key: String, fallback: T): T =
        preferences.getString(key, null)?.let { stored ->
            enumValues<T>().firstOrNull { it.name == stored }
        } ?: fallback
}
