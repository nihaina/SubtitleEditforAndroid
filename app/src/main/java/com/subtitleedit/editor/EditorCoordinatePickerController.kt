package com.subtitleedit.editor

import android.graphics.Color
import android.media.MediaMetadataRetriever
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import androidx.coordinatorlayout.widget.CoordinatorLayout
import com.subtitleedit.EditorCoordinatePreview
import com.subtitleedit.EditorViewModel
import com.subtitleedit.databinding.ActivityEditorBinding
import com.subtitleedit.model.SubtitleEntry
import com.subtitleedit.util.SubtitleCoordinate

/** 坐标只作用于视频预览，回到对齐弹窗并确认后才修改字幕。 */
internal class EditorCoordinatePickerController(
    private val binding: ActivityEditorBinding,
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
        val overlayVisibility: Int,
        val overlayAlpha: Float,
    )

    private var session: Session? = null
    private var pickerView: EditorCoordinatePickerView? = null
    private var bottomBar: LinearLayout? = null
    private val context get() = binding.root.context
    private fun menuDp(value: Int) = (value * context.resources.displayMetrics.density + 0.5f).toInt()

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
            binding.videoControlsOverlay.visibility, binding.videoControlsOverlay.alpha,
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
        val viewport = binding.videoViewportContainer
        if (viewport.width <= 0 || viewport.height <= 0) {
            viewport.post { attachWhenReady(current) }
            return
        }
        playbackController.pauseForLifecycle()
        binding.videoControlsOverlay.animate().cancel()
        binding.videoControlsOverlay.alpha = 0f
        binding.videoControlsOverlay.visibility = View.GONE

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
        bottomBar = createCoordinatePickerBottomBar()
        val params = CoordinatorLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            menuDp(56)
        ).apply { gravity = Gravity.BOTTOM }
        binding.editorRoot.addView(bottomBar, params)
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

    private fun createCoordinatePickerBottomBar(): LinearLayout = LinearLayout(context).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        setPadding(menuDp(16), menuDp(6), menuDp(16), menuDp(6))
        setBackgroundColor(Color.argb(230, 20, 20, 20))
        elevation = menuDp(4).toFloat()
        addView(TextView(context).apply {
            text = "拖动绿色十字调整字幕位置"
            textSize = 14f
            setTextColor(Color.WHITE)
        }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        addView(android.widget.Button(context).apply {
            text = "取消"
            setOnClickListener { finishCoordinatePicker(confirm = false) }
        }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, menuDp(48)))
        addView(android.widget.Button(context).apply {
            text = "确定"
            setOnClickListener { finishCoordinatePicker(confirm = true) }
        }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, menuDp(48)))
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

    private fun finishCoordinatePicker(confirm: Boolean) {
        val current = session ?: return
        val picker = pickerView
        val coordinate = if (confirm && picker != null) picker.coordinate() else current.coordinate
        val positions = current.preview.positions(
            stateModel.subtitleEntries, stateModel.currentFormat, stateModel.document.value
        ).orEmpty()
        close()
        if (picker != null) {
            scheduleSubtitlePreview()
            binding.videoControlsOverlay.animate().cancel()
            binding.videoControlsOverlay.alpha = current.overlayAlpha
            binding.videoControlsOverlay.visibility = current.overlayVisibility
            playbackController.resumeAfterTransientOverlay(current.playing)
        }
        if (current.mixed) fullscreen()?.setMixedDisplay(true)
        if (current.fullscreen) fullscreen()?.toggle()
        if (positions.isNotEmpty()) returnToAlignment(positions, coordinate, current.enabled, current.alignment)
    }

    /** 销毁界面时丢弃待布局请求，避免重新打开弹窗或启动播放。 */
    fun close() {
        session = null
        bottomBar?.let { (it.parent as? ViewGroup)?.removeView(it) }
        bottomBar = null
        pickerView?.let { (it.parent as? ViewGroup)?.removeView(it) }
        pickerView = null
    }
}
