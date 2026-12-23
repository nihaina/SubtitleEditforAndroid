package com.subtitleedit.editor

import android.media.MediaMetadataRetriever
import android.view.ViewGroup
import android.widget.FrameLayout
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.core.view.doOnLayout
import com.subtitleedit.EditorCoordinatePreview
import com.subtitleedit.EditorViewModel
import com.subtitleedit.model.SubtitleEntry
import com.subtitleedit.util.SubtitleCoordinate

/** 坐标只作用于视频预览，回到对齐弹窗并确认后才修改字幕。 */
internal class EditorCoordinatePickerController(
    private val viewport: FrameLayout,
    private val stateModel: EditorViewModel,
    private val playbackController: EditorPlaybackController,
    private val subtitlePreviewController: EditorSubtitlePreviewController,
    private val fullscreen: () -> EditorVideoFullscreenController?,
    private val finishWaveformEdits: () -> Unit,
    private val scheduleSubtitlePreview: () -> Unit,
    private val showShortToast: (String) -> Unit,
    private val returnToAlignment: (Set<Int>, SubtitleCoordinate, Boolean, Int?) -> Unit,
) {
    private class Session(
        val preview: EditorCoordinatePreview,
        val alignment: Int?,
        val coordinate: SubtitleCoordinate,
        val enabled: Boolean,
        val mixed: Boolean,
        val fullscreen: Boolean,
        val playing: Boolean,
        val controlsVisible: Boolean
    )

    private var session: Session? = null
    private var pickerView: EditorCoordinatePickerView? by mutableStateOf(null)
    val active get() = pickerView != null
    private val context get() = viewport.context

    fun begin(
        positions: Set<Int>,
        initialAlignment: Int?,
        initialCoordinate: SubtitleCoordinate,
        initialCoordinateEnabled: Boolean = false
    ) {
        if (stateModel.mediaType != EditorMediaType.VIDEO) {
            showShortToast("坐标选择需要先打开视频")
            return
        }
        if (session != null) return
        finishWaveformEdits()
        // 在还原普通视频布局之前保存状态，混合显示和全屏均需要在退出选择器时恢复。
        val current = Session(
            EditorCoordinatePreview(stateModel.subtitleEntries, stateModel.currentFormat, positions, stateModel.document.value),
            initialAlignment, initialCoordinate, initialCoordinateEnabled,
            stateModel.isVideoMixed, stateModel.isVideoFullscreen, playbackController.isCurrentlyPlaying,
            playbackController.videoControlsVisible,
        )
        session = current
        fullscreen()?.let { video ->
            video.resetMixedDisplay()
            video.exitIfActive()
            if (current.mixed) video.expandInlineDisplay()
        }
        attachWhenReady(current)
    }

    private fun attachWhenReady(current: Session) {
        if (session !== current) return
        if (viewport.width <= 0 || viewport.height <= 0) {
            viewport.doOnLayout { if (it.width > 0 && it.height > 0) attachWhenReady(current) }
            return
        }
        playbackController.pauseForLifecycle()

        val picker = EditorCoordinatePickerView(
            context = context,
            initial = current.coordinate,
            videoAspectRatio = videoDisplayAspectRatio()
        ) { coordinate ->
            updateCoordinatePickerPreview(coordinate)
        }
        pickerView = picker
        viewport.addView(
            picker,
            FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
        )
        updateCoordinatePickerPreview(current.coordinate)
    }

    /** Returns the display aspect ratio used by the video surface, if media metadata is usable. */
    private fun videoDisplayAspectRatio(): Float? {
        val mediaFile = stateModel.currentFile?.takeIf { it.isFile } ?: return null
        val retriever = MediaMetadataRetriever()
        return try {
            retriever.setDataSource(mediaFile.absolutePath)
            val width = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH)
                ?.toFloatOrNull()
            val height = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT)
                ?.toFloatOrNull()
            val rotation = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_ROTATION)
                ?.toIntOrNull() ?: 0
            if (width == null || height == null || width <= 0f || height <= 0f) {
                null
            } else if (rotation == 90 || rotation == 270) {
                height / width
            } else {
                width / height
            }
        } catch (_: Throwable) {
            null
        } finally {
            runCatching { retriever.release() }
        }
    }

    fun previewEntries(): List<SubtitleEntry>? {
        val coordinate = pickerView?.coordinate() ?: return null
        return session?.preview?.entries(
            stateModel.subtitleEntries, stateModel.currentFormat, stateModel.document.value, coordinate
        )
    }

    private fun updateCoordinatePickerPreview(coordinate: SubtitleCoordinate) {
        if (pickerView == null) return
        val entries = session?.preview?.entries(
            stateModel.subtitleEntries, stateModel.currentFormat, stateModel.document.value, coordinate
        ) ?: return
        // Dragging can generate dozens of motion events. Keep the preview responsive while
        // avoiding an mpv subtitle-track replacement for every event.
        subtitlePreviewController.schedule(
            format = stateModel.currentFormat,
            entries = entries,
            sourceViewMode = stateModel.isSourceViewMode,
            sourceContent = if (stateModel.isSourceViewMode) stateModel.sourceViewContent else stateModel.originalFileContent,
            debounceMs = 70L,
            entriesHaveStableStructure = true
        )
    }

    fun cancelIfActive(): Boolean {
        if (session == null) return false
        finishCoordinatePicker(confirm = false)
        return true
    }

    fun finishCoordinatePicker(confirm: Boolean) {
        val current = session ?: return
        val picker = pickerView
        val coordinate = if (confirm && picker != null) picker.coordinate() else current.coordinate
        val positions = current.preview.positions(
            stateModel.subtitleEntries, stateModel.currentFormat, stateModel.document.value
        ).orEmpty()
        close()
        if (picker != null) {
            scheduleSubtitlePreview()
            if (!current.controlsVisible) playbackController.hideVideoControls()
            playbackController.resumeAfterTransientOverlay(current.playing)
        }
        if (current.mixed) fullscreen()?.setMixedDisplay(true)
        if (current.fullscreen) fullscreen()?.toggle()
        if (positions.isNotEmpty()) returnToAlignment(positions, coordinate, current.enabled, current.alignment)
    }

    /** 销毁界面时丢弃待布局请求，避免重新打开弹窗或启动播放。 */
    fun close() {
        session = null
        pickerView?.let { (it.parent as? ViewGroup)?.removeView(it) }
        pickerView = null
    }
}
