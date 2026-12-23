package com.subtitleedit.editor

import android.content.pm.ActivityInfo
import androidx.appcompat.app.AppCompatActivity
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import com.subtitleedit.EditorViewModel

/** Keeps orientation, system bars and the single MPV output in sync with video layout changes. */
internal class EditorVideoFullscreenController(
    private val activity: AppCompatActivity,
    private val model: EditorViewModel,
    private val surfaces: EditorMediaViews,
    private val expandWaveform: () -> Unit,
    private val playback: EditorPlaybackController
) {
    var menuOpen by mutableStateOf(false)
        private set

    fun bind() {
        if (model.mediaType != EditorMediaType.VIDEO) return
        if (model.isVideoFullscreen) hideSystemBars()
        refreshVideoOutput()
    }

    fun toggle() {
        if (model.mediaType != EditorMediaType.VIDEO) return
        playback.showVideoControlsForInteraction()
        if (model.isVideoFullscreen) {
            exitIfActive()
        } else {
            model.previousRequestedOrientation = activity.requestedOrientation
            model.isVideoFullscreen = true
            activity.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
            hideSystemBars()
            refreshVideoOutput()
        }
    }

    fun exitIfActive() {
        if (!model.isVideoFullscreen) return
        model.isVideoFullscreen = false
        WindowCompat.getInsetsController(activity.window, activity.window.decorView)
            .show(WindowInsetsCompat.Type.systemBars())
        WindowCompat.setDecorFitsSystemWindows(activity.window, true)
        activity.requestedOrientation = model.previousRequestedOrientation
        refreshVideoOutput()
    }

    fun resetMixedDisplay() = setMixedDisplay(false)

    fun expandInlineDisplay() {
        if (model.isVideoFullscreen || !model.isVideoCollapsed) return
        model.isVideoCollapsed = false
        refreshVideoOutput()
    }

    fun setMixedDisplay(mixed: Boolean) {
        if (model.mediaType != EditorMediaType.VIDEO || model.isVideoFullscreen || model.isVideoMixed == mixed) return
        model.isVideoMixed = mixed
        refreshVideoOutput()
    }

    fun showMenu(open: Boolean) {
        menuOpen = open
        updateControlsPinned()
    }

    fun toggleCollapsed() {
        menuOpen = false
        model.isVideoMixed = false
        model.isVideoCollapsed = model.isVideoFullscreen || !model.isVideoCollapsed
        if (model.isVideoFullscreen) exitIfActive() else refreshVideoOutput()
    }

    fun mixWithWaveform() {
        menuOpen = false
        expandWaveform()
        model.isVideoMixed = true
        if (model.isVideoFullscreen) exitIfActive() else refreshVideoOutput()
    }

    fun onWindowFocusChanged(hasFocus: Boolean) {
        if (hasFocus && model.isVideoFullscreen) hideSystemBars()
    }

    fun onConfigurationChanged() {
        if (model.mediaType == EditorMediaType.VIDEO) refreshVideoOutput()
    }

    private fun refreshVideoOutput() {
        surfaces.showMixed(model.isVideoMixed && !model.isVideoFullscreen)
        updateControlsPinned()
    }

    private fun updateControlsPinned() {
        playback.setVideoControlsPinned(menuOpen || (model.isVideoCollapsed && !model.isVideoFullscreen))
    }

    private fun hideSystemBars() {
        WindowCompat.setDecorFitsSystemWindows(activity.window, false)
        WindowCompat.getInsetsController(activity.window, activity.window.decorView).apply {
            systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            hide(WindowInsetsCompat.Type.systemBars())
        }
    }
}
