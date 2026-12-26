package com.subtitleedit.editor

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.subtitleedit.EditorEditHistory
import com.subtitleedit.translation.FoxletPageTranslation

/** A projection of the current document, history and selection for the compact app bar. */
internal data class EditorMenuState(
    val title: String = "未命名",
    val subtitle: String = "",
    val selecting: Boolean = false,
    val undo: String? = null,
    val redo: String? = null,
    val transitioning: Boolean = false,
    val translation: Translation? = null
) {
    enum class Translation { UNSUPPORTED, READY, RUNNING, ACTIVE }
}

internal class EditorMenuController(private val onAction: (Action) -> Unit) {
    enum class Action {
        UNDO, REDO, NEW, OPEN, SAVE, SAVE_AS, ENCODING, EXIT, SOURCE_VIEW, TEXT_TRANSLATION,
        MERGE, SEARCH, SELECT_ALL, SELECT_RANGE, SAVE_DRAFT, DRAFTS
    }

    var state by mutableStateOf(EditorMenuState())
        private set

    fun prepare(
        title: String,
        subtitle: String,
        sourceMode: Boolean,
        selectedCount: Int,
        undo: EditorEditHistory.Operation?,
        redo: EditorEditHistory.Operation?,
        sourceTransitioning: Boolean,
        showTextTranslation: Boolean = false,
        textTranslationActive: Boolean = false,
        textTranslationRunning: Boolean = false
    ) {
        state = EditorMenuState(
            title, subtitle, !sourceMode && selectedCount > 0,
            undo?.description, redo?.description, sourceTransitioning,
            translation = when {
                !sourceMode || !showTextTranslation -> null
                !FoxletPageTranslation.isSupported -> EditorMenuState.Translation.UNSUPPORTED
                textTranslationRunning -> EditorMenuState.Translation.RUNNING
                textTranslationActive -> EditorMenuState.Translation.ACTIVE
                else -> EditorMenuState.Translation.READY
            }
        )
    }

    fun handle(action: Action) = onAction(action)
}
