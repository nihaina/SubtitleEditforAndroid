package com.subtitleedit.feature.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Button
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.subtitleedit.R
import com.subtitleedit.ui.components.AppAlertDialog
import com.subtitleedit.ui.components.AppConflictDialog
import com.subtitleedit.ui.components.AppOption
import com.subtitleedit.ui.components.AppToolScaffold
import com.subtitleedit.ui.settings.SettingsTileGroup
import com.subtitleedit.ui.settings.SettingsTileRow
import com.subtitleedit.ui.settings.SettingsTileSection
import com.subtitleedit.ui.settings.SettingsTileSwitchRow
import com.subtitleedit.ui.settings.settingsPageBackground
import com.subtitleedit.ui.theme.AppSpacing
import com.subtitleedit.util.SubtitleConversionOptions
import com.subtitleedit.util.SubtitleParser

data class BatchConvertFileUi(
    val key: String,
    val fileName: String,
    val fileSizeLabel: String
)

sealed interface BatchConvertDialogUi {
    data object Conflict : BatchConvertDialogUi
    data class Result(val message: String) : BatchConvertDialogUi
}

@Composable
internal fun BatchConvertScreen(
    files: List<BatchConvertFileUi>,
    formats: List<AppOption<SubtitleParser.SubtitleFormat>>,
    selectedFormat: SubtitleParser.SubtitleFormat,
    outputDirectoryLabel: String,
    saveToSourceDirectory: Boolean,
    conversionOptions: SubtitleConversionOptions,
    isConverting: Boolean,
    dialog: BatchConvertDialogUi?,
    onNavigateBack: () -> Unit,
    onSelectFiles: () -> Unit,
    onRemoveFile: (String) -> Unit,
    onSelectFormat: (SubtitleParser.SubtitleFormat) -> Unit,
    onSelectOutputDirectory: () -> Unit,
    onSaveToSourceDirectoryChange: (Boolean) -> Unit,
    onConversionOptionsChanged: (SubtitleConversionOptions) -> Unit,
    onStartConversion: () -> Unit,
    onDismissDialog: () -> Unit,
    onOverwriteConflicts: () -> Unit,
    onRenameConflicts: () -> Unit
) {
    val pageBackground = settingsPageBackground()
    var showConversionOptions by remember { mutableStateOf(false) }
    AppToolScaffold(
        title = stringResource(R.string.batch_convert),
        onBack = onNavigateBack,
        contentBackground = pageBackground,
        topBarContainerColor = pageBackground,
        topBarScrolledContainerColor = pageBackground,
        bottomBar = {
                Box(Modifier.background(pageBackground)) {
                    Button(
                        onClick = onStartConversion,
                        enabled = !isConverting,
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = AppSpacing.Page, vertical = AppSpacing.Inner)
                            .height(56.dp),
                        shape = CircleShape
                    ) {
                        Text(
                            stringResource(if (isConverting) R.string.subtitle_conversion_in_progress else R.string.start_convert),
                            style = MaterialTheme.typography.labelLarge
                        )
                    }
                }
            }
        ) {
            SettingsTileGroup {
                SettingsTileRow(
                    title = stringResource(R.string.batch_convert_select_subtitle_files),
                    iconRes = R.drawable.ic_file_text,
                    value = if (files.isEmpty()) {
                        stringResource(R.string.activity_media_convert_text_03)
                    } else {
                        stringResource(R.string.batch_convert_selected_file_count, files.size)
                    },
                    enabled = !isConverting,
                    onClick = onSelectFiles
                )
                BatchConvertFormatRow(
                    label = stringResource(R.string.target_format),
                    value = formats.firstOrNull { it.id == selectedFormat }?.label.orEmpty(),
                    formats = formats,
                    enabled = !isConverting,
                    onSelected = onSelectFormat
                )
                SettingsTileRow(
                    title = stringResource(R.string.subtitle_conversion_options),
                    iconRes = R.drawable.ic_settings,
                    value = subtitleConversionOptionsSummary(conversionOptions),
                    enabled = !isConverting,
                    onClick = { showConversionOptions = true }
                )
            }

            SettingsTileSection(
                title = stringResource(R.string.activity_batch_convert_text_04),
                contentPadding = PaddingValues(horizontal = 8.dp, vertical = 16.dp)
            ) {
                if (files.isEmpty()) {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = 64.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        Text(
                            stringResource(R.string.activity_media_convert_text_03),
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                } else {
                    LazyColumn(
                        modifier = Modifier.fillMaxWidth().heightIn(max = 240.dp),
                        verticalArrangement = Arrangement.spacedBy(AppSpacing.Inner)
                    ) {
                        items(files, key = { it.key }) { file ->
                            ToolPendingFileRow(
                                fileName = file.fileName,
                                fileSizeLabel = file.fileSizeLabel,
                                removeEnabled = !isConverting,
                                onRemove = { onRemoveFile(file.key) }
                            )
                        }
                    }
                }
            }

            SettingsTileGroup {
                SettingsTileRow(
                    title = stringResource(R.string.activity_tool_output_directory),
                    iconRes = R.drawable.ic_folder,
                    value = outputDirectoryLabel,
                    valueBelow = true,
                    enabled = !isConverting && dialog != BatchConvertDialogUi.Conflict && !saveToSourceDirectory,
                    onClick = onSelectOutputDirectory
                )
                SettingsTileSwitchRow(
                    title = stringResource(R.string.save_to_source_folder),
                    checked = saveToSourceDirectory,
                    enabled = !isConverting && dialog != BatchConvertDialogUi.Conflict,
                    onCheckedChange = onSaveToSourceDirectoryChange
                )
            }
        }

    if (showConversionOptions) {
        SubtitleConversionOptionsDialog(
            initialOptions = conversionOptions,
            onApply = {
                onConversionOptionsChanged(it)
                showConversionOptions = false
            },
            onDismiss = { showConversionOptions = false }
        )
    }

    when (dialog) {
        BatchConvertDialogUi.Conflict -> AppConflictDialog(
            message = stringResource(R.string.output_subtitle_conflict),
            onOverwrite = onOverwriteConflicts,
            onRename = onRenameConflicts,
            onCancel = onDismissDialog
        )
        is BatchConvertDialogUi.Result -> AppAlertDialog(
            title = stringResource(R.string.batch_convert_result_title),
            message = dialog.message,
            onConfirm = onDismissDialog,
            onDismiss = onDismissDialog
        )
        null -> Unit
    }
}

@Composable
private fun BatchConvertFormatRow(
    label: String,
    value: String,
    formats: List<AppOption<SubtitleParser.SubtitleFormat>>,
    enabled: Boolean,
    onSelected: (SubtitleParser.SubtitleFormat) -> Unit
) {
    var expanded by remember { mutableStateOf(false) }
    Box {
        SettingsTileRow(
            title = label,
            iconRes = R.drawable.ic_subtitle_format,
            value = value,
            enabled = enabled,
            onClick = { expanded = true }
        )
        DropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }) {
            formats.forEach { option ->
                DropdownMenuItem(
                    text = { Text(option.label) },
                    onClick = {
                        expanded = false
                        onSelected(option.id)
                    }
                )
            }
        }
    }
}
