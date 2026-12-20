package com.subtitleedit

import android.content.Intent
import android.net.Uri
import android.os.Bundle
import com.subtitleedit.filepicker.AppFilePickerContracts
import androidx.activity.compose.setContent
import androidx.activity.viewModels
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import com.subtitleedit.player.PlayerPreferences
import com.subtitleedit.player.PlayerSubtitleSettingsActivity
import com.subtitleedit.ui.settings.PlayerUsbSettingsActivity
import com.subtitleedit.ui.settings.SettingsScreen
import com.subtitleedit.ui.theme.SubtitleEditComposeTheme
import com.subtitleedit.util.FileUtils

/** Settings screen host. Settings and cache operations live in [SettingsViewModel]. */
class SettingsActivity : AppComposeActivity() {
    private val viewModel: SettingsViewModel by viewModels()
    private var softwareDirectoryPickerActive = false
    private val softwareDirectoryPicker = registerForActivityResult(
        AppFilePickerContracts.OpenDocumentTree()
    ) { uri: Uri? ->
        softwareDirectoryPickerActive = false
        uri?.let(viewModel::selectSoftwareDirectory)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        val openPlayerSubtitleSettings: (() -> Unit)? =
            if (PlayerPreferences.getInstance(this).playerModeEnabled) {
                { open(PlayerSubtitleSettingsActivity::class.java) }
            } else null
        setContent {
            val state by viewModel.state.collectAsState()
            SubtitleEditComposeTheme {
                com.subtitleedit.ui.settings.RestoreDetailsDialog(viewModel.restoreIssues, viewModel::dismissRestoreIssues)
                SettingsScreen(
                    state = state,
                    encodings = FileUtils.SUPPORTED_ENCODINGS,
                    onBack = { onBackPressedDispatcher.onBackPressed() },
                    onEncodingSelected = viewModel::selectEncoding,
                    onThemeSelected = viewModel::selectTheme,
                    onCheckUpdatesChanged = viewModel::setCheckUpdatesOnStartup,
                    onPreserveDirectoriesChanged = viewModel::setPreserveOutputDirectories,
                    onLoopSelectedChanged = viewModel::setLoopSelectedSubtitle,
                    onSelectPlayingChanged = viewModel::setSelectPlayingSubtitle,
                    onHardwareDecodingChanged = viewModel::setHardwareDecodingEnabled,
                    onOpenAiSettings = { open(AiSettingsActivity::class.java) },
                    onOpenModelManagement = { open(ModelManagementActivity::class.java) },
                    onOpenPageTranslation = { open(PageTranslationSettingsActivity::class.java) },
                    onOpenTtsSettings = { open(TtsSettingsActivity::class.java) },
                    onOpenLogs = { open(LogActivity::class.java) },
                    onOpenAbout = { open(AboutActivity::class.java) },
                    onSelectSoftwareDirectory = {
                        softwareDirectoryPickerActive = true
                        softwareDirectoryPicker.launch(null)
                    },
                    onConfirmSoftwareDirectory = viewModel::confirmSoftwareDirectory,
                    onCancelSoftwareDirectory = viewModel::cancelSoftwareDirectory,
                    onCacheClear = viewModel::clearCache,
                    onEmptyCacheClear = viewModel::onEmptyCacheClear,
                    onBackup = { backupExporter.launch(getString(R.string.app_name) + ".json") },
                    onRestore = { backupImporter.launch(arrayOf("application/json", "text/plain", "*/*")) },
                    onResetDefaults = viewModel::resetToDefaults,
                    onOpenPlayerSubtitleSettings = openPlayerSubtitleSettings,
                    onAllowConcurrentPlaybackChanged = viewModel::setAllowConcurrentPlayback,
                    onOpenPlayerUsbSettings = { open(PlayerUsbSettingsActivity::class.java) }
                )
            }
        }
    }

    private val backupExporter = registerForActivityResult(
        AppFilePickerContracts.CreateDocument("application/json")
    ) { uri -> uri?.let(viewModel::exportBackup) }

    private val backupImporter = registerForActivityResult(
        AppFilePickerContracts.OpenDocument()
    ) { uri -> uri?.let(viewModel::restoreBackup) }

    override fun onResume() {
        super.onResume()
        if (!softwareDirectoryPickerActive) viewModel.refresh()
    }

    private fun open(activity: Class<*>) {
        startActivity(Intent(this, activity))
    }
}
