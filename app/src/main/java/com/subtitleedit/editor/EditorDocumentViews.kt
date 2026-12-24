package com.subtitleedit.editor

import android.content.Context
import android.view.View
import android.widget.FrameLayout
import androidx.core.view.updatePadding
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
    private val listInset = (8 * resources.displayMetrics.density).roundToInt()
    val list = DraggableRecyclerView(context).apply {
        id = R.id.rvSubtitles
        setPadding(listInset, listInset, listInset, listInset)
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

    fun updateListInset(hasMedia: Boolean) {
        // The media panel already leaves space before the first subtitle.
        val top = if (hasMedia) 0 else listInset
        if (list.paddingTop != top) list.updatePadding(top = top)
    }

    fun showSource(visible: Boolean) {
        list.visibility = if (visible) GONE else VISIBLE
        sourceContainer.visibility = if (visible) VISIBLE else GONE
    }
}
