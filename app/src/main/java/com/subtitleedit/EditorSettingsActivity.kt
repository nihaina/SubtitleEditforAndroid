package com.subtitleedit

import android.os.Bundle
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Checkbox
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import com.subtitleedit.ui.components.AppDialog
import com.subtitleedit.ui.components.AppOption
import com.subtitleedit.ui.components.AppToolScaffold
import com.subtitleedit.ui.components.SectionHeader
import com.subtitleedit.ui.settings.ChoiceDialog
import com.subtitleedit.ui.settings.SettingsPageRow
import com.subtitleedit.ui.settings.SettingsPageSwitchRow
import com.subtitleedit.ui.settings.settingsGroupItems
import com.subtitleedit.ui.settings.settingsPageBackground
import com.subtitleedit.ui.theme.AppMotion
import com.subtitleedit.ui.theme.AppSpacing
import com.subtitleedit.ui.theme.SubtitleEditComposeTheme
import com.subtitleedit.util.DraftManager
import com.subtitleedit.util.SettingsManager
import com.subtitleedit.util.settings.EditorAppearanceSettings
import com.subtitleedit.util.settings.EditorGeneralSettings
import com.subtitleedit.util.settings.SaveAsName
import com.subtitleedit.util.settings.WaveformSettings

class EditorSettingsActivity : AppComposeActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val manager = SettingsManager.getInstance(this)
        setContent {
            SubtitleEditComposeTheme {
                var settings by remember { mutableStateOf(manager.editorGeneral) }
                var waveform by remember { mutableStateOf(manager.editorWaveform) }
                var appearance by remember { mutableStateOf(manager.editorAppearance) }
                EditorSettingsPage(settings, onBack = ::navigateBack, waveform = waveform, updateWaveform = {
                    manager.editorWaveform = it
                    waveform = it
                }, appearance = appearance, updateAppearance = {
                    manager.editorAppearance = it
                    appearance = it
                }) {
                    manager.editorGeneral = it
                    if (settings.retentionMinutes != it.retentionMinutes || settings.autoBackup != it.autoBackup) {
                        DraftManager.scheduleCleanup(this)
                    }
                    settings = it
                }
            }
        }
    }
}

@Composable
internal fun EditorSettingsPage(
    settings: EditorGeneralSettings,
    onBack: () -> Unit,
    waveform: WaveformSettings,
    updateWaveform: (WaveformSettings) -> Unit,
    appearance: EditorAppearanceSettings,
    updateAppearance: (EditorAppearanceSettings) -> Unit,
    update: (EditorGeneralSettings) -> Unit
) {
    var page by rememberSaveable { mutableStateOf(R.string.editor_settings) }
    fun back() {
        if (page == R.string.editor_settings) onBack() else page = R.string.editor_settings
    }
    BackHandler(enabled = page != R.string.editor_settings) { back() }
    AnimatedContent(
        targetState = page,
        modifier = Modifier.fillMaxSize().clipToBounds(),
        transitionSpec = {
            val direction = if (targetState == R.string.editor_settings) -1 else 1
            (slideInHorizontally(AppMotion.state()) { direction * it / 4 } + fadeIn(AppMotion.state())) togetherWith
                (slideOutHorizontally(AppMotion.fast()) { -direction * it / 6 } + fadeOut(AppMotion.fast()))
        },
        label = "editor-settings-page"
    ) { destination ->
        EditorSettingsDestination(
            page = destination,
            navigate = { page = it },
            onBack = ::back,
            settings = settings,
            waveform = waveform,
            updateWaveform = updateWaveform,
            appearance = appearance,
            updateAppearance = updateAppearance,
            update = update
        )
    }
}

@Composable
private fun EditorSettingsDestination(
    page: Int,
    navigate: (Int) -> Unit,
    onBack: () -> Unit,
    settings: EditorGeneralSettings,
    waveform: WaveformSettings,
    updateWaveform: (WaveformSettings) -> Unit,
    appearance: EditorAppearanceSettings,
    updateAppearance: (EditorAppearanceSettings) -> Unit,
    update: (EditorGeneralSettings) -> Unit
) {
    var dialog by rememberSaveable { mutableStateOf<Int?>(null) }
    val background = settingsPageBackground()
    val names = listOf(
        AppOption(SaveAsName.SUBTITLE, stringResource(R.string.editor_name_subtitle)),
        AppOption(SaveAsName.VIDEO, stringResource(R.string.editor_name_video)),
        AppOption(SaveAsName.TIME, stringResource(R.string.editor_name_time))
    )
    AppToolScaffold(
        title = stringResource(page),
        onBack = onBack,
        scrollable = false,
        contentPadding = PaddingValues(0.dp),
        contentBackground = background,
        topBarContainerColor = background,
        topBarScrolledContainerColor = background
    ) {
        if (page == R.string.editor_waveform) {
            WaveformSettingsPage(waveform, updateWaveform)
            return@AppToolScaffold
        }
        if (page == R.string.editor_appearance) {
            EditorAppearancePage(appearance, updateAppearance)
            return@AppToolScaffold
        }
        LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(AppSpacing.Page)) {
            if (page == R.string.editor_settings) {
                settingsGroupItems("categories", 3, true) { index ->
                    when (index) {
                        0 -> SettingsPageRow(true, stringResource(R.string.editor_general), R.drawable.ic_editor_gears) {
                            navigate(R.string.editor_general)
                        }
                        1 -> SettingsPageRow(true, stringResource(R.string.editor_waveform), R.drawable.ic_editor_waveform) {
                            navigate(R.string.editor_waveform)
                        }
                        2 -> SettingsPageRow(true, stringResource(R.string.editor_appearance), R.drawable.ic_visibility) {
                            navigate(R.string.editor_appearance)
                        }
                    }
                }
                return@LazyColumn
            }
            item { SectionHeader(stringResource(R.string.editor_editing), Modifier.padding(bottom = AppSpacing.CardGap)) }
            settingsGroupItems("editing", 5, true) { index ->
                when (index) {
                    0 -> SettingsPageRow(true, stringResource(R.string.editor_new_duration),
                        value = settings.newDurationMs.toString()) { dialog = R.string.editor_new_duration }
                    1 -> SettingsPageRow(true, stringResource(R.string.editor_insert_duration),
                        value = settings.insertDurationMs.toString()) { dialog = R.string.editor_insert_duration }
                    2 -> SettingsPageSwitchRow(true, stringResource(R.string.editor_confirm_delete),
                        checked = settings.confirmDelete) { update(settings.copy(confirmDelete = it)) }
                    3 -> SettingsPageSwitchRow(true, stringResource(R.string.editor_remove_blanks),
                        checked = settings.removeBlanks) { update(settings.copy(removeBlanks = it)) }
                    4 -> SettingsPageSwitchRow(true, stringResource(R.string.editor_auto_open_video),
                        stringResource(R.string.editor_auto_open_video_hint), settings.autoOpenVideo) {
                        update(settings.copy(autoOpenVideo = it))
                    }
                }
            }
            item { SectionHeader(stringResource(R.string.activity_settings_text_09),
                Modifier.padding(top = 20.dp, bottom = AppSpacing.CardGap)) }
            settingsGroupItems("playback", 3, true) { index ->
                when (index) {
                    0 -> SettingsPageSwitchRow(true, stringResource(R.string.activity_settings_text_10),
                        stringResource(R.string.activity_settings_text_11), settings.loopSelected) {
                        update(settings.copy(loopSelected = it))
                    }
                    1 -> SettingsPageSwitchRow(true, stringResource(R.string.activity_settings_text_19),
                        stringResource(R.string.activity_settings_text_20), settings.selectPlaying) {
                        update(settings.copy(selectPlaying = it))
                    }
                    2 -> SettingsPageSwitchRow(true, stringResource(R.string.settings_hardware_decoding),
                        checked = settings.hardwareDecoding) { update(settings.copy(hardwareDecoding = it)) }
                }
            }
            item { SectionHeader(stringResource(R.string.editor_saving),
                Modifier.padding(top = 20.dp, bottom = AppSpacing.CardGap)) }
            settingsGroupItems("saving", if (settings.autoBackup) 5 else 3, true) { index ->
                when (index) {
                    0 -> SettingsPageRow(true, stringResource(R.string.editor_save_as_name),
                        value = names.first { it.id == settings.saveAsName }.label) { dialog = R.string.editor_save_as_name }
                    1 -> SettingsPageSwitchRow(true, stringResource(R.string.editor_auto_save),
                        stringResource(R.string.editor_auto_save_description), settings.autoSave) {
                        update(settings.copy(autoSave = it))
                    }
                    2 -> SettingsPageSwitchRow(true, stringResource(R.string.editor_auto_backup),
                        checked = settings.autoBackup) { update(settings.copy(autoBackup = it)) }
                    3 -> SettingsPageRow(true, stringResource(R.string.editor_backup_interval),
                        value = settings.backupIntervalMinutes.toString()) { dialog = R.string.editor_backup_interval }
                    4 -> SettingsPageRow(true, stringResource(R.string.editor_backup_retention),
                        value = if (settings.retentionMinutes == 0) stringResource(R.string.editor_backup_keep)
                            else settings.retentionMinutes.toString()) { dialog = R.string.editor_backup_retention }
                }
            }
        }
    }
    val field = dialog ?: return
    if (field == R.string.editor_save_as_name) {
        ChoiceDialog(stringResource(field), names, settings.saveAsName, true, onDismiss = { dialog = null }) {
            update(settings.copy(saveAsName = it))
            dialog = null
        }
    } else {
        val value = when (field) {
            R.string.editor_new_duration -> settings.newDurationMs
            R.string.editor_insert_duration -> settings.insertDurationMs
            R.string.editor_backup_interval -> settings.backupIntervalMinutes
            else -> settings.retentionMinutes
        }
        EditorNumberDialog(field, value, onDismiss = { dialog = null }) {
            update(when (field) {
                R.string.editor_new_duration -> settings.copy(newDurationMs = it)
                R.string.editor_insert_duration -> settings.copy(insertDurationMs = it)
                R.string.editor_backup_interval -> settings.copy(backupIntervalMinutes = it)
                else -> settings.copy(retentionMinutes = it)
            })
            dialog = null
        }
    }
}

@Composable
private fun EditorAppearancePage(settings: EditorAppearanceSettings, update: (EditorAppearanceSettings) -> Unit) {
    var dialog by rememberSaveable { mutableStateOf<Int?>(null) }
    val listStyles = listOf(
        AppOption(false, stringResource(R.string.editor_list_cards)),
        AppOption(true, stringResource(R.string.editor_list_compact))
    )
    val indexPositions = listOf(
        AppOption(false, stringResource(R.string.editor_index_left)),
        AppOption(true, stringResource(R.string.editor_index_right))
    )
    val actionDirections = listOf(
        AppOption(false, stringResource(R.string.editor_action_vertical)),
        AppOption(true, stringResource(R.string.editor_action_horizontal))
    )
    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(AppSpacing.Page)) {
        item { SectionHeader(stringResource(R.string.editor_appearance_media), Modifier.padding(bottom = AppSpacing.CardGap)) }
        settingsGroupItems("appearance-media", 2, true) { index ->
            when (index) {
                0 -> SettingsPageRow(true, stringResource(R.string.editor_video_height),
                    value = stringResource(R.string.editor_height_value, settings.videoHeightDp),
                    description = stringResource(R.string.editor_video_height_description)) {
                    dialog = R.string.editor_video_height
                }
                1 -> SettingsPageRow(true, stringResource(R.string.editor_waveform_height),
                    value = stringResource(R.string.editor_height_value, settings.waveformHeightDp),
                    description = stringResource(R.string.editor_waveform_height_description)) {
                    dialog = R.string.editor_waveform_height
                }
            }
        }
        item { SectionHeader(stringResource(R.string.editor_appearance_list),
            Modifier.padding(top = 20.dp, bottom = AppSpacing.CardGap)) }
        settingsGroupItems("appearance-list", 6, true) { index ->
            when (index) {
                0 -> SettingsPageRow(true, stringResource(R.string.editor_list_style),
                    value = listStyles.first { it.id == settings.compactList }.label,
                    description = stringResource(R.string.editor_list_style_description)) {
                    dialog = R.string.editor_list_style
                }
                1 -> SettingsPageRow(true, stringResource(R.string.editor_subtitle_lines),
                    value = stringResource(R.string.editor_subtitle_line_count, settings.subtitleLines),
                    description = stringResource(R.string.editor_subtitle_lines_description)) {
                    dialog = R.string.editor_subtitle_lines
                }
                2 -> SettingsPageRow(true, stringResource(R.string.editor_index_position),
                    value = indexPositions.first { it.id == settings.subtitleIndexRight }.label,
                    description = stringResource(R.string.editor_index_position_description)) {
                    dialog = R.string.editor_index_position
                }
                3 -> SettingsPageRow(true, stringResource(R.string.editor_appearance_list_info),
                    description = stringResource(R.string.editor_list_info_dialog_description)) {
                    dialog = R.string.editor_appearance_list_info
                }
                4 -> SettingsPageRow(true, stringResource(R.string.editor_appearance_selected_info),
                    description = stringResource(R.string.editor_selected_info_dialog_description)) {
                    dialog = R.string.editor_appearance_selected_info
                }
                5 -> SettingsPageRow(true, stringResource(R.string.editor_action_direction),
                    value = actionDirections.first { it.id == settings.actionButtonsHorizontal }.label,
                    description = stringResource(R.string.editor_action_direction_description)) {
                    dialog = R.string.editor_action_direction
                }
            }
        }
        item { SectionHeader(stringResource(R.string.editor_appearance_fonts),
            Modifier.padding(top = 20.dp, bottom = AppSpacing.CardGap)) }
        settingsGroupItems("appearance-fonts", 4, true) { index ->
            when (index) {
                0 -> SettingsPageRow(true, stringResource(R.string.editor_interface_font_size),
                    value = stringResource(R.string.editor_font_size_value, settings.interfaceFontSizeSp),
                    description = stringResource(R.string.editor_interface_font_size_description)) {
                    dialog = R.string.editor_interface_font_size
                }
                1 -> SettingsPageRow(true, stringResource(R.string.editor_source_font_size),
                    value = stringResource(R.string.editor_font_size_value, settings.sourceFontSizeSp),
                    description = stringResource(R.string.editor_source_font_size_description)) {
                    dialog = R.string.editor_source_font_size
                }
                2 -> SettingsPageRow(true, stringResource(R.string.editor_list_time_font_size),
                    value = stringResource(R.string.editor_font_size_value, settings.listTimeFontSizeSp),
                    description = stringResource(R.string.editor_list_time_font_size_description)) {
                    dialog = R.string.editor_list_time_font_size
                }
                3 -> SettingsPageRow(true, stringResource(R.string.editor_list_subtitle_font_size),
                    value = stringResource(R.string.editor_font_size_value, settings.listSubtitleFontSizeSp),
                    description = stringResource(R.string.editor_list_subtitle_font_size_description)) {
                    dialog = R.string.editor_list_subtitle_font_size
                }
            }
        }
    }
    val field = dialog ?: return
    val close = { dialog = null }
    if (field == R.string.editor_appearance_list_info) {
        EditorInfoVisibilityDialog(
            title = stringResource(field),
            timestamps = settings.listShowTimestamps, index = settings.listShowIndex,
            jump = settings.listShowJump, setTime = settings.listShowSetTime,
            onDismiss = close
        ) { timestamps, index, jump, setTime ->
            update(settings.copy(listShowTimestamps = timestamps, listShowIndex = index,
                listShowJump = jump, listShowSetTime = setTime))
            close()
        }
    } else if (field == R.string.editor_appearance_selected_info) {
        EditorInfoVisibilityDialog(
            title = stringResource(field),
            timestamps = settings.selectedShowTimestamps, index = settings.selectedShowIndex,
            jump = settings.selectedShowJump, setTime = settings.selectedShowSetTime,
            onDismiss = close
        ) { timestamps, index, jump, setTime ->
            update(settings.copy(selectedShowTimestamps = timestamps, selectedShowIndex = index,
                selectedShowJump = jump, selectedShowSetTime = setTime))
            close()
        }
    } else if (field == R.string.editor_action_direction) {
        ChoiceDialog(stringResource(field), actionDirections, settings.actionButtonsHorizontal, true, close) {
            update(settings.copy(actionButtonsHorizontal = it))
            close()
        }
    } else if (field == R.string.editor_list_style) {
        ChoiceDialog(stringResource(field), listStyles, settings.compactList, true, close) {
            update(settings.copy(compactList = it))
            close()
        }
    } else if (field == R.string.editor_index_position) {
        ChoiceDialog(stringResource(field), indexPositions, settings.subtitleIndexRight, true, close) {
            update(settings.copy(subtitleIndexRight = it))
            close()
        }
    } else if (field == R.string.editor_subtitle_lines) {
        val choices = EditorAppearanceSettings.LINE_COUNTS.map {
            AppOption(it, stringResource(R.string.editor_subtitle_line_count, it))
        }
        ChoiceDialog(stringResource(field), choices, settings.subtitleLines, true, close) {
            update(settings.copy(subtitleLines = it))
            close()
        }
    } else {
        val initial = when (field) {
            R.string.editor_video_height -> settings.videoHeightDp
            R.string.editor_waveform_height -> settings.waveformHeightDp
            R.string.editor_interface_font_size -> settings.interfaceFontSizeSp
            R.string.editor_list_time_font_size -> settings.listTimeFontSizeSp
            R.string.editor_list_subtitle_font_size -> settings.listSubtitleFontSizeSp
            else -> settings.sourceFontSizeSp
        }
        EditorNumberDialog(field, initial, close) {
            update(when (field) {
                R.string.editor_video_height -> settings.copy(videoHeightDp = it)
                R.string.editor_waveform_height -> settings.copy(waveformHeightDp = it)
                R.string.editor_interface_font_size -> settings.copy(interfaceFontSizeSp = it)
                R.string.editor_list_time_font_size -> settings.copy(listTimeFontSizeSp = it)
                R.string.editor_list_subtitle_font_size -> settings.copy(listSubtitleFontSizeSp = it)
                else -> settings.copy(sourceFontSizeSp = it)
            })
            close()
        }
    }
}

@Composable
private fun EditorInfoVisibilityDialog(
    title: String,
    timestamps: Boolean,
    index: Boolean,
    jump: Boolean,
    setTime: Boolean,
    onDismiss: () -> Unit,
    onSave: (Boolean, Boolean, Boolean, Boolean) -> Unit
) {
    var showTimestamps by rememberSaveable(title) { mutableStateOf(timestamps) }
    var showIndex by rememberSaveable(title) { mutableStateOf(index) }
    var showJump by rememberSaveable(title) { mutableStateOf(jump) }
    var showSetTime by rememberSaveable(title) { mutableStateOf(setTime) }
    AppDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                EditorInfoCheckbox(stringResource(R.string.editor_show_timestamps), showTimestamps) { showTimestamps = it }
                EditorInfoCheckbox(stringResource(R.string.editor_show_index), showIndex) { showIndex = it }
                EditorInfoCheckbox(stringResource(R.string.editor_show_jump), showJump) { showJump = it }
                EditorInfoCheckbox(stringResource(R.string.editor_show_set_time), showSetTime) { showSetTime = it }
            }
        },
        confirmButton = {
            TextButton(onClick = { onSave(showTimestamps, showIndex, showJump, showSetTime) }) {
                Text(stringResource(R.string.confirm))
            }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.cancel)) } }
    )
}

@Composable
private fun EditorInfoCheckbox(label: String, checked: Boolean, onCheckedChange: (Boolean) -> Unit) {
    Row(verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
        Checkbox(checked = checked, onCheckedChange = onCheckedChange)
        Text(label)
    }
}

@Composable
internal fun EditorNumberDialog(field: Int, initial: Int, onDismiss: () -> Unit, onSave: (Int) -> Unit) {
    var text by rememberSaveable(field) { mutableStateOf(initial.toString()) }
    val allowZero = field == R.string.editor_backup_retention
    val font = field == R.string.waveform_font_size
    val appearanceFont = field == R.string.editor_interface_font_size ||
        field == R.string.editor_list_time_font_size ||
        field == R.string.editor_list_subtitle_font_size ||
        field == R.string.editor_source_font_size
    val range = when {
        field == R.string.editor_video_height -> EditorAppearanceSettings.VIDEO_HEIGHTS
        field == R.string.editor_waveform_height -> EditorAppearanceSettings.WAVEFORM_HEIGHTS
        field == R.string.editor_interface_font_size -> EditorAppearanceSettings.INTERFACE_FONT_SIZES
        field == R.string.editor_list_time_font_size -> EditorAppearanceSettings.LIST_TIME_FONT_SIZES
        field == R.string.editor_list_subtitle_font_size -> EditorAppearanceSettings.LIST_SUBTITLE_FONT_SIZES
        field == R.string.editor_source_font_size -> EditorAppearanceSettings.SOURCE_FONT_SIZES
        font -> WaveformSettings.FONT_SIZES
        allowZero -> 0..Int.MAX_VALUE
        else -> 1..Int.MAX_VALUE
    }
    val number = text.toIntOrNull()?.takeIf { it in range }
    AppDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(field)) },
        text = {
            OutlinedTextField(
                value = text,
                onValueChange = { text = it },
                modifier = Modifier.fillMaxWidth(),
                singleLine = true,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                isError = number == null,
                supportingText = {
                    if (field == R.string.editor_video_height || field == R.string.editor_waveform_height) {
                        val waveform = field == R.string.editor_waveform_height
                        val default = if (waveform) EditorAppearanceSettings.DEFAULT_WAVEFORM_HEIGHT
                            else EditorAppearanceSettings.DEFAULT_VIDEO_HEIGHT
                        val hint = stringResource(R.string.editor_height_hint, range.first, range.last, default)
                        Text(if (waveform) hint + "\n" + stringResource(R.string.editor_waveform_height_hint) else hint)
                    } else if (font) Text(stringResource(R.string.waveform_font_hint, range.first, range.last))
                    else if (appearanceFont) Text(stringResource(R.string.editor_font_size_hint,
                        range.first, range.last))
                    else if (number == null) Text(stringResource(if (allowZero) R.string.editor_nonnegative_number
                        else R.string.editor_positive_number))
                    else if (allowZero) Text(stringResource(R.string.editor_backup_retention_hint))
                }
            )
        },
        confirmButton = {
            TextButton(enabled = number != null, onClick = { number?.let(onSave) }) {
                Text(stringResource(R.string.confirm))
            }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.cancel)) } }
    )
}
