package com.subtitleedit.editor

import android.content.Context
import android.view.View
import android.widget.FrameLayout
import com.subtitleedit.R
import com.subtitleedit.mpv.EditorMpvView
import com.subtitleedit.view.WaveformTimelineView

/** Only the native rendering surfaces are kept here. The playback engine owns MPV's lifetime. */
internal class EditorMediaViews(context: Context) {
    val video = EditorMpvView(context).apply {
        id = R.id.mpvView
        keepScreenOn = true
    }
    val viewport = FrameLayout(context).apply {
        id = R.id.videoViewportContainer
        addView(video)
    }
    val timeline = WaveformTimelineView(context).apply {
        id = R.id.waveformTimelineView
        setBackgroundResource(R.drawable.bg_waveform_placeholder)
    }

    /** Moving a TextureView between parents tears down its surface and restarts MPV output. */
    fun showMixed(mixed: Boolean) {
        // Compose positions the viewport below the timeline. Keep the timeline on top for touch.
        timeline.alpha = if (mixed) 0.5f else 1f
        video.isClickable = !mixed
        video.isFocusable = false
        video.importantForAccessibility = if (mixed) View.IMPORTANT_FOR_ACCESSIBILITY_NO
            else View.IMPORTANT_FOR_ACCESSIBILITY_AUTO
    }
}
