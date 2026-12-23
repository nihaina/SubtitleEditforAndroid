package com.subtitleedit.editor

import android.app.Activity
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.subtitleedit.editor.ui.documentDialog
import com.subtitleedit.R
import com.subtitleedit.adapter.TranslationPreviewItem
import com.subtitleedit.editor.ui.EditorWindow
import com.subtitleedit.editor.ui.editorTextInput
import com.subtitleedit.ui.components.AppLazyListScrollbar

/** Translation, transcription and merge previews share a private, editable copy until confirmed. */
internal class EditorTextPreviewDialog(private val activity: Activity) {
    fun show(
        title: String,
        editTitle: String,
        previewItems: List<TranslationPreviewItem>,
        onApply: (List<TranslationPreviewItem>) -> Unit,
        neutralButtonText: String? = null,
        onNeutral: ((List<TranslationPreviewItem>) -> Unit)? = null,
        suspectedProblem: ((TranslationPreviewItem) -> Boolean)? = null
    ) {
        activity.documentDialog { dialog ->
            val rows = remember { previewItems.toMutableStateList() }
            val problems = remember {
                val indices = if (suspectedProblem == null) emptyList() else
                    previewItems.indices.filter { suspectedProblem(previewItems[it]) }
                indices.toMutableStateList()
            }
            var showProblems by remember { mutableStateOf(false) }
            val list = rememberLazyListState()
            EditorWindow(null, dialog::dismiss, 780.dp, actions = {
                if (neutralButtonText != null && onNeutral != null) {
                    TextButton({ dialog.dismiss(); onNeutral(rows.toList()) }) { Text(neutralButtonText) }
                    Spacer(Modifier.weight(1f))
                }
                TextButton(dialog::dismiss) { Text("取消") }
                TextButton({ dialog.dismiss(); onApply(rows.filter { it.apply }) }) { Text("应用") }
            }) {
                Row(Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically) {
                    Text(title, Modifier.weight(1f), style = MaterialTheme.typography.titleLarge, maxLines = 2)
                    if (problems.isNotEmpty()) {
                        Text(
                            stringResource(R.string.translation_preview_suspect_warning),
                            Modifier.widthIn(max = 140.dp).clickable { showProblems = true }.padding(6.dp),
                            color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall
                        )
                    }
                }
                Box(Modifier.fillMaxWidth().fillMaxHeight(.86f)) {
                    LazyColumn(Modifier.fillMaxSize(), state = list, contentPadding = PaddingValues(end = 8.dp)) {
                        items(rows.size) { index ->
                            val item = rows[index]
                            PreviewRow(index, item,
                                check = { rows[index] = item.copy(apply = it) },
                                edit = {
                                    activity.editorTextInput(editTitle, item.translatedText, multiline = true) { text ->
                                        val updated = item.copy(
                                            translatedText = text,
                                            suspectedProblem = suspectedProblem != null && text.isBlank()
                                        )
                                        rows[index] = updated
                                        val previous = problems.binarySearch(index)
                                        if (suspectedProblem?.invoke(updated) == true) {
                                            if (previous < 0) problems.add(-previous - 1, index)
                                        } else if (previous >= 0) problems.removeAt(previous)
                                        true
                                    }
                                }
                            )
                        }
                    }
                    AppLazyListScrollbar(list, Modifier.align(Alignment.CenterEnd))
                }
            }
            if (showProblems) {
                EditorWindow(stringResource(R.string.translation_preview_suspect_dialog_title), { showProblems = false },
                    actions = { TextButton({ showProblems = false }) { Text("关闭") } }) {
                    LazyColumn {
                        items(problems) { index ->
                            Text(
                                stringResource(R.string.translation_preview_suspect_row, index + 1),
                                Modifier.fillMaxWidth().clickable {
                                    showProblems = false
                                    list.requestScrollToItem(index)
                                }.padding(12.dp),
                                color = MaterialTheme.colorScheme.primary
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun PreviewRow(index: Int, item: TranslationPreviewItem, check: (Boolean) -> Unit, edit: () -> Unit) {
    val description = stringResource(R.string.item_translation_preview_contentdescription_01)
    Column(Modifier.fillMaxWidth().padding(horizontal = 4.dp, vertical = 6.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Checkbox(item.apply, check, Modifier.size(40.dp).semantics { contentDescription = description })
            Text("${index + 1}. ${item.originalText}", Modifier.weight(1f),
                color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = 13.sp)
        }
        Text(
            item.translatedText, Modifier.fillMaxWidth().padding(start = 40.dp)
                .heightIn(min = 36.dp).clickable(role = Role.Button, onClick = edit).padding(4.dp),
            maxLines = 3, overflow = TextOverflow.Ellipsis, fontSize = 14.sp
        )
    }
}
