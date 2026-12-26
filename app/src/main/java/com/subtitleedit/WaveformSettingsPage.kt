package com.subtitleedit

import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.subtitleedit.ui.components.AppOption
import com.subtitleedit.ui.components.SectionHeader
import com.subtitleedit.ui.settings.ChoiceDialog
import com.subtitleedit.ui.settings.SettingsPageRow
import com.subtitleedit.ui.settings.SettingsPageSwitchRow
import com.subtitleedit.ui.settings.settingsGroupItems
import com.subtitleedit.ui.theme.AppSpacing
import com.subtitleedit.util.settings.ExtractAudioFormat
import com.subtitleedit.util.settings.WaveformCollision
import com.subtitleedit.util.settings.WaveformSettings
import com.subtitleedit.util.settings.WaveformTapAction

@Composable
internal fun WaveformSettingsPage(settings: WaveformSettings, update: (WaveformSettings) -> Unit) {
    var dialog by rememberSaveable { mutableStateOf<Int?>(null) }
    val taps = listOf(
        AppOption(WaveformTapAction.SEEK, stringResource(R.string.waveform_seek)),
        AppOption(WaveformTapAction.PAUSE, stringResource(R.string.waveform_pause)),
        AppOption(WaveformTapAction.CENTER, stringResource(R.string.waveform_center)),
        AppOption(WaveformTapAction.PAUSE_CENTER, stringResource(R.string.waveform_pause_center)),
        AppOption(WaveformTapAction.PAUSE_SELECT, stringResource(R.string.waveform_pause_select)),
        AppOption(WaveformTapAction.PAUSE_SELECT_CENTER, stringResource(R.string.waveform_pause_select_center))
    )
    val original = stringResource(R.string.waveform_original)
    val rates = WaveformSettings.SAMPLE_RATES.map { AppOption(it, if (it == 0) original else "$it Hz") }
    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(AppSpacing.Page)) {
        item { SectionHeader(stringResource(R.string.waveform_display), Modifier.padding(bottom = AppSpacing.CardGap)) }
        settingsGroupItems("display", 3, true) { index ->
            when (index) {
                0 -> SettingsPageSwitchRow(true, stringResource(R.string.waveform_auto_generate),
                    stringResource(R.string.waveform_auto_generate_description), settings.autoGenerate) {
                    update(settings.copy(autoGenerate = it))
                }
                1 -> SettingsPageRow(true, stringResource(R.string.waveform_font_size),
                    value = "${settings.fontSizePx} px",
                    description = stringResource(R.string.waveform_font_size_description)) {
                    dialog = R.string.waveform_font_size
                }
                2 -> SettingsPageSwitchRow(true, stringResource(R.string.waveform_grid),
                    stringResource(R.string.waveform_grid_description), settings.showGrid) {
                    update(settings.copy(showGrid = it))
                }
            }
        }
        item { SectionHeader(stringResource(R.string.waveform_subtitle_editing),
            Modifier.padding(top = 20.dp, bottom = AppSpacing.CardGap)) }
        settingsGroupItems("subtitle-editing", 2, true) { index ->
            when (index) {
                0 -> SettingsPageSwitchRow(true, stringResource(R.string.waveform_overlap),
                    stringResource(R.string.waveform_overlap_description), settings.collision == WaveformCollision.ALLOW) {
                    update(settings.copy(collision = if (it) WaveformCollision.ALLOW else WaveformCollision.LIMIT))
                }
                1 -> SettingsPageSwitchRow(true, stringResource(R.string.editor_trim_neighbors),
                    stringResource(R.string.waveform_trim_description), settings.collision == WaveformCollision.TRIM) {
                    update(settings.copy(collision = if (it) WaveformCollision.TRIM else WaveformCollision.LIMIT))
                }
            }
        }
        item { SectionHeader(stringResource(R.string.waveform_playback),
            Modifier.padding(top = 20.dp, bottom = AppSpacing.CardGap)) }
        settingsGroupItems("playback", 2, true) { index ->
            when (index) {
                0 -> SettingsPageRow(true, stringResource(R.string.waveform_tap_action),
                    value = taps.first { it.id == settings.tapAction }.label,
                    description = stringResource(R.string.waveform_tap_action_description), valueBelow = true) {
                    dialog = R.string.waveform_tap_action
                }
                1 -> SettingsPageSwitchRow(true, stringResource(R.string.waveform_seek_on_drag),
                    stringResource(R.string.waveform_seek_on_drag_description), settings.seekOnDrag) {
                    update(settings.copy(seekOnDrag = it))
                }
            }
        }
        item { SectionHeader(stringResource(R.string.waveform_audio),
            Modifier.padding(top = 20.dp, bottom = AppSpacing.CardGap)) }
        settingsGroupItems("extraction", if (settings.audioFormat.hasBitrate) 3 else 2, true) { index ->
            when (index) {
                0 -> SettingsPageRow(true, stringResource(R.string.waveform_audio_format),
                    value = settings.audioFormat.label,
                    description = stringResource(R.string.waveform_audio_format_description), valueBelow = true) {
                    dialog = R.string.waveform_audio_format
                }
                1 -> SettingsPageRow(true, stringResource(R.string.waveform_audio_rate),
                    value = rates.first { it.id == settings.sampleRate }.label,
                    description = stringResource(R.string.waveform_audio_rate_description), valueBelow = true) {
                    dialog = R.string.waveform_audio_rate
                }
                2 -> SettingsPageRow(true, stringResource(R.string.waveform_audio_bitrate),
                    value = "${settings.bitrateKbps}k",
                    description = stringResource(R.string.waveform_audio_bitrate_description), valueBelow = true) {
                    dialog = R.string.waveform_audio_bitrate
                }
            }
        }
    }
    val field = dialog ?: return
    val close = { dialog = null }
    fun save(value: WaveformSettings) {
        update(value)
        close()
    }
    val title = stringResource(field)
    when (field) {
        R.string.waveform_tap_action -> ChoiceDialog(title, taps, settings.tapAction, true, close) {
            save(settings.copy(tapAction = it))
        }
        R.string.waveform_font_size -> EditorNumberDialog(field, settings.fontSizePx, close) {
            save(settings.copy(fontSizePx = it))
        }
        R.string.waveform_audio_format -> ChoiceDialog(title, ExtractAudioFormat.entries.map { AppOption(it, it.label) },
            settings.audioFormat, true, close) { save(settings.copy(audioFormat = it)) }
        R.string.waveform_audio_rate -> ChoiceDialog(title, rates, settings.sampleRate, true, close) {
            save(settings.copy(sampleRate = it))
        }
        R.string.waveform_audio_bitrate -> ChoiceDialog(title, WaveformSettings.BITRATES.map { AppOption(it, "${it}k") },
            settings.bitrateKbps, true, close) { save(settings.copy(bitrateKbps = it)) }
    }
}
