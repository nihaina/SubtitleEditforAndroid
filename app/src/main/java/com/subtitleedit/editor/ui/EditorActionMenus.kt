package com.subtitleedit.editor.ui

import android.app.Activity
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.subtitleedit.ComposeDialogHandle
import com.subtitleedit.R
import com.subtitleedit.util.SubtitleFormattingTagOps.Kind
import com.subtitleedit.util.SubtitleStyleOps.Style

/** A bounded editor window. Keep actions reachable while the IME covers a long form. */
@Composable
internal fun EditorWindow(
    title: String?,
    onDismiss: () -> Unit,
    maxWidth: Dp = 520.dp,
    actions: (@Composable RowScope.() -> Unit)? = null,
    content: @Composable ColumnScope.() -> Unit
) {
    Dialog(onDismiss, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Surface(
            Modifier.padding(12.dp).widthIn(max = maxWidth).fillMaxWidth(),
            shape = MaterialTheme.shapes.extraLarge,
            color = MaterialTheme.colorScheme.surfaceContainerHigh,
            tonalElevation = 6.dp
        ) {
            Column(Modifier.padding(vertical = 12.dp)) {
                title?.let {
                    Text(it, Modifier.padding(start = 20.dp, end = 20.dp, top = 4.dp, bottom = 10.dp),
                        style = MaterialTheme.typography.titleLarge)
                }
                Column(Modifier.weight(1f, fill = false).fillMaxWidth().padding(horizontal = 12.dp), content = content)
                if (actions != null) {
                    Row(
                        Modifier.fillMaxWidth().padding(horizontal = 12.dp).padding(top = 6.dp),
                        horizontalArrangement = Arrangement.End,
                        verticalAlignment = Alignment.CenterVertically,
                        content = actions
                    )
                }
            }
        }
    }
}

@Composable
internal fun EditorWindowButtons(onDismiss: () -> Unit, onConfirm: () -> Unit, enabled: Boolean = true) {
    TextButton(onDismiss) { Text("取消") }
    TextButton(onConfirm, enabled = enabled) { Text("确定") }
}

private val removeActions = listOf(
    "移除所有格式" to Kind.ALL, "移除斜体" to Kind.ITALIC,
    "移除粗体" to Kind.BOLD, "移除下划线" to Kind.UNDERLINE,
    "移除字体名称" to Kind.FONT_NAME, "移除对齐方式" to Kind.ALIGNMENT,
    "移除颜色" to Kind.COLOR
)

internal fun Activity.editorActionMenu(
    title: String,
    actions: List<Pair<String, () -> Unit>>,
    remove: (Kind) -> Unit,
    toggle: (Style) -> Unit,
    color: (ComposeDialogHandle) -> Unit,
    font: (ComposeDialogHandle) -> Unit,
    alignment: (ComposeDialogHandle) -> Unit
) {
    documentDialog { dialog ->
        var deleting by remember { mutableStateOf(false) }
        EditorWindow(title, dialog::dismiss, maxWidth = 520.dp) {
            Row(
                Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).height(IntrinsicSize.Min),
                horizontalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                Column(Modifier.weight(1f)) {
                    actions.forEach { (label, action) ->
                        EditorMenuRow(label) {
                            dialog.dismiss()
                            action()
                        }
                    }
                }
                VerticalDivider()
                Column(Modifier.weight(1f)) {
                    EditorMenuRow("删除格式化标签", submenu = true) { deleting = true }
                    EditorMenuRow("斜体") { dialog.dismiss(); toggle(Style.ITALIC) }
                    EditorMenuRow("粗体") { dialog.dismiss(); toggle(Style.BOLD) }
                    EditorMenuRow("颜色", submenu = true) { color(dialog) }
                    EditorMenuRow("字体", submenu = true) { font(dialog) }
                    EditorMenuRow("排列", submenu = true) { alignment(dialog) }
                }
            }
        }
        if (deleting) {
            EditorWindow(null, { deleting = false }, maxWidth = 250.dp) {
                Column(Modifier.verticalScroll(rememberScrollState())) {
                    removeActions.forEach { (label, kind) ->
                        EditorMenuRow(label) {
                            dialog.dismiss()
                            remove(kind)
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun EditorMenuRow(label: String, submenu: Boolean = false, onClick: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().heightIn(min = 42.dp).clickable(role = Role.Button, onClick = onClick)
            .semantics { if (submenu) contentDescription = "$label, 子菜单" }
            .padding(horizontal = 6.dp, vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(label, Modifier.weight(1f), fontSize = 15.sp, lineHeight = 20.sp)
        if (submenu) {
            Icon(painterResource(R.drawable.ic_arrow_right), null, Modifier.size(20.dp),
                tint = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}
