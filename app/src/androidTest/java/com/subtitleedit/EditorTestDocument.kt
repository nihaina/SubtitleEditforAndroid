package com.subtitleedit

import com.subtitleedit.util.subtitle.SubtitleDocument
import com.subtitleedit.view.SourceEditorView

/** Exercise the normal parse path with no pre-parsed document or source layout. */
internal fun EditorActivity.parseTestSubtitle(content: String, fileName: String) {
    EditorActivity::class.java.getDeclaredMethod(
        "parseContent", String::class.java, String::class.java,
        SubtitleDocument::class.java, SourceEditorView.PreparedDocument::class.java
    ).apply { isAccessible = true }.invoke(this, content, fileName, null, null)
}

internal fun EditorActivity.enterTestSourceView() {
    EditorActivity::class.java.getDeclaredMethod(
        "enterSourceViewMode", SourceEditorView.PreparedDocument::class.java, Function0::class.java
    ).apply { isAccessible = true }.invoke(this, null, null)
}
