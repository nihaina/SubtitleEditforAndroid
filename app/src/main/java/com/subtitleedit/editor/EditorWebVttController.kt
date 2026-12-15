package com.subtitleedit.editor

import android.app.AlertDialog
import android.content.ClipData
import android.content.Intent
import android.view.Gravity
import android.view.ViewGroup
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.core.content.FileProvider
import com.subtitleedit.EditorCommandResult
import com.subtitleedit.EditorViewModel
import com.subtitleedit.EditorVttEdit
import com.subtitleedit.R
import com.subtitleedit.util.SubtitleParser
import com.subtitleedit.util.subtitle.WebVttBrowserPreview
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
    private fun menuDp(value: Int): Int =
        (value * activity.resources.displayMetrics.density + 0.5f).toInt()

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
        val rows = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(menuDp(8), menuDp(2), menuDp(8), menuDp(2))
        }
        val dialog = AlertDialog.Builder(activity)
            .setTitle("VTT 样式")
            .setView(ScrollView(activity).apply { addView(rows) })
            .setNegativeButton("关闭", null)
            .create()

        var refreshStyles: (() -> Unit)? = null
        fun showStyleEditor(existing: com.subtitleedit.util.subtitle.WebVttStyleDefinition? = null) {
            val usedNames = stateModel.vttStyles().map { it.name }
            var nextName = "new"
            var suffix = 2
            while (usedNames.any { it.equals(nextName, true) }) nextName = "new${suffix++}"
            var savedName = existing?.name
            EditorWebVttStyleDialog(activity).show(
                existing = existing,
                initialName = existing?.name ?: nextName,
                onSave = { styleName, declarations ->
                    if (stateModel.vttStyles().any {
                            it.name.equals(styleName, true) && !it.name.equals(savedName, true)
                        }) {
                        showShortToast(activity.getString(R.string.vtt_style_duplicate_name))
                        false
                    } else {
                        if (applyVttDocumentChanges(EditorVttEdit.SaveStyle(savedName, styleName, declarations)) == null) {
                            false
                        } else {
                            savedName = styleName
                            refreshStyles?.invoke()
                            true
                        }
                    }
                },
                onClosed = { refreshStyles?.invoke() },
                onChooseFont = { currentName, onSelected ->
                    showStyleFontPicker(currentName, onSelected)
                }
            )
        }

        fun rebuild() {
            rows.removeAllViews()
            val styles = stateModel.vttStyles()
            if (styles.isEmpty()) {
                rows.addView(TextView(activity).apply {
                    text = "暂无样式"
                    setPadding(menuDp(12), menuDp(12), menuDp(12), menuDp(12))
                })
            }
            styles.forEach { style ->
                val row = LinearLayout(activity).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                    setPadding(menuDp(8), menuDp(6), menuDp(4), menuDp(6))
                }
                row.addView(TextView(activity).apply {
                    text = "${style.name}  (${style.usageCount})"
                    setTextSize(16f)
                }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
                row.addView(TextView(activity).apply {
                    text = "应用"
                    setPadding(menuDp(10), menuDp(8), menuDp(10), menuDp(8))
                    setOnClickListener {
                        val positions = vttTargetPositions()
                        if (applyVttDocumentChanges(EditorVttEdit.ApplyStyle(positions, style.name)) != null) {
                            dialog.dismiss()
                        }
                    }
                })
                row.addView(TextView(activity).apply {
                    text = "删除"
                    setPadding(menuDp(10), menuDp(8), menuDp(10), menuDp(8))
                    setOnClickListener {
                        if (applyVttDocumentChanges(EditorVttEdit.DeleteStyle(style.name)) != null) rebuild()
                    }
                })
                row.setOnClickListener { showStyleEditor(style) }
                rows.addView(row)
            }
            rows.addView(TextView(activity).apply {
                text = "新建样式"
                setTextColor(ContextCompat.getColor(activity, R.color.primary))
                setPadding(menuDp(12), menuDp(12), menuDp(12), menuDp(12))
                setOnClickListener { showStyleEditor() }
            })
        }
        refreshStyles = ::rebuild
        rebuild()
        dialog.show()
    }

    /** Subtitle Edit's VTT voice list manages native <v Name> cue wrappers. */
    fun showVttSpeakerListDialog() {
        if (!ensureListMode() || stateModel.currentFormat != SubtitleParser.SubtitleFormat.VTT) return
        val rows = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(menuDp(8), menuDp(2), menuDp(8), menuDp(2))
        }
        val dialog = AlertDialog.Builder(activity)
            .setTitle("说话人列表")
            .setView(ScrollView(activity).apply { addView(rows) })
            .setNegativeButton("关闭", null)
            .create()

        fun applyVoice(voice: String?) {
            if (applyVttDocumentChanges(EditorVttEdit.Voice(vttTargetPositions(), voice)) != null) {
                dialog.dismiss()
            }
        }
        fun addVoice() {
            val input = EditText(activity).apply { hint = "说话人名称"; setSingleLine(true) }
            AlertDialog.Builder(activity)
                .setTitle("新建说话人")
                .setView(input)
                .setPositiveButton("确定") { _, _ ->
                    input.text?.toString()?.trim()?.takeIf { it.isNotBlank() }?.let(::applyVoice)
                }
                .setNegativeButton("取消", null)
                .show()
        }
        rows.addView(TextView(activity).apply {
            text = "移除说话人"
            setPadding(menuDp(12), menuDp(12), menuDp(12), menuDp(12))
            setOnClickListener { applyVoice(null) }
        })
        stateModel.vttVoices().forEach { voice ->
            rows.addView(TextView(activity).apply {
                text = voice
                setPadding(menuDp(12), menuDp(12), menuDp(12), menuDp(12))
                setOnClickListener { applyVoice(voice) }
            })
        }
        rows.addView(TextView(activity).apply {
            text = "新建说话人"
            setTextColor(ContextCompat.getColor(activity, R.color.primary))
            setPadding(menuDp(12), menuDp(12), menuDp(12), menuDp(12))
            setOnClickListener { addVoice() }
        })
        dialog.show()
    }
}
