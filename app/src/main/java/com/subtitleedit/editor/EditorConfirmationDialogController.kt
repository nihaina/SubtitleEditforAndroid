package com.subtitleedit.editor

import android.app.Activity
import com.subtitleedit.util.SettingsManager
import com.subtitleedit.editor.ui.editorConfirm

/** Centralizes confirmation dialogs used by the editor's destructive or replacing actions. */
internal class EditorConfirmationDialogController(
    private val activity: Activity,
    private val documents: EditorDocumentController,
    private val hasUnsavedChanges: () -> Boolean
) {
    private fun show(title: String, message: String, onConfirm: () -> Unit) {
        activity.editorConfirm(title, message, onConfirm = documents.guardEdit(onConfirm))
    }

    fun runAfterUnsavedChangesConfirmed(message: String, action: () -> Unit) {
        if (!hasUnsavedChanges()) action()
        else show("提示", message, onConfirm = action)
    }

    fun showReplaceAll(count: Int, onConfirm: () -> Unit) {
        show("确认替换", "确定要全部替换吗？共找到 $count 处匹配项。", onConfirm = onConfirm)
    }

    fun showDelete(message: String, onConfirm: () -> Unit) {
        if (SettingsManager.getInstance(activity).editorGeneral.confirmDelete) {
            show("删除", message, onConfirm = onConfirm)
        } else onConfirm()
    }
}
