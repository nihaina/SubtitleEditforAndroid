package com.subtitleedit.editor.ui

import android.app.Activity
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.DialogProperties
import com.subtitleedit.ComposeDialogHost
import com.subtitleedit.ui.components.AppDialog
import com.subtitleedit.ui.components.AppOption
import com.subtitleedit.ui.components.AppOptionSelector
import com.subtitleedit.util.AsrLanguageOption

/** Each invocation owns its progress and cancellation. Late callbacks cannot modify a newer window. */
internal class EditorTaskProgress(
    activity: Activity,
    title: String,
    initialMessage: String,
    onCancel: () -> Unit
) {
    private var message by mutableStateOf(initialMessage)
    private var cancelling by mutableStateOf(false)
    private val handle = ComposeDialogHost.show(activity) {
        AppDialog(
            onDismissRequest = {},
            properties = DialogProperties(dismissOnBackPress = false, dismissOnClickOutside = false),
            title = { Text(title) },
            text = {
                Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    LinearProgressIndicator(Modifier.fillMaxWidth())
                    Text(if (cancelling) "正在取消..." else message)
                }
            },
            confirmButton = {
                TextButton({
                    if (!cancelling) {
                        cancelling = true
                        onCancel()
                    }
                }, enabled = !cancelling) { Text("取消") }
            }
        )
    }

    val isShowing get() = handle.isShowing
    fun updateMessage(text: String) {
        if (isShowing && !cancelling) message = text
    }

    fun dismiss() = handle.dismiss()
}

internal fun Activity.editorRetry(
    message: String,
    onRetry: () -> Unit,
    onPreview: () -> Unit
) = documentDialog { dialog ->
    AppDialog(
        onDismissRequest = {},
        title = { Text("翻译中断") },
        text = { Text(message, Modifier.verticalScroll(rememberScrollState())) },
        properties = DialogProperties(dismissOnBackPress = false, dismissOnClickOutside = false),
        confirmButton = { TextButton({ dialog.dismiss(); onPreview() }) { Text("确定") } },
        dismissButton = { TextButton({ dialog.dismiss(); onRetry() }) { Text("重试") } }
    )
}

internal fun Activity.editorTranscriptionOptions(
    count: Int,
    languages: List<AsrLanguageOption>,
    initial: AsrLanguageOption,
    manageModels: () -> Unit,
    transcribe: (AsrLanguageOption) -> Unit
) = documentDialog { dialog ->
    var language by remember { mutableStateOf(initial) }
    val options = remember { languages.map { AppOption(it, it.label) } }
    EditorWindow("快速转录", dialog::dismiss, actions = {
        TextButton({ dialog.dismiss(); manageModels() }) { Text("模型管理") }
        Spacer(Modifier.weight(1f))
        TextButton(dialog::dismiss) { Text("取消") }
        TextButton({ dialog.dismiss(); transcribe(language) }) { Text("开始转录") }
    }) {
        Column(Modifier.verticalScroll(rememberScrollState()).padding(horizontal = 8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("将识别选中的 $count 条字幕对应音频，并在预览中确认后应用。")
            AppOptionSelector(
                label = "源语言", value = options.first { it.id == language }, options = options,
                enabled = options.size > 1, onSelected = { language = it }
            )
        }
    }
}
