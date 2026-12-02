package com.subtitleedit.feature.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import com.subtitleedit.R
import com.subtitleedit.ui.components.AppDialog
import com.subtitleedit.ui.components.AppInputDialog
import com.subtitleedit.ui.components.AppOption
import com.subtitleedit.ui.settings.SettingsCacheItem
import com.subtitleedit.util.ArchiveManager
import com.subtitleedit.util.BatchRename
import com.subtitleedit.util.SubtitleConversionOptions
import java.io.File

internal sealed interface MainActivityDialogUi {
    data class Message(val title: String, val message: String) : MainActivityDialogUi
    data object PermissionDenied : MainActivityDialogUi
    data class Rename(val initialName: String) : MainActivityDialogUi
    data class DeleteConfirmation(val selectedCount: Int) : MainActivityDialogUi
    data class CacheSelection(val items: List<SettingsCacheItem>) : MainActivityDialogUi
    data class CacheConfirmation(val item: SettingsCacheItem) : MainActivityDialogUi
}

internal data class SubtitleConversionDialogUi(
    val id: Int,
    val sourceFileText: String,
    val sourceFormatText: String,
    val targetFormats: List<AppOption<Int>>,
    val initialTargetIndex: Int
)

internal data class SubtitleConversionResultUi(
    val title: String,
    val message: String
)

internal data class ArchiveFormatOptionUi(
    val format: ArchiveManager.CreateFormat,
    val compressionMethods: List<ArchiveManager.CompressionMethod>,
    val encryptionMethods: List<ArchiveManager.EncryptionMethod>
)

internal data class ArchiveSplitOptionUi(
    val label: String,
    val bytes: Long?
)

internal data class ArchiveCreationDialogUi(
    val initialName: String,
    val formats: List<ArchiveFormatOptionUi>,
    val splitOptions: List<ArchiveSplitOptionUi>
)

internal data class ArchiveCreateSubmission(
    val name: String,
    val format: ArchiveManager.CreateFormat,
    val method: ArchiveManager.CompressionMethod,
    val password: String,
    val encryptionMethod: ArchiveManager.EncryptionMethod?,
    val splitSizeBytes: Long?,
    val deleteSources: Boolean
)

@Composable
internal fun MainFileOperationDialogs(
    subtitleConversion: SubtitleConversionDialogUi?,
    subtitleConversionResult: SubtitleConversionResultUi?,
    archiveCreation: ArchiveCreationDialogUi?,
    onDismissSubtitleConversion: (Int) -> Unit,
    onConvertSubtitle: (Int, Int, Boolean, SubtitleConversionOptions) -> Boolean,
    onDismissConversionResult: () -> Unit,
    onDismissArchiveCreation: () -> Unit,
    onCreateArchive: (ArchiveCreateSubmission) -> String?,
    onLoadArchivePasswords: () -> List<String>?,
    onSaveArchivePassword: (String) -> Unit,
    onClearArchivePasswordBook: () -> Unit,
    mainDialog: MainActivityDialogUi?,
    onDismissMainDialog: () -> Unit,
    onPermissionDialogConfirm: () -> Unit,
    onRenameConfirm: (String) -> Unit,
    batchRename: BatchRenameDialogUi?,
    onDismissBatchRename: () -> Unit,
    onBatchRenameConfirm: (BatchRename.Options) -> Unit,
    onBatchRenameOrderChanged: (List<File>) -> Unit,
    onDeleteBatchRenameHistory: (String) -> Unit,
    onDeleteConfirm: () -> Unit,
    onCacheItemSelected: (SettingsCacheItem) -> Unit,
    onCacheClearConfirm: (SettingsCacheItem) -> Unit
) {
    batchRename?.let { dialog ->
        BatchRenameDialog(
            state = dialog,
            onDismiss = onDismissBatchRename,
            onConfirm = onBatchRenameConfirm,
            onOrderChanged = onBatchRenameOrderChanged,
            onDeleteHistory = onDeleteBatchRenameHistory
        )
    }
    subtitleConversion?.let { dialog ->
        SubtitleConversionDialog(
            dialog = dialog,
            onDismiss = { onDismissSubtitleConversion(dialog.id) },
            onConvert = { targetIndex, keepOriginal, options ->
                onConvertSubtitle(dialog.id, targetIndex, keepOriginal, options)
            }
        )
    }

    subtitleConversionResult?.let { result ->
        AppDialog(
            onDismissRequest = onDismissConversionResult,
            title = { Text(result.title) },
            text = {
                Text(
                    result.message,
                    modifier = Modifier.heightIn(max = 400.dp).verticalScroll(rememberScrollState())
                )
            },
            confirmButton = {
                TextButton(onClick = onDismissConversionResult) {
                    Text(stringResource(R.string.confirm))
                }
            }
        )
    }

    archiveCreation?.let { dialog ->
        ArchiveCreationDialog(
            dialog = dialog,
            onDismiss = onDismissArchiveCreation,
            onCreate = onCreateArchive,
            onLoadPasswords = onLoadArchivePasswords,
            onSavePassword = onSaveArchivePassword,
            onClearPasswordBook = onClearArchivePasswordBook
        )
    }

    mainDialog?.let { dialog ->
        MainActivityDialog(
            dialog = dialog,
            onDismiss = onDismissMainDialog,
            onPermissionConfirm = onPermissionDialogConfirm,
            onRenameConfirm = onRenameConfirm,
            onDeleteConfirm = onDeleteConfirm,
            onCacheItemSelected = onCacheItemSelected,
            onCacheClearConfirm = onCacheClearConfirm
        )
    }
}

@Composable
private fun MainActivityDialog(
    dialog: MainActivityDialogUi,
    onDismiss: () -> Unit,
    onPermissionConfirm: () -> Unit,
    onRenameConfirm: (String) -> Unit,
    onDeleteConfirm: () -> Unit,
    onCacheItemSelected: (SettingsCacheItem) -> Unit,
    onCacheClearConfirm: (SettingsCacheItem) -> Unit
) {
    when (dialog) {
        is MainActivityDialogUi.Message -> AppDialog(
            onDismissRequest = onDismiss,
            title = { Text(dialog.title) },
            text = { Text(dialog.message) },
            confirmButton = {
                TextButton(onClick = onDismiss) { Text(stringResource(R.string.confirm)) }
            }
        )
        MainActivityDialogUi.PermissionDenied -> AppDialog(
            onDismissRequest = onDismiss,
            title = { Text(stringResource(R.string.error)) },
            text = { Text(stringResource(R.string.file_op_permission_denied_message)) },
            confirmButton = {
                TextButton(onClick = onPermissionConfirm) { Text(stringResource(R.string.confirm)) }
            },
            dismissButton = {
                TextButton(onClick = onDismiss) { Text(stringResource(R.string.cancel)) }
            }
        )
        is MainActivityDialogUi.Rename -> RenameDialog(
            initialName = dialog.initialName,
            onDismiss = onDismiss,
            onConfirm = onRenameConfirm
        )
        is MainActivityDialogUi.DeleteConfirmation -> AppDialog(
            onDismissRequest = onDismiss,
            title = { Text(stringResource(R.string.delete)) },
            text = { Text(stringResource(R.string.file_op_delete_message, dialog.selectedCount)) },
            confirmButton = {
                Button(onClick = onDeleteConfirm) { Text(stringResource(R.string.delete)) }
            },
            dismissButton = {
                TextButton(onClick = onDismiss) { Text(stringResource(R.string.cancel)) }
            }
        )
        is MainActivityDialogUi.CacheSelection -> AppDialog(
            onDismissRequest = onDismiss,
            title = { Text(stringResource(R.string.clear_cache)) },
            text = {
                Column {
                    dialog.items.forEach { item ->
                        TextButton(
                            onClick = { onCacheItemSelected(item) },
                            contentPadding = androidx.compose.foundation.layout.PaddingValues(vertical = 12.dp)
                        ) {
                            Text(
                                stringResource(
                                    R.string.settings_cache_item_with_size,
                                    item.label,
                                    item.displaySize()
                                ),
                                modifier = Modifier.fillMaxWidth()
                            )
                        }
                    }
                }
            },
            confirmButton = {},
            dismissButton = {
                TextButton(onClick = onDismiss) { Text(stringResource(R.string.cancel)) }
            }
        )
        is MainActivityDialogUi.CacheConfirmation -> AppDialog(
            onDismissRequest = onDismiss,
            title = { Text(stringResource(R.string.clear_cache_item, dialog.item.label)) },
            text = { Text(dialog.item.confirmationMessage) },
            confirmButton = {
                TextButton(onClick = { onCacheClearConfirm(dialog.item) }) {
                    Text(stringResource(R.string.clear))
                }
            },
            dismissButton = {
                TextButton(onClick = onDismiss) { Text(stringResource(R.string.cancel)) }
            }
        )
    }
}

@Composable
private fun RenameDialog(
    initialName: String,
    onDismiss: () -> Unit,
    onConfirm: (String) -> Unit
) {
    var name by remember(initialName) {
        mutableStateOf(TextFieldValue(initialName, selection = TextRange(initialName.length)))
    }
    AppInputDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.file_op_rename)) },
        text = {
            OutlinedTextField(
                value = name,
                onValueChange = { name = it },
                modifier = Modifier.fillMaxWidth(),
                singleLine = true
            )
        },
        confirmButton = {
            TextButton(onClick = { onConfirm(name.text) }) { Text(stringResource(R.string.confirm)) }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text(stringResource(R.string.cancel)) }
        }
    )
}

@Composable
private fun SubtitleConversionDialog(
    dialog: SubtitleConversionDialogUi,
    onDismiss: () -> Unit,
    onConvert: (Int, Boolean, SubtitleConversionOptions) -> Boolean
) {
    var targetIndex by remember(dialog) { mutableStateOf(dialog.initialTargetIndex) }
    var keepOriginal by remember(dialog) { mutableStateOf(false) }
    var converting by remember(dialog) { mutableStateOf(false) }
    var options by remember(dialog) { mutableStateOf(SubtitleConversionOptions()) }
    var showConversionOptions by remember(dialog) { mutableStateOf(false) }

    AppDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.dialog_subtitle_convert_title)) },
        text = {
            Column {
                Text(dialog.sourceFileText, style = MaterialTheme.typography.bodyMedium)
                Text(
                    dialog.sourceFormatText,
                    modifier = Modifier.padding(top = 8.dp),
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    style = MaterialTheme.typography.bodySmall
                )
                ChoiceField(
                    modifier = Modifier.padding(top = 12.dp),
                    label = stringResource(R.string.target_format),
                    selected = dialog.targetFormats.getOrNull(targetIndex),
                    options = dialog.targetFormats,
                    horizontal = true,
                    onSelect = { targetIndex = it }
                )
                TextButton(
                    enabled = !converting,
                    onClick = { showConversionOptions = true }
                ) {
                    Text(
                        stringResource(
                            R.string.subtitle_conversion_options_summary,
                            subtitleConversionOptionsSummary(options)
                        )
                    )
                }
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(top = 8.dp)
                        .clickable { keepOriginal = !keepOriginal },
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Checkbox(
                        checked = keepOriginal,
                        onCheckedChange = { keepOriginal = it }
                    )
                    Text(
                        stringResource(R.string.dialog_subtitle_convert_keep_original),
                        color = MaterialTheme.colorScheme.onSurface,
                        style = MaterialTheme.typography.bodyMedium
                    )
                }
            }
        },
        confirmButton = {
            TextButton(
                enabled = !converting,
                onClick = {
                    converting = onConvert(targetIndex, keepOriginal, options)
                }
            ) {
                Text(stringResource(R.string.start_convert))
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text(stringResource(R.string.cancel)) }
        }
    )
    if (showConversionOptions) {
        SubtitleConversionOptionsDialog(
            initialOptions = options,
            onApply = {
                options = it
                showConversionOptions = false
            },
            onDismiss = { showConversionOptions = false }
        )
    }
}

@Composable
private fun ArchiveCreationDialog(
    dialog: ArchiveCreationDialogUi,
    onDismiss: () -> Unit,
    onCreate: (ArchiveCreateSubmission) -> String?,
    onLoadPasswords: () -> List<String>?,
    onSavePassword: (String) -> Unit,
    onClearPasswordBook: () -> Unit
) {
    val initialFormat = remember(dialog) { dialog.formats.first() }
    var name by remember(dialog) {
        mutableStateOf(
            TextFieldValue(dialog.initialName, selection = TextRange(dialog.initialName.length))
        )
    }
    var selectedFormat by remember(dialog) { mutableStateOf(initialFormat) }
    var selectedMethod by remember(dialog) { mutableStateOf(initialFormat.compressionMethods.first()) }
    var selectedEncryption by remember(dialog) { mutableStateOf(initialFormat.encryptionMethods.firstOrNull()) }
    var password by remember(dialog) { mutableStateOf("") }
    var showPassword by remember(dialog) { mutableStateOf(false) }
    var splitSize by remember(dialog) { mutableStateOf(dialog.splitOptions.first().bytes) }
    var deleteSources by remember(dialog) { mutableStateOf(false) }
    var nameError by remember(dialog) { mutableStateOf<String?>(null) }
    var passwordBook by remember(dialog) { mutableStateOf<List<String>?>(null) }

    val selectedFormatOption = dialog.formats.first { it.format == selectedFormat.format }
    val supportsSplit = selectedFormat.format == ArchiveManager.CreateFormat.ZIP ||
        selectedFormat.format == ArchiveManager.CreateFormat.SEVEN_Z
    val canSetPassword = selectedFormatOption.encryptionMethods.isNotEmpty()

    AppInputDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.file_op_create_archive_title)) },
        textModifier = Modifier.heightIn(max = 480.dp),
        text = {
            Column {
                OutlinedTextField(
                    value = name,
                    onValueChange = { name = it; nameError = null },
                    modifier = Modifier.fillMaxWidth(),
                    label = { Text(stringResource(R.string.dialog_create_archive_hint_01)) },
                    singleLine = true,
                    isError = nameError != null,
                    supportingText = { nameError?.let { Text(it) } }
                )
                Column(modifier = Modifier.padding(top = 12.dp)) {
                    ChoiceField(
                        label = stringResource(R.string.dialog_create_archive_text_01),
                        selected = AppOption(selectedFormat, selectedFormat.format.displayName),
                        options = dialog.formats.map { AppOption(it, it.format.displayName) },
                        onSelect = { option ->
                            selectedFormat = option
                            selectedMethod = option.compressionMethods.first()
                            selectedEncryption = option.encryptionMethods.firstOrNull()
                            if (option.format == ArchiveManager.CreateFormat.TAR) {
                                splitSize = dialog.splitOptions.first().bytes
                            }
                        }
                    )
                    ChoiceField(
                        modifier = Modifier.padding(top = 8.dp),
                        label = stringResource(R.string.dialog_create_archive_text_02),
                        selected = AppOption(selectedMethod, selectedMethod.displayName),
                        options = selectedFormatOption.compressionMethods.map { AppOption(it, it.displayName) },
                        onSelect = { selectedMethod = it }
                    )
                }
                if (selectedFormat.format == ArchiveManager.CreateFormat.ZIP) {
                    ChoiceField(
                        modifier = Modifier.padding(top = 8.dp),
                        label = stringResource(R.string.dialog_create_archive_text_03),
                        selected = selectedEncryption?.let { AppOption(it, it.displayName) },
                        options = selectedFormatOption.encryptionMethods.map { AppOption(it, it.displayName) },
                        onSelect = { selectedEncryption = it }
                    )
                }
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(top = 8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    OutlinedTextField(
                        value = password,
                        onValueChange = { password = it },
                        modifier = Modifier.weight(1f),
                        enabled = canSetPassword,
                        label = { Text(stringResource(R.string.dialog_create_archive_hint_02)) },
                        singleLine = true,
                        visualTransformation = if (showPassword) {
                            VisualTransformation.None
                        } else {
                            PasswordVisualTransformation()
                        },
                        trailingIcon = {
                            IconButton(onClick = { showPassword = !showPassword }) {
                                Icon(
                                    painter = painterResource(
                                        if (showPassword) R.drawable.ic_visibility_off
                                        else R.drawable.ic_visibility
                                    ),
                                    contentDescription = stringResource(if (showPassword) R.string.file_op_password_hide else R.string.file_op_password_show)
                                )
                            }
                        },
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password)
                    )
                    IconButton(
                        modifier = Modifier.padding(start = 8.dp),
                        onClick = {
                            passwordBook = onLoadPasswords()
                        },
                        enabled = canSetPassword
                    ) {
                        Icon(
                            painter = painterResource(R.drawable.ic_password_book),
                            contentDescription = stringResource(R.string.dialog_archive_password_contentdescription_01)
                        )
                    }
                }
                Text(
                    modifier = Modifier.padding(top = 4.dp),
                    text = when (selectedFormat.format) {
                        ArchiveManager.CreateFormat.ZIP -> stringResource(R.string.file_op_archive_password_hint_zip)
                        ArchiveManager.CreateFormat.SEVEN_Z -> stringResource(R.string.file_op_archive_password_hint_7z)
                        ArchiveManager.CreateFormat.TAR -> stringResource(R.string.file_op_archive_password_hint_tar)
                    },
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    style = MaterialTheme.typography.bodySmall
                )
                ChoiceField(
                    modifier = Modifier.padding(top = 12.dp),
                    label = stringResource(R.string.dialog_create_archive_text_05),
                    selected = dialog.splitOptions.firstOrNull { it.bytes == splitSize }
                        ?.let { AppOption(it, it.label) },
                    options = dialog.splitOptions.map { AppOption(it, it.label) },
                    enabled = supportsSplit,
                    onSelect = { splitSize = it.bytes }
                )
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(top = 12.dp)
                        .clickable { deleteSources = !deleteSources },
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Checkbox(checked = deleteSources, onCheckedChange = { deleteSources = it })
                    Text(stringResource(R.string.dialog_create_archive_text_06))
                }
            }
        },
        confirmButton = {
            TextButton(onClick = {
                val error = onCreate(
                    ArchiveCreateSubmission(
                        name = name.text,
                        format = selectedFormat.format,
                        method = selectedMethod,
                        password = if (canSetPassword) password else "",
                        encryptionMethod = when (selectedFormat.format) {
                            ArchiveManager.CreateFormat.ZIP -> selectedEncryption
                            ArchiveManager.CreateFormat.SEVEN_Z -> selectedFormatOption.encryptionMethods.firstOrNull()
                            ArchiveManager.CreateFormat.TAR -> null
                        },
                        splitSizeBytes = if (supportsSplit) splitSize else null,
                        deleteSources = deleteSources
                    )
                )
                if (error != null) nameError = error
            }) { Text(stringResource(R.string.confirm)) }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text(stringResource(R.string.cancel)) }
        }
    )

    passwordBook?.let { passwords ->
        AppDialog(
            onDismissRequest = { passwordBook = null },
            title = { Text(stringResource(R.string.file_op_password_book_title)) },
            text = {
                if (passwords.isEmpty()) {
                    Text(stringResource(R.string.file_op_password_book_empty))
                } else {
                    Column(
                        modifier = Modifier
                            .heightIn(max = 300.dp)
                            .verticalScroll(rememberScrollState())
                    ) {
                        passwords.forEachIndexed { index, savedPassword ->
                            TextButton(
                                onClick = {
                                    password = savedPassword
                                    passwordBook = null
                                },
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Text(stringResource(R.string.file_op_password_book_item, index + 1, "•".repeat(savedPassword.length.coerceIn(1, 8))))
                            }
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = {
                    onSavePassword(password)
                    passwordBook = null
                }) { Text(stringResource(R.string.file_op_password_book_save)) }
            },
            dismissButton = {
                Row {
                    if (passwords.isNotEmpty()) {
                        TextButton(onClick = {
                            onClearPasswordBook()
                            passwordBook = null
                        }) { Text(stringResource(R.string.file_op_password_book_clear)) }
                    }
                    TextButton(onClick = { passwordBook = null }) { Text(stringResource(R.string.file_op_close)) }
                }
            }
        )
    }
}

@Composable
private fun <T> ChoiceField(
    modifier: Modifier = Modifier,
    label: String,
    selected: AppOption<T>?,
    options: List<AppOption<T>>,
    enabled: Boolean = true,
    horizontal: Boolean = false,
    onSelect: (T) -> Unit
) {
    var expanded by remember(label, options) { mutableStateOf(false) }
    Box(modifier = modifier.fillMaxWidth()) {
        val labelContent: @Composable () -> Unit = {
            Text(
                text = label,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                style = if (horizontal) MaterialTheme.typography.bodyMedium
                else MaterialTheme.typography.bodySmall,
                modifier = Modifier.alpha(if (enabled) 1f else 0.38f)
            )
        }
        val selectedContent: @Composable (Modifier) -> Unit = { selectionModifier ->
            Box(modifier = selectionModifier) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(48.dp)
                        .clickable(enabled = enabled) { expanded = true }
                        .alpha(if (enabled) 1f else 0.38f),
                    contentAlignment = Alignment.CenterStart
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth().padding(horizontal = 4.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = selected?.label.orEmpty(),
                            modifier = Modifier.weight(1f),
                            color = MaterialTheme.colorScheme.onSurface,
                            style = MaterialTheme.typography.bodyLarge
                        )
                        Text(
                            text = "▾",
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            style = MaterialTheme.typography.titleLarge
                        )
                    }
                }
                DropdownMenu(
                    expanded = expanded,
                    onDismissRequest = { expanded = false }
                ) {
                    options.forEach { option ->
                        DropdownMenuItem(
                            text = { Text(option.label) },
                            onClick = {
                                expanded = false
                                onSelect(option.id)
                            }
                        )
                    }
                }
            }
        }
        if (horizontal) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically
            ) {
                labelContent()
                Spacer(Modifier.width(12.dp))
                selectedContent(Modifier.weight(1f))
            }
        } else {
            Column(modifier = Modifier.fillMaxWidth()) {
                labelContent()
                selectedContent(Modifier.fillMaxWidth())
            }
        }
    }
}
