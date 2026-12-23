package com.subtitleedit.editor

import android.content.Context
import android.view.View
import android.widget.FrameLayout
import com.subtitleedit.R
import com.subtitleedit.view.DraggableRecyclerView
import com.subtitleedit.view.SourceEditorView
import kotlin.math.roundToInt

/**
 * A single native editing surface. Both viewports survive mode switches, including a
 * partially composed IME edit, selection handles, scroll anchors and translation previews.
 * Document changes are applied by the edit sessions, never by Compose's update callback.
 */
internal class EditorDocumentViews(context: Context) : FrameLayout(context) {
    val list = DraggableRecyclerView(context).apply {
        id = R.id.rvSubtitles
        val inset = (8 * resources.displayMetrics.density).roundToInt()
        setPadding(inset, inset, inset, inset)
        clipToPadding = false
    }
    val source = SourceEditorView(context).apply {
        id = R.id.etSourceView
        overScrollMode = View.OVER_SCROLL_ALWAYS
        isVerticalScrollBarEnabled = false
    }
    val sourceContainer = FrameLayout(context).apply {
        visibility = GONE
        addView(source)
    }

    init {
        addView(list)
        addView(sourceContainer)
    }

    fun showSource(visible: Boolean) {
        list.visibility = if (visible) GONE else VISIBLE
        sourceContainer.visibility = if (visible) VISIBLE else GONE
    }
}
