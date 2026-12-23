package com.subtitleedit.editor

import android.content.ClipData
import android.content.Intent
import androidx.appcompat.app.AppCompatActivity
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.core.content.FileProvider
import com.subtitleedit.editor.ui.documentDialog
import com.subtitleedit.EditorCommandResult
import com.subtitleedit.EditorViewModel
import com.subtitleedit.EditorVttEdit
import com.subtitleedit.R
import com.subtitleedit.editor.ui.EditorWindow
import com.subtitleedit.editor.ui.editorTextInput
import com.subtitleedit.util.SubtitleParser
import com.subtitleedit.util.subtitle.WebVttBrowserPreview
import com.subtitleedit.util.subtitle.WebVttStyleDefinition
import java.io.File

/** WebVTT 弹窗和浏览器分享。所有文档改动仍通过编辑器的格式编辑会话。 */
internal class EditorWebVttController(
    private val activity: AppCompatActivity,
    private val stateModel: EditorViewModel,
    private val ensureListMode: () -> Boolean,
    private val editableContent: () -> String?,
    private val vttTargetPositions: () -> Set<Int>,
    private val applyVttDocumentChanges: (EditorVttEdit) -> EditorCommandResult?,
    private val showStyleFontPicker: (String, (String) -> Unit) -> Unit,
    private val showShortToast: (String) -> Unit,
) {
    fun showVttBrowserPreview() {
        if (stateModel.currentFormat != SubtitleParser.SubtitleFormat.VTT) return
        if (stateModel.mediaType != EditorMediaType.VIDEO) {
            showShortToast("浏览器预览需要打开视频")
            return
        }

        val videoFile = stateModel.currentFile?.takeIf { it.isFile } ?: run {
            showShortToast("请先打开视频文件")
            return
        }
        if (!WebVttBrowserPreview.isSupportedVideoFile(videoFile.name)) {
            showShortToast("当前视频格式不支持浏览器预览")
            return
        }
        val vttText = editableContent() ?: return
        val previewDirectory = File(activity.cacheDir, "webvtt_browser_preview").apply { mkdirs() }
        val htmlFile = File(previewDirectory, "WebVttPreview_${System.currentTimeMillis()}.html")
        try {
            val videoUri = runCatching {
                FileProvider.getUriForFile(activity, "${activity.packageName}.provider", videoFile)
            }.getOrNull()
            val videoUrl = videoUri?.toString() ?: WebVttBrowserPreview.fileUri(videoFile)
            htmlFile.writeText(
                WebVttBrowserPreview.generateHtml(vttText, videoUrl, videoFile.name),
                Charsets.UTF_8
            )
            val htmlUri = FileProvider.getUriForFile(activity, "${activity.packageName}.provider", htmlFile)
            val flags = Intent.FLAG_GRANT_READ_URI_PERMISSION
            val browserIntent = Intent(Intent.ACTION_VIEW).apply {
                setDataAndType(htmlUri, "text/html")
                addFlags(flags)
                // Include the nested video URI in the grant payload. This is required on
                // Android 11+ when package visibility prevents queryIntentActivities() from
                // enumerating every browser before the intent is dispatched.
                clipData = ClipData.newUri(activity.contentResolver, "WebVTT preview", htmlUri).apply {
                    videoUri?.let { addItem(ClipData.Item(it)) }
                }
            }
            // The video URI is nested in the HTML document, so grant it explicitly to the same
            // browser packages receiving the temporary HTML URI.
            activity.packageManager.queryIntentActivities(browserIntent, 0).forEach { resolveInfo ->
                val packageName = resolveInfo.activityInfo?.packageName ?: return@forEach
                runCatching { activity.grantUriPermission(packageName, htmlUri, flags) }
                videoUri?.let { uri -> runCatching { activity.grantUriPermission(packageName, uri, flags) } }
            }
            activity.startActivity(browserIntent)
            // The browser still needs this file if the editor is recreated immediately.
            android.os.Handler(android.os.Looper.getMainLooper()).postDelayed({
                runCatching { htmlFile.delete() }
            }, 60_000L)
        } catch (error: Exception) {
            runCatching { htmlFile.delete() }
            showShortToast("无法打开浏览器预览：${error.message ?: "没有可用的浏览器"}")
        }
    }

    fun canShowVttBrowserPreview(): Boolean =
        stateModel.currentFormat == SubtitleParser.SubtitleFormat.VTT &&
            stateModel.mediaType == EditorMediaType.VIDEO &&
            WebVttBrowserPreview.isSupportedVideoFile(stateModel.currentFile?.name)


    /** Subtitle Edit's VTT style manager, scoped to CSS ::cue(.class) rules. */
    fun showVttStyleDialog() {
        if (!ensureListMode() || stateModel.currentFormat != SubtitleParser.SubtitleFormat.VTT) return
        activity.documentDialog { dialog ->
            var styles by remember { mutableStateOf(stateModel.vttStyles()) }
            fun reload() { styles = stateModel.vttStyles() }
            EditorWindow("VTT 样式", dialog::dismiss, actions = {
                TextButton({ editStyle(null, ::reload) }) { Text("新建样式") }
                Spacer(Modifier.weight(1f))
                TextButton(dialog::dismiss) { Text("关闭") }
            }) {
                LazyColumn(Modifier.fillMaxWidth()) {
                    if (styles.isEmpty()) item { Text("暂无样式", Modifier.padding(12.dp)) }
                    items(styles) { style ->
                        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                            Text(style.name + "  (" + style.usageCount + ")",
                                Modifier.weight(1f).clickable { editStyle(style, ::reload) }.padding(12.dp))
                            TextButton({
                                val edit = EditorVttEdit.ApplyStyle(vttTargetPositions(), style.name)
                                if (applyVttDocumentChanges(edit) != null) dialog.dismiss()
                            }) { Text("应用") }
                            TextButton({
                                if (applyVttDocumentChanges(EditorVttEdit.DeleteStyle(style.name)) != null) reload()
                            }) { Text("删除") }
                        }
                    }
                }
            }
        }
    }

    private fun editStyle(existing: WebVttStyleDefinition?, refresh: () -> Unit) {
        val names = stateModel.vttStyles().map { it.name }
        var nextName = "new"
        var suffix = 2
        while (names.any { it.equals(nextName, true) }) nextName = "new" + suffix++
        var savedName = existing?.name
        EditorWebVttStyleDialog(activity).show(
            existing, existing?.name ?: nextName,
            onSave = { name, declarations ->
                val duplicate = stateModel.vttStyles().any {
                    it.name.equals(name, true) && !it.name.equals(savedName, true)
                }
                when {
                    duplicate -> {
                        showShortToast(activity.getString(R.string.vtt_style_duplicate_name))
                        false
                    }
                    applyVttDocumentChanges(EditorVttEdit.SaveStyle(savedName, name, declarations)) == null -> false
                    else -> {
                        savedName = name
                        refresh()
                        true
                    }
                }
            },
            onChooseFont = showStyleFontPicker
        )
    }

    fun showVttSpeakerListDialog() {
        if (!ensureListMode() || stateModel.currentFormat != SubtitleParser.SubtitleFormat.VTT) return
        val voices = stateModel.vttVoices().toList()
        activity.documentDialog { dialog ->
            fun applyVoice(voice: String?): Boolean {
                if (applyVttDocumentChanges(EditorVttEdit.Voice(vttTargetPositions(), voice)) == null) return false
                dialog.dismiss()
                return true
            }
            EditorWindow("说话人列表", dialog::dismiss, actions = {
                TextButton({
                    activity.editorTextInput("新建说话人", "", "说话人名称") { text ->
                        text.isNotBlank() && applyVoice(text.trim())
                    }
                }) { Text("新建说话人") }
                Spacer(Modifier.weight(1f))
                TextButton(dialog::dismiss) { Text("关闭") }
            }) {
                LazyColumn(Modifier.fillMaxWidth()) {
                    item { Text("移除说话人", Modifier.fillMaxWidth().clickable { applyVoice(null) }.padding(12.dp)) }
                    items(voices) { voice ->
                        Text(voice, Modifier.fillMaxWidth().clickable { applyVoice(voice) }.padding(12.dp))
                    }
                }
            }
        }
    }
}
