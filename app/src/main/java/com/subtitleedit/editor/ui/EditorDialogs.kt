package com.subtitleedit.editor.ui

import android.app.Activity
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.DialogProperties
import com.subtitleedit.ComposeDialogHandle
import com.subtitleedit.ComposeDialogHost
import com.subtitleedit.R
import com.subtitleedit.ui.components.AppAlertDialog
import com.subtitleedit.ui.components.AppDialog

/**
 * A file can finish opening underneath a context menu, including nested font and color dialogs.
 * Keep these handles on the window, separate from progress dialogs owned by the running tasks.
 */
private class DocumentDialogs {
    val handles = mutableSetOf<ComposeDialogHandle>()
}

internal fun Activity.documentDialog(
    content: @Composable (ComposeDialogHandle) -> Unit
): ComposeDialogHandle {
    val root = window.decorView
    val dialogs = root.getTag(R.id.editor_document_dialogs) as? DocumentDialogs
        ?: DocumentDialogs().also { root.setTag(R.id.editor_document_dialogs, it) }
    val handle = ComposeDialogHost.show(this, content)
    dialogs.handles.add(handle)
    handle.addOnDismissListener { dialogs.handles.remove(handle) }
    return handle
}

internal fun Activity.dismissDocumentDialogs() {
    val root = window.decorView
    val dialogs = root.getTag(R.id.editor_document_dialogs) as? DocumentDialogs ?: return
    root.setTag(R.id.editor_document_dialogs, null)
    dialogs.handles.toList().asReversed().forEach { it.dismiss() }
}

internal fun Activity.editorMediaNotice(title: String, message: String) =
    ComposeDialogHost.show(this) { dialog ->
        AppAlertDialog(title, message, getString(android.R.string.ok), null,
            onConfirm = dialog::dismiss, onDismiss = dialog::dismiss)
    }

/** Imperative callers close the current dialog before dispatching commands or opening the next dialog. */
internal fun Activity.editorConfirm(
    title: String,
    message: String,
    confirm: String = "确定",
    cancel: String? = "取消",
    onConfirm: () -> Unit = {}
) = documentDialog { dialog ->
    AppAlertDialog(title, message, confirm, cancel,
        onConfirm = { dialog.dismiss(); onConfirm() },
        onDismiss = dialog::dismiss)
}

internal fun Activity.editorDecision(
    title: String, message: String, primary: String, secondary: String,
    onPrimary: () -> Unit, onSecondary: () -> Unit
) = documentDialog { dialog ->
    AppDialog(
        onDismissRequest = dialog::dismiss,
        title = { Text(title) }, text = { Text(message) },
        confirmButton = {
            TextButton({ dialog.dismiss(); onPrimary() }) { Text(primary) }
        },
        dismissButton = {
            Row {
                TextButton(dialog::dismiss) { Text(stringResource(R.string.cancel)) }
                TextButton({ dialog.dismiss(); onSecondary() }) { Text(secondary) }
            }
        }
    )
}

internal fun Activity.editorProgress(message: String) = ComposeDialogHost.show(this) {
    AppDialog(
        onDismissRequest = {},
        text = {
            Row(horizontalArrangement = Arrangement.spacedBy(16.dp), verticalAlignment = Alignment.CenterVertically) {
                CircularProgressIndicator(Modifier.size(26.dp), strokeWidth = 3.dp)
                Text(message)
            }
        },
        confirmButton = {},
        properties = DialogProperties(dismissOnBackPress = false, dismissOnClickOutside = false)
    )
}

internal fun Activity.editorChoice(
    title: String, options: List<String>, selected: Int, onSelect: (Int) -> Unit
) = documentDialog { dialog ->
    AppDialog(
        onDismissRequest = dialog::dismiss,
        title = { Text(title) },
        text = {
            LazyColumn(Modifier.fillMaxWidth().heightIn(max = 420.dp).selectableGroup()) {
                itemsIndexed(options) { index, label ->
                    Row(
                        Modifier.fillMaxWidth().selectable(index == selected, role = Role.RadioButton) {
                            dialog.dismiss()
                            onSelect(index)
                        }.heightIn(min = 48.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        RadioButton(index == selected, onClick = null)
                        Spacer(Modifier.width(12.dp))
                        Text(label)
                    }
                }
            }
        },
        confirmButton = { TextButton(dialog::dismiss) { Text(stringResource(R.string.cancel)) } }
    )
}

@Composable
internal fun EditorForm(
    dialog: ComposeDialogHandle,
    title: String,
    confirmLabel: String = stringResource(R.string.confirm),
    enabled: Boolean = true,
    onSubmit: () -> Boolean,
    fields: @Composable ColumnScope.() -> Unit
) {
    AppDialog(
        onDismissRequest = dialog::dismiss,
        title = { Text(title) },
        text = {
            Column(
                Modifier.fillMaxWidth().verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp),
                content = fields
            )
        },
        confirmButton = {
            TextButton(onClick = { if (onSubmit()) dialog.dismiss() }, enabled = enabled) {
                Text(confirmLabel)
            }
        },
        dismissButton = { TextButton(dialog::dismiss) { Text(stringResource(R.string.cancel)) } }
    )
}

internal fun Activity.editorTextInput(
    title: String,
    initial: String,
    hint: String? = null,
    multiline: Boolean = false,
    onSubmit: (String) -> Boolean
) = documentDialog { dialog ->
    var text by remember { mutableStateOf(TextFieldValue(initial, selection = TextRange(initial.length))) }
    val focus = remember { FocusRequester() }
    EditorForm(dialog, title, onSubmit = { onSubmit(text.text) }) {
        LaunchedEffect(Unit) { focus.requestFocus() }
        OutlinedTextField(
            text, { text = it }, Modifier.fillMaxWidth().focusRequester(focus), singleLine = !multiline,
            minLines = if (multiline) 3 else 1, maxLines = if (multiline) 8 else 1,
            placeholder = hint?.let { { Text(it) } }
        )
    }
}

internal fun Activity.editorOffset(title: String, onConfirm: (Long) -> Unit) {
    documentDialog { dialog ->
        val labels = listOf("毫秒", "秒", "分", "小时")
        val values = remember { mutableStateListOf("0", "0", "0", "0") }
        EditorForm(dialog, title, onSubmit = {
            val units = longArrayOf(1, 1000, 60000, 3600000)
            onConfirm(values.indices.sumOf { (values[it].toLongOrNull() ?: 0L) * units[it] })
            true
        }) {
            Text("输入偏移量，正数延迟，负数提前")
            labels.forEachIndexed { i, label ->
                OutlinedTextField(
                    values[i], { value ->
                        val digits = if (value.startsWith('-') || value.startsWith('+')) value.drop(1) else value
                        if (digits.all(Char::isDigit)) values[i] = value
                    }, Modifier.fillMaxWidth(),
                    label = { Text(label) }, singleLine = true,
                    trailingIcon = {
                        TextButton({
                            val value = values[i]
                            values[i] = if (value.startsWith('-')) value.drop(1) else "-" + value.removePrefix("+")
                        }) { Text("±") }
                    },
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number)
                )
            }
        }
    }
}

internal fun Activity.editorMergeGap(onConfirm: (Long) -> Unit) {
    documentDialog { dialog ->
        var value by remember { mutableStateOf("") }
        var error by remember { mutableStateOf(false) }
        val focus = remember { FocusRequester() }
        EditorForm(dialog, stringResource(R.string.menu_merge_subtitles), onSubmit = {
            val gap = value.trim().toLongOrNull()
            if (gap != null && gap >= 0L) {
                onConfirm(gap)
                true
            } else {
                error = true
                false
            }
        }) {
            OutlinedTextField(
                value, { value = it; error = false }, Modifier.fillMaxWidth().focusRequester(focus),
                label = { Text(stringResource(R.string.merge_subtitles_gap_hint)) },
                suffix = { Text(stringResource(R.string.merge_subtitles_gap_unit)) },
                singleLine = true, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                isError = error, supportingText = if (error) {
                    { Text(stringResource(R.string.merge_subtitles_invalid_gap)) }
                } else null
            )
            LaunchedEffect(Unit) { focus.requestFocus() }
        }
    }
}
