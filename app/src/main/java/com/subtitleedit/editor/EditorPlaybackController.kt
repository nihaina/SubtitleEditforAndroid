package com.subtitleedit.editor

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.view.Choreographer
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.subtitleedit.R
import com.subtitleedit.model.SubtitleEntry
import com.subtitleedit.mpv.EditorMpvAudioPlayer
import com.subtitleedit.util.SettingsManager
import com.subtitleedit.util.SubtitleFontManager
import com.subtitleedit.util.SubtitleHighlightCursor
import com.subtitleedit.util.SubtitlePlaybackSelectionTracker
import java.io.File
import java.util.Locale

internal class EditorPlaybackController(
    private val context: Context,
    private val surfaces: EditorMediaViews,
    mediaType: EditorMediaType,
    private val subtitles: () -> List<SubtitleEntry>,
    private val isSourceViewMode: () -> Boolean,
    private val onPlayingSubtitleChanged: (Int?) -> Unit,
    private val onSubtitlePlaybackPassed: (Int) -> Boolean,
    private val onMediaReady: (Long, Int?) -> Unit,
    private val showMessage: (String) -> Unit
) {
    var mediaType by mutableStateOf(mediaType)
        private set
    var controlsEnabled by mutableStateOf(false)
        private set
    var videoStatus by mutableStateOf<String?>(null)
        private set
    var speedLabel by mutableStateOf(context.getString(R.string.activity_editor_text_08))
        private set
    var speedDialogVisible by mutableStateOf(false)
        private set

    // Only the clock and seek control read the high-frequency position in composition.
    var currentPositionMs by mutableLongStateOf(0L)
        private set

    var durationMs by mutableLongStateOf(0L)
        private set

    var playbackSpeed: Float = 1.0f
        private set

    /** True while the media engine is actively playing. Used by transient editor overlays. */
    val isCurrentlyPlaying: Boolean
        get() = isPlaying

    private var isPlaying by mutableStateOf(false)
    private var isUserSeeking = false
    private var engine: EditorPlaybackEngine? = null
    private var limitedPlaybackEntry: SubtitleEntry? = null
    private var isLimitedRangePlaybackActive = false
    private val highlightCursor = SubtitleHighlightCursor()
    private val playbackSelectionTracker = SubtitlePlaybackSelectionTracker()

    private val frameCallback = Choreographer.FrameCallback { onProgressFrame() }
    private var progressScheduled = false
    private val videoControlsHandler = Handler(Looper.getMainLooper())
    var videoControlsVisible by mutableStateOf(true)
        private set
    private var videoControlsPinned = false
    private val hideVideoControlsRunnable = Runnable {
        updateVideoControlsVisibility(false)
    }

    fun bind() {
        bindTimelinePlaybackCallbacks()
        bindPlayerControls()
        createEngine()
        renderProgress(currentPositionMs)
        renderControlAvailability()
        if (mediaType == EditorMediaType.VIDEO) {
            showVideoControls(scheduleAutoHide = false)
        }
    }

    /** Switch the active editor media type without recreating the activity. */
    fun switchMediaType(newMediaType: EditorMediaType) {
        if (mediaType == newMediaType) return
        release()
        mediaType = newMediaType
        currentPositionMs = 0L
        durationMs = 0L
        videoStatus = null
        speedDialogVisible = false
        videoControlsVisible = true
        videoControlsPinned = false
        isUserSeeking = false
        bindPlayerControls()
        createEngine()
        renderProgress(currentPositionMs)
        renderControlAvailability()
    }

    private fun createEngine() {
        if (!mediaType.hasPlayableMedia) {
            engine = null
            return
        }

        engine = when (mediaType) {
            EditorMediaType.AUDIO -> MpvPlaybackEngine(
                playerHost = EditorMpvAudioPlayer(context),
                mediaLabel = "音频",
                interpolateAudioPosition = true,
                configDir = context.filesDir,
                cacheDir = context.cacheDir
            )
            EditorMediaType.VIDEO -> MpvPlaybackEngine(
                playerHost = surfaces.video,
                mediaLabel = "视频",
                interpolateAudioPosition = false,
                configDir = context.filesDir,
                cacheDir = context.cacheDir
            )
            EditorMediaType.SUBTITLE_ONLY -> null
        }?.also { playbackEngine ->
            playbackEngine.listener = object : EditorPlaybackEngine.Listener {
                override fun onReady(durationMs: Long, audioStreamIndex: Int?) {
                    this@EditorPlaybackController.durationMs = durationMs
                    updatePlayerUi()
                    renderControlAvailability()
                    if (mediaType == EditorMediaType.VIDEO) {
                        videoStatus = null
                        showVideoControls(scheduleAutoHide = isPlaying)
                    }
                    // Audio playback can use a different file or track than waveform analysis.
                    // Keep the analysis stream index supplied by media preparation.
                    onMediaReady(
                        durationMs,
                        if (mediaType == EditorMediaType.VIDEO) audioStreamIndex else null
                    )
                }

                override fun onPlaybackStateChanged() {
                    updatePlayerUi()
                    if (playbackEngine.isPlaying) startProgressUpdate() else stopProgressUpdate()
                    syncVideoControlsWithPlayback()
                }

                override fun onCompleted() {
                    isPlaying = false
                    stopProgressUpdate()
                    updatePlayerUi()
                    showVideoControls(scheduleAutoHide = false)
                }

                override fun onError(message: String) {
                    isPlaying = false
                    stopProgressUpdate()
                    renderControlAvailability()
                    if (mediaType == EditorMediaType.VIDEO) {
                        videoStatus = message
                        showVideoControls(scheduleAutoHide = false)
                    }
                    showMessage(message)
                }
            }
        }
    }

    fun prepare(mediaFile: File) {
        if (!mediaType.hasPlayableMedia) return
        if (engine == null) createEngine()
        playbackSelectionTracker.reset()
        currentPositionMs = 0L
        durationMs = 0L
        if (mediaType == EditorMediaType.VIDEO) {
            videoStatus = context.getString(R.string.editor_video_loading)
            showVideoControls(scheduleAutoHide = false)
        }
        engine?.prepare(mediaFile)
        renderControlAvailability()
    }

    fun seekTo(timeMs: Long) {
        val playbackEngine = engine?.takeIf { it.phase.canAccessPlayer } ?: return
        isLimitedRangePlaybackActive = false
        playbackSelectionTracker.reset()
        surfaces.timeline.resumeFollowingPlayhead()
        val clampedTime = timeMs.coerceIn(0L, durationMs)
        playbackEngine.seekTo(clampedTime)
        currentPositionMs = clampedTime
        updatePlayerUiAtKnownPosition(clampedTime)
        if (isPlaying) startProgressUpdate()
    }

    fun pauseForLifecycle() {
        engine?.takeIf { it.phase.canAccessPlayer && it.isPlaying }?.pause()
        isPlaying = false
        stopProgressUpdate()
        updatePlayerUi()
        showVideoControls(scheduleAutoHide = false)
    }

    /** Resume playback after a transient editor overlay, if it was playing before it opened. */
    fun resumeAfterTransientOverlay(shouldResume: Boolean) {
        if (!shouldResume) return
        val playbackEngine = engine?.takeIf { it.phase.canAccessPlayer } ?: return
        if (!playbackEngine.isPlaying) playbackEngine.play()
        isPlaying = true
        startProgressUpdate()
        updatePlayerUi()
        syncVideoControlsWithPlayback()
    }

    fun replaceVideoSubtitleTrack(file: File?) {
        if (mediaType == EditorMediaType.VIDEO) {
            val player = engine as? MpvPlaybackEngine ?: return
            val fontsDir = file?.let { SubtitleFontManager.writeFontConfig(context) }
            player.replaceSubtitleTrack(file, fontsDir)
        }
    }

    fun release() {
        stopProgressUpdate()
        videoControlsHandler.removeCallbacksAndMessages(null)
        engine?.release()
        engine = null
        controlsEnabled = false
        isPlaying = false
        isUserSeeking = false
        isLimitedRangePlaybackActive = false
        limitedPlaybackEntry = null
        playbackSelectionTracker.reset()
    }

    fun invalidateHighlightCache() {
        highlightCursor.invalidate()
    }

    fun showVideoControlsForInteraction() {
        showVideoControls(scheduleAutoHide = isPlaying)
    }

    fun setVideoControlsPinned(pinned: Boolean) {
        if (videoControlsPinned == pinned) return
        videoControlsPinned = pinned
        showVideoControls(scheduleAutoHide = !pinned && isPlaying)
    }

    private fun onProgressFrame() {
        progressScheduled = false
        val playbackEngine = engine?.takeIf { it.phase.canAccessPlayer } ?: return
        if (!playbackEngine.isPlaying) return
        isPlaying = true

        if (!isUserSeeking) {
            val position = playbackEngine.currentPositionMs
            if (position >= currentPositionMs || currentPositionMs - position > 200L) {
                currentPositionMs = position
            }
        }
        renderProgress(currentPositionMs)

        val rangeTarget = limitedPlaybackEntry
        if (isLimitedRangePlaybackActive && rangeTarget != null) {
            when {
                currentPositionMs >= rangeTarget.endTime -> {
                    if (SettingsManager.getInstance(context).isLoopSelectedSubtitleEnabled()) {
                        playbackEngine.seekTo(rangeTarget.startTime)
                        updatePlayerUiAtKnownPosition(rangeTarget.startTime)
                    } else {
                        playbackEngine.pause()
                        playbackEngine.seekTo(rangeTarget.endTime)
                        isPlaying = false
                        isLimitedRangePlaybackActive = false
                        stopProgressUpdate()
                        updatePlayerUiAtKnownPosition(rangeTarget.endTime)
                        return
                    }
                }
                currentPositionMs < rangeTarget.startTime -> {
                    playbackEngine.seekTo(rangeTarget.startTime)
                    updatePlayerUiAtKnownPosition(rangeTarget.startTime)
                }
            }
        }

        startProgressUpdate()
    }

    private fun bindTimelinePlaybackCallbacks() {
        surfaces.timeline.onWaveformTap = { timeMs, pause ->
            if (pause) {
                engine?.takeIf { it.phase.canAccessPlayer && it.isPlaying }?.pause()
                isPlaying = false
                stopProgressUpdate()
                showVideoControls(scheduleAutoHide = false)
            }
            seekTo(timeMs)
        }
        surfaces.timeline.onTimelineClickListener = { position ->
            seekTo((durationMs * position).toLong())
        }
        surfaces.timeline.onDraggedViewportPlayheadCorrection = { positionMs ->
            correctPlaybackAfterViewportDrag(positionMs)
        }
        surfaces.timeline.onLimitedPlaybackRangeChange = { subtitleIndex ->
            limitedPlaybackEntry = subtitleIndex?.let { subtitles().getOrNull(it) }
            isLimitedRangePlaybackActive = false
        }
        surfaces.timeline.onLimitedPlaybackStartRequest = { subtitleIndex ->
            startLimitedRangePlayback(subtitleIndex)
        }
        surfaces.timeline.onSubtitleStartSeekRequest = ::seekTo
        surfaces.timeline.onLimitedPlaybackRangeOutOfView = {
            if (isLimitedRangePlaybackActive) {
                isLimitedRangePlaybackActive = false
                engine?.pause()
                isPlaying = false
                stopProgressUpdate()
                updatePlayerUi()
            }
        }
    }

    private fun bindPlayerControls() {
        if (mediaType == EditorMediaType.VIDEO) {
            surfaces.video.setOnClickListener { showVideoControlsForInteraction() }
        }
    }

    fun changeSeekPosition(fraction: Float) {
        if (!controlsEnabled) return
        if (!isUserSeeking) {
            isUserSeeking = true
            showVideoControls(scheduleAutoHide = false)
        }
        currentPositionMs = (durationMs * fraction.toDouble().coerceIn(0.0, 1.0)).toLong()
        renderProgress(currentPositionMs)
    }

    fun finishSeek() {
        if (!isUserSeeking) return
        isUserSeeking = false
        seekTo(currentPositionMs)
        scheduleVideoControlsAutoHide()
    }

    fun hideVideoControls() = updateVideoControlsVisibility(false)

    fun togglePlayPause() {
        val playbackEngine = engine?.takeIf { it.phase.canAccessPlayer } ?: return
        if (playbackEngine.isPlaying) {
            playbackEngine.pause()
            isPlaying = false
            stopProgressUpdate()
        } else {
            isLimitedRangePlaybackActive = false
            playbackEngine.play()
            isPlaying = true
            startProgressUpdate()
        }
        updatePlayerUi()
        syncVideoControlsWithPlayback()
    }

    private fun correctPlaybackAfterViewportDrag(positionMs: Long) {
        val playbackEngine = engine?.takeIf { it.phase.canAccessPlayer } ?: return
        val correctedPositionMs = positionMs.coerceIn(0L, durationMs)
        val wasPlaying = playbackEngine.isPlaying
        playbackSelectionTracker.reset()
        playbackEngine.seekTo(correctedPositionMs)
        isPlaying = wasPlaying
        updatePlayerUiAtKnownPosition(correctedPositionMs)
        if (wasPlaying) startProgressUpdate() else stopProgressUpdate()
    }

    private fun startLimitedRangePlayback(subtitleIndex: Int) {
        val playbackEngine = engine?.takeIf { it.phase.canAccessPlayer } ?: return
        val target = subtitles().getOrNull(subtitleIndex) ?: return
        limitedPlaybackEntry = target
        isLimitedRangePlaybackActive = true
        playbackSelectionTracker.reset()
        playbackEngine.seekTo(target.startTime)
        if (!playbackEngine.isPlaying) playbackEngine.play()
        isPlaying = true
        updatePlayerUiAtKnownPosition(target.startTime)
        startProgressUpdate()
    }

    private fun updatePlayerUiAtKnownPosition(positionMs: Long) {
        val clampedPositionMs = positionMs.coerceIn(0L, durationMs)
        currentPositionMs = clampedPositionMs
        val previousUserSeeking = isUserSeeking
        isUserSeeking = true
        updatePlayerUi()
        isUserSeeking = previousUserSeeking
    }

    private fun highlightSubtitleAtTime(timeMs: Long) {
        val sourceMode = isSourceViewMode()
        val selectBlock = isPlaying && SettingsManager.getInstance(context).isSelectPlayingSubtitleEnabled()
        if (sourceMode && !selectBlock) return
        val entries = subtitles()
        val index = highlightCursor.resolve(entries, timeMs)
        if (!sourceMode) onPlayingSubtitleChanged(if (index >= 0) index else null)
        if (selectBlock && index >= 0) {
            playbackSelectionTracker.selectIfNeeded(entries[index].stableId) {
                onSubtitlePlaybackPassed(index)
            }
        }
    }

    private fun renderProgress(positionMs: Long) {
        val wavePosition = if (durationMs > 0L) positionMs.toFloat() / durationMs else 0f
        surfaces.timeline.setCurrentPosition(wavePosition)
        highlightSubtitleAtTime(positionMs)
    }

    private fun renderControlAvailability() {
        controlsEnabled = engine?.phase?.canAccessPlayer == true
    }

    private fun updatePlayerUi() {
        engine?.takeIf { it.phase.canAccessPlayer }?.let { playbackEngine ->
            if (!isUserSeeking) {
                val position = playbackEngine.currentPositionMs
                if (position >= currentPositionMs || currentPositionMs - position > 200L) {
                    currentPositionMs = position
                }
            }
            durationMs = playbackEngine.durationMs.takeIf { it > 0L } ?: durationMs
            isPlaying = playbackEngine.isPlaying
        }
        renderProgress(currentPositionMs)
        renderControlAvailability()
    }

    private fun startProgressUpdate() {
        if (progressScheduled) return
        progressScheduled = true
        Choreographer.getInstance().postFrameCallback(frameCallback)
    }

    private fun stopProgressUpdate() {
        if (!progressScheduled) return
        progressScheduled = false
        Choreographer.getInstance().removeFrameCallback(frameCallback)
    }

    fun showSpeedInputDialog() {
        showVideoControls(scheduleAutoHide = false)
        speedDialogVisible = true
    }

    fun dismissSpeedInputDialog() {
        speedDialogVisible = false
        scheduleVideoControlsAutoHide()
    }

    fun confirmSpeedInput(value: String) {
        val speed = value.trim().toFloatOrNull()
        when {
            speed == null || !speed.isFinite() -> showMessage("请输入有效数字")
            speed !in 0.25f..4f -> showMessage("速率范围：0.25 ~ 4.0")
            else -> {
                applyPlaybackSpeed(speed)
                dismissSpeedInputDialog()
            }
        }
    }

    fun speedInputValue() = formatPlaybackSpeedValue(playbackSpeed)

    fun applyPlaybackSpeed(speed: Float, showConfirmation: Boolean = true) {
        playbackSpeed = speed
        val label = if (speed == speed.toLong().toFloat()) {
            "${speed.toLong()}×"
        } else {
            formatPlaybackSpeedValue(speed) + "×"
        }
        speedLabel = label
        try {
            engine?.setSpeed(speed)
        } catch (error: Exception) {
            showMessage("设置速率失败：${error.message}")
            return
        }
        if (showConfirmation) showMessage("播放速率已设置为 $label")
    }

    private fun formatPlaybackSpeedValue(speed: Float): String =
        String.format(Locale.US, "%.2f", speed).trimEnd('0').trimEnd('.')

    private fun syncVideoControlsWithPlayback() {
        if (mediaType != EditorMediaType.VIDEO) return
        if (isPlaying) {
            showVideoControls(scheduleAutoHide = true)
        } else {
            showVideoControls(scheduleAutoHide = false)
        }
    }

    private fun showVideoControls(scheduleAutoHide: Boolean) {
        if (mediaType != EditorMediaType.VIDEO) return
        updateVideoControlsVisibility(true)
        if (scheduleAutoHide) scheduleVideoControlsAutoHide()
    }

    private fun scheduleVideoControlsAutoHide() {
        if (mediaType != EditorMediaType.VIDEO || videoControlsPinned || isUserSeeking || speedDialogVisible || !isPlaying) return
        videoControlsHandler.removeCallbacks(hideVideoControlsRunnable)
        videoControlsHandler.postDelayed(hideVideoControlsRunnable, VIDEO_CONTROLS_HIDE_DELAY_MS)
    }

    private fun updateVideoControlsVisibility(visible: Boolean) {
        if (mediaType != EditorMediaType.VIDEO) return
        if (!visible && videoControlsPinned) return
        videoControlsHandler.removeCallbacks(hideVideoControlsRunnable)
        videoControlsVisible = visible
    }

    private companion object {
        const val VIDEO_CONTROLS_HIDE_DELAY_MS = 3_000L
    }
}
