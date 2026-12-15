package com.subtitleedit.util.settings

import android.content.SharedPreferences
import com.subtitleedit.model.FileBrowserViewMode
import com.subtitleedit.model.FileSortDirection
import com.subtitleedit.model.FileSortField
import com.subtitleedit.util.BatchRename
import com.subtitleedit.util.BatchRenameHistory
import com.subtitleedit.util.ModelDirectoryManager
import com.subtitleedit.util.SettingsSnapshotFields
import java.io.File
import org.json.JSONArray

private const val KEY_MODEL_DIRECTORY = "model_directory"
private const val KEY_SHOW_ALL_FILE_TYPES = "show_all_file_types"
private const val KEY_SHOW_HIDDEN_FILES = "show_hidden_files"
private const val KEY_SHOW_FULL_FILE_NAMES = "show_full_file_names"
private const val KEY_FILE_SORT_FIELD = "file_sort_field"
private const val KEY_FILE_SORT_DIRECTION = "file_sort_direction"
private const val KEY_FILE_VIEW_MODE = "file_view_mode"
internal const val KEY_BATCH_RENAME_HISTORY = "batch_rename_history"
private const val KEY_PRESERVE_OUTPUT_DIRECTORIES = "preserve_output_directories"
internal const val KEY_OUTPUT_DIRECTORY_PREFIX = "output_directory_"
private const val KEY_SAVE_TO_SOURCE_DIRECTORY_PREFIX = "save_to_source_directory_"

internal class FileSettings(private val prefs: SharedPreferences) {
    fun applySoftwareDirectory() {
        ModelDirectoryManager.setSoftwareDirectory(
            prefs.getString(KEY_MODEL_DIRECTORY, null)
                ?.takeIf { it.isNotBlank() }
                ?.let(::File)
        )
    }

    /** Root directory for application-owned files. Models are stored in its models child. */
    fun getSoftwareDirectory(): File = ModelDirectoryManager.softwareDirectory()

    fun getModelDirectory(): File = ModelDirectoryManager.modelsDirectory()

    fun getSoftwareDirectoryPath(): String = getSoftwareDirectory().absolutePath

    fun getModelDirectoryPath(): String = getModelDirectory().absolutePath

    fun setModelDirectory(path: String) {
        val normalized = path.trim()
        require(normalized.isNotEmpty()) { "软件目录不能为空" }
        val directory = File(normalized).absoluteFile
        prefs.edit().putString(KEY_MODEL_DIRECTORY, directory.path).apply()
        ModelDirectoryManager.setSoftwareDirectory(directory)
    }

    fun setSoftwareDirectory(path: String) = setModelDirectory(path)

    private val outputTools = listOf(
        "auto_translate", "batch_convert", "media_convert", "media_mux",
        "speech_to_subtitle", "transcript_match", "vocal_separation"
    )

    fun resetModelDirectory() {
        prefs.edit().remove(KEY_MODEL_DIRECTORY).apply()
        ModelDirectoryManager.setSoftwareDirectory(null)
    }

    fun resetSoftwareDirectory() = resetModelDirectory()

    /** Rewrites persisted file and file-URI model references after a directory move. */
    fun rewriteModelDirectoryPaths(oldDirectory: File, newDirectory: File) {
        val oldPath = oldDirectory.absoluteFile.path
        val newPath = newDirectory.absoluteFile.path
        if (oldPath == newPath) return
        val editor = prefs.edit()
        prefs.all.forEach { (key, value) ->
            if (value is String && value.contains(oldPath)) {
                editor.putString(key, value.replace(oldPath, newPath))
            }
        }
        editor.apply()
    }

    /** Output folders under the previous software root must be recreated under the new root. */
    fun clearPersistedOutputDirectories() {
        val editor = prefs.edit()
        prefs.all.keys.filter { it.startsWith(KEY_OUTPUT_DIRECTORY_PREFIX) }
            .forEach(editor::remove)
        editor.apply()
    }

    /** 是否在重新打开工具时恢复用户上次选择的输出目录。 */
    fun isOutputDirectoryPersistenceEnabled(): Boolean {
        return prefs.getBoolean(KEY_PRESERVE_OUTPUT_DIRECTORIES, false)
    }

    fun setOutputDirectoryPersistenceEnabled(enabled: Boolean) {
        // 该设置会直接影响各工具启动时的目录选择，点击后立即落盘，避免快速退出应用时丢失。
        prefs.edit().putBoolean(KEY_PRESERVE_OUTPUT_DIRECTORIES, enabled).commit()
    }

    /**
     * 获取指定工具上次选择的输出目录 URI。关闭“输出目录保持”时始终不恢复。
     */
    fun getPersistedOutputDirectory(tool: String): String? {
        if (!isOutputDirectoryPersistenceEnabled()) return null
        return prefs.getString(outputDirectoryKey(tool), null)?.takeIf { it.isNotBlank() }
    }

    /** 仅在“输出目录保持”开启时记录指定工具的输出目录。 */
    fun setPersistedOutputDirectory(tool: String, uri: String) {
        if (!isOutputDirectoryPersistenceEnabled()) return
        prefs.edit().putString(outputDirectoryKey(tool), uri).apply()
    }

    fun isSaveToSourceDirectoryEnabled(tool: String): Boolean =
        prefs.getBoolean(saveToSourceDirectoryKey(tool), false)

    fun setSaveToSourceDirectoryEnabled(tool: String, enabled: Boolean) {
        prefs.edit().putBoolean(saveToSourceDirectoryKey(tool), enabled).apply()
    }

    fun isShowAllFileTypesEnabled(): Boolean =
        prefs.getBoolean(KEY_SHOW_ALL_FILE_TYPES, true)

    fun setShowAllFileTypesEnabled(enabled: Boolean) {
        prefs.edit().putBoolean(KEY_SHOW_ALL_FILE_TYPES, enabled).apply()
    }

    fun isShowHiddenFilesEnabled(): Boolean =
        prefs.getBoolean(KEY_SHOW_HIDDEN_FILES, false)

    fun setShowHiddenFilesEnabled(enabled: Boolean) {
        prefs.edit().putBoolean(KEY_SHOW_HIDDEN_FILES, enabled).apply()
    }

    fun isShowFullFileNamesEnabled(): Boolean =
        prefs.getBoolean(KEY_SHOW_FULL_FILE_NAMES, true)

    fun setShowFullFileNamesEnabled(enabled: Boolean) {
        prefs.edit().putBoolean(KEY_SHOW_FULL_FILE_NAMES, enabled).apply()
    }

    fun getFileSortField(): FileSortField = runCatching {
        FileSortField.valueOf(
            prefs.getString(KEY_FILE_SORT_FIELD, null) ?: FileSortField.NAME.name
        )
    }.getOrDefault(FileSortField.NAME)

    fun setFileSortField(field: FileSortField) {
        prefs.edit().putString(KEY_FILE_SORT_FIELD, field.name).apply()
    }

    fun getFileSortDirection(): FileSortDirection = runCatching {
        FileSortDirection.valueOf(
            prefs.getString(KEY_FILE_SORT_DIRECTION, null)
                ?: FileSortDirection.ASCENDING.name
        )
    }.getOrDefault(FileSortDirection.ASCENDING)

    fun setFileSortDirection(direction: FileSortDirection) {
        prefs.edit().putString(KEY_FILE_SORT_DIRECTION, direction.name).apply()
    }

    fun getFileViewMode(): FileBrowserViewMode = runCatching {
        FileBrowserViewMode.valueOf(
            prefs.getString(KEY_FILE_VIEW_MODE, null) ?: FileBrowserViewMode.DETAILED.name
        )
    }.getOrDefault(FileBrowserViewMode.DETAILED)

    fun setFileViewMode(mode: FileBrowserViewMode) {
        prefs.edit().putString(KEY_FILE_VIEW_MODE, mode.name).apply()
    }

    internal fun getBatchRenameHistory(): List<BatchRenameHistory.Entry> =
        BatchRenameHistory.decode(prefs.getString(KEY_BATCH_RENAME_HISTORY, "[]").orEmpty())

    internal fun recordBatchRenameHistory(options: BatchRename.Options) {
        val entries = BatchRenameHistory.record(getBatchRenameHistory(), options)
        prefs.edit().putString(KEY_BATCH_RENAME_HISTORY, BatchRenameHistory.encode(entries)).apply()
    }

    internal fun removeBatchRenameHistory(id: String) {
        val entries = BatchRenameHistory.remove(getBatchRenameHistory(), id)
        prefs.edit().putString(KEY_BATCH_RENAME_HISTORY, BatchRenameHistory.encode(entries)).apply()
    }

    private fun outputDirectoryKey(tool: String): String = KEY_OUTPUT_DIRECTORY_PREFIX + tool

    private fun saveToSourceDirectoryKey(tool: String): String =
        KEY_SAVE_TO_SOURCE_DIRECTORY_PREFIX + tool

    fun registerFields(fields: SettingsSnapshotFields) = with(fields) {
        field(KEY_SHOW_ALL_FILE_TYPES, ::isShowAllFileTypesEnabled)
        field(KEY_SHOW_HIDDEN_FILES, ::isShowHiddenFilesEnabled)
        field(KEY_SHOW_FULL_FILE_NAMES, ::isShowFullFileNamesEnabled)
        field(KEY_FILE_SORT_FIELD, { getFileSortField().name }) { name -> FileSortField.entries.any { it.name == name } }
        field(KEY_FILE_SORT_DIRECTION, { getFileSortDirection().name }) { name ->
            FileSortDirection.entries.any { it.name == name }
        }
        field(KEY_FILE_VIEW_MODE, { getFileViewMode().name }) { name -> FileBrowserViewMode.entries.any { it.name == name } }
        field(KEY_PRESERVE_OUTPUT_DIRECTORIES, ::isOutputDirectoryPersistenceEnabled)
        outputTools.forEach { tool ->
            field(saveToSourceDirectoryKey(tool), { isSaveToSourceDirectoryEnabled(tool) })
            field(outputDirectoryKey(tool), { prefs.getString(outputDirectoryKey(tool), null) })
        }
    }

    fun registerHistory(fields: SettingsSnapshotFields) = with(fields) {
        field(KEY_BATCH_RENAME_HISTORY, { prefs.getString(KEY_BATCH_RENAME_HISTORY, null) }) {
            runCatching { JSONArray(it) }.isSuccess
        }
    }
}
