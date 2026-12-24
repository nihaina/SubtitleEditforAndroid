package com.subtitleedit

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.subtitleedit.util.RestoreIssue
import android.app.Application
import android.net.Uri
import com.subtitleedit.player.PlayerPreferences
import com.subtitleedit.ui.settings.SettingsPageState
import com.subtitleedit.util.AppThemeMode
import com.subtitleedit.util.DirectoryDisplayPath
import com.subtitleedit.util.FileUtils
import com.subtitleedit.util.ModelDirectoryManager
import com.subtitleedit.util.ModelDirectoryMigration
import com.subtitleedit.util.SettingsManager
import com.subtitleedit.util.SettingsBackupManager
import com.subtitleedit.util.SubtitleFontManager
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

/** Keeps settings state across Activity configuration changes. */
internal class SettingsViewModel(
    application: Application
) : AppViewModel<SettingsPageState, Nothing>(application, SettingsPageState()) {
    var restoreIssues by mutableStateOf(emptyList<RestoreIssue>())
        private set

    fun dismissRestoreIssues() { restoreIssues = emptyList() }

    private val settingsManager = SettingsManager.getInstance(application)
    private val playerPreferences = PlayerPreferences.getInstance(application)

    init {
        refresh()
    }

    /** Re-reads settings; called on every resume. */
    fun refresh() {
        val encoding = if (settingsManager.isDefaultEncodingAutomatic()) {
            SettingsManager.AUTO_ENCODING
        } else {
            settingsManager.getDefaultEncoding().name()
        }
        val themeMode = settingsManager.getThemeMode()
        val softwareDirectory = settingsManager.getSoftwareDirectoryPath()
        setState {
            SettingsPageState(
                encoding = encoding,
                themeMode = themeMode,
                softwareDirectory = softwareDirectory,
                pendingSoftwareDirectory = pendingSoftwareDirectory,
                pendingSoftwareDirectoryModelCount = pendingSoftwareDirectoryModelCount,
                isMigratingSoftwareDirectory = isMigratingSoftwareDirectory,
                checkUpdatesOnStartup = settingsManager.shouldCheckUpdatesOnStartup(),
                preserveOutputDirectories = settingsManager.isOutputDirectoryPersistenceEnabled(),
                hardwareDecodingEnabled = settingsManager.isHardwareDecodingEnabled(),
                allowConcurrentPlayback = playerPreferences.allowConcurrentPlayback,
            )
        }
    }

    fun selectEncoding(encoding: FileUtils.EncodingInfo) {
        if (encoding.isAuto) settingsManager.setDefaultEncodingAutomatic()
        else settingsManager.setDefaultEncoding(encoding.charset)
        refresh()
    }

    fun selectTheme(mode: String) {
        settingsManager.setThemeMode(mode)
        setState { copy(themeMode = mode) }
        AppThemeMode.apply(app, mode)
    }

    fun setCheckUpdatesOnStartup(enabled: Boolean) {
        setState { copy(checkUpdatesOnStartup = enabled) }
        settingsManager.setCheckUpdatesOnStartup(enabled)
    }

    fun setPreserveOutputDirectories(enabled: Boolean) {
        setState { copy(preserveOutputDirectories = enabled) }
        settingsManager.setOutputDirectoryPersistenceEnabled(enabled)
    }

    fun setHardwareDecodingEnabled(enabled: Boolean) {
        setState { copy(hardwareDecodingEnabled = enabled) }
        settingsManager.setHardwareDecodingEnabled(enabled)
    }

    fun setAllowConcurrentPlayback(enabled: Boolean) {
        setState { copy(allowConcurrentPlayback = enabled) }
        playerPreferences.allowConcurrentPlayback = enabled
    }

    fun exportBackup(uri: Uri) {
        viewModelScope.launch {
            runCatching { SettingsBackupManager.exportTo(app, uri) }
                .onSuccess { toast(R.string.settings_backup_saved) }
                .onFailure { toast("配置备份失败：${it.message ?: "未知错误"}") }
        }
    }

    fun restoreBackup(uri: Uri) {
        viewModelScope.launch {
            runCatching { SettingsBackupManager.restoreFrom(app, uri) }.onSuccess { result ->
                restoreIssues = result.issues
                refreshAfterSettingsChange()
                if (result.issues.isEmpty()) toast(R.string.settings_restore_success)
            }.onFailure { toast(R.string.settings_backup_invalid) }
        }
    }

    fun resetToDefaults() {
        viewModelScope.launch {
            runCatching { withContext(Dispatchers.IO) { SettingsBackupManager.resetToDefaults(app) } }
                .onSuccess {
                    refreshAfterSettingsChange()
                    toast(R.string.settings_reset_success)
                }
                .onFailure { toast(R.string.settings_reset_failed) }
        }
    }

    private suspend fun refreshAfterSettingsChange() {
        withContext(Dispatchers.IO) { refresh() }
        AppThemeMode.apply(app, settingsManager.getThemeMode())
    }

    /** Receives a selected software root and opens the migration confirmation. */
    fun selectSoftwareDirectory(uri: Uri) {
        val displayPath = DirectoryDisplayPath.fromUri(app, uri)
        requestSoftwareDirectory(displayPath)
    }

    private fun requestSoftwareDirectory(path: String) {
        val target = File(path).absoluteFile
        val currentRoot = settingsManager.getSoftwareDirectory().absoluteFile
        if (target.canonicalFile == currentRoot.canonicalFile) return
        val currentModels = settingsManager.getModelDirectory()
        val modelCount = ModelDirectoryMigration.findRecognizedModels(currentModels).size
        if (modelCount == 0) {
            switchSoftwareDirectory(target, migrateModels = false)
            return
        }
        setState {
            copy(
                pendingSoftwareDirectory = target.path,
                pendingSoftwareDirectoryModelCount = modelCount
            )
        }
    }

    fun confirmSoftwareDirectory() {
        val targetPath = currentState.pendingSoftwareDirectory ?: return
        val targetRoot = File(targetPath).absoluteFile
        setState {
            copy(
                pendingSoftwareDirectory = null,
                pendingSoftwareDirectoryModelCount = 0,
                isMigratingSoftwareDirectory = true
            )
        }
        switchSoftwareDirectory(targetRoot, migrateModels = true)
    }

    fun cancelSoftwareDirectory() {
        setState {
            copy(pendingSoftwareDirectory = null, pendingSoftwareDirectoryModelCount = 0)
        }
    }

    private fun switchSoftwareDirectory(targetRoot: File, migrateModels: Boolean) {
        val currentRoot = settingsManager.getSoftwareDirectory().absoluteFile
        val currentModels = settingsManager.getModelDirectory()
        viewModelScope.launch {
            runCatching {
                withContext(Dispatchers.IO) {
                    val targetModels = File(targetRoot, ModelDirectoryManager.MODELS_DIRECTORY_NAME)
                    if (migrateModels && currentModels.canonicalFile != targetModels.canonicalFile) {
                        ModelDirectoryMigration.migrate(currentModels, targetModels)
                        settingsManager.rewriteModelDirectoryPaths(currentModels, targetModels)
                        currentModels.parentFile?.let {
                            settingsManager.rewriteModelDirectoryPaths(it, targetRoot)
                        }
                    }
                    settingsManager.setSoftwareDirectory(targetRoot.path)
                    settingsManager.clearPersistedOutputDirectories()
                    targetRoot.mkdirs()
                    targetModels.mkdirs()
                    listOf("Convert", "Translate", "Output", "TranscriptMatch").forEach {
                        File(targetRoot, it).mkdirs()
                    }
                    SubtitleFontManager.synchronizeSoftwareDirectory(currentRoot, targetRoot)
                }
            }.onFailure { error ->
                toast("软件目录切换失败：${error.message ?: "未知错误"}")
            }
            setState {
                copy(
                    pendingSoftwareDirectory = null,
                    pendingSoftwareDirectoryModelCount = 0,
                    isMigratingSoftwareDirectory = false
                )
            }
            refresh()
        }
    }
}
