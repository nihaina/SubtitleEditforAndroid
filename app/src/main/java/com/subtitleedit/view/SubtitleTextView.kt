package com.subtitleedit.view

import android.content.Context
import android.util.AttributeSet
import android.view.MotionEvent
import com.google.android.material.textview.MaterialTextView

/** Draw the full preview, but let the row handle gestures that start in hidden action slots. */
internal class SubtitleTextView(context: Context, attrs: AttributeSet) : MaterialTextView(context, attrs) {
    var selectionInsetEndPx = 0

    override fun dispatchTouchEvent(event: MotionEvent): Boolean {
        if (event.actionMasked == MotionEvent.ACTION_DOWN && selectionInsetEndPx > 0) {
            val inSelectionArea = if (layoutDirection == LAYOUT_DIRECTION_RTL) {
                event.x < selectionInsetEndPx
            } else {
                event.x >= width - selectionInsetEndPx
            }
            if (inSelectionArea) return false
        }
        return super.dispatchTouchEvent(event)
    }
}
