package com.subtitleedit.editor

import android.app.Activity
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import com.subtitleedit.editor.ui.documentDialog
import com.subtitleedit.EditorEntryEdit
import com.subtitleedit.editor.ui.EditorForm
import com.subtitleedit.editor.ui.editorTextInput
import com.subtitleedit.model.SubtitleEntry
import com.subtitleedit.util.SubtitleParser
import com.subtitleedit.util.TimeUtils
import com.subtitleedit.util.WebVttCuePolicy
import com.subtitleedit.util.subtitle.WebVttSubtitleFormatHandler

/** Owns the small dialogs used to edit one subtitle row. */
internal class EditorSubtitleDialogController(
    private val context: Activity,
    private val ensureListMode: () -> Boolean,
    private val currentFormat: () -> SubtitleParser.SubtitleFormat,
    private val entryAt: (Int) -> SubtitleEntry?,
    private val commitEdit: (EditorEntryEdit) -> Boolean,
    private val onUpdated: (String) -> Unit,
    private val showMessage: (String) -> Unit
) {
    // parseSRT is deliberately forgiving when importing files. Reject unrecognisable
    // dialog input before that parser can turn it into a real 00:00:00.000 edit.
    private val timePattern = Regex("""[+-]?\d+:\d+:\d+(?:[.,]\d+)?""")

    fun showTime(position: Int, start: Boolean) {
        if (!ensureListMode()) return
        val entry = entryAt(position) ?: return
        val current = if (start) entry.startTime else entry.endTime
        context.editorTextInput(
            if (start) "编辑开始时间" else "编辑结束时间",
            TimeUtils.formatForInput(current), hint = "格式：00:00:01.500"
        ) { input ->
            val value = input.trim().takeIf(timePattern::matches)?.let(TimeUtils::parseFromInput)
            if (value == null) {
                showMessage("时间格式无效")
                return@editorTextInput false
            }
            if (commitEdit(EditorEntryEdit.Time(
                entry.stableId,
                startTime = value.takeIf { start },
                endTime = value.takeUnless { start }
            ))) onUpdated("已更新")
            true
        }
    }

    fun showText(position: Int) {
        if (!ensureListMode()) return
        val entry = entryAt(position) ?: return
        context.editorTextInput("编辑字幕文本", entry.text, multiline = true) { text ->
            if (commitEdit(EditorEntryEdit.Text(entry.stableId, text))) onUpdated("已更新")
            true
        }
    }

    fun showWebVttCue(position: Int) {
        if (!ensureListMode() || currentFormat() != SubtitleParser.SubtitleFormat.VTT) return
        val entry = entryAt(position) ?: return
        context.documentDialog { dialog ->
            var identifier by remember { mutableStateOf(entry.cueIdentifier) }
            var settings by remember { mutableStateOf(WebVttSubtitleFormatHandler.getCueSettings(entry)) }
            EditorForm(dialog, "WebVTT Cue 属性", onSubmit = {
                val id = identifier.trim()
                val options = settings.trim()
                val error = WebVttCuePolicy.validate(id, options)
                if (error != null) {
                    showMessage(error)
                    false
                } else {
                    if (commitEdit(EditorEntryEdit.Cue(entry.stableId, id, options))) {
                        onUpdated("WebVTT Cue 属性已更新")
                    }
                    true
                }
            }) {
                OutlinedTextField(identifier, { identifier = it }, Modifier.fillMaxWidth(),
                    label = { Text("Cue identifier") }, placeholder = { Text("Cue identifier（可选）") },
                    singleLine = true)
                OutlinedTextField(settings, { settings = it }, Modifier.fillMaxWidth(),
                    label = { Text("Cue settings") },
                    supportingText = { Text("line / position / size / align / vertical / region") },
                    placeholder = { Text("例如：line:90% position:50% align:start") }, singleLine = true)
            }
        }
    }
}
