package com.subtitleedit

import androidx.lifecycle.ViewModelProvider
import com.subtitleedit.editor.EditorDocumentController

/** Exercise installation with a synchronous parse so the caller controls the UI turn. */
internal fun EditorActivity.parseTestSubtitle(content: String, fileName: String) {
    val model = ViewModelProvider(this)[EditorViewModel::class.java]
    val parsed = model.subtitleRepository.loadForEditing(content, fileName)
    installDocument(content, EditorDocumentController.Prepared(parsed, source = null, index = null))
}

internal fun EditorActivity.enterTestSourceView() {
    source.enterSourceViewMode()
}

internal inline fun <reified T> EditorActivity.editorField(name: String): T =
    EditorActivity::class.java.getDeclaredField(name).apply { isAccessible = true }.get(this) as T

internal val EditorActivity.testSearch: com.subtitleedit.editor.EditorSearchController
    get() = editorField("searchController")
