package com.subtitleedit

import android.Manifest
import android.app.Activity
import android.content.Intent
import android.content.pm.PackageManager
import android.media.projection.MediaProjectionManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import com.subtitleedit.ui.settings.SettingsIconBox
import com.subtitleedit.ui.settings.SettingsTileCard
import com.subtitleedit.ui.settings.SettingsTileGroup
import com.subtitleedit.ui.settings.SettingsTileSection
import com.subtitleedit.ui.settings.settingsPageBackground
import com.subtitleedit.ui.settings.settingsPrimaryTextColor
import com.subtitleedit.ui.settings.settingsSecondaryTextColor
import com.subtitleedit.player.RealtimeSubtitleService
import com.subtitleedit.ui.components.AppToolScaffold
import com.subtitleedit.ui.theme.AppSpacing
import com.subtitleedit.ui.theme.SubtitleEditComposeTheme
import com.subtitleedit.util.SettingsManager

/** Entry point for SenseVoice live subtitles. */
class RealtimeSubtitleActivity : AppComposeActivity() {
    private var source by mutableStateOf(RealtimeSubtitleService.SOURCE_SYSTEM)
    private var message by mutableStateOf("")
    private var pendingStart = false

    private val overlaySettingsLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) {
        if (pendingStart) continueStart()
    }

    private val microphonePermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        if (granted) continueStart() else {
            pendingStart = false
            message = getString(R.string.realtime_subtitle_microphone_permission_required)
        }
    }

    private val projectionLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { result ->
        pendingStart = false
        if (result.resultCode == Activity.RESULT_OK && result.data != null) {
            startRealtimeService(result.resultCode, result.data)
        } else {
            message = getString(R.string.realtime_subtitle_projection_cancelled)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent {
            SubtitleEditComposeTheme {
                RealtimeSubtitleScreen(
                    source = source,
                    message = message,
                    modelReady = hasSenseVoiceModel(),
                    onBack = { onBackPressedDispatcher.onBackPressed() },
                    onSourceChanged = { source = it; message = "" },
                    onOpenModels = { startActivity(Intent(this, ModelManagementActivity::class.java)) },
                    onStart = ::beginStart,
                )
            }
        }
    }

    private fun beginStart() {
        message = ""
        if (!hasSenseVoiceModel()) {
            message = getString(R.string.realtime_subtitle_model_required)
            return
        }
        pendingStart = true
        if (!Settings.canDrawOverlays(this)) {
            val intent = Intent(
                Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                Uri.parse("package:$packageName"),
            )
            overlaySettingsLauncher.launch(intent)
            return
        }
        continueStart()
    }

    private fun continueStart() {
        if (!pendingStart) return
        if (!Settings.canDrawOverlays(this)) {
            pendingStart = false
            message = getString(R.string.realtime_subtitle_overlay_permission_required)
            return
        }
        if (source == RealtimeSubtitleService.SOURCE_MICROPHONE &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED
        ) {
            microphonePermissionLauncher.launch(Manifest.permission.RECORD_AUDIO)
            return
        }
        if (source == RealtimeSubtitleService.SOURCE_SYSTEM) {
            val manager = getSystemService(MediaProjectionManager::class.java)
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) {
                pendingStart = false
                message = getString(R.string.realtime_subtitle_system_audio_unsupported)
                return
            }
            projectionLauncher.launch(manager.createScreenCaptureIntent())
        } else {
            pendingStart = false
            startRealtimeService()
        }
    }

    private fun startRealtimeService(resultCode: Int = 0, data: Intent? = null) {
        val intent = Intent(this, RealtimeSubtitleService::class.java)
            .putExtra(RealtimeSubtitleService.EXTRA_SOURCE, source)
        if (source == RealtimeSubtitleService.SOURCE_SYSTEM) {
            intent.putExtra(RealtimeSubtitleService.EXTRA_PROJECTION_RESULT_CODE, resultCode)
            intent.putExtra(RealtimeSubtitleService.EXTRA_PROJECTION_DATA, data)
        }
        runCatching { ContextCompat.startForegroundService(this, intent) }
            .onSuccess { finish() }
            .onFailure { message = getString(R.string.realtime_subtitle_start_failed, it.message.orEmpty()) }
    }

    private fun hasSenseVoiceModel(): Boolean {
        val settings = SettingsManager.getInstance(this)
        val provider = settings.getSenseVoiceProvider()
        return settings.getSenseVoiceModelPath(provider).isNotBlank() &&
            settings.getSenseVoiceTokensPath(provider).isNotBlank()
    }
}

@Composable
private fun RealtimeSubtitleScreen(
    source: String,
    message: String,
    modelReady: Boolean,
    onBack: () -> Unit,
    onSourceChanged: (String) -> Unit,
    onOpenModels: () -> Unit,
    onStart: () -> Unit,
) {
    val pageBackground = settingsPageBackground()
    AppToolScaffold(
        title = stringResource(R.string.realtime_subtitle_title),
        onBack = onBack,
        contentBackground = pageBackground,
        topBarContainerColor = pageBackground,
        topBarScrolledContainerColor = pageBackground,
        bottomBar = {
            Box(Modifier.background(pageBackground)) {
                Button(
                    onClick = onStart,
                    enabled = modelReady,
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = AppSpacing.Page, vertical = AppSpacing.Inner)
                        .height(56.dp),
                    shape = CircleShape
                ) {
                    Text(
                        stringResource(R.string.realtime_subtitle_start),
                        style = MaterialTheme.typography.labelLarge
                    )
                }
            }
        }
    ) {
        Text(
            text = stringResource(R.string.realtime_subtitle_description),
            modifier = Modifier.padding(horizontal = 4.dp),
            style = MaterialTheme.typography.bodySmall,
            color = settingsSecondaryTextColor(),
        )

        Column(verticalArrangement = Arrangement.spacedBy(AppSpacing.Inner)) {
            Text(
                text = stringResource(R.string.realtime_subtitle_source_title),
                modifier = Modifier.padding(horizontal = 4.dp),
                style = MaterialTheme.typography.titleMedium,
                color = settingsPrimaryTextColor(),
            )
            SettingsTileGroup {
                RealtimeSubtitleSourceRow(
                    title = stringResource(R.string.realtime_subtitle_source_system),
                    description = stringResource(R.string.realtime_subtitle_source_system_description),
                    iconRes = R.drawable.ic_file_audio,
                    selected = source == RealtimeSubtitleService.SOURCE_SYSTEM,
                    onClick = { onSourceChanged(RealtimeSubtitleService.SOURCE_SYSTEM) },
                )
                RealtimeSubtitleSourceRow(
                    title = stringResource(R.string.realtime_subtitle_source_microphone),
                    description = stringResource(R.string.realtime_subtitle_source_microphone_description),
                    iconRes = R.drawable.ic_mic,
                    selected = source == RealtimeSubtitleService.SOURCE_MICROPHONE,
                    onClick = { onSourceChanged(RealtimeSubtitleService.SOURCE_MICROPHONE) },
                )
            }
        }

        if (!modelReady) {
            SettingsTileSection {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(AppSpacing.Inner),
                ) {
                    Icon(
                        painter = painterResource(R.drawable.ic_info),
                        contentDescription = null,
                        modifier = Modifier.padding(start = 2.dp),
                        tint = MaterialTheme.colorScheme.error,
                    )
                    Column(Modifier.weight(1f)) {
                        Text(
                            text = stringResource(R.string.realtime_subtitle_model_required),
                            color = MaterialTheme.colorScheme.error,
                            style = MaterialTheme.typography.bodyMedium,
                        )
                        Text(
                            text = stringResource(R.string.realtime_subtitle_open_model_management),
                            color = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.padding(top = 4.dp).clickable(onClick = onOpenModels),
                            style = MaterialTheme.typography.labelLarge,
                        )
                    }
                }
            }
        }
        if (message.isNotBlank()) {
            SettingsTileSection {
                Text(
                    text = message,
                    color = MaterialTheme.colorScheme.error,
                    style = MaterialTheme.typography.bodyMedium,
                )
            }
        }
        Text(
            text = stringResource(R.string.realtime_subtitle_no_translation),
            modifier = Modifier.padding(horizontal = 4.dp),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

@Composable
private fun RealtimeSubtitleSourceRow(
    title: String,
    description: String,
    iconRes: Int,
    selected: Boolean,
    onClick: () -> Unit,
) {
    SettingsTileCard(
        modifier = Modifier.selectable(
            selected = selected,
            role = Role.RadioButton,
            onClick = onClick,
        ),
        contentPadding = PaddingValues(horizontal = 16.dp, vertical = 12.dp),
        grouped = true,
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            SettingsIconBox(iconRes)
            Spacer(Modifier.width(16.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(title, style = MaterialTheme.typography.bodyLarge)
                Text(
                    description,
                    modifier = Modifier.padding(top = 2.dp),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            RadioButton(selected = selected, onClick = null)
        }
    }
}
