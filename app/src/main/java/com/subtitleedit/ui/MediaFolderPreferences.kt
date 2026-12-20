package com.subtitleedit.ui

import android.content.Context
import androidx.core.content.edit
import com.subtitleedit.library.MediaFolderOrder
import com.subtitleedit.model.FileSortDirection
import com.subtitleedit.model.FileSortField
import com.subtitleedit.util.SettingsManager
import com.subtitleedit.util.RestoreSkipReason
import com.subtitleedit.util.SettingsSnapshotStore
import com.subtitleedit.util.restoreSettingsSnapshot

internal class MediaFolderPreferences(context: Context) : SettingsSnapshotStore {
    private val preferences = context.applicationContext.getSharedPreferences("media_folder_view", Context.MODE_PRIVATE)
    private val settings = SettingsManager.getInstance(context)

    fun loadViewOptions(): MediaCollectionViewOptions = MediaCollectionViewOptions(
        viewMode = enumPreference("view_mode", AlbumViewMode.LIST_ART),
        gridSize = enumPreference("grid_size", AlbumGridSize.MEDIUM),
        showMoreInfo = preferences.getBoolean("show_more_info", true),
        quickSearch = preferences.getBoolean("quick_search", true)
    )

    fun saveViewOptions(options: MediaCollectionViewOptions) = preferences.edit {
        putString("view_mode", options.viewMode.name)
        putString("grid_size", options.gridSize.name)
        putBoolean("show_more_info", options.showMoreInfo)
        putBoolean("quick_search", options.quickSearch)
    }

    fun loadOrder(): MediaFolderOrder = MediaFolderOrder(
        enumPreference("field", settings.getFileSortField()),
        enumPreference("direction", settings.getFileSortDirection())
    )

    fun saveOrder(order: MediaFolderOrder) = preferences.edit {
        putString("field", order.field.name)
        putString("direction", order.direction.name)
    }

    override fun exportSettingsSnapshot(): Map<String, Any> {
        val options = loadViewOptions()
        val order = loadOrder()
        return linkedMapOf(
            "view_mode" to options.viewMode.name,
            "grid_size" to options.gridSize.name,
            "show_more_info" to options.showMoreInfo,
            "quick_search" to options.quickSearch,
            "field" to order.field.name,
            "direction" to order.direction.name
        )
    }

    override fun restoreSettingsSnapshot(values: Map<String, Any>, onSkip: (String, RestoreSkipReason) -> Unit): Int =
        preferences.restoreSettingsSnapshot(values, exportSettingsSnapshot(), onSkip = onSkip) { key, value ->
            when (key) {
                "view_mode" -> AlbumViewMode.entries.any { it.name == value }
                "grid_size" -> AlbumGridSize.entries.any { it.name == value }
                "field" -> FileSortField.entries.any { it.name == value }
                "direction" -> FileSortDirection.entries.any { it.name == value }
                else -> true
            }
        }

    override fun resetToDefaults() = preferences.edit().clear().apply()

    private inline fun <reified Value : Enum<Value>> enumPreference(key: String, fallback: Value): Value =
        preferences.getString(key, null)?.let { stored -> enumValues<Value>().firstOrNull { it.name == stored } } ?: fallback
}
